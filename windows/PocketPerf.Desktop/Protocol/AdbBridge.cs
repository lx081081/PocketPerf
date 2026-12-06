// SPDX-License-Identifier: GPL-3.0-only
using System.Diagnostics;
using System.IO;
using System.Text;

namespace PocketPerf.Desktop.Protocol;

/// <summary>
/// Manages USB ADB discovery, port forwarding, APK deployment, and one-shot privileged daemon bootstrap
/// across Fit 8E (xsu), Odin 3 (PServerBinder via app or su), rooted devices (su), and non-root ADB shell.
/// </summary>
public sealed class AdbBridge
{
    public const int DeviceDaemonPort = 27183;
    public const string AndroidPackage = "com.pocketperf.app";

    private string? _adbPath;

    public string? FindAdb()
    {
        if (!string.IsNullOrEmpty(_adbPath) && File.Exists(_adbPath)) return _adbPath;

        var candidates = new List<string>();
        var envPath = Environment.GetEnvironmentVariable("PATH") ?? "";
        foreach (var dir in envPath.Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries))
        {
            candidates.Add(Path.Combine(dir.Trim(), "adb.exe"));
        }
        var localApp = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        candidates.Add(Path.Combine(localApp, "Android", "Sdk", "platform-tools", "adb.exe"));
        var wingetRoot = Path.Combine(localApp, "Microsoft", "WinGet", "Packages");
        if (Directory.Exists(wingetRoot))
        {
            foreach (var d in Directory.GetDirectories(wingetRoot, "*PlatformTools*"))
            {
                candidates.Add(Path.Combine(d, "platform-tools", "adb.exe"));
            }
        }

        foreach (var c in candidates)
        {
            if (File.Exists(c))
            {
                _adbPath = c;
                return _adbPath;
            }
        }
        return null;
    }

    public async Task<(int ExitCode, string Output)> RunAdbAsync(string args, int timeoutMs = 12000)
    {
        var adb = FindAdb();
        if (adb == null) return (-1, "未找到 adb.exe，请安装 Android Platform-Tools 并加入 PATH。");

        var psi = new ProcessStartInfo
        {
            FileName = adb,
            Arguments = args,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            StandardOutputEncoding = Encoding.UTF8,
            StandardErrorEncoding = Encoding.UTF8
        };

        using var proc = new Process { StartInfo = psi };
        try
        {
            proc.Start();
            var outTask = proc.StandardOutput.ReadToEndAsync();
            var errTask = proc.StandardError.ReadToEndAsync();
            using var cts = new CancellationTokenSource(timeoutMs);
            await proc.WaitForExitAsync(cts.Token);
            string combined = (await outTask + "\n" + await errTask).Trim();
            return (proc.ExitCode, combined);
        }
        catch (Exception ex)
        {
            try { proc.Kill(true); } catch { }
            return (-1, ex.Message);
        }
    }

    public async Task<List<AdbDeviceInfo>> ListDevicesAsync()
    {
        var list = new List<AdbDeviceInfo>();
        var (code, output) = await RunAdbAsync("devices -l", 8000);
        if (code != 0) return list;

        foreach (var raw in output.Split('\n'))
        {
            var line = raw.Trim();
            if (line.Length == 0 || line.StartsWith("List of") || line.StartsWith("*")) continue;
            var parts = line.Split(' ', StringSplitOptions.RemoveEmptyEntries);
            if (parts.Length < 2) continue;
            if (parts[1] != "device") continue;

            var dev = new AdbDeviceInfo { Serial = parts[0], State = parts[1] };
            for (int i = 2; i < parts.Length; i++)
            {
                if (parts[i].StartsWith("model:")) dev.Model = parts[i]["model:".Length..].Replace('_', ' ');
                else if (parts[i].StartsWith("product:")) dev.Product = parts[i]["product:".Length..];
            }
            list.Add(dev);
        }
        return list;
    }

    public async Task<(bool Ok, string Message)> InstallApkAsync(string serial, string apkPath)
    {
        var (code, output) = await RunAdbAsync($"-s {serial} install -r \"{apkPath}\"", 30000);
        return code == 0 && output.Contains("Success")
            ? (true, "APK 安装成功")
            : (false, output);
    }

    /// <summary>
    /// Ensures the PocketPerf daemon is running on the USB-connected handheld and sets up `adb forward`.
    /// </summary>
    public async Task<(bool Ok, string Status)> PrepareUsbDaemonAsync(string serial, int localPort = DeviceDaemonPort)
    {
        // 1. Check installed APK path (contains DaemonMain classes.dex!)
        var (_, pathOut) = await RunAdbAsync($"-s {serial} shell pm path {AndroidPackage}", 6000);
        string apkOnDevice = "";
        foreach (var line in pathOut.Split('\n'))
        {
            var l = line.Trim();
            if (l.StartsWith("package:"))
            {
                apkOnDevice = l["package:".Length..].Trim();
                break;
            }
        }

        // If APK not installed on handheld yet, try auto-locating built APK in workspace release folder
        if (string.IsNullOrEmpty(apkOnDevice))
        {
            var localApk = FindNearbyApk();
            if (!string.IsNullOrEmpty(localApk))
            {
                var inst = await InstallApkAsync(serial, localApk);
                if (inst.Ok)
                {
                    var (_, p2) = await RunAdbAsync($"-s {serial} shell pm path {AndroidPackage}", 6000);
                    foreach (var line in p2.Split('\n'))
                    {
                        var l = line.Trim();
                        if (l.StartsWith("package:")) { apkOnDevice = l["package:".Length..].Trim(); break; }
                    }
                }
            }
        }

        if (string.IsNullOrEmpty(apkOnDevice))
        {
            return (false, "掌机端尚未安装 PocketPerf APK。请先点击「安装掌机端 APK」或手动安装后再连接。");
        }

        // 2. Check if daemon is already alive on port 27183
        var (_, aliveOut) = await RunAdbAsync(
            $"-s {serial} shell \"ss -ltn 2>/dev/null | grep -q :{DeviceDaemonPort} && echo UP || echo DOWN\"", 5000);

        string launchNote = "";
        if (!aliveOut.Contains("UP"))
        {
            // Write compact launcher script on handheld so xsu/su/adb all launch cleanly with < 60 byte command!
            string script =
                "#!/system/bin/sh\n"
                + "mkdir -p /data/local/tmp/pocketperf\n"
                + "if [ -f /data/local/tmp/pocketperf/daemon.pid ]; then\n"
                + "  OLD=$(cat /data/local/tmp/pocketperf/daemon.pid 2>/dev/null)\n"
                + "  [ -n \"$OLD\" ] && kill \"$OLD\" 2>/dev/null\n"
                + "fi\n"
                + "for P in $(ps -ef 2>/dev/null | grep 'com.pocketperf.daemon.DaemonMain' | grep -v grep | awk '{print $2}'); do\n"
                + "  kill \"$P\" 2>/dev/null\n"
                + "done\n"
                + $"CLASSPATH=\"{apkOnDevice}\" nohup /system/bin/app_process /system/bin com.pocketperf.daemon.DaemonMain --port {DeviceDaemonPort} --data-dir /data/local/tmp/pocketperf --backend \"$1\" >/data/local/tmp/pocketperf/daemon.log 2>&1 &\n";

            var tempScript = Path.Combine(Path.GetTempPath(), $"pp_start_{Guid.NewGuid():N}.sh");
            try
            {
                await File.WriteAllTextAsync(tempScript, script, new UTF8Encoding(false));
                await RunAdbAsync($"-s {serial} push \"{tempScript}\" /data/local/tmp/pp_start.sh", 6000);
                await RunAdbAsync($"-s {serial} shell chmod 755 /data/local/tmp/pp_start.sh", 5000);
            }
            finally
            {
                try { File.Delete(tempScript); } catch { }
            }

            // Detect best privilege channel: xsu (Fit 8E) -> su (Root) -> adb shell (read-only/shell mode)
            var (_, privOut) = await RunAdbAsync(
                $"-s {serial} shell \"if [ -x /product/bin/xsu ]; then echo XSU; elif command -v su >/dev/null 2>&1; then echo SU; else echo ADB; fi\"",
                5000);

            string mode = privOut.Trim();
            if (mode.Contains("XSU"))
            {
                await RunAdbAsync($"-s {serial} shell /product/bin/xsu -c \"sh /data/local/tmp/pp_start.sh xsu\"", 8000);
            }
            else if (mode.Contains("SU"))
            {
                await RunAdbAsync($"-s {serial} shell su -c \"sh /data/local/tmp/pp_start.sh su\"", 8000);
            }
            else
            {
                await RunAdbAsync($"-s {serial} shell sh /data/local/tmp/pp_start.sh adb", 8000);
                launchNote = "（ADB 监控模式；若使用 Odin 3，请先在掌机端打开 PocketPerf 启动 PServer 权限通道）";
            }

            // Wait up to 3.5s for daemon socket to come up
            bool up = false;
            for (int i = 0; i < 10; i++)
            {
                await Task.Delay(350);
                var (_, chk) = await RunAdbAsync(
                    $"-s {serial} shell \"ss -ltn 2>/dev/null | grep -q :{DeviceDaemonPort} && echo UP || echo DOWN\"", 4000);
                if (chk.Contains("UP")) { up = true; break; }
            }
            if (!up)
            {
                var (_, log) = await RunAdbAsync($"-s {serial} shell tail -n 20 /data/local/tmp/pocketperf/daemon.log", 4000);
                return (false, "守护进程未能启动，日志：\n" + log);
            }
        }

        // 3. Forward TCP port over USB
        var (fCode, fOut) = await RunAdbAsync($"-s {serial} forward tcp:{localPort} tcp:{DeviceDaemonPort}", 6000);
        if (fCode != 0) return (false, "adb forward 失败：" + fOut);

        return (true, "USB 通道与守护进程就绪" + launchNote);
    }

    public static string? FindNearbyApk()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        for (int depth = 0; depth < 7 && dir != null; depth++)
        {
            var relDir = Path.Combine(dir.FullName, "android", "release");
            if (Directory.Exists(relDir))
            {
                var apks = Directory.GetFiles(relDir, "PocketPerf-*.apk");
                if (apks.Length > 0) return apks.OrderByDescending(File.GetLastWriteTimeUtc).First();
            }
            var direct = Directory.GetFiles(dir.FullName, "PocketPerf-*.apk");
            if (direct.Length > 0) return direct.OrderByDescending(File.GetLastWriteTimeUtc).First();
            dir = dir.Parent;
        }
        return null;
    }
}
