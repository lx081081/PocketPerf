// SPDX-License-Identifier: GPL-3.0-only
package com.pocketperf.daemon;

import com.pocketperf.protocol.JsonUtil;
import com.pocketperf.protocol.Models;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persists and automatically applies per-game / per-app tuning profiles when the foreground app changes.
 * Restores the user's global tuning snapshot whenever returning to an unprofiled app or launcher.
 */
public final class ProfileManager {

    private final File profileFile;
    private final Map<String, Models.AppProfile> profiles = new LinkedHashMap<>();

    private String activeProfilePkg = "";
    private String savedGlobalPreset = "custom";
    private String savedGlobalSchedProfile = "";
    private List<Models.CpuClusterTarget> savedGlobalCpus = null;
    private Models.GpuTarget savedGlobalGpu = null;
    private Models.FanConfig savedGlobalFan = null;
    private Models.AutoTdpConfig savedGlobalAutoTdp = null;
    private Models.ThermalControlConfig savedGlobalThermal = null;

    public ProfileManager(File dataDir) {
        if (!dataDir.exists()) dataDir.mkdirs();
        this.profileFile = new File(dataDir, "profiles.json");
        load();
    }

    public synchronized String getActiveProfilePkg() {
        return activeProfilePkg;
    }

    public synchronized List<Models.AppProfile> listProfiles() {
        return new ArrayList<>(profiles.values());
    }

    public synchronized void saveProfile(Models.AppProfile profile) {
        if (profile == null || profile.pkg == null || profile.pkg.trim().isEmpty()) return;
        profile.pkg = profile.pkg.trim();
        if (profile.label == null || profile.label.trim().isEmpty()) {
            profile.label = profile.pkg;
        }
        profiles.put(profile.pkg, profile);
        persist();
    }

    public synchronized Models.AppProfile getProfile(String pkg) {
        if (pkg == null) return null;
        return profiles.get(pkg.trim());
    }

    public synchronized boolean deleteProfile(String pkg) {
        if (pkg == null) return false;
        boolean removed = profiles.remove(pkg) != null;
        if (removed) {
            if (pkg.equals(activeProfilePkg)) {
                activeProfilePkg = "";
            }
            persist();
        }
        return removed;
    }

    /**
     * Checks foreground package transitions and swaps per-app / global tuning automatically.
     * Returns true if tuning state changed and should be broadcast to clients.
     */
    public synchronized boolean onForegroundPackage(String fgPkg, TuningController tuning) {
        if (fgPkg == null || fgPkg.isEmpty()) return false;
        // Ignore our own UI package so adjusting profiles doesn't trigger false switch churn
        if ("com.pocketperf.app".equals(fgPkg)) return false;

        Models.AppProfile match = profiles.get(fgPkg);
        if (match != null) {
            if (fgPkg.equals(activeProfilePkg)) return false;
            if (activeProfilePkg.isEmpty()) {
                captureGlobalSnapshot(tuning);
            }
            activeProfilePkg = fgPkg;
            tuning.applyAppProfile(match);
            return true;
        } else if (!activeProfilePkg.isEmpty()) {
            activeProfilePkg = "";
            if (savedGlobalCpus != null) {
                tuning.applyProfileSnapshot(savedGlobalCpus, savedGlobalGpu, savedGlobalFan,
                        savedGlobalAutoTdp, savedGlobalThermal, savedGlobalSchedProfile, savedGlobalPreset);
                savedGlobalPreset = "custom";
                savedGlobalSchedProfile = "";
                savedGlobalCpus = null;
                savedGlobalGpu = null;
                savedGlobalFan = null;
                savedGlobalAutoTdp = null;
                savedGlobalThermal = null;
                return true;
            }
        }
        return false;
    }

    public synchronized void captureGlobalSnapshot(TuningController tuning) {
        savedGlobalPreset = tuning.getActivePreset();
        savedGlobalSchedProfile = tuning.getSchedProfile();
        savedGlobalCpus = new ArrayList<>();
        for (Models.CpuClusterTarget t : tuning.getCpuTargets()) {
            savedGlobalCpus.add(t.copy());
        }
        savedGlobalGpu = tuning.getGpuTarget().copy();
        savedGlobalFan = tuning.getFanConfig().copy();
        savedGlobalAutoTdp = tuning.getAutoTdpConfig().copy();
        savedGlobalThermal = tuning.getThermalControl().copy();
    }

    public static List<Map<String, Object>> listInstalledPackages() {
        String raw = SysfsReader.execQuick("pm list packages -3", 2500);
        List<String> pkgs = new ArrayList<>();
        for (String line : raw.split("\\r?\\n")) {
            line = line.trim();
            if (line.startsWith("package:")) {
                String p = line.substring(8).trim();
                if (!p.isEmpty() && !"com.pocketperf.app".equals(p)) {
                    pkgs.add(p);
                }
            }
        }
        Collections.sort(pkgs);
        List<Map<String, Object>> out = new ArrayList<>(pkgs.size());
        for (String p : pkgs) {
            Map<String, Object> m = JsonUtil.obj();
            m.put("pkg", p);
            m.put("label", shortLabel(p));
            out.add(m);
        }
        return out;
    }

    private static String shortLabel(String pkg) {
        int idx = pkg.lastIndexOf('.');
        if (idx >= 0 && idx + 1 < pkg.length()) {
            return pkg.substring(idx + 1) + " (" + pkg + ")";
        }
        return pkg;
    }

    private void load() {
        if (!profileFile.isFile()) return;
        try {
            byte[] data = readAllBytes(profileFile);
            String text = new String(data, StandardCharsets.UTF_8).trim();
            if (text.isEmpty()) return;
            Map<String, Object> root = JsonUtil.parseObject(text);
            List<Object> list = JsonUtil.list(root, "profiles");
            if (list != null) {
                for (Object o : list) {
                    if (o instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> pm = (Map<String, Object>) o;
                        Models.AppProfile ap = Models.AppProfile.fromMap(pm);
                        if (!ap.pkg.isEmpty()) {
                            profiles.put(ap.pkg, ap);
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    private void persist() {
        try {
            Map<String, Object> root = JsonUtil.obj();
            List<Object> list = new ArrayList<>();
            for (Models.AppProfile ap : profiles.values()) {
                list.add(ap.toMap());
            }
            root.put("profiles", list);
            String json = JsonUtil.stringify(root);
            File tmp = new File(profileFile.getParentFile(), "profiles.json.tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(json.getBytes(StandardCharsets.UTF_8));
            }
            tmp.renameTo(profileFile);
        } catch (Exception ignored) {}
    }

    private static byte[] readAllBytes(File f) throws Exception {
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 4 * 1024 * 1024)];
            int off = 0;
            while (off < buf.length) {
                int r = fis.read(buf, off, buf.length - off);
                if (r <= 0) break;
                off += r;
            }
            if (off == buf.length) return buf;
            byte[] cut = new byte[off];
            System.arraycopy(buf, 0, cut, 0, off);
            return cut;
        }
    }
}
