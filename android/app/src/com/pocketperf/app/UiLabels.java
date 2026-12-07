// SPDX-License-Identifier: GPL-3.0-only
package com.pocketperf.app;

import com.pocketperf.protocol.Models;

import java.util.List;

/**
 * Beginner-friendly Chinese labels, scenario guides, and status translations
 * shared across MainActivity and OsdService.
 */
public final class UiLabels {

    private UiLabels() {}

    public static final class PresetMeta {
        public final String key;
        public final String title;
        public final String shortTitle;
        public final String subtitle;
        public final String detail;
        public final boolean recommended;
        public final boolean dangerAccent;

        PresetMeta(String key, String title, String shortTitle, String subtitle,
                   String detail, boolean recommended, boolean dangerAccent) {
            this.key = key;
            this.title = title;
            this.shortTitle = shortTitle;
            this.subtitle = subtitle;
            this.detail = detail;
            this.recommended = recommended;
            this.dangerAccent = dangerAccent;
        }
    }

    public static final PresetMeta[] PRESETS = new PresetMeta[] {
            new PresetMeta(
                    "powersave", "省电静音", "省电",
                    "轻度小游戏 · 约 8W",
                    "适合 2D 像素、Galgame、日常挂机或轻度串流；风扇几乎无声，续航最长。",
                    false, false),
            new PresetMeta(
                    "balanced", "均衡续航", "均衡",
                    "常规手游 · 约 11W",
                    "适合常规 60 帧手游或中画质游玩；发热量低、风扇安静，兼顾流畅与续航。",
                    false, false),
            new PresetMeta(
                    "sweetspot", "长玩推荐 ★", "长玩★",
                    "大型 3D 手游首选",
                    "新手闭眼选！专为《终末地》《原神》《鸣潮》等大型 3D 手游调校，稳帧流畅且久玩不烫手。",
                    true, false),
            new PresetMeta(
                    "emulator", "模拟器专调", "模拟",
                    "Switch / Winlator / PS2",
                    "针对吃单核性能的模拟器优化，拉高超大核响应减少着色器编译与加载卡顿。",
                    false, false),
            new PresetMeta(
                    "performance", "高帧性能", "性能",
                    "高画质 / 90~120 帧 / 插帧",
                    "适合高画质重负载或开启高帧/插帧游玩；显卡升频响应极快，优先保证不掉帧。",
                    false, false),
            new PresetMeta(
                    "max", "极速满血", "极速",
                    "极限释放 / 跑分测试",
                    "解锁全频满血运行，适合跑分或极重载场景；耗电快、机身发热和风扇声较大。",
                    false, true),
            new PresetMeta(
                    "stock", "恢复原厂", "原厂",
                    "还原掌机出厂默认",
                    "关闭全部额外调频与温控干预，恢复掌机出厂默认策略。",
                    false, false)
    };

    public static PresetMeta findPreset(String key) {
        if (key == null) return null;
        for (PresetMeta pm : PRESETS) {
            if (pm.key.equalsIgnoreCase(key)) return pm;
        }
        return null;
    }

    public static String presetGuideText(String key) {
        PresetMeta pm = findPreset(key);
        if (pm != null) {
            return "当前模式「" + pm.title + "」：" + pm.detail;
        }
        return "当前为自定义微调 · 如果不确定怎么选，直接点上方「长玩推荐 ★」即可一键配好。";
    }

    public static String formatPresetTitle(String key) {
        PresetMeta pm = findPreset(key);
        if (pm != null) return pm.title;
        if ("custom".equalsIgnoreCase(key) || "profile".equalsIgnoreCase(key)) return "自定义微调";
        return "跟随全局";
    }

    public static String formatPresetShort(String key) {
        PresetMeta pm = findPreset(key);
        if (pm != null) return pm.shortTitle;
        if ("custom".equalsIgnoreCase(key) || "profile".equalsIgnoreCase(key)) return "自定义";
        return "全局";
    }

    public static int defaultTempForPreset(String key) {
        if (key == null) return 88;
        switch (key.toLowerCase()) {
            case "powersave": return 78;
            case "balanced": return 84;
            case "performance":
            case "max": return 92;
            default: return 88;
        }
    }

    public static double defaultPowerForPreset(String key) {
        if (key == null) return 17.5;
        switch (key.toLowerCase()) {
            case "powersave": return 9.0;
            case "balanced": return 12.5;
            case "sweetspot": return 17.5;
            case "emulator": return 16.0;
            case "performance": return 19.5;
            case "max":
            case "stock": return 0.0;
            default: return 17.5;
        }
    }

    public static String formatBackendShort(String backend, boolean canControl) {
        if (!canControl) return "仅查看模式";
        if ("xsu".equalsIgnoreCase(backend) || "pserver".equalsIgnoreCase(backend)) {
            return "免Root已就绪";
        }
        if ("su".equalsIgnoreCase(backend) || "root".equalsIgnoreCase(backend)) {
            return "Root已就绪";
        }
        return "已就绪";
    }

    public static String formatAutoTdpStatus(String status, boolean shortForm) {
        if (status == null || status.isEmpty() || "off".equalsIgnoreCase(status)) {
            return shortForm ? "关" : "已关闭";
        }
        switch (status.toLowerCase()) {
            case "idle_static":
                return shortForm ? "待机" : "画面静止 · 待机省电中";
            case "stable_hold":
                return shortForm ? "稳帧" : "已稳住目标帧率";
            case "stable_trim":
                return shortForm ? "省电" : "性能有余量 · 自动降耗省电中";
            case "stable_floor":
                return shortForm ? "低耗" : "已保持在最低省电档";
            case "boost_gpu":
                return shortForm ? "提速" : "画面吃重 · 正在提速显卡";
            case "boost_cpu":
            case "boost_cpu_assist":
                return shortForm ? "提速" : "运算吃重 · 正在提速处理器";
            case "boost_both":
            case "boost_gpu_assist":
                return shortForm ? "加速" : "检测到掉帧 · 正在全力提速";
            case "maxed_ceiling":
                return shortForm ? "满载" : "已达当前上限 · 满载运行中";
            case "thermal_cap":
                return shortForm ? "控温" : "机身偏热 · 自动温和控温";
            case "power_cap":
                return shortForm ? "限耗" : "达到功耗上限 · 自动控耗";
            default:
                return status;
        }
    }

    public static String formatThermalPill(Models.ThermalControlConfig tc) {
        if (tc == null) return "原厂温控";
        if (tc.safetyTripped) {
            if ("waiting_cool".equals(tc.cruiseStatus)) {
                return "温度过高 · 暂回原厂冷却";
            }
            return "高温安全保护已触发";
        }
        if (!tc.relaxEnabled) {
            return "原厂温控运行中";
        }
        String cs = tc.cruiseStatus != null ? tc.cruiseStatus : "";
        if ("trim_c0".equals(cs) || "trim_c1".equals(cs) || "trimming_cpu".equals(cs)) {
            return "智能控温中 · 轻度降耗保流畅";
        }
        if ("trimming_gpu".equals(cs)) {
            return "智能控温中 · 温和控温";
        }
        if ("recovering".equals(cs)) {
            return "已降温 · 正在恢复性能";
        }
        if (tc.cruiseEnabled) {
            return "防掉帧保护中（控温 " + tc.cruiseSocTempC + "°C）";
        }
        return "防误降频已开启（高温兜底）";
    }

    public static String detectFanPreset(String mode, List<Models.FanPoint> curve) {
        if ("auto".equalsIgnoreCase(mode)) return "auto";
        if ("manual".equalsIgnoreCase(mode)) return "manual";
        if (curve == null || curve.isEmpty()) return "balanced";
        if (Models.FanConfig.curvesEqual(curve, Models.FanConfig.defaultQuietCurve())) return "quiet";
        if (Models.FanConfig.curvesEqual(curve, Models.FanConfig.defaultBalancedCurve())) return "balanced";
        if (Models.FanConfig.curvesEqual(curve, Models.FanConfig.defaultPerformanceCurve())) return "performance";
        return "custom";
    }

    public static String formatFanMode(String mode, List<Models.FanPoint> curve) {
        String p = detectFanPreset(mode, curve);
        switch (p) {
            case "auto": return "原厂自动";
            case "manual": return "手动定速";
            case "quiet": return "安静优先";
            case "performance": return "强力降温";
            case "balanced": return "均衡散热";
            case "custom": return "自定义曲线";
            default: return "智能曲线";
        }
    }

    public static String formatFanModeSimple(String mode) {
        if ("auto".equalsIgnoreCase(mode)) return "原厂自动";
        if ("manual".equalsIgnoreCase(mode)) return "手动定速";
        if ("curve".equalsIgnoreCase(mode)) return "智能曲线";
        return mode != null ? mode : "原厂自动";
    }

    public static String formatClusterName(Models.CpuClusterInfo ci, int totalClusters) {
        if (ci == null) return "处理器核心群";
        String coreDesc = ci.cpus != null && !ci.cpus.isEmpty() ? (" · " + ci.cpus.size() + "核") : "";
        if (totalClusters == 2) {
            return ci.id == 0 ? ("性能核心群" + coreDesc) : ("超大核群" + coreDesc);
        }
        if (totalClusters == 3) {
            if (ci.id == 0) return "能效小核群" + coreDesc;
            if (ci.id == 1) return "性能中核群" + coreDesc;
            return "超大核群" + coreDesc;
        }
        return "处理器群 " + ci.id + coreDesc;
    }

    public static String formatClusterShort(int clusterId, int totalClusters) {
        if (totalClusters == 2) {
            return clusterId == 0 ? "性能核" : "超大核";
        }
        if (totalClusters == 3) {
            if (clusterId == 0) return "小核";
            if (clusterId == 1) return "中核";
            return "超大核";
        }
        return "核" + clusterId;
    }

    public static String formatGovernorLabel(String gov) {
        if (gov == null) return "";
        switch (gov.toLowerCase()) {
            case "walt": return "walt（高通默认·推荐）";
            case "schedutil": return "schedutil（系统动态）";
            case "performance": return "performance（始终满频）";
            case "powersave": return "powersave（始终最低频）";
            case "conservative": return "conservative（保守省电）";
            case "ondemand": return "ondemand（按需升频）";
            case "userspace": return "userspace（完全手动）";
            default: return gov;
        }
    }
}
