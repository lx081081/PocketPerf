// SPDX-License-Identifier: GPL-3.0-only
package com.pocketperf.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Strongly-typed protocol v1 models shared by the PocketPerf daemon and Android client.
 */
public final class Models {

    private Models() {}

    public static final int PROTOCOL_VERSION = 1;
    public static final String DAEMON_VERSION = "0.0.3";
    public static final int DEFAULT_PORT = 27183;
    public static final int DISCOVERY_UDP_PORT = 27184;

    public static final class CpuClusterInfo {
        public int id;
        public String name = "";
        public String policyPath = "";
        public List<Integer> cpus = new ArrayList<>();
        public List<Integer> availableFreqsKhz = new ArrayList<>();
        public List<String> availableGovernors = new ArrayList<>();

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("id", id);
            m.put("name", name);
            m.put("policyPath", policyPath);
            m.put("cpus", cpus);
            m.put("availableFreqsKhz", availableFreqsKhz);
            m.put("availableGovernors", availableGovernors);
            return m;
        }

        public static CpuClusterInfo fromMap(Map<String, Object> m) {
            CpuClusterInfo c = new CpuClusterInfo();
            if (m == null) return c;
            c.id = JsonUtil.numInt(m, "id", 0);
            c.name = JsonUtil.str(m, "name", "");
            c.policyPath = JsonUtil.str(m, "policyPath", "");
            c.cpus = toIntList(JsonUtil.list(m, "cpus"));
            c.availableFreqsKhz = toIntList(JsonUtil.list(m, "availableFreqsKhz"));
            c.availableGovernors = toStrList(JsonUtil.list(m, "availableGovernors"));
            return c;
        }
    }

    public static final class GpuInfo {
        public boolean available;
        public String model = "Unknown";
        public List<Long> availableFreqsHz = new ArrayList<>();
        public List<String> availableGovernors = new ArrayList<>();
        public int numPwrlevels;

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("available", available);
            m.put("model", model);
            m.put("availableFreqsHz", availableFreqsHz);
            m.put("availableGovernors", availableGovernors);
            m.put("numPwrlevels", numPwrlevels);
            return m;
        }

        public static GpuInfo fromMap(Map<String, Object> m) {
            GpuInfo g = new GpuInfo();
            if (m == null) return g;
            g.available = JsonUtil.bool(m, "available", false);
            g.model = JsonUtil.str(m, "model", "Unknown");
            g.availableFreqsHz = toLongList(JsonUtil.list(m, "availableFreqsHz"));
            g.availableGovernors = toStrList(JsonUtil.list(m, "availableGovernors"));
            g.numPwrlevels = JsonUtil.numInt(m, "numPwrlevels", 0);
            return g;
        }
    }

    public static final class FanInfo {
        public boolean available;
        public String driver = "none";
        public int maxPwm = 255;
        public boolean hasRpm;

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("available", available);
            m.put("driver", driver);
            m.put("maxPwm", maxPwm);
            m.put("hasRpm", hasRpm);
            return m;
        }

        public static FanInfo fromMap(Map<String, Object> m) {
            FanInfo f = new FanInfo();
            if (m == null) return f;
            f.available = JsonUtil.bool(m, "available", false);
            f.driver = JsonUtil.str(m, "driver", "none");
            f.maxPwm = JsonUtil.numInt(m, "maxPwm", 255);
            f.hasRpm = JsonUtil.bool(m, "hasRpm", false);
            return f;
        }
    }

    public static final class DeviceCaps {
        public String model = "Unknown";
        public String device = "";
        public String brand = "";
        public String soc = "";
        public String androidRelease = "";
        public int sdkInt;
        public String daemonVersion = "";
        public String backend = "none";
        public int uid = -1;
        public boolean canControl;
        public boolean lanEnabled;
        public String lanIp = "";
        public String lanPin = "";
        public List<Integer> refreshRates = new ArrayList<>();
        public List<CpuClusterInfo> cpuClusters = new ArrayList<>();
        public GpuInfo gpu = new GpuInfo();
        public FanInfo fan = new FanInfo();

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("model", model);
            m.put("device", device);
            m.put("brand", brand);
            m.put("soc", soc);
            m.put("androidRelease", androidRelease);
            m.put("sdkInt", sdkInt);
            m.put("daemonVersion", daemonVersion);
            m.put("backend", backend);
            m.put("uid", uid);
            m.put("canControl", canControl);
            m.put("lanEnabled", lanEnabled);
            m.put("lanIp", lanIp);
            m.put("lanPin", lanPin);
            m.put("refreshRates", refreshRates);
            List<Object> cl = new ArrayList<>();
            for (CpuClusterInfo c : cpuClusters) cl.add(c.toMap());
            m.put("cpuClusters", cl);
            m.put("gpu", gpu.toMap());
            m.put("fan", fan.toMap());
            return m;
        }

        public static DeviceCaps fromMap(Map<String, Object> m) {
            DeviceCaps d = new DeviceCaps();
            if (m == null) return d;
            d.model = JsonUtil.str(m, "model", "Unknown");
            d.device = JsonUtil.str(m, "device", "");
            d.brand = JsonUtil.str(m, "brand", "");
            d.soc = JsonUtil.str(m, "soc", "");
            d.androidRelease = JsonUtil.str(m, "androidRelease", "");
            d.sdkInt = JsonUtil.numInt(m, "sdkInt", 0);
            d.daemonVersion = JsonUtil.str(m, "daemonVersion", "");
            d.backend = JsonUtil.str(m, "backend", "none");
            d.uid = JsonUtil.numInt(m, "uid", -1);
            d.canControl = JsonUtil.bool(m, "canControl", false);
            d.lanEnabled = JsonUtil.bool(m, "lanEnabled", false);
            d.lanIp = JsonUtil.str(m, "lanIp", "");
            d.lanPin = JsonUtil.str(m, "lanPin", "");
            d.refreshRates = toIntList(JsonUtil.list(m, "refreshRates"));
            List<Object> cl = JsonUtil.list(m, "cpuClusters");
            if (cl != null) {
                for (Object item : cl) {
                    if (item instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> cm = (Map<String, Object>) item;
                        d.cpuClusters.add(CpuClusterInfo.fromMap(cm));
                    }
                }
            }
            d.gpu = GpuInfo.fromMap(JsonUtil.map(m, "gpu"));
            d.fan = FanInfo.fromMap(JsonUtil.map(m, "fan"));
            return d;
        }
    }

    public static final class CpuClusterTelemetry {
        public int id;
        public int curKhz;
        public int minKhz;
        public int maxKhz;
        public String gov = "";
        public double loadPct;
        public double tempC;
        public int onlineMask;

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("id", id);
            m.put("curKhz", curKhz);
            m.put("minKhz", minKhz);
            m.put("maxKhz", maxKhz);
            m.put("gov", gov);
            m.put("loadPct", loadPct);
            m.put("tempC", tempC);
            m.put("onlineMask", onlineMask);
            return m;
        }

        public static CpuClusterTelemetry fromMap(Map<String, Object> m) {
            CpuClusterTelemetry t = new CpuClusterTelemetry();
            if (m == null) return t;
            t.id = JsonUtil.numInt(m, "id", 0);
            t.curKhz = JsonUtil.numInt(m, "curKhz", 0);
            t.minKhz = JsonUtil.numInt(m, "minKhz", 0);
            t.maxKhz = JsonUtil.numInt(m, "maxKhz", 0);
            t.gov = JsonUtil.str(m, "gov", "");
            t.loadPct = JsonUtil.numDouble(m, "loadPct", 0.0);
            t.tempC = JsonUtil.numDouble(m, "tempC", 0.0);
            t.onlineMask = JsonUtil.numInt(m, "onlineMask", 0);
            return t;
        }
    }

    public static final class PowerTelemetry {
        public double systemW;
        public double batteryW;
        public double usbW;
        public int batteryMv;
        public int batteryMa;
        public int capacityPct;
        public String status = "Unknown";
        public int estMinutes;
        public String source = "battery";

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("systemW", systemW);
            m.put("batteryW", batteryW);
            m.put("usbW", usbW);
            m.put("batteryMv", batteryMv);
            m.put("batteryMa", batteryMa);
            m.put("capacityPct", capacityPct);
            m.put("status", status);
            m.put("estMinutes", estMinutes);
            m.put("source", source);
            return m;
        }

        public static PowerTelemetry fromMap(Map<String, Object> m) {
            PowerTelemetry p = new PowerTelemetry();
            if (m == null) return p;
            p.systemW = JsonUtil.numDouble(m, "systemW", 0);
            p.batteryW = JsonUtil.numDouble(m, "batteryW", 0);
            p.usbW = JsonUtil.numDouble(m, "usbW", 0);
            p.batteryMv = JsonUtil.numInt(m, "batteryMv", 0);
            p.batteryMa = JsonUtil.numInt(m, "batteryMa", 0);
            p.capacityPct = JsonUtil.numInt(m, "capacityPct", 0);
            p.status = JsonUtil.str(m, "status", "Unknown");
            p.estMinutes = JsonUtil.numInt(m, "estMinutes", 0);
            p.source = JsonUtil.str(m, "source", "battery");
            return p;
        }
    }

    public static final class TempTelemetry {
        public double soc;
        public double cpu;
        public double gpu;
        public double battery;
        public double skin;

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("soc", soc);
            m.put("cpu", cpu);
            m.put("gpu", gpu);
            m.put("battery", battery);
            m.put("skin", skin);
            return m;
        }

        public static TempTelemetry fromMap(Map<String, Object> m) {
            TempTelemetry t = new TempTelemetry();
            if (m == null) return t;
            t.soc = JsonUtil.numDouble(m, "soc", 0);
            t.cpu = JsonUtil.numDouble(m, "cpu", 0);
            t.gpu = JsonUtil.numDouble(m, "gpu", 0);
            t.battery = JsonUtil.numDouble(m, "battery", 0);
            t.skin = JsonUtil.numDouble(m, "skin", 0);
            return t;
        }
    }

    public static final class FanTelemetry {
        public int rpm;
        public int pwm;
        public int pct;
        public String mode = "auto";

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("rpm", rpm);
            m.put("pwm", pwm);
            m.put("pct", pct);
            m.put("mode", mode);
            return m;
        }

        public static FanTelemetry fromMap(Map<String, Object> m) {
            FanTelemetry f = new FanTelemetry();
            if (m == null) return f;
            f.rpm = JsonUtil.numInt(m, "rpm", 0);
            f.pwm = JsonUtil.numInt(m, "pwm", 0);
            f.pct = JsonUtil.numInt(m, "pct", 0);
            f.mode = JsonUtil.str(m, "mode", "auto");
            return f;
        }
    }

    public static final class ThermalThrottleInfo {
        public boolean throttled;
        public int gpuThermalPwrlevel;
        public int gpuCapMhz;
        public int cpuCoolingLevel;
        public int cpuCoolingMax;
        public boolean thermalEngineRunning = true;
        public String summary = "";

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("throttled", throttled);
            m.put("gpuThermalPwrlevel", gpuThermalPwrlevel);
            m.put("gpuCapMhz", gpuCapMhz);
            m.put("cpuCoolingLevel", cpuCoolingLevel);
            m.put("cpuCoolingMax", cpuCoolingMax);
            m.put("thermalEngineRunning", thermalEngineRunning);
            m.put("summary", summary);
            return m;
        }

        public static ThermalThrottleInfo fromMap(Map<String, Object> m) {
            ThermalThrottleInfo t = new ThermalThrottleInfo();
            if (m == null) return t;
            t.throttled = JsonUtil.bool(m, "throttled", false);
            t.gpuThermalPwrlevel = JsonUtil.numInt(m, "gpuThermalPwrlevel", 0);
            t.gpuCapMhz = JsonUtil.numInt(m, "gpuCapMhz", 0);
            t.cpuCoolingLevel = JsonUtil.numInt(m, "cpuCoolingLevel", 0);
            t.cpuCoolingMax = JsonUtil.numInt(m, "cpuCoolingMax", 0);
            t.thermalEngineRunning = JsonUtil.bool(m, "thermalEngineRunning", true);
            t.summary = JsonUtil.str(m, "summary", "");
            return t;
        }
    }

    public static final class ThermalControlConfig {
        public boolean relaxEnabled;
        public int safetySocTempC = 95;
        public int safetyBatTempC = 45;
        public boolean cruiseEnabled = true;
        public int cruiseSocTempC = 88;
        public double cruiseMaxPowerW = 17.5; // 0 = unlimited
        public boolean autoRecover = true;
        public String cruiseStatus = "off"; // off | cruising | trimming_cpu | trimming_gpu | recovering | waiting_cool
        public boolean safetyTripped;
        public String safetyMessage = "";

        public ThermalControlConfig copy() {
            ThermalControlConfig c = new ThermalControlConfig();
            c.relaxEnabled = relaxEnabled;
            c.safetySocTempC = safetySocTempC;
            c.safetyBatTempC = safetyBatTempC;
            c.cruiseEnabled = cruiseEnabled;
            c.cruiseSocTempC = cruiseSocTempC;
            c.cruiseMaxPowerW = cruiseMaxPowerW;
            c.autoRecover = autoRecover;
            c.cruiseStatus = cruiseStatus;
            c.safetyTripped = safetyTripped;
            c.safetyMessage = safetyMessage;
            return c;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("relaxEnabled", relaxEnabled);
            m.put("safetySocTempC", safetySocTempC);
            m.put("safetyBatTempC", safetyBatTempC);
            m.put("cruiseEnabled", cruiseEnabled);
            m.put("cruiseSocTempC", cruiseSocTempC);
            m.put("cruiseMaxPowerW", cruiseMaxPowerW);
            m.put("autoRecover", autoRecover);
            m.put("cruiseStatus", cruiseStatus);
            m.put("safetyTripped", safetyTripped);
            m.put("safetyMessage", safetyMessage);
            return m;
        }

        public static ThermalControlConfig fromMap(Map<String, Object> m) {
            ThermalControlConfig c = new ThermalControlConfig();
            if (m == null) return c;
            c.relaxEnabled = JsonUtil.bool(m, "relaxEnabled", false);
            c.safetySocTempC = clamp(JsonUtil.numInt(m, "safetySocTempC", 95), 75, 98);
            c.safetyBatTempC = clamp(JsonUtil.numInt(m, "safetyBatTempC", 45), 40, 48);
            c.cruiseEnabled = JsonUtil.bool(m, "cruiseEnabled", true);
            c.cruiseSocTempC = clamp(JsonUtil.numInt(m, "cruiseSocTempC", 88), 55, 94);
            c.cruiseMaxPowerW = clamp(JsonUtil.numDouble(m, "cruiseMaxPowerW", 17.5), 0.0, 35.0);
            c.autoRecover = JsonUtil.bool(m, "autoRecover", true);
            c.cruiseStatus = JsonUtil.str(m, "cruiseStatus", "off");
            c.safetyTripped = JsonUtil.bool(m, "safetyTripped", false);
            c.safetyMessage = JsonUtil.str(m, "safetyMessage", "");
            return c;
        }
    }

    public static final class TelemetrySample {
        public long tsMs;
        public transient long sampledMonoNs;
        public String fgPkg = "";
        public String fgLayer = "";
        public double fps;
        public double fps1Low;
        public double frameTimeMs;
        public List<Double> frameTimesMs = new ArrayList<>();
        public int jankCount;
        public int bigJankCount;
        public boolean staticScreen;
        public double refreshHz;
        public double cpuTotalPct;
        public List<CpuClusterTelemetry> cpuClusters = new ArrayList<>();
        public int gpuCurMhz;
        public int gpuMinMhz;
        public int gpuMaxMhz;
        public double gpuLoadPct;
        public PowerTelemetry power = new PowerTelemetry();
        public TempTelemetry tempsC = new TempTelemetry();
        public FanTelemetry fan = new FanTelemetry();
        public ThermalThrottleInfo thermalThrottle = new ThermalThrottleInfo();
        public int ramUsedMb;
        public int ramTotalMb;
        public String autoTdpStatus = "off";
        public String activeProfile = "";
        public boolean recording;
        public int recordElapsedSec;

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("type", "telemetry");
            m.put("tsMs", tsMs);
            m.put("fgPkg", fgPkg);
            m.put("fgLayer", fgLayer);
            m.put("fps", fps);
            m.put("fps1Low", fps1Low);
            m.put("frameTimeMs", frameTimeMs);
            m.put("frameTimesMs", frameTimesMs);
            m.put("jankCount", jankCount);
            m.put("bigJankCount", bigJankCount);
            m.put("staticScreen", staticScreen);
            m.put("refreshHz", refreshHz);
            m.put("cpuTotalPct", cpuTotalPct);
            List<Object> cl = new ArrayList<>();
            for (CpuClusterTelemetry c : cpuClusters) cl.add(c.toMap());
            m.put("cpuClusters", cl);
            m.put("gpuCurMhz", gpuCurMhz);
            m.put("gpuMinMhz", gpuMinMhz);
            m.put("gpuMaxMhz", gpuMaxMhz);
            m.put("gpuLoadPct", gpuLoadPct);
            m.put("power", power.toMap());
            m.put("tempsC", tempsC.toMap());
            m.put("fan", fan.toMap());
            m.put("thermalThrottle", thermalThrottle.toMap());
            m.put("ramUsedMb", ramUsedMb);
            m.put("ramTotalMb", ramTotalMb);
            m.put("autoTdpStatus", autoTdpStatus);
            m.put("activeProfile", activeProfile);
            m.put("recording", recording);
            m.put("recordElapsedSec", recordElapsedSec);
            return m;
        }

        public static TelemetrySample fromMap(Map<String, Object> m) {
            TelemetrySample s = new TelemetrySample();
            if (m == null) return s;
            s.tsMs = JsonUtil.numLong(m, "tsMs", 0);
            s.fgPkg = JsonUtil.str(m, "fgPkg", "");
            s.fgLayer = JsonUtil.str(m, "fgLayer", "");
            s.fps = JsonUtil.numDouble(m, "fps", 0);
            s.fps1Low = JsonUtil.numDouble(m, "fps1Low", 0);
            s.frameTimeMs = JsonUtil.numDouble(m, "frameTimeMs", 0);
            s.frameTimesMs = toDoubleList(JsonUtil.list(m, "frameTimesMs"));
            s.jankCount = JsonUtil.numInt(m, "jankCount", 0);
            s.bigJankCount = JsonUtil.numInt(m, "bigJankCount", 0);
            s.staticScreen = JsonUtil.bool(m, "staticScreen", false);
            s.refreshHz = JsonUtil.numDouble(m, "refreshHz", 60);
            s.cpuTotalPct = JsonUtil.numDouble(m, "cpuTotalPct", 0);
            List<Object> cl = JsonUtil.list(m, "cpuClusters");
            if (cl != null) {
                for (Object o : cl) {
                    if (o instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> cm = (Map<String, Object>) o;
                        s.cpuClusters.add(CpuClusterTelemetry.fromMap(cm));
                    }
                }
            }
            s.gpuCurMhz = JsonUtil.numInt(m, "gpuCurMhz", 0);
            s.gpuMinMhz = JsonUtil.numInt(m, "gpuMinMhz", 0);
            s.gpuMaxMhz = JsonUtil.numInt(m, "gpuMaxMhz", 0);
            s.gpuLoadPct = JsonUtil.numDouble(m, "gpuLoadPct", 0);
            s.power = PowerTelemetry.fromMap(JsonUtil.map(m, "power"));
            s.tempsC = TempTelemetry.fromMap(JsonUtil.map(m, "tempsC"));
            s.fan = FanTelemetry.fromMap(JsonUtil.map(m, "fan"));
            s.thermalThrottle = ThermalThrottleInfo.fromMap(JsonUtil.map(m, "thermalThrottle"));
            s.ramUsedMb = JsonUtil.numInt(m, "ramUsedMb", 0);
            s.ramTotalMb = JsonUtil.numInt(m, "ramTotalMb", 0);
            s.autoTdpStatus = JsonUtil.str(m, "autoTdpStatus", "off");
            s.activeProfile = JsonUtil.str(m, "activeProfile", "");
            s.recording = JsonUtil.bool(m, "recording", false);
            s.recordElapsedSec = JsonUtil.numInt(m, "recordElapsedSec", 0);
            return s;
        }
    }

    public static final class CpuClusterTarget {
        public int clusterId;
        public int minKhz;
        public int maxKhz;
        public String governor = "";
        public int onlineMask = -1; // -1 = untouched
        public boolean locked;

        public CpuClusterTarget copy() {
            CpuClusterTarget c = new CpuClusterTarget();
            c.clusterId = clusterId;
            c.minKhz = minKhz;
            c.maxKhz = maxKhz;
            c.governor = governor;
            c.onlineMask = onlineMask;
            c.locked = locked;
            return c;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("clusterId", clusterId);
            m.put("minKhz", minKhz);
            m.put("maxKhz", maxKhz);
            m.put("governor", governor);
            m.put("onlineMask", onlineMask);
            m.put("locked", locked);
            return m;
        }

        public static CpuClusterTarget fromMap(Map<String, Object> m) {
            CpuClusterTarget c = new CpuClusterTarget();
            if (m == null) return c;
            c.clusterId = JsonUtil.numInt(m, "clusterId", 0);
            c.minKhz = JsonUtil.numInt(m, "minKhz", 0);
            c.maxKhz = JsonUtil.numInt(m, "maxKhz", 0);
            c.governor = JsonUtil.str(m, "governor", "");
            c.onlineMask = JsonUtil.numInt(m, "onlineMask", -1);
            c.locked = JsonUtil.bool(m, "locked", false);
            return c;
        }
    }

    public static final class GpuTarget {
        public long minHz;
        public long maxHz;
        public String governor = "";
        public boolean locked;

        public GpuTarget copy() {
            GpuTarget g = new GpuTarget();
            g.minHz = minHz;
            g.maxHz = maxHz;
            g.governor = governor;
            g.locked = locked;
            return g;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("minHz", minHz);
            m.put("maxHz", maxHz);
            m.put("governor", governor);
            m.put("locked", locked);
            return m;
        }

        public static GpuTarget fromMap(Map<String, Object> m) {
            GpuTarget g = new GpuTarget();
            if (m == null) return g;
            g.minHz = JsonUtil.numLong(m, "minHz", 0);
            g.maxHz = JsonUtil.numLong(m, "maxHz", 0);
            g.governor = JsonUtil.str(m, "governor", "");
            g.locked = JsonUtil.bool(m, "locked", false);
            return g;
        }
    }

    public static final class FanPoint {
        public int tempC;
        public int pct;

        public FanPoint() {}

        public FanPoint(int tempC, int pct) {
            this.tempC = tempC;
            this.pct = pct;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("tempC", tempC);
            m.put("pct", pct);
            return m;
        }

        public static FanPoint fromMap(Map<String, Object> m) {
            return new FanPoint(
                    JsonUtil.numInt(m, "tempC", 40),
                    JsonUtil.numInt(m, "pct", 30));
        }
    }

    public static final class FanConfig {
        public String mode = "auto"; // auto | manual | curve
        public int manualPct = 50;
        public int maxPct = 100; // user ceiling (20..100%) applied across curve & manual modes
        public List<FanPoint> curve = defaultBalancedCurve();

        public static List<FanPoint> defaultBalancedCurve() {
            List<FanPoint> list = new ArrayList<>();
            list.add(new FanPoint(44, 0));
            list.add(new FanPoint(55, 22));
            list.add(new FanPoint(66, 38));
            list.add(new FanPoint(76, 55));
            list.add(new FanPoint(86, 74));
            return list;
        }

        public static List<FanPoint> defaultQuietCurve() {
            List<FanPoint> list = new ArrayList<>();
            list.add(new FanPoint(48, 0));
            list.add(new FanPoint(58, 16));
            list.add(new FanPoint(68, 28));
            list.add(new FanPoint(78, 42));
            list.add(new FanPoint(88, 58));
            return list;
        }

        public static List<FanPoint> defaultPerformanceCurve() {
            List<FanPoint> list = new ArrayList<>();
            list.add(new FanPoint(42, 12));
            list.add(new FanPoint(52, 32));
            list.add(new FanPoint(64, 52));
            list.add(new FanPoint(74, 72));
            list.add(new FanPoint(84, 92));
            return list;
        }

        public static boolean curvesEqual(List<FanPoint> a, List<FanPoint> b) {
            if (a == null || b == null || a.size() != b.size()) return false;
            for (int i = 0; i < a.size(); i++) {
                FanPoint pa = a.get(i);
                FanPoint pb = b.get(i);
                if (pa.tempC != pb.tempC || pa.pct != pb.pct) return false;
            }
            return true;
        }

        /**
         * Combines SoC temp and board/skin temp into an effective curve input so active cooling ramps up
         * gently once chassis skin genuinely warms above 38C without spinning loudly at idle.
         */
        public static double computeEffectiveFanTemp(double socTempC, double skinTempC) {
            double eff = socTempC;
            if (skinTempC > 38.0 && skinTempC < 100.0) {
                double skinEquiv = 45.0 + (skinTempC - 38.0) * 2.5;
                if (skinEquiv > eff) eff = skinEquiv;
            }
            return eff;
        }

        public FanConfig copy() {
            FanConfig f = new FanConfig();
            f.mode = mode;
            f.manualPct = manualPct;
            f.maxPct = clamp(maxPct, 20, 100);
            f.curve = new ArrayList<>();
            for (FanPoint p : curve) f.curve.add(new FanPoint(p.tempC, p.pct));
            return f;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("mode", mode);
            m.put("manualPct", manualPct);
            m.put("maxPct", clamp(maxPct, 20, 100));
            List<Object> pts = new ArrayList<>();
            for (FanPoint p : curve) pts.add(p.toMap());
            m.put("curve", pts);
            return m;
        }

        public static FanConfig fromMap(Map<String, Object> m) {
            FanConfig f = new FanConfig();
            if (m == null) return f;
            f.mode = JsonUtil.str(m, "mode", "auto");
            f.manualPct = clamp(JsonUtil.numInt(m, "manualPct", 50), 0, 100);
            f.maxPct = clamp(JsonUtil.numInt(m, "maxPct", 100), 20, 100);
            List<Object> pts = JsonUtil.list(m, "curve");
            if (pts != null && !pts.isEmpty()) {
                f.curve = new ArrayList<>();
                for (Object o : pts) {
                    if (o instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> pm = (Map<String, Object>) o;
                        f.curve.add(FanPoint.fromMap(pm));
                    }
                }
            }
            return f;
        }
    }

    public static final class AutoTdpConfig {
        public boolean enabled;
        public int targetFps = 60;
        public String aggressiveness = "balanced"; // efficient | balanced | smooth
        public int maxTempC = 88;
        public double maxPowerW = 0.0; // 0 = unlimited

        public AutoTdpConfig copy() {
            AutoTdpConfig a = new AutoTdpConfig();
            a.enabled = enabled;
            a.targetFps = targetFps;
            a.aggressiveness = aggressiveness;
            a.maxTempC = maxTempC;
            a.maxPowerW = maxPowerW;
            return a;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("enabled", enabled);
            m.put("targetFps", targetFps);
            m.put("aggressiveness", aggressiveness);
            m.put("maxTempC", maxTempC);
            m.put("maxPowerW", maxPowerW);
            return m;
        }

        public static AutoTdpConfig fromMap(Map<String, Object> m) {
            AutoTdpConfig a = new AutoTdpConfig();
            if (m == null) return a;
            a.enabled = JsonUtil.bool(m, "enabled", false);
            a.targetFps = JsonUtil.numInt(m, "targetFps", 60);
            a.aggressiveness = JsonUtil.str(m, "aggressiveness", "balanced");
            a.maxTempC = clamp(JsonUtil.numInt(m, "maxTempC", 88), 55, 94);
            a.maxPowerW = clamp(JsonUtil.numDouble(m, "maxPowerW", 0.0), 0.0, 35.0);
            return a;
        }
    }

    public static final class AppProfile {
        public String pkg = "";
        public String label = "";
        public String preset = ""; // "" / "custom" | powersave | balanced | sweetspot | emulator | performance | max | stock
        public String schedProfile = ""; // "" = follow preset/global | stock | prime_balanced | prime_aggressive
        public List<CpuClusterTarget> cpuTargets = new ArrayList<>();
        public GpuTarget gpuTarget = new GpuTarget();
        public FanConfig fan = new FanConfig(); // mode "inherit" = follow preset fan curve
        public AutoTdpConfig autoTdp = new AutoTdpConfig();
        public ThermalControlConfig thermalControl = null; // optional per-game thermal override

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("pkg", pkg);
            m.put("label", label);
            if (preset != null && !preset.isEmpty()) m.put("preset", preset);
            if (schedProfile != null && !schedProfile.isEmpty()) m.put("schedProfile", schedProfile);
            List<Object> cl = new ArrayList<>();
            for (CpuClusterTarget c : cpuTargets) cl.add(c.toMap());
            m.put("cpuTargets", cl);
            m.put("gpuTarget", gpuTarget.toMap());
            m.put("fan", fan.toMap());
            m.put("autoTdp", autoTdp.toMap());
            if (thermalControl != null) m.put("thermalControl", thermalControl.toMap());
            return m;
        }

        public static AppProfile fromMap(Map<String, Object> m) {
            AppProfile p = new AppProfile();
            if (m == null) return p;
            p.pkg = JsonUtil.str(m, "pkg", "");
            p.label = JsonUtil.str(m, "label", p.pkg);
            p.preset = JsonUtil.str(m, "preset", "");
            p.schedProfile = JsonUtil.str(m, "schedProfile", "");
            List<Object> cl = JsonUtil.list(m, "cpuTargets");
            if (cl != null) {
                for (Object o : cl) {
                    if (o instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> cm = (Map<String, Object>) o;
                        p.cpuTargets.add(CpuClusterTarget.fromMap(cm));
                    }
                }
            }
            p.gpuTarget = GpuTarget.fromMap(JsonUtil.map(m, "gpuTarget"));
            Map<String, Object> fanMap = JsonUtil.map(m, "fan");
            if (fanMap != null) {
                p.fan = FanConfig.fromMap(fanMap);
            } else {
                p.fan = new FanConfig();
                p.fan.mode = "inherit";
            }
            p.autoTdp = AutoTdpConfig.fromMap(JsonUtil.map(m, "autoTdp"));
            Map<String, Object> tcMap = JsonUtil.map(m, "thermalControl");
            if (tcMap != null) {
                p.thermalControl = ThermalControlConfig.fromMap(tcMap);
            }
            return p;
        }
    }

    public static final class SessionSummary {
        public String id = "";
        public String label = "";
        public String pkg = "";
        public String deviceModel = "";
        public long startedAtMs;
        public int durationSec;
        public int sampleCount;
        public double avgFps;
        public double fps1Low;
        public double minFps;
        public double maxFps;
        public double avgFrameTimeMs;
        public double jankRatePct;
        public int totalJanks;
        public double avgPowerW;
        public double peakPowerW;
        public double fpsPerWatt;
        public double avgSocTempC;
        public double peakSocTempC;
        public double peakBatTempC;

        public Map<String, Object> toMap() {
            Map<String, Object> m = JsonUtil.obj();
            m.put("id", id);
            m.put("label", label);
            m.put("pkg", pkg);
            m.put("deviceModel", deviceModel);
            m.put("startedAtMs", startedAtMs);
            m.put("durationSec", durationSec);
            m.put("sampleCount", sampleCount);
            m.put("avgFps", avgFps);
            m.put("fps1Low", fps1Low);
            m.put("minFps", minFps);
            m.put("maxFps", maxFps);
            m.put("avgFrameTimeMs", avgFrameTimeMs);
            m.put("jankRatePct", jankRatePct);
            m.put("totalJanks", totalJanks);
            m.put("avgPowerW", avgPowerW);
            m.put("peakPowerW", peakPowerW);
            m.put("fpsPerWatt", fpsPerWatt);
            m.put("avgSocTempC", avgSocTempC);
            m.put("peakSocTempC", peakSocTempC);
            m.put("peakBatTempC", peakBatTempC);
            return m;
        }

        public static SessionSummary fromMap(Map<String, Object> m) {
            SessionSummary s = new SessionSummary();
            if (m == null) return s;
            s.id = JsonUtil.str(m, "id", "");
            s.label = JsonUtil.str(m, "label", "");
            s.pkg = JsonUtil.str(m, "pkg", "");
            s.deviceModel = JsonUtil.str(m, "deviceModel", "");
            s.startedAtMs = JsonUtil.numLong(m, "startedAtMs", 0);
            s.durationSec = JsonUtil.numInt(m, "durationSec", 0);
            s.sampleCount = JsonUtil.numInt(m, "sampleCount", 0);
            s.avgFps = JsonUtil.numDouble(m, "avgFps", 0);
            s.fps1Low = JsonUtil.numDouble(m, "fps1Low", 0);
            s.minFps = JsonUtil.numDouble(m, "minFps", 0);
            s.maxFps = JsonUtil.numDouble(m, "maxFps", 0);
            s.avgFrameTimeMs = JsonUtil.numDouble(m, "avgFrameTimeMs", 0);
            s.jankRatePct = JsonUtil.numDouble(m, "jankRatePct", 0);
            s.totalJanks = JsonUtil.numInt(m, "totalJanks", 0);
            s.avgPowerW = JsonUtil.numDouble(m, "avgPowerW", 0);
            s.peakPowerW = JsonUtil.numDouble(m, "peakPowerW", 0);
            s.fpsPerWatt = JsonUtil.numDouble(m, "fpsPerWatt", 0);
            s.avgSocTempC = JsonUtil.numDouble(m, "avgSocTempC", 0);
            s.peakSocTempC = JsonUtil.numDouble(m, "peakSocTempC", 0);
            s.peakBatTempC = JsonUtil.numDouble(m, "peakBatTempC", 0);
            return s;
        }
    }

    public static List<Integer> toIntList(List<Object> raw) {
        if (raw == null) return new ArrayList<>();
        List<Integer> out = new ArrayList<>(raw.size());
        for (Object o : raw) {
            if (o instanceof Number) out.add(((Number) o).intValue());
        }
        return out;
    }

    public static List<Long> toLongList(List<Object> raw) {
        if (raw == null) return new ArrayList<>();
        List<Long> out = new ArrayList<>(raw.size());
        for (Object o : raw) {
            if (o instanceof Number) out.add(((Number) o).longValue());
        }
        return out;
    }

    public static List<Double> toDoubleList(List<Object> raw) {
        if (raw == null) return new ArrayList<>();
        List<Double> out = new ArrayList<>(raw.size());
        for (Object o : raw) {
            if (o instanceof Number) out.add(((Number) o).doubleValue());
        }
        return out;
    }

    public static List<String> toStrList(List<Object> raw) {
        if (raw == null) return new ArrayList<>();
        List<String> out = new ArrayList<>(raw.size());
        for (Object o : raw) {
            if (o != null) out.add(String.valueOf(o));
        }
        return out;
    }

    public static int snapToNearestInt(List<Integer> sorted, int target) {
        if (sorted == null || sorted.isEmpty()) return target;
        int best = sorted.get(0);
        int bestDiff = Math.abs(best - target);
        for (int i = 1; i < sorted.size(); i++) {
            int v = sorted.get(i);
            int d = Math.abs(v - target);
            if (d < bestDiff) {
                best = v;
                bestDiff = d;
            }
        }
        return best;
    }

    public static long snapToNearestLong(List<Long> sorted, long target) {
        if (sorted == null || sorted.isEmpty()) return target;
        long best = sorted.get(0);
        long bestDiff = Math.abs(best - target);
        for (int i = 1; i < sorted.size(); i++) {
            long v = sorted.get(i);
            long d = Math.abs(v - target);
            if (d < bestDiff) {
                best = v;
                bestDiff = d;
            }
        }
        return best;
    }

    public static int evaluateFanCurve(List<FanPoint> curve, double tempC) {
        if (curve == null || curve.isEmpty()) return 0;
        List<FanPoint> sorted = new ArrayList<>(curve);
        Collections.sort(sorted, (a, b) -> Integer.compare(a.tempC, b.tempC));
        if (tempC <= sorted.get(0).tempC) {
            return clamp(sorted.get(0).pct, 0, 100);
        }
        FanPoint last = sorted.get(sorted.size() - 1);
        if (tempC >= last.tempC) {
            return clamp(last.pct, 0, 100);
        }
        for (int i = 0; i < sorted.size() - 1; i++) {
            FanPoint a = sorted.get(i);
            FanPoint b = sorted.get(i + 1);
            if (tempC >= a.tempC && tempC <= b.tempC) {
                if (b.tempC == a.tempC) return clamp(b.pct, 0, 100);
                double t = (tempC - a.tempC) / (double) (b.tempC - a.tempC);
                int pct = (int) Math.round(a.pct + t * (b.pct - a.pct));
                return clamp(pct, 0, 100);
            }
        }
        return clamp(last.pct, 0, 100);
    }

    public static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
