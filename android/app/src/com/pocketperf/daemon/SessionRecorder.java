// SPDX-License-Identifier: GPL-3.0-only
package com.pocketperf.daemon;

import com.pocketperf.protocol.JsonUtil;
import com.pocketperf.protocol.Models;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Scene / PerfDog style performance session recorder persisted directly on the handheld.
 * Supports starting/stopping from either the handheld OSD or Windows PC, and downloading full traces to PC.
 */
public final class SessionRecorder {

    public static final int MAX_RECORD_SAMPLES = 14_400; // ~2 hours at 500ms sampling to prevent OOM in app_process

    private final File sessionsDir;

    private boolean recording = false;
    private String currentId = "";
    private String currentLabel = "";
    private String currentPkg = "";
    private String deviceModel = "";
    private long startedAtMs = 0L;
    private BufferedWriter activeWriter = null;
    private final List<Models.TelemetrySample> activeSamples = new ArrayList<>();

    public SessionRecorder(File dataDir) {
        this.sessionsDir = new File(dataDir, "sessions");
        if (!sessionsDir.exists()) sessionsDir.mkdirs();
    }

    public synchronized boolean isRecording() {
        return recording;
    }

    public synchronized int getElapsedSec() {
        if (!recording || startedAtMs <= 0L) return 0;
        return (int) Math.max(0L, (System.currentTimeMillis() - startedAtMs) / 1000L);
    }

    public synchronized String getCurrentId() {
        return currentId;
    }

    public synchronized String start(String label, String fgPkg, String model) {
        if (recording) {
            stop();
        }
        startedAtMs = System.currentTimeMillis();
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(startedAtMs));
        currentId = "rec_" + stamp;
        currentPkg = fgPkg != null ? fgPkg : "";
        deviceModel = model != null ? model : "Handheld";
        if (label != null && !label.trim().isEmpty()) {
            currentLabel = label.trim();
        } else if (!currentPkg.isEmpty()) {
            int dot = currentPkg.lastIndexOf('.');
            currentLabel = (dot >= 0 && dot + 1 < currentPkg.length()) ? currentPkg.substring(dot + 1) : currentPkg;
        } else {
            currentLabel = "Session " + stamp;
        }
        activeSamples.clear();
        try {
            File f = new File(sessionsDir, currentId + ".jsonl");
            activeWriter = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8));
            recording = true;
        } catch (Exception ignored) {
            recording = false;
            activeWriter = null;
        }
        return currentId;
    }

    public synchronized void onSample(Models.TelemetrySample sample) {
        onSample(sample, null);
    }

    /**
     * Appends one telemetry sample to disk & summary buffer.
     * Returns true if the recording hit MAX_RECORD_SAMPLES and auto-stopped cleanly.
     */
    public synchronized boolean onSample(Models.TelemetrySample sample, String preSerializedJson) {
        if (!recording || activeWriter == null) return false;
        if (currentPkg.isEmpty() && sample.fgPkg != null && !sample.fgPkg.isEmpty()) {
            currentPkg = sample.fgPkg;
        }
        activeSamples.add(sample);
        try {
            activeWriter.write(preSerializedJson != null ? preSerializedJson : JsonUtil.stringify(sample.toMap()));
            activeWriter.newLine();
            if (activeSamples.size() % 10 == 0) {
                activeWriter.flush();
            }
        } catch (Exception ignored) {}
        if (activeSamples.size() >= MAX_RECORD_SAMPLES) {
            stop();
            return true;
        }
        return false;
    }

    public synchronized Models.SessionSummary stop() {
        if (!recording) return null;
        recording = false;
        try {
            if (activeWriter != null) {
                activeWriter.flush();
                activeWriter.close();
            }
        } catch (Exception ignored) {}
        activeWriter = null;

        Models.SessionSummary summary = computeSummary(
                currentId, currentLabel, currentPkg, deviceModel, startedAtMs, activeSamples);
        try {
            File sf = new File(sessionsDir, currentId + ".summary.json");
            try (FileOutputStream fos = new FileOutputStream(sf)) {
                fos.write(JsonUtil.stringify(summary.toMap()).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {}
        activeSamples.clear();
        return summary;
    }

    public static Models.SessionSummary computeSummary(
            String id, String label, String pkg, String model, long startedAtMs,
            List<Models.TelemetrySample> samples) {
        Models.SessionSummary s = new Models.SessionSummary();
        s.id = id;
        s.label = label;
        s.pkg = pkg;
        s.deviceModel = model;
        s.startedAtMs = startedAtMs;
        s.sampleCount = samples != null ? samples.size() : 0;
        if (samples == null || samples.isEmpty()) return s;

        long firstTs = samples.get(0).tsMs;
        long lastTs = samples.get(samples.size() - 1).tsMs;
        s.durationSec = (int) Math.max(1L, Math.round((lastTs - firstTs) / 1000.0));

        double fpsSum = 0.0;
        int fpsCount = 0;
        double minFps = Double.MAX_VALUE;
        double maxFps = 0.0;
        double ftSum = 0.0;
        int ftCount = 0;
        int totalJanks = 0;
        int totalFramePoints = 0;
        List<Double> allFrameTimes = new ArrayList<>();

        double pwrSum = 0.0;
        int pwrCount = 0;
        double peakPwr = 0.0;

        double socSum = 0.0;
        int socCount = 0;
        double peakSoc = 0.0;
        double peakBat = 0.0;

        for (Models.TelemetrySample t : samples) {
            if (!t.staticScreen && t.fps > 0.5) {
                fpsSum += t.fps;
                fpsCount++;
                if (t.fps < minFps) minFps = t.fps;
                if (t.fps > maxFps) maxFps = t.fps;
            }
            if (t.frameTimeMs > 0.1) {
                ftSum += t.frameTimeMs;
                ftCount++;
            }
            totalJanks += t.jankCount;
            if (t.frameTimesMs != null && !t.frameTimesMs.isEmpty()) {
                allFrameTimes.addAll(t.frameTimesMs);
                totalFramePoints += t.frameTimesMs.size();
            } else if (!t.staticScreen && t.frameTimeMs > 0.1) {
                allFrameTimes.add(t.frameTimeMs);
                totalFramePoints++;
            }
            if (t.power != null && t.power.systemW > 0.05) {
                pwrSum += t.power.systemW;
                pwrCount++;
                if (t.power.systemW > peakPwr) peakPwr = t.power.systemW;
            }
            if (t.tempsC != null) {
                if (t.tempsC.soc > 1.0) {
                    socSum += t.tempsC.soc;
                    socCount++;
                    if (t.tempsC.soc > peakSoc) peakSoc = t.tempsC.soc;
                }
                if (t.tempsC.battery > peakBat) peakBat = t.tempsC.battery;
            }
        }

        s.avgFps = fpsCount > 0 ? round1(fpsSum / fpsCount) : 0.0;
        s.minFps = fpsCount > 0 ? round1(minFps) : 0.0;
        s.maxFps = round1(maxFps);
        s.avgFrameTimeMs = ftCount > 0 ? round2(ftSum / ftCount) : 0.0;
        s.fps1Low = round1(FpsCollector.computeOnePercentLowFps(allFrameTimes));
        s.totalJanks = totalJanks;
        s.jankRatePct = totalFramePoints > 0 ? round2((totalJanks * 100.0) / totalFramePoints) : 0.0;
        s.avgPowerW = pwrCount > 0 ? round2(pwrSum / pwrCount) : 0.0;
        s.peakPowerW = round2(peakPwr);
        s.fpsPerWatt = s.avgPowerW > 0.1 ? round2(s.avgFps / s.avgPowerW) : 0.0;
        s.avgSocTempC = socCount > 0 ? round1(socSum / socCount) : 0.0;
        s.peakSocTempC = round1(peakSoc);
        s.peakBatTempC = round1(peakBat);
        return s;
    }

    public synchronized List<Models.SessionSummary> listSessions() {
        List<Models.SessionSummary> out = new ArrayList<>();
        File[] files = sessionsDir.listFiles();
        if (files == null) return out;
        Arrays.sort(files, (a, b) -> b.getName().compareTo(a.getName()));
        for (File f : files) {
            if (!f.getName().endsWith(".summary.json")) continue;
            try {
                String text = readFileString(f);
                out.add(Models.SessionSummary.fromMap(JsonUtil.parseObject(text)));
            } catch (Exception ignored) {}
        }
        return out;
    }

    public synchronized Map<String, Object> loadSessionFull(String sessionId) {
        if (sessionId == null || sessionId.contains("/") || sessionId.contains("..")) return null;
        File sf = new File(sessionsDir, sessionId + ".summary.json");
        File df = new File(sessionsDir, sessionId + ".jsonl");
        if (!df.isFile()) return null;

        Map<String, Object> res = JsonUtil.obj();
        if (sf.isFile()) {
            try {
                res.put("summary", JsonUtil.parseObject(readFileString(sf)));
            } catch (Exception ignored) {}
        }
        List<Object> samples = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(df), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null && samples.size() < MAX_RECORD_SAMPLES) {
                line = line.trim();
                if (line.isEmpty()) continue;
                try {
                    samples.add(JsonUtil.parseObject(line));
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
        res.put("samples", samples);
        return res;
    }

    public synchronized boolean deleteSession(String sessionId) {
        if (sessionId == null || sessionId.contains("/") || sessionId.contains("..")) return false;
        boolean a = new File(sessionsDir, sessionId + ".summary.json").delete();
        boolean b = new File(sessionsDir, sessionId + ".jsonl").delete();
        return a || b;
    }

    private static String readFileString(File f) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
        }
        return sb.toString().trim();
    }

    private static double round1(double v) { return Math.round(v * 10.0) / 10.0; }
    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
