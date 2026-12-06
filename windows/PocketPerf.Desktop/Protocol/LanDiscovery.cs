// SPDX-License-Identifier: GPL-3.0-only
using System.Collections.Concurrent;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;

namespace PocketPerf.Desktop.Protocol;

/// <summary>
/// Triple-channel LAN discovery for PocketPerf handhelds:
/// 1. Passive UDP 27184 listener for periodic handheld broadcast beacons.
/// 2. Active per-NIC outbound UDP probe (passes Windows Stateful Firewall even when inbound UDP 27184 is blocked,
///    and avoids VPN /32 TUN or virtual bridge adapters).
/// 3. Fast parallel local /24 TCP port 27183 probe fallback (works even when routers isolate/drop UDP broadcast
///    between wired Ethernet and 5 GHz Wi-Fi).
/// </summary>
public sealed class LanDiscovery : IDisposable
{
    public const int DiscoveryPort = 27184;
    public const int DaemonPort = 27183;

    private UdpClient? _udp;
    private CancellationTokenSource? _cts;
    private readonly ConcurrentDictionary<string, LanHandheldInfo> _found = new();
    private int _scanning;

    public event Action<List<LanHandheldInfo>>? DevicesChanged;
    public event Action<string>? StatusChanged;

    private sealed record NicSubnet(IPAddress LocalIp, IPAddress Mask, IPAddress Broadcast, bool HasGateway, string Name);

    public void Start()
    {
        Stop();
        _cts = new CancellationTokenSource();
        var ct = _cts.Token;

        // Channel 1: Passive UDP 27184 listener
        try
        {
            _udp = new UdpClient();
            _udp.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
            _udp.Client.Bind(new IPEndPoint(IPAddress.Any, DiscoveryPort));
            _ = Task.Run(() => PassiveListenLoopAsync(ct), ct);
        }
        catch
        {
            // Port busy or firewall blocked; channels 2 & 3 still work!
        }

        // Periodic active UDP probe loop + initial full scan
        _ = Task.Run(async () =>
        {
            await ScanNowAsync(includeTcpSweep: true, ct);
            while (!ct.IsCancellationRequested)
            {
                try
                {
                    await Task.Delay(4000, ct);
                    await SendActiveUdpProbesAsync(ct);
                    PruneAndNotify();
                }
                catch (OperationCanceledException) { break; }
                catch { }
            }
        }, ct);
    }

    public async Task ScanNowAsync(bool includeTcpSweep = true, CancellationToken externalCt = default)
    {
        if (Interlocked.CompareExchange(ref _scanning, 1, 0) != 0) return;
        using var linked = _cts != null
            ? CancellationTokenSource.CreateLinkedTokenSource(_cts.Token, externalCt)
            : CancellationTokenSource.CreateLinkedTokenSource(externalCt);
        var ct = linked.Token;

        try
        {
            StatusChanged?.Invoke("正在扫描局域网...");
            await SendActiveUdpProbesAsync(ct);
            PruneAndNotify();

            if (includeTcpSweep && !ct.IsCancellationRequested)
            {
                await RunLocalSubnetTcpSweepAsync(ct);
                PruneAndNotify();
            }

            StatusChanged?.Invoke(_found.IsEmpty
                ? "未发现 · 需掌机连同 Wi-Fi 并开启无线控制"
                : $"已发现 {_found.Count} 台（点击填入 IP）");
        }
        catch (OperationCanceledException) { }
        catch
        {
            StatusChanged?.Invoke("扫描完成");
        }
        finally
        {
            Interlocked.Exchange(ref _scanning, 0);
        }
    }

    public static string GetSuggestedLanPrefix()
    {
        var nics = EnumerateLanSubnets();
        var best = nics.FirstOrDefault(n => n.HasGateway) ?? nics.FirstOrDefault();
        if (best != null)
        {
            var b = best.LocalIp.GetAddressBytes();
            return $"{b[0]}.{b[1]}.{b[2]}.";
        }
        return "192.168.1.";
    }

    private async Task PassiveListenLoopAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested && _udp != null)
        {
            try
            {
                var res = await _udp.ReceiveAsync(ct);
                TryIngestBeacon(res.Buffer, res.RemoteEndPoint.Address.ToString());
            }
            catch (OperationCanceledException) { break; }
            catch
            {
                try { await Task.Delay(500, ct); } catch { break; }
            }
        }
    }

    /// <summary>
    /// Channel 2: Send outbound UDP probe from each physical LAN NIC and collect unicast replies on the same socket.
    /// Windows Stateful Firewall permits unicast replies to outbound probes even when inbound UDP 27184 is blocked.
    /// </summary>
    private async Task SendActiveUdpProbesAsync(CancellationToken ct)
    {
        byte[] probe = Encoding.UTF8.GetBytes("{\"type\":\"pocketperf_discover\"}");
        var nics = EnumerateLanSubnets();
        var tasks = new List<Task>();

        foreach (var nic in nics)
        {
            tasks.Add(Task.Run(async () =>
            {
                try
                {
                    using var client = new UdpClient(new IPEndPoint(nic.LocalIp, 0));
                    client.EnableBroadcast = true;

                    try { await client.SendAsync(probe, probe.Length, new IPEndPoint(nic.Broadcast, DiscoveryPort)); } catch { }
                    try { await client.SendAsync(probe, probe.Length, new IPEndPoint(IPAddress.Broadcast, DiscoveryPort)); } catch { }

                    using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                    timeoutCts.CancelAfter(650);
                    while (!timeoutCts.IsCancellationRequested)
                    {
                        var res = await client.ReceiveAsync(timeoutCts.Token);
                        TryIngestBeacon(res.Buffer, res.RemoteEndPoint.Address.ToString());
                    }
                }
                catch { }
            }, ct));
        }

        if (tasks.Count > 0)
        {
            try { await Task.WhenAll(tasks); } catch { }
        }
    }

    /// <summary>
    /// Channel 3: Fast parallel /24 TCP connect + read-only {"type":"discover"} handshake on port 27183.
    /// Completes in ~0.4s and works even across Wired <-> 5GHz Wi-Fi routers that drop UDP broadcast.
    /// </summary>
    private async Task RunLocalSubnetTcpSweepAsync(CancellationToken ct)
    {
        var nics = EnumerateLanSubnets();
        // Prioritize real LAN NICs with a gateway (e.g. Ethernet/Wi-Fi 192.168.x.x); avoid sweeping huge virtual switches
        var targets = nics.Where(n => n.HasGateway).ToList();
        if (targets.Count == 0) targets = nics.Take(1).ToList();

        var seenIps = new HashSet<string>();
        var candidateIps = new List<string>();
        foreach (var nic in targets)
        {
            var b = nic.LocalIp.GetAddressBytes();
            seenIps.Add(nic.LocalIp.ToString());
            for (int host = 1; host <= 254; host++)
            {
                if (host == b[3]) continue;
                var ip = $"{b[0]}.{b[1]}.{b[2]}.{host}";
                if (seenIps.Add(ip)) candidateIps.Add(ip);
            }
        }

        if (candidateIps.Count == 0) return;

        using var sem = new SemaphoreSlim(64, 64);
        var tasks = new List<Task>(candidateIps.Count);
        foreach (var ip in candidateIps)
        {
            tasks.Add(Task.Run(async () =>
            {
                await sem.WaitAsync(ct);
                try
                {
                    await ProbeTcpDiscoverAsync(ip, ct);
                }
                finally
                {
                    sem.Release();
                }
            }, ct));
        }

        try { await Task.WhenAll(tasks); } catch { }
    }

    private async Task ProbeTcpDiscoverAsync(string ip, CancellationToken ct)
    {
        using var tcp = new TcpClient();
        using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeoutCts.CancelAfter(360);
        try
        {
            await tcp.ConnectAsync(ip, DaemonPort, timeoutCts.Token);
            using var stream = tcp.GetStream();
            var req = Encoding.UTF8.GetBytes("{\"type\":\"discover\"}\n");
            await stream.WriteAsync(req, timeoutCts.Token);
            await stream.FlushAsync(timeoutCts.Token);

            using var reader = new StreamReader(stream, Encoding.UTF8, leaveOpen: true);
            var line = await reader.ReadLineAsync(timeoutCts.Token);
            if (!string.IsNullOrWhiteSpace(line))
            {
                TryIngestBeacon(Encoding.UTF8.GetBytes(line), ip);
            }
        }
        catch { }
    }

    private void TryIngestBeacon(byte[] payload, string fallbackIp)
    {
        try
        {
            var json = Encoding.UTF8.GetString(payload);
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            if (!root.TryGetProperty("type", out var t) || t.GetString() != "pocketperf_beacon") return;

            var ip = fallbackIp;
            if (root.TryGetProperty("ip", out var ipEl))
            {
                var s = ipEl.GetString();
                if (!string.IsNullOrWhiteSpace(s) && IPAddress.TryParse(s, out _)) ip = s;
            }
            if (string.IsNullOrWhiteSpace(ip) || ip == "0.0.0.0") ip = fallbackIp;

            var info = new LanHandheldInfo
            {
                Ip = ip,
                Port = root.TryGetProperty("port", out var p) ? p.GetInt32() : DaemonPort,
                Model = root.TryGetProperty("model", out var m) ? (m.GetString() ?? "Handheld") : "Handheld",
                Soc = root.TryGetProperty("soc", out var sc) ? (sc.GetString() ?? "") : "",
                Backend = root.TryGetProperty("backend", out var b) ? (b.GetString() ?? "") : "",
                LastSeenUtc = DateTime.UtcNow
            };

            _found[ip] = info;
            PruneAndNotify();
            StatusChanged?.Invoke($"已发现 {_found.Count} 台（点击填入 IP）");
        }
        catch { }
    }

    private static List<NicSubnet> EnumerateLanSubnets()
    {
        var result = new List<NicSubnet>();
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback
                    || ni.NetworkInterfaceType == NetworkInterfaceType.Tunnel) continue;

                var desc = (ni.Description + " " + ni.Name).ToLowerInvariant();
                if (desc.Contains("hyper-v") || desc.Contains("wsl") || desc.Contains("vethernet")
                    || desc.Contains("vgate") || desc.Contains("wintun") || desc.Contains("wireguard")
                    || desc.Contains("clash") || desc.Contains("meta") || desc.Contains("virtualbox")
                    || desc.Contains("vmware") || desc.Contains("tailscale"))
                {
                    continue;
                }

                var props = ni.GetIPProperties();
                bool hasGw = props.GatewayAddresses.Any(g => g.Address != null && !IPAddress.Any.Equals(g.Address) && !IPAddress.IPv6Any.Equals(g.Address));
                foreach (var ua in props.UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    if (IPAddress.IsLoopback(ua.Address)) continue;
                    var mask = ua.IPv4Mask;
                    if (mask == null) continue;
                    var mBytes = mask.GetAddressBytes();
                    // Skip /32 point-to-point / VPN adapters
                    if (mBytes[0] == 255 && mBytes[1] == 255 && mBytes[2] == 255 && mBytes[3] == 255) continue;

                    var ipBytes = ua.Address.GetAddressBytes();
                    // Skip link-local 169.254.x.x
                    if (ipBytes[0] == 169 && ipBytes[1] == 254) continue;

                    var bcastBytes = new byte[4];
                    for (int i = 0; i < 4; i++) bcastBytes[i] = (byte)(ipBytes[i] | ~mBytes[i]);
                    result.Add(new NicSubnet(ua.Address, mask, new IPAddress(bcastBytes), hasGw, ni.Name));
                }
            }
        }
        catch { }

        return result.OrderByDescending(x => x.HasGateway).ToList();
    }

    private void PruneAndNotify()
    {
        var cutoff = DateTime.UtcNow.AddSeconds(-30);
        foreach (var kv in _found)
        {
            if (kv.Value.LastSeenUtc < cutoff) _found.TryRemove(kv.Key, out _);
        }
        DevicesChanged?.Invoke(_found.Values.OrderBy(x => x.Model).ToList());
    }

    public void Stop()
    {
        try { _cts?.Cancel(); } catch { }
        try { _udp?.Close(); } catch { }
        _udp = null;
    }

    public void Dispose() => Stop();
}
