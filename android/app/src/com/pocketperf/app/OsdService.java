// SPDX-License-Identifier: GPL-3.0-only
package com.pocketperf.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.pocketperf.protocol.JsonUtil;
import com.pocketperf.protocol.Models;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Minimalist frosted-white in-game Floating OSD Telemetry HUD + Beginner-Friendly Quick Drawer Overlay.
 * Displays live frame rate, power, temps, and one-tap performance/fan/anti-throttle controls.
 */
public final class OsdService extends Service implements DaemonClient.Listener {

    public static final String ACTION_START = "com.pocketperf.OSD_START";
    public static final String ACTION_STOP = "com.pocketperf.OSD_STOP";
    public static final String ACTION_CYCLE_MODE = "com.pocketperf.OSD_CYCLE";

    private static final String CHANNEL_ID = "pocketperf_osd";
    private static final int NOTIF_ID = 27183;

    public static volatile boolean isRunning = false;

    private WindowManager wm;
    private WindowManager.LayoutParams lp;
    private LinearLayout rootBox;
    private TextView hudText;
    private TextView thermalWarnText;
    private SparklineView osdSpark;
    private LinearLayout drawerBox;
    private TextView btnAutoTdp;
    private TextView btnTargetFps;
    private TextView btnThermalRelax;
    private TextView btnRec;
    private final Map<String, TextView> presetChips = new LinkedHashMap<>();

    private final DaemonClient client = new DaemonClient();
    private Models.DeviceCaps caps;
    private Models.TelemetrySample lastSample;
    private String activePreset = "";
    private boolean autoTdpEnabled = false;
    private int autoTdpTargetFps = 60;
    private String autoTdpAggr = "balanced";
    private int autoTdpMaxTempC = 88;
    private double autoTdpMaxPowerW = 17.5;
    private boolean thermalRelaxEnabled = false;
    private int safetySocTempC = 95;
    private int safetyBatTempC = 45;
    private boolean thermalCruiseEnabled = true;
    private int thermalCruiseSocTempC = 88;
    private double thermalCruiseMaxPowerW = 17.5;
    private boolean thermalAutoRecover = true;
    private List<Models.FanPoint> currentFanCurve = Models.FanConfig.defaultBalancedCurve();
    private int currentFanManualPct = 50;
    private int currentFanMaxPct = 100;
    private int gpuFreqIdx = -1;
    private boolean lastRecState = false;

    private int osdMode = 1; // 0 = Mini bar, 1 = Detailed HUD, 2 = Graph + Mini
    private boolean drawerExpanded = false;

    @Override
    public void onCreate() {
        super.onCreate();
        isRunning = true;
        startAsForeground();
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return;
        }
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (!buildOverlay()) {
            stopSelf();
            return;
        }
        client.setListener(this);
        client.connectAsync();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String act = intent.getAction();
            if (ACTION_STOP.equals(act)) {
                stopSelf();
                return START_NOT_STICKY;
            } else if (ACTION_CYCLE_MODE.equals(act)) {
                osdMode = (osdMode + 1) % 3;
                updateOsdLayoutMode();
            }
        }
        return START_STICKY;
    }

    private void startAsForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "PocketPerf 悬浮监控", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }

        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification notif = new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("PocketPerf 悬浮窗运行中")
                .setContentText("轻点悬浮窗可快速切换性能模式与散热")
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, notif);
        }
    }

    private boolean buildOverlay() {
        rootBox = new LinearLayout(this);
        rootBox.setOrientation(LinearLayout.VERTICAL);
        rootBox.setPadding(dp(10), dp(7), dp(10), dp(7));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE8FFFFFF);
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), 0xFFD0D8E4);
        rootBox.setBackground(bg);

        hudText = new TextView(this);
        hudText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        hudText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        hudText.setTextColor(0xFF0F172A);
        hudText.setText("PocketPerf 连接中...");
        rootBox.addView(hudText);

        thermalWarnText = new TextView(this);
        thermalWarnText.setTypeface(Typeface.DEFAULT_BOLD);
        thermalWarnText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        thermalWarnText.setTextColor(0xFFDC2626);
        thermalWarnText.setPadding(dp(6), dp(2), dp(6), dp(2));
        GradientDrawable warnBg = new GradientDrawable();
        warnBg.setColor(0xFFFEE2E2);
        warnBg.setCornerRadius(dp(6));
        thermalWarnText.setBackground(warnBg);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wlp.topMargin = dp(4);
        thermalWarnText.setLayoutParams(wlp);
        thermalWarnText.setVisibility(View.GONE);
        rootBox.addView(thermalWarnText);

        osdSpark = new SparklineView(this, 60);
        osdSpark.applyTheme(true);
        osdSpark.setShowLegend(false);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(dp(196), dp(46));
        spLp.topMargin = dp(4);
        osdSpark.setLayoutParams(spLp);
        osdSpark.setVisibility(View.GONE);
        rootBox.addView(osdSpark);

        drawerBox = buildQuickDrawer();
        drawerBox.setVisibility(View.GONE);
        rootBox.addView(drawerBox);

        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = dp(16);
        lp.y = dp(16);

        setupDragAndTap(rootBox);
        try {
            wm.addView(rootBox, lp);
        } catch (Throwable ignored) {
            rootBox = null;
            return false;
        }
        updateOsdLayoutMode();
        return true;
    }

    private LinearLayout buildQuickDrawer() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(6);
        box.setLayoutParams(blp);

        LinearLayout r1 = makeRow();
        presetChips.clear();
        for (UiLabels.PresetMeta pm : UiLabels.PRESETS) {
            final String pKey = pm.key;
            TextView chip = makeChip(pm.shortTitle, false, v -> {
                activePreset = pKey;
                refreshDrawerButtons();
                client.applyPreset(pKey);
            });
            presetChips.put(pKey, chip);
            r1.addView(chip);
        }
        box.addView(r1);

        LinearLayout r2 = makeRow();
        btnAutoTdp = makeChip("稳帧:关", false, v -> {
            autoTdpEnabled = !autoTdpEnabled;
            client.setAutoTdp(autoTdpEnabled, autoTdpTargetFps, autoTdpAggr, autoTdpMaxTempC, autoTdpMaxPowerW);
            refreshDrawerButtons();
        });
        r2.addView(btnAutoTdp);
        btnTargetFps = makeChip("目标:60帧", false, v -> {
            int[] targets = new int[] { 30, 45, 60, 90, 120 };
            int next = targets[0];
            for (int i = 0; i < targets.length; i++) {
                if (targets[i] == autoTdpTargetFps) {
                    next = targets[(i + 1) % targets.length];
                    break;
                }
            }
            autoTdpTargetFps = next;
            client.setAutoTdp(autoTdpEnabled, autoTdpTargetFps, autoTdpAggr, autoTdpMaxTempC, autoTdpMaxPowerW);
            refreshDrawerButtons();
        });
        r2.addView(btnTargetFps);
        btnThermalRelax = makeChip("防降频:关", false, v -> {
            thermalRelaxEnabled = !thermalRelaxEnabled;
            client.setThermalControl(thermalRelaxEnabled, safetySocTempC, safetyBatTempC,
                    thermalCruiseEnabled, thermalCruiseSocTempC, thermalCruiseMaxPowerW, thermalAutoRecover);
            refreshDrawerButtons();
        });
        r2.addView(btnThermalRelax);
        box.addView(r2);

        LinearLayout r3 = makeRow();
        r3.addView(makeChip("风:安静", false, v -> client.setFan("curve", currentFanManualPct, currentFanMaxPct, Models.FanConfig.defaultQuietCurve())));
        r3.addView(makeChip("风:均衡", false, v -> client.setFan("curve", currentFanManualPct, currentFanMaxPct, Models.FanConfig.defaultBalancedCurve())));
        r3.addView(makeChip("风:强力", false, v -> client.setFan("curve", currentFanManualPct, currentFanMaxPct, Models.FanConfig.defaultPerformanceCurve())));
        r3.addView(makeChip("GPU-", false, v -> stepGpu(-1)));
        r3.addView(makeChip("GPU+", false, v -> stepGpu(1)));
        box.addView(r3);

        LinearLayout r4 = makeRow();
        btnRec = makeChip("● 录制", false, v -> {
            if (lastSample != null && lastSample.recording) client.stopRecord(null);
            else client.startRecord("");
        });
        r4.addView(btnRec);
        r4.addView(makeChip("切显示", false, v -> {
            osdMode = (osdMode + 1) % 3;
            updateOsdLayoutMode();
        }));
        r4.addView(makeChip("收起", false, v -> {
            drawerExpanded = false;
            drawerBox.setVisibility(View.GONE);
        }));
        r4.addView(makeChip("关闭", false, v -> stopSelf()));
        box.addView(r4);

        return box;
    }

    private void stepGpu(int delta) {
        if (caps == null || !caps.gpu.available || caps.gpu.availableFreqsHz.isEmpty()) return;
        List<Long> freqs = caps.gpu.availableFreqsHz;
        if (gpuFreqIdx < 0) gpuFreqIdx = freqs.size() - 1;
        gpuFreqIdx = Models.clamp(gpuFreqIdx + delta, 0, freqs.size() - 1);
        client.setGpu(freqs.get(0), freqs.get(gpuFreqIdx), "", true);
    }

    private void refreshDrawerButtons() {
        for (Map.Entry<String, TextView> e : presetChips.entrySet()) {
            boolean active = e.getKey().equalsIgnoreCase(activePreset);
            if (active) {
                int bg = "max".equals(e.getKey()) ? 0xFFDC2626 : 0xFF2563EB;
                styleChip(e.getValue(), bg, 0xFFFFFFFF, bg);
            } else {
                styleChip(e.getValue(), 0xFFF3F5F8, 0xFF334155, 0xFFE2E8F0);
            }
        }
        if (btnAutoTdp != null) {
            btnAutoTdp.setText(autoTdpEnabled ? ("稳帧:" + autoTdpTargetFps + "帧") : "稳帧:关");
            styleChip(btnAutoTdp, autoTdpEnabled ? 0xFFE7F7EE : 0xFFF3F5F8,
                    autoTdpEnabled ? 0xFF15803D : 0xFF334155,
                    autoTdpEnabled ? 0xFF86EFAC : 0xFFE2E8F0);
        }
        if (btnTargetFps != null) {
            btnTargetFps.setText("目标:" + autoTdpTargetFps + "帧");
        }
        if (btnThermalRelax != null) {
            btnThermalRelax.setText(thermalRelaxEnabled ? "防降频:开" : "防降频:关");
            styleChip(btnThermalRelax, thermalRelaxEnabled ? 0xFFFEF3C7 : 0xFFF3F5F8,
                    thermalRelaxEnabled ? 0xFFB45309 : 0xFF334155,
                    thermalRelaxEnabled ? 0xFFFCD34D : 0xFFE2E8F0);
        }
        if (btnRec != null && lastSample != null) {
            btnRec.setText(lastSample.recording ? ("■ " + lastSample.recordElapsedSec + "s") : "● 录制");
            styleChip(btnRec, lastSample.recording ? 0xFFFEE2E2 : 0xFFF3F5F8,
                    lastSample.recording ? 0xFFDC2626 : 0xFF334155,
                    lastSample.recording ? 0xFFFCA5A5 : 0xFFE2E8F0);
        }
    }

    private void updateOsdLayoutMode() {
        if (osdSpark != null) {
            osdSpark.setVisibility(osdMode == 2 ? View.VISIBLE : View.GONE);
        }
        if (lastSample != null) renderHudText(lastSample);
    }

    private void setupDragAndTap(View target) {
        target.setOnTouchListener(new View.OnTouchListener() {
            int initX, initY;
            float downX, downY;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        initX = lp.x;
                        initY = lp.y;
                        downX = e.getRawX();
                        downY = e.getRawY();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = Math.round(e.getRawX() - downX);
                        int dy = Math.round(e.getRawY() - downY);
                        if (Math.abs(dx) > 10 || Math.abs(dy) > 10) {
                            moved = true;
                            lp.x = Math.max(0, initX + dx);
                            lp.y = Math.max(0, initY + dy);
                            try { wm.updateViewLayout(rootBox, lp); } catch (Exception ignored) {}
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) {
                            drawerExpanded = !drawerExpanded;
                            drawerBox.setVisibility(drawerExpanded ? View.VISIBLE : View.GONE);
                            refreshDrawerButtons();
                        }
                        return true;
                }
                return false;
            }
        });
    }

    @Override
    public void onConnected(Models.DeviceCaps caps, Map<String, Object> state) {
        this.caps = caps;
        if (state != null) onStateUpdate(state);
    }

    @Override
    public void onStateUpdate(Map<String, Object> state) {
        activePreset = JsonUtil.str(state, "activePreset", "");
        Map<String, Object> tdp = JsonUtil.map(state, "autoTdp");
        if (tdp != null) {
            autoTdpEnabled = JsonUtil.bool(tdp, "enabled", false);
            autoTdpTargetFps = JsonUtil.numInt(tdp, "targetFps", 60);
            autoTdpAggr = JsonUtil.str(tdp, "aggressiveness", "balanced");
            autoTdpMaxTempC = JsonUtil.numInt(tdp, "maxTempC", 88);
            autoTdpMaxPowerW = JsonUtil.numDouble(tdp, "maxPowerW", 17.5);
        }
        Map<String, Object> tc = JsonUtil.map(state, "thermalControl");
        if (tc != null) {
            thermalRelaxEnabled = JsonUtil.bool(tc, "relaxEnabled", false);
            safetySocTempC = JsonUtil.numInt(tc, "safetySocTempC", 95);
            safetyBatTempC = JsonUtil.numInt(tc, "safetyBatTempC", 45);
            thermalCruiseEnabled = JsonUtil.bool(tc, "cruiseEnabled", true);
            thermalCruiseSocTempC = JsonUtil.numInt(tc, "cruiseSocTempC", 88);
            thermalCruiseMaxPowerW = JsonUtil.numDouble(tc, "cruiseMaxPowerW", 17.5);
            thermalAutoRecover = JsonUtil.bool(tc, "autoRecover", true);
        }
        Map<String, Object> fan = JsonUtil.map(state, "fan");
        if (fan != null) {
            Models.FanConfig fc = Models.FanConfig.fromMap(fan);
            currentFanManualPct = fc.manualPct;
            currentFanMaxPct = fc.maxPct;
            if (fc.curve != null && !fc.curve.isEmpty()) {
                currentFanCurve = fc.curve;
            }
        }
        Map<String, Object> gt = JsonUtil.map(state, "gpuTarget");
        if (gt != null && caps != null && !caps.gpu.availableFreqsHz.isEmpty()) {
            long maxHz = JsonUtil.numLong(gt, "maxHz", 0);
            int best = 0;
            long bestDiff = Long.MAX_VALUE;
            for (int i = 0; i < caps.gpu.availableFreqsHz.size(); i++) {
                long d = Math.abs(caps.gpu.availableFreqsHz.get(i) - maxHz);
                if (d < bestDiff) { bestDiff = d; best = i; }
            }
            gpuFreqIdx = best;
        }
        refreshDrawerButtons();
    }

    @Override
    public void onTelemetry(Models.TelemetrySample s) {
        this.lastSample = s;
        osdSpark.push((float) s.fps, (float) s.power.systemW);
        renderHudText(s);
        if (drawerExpanded || s.recording != lastRecState) {
            lastRecState = s.recording;
            refreshDrawerButtons();
        }
    }

    private void renderHudText(Models.TelemetrySample s) {
        String fpsStr = s.staticScreen ? "静止" : String.format(Locale.US, "%.1f", s.fps);
        String fpsUnit = s.staticScreen ? "静止" : String.format(Locale.US, "%.1f帧", s.fps);
        String recTag = s.recording ? (" ●" + s.recordElapsedSec + "s") : "";

        if (osdMode == 0 || osdMode == 2) {
            hudText.setText(String.format(Locale.US,
                    "%s | %4.1fW | %2.0f°C | %d转%s",
                    fpsUnit, s.power.systemW, s.tempsC.soc, s.fan.rpm, recTag));
        } else {
            StringBuilder sb = new StringBuilder();
            if (s.staticScreen) {
                sb.append(String.format(Locale.US, "帧率 静止（省电待机）%s\n", recTag));
            } else {
                sb.append(String.format(Locale.US, "帧率 %-5s (低帧%.0f) %.1fms%s\n",
                        fpsStr, s.fps1Low, s.frameTimeMs, recTag));
            }
            sb.append(String.format(Locale.US, "功耗 %.1fW  电量%d%%  机身%.1f°C\n",
                    s.power.systemW, s.power.capacityPct, s.tempsC.skin));
            int totalC = s.cpuClusters.size();
            for (int i = totalC - 1; i >= 0; i--) {
                Models.CpuClusterTelemetry c = s.cpuClusters.get(i);
                sb.append(String.format(Locale.US, "%s %4dMHz (%2.0f%%)\n",
                        UiLabels.formatClusterShort(c.id, totalC), c.curKhz / 1000, c.loadPct));
            }
            sb.append(String.format(Locale.US, "GPU  %4dMHz (%2.0f%%)  芯片%.0f°C\n",
                    s.gpuCurMhz, s.gpuLoadPct, s.tempsC.soc));
            sb.append(String.format(Locale.US, "风扇 %d转(%d%%)  稳帧:%s",
                    s.fan.rpm, s.fan.pct, UiLabels.formatAutoTdpStatus(s.autoTdpStatus, true)));
            hudText.setText(sb.toString());
        }

        if (s.thermalThrottle != null && s.thermalThrottle.throttled) {
            thermalWarnText.setText("⚠ 偏热降频: " + s.thermalThrottle.summary);
            thermalWarnText.setVisibility(View.VISIBLE);
        } else {
            thermalWarnText.setVisibility(View.GONE);
        }
    }

    @Override
    public void onDisconnected(String reason) {
        hudText.setText("PocketPerf 已断开");
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        isRunning = false;
        client.disconnect();
        if (wm != null && rootBox != null) {
            try { wm.removeView(rootBox); } catch (Exception ignored) {}
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private LinearLayout makeRow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(4);
        r.setLayoutParams(rlp);
        return r;
    }

    private TextView makeChip(String text, boolean primary, View.OnClickListener onClick) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(8), dp(4), dp(8), dp(4));
        styleChip(tv, primary ? 0xFFEDF4FF : 0xFFF3F5F8,
                primary ? 0xFF2563EB : 0xFF334155,
                primary ? 0xFF93C5FD : 0xFFE2E8F0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(4);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(onClick);
        return tv;
    }

    private void styleChip(TextView tv, int bg, int fg, int border) {
        tv.setTextColor(fg);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(dp(7));
        d.setStroke(dp(1), border);
        tv.setBackground(d);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
