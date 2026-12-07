// SPDX-License-Identifier: GPL-3.0-only
package com.pocketperf.daemon;

import com.pocketperf.protocol.Models;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Real rendering FPS, FrameTime, 1% Low FPS, and Jank collector via SurfaceFlinger layer latency.
 * Handles Android 11-15 bare layer names and Android 16 RequestedLayerState{name parentId=...} format,
 * prioritizing active (BLAST) SurfaceView game layers (~12ms per sample on SM8750P).
 */
public final class FpsCollector {

    private static final long PENDING_FENCE_NS = Long.MAX_VALUE;
    private static final Pattern RESUMED_PKG_PATTERN =
            Pattern.compile("u\\d+\\s+([a-zA-Z0-9._]+)/([^\\s}]+)");

    private String currentPkg = "";
    private String currentActivity = "";
    private String currentLayer = "";
    private long lastPkgScanMs = 0L;
    private int consecutiveEmptyPolls = 0;

    private long lastPresentNs = 0L;
    private long lastFrameEventWallMs = 0L;
    private double lastRefreshHz = 60.0;

    // Rolling history of recent presented frames: [presentNs, deltaMs]
    private final Deque<double[]> rollingFrames = new ArrayDeque<>();
    private final Deque<Double> recentThree = new ArrayDeque<>();

    public static final class FrameWindowStats {
        public double fps;
        public double fps1Low;
        public double avgFrameTimeMs;
        public List<Double> tickFrameTimesMs = new ArrayList<>();
        public int janks;
        public int bigJanks;
        public boolean staticScreen;
    }

    public String getCurrentPkg() {
        return currentPkg;
    }

    public void sampleInto(Models.TelemetrySample out, long nowMs) {
        // Refresh foreground package every 1500ms or when no layer cached
        boolean needPkg = (nowMs - lastPkgScanMs) >= 1500 || currentLayer.isEmpty() || consecutiveEmptyPolls >= 3;
        if (needPkg) {
            lastPkgScanMs = nowMs;
            String[] fgInfo = detectForegroundComponent();
            String fg = fgInfo[0];
            String fgAct = fgInfo[1];
            if (!fg.isEmpty() && (!fg.equals(currentPkg) || (!fgAct.isEmpty() && !fgAct.equals(currentActivity)))) {
                currentPkg = fg;
                currentActivity = fgAct;
                currentLayer = "";
                resetFrameState();
            }
            if (currentLayer.isEmpty() || consecutiveEmptyPolls >= 3) {
                String resolved = resolveActiveLayer(currentPkg, currentActivity);
                if (!resolved.equals(currentLayer)) {
                    currentLayer = resolved;
                    resetFrameState();
                }
                consecutiveEmptyPolls = 0;
            }
        }

        out.fgPkg = currentPkg;
        out.fgLayer = currentLayer;
        out.refreshHz = lastRefreshHz;

        if (currentLayer.isEmpty()) {
            out.staticScreen = true;
            return;
        }

        String raw = SysfsReader.execQuick(
                "dumpsys SurfaceFlinger --latency \"" + currentLayer.replace("\"", "\\\"") + "\"", 800);
        List<Long> newTimestamps = parseLatencyTimestamps(raw);
        if (newTimestamps.isEmpty()) {
            consecutiveEmptyPolls++;
            // Check if screen has been static for > 650ms
            boolean isStatic = (lastFrameEventWallMs == 0L) || ((nowMs - lastFrameEventWallMs) > 650L);
            out.staticScreen = isStatic;
            if (!isStatic) {
                FrameWindowStats st = computeFromRolling(Collections.emptyList(), false);
                applyStats(out, st);
            }
            return;
        }

        consecutiveEmptyPolls = 0;
        List<Double> tickDeltas = new ArrayList<>();
        int janks = 0;
        int bigJanks = 0;

        for (long tsNs : newTimestamps) {
            if (tsNs <= lastPresentNs) continue;
            if (lastPresentNs > 0L) {
                double dtMs = (tsNs - lastPresentNs) / 1_000_000.0;
                // Filter absurd gaps (> 2000ms means app was paused/backgrounded)
                if (dtMs > 1.0 && dtMs < 2000.0) {
                    tickDeltas.add(round2(dtMs));
                    rollingFrames.addLast(new double[] { tsNs / 1_000_000.0, dtMs });
                    if (isJank(dtMs, recentThree, false)) janks++;
                    if (isJank(dtMs, recentThree, true)) bigJanks++;
                    pushRecentThree(dtMs);
                }
            }
            lastPresentNs = tsNs;
            lastFrameEventWallMs = nowMs;
        }

        // Keep last 4 seconds / 360 frames in rolling buffer for stable 1% Low FPS
        double newestMs = lastPresentNs / 1_000_000.0;
        while (rollingFrames.size() > 360 ||
                (!rollingFrames.isEmpty() && (newestMs - rollingFrames.peekFirst()[0]) > 4000.0)) {
            rollingFrames.pollFirst();
        }

        boolean isStatic = tickDeltas.isEmpty() && ((nowMs - lastFrameEventWallMs) > 650L);
        FrameWindowStats st = computeFromRolling(tickDeltas, isStatic);
        st.janks = janks;
        st.bigJanks = bigJanks;
        applyStats(out, st);
    }

    private void applyStats(Models.TelemetrySample out, FrameWindowStats st) {
        out.fps = st.fps;
        out.fps1Low = st.fps1Low;
        out.frameTimeMs = st.avgFrameTimeMs;
        out.frameTimesMs = st.tickFrameTimesMs;
        out.jankCount = st.janks;
        out.bigJankCount = st.bigJanks;
        out.staticScreen = st.staticScreen;
    }

    private FrameWindowStats computeFromRolling(List<Double> tickDeltas, boolean isStatic) {
        List<Double> allDeltas = new ArrayList<>(rollingFrames.size());
        List<Double> shortDeltas = new ArrayList<>();
        double newestMs = rollingFrames.isEmpty() ? 0.0 : rollingFrames.peekLast()[0];
        for (double[] f : rollingFrames) {
            allDeltas.add(f[1]);
            if ((newestMs - f[0]) <= 1050.0) {
                shortDeltas.add(f[1]);
            }
        }
        return computeWindowStats(shortDeltas, allDeltas, tickDeltas, isStatic);
    }

    /**
     * Pure-math FPS / FrameTime / 1% Low calculator (unit-tested in host JVM).
     */
    public static FrameWindowStats computeWindowStats(
            List<Double> recent1sDeltas,
            List<Double> rollingDeltas,
            List<Double> tickDeltas,
            boolean isStatic) {
        FrameWindowStats st = new FrameWindowStats();
        st.staticScreen = isStatic;
        if (isStatic || recent1sDeltas == null || recent1sDeltas.isEmpty()) {
            st.fps = 0.0;
            st.fps1Low = 0.0;
            st.avgFrameTimeMs = 0.0;
            return st;
        }

        double sumMs = 0.0;
        for (double dt : recent1sDeltas) sumMs += dt;
        double meanMs = sumMs / recent1sDeltas.size();
        st.avgFrameTimeMs = round2(meanMs);
        st.fps = meanMs > 0.1 ? round1(1000.0 / meanMs) : 0.0;

        // 1% Low FPS = 1000 / 99th-percentile frametime over rolling window
        List<Double> base = (rollingDeltas != null && !rollingDeltas.isEmpty()) ? rollingDeltas : recent1sDeltas;
        st.fps1Low = round1(computeOnePercentLowFps(base));

        // Downsample tick frame times to at most 24 points per telemetry packet to keep JSON compact
        if (tickDeltas != null && !tickDeltas.isEmpty()) {
            int maxPts = 24;
            if (tickDeltas.size() <= maxPts) {
                st.tickFrameTimesMs.addAll(tickDeltas);
            } else {
                double stride = tickDeltas.size() / (double) maxPts;
                for (int i = 0; i < maxPts; i++) {
                    int idx = Math.min(tickDeltas.size() - 1, (int) (i * stride));
                    st.tickFrameTimesMs.add(tickDeltas.get(idx));
                }
            }
        }
        return st;
    }

    public static double computeOnePercentLowFps(List<Double> frameTimesMs) {
        if (frameTimesMs == null || frameTimesMs.isEmpty()) return 0.0;
        List<Double> sorted = new ArrayList<>(frameTimesMs);
        Collections.sort(sorted);
        int n = sorted.size();
        int worstCount = Math.max(1, (int) Math.ceil(n * 0.01));
        double worstSum = 0.0;
        for (int i = n - worstCount; i < n; i++) {
            worstSum += sorted.get(i);
        }
        double avgWorstMs = worstSum / worstCount;
        return avgWorstMs > 0.1 ? (1000.0 / avgWorstMs) : 0.0;
    }

    /**
     * PerfDog / Scene Jank rule:
     * - Jank: frame time > 2x avg of previous 3 frames AND > 83.33ms (2 frames @ 24fps / 5 frames @ 60fps)
     * - BigJank: frame time > 2x avg of previous 3 frames AND > 125.0ms
     */
    public static boolean isJank(double dtMs, Deque<Double> prev3, boolean big) {
        double threshold = big ? 125.0 : 83.33;
        if (dtMs <= threshold) return false;
        if (prev3 == null || prev3.isEmpty()) return dtMs > threshold;
        double sum = 0.0;
        for (double v : prev3) sum += v;
        double avg = sum / prev3.size();
        return dtMs > (avg * 2.0);
    }

    private void pushRecentThree(double dtMs) {
        if (recentThree.size() >= 3) recentThree.pollFirst();
        recentThree.addLast(dtMs);
    }

    private void resetFrameState() {
        lastPresentNs = 0L;
        lastFrameEventWallMs = 0L;
        rollingFrames.clear();
        recentThree.clear();
    }

    public List<Long> parseLatencyTimestamps(String raw) {
        List<Long> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        String[] lines = raw.split("\\r?\\n");
        if (lines.length < 2) return out;
        long refreshNs = SysfsReader.parseLongSafe(lines[0].trim(), 0L);
        if (refreshNs > 1_000_000L && refreshNs < 100_000_000L) {
            lastRefreshHz = round1(1_000_000_000.0 / refreshNs);
        }
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) continue;
            String[] cols = line.split("\\s+");
            if (cols.length < 3) continue;
            long actualPresent = SysfsReader.parseLongSafe(cols[1], 0L);
            if (actualPresent > 0L && actualPresent < PENDING_FENCE_NS) {
                out.add(actualPresent);
            }
        }
        return out;
    }

    /**
     * Parses `dumpsys SurfaceFlinger --list` for Android 11-15 bare lines and Android 16 RequestedLayerState lines.
     */
    public static String pickBestLayerFromList(String sfListOutput, String pkg) {
        return pickBestLayerFromList(sfListOutput, pkg, "");
    }

    public static String pickBestLayerFromList(String sfListOutput, String pkg, String activityShort) {
        if (sfListOutput == null || sfListOutput.isEmpty()) return "";
        String bestBlast = "";
        String bestSurfaceView = "";
        String bestActBufferWindow = "";
        int bestActBufferId = -1;
        String bestPkgBufferWindow = "";
        int bestPkgBufferId = -1;
        String bestWindow = "";

        String pkgSlash = (pkg != null && !pkg.isEmpty()) ? (pkg + "/") : "";
        String actFilter = (activityShort != null) ? activityShort.trim() : "";

        for (String rawLine : sfListOutput.split("\\r?\\n")) {
            String name = extractLayerName(rawLine);
            if (name.isEmpty()) continue;
            if (name.startsWith("Background for ") || name.startsWith("Bounds for ")
                    || name.contains("ActivityRecordInputSink")
                    || name.startsWith("ActivityRecord{")
                    || name.startsWith("Surface(name=")
                    || name.contains("animation-leash")
                    || name.startsWith("Splash Screen ")
                    || name.startsWith("PocketPerf")) {
                continue;
            }
            if (pkg != null && !pkg.isEmpty() && !name.contains(pkg)) {
                continue;
            }
            if (name.contains("SurfaceView[") && name.contains("(BLAST)")) {
                bestBlast = name;
            } else if (name.contains("SurfaceView[")) {
                if (bestSurfaceView.isEmpty()) bestSurfaceView = name;
            } else if (!pkgSlash.isEmpty() && name.startsWith(pkgSlash)) {
                // Direct BufferStateLayer (e.g. Vulkan NativeActivity without leading hex WindowState hash)
                int id = extractLayerNumericId(name);
                if (!actFilter.isEmpty() && name.contains(actFilter)) {
                    if (bestActBufferWindow.isEmpty() || id >= bestActBufferId) {
                        bestActBufferWindow = name;
                        bestActBufferId = id;
                    }
                } else if (bestPkgBufferWindow.isEmpty() || id >= bestPkgBufferId) {
                    bestPkgBufferWindow = name;
                    bestPkgBufferId = id;
                }
            } else if (name.contains("/")) {
                if (!actFilter.isEmpty() && name.contains(actFilter)) {
                    bestWindow = name;
                } else if (bestWindow.isEmpty()) {
                    bestWindow = name;
                }
            }
        }
        if (!bestBlast.isEmpty()) return bestBlast;
        if (!bestSurfaceView.isEmpty()) return bestSurfaceView;
        if (!bestActBufferWindow.isEmpty()) return bestActBufferWindow;
        if (!bestPkgBufferWindow.isEmpty()) return bestPkgBufferWindow;
        return bestWindow;
    }

    private static int extractLayerNumericId(String name) {
        int hash = name.lastIndexOf('#');
        if (hash < 0 || hash + 1 >= name.length()) return 0;
        return SysfsReader.parseIntSafe(name.substring(hash + 1), 0);
    }

    public static String extractLayerName(String rawLine) {
        if (rawLine == null) return "";
        String s = rawLine.trim();
        if (s.startsWith("RequestedLayerState{")) {
            int start = "RequestedLayerState{".length();
            int pIdx = s.indexOf(" parentId=", start);
            if (pIdx > start) {
                return s.substring(start, pIdx).trim();
            }
            int end = s.lastIndexOf('}');
            if (end > start) {
                return s.substring(start, end).trim();
            }
        }
        return s;
    }

    private String[] detectForegroundComponent() {
        String out = SysfsReader.execQuick(
                "dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity' | head -n 3", 600);
        Matcher m = RESUMED_PKG_PATTERN.matcher(out);
        if (m.find()) {
            return new String[] { m.group(1), shortActivityName(m.group(2)) };
        }
        String win = SysfsReader.execQuick("dumpsys window displays | grep -m 1 mCurrentFocus", 600);
        Matcher m2 = RESUMED_PKG_PATTERN.matcher(win);
        if (m2.find()) {
            return new String[] { m2.group(1), shortActivityName(m2.group(2)) };
        }
        return new String[] { "", "" };
    }

    private static String shortActivityName(String comp) {
        if (comp == null) return "";
        int dot = comp.lastIndexOf('.');
        return (dot >= 0 && dot + 1 < comp.length()) ? comp.substring(dot + 1) : comp;
    }

    private String resolveActiveLayer(String pkg, String activityShort) {
        String sfList = SysfsReader.execQuick("dumpsys SurfaceFlinger --list", 900);
        String chosen = pickBestLayerFromList(sfList, pkg, activityShort);
        if (chosen.isEmpty() && pkg != null && !pkg.isEmpty()) {
            // Fallback: any active BLAST SurfaceView if game runs under child package name
            chosen = pickBestLayerFromList(sfList, "", "");
        }
        return chosen;
    }

    private static double round1(double v) { return Math.round(v * 10.0) / 10.0; }
    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
