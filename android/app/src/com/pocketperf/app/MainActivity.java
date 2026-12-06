// SPDX-License-Identifier: GPL-3.0-only
package com.pocketperf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.pocketperf.protocol.JsonUtil;
import com.pocketperf.protocol.Models;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * PocketPerf Minimalist White Bento Landscape UI for Android Handhelds.
 * Designed for instant beginner clarity (guided one-tap modes, plain Chinese terminology,
 * visual game picker, and collapsible geek-only advanced tuning) while keeping 100% of
 * hardware controls and full gamepad D-Pad/ABXY focus support.
 */
public final class MainActivity extends Activity implements DaemonClient.Listener {

    // Minimalist Light Bento Palette
    private static final int COL_BG = 0xFFF5F7FA;
    private static final int COL_SURFACE = 0xFFFFFFFF;
    private static final int COL_SUBCARD = 0xFFF7F9FC;
    private static final int COL_CHIP_BG = 0xFFF3F5F8;
    private static final int COL_BORDER = 0xFFE5E9F0;
    private static final int COL_TEXT = 0xFF0F172A;
    private static final int COL_MUTED = 0xFF64748B;

    private static final int COL_BLUE = 0xFF2563EB;
    private static final int COL_BLUE_SOFT = 0xFFEDF4FF;
    private static final int COL_BLUE_BORDER = 0xFF93C5FD;

    private static final int COL_GREEN = 0xFF15803D;
    private static final int COL_GREEN_SOFT = 0xFFE7F7EE;

    private static final int COL_RED = 0xFFDC2626;
    private static final int COL_RED_SOFT = 0xFFFEE2E2;
    private static final int COL_RED_BORDER = 0xFFFECACA;

    private static final int COL_AMBER = 0xFFB45309;
    private static final int COL_AMBER_SOFT = 0xFFFEF3C7;
    private static final int COL_ORANGE = 0xFFEA580C;
    private static final int COL_VIOLET = 0xFF7C3AED;

    private final DaemonClient client = new DaemonClient();
    private final Map<String, String> appNameCache = new HashMap<>();
    private Models.DeviceCaps caps;
    private Models.TelemetrySample lastSample;
    private boolean suppressUi = false;
    private SeekBar activeDraggingSeekBar = null;
    private boolean autoUpgradedDaemon = false;
    private int lastOverrideCount = 0;

    // Header
    private TextView statusPill;
    private TextView thermalHeaderPill;
    private TextView btnOsdToggle;
    private TextView btnRecordTop;
    private TextView navFooterPill;

    // Nav & Pages
    private final List<LinearLayout> navButtons = new ArrayList<>();
    private final List<TextView> navIcons = new ArrayList<>();
    private final List<TextView> navTexts = new ArrayList<>();
    private final List<View> pages = new ArrayList<>();

    // Page 0: Realtime Monitor
    private LinearLayout monitorThermalBanner;
    private TextView monitorThermalBannerText;
    private TextView kpiFps, kpiFpsSub, kpiPower, kpiPowerSub, kpiTemp, kpiTempSub;
    private TextView kpiGpu, kpiGpuSub, kpiFan, kpiFanSub, kpiRam, kpiRamSub;
    private TextView monitorDetailText;
    private SparklineView mainSparkline;

    // Page 1: Performance Modes, Fan, Thermal & Collapsible Advanced
    private final Map<String, TextView> presetButtons = new LinkedHashMap<>();
    private TextView presetGuideTv;
    private String currentPreset = "";

    private TextView fanTitleTv, fanRpmTv, fanManualValTv, fanMaxCapValTv;
    private LinearLayout fanManualRow, fanCapRow, fanCustomBox;
    private SeekBar fanManualSeek, fanMaxCapSeek;
    private FanCurveView fanCurveView;
    private final List<FanPointViews> fanPointViews = new ArrayList<>();
    private TextView btnFanAuto, btnFanQuiet, btnFanBalanced, btnFanPerf, btnFanCustom, btnFanManual;
    private String currentFanMode = "auto";
    private int currentFanMaxPct = 100;
    private boolean fanCustomOpen = false;
    private List<Models.FanPoint> currentFanCurve = Models.FanConfig.defaultBalancedCurve();
    private List<Models.FanPoint> savedCustomFanCurve = null;

    private Switch swThermalRelax, swThermalCruise, swThermalAutoRecover;
    private TextView thermalStatePill, thermalSafetySocVal, thermalSafetyBatVal, thermalCruiseSocVal, thermalCruisePowerVal;
    private SeekBar thermalSafetySocSeek, thermalSafetyBatSeek, thermalCruiseSocSeek, thermalCruisePowerSeek;

    private boolean advancedExpanded = false;
    private TextView advancedToggleText;
    private LinearLayout advancedContainer;

    private Switch swGuard;
    private TextView guardInfoText;
    private TextView btnSchedStock, btnSchedPrimeBal, btnSchedPrimeAggr;
    private String currentSchedProfile = "stock";
    private LinearLayout cpuClustersBox;
    private final List<ClusterViews> clusterViewsList = new ArrayList<>();
    private TextView gpuTitleTv, gpuMaxValTv, gpuMinValTv, gpuLiveTv;
    private SeekBar gpuMaxSeek, gpuMinSeek;
    private Switch swGpuLock;

    // Page 2: Smart FPS (Auto-TDP)
    private Switch swAutoTdp;
    private TextView autoTdpStatusTv, autoTdpTempValTv, autoTdpPowerValTv;
    private SeekBar autoTdpTempSeek, autoTdpPowerSeek;
    private final List<TextView> tdpFpsChips = new ArrayList<>();
    private final List<TextView> tdpAggrChips = new ArrayList<>();
    private int selectedTdpFps = 60;
    private String selectedTdpAggr = "balanced";

    // Page 3: Per-Game Profiles & Recordings
    private EditText profilePkgEdit, profileLabelEdit;
    private LinearLayout profilesListBox;
    private LinearLayout sessionsListBox;

    // Page 4: PC Remote Control
    private Switch swLanEnable;
    private TextView lanEndpointTv, lanPinTv;

    private static final class ClusterViews {
        Models.CpuClusterInfo info;
        SeekBar maxSeek, minSeek;
        TextView maxTv, minTv, liveTv;
        Spinner govSpin;
        Switch lockSw;
        String boundGovernor = "";
    }

    private static final class FanPointViews {
        TextView tempTv;
        SeekBar pctSeek;
        TextView pctTv;
    }

    private static final class AppChoice implements Comparable<AppChoice> {
        final String label;
        final String pkg;
        final boolean userApp;

        AppChoice(String label, String pkg, boolean userApp) {
            this.label = label;
            this.pkg = pkg;
            this.userApp = userApp;
        }

        @Override
        public int compareTo(AppChoice o) {
            if (this.userApp != o.userApp) return this.userApp ? -1 : 1;
            return this.label.compareToIgnoreCase(o.label);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildRootLayout());
        client.setListener(this);
        bootstrapAndConnect(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateOsdButtonState();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        client.disconnect();
    }

    private void bootstrapAndConnect(boolean forceRestart) {
        statusPill.setText("正在启动服务...");
        setPillStyle(statusPill, COL_CHIP_BG, COL_MUTED, COL_BORDER);
        new Thread(() -> {
            PrivilegeBootstrap.LaunchResult res = PrivilegeBootstrap.ensureDaemonRunning(this, forceRestart);
            runOnUiThread(() -> {
                if (res.ok) {
                    statusPill.setText("服务已启动 · 连接中");
                    setPillStyle(statusPill, COL_GREEN_SOFT, COL_GREEN, 0x00000000);
                    client.disconnect();
                    client.connectAsync();
                } else {
                    statusPill.setText("未获取控制权限 · 可用电脑连接");
                    setPillStyle(statusPill, COL_RED_SOFT, COL_RED, COL_RED_BORDER);
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                }
            });
        }, "PocketPerf-Boot").start();
    }

    private View buildRootLayout() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COL_BG);

        // Top Crisp White Header Bar
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(COL_SURFACE);
        header.setPadding(dp(18), dp(10), dp(18), dp(10));

        // Minimal Brand Dot + Title
        View dot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(COL_BLUE);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(11), dp(11));
        dlp.rightMargin = dp(8);
        dot.setLayoutParams(dlp);
        header.addView(dot);

        TextView brand = new TextView(this);
        brand.setText("PocketPerf 掌机性能台");
        brand.setTextColor(COL_TEXT);
        brand.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(brand);

        TextView verPill = new TextView(this);
        verPill.setText("v" + Models.DAEMON_VERSION + " 测试版");
        verPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        verPill.setTypeface(Typeface.DEFAULT_BOLD);
        verPill.setPadding(dp(8), dp(2), dp(8), dp(2));
        LinearLayout.LayoutParams vpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        vpLp.leftMargin = dp(8);
        verPill.setLayoutParams(vpLp);
        setPillStyle(verPill, COL_AMBER_SOFT, COL_AMBER, 0xFFFDE68A);
        header.addView(verPill);

        statusPill = new TextView(this);
        statusPill.setText("初始化...");
        statusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        statusPill.setTypeface(Typeface.DEFAULT_BOLD);
        statusPill.setPadding(dp(11), dp(4), dp(11), dp(4));
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        spLp.leftMargin = dp(12);
        statusPill.setLayoutParams(spLp);
        setPillStyle(statusPill, COL_CHIP_BG, COL_MUTED, 0x00000000);
        statusPill.setOnClickListener(v -> {
            if (!client.isConnected()) {
                bootstrapAndConnect(false);
            }
        });
        header.addView(statusPill);

        thermalHeaderPill = new TextView(this);
        thermalHeaderPill.setText("⚠ 机身偏热降频");
        thermalHeaderPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        thermalHeaderPill.setTypeface(Typeface.DEFAULT_BOLD);
        thermalHeaderPill.setPadding(dp(11), dp(4), dp(11), dp(4));
        LinearLayout.LayoutParams tpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tpLp.leftMargin = dp(8);
        thermalHeaderPill.setLayoutParams(tpLp);
        setPillStyle(thermalHeaderPill, COL_RED_SOFT, COL_RED, COL_RED_BORDER);
        thermalHeaderPill.setVisibility(View.GONE);
        thermalHeaderPill.setOnClickListener(v -> selectTab(1));
        header.addView(thermalHeaderPill);

        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        header.addView(spacer);

        btnRecordTop = makeSoftButton("● 测帧录制", v -> toggleRecord());
        header.addView(btnRecordTop);

        btnOsdToggle = makePrimaryButton("开启悬浮窗", v -> toggleOsd());
        LinearLayout.LayoutParams osdLp = (LinearLayout.LayoutParams) btnOsdToggle.getLayoutParams();
        osdLp.leftMargin = dp(8);
        header.addView(btnOsdToggle);

        root.addView(header);

        // 1px Hairline Divider
        View div = new View(this);
        div.setBackgroundColor(COL_BORDER);
        div.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        root.addView(div);

        // Body: Floating White Left Rail + Content Stack
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setPadding(dp(12), dp(10), dp(12), dp(10));
        body.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Left Rounded Nav Card
        LinearLayout navCard = makeWhiteCard(18);
        navCard.setPadding(dp(8), dp(10), dp(8), dp(10));
        LinearLayout.LayoutParams navLp = new LinearLayout.LayoutParams(dp(106), ViewGroup.LayoutParams.MATCH_PARENT);
        navLp.rightMargin = dp(12);
        navCard.setLayoutParams(navLp);

        String[][] navSpec = {
                { "◉", "实时状态" },
                { "⚡", "性能模式" },
                { "◎", "智能稳帧" },
                { "▤", "游戏配置" },
                { "⇄", "电脑控制" }
        };
        for (int i = 0; i < navSpec.length; i++) {
            final int idx = i;
            LinearLayout tile = makeNavTile(navSpec[i][0], navSpec[i][1], v -> selectTab(idx));
            navButtons.add(tile);
            navCard.addView(tile);
        }

        View navSpacer = new View(this);
        navSpacer.setLayoutParams(new LinearLayout.LayoutParams(1, 0, 1f));
        navCard.addView(navSpacer);

        navFooterPill = new TextView(this);
        navFooterPill.setText("-- 帧");
        navFooterPill.setGravity(Gravity.CENTER);
        navFooterPill.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        navFooterPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        navFooterPill.setPadding(dp(6), dp(5), dp(6), dp(5));
        setPillStyle(navFooterPill, COL_CHIP_BG, COL_MUTED, 0x00000000);
        navCard.addView(navFooterPill);

        body.addView(navCard);

        FrameLayout content = new FrameLayout(this);
        content.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        pages.add(buildMonitorPage());
        pages.add(buildTuningPage());
        pages.add(buildAutoTdpPage());
        pages.add(buildProfilesSessionsPage());
        pages.add(buildPcLinkPage());

        for (View p : pages) content.addView(p);
        body.addView(content);
        root.addView(body);

        selectTab(0);

        // Android 15/16 Edge-to-Edge safe insets
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(
                    android.view.WindowInsets.Type.systemBars()
                            | android.view.WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        return root;
    }

    // ==================== PAGE 0: REALTIME MONITOR ====================

    private View buildMonitorPage() {
        LinearLayout page = makeWhiteCard(18);
        page.setPadding(dp(16), dp(14), dp(16), dp(14));

        // Thermal Throttle Alert Banner
        monitorThermalBanner = new LinearLayout(this);
        monitorThermalBanner.setOrientation(LinearLayout.HORIZONTAL);
        monitorThermalBanner.setGravity(Gravity.CENTER_VERTICAL);
        monitorThermalBanner.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable warnBg = new GradientDrawable();
        warnBg.setColor(COL_RED_SOFT);
        warnBg.setCornerRadius(dp(12));
        warnBg.setStroke(dp(1), COL_RED_BORDER);
        monitorThermalBanner.setBackground(warnBg);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = dp(10);
        monitorThermalBanner.setLayoutParams(blp);

        monitorThermalBannerText = new TextView(this);
        monitorThermalBannerText.setTextColor(COL_RED);
        monitorThermalBannerText.setTypeface(Typeface.DEFAULT_BOLD);
        monitorThermalBannerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        monitorThermalBannerText.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        monitorThermalBanner.addView(monitorThermalBannerText);

        monitorThermalBanner.addView(makeSmallPillBtn("满速散热", COL_SURFACE, COL_TEXT, COL_BORDER,
                v -> client.setFan("manual", 100, currentFanCurve)));
        TextView relaxBtn = makeSmallPillBtn("防误降频保护", COL_RED, 0xFFFFFFFF, COL_RED,
                v -> {
                    client.setThermalControl(true, 95, 45, true, 88, 17.5, true);
                    Toast.makeText(this, "已开启防发热突然掉帧保护（高温时会自动恢复原厂安全兜底）", Toast.LENGTH_SHORT).show();
                });
        ((LinearLayout.LayoutParams) relaxBtn.getLayoutParams()).leftMargin = dp(6);
        monitorThermalBanner.addView(relaxBtn);
        monitorThermalBanner.setVisibility(View.GONE);
        page.addView(monitorThermalBanner);

        // Row 1 KPIs (3 Bento tiles)
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        TextView[] fPair = addBentoKpi(row1, "实时帧率", "--", "低帧 -- · 卡顿 0", COL_BLUE, false);
        kpiFps = fPair[0]; kpiFpsSub = fPair[1];
        TextView[] pPair = addBentoKpi(row1, "整机功耗", "-- W", "电量 --% · --", COL_RED, false);
        kpiPower = pPair[0]; kpiPowerSub = pPair[1];
        TextView[] tPair = addBentoKpi(row1, "芯片温度", "-- °C", "机身 --°C · 电池 --°C", COL_ORANGE, true);
        kpiTemp = tPair[0]; kpiTempSub = tPair[1];
        page.addView(row1);

        // Row 2 KPIs (3 Bento tiles)
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.topMargin = dp(8);
        row2.setLayoutParams(r2lp);
        TextView[] gPair = addBentoKpi(row2, "显卡频率", "-- MHz", "负载 --%", COL_GREEN, false);
        kpiGpu = gPair[0]; kpiGpuSub = gPair[1];
        TextView[] fanPair = addBentoKpi(row2, "散热风扇", "-- 转", "转速 --%", COL_VIOLET, false);
        kpiFan = fanPair[0]; kpiFanSub = fanPair[1];
        TextView[] ramPair = addBentoKpi(row2, "内存占用", "-- GB", "智能稳帧：已关闭", COL_TEXT, true);
        kpiRam = ramPair[0]; kpiRamSub = ramPair[1];
        page.addView(row2);

        monitorDetailText = new TextView(this);
        monitorDetailText.setTypeface(Typeface.MONOSPACE);
        monitorDetailText.setTextColor(COL_MUTED);
        monitorDetailText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        monitorDetailText.setPadding(dp(2), dp(10), dp(2), dp(8));
        monitorDetailText.setText("等待掌机实时数据...");
        page.addView(monitorDetailText);

        mainSparkline = new SparklineView(this, 120);
        mainSparkline.applyTheme(true);
        mainSparkline.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        page.addView(mainSparkline);

        return page;
    }

    private TextView[] addBentoKpi(LinearLayout parent, String title, String val, String sub, int accent, boolean last) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setPadding(dp(14), dp(10), dp(14), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COL_SUBCARD);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), COL_BORDER);
        tile.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (!last) lp.rightMargin = dp(8);
        tile.setLayoutParams(lp);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(COL_MUTED);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tile.addView(t);

        TextView v = new TextView(this);
        v.setText(val);
        v.setTextColor(accent);
        v.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = dp(2);
        v.setLayoutParams(vlp);
        tile.addView(v);

        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextColor(COL_MUTED);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        s.setSingleLine(true);
        tile.addView(s);

        parent.addView(tile);
        return new TextView[] { v, s };
    }

    // ==================== PAGE 1: PERFORMANCE MODES, FAN & COLLAPSIBLE ADVANCED ====================

    private View buildTuningPage() {
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        // Card 1: One-Tap Performance Modes + Plain-Language Guide
        LinearLayout presetCard = makeWhiteCard(18);
        presetCard.setPadding(dp(16), dp(11), dp(16), dp(11));

        LinearLayout pHead = new LinearLayout(this);
        pHead.setOrientation(LinearLayout.HORIZONTAL);
        pHead.setGravity(Gravity.CENTER_VERTICAL);
        pHead.addView(makeSectionTitle("一键性能模式"));
        TextView pSub = new TextView(this);
        pSub.setText("新手直接点这里就行，各项底层参数会自动配好");
        pSub.setTextColor(COL_MUTED);
        pSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        pHead.addView(spaced(pSub, 10));
        presetCard.addView(pHead);

        HorizontalScrollView presetScroll = new HorizontalScrollView(this);
        presetScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams pslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pslp.topMargin = dp(8);
        presetScroll.setLayoutParams(pslp);

        LinearLayout pBtnStrip = new LinearLayout(this);
        pBtnStrip.setOrientation(LinearLayout.HORIZONTAL);
        pBtnStrip.setGravity(Gravity.CENTER_VERTICAL);

        presetButtons.clear();
        for (int i = 0; i < UiLabels.PRESETS.length; i++) {
            final UiLabels.PresetMeta pm = UiLabels.PRESETS[i];
            TextView btn = makeSoftButton(pm.title, v -> selectPresetUi(pm.key));
            presetButtons.put(pm.key, btn);
            pBtnStrip.addView(i == 0 ? btn : spaced(btn, 7));
        }
        presetScroll.addView(pBtnStrip);
        presetCard.addView(presetScroll);

        // Live scenario guide banner for the selected mode
        presetGuideTv = new TextView(this);
        presetGuideTv.setText(UiLabels.presetGuideText(""));
        presetGuideTv.setTextColor(COL_BLUE);
        presetGuideTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        presetGuideTv.setPadding(dp(12), dp(7), dp(12), dp(7));
        GradientDrawable guideBg = new GradientDrawable();
        guideBg.setColor(COL_BLUE_SOFT);
        guideBg.setCornerRadius(dp(11));
        guideBg.setStroke(dp(1), COL_BLUE_BORDER);
        presetGuideTv.setBackground(guideBg);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = dp(8);
        presetGuideTv.setLayoutParams(glp);
        presetCard.addView(presetGuideTv);

        root.addView(presetCard);

        // Card 2: Fan Control (6 modes including Custom Curve + Speed Ceiling!)
        LinearLayout fanCard = makeWhiteCardWithTopMargin(8);
        fanCard.setPadding(dp(16), dp(11), dp(16), dp(11));
        LinearLayout fHead = new LinearLayout(this);
        fHead.setOrientation(LinearLayout.HORIZONTAL);
        fHead.setGravity(Gravity.CENTER_VERTICAL);
        fanTitleTv = makeSectionTitle("散热风扇");
        fHead.addView(fanTitleTv);
        fanRpmTv = new TextView(this);
        fanRpmTv.setTextColor(COL_VIOLET);
        fanRpmTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        fanRpmTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        fanRpmTv.setGravity(Gravity.END);
        fHead.addView(fanRpmTv);
        fanCard.addView(fHead);

        HorizontalScrollView fScroll = new HorizontalScrollView(this);
        fScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams fslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fslp.topMargin = dp(8);
        fScroll.setLayoutParams(fslp);

        LinearLayout fModes = new LinearLayout(this);
        fModes.setOrientation(LinearLayout.HORIZONTAL);
        btnFanAuto = makeSoftButton("原厂自动", v -> setFanMode("auto"));
        btnFanQuiet = spaced(makeSoftButton("安静优先", v -> applyFanCurvePreset(Models.FanConfig.defaultQuietCurve())), 6);
        btnFanBalanced = spaced(makeSoftButton("均衡散热", v -> applyFanCurvePreset(Models.FanConfig.defaultBalancedCurve())), 6);
        btnFanPerf = spaced(makeSoftButton("强力降温", v -> applyFanCurvePreset(Models.FanConfig.defaultPerformanceCurve())), 6);
        btnFanCustom = spaced(makeSoftButton("自定义曲线", v -> openCustomFanMode()), 6);
        btnFanManual = spaced(makeSoftButton("手动定速", v -> setFanMode("manual")), 6);
        fModes.addView(btnFanAuto);
        fModes.addView(btnFanQuiet);
        fModes.addView(btnFanBalanced);
        fModes.addView(btnFanPerf);
        fModes.addView(btnFanCustom);
        fModes.addView(btnFanManual);
        fScroll.addView(fModes);
        fanCard.addView(fScroll);

        // Fan speed ceiling slider (visible for all controlled modes: quiet/balanced/perf/custom/manual)
        fanCapRow = new LinearLayout(this);
        fanCapRow.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams fcrlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fcrlp.topMargin = dp(4);
        fanCapRow.setLayoutParams(fcrlp);
        fanMaxCapSeek = makeBlueSeekBar(80); // 20..100%
        fanMaxCapSeek.setProgress(80); // 100% (unlimited)
        fanMaxCapValTv = addSliderRow(fanCapRow, "转速上限", fanMaxCapSeek);
        fanMaxCapValTv.setText("不限");
        fanMaxCapSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean u) {
                int cap = 20 + p;
                currentFanMaxPct = cap;
                fanMaxCapValTv.setText(cap >= 100 ? "不限" : (cap + "%"));
                if (fanCurveView != null) fanCurveView.setMaxPct(cap);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { activeDraggingSeekBar = sb; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                activeDraggingSeekBar = null;
                if (!suppressUi) {
                    currentFanMaxPct = 20 + sb.getProgress();
                    pushFanToDaemon();
                }
            }
        });
        fanCapRow.setVisibility(View.GONE);
        fanCard.addView(fanCapRow);

        // Manual fixed fan speed slider (visible only in manual mode)
        fanManualRow = new LinearLayout(this);
        fanManualRow.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams fmrlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fmrlp.topMargin = dp(2);
        fanManualRow.setLayoutParams(fmrlp);
        fanManualSeek = makeBlueSeekBar(100);
        fanManualSeek.setProgress(40);
        fanManualValTv = addSliderRow(fanManualRow, "固定转速", fanManualSeek);
        fanManualValTv.setText("40%");
        fanManualSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean u) { fanManualValTv.setText(p + "%"); }
            @Override public void onStartTrackingTouch(SeekBar sb) { activeDraggingSeekBar = sb; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                activeDraggingSeekBar = null;
                if (!suppressUi) {
                    currentFanMode = "manual";
                    fanCustomOpen = false;
                    updateFanModeHighlight();
                    pushFanToDaemon();
                }
            }
        });
        fanManualRow.setVisibility(View.GONE);
        fanCard.addView(fanManualRow);

        // Inline Custom Fan Curve Editor (visible when "自定义曲线" is active)
        fanCustomBox = new LinearLayout(this);
        fanCustomBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams fcblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fcblp.topMargin = dp(8);
        fanCustomBox.setLayoutParams(fcblp);

        LinearLayout customHead = new LinearLayout(this);
        customHead.setOrientation(LinearLayout.HORIZONTAL);
        customHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView customHint = new TextView(this);
        customHint.setText("拖动曲线圆点或微调下方温度/转速点（自动受「转速上限」限制）");
        customHint.setTextColor(COL_MUTED);
        customHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        customHint.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        customHead.addView(customHint);
        customHead.addView(spaced(makeSoftButton("套用静音", v -> seedCustomCurve(Models.FanConfig.defaultQuietCurve())), 6));
        customHead.addView(spaced(makeSoftButton("套用均衡", v -> seedCustomCurve(Models.FanConfig.defaultBalancedCurve())), 6));
        fanCustomBox.addView(customHead);

        fanCurveView = new FanCurveView(this);
        LinearLayout.LayoutParams cvlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(132));
        cvlp.topMargin = dp(6);
        cvlp.bottomMargin = dp(4);
        fanCurveView.setLayoutParams(cvlp);
        fanCurveView.setListener((curve, finalCommit) -> {
            currentFanCurve = curve;
            savedCustomFanCurve = copyCurve(curve);
            syncCustomPointRowsFromCurve();
            if (finalCommit && !suppressUi) {
                currentFanMode = "curve";
                fanCustomOpen = true;
                updateFanModeHighlight();
                pushFanToDaemon();
            }
        });
        fanCustomBox.addView(fanCurveView);

        fanPointViews.clear();
        for (int idx = 0; idx < 5; idx++) {
            final int ptIdx = idx;
            LinearLayout pr = new LinearLayout(this);
            pr.setOrientation(LinearLayout.HORIZONTAL);
            pr.setGravity(Gravity.CENTER_VERTICAL);
            pr.setPadding(0, dp(2), 0, dp(2));

            TextView ptLbl = new TextView(this);
            ptLbl.setText("点" + (idx + 1));
            ptLbl.setTextColor(COL_MUTED);
            ptLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            ptLbl.setLayoutParams(new LinearLayout.LayoutParams(dp(30), ViewGroup.LayoutParams.WRAP_CONTENT));
            pr.addView(ptLbl);

            TextView btnMinus = makeMiniStepButton("-", v -> stepCustomCurveTemp(ptIdx, -2));
            pr.addView(btnMinus);

            TextView tempTv = new TextView(this);
            tempTv.setText("50°C");
            tempTv.setTextColor(COL_TEXT);
            tempTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            tempTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            tempTv.setGravity(Gravity.CENTER);
            tempTv.setLayoutParams(new LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
            pr.addView(tempTv);

            TextView btnPlus = makeMiniStepButton("+", v -> stepCustomCurveTemp(ptIdx, +2));
            pr.addView(btnPlus);

            SeekBar pctSeek = makeBlueSeekBar(100);
            LinearLayout.LayoutParams ptSeekLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            ptSeekLp.leftMargin = dp(8);
            ptSeekLp.rightMargin = dp(6);
            pctSeek.setLayoutParams(ptSeekLp);
            pr.addView(pctSeek);

            TextView pctTv = new TextView(this);
            pctTv.setText("30%");
            pctTv.setTextColor(COL_TEXT);
            pctTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            pctTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            pctTv.setGravity(Gravity.END);
            pctTv.setLayoutParams(new LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.WRAP_CONTENT));
            pr.addView(pctTv);

            FanPointViews fpv = new FanPointViews();
            fpv.tempTv = tempTv;
            fpv.pctSeek = pctSeek;
            fpv.pctTv = pctTv;
            fanPointViews.add(fpv);

            pctSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb, int p, boolean u) {
                    pctTv.setText(p + "%");
                    if (u && ptIdx < currentFanCurve.size()) {
                        currentFanCurve.get(ptIdx).pct = p;
                        savedCustomFanCurve = copyCurve(currentFanCurve);
                        if (fanCurveView != null) fanCurveView.setCurve(currentFanCurve);
                    }
                }
                @Override public void onStartTrackingTouch(SeekBar sb) { activeDraggingSeekBar = sb; }
                @Override public void onStopTrackingTouch(SeekBar sb) {
                    activeDraggingSeekBar = null;
                    if (!suppressUi && ptIdx < currentFanCurve.size()) {
                        currentFanCurve.get(ptIdx).pct = sb.getProgress();
                        savedCustomFanCurve = copyCurve(currentFanCurve);
                        currentFanMode = "curve";
                        fanCustomOpen = true;
                        updateFanModeHighlight();
                        pushFanToDaemon();
                    }
                }
            });
            fanCustomBox.addView(pr);
        }
        fanCustomBox.setVisibility(View.GONE);
        fanCard.addView(fanCustomBox);
        root.addView(fanCard);

        // Card 3: Simple Anti-Throttle Thermal Protection (1 toggle, plain explanation)
        LinearLayout thermalSimpleCard = makeWhiteCardWithTopMargin(8);
        thermalSimpleCard.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout thHead = new LinearLayout(this);
        thHead.setOrientation(LinearLayout.HORIZONTAL);
        thHead.setGravity(Gravity.CENTER_VERTICAL);
        thHead.addView(makeSectionTitle("防发热突然掉帧"));

        thermalStatePill = new TextView(this);
        thermalStatePill.setText("原厂温控运行中");
        thermalStatePill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        thermalStatePill.setTypeface(Typeface.DEFAULT_BOLD);
        thermalStatePill.setPadding(dp(10), dp(3), dp(10), dp(3));
        LinearLayout.LayoutParams tspLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tspLp.leftMargin = dp(10);
        thermalStatePill.setLayoutParams(tspLp);
        setPillStyle(thermalStatePill, COL_GREEN_SOFT, COL_GREEN, 0x00000000);
        thHead.addView(thermalStatePill);

        View tsp = new View(this);
        tsp.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        thHead.addView(tsp);

        swThermalRelax = makeBlueSwitch("开启保护 ");
        swThermalRelax.setOnCheckedChangeListener((b, chk) -> {
            if (!suppressUi) pushThermalControl();
        });
        thHead.addView(swThermalRelax);
        thermalSimpleCard.addView(thHead);

        TextView thNote = new TextView(this);
        thNote.setText("避免原厂温控过早降频导致掉帧；偏热时温和控耗保流畅，过热自动回原厂保护（「长玩推荐/高帧性能」自动开启）");
        thNote.setTextColor(COL_MUTED);
        thNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        thNote.setPadding(0, dp(4), 0, 0);
        thermalSimpleCard.addView(thNote);
        root.addView(thermalSimpleCard);

        // Card 4: Collapsible Geek / Advanced Tuning Drawer (collapsed by default!)
        LinearLayout advHeaderCard = makeWhiteCardWithTopMargin(8);
        advHeaderCard.setPadding(dp(16), dp(10), dp(16), dp(10));
        advHeaderCard.setFocusable(true);
        advHeaderCard.setClickable(true);
        LinearLayout advHeadRow = new LinearLayout(this);
        advHeadRow.setOrientation(LinearLayout.HORIZONTAL);
        advHeadRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView advTitle = makeSectionTitle("⚙ 高级微调（极客选项，普通玩家无需修改）");
        advHeadRow.addView(advTitle);

        View advSp = new View(this);
        advSp.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        advHeadRow.addView(advSp);

        advancedToggleText = new TextView(this);
        advancedToggleText.setText("展开 ▾");
        advancedToggleText.setTextColor(COL_BLUE);
        advancedToggleText.setTypeface(Typeface.DEFAULT_BOLD);
        advancedToggleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        advHeadRow.addView(advancedToggleText);
        advHeaderCard.addView(advHeadRow);

        advHeaderCard.setOnClickListener(v -> {
            advancedExpanded = !advancedExpanded;
            advancedContainer.setVisibility(advancedExpanded ? View.VISIBLE : View.GONE);
            advancedToggleText.setText(advancedExpanded ? "收起 ▴" : "展开 ▾");
        });
        root.addView(advHeaderCard);

        // Collapsible Advanced Content Container
        advancedContainer = new LinearLayout(this);
        advancedContainer.setOrientation(LinearLayout.VERTICAL);
        advancedContainer.setVisibility(View.GONE);

        // Advanced A: Anti-Override Guard & Core Allocation Strategy (WALT)
        LinearLayout advSchedCard = makeWhiteCardWithTopMargin(10);
        LinearLayout gRow = new LinearLayout(this);
        gRow.setOrientation(LinearLayout.HORIZONTAL);
        gRow.setGravity(Gravity.CENTER_VERTICAL);
        gRow.addView(makeSectionTitle("系统防改回与核心分配"));
        View gSp = new View(this);
        gSp.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        gRow.addView(gSp);

        swGuard = makeBlueSwitch("防系统改回 ");
        swGuard.setChecked(true);
        swGuard.setOnCheckedChangeListener((b, chk) -> { if (!suppressUi) client.setGuard(chk); });
        gRow.addView(swGuard);

        guardInfoText = new TextView(this);
        guardInfoText.setText("已拦截 0 次");
        guardInfoText.setTextColor(COL_MUTED);
        guardInfoText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        guardInfoText.setPadding(dp(6), dp(4), dp(2), dp(4));
        guardInfoText.setOnClickListener(v -> {
            if (lastOverrideCount > 0) {
                client.resetOverrideCount();
                Toast.makeText(this, "已归零拦截次数（此前自动拦回 " + lastOverrideCount + " 次系统改频）", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "守护运行中：可防止系统自带游戏助手悄悄改回默认频率", Toast.LENGTH_SHORT).show();
            }
        });
        gRow.addView(guardInfoText);
        advSchedCard.addView(gRow);

        LinearLayout schedRow = new LinearLayout(this);
        schedRow.setOrientation(LinearLayout.HORIZONTAL);
        schedRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srlp.topMargin = dp(10);
        schedRow.setLayoutParams(srlp);
        TextView schedLbl = new TextView(this);
        schedLbl.setText("核心分配：");
        schedLbl.setTextColor(COL_MUTED);
        schedLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        schedRow.addView(schedLbl);
        btnSchedStock = makeSoftButton("原厂默认", v -> setSchedProfileUi("stock"));
        btnSchedPrimeBal = makeSoftButton("智能分摊 (推荐)", v -> setSchedProfileUi("prime_balanced"));
        btnSchedPrimeAggr = makeSoftButton("优先大核冲刺", v -> setSchedProfileUi("prime_aggressive"));
        schedRow.addView(btnSchedStock);
        schedRow.addView(spaced(btnSchedPrimeBal, 6));
        schedRow.addView(spaced(btnSchedPrimeAggr, 6));
        updateSchedProfileHighlight();
        advSchedCard.addView(schedRow);

        TextView schedHint = new TextView(this);
        schedHint.setText("说明：控制游戏线程多积极地分配到超大核（对应底层 WALT 调度参数），一般跟随机型预设即可。");
        schedHint.setTextColor(COL_MUTED);
        schedHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        schedHint.setPadding(0, dp(6), 0, 0);
        advSchedCard.addView(schedHint);
        advancedContainer.addView(advSchedCard);

        // Advanced B: Thermal Cruise & Safety Sliders
        LinearLayout advThermalCard = makeWhiteCardWithTopMargin(10);
        advThermalCard.addView(makeSectionTitle("控温与安全兜底微调"));

        LinearLayout cruiseRow = new LinearLayout(this);
        cruiseRow.setOrientation(LinearLayout.HORIZONTAL);
        cruiseRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams crlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        crlp.topMargin = dp(6);
        cruiseRow.setLayoutParams(crlp);
        swThermalCruise = makeBlueSwitch("温和恒温控耗 ");
        swThermalCruise.setChecked(true);
        swThermalCruise.setOnCheckedChangeListener((b, chk) -> { if (!suppressUi) pushThermalControl(); });
        cruiseRow.addView(swThermalCruise);
        swThermalAutoRecover = makeBlueSwitch("降温后自动恢复 ");
        swThermalAutoRecover.setChecked(true);
        swThermalAutoRecover.setOnCheckedChangeListener((b, chk) -> { if (!suppressUi) pushThermalControl(); });
        cruiseRow.addView(spaced(swThermalAutoRecover, 14));
        advThermalCard.addView(cruiseRow);

        thermalCruiseSocSeek = makeBlueSeekBar(24); // 70..94 C
        thermalCruiseSocSeek.setProgress(18); // 88 C
        thermalCruiseSocVal = addSliderRow(advThermalCard, "控温目标", thermalCruiseSocSeek);
        thermalCruiseSocVal.setText("88 °C");
        thermalCruiseSocSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean u) { thermalCruiseSocVal.setText((70 + p) + " °C"); }
            @Override public void onStartTrackingTouch(SeekBar sb) { activeDraggingSeekBar = sb; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                activeDraggingSeekBar = null;
                if (!suppressUi) pushThermalControl();
            }
        });

        thermalCruisePowerSeek = makeBlueSeekBar(50); // 0..25.0 W in 0.5 W steps
        thermalCruisePowerSeek.setProgress(35); // 17.5 W
        thermalCruisePowerVal = addSliderRow(advThermalCard, "功耗上限", thermalCruisePowerSeek);
        thermalCruisePowerVal.setText("17.5 W");
        thermalCruisePowerSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean u) { thermalCruisePowerVal.setText(formatCruiseWatts(p * 0.5)); }
            @Override public void onStartTrackingTouch(SeekBar sb) { activeDraggingSeekBar = sb; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                activeDraggingSeekBar = null;
                if (!suppressUi) pushThermalControl();
            }
        });

        thermalSafetySocSeek = makeBlueSeekBar(23); // 75..98 C
        thermalSafetySocSeek.setProgress(20); // 95 C
        thermalSafetySocVal = addSliderRow(advThermalCard, "芯片高温保护", thermalSafetySocSeek);
        thermalSafetySocVal.setText("95 °C");
        thermalSafetySocSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean u) { thermalSafetySocVal.setText((75 + p) + " °C"); }
            @Override public void onStartTrackingTouch(SeekBar sb) { activeDraggingSeekBar = sb; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                activeDraggingSeekBar = null;
                if (!suppressUi) pushThermalControl();
            }
        });

        thermalSafetyBatSeek = makeBlueSeekBar(8); // 40..48 C
        thermalSafetyBatSeek.setProgress(5); // 45 C
        thermalSafetyBatVal = addSliderRow(advThermalCard, "电池高温保护", thermalSafetyBatSeek);
        thermalSafetyBatVal.setText("45 °C");
        thermalSafetyBatSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean u) { thermalSafetyBatVal.setText((40 + p) + " °C"); }
            @Override public void onStartTrackingTouch(SeekBar sb) { activeDraggingSeekBar = sb; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                activeDraggingSeekBar = null;
                if (!suppressUi) pushThermalControl();
            }
        });
        advancedContainer.addView(advThermalCard);

        // Advanced C: Dynamic CPU Clusters
        cpuClustersBox = new LinearLayout(this);
        cpuClustersBox.setOrientation(LinearLayout.VERTICAL);
        advancedContainer.addView(cpuClustersBox);

        // Advanced D: GPU Manual Tuning Card
        LinearLayout gpuCard = makeWhiteCardWithTopMargin(10);
        LinearLayout gHead = new LinearLayout(this);
        gHead.setOrientation(LinearLayout.HORIZONTAL);
        gHead.setGravity(Gravity.CENTER_VERTICAL);
        gpuTitleTv = makeSectionTitle("显卡（GPU）手动调频");
        gHead.addView(gpuTitleTv);
        gpuLiveTv = new TextView(this);
        gpuLiveTv.setTextColor(COL_GREEN);
        gpuLiveTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        gpuLiveTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        gpuLiveTv.setGravity(Gravity.END);
        gHead.addView(gpuLiveTv);
        swGpuLock = makeBlueSwitch("强制锁定 ");
        swGpuLock.setOnCheckedChangeListener((b, chk) -> { if (!suppressUi) pushGpu(); });
        gHead.addView(spaced(swGpuLock, 12));
        gpuCard.addView(gHead);

        gpuMaxSeek = makeBlueSeekBar(13);
        gpuMaxValTv = addSliderRow(gpuCard, "最高频率", gpuMaxSeek);
        gpuMinSeek = makeBlueSeekBar(13);
        gpuMinValTv = addSliderRow(gpuCard, "最低频率", gpuMinSeek);

        SeekBar.OnSeekBarChangeListener gpuSeekListener = new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean u) {
                if (u) {
                    if (sb == gpuMinSeek && p > gpuMaxSeek.getProgress()) gpuMaxSeek.setProgress(p);
                    else if (sb == gpuMaxSeek && p < gpuMinSeek.getProgress()) gpuMinSeek.setProgress(p);
                }
                updateGpuSeekLabels();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { activeDraggingSeekBar = sb; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                activeDraggingSeekBar = null;
                if (!suppressUi) pushGpu();
            }
        };
        gpuMaxSeek.setOnSeekBarChangeListener(gpuSeekListener);
        gpuMinSeek.setOnSeekBarChangeListener(gpuSeekListener);
        advancedContainer.addView(gpuCard);

        root.addView(advancedContainer);
        sv.addView(root);
        return sv;
    }

    // ==================== PAGE 2: SMART FPS (AUTO-TDP) ====================

    private View buildAutoTdpPage() {
        ScrollView sv = new ScrollView(this);
        LinearLayout card = makeWhiteCard(18);
        card.setPadding(dp(18), dp(16), dp(18), dp(16));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(makeSectionTitle("智能稳帧省电（按需自动调频）"));

        View sp = new View(this);
        sp.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        head.addView(sp);

        swAutoTdp = makeBlueSwitch("开启智能稳帧 ");
        swAutoTdp.setOnCheckedChangeListener((b, chk) -> { if (!suppressUi) pushAutoTdp(); });
        head.addView(swAutoTdp);
        card.addView(head);

        autoTdpStatusTv = new TextView(this);
        autoTdpStatusTv.setText("当前状态：已关闭");
        autoTdpStatusTv.setTextColor(COL_BLUE);
        autoTdpStatusTv.setTypeface(Typeface.DEFAULT_BOLD);
        autoTdpStatusTv.setPadding(0, dp(6), 0, dp(6));
        card.addView(autoTdpStatusTv);

        TextView intro = new TextView(this);
        intro.setText("选好想稳住的目标帧率即可：检测到掉帧会自动提速，画面轻松时自动降频省电；开启后会临时接管「性能模式」的固定频率上限。");
        intro.setTextColor(COL_MUTED);
        intro.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        intro.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable ibg = new GradientDrawable();
        ibg.setColor(COL_SUBCARD);
        ibg.setCornerRadius(dp(10));
        ibg.setStroke(dp(1), COL_BORDER);
        intro.setBackground(ibg);
        card.addView(intro);

        card.addView(makeSubLabel("想稳住多少帧？"));
        LinearLayout fpsRow = new LinearLayout(this);
        fpsRow.setOrientation(LinearLayout.HORIZONTAL);
        int[] fpsList = { 30, 40, 45, 60, 90, 120 };
        for (int f : fpsList) {
            final int val = f;
            String label = (f == 60) ? "60帧 ★" : (f + "帧");
            TextView chip = makeSoftButton(label, v -> {
                selectedTdpFps = val;
                refreshTdpChips();
                pushAutoTdp();
            });
            chip.setTag(val);
            ((LinearLayout.LayoutParams) chip.getLayoutParams()).rightMargin = dp(6);
            tdpFpsChips.add(chip);
            fpsRow.addView(chip);
        }
        card.addView(fpsRow);

        card.addView(makeSubLabel("调节风格"));
        LinearLayout aggrRow = new LinearLayout(this);
        aggrRow.setOrientation(LinearLayout.HORIZONTAL);
        String[][] aggrs = { { "efficient", "省电优先" }, { "balanced", "均衡推荐" }, { "smooth", "稳帧优先" } };
        for (String[] a : aggrs) {
            final String code = a[0];
            TextView chip = makeSoftButton(a[1], v -> {
                selectedTdpAggr = code;
                refreshTdpChips();
                pushAutoTdp();
            });
            chip.setTag(code);
            ((LinearLayout.LayoutParams) chip.getLayoutParams()).rightMargin = dp(6);
            tdpAggrChips.add(chip);
            aggrRow.addView(chip);
        }
        card.addView(aggrRow);

        autoTdpTempSeek = makeBlueSeekBar(40);
        autoTdpTempSeek.setProgress(27);
        autoTdpTempValTv = addSliderRow(card, "芯片控温上限", autoTdpTempSeek);
        autoTdpTempValTv.setText("82 °C");
        autoTdpTempSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean u) { autoTdpTempValTv.setText((55 + p) + " °C"); }
            @Override public void onStartTrackingTouch(SeekBar sb) { activeDraggingSeekBar = sb; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                activeDraggingSeekBar = null;
                if (!suppressUi) pushAutoTdp();
            }
        });

        autoTdpPowerSeek = makeBlueSeekBar(25);
        autoTdpPowerSeek.setProgress(0);
        autoTdpPowerValTv = addSliderRow(card, "整机功耗上限", autoTdpPowerSeek);
        autoTdpPowerValTv.setText("不限");
        autoTdpPowerSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean u) { autoTdpPowerValTv.setText(p == 0 ? "不限" : (p + " W")); }
            @Override public void onStartTrackingTouch(SeekBar sb) { activeDraggingSeekBar = sb; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                activeDraggingSeekBar = null;
                if (!suppressUi) pushAutoTdp();
            }
        });

        TextView note = new TextView(this);
        note.setText("小贴士：静止界面/菜单不会盲目提频耗电；如果不确定功耗上限设多少，保持「不限」即可。");
        note.setTextColor(COL_MUTED);
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        note.setPadding(0, dp(10), 0, 0);
        card.addView(note);

        refreshTdpChips();
        sv.addView(card);
        return sv;
    }

    // ==================== PAGE 3: PER-GAME PROFILES & SESSIONS ====================

    private View buildProfilesSessionsPage() {
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout addCard = makeWhiteCard(18);
        addCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        addCard.addView(makeSectionTitle("分游戏自动切换方案"));

        TextView profHint = new TextView(this);
        profHint.setText("先在「性能模式」或「智能稳帧」调好满意的参数，再点下方「选择游戏」保存；以后打开该游戏会自动生效，退出自动恢复。");
        profHint.setTextColor(COL_MUTED);
        profHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        profHint.setPadding(0, dp(4), 0, dp(8));
        addCard.addView(profHint);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        profileLabelEdit = makeLightInput("游戏名称（可点右侧选择）");
        profileLabelEdit.setLayoutParams(new LinearLayout.LayoutParams(0, dp(38), 1.0f));
        profilePkgEdit = makeLightInput("应用包名（自动填入）");
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, dp(38), 1.15f);
        plp.leftMargin = dp(6);
        profilePkgEdit.setLayoutParams(plp);

        row.addView(profileLabelEdit);
        row.addView(profilePkgEdit);
        row.addView(spaced(makeSoftButton("选择游戏", v -> showAppPickerDialog()), 6));
        row.addView(spaced(makeSoftButton("填当前", v -> {
            if (lastSample != null && !lastSample.fgPkg.isEmpty()) {
                profilePkgEdit.setText(lastSample.fgPkg);
                profileLabelEdit.setText(resolveAppName(lastSample.fgPkg));
            } else {
                Toast.makeText(this, "未检测到前台游戏，请点「选择游戏」", Toast.LENGTH_SHORT).show();
            }
        }), 6));
        row.addView(spaced(makePrimaryButton("保存方案", v -> {
            String pkg = profilePkgEdit.getText().toString().trim();
            if (pkg.isEmpty()) {
                Toast.makeText(this, "请先点「选择游戏」挑选一个游戏", Toast.LENGTH_SHORT).show();
                return;
            }
            String lbl = profileLabelEdit.getText().toString().trim();
            String finalLabel = lbl.isEmpty() ? resolveAppName(pkg) : lbl;
            client.saveProfile(pkg, finalLabel);
            Toast.makeText(this, "已为「" + finalLabel + "」保存当前性能方案", Toast.LENGTH_SHORT).show();
        }), 6));
        addCard.addView(row);

        profilesListBox = new LinearLayout(this);
        profilesListBox.setOrientation(LinearLayout.VERTICAL);
        addCard.addView(profilesListBox);
        root.addView(addCard);

        LinearLayout sesCard = makeWhiteCardWithTopMargin(10);
        LinearLayout sh = new LinearLayout(this);
        sh.setOrientation(LinearLayout.HORIZONTAL);
        sh.setGravity(Gravity.CENTER_VERTICAL);
        sh.addView(makeSectionTitle("本机测帧记录（连电脑可导出对比图）"));
        View sp = new View(this);
        sp.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        sh.addView(sp);
        sh.addView(makeSoftButton("刷新记录", v -> loadSessionsList()));
        sesCard.addView(sh);

        sessionsListBox = new LinearLayout(this);
        sessionsListBox.setOrientation(LinearLayout.VERTICAL);
        sesCard.addView(sessionsListBox);
        root.addView(sesCard);

        sv.addView(root);
        return sv;
    }

    private void showAppPickerDialog() {
        PackageManager pm = getPackageManager();
        Intent launchIntent = new Intent(Intent.ACTION_MAIN, null);
        launchIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = pm.queryIntentActivities(launchIntent, 0);

        List<AppChoice> choices = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String myPkg = getPackageName();
        for (ResolveInfo ri : resolved) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (pkg == null || pkg.isEmpty() || myPkg.equals(pkg) || seen.contains(pkg)) continue;
            seen.add(pkg);
            CharSequence cs = ri.loadLabel(pm);
            String label = (cs != null && cs.length() > 0) ? cs.toString().trim() : pkg;
            appNameCache.put(pkg, label);
            boolean isSystem = (ri.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            choices.add(new AppChoice(label, pkg, !isSystem));
        }

        if (choices.isEmpty()) {
            Toast.makeText(this, "未读取到已安装应用，可直接手动输入包名", Toast.LENGTH_SHORT).show();
            return;
        }
        Collections.sort(choices);

        CharSequence[] items = new CharSequence[choices.size()];
        for (int i = 0; i < choices.size(); i++) {
            AppChoice c = choices.get(i);
            items[i] = c.label + "  (" + c.pkg + ")";
        }

        new AlertDialog.Builder(this)
                .setTitle("选择要绑定方案的游戏 / 应用")
                .setItems(items, (dialog, which) -> {
                    if (which >= 0 && which < choices.size()) {
                        AppChoice picked = choices.get(which);
                        profileLabelEdit.setText(picked.label);
                        profilePkgEdit.setText(picked.pkg);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private String resolveAppName(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "-";
        String cached = appNameCache.get(pkg);
        if (cached != null) return cached;
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) {
                String name = cs.toString().trim();
                appNameCache.put(pkg, name);
                return name;
            }
        } catch (Throwable ignored) {}
        int dot = pkg.lastIndexOf('.');
        String fallback = (dot >= 0 && dot + 1 < pkg.length()) ? pkg.substring(dot + 1) : pkg;
        appNameCache.put(pkg, fallback);
        return fallback;
    }

    // ==================== PAGE 4: PC LINK ====================

    private View buildPcLinkPage() {
        ScrollView sv = new ScrollView(this);
        LinearLayout card = makeWhiteCard(18);
        card.setPadding(dp(18), dp(16), dp(18), dp(16));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(makeSectionTitle("电脑大屏联调（数据线 / Wi-Fi）"));
        View sp = new View(this);
        sp.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        head.addView(sp);

        swLanEnable = makeBlueSwitch("允许 Wi-Fi 无线连接 ");
        swLanEnable.setOnCheckedChangeListener((b, chk) -> {
            if (!suppressUi) client.setRemoteAccess(chk, false);
        });
        head.addView(swLanEnable);
        card.addView(head);

        LinearLayout infoBox = new LinearLayout(this);
        infoBox.setOrientation(LinearLayout.VERTICAL);
        infoBox.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable ibg = new GradientDrawable();
        ibg.setColor(COL_SUBCARD);
        ibg.setCornerRadius(dp(12));
        ibg.setStroke(dp(1), COL_BORDER);
        infoBox.setBackground(ibg);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(12);
        infoBox.setLayoutParams(ilp);

        lanEndpointTv = new TextView(this);
        lanEndpointTv.setText("无线连接：未开启");
        lanEndpointTv.setTextColor(COL_BLUE);
        lanEndpointTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        lanEndpointTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        infoBox.addView(lanEndpointTv);

        LinearLayout pinRow = new LinearLayout(this);
        pinRow.setOrientation(LinearLayout.HORIZONTAL);
        pinRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(8);
        pinRow.setLayoutParams(plp);

        lanPinTv = new TextView(this);
        lanPinTv.setText("配对码：------");
        lanPinTv.setTextColor(COL_TEXT);
        lanPinTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        lanPinTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        pinRow.addView(lanPinTv);
        pinRow.addView(spaced(makeSoftButton("刷新配对码", v ->
                client.setRemoteAccess(swLanEnable.isChecked(), true)), 14));
        pinRow.addView(spaced(makeSoftButton("重启底层服务", v -> bootstrapAndConnect(true)), 8));
        infoBox.addView(pinRow);
        card.addView(infoBox);

        TextView help = new TextView(this);
        help.setText("\n• 数据线直连：插上 USB 线并在电脑运行 PocketPerf.exe 点「USB 直连」即可，免配对码。\n"
                + "• Wi-Fi 无线连接：打开上方开关后，电脑端会自动搜到掌机，输入 6 位配对码即可在大屏看曲线、改参数。\n"
                + "• 离线独立生效：断开电脑后，已选的性能模式、风扇和分游戏方案都会留在掌机本地自动运行。");
        help.setTextColor(COL_MUTED);
        help.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        card.addView(help);

        sv.addView(card);
        return sv;
    }

    // ==================== DAEMON CALLBACKS ====================

    @Override
    public void onConnected(Models.DeviceCaps caps, Map<String, Object> state) {
        this.caps = caps;
        if (!autoUpgradedDaemon && !Models.DAEMON_VERSION.equals(caps.daemonVersion)) {
            autoUpgradedDaemon = true;
            statusPill.setText("正在更新服务至 v" + Models.DAEMON_VERSION + "...");
            setPillStyle(statusPill, COL_AMBER_SOFT, COL_AMBER, 0x00000000);
            bootstrapAndConnect(true);
            return;
        }
        statusPill.setText(caps.model + " · " + UiLabels.formatBackendShort(caps.backend, caps.canControl));
        setPillStyle(statusPill, caps.canControl ? COL_GREEN_SOFT : COL_AMBER_SOFT,
                caps.canControl ? COL_GREEN : COL_AMBER, 0x00000000);
        rebuildCpuClusterCards(caps);
        buildGpuAndFanCaps(caps);
        if (state != null) onStateUpdate(state);
        loadSessionsList();
    }

    @Override
    public void onTelemetry(Models.TelemetrySample s) {
        this.lastSample = s;
        String fpsStr = s.staticScreen ? "静止" : String.format(Locale.US, "%.1f", s.fps);
        kpiFps.setText(fpsStr);
        kpiFpsSub.setText(s.staticScreen
                ? "画面未刷新（省电待机）"
                : String.format(Locale.US, "低帧 %.0f · %.1fms · 卡顿 %d", s.fps1Low, s.frameTimeMs, s.jankCount));
        navFooterPill.setText(s.staticScreen ? "静止" : String.format(Locale.US, "%.0f 帧", s.fps));

        kpiPower.setText(String.format(Locale.US, "%.2f W", s.power.systemW));
        String pwrSrc = "usb_bypass".equals(s.power.source)
                ? "旁路直供"
                : ("usb_charging".equals(s.power.source)
                        ? String.format(Locale.US, "充电 +%.1fW", s.power.batteryW)
                        : "电池供电");
        kpiPowerSub.setText(String.format(Locale.US, "电量 %d%% · %s", s.power.capacityPct, pwrSrc));

        kpiTemp.setText(String.format(Locale.US, "%.1f°C", s.tempsC.soc));
        kpiTempSub.setText(String.format(Locale.US, "机身 %.1f°C · 电池 %.1f°C", s.tempsC.skin, s.tempsC.battery));

        kpiGpu.setText(s.gpuCurMhz + " MHz");
        kpiGpuSub.setText(String.format(Locale.US, "负载 %.0f%% · 上限 %d MHz", s.gpuLoadPct, s.gpuMaxMhz));

        kpiFan.setText(s.fan.rpm > 0 ? (s.fan.rpm + " 转") : (s.fan.pct + "%"));
        String fanCapSub = (!"auto".equalsIgnoreCase(currentFanMode) && currentFanMaxPct < 100)
                ? (" · 上限 " + currentFanMaxPct + "%")
                : "";
        kpiFanSub.setText(String.format(Locale.US, "转速 %d%% · %s%s",
                s.fan.pct, UiLabels.formatFanMode(s.fan.mode, currentFanCurve), fanCapSub));

        kpiRam.setText(String.format(Locale.US, "%.1f/%.0f GB", s.ramUsedMb / 1024.0, s.ramTotalMb / 1024.0));
        kpiRamSub.setText("智能稳帧：" + UiLabels.formatAutoTdpStatus(s.autoTdpStatus, true));

        // Thermal throttle banner & header badge
        boolean throttled = s.thermalThrottle != null && s.thermalThrottle.throttled;
        if (throttled) {
            thermalHeaderPill.setText("⚠ 偏热降频" + (s.thermalThrottle.gpuCapMhz > 0 ? (" · 显卡≤" + s.thermalThrottle.gpuCapMhz + "M") : ""));
            thermalHeaderPill.setVisibility(View.VISIBLE);
            monitorThermalBannerText.setText("⚠ 掌机温度偏高，系统已触发降频（可能出现掉帧）：" + s.thermalThrottle.summary);
            monitorThermalBanner.setVisibility(View.VISIBLE);
        } else {
            thermalHeaderPill.setVisibility(View.GONE);
            monitorThermalBanner.setVisibility(View.GONE);
        }

        StringBuilder det = new StringBuilder();
        det.append("当前应用: ").append(s.fgPkg.isEmpty() ? "-" : resolveAppName(s.fgPkg));
        int totalC = s.cpuClusters.size();
        for (Models.CpuClusterTelemetry c : s.cpuClusters) {
            String tPart = c.tempC > 5.0 ? String.format(Locale.US, " %.0f°C", c.tempC) : "";
            det.append(String.format(Locale.US, "  ·  %s %dMHz(%.0f%%%s)",
                    UiLabels.formatClusterShort(c.id, totalC), c.curKhz / 1000, c.loadPct, tPart));
        }
        monitorDetailText.setText(det.toString());
        mainSparkline.push((float) s.fps, (float) s.power.systemW);

        for (int i = 0; i < clusterViewsList.size() && i < s.cpuClusters.size(); i++) {
            Models.CpuClusterTelemetry ct = s.cpuClusters.get(i);
            String tPart = ct.tempC > 5.0 ? String.format(Locale.US, " · %.1f°C", ct.tempC) : "";
            clusterViewsList.get(i).liveTv.setText(String.format(Locale.US, "%d MHz (%.0f%%)%s", ct.curKhz / 1000, ct.loadPct, tPart));
        }
        gpuLiveTv.setText(String.format(Locale.US, "%d MHz (%.0f%%)", s.gpuCurMhz, s.gpuLoadPct));
        String rpmCapPart = (!"auto".equalsIgnoreCase(currentFanMode) && currentFanMaxPct < 100)
                ? (" · 上限 " + currentFanMaxPct + "%")
                : "";
        fanRpmTv.setText(String.format(Locale.US, "%d 转/分 (%d%%%s)", s.fan.rpm, s.fan.pct, rpmCapPart));
        if (fanCurveView != null) {
            double baseSoc = s.tempsC.soc > 5.0 ? s.tempsC.soc : s.tempsC.battery;
            double effT = Models.FanConfig.computeEffectiveFanTemp(baseSoc, s.tempsC.skin);
            fanCurveView.setLiveTemp((float) effT);
        }
        autoTdpStatusTv.setText("当前状态：" + UiLabels.formatAutoTdpStatus(s.autoTdpStatus, false));
        btnRecordTop.setText(s.recording ? ("■ " + s.recordElapsedSec + "s") : "● 测帧录制");
        setPillStyle(btnRecordTop, s.recording ? COL_RED_SOFT : COL_CHIP_BG,
                s.recording ? COL_RED : COL_TEXT, s.recording ? COL_RED_BORDER : COL_BORDER);
    }

    @Override
    public void onStateUpdate(Map<String, Object> state) {
        suppressUi = true;
        try {
            currentPreset = JsonUtil.str(state, "activePreset", "");
            updatePresetHighlight();
            swGuard.setChecked(JsonUtil.bool(state, "guardEnabled", true));
            lastOverrideCount = JsonUtil.numInt(state, "overrideCount", 0);
            guardInfoText.setText("已拦截 " + lastOverrideCount + " 次");
            guardInfoText.setTextColor(lastOverrideCount > 0 ? COL_AMBER : COL_MUTED);
            currentSchedProfile = JsonUtil.str(state, "schedProfile", "stock");
            updateSchedProfileHighlight();

            Map<String, Object> tcMap = JsonUtil.map(state, "thermalControl");
            if (tcMap != null) {
                Models.ThermalControlConfig tc = Models.ThermalControlConfig.fromMap(tcMap);
                swThermalRelax.setChecked(tc.relaxEnabled);
                swThermalCruise.setChecked(tc.cruiseEnabled);
                swThermalAutoRecover.setChecked(tc.autoRecover);
                if (activeDraggingSeekBar != thermalCruiseSocSeek) {
                    thermalCruiseSocSeek.setProgress(Models.clamp(tc.cruiseSocTempC - 70, 0, 24));
                    thermalCruiseSocVal.setText(tc.cruiseSocTempC + " °C");
                }
                if (activeDraggingSeekBar != thermalCruisePowerSeek) {
                    int cpHalfW = Models.clamp((int) Math.round(tc.cruiseMaxPowerW * 2.0), 0, 50);
                    thermalCruisePowerSeek.setProgress(cpHalfW);
                    thermalCruisePowerVal.setText(formatCruiseWatts(cpHalfW * 0.5));
                }
                if (activeDraggingSeekBar != thermalSafetySocSeek) {
                    thermalSafetySocSeek.setProgress(Models.clamp(tc.safetySocTempC - 75, 0, 23));
                    thermalSafetySocVal.setText(tc.safetySocTempC + " °C");
                }
                if (activeDraggingSeekBar != thermalSafetyBatSeek) {
                    thermalSafetyBatSeek.setProgress(Models.clamp(tc.safetyBatTempC - 40, 0, 8));
                    thermalSafetyBatVal.setText(tc.safetyBatTempC + " °C");
                }
                thermalStatePill.setText(UiLabels.formatThermalPill(tc));
                if (tc.safetyTripped) {
                    setPillStyle(thermalStatePill, COL_RED_SOFT, COL_RED, COL_RED_BORDER);
                } else if (tc.relaxEnabled) {
                    setPillStyle(thermalStatePill, COL_AMBER_SOFT, COL_AMBER, 0x00000000);
                } else {
                    setPillStyle(thermalStatePill, COL_GREEN_SOFT, COL_GREEN, 0x00000000);
                }
            }

            List<Object> cpus = JsonUtil.list(state, "cpuTargets");
            if (cpus != null) {
                for (int i = 0; i < cpus.size() && i < clusterViewsList.size(); i++) {
                    if (!(cpus.get(i) instanceof Map)) continue;
                    @SuppressWarnings("unchecked")
                    Models.CpuClusterTarget t = Models.CpuClusterTarget.fromMap((Map<String, Object>) cpus.get(i));
                    ClusterViews cv = clusterViewsList.get(i);
                    if (activeDraggingSeekBar != cv.maxSeek) {
                        cv.maxSeek.setProgress(closestIntIdx(cv.info.availableFreqsKhz, t.maxKhz));
                    }
                    if (activeDraggingSeekBar != cv.minSeek) {
                        cv.minSeek.setProgress(closestIntIdx(cv.info.availableFreqsKhz, t.minKhz));
                    }
                    updateClusterLabels(cv);
                    cv.lockSw.setChecked(t.locked);
                    cv.boundGovernor = t.governor;
                    int gIdx = cv.info.availableGovernors.indexOf(t.governor);
                    if (gIdx >= 0) cv.govSpin.setSelection(gIdx, false);
                }
            }

            Map<String, Object> gt = JsonUtil.map(state, "gpuTarget");
            if (gt != null && caps != null && !caps.gpu.availableFreqsHz.isEmpty()) {
                long maxH = JsonUtil.numLong(gt, "maxHz", 0);
                long minH = JsonUtil.numLong(gt, "minHz", 0);
                if (activeDraggingSeekBar != gpuMaxSeek) {
                    gpuMaxSeek.setProgress(closestLongIdx(caps.gpu.availableFreqsHz, maxH));
                }
                if (activeDraggingSeekBar != gpuMinSeek) {
                    gpuMinSeek.setProgress(closestLongIdx(caps.gpu.availableFreqsHz, minH));
                }
                updateGpuSeekLabels();
                swGpuLock.setChecked(JsonUtil.bool(gt, "locked", false));
            }

            Map<String, Object> fan = JsonUtil.map(state, "fan");
            if (fan != null) {
                Models.FanConfig fc = Models.FanConfig.fromMap(fan);
                currentFanMode = fc.mode;
                currentFanMaxPct = Models.clamp(fc.maxPct, 20, 100);
                currentFanCurve = copyCurve(fc.curve);
                if ("custom".equals(UiLabels.detectFanPreset(fc.mode, fc.curve))) {
                    savedCustomFanCurve = copyCurve(fc.curve);
                    fanCustomOpen = true;
                } else if (!"curve".equalsIgnoreCase(fc.mode)) {
                    fanCustomOpen = false;
                }
                if (activeDraggingSeekBar != fanManualSeek) {
                    fanManualSeek.setProgress(fc.manualPct);
                    fanManualValTv.setText(fc.manualPct + "%");
                }
                if (activeDraggingSeekBar != fanMaxCapSeek) {
                    fanMaxCapSeek.setProgress(Models.clamp(currentFanMaxPct - 20, 0, 80));
                    fanMaxCapValTv.setText(currentFanMaxPct >= 100 ? "不限" : (currentFanMaxPct + "%"));
                }
                if (fanCurveView != null) {
                    fanCurveView.setMaxPct(currentFanMaxPct);
                    fanCurveView.setCurve(currentFanCurve);
                }
                syncCustomPointRowsFromCurve();
                updateFanModeHighlight();
            }

            Map<String, Object> tdp = JsonUtil.map(state, "autoTdp");
            if (tdp != null) {
                Models.AutoTdpConfig ac = Models.AutoTdpConfig.fromMap(tdp);
                swAutoTdp.setChecked(ac.enabled);
                selectedTdpFps = ac.targetFps;
                selectedTdpAggr = ac.aggressiveness;
                if (activeDraggingSeekBar != autoTdpTempSeek) {
                    autoTdpTempSeek.setProgress(Models.clamp(ac.maxTempC - 55, 0, 40));
                    autoTdpTempValTv.setText(ac.maxTempC + " °C");
                }
                if (activeDraggingSeekBar != autoTdpPowerSeek) {
                    int pW = Models.clamp((int) Math.round(ac.maxPowerW), 0, 25);
                    autoTdpPowerSeek.setProgress(pW);
                    autoTdpPowerValTv.setText(pW == 0 ? "不限" : (pW + " W"));
                }
                refreshTdpChips();
            }

            boolean lan = JsonUtil.bool(state, "lanEnabled", false);
            String ip = JsonUtil.str(state, "lanIp", "");
            String pin = JsonUtil.str(state, "lanPin", "------");
            swLanEnable.setChecked(lan);
            lanEndpointTv.setText(lan
                    ? ("局域网地址：" + (ip.isEmpty() ? "未连 Wi-Fi" : (ip + ":" + Models.DEFAULT_PORT)))
                    : "无线连接：未开启（当前仅支持 USB 数据线连接）");
            lanPinTv.setText("配对码：" + pin);

            renderProfilesList(JsonUtil.list(state, "profiles"));
        } finally {
            suppressUi = false;
        }
    }

    @Override
    public void onDisconnected(String reason) {
        statusPill.setText("服务已断开 · 点此重连");
        setPillStyle(statusPill, COL_RED_SOFT, COL_RED, COL_RED_BORDER);
    }

    // ==================== TUNING ACTIONS ====================

    private void selectPresetUi(String preset) {
        currentPreset = preset;
        updatePresetHighlight();
        client.applyPreset(preset);
    }

    private void updatePresetHighlight() {
        for (Map.Entry<String, TextView> e : presetButtons.entrySet()) {
            String key = e.getKey();
            TextView tv = e.getValue();
            boolean active = key.equalsIgnoreCase(currentPreset);
            if (active) {
                int bg = "max".equals(key) ? COL_RED : COL_BLUE;
                tv.setTextColor(0xFFFFFFFF);
                setFocusablePillStyle(tv, bg, bg);
            } else {
                tv.setTextColor(COL_TEXT);
                setFocusablePillStyle(tv, COL_CHIP_BG, COL_BORDER);
            }
        }
        if (presetGuideTv != null) {
            presetGuideTv.setText(UiLabels.presetGuideText(currentPreset));
        }
    }

    private static String formatCruiseWatts(double w) {
        if (w <= 0.1) return "不限";
        if (Math.abs(w - Math.rint(w)) < 0.05) {
            return String.format(Locale.US, "%.0f W", w);
        }
        return String.format(Locale.US, "%.1f W", w);
    }

    private void setSchedProfileUi(String profile) {
        currentSchedProfile = profile;
        updateSchedProfileHighlight();
        client.setSchedProfile(profile);
    }

    private void updateSchedProfileHighlight() {
        if (btnSchedStock == null) return;
        styleToggleChip(btnSchedStock, "stock".equals(currentSchedProfile));
        styleToggleChip(btnSchedPrimeBal, "prime_balanced".equals(currentSchedProfile));
        styleToggleChip(btnSchedPrimeAggr, "prime_aggressive".equals(currentSchedProfile));
    }

    private void pushThermalControl() {
        client.setThermalControl(
                swThermalRelax.isChecked(),
                75 + thermalSafetySocSeek.getProgress(),
                40 + thermalSafetyBatSeek.getProgress(),
                swThermalCruise.isChecked(),
                70 + thermalCruiseSocSeek.getProgress(),
                thermalCruisePowerSeek.getProgress() * 0.5,
                swThermalAutoRecover.isChecked());
    }

    private void rebuildCpuClusterCards(Models.DeviceCaps caps) {
        cpuClustersBox.removeAllViews();
        clusterViewsList.clear();

        int total = caps.cpuClusters.size();
        for (Models.CpuClusterInfo ci : caps.cpuClusters) {
            LinearLayout card = makeWhiteCardWithTopMargin(10);
            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.addView(makeSectionTitle("处理器 · " + UiLabels.formatClusterName(ci, total)));

            TextView live = new TextView(this);
            live.setTextColor(COL_BLUE);
            live.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            live.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            live.setGravity(Gravity.END);
            head.addView(live);

            Switch lockSw = makeBlueSwitch("强制锁定 ");
            head.addView(spaced(lockSw, 12));
            card.addView(head);

            int maxIdx = Math.max(0, ci.availableFreqsKhz.size() - 1);
            SeekBar maxSeek = makeBlueSeekBar(maxIdx);
            TextView maxTv = addSliderRow(card, "最高频率", maxSeek);
            SeekBar minSeek = makeBlueSeekBar(maxIdx);
            TextView minTv = addSliderRow(card, "最低频率", minSeek);

            LinearLayout govRow = new LinearLayout(this);
            govRow.setOrientation(LinearLayout.HORIZONTAL);
            govRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView gl = new TextView(this);
            gl.setText("调频策略：");
            gl.setTextColor(COL_MUTED);
            govRow.addView(gl);

            List<String> govLabels = new ArrayList<>(ci.availableGovernors.size());
            for (String g : ci.availableGovernors) {
                govLabels.add(UiLabels.formatGovernorLabel(g));
            }
            Spinner govSpin = new Spinner(this);
            ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                    android.R.layout.simple_spinner_item, govLabels);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            govSpin.setAdapter(adapter);
            govRow.addView(govSpin);
            card.addView(govRow);

            ClusterViews cv = new ClusterViews();
            cv.info = ci;
            cv.maxSeek = maxSeek;
            cv.minSeek = minSeek;
            cv.maxTv = maxTv;
            cv.minTv = minTv;
            cv.liveTv = live;
            cv.govSpin = govSpin;
            cv.lockSw = lockSw;
            clusterViewsList.add(cv);

            SeekBar.OnSeekBarChangeListener l = new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb, int p, boolean u) {
                    if (u) {
                        if (sb == minSeek && p > maxSeek.getProgress()) maxSeek.setProgress(p);
                        else if (sb == maxSeek && p < minSeek.getProgress()) minSeek.setProgress(p);
                    }
                    updateClusterLabels(cv);
                }
                @Override public void onStartTrackingTouch(SeekBar sb) { activeDraggingSeekBar = sb; }
                @Override public void onStopTrackingTouch(SeekBar sb) {
                    activeDraggingSeekBar = null;
                    if (!suppressUi) pushCluster(cv);
                }
            };
            maxSeek.setOnSeekBarChangeListener(l);
            minSeek.setOnSeekBarChangeListener(l);
            lockSw.setOnCheckedChangeListener((b, chk) -> { if (!suppressUi) pushCluster(cv); });
            govSpin.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                    if (v instanceof TextView) ((TextView) v).setTextColor(COL_TEXT);
                    if (pos < 0 || pos >= ci.availableGovernors.size()) return;
                    String chosen = ci.availableGovernors.get(pos);
                    // Guard against Android's async initial Spinner layout callback overwriting clocks!
                    if (!suppressUi && !cv.boundGovernor.isEmpty() && !chosen.equals(cv.boundGovernor)) {
                        cv.boundGovernor = chosen;
                        pushCluster(cv);
                    }
                }
                @Override public void onNothingSelected(AdapterView<?> p) {}
            });

            cpuClustersBox.addView(card);
        }
    }

    private void buildGpuAndFanCaps(Models.DeviceCaps caps) {
        gpuTitleTv.setText(caps.gpu.available ? ("显卡手动调频 · " + caps.gpu.model) : "显卡（暂不支持手动调频）");
        int gMax = Math.max(0, caps.gpu.availableFreqsHz.size() - 1);
        gpuMaxSeek.setMax(gMax);
        gpuMinSeek.setMax(gMax);
        fanTitleTv.setText(caps.fan.available ? "散热风扇" : "散热风扇（未检测到风扇接口）");
    }

    private void updateClusterLabels(ClusterViews cv) {
        if (cv.info.availableFreqsKhz.isEmpty()) return;
        int maxF = cv.info.availableFreqsKhz.get(Models.clamp(cv.maxSeek.getProgress(), 0, cv.info.availableFreqsKhz.size() - 1));
        int minF = cv.info.availableFreqsKhz.get(Models.clamp(cv.minSeek.getProgress(), 0, cv.info.availableFreqsKhz.size() - 1));
        cv.maxTv.setText((maxF / 1000) + " MHz");
        cv.minTv.setText((minF / 1000) + " MHz");
    }

    private void pushCluster(ClusterViews cv) {
        if (cv.info.availableFreqsKhz.isEmpty()) return;
        int maxF = cv.info.availableFreqsKhz.get(Models.clamp(cv.maxSeek.getProgress(), 0, cv.info.availableFreqsKhz.size() - 1));
        int minF = cv.info.availableFreqsKhz.get(Models.clamp(cv.minSeek.getProgress(), 0, cv.info.availableFreqsKhz.size() - 1));
        if (minF > maxF) minF = maxF;
        int selPos = cv.govSpin.getSelectedItemPosition();
        String gov = (selPos >= 0 && selPos < cv.info.availableGovernors.size())
                ? cv.info.availableGovernors.get(selPos)
                : "";
        client.setCpuCluster(cv.info.id, minF, maxF, gov, cv.lockSw.isChecked());
    }

    private void updateGpuSeekLabels() {
        if (caps == null || caps.gpu.availableFreqsHz.isEmpty()) return;
        long maxH = caps.gpu.availableFreqsHz.get(Models.clamp(gpuMaxSeek.getProgress(), 0, caps.gpu.availableFreqsHz.size() - 1));
        long minH = caps.gpu.availableFreqsHz.get(Models.clamp(gpuMinSeek.getProgress(), 0, caps.gpu.availableFreqsHz.size() - 1));
        gpuMaxValTv.setText((maxH / 1_000_000L) + " MHz");
        gpuMinValTv.setText((minH / 1_000_000L) + " MHz");
    }

    private void pushGpu() {
        if (caps == null || caps.gpu.availableFreqsHz.isEmpty()) return;
        long maxH = caps.gpu.availableFreqsHz.get(Models.clamp(gpuMaxSeek.getProgress(), 0, caps.gpu.availableFreqsHz.size() - 1));
        long minH = caps.gpu.availableFreqsHz.get(Models.clamp(gpuMinSeek.getProgress(), 0, caps.gpu.availableFreqsHz.size() - 1));
        if (minH > maxH) minH = maxH;
        client.setGpu(minH, maxH, "", swGpuLock.isChecked());
    }

    private static List<Models.FanPoint> copyCurve(List<Models.FanPoint> src) {
        List<Models.FanPoint> out = new ArrayList<>();
        if (src != null) {
            for (Models.FanPoint p : src) {
                out.add(new Models.FanPoint(p.tempC, p.pct));
            }
        }
        return out;
    }

    private void pushFanToDaemon() {
        client.setFan(currentFanMode, fanManualSeek.getProgress(), currentFanMaxPct, currentFanCurve);
    }

    private void setFanMode(String mode) {
        currentFanMode = mode;
        fanCustomOpen = false;
        updateFanModeHighlight();
        pushFanToDaemon();
    }

    private void applyFanCurvePreset(List<Models.FanPoint> curve) {
        currentFanMode = "curve";
        fanCustomOpen = false;
        currentFanCurve = copyCurve(curve);
        if (fanCurveView != null) fanCurveView.setCurve(currentFanCurve);
        syncCustomPointRowsFromCurve();
        updateFanModeHighlight();
        pushFanToDaemon();
    }

    private void openCustomFanMode() {
        currentFanMode = "curve";
        fanCustomOpen = true;
        if (savedCustomFanCurve != null && !savedCustomFanCurve.isEmpty()) {
            currentFanCurve = copyCurve(savedCustomFanCurve);
        } else if (currentFanCurve == null || currentFanCurve.isEmpty()) {
            currentFanCurve = Models.FanConfig.defaultBalancedCurve();
        }
        if (fanCurveView != null) {
            fanCurveView.setMaxPct(currentFanMaxPct);
            fanCurveView.setCurve(currentFanCurve);
        }
        syncCustomPointRowsFromCurve();
        updateFanModeHighlight();
        pushFanToDaemon();
    }

    private void seedCustomCurve(List<Models.FanPoint> base) {
        currentFanMode = "curve";
        fanCustomOpen = true;
        currentFanCurve = copyCurve(base);
        savedCustomFanCurve = copyCurve(base);
        if (fanCurveView != null) fanCurveView.setCurve(currentFanCurve);
        syncCustomPointRowsFromCurve();
        updateFanModeHighlight();
        pushFanToDaemon();
    }

    private void stepCustomCurveTemp(int idx, int deltaC) {
        if (currentFanCurve == null || idx < 0 || idx >= currentFanCurve.size()) return;
        int minT = idx > 0 ? currentFanCurve.get(idx - 1).tempC + 2 : 30;
        int maxT = idx < currentFanCurve.size() - 1 ? currentFanCurve.get(idx + 1).tempC - 2 : 95;
        currentFanCurve.get(idx).tempC = Models.clamp(currentFanCurve.get(idx).tempC + deltaC, minT, maxT);
        savedCustomFanCurve = copyCurve(currentFanCurve);
        if (fanCurveView != null) fanCurveView.setCurve(currentFanCurve);
        syncCustomPointRowsFromCurve();
        currentFanMode = "curve";
        fanCustomOpen = true;
        updateFanModeHighlight();
        pushFanToDaemon();
    }

    private void syncCustomPointRowsFromCurve() {
        if (currentFanCurve == null) return;
        boolean prev = suppressUi;
        suppressUi = true;
        try {
            for (int i = 0; i < fanPointViews.size() && i < currentFanCurve.size(); i++) {
                Models.FanPoint pt = currentFanCurve.get(i);
                FanPointViews fpv = fanPointViews.get(i);
                fpv.tempTv.setText(pt.tempC + "°C");
                if (activeDraggingSeekBar != fpv.pctSeek) {
                    fpv.pctSeek.setProgress(Models.clamp(pt.pct, 0, 100));
                }
                fpv.pctTv.setText(pt.pct + "%");
            }
        } finally {
            suppressUi = prev;
        }
    }

    private TextView makeMiniStepButton(String text, View.OnClickListener onClick) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COL_TEXT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setFocusable(true);
        tv.setClickable(true);
        tv.setLayoutParams(new LinearLayout.LayoutParams(dp(26), dp(26)));
        setFocusablePillStyle(tv, COL_CHIP_BG, COL_BORDER);
        tv.setOnClickListener(onClick);
        return tv;
    }

    private void updateFanModeHighlight() {
        String detected = UiLabels.detectFanPreset(currentFanMode, currentFanCurve);
        boolean isCustom = "custom".equals(detected) || (fanCustomOpen && "curve".equalsIgnoreCase(currentFanMode));
        styleToggleChip(btnFanAuto, "auto".equals(detected));
        styleToggleChip(btnFanQuiet, !isCustom && "quiet".equals(detected));
        styleToggleChip(btnFanBalanced, !isCustom && "balanced".equals(detected));
        styleToggleChip(btnFanPerf, !isCustom && "performance".equals(detected));
        styleToggleChip(btnFanCustom, isCustom);
        styleToggleChip(btnFanManual, "manual".equals(detected));
        if (fanCapRow != null) {
            fanCapRow.setVisibility("auto".equals(detected) ? View.GONE : View.VISIBLE);
        }
        if (fanManualRow != null) {
            fanManualRow.setVisibility("manual".equals(detected) ? View.VISIBLE : View.GONE);
        }
        if (fanCustomBox != null) {
            fanCustomBox.setVisibility(isCustom ? View.VISIBLE : View.GONE);
        }
    }

    private void pushAutoTdp() {
        client.setAutoTdp(
                swAutoTdp.isChecked(),
                selectedTdpFps,
                selectedTdpAggr,
                55 + autoTdpTempSeek.getProgress(),
                autoTdpPowerSeek.getProgress());
    }

    private void refreshTdpChips() {
        for (TextView tv : tdpFpsChips) styleToggleChip(tv, Integer.valueOf(selectedTdpFps).equals(tv.getTag()));
        for (TextView tv : tdpAggrChips) styleToggleChip(tv, selectedTdpAggr.equals(tv.getTag()));
    }

    private void renderProfilesList(List<Object> raw) {
        profilesListBox.removeAllViews();
        if (raw == null || raw.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("还没有保存任何游戏方案。先选好模式，再点上方「选择游戏」保存即可。");
            empty.setTextColor(COL_MUTED);
            empty.setPadding(0, dp(10), 0, 0);
            profilesListBox.addView(empty);
            return;
        }
        for (Object o : raw) {
            if (!(o instanceof Map)) continue;
            @SuppressWarnings("unchecked")
            Models.AppProfile ap = Models.AppProfile.fromMap((Map<String, Object>) o);
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(dp(10), dp(8), dp(10), dp(8));
            GradientDrawable rbg = new GradientDrawable();
            rbg.setColor(COL_SUBCARD);
            rbg.setCornerRadius(dp(10));
            rbg.setStroke(dp(1), COL_BORDER);
            r.setBackground(rbg);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = dp(6);
            r.setLayoutParams(rlp);

            String displayTitle = (ap.label != null && !ap.label.isEmpty() && !ap.label.equals(ap.pkg))
                    ? ap.label
                    : resolveAppName(ap.pkg);
            TextView tv = new TextView(this);
            tv.setText(displayTitle + "  ·  "
                    + (ap.autoTdp.enabled ? ("智能稳帧 " + ap.autoTdp.targetFps + "帧") : "固定性能方案")
                    + " · 风扇:" + UiLabels.formatFanMode(ap.fan.mode, ap.fan.curve));
            tv.setTextColor(COL_TEXT);
            tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            r.addView(tv);
            r.addView(makeSmallPillBtn("删除", COL_RED_SOFT, COL_RED, COL_RED_BORDER, v -> client.deleteProfile(ap.pkg)));
            profilesListBox.addView(r);
        }
    }

    private void loadSessionsList() {
        client.listSessions(resp -> {
            sessionsListBox.removeAllViews();
            List<Object> list = JsonUtil.list(resp, "sessions");
            if (list == null || list.isEmpty()) {
                TextView empty = new TextView(this);
                empty.setText("暂无测帧记录。点击右上角「● 测帧录制」或通过悬浮窗即可开始记录。");
                empty.setTextColor(COL_MUTED);
                empty.setPadding(0, dp(8), 0, 0);
                sessionsListBox.addView(empty);
                return;
            }
            for (Object o : list) {
                if (!(o instanceof Map)) continue;
                @SuppressWarnings("unchecked")
                Models.SessionSummary s = Models.SessionSummary.fromMap((Map<String, Object>) o);
                TextView tv = new TextView(this);
                tv.setTypeface(Typeface.MONOSPACE);
                tv.setTextColor(COL_TEXT);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                tv.setPadding(dp(10), dp(7), dp(10), dp(7));
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(COL_SUBCARD);
                bg.setCornerRadius(dp(9));
                tv.setBackground(bg);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.topMargin = dp(5);
                tv.setLayoutParams(lp);
                tv.setText(String.format(Locale.US, "%s (%d秒)  ·  平均 %.1f帧  低帧 %.1f  ·  功耗 %.1fW  ·  最高 %.0f°C",
                        s.label, s.durationSec, s.avgFps, s.fps1Low, s.avgPowerW, s.peakSocTempC));
                sessionsListBox.addView(tv);
            }
        });
    }

    // ==================== OSD & NAVIGATION ====================

    private void toggleOsd() {
        if (OsdService.isRunning) {
            Intent i = new Intent(this, OsdService.class);
            i.setAction(OsdService.ACTION_STOP);
            startService(i);
            btnOsdToggle.postDelayed(this::updateOsdButtonState, 250);
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请授予 PocketPerf「悬浮窗权限」以在游戏内查看帧率与快捷切换模式", Toast.LENGTH_LONG).show();
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
            return;
        }
        Intent i = new Intent(this, OsdService.class);
        i.setAction(OsdService.ACTION_START);
        startForegroundService(i);
        btnOsdToggle.postDelayed(this::updateOsdButtonState, 250);
    }

    private void updateOsdButtonState() {
        if (btnOsdToggle == null) return;
        btnOsdToggle.setText(OsdService.isRunning ? "悬浮窗运行中" : "开启悬浮窗");
        setPillStyle(btnOsdToggle, OsdService.isRunning ? COL_GREEN_SOFT : COL_BLUE,
                OsdService.isRunning ? COL_GREEN : 0xFFFFFFFF,
                OsdService.isRunning ? 0xFF86EFAC : COL_BLUE);
    }

    private void toggleRecord() {
        if (!client.isConnected()) return;
        if (lastSample != null && lastSample.recording) {
            client.stopRecord(resp -> {
                Toast.makeText(this, "测帧记录已保存，可在「游戏配置」或电脑端查看", Toast.LENGTH_SHORT).show();
                loadSessionsList();
            });
        } else {
            client.startRecord("");
        }
    }

    private void selectTab(int idx) {
        for (int i = 0; i < pages.size(); i++) {
            boolean active = (i == idx);
            pages.get(i).setVisibility(active ? View.VISIBLE : View.GONE);
            LinearLayout tile = navButtons.get(i);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(active ? COL_BLUE_SOFT : Color.TRANSPARENT);
            bg.setCornerRadius(dp(14));
            if (active) bg.setStroke(dp(1), COL_BLUE_BORDER);
            tile.setBackground(bg);
            navIcons.get(i).setTextColor(active ? COL_BLUE : COL_MUTED);
            navTexts.get(i).setTextColor(active ? COL_BLUE : COL_MUTED);
        }
    }

    // ==================== LIGHT BENTO UI HELPERS ====================

    private LinearLayout makeWhiteCard(int radiusDp) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable d = new GradientDrawable();
        d.setColor(COL_SURFACE);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(dp(1), COL_BORDER);
        l.setBackground(d);
        return l;
    }

    private LinearLayout makeWhiteCardWithTopMargin(int marginDp) {
        LinearLayout l = makeWhiteCard(18);
        l.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(marginDp);
        l.setLayoutParams(lp);
        return l;
    }

    private LinearLayout makeNavTile(String icon, String label, View.OnClickListener onClick) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(6), dp(10), dp(6), dp(10));
        tile.setFocusable(true);
        tile.setClickable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(4);
        tile.setLayoutParams(lp);

        TextView ic = new TextView(this);
        ic.setText(icon);
        ic.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        ic.setGravity(Gravity.CENTER);
        navIcons.add(ic);
        tile.addView(ic);

        TextView lb = new TextView(this);
        lb.setText(label);
        lb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        lb.setTypeface(Typeface.DEFAULT_BOLD);
        lb.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(2);
        lb.setLayoutParams(tlp);
        navTexts.add(lb);
        tile.addView(lb);

        tile.setOnClickListener(onClick);
        return tile;
    }

    private TextView makeSectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COL_TEXT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private TextView makeSubLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COL_MUTED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(0, dp(10), 0, dp(6));
        return tv;
    }

    private SeekBar makeBlueSeekBar(int max) {
        SeekBar sb = new SeekBar(this);
        sb.setMax(max);
        sb.setProgressTintList(ColorStateList.valueOf(COL_BLUE));
        sb.setThumbTintList(ColorStateList.valueOf(COL_BLUE));
        return sb;
    }

    private Switch makeBlueSwitch(String label) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextColor(COL_TEXT);
        int[][] states = new int[][] {
                new int[] { android.R.attr.state_checked },
                new int[] {}
        };
        sw.setThumbTintList(new ColorStateList(states, new int[] { COL_BLUE, 0xFF94A3B8 }));
        sw.setTrackTintList(new ColorStateList(states, new int[] { COL_BLUE_BORDER, 0xFFE2E8F0 }));
        return sw;
    }

    private TextView addSliderRow(LinearLayout parent, String label, SeekBar seek) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(5), 0, dp(3));

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(COL_MUTED);
        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        l.setLayoutParams(new LinearLayout.LayoutParams(dp(92), ViewGroup.LayoutParams.WRAP_CONTENT));
        r.addView(l);

        seek.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(seek);

        TextView val = new TextView(this);
        val.setText("--");
        val.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        val.setTextColor(COL_TEXT);
        val.setGravity(Gravity.END);
        val.setLayoutParams(new LinearLayout.LayoutParams(dp(78), ViewGroup.LayoutParams.WRAP_CONTENT));
        r.addView(val);

        parent.addView(r);
        return val;
    }

    private TextView makePrimaryButton(String text, View.OnClickListener onClick) {
        return makePillButton(text, COL_BLUE, 0xFFFFFFFF, COL_BLUE, onClick);
    }

    private TextView makeSoftButton(String text, View.OnClickListener onClick) {
        return makePillButton(text, COL_CHIP_BG, COL_TEXT, COL_BORDER, onClick);
    }

    private TextView makeSmallPillBtn(String text, int bg, int fg, int border, View.OnClickListener onClick) {
        TextView tv = makePillButton(text, bg, fg, border, onClick);
        tv.setPadding(dp(10), dp(5), dp(10), dp(5));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        return tv;
    }

    private TextView makePillButton(String text, int bg, int fg, int border, View.OnClickListener onClick) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(14), dp(7), dp(14), dp(7));
        tv.setFocusable(true);
        tv.setClickable(true);
        tv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setFocusablePillStyle(tv, bg, border);
        tv.setOnClickListener(onClick);
        return tv;
    }

    private void styleToggleChip(TextView tv, boolean active) {
        tv.setTextColor(active ? COL_BLUE : COL_TEXT);
        setFocusablePillStyle(tv, active ? COL_BLUE_SOFT : COL_CHIP_BG, active ? COL_BLUE_BORDER : COL_BORDER);
    }

    private void setFocusablePillStyle(TextView tv, int bgCol, int borderCol) {
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(bgCol);
        normal.setCornerRadius(dp(18));
        normal.setStroke(dp(1), borderCol);

        GradientDrawable focused = new GradientDrawable();
        focused.setColor(bgCol);
        focused.setCornerRadius(dp(18));
        focused.setStroke(dp(2), COL_BLUE);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[] { android.R.attr.state_focused }, focused);
        sld.addState(new int[] {}, normal);
        tv.setBackground(sld);
    }

    private void setPillStyle(TextView tv, int bgCol, int fgCol, int borderCol) {
        tv.setTextColor(fgCol);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bgCol);
        d.setCornerRadius(dp(18));
        if (borderCol != 0) d.setStroke(dp(1), borderCol);
        tv.setBackground(d);
    }

    private EditText makeLightInput(String hint) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(0xFF94A3B8);
        et.setTextColor(COL_TEXT);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        et.setSingleLine(true);
        et.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable d = new GradientDrawable();
        d.setColor(COL_SUBCARD);
        d.setCornerRadius(dp(10));
        d.setStroke(dp(1), COL_BORDER);
        et.setBackground(d);
        return et;
    }

    private <T extends View> T spaced(T v, int leftDp) {
        ViewGroup.LayoutParams cur = v.getLayoutParams();
        LinearLayout.LayoutParams lp;
        if (cur instanceof LinearLayout.LayoutParams) {
            lp = (LinearLayout.LayoutParams) cur;
        } else if (cur != null) {
            lp = new LinearLayout.LayoutParams(cur.width, cur.height);
        } else {
            lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        lp.leftMargin = dp(leftDp);
        v.setLayoutParams(lp);
        return v;
    }

    private static int closestIntIdx(List<Integer> list, int val) {
        int best = 0, diff = Integer.MAX_VALUE;
        for (int i = 0; i < list.size(); i++) {
            int d = Math.abs(list.get(i) - val);
            if (d < diff) { diff = d; best = i; }
        }
        return best;
    }

    private static int closestLongIdx(List<Long> list, long val) {
        int best = 0;
        long diff = Long.MAX_VALUE;
        for (int i = 0; i < list.size(); i++) {
            long d = Math.abs(list.get(i) - val);
            if (d < diff) { diff = d; best = i; }
        }
        return best;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
