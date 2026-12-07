// SPDX-License-Identifier: GPL-3.0-only
package com.pocketperf.daemon;

import com.pocketperf.protocol.Models;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/**
 * High-speed, zero-fork in-process sysfs/procfs hardware discovery and telemetry reader.
 * Verified on AYANEO Pocket FIT Elite (SM8750P / Android 16) and designed for Odin 3 / generic Android handhelds.
 */
public final class SysfsReader {

    public static final class FanNode {
        public boolean available;
        public String driver = "none";
        public String pwmPath = "";
        public String enablePath = "";
        public String rpmPath = "";
        public String coolingCurPath = "";
        public int maxPwm = 255;
        public int stockEnableValue = 2; // 2 = automatic kernel/thermal control on standard hwmon pwmfan
        public boolean isCoolingDevice;
    }

    private final Models.DeviceCaps caps = new Models.DeviceCaps();
    private final FanNode fanNode = new FanNode();

    private final List<String> cpuTempPaths = new ArrayList<>();
    private final List<List<String>> clusterTempPaths = new ArrayList<>();
    private final List<String> gpuTempPaths = new ArrayList<>();
    private final List<String> batTempPaths = new ArrayList<>();
    private final List<String> skinTempPaths = new ArrayList<>();
    private String primarySkinTempPath = null;
    private final List<String> cpuCoolingCurPaths = new ArrayList<>();
    private final List<String> gpuCoolingCurPaths = new ArrayList<>();
    private int cpuCoolingMaxState = 15;

    private String usbSupplyDir = null;
    private String batSupplyDir = "/sys/class/power_supply/battery";
    private final List<String> chargePumpDirs = new ArrayList<>();
    private double batCurrentScaleToA = 1e-6; // Linux power_supply ABI: uA
    private double usbCurrentScaleToA = 1e-6; // Linux power_supply ABI: uA
    private boolean batPositiveMeansCharging = true; // Linux ABI: + = charging, - = discharging
    private boolean batPolarityLocked = false;
    private boolean prevUsbOnline = false;
    private double emaUsbW = -1.0;
    private double emaBatSignedW = 0.0;
    private double lastGoodSysW = 0.0;

    // Previous /proc/stat totals for delta CPU utilization
    private final Map<String, long[]> prevCpuStat = new HashMap<>();
    private double smoothedDischargeMa = 0.0;
    private List<Long> kgslDescFreqs = new ArrayList<>();

    public void discover(String backend, int uid, boolean canControl) {
        caps.backend = backend;
        caps.uid = uid;
        caps.canControl = canControl;
        caps.model = readProp("ro.product.model", "Android Handheld");
        caps.device = readProp("ro.product.device", "");
        caps.brand = readProp("ro.product.brand", "");
        caps.soc = readProp("ro.soc.model", readProp("ro.board.platform", "Unknown"));
        caps.androidRelease = readProp("ro.build.version.release", "");
        caps.sdkInt = parseIntSafe(readProp("ro.build.version.sdk", "0"), 0);
        caps.lanIp = detectLanIp();

        discoverCpuClusters();
        discoverGpu();
        discoverFan();
        discoverPowerSupplies();
        discoverThermalZones();
        discoverCoolingDevices();
        discoverRefreshRates();
        // Prime CPU stat baseline
        readProcStatDeltas();
    }

    public Models.DeviceCaps getCaps() {
        return caps;
    }

    public FanNode getFanNode() {
        return fanNode;
    }

    public List<Long> getKgslDescFreqs() {
        return kgslDescFreqs;
    }

    public List<String> getCpuCoolingCurPaths() {
        return cpuCoolingCurPaths;
    }

    public List<String> getGpuCoolingCurPaths() {
        return gpuCoolingCurPaths;
    }

    public void refreshLanIp() {
        caps.lanIp = detectLanIp();
    }

    private void discoverCpuClusters() {
        caps.cpuClusters.clear();
        File cpufreqDir = new File("/sys/devices/system/cpu/cpufreq");
        File[] children = cpufreqDir.listFiles();
        if (children == null) return;

        List<File> policies = new ArrayList<>();
        for (File f : children) {
            if (f.isDirectory() && f.getName().startsWith("policy")) {
                policies.add(f);
            }
        }
        Collections.sort(policies, (a, b) -> Integer.compare(
                parseTrailingInt(a.getName()), parseTrailingInt(b.getName())));

        for (int idx = 0; idx < policies.size(); idx++) {
            File p = policies.get(idx);
            Models.CpuClusterInfo ci = new Models.CpuClusterInfo();
            ci.id = idx;
            ci.policyPath = p.getAbsolutePath();

            String cpusRaw = readSmallFile(new File(p, "affected_cpus").getPath());
            if (cpusRaw.isEmpty()) {
                cpusRaw = readSmallFile(new File(p, "related_cpus").getPath());
            }
            for (String tok : cpusRaw.trim().split("\\s+")) {
                int cpu = parseIntSafe(tok, -1);
                if (cpu >= 0) ci.cpus.add(cpu);
            }
            Collections.sort(ci.cpus);

            TreeSet<Integer> freqs = new TreeSet<>();
            String freqRaw = readSmallFile(new File(p, "scaling_available_frequencies").getPath());
            for (String tok : freqRaw.trim().split("\\s+")) {
                int khz = parseIntSafe(tok, -1);
                if (khz > 0) freqs.add(khz);
            }
            if (freqs.isEmpty()) {
                int minF = parseIntSafe(readSmallFile(new File(p, "cpuinfo_min_freq").getPath()), 0);
                int maxF = parseIntSafe(readSmallFile(new File(p, "cpuinfo_max_freq").getPath()), 0);
                if (minF > 0) freqs.add(minF);
                if (maxF > 0) freqs.add(maxF);
            }
            ci.availableFreqsKhz.addAll(freqs);

            String govRaw = readSmallFile(new File(p, "scaling_available_governors").getPath());
            for (String tok : govRaw.trim().split("\\s+")) {
                if (!tok.isEmpty()) ci.availableGovernors.add(tok);
            }

            caps.cpuClusters.add(ci);
        }

        // Assign friendly cluster names based on topology and max frequency
        int n = caps.cpuClusters.size();
        for (int i = 0; i < n; i++) {
            Models.CpuClusterInfo ci = caps.cpuClusters.get(i);
            String cpuRange = formatCpuRange(ci.cpus);
            String role;
            int maxKhz = ci.availableFreqsKhz.isEmpty() ? 0 : ci.availableFreqsKhz.get(ci.availableFreqsKhz.size() - 1);
            if (n == 2) {
                if (i == 0) {
                    role = maxKhz >= 2800000 ? "Performance" : "Efficiency";
                } else {
                    role = "Prime";
                }
            } else if (n == 3) {
                role = (i == 0) ? "Efficiency" : (i == 1 ? "Performance" : "Prime");
            } else if (n == 4) {
                role = (i == 0) ? "Efficiency" : (i == 1 ? "Mid-L" : (i == 2 ? "Mid-H" : "Prime"));
            } else {
                role = "Cluster " + i;
            }
            ci.name = role + " (" + cpuRange + ")";
        }
    }

    private void discoverGpu() {
        Models.GpuInfo gpu = new Models.GpuInfo();
        File kgsl = new File("/sys/class/kgsl/kgsl-3d0");
        if (kgsl.isDirectory()) {
            gpu.available = true;
            String model = readSmallFile("/sys/class/kgsl/kgsl-3d0/gpu_model");
            gpu.model = model.isEmpty() ? "Adreno" : model;
            gpu.numPwrlevels = parseIntSafe(readSmallFile("/sys/class/kgsl/kgsl-3d0/num_pwrlevels"), 0);

            String freqRaw = readSmallFile("/sys/class/kgsl/kgsl-3d0/devfreq/available_frequencies");
            if (freqRaw.isEmpty()) {
                freqRaw = readSmallFile("/sys/class/kgsl/kgsl-3d0/gpu_available_frequencies");
            }
            TreeSet<Long> sortedAsc = new TreeSet<>();
            List<Long> rawOrder = new ArrayList<>();
            for (String tok : freqRaw.trim().split("\\s+")) {
                long hz = parseLongSafe(tok, -1L);
                if (hz > 0) {
                    sortedAsc.add(hz);
                    rawOrder.add(hz);
                }
            }
            gpu.availableFreqsHz.addAll(sortedAsc);
            // KGSL pwrlevel 0 = highest frequency (descending order)
            kgslDescFreqs = new ArrayList<>(sortedAsc);
            Collections.reverse(kgslDescFreqs);

            String govRaw = readSmallFile("/sys/class/kgsl/kgsl-3d0/devfreq/available_governors");
            for (String tok : govRaw.trim().split("\\s+")) {
                if (!tok.isEmpty()) gpu.availableGovernors.add(tok);
            }
        }
        caps.gpu = gpu;
    }

    private void discoverFan() {
        // 1. Standard Linux hwmon pwmfan (Verified on Fit 8E: /sys/class/hwmon/hwmon0 name=pwmfan)
        File hwmonRoot = new File("/sys/class/hwmon");
        File[] hwmons = hwmonRoot.listFiles();
        if (hwmons != null) {
            Arrays.sort(hwmons);
            for (File h : hwmons) {
                File pwm1 = new File(h, "pwm1");
                if (pwm1.exists()) {
                    String name = readSmallFile(new File(h, "name").getPath());
                    File rpm = new File(h, "fan1_input");
                    File enable = new File(h, "pwm1_enable");
                    fanNode.available = true;
                    fanNode.driver = "hwmon:" + (name.isEmpty() ? h.getName() : name);
                    fanNode.pwmPath = pwm1.getPath();
                    fanNode.enablePath = enable.exists() ? enable.getPath() : "";
                    fanNode.rpmPath = rpm.exists() ? rpm.getPath() : "";
                    fanNode.maxPwm = 255;
                    int curEnable = parseIntSafe(readSmallFile(fanNode.enablePath), 2);
                    fanNode.stockEnableValue = curEnable;
                    break;
                }
            }
        }

        // 2. Fallback: AYN / Odin / generic cooling_device pwm-fan
        if (!fanNode.available) {
            String[] knownPwmPaths = new String[] {
                    "/sys/class/gpio5_pwm2/duty",
                    "/sys/class/fan/fan_pwm",
                    "/sys/devices/virtual/fan/fan/pwm"
            };
            for (String path : knownPwmPaths) {
                if (new File(path).exists()) {
                    fanNode.available = true;
                    fanNode.driver = "sysfs:" + new File(path).getParentFile().getName();
                    fanNode.pwmPath = path;
                    fanNode.maxPwm = 255;
                    break;
                }
            }
        }

        if (!fanNode.available) {
            File thermalRoot = new File("/sys/class/thermal");
            File[] cdevs = thermalRoot.listFiles();
            if (cdevs != null) {
                for (File cd : cdevs) {
                    if (!cd.getName().startsWith("cooling_device")) continue;
                    String type = readSmallFile(new File(cd, "type").getPath()).toLowerCase(Locale.US);
                    if (type.contains("fan")) {
                        int maxState = parseIntSafe(readSmallFile(new File(cd, "max_state").getPath()), 0);
                        if (maxState > 0) {
                            fanNode.available = true;
                            fanNode.driver = "cooling:" + type;
                            fanNode.coolingCurPath = new File(cd, "cur_state").getPath();
                            fanNode.maxPwm = maxState;
                            fanNode.isCoolingDevice = true;
                            break;
                        }
                    }
                }
            }
        }

        caps.fan.available = fanNode.available;
        caps.fan.driver = fanNode.driver;
        caps.fan.maxPwm = fanNode.maxPwm;
        caps.fan.hasRpm = !fanNode.rpmPath.isEmpty();
    }

    private void discoverPowerSupplies() {
        usbSupplyDir = null;
        chargePumpDirs.clear();
        File psRoot = new File("/sys/class/power_supply");
        File[] list = psRoot.listFiles();
        if (list == null) return;
        for (File ps : list) {
            if (!ps.isDirectory()) continue;
            String name = ps.getName().toLowerCase(Locale.US);
            String type = readSmallFile(new File(ps, "type").getPath()).toLowerCase(Locale.US);
            if (name.startsWith("ucsi-")) continue; // UCSI reports static PDO max current, not live current
            if ("battery".equals(name) || "battery".equals(type)) {
                batSupplyDir = ps.getPath();
            } else if ("usb".equals(name)) {
                usbSupplyDir = ps.getPath();
            } else if (isChargePumpSupply(name) && new File(ps, "current_now").exists()) {
                chargePumpDirs.add(ps.getPath());
            } else if (type.contains("usb") && !name.contains("wireless") && new File(ps, "current_now").exists()) {
                if (usbSupplyDir == null) {
                    usbSupplyDir = ps.getPath();
                }
            }
        }

        // Detect per-supply current unit scale ONCE (never flip uA <-> mA on low instantaneous current!)
        batCurrentScaleToA = detectBatteryCurrentScale(batSupplyDir);
        usbCurrentScaleToA = detectUsbCurrentScale(usbSupplyDir);
    }

    private static boolean isChargePumpSupply(String name) {
        return name.contains("hl7139") || name.contains("sc85") || name.contains("ln8")
                || name.contains("bq259") || name.contains("nu21") || name.contains("pump")
                || name.contains("_master") || name.contains("_slave");
    }

    private static double detectBatteryCurrentScale(String dir) {
        if (dir == null) return 1e-6;
        long bv = parseLongSafe(readSmallFile(dir + "/voltage_now"), 0);
        long cf = parseLongSafe(readSmallFile(dir + "/charge_full"), 0);
        if (cf <= 0) cf = parseLongSafe(readSmallFile(dir + "/charge_full_design"), 0);
        long bi = Math.abs(parseLongSafe(readSmallFile(dir + "/current_now"), 0));
        // Standard Linux power_supply ABI is uV/uA/uAh. Only treat as mA on legacy mV/mAh kernels.
        if (bv > 1_000 && bv < 20_000 && (cf <= 0 || cf < 50_000) && bi < 20_000) {
            return 1e-3;
        }
        return 1e-6;
    }

    private static double detectUsbCurrentScale(String dir) {
        if (dir == null) return 1e-6;
        long uv = parseLongSafe(readSmallFile(dir + "/voltage_now"), 0);
        long umax = parseLongSafe(readSmallFile(dir + "/current_max"), 0);
        if (uv > 1_000 && uv < 50_000 && umax > 0 && umax <= 20_000) {
            return 1e-3;
        }
        return 1e-6;
    }

    private void discoverThermalZones() {
        cpuTempPaths.clear();
        clusterTempPaths.clear();
        for (int i = 0; i < Math.max(2, caps.cpuClusters.size()); i++) {
            clusterTempPaths.add(new ArrayList<>());
        }
        gpuTempPaths.clear();
        batTempPaths.clear();
        skinTempPaths.clear();
        primarySkinTempPath = null;

        File tzRoot = new File("/sys/class/thermal");
        File[] zones = tzRoot.listFiles();
        if (zones == null) return;
        for (File z : zones) {
            if (!z.getName().startsWith("thermal_zone")) continue;
            String type = readSmallFile(new File(z, "type").getPath()).toLowerCase(Locale.US);
            String tempPath = new File(z, "temp").getPath();
            double sample = normalizeTempC(parseLongSafe(readSmallFile(tempPath), -999999));
            if (sample < 5.0 || sample > 125.0) continue; // ignore bogus/disabled sensors (socd=0, sys-therm-8=-40.9C)

            if (type.startsWith("cpu-") || type.startsWith("cpuss")) {
                cpuTempPaths.add(tempPath);
                // Qualcomm SM8750/SM8650 convention: cpu-0-* / cpuss-0-* -> cluster 0; cpu-1-* / cpuss-1-* -> cluster 1
                if (type.startsWith("cpu-0-") || type.startsWith("cpuss-0")) {
                    clusterTempPaths.get(0).add(tempPath);
                } else if (type.startsWith("cpu-1-") || type.startsWith("cpuss-1")) {
                    if (clusterTempPaths.size() > 1) clusterTempPaths.get(1).add(tempPath);
                } else if (type.startsWith("cpu-2-") || type.startsWith("cpuss-2")) {
                    if (clusterTempPaths.size() > 2) clusterTempPaths.get(2).add(tempPath);
                }
            } else if (type.startsWith("gpuss") || type.startsWith("gpu-") || type.equals("gpu")) {
                gpuTempPaths.add(tempPath);
            } else if (type.equals("battery") || type.startsWith("batt")) {
                batTempPaths.add(tempPath);
            } else if (type.contains("skin") || type.startsWith("sys-therm") || type.contains("shell") || type.contains("quiet")) {
                skinTempPaths.add(tempPath);
                // On Qualcomm SM8750P (Fit 8E), sys-therm-2 maps 1:1 to ThermalHAL's official skin (pm8550_skin_therm)
                if ("sys-therm-2".equals(type) || type.contains("skin")) {
                    primarySkinTempPath = tempPath;
                }
            }
        }
    }

    private void discoverCoolingDevices() {
        cpuCoolingCurPaths.clear();
        gpuCoolingCurPaths.clear();
        File thermalRoot = new File("/sys/class/thermal");
        File[] cdevs = thermalRoot.listFiles();
        if (cdevs == null) return;
        for (File cd : cdevs) {
            if (!cd.getName().startsWith("cooling_device")) continue;
            String type = readSmallFile(new File(cd, "type").getPath()).toLowerCase(Locale.US);
            String curPath = new File(cd, "cur_state").getPath();
            int maxSt = parseIntSafe(readSmallFile(new File(cd, "max_state").getPath()), 0);
            if (type.startsWith("cpu-cluster") || type.startsWith("cpufreq-cpu")) {
                cpuCoolingCurPaths.add(curPath);
                if (maxSt > 0) cpuCoolingMaxState = maxSt;
            } else if ("gpu".equals(type) || "kgsl".equals(type) || type.startsWith("gpu-freq")) {
                gpuCoolingCurPaths.add(curPath);
            }
        }
    }

    private Models.ThermalThrottleInfo readThermalThrottle(Models.TempTelemetry temps) {
        Models.ThermalThrottleInfo info = new Models.ThermalThrottleInfo();
        int gpuThermLvl = 0;
        int gpuCdevLvl = 0;
        int gpuMaxPwrLvl = 0;
        if (caps.gpu.available) {
            gpuThermLvl = parseIntSafe(readSmallFile("/sys/class/kgsl/kgsl-3d0/thermal_pwrlevel"), 0);
            gpuMaxPwrLvl = parseIntSafe(readSmallFile("/sys/class/kgsl/kgsl-3d0/max_pwrlevel"), 0);
            for (String p : gpuCoolingCurPaths) {
                int st = parseIntSafe(readSmallFile(p), 0);
                if (st > gpuCdevLvl) gpuCdevLvl = st;
            }
            int effGpuLvl = Math.max(gpuCdevLvl, gpuThermLvl > gpuMaxPwrLvl ? gpuThermLvl : 0);
            gpuThermLvl = effGpuLvl;
            if (effGpuLvl > 0 && !kgslDescFreqs.isEmpty()) {
                int idx = Models.clamp(effGpuLvl, 0, kgslDescFreqs.size() - 1);
                info.gpuCapMhz = (int) Math.round(kgslDescFreqs.get(idx) / 1_000_000.0);
            }
        }
        info.gpuThermalPwrlevel = gpuThermLvl;

        int cpuLvl = 0;
        for (String p : cpuCoolingCurPaths) {
            int st = parseIntSafe(readSmallFile(p), 0);
            if (st > cpuLvl) cpuLvl = st;
        }
        info.cpuCoolingLevel = cpuLvl;
        info.cpuCoolingMax = cpuCoolingMaxState;
        info.throttled = (gpuThermLvl > 0) || (cpuLvl > 0);
        if (info.throttled) {
            StringBuilder sb = new StringBuilder();
            if (gpuThermLvl > 0) {
                sb.append("GPU≤").append(info.gpuCapMhz > 0 ? (info.gpuCapMhz + "MHz") : ("Lv" + gpuThermLvl))
                  .append(" (Lv").append(gpuThermLvl).append(")");
            }
            if (cpuLvl > 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append("CPU Lv").append(cpuLvl);
            }
            if (temps != null && temps.skin > 20.0) {
                sb.append(" · 机身").append(String.format(Locale.US, "%.1f°C", temps.skin));
            }
            info.summary = sb.toString();
        }
        return info;
    }

    private void discoverRefreshRates() {
        caps.refreshRates.clear();
        String out = execQuick("dumpsys display | grep -m 1 supportedRefreshRates", 800);
        // Example: supportedRefreshRates [144.00002, 120.00001, 90.0, 60.000004]
        int a = out.indexOf('[');
        int b = out.indexOf(']', a + 1);
        TreeSet<Integer> rates = new TreeSet<>();
        if (a >= 0 && b > a) {
            for (String tok : out.substring(a + 1, b).split(",")) {
                try {
                    int hz = (int) Math.round(Double.parseDouble(tok.trim()));
                    if (hz >= 24 && hz <= 240) rates.add(hz);
                } catch (Exception ignored) {}
            }
        }
        if (rates.isEmpty()) {
            rates.add(60);
            rates.add(120);
        }
        caps.refreshRates.addAll(rates);
    }

    public void populateTelemetry(Models.TelemetrySample sample, String fanMode) {
        // 1. CPU utilization & cluster frequencies
        Map<String, Double> cpuLoads = readProcStatDeltas();
        Double totalLoad = cpuLoads.get("cpu");
        sample.cpuTotalPct = totalLoad != null ? round1(totalLoad) : 0.0;

        sample.cpuClusters.clear();
        for (Models.CpuClusterInfo ci : caps.cpuClusters) {
            Models.CpuClusterTelemetry ct = new Models.CpuClusterTelemetry();
            ct.id = ci.id;
            ct.curKhz = parseIntSafe(readSmallFile(ci.policyPath + "/scaling_cur_freq"), 0);
            ct.minKhz = parseIntSafe(readSmallFile(ci.policyPath + "/scaling_min_freq"), 0);
            ct.maxKhz = parseIntSafe(readSmallFile(ci.policyPath + "/scaling_max_freq"), 0);
            ct.gov = readSmallFile(ci.policyPath + "/scaling_governor");

            double loadSum = 0.0;
            int onlineCount = 0;
            int mask = 0;
            for (int i = 0; i < ci.cpus.size(); i++) {
                int cpu = ci.cpus.get(i);
                int online = (cpu == 0) ? 1 : parseIntSafe(readSmallFile("/sys/devices/system/cpu/cpu" + cpu + "/online"), 1);
                if (online == 1) {
                    mask |= (1 << i);
                    Double l = cpuLoads.get("cpu" + cpu);
                    if (l != null) {
                        loadSum += l;
                        onlineCount++;
                    }
                }
            }
            ct.onlineMask = mask;
            ct.loadPct = onlineCount > 0 ? round1(loadSum / onlineCount) : 0.0;
            if (ci.id >= 0 && ci.id < clusterTempPaths.size() && !clusterTempPaths.get(ci.id).isEmpty()) {
                ct.tempC = round1(readMaxTemp(clusterTempPaths.get(ci.id)));
            }
            sample.cpuClusters.add(ct);
        }

        // 2. GPU
        if (caps.gpu.available) {
            long curHz = parseLongSafe(readSmallFile("/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq"), 0);
            long minHz = parseLongSafe(readSmallFile("/sys/class/kgsl/kgsl-3d0/devfreq/min_freq"), 0);
            long maxHz = parseLongSafe(readSmallFile("/sys/class/kgsl/kgsl-3d0/devfreq/max_freq"), 0);
            if (curHz <= 0) {
                sample.gpuCurMhz = parseIntSafe(readSmallFile("/sys/class/kgsl/kgsl-3d0/clock_mhz"), 0);
            } else {
                sample.gpuCurMhz = (int) Math.round(curHz / 1_000_000.0);
            }
            sample.gpuMinMhz = (int) Math.round(minHz / 1_000_000.0);
            sample.gpuMaxMhz = (int) Math.round(maxHz / 1_000_000.0);
            String busyRaw = readSmallFile("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage").replace("%", "").trim();
            sample.gpuLoadPct = round1(parseDoubleSafe(busyRaw, 0.0));
        }

        // 3. Power & Battery
        sample.power = readPowerTelemetry();

        // 4. Temperatures
        sample.tempsC = readTemps(sample.power);

        // 5. Fan
        sample.fan = readFanTelemetry(fanMode);

        // 6. Kernel Thermal Throttle status (thermal_pwrlevel + cooling_device*)
        sample.thermalThrottle = readThermalThrottle(sample.tempsC);

        // 7. RAM
        readRam(sample);
    }

    private Models.PowerTelemetry readPowerTelemetry() {
        String status = readSmallFile(batSupplyDir + "/status");
        if (status.isEmpty()) status = "Unknown";
        int cap = parseIntSafe(readSmallFile(batSupplyDir + "/capacity"), 0);
        long batVoltRaw = parseLongSafe(readSmallFile(batSupplyDir + "/voltage_now"), 0);
        long batOcvRaw = parseLongSafe(readSmallFile(batSupplyDir + "/voltage_ocv"), 0);
        long batCurrRaw = parseLongSafe(readSmallFile(batSupplyDir + "/current_now"), 0);
        long batCurrAvgRaw = parseLongSafe(readSmallFile(batSupplyDir + "/current_avg"), 0);
        long chargeCounterRaw = parseLongSafe(readSmallFile(batSupplyDir + "/charge_counter"), 0);
        long chargeFullRaw = parseLongSafe(readSmallFile(batSupplyDir + "/charge_full"), 0);
        if (chargeFullRaw <= 0) {
            chargeFullRaw = parseLongSafe(readSmallFile(batSupplyDir + "/charge_full_design"), 0);
        }

        boolean discharging = "Discharging".equalsIgnoreCase(status);
        if (discharging && batCurrRaw == 0 && batCurrAvgRaw != 0) {
            batCurrRaw = batCurrAvgRaw;
        }

        double batV = normalizeVolts(batVoltRaw);
        double batOcv = normalizeVolts(batOcvRaw);
        double rawBatA = batCurrRaw * batCurrentScaleToA;

        // Auto-calibrate battery current sign convention:
        // Standard Linux power_supply ABI: + = charging into battery, - = discharging out of battery.
        if (discharging && Math.abs(rawBatA) >= 0.05) {
            batPositiveMeansCharging = (batCurrRaw < 0);
            batPolarityLocked = true;
        } else if (!batPolarityLocked && batV > 2.5 && batOcv > 2.5 && Math.abs(rawBatA) >= 0.15) {
            if (batV - batOcv > 0.012) {
                batPositiveMeansCharging = (batCurrRaw > 0);
            } else if (batOcv - batV > 0.012) {
                batPositiveMeansCharging = (batCurrRaw < 0);
            }
        }

        double batSignedA = batPositiveMeansCharging ? rawBatA : -rawBatA;
        double batSignedW = batV * batSignedA; // >0 charging, <0 discharging

        boolean usbOnline = false;
        double mainUsbW = 0.0;
        if (usbSupplyDir != null) {
            usbOnline = parseIntSafe(readSmallFile(usbSupplyDir + "/online"), 0) == 1;
            if (usbOnline) {
                long usbVoltRaw = parseLongSafe(readSmallFile(usbSupplyDir + "/voltage_now"), 0);
                long usbCurrRaw = parseLongSafe(readSmallFile(usbSupplyDir + "/current_now"), 0);
                mainUsbW = normalizeVolts(usbVoltRaw) * Math.abs(usbCurrRaw * usbCurrentScaleToA);
            }
        }

        // Parallel charge pumps (e.g. dual HL7139 on Fit 8E during PPS fast charge)
        double cpW = 0.0;
        if (usbOnline && !chargePumpDirs.isEmpty()) {
            for (String cpDir : chargePumpDirs) {
                if (parseIntSafe(readSmallFile(cpDir + "/online"), 0) == 1) {
                    long cpV = parseLongSafe(readSmallFile(cpDir + "/voltage_now"), 0);
                    long cpI = parseLongSafe(readSmallFile(cpDir + "/current_now"), 0);
                    cpW += normalizeVolts(cpV) * Math.abs(cpI * usbCurrentScaleToA);
                }
            }
        }
        // Only add charge-pump power if main USB IBUS clearly excludes charge-pump current
        double rawUsbW = (cpW > 0.5 && mainUsbW < batSignedW - 0.5) ? (mainUsbW + cpW) : mainUsbW;

        // Match cadence between instantaneous USB switching-buck ADC and ~1s PMIC Glink battery fuel gauge
        if (usbOnline != prevUsbOnline) {
            emaUsbW = -1.0;
            emaBatSignedW = batSignedW;
            prevUsbOnline = usbOnline;
        }
        double effUsbW = rawUsbW;
        double effBatSignedW = batSignedW;
        if (usbOnline) {
            if (emaUsbW < 0.0) {
                emaUsbW = rawUsbW;
                emaBatSignedW = batSignedW;
            } else {
                double au = Math.abs(rawUsbW - emaUsbW) > 4.0 ? 0.60 : 0.45;
                // battery/current_now is already PMIC-averaged (~1s); snap quickly when trickle stops (<50mW)
                double ab = (Math.abs(batSignedW) < 0.05 || Math.abs(batSignedW - emaBatSignedW) > 1.5) ? 0.80 : 0.55;
                emaUsbW = emaUsbW * (1.0 - au) + rawUsbW * au;
                emaBatSignedW = emaBatSignedW * (1.0 - ab) + batSignedW * ab;
            }
            effUsbW = emaUsbW;
            effBatSignedW = emaBatSignedW;
        }

        Models.PowerTelemetry pt = computePowerDetailed(
                status, cap, batV, batSignedA, effBatSignedW, effUsbW, usbOnline,
                chargeCounterRaw, chargeFullRaw, smoothedDischargeMa, lastGoodSysW);

        if (pt.systemW > 0.1) {
            lastGoodSysW = pt.systemW;
        } else if (pt.systemW <= 0.02) {
            lastGoodSysW = 0.0;
        }

        if (discharging && Math.abs(pt.batteryMa) > 20) {
            double absMa = Math.abs(pt.batteryMa);
            smoothedDischargeMa = (smoothedDischargeMa <= 1.0) ? absMa : (smoothedDischargeMa * 0.8 + absMa * 0.2);
            double remMah = chargeCounterRaw > 100000 ? (chargeCounterRaw / 1000.0)
                    : (chargeFullRaw > 100000 ? (chargeFullRaw / 1000.0) * (cap / 100.0) : 0.0);
            if (remMah > 0 && smoothedDischargeMa > 30) {
                pt.estMinutes = (int) Math.round((remMah / smoothedDischargeMa) * 60.0);
            }
        } else {
            smoothedDischargeMa = 0.0;
        }
        return pt;
    }

    /**
     * Pure-math power normalizer assuming standard Linux uV/uA ABI (+ = charging, - = discharging).
     * Avoids bogus Qualcomm battery/power_now readings and distinguishes battery draw vs USB PD bypass/charging draw.
     */
    public static Models.PowerTelemetry computePower(
            String status, int capacityPct,
            long batVoltRaw, long batCurrRaw,
            long chargeCounterRaw, long chargeFullRaw,
            boolean usbOnline, long usbVoltRaw, long usbCurrRaw,
            double prevSmoothedMa) {
        double batV = normalizeVolts(batVoltRaw);
        double batSignedA = batCurrRaw / 1_000_000.0;
        double batSignedW = batV * batSignedA;
        double usbW = usbOnline ? (normalizeVolts(usbVoltRaw) * (Math.abs(usbCurrRaw) / 1_000_000.0)) : 0.0;
        return computePowerDetailed(
                status, capacityPct, batV, batSignedA, batSignedW, usbW, usbOnline,
                chargeCounterRaw, chargeFullRaw, prevSmoothedMa, 0.0);
    }

    /**
     * Detailed sign-aware power computation:
     * System power = USB input power - signed battery power (where +batW = charging into battery, -batW = discharging).
     * Thus when battery assists USB under load (batSignedW < 0), net power = usbW + |batDischargeW|.
     */
    public static Models.PowerTelemetry computePowerDetailed(
            String status, int capacityPct,
            double batV, double batSignedA,
            double batSignedWForNet, double usbWForNet,
            boolean usbOnline,
            long chargeCounterRaw, long chargeFullRaw,
            double prevSmoothedMa, double prevGoodSysW) {
        Models.PowerTelemetry p = new Models.PowerTelemetry();
        p.status = status;
        p.capacityPct = capacityPct;
        p.batteryMv = (int) Math.round(batV * 1000.0);

        double batAbsW = Math.abs(batV * batSignedA);
        p.batteryW = round2(batAbsW);
        p.usbW = round2(Math.max(0.0, usbWForNet));

        boolean discharging = "Discharging".equalsIgnoreCase(status);
        boolean bypass = "Full".equalsIgnoreCase(status) || "Not charging".equalsIgnoreCase(status);

        if (discharging) {
            double absA = Math.abs(batSignedA);
            p.batteryMa = -(int) Math.round(absA * 1000.0);
            p.systemW = round2(batAbsW);
            p.source = "battery";
            double effMa = prevSmoothedMa > 30 ? (prevSmoothedMa * 0.8 + absA * 1000.0 * 0.2) : (absA * 1000.0);
            double remMah = chargeCounterRaw > 100000 ? (chargeCounterRaw / 1000.0)
                    : (chargeFullRaw > 100000 ? (chargeFullRaw / 1000.0) * (capacityPct / 100.0) : 0.0);
            if (remMah > 0 && effMa > 30) {
                p.estMinutes = (int) Math.round((remMah / effMa) * 60.0);
            }
        } else if (usbOnline) {
            p.batteryMa = (int) Math.round(batSignedA * 1000.0);
            p.source = bypass ? "usb_bypass" : "usb_charging";
            double netW = usbWForNet - batSignedWForNet;
            if (usbWForNet > 0.02) {
                // Guard against single-tick async ADC / buck-efficiency dips slamming display to 0.00W
                if (netW <= 0.05 && prevGoodSysW > 0.15 && batSignedWForNet > 0.1) {
                    netW = Math.min(usbWForNet, prevGoodSysW * 0.85);
                }
                p.systemW = round2(Math.max(0.0, netW));
            } else if (batSignedWForNet < -0.02) {
                // USB IBUS unavailable or 0 while battery actively discharges to supply load
                p.systemW = round2(-batSignedWForNet);
            } else {
                p.systemW = round2(Math.max(0.0, netW));
            }
        } else {
            p.batteryMa = (int) Math.round(batSignedA * 1000.0);
            p.systemW = round2(batAbsW);
            p.source = "battery";
        }
        return p;
    }

    private Models.TempTelemetry readTemps(Models.PowerTelemetry pt) {
        Models.TempTelemetry t = new Models.TempTelemetry();
        t.cpu = round1(readMaxTemp(cpuTempPaths));
        t.gpu = round1(readMaxTemp(gpuTempPaths));
        t.soc = round1(Math.max(t.cpu, t.gpu));
        double batT = readMaxTemp(batTempPaths);
        if (batT <= 0.1) {
            long raw = parseLongSafe(readSmallFile(batSupplyDir + "/temp"), 0);
            if (raw > 0) batT = raw > 1000 ? raw / 1000.0 : raw / 10.0;
        }
        t.battery = round1(batT);
        // Prefer ThermalHAL's true skin sensor (e.g. Fit 8E sys-therm-2 = pm8550_skin_therm) when available,
        // else median of sys-therm sensors to reject fixed-resistor dummy ADCs (sys-therm-3=51.3C, sys-therm-6=40.3C)
        double skinT = 0.0;
        if (primarySkinTempPath != null) {
            double v = normalizeTempC(parseLongSafe(readSmallFile(primarySkinTempPath), -999999));
            if (v > 5.0 && v < 125.0) skinT = v;
        }
        if (skinT <= 5.0) skinT = readMedianTemp(skinTempPaths);
        t.skin = round1(skinT);
        return t;
    }

    private double readMaxTemp(List<String> paths) {
        double max = 0.0;
        for (String p : paths) {
            double v = normalizeTempC(parseLongSafe(readSmallFile(p), -999999));
            if (v > 5.0 && v < 125.0 && v > max) {
                max = v;
            }
        }
        return max;
    }

    private double readMedianTemp(List<String> paths) {
        List<Double> vals = new ArrayList<>();
        for (String p : paths) {
            double v = normalizeTempC(parseLongSafe(readSmallFile(p), -999999));
            if (v > 5.0 && v < 125.0) vals.add(v);
        }
        if (vals.isEmpty()) return 0.0;
        Collections.sort(vals);
        int mid = vals.size() / 2;
        return (vals.size() % 2 == 1) ? vals.get(mid) : ((vals.get(mid - 1) + vals.get(mid)) * 0.5);
    }

    private Models.FanTelemetry readFanTelemetry(String fanMode) {
        Models.FanTelemetry f = new Models.FanTelemetry();
        f.mode = fanMode;
        if (!fanNode.available) return f;
        if (!fanNode.rpmPath.isEmpty()) {
            f.rpm = parseIntSafe(readSmallFile(fanNode.rpmPath), 0);
        }
        if (fanNode.isCoolingDevice) {
            int cur = parseIntSafe(readSmallFile(fanNode.coolingCurPath), 0);
            f.pwm = cur;
            f.pct = fanNode.maxPwm > 0 ? (int) Math.round(cur * 100.0 / fanNode.maxPwm) : 0;
        } else if (!fanNode.pwmPath.isEmpty()) {
            int pwm = parseIntSafe(readSmallFile(fanNode.pwmPath), 0);
            f.pwm = pwm;
            f.pct = fanNode.maxPwm > 0 ? Models.clamp((int) Math.round(pwm * 100.0 / fanNode.maxPwm), 0, 100) : 0;
        }
        return f;
    }

    private void readRam(Models.TelemetrySample sample) {
        long totalKb = 0;
        long availKb = 0;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream("/proc/meminfo"), StandardCharsets.UTF_8))) {
            String line;
            int found = 0;
            while ((line = br.readLine()) != null && found < 2) {
                if (line.startsWith("MemTotal:")) {
                    totalKb = parseMeminfoKb(line);
                    found++;
                } else if (line.startsWith("MemAvailable:")) {
                    availKb = parseMeminfoKb(line);
                    found++;
                }
            }
        } catch (Exception ignored) {}
        if (totalKb > 0) {
            sample.ramTotalMb = (int) (totalKb / 1024);
            sample.ramUsedMb = (int) Math.max(0, (totalKb - availKb) / 1024);
        }
    }

    private Map<String, Double> readProcStatDeltas() {
        Map<String, Double> loads = new HashMap<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream("/proc/stat"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (!line.startsWith("cpu")) break;
                String[] parts = line.trim().split("\\s+");
                if (parts.length < 5) continue;
                String key = parts[0];
                long idle = parseLongSafe(parts[4], 0) + (parts.length > 5 ? parseLongSafe(parts[5], 0) : 0);
                long total = 0;
                int limit = Math.min(parts.length, 9);
                for (int i = 1; i < limit; i++) {
                    total += parseLongSafe(parts[i], 0);
                }
                long[] prev = prevCpuStat.get(key);
                if (prev != null) {
                    long dTotal = total - prev[0];
                    long dIdle = idle - prev[1];
                    if (dTotal > 0) {
                        double pct = Models.clamp(((dTotal - dIdle) * 100.0) / dTotal, 0.0, 100.0);
                        loads.put(key, pct);
                    }
                }
                prevCpuStat.put(key, new long[] { total, idle });
            }
        } catch (Exception ignored) {}
        return loads;
    }

    public static double normalizeVolts(long raw) {
        if (raw <= 0) return 0.0;
        if (raw > 100_000) return raw / 1_000_000.0; // µV
        if (raw > 100) return raw / 1_000.0;         // mV
        return (double) raw;
    }

    public static double normalizeAmps(long rawAbs) {
        if (rawAbs <= 0) return 0.0;
        return rawAbs / 1_000_000.0; // standard Linux power_supply ABI is always uA
    }

    public static double normalizeTempC(long raw) {
        if (raw < -50_000 || raw > 200_000) return -999.0;
        if (Math.abs(raw) > 200) return raw / 1000.0;
        return (double) raw;
    }

    public static String readSmallFile(String path) {
        if (path == null || path.isEmpty()) return "";
        try (FileInputStream fis = new FileInputStream(path)) {
            byte[] buf = new byte[4096];
            int n = fis.read(buf);
            if (n <= 0) return "";
            return new String(buf, 0, n, StandardCharsets.UTF_8).trim();
        } catch (Exception ignored) {
            return "";
        }
    }

    public static String readProp(String key, String def) {
        String out = execQuick("getprop " + key, 500).trim();
        return out.isEmpty() ? def : out;
    }

    private static final java.util.concurrent.ExecutorService EXEC_READER =
            java.util.concurrent.Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "PocketPerf-ExecRead");
                t.setDaemon(true);
                return t;
            });

    public static String execQuick(String shCmd, long timeoutMs) {
        Process p = null;
        java.util.concurrent.Future<String> outFuture = null;
        try {
            p = new ProcessBuilder("/system/bin/sh", "-c", shCmd)
                    .redirectErrorStream(true)
                    .start();
            try { p.getOutputStream().close(); } catch (Exception ignored) {}
            final Process proc = p;
            outFuture = EXEC_READER.submit(() -> {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(line);
                    }
                } catch (Exception ignored) {
                }
                return sb.toString();
            });
            boolean finished = p.waitFor(Math.max(50L, timeoutMs), java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!finished) {
                p.destroyForcibly();
                outFuture.cancel(true);
                return "";
            }
            return outFuture.get(250L, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
            if (outFuture != null) outFuture.cancel(true);
            return "";
        } finally {
            if (p != null) {
                try { p.destroyForcibly(); } catch (Exception ignored) {}
            }
        }
    }

    public static String detectLanIp() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    private static String formatCpuRange(List<Integer> cpus) {
        if (cpus.isEmpty()) return "?";
        if (cpus.size() == 1) return String.valueOf(cpus.get(0));
        return cpus.get(0) + "-" + cpus.get(cpus.size() - 1);
    }

    private static int parseTrailingInt(String s) {
        int i = s.length() - 1;
        while (i >= 0 && Character.isDigit(s.charAt(i))) i--;
        return parseIntSafe(s.substring(i + 1), 0);
    }

    private static long parseMeminfoKb(String line) {
        String[] parts = line.trim().split("\\s+");
        return parts.length >= 2 ? parseLongSafe(parts[1], 0) : 0;
    }

    public static int parseIntSafe(String s, int def) {
        if (s == null || s.isEmpty()) return def;
        try { return Integer.parseInt(s.trim()); } catch (Exception ignored) { return def; }
    }

    public static long parseLongSafe(String s, long def) {
        if (s == null || s.isEmpty()) return def;
        try { return Long.parseLong(s.trim()); } catch (Exception ignored) { return def; }
    }

    public static double parseDoubleSafe(String s, double def) {
        if (s == null || s.isEmpty()) return def;
        try { return Double.parseDouble(s.trim()); } catch (Exception ignored) { return def; }
    }

    private static double round1(double v) { return Math.round(v * 10.0) / 10.0; }
    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
