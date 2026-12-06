// SPDX-License-Identifier: GPL-3.0-only
using System.Globalization;
using System.IO;
using System.Text;
using System.Text.Json;
using PocketPerf.Desktop.Protocol;

namespace PocketPerf.Desktop.Services;

/// <summary>
/// Manages local cached performance sessions, CSV/JSON export, and summary statistics.
/// </summary>
public sealed class SessionStore
{
    private static readonly JsonSerializerOptions JsonOpts = new()
    {
        WriteIndented = true,
        PropertyNameCaseInsensitive = true
    };

    public string RootDir { get; }

    public SessionStore()
    {
        var baseDir = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        RootDir = Path.Combine(baseDir, "PocketPerf", "Sessions");
        Directory.CreateDirectory(RootDir);
    }

    public void SaveLocal(RecordedSession session)
    {
        if (string.IsNullOrWhiteSpace(session.Summary.Id))
        {
            session.Summary.Id = "pc_" + DateTime.Now.ToString("yyyyMMdd_HHmmss", CultureInfo.InvariantCulture);
        }
        var path = Path.Combine(RootDir, Sanitize(session.Summary.Id) + ".json");
        File.WriteAllText(path, JsonSerializer.Serialize(session, JsonOpts), new UTF8Encoding(false));
    }

    public List<SessionSummary> ListLocalSummaries()
    {
        var list = new List<SessionSummary>();
        if (!Directory.Exists(RootDir)) return list;
        foreach (var file in Directory.GetFiles(RootDir, "*.json").OrderByDescending(f => f))
        {
            try
            {
                var s = JsonSerializer.Deserialize<RecordedSession>(File.ReadAllText(file), JsonOpts);
                if (s?.Summary != null) list.Add(s.Summary);
            }
            catch { }
        }
        return list;
    }

    public RecordedSession? LoadLocal(string sessionId)
    {
        var path = Path.Combine(RootDir, Sanitize(sessionId) + ".json");
        if (!File.Exists(path)) return null;
        try
        {
            return JsonSerializer.Deserialize<RecordedSession>(File.ReadAllText(path), JsonOpts);
        }
        catch { return null; }
    }

    public bool DeleteLocal(string sessionId)
    {
        var path = Path.Combine(RootDir, Sanitize(sessionId) + ".json");
        if (File.Exists(path)) { File.Delete(path); return true; }
        return false;
    }

    public static void ExportCsv(RecordedSession session, string filePath)
    {
        var sb = new StringBuilder();
        sb.AppendLine("ElapsedSec,TimestampMs,ForegroundPkg,FPS,FPS_1PctLow,FrameTimeMs,Janks,SystemW,BatteryW,UsbW,BatteryPct,SocTempC,CpuTempC,GpuTempC,BatTempC,CpuLoadPct,GpuMhz,GpuLoadPct,FanRpm,FanPct,RamUsedMb,AutoTdpStatus");
        long t0 = session.Samples.Count > 0 ? session.Samples[0].TsMs : 0;
        foreach (var s in session.Samples)
        {
            double elapsed = (s.TsMs - t0) / 1000.0;
            sb.AppendFormat(CultureInfo.InvariantCulture,
                "{0:F2},{1},\"{2}\",{3:F1},{4:F1},{5:F2},{6},{7:F2},{8:F2},{9:F2},{10},{11:F1},{12:F1},{13:F1},{14:F1},{15:F1},{16},{17:F1},{18},{19},{20},\"{21}\"\n",
                elapsed, s.TsMs, s.FgPkg, s.Fps, s.Fps1Low, s.FrameTimeMs, s.JankCount,
                s.Power.SystemW, s.Power.BatteryW, s.Power.UsbW, s.Power.CapacityPct,
                s.TempsC.Soc, s.TempsC.Cpu, s.TempsC.Gpu, s.TempsC.Battery,
                s.CpuTotalPct, s.GpuCurMhz, s.GpuLoadPct,
                s.Fan.Rpm, s.Fan.Pct, s.RamUsedMb, s.AutoTdpStatus);
        }
        // UTF-8 with BOM so Chinese/Excel opens cleanly without mojibake
        File.WriteAllText(filePath, sb.ToString(), new UTF8Encoding(true));
    }

    public static void ExportJson(RecordedSession session, string filePath)
    {
        File.WriteAllText(filePath, JsonSerializer.Serialize(session, JsonOpts), new UTF8Encoding(false));
    }

    private static string Sanitize(string name)
    {
        foreach (var c in Path.GetInvalidFileNameChars()) name = name.Replace(c, '_');
        return name;
    }
}
