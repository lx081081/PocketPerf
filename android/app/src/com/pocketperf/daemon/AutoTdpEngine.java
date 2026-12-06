// SPDX-License-Identifier: GPL-3.0-only
package com.pocketperf.daemon;

import com.pocketperf.protocol.Models;

import java.util.ArrayList;
import java.util.List;

/**
 * PULSE-inspired asymmetric closed-loop FPS governor (Auto-TDP).
 * Pure logic separated from sysfs I/O so every transition is deterministically unit-testable.
 *
 * Key safeguards:
 *  - Static-screen guard: never panic-boosts when game is paused/menu with 0 new frames.
 *  - Asymmetric step response: fast step-up (+2/+3 freq steps) on bottleneck domain to prevent drops;
 *    slow step-down (-1 step after consecutive stable ticks) to sip battery and keep fan quiet.
 *  - Thermal & power soft-ceiling: gently reduces clocks before Qualcomm thermal-engine hard-throttles.
 */
public final class AutoTdpEngine {

    public static final class StepDecision {
        public String status = "off";
        public boolean changed;
        public List<Integer> clusterMaxIdx = new ArrayList<>();
        public int gpuMaxIdx = -1;
    }

    private final List<Integer> clusterCeilIdx = new ArrayList<>();
    private final List<Integer> clusterFloorIdx = new ArrayList<>();
    private final List<Integer> clusterCurIdx = new ArrayList<>();

    private int gpuCeilIdx = 0;
    private int gpuFloorIdx = 0;
    private int gpuCurIdx = 0;

    private int stableTicks = 0;
    private int cooldownTicks = 0;
    private int overTempTicks = 0;
    private String lastStatus = "off";

    public void configureBounds(Models.DeviceCaps caps,
                                List<Models.CpuClusterTarget> userCpuTargets,
                                Models.GpuTarget userGpuTarget) {
        clusterCeilIdx.clear();
        clusterFloorIdx.clear();
        clusterCurIdx.clear();

        for (int i = 0; i < caps.cpuClusters.size(); i++) {
            Models.CpuClusterInfo ci = caps.cpuClusters.get(i);
            int n = ci.availableFreqsKhz.size();
            int ceil = Math.max(0, n - 1);
            // Never let Auto-TDP crush a cluster's max_freq below ~1/3 of its frequency table (prevents 1.0 GHz Prime starvation)
            int safeFloor = Math.min(Math.max(1, n / 3), ceil);
            int floor = safeFloor;
            if (userCpuTargets != null && i < userCpuTargets.size()) {
                Models.CpuClusterTarget t = userCpuTargets.get(i);
                if (t.maxKhz > 0) {
                    ceil = indexOfNearestInt(ci.availableFreqsKhz, t.maxKhz);
                }
                if (t.minKhz > 0) {
                    int userMin = indexOfNearestInt(ci.availableFreqsKhz, t.minKhz);
                    floor = Math.min(ceil, Math.max(safeFloor, userMin));
                }
            }
            floor = Math.min(floor, ceil);
            clusterCeilIdx.add(ceil);
            clusterFloorIdx.add(floor);
            // Start near 80% of allowed ceiling for crisp initial responsiveness
            clusterCurIdx.add(Math.max(floor, (int) Math.round(floor + (ceil - floor) * 0.80)));
        }

        int gn = caps.gpu.availableFreqsHz.size();
        gpuCeilIdx = Math.max(0, gn - 1);
        gpuFloorIdx = Math.min(Math.max(1, gn / 4), gpuCeilIdx);
        if (userGpuTarget != null && gn > 0) {
            if (userGpuTarget.maxHz > 0) {
                gpuCeilIdx = indexOfNearestLong(caps.gpu.availableFreqsHz, userGpuTarget.maxHz);
            }
            if (userGpuTarget.minHz > 0) {
                int userMin = indexOfNearestLong(caps.gpu.availableFreqsHz, userGpuTarget.minHz);
                gpuFloorIdx = Math.min(gpuCeilIdx, Math.max(gpuFloorIdx, userMin));
            }
        }
        gpuCurIdx = Math.max(gpuFloorIdx, (int) Math.round(gpuFloorIdx + (gpuCeilIdx - gpuFloorIdx) * 0.80));
        stableTicks = 0;
        cooldownTicks = 0;
        overTempTicks = 0;
    }

    public void reset() {
        stableTicks = 0;
        cooldownTicks = 0;
        overTempTicks = 0;
        lastStatus = "off";
    }

    public String getLastStatus() {
        return lastStatus;
    }

    public StepDecision tick(Models.AutoTdpConfig cfg, Models.TelemetrySample sample) {
        StepDecision d = new StepDecision();
        if (cfg == null || !cfg.enabled) {
            lastStatus = "off";
            d.status = "off";
            return d;
        }

        if (sample.staticScreen || sample.fps <= 0.5) {
            stableTicks = 0;
            lastStatus = "idle_static";
            d.status = "idle_static";
            return d;
        }

        // Preset sensitivity parameters
        final double downMarginFps;
        final double frameBudgetSlack;
        final int upStep;
        final int requiredStableTicks;
        final double trimGpuThreshold;
        final double trimCpuThreshold;

        String aggr = cfg.aggressiveness != null ? cfg.aggressiveness : "balanced";
        if ("efficient".equalsIgnoreCase(aggr)) {
            downMarginFps = 2.0;
            frameBudgetSlack = 1.18;
            upStep = 2;
            requiredStableTicks = 5;
            trimGpuThreshold = 78.0;
            trimCpuThreshold = 75.0;
        } else if ("smooth".equalsIgnoreCase(aggr)) {
            downMarginFps = 0.8;
            frameBudgetSlack = 1.08;
            upStep = 3;
            requiredStableTicks = 12;
            trimGpuThreshold = 62.0;
            trimCpuThreshold = 60.0;
        } else {
            downMarginFps = 1.2;
            frameBudgetSlack = 1.12;
            upStep = 2;
            requiredStableTicks = 8;
            trimGpuThreshold = 70.0;
            trimCpuThreshold = 68.0;
        }

        // 1. Soft thermal / power ceiling check (debounce transient 1-tick CPU spikes unless >= +3C above cap)
        boolean overTemp = cfg.maxTempC > 40 && sample.tempsC.soc >= cfg.maxTempC;
        boolean severeOverTemp = cfg.maxTempC > 40 && sample.tempsC.soc >= (cfg.maxTempC + 3.0);
        if (overTemp) overTempTicks++; else overTempTicks = 0;
        boolean overPower = cfg.maxPowerW > 1.0 && sample.power.systemW > (cfg.maxPowerW * 1.05);
        if ((overTemp && (overTempTicks >= 2 || severeOverTemp)) || overPower) {
            stableTicks = 0;
            boolean changed = stepDownHeaviest(sample);
            d.changed = changed;
            d.status = overTemp ? "thermal_cap" : "power_cap";
            lastStatus = d.status;
            fillDecisionIndices(d);
            return d;
        }

        if (cooldownTicks > 0) {
            cooldownTicks--;
        }

        double target = Math.max(15.0, cfg.targetFps);
        double budgetMs = 1000.0 / target;
        double worstFt = sample.frameTimeMs;
        if (sample.frameTimesMs != null) {
            for (double ft : sample.frameTimesMs) {
                if (ft > worstFt) worstFt = ft;
            }
        }

        boolean fpsDropped = sample.fps < (target - downMarginFps);
        boolean frameSpike = worstFt > (budgetMs * frameBudgetSlack) && sample.fps < (target + 0.5);
        boolean gpuSaturated = sample.gpuLoadPct >= 93.0 && sample.fps < (target - 0.3);

        // 2. Fast-Up path (prevent frame drops immediately)
        if (fpsDropped || frameSpike || gpuSaturated) {
            stableTicks = 0;
            cooldownTicks = 2;

            boolean gpuBound = sample.gpuLoadPct >= 80.0;
            boolean cpuBound = false;
            int hottestCluster = -1;
            double hottestLoad = -1.0;
            for (int i = 0; i < sample.cpuClusters.size() && i < clusterCurIdx.size(); i++) {
                double load = sample.cpuClusters.get(i).loadPct;
                if (load > hottestLoad) {
                    hottestLoad = load;
                    hottestCluster = i;
                }
                if (load >= 72.0) cpuBound = true;
            }

            boolean changed = false;
            if (gpuBound && !cpuBound) {
                boolean cg = stepUpGpu(upStep);
                if (cg) {
                    changed = true;
                    d.status = "boost_gpu";
                } else {
                    // GPU is already at ceiling while FPS is still below target!
                    // Must boost CPU clusters (especially Prime) instead of deadlocking in boost_gpu.
                    boolean cc = stepUpAllClusters(upStep);
                    changed = cc;
                    d.status = cc ? "boost_cpu_assist" : "maxed_ceiling";
                }
            } else if (cpuBound && !gpuBound) {
                boolean cc = stepUpCluster(hottestCluster, upStep);
                if (!cc) cc = stepUpAllClusters(upStep);
                if (cc) {
                    changed = true;
                    d.status = "boost_cpu";
                } else {
                    boolean cg = stepUpGpu(upStep);
                    changed = cg;
                    d.status = cg ? "boost_gpu_assist" : "maxed_ceiling";
                }
            } else {
                boolean cg = stepUpGpu(upStep);
                boolean cc = stepUpAllClusters(Math.max(1, upStep));
                changed = cg || cc;
                d.status = changed ? "boost_both" : "maxed_ceiling";
            }
            d.changed = changed;
            lastStatus = d.status;
            fillDecisionIndices(d);
            return d;
        }

        // 3. Slow-Down path (trim excess clock when consistently hitting target FPS with load headroom)
        boolean hittingTarget = sample.fps >= (target - 0.6);
        double maxCpuLoad = 0.0;
        for (Models.CpuClusterTelemetry ct : sample.cpuClusters) {
            if (ct.loadPct > maxCpuLoad) maxCpuLoad = ct.loadPct;
        }
        boolean hasHeadroom = sample.gpuLoadPct < trimGpuThreshold && maxCpuLoad < trimCpuThreshold;

        if (hittingTarget && hasHeadroom && cooldownTicks == 0) {
            stableTicks++;
            if (stableTicks >= requiredStableTicks) {
                stableTicks = 0;
                boolean changed = stepDownLowestLoad(sample);
                d.changed = changed;
                d.status = changed ? "stable_trim" : "stable_floor";
                lastStatus = d.status;
                fillDecisionIndices(d);
                return d;
            }
        } else {
            stableTicks = Math.max(0, stableTicks - 1);
        }

        d.status = "stable_hold";
        lastStatus = d.status;
        fillDecisionIndices(d);
        return d;
    }

    private boolean stepUpGpu(int step) {
        int next = Math.min(gpuCeilIdx, gpuCurIdx + step);
        if (next != gpuCurIdx) {
            gpuCurIdx = next;
            return true;
        }
        return false;
    }

    private boolean stepUpCluster(int idx, int step) {
        if (idx < 0 || idx >= clusterCurIdx.size()) return stepUpAllClusters(step);
        int cur = clusterCurIdx.get(idx);
        int next = Math.min(clusterCeilIdx.get(idx), cur + step);
        if (next != cur) {
            clusterCurIdx.set(idx, next);
            return true;
        }
        return false;
    }

    private boolean stepUpAllClusters(int step) {
        boolean any = false;
        for (int i = 0; i < clusterCurIdx.size(); i++) {
            int cur = clusterCurIdx.get(i);
            int next = Math.min(clusterCeilIdx.get(i), cur + step);
            if (next != cur) {
                clusterCurIdx.set(i, next);
                any = true;
            }
        }
        return any;
    }

    private boolean stepDownHeaviest(Models.TelemetrySample sample) {
        boolean any = false;
        boolean cpuHotterThanGpu = sample.tempsC != null
                && sample.tempsC.cpu > (sample.tempsC.gpu + 2.0);
        boolean gpuHeavy = sample.gpuLoadPct >= 82.0;

        // Protect high-IPC Prime cluster (i > 0) by preferring multi-core C0 trim first under thermal/power cap
        // unless Prime itself is strictly hotter by >3C or C0 has already hit its floor!
        int chosenCluster = -1;
        double bestTrimScore = -1e9;
        double c0Temp = (!sample.cpuClusters.isEmpty() && sample.cpuClusters.get(0).tempC > 5.0)
                ? sample.cpuClusters.get(0).tempC : (sample.tempsC != null ? sample.tempsC.cpu : 75.0);
        for (int i = 0; i < clusterCurIdx.size(); i++) {
            int cur = clusterCurIdx.get(i);
            if (cur <= clusterFloorIdx.get(i)) continue;
            double load = (i < sample.cpuClusters.size()) ? sample.cpuClusters.get(i).loadPct : 50.0;
            double temp = (i < sample.cpuClusters.size() && sample.cpuClusters.get(i).tempC > 5.0)
                    ? sample.cpuClusters.get(i).tempC : c0Temp;
            double headroomSteps = (cur - clusterFloorIdx.get(i));
            // Multi-core C0 burns 2x-3x more heat per step while Prime C1 carries single-thread render latency
            double score = headroomSteps * 4.0 + (i == 0 ? 35.0 : 0.0) - (i > 0 && load >= 35.0 ? 28.0 : 0.0);
            if (i > 0 && temp > c0Temp + 3.0) {
                score += (temp - c0Temp) * 8.0;
            }
            if (score > bestTrimScore) {
                bestTrimScore = score;
                chosenCluster = i;
            }
        }

        // If CPU is the hot domain (or GPU is the FPS bottleneck), trim chosen CPU cluster BEFORE touching GPU!
        if (chosenCluster >= 0 && (cpuHotterThanGpu || gpuHeavy)) {
            clusterCurIdx.set(chosenCluster, clusterCurIdx.get(chosenCluster) - 1);
            return true;
        }

        if (gpuCurIdx > gpuFloorIdx && sample.gpuLoadPct >= 45.0) {
            gpuCurIdx--;
            any = true;
        }
        if (chosenCluster >= 0) {
            clusterCurIdx.set(chosenCluster, clusterCurIdx.get(chosenCluster) - 1);
            any = true;
        }
        if (!any && gpuCurIdx > gpuFloorIdx) {
            gpuCurIdx--;
            any = true;
        }
        return any;
    }

    private boolean stepDownLowestLoad(Models.TelemetrySample sample) {
        // Trim whichever domain has the most headroom above floor
        boolean changed = false;
        if (gpuCurIdx > gpuFloorIdx && sample.gpuLoadPct < 65.0) {
            gpuCurIdx--;
            changed = true;
        }
        for (int i = clusterCurIdx.size() - 1; i >= 0; i--) {
            int cur = clusterCurIdx.get(i);
            double load = i < sample.cpuClusters.size() ? sample.cpuClusters.get(i).loadPct : 0.0;
            if (cur > clusterFloorIdx.get(i) && load < 65.0) {
                clusterCurIdx.set(i, cur - 1);
                changed = true;
            }
        }
        return changed;
    }

    private void fillDecisionIndices(StepDecision d) {
        d.clusterMaxIdx.clear();
        d.clusterMaxIdx.addAll(clusterCurIdx);
        d.gpuMaxIdx = gpuCurIdx;
    }

    private static int indexOfNearestInt(List<Integer> list, int val) {
        int bestIdx = 0;
        int bestDiff = Integer.MAX_VALUE;
        for (int i = 0; i < list.size(); i++) {
            int diff = Math.abs(list.get(i) - val);
            if (diff < bestDiff) {
                bestDiff = diff;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static int indexOfNearestLong(List<Long> list, long val) {
        int bestIdx = 0;
        long bestDiff = Long.MAX_VALUE;
        for (int i = 0; i < list.size(); i++) {
            long diff = Math.abs(list.get(i) - val);
            if (diff < bestDiff) {
                bestDiff = diff;
                bestIdx = i;
            }
        }
        return bestIdx;
    }
}
