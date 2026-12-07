// SPDX-License-Identifier: GPL-3.0-only
package com.pocketperf.daemon;

import com.pocketperf.protocol.Models;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Direct in-process sysfs controller for CPU clusters, Adreno KGSL GPU, PWM fan curves,
 * built-in presets, and anti-override guard protection.
 */
public final class TuningController {

    private final SysfsReader sysfs;
    private final List<Models.CpuClusterTarget> cpuTargets = new ArrayList<>();
    private final Models.GpuTarget gpuTarget = new Models.GpuTarget();
    private Models.FanConfig fanConfig = new Models.FanConfig();
    private Models.AutoTdpConfig autoTdpConfig = new Models.AutoTdpConfig();
    private Models.ThermalControlConfig thermalControl = new Models.ThermalControlConfig();
    private final AutoTdpEngine autoTdpEngine = new AutoTdpEngine();

    private boolean guardEnabled = true;
    private int overrideCount = 0;
    private long lastTargetChangeNs = 0L;
    private long guardGraceNs = 900_000_000L;
    private int[] minFreqDriftTicks = new int[0];
    private int[] qosMinFloorKhz = new int[0];
    private double smoothedFanTempC = 45.0;
    private int lastAppliedFanPct = -1;
    private int lastAppliedFanPwmRaw = -1;
    private int safetySocOverTicks = 0;
    private int safetyBatOverTicks = 0;
    private boolean pendingAutoRecover = false;
    private int coolRecoverTicks = 0;
    private int cruiseTickCounter = 0;
    private int cruiseCoolHoldTicks = 0;
    private int cruiseGpuTrimCooldown = 0;
    private int[] cruiseClusterTrimSteps = new int[0];
    private double[] emaCruiseClusterLoad = new double[0];
    private int cruiseGpuTrimSteps = 0;
    private double emaCruiseSocC = -1.0;
    private double emaCruisePowerW = -1.0;
    private String schedProfile = "stock"; // stock | prime_balanced | prime_aggressive
    private String activePreset = "custom";
    private int headroomInjectTicks = 0;

    // Reversible system frame-pacing tweaks (captured on first touch, restored cleanly on stock/shutdown)
    private boolean sysTweaksApplied = false;
    private String origSwappiness = "";
    private String origVfsCachePressure = "";
    private String origGpuModPercent = "";
    private final java.util.Map<String, String> origLlccBwmonMax = new java.util.LinkedHashMap<>();

    // Non-blocking single-flight background helper for periodic ThermalHeadroom=0.5 injection (zero 500ms loop jitter)
    private final ExecutorService thermalHelperExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "PocketPerf-ThermalHelper");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean thermalInjectInFlight = new AtomicBoolean(false);

    // Bind-mount shield for pwm1: deflects vendor 5s fan overwrites (e.g. AYANEO gamewindow)
    // while PocketPerf writes directly to the held real kernel sysfs FD.
    private RandomAccessFile shieldedFanRaf = null;
    private boolean fanShieldMounted = false;
    private String shieldedFanPath = "";

    public TuningController(SysfsReader sysfs) {
        this.sysfs = sysfs;
        syncUnifiedThermalPowerWall(thermalControl.cruiseSocTempC, thermalControl.cruiseMaxPowerW);
    }

    /**
     * Single source of truth for the global soft temperature wall (55..min(94, safetySoc-1) C)
     * and global power cap (0..35 W, 0 = unlimited), shared strictly across Thermal Cruise
     * and Auto-TDP so there are never two competing thermal/power sliders or ceilings.
     */
    public synchronized void syncUnifiedThermalPowerWall(int tempC, double powerW) {
        int maxAllowedTemp = Math.min(94, Math.max(55, thermalControl.safetySocTempC - 1));
        int unifiedTemp = Models.clamp(tempC, 55, maxAllowedTemp);
        double unifiedPower = Models.clamp(powerW, 0.0, 35.0);
        thermalControl.cruiseSocTempC = unifiedTemp;
        thermalControl.cruiseMaxPowerW = unifiedPower;
        autoTdpConfig.maxTempC = unifiedTemp;
        autoTdpConfig.maxPowerW = unifiedPower;
    }

    public void initFromCurrentHardware() {
        // Crash recovery: unmount any stale pwm1 bind-mount left by a killed previous daemon instance
        SysfsReader.FanNode fn = sysfs.getFanNode();
        if (fn.available && !fn.isCoolingDevice && !fn.pwmPath.isEmpty() && sysfs.getCaps().canControl) {
            SysfsReader.execQuick("umount " + fn.pwmPath + " 2>/dev/null; true", 800);
        }

        Models.DeviceCaps caps = sysfs.getCaps();
        cpuTargets.clear();
        for (Models.CpuClusterInfo ci : caps.cpuClusters) {
            Models.CpuClusterTarget t = new Models.CpuClusterTarget();
            t.clusterId = ci.id;
            t.minKhz = SysfsReader.parseIntSafe(SysfsReader.readSmallFile(ci.policyPath + "/scaling_min_freq"), 0);
            t.maxKhz = SysfsReader.parseIntSafe(SysfsReader.readSmallFile(ci.policyPath + "/scaling_max_freq"), 0);
            if (t.minKhz <= 0 && !ci.availableFreqsKhz.isEmpty()) t.minKhz = ci.availableFreqsKhz.get(0);
            if (t.maxKhz <= 0 && !ci.availableFreqsKhz.isEmpty()) t.maxKhz = ci.availableFreqsKhz.get(ci.availableFreqsKhz.size() - 1);
            t.governor = SysfsReader.readSmallFile(ci.policyPath + "/scaling_governor");
            t.onlineMask = (1 << ci.cpus.size()) - 1;
            t.locked = false;
            cpuTargets.add(t);
        }

        if (caps.gpu.available && !caps.gpu.availableFreqsHz.isEmpty()) {
            long minHz = SysfsReader.parseLongSafe(SysfsReader.readSmallFile("/sys/class/kgsl/kgsl-3d0/devfreq/min_freq"), 0);
            long maxHz = SysfsReader.parseLongSafe(SysfsReader.readSmallFile("/sys/class/kgsl/kgsl-3d0/devfreq/max_freq"), 0);
            gpuTarget.minHz = minHz > 0 ? minHz : caps.gpu.availableFreqsHz.get(0);
            gpuTarget.maxHz = maxHz > 0 ? maxHz : caps.gpu.availableFreqsHz.get(caps.gpu.availableFreqsHz.size() - 1);
            gpuTarget.governor = SysfsReader.readSmallFile("/sys/class/kgsl/kgsl-3d0/devfreq/governor");
            gpuTarget.locked = false;
        }
        autoTdpEngine.configureBounds(caps, cpuTargets, gpuTarget);
        markTargetChanged();
    }

    private void markTargetChanged() {
        lastTargetChangeNs = System.nanoTime();
        if (minFreqDriftTicks.length > 0) {
            java.util.Arrays.fill(minFreqDriftTicks, 0);
        }
        if (qosMinFloorKhz.length > 0) {
            java.util.Arrays.fill(qosMinFloorKhz, 0);
        }
    }

    /**
     * Pure-logic guard race suppressor (unit-tested in host JVM):
     * skips anti-override checks when a telemetry sample was captured before a PocketPerf-originated
     * target update completed or within the short hardware settling grace window.
     */
    public static boolean shouldSkipGuardForRecentChange(long sampleMonoNs, long lastChangeNs, long nowNs, long graceNs) {
        if (lastChangeNs <= 0L) return false;
        if (sampleMonoNs > 0L && sampleMonoNs <= lastChangeNs) return true;
        return (nowNs - lastChangeNs) < graceNs;
    }

    public synchronized void resetOverrideCount() {
        this.overrideCount = 0;
    }

    public synchronized void fillStateMap(java.util.Map<String, Object> st) {
        List<Object> cpus = new ArrayList<>();
        for (Models.CpuClusterTarget c : cpuTargets) cpus.add(c.toMap());
        st.put("cpuTargets", cpus);
        st.put("gpuTarget", gpuTarget.toMap());
        st.put("fan", fanConfig.toMap());
        st.put("autoTdp", autoTdpConfig.toMap());
        st.put("autoTdpStatus", autoTdpEngine.getLastStatus());
        st.put("thermalControl", thermalControl.toMap());
        st.put("guardEnabled", guardEnabled);
        st.put("overrideCount", overrideCount);
        st.put("activePreset", activePreset);
        st.put("schedProfile", schedProfile);
    }

    public List<Models.CpuClusterTarget> getCpuTargets() { return cpuTargets; }
    public Models.GpuTarget getGpuTarget() { return gpuTarget; }
    public Models.FanConfig getFanConfig() { return fanConfig; }
    public Models.AutoTdpConfig getAutoTdpConfig() { return autoTdpConfig; }
    public Models.ThermalControlConfig getThermalControl() { return thermalControl; }
    public boolean isGuardEnabled() { return guardEnabled; }
    public int getOverrideCount() { return overrideCount; }
    public String getActivePreset() { return activePreset; }
    public String getSchedProfile() { return schedProfile; }
    public String getAutoTdpStatus() { return autoTdpEngine.getLastStatus(); }
    public boolean isFanShieldMounted() { return fanShieldMounted; }
    public int getLastAppliedFanPct() { return lastAppliedFanPct; }
    public int getLastAppliedFanPwmRaw() { return lastAppliedFanPwmRaw; }

    public void setGuardEnabled(boolean enabled) {
        this.guardEnabled = enabled;
    }

    public synchronized boolean setCpuCluster(int clusterId, Integer minKhz, Integer maxKhz,
                                              String governor, Integer onlineMask, Boolean lock) {
        Models.DeviceCaps caps = sysfs.getCaps();
        if (clusterId < 0 || clusterId >= caps.cpuClusters.size() || clusterId >= cpuTargets.size()) {
            return false;
        }
        Models.CpuClusterInfo ci = caps.cpuClusters.get(clusterId);
        Models.CpuClusterTarget t = cpuTargets.get(clusterId);

        if (minKhz != null && minKhz > 0) {
            t.minKhz = Models.snapToNearestInt(ci.availableFreqsKhz, minKhz);
        }
        if (maxKhz != null && maxKhz > 0) {
            t.maxKhz = Models.snapToNearestInt(ci.availableFreqsKhz, maxKhz);
        }
        if (t.minKhz > t.maxKhz) {
            if (maxKhz != null) t.minKhz = t.maxKhz;
            else t.maxKhz = t.minKhz;
        }
        if (governor != null && !governor.isEmpty() && ci.availableGovernors.contains(governor)) {
            t.governor = governor;
        }
        if (onlineMask != null && onlineMask >= 0) {
            // Never allow cpu0 offline
            int mask = onlineMask;
            if (ci.cpus.contains(0)) mask |= 1;
            t.onlineMask = mask;
        }
        if (lock != null) {
            t.locked = lock;
        }
        activePreset = "custom";
        if (clusterId >= 0 && clusterId < cruiseClusterTrimSteps.length) {
            cruiseClusterTrimSteps[clusterId] = 0;
        }
        boolean ok = applyCpuClusterHardware(ci, t);
        if (autoTdpConfig.enabled) {
            autoTdpEngine.configureBounds(caps, cpuTargets, gpuTarget);
        }
        markTargetChanged();
        return ok;
    }

    public synchronized boolean setGpu(Long minHz, Long maxHz, String governor, Boolean lock) {
        Models.DeviceCaps caps = sysfs.getCaps();
        if (!caps.gpu.available || caps.gpu.availableFreqsHz.isEmpty()) return false;

        if (minHz != null && minHz > 0) {
            gpuTarget.minHz = Models.snapToNearestLong(caps.gpu.availableFreqsHz, minHz);
        }
        if (maxHz != null && maxHz > 0) {
            gpuTarget.maxHz = Models.snapToNearestLong(caps.gpu.availableFreqsHz, maxHz);
        }
        if (gpuTarget.minHz > gpuTarget.maxHz) {
            if (maxHz != null) gpuTarget.minHz = gpuTarget.maxHz;
            else gpuTarget.maxHz = gpuTarget.minHz;
        }
        if (governor != null && !governor.isEmpty() && caps.gpu.availableGovernors.contains(governor)) {
            gpuTarget.governor = governor;
        }
        if (lock != null) {
            gpuTarget.locked = lock;
        }
        activePreset = "custom";
        cruiseGpuTrimSteps = 0;
        boolean ok = applyGpuHardware(gpuTarget.minHz, gpuTarget.maxHz, gpuTarget.governor);
        if (autoTdpConfig.enabled) {
            autoTdpEngine.configureBounds(caps, cpuTargets, gpuTarget);
        }
        markTargetChanged();
        return ok;
    }

    public static int computeEffectiveFanPct(Models.FanConfig cfg, double smoothedTempC, boolean emergencyHot) {
        if (cfg == null) return 0;
        int cap = Models.clamp(cfg.maxPct, 20, 100);
        if ("manual".equalsIgnoreCase(cfg.mode)) {
            int pct = Models.clamp(cfg.manualPct, 0, 100);
            if (emergencyHot) {
                pct = Math.max(pct, cap);
            }
            return Math.min(pct, cap);
        }
        int desired = Models.evaluateFanCurve(cfg.curve, smoothedTempC);
        if (emergencyHot) {
            desired = Math.max(desired, cap);
        }
        return Math.min(desired, cap);
    }

    public synchronized boolean setFan(Models.FanConfig cfg) {
        if (cfg == null) return false;
        this.fanConfig = cfg.copy();
        lastAppliedFanPct = -1;
        if (!sysfs.getFanNode().available || !sysfs.getCaps().canControl) return false;

        if ("auto".equalsIgnoreCase(fanConfig.mode)) {
            return restoreStockFanAuto();
        }
        return applyFanPercent(computeEffectiveFanPct(fanConfig, smoothedFanTempC, false));
    }

    public synchronized void setAutoTdp(Models.AutoTdpConfig cfg) {
        if (cfg == null) return;
        boolean wasEnabled = this.autoTdpConfig.enabled;
        this.autoTdpConfig = cfg.copy();
        syncUnifiedThermalPowerWall(cfg.maxTempC, cfg.maxPowerW);
        if (this.autoTdpConfig.enabled) {
            if (!wasEnabled) {
                autoTdpEngine.configureBounds(sysfs.getCaps(), cpuTargets, gpuTarget);
            }
        } else {
            autoTdpEngine.reset();
            if (wasEnabled) {
                // Restore user's explicit ceilings
                applyAllTargetsHardware();
            }
        }
        markTargetChanged();
    }

    public synchronized void applyPreset(String preset) {
        if (preset == null) return;
        Models.DeviceCaps caps = sysfs.getCaps();
        String p = preset.toLowerCase();

        if ("stock".equals(p)) {
            if (thermalControl.relaxEnabled || thermalControl.safetyTripped) {
                disableThermalRelax("");
            }
            autoTdpConfig.enabled = false;
            autoTdpEngine.reset();
            thermalControl.safetySocTempC = 95;
            thermalControl.safetyBatTempC = 45;
            syncUnifiedThermalPowerWall(88, 0.0);
            for (int i = 0; i < caps.cpuClusters.size() && i < cpuTargets.size(); i++) {
                Models.CpuClusterInfo ci = caps.cpuClusters.get(i);
                Models.CpuClusterTarget t = cpuTargets.get(i);
                if (!ci.availableFreqsKhz.isEmpty()) {
                    t.minKhz = ci.availableFreqsKhz.get(0);
                    t.maxKhz = ci.availableFreqsKhz.get(ci.availableFreqsKhz.size() - 1);
                }
                t.onlineMask = (1 << ci.cpus.size()) - 1;
                t.locked = false;
            }
            if (caps.gpu.available && !caps.gpu.availableFreqsHz.isEmpty()) {
                gpuTarget.minHz = caps.gpu.availableFreqsHz.get(0);
                gpuTarget.maxHz = caps.gpu.availableFreqsHz.get(caps.gpu.availableFreqsHz.size() - 1);
                gpuTarget.locked = false;
            }
            applyAllTargetsHardware();
            Models.FanConfig fc = new Models.FanConfig();
            fc.mode = "auto";
            setFan(fc);
            setSchedProfile("stock");
            applySystemStabilityTweaks(false, 100);
            activePreset = "stock";
            markTargetChanged();
            return;
        }

        double cpuMinRatio;
        double cpuRatio;
        double primeMinRatio;
        double primeRatio;
        double gpuMinRatio;
        double gpuRatio;
        List<Models.FanPoint> fanCurve;
        boolean lockCaps = true;
        boolean wantThermalRelax = false;
        boolean wantCruise = false;
        int cruiseTargetSoc = 88;
        int safetyTargetSoc = 95;
        double cruiseTargetW = 17.5;
        int gpuModPercent = 100;
        String targetSchedProfile = null;
        if ("powersave".equals(p)) {
            // Quadratic Pareto 8.5W ultra-quiet tier: C0 384~1785M, C1 1017~2649M, GPU 160~607M
            cpuMinRatio = 0.00;
            cpuRatio = 0.445;
            primeMinRatio = 0.00;
            primeRatio = 0.494;
            gpuMinRatio = 0.00;
            gpuRatio = 0.475;
            fanCurve = Models.FanConfig.defaultQuietCurve();
            cruiseTargetSoc = 78;
            cruiseTargetW = 9.0;
            gpuModPercent = 100;
            targetSchedProfile = "prime_balanced";
        } else if ("balanced".equals(p)) {
            // Quadratic Pareto 11.5W cool 60FPS tier: C0 960~2400M, C1 1689~3072M, GPU 342~832M (all floors deep inside Vmin)
            cpuMinRatio = 0.183;
            cpuRatio = 0.640;
            primeMinRatio = 0.204;
            primeRatio = 0.622;
            gpuMinRatio = 0.194;
            gpuRatio = 0.715;
            fanCurve = Models.FanConfig.defaultBalancedCurve();
            cruiseTargetSoc = 84;
            cruiseTargetW = 12.5;
            gpuModPercent = 140;
            targetSchedProfile = "prime_balanced";
        } else if ("sweetspot".equals(p)) {
            // 78-point Quadratic Pareto + WALT verified on Fit 8E (SM8750P):
            // C0 1363~2918MHz, C1 2246~3072MHz, GPU 660~1050MHz + mod_percent=170 (clears TZ hold threshold -> 0 drops @ 11.6W!)
            // WALT prime_balanced + Marginal-Cost Asymmetric Cruise (88C / 17.5W protects full-load GPU 1050MHz!)
            cpuMinRatio = 0.311;
            cpuRatio = 0.805;
            primeMinRatio = 0.372;
            primeRatio = 0.622;
            gpuMinRatio = 0.532;
            gpuRatio = 0.945;
            fanCurve = Models.FanConfig.defaultBalancedCurve();
            wantThermalRelax = true;
            wantCruise = true;
            cruiseTargetSoc = 88;
            cruiseTargetW = 17.5;
            gpuModPercent = 170;
            targetSchedProfile = "prime_balanced";
        } else if ("emulator".equals(p)) {
            // Single-thread / Switch / Winlator / PS2 Pareto specialist (12-14W):
            // C0 1152~2400MHz, C1 2649~3513MHz (pinned at Vmin knee 2678MHz!), GPU 443~900MHz
            cpuMinRatio = 0.244;
            cpuRatio = 0.640;
            primeMinRatio = 0.494;
            primeRatio = 0.756;
            gpuMinRatio = 0.301;
            gpuRatio = 0.787;
            fanCurve = Models.FanConfig.defaultBalancedCurve();
            wantThermalRelax = true;
            wantCruise = true;
            cruiseTargetSoc = 88;
            cruiseTargetW = 16.0;
            gpuModPercent = 155;
            targetSchedProfile = "prime_aggressive";
        } else if ("performance".equals(p)) {
            // 90-120FPS High-FPS & GPU-heavy tier: C0 1555~2918M, C1 2246~3513M (saturated C1 protected at 2649M Vmin knee),
            // GPU 734~1100M + mod_percent=180 + WALT prime_balanced + Cruise 92C / 19.5W (safety 97C SoC / 45C Bat)
            // 92C thermal wall genuinely unlocks steady-state 967~1050MHz on Fit 8E instead of collapsing to 900MHz like 88C sweetspot
            cpuMinRatio = 0.372;
            cpuRatio = 0.805;
            primeMinRatio = 0.372;
            primeRatio = 0.756;
            gpuMinRatio = 0.611;
            gpuRatio = 1.00;
            fanCurve = Models.FanConfig.defaultPerformanceCurve();
            wantThermalRelax = true;
            wantCruise = true;
            cruiseTargetSoc = 92;
            safetyTargetSoc = 97;
            cruiseTargetW = 19.5;
            gpuModPercent = 180;
            targetSchedProfile = "prime_balanced";
        } else if ("max".equals(p)) {
            // Peak 120FPS / benchmark release: C0 1996~3532M, C1 3072~4320M, GPU 832~1100M + mod_percent=200
            cpuMinRatio = 0.512;
            cpuRatio = 1.00;
            primeMinRatio = 0.622;
            primeRatio = 1.00;
            gpuMinRatio = 0.715;
            gpuRatio = 1.00;
            fanCurve = Models.FanConfig.defaultPerformanceCurve();
            wantThermalRelax = true;
            wantCruise = false;
            cruiseTargetSoc = 92;
            safetyTargetSoc = 97;
            cruiseTargetW = 0.0;
            gpuModPercent = 200;
            targetSchedProfile = "prime_aggressive";
        } else {
            return;
        }

        autoTdpConfig.enabled = false;
        autoTdpEngine.reset();
        resetCruiseState();

        for (int i = 0; i < caps.cpuClusters.size() && i < cpuTargets.size(); i++) {
            Models.CpuClusterInfo ci = caps.cpuClusters.get(i);
            Models.CpuClusterTarget t = cpuTargets.get(i);
            if (!ci.availableFreqsKhz.isEmpty()) {
                int lo = ci.availableFreqsKhz.get(0);
                int hi = ci.availableFreqsKhz.get(ci.availableFreqsKhz.size() - 1);
                double rMin = (i == 0) ? cpuMinRatio : primeMinRatio;
                double rMax = (i == 0) ? cpuRatio : primeRatio;
                int targetMin = (int) Math.round(lo + (hi - lo) * rMin);
                int targetMax = (int) Math.round(lo + (hi - lo) * rMax);
                t.minKhz = Models.snapToNearestInt(ci.availableFreqsKhz, targetMin);
                t.maxKhz = Models.snapToNearestInt(ci.availableFreqsKhz, targetMax);
                if (t.minKhz > t.maxKhz) t.minKhz = t.maxKhz;
                if (wantThermalRelax && ci.availableGovernors.contains("walt")) {
                    t.governor = "walt";
                }
                t.onlineMask = (1 << ci.cpus.size()) - 1;
                t.locked = lockCaps;
            }
        }
        if (caps.gpu.available && !caps.gpu.availableFreqsHz.isEmpty()) {
            long lo = caps.gpu.availableFreqsHz.get(0);
            long hi = caps.gpu.availableFreqsHz.get(caps.gpu.availableFreqsHz.size() - 1);
            long targetMin = Math.round(lo + (hi - lo) * gpuMinRatio);
            long targetMax = Math.round(lo + (hi - lo) * gpuRatio);
            gpuTarget.minHz = Models.snapToNearestLong(caps.gpu.availableFreqsHz, targetMin);
            gpuTarget.maxHz = Models.snapToNearestLong(caps.gpu.availableFreqsHz, targetMax);
            if (gpuTarget.minHz > gpuTarget.maxHz) gpuTarget.minHz = gpuTarget.maxHz;
            gpuTarget.locked = lockCaps;
        }
        applyAllTargetsHardware();

        Models.FanConfig fc = new Models.FanConfig();
        fc.mode = "curve";
        fc.manualPct = this.fanConfig.manualPct;
        fc.maxPct = this.fanConfig.maxPct;
        fc.curve = fanCurve;
        setFan(fc);

        if (targetSchedProfile != null) {
            setSchedProfile(targetSchedProfile);
        }
        if (caps.canControl) {
            // Enable zero-overhead VM/LLCC/KGSL mod_percent anti-stutter tweaks on active gaming tiers
            applySystemStabilityTweaks(!"powersave".equals(p), gpuModPercent);
        }
        if (wantThermalRelax) {
            Models.ThermalControlConfig tc = thermalControl.copy();
            tc.relaxEnabled = true;
            tc.cruiseEnabled = wantCruise;
            tc.cruiseSocTempC = cruiseTargetSoc;
            tc.cruiseMaxPowerW = cruiseTargetW;
            tc.safetySocTempC = safetyTargetSoc;
            tc.safetyBatTempC = 45;
            tc.autoRecover = true;
            if (caps.canControl) {
                setThermalControl(tc);
            } else {
                thermalControl = tc;
                thermalControl.cruiseStatus = wantCruise ? "cruising" : "off";
                syncUnifiedThermalPowerWall(cruiseTargetSoc, cruiseTargetW);
            }
        } else {
            if (thermalControl.relaxEnabled || thermalControl.safetyTripped) {
                if (caps.canControl) {
                    disableThermalRelax("");
                } else {
                    thermalControl.relaxEnabled = false;
                    thermalControl.safetyTripped = false;
                    thermalControl.safetyMessage = "";
                    thermalControl.cruiseStatus = "off";
                }
            }
            thermalControl.safetySocTempC = safetyTargetSoc;
            thermalControl.safetyBatTempC = 45;
            syncUnifiedThermalPowerWall(cruiseTargetSoc, cruiseTargetW);
        }
        activePreset = p;
        markTargetChanged();
    }

    public static boolean isBuiltInPreset(String preset) {
        if (preset == null) return false;
        String p = preset.toLowerCase(java.util.Locale.US);
        return "powersave".equals(p) || "balanced".equals(p) || "sweetspot".equals(p)
                || "emulator".equals(p) || "performance".equals(p) || "max".equals(p)
                || "stock".equals(p);
    }

    /**
     * Applies a per-game AppProfile cleanly:
     * - If bound to a built-in preset, runs applyPreset() first (bringing full WALT/KGSL/LLCC/Thermal tweaks),
     *   then layers any explicit per-game Fan / Auto-TDP / unified Thermal-Power overrides on top.
     * - If custom/legacy, restores explicit CPU/GPU/Fan/Auto-TDP/Thermal/Sched snapshot.
     */
    public synchronized void applyAppProfile(Models.AppProfile profile) {
        if (profile == null) return;
        if (isBuiltInPreset(profile.preset)) {
            applyPreset(profile.preset);
            if (profile.schedProfile != null && !profile.schedProfile.isEmpty() && sysfs.getCaps().canControl) {
                setSchedProfile(profile.schedProfile);
            }
            if (profile.fan != null && profile.fan.mode != null
                    && !profile.fan.mode.isEmpty() && !"inherit".equalsIgnoreCase(profile.fan.mode)) {
                Models.FanConfig fc = profile.fan.copy();
                // Keep user's global fan maxPct cap if profile didn't explicitly tighten it
                if (fc.maxPct >= 100 && this.fanConfig.maxPct < 100) {
                    fc.maxPct = this.fanConfig.maxPct;
                }
                setFan(fc);
            }
            if (profile.thermalControl != null) {
                Models.ThermalControlConfig tc = thermalControl.copy();
                tc.cruiseSocTempC = profile.thermalControl.cruiseSocTempC;
                tc.cruiseMaxPowerW = profile.thermalControl.cruiseMaxPowerW;
                if (sysfs.getCaps().canControl) {
                    setThermalControl(tc);
                } else {
                    syncUnifiedThermalPowerWall(tc.cruiseSocTempC, tc.cruiseMaxPowerW);
                }
            }
            if (profile.autoTdp != null) {
                Models.AutoTdpConfig ac = profile.autoTdp.copy();
                // Always keep the unified wall from thermalControl override (if provided) or the preset's own wall!
                ac.maxTempC = this.thermalControl.cruiseSocTempC;
                ac.maxPowerW = this.thermalControl.cruiseMaxPowerW;
                setAutoTdp(ac);
                if (this.autoTdpConfig.enabled) {
                    autoTdpEngine.configureBounds(sysfs.getCaps(), cpuTargets, gpuTarget);
                }
            }
            activePreset = profile.preset.toLowerCase(java.util.Locale.US);
            markTargetChanged();
            return;
        }
        applyProfileSnapshot(profile.cpuTargets, profile.gpuTarget, profile.fan, profile.autoTdp,
                profile.thermalControl, profile.schedProfile,
                (profile.preset != null && !profile.preset.isEmpty()) ? profile.preset : "profile");
    }

    public synchronized void applyProfileSnapshot(List<Models.CpuClusterTarget> cpus,
                                                  Models.GpuTarget gpu,
                                                  Models.FanConfig fan,
                                                  Models.AutoTdpConfig autoTdp) {
        applyProfileSnapshot(cpus, gpu, fan, autoTdp, null, null, "profile");
    }

    public synchronized void applyProfileSnapshot(List<Models.CpuClusterTarget> cpus,
                                                  Models.GpuTarget gpu,
                                                  Models.FanConfig fan,
                                                  Models.AutoTdpConfig autoTdp,
                                                  String presetTag) {
        applyProfileSnapshot(cpus, gpu, fan, autoTdp, null, null, presetTag);
    }

    public synchronized void applyProfileSnapshot(List<Models.CpuClusterTarget> cpus,
                                                  Models.GpuTarget gpu,
                                                  Models.FanConfig fan,
                                                  Models.AutoTdpConfig autoTdp,
                                                  Models.ThermalControlConfig thermal,
                                                  String schedProf,
                                                  String presetTag) {
        if (cpus != null) {
            for (int i = 0; i < cpus.size() && i < cpuTargets.size(); i++) {
                cpuTargets.set(i, cpus.get(i).copy());
            }
        }
        if (gpu != null) {
            gpuTarget.minHz = gpu.minHz;
            gpuTarget.maxHz = gpu.maxHz;
            gpuTarget.governor = gpu.governor;
            gpuTarget.locked = gpu.locked;
        }
        applyAllTargetsHardware();
        if (fan != null && !"inherit".equalsIgnoreCase(fan.mode)) setFan(fan);
        if (schedProf != null && !schedProf.isEmpty() && sysfs.getCaps().canControl) {
            setSchedProfile(schedProf);
        }
        if (thermal != null) {
            if (sysfs.getCaps().canControl) {
                setThermalControl(thermal);
            } else {
                thermalControl = thermal.copy();
                syncUnifiedThermalPowerWall(thermal.cruiseSocTempC, thermal.cruiseMaxPowerW);
            }
        }
        if (autoTdp != null) {
            setAutoTdp(autoTdp);
            if (this.autoTdpConfig.enabled) {
                autoTdpEngine.configureBounds(sysfs.getCaps(), cpuTargets, gpuTarget);
            }
        }
        activePreset = (presetTag != null && !presetTag.isEmpty()) ? presetTag : "profile";
        markTargetChanged();
    }

    public synchronized boolean setThermalControl(Models.ThermalControlConfig cfg) {
        if (cfg == null) return false;
        if (!sysfs.getCaps().canControl) return false;
        thermalControl.safetySocTempC = Models.clamp(cfg.safetySocTempC, 75, 98);
        thermalControl.safetyBatTempC = Models.clamp(cfg.safetyBatTempC, 40, 48);
        thermalControl.cruiseEnabled = cfg.cruiseEnabled;
        syncUnifiedThermalPowerWall(cfg.cruiseSocTempC, cfg.cruiseMaxPowerW);
        thermalControl.autoRecover = cfg.autoRecover;
        safetySocOverTicks = 0;
        safetyBatOverTicks = 0;
        pendingAutoRecover = false;
        coolRecoverTicks = 0;
        resetCruiseState();

        if (cfg.relaxEnabled) {
            thermalControl.relaxEnabled = true;
            thermalControl.safetyTripped = false;
            thermalControl.safetyMessage = "";
            thermalControl.cruiseStatus = thermalControl.cruiseEnabled ? "cruising" : "off";
            headroomInjectTicks = 0;
            SysfsReader.execQuick(
                    "stop thermal-engine; cmd thermalservice override-status 0; cmd thermalservice inject-temperature SKIN NONE skin 35.0",
                    1500);
            clearKernelThermalCaps();
            applyAllTargetsHardware();
            // Ensure active cooling is engaged when relaxing thermal wall
            if ("auto".equalsIgnoreCase(fanConfig.mode) && sysfs.getFanNode().available) {
                Models.FanConfig fc = new Models.FanConfig();
                fc.mode = "curve";
                fc.manualPct = this.fanConfig.manualPct;
                fc.maxPct = this.fanConfig.maxPct;
                fc.curve = Models.FanConfig.defaultBalancedCurve();
                setFan(fc);
            }
            markTargetChanged();
            return true;
        } else {
            disableThermalRelax("");
            markTargetChanged();
            return true;
        }
    }

    /**
     * Qualcomm SM8750P WALT & Android top-app uclamp gaming scheduler optimization.
     * Note: kernel WALT enforces sched_upmigrate >= sched_downmigrate, so we write downmigrate first when lowering,
     * and upmigrate first when raising!
     */
    public synchronized boolean setSchedProfile(String profile) {
        if (profile == null) return false;
        String p = profile.toLowerCase(java.util.Locale.US);
        if (!"stock".equals(p) && !"prime_balanced".equals(p) && !"prime_aggressive".equals(p)) {
            return false;
        }
        this.schedProfile = p;
        if (!sysfs.getCaps().canControl) return false;

        boolean hasWalt = new File("/proc/sys/walt/sched_boost").exists();
        if ("stock".equals(p)) {
            if (hasWalt) {
                writeSysfs("/proc/sys/walt/sched_boost", "0");
                writeWaltMigrate(95, 85);
                writeSysfs("/proc/sys/walt/sched_asymcap_boost", "0");
                writeSysfs("/proc/sys/walt/sched_min_task_util_for_boost", "51");
                applyWaltPolicyTunables(90, 0);
            }
            writeSysfs("/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive", "0");
            writeSysfs("/dev/cpuctl/top-app/cpu.uclamp.min", "0");
        } else if ("prime_balanced".equals(p)) {
            // Verified on Fit 8E: evenly splits heavy Main+Render across dual Prime cores without overheating
            if (hasWalt) {
                // Qualcomm WALT requires resetting sched_boost to 0 before switching between non-zero boost modes (1 <-> 2)
                writeSysfs("/proc/sys/walt/sched_boost", "0");
                writeWaltMigrate(65, 48);
                writeSysfs("/proc/sys/walt/sched_asymcap_boost", "1");
                writeSysfs("/proc/sys/walt/sched_min_task_util_for_boost", "40");
                writeSysfs("/proc/sys/walt/sched_boost", "2"); // Qualcomm conservative Prime boost
                applyWaltPolicyTunables(70, 6000);
            }
            writeSysfs("/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive", "1");
            writeSysfs("/dev/cpuctl/top-app/cpu.uclamp.min", "8");
        } else {
            // Aggressive dual-Prime placement (up/down 45/30): keeps UnityMain + RenderThread on cpu6/cpu7
            // and away from Job.Worker threads on C0 to cut moving-scene micro-hitches!
            if (hasWalt) {
                writeSysfs("/proc/sys/walt/sched_boost", "0");
                writeWaltMigrate(45, 30);
                writeSysfs("/proc/sys/walt/sched_asymcap_boost", "1");
                writeSysfs("/proc/sys/walt/sched_min_task_util_for_boost", "35");
                writeSysfs("/proc/sys/walt/sched_boost", "1");
                applyWaltPolicyTunables(60, 10000);
            }
            writeSysfs("/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive", "1");
            writeSysfs("/dev/cpuctl/top-app/cpu.uclamp.min", "15");
        }
        return true;
    }

    /**
     * Reversible zero-idle-overhead frame-pacing tweaks:
     * 1) Lower vm.swappiness (100 -> 15) & vfs_cache_pressure (100 -> 50) to prevent ZRAM swap-thrash / allocstall hitches.
     * 2) Unlock Qualcomm bwmon-llcc max_freq ceiling (e.g. 806MHz -> 1211MHz) without raising min_freq,
     *    giving on-demand system cache headroom during open-world asset streaming at 0W idle cost.
     * 3) Raise KGSL msm-adreno-tz devfreq/mod_percent (100 -> 145..200) so Adreno scales up eagerly at 60-68% busy
     *    instead of stalling at 734MHz / 80% busy and dropping 33.3ms frames (still idles down in menus!).
     */
    private void applySystemStabilityTweaks(boolean enable, int gpuModPercent) {
        if (!sysfs.getCaps().canControl) return;
        if (enable) {
            if (!sysTweaksApplied) {
                if (!loadBootStockSysTweaks()) {
                    origSwappiness = SysfsReader.readSmallFile("/proc/sys/vm/swappiness");
                    origVfsCachePressure = SysfsReader.readSmallFile("/proc/sys/vm/vfs_cache_pressure");
                    origGpuModPercent = SysfsReader.readSmallFile("/sys/class/kgsl/kgsl-3d0/devfreq/mod_percent");
                    origLlccBwmonMax.clear();
                    File llccDir = new File("/sys/devices/system/cpu/bus_dcvs/LLCC");
                    File[] children = llccDir.listFiles();
                    if (children != null) {
                        for (File sub : children) {
                            if (sub.isDirectory() && sub.getName().contains("bwmon-llcc")) {
                                File maxF = new File(sub, "max_freq");
                                if (maxF.isFile()) {
                                    String cur = SysfsReader.readSmallFile(maxF.getPath());
                                    if (!cur.isEmpty()) origLlccBwmonMax.put(maxF.getPath(), cur);
                                }
                            }
                        }
                    }
                    saveBootStockSysTweaks();
                }
                sysTweaksApplied = true;
            }
            writeSysfs("/proc/sys/vm/swappiness", "15");
            writeSysfs("/proc/sys/vm/vfs_cache_pressure", "50");
            if (sysfs.getCaps().gpu.available) {
                writeSysfs("/sys/class/kgsl/kgsl-3d0/devfreq/mod_percent",
                        String.valueOf(Models.clamp(gpuModPercent, 80, 220)));
            }

            long maxLlcc = parseMaxLongFromWhitespace(
                    SysfsReader.readSmallFile("/sys/devices/system/cpu/bus_dcvs/LLCC/available_frequencies"));
            if (maxLlcc > 0L) {
                String maxStr = String.valueOf(maxLlcc);
                for (String path : origLlccBwmonMax.keySet()) {
                    writeSysfs(path, maxStr);
                }
            }
        } else {
            boolean loaded = sysTweaksApplied || loadBootStockSysTweaks();
            if (loaded) {
                writeSysfs("/proc/sys/vm/swappiness", origSwappiness.isEmpty() ? "100" : origSwappiness);
                writeSysfs("/proc/sys/vm/vfs_cache_pressure", origVfsCachePressure.isEmpty() ? "100" : origVfsCachePressure);
                if (sysfs.getCaps().gpu.available) {
                    writeSysfs("/sys/class/kgsl/kgsl-3d0/devfreq/mod_percent",
                            origGpuModPercent.isEmpty() ? "100" : origGpuModPercent);
                }
                for (java.util.Map.Entry<String, String> e : origLlccBwmonMax.entrySet()) {
                    if (e.getValue() != null && !e.getValue().isEmpty()) {
                        writeSysfs(e.getKey(), e.getValue());
                    }
                }
                sysTweaksApplied = false;
            }
        }
    }

    private static final String STOCK_TWEAKS_CACHE_PATH = "/data/local/tmp/pocketperf/stock_sys_tweaks.props";

    private boolean loadBootStockSysTweaks() {
        try {
            File f = new File(STOCK_TWEAKS_CACHE_PATH);
            if (!f.isFile()) return false;
            String curBoot = SysfsReader.readSmallFile("/proc/sys/kernel/random/boot_id");
            if (curBoot.isEmpty()) return false;
            String raw = SysfsReader.readSmallFile(f.getPath());
            if (raw.isEmpty()) return false;
            String savedBoot = "";
            String sw = "";
            String vfs = "";
            String mod = "";
            java.util.Map<String, String> llcc = new java.util.LinkedHashMap<>();
            for (String line : raw.split("\n")) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                if ("boot_id".equals(k)) savedBoot = v;
                else if ("swappiness".equals(k)) sw = v;
                else if ("vfs_cache_pressure".equals(k)) vfs = v;
                else if ("gpu_mod_percent".equals(k)) mod = v;
                else if (k.startsWith("llcc:")) llcc.put(k.substring(5), v);
            }
            if (!curBoot.equals(savedBoot)) return false;
            origSwappiness = sw;
            origVfsCachePressure = vfs;
            origGpuModPercent = mod;
            origLlccBwmonMax.clear();
            origLlccBwmonMax.putAll(llcc);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void saveBootStockSysTweaks() {
        try {
            String curBoot = SysfsReader.readSmallFile("/proc/sys/kernel/random/boot_id");
            if (curBoot.isEmpty()) return;
            File f = new File(STOCK_TWEAKS_CACHE_PATH);
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            StringBuilder sb = new StringBuilder();
            sb.append("boot_id=").append(curBoot).append('\n');
            sb.append("swappiness=").append(origSwappiness).append('\n');
            sb.append("vfs_cache_pressure=").append(origVfsCachePressure).append('\n');
            sb.append("gpu_mod_percent=").append(origGpuModPercent).append('\n');
            for (java.util.Map.Entry<String, String> e : origLlccBwmonMax.entrySet()) {
                sb.append("llcc:").append(e.getKey()).append('=').append(e.getValue()).append('\n');
            }
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    public static long parseMaxLongFromWhitespace(String raw) {
        if (raw == null || raw.isEmpty()) return 0L;
        long best = 0L;
        for (String tok : raw.trim().split("\\s+")) {
            long v = SysfsReader.parseLongSafe(tok, 0L);
            if (v > best) best = v;
        }
        return best;
    }

    private void writeWaltMigrate(int up, int down) {
        // Safely handles both raising (up first) and lowering (down first) under WALT's up >= down invariant
        writeSysfs("/proc/sys/walt/sched_downmigrate", String.valueOf(down));
        writeSysfs("/proc/sys/walt/sched_upmigrate", String.valueOf(up));
        writeSysfs("/proc/sys/walt/sched_downmigrate", String.valueOf(down));
    }

    private void applyWaltPolicyTunables(int hispeedLoad, int downRateLimitUs) {
        for (Models.CpuClusterInfo ci : sysfs.getCaps().cpuClusters) {
            File waltDir = new File(ci.policyPath, "walt");
            if (waltDir.isDirectory()) {
                writeSysfs(new File(waltDir, "hispeed_load").getPath(), String.valueOf(hispeedLoad));
                writeSysfs(new File(waltDir, "down_rate_limit_us").getPath(), String.valueOf(downRateLimitUs));
            }
        }
    }

    public synchronized void restoreThermalOnShutdown() {
        thermalHelperExec.shutdownNow();
        releaseFanShield();
        applySystemStabilityTweaks(false, 100);
        if (!"stock".equals(schedProfile)) {
            setSchedProfile("stock");
        }
        if (thermalControl.relaxEnabled || thermalControl.safetyTripped) {
            disableThermalRelax("");
        }
    }

    private void ensureCruiseClusterArray() {
        int n = Math.max(1, sysfs.getCaps().cpuClusters.size());
        if (cruiseClusterTrimSteps.length != n) {
            cruiseClusterTrimSteps = new int[n];
        }
        if (emaCruiseClusterLoad.length != n) {
            emaCruiseClusterLoad = new double[n];
            java.util.Arrays.fill(emaCruiseClusterLoad, -1.0);
        }
    }

    private boolean hasAnyClusterTrim() {
        for (int s : cruiseClusterTrimSteps) {
            if (s > 0) return true;
        }
        return false;
    }

    private void resetCruiseState() {
        cruiseTickCounter = 0;
        cruiseCoolHoldTicks = 0;
        cruiseGpuTrimCooldown = 0;
        ensureCruiseClusterArray();
        java.util.Arrays.fill(cruiseClusterTrimSteps, 0);
        java.util.Arrays.fill(emaCruiseClusterLoad, -1.0);
        cruiseGpuTrimSteps = 0;
        emaCruiseSocC = -1.0;
        emaCruisePowerW = -1.0;
    }

    private void disableThermalRelax(String tripMessage) {
        thermalControl.relaxEnabled = false;
        if (tripMessage != null && !tripMessage.isEmpty()) {
            thermalControl.safetyTripped = true;
            thermalControl.safetyMessage = tripMessage;
            pendingAutoRecover = thermalControl.autoRecover;
            coolRecoverTicks = 0;
            thermalControl.cruiseStatus = pendingAutoRecover ? "waiting_cool" : "off";
        } else {
            thermalControl.safetyTripped = false;
            thermalControl.safetyMessage = "";
            pendingAutoRecover = false;
            coolRecoverTicks = 0;
            thermalControl.cruiseStatus = "off";
        }
        resetCruiseState();
        SysfsReader.execQuick("cmd thermalservice reset; start thermal-engine", 1500);
        markTargetChanged();
    }

    private void clearKernelThermalCaps() {
        if (sysfs.getCaps().gpu.available) {
            for (String p : sysfs.getGpuCoolingCurPaths()) {
                writeSysfs(p, "0");
            }
            writeSysfs("/sys/class/kgsl/kgsl-3d0/max_pwrlevel", "0");
            writeSysfs("/sys/class/kgsl/kgsl-3d0/thermal_pwrlevel", "0");
        }
        for (String p : sysfs.getCpuCoolingCurPaths()) {
            writeSysfs(p, "0");
        }
    }

    /**
     * C^1-continuous physical CMOS Vmin-knee quadratic power model fitted from 78 pure-battery SM8750P points:
     *   P(f_GHz) = k0 * f + a2 * max(0, f - f0)^2
     *   Marginal Watts per +1% performance: M(f, u) = u * (f / 100) * (k0 + 2 * a2 * max(0, f - f0))
     * Normalized by domain Fmax so it generalizes cleanly across Snapdragon handhelds (SM8750/SM8650/etc.).
     * @param domainType 0 = C0 Perf (6C), 1 = C1 Prime (2C), 2 = GPU Adreno
     */
    public static double evalQuadraticMarginalWPer1Pct(double fGhz, double fMaxGhz, double loadPct, int domainType) {
        double refF;
        double k0;
        double a2;
        double f0;
        if (domainType == 0) {
            refF = (fMaxGhz > 0.2) ? (fGhz / fMaxGhz) * 3.5328 : fGhz;
            k0 = 1.2263; a2 = 3.9829; f0 = 2.191;
        } else if (domainType == 1) {
            refF = (fMaxGhz > 0.2) ? (fGhz / fMaxGhz) * 4.3200 : fGhz;
            k0 = 0.7491; a2 = 2.9547; f0 = 2.678;
        } else {
            refF = (fMaxGhz > 0.2) ? (fGhz / fMaxGhz) * 1.1000 : fGhz;
            k0 = 5.5398; a2 = 36.1988; f0 = 0.664;
        }
        double d = Math.max(0.0, refF - f0);
        double dpDf = k0 + 2.0 * a2 * d;
        double u = Math.max(0.12, Math.min(1.0, loadPct / 100.0));
        return u * (refF / 100.0) * dpDf;
    }

    /**
     * Marginal-Cost Optimal DVFS & Asymmetric Thermal Cruise controller (unit-tested in host JVM).
     * Uses the fitted C^1 CMOS quadratic energy model to trim ONLY the domain with the highest
     * Marginal-Watts-Saved / Bottleneck-Weight ratio (cutting voltage cliffs while protecting full-load GPU
     * and high-IPC Prime C1), and recovers the highest Bottleneck-Weight / Marginal-Watts domain first.
     * Returns int[N + 2]: [nextTrim_0, ..., nextTrim_{N-1}, nextGpuTrim, actionCode]
     *   actionCode: 0 = hold, 1 = trim CPU cluster, 2 = trim GPU, 3 = recover
     */
    public static int[] computeMarginalCruiseStep(
            double emaSocC, double gpuTempC, double gpuLoadPct,
            double gpuCurMhz, double gpuMaxMhz, double emaPowerW,
            int targetSocC, double maxPowerW,
            double[] clusterTempsC, double[] clusterLoadsPct,
            double[] clusterCurMhz, double[] clusterMaxMhz,
            int[] clusterCoreCounts,
            int[] curClusterTrim, int[] maxClusterTrim,
            int curGpuTrim, int maxGpuTrim,
            boolean coolReady) {
        int n = curClusterTrim.length;
        int[] out = new int[n + 2];
        System.arraycopy(curClusterTrim, 0, out, 0, n);
        out[n] = curGpuTrim;
        out[n + 1] = 0;

        boolean overTemp = emaSocC > (targetSocC + 1.0);
        boolean overPower = maxPowerW > 2.0 && emaPowerW > (maxPowerW + 0.6);

        if (overTemp || overPower) {
            double maxCpuT = 0.0;
            double minCpuT = 999.0;
            for (int i = 0; i < n; i++) {
                double t = (i < clusterTempsC.length && clusterTempsC[i] > 5.0) ? clusterTempsC[i] : emaSocC;
                if (t > maxCpuT) maxCpuT = t;
                if (t < minCpuT) minCpuT = t;
            }
            if (minCpuT > 500.0) minCpuT = maxCpuT;

            // Evaluate each CPU cluster's Marginal-Cost / Bottleneck-Weight trim score
            int bestCpuIdx = -1;
            double bestCpuScore = -1e9;
            for (int i = 0; i < n; i++) {
                if (curClusterTrim[i] >= maxClusterTrim[i]) continue;
                double t = (i < clusterTempsC.length && clusterTempsC[i] > 5.0) ? clusterTempsC[i] : emaSocC;
                double load = (i < clusterLoadsPct.length) ? clusterLoadsPct[i] : 50.0;
                int cores = (i < clusterCoreCounts.length) ? clusterCoreCounts[i] : 2;
                double fMaxGhz = (i < clusterMaxMhz.length && clusterMaxMhz[i] > 200.0)
                        ? clusterMaxMhz[i] / 1000.0 : (i == 0 ? 3.5328 : 4.320);
                double fCurGhz = (i < clusterCurMhz.length && clusterCurMhz[i] > 200.0)
                        ? clusterCurMhz[i] / 1000.0 : fMaxGhz * 0.80;

                int domType = (i == 0 || cores >= 4) ? 0 : 1;
                // Only hold Prime C1 at its Vmin knee (2.68GHz ref) when GPU is NOT already saturated (<92% load):
                // in 99% GPU-bound workloads (Wild Life / GPU-limited 3D), letting C1 drop to 2246MHz frees ~0.7W / 1.6C for higher GPU clocks!
                double refFGhz = (fMaxGhz > 0.2) ? (fCurGhz / fMaxGhz) * (domType == 0 ? 3.5328 : 4.3200) : fCurGhz;
                if (domType == 1 && gpuLoadPct < 92.0 && load >= 75.0 && refFGhz <= 2.68 && t < targetSocC) {
                    continue;
                }
                // Evaluate package voltage-cliff cost without penalizing a busy bottleneck core 3x against light C0
                double effLoadForCost = (domType == 0) ? Math.max(load, 40.0) : load;
                double margW = evalQuadraticMarginalWPer1Pct(fCurGhz, fMaxGhz, effLoadForCost, domType);

                // Bottleneck protection weight w_i: strongly protect busy Prime C1 while C0 is still above Vmin!
                double w = 1.0;
                if (load < 20.0) {
                    w = 0.35; // light/idle cluster burning unneeded voltage -> easy trim
                } else if (i == 0 && load < 50.0) {
                    w = 0.55; // lightly-loaded 6-core C0 above Vmin -> shed package heat here BEFORE cutting Prime!
                } else if (i > 0 && load >= 65.0 && t < targetSocC + 4.0) {
                    w = 5.0;  // active single-thread frame-time bottleneck (moving scenes!) -> shield fiercely
                } else if (i > 0 && load >= 45.0 && t < targetSocC + 3.0) {
                    w = 3.0;  // protect high-IPC Prime (+27.7% IPC) main thread unless Prime itself is critically hot
                }
                if (t >= targetSocC + 3.5) {
                    w *= 0.45; // genuine single-cluster thermal hotspot override
                }

                // Only apply tempBoost when a cluster actually exceeds targetSocC (never punish warm busy Prime vs cool idle C0!)
                double tempBoost = 1.0 + Math.max(0.0, t - targetSocC) * 0.14;
                double stepBalance = 1.0 / (1.0 + 0.18 * curClusterTrim[i]);
                double score = (margW / w) * tempBoost * stepBalance;
                if (score > bestCpuScore) {
                    bestCpuScore = score;
                    bestCpuIdx = i;
                }
            }

            // Evaluate GPU's Marginal-Cost / Bottleneck-Weight trim score
            boolean canTrimGpu = curGpuTrim < maxGpuTrim;
            if (canTrimGpu) {
                double gMaxGhz = (gpuMaxMhz > 100.0) ? gpuMaxMhz / 1000.0 : 1.100;
                double gCurGhz = (gpuCurMhz > 100.0) ? gpuCurMhz / 1000.0 : gMaxGhz * 0.90;
                double margGpu = evalQuadraticMarginalWPer1Pct(gCurGhz, gMaxGhz, gpuLoadPct, 2);

                // Strongly protect full-load GPU (>=88%) until spare CPU headroom is trimmed first;
                // only bypass CPU trimming when GPU is non-bottleneck (<88%) OR approaching critical safety cutoff (>= targetSocC + 4.5C)
                double wGpu = (gpuLoadPct >= 88.0) ? 3.4 : (gpuLoadPct >= 65.0 ? 1.8 : 0.7);
                boolean gpuCriticalHotspot = gpuTempC >= targetSocC + 4.5 && gpuTempC > maxCpuT + 3.0;
                boolean gpuNonBottleneckHotspot = gpuLoadPct < 88.0 && gpuTempC > maxCpuT + 4.5 && gpuTempC > targetSocC + 2.0;
                if (gpuCriticalHotspot || gpuNonBottleneckHotspot) wGpu *= 0.45;
                double gpuScore = (margGpu / wGpu) * (1.0 / (1.0 + 0.25 * curGpuTrim));

                boolean gpuExtremeCliff = (gCurGhz >= gMaxGhz * 0.98) && (gpuLoadPct < 92.0);
                if (bestCpuIdx < 0 || gpuCriticalHotspot || gpuNonBottleneckHotspot || (gpuExtremeCliff && gpuScore > bestCpuScore)) {
                    out[n] = curGpuTrim + 1;
                    out[n + 1] = 2;
                    return out;
                }
            }

            if (bestCpuIdx >= 0) {
                out[bestCpuIdx] = curClusterTrim[bestCpuIdx] + 1;
                out[n + 1] = 1;
                return out;
            }
            out[n + 1] = curGpuTrim > 0 ? 2 : 1;
            return out;
        }

        if (coolReady) {
            // Priority 0: Only recover a starved Prime cluster (<2.60GHz ref) ahead of GPU when GPU is NOT already 92%+ bottlenecked
            if (gpuLoadPct < 92.0) {
                for (int i = 1; i < n; i++) {
                    if (curClusterTrim[i] <= 0) continue;
                    double load = (i < clusterLoadsPct.length) ? clusterLoadsPct[i] : 0.0;
                    double fMaxGhz = (i < clusterMaxMhz.length && clusterMaxMhz[i] > 200.0)
                            ? clusterMaxMhz[i] / 1000.0 : 4.320;
                    double fCurGhz = (i < clusterCurMhz.length && clusterCurMhz[i] > 200.0)
                            ? clusterCurMhz[i] / 1000.0 : fMaxGhz * 0.70;
                    double refFGhz = (fMaxGhz > 0.2) ? (fCurGhz / fMaxGhz) * 4.3200 : fCurGhz;
                    if (load >= 80.0 && refFGhz < 2.60) {
                        out[i] = curClusterTrim[i] - 1;
                        out[n + 1] = 3;
                        return out;
                    }
                }
            }
            // Priority 1: Restore bottleneck GPU first to maximize FPS
            if (curGpuTrim > 0) {
                out[n] = curGpuTrim - 1;
                out[n + 1] = 3;
                return out;
            }
            // Priority 2: Restore the trimmed CPU cluster with highest Load / Marginal-Watts gain (w_i / M_i)
            int bestRec = -1;
            double bestGain = -1.0;
            for (int i = 0; i < n; i++) {
                if (curClusterTrim[i] <= 0) continue;
                double load = (i < clusterLoadsPct.length) ? clusterLoadsPct[i] : 0.0;
                int cores = (i < clusterCoreCounts.length) ? clusterCoreCounts[i] : 2;
                double fMaxGhz = (i < clusterMaxMhz.length && clusterMaxMhz[i] > 200.0)
                        ? clusterMaxMhz[i] / 1000.0 : (i == 0 ? 3.5328 : 4.320);
                double fCurGhz = (i < clusterCurMhz.length && clusterCurMhz[i] > 200.0)
                        ? clusterCurMhz[i] / 1000.0 : fMaxGhz * 0.70;
                int domType = (i == 0 || cores >= 4) ? 0 : 1;
                double margW = Math.max(0.005, evalQuadraticMarginalWPer1Pct(fCurGhz, fMaxGhz, Math.max(20.0, load), domType));
                double primeBonus = (i > 0 && load >= 35.0) ? 1.35 : 1.0; // +27.7% IPC Prime boost priority
                double gain = (Math.max(5.0, load) * primeBonus) / margW;
                if (gain > bestGain) {
                    bestGain = gain;
                    bestRec = i;
                }
            }
            if (bestRec >= 0) {
                out[bestRec] = curClusterTrim[bestRec] - 1;
                out[n + 1] = 3;
                return out;
            }
        }
        return out;
    }

    /** Backwards-compatible asymmetric wrapper (estimates nominal clocks from SM8750P defaults for legacy tests) */
    public static int[] computeAsymmetricCruiseStep(
            double emaSocC, double gpuTempC, double gpuLoadPct, double emaPowerW,
            int targetSocC, double maxPowerW,
            double[] clusterTempsC, double[] clusterLoadsPct, int[] clusterCoreCounts,
            int[] curClusterTrim, int[] maxClusterTrim,
            int curGpuTrim, int maxGpuTrim,
            boolean coolReady) {
        int n = curClusterTrim.length;
        double[] cCur = new double[n];
        double[] cMax = new double[n];
        for (int i = 0; i < n; i++) {
            cMax[i] = (i == 0) ? 3532.8 : 4320.0;
            cCur[i] = (i == 0) ? Math.max(1996.8, 2918.4 - curClusterTrim[i] * 170.0)
                    : Math.max(2246.4, 3072.0 - curClusterTrim[i] * 200.0);
        }
        return computeMarginalCruiseStep(
                emaSocC, gpuTempC, gpuLoadPct, 1050.0, 1100.0, emaPowerW,
                targetSocC, maxPowerW,
                clusterTempsC, clusterLoadsPct, cCur, cMax, clusterCoreCounts,
                curClusterTrim, maxClusterTrim, curGpuTrim, maxGpuTrim, coolReady);
    }

    /** Backwards-compatible wrapper for legacy unit tests */
    public static int[] computeCruiseStep(
            double emaSocC, double cpuTempC, double gpuTempC, double gpuLoadPct, double emaPowerW,
            int targetSocC, double maxPowerW,
            int curCpuTrim, int maxCpuTrim,
            int curGpuTrim, int maxGpuTrim,
            boolean coolReady) {
        int[] r = computeAsymmetricCruiseStep(
                emaSocC, gpuTempC, gpuLoadPct, emaPowerW, targetSocC, maxPowerW,
                new double[] { cpuTempC }, new double[] { 55.0 }, new int[] { 6 },
                new int[] { curCpuTrim }, new int[] { maxCpuTrim },
                curGpuTrim, maxGpuTrim, coolReady);
        return new int[] { r[0], r[1], r[2] };
    }

    /**
     * Called on every telemetry tick by DaemonMain to execute Thermal Safety Watchdog, Auto-Recovery,
     * Thermal Cruise, Auto-TDP, Skin-linked Fan Curve, and Anti-Override Guard.
     */
    public synchronized boolean onTelemetryTick(Models.TelemetrySample sample) {
        boolean stateChanged = false;
        if (!sysfs.getCaps().canControl) {
            sample.autoTdpStatus = "readonly";
            return false;
        }

        // 0. Thermal Relax Safety Watchdog & Auto-Recovery after cool-down
        sample.thermalThrottle.thermalEngineRunning = !thermalControl.relaxEnabled;
        if (thermalControl.relaxEnabled) {
            boolean socOver = sample.tempsC.soc >= thermalControl.safetySocTempC;
            boolean socEmergency = sample.tempsC.soc >= 101.0;
            boolean batOver = sample.tempsC.battery >= thermalControl.safetyBatTempC;
            if (socOver) safetySocOverTicks++; else safetySocOverTicks = 0;
            if (batOver) safetyBatOverTicks++; else safetyBatOverTicks = 0;

            if (socEmergency || safetySocOverTicks >= 6 || safetyBatOverTicks >= 4) {
                String msg = String.format(java.util.Locale.US,
                        "持续高温触发安全保护 (SoC %.1f°C / 电池 %.1f°C)，已恢复原厂温控%s",
                        sample.tempsC.soc, sample.tempsC.battery,
                        thermalControl.autoRecover ? "（降温至<80°C后将自动恢复巡航）" : "并满转风扇");
                safetySocOverTicks = 0;
                safetyBatOverTicks = 0;
                disableThermalRelax(msg);
                applyFanPercent(100);
                stateChanged = true;
            } else if (sample.thermalThrottle.throttled) {
                // Re-clear cooling_device / thermal_pwrlevel if thermal-hal pushed back
                clearKernelThermalCaps();
                applyEffectiveTargetsHardware();
            }
            // Keep Android 16 PowerManager.getThermalHeadroom() <= 0.50 (prevents ADPF hidden 60FPS / DRS clamp)
            // Runs asynchronously every ~5s so the 500ms telemetry loop suffers zero latency!
            headroomInjectTicks++;
            if (headroomInjectTicks >= 10) {
                headroomInjectTicks = 0;
                if (thermalInjectInFlight.compareAndSet(false, true)) {
                    thermalHelperExec.execute(() -> {
                        try {
                            SysfsReader.execQuick(
                                    "cmd thermalservice inject-temperature SKIN NONE skin 35.0", 600);
                        } finally {
                            thermalInjectInFlight.set(false);
                        }
                    });
                }
            }
        } else {
            headroomInjectTicks = 0;
            safetySocOverTicks = 0;
            safetyBatOverTicks = 0;
            // Check auto-recovery after cool-down
            if (thermalControl.safetyTripped && pendingAutoRecover && thermalControl.autoRecover) {
                double recSoc = Math.min(80.0, thermalControl.safetySocTempC - 14.0);
                double recBat = Math.min(41.0, thermalControl.safetyBatTempC - 4.0);
                if (sample.tempsC.soc > 5.0 && sample.tempsC.soc <= recSoc && sample.tempsC.battery <= recBat) {
                    coolRecoverTicks++;
                    if (coolRecoverTicks >= 6) {
                        pendingAutoRecover = false;
                        coolRecoverTicks = 0;
                        thermalControl.relaxEnabled = true;
                        thermalControl.safetyTripped = false;
                        thermalControl.safetyMessage = "";
                        resetCruiseState();
                        // Re-enter with gentle C0 trim (keep Prime C1 healthy) so SoC settles smoothly in cruise band
                        if (cruiseClusterTrimSteps.length > 0) cruiseClusterTrimSteps[0] = 2;
                        thermalControl.cruiseStatus = thermalControl.cruiseEnabled ? "cruising" : "off";
                        headroomInjectTicks = 0;
                        SysfsReader.execQuick(
                                "stop thermal-engine; cmd thermalservice override-status 0; cmd thermalservice inject-temperature SKIN NONE skin 35.0",
                                1500);
                        clearKernelThermalCaps();
                        applyEffectiveTargetsHardware();
                        stateChanged = true;
                    }
                } else {
                    coolRecoverTicks = 0;
                }
            }
        }

        // 0.5 Update Thermal Cruise EMAs
        if (sample.tempsC.soc > 5.0) {
            emaCruiseSocC = (emaCruiseSocC < 0.0) ? sample.tempsC.soc : (emaCruiseSocC * 0.65 + sample.tempsC.soc * 0.35);
        }
        if (sample.power != null && sample.power.systemW >= 0.0) {
            emaCruisePowerW = (emaCruisePowerW < 0.0) ? sample.power.systemW : (emaCruisePowerW * 0.65 + sample.power.systemW * 0.35);
        }
        ensureCruiseClusterArray();
        for (int i = 0; i < emaCruiseClusterLoad.length && i < sample.cpuClusters.size(); i++) {
            double rawL = sample.cpuClusters.get(i).loadPct;
            emaCruiseClusterLoad[i] = (emaCruiseClusterLoad[i] < 0.0)
                    ? rawL : (emaCruiseClusterLoad[i] * 0.65 + rawL * 0.35);
        }

        // 1. Auto-TDP closed-loop frequency control OR Thermal Cruise + Manual Anti-Override Guard
        //    (Both share the unified global temperature & power wall via syncUnifiedThermalPowerWall.)
        if (autoTdpConfig.enabled) {
            AutoTdpEngine.StepDecision decision = autoTdpEngine.tick(autoTdpConfig, sample);
            sample.autoTdpStatus = decision.status;
            if (thermalControl.relaxEnabled && thermalControl.cruiseEnabled) {
                String cs = ("thermal_cap".equals(decision.status) || "power_cap".equals(decision.status))
                        ? "trimming_cpu" : "cruising";
                if (!cs.equals(thermalControl.cruiseStatus)) {
                    thermalControl.cruiseStatus = cs;
                    stateChanged = true;
                }
            }
            if (decision.changed) {
                applyAutoTdpDecision(decision);
                markTargetChanged();
            } else if (guardEnabled && !decision.clusterMaxIdx.isEmpty()) {
                if (enforceAutoTdpDecisionGuard(decision, sample)) {
                    stateChanged = true;
                }
            }
        } else {
            sample.autoTdpStatus = "off";
            // Run smooth Thermal Cruise closed-loop controller when Relax + Cruise are both ON
            if (thermalControl.relaxEnabled && thermalControl.cruiseEnabled && emaCruiseSocC > 5.0) {
                if (runManualThermalCruiseTick(sample)) {
                    stateChanged = true;
                }
            } else if (!pendingAutoRecover && !"off".equals(thermalControl.cruiseStatus)) {
                thermalControl.cruiseStatus = "off";
                if (hasAnyClusterTrim() || cruiseGpuTrimSteps > 0) {
                    resetCruiseState();
                    applyAllTargetsHardware();
                    markTargetChanged();
                }
                stateChanged = true;
            }
            // 2. Anti-override guard (respects active Thermal Cruise effective ceilings & post-change grace window!)
            if (guardEnabled) {
                if (enforceGuard(sample)) {
                    stateChanged = true;
                }
            }
        }

        // 3. Skin + SoC dual-input fan curve with user maxPct ceiling
        //    (If hardware safety watchdog just tripped above 95C, hold 100% cooling until SoC drops <= 80C!)
        boolean safetyCoolingHold = thermalControl.safetyTripped
                && (sample.tempsC.soc > 80.0 || sample.tempsC.battery > 41.0);
        if (sysfs.getFanNode().available && safetyCoolingHold) {
            if (lastAppliedFanPct != 100) {
                applyFanPercent(100);
            }
        } else if (sysfs.getFanNode().available && "curve".equalsIgnoreCase(fanConfig.mode)) {
            double baseSoc = sample.tempsC.soc > 5.0 ? sample.tempsC.soc : sample.tempsC.battery;
            double effTemp = Models.FanConfig.computeEffectiveFanTemp(baseSoc, sample.tempsC.skin);
            if (effTemp > 5.0) {
                smoothedFanTempC = smoothedFanTempC * 0.65 + effTemp * 0.35;
                boolean emergencyHot = thermalControl.relaxEnabled
                        && (sample.tempsC.soc >= thermalControl.safetySocTempC - 2
                            || sample.tempsC.skin >= 52.0
                            || sample.tempsC.battery >= thermalControl.safetyBatTempC - 1);
                int desiredPct = computeEffectiveFanPct(fanConfig, smoothedFanTempC, emergencyHot);
                if (lastAppliedFanPct < 0 || Math.abs(desiredPct - lastAppliedFanPct) >= 3) {
                    applyFanPercent(desiredPct);
                }
            }
        } else if (sysfs.getFanNode().available && "manual".equalsIgnoreCase(fanConfig.mode)) {
            boolean emergencyHot = thermalControl.relaxEnabled
                    && (sample.tempsC.soc >= thermalControl.safetySocTempC - 2
                        || sample.tempsC.skin >= 52.0
                        || sample.tempsC.battery >= thermalControl.safetyBatTempC - 1);
            int desiredPct = computeEffectiveFanPct(fanConfig, smoothedFanTempC, emergencyHot);
            if (lastAppliedFanPct != desiredPct || (!fanShieldMounted && guardEnabled && Math.abs(sample.fan.pct - desiredPct) >= 4)) {
                applyFanPercent(desiredPct);
            }
        }
        return stateChanged;
    }

    private void applyAutoTdpDecision(AutoTdpEngine.StepDecision d) {
        Models.DeviceCaps caps = sysfs.getCaps();
        for (int i = 0; i < d.clusterMaxIdx.size() && i < caps.cpuClusters.size(); i++) {
            Models.CpuClusterInfo ci = caps.cpuClusters.get(i);
            int idx = Models.clamp(d.clusterMaxIdx.get(i), 0, ci.availableFreqsKhz.size() - 1);
            int targetMax = ci.availableFreqsKhz.get(idx);
            int userMin = (i < cpuTargets.size() && cpuTargets.get(i).minKhz > 0)
                    ? cpuTargets.get(i).minKhz : ci.availableFreqsKhz.get(0);
            int targetMin = Math.min(userMin, targetMax);
            writeCpuFreqSafe(ci.policyPath, targetMin, targetMax);
        }
        if (caps.gpu.available && d.gpuMaxIdx >= 0 && !caps.gpu.availableFreqsHz.isEmpty()) {
            int gIdx = Models.clamp(d.gpuMaxIdx, 0, caps.gpu.availableFreqsHz.size() - 1);
            long gMax = caps.gpu.availableFreqsHz.get(gIdx);
            long userGMin = gpuTarget.minHz > 0 ? gpuTarget.minHz : caps.gpu.availableFreqsHz.get(0);
            long gMin = Math.min(userGMin, gMax);
            applyGpuHardware(gMin, gMax, gpuTarget.governor);
        }
    }

    private boolean enforceAutoTdpDecisionGuard(AutoTdpEngine.StepDecision d, Models.TelemetrySample sample) {
        if (shouldSkipGuardForRecentChange(sample.sampledMonoNs, lastTargetChangeNs, System.nanoTime(), guardGraceNs)) {
            return false;
        }
        boolean overridden = false;
        Models.DeviceCaps caps = sysfs.getCaps();
        for (int i = 0; i < d.clusterMaxIdx.size() && i < caps.cpuClusters.size() && i < sample.cpuClusters.size(); i++) {
            Models.CpuClusterInfo ci = caps.cpuClusters.get(i);
            int idx = Models.clamp(d.clusterMaxIdx.get(i), 0, ci.availableFreqsKhz.size() - 1);
            int targetMax = ci.availableFreqsKhz.get(idx);
            int userMin = (i < cpuTargets.size() && cpuTargets.get(i).minKhz > 0)
                    ? cpuTargets.get(i).minKhz : ci.availableFreqsKhz.get(0);
            int targetMin = Math.min(userMin, targetMax);
            if (Math.abs(sample.cpuClusters.get(i).maxKhz - targetMax) > 50_000) {
                int liveMax = SysfsReader.parseIntSafe(SysfsReader.readSmallFile(ci.policyPath + "/scaling_max_freq"), targetMax);
                if (Math.abs(liveMax - targetMax) > 50_000) {
                    overrideCount++;
                    overridden = true;
                    writeCpuFreqSafe(ci.policyPath, targetMin, targetMax);
                }
            }
        }
        if (caps.gpu.available && d.gpuMaxIdx >= 0 && !caps.gpu.availableFreqsHz.isEmpty()) {
            int gIdx = Models.clamp(d.gpuMaxIdx, 0, caps.gpu.availableFreqsHz.size() - 1);
            long gMax = caps.gpu.availableFreqsHz.get(gIdx);
            long userGMin = gpuTarget.minHz > 0 ? gpuTarget.minHz : caps.gpu.availableFreqsHz.get(0);
            long gMin = Math.min(userGMin, gMax);
            int targetMaxMhz = (int) Math.round(gMax / 1_000_000.0);
            if (Math.abs(sample.gpuMaxMhz - targetMaxMhz) > 10) {
                long liveMaxHz = SysfsReader.parseLongSafe(SysfsReader.readSmallFile("/sys/class/kgsl/kgsl-3d0/devfreq/max_freq"), gMax);
                int liveMaxMhz = (int) Math.round(liveMaxHz / 1_000_000.0);
                if (Math.abs(liveMaxMhz - targetMaxMhz) > 10) {
                    overrideCount++;
                    overridden = true;
                    applyGpuHardware(gMin, gMax, gpuTarget.governor);
                }
            }
        }
        return overridden;
    }

    /**
     * Pure-logic anti-double-trim settling window (unit-tested in host JVM):
     * after stepping GPU down 1 OPP tier (-1.6 to -2.7W), wait 2s for die thermal inertia to settle
     * before allowing another GPU trim — unless GPU approaches emergency cutoff (>= targetSocC + 4.5C).
     */
    public static boolean shouldDeferRepeatGpuTrim(int cooldownTicks, double gpuTempC, int targetSocC) {
        return cooldownTicks > 0 && gpuTempC < (targetSocC + 4.5);
    }

    private boolean runManualThermalCruiseTick(Models.TelemetrySample sample) {
        cruiseTickCounter++;
        if (cruiseTickCounter < 2) return false; // evaluate every ~1.0s
        cruiseTickCounter = 0;
        if (cruiseGpuTrimCooldown > 0) cruiseGpuTrimCooldown--;

        Models.DeviceCaps caps = sysfs.getCaps();
        ensureCruiseClusterArray();
        int n = cruiseClusterTrimSteps.length;

        double[] cTemps = new double[n];
        double[] cLoads = new double[n];
        double[] cCurMhz = new double[n];
        double[] cMaxMhz = new double[n];
        int[] cCores = new int[n];
        int[] maxTrims = new int[n];
        for (int i = 0; i < n; i++) {
            cTemps[i] = (i < sample.cpuClusters.size() && sample.cpuClusters.get(i).tempC > 5.0)
                    ? sample.cpuClusters.get(i).tempC : sample.tempsC.cpu;
            double rawL = (i < sample.cpuClusters.size()) ? sample.cpuClusters.get(i).loadPct : 50.0;
            cLoads[i] = (i < emaCruiseClusterLoad.length && emaCruiseClusterLoad[i] >= 0.0)
                    ? emaCruiseClusterLoad[i] : rawL;
            Models.CpuClusterInfo ci = (i < caps.cpuClusters.size()) ? caps.cpuClusters.get(i) : null;
            cCores[i] = (ci != null) ? ci.cpus.size() : 2;
            double tableMaxMhz = (ci != null && !ci.availableFreqsKhz.isEmpty())
                    ? ci.availableFreqsKhz.get(ci.availableFreqsKhz.size() - 1) / 1000.0
                    : (i == 0 ? 3532.8 : 4320.0);
            cMaxMhz[i] = tableMaxMhz;
            double effMhz = (ci != null && i < cpuTargets.size())
                    ? effectiveCruiseCpuMaxKhz(i, ci, cpuTargets.get(i)) / 1000.0
                    : (i < sample.cpuClusters.size() ? sample.cpuClusters.get(i).maxKhz / 1000.0 : tableMaxMhz);
            cCurMhz[i] = effMhz;
            maxTrims[i] = computeMaxClusterTrimSteps(caps, i);
        }
        int maxGpuTrim = computeMaxGpuTrimSteps(caps);
        double gpuTableMaxMhz = (caps.gpu.available && !caps.gpu.availableFreqsHz.isEmpty())
                ? caps.gpu.availableFreqsHz.get(caps.gpu.availableFreqsHz.size() - 1) / 1_000_000.0 : 1100.0;
        double gpuEffMhz = caps.gpu.available ? effectiveCruiseGpuMaxHz(caps) / 1_000_000.0 : sample.gpuMaxMhz;

        // Keep responsive -1.5C / 2s recovery so GPU utilizes the full thermal wall (91.4C vs wasting headroom at 90.8C),
        // while relying on the 2s post-GPU-trim settling cooldown above to eliminate double-trim dips.
        boolean coolBand = emaCruiseSocC < (thermalControl.cruiseSocTempC - 1.5)
                && (thermalControl.cruiseMaxPowerW <= 2.0 || emaCruisePowerW < (thermalControl.cruiseMaxPowerW - 1.0));
        if (coolBand && (hasAnyClusterTrim() || cruiseGpuTrimSteps > 0)) {
            cruiseCoolHoldTicks++;
        } else {
            cruiseCoolHoldTicks = 0;
        }
        boolean coolReady = cruiseCoolHoldTicks >= 2;

        int[] res = computeMarginalCruiseStep(
                emaCruiseSocC, sample.tempsC.gpu, sample.gpuLoadPct,
                gpuEffMhz, gpuTableMaxMhz, emaCruisePowerW,
                thermalControl.cruiseSocTempC, thermalControl.cruiseMaxPowerW,
                cTemps, cLoads, cCurMhz, cMaxMhz, cCores,
                cruiseClusterTrimSteps, maxTrims,
                cruiseGpuTrimSteps, maxGpuTrim,
                coolReady);

        int nextGpu = res[n];
        int action = res[n + 1];
        if (nextGpu > cruiseGpuTrimSteps
                && shouldDeferRepeatGpuTrim(cruiseGpuTrimCooldown, sample.tempsC.gpu, thermalControl.cruiseSocTempC)) {
            nextGpu = cruiseGpuTrimSteps;
            action = 0;
        }

        boolean trimChanged = false;
        int trimmedClusterIdx = -1;
        for (int i = 0; i < n; i++) {
            if (res[i] != cruiseClusterTrimSteps[i]) {
                trimChanged = true;
                if (res[i] > cruiseClusterTrimSteps[i]) trimmedClusterIdx = i;
                cruiseClusterTrimSteps[i] = res[i];
            }
        }
        if (nextGpu != cruiseGpuTrimSteps) {
            trimChanged = true;
            if (nextGpu > cruiseGpuTrimSteps) {
                cruiseGpuTrimCooldown = 2; // let 1.6-2.7W GPU step-down cool die before considering another GPU drop
            }
            cruiseGpuTrimSteps = nextGpu;
        }
        if (action == 3) cruiseCoolHoldTicks = 0;

        if (trimChanged) {
            applyEffectiveTargetsHardware();
            markTargetChanged();
        }

        String nextStatus;
        if (action == 1) {
            nextStatus = (trimmedClusterIdx == 0) ? "trim_c0"
                    : (trimmedClusterIdx == 1 ? "trim_c1" : "trimming_cpu");
        } else if (action == 2) {
            nextStatus = "trimming_gpu";
        } else if (action == 3) {
            nextStatus = "recovering";
        } else if (cruiseGpuTrimSteps > 0) {
            nextStatus = "trimming_gpu";
        } else if (n > 0 && cruiseClusterTrimSteps[0] > 0 && (n == 1 || cruiseClusterTrimSteps[1] == 0)) {
            nextStatus = "trim_c0";
        } else if (n > 1 && cruiseClusterTrimSteps[1] > 0 && cruiseClusterTrimSteps[0] == 0) {
            nextStatus = "trim_c1";
        } else if (hasAnyClusterTrim()) {
            nextStatus = "trimming_cpu";
        } else {
            nextStatus = "cruising";
        }

        boolean statusChanged = !nextStatus.equals(thermalControl.cruiseStatus);
        thermalControl.cruiseStatus = nextStatus;
        return statusChanged;
    }

    private int clusterFloorIndex(List<Integer> freqs, int clusterIdx) {
        if (freqs.isEmpty()) return 0;
        // Scientific Vmin-knee floors fitted from 78 pure-battery SM8750P points (below f0 saves 0 J/frame!):
        //   C0 floor ~56% of table (1996.8 MHz -> right on C0 Vmin knee f0 = 1955-2191 MHz)
        //   C1 Prime floor ~32% of table (2246.4 MHz -> right on C1 Vmin knee f0 = 2385-2678 MHz, preserves 1% Low!)
        int pct = (clusterIdx == 0) ? 56 : 32;
        return Math.min(freqs.size() - 1, Math.max(1, (freqs.size() * pct) / 100));
    }

    private int computeMaxClusterTrimSteps(Models.DeviceCaps caps, int clusterIdx) {
        if (clusterIdx < 0 || clusterIdx >= caps.cpuClusters.size() || clusterIdx >= cpuTargets.size()) return 0;
        List<Integer> freqs = caps.cpuClusters.get(clusterIdx).availableFreqsKhz;
        if (freqs.isEmpty()) return 0;
        Models.CpuClusterTarget t = cpuTargets.get(clusterIdx);
        int userIdx = indexOfNearestInt(freqs, t.maxKhz);
        int userMinIdx = (t.minKhz > 0) ? indexOfNearestInt(freqs, t.minKhz) : 0;
        int floorIdx = Math.min(userIdx, Math.max(clusterFloorIndex(freqs, clusterIdx), userMinIdx));
        return Math.max(0, userIdx - floorIdx);
    }

    private int computeMaxGpuTrimSteps(Models.DeviceCaps caps) {
        if (!caps.gpu.available || caps.gpu.availableFreqsHz.isEmpty()) return 0;
        List<Long> freqs = caps.gpu.availableFreqsHz;
        int userIdx = indexOfNearestLong(freqs, gpuTarget.maxHz);
        int userMinIdx = (gpuTarget.minHz > 0) ? indexOfNearestLong(freqs, gpuTarget.minHz) : 0;
        // Never trim GPU below ~50% of table (~734MHz on Fit 8E) or user/preset minHz
        int floorIdx = Math.min(userIdx, Math.max(Math.max(1, (freqs.size() * 50) / 100), userMinIdx));
        return Math.max(0, userIdx - floorIdx);
    }

    private int effectiveCruiseCpuMaxKhz(int clusterIdx, Models.CpuClusterInfo ci, Models.CpuClusterTarget t) {
        int trim = (clusterIdx >= 0 && clusterIdx < cruiseClusterTrimSteps.length) ? cruiseClusterTrimSteps[clusterIdx] : 0;
        if (ci.availableFreqsKhz.isEmpty() || trim <= 0) return t.maxKhz;
        int userIdx = indexOfNearestInt(ci.availableFreqsKhz, t.maxKhz);
        int floorIdx = Math.min(userIdx, clusterFloorIndex(ci.availableFreqsKhz, clusterIdx));
        int effIdx = Math.max(floorIdx, userIdx - trim);
        int effKhz = ci.availableFreqsKhz.get(effIdx);
        return Math.max(t.minKhz > 0 ? t.minKhz : ci.availableFreqsKhz.get(0), effKhz);
    }

    private long effectiveCruiseGpuMaxHz(Models.DeviceCaps caps) {
        if (!caps.gpu.available || caps.gpu.availableFreqsHz.isEmpty() || cruiseGpuTrimSteps <= 0) {
            return gpuTarget.maxHz;
        }
        List<Long> freqs = caps.gpu.availableFreqsHz;
        int userIdx = indexOfNearestLong(freqs, gpuTarget.maxHz);
        int floorIdx = Math.min(userIdx, Math.max(1, (freqs.size() * 50) / 100));
        int effIdx = Math.max(floorIdx, userIdx - cruiseGpuTrimSteps);
        long effHz = freqs.get(effIdx);
        return Math.max(gpuTarget.minHz > 0 ? gpuTarget.minHz : freqs.get(0), effHz);
    }

    private void applyEffectiveTargetsHardware() {
        Models.DeviceCaps caps = sysfs.getCaps();
        for (int i = 0; i < caps.cpuClusters.size() && i < cpuTargets.size(); i++) {
            Models.CpuClusterInfo ci = caps.cpuClusters.get(i);
            Models.CpuClusterTarget t = cpuTargets.get(i);
            int effMax = effectiveCruiseCpuMaxKhz(i, ci, t);
            int effMin = Math.min(t.minKhz > 0 ? t.minKhz : ci.availableFreqsKhz.get(0), effMax);
            writeCpuFreqSafe(ci.policyPath, effMin, effMax);
            if (!t.governor.isEmpty()) {
                writeSysfs(ci.policyPath + "/scaling_governor", t.governor);
            }
        }
        if (caps.gpu.available && gpuTarget.maxHz > 0) {
            long effMax = effectiveCruiseGpuMaxHz(caps);
            long effMin = Math.min(gpuTarget.minHz > 0 ? gpuTarget.minHz : caps.gpu.availableFreqsHz.get(0), effMax);
            applyGpuHardware(effMin, effMax, gpuTarget.governor);
        }
    }

    private static int indexOfNearestInt(List<Integer> list, int target) {
        int best = 0;
        int bestDiff = Integer.MAX_VALUE;
        for (int i = 0; i < list.size(); i++) {
            int d = Math.abs(list.get(i) - target);
            if (d < bestDiff) { bestDiff = d; best = i; }
        }
        return best;
    }

    private static int indexOfNearestLong(List<Long> list, long target) {
        int best = 0;
        long bestDiff = Long.MAX_VALUE;
        for (int i = 0; i < list.size(); i++) {
            long d = Math.abs(list.get(i) - target);
            if (d < bestDiff) { bestDiff = d; best = i; }
        }
        return best;
    }

    /**
     * Pure-logic kernel PM_QOS min-freq floor detector (unit-tested in host JVM):
     * returns true when writing scaling_min_freq left the kernel clamped at the exact same higher floor
     * (e.g. vendor PerfHAL holding policy0 min at 1785MHz > preset 1555MHz), preventing 500ms override storms.
     */
    public static boolean isKernelQosMinFloor(int wantMin, int wantMax, int liveMin, int afterWriteMin) {
        return liveMin > wantMin && liveMin <= wantMax && afterWriteMin == liveMin;
    }

    private boolean enforceGuard(Models.TelemetrySample sample) {
        if (shouldSkipGuardForRecentChange(sample.sampledMonoNs, lastTargetChangeNs, System.nanoTime(), guardGraceNs)) {
            return false;
        }
        boolean overridden = false;
        Models.DeviceCaps caps = sysfs.getCaps();
        if (minFreqDriftTicks.length != cpuTargets.size()) {
            minFreqDriftTicks = new int[cpuTargets.size()];
        }
        if (qosMinFloorKhz.length != cpuTargets.size()) {
            qosMinFloorKhz = new int[cpuTargets.size()];
        }
        for (int i = 0; i < cpuTargets.size() && i < caps.cpuClusters.size() && i < sample.cpuClusters.size(); i++) {
            Models.CpuClusterTarget t = cpuTargets.get(i);
            if (!t.locked) {
                minFreqDriftTicks[i] = 0;
                qosMinFloorKhz[i] = 0;
                continue;
            }
            Models.CpuClusterInfo ci = caps.cpuClusters.get(i);
            int wantMax = effectiveCruiseCpuMaxKhz(i, ci, t);
            int wantMin = Math.min(t.minKhz, wantMax);
            int tableLo = ci.availableFreqsKhz.isEmpty() ? wantMin : ci.availableFreqsKhz.get(0);
            Models.CpuClusterTelemetry cur = sample.cpuClusters.get(i);
            boolean maxMismatch = cur.maxKhz != wantMax;
            boolean minMismatch = cur.minKhz != wantMin;
            boolean govMismatch = !t.governor.isEmpty() && !t.governor.equals(cur.gov);

            if (!maxMismatch && !minMismatch && !govMismatch) {
                minFreqDriftTicks[i] = 0;
                qosMinFloorKhz[i] = 0;
                continue;
            }
            // Fast-path skip when only minKhz differs and matches a known un-overridable kernel PM_QOS floor
            if (!maxMismatch && !govMismatch && minMismatch
                    && qosMinFloorKhz[i] > wantMin && cur.minKhz == qosMinFloorKhz[i]) {
                continue;
            }

            // Re-verify live sysfs under lock so stale in-flight samples NEVER cause false interceptions!
            int liveMax = SysfsReader.parseIntSafe(SysfsReader.readSmallFile(ci.policyPath + "/scaling_max_freq"), wantMax);
            int liveMin = SysfsReader.parseIntSafe(SysfsReader.readSmallFile(ci.policyPath + "/scaling_min_freq"), wantMin);
            String liveGov = SysfsReader.readSmallFile(ci.policyPath + "/scaling_governor");
            boolean liveMaxDiff = liveMax != wantMax;
            boolean liveMinDiff = liveMin != wantMin;
            boolean liveGovDiff = !t.governor.isEmpty() && !liveGov.isEmpty() && !t.governor.equals(liveGov);

            if (!liveMaxDiff && !liveMinDiff && !liveGovDiff) {
                minFreqDriftTicks[i] = 0;
                qosMinFloorKhz[i] = 0;
                continue;
            }
            if (!liveMinDiff || liveMin <= wantMin) {
                qosMinFloorKhz[i] = 0;
            }

            // Debounce transient Qualcomm input_boost / touch-boost on scaling_min_freq when user left min at floor
            if (!liveMaxDiff && !liveGovDiff && liveMinDiff && wantMin <= tableLo) {
                minFreqDriftTicks[i]++;
                if (minFreqDriftTicks[i] < 2) {
                    continue;
                }
            }

            // Probe once if only scaling_min_freq is clamped higher by a kernel PM_QOS / PerfHAL floor
            if (!liveMaxDiff && !liveGovDiff && liveMinDiff && liveMin > wantMin && liveMin <= wantMax) {
                if (qosMinFloorKhz[i] == liveMin) {
                    continue;
                }
                writeSysfs(ci.policyPath + "/scaling_min_freq", String.valueOf(wantMin));
                int afterMin = SysfsReader.parseIntSafe(SysfsReader.readSmallFile(ci.policyPath + "/scaling_min_freq"), liveMin);
                if (isKernelQosMinFloor(wantMin, wantMax, liveMin, afterMin)) {
                    qosMinFloorKhz[i] = liveMin;
                    minFreqDriftTicks[i] = 0;
                    continue;
                }
                qosMinFloorKhz[i] = 0;
                minFreqDriftTicks[i] = 0;
                overrideCount++;
                overridden = true;
                continue;
            }

            minFreqDriftTicks[i] = 0;
            overrideCount++;
            overridden = true;
            writeCpuFreqSafe(ci.policyPath, wantMin, wantMax);
            if (liveGovDiff) writeSysfs(ci.policyPath + "/scaling_governor", t.governor);
        }
        if (caps.gpu.available && gpuTarget.locked) {
            long wantMaxHz = effectiveCruiseGpuMaxHz(caps);
            long wantMinHz = Math.min(gpuTarget.minHz, wantMaxHz);
            int targetMaxMhz = (int) Math.round(wantMaxHz / 1_000_000.0);
            int targetMinMhz = (int) Math.round(wantMinHz / 1_000_000.0);
            if (Math.abs(sample.gpuMaxMhz - targetMaxMhz) > 5 || Math.abs(sample.gpuMinMhz - targetMinMhz) > 5) {
                long liveMaxHz = SysfsReader.parseLongSafe(SysfsReader.readSmallFile("/sys/class/kgsl/kgsl-3d0/devfreq/max_freq"), wantMaxHz);
                long liveMinHz = SysfsReader.parseLongSafe(SysfsReader.readSmallFile("/sys/class/kgsl/kgsl-3d0/devfreq/min_freq"), wantMinHz);
                int liveMaxMhz = (int) Math.round(liveMaxHz / 1_000_000.0);
                int liveMinMhz = (int) Math.round(liveMinHz / 1_000_000.0);
                if (Math.abs(liveMaxMhz - targetMaxMhz) > 5 || Math.abs(liveMinMhz - targetMinMhz) > 5) {
                    overrideCount++;
                    overridden = true;
                    applyGpuHardware(wantMinHz, wantMaxHz, gpuTarget.governor);
                }
            }
        }
        return overridden;
    }

    private void applyAllTargetsHardware() {
        Models.DeviceCaps caps = sysfs.getCaps();
        for (int i = 0; i < caps.cpuClusters.size() && i < cpuTargets.size(); i++) {
            applyCpuClusterHardware(caps.cpuClusters.get(i), cpuTargets.get(i));
        }
        if (caps.gpu.available && gpuTarget.maxHz > 0) {
            applyGpuHardware(gpuTarget.minHz, gpuTarget.maxHz, gpuTarget.governor);
        }
    }

    private boolean applyCpuClusterHardware(Models.CpuClusterInfo ci, Models.CpuClusterTarget t) {
        if (!sysfs.getCaps().canControl) return false;
        boolean ok = true;
        if (t.onlineMask >= 0) {
            for (int i = 0; i < ci.cpus.size(); i++) {
                int cpu = ci.cpus.get(i);
                if (cpu == 0) continue;
                int want = ((t.onlineMask & (1 << i)) != 0) ? 1 : 0;
                writeSysfs("/sys/devices/system/cpu/cpu" + cpu + "/online", String.valueOf(want));
            }
        }
        if (t.governor != null && !t.governor.isEmpty()) {
            ok &= writeSysfs(ci.policyPath + "/scaling_governor", t.governor);
        }
        ok &= writeCpuFreqSafe(ci.policyPath, t.minKhz, t.maxKhz);
        return ok;
    }

    private boolean writeCpuFreqSafe(String policyPath, int minKhz, int maxKhz) {
        if (minKhz <= 0 || maxKhz <= 0) return false;
        int curMax = SysfsReader.parseIntSafe(SysfsReader.readSmallFile(policyPath + "/scaling_max_freq"), maxKhz);
        boolean ok;
        if (minKhz > curMax) {
            ok = writeSysfs(policyPath + "/scaling_max_freq", String.valueOf(maxKhz));
            ok &= writeSysfs(policyPath + "/scaling_min_freq", String.valueOf(minKhz));
        } else {
            ok = writeSysfs(policyPath + "/scaling_min_freq", String.valueOf(minKhz));
            ok &= writeSysfs(policyPath + "/scaling_max_freq", String.valueOf(maxKhz));
        }
        return ok;
    }

    private boolean applyGpuHardware(long minHz, long maxHz, String governor) {
        if (!sysfs.getCaps().canControl || !sysfs.getCaps().gpu.available) return false;
        if (minHz <= 0 || maxHz <= 0) return false;
        boolean ok = true;

        if (governor != null && !governor.isEmpty()) {
            writeSysfs("/sys/class/kgsl/kgsl-3d0/devfreq/governor", governor);
        }

        // Sync KGSL pwrlevels (0 = highest freq, N-1 = lowest freq): widen first so kernel never rejects EINVAL
        List<Long> desc = sysfs.getKgslDescFreqs();
        if (!desc.isEmpty()) {
            int maxPwrIdx = findClosestDescIndex(desc, maxHz); // lower index = higher frequency ceiling
            int minPwrIdx = findClosestDescIndex(desc, minHz); // higher index = lower frequency floor
            if (maxPwrIdx > minPwrIdx) maxPwrIdx = minPwrIdx;
            writeSysfs("/sys/class/kgsl/kgsl-3d0/max_pwrlevel", "0");
            writeSysfs("/sys/class/kgsl/kgsl-3d0/min_pwrlevel", String.valueOf(desc.size() - 1));
            writeSysfs("/sys/class/kgsl/kgsl-3d0/max_pwrlevel", String.valueOf(maxPwrIdx));
            writeSysfs("/sys/class/kgsl/kgsl-3d0/min_pwrlevel", String.valueOf(minPwrIdx));
        }

        long curMax = SysfsReader.parseLongSafe(SysfsReader.readSmallFile("/sys/class/kgsl/kgsl-3d0/devfreq/max_freq"), maxHz);
        if (minHz > curMax) {
            ok &= writeSysfs("/sys/class/kgsl/kgsl-3d0/devfreq/max_freq", String.valueOf(maxHz));
            ok &= writeSysfs("/sys/class/kgsl/kgsl-3d0/devfreq/min_freq", String.valueOf(minHz));
        } else {
            ok &= writeSysfs("/sys/class/kgsl/kgsl-3d0/devfreq/min_freq", String.valueOf(minHz));
            ok &= writeSysfs("/sys/class/kgsl/kgsl-3d0/devfreq/max_freq", String.valueOf(maxHz));
        }
        return ok;
    }

    private boolean applyFanPercent(int pct) {
        SysfsReader.FanNode fn = sysfs.getFanNode();
        if (!fn.available) return false;
        int clamped = Models.clamp(pct, 0, 100);
        int rawVal = (int) Math.round(clamped * fn.maxPwm / 100.0);
        boolean ok;
        if (fn.isCoolingDevice) {
            ok = writeSysfs(fn.coolingCurPath, String.valueOf(rawVal));
        } else {
            if (!fn.enablePath.isEmpty()) {
                writeSysfs(fn.enablePath, "1"); // 1 = manual PWM duty control
            }
            ensureFanShield(fn.pwmPath);
            if (fanShieldMounted && shieldedFanRaf != null) {
                ok = writeHeldFanFd(rawVal);
            } else {
                ok = writeSysfs(fn.pwmPath, String.valueOf(rawVal));
            }
        }
        if (ok) {
            lastAppliedFanPct = clamped;
            lastAppliedFanPwmRaw = rawVal;
        }
        return ok;
    }

    private void ensureFanShield(String pwmPath) {
        if (fanShieldMounted && shieldedFanRaf != null && pwmPath.equals(shieldedFanPath)) {
            return;
        }
        if (pwmPath == null || pwmPath.isEmpty()) return;
        try {
            // Clear any stale mount first, open real hardware sysfs FD, then bind-mount sink over path
            SysfsReader.execQuick("umount " + pwmPath + " 2>/dev/null; true", 600);
            RandomAccessFile raf = new RandomAccessFile(pwmPath, "rw");
            File sinkDir = new File("/data/local/tmp/pocketperf");
            if (!sinkDir.exists()) sinkDir.mkdirs();
            File sink = new File(sinkDir, "fan_sink");
            try (FileOutputStream fos = new FileOutputStream(sink)) {
                fos.write("0\n".getBytes(StandardCharsets.UTF_8));
            }
            sink.setReadable(true, false);
            sink.setWritable(true, false);

            String out = SysfsReader.execQuick(
                    "mount -o bind " + sink.getAbsolutePath() + " " + pwmPath + " && echo SHIELD_OK", 1000);
            if (out.contains("SHIELD_OK")) {
                shieldedFanRaf = raf;
                shieldedFanPath = pwmPath;
                fanShieldMounted = true;
            } else {
                try { raf.close(); } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {
            // Fall back cleanly to standard sysfs writes if bind-mount unavailable on a given device
        }
    }

    private boolean writeHeldFanFd(int rawVal) {
        try {
            if (shieldedFanRaf == null) return false;
            shieldedFanRaf.seek(0);
            shieldedFanRaf.write((rawVal + "\n").getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (Exception ignored) {
            releaseFanShield();
            return false;
        }
    }

    private void releaseFanShield() {
        if (shieldedFanRaf != null) {
            try { shieldedFanRaf.close(); } catch (Exception ignored) {}
            shieldedFanRaf = null;
        }
        if (fanShieldMounted && !shieldedFanPath.isEmpty()) {
            SysfsReader.execQuick("umount " + shieldedFanPath + " 2>/dev/null; true", 800);
        }
        fanShieldMounted = false;
        shieldedFanPath = "";
    }

    private boolean restoreStockFanAuto() {
        SysfsReader.FanNode fn = sysfs.getFanNode();
        if (!fn.available) return false;
        releaseFanShield();
        lastAppliedFanPct = -1;
        lastAppliedFanPwmRaw = -1;
        if (!fn.enablePath.isEmpty()) {
            // Standard Linux pwm-fan: 2 = automatic/thermal managed; fall back to stockEnableValue if not 1
            int autoVal = (fn.stockEnableValue != 1) ? fn.stockEnableValue : 2;
            return writeSysfs(fn.enablePath, String.valueOf(autoVal));
        }
        return true;
    }

    private static int findClosestDescIndex(List<Long> desc, long targetHz) {
        int best = 0;
        long bestDiff = Long.MAX_VALUE;
        for (int i = 0; i < desc.size(); i++) {
            long d = Math.abs(desc.get(i) - targetHz);
            if (d < bestDiff) {
                bestDiff = d;
                best = i;
            }
        }
        return best;
    }

    private static boolean writeSysfs(String path, String value) {
        if (path == null || path.isEmpty() || value == null) return false;
        try (FileOutputStream fos = new FileOutputStream(path)) {
            fos.write((value + "\n").getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }
}
