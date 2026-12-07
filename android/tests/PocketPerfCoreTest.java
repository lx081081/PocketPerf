// SPDX-License-Identifier: GPL-3.0-only
import com.pocketperf.daemon.AutoTdpEngine;
import com.pocketperf.daemon.DaemonMain;
import com.pocketperf.daemon.FpsCollector;
import com.pocketperf.daemon.ProfileManager;
import com.pocketperf.daemon.SessionRecorder;
import com.pocketperf.daemon.SysfsReader;
import com.pocketperf.daemon.TuningController;
import com.pocketperf.protocol.JsonUtil;
import com.pocketperf.protocol.Models;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * Pure JVM unit tests for PocketPerf core algorithms, protocol serialization, FPS/Jank math,
 * power calculation, fan curve interpolation, and Auto-TDP closed-loop transitions.
 */
public final class PocketPerfCoreTest {

    private static int passed = 0;

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void assertEquals(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("FAIL: " + msg + " | expected=" + expected + " actual=" + actual);
        }
        passed++;
    }

    private static void assertNear(double expected, double actual, double eps, String msg) {
        if (Math.abs(expected - actual) > eps) {
            throw new AssertionError("FAIL: " + msg + " | expected=" + expected + " actual=" + actual);
        }
        passed++;
    }

    public static void main(String[] args) {
        testJsonRoundTrip();
        testFanCurveInterpolation();
        testPowerNormalization();
        testAndroid16BlastLayerPicking();
        testFpsOnePercentLowAndJank();
        testAutoTdpClosedLoop();
        testThermalCruiseClosedLoop();
        testGuardRaceAndPresetIsolation();
        testSessionSummary();
        testPinAuthSecurity();
        testOutboundQueueBackpressure();
        testAppProfilePresetAndRestore();
        System.out.println("PocketPerfCoreTest: ALL " + passed + " assertions PASSED.");
    }

    private static void testJsonRoundTrip() {
        Map<String, Object> m = JsonUtil.obj();
        m.put("str", "hello \"world\"\nline2");
        m.put("int", 27183);
        m.put("double", 119.85);
        m.put("bool", true);
        m.put("nullv", null);
        m.put("arr", Arrays.asList(1, 2, 3));
        String json = JsonUtil.stringify(m);
        assertTrue(!json.contains("\n"), "JSON must be single-line JSONL");

        Map<String, Object> back = JsonUtil.parseObject(json);
        assertEquals("hello \"world\"\nline2", JsonUtil.str(back, "str", ""), "escaped string round-trip");
        assertEquals(27183, JsonUtil.numInt(back, "int", 0), "int round-trip");
        assertNear(119.85, JsonUtil.numDouble(back, "double", 0), 0.01, "double round-trip");
        assertEquals(true, JsonUtil.bool(back, "bool", false), "bool round-trip");
        assertEquals(3, JsonUtil.list(back, "arr").size(), "array round-trip");
    }

    private static void testFanCurveInterpolation() {
        List<Models.FanPoint> curve = Arrays.asList(
                new Models.FanPoint(40, 0),
                new Models.FanPoint(60, 50),
                new Models.FanPoint(80, 100)
        );
        assertEquals(0, Models.evaluateFanCurve(curve, 30.0), "below min temp");
        assertEquals(25, Models.evaluateFanCurve(curve, 50.0), "midpoint 50C");
        assertEquals(75, Models.evaluateFanCurve(curve, 70.0), "midpoint 70C");
        assertEquals(100, Models.evaluateFanCurve(curve, 90.0), "above max temp");

        // Skin-linked fan drive: gentle ramp only once chassis skin > 38C (49C skin -> 72.5C equiv > 70C SoC)
        double eff = Models.FanConfig.computeEffectiveFanTemp(70.0, 49.0);
        assertNear(72.5, eff, 0.01, "skin-linked effective fan temp");
        double effCoolSkin = Models.FanConfig.computeEffectiveFanTemp(70.0, 38.0);
        assertNear(70.0, effCoolSkin, 0.01, "cool skin falls back to SoC temp");

        // Quieter default curves: silent at 40C idle for Quiet & Balanced, gentle 12% for Performance
        assertEquals(0, Models.evaluateFanCurve(Models.FanConfig.defaultQuietCurve(), 40.0), "quiet curve silent at 40C");
        assertEquals(0, Models.evaluateFanCurve(Models.FanConfig.defaultBalancedCurve(), 40.0), "balanced curve silent at 40C");
        assertEquals(12, Models.evaluateFanCurve(Models.FanConfig.defaultPerformanceCurve(), 40.0), "perf curve gentle 12% at 40C");

        // Fan maxPct ceiling & serialization round-trip
        Models.FanConfig fc = new Models.FanConfig();
        fc.mode = "curve";
        fc.manualPct = 80;
        fc.maxPct = 60;
        fc.curve = Models.FanConfig.defaultPerformanceCurve();
        Models.FanConfig fcRt = Models.FanConfig.fromMap(fc.toMap());
        assertEquals(60, fcRt.maxPct, "FanConfig maxPct JSON round-trip");
        assertEquals(60, TuningController.computeEffectiveFanPct(fcRt, 84.0, false), "curve speed clamped by maxPct");
        assertEquals(60, TuningController.computeEffectiveFanPct(fcRt, 95.0, true), "emergency boost still respects user maxPct cap");
        fcRt.mode = "manual";
        assertEquals(60, TuningController.computeEffectiveFanPct(fcRt, 50.0, false), "manual speed clamped by maxPct");
        fcRt.manualPct = 35;
        assertEquals(35, TuningController.computeEffectiveFanPct(fcRt, 50.0, false), "manual speed below cap untouched");

        // Exact curve matching vs custom curve detection
        assertTrue(Models.FanConfig.curvesEqual(Models.FanConfig.defaultBalancedCurve(), Models.FanConfig.defaultBalancedCurve()), "identical balanced curves match");
        List<Models.FanPoint> customCurve = Models.FanConfig.defaultBalancedCurve();
        customCurve.get(2).pct = 45;
        assertTrue(!Models.FanConfig.curvesEqual(customCurve, Models.FanConfig.defaultBalancedCurve()), "edited curve differs from preset");
    }

    private static void testPowerNormalization() {
        // Discharging on battery: 4.10V * 2.00A = 8.20W, 4000mAh left -> 120 min
        Models.PowerTelemetry p1 = SysfsReader.computePower(
                "Discharging", 50,
                4_100_000L, -2_000_000L,
                4_000_000L, 8_000_000L,
                false, 0, 0, 0.0);
        assertNear(8.20, p1.systemW, 0.05, "battery discharge watts");
        assertEquals(-2000, p1.batteryMa, "negative mA when discharging");
        assertEquals(120, p1.estMinutes, "estimated runtime minutes");
        assertEquals("battery", p1.source, "battery source");

        // Fit 8E real capture: status=Full, USB PD 9.065V * 0.553A = 5.01W, bat trickle +0.092A (+0.40W charging)
        Models.PowerTelemetry p2 = SysfsReader.computePower(
                "Full", 100,
                4_347_644L, 92_165L,
                8_431_000L, 8_431_000L,
                true, 9_065_000L, 553_000L, 0.0);
        assertNear(4.61, p2.systemW, 0.08, "USB bypass net system watts");
        assertEquals("usb_bypass", p2.source, "usb_bypass source");

        // Regression 1 (Fit 8E 0W bug): tiny bypass battery current (-6714 uA = -6.7mA) MUST NOT be misread as 6.7A (29W)!
        Models.PowerTelemetry p3 = SysfsReader.computePower(
                "Full", 100,
                4_334_993L, -6_714L,
                8_431_000L, 8_431_000L,
                true, 9_012_000L, 637_000L, 0.0);
        assertNear(5.77, p3.systemW, 0.08, "small uA bypass current must not blow up by 1000x or clamp to 0W");
        assertNear(0.03, p3.batteryW, 0.02, "6.7mA battery power is 0.03W, not 29W");

        // Regression 2 (Fit 8E load3): battery actively discharging (-1.239A = -5.30W) to assist USB PD (8.54W)
        Models.PowerTelemetry p4 = SysfsReader.computePower(
                "Full", 100,
                4_279_524L, -1_239_051L,
                8_431_000L, 8_431_000L,
                true, 8_966_000L, 953_000L, 0.0);
        assertNear(13.84, p4.systemW, 0.10, "USB + battery discharge assist must add, not subtract");
        assertEquals(-1239, p4.batteryMa, "signed negative mA when battery assists USB");

        // Regression 3 (Fit 8E Sample 2): battery discharging (-500mA = -2.16W) > USB input (1.83W) -> 3.99W, NOT 0W!
        Models.PowerTelemetry p5 = SysfsReader.computePower(
                "Full", 100,
                4_316_000L, -500_000L,
                8_431_000L, 8_431_000L,
                true, 8_800_000L, 208_000L, 0.0);
        assertNear(3.99, p5.systemW, 0.10, "weak USB + stronger battery assist must never clamp to 0W");

        // Regression 4: AYANEO bypass mode reports status="Not charging"
        Models.PowerTelemetry p6 = SysfsReader.computePower(
                "Not charging", 80,
                4_050_000L, -3_000L,
                6_700_000L, 8_431_000L,
                true, 8_900_000L, 1_100_000L, 0.0);
        assertEquals("usb_bypass", p6.source, "Not charging with USB online maps to usb_bypass");
        assertNear(9.80, p6.systemW, 0.10, "Not charging bypass system watts");

        // Regression 5: async ADC dip guard (USB temporarily dips slightly below stale bat charge)
        Models.PowerTelemetry p7 = SysfsReader.computePowerDetailed(
                "Full", 100, 4.34, 0.43, 1.87, 1.72, true,
                8_431_000L, 8_431_000L, 0.0, 3.30);
        assertTrue(p7.systemW > 1.0, "async buck dip must not slam display to 0.00W");
    }

    private static void testAndroid16BlastLayerPicking() {
        String android16List =
                "RequestedLayerState{Background for e1711f9 SurfaceView[com.hypergryph.endfield/com.u8.sdk.U8UnityContext]#1408 parentId=1406}\n"
                + "RequestedLayerState{e1711f9 SurfaceView[com.hypergryph.endfield/com.u8.sdk.U8UnityContext](BLAST)#1407 parentId=1406}\n"
                + "RequestedLayerState{Bounds for - com.hypergryph.endfield/com.u8.sdk.U8UnityContext#1405 parentId=1404}\n"
                + "RequestedLayerState{e126641 com.hypergryph.endfield/com.u8.sdk.U8UnityContext#1284 parentId=1276}\n";
        String chosen = FpsCollector.pickBestLayerFromList(android16List, "com.hypergryph.endfield");
        assertEquals("e1711f9 SurfaceView[com.hypergryph.endfield/com.u8.sdk.U8UnityContext](BLAST)#1407",
                chosen, "must pick BLAST layer over Background/Bounds layers");

        // Legacy Android 14 bare layer format
        String legacyList = "SurfaceView[org.yuzu.yuzu_emu/org.yuzu.yuzu_emu.activities.EmulationActivity](BLAST)#88\n";
        assertEquals("SurfaceView[org.yuzu.yuzu_emu/org.yuzu.yuzu_emu.activities.EmulationActivity](BLAST)#88",
                FpsCollector.pickBestLayerFromList(legacyList, "org.yuzu.yuzu_emu"),
                "legacy bare layer format");

        // Android 16 Vulkan NativeActivity (e.g. 3DMark): must pick BufferStateLayer (#1033) matching active activity,
        // NOT WindowState container (#1032), animation-leash, or background BenchmarkLauncherActivity (#1023)!
        String dmList =
                "RequestedLayerState{Surface(name=ActivityRecord{12515887 u0 com.futuremark.dmandroid.application/.attan.AttanVulkanNativeActivity)/@0xb029840 - animation-leash of predict_back#949 z=3}\n"
                + "RequestedLayerState{com.futuremark.dmandroid.application/com.futuremark.dmandroid.application.attan.AttanVulkanNativeActivity#1033 parentId=1032}\n"
                + "RequestedLayerState{85f382 com.futuremark.dmandroid.application/com.futuremark.dmandroid.application.attan.AttanVulkanNativeActivity#1032 parentId=1031}\n"
                + "RequestedLayerState{8d69e5e com.futuremark.dmandroid.application/com.futuremark.dmandroid.application.BenchmarkLauncherActivity#1023 parentId=1022}\n";
        assertEquals("com.futuremark.dmandroid.application/com.futuremark.dmandroid.application.attan.AttanVulkanNativeActivity#1033",
                FpsCollector.pickBestLayerFromList(dmList, "com.futuremark.dmandroid.application", "AttanVulkanNativeActivity"),
                "must pick Vulkan NativeActivity BufferStateLayer over launcher and animation leash");
    }

    private static void testFpsOnePercentLowAndJank() {
        // 99 frames at 16.67ms (60fps) + 1 hitch at 50.0ms -> 1% Low should be ~20 FPS
        List<Double> fts = new ArrayList<>();
        for (int i = 0; i < 99; i++) fts.add(16.67);
        fts.add(50.0);
        double low1 = FpsCollector.computeOnePercentLowFps(fts);
        assertNear(20.0, low1, 0.5, "1% Low FPS at P99=50ms");

        FpsCollector.FrameWindowStats st = FpsCollector.computeWindowStats(fts, fts, fts, false);
        assertNear(58.8, st.fps, 0.5, "average FPS");
        assertTrue(st.tickFrameTimesMs.size() <= 24, "downsampled tick frame times <= 24");

        Deque<Double> prev3 = new ArrayDeque<>(Arrays.asList(16.7, 16.7, 16.7));
        assertTrue(!FpsCollector.isJank(33.0, prev3, false), "33ms is not PerfDog Jank");
        assertTrue(FpsCollector.isJank(90.0, prev3, false), "90ms is Jank");
        assertTrue(!FpsCollector.isJank(90.0, prev3, true), "90ms is not BigJank");
        assertTrue(FpsCollector.isJank(140.0, prev3, true), "140ms is BigJank");
    }

    private static void testAutoTdpClosedLoop() {
        Models.DeviceCaps caps = new Models.DeviceCaps();
        Models.CpuClusterInfo c0 = new Models.CpuClusterInfo();
        c0.id = 0;
        c0.availableFreqsKhz = Arrays.asList(500000, 1000000, 1500000, 2000000, 2500000, 3000000);
        Models.CpuClusterInfo c1 = new Models.CpuClusterInfo();
        c1.id = 1;
        c1.availableFreqsKhz = Arrays.asList(1000000, 1800000, 2600000, 3400000, 4200000);
        caps.cpuClusters.add(c0);
        caps.cpuClusters.add(c1);
        caps.gpu.available = true;
        caps.gpu.availableFreqsHz = Arrays.asList(200_000_000L, 400_000_000L, 600_000_000L, 800_000_000L, 1_000_000_000L);

        AutoTdpEngine engine = new AutoTdpEngine();
        engine.configureBounds(caps, null, null);

        Models.AutoTdpConfig cfg = new Models.AutoTdpConfig();
        cfg.enabled = true;
        cfg.targetFps = 60;
        cfg.aggressiveness = "efficient";
        cfg.maxTempC = 82;

        // 1. Static screen must NEVER boost
        Models.TelemetrySample staticSample = makeSample(0.0, 0.0, 10.0, 10.0, 50.0, 4.0, true);
        AutoTdpEngine.StepDecision dStatic = engine.tick(cfg, staticSample);
        assertEquals("idle_static", dStatic.status, "static screen guard");
        assertTrue(!dStatic.changed, "static screen should not alter clocks");

        // 2. GPU-bound frame drop (48 FPS, 92% GPU load) must boost GPU immediately
        Models.TelemetrySample gpuDrop = makeSample(48.0, 20.8, 35.0, 92.0, 60.0, 9.0, false);
        AutoTdpEngine.StepDecision dBoost = engine.tick(cfg, gpuDrop);
        assertEquals("boost_gpu", dBoost.status, "GPU bottleneck targeted boost");
        assertTrue(dBoost.changed, "GPU should step up");
        int afterBoostGpu = dBoost.gpuMaxIdx;

        // 3. Sustained stable 60 FPS with low load should eventually trim clocks downward
        AutoTdpEngine.StepDecision lastTrim = null;
        for (int i = 0; i < 12; i++) {
            Models.TelemetrySample easy = makeSample(60.0, 16.6, 30.0, 40.0, 55.0, 6.0, false);
            lastTrim = engine.tick(cfg, easy);
            if ("stable_trim".equals(lastTrim.status)) break;
        }
        assertTrue(lastTrim != null && "stable_trim".equals(lastTrim.status), "should trim clocks under headroom");
        assertTrue(lastTrim.gpuMaxIdx < afterBoostGpu, "GPU index trimmed below boosted level");

        // 4. Thermal ceiling (85C >= 82C) must engage thermal_cap on sustained over-temp
        Models.TelemetrySample hot = makeSample(60.0, 16.6, 55.0, 75.0, 85.0, 12.0, false);
        AutoTdpEngine.StepDecision dHot = engine.tick(cfg, hot);
        assertEquals("thermal_cap", dHot.status, "thermal ceiling protection");

        // 5. Regression (Fit 8E Endfield Prime 1017MHz deadlock):
        // After thermal_cap lowers CPU clusters, when GPU is already maxed at 88% load and FPS < target,
        // Auto-TDP MUST NOT deadlock in boost_gpu — it must boost CPU clusters back up!
        cfg.targetFps = 120;
        cfg.maxTempC = 90;
        Models.TelemetrySample gpuMaxedLowFps = makeSample(68.0, 14.7, 60.0, 88.0, 79.0, 15.0, false);
        int primeBefore = dHot.clusterMaxIdx.get(1);
        AutoTdpEngine.StepDecision lastRecover = dHot;
        for (int i = 0; i < 6; i++) {
            lastRecover = engine.tick(cfg, gpuMaxedLowFps);
        }
        assertTrue(lastRecover.clusterMaxIdx.get(1) > primeBefore,
                "Prime cluster must recover upward even when GPU is already maxed at >=80% load");
        assertTrue(lastRecover.gpuMaxIdx == caps.gpu.availableFreqsHz.size() - 1,
                "GPU stays at ceiling while CPU assists");
    }

    private static void testThermalCruiseClosedLoop() {
        // 1. Over temp (88C > 86+1) with heavy GPU (95%): must trim CPU first to protect GPU FPS
        int[] r1 = TuningController.computeCruiseStep(88.5, 88.5, 84.0, 95.0, 18.0, 86, 17.0, 0, 5, 0, 4, false);
        assertEquals(1, r1[0], "cruise trims CPU first when GPU is busy");
        assertEquals(0, r1[1], "cruise keeps GPU untouched while CPU trim headroom exists");
        assertEquals(1, r1[2], "action=trimming_cpu");

        // 2. Over power (18.5W > 17+0.6) when CPU already at sweet-spot floor: steps GPU down 1 step
        int[] r2 = TuningController.computeCruiseStep(85.0, 84.0, 84.0, 95.0, 18.5, 86, 17.0, 5, 5, 0, 4, false);
        assertEquals(5, r2[0], "CPU stays at floor");
        assertEquals(1, r2[1], "GPU steps down 1 when CPU cannot trim further");
        assertEquals(2, r2[2], "action=trimming_gpu");

        // 3. Cooled down (coolReady=true): must restore GPU FIRST before CPU!
        int[] r3 = TuningController.computeCruiseStep(81.0, 80.0, 79.0, 85.0, 14.0, 86, 17.0, 3, 5, 2, 4, true);
        assertEquals(3, r3[0], "CPU waits until GPU is restored");
        assertEquals(1, r3[1], "GPU recovers first");
        assertEquals(3, r3[2], "action=recovering");

        // 4. Inside cruise band (85C, 16.5W): hold steady (0 jitter)
        int[] r4 = TuningController.computeCruiseStep(85.0, 85.0, 83.0, 95.0, 16.5, 86, 17.0, 2, 5, 0, 4, false);
        assertEquals(2, r4[0], "hold CPU steady inside cruise band");
        assertEquals(0, r4[1], "hold GPU steady inside cruise band");
        assertEquals(0, r4[2], "action=cruising");

        // 5. Asymmetric per-cluster cruise: busy Prime C1 (65% load, 83C) must be PROTECTED while 6-core C0 (87.5C) trims independently!
        int[] a1 = TuningController.computeAsymmetricCruiseStep(
                88.0, 83.0, 95.0, 18.2, 86, 17.0,
                new double[] { 87.5, 83.0 }, new double[] { 35.0, 65.0 }, new int[] { 6, 2 },
                new int[] { 0, 0 }, new int[] { 4, 4 }, 0, 3, false);
        assertEquals(1, a1[0], "asymmetric cruise trims 6-core C0 first");
        assertEquals(0, a1[1], "asymmetric cruise protects busy Prime C1");
        assertEquals(0, a1[2], "GPU untouched");

        // 6. Asymmetric per-cluster cruise: when Prime C1 itself is much hotter (91C vs C0 81C), trim ONLY C1!
        int[] a2 = TuningController.computeAsymmetricCruiseStep(
                91.0, 83.0, 95.0, 17.5, 86, 17.0,
                new double[] { 81.0, 91.0 }, new double[] { 30.0, 70.0 }, new int[] { 6, 2 },
                new int[] { 1, 0 }, new int[] { 4, 4 }, 0, 3, false);
        assertEquals(1, a2[0], "cooler C0 stays unchanged");
        assertEquals(1, a2[1], "overheating C1 trims independently");

        // 7. Asymmetric recovery: restores busiest trimmed CPU cluster (C1 65% > C0 30%) first once GPU is full
        int[] a3 = TuningController.computeAsymmetricCruiseStep(
                80.0, 78.0, 85.0, 14.0, 86, 17.0,
                new double[] { 79.0, 80.0 }, new double[] { 30.0, 65.0 }, new int[] { 6, 2 },
                new int[] { 2, 1 }, new int[] { 4, 4 }, 0, 3, true);
        assertEquals(2, a3[0], "lighter C0 waits");
        assertEquals(0, a3[1], "busier Prime C1 recovers first");
        assertEquals(3, a3[3], "action=recovering");

        // 8. Quadratic CMOS energy model marginal-cost monotonicity & voltage cliff detection
        double mC0Low = TuningController.evalQuadraticMarginalWPer1Pct(2.00, 3.5328, 100.0, 0);
        double mC0Cliff = TuningController.evalQuadraticMarginalWPer1Pct(3.3216, 3.5328, 100.0, 0);
        assertTrue(mC0Cliff > mC0Low * 10.0, "C0 3.32GHz cliff marginal W/1% must be >10x higher than 2.0GHz Vmin");

        double mC1Low = TuningController.evalQuadraticMarginalWPer1Pct(2.6496, 4.320, 100.0, 1);
        double mC1Cliff = TuningController.evalQuadraticMarginalWPer1Pct(3.8016, 4.320, 100.0, 1);
        assertTrue(mC1Cliff > mC1Low * 10.0, "C1 3.80GHz cliff marginal W/1% must be >10x higher than 2.65GHz Vmin");

        double mGpuLow = TuningController.evalQuadraticMarginalWPer1Pct(0.660, 1.100, 100.0, 2);
        double mGpuCliff = TuningController.evalQuadraticMarginalWPer1Pct(1.100, 1.100, 100.0, 2);
        assertTrue(mGpuCliff > mGpuLow * 9.0, "GPU 1100MHz cliff marginal W/1% must be >9x higher than 660MHz Vmin");

        // 9. Marginal Cruise protects full-load 99% GPU at 1050MHz (86.5C) and trims C0 first (prevents 967MHz 40fps drop)
        int[] m1 = TuningController.computeMarginalCruiseStep(
                89.5, 86.5, 99.0, 1050.0, 1100.0, 18.5, 88, 17.5,
                new double[] { 85.0, 84.0 }, new double[] { 35.0, 65.0 },
                new double[] { 2918.4, 3072.0 }, new double[] { 3532.8, 4320.0 },
                new int[] { 6, 2 }, new int[] { 0, 0 }, new int[] { 4, 4 }, 0, 4, false);
        assertEquals(1, m1[0], "marginal cruise trims C0 cliff first");
        assertEquals(0, m1[1], "marginal cruise protects busy Prime C1");
        assertEquals(0, m1[2], "marginal cruise protects 99% full-load GPU 1050MHz");

        // 10. Marginal Cruise trims C1 over C0 when C1 is in 3.80GHz voltage cliff (emulator burst) while C0 is already at 2.22GHz Vmin!
        int[] m2 = TuningController.computeMarginalCruiseStep(
                89.5, 78.0, 65.0, 900.0, 1100.0, 17.0, 88, 16.0,
                new double[] { 78.0, 89.5 }, new double[] { 25.0, 85.0 },
                new double[] { 2227.2, 3801.6 }, new double[] { 3532.8, 4320.0 },
                new int[] { 6, 2 }, new int[] { 2, 0 }, new int[] { 4, 5 }, 0, 3, false);
        assertEquals(2, m2[0], "cool Vmin C0 stays untouched");
        assertEquals(1, m2[1], "hot 3.80GHz cliff C1 trims down 1 step");

        // 11. Regression (Endfield moving scene): C1 busy 78% at 3513MHz (91.1C vs 90C target) while C0 is only 32% at 2918MHz (84C):
        //     Cruise MUST trim lightly-loaded high-voltage C0 first, NEVER slash bottleneck C1 to 2841MHz!
        int[] m3 = TuningController.computeMarginalCruiseStep(
                91.1, 84.6, 92.0, 1050.0, 1100.0, 17.1, 90, 21.0,
                new double[] { 84.0, 91.1 }, new double[] { 32.0, 78.0 },
                new double[] { 2918.4, 3513.6 }, new double[] { 3532.8, 4320.0 },
                new int[] { 6, 2 }, new int[] { 0, 0 }, new int[] { 4, 4 }, 0, 3, false);
        assertEquals(1, m3[0], "moving scene trims lightly-loaded 6-core C0 first");
        assertEquals(0, m3[1], "moving scene protects busy 78% Prime C1 at 3513MHz");
        assertEquals(0, m3[2], "GPU 1050MHz untouched");

        // 12. Regression (3DMark Wild Life Stress Test GPU-bound hotspot):
        //     GPU is 99% full-load at 1100MHz and 92.0C (> maxCpuT 84C + 4.5C and > 89C + 2C),
        //     while CPU has spare trim headroom (C0 2918MHz @ 30%, C1 3513MHz @ 35%).
        //     Cruise MUST trim waste CPU heat FIRST instead of short-circuiting and slashing bottleneck GPU!
        int[] m4 = TuningController.computeMarginalCruiseStep(
                91.5, 92.0, 99.0, 1100.0, 1100.0, 19.8, 89, 19.0,
                new double[] { 83.0, 84.0 }, new double[] { 30.0, 35.0 },
                new double[] { 2918.4, 3513.6 }, new double[] { 3532.8, 4320.0 },
                new int[] { 6, 2 }, new int[] { 0, 0 }, new int[] { 4, 6 }, 0, 4, false);
        assertEquals(1, m4[0], "Wild Life GPU hotspot must trim waste C0 before cutting 99% GPU");
        assertEquals(0, m4[1], "only one cluster trimmed per tick");
        assertEquals(0, m4[2], "99% full-load GPU 1100MHz protected while CPU headroom exists");
        assertEquals(1, m4[3], "action=trimming_cpu");

        // 13. Critical GPU thermal emergency (>= targetSocC + 4.5C approaching 95C safety trip):
        //     MUST trim GPU immediately even at 99% load so hardware safety cutoff does not fire!
        int[] m5 = TuningController.computeMarginalCruiseStep(
                93.8, 94.0, 99.0, 1100.0, 1100.0, 19.8, 89, 19.0,
                new double[] { 84.0, 85.0 }, new double[] { 30.0, 35.0 },
                new double[] { 2918.4, 3513.6 }, new double[] { 3532.8, 4320.0 },
                new int[] { 6, 2 }, new int[] { 0, 0 }, new int[] { 4, 6 }, 0, 4, false);
        assertEquals(0, m5[0], "C0 untouched during critical GPU emergency");
        assertEquals(1, m5[2], "critical 94C GPU trims immediately to avoid 95C safety trip");
        assertEquals(2, m5[3], "action=trimming_gpu");

        // 14. CPU-bottlenecked scene (GPU < 92% load, C1 92% loaded at 2649.6MHz Vmin knee, CPU_T=82C < 92C):
        //     Cruise MUST protect saturated C1 at 2649MHz and step GPU down instead of choking CPU!
        int[] m6 = TuningController.computeMarginalCruiseStep(
                93.2, 93.2, 82.0, 1100.0, 1100.0, 19.8, 92, 19.5,
                new double[] { 81.0, 82.0 }, new double[] { 72.0, 92.0 },
                new double[] { 1996.8, 2649.6 }, new double[] { 3532.8, 4320.0 },
                new int[] { 6, 2 }, new int[] { 4, 4 }, new int[] { 4, 6 }, 0, 4, false);
        assertEquals(4, m6[0], "C0 stays at floor");
        assertEquals(4, m6[1], "CPU-bound saturated 92% Prime C1 protected at 2649MHz Vmin knee");
        assertEquals(1, m6[2], "non-saturated GPU steps down instead of starving CPU-bound C1");
        assertEquals(2, m6[3], "action=trimming_gpu");

        // 14b. Pure GPU-bound workload (Wild Life 99% GPU load, C0 at floor, C1 at 2649.6MHz):
        //      Because GPU is 99% bottlenecked, trimming C1 2649->2438->2246 frees ~0.7W/1.6C for higher GPU clocks!
        int[] m6gpu = TuningController.computeMarginalCruiseStep(
                93.2, 93.2, 99.0, 967.0, 1100.0, 16.5, 92, 19.5,
                new double[] { 81.0, 85.0 }, new double[] { 72.0, 92.0 },
                new double[] { 1996.8, 2649.6 }, new double[] { 3532.8, 4320.0 },
                new int[] { 6, 2 }, new int[] { 4, 4 }, new int[] { 4, 6 }, 2, 4, false);
        assertEquals(5, m6gpu[1], "99% GPU-bound workload trims C1 below 2649MHz to feed thermal budget to GPU");
        assertEquals(2, m6gpu[2], "99% GPU 967MHz protected while C1 still has trim steps");
        assertEquals(1, m6gpu[3], "action=trimming_cpu");

        // 15. Starved Prime C1 recovery in CPU-bound scene (GPU < 92%): recovers C1 toward 2649MHz first;
        //     in 99% GPU-bound scene, restores GPU FIRST!
        int[] m7 = TuningController.computeMarginalCruiseStep(
                89.0, 89.0, 80.0, 900.0, 1100.0, 15.2, 92, 19.5,
                new double[] { 82.0, 83.0 }, new double[] { 70.0, 88.0 },
                new double[] { 1996.8, 2246.4 }, new double[] { 3532.8, 4320.0 },
                new int[] { 6, 2 }, new int[] { 4, 6 }, new int[] { 4, 6 }, 2, 4, true);
        assertEquals(5, m7[1], "CPU-bound starved 88% Prime C1 recovers 1 step toward 2649MHz first");
        assertEquals(2, m7[2], "non-bottleneck GPU waits while starved C1 climbs back to Vmin");
        assertEquals(3, m7[3], "action=recovering");

        int[] m7gpu = TuningController.computeMarginalCruiseStep(
                89.0, 89.0, 99.0, 900.0, 1100.0, 15.2, 92, 19.5,
                new double[] { 82.0, 83.0 }, new double[] { 70.0, 88.0 },
                new double[] { 1996.8, 2246.4 }, new double[] { 3532.8, 4320.0 },
                new int[] { 6, 2 }, new int[] { 4, 6 }, new int[] { 4, 6 }, 2, 4, true);
        assertEquals(6, m7gpu[1], "99% GPU-bound keeps C1 trimmed while restoring GPU first");
        assertEquals(1, m7gpu[2], "99% GPU recovers 900->967MHz first");
        assertEquals(3, m7gpu[3], "action=recovering");

        // 16. Anti-double-trim GPU settling cooldown: defers repeat GPU drop unless emergency (>= target + 4.5C)
        assertTrue(TuningController.shouldDeferRepeatGpuTrim(2, 93.5, 92), "defer repeat GPU drop during 2s thermal settle");
        assertTrue(!TuningController.shouldDeferRepeatGpuTrim(2, 96.6, 92), "never defer GPU drop during emergency >= target+4.5C");
        assertTrue(!TuningController.shouldDeferRepeatGpuTrim(0, 93.5, 92), "allow GPU drop once cooldown expires");
    }

    private static void testGuardRaceAndPresetIsolation() {
        // 1. Stale sample captured BEFORE applyPreset/setCpuCluster finished MUST skip guard even hours later
        long graceNs = 900_000_000L;
        assertTrue(TuningController.shouldSkipGuardForRecentChange(1000L, 1500L, 5_000_000_000L, graceNs),
                "stale pre-change sample must always skip guard");
        // 2. Sample captured right AFTER change but still inside 900ms hardware settle window MUST skip guard
        assertTrue(TuningController.shouldSkipGuardForRecentChange(1600L, 1500L, 1500L + 500_000_000L, graceNs),
                "sample inside grace window must skip guard");
        // 3. Fresh sample captured AFTER change and past 900ms grace window MUST run guard normally
        assertTrue(!TuningController.shouldSkipGuardForRecentChange(1500L + 1_000_000_000L, 1500L, 1500L + 1_200_000_000L, graceNs),
                "fresh sample past grace window must run guard");
        // 4. Before any target change (lastChangeNs == 0), guard runs normally
        assertTrue(!TuningController.shouldSkipGuardForRecentChange(1000L, 0L, 2000L, graceNs),
                "initial state must run guard");
        // 4b. Kernel PM_QOS min-freq floor detection (Fit 8E policy0 1785MHz > 1555MHz)
        assertTrue(TuningController.isKernelQosMinFloor(1555200, 2918400, 1785600, 1785600),
                "unchanged higher min_freq after write is a kernel PM_QOS floor");
        assertTrue(!TuningController.isKernelQosMinFloor(1555200, 2918400, 1785600, 1555200),
                "min_freq successfully lowered back to target is a genuine override, not PM_QOS");
        assertTrue(!TuningController.isKernelQosMinFloor(1555200, 2918400, 1363200, 1363200),
                "lower min_freq is not a PM_QOS higher floor");

        // 5. Preset thermal isolation: switching sweetspot/emulator -> balanced/powersave/max/stock must NOT leak old thermal state!
        SysfsReader fakeSysfs = new SysfsReader();
        Models.DeviceCaps caps = fakeSysfs.getCaps();
        caps.canControl = false; // Pure in-memory unit test, zero host sysfs writes
        Models.CpuClusterInfo c0 = new Models.CpuClusterInfo();
        c0.id = 0;
        c0.cpus = Arrays.asList(0, 1, 2, 3, 4, 5);
        c0.availableFreqsKhz = Arrays.asList(384000, 960000, 1152000, 1363200, 1555200, 1785600, 1996800, 2400000, 2918400, 3072000, 3532800);
        c0.availableGovernors = Arrays.asList("walt", "performance");
        Models.CpuClusterInfo c1 = new Models.CpuClusterInfo();
        c1.id = 1;
        c1.cpus = Arrays.asList(6, 7);
        c1.availableFreqsKhz = Arrays.asList(1017600, 1689600, 2246400, 2649600, 3072000, 3513600, 4320000);
        c1.availableGovernors = Arrays.asList("walt", "performance");
        caps.cpuClusters.add(c0);
        caps.cpuClusters.add(c1);
        caps.gpu.available = true;
        caps.gpu.availableFreqsHz = Arrays.asList(160_000_000L, 342_000_000L, 443_000_000L, 525_000_000L, 607_000_000L, 660_000_000L, 734_000_000L, 832_000_000L, 900_000_000L, 1_050_000_000L, 1_100_000_000L);

        TuningController tc = new TuningController(fakeSysfs);
        tc.initFromCurrentHardware();

        // Initial unified wall check on boot
        assertEquals(88, tc.getThermalControl().cruiseSocTempC, "boot unified temp on thermalControl");
        assertEquals(88, tc.getAutoTdpConfig().maxTempC, "boot unified temp on autoTdp");
        assertNear(17.5, tc.getThermalControl().cruiseMaxPowerW, 0.01, "boot unified power on thermalControl");
        assertNear(17.5, tc.getAutoTdpConfig().maxPowerW, 0.01, "boot unified power on autoTdp");

        tc.applyPreset("sweetspot");
        assertEquals("sweetspot", tc.getActivePreset(), "activePreset=sweetspot");
        assertEquals(1363200, tc.getCpuTargets().get(0).minKhz, "sweetspot C0 min 1363MHz");
        assertEquals(2246400, tc.getCpuTargets().get(1).minKhz, "sweetspot C1 min 2246MHz Vmin floor");
        assertEquals(660_000_000L, tc.getGpuTarget().minHz, "sweetspot GPU min 660MHz Vmin knee");
        assertTrue(tc.getThermalControl().relaxEnabled, "sweetspot enables relax");
        assertTrue(tc.getThermalControl().cruiseEnabled, "sweetspot enables cruise");
        assertNear(17.5, tc.getThermalControl().cruiseMaxPowerW, 0.05, "sweetspot cruise power 17.5W");
        assertEquals(88, tc.getAutoTdpConfig().maxTempC, "sweetspot syncs autoTdp temp 88C");
        assertNear(17.5, tc.getAutoTdpConfig().maxPowerW, 0.05, "sweetspot syncs autoTdp power 17.5W");

        tc.applyPreset("balanced");
        assertEquals("balanced", tc.getActivePreset(), "activePreset=balanced");
        assertEquals(95, tc.getThermalControl().safetySocTempC, "balanced resets safetySocTempC to 95C");
        assertEquals(960000, tc.getCpuTargets().get(0).minKhz, "balanced C0 min 960MHz");
        assertEquals(1689600, tc.getCpuTargets().get(1).minKhz, "balanced C1 min 1689MHz");
        assertEquals(342_000_000L, tc.getGpuTarget().minHz, "balanced GPU min 342MHz");
        assertTrue(!tc.getThermalControl().relaxEnabled, "switching sweetspot->balanced must disable thermal relax");
        assertEquals(84, tc.getThermalControl().cruiseSocTempC, "balanced unified temp 84C");
        assertEquals(84, tc.getAutoTdpConfig().maxTempC, "balanced autoTdp temp 84C");
        assertNear(12.5, tc.getAutoTdpConfig().maxPowerW, 0.05, "balanced unified power 12.5W");

        tc.applyPreset("emulator");
        assertEquals("emulator", tc.getActivePreset(), "activePreset=emulator");
        assertEquals(1152000, tc.getCpuTargets().get(0).minKhz, "emulator C0 min 1152MHz");
        assertEquals(2649600, tc.getCpuTargets().get(1).minKhz, "emulator C1 min 2649MHz Vmin knee");
        assertEquals(443_000_000L, tc.getGpuTarget().minHz, "emulator GPU min 443MHz");
        assertTrue(tc.getThermalControl().relaxEnabled, "emulator enables relax");
        assertNear(16.0, tc.getThermalControl().cruiseMaxPowerW, 0.05, "emulator cruise power 16.0W");
        assertNear(16.0, tc.getAutoTdpConfig().maxPowerW, 0.05, "emulator syncs autoTdp power 16.0W");

        tc.applyPreset("powersave");
        assertEquals("powersave", tc.getActivePreset(), "activePreset=powersave");
        assertEquals(384000, tc.getCpuTargets().get(0).minKhz, "powersave C0 min 384MHz");
        assertEquals(1017600, tc.getCpuTargets().get(1).minKhz, "powersave C1 min 1017MHz");
        assertEquals(160_000_000L, tc.getGpuTarget().minHz, "powersave GPU min 160MHz");
        assertTrue(!tc.getThermalControl().relaxEnabled, "switching emulator->powersave must disable thermal relax");
        assertEquals(78, tc.getThermalControl().cruiseSocTempC, "powersave unified temp 78C");
        assertEquals(78, tc.getAutoTdpConfig().maxTempC, "powersave autoTdp temp 78C");
        assertNear(9.0, tc.getAutoTdpConfig().maxPowerW, 0.05, "powersave unified power 9.0W");

        tc.applyPreset("emulator");
        tc.applyPreset("max");
        assertEquals("max", tc.getActivePreset(), "activePreset=max");
        assertEquals(1996800, tc.getCpuTargets().get(0).minKhz, "max C0 min 1996MHz");
        assertEquals(3072000, tc.getCpuTargets().get(1).minKhz, "max C1 min 3072MHz");
        assertEquals(832_000_000L, tc.getGpuTarget().minHz, "max GPU min 832MHz");
        assertTrue(tc.getThermalControl().relaxEnabled, "max enables relax");
        assertTrue(!tc.getThermalControl().cruiseEnabled, "max disables power cruise so 16W does not choke peak");
        assertNear(0.0, tc.getThermalControl().cruiseMaxPowerW, 0.01, "max cruise power unlimited");
        assertEquals(92, tc.getAutoTdpConfig().maxTempC, "max syncs autoTdp temp 92C");
        assertEquals(97, tc.getThermalControl().safetySocTempC, "max raises SoC safety cutoff to 97C");
        assertNear(0.0, tc.getAutoTdpConfig().maxPowerW, 0.01, "max syncs autoTdp power unlimited");

        tc.applyPreset("performance");
        assertEquals("performance", tc.getActivePreset(), "activePreset=performance");
        assertEquals(1555200, tc.getCpuTargets().get(0).minKhz, "performance C0 min 1555MHz");
        assertEquals(2246400, tc.getCpuTargets().get(1).minKhz, "performance C1 min 2246MHz Vmin floor for full trim");
        assertEquals(3513600, tc.getCpuTargets().get(1).maxKhz, "performance C1 max 3513MHz");
        assertEquals(734_000_000L, tc.getGpuTarget().minHz, "performance GPU min 734MHz");
        assertEquals(1_100_000_000L, tc.getGpuTarget().maxHz, "performance GPU max unlocked to 1100MHz");
        assertEquals("prime_balanced", tc.getSchedProfile(), "performance uses prime_balanced to avoid Prime contention");
        assertEquals(1211000L, TuningController.parseMaxLongFromWhitespace("350000 533000 806000 1211000\n"), "LLCC max freq parser");
        assertTrue(tc.getThermalControl().relaxEnabled, "performance enables relax");
        assertTrue(tc.getThermalControl().cruiseEnabled, "performance enables high-headroom cruise");
        assertEquals(92, tc.getThermalControl().cruiseSocTempC, "performance cruise temp 92C");
        assertEquals(97, tc.getThermalControl().safetySocTempC, "performance safety SoC temp 97C");
        assertEquals(45, tc.getThermalControl().safetyBatTempC, "performance keeps battery safety strictly 45C");
        assertNear(19.5, tc.getThermalControl().cruiseMaxPowerW, 0.05, "performance cruise power 19.5W");
        assertEquals(92, tc.getAutoTdpConfig().maxTempC, "performance syncs autoTdp temp 92C");
        assertNear(19.5, tc.getAutoTdpConfig().maxPowerW, 0.05, "performance syncs autoTdp power 19.5W");

        // Bidirectional unified wall sync: Auto-TDP -> ThermalControl and ThermalControl -> Auto-TDP (including 55..69C range)
        Models.AutoTdpConfig customTdp = tc.getAutoTdpConfig().copy();
        customTdp.enabled = true;
        customTdp.targetFps = 60;
        customTdp.maxTempC = 64;
        customTdp.maxPowerW = 11.5;
        tc.setAutoTdp(customTdp);
        assertEquals(64, tc.getThermalControl().cruiseSocTempC, "setAutoTdp syncs temp 64C to thermalControl");
        assertNear(11.5, tc.getThermalControl().cruiseMaxPowerW, 0.01, "setAutoTdp syncs 11.5W to thermalControl");
        assertEquals(64, Models.ThermalControlConfig.fromMap(tc.getThermalControl().toMap()).cruiseSocTempC,
                "ThermalControlConfig.fromMap preserves 55..69C unified range");

        tc.syncUnifiedThermalPowerWall(99, 50.0);
        assertEquals(94, tc.getThermalControl().cruiseSocTempC, "unified wall clamps temp <= min(94, safety-1)");
        assertEquals(94, tc.getAutoTdpConfig().maxTempC, "unified wall syncs clamped temp to autoTdp");
        assertNear(35.0, tc.getThermalControl().cruiseMaxPowerW, 0.01, "unified wall clamps power <= 35W");
        assertNear(35.0, tc.getAutoTdpConfig().maxPowerW, 0.01, "unified wall syncs clamped power to autoTdp");

        // Fan maxPct ceiling must be preserved when switching performance presets, and reset only on stock
        Models.FanConfig cappedFan = tc.getFanConfig().copy();
        cappedFan.maxPct = 65;
        tc.setFan(cappedFan);
        tc.applyPreset("sweetspot");
        assertEquals(65, tc.getFanConfig().maxPct, "applyPreset preserves user fan maxPct ceiling");
        assertTrue(Models.FanConfig.curvesEqual(tc.getFanConfig().curve, Models.FanConfig.defaultBalancedCurve()), "sweetspot uses quieter balanced fan curve");

        tc.applyPreset("performance");
        assertEquals(97, tc.getThermalControl().safetySocTempC, "performance raises safetySocTempC to 97C");
        tc.applyPreset("balanced");
        assertEquals(95, tc.getThermalControl().safetySocTempC, "performance->balanced resets safetySocTempC back to 95C");
        tc.applyPreset("max");
        assertEquals(97, tc.getThermalControl().safetySocTempC, "max raises safetySocTempC to 97C");
        tc.applyPreset("stock");
        assertEquals("stock", tc.getActivePreset(), "activePreset=stock");
        assertEquals(100, tc.getFanConfig().maxPct, "stock resets fan maxPct to 100");
        assertEquals(95, tc.getThermalControl().safetySocTempC, "stock resets safetySocTempC back to 95C");
        assertEquals(88, tc.getThermalControl().cruiseSocTempC, "stock resets unified temp to 88C");
        assertEquals(88, tc.getAutoTdpConfig().maxTempC, "stock resets autoTdp temp to 88C");
        assertNear(0.0, tc.getThermalControl().cruiseMaxPowerW, 0.01, "stock resets unified power to unlimited");
        assertNear(0.0, tc.getAutoTdpConfig().maxPowerW, 0.01, "stock resets autoTdp power to unlimited");
        assertEquals(384000, tc.getCpuTargets().get(0).minKhz, "stock C0 min restored to 384MHz");
        assertEquals(1017600, tc.getCpuTargets().get(1).minKhz, "stock C1 min restored to 1017MHz");
        assertEquals(160_000_000L, tc.getGpuTarget().minHz, "stock GPU min restored to 160MHz");
        assertTrue(!tc.getThermalControl().relaxEnabled, "stock disables relax");
        assertTrue(!tc.getCpuTargets().get(0).locked, "stock unlocks CPU");
        assertTrue(!tc.getGpuTarget().locked, "stock unlocks GPU");
    }

    private static void testSessionSummary() {
        List<Models.TelemetrySample> list = new ArrayList<>();
        long base = 1_700_000_000_000L;
        for (int i = 0; i < 20; i++) {
            Models.TelemetrySample s = makeSample(60.0, 16.67, 40.0, 50.0, 58.0, 8.0, false);
            s.tsMs = base + i * 500L;
            s.frameTimesMs = Arrays.asList(16.6, 16.7, 16.7);
            list.add(s);
        }
        Models.SessionSummary sum = SessionRecorder.computeSummary("rec_1", "Test", "com.game", "Fit 8E", base, list);
        assertNear(60.0, sum.avgFps, 0.2, "session avg FPS");
        assertNear(8.0, sum.avgPowerW, 0.1, "session avg W");
        assertNear(7.5, sum.fpsPerWatt, 0.2, "session FPS/W efficiency");
        assertEquals(10, sum.durationSec, "session duration seconds");
    }

    private static void testPinAuthSecurity() {
        assertTrue(DaemonMain.constantTimeEquals("482910", "482910"), "constant-time PIN match");
        assertTrue(!DaemonMain.constantTimeEquals("482910", "482911"), "constant-time PIN mismatch");
        assertTrue(!DaemonMain.constantTimeEquals("482910", ""), "constant-time empty PIN mismatch");
        assertTrue(!DaemonMain.constantTimeEquals("482910", null), "constant-time null PIN mismatch");

        DaemonMain.PinRateLimiter limiter = new DaemonMain.PinRateLimiter(5, 15_000L);
        long t0 = 1_000_000L;
        for (int i = 0; i < 4; i++) {
            assertTrue(!limiter.recordFailure(t0 + i * 100L), "failure " + (i + 1) + " should not lock yet");
            assertTrue(!limiter.isLocked(t0 + i * 100L), "not locked before threshold");
        }
        assertTrue(limiter.recordFailure(t0 + 500L), "5th failure triggers lockout");
        assertTrue(limiter.isLocked(t0 + 5_000L), "still locked during 15s window");
        assertEquals(11L, limiter.remainingLockoutSec(t0 + 5_000L), "remaining lockout seconds rounded up");
        assertTrue(!limiter.isLocked(t0 + 16_000L), "lockout expires after 15s");

        // Next failure after expiry starts a fresh failure window
        assertTrue(!limiter.recordFailure(t0 + 16_500L), "fresh window after lockout expiry");
        limiter.recordSuccess();
        assertTrue(!limiter.isLocked(t0 + 16_600L), "success clears limiter state");
    }

    private static void testOutboundQueueBackpressure() {
        DaemonMain.OutboundQueue q = new DaemonMain.OutboundQueue(6, 3, 4);
        assertEquals(DaemonMain.OutboundQueue.ENQUEUED, q.offerTelemetry("t1"), "telemetry 1 enqueued");
        assertEquals(DaemonMain.OutboundQueue.ENQUEUED, q.offerTelemetry("t2"), "telemetry 2 enqueued");
        assertEquals(DaemonMain.OutboundQueue.ENQUEUED, q.offerTelemetry("t3"), "telemetry 3 enqueued");
        // Backlog cap reached -> non-blocking drop without eviction yet
        assertEquals(DaemonMain.OutboundQueue.DROPPED, q.offerTelemetry("t4"), "drop 1 when telemetry backlog full");
        assertEquals(DaemonMain.OutboundQueue.DROPPED, q.offerTelemetry("t5"), "drop 2");
        assertEquals(DaemonMain.OutboundQueue.DROPPED, q.offerTelemetry("t6"), "drop 3");

        // Control messages must still enqueue cleanly even while telemetry backlog is full
        assertEquals(DaemonMain.OutboundQueue.ENQUEUED, q.offerControl("c1"), "control msg accepted under telemetry pressure");
        assertEquals(DaemonMain.OutboundQueue.ENQUEUED, q.offerControl("c2"), "control msg 2 accepted");
        assertEquals(DaemonMain.OutboundQueue.ENQUEUED, q.offerControl("c3"), "control msg 3 accepted");
        // Queue total is now 6 (3 telemetry + 3 control); another control msg must evict oldest telemetry (t1) to make room
        assertEquals(DaemonMain.OutboundQueue.ENQUEUED, q.offerControl("c4"), "control msg evicts stale telemetry when full");
        assertEquals(6, q.size(), "queue remains strictly bounded");
        assertEquals("t2", q.pollNextImmediate(), "oldest telemetry t1 was evicted first");

        // Draining a telemetry item resets consecutive drop counter on next successful enqueue
        assertEquals(DaemonMain.OutboundQueue.ENQUEUED, q.offerTelemetry("t7"), "healthy drain resets drop counter");
        assertEquals(DaemonMain.OutboundQueue.DROPPED, q.offerTelemetry("t8"), "fresh drop 1");
        assertEquals(DaemonMain.OutboundQueue.DROPPED, q.offerTelemetry("t9"), "fresh drop 2");
        assertEquals(DaemonMain.OutboundQueue.DROPPED, q.offerTelemetry("t10"), "fresh drop 3");
        assertEquals(DaemonMain.OutboundQueue.EVICT_STALLED, q.offerTelemetry("t11"), "4th consecutive drop evicts frozen/stalled client");

        q.close();
        assertEquals(0, q.size(), "close clears queue");
        assertEquals(DaemonMain.OutboundQueue.EVICT_STALLED, q.offerControl("after_close"), "closed queue rejects writes");
    }

    private static void testAppProfilePresetAndRestore() {
        SysfsReader fakeSysfs = new SysfsReader();
        Models.DeviceCaps caps = fakeSysfs.getCaps();
        caps.canControl = false;
        Models.CpuClusterInfo c0 = new Models.CpuClusterInfo();
        c0.id = 0;
        c0.cpus = Arrays.asList(0, 1, 2, 3, 4, 5);
        c0.availableFreqsKhz = Arrays.asList(384000, 960000, 1363200, 1555200, 2400000, 2918400, 3532800);
        c0.availableGovernors = Arrays.asList("walt", "performance");
        Models.CpuClusterInfo c1 = new Models.CpuClusterInfo();
        c1.id = 1;
        c1.cpus = Arrays.asList(6, 7);
        c1.availableFreqsKhz = Arrays.asList(1017600, 1689600, 2246400, 2649600, 3072000, 3513600, 4320000);
        c1.availableGovernors = Arrays.asList("walt", "performance");
        caps.cpuClusters.add(c0);
        caps.cpuClusters.add(c1);
        caps.gpu.available = true;
        caps.gpu.availableFreqsHz = Arrays.asList(160_000_000L, 342_000_000L, 660_000_000L, 734_000_000L, 832_000_000L, 1_050_000_000L, 1_100_000_000L);

        TuningController tc = new TuningController(fakeSysfs);
        tc.initFromCurrentHardware();
        tc.applyPreset("balanced");
        assertEquals(84, tc.getThermalControl().cruiseSocTempC, "global balanced temp 84C");

        // Build preset-bound game profile with explicit Auto-TDP + Quiet Fan + custom 86C/18W wall
        Models.AppProfile gp = new Models.AppProfile();
        gp.pkg = "com.game.endfield";
        gp.label = "终末地";
        gp.preset = "performance";
        gp.fan = new Models.FanConfig();
        gp.fan.mode = "curve";
        gp.fan.curve = Models.FanConfig.defaultQuietCurve();
        gp.autoTdp = new Models.AutoTdpConfig();
        gp.autoTdp.enabled = true;
        gp.autoTdp.targetFps = 90;
        gp.thermalControl = new Models.ThermalControlConfig();
        gp.thermalControl.cruiseSocTempC = 86;
        gp.thermalControl.cruiseMaxPowerW = 18.0;

        // Round-trip through JSON map
        Models.AppProfile rt = Models.AppProfile.fromMap(gp.toMap());
        assertEquals("performance", rt.preset, "AppProfile preset JSON round-trip");
        assertTrue(rt.thermalControl != null && rt.thermalControl.cruiseSocTempC == 86, "AppProfile thermalControl JSON round-trip");

        java.io.File tmpDir = new java.io.File(System.getProperty("java.io.tmpdir"), "pp_prof_test_" + System.nanoTime());
        ProfileManager pm = new ProfileManager(tmpDir);
        pm.saveProfile(rt);

        // Entering game applies full performance preset + overrides
        assertTrue(pm.onForegroundPackage("com.game.endfield", tc), "entering profiled game triggers switch");
        assertEquals("performance", tc.getActivePreset(), "game profile activates performance preset");
        assertTrue(tc.getThermalControl().relaxEnabled, "performance profile enables thermal relax");
        assertTrue(tc.getAutoTdpConfig().enabled && tc.getAutoTdpConfig().targetFps == 90, "game profile enables 90fps Auto-TDP");
        assertEquals(86, tc.getThermalControl().cruiseSocTempC, "game profile overrides temp 86C");
        assertNear(18.0, tc.getAutoTdpConfig().maxPowerW, 0.01, "game profile syncs 18W to Auto-TDP");
        assertTrue(Models.FanConfig.curvesEqual(tc.getFanConfig().curve, Models.FanConfig.defaultQuietCurve()), "game profile applies quiet fan override");

        // Preset-bound profile without thermalControl override keeps preset's native 92C / 19.5W wall
        Models.AppProfile gpDefaultWall = new Models.AppProfile();
        gpDefaultWall.pkg = "com.game.bench";
        gpDefaultWall.label = "3DMark";
        gpDefaultWall.preset = "performance";
        gpDefaultWall.fan = new Models.FanConfig();
        gpDefaultWall.fan.mode = "inherit";
        gpDefaultWall.autoTdp = new Models.AutoTdpConfig();
        gpDefaultWall.autoTdp.enabled = false;
        pm.saveProfile(gpDefaultWall);
        assertTrue(pm.onForegroundPackage("com.game.bench", tc), "switching directly to second profiled game");
        assertEquals(92, tc.getThermalControl().cruiseSocTempC, "preset profile preserves native 92C wall");
        assertNear(19.5, tc.getThermalControl().cruiseMaxPowerW, 0.05, "preset profile preserves native 19.5W wall");

        // Leaving game back to launcher restores complete global balanced snapshot!
        assertTrue(pm.onForegroundPackage("com.android.launcher", tc), "leaving game restores global snapshot");
        assertEquals("balanced", tc.getActivePreset(), "global balanced preset restored");
        assertTrue(!tc.getThermalControl().relaxEnabled, "global relax=false restored");
        assertEquals(84, tc.getThermalControl().cruiseSocTempC, "global 84C temp restored");
        assertNear(12.5, tc.getThermalControl().cruiseMaxPowerW, 0.05, "global 12.5W power restored");
        assertTrue(!tc.getAutoTdpConfig().enabled, "global Auto-TDP off restored");

        // Cleanup temp dir
        new java.io.File(tmpDir, "profiles.json").delete();
        tmpDir.delete();
    }

    private static Models.TelemetrySample makeSample(double fps, double ftMs, double cpuLoad, double gpuLoad,
                                                     double socTemp, double sysW, boolean staticScr) {
        Models.TelemetrySample s = new Models.TelemetrySample();
        s.fps = fps;
        s.frameTimeMs = ftMs;
        s.staticScreen = staticScr;
        s.gpuLoadPct = gpuLoad;
        s.tempsC.soc = socTemp;
        s.tempsC.battery = 34.0;
        s.power.systemW = sysW;
        Models.CpuClusterTelemetry c0 = new Models.CpuClusterTelemetry();
        c0.id = 0;
        c0.loadPct = cpuLoad;
        Models.CpuClusterTelemetry c1 = new Models.CpuClusterTelemetry();
        c1.id = 1;
        c1.loadPct = cpuLoad * 0.8;
        s.cpuClusters.add(c0);
        s.cpuClusters.add(c1);
        return s;
    }
}
