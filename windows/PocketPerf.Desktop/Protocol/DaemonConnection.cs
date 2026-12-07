// SPDX-License-Identifier: GPL-3.0-only
using System.Collections.Concurrent;
using System.IO;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;

namespace PocketPerf.Desktop.Protocol;

/// <summary>
/// Async TCP / JSON-Lines client for the PocketPerf handheld daemon (USB adb forward or LAN Wi-Fi + PIN).
/// </summary>
public sealed class DaemonConnection : IDisposable
{
    private static readonly JsonSerializerOptions JsonOpts = new()
    {
        PropertyNameCaseInsensitive = true
    };

    private TcpClient? _client;
    private StreamReader? _reader;
    private StreamWriter? _writer;
    private CancellationTokenSource? _cts;
    private readonly SemaphoreSlim _writeLock = new(1, 1);
    private readonly ConcurrentDictionary<int, TaskCompletionSource<JsonElement>> _pending = new();
    private int _nextId;
    private int _connGen;

    public bool IsConnected => _client?.Connected == true;
    public DeviceCaps? DeviceCaps { get; private set; }
    public DaemonState? CurrentState { get; private set; }
    public string TransportLabel { get; private set; } = "";
    public int LastPingMs { get; private set; }

    public event Action<TelemetrySample>? TelemetryReceived;
    public event Action<DaemonState>? StateUpdated;
    public event Action<string>? Disconnected;

    public async Task<(bool Ok, string Error)> ConnectAsync(string host, int port, string pin, string transportLabel, CancellationToken ct = default)
    {
        Disconnect(notify: false);
        int gen = Volatile.Read(ref _connGen);
        TransportLabel = transportLabel;
        try
        {
            var tcp = new TcpClient { NoDelay = true };
            using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeoutCts.CancelAfter(TimeSpan.FromSeconds(5));
            await tcp.ConnectAsync(host, port, timeoutCts.Token);

            if (Volatile.Read(ref _connGen) != gen)
            {
                try { tcp.Close(); } catch { }
                return (false, "连接已取消");
            }

            var stream = tcp.GetStream();
            _client = tcp;
            _reader = new StreamReader(stream, Encoding.UTF8, false, 16384);
            _writer = new StreamWriter(stream, new UTF8Encoding(false), 8192) { NewLine = "\n" };
            var cts = new CancellationTokenSource();
            _cts = cts;

            _ = Task.Run(() => ReadLoopAsync(gen, _reader, cts.Token));

            var resp = await SendRpcAsync(new Dictionary<string, object?>
            {
                ["type"] = "hello",
                ["client"] = "win-desktop",
                ["version"] = "0.0.3",
                ["pin"] = pin ?? ""
            }, TimeSpan.FromSeconds(5));

            if (resp == null || !resp.Value.TryGetProperty("ok", out var okEl) || !okEl.GetBoolean())
            {
                var err = resp?.TryGetProperty("error", out var errEl) == true
                    ? errEl.GetString() ?? "Handshake rejected"
                    : "No handshake response from daemon";
                Disconnect(notify: false);
                return (false, err);
            }

            if (resp.Value.TryGetProperty("device", out var devEl))
            {
                DeviceCaps = JsonSerializer.Deserialize<DeviceCaps>(devEl.GetRawText(), JsonOpts);
            }
            if (resp.Value.TryGetProperty("state", out var stEl))
            {
                CurrentState = JsonSerializer.Deserialize<DaemonState>(stEl.GetRawText(), JsonOpts);
            }

            return (true, "");
        }
        catch (Exception ex)
        {
            Disconnect(notify: false);
            return (false, ex.Message);
        }
    }

    public async Task<JsonElement?> SendRpcAsync(Dictionary<string, object?> payload, TimeSpan? timeout = null)
    {
        if (!IsConnected || _writer == null) return null;
        int id = Interlocked.Increment(ref _nextId);
        payload["id"] = id;

        var tcs = new TaskCompletionSource<JsonElement>(TaskCreationOptions.RunContinuationsAsynchronously);
        _pending[id] = tcs;

        try
        {
            var effTimeout = timeout ?? TimeSpan.FromSeconds(6);
            using var writeCts = new CancellationTokenSource(effTimeout);
            string line = JsonSerializer.Serialize(payload);
            await _writeLock.WaitAsync(writeCts.Token);
            try
            {
                var w = _writer;
                if (w == null) return null;
                await w.WriteLineAsync(line.AsMemory(), writeCts.Token);
                await w.FlushAsync(writeCts.Token);
            }
            finally
            {
                _writeLock.Release();
            }

            var waitTask = Task.Delay(effTimeout, writeCts.Token);
            var done = await Task.WhenAny(tcs.Task, waitTask);
            if (done == tcs.Task)
            {
                return await tcs.Task;
            }
            return null;
        }
        catch
        {
            return null;
        }
        finally
        {
            _pending.TryRemove(id, out _);
        }
    }

    public async Task<int> PingAsync()
    {
        var sw = System.Diagnostics.Stopwatch.StartNew();
        var r = await SendRpcAsync(new Dictionary<string, object?> { ["type"] = "ping" }, TimeSpan.FromSeconds(3));
        sw.Stop();
        if (r != null)
        {
            LastPingMs = (int)sw.ElapsedMilliseconds;
            return LastPingMs;
        }
        return -1;
    }

    private async Task ReadLoopAsync(int gen, StreamReader reader, CancellationToken ct)
    {
        string reason = "连接已关闭";
        try
        {
            while (!ct.IsCancellationRequested && Volatile.Read(ref _connGen) == gen)
            {
                var line = await reader.ReadLineAsync(ct);
                if (line == null) break;
                if (string.IsNullOrWhiteSpace(line)) continue;
                if (Volatile.Read(ref _connGen) != gen) return;

                try
                {
                    using var doc = JsonDocument.Parse(line);
                    var root = doc.RootElement;

                    if (root.TryGetProperty("id", out var idEl) && idEl.ValueKind == JsonValueKind.Number)
                    {
                        int id = idEl.GetInt32();
                        if (_pending.TryRemove(id, out var tcs))
                        {
                            tcs.TrySetResult(root.Clone());
                            continue;
                        }
                    }

                    if (!root.TryGetProperty("type", out var typeEl)) continue;
                    string type = typeEl.GetString() ?? "";

                    if (type == "telemetry")
                    {
                        var sample = JsonSerializer.Deserialize<TelemetrySample>(root.GetRawText(), JsonOpts);
                        if (sample != null) TelemetryReceived?.Invoke(sample);
                    }
                    else if (type == "state_update" && root.TryGetProperty("state", out var stEl))
                    {
                        var st = JsonSerializer.Deserialize<DaemonState>(stEl.GetRawText(), JsonOpts);
                        if (st != null)
                        {
                            CurrentState = st;
                            StateUpdated?.Invoke(st);
                        }
                    }
                }
                catch
                {
                    // Ignore malformed line
                }
            }
        }
        catch (OperationCanceledException)
        {
            return;
        }
        catch (Exception ex)
        {
            if (ct.IsCancellationRequested || Volatile.Read(ref _connGen) != gen) return;
            reason = ex.Message;
        }
        finally
        {
            // Never let a superseded/old ReadLoop tear down or notify on a newer connection!
            if (Volatile.Read(ref _connGen) == gen)
            {
                foreach (var kv in _pending)
                {
                    kv.Value.TrySetCanceled();
                }
                _pending.Clear();
                Disconnect(notify: false);
                Disconnected?.Invoke(reason);
            }
        }
    }

    public void Disconnect(bool notify = true)
    {
        Interlocked.Increment(ref _connGen);
        var cts = Interlocked.Exchange(ref _cts, null);
        var writer = Interlocked.Exchange(ref _writer, null);
        var reader = Interlocked.Exchange(ref _reader, null);
        var client = Interlocked.Exchange(ref _client, null);
        try { cts?.Cancel(); } catch { }
        try { writer?.Dispose(); } catch { }
        try { reader?.Dispose(); } catch { }
        try { client?.Close(); } catch { }
        try { cts?.Dispose(); } catch { }
        foreach (var kv in _pending)
        {
            kv.Value.TrySetCanceled();
        }
        _pending.Clear();
        if (notify) Disconnected?.Invoke("已手动断开连接");
    }

    public void Dispose() => Disconnect(notify: false);
}
