// SPDX-License-Identifier: GPL-3.0-only
using System.Text.Json.Serialization;

namespace PocketPerf.Desktop.Protocol;

public sealed class CpuClusterInfo
{
    [JsonPropertyName("id")] public int Id { get; set; }
    [JsonPropertyName("name")] public string Name { get; set; } = "";
    [JsonPropertyName("policyPath")] public string PolicyPath { get; set; } = "";
    [JsonPropertyName("cpus")] public List<int> Cpus { get; set; } = new();
    [JsonPropertyName("availableFreqsKhz")] public List<int> AvailableFreqsKhz { get; set; } = new();
    [JsonPropertyName("availableGovernors")] public List<string> AvailableGovernors { get; set; } = new();
}

public sealed class GpuInfo
{
    [JsonPropertyName("available")] public bool Available { get; set; }
    [JsonPropertyName("model")] public string Model { get; set; } = "Unknown";
    [JsonPropertyName("availableFreqsHz")] public List<long> AvailableFreqsHz { get; set; } = new();
    [JsonPropertyName("availableGovernors")] public List<string> AvailableGovernors { get; set; } = new();
    [JsonPropertyName("numPwrlevels")] public int NumPwrlevels { get; set; }
}

public sealed class FanInfo
{
    [JsonPropertyName("available")] public bool Available { get; set; }
    [JsonPropertyName("driver")] public string Driver { get; set; } = "none";
    [JsonPropertyName("maxPwm")] public int MaxPwm { get; set; } = 255;
    [JsonPropertyName("hasRpm")] public bool HasRpm { get; set; }
}

public sealed class DeviceCaps
{
    [JsonPropertyName("model")] public string Model { get; set; } = "Unknown";
    [JsonPropertyName("device")] public string Device { get; set; } = "";
    [JsonPropertyName("brand")] public string Brand { get; set; } = "";
    [JsonPropertyName("soc")] public string Soc { get; set; } = "";
    [JsonPropertyName("androidRelease")] public string AndroidRelease { get; set; } = "";
    [JsonPropertyName("sdkInt")] public int SdkInt { get; set; }
    [JsonPropertyName("backend")] public string Backend { get; set; } = "none";
    [JsonPropertyName("uid")] public int Uid { get; set; } = -1;
    [JsonPropertyName("canControl")] public bool CanControl { get; set; }
    [JsonPropertyName("lanEnabled")] public bool LanEnabled { get; set; }
    [JsonPropertyName("lanIp")] public string LanIp { get; set; } = "";
    [JsonPropertyName("lanPin")] public string LanPin { get; set; } = "";
    [JsonPropertyName("refreshRates")] public List<int> RefreshRates { get; set; } = new();
    [JsonPropertyName("cpuClusters")] public List<CpuClusterInfo> CpuClusters { get; set; } = new();
    [JsonPropertyName("gpu")] public GpuInfo Gpu { get; set; } = new();
    [JsonPropertyName("fan")] public FanInfo Fan { get; set; } = new();
}

public sealed class CpuClusterTelemetry
{
    [JsonPropertyName("id")] public int Id { get; set; }
    [JsonPropertyName("curKhz")] public int CurKhz { get; set; }
    [JsonPropertyName("minKhz")] public int MinKhz { get; set; }
    [JsonPropertyName("maxKhz")] public int MaxKhz { get; set; }
    [JsonPropertyName("gov")] public string Gov { get; set; } = "";
    [JsonPropertyName("loadPct")] public double LoadPct { get; set; }
    [JsonPropertyName("tempC")] public double TempC { get; set; }
    [JsonPropertyName("onlineMask")] public int OnlineMask { get; set; }
}

public sealed class PowerTelemetry
{
    [JsonPropertyName("systemW")] public double SystemW { get; set; }
    [JsonPropertyName("batteryW")] public double BatteryW { get; set; }
    [JsonPropertyName("usbW")] public double UsbW { get; set; }
    [JsonPropertyName("batteryMv")] public int BatteryMv { get; set; }
    [JsonPropertyName("batteryMa")] public int BatteryMa { get; set; }
    [JsonPropertyName("capacityPct")] public int CapacityPct { get; set; }
    [JsonPropertyName("status")] public string Status { get; set; } = "Unknown";
    [JsonPropertyName("estMinutes")] public int EstMinutes { get; set; }
    [JsonPropertyName("source")] public string Source { get; set; } = "battery";
}

public sealed class TempTelemetry
{
    [JsonPropertyName("soc")] public double Soc { get; set; }
    [JsonPropertyName("cpu")] public double Cpu { get; set; }
    [JsonPropertyName("gpu")] public double Gpu { get; set; }
    [JsonPropertyName("battery")] public double Battery { get; set; }
    [JsonPropertyName("skin")] public double Skin { get; set; }
}

public sealed class FanTelemetry
{
    [JsonPropertyName("rpm")] public int Rpm { get; set; }
    [JsonPropertyName("pwm")] public int Pwm { get; set; }
    [JsonPropertyName("pct")] public int Pct { get; set; }
    [JsonPropertyName("mode")] public string Mode { get; set; } = "auto";
}

public sealed class ThermalThrottleInfo
{
    [JsonPropertyName("throttled")] public bool Throttled { get; set; }
    [JsonPropertyName("gpuThermalPwrlevel")] public int GpuThermalPwrlevel { get; set; }
    [JsonPropertyName("gpuCapMhz")] public int GpuCapMhz { get; set; }
    [JsonPropertyName("cpuCoolingLevel")] public int CpuCoolingLevel { get; set; }
    [JsonPropertyName("cpuCoolingMax")] public int CpuCoolingMax { get; set; }
    [JsonPropertyName("thermalEngineRunning")] public bool ThermalEngineRunning { get; set; } = true;
    [JsonPropertyName("summary")] public string Summary { get; set; } = "";
}

public sealed class ThermalControlConfig
{
    [JsonPropertyName("relaxEnabled")] public bool RelaxEnabled { get; set; }
    [JsonPropertyName("safetySocTempC")] public int SafetySocTempC { get; set; } = 95;
    [JsonPropertyName("safetyBatTempC")] public int SafetyBatTempC { get; set; } = 45;
    [JsonPropertyName("cruiseEnabled")] public bool CruiseEnabled { get; set; } = true;
    [JsonPropertyName("cruiseSocTempC")] public int CruiseSocTempC { get; set; } = 88;
    [JsonPropertyName("cruiseMaxPowerW")] public double CruiseMaxPowerW { get; set; } = 17.5;
    [JsonPropertyName("autoRecover")] public bool AutoRecover { get; set; } = true;
    [JsonPropertyName("cruiseStatus")] public string CruiseStatus { get; set; } = "off";
    [JsonPropertyName("safetyTripped")] public bool SafetyTripped { get; set; }
    [JsonPropertyName("safetyMessage")] public string SafetyMessage { get; set; } = "";
}

public sealed class TelemetrySample
{
    [JsonPropertyName("tsMs")] public long TsMs { get; set; }
    [JsonPropertyName("fgPkg")] public string FgPkg { get; set; } = "";
    [JsonPropertyName("fgLayer")] public string FgLayer { get; set; } = "";
    [JsonPropertyName("fps")] public double Fps { get; set; }
    [JsonPropertyName("fps1Low")] public double Fps1Low { get; set; }
    [JsonPropertyName("frameTimeMs")] public double FrameTimeMs { get; set; }
    [JsonPropertyName("frameTimesMs")] public List<double> FrameTimesMs { get; set; } = new();
    [JsonPropertyName("jankCount")] public int JankCount { get; set; }
    [JsonPropertyName("bigJankCount")] public int BigJankCount { get; set; }
    [JsonPropertyName("staticScreen")] public bool StaticScreen { get; set; }
    [JsonPropertyName("refreshHz")] public double RefreshHz { get; set; }
    [JsonPropertyName("cpuTotalPct")] public double CpuTotalPct { get; set; }
    [JsonPropertyName("cpuClusters")] public List<CpuClusterTelemetry> CpuClusters { get; set; } = new();
    [JsonPropertyName("gpuCurMhz")] public int GpuCurMhz { get; set; }
    [JsonPropertyName("gpuMinMhz")] public int GpuMinMhz { get; set; }
    [JsonPropertyName("gpuMaxMhz")] public int GpuMaxMhz { get; set; }
    [JsonPropertyName("gpuLoadPct")] public double GpuLoadPct { get; set; }
    [JsonPropertyName("power")] public PowerTelemetry Power { get; set; } = new();
    [JsonPropertyName("tempsC")] public TempTelemetry TempsC { get; set; } = new();
    [JsonPropertyName("fan")] public FanTelemetry Fan { get; set; } = new();
    [JsonPropertyName("thermalThrottle")] public ThermalThrottleInfo ThermalThrottle { get; set; } = new();
    [JsonPropertyName("ramUsedMb")] public int RamUsedMb { get; set; }
    [JsonPropertyName("ramTotalMb")] public int RamTotalMb { get; set; }
    [JsonPropertyName("autoTdpStatus")] public string AutoTdpStatus { get; set; } = "off";
    [JsonPropertyName("activeProfile")] public string ActiveProfile { get; set; } = "";
    [JsonPropertyName("recording")] public bool Recording { get; set; }
    [JsonPropertyName("recordElapsedSec")] public int RecordElapsedSec { get; set; }
}

public sealed class CpuClusterTarget
{
    [JsonPropertyName("clusterId")] public int ClusterId { get; set; }
    [JsonPropertyName("minKhz")] public int MinKhz { get; set; }
    [JsonPropertyName("maxKhz")] public int MaxKhz { get; set; }
    [JsonPropertyName("governor")] public string Governor { get; set; } = "";
    [JsonPropertyName("onlineMask")] public int OnlineMask { get; set; } = -1;
    [JsonPropertyName("locked")] public bool Locked { get; set; }
}

public sealed class GpuTarget
{
    [JsonPropertyName("minHz")] public long MinHz { get; set; }
    [JsonPropertyName("maxHz")] public long MaxHz { get; set; }
    [JsonPropertyName("governor")] public string Governor { get; set; } = "";
    [JsonPropertyName("locked")] public bool Locked { get; set; }
}

public sealed class FanPoint
{
    [JsonPropertyName("tempC")] public int TempC { get; set; }
    [JsonPropertyName("pct")] public int Pct { get; set; }
}

public sealed class FanConfig
{
    [JsonPropertyName("mode")] public string Mode { get; set; } = "auto";
    [JsonPropertyName("manualPct")] public int ManualPct { get; set; } = 50;
    [JsonPropertyName("maxPct")] public int MaxPct { get; set; } = 100;
    [JsonPropertyName("curve")] public List<FanPoint> Curve { get; set; } = new();
}

public sealed class AutoTdpConfig
{
    [JsonPropertyName("enabled")] public bool Enabled { get; set; }
    [JsonPropertyName("targetFps")] public int TargetFps { get; set; } = 60;
    [JsonPropertyName("aggressiveness")] public string Aggressiveness { get; set; } = "balanced";
    [JsonPropertyName("maxTempC")] public int MaxTempC { get; set; } = 88;
    [JsonPropertyName("maxPowerW")] public double MaxPowerW { get; set; }
}

public sealed class AppProfile
{
    [JsonPropertyName("pkg")] public string Pkg { get; set; } = "";
    [JsonPropertyName("label")] public string Label { get; set; } = "";
    [JsonPropertyName("preset")] public string Preset { get; set; } = "";
    [JsonPropertyName("schedProfile")] public string SchedProfile { get; set; } = "";
    [JsonPropertyName("cpuTargets")] public List<CpuClusterTarget> CpuTargets { get; set; } = new();
    [JsonPropertyName("gpuTarget")] public GpuTarget GpuTarget { get; set; } = new();
    [JsonPropertyName("fan")] public FanConfig Fan { get; set; } = new();
    [JsonPropertyName("autoTdp")] public AutoTdpConfig AutoTdp { get; set; } = new();
    [JsonPropertyName("thermalControl")] public ThermalControlConfig? ThermalControl { get; set; }

    public string SummaryText
    {
        get
        {
            string presetLabel = (Preset ?? "").ToLowerInvariant() switch
            {
                "powersave" => "省电静音",
                "balanced" => "均衡续航",
                "sweetspot" => "长玩推荐 ★",
                "emulator" => "模拟器专调",
                "performance" => "高帧性能",
                "max" => "极速满血",
                "stock" => "恢复原厂",
                _ => GpuTarget.MaxHz > 0 ? $"自定义 (GPU≤{GpuTarget.MaxHz / 1_000_000}MHz)" : "自定义微调"
            };
            var tdp = AutoTdp.Enabled ? $"智能稳帧 {AutoTdp.TargetFps}fps" : "关闭稳帧";
            string fanStr = string.Equals(Fan.Mode, "inherit", StringComparison.OrdinalIgnoreCase)
                ? "风扇:随模式"
                : $"风扇:{Fan.Mode}";
            int tempC = ThermalControl?.CruiseSocTempC ?? AutoTdp.MaxTempC;
            double pwrW = ThermalControl?.CruiseMaxPowerW ?? AutoTdp.MaxPowerW;
            string capStr = tempC > 40 ? $" · {tempC}°C/{(pwrW > 0.1 ? $"{pwrW:0.#}W" : "不限")}" : "";
            return $"{presetLabel}  ·  {tdp}  ·  {fanStr}{capStr}";
        }
    }
}

public sealed class DaemonState
{
    [JsonPropertyName("cpuTargets")] public List<CpuClusterTarget> CpuTargets { get; set; } = new();
    [JsonPropertyName("gpuTarget")] public GpuTarget GpuTarget { get; set; } = new();
    [JsonPropertyName("fan")] public FanConfig Fan { get; set; } = new();
    [JsonPropertyName("autoTdp")] public AutoTdpConfig AutoTdp { get; set; } = new();
    [JsonPropertyName("autoTdpStatus")] public string AutoTdpStatus { get; set; } = "off";
    [JsonPropertyName("thermalControl")] public ThermalControlConfig ThermalControl { get; set; } = new();
    [JsonPropertyName("guardEnabled")] public bool GuardEnabled { get; set; } = true;
    [JsonPropertyName("overrideCount")] public int OverrideCount { get; set; }
    [JsonPropertyName("activePreset")] public string ActivePreset { get; set; } = "custom";
    [JsonPropertyName("schedProfile")] public string SchedProfile { get; set; } = "stock";
    [JsonPropertyName("sampleIntervalMs")] public int SampleIntervalMs { get; set; } = 500;
    [JsonPropertyName("activeProfile")] public string ActiveProfile { get; set; } = "";
    [JsonPropertyName("recording")] public bool Recording { get; set; }
    [JsonPropertyName("recordElapsedSec")] public int RecordElapsedSec { get; set; }
    [JsonPropertyName("lanEnabled")] public bool LanEnabled { get; set; }
    [JsonPropertyName("lanIp")] public string LanIp { get; set; } = "";
    [JsonPropertyName("lanPin")] public string LanPin { get; set; } = "";
    [JsonPropertyName("profiles")] public List<AppProfile> Profiles { get; set; } = new();
}

public sealed class SessionSummary
{
    [JsonPropertyName("id")] public string Id { get; set; } = "";
    [JsonPropertyName("label")] public string Label { get; set; } = "";
    [JsonPropertyName("pkg")] public string Pkg { get; set; } = "";
    [JsonPropertyName("deviceModel")] public string DeviceModel { get; set; } = "";
    [JsonPropertyName("startedAtMs")] public long StartedAtMs { get; set; }
    [JsonPropertyName("durationSec")] public int DurationSec { get; set; }
    [JsonPropertyName("sampleCount")] public int SampleCount { get; set; }
    [JsonPropertyName("avgFps")] public double AvgFps { get; set; }
    [JsonPropertyName("fps1Low")] public double Fps1Low { get; set; }
    [JsonPropertyName("minFps")] public double MinFps { get; set; }
    [JsonPropertyName("maxFps")] public double MaxFps { get; set; }
    [JsonPropertyName("avgFrameTimeMs")] public double AvgFrameTimeMs { get; set; }
    [JsonPropertyName("jankRatePct")] public double JankRatePct { get; set; }
    [JsonPropertyName("totalJanks")] public int TotalJanks { get; set; }
    [JsonPropertyName("avgPowerW")] public double AvgPowerW { get; set; }
    [JsonPropertyName("peakPowerW")] public double PeakPowerW { get; set; }
    [JsonPropertyName("fpsPerWatt")] public double FpsPerWatt { get; set; }
    [JsonPropertyName("avgSocTempC")] public double AvgSocTempC { get; set; }
    [JsonPropertyName("peakSocTempC")] public double PeakSocTempC { get; set; }
    [JsonPropertyName("peakBatTempC")] public double PeakBatTempC { get; set; }

    [JsonIgnore] public string DisplayName => $"{Label}  ({AvgFps:F1} FPS · {AvgPowerW:F2}W · {DurationSec}s)";
}

public sealed class RecordedSession
{
    public SessionSummary Summary { get; set; } = new();
    public List<TelemetrySample> Samples { get; set; } = new();
}

public sealed class PackageItem
{
    [JsonPropertyName("pkg")] public string Pkg { get; set; } = "";
    [JsonPropertyName("label")] public string Label { get; set; } = "";
    public override string ToString() => Label;
}

public sealed class AdbDeviceInfo
{
    public string Serial { get; set; } = "";
    public string Model { get; set; } = "";
    public string Product { get; set; } = "";
    public string State { get; set; } = "";
    public override string ToString() => string.IsNullOrEmpty(Model) ? Serial : $"{Model} ({Serial})";
}

public sealed class LanHandheldInfo
{
    public string Ip { get; set; } = "";
    public int Port { get; set; } = 27183;
    public string Model { get; set; } = "";
    public string Soc { get; set; } = "";
    public string Backend { get; set; } = "";
    public DateTime LastSeenUtc { get; set; } = DateTime.UtcNow;
    public override string ToString() => $"{Model} · {Ip}:{Port} ({Backend})";
}
