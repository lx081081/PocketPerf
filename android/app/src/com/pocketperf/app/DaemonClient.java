// SPDX-License-Identifier: GPL-3.0-only
package com.pocketperf.app;

import android.os.Handler;
import android.os.Looper;

import com.pocketperf.protocol.JsonUtil;
import com.pocketperf.protocol.Models;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Local loopback TCP/JSON-Lines client used by both MainActivity and OsdService.
 */
public final class DaemonClient {

    public interface Listener {
        void onConnected(Models.DeviceCaps caps, Map<String, Object> state);
        void onTelemetry(Models.TelemetrySample sample);
        void onStateUpdate(Map<String, Object> state);
        void onDisconnected(String reason);
    }

    public interface RpcCallback {
        void onResult(Map<String, Object> response);
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService writeExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "PocketPerf-ClientWrite");
        t.setDaemon(true);
        return t;
    });
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final AtomicInteger connGen = new AtomicInteger(0);
    private final Map<Integer, RpcCallback> pending = new ConcurrentHashMap<>();

    private volatile Listener listener;
    private volatile Socket socket;
    private volatile BufferedWriter writer;
    private volatile boolean connected;
    private volatile boolean wantRunning;
    private final Runnable reconnectTask = () -> {
        if (wantRunning && !connected) {
            connectAsync();
        }
    };

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public boolean isConnected() {
        return connected;
    }

    public void connectAsync() {
        wantRunning = true;
        mainHandler.removeCallbacks(reconnectTask);
        final int gen = connGen.incrementAndGet();
        closeSocket();
        new Thread(() -> {
            Socket localSock = null;
            try {
                Socket s = new Socket();
                localSock = s;
                s.setTcpNoDelay(true);
                s.connect(new InetSocketAddress("127.0.0.1", Models.DEFAULT_PORT), 2000);
                if (!wantRunning || connGen.get() != gen) {
                    try { s.close(); } catch (Exception ignored) {}
                    return;
                }
                socket = s;
                writer = new BufferedWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8));
                BufferedReader reader = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                connected = true;

                Map<String, Object> hello = JsonUtil.obj();
                hello.put("id", nextId.getAndIncrement());
                hello.put("type", "hello");
                hello.put("client", "android-app");
                hello.put("version", Models.DAEMON_VERSION);
                sendRaw(hello);

                String line;
                while (wantRunning && connGen.get() == gen && (line = reader.readLine()) != null) {
                    line = line.trim();
                    if (line.isEmpty()) continue;
                    handleLine(gen, line);
                }
            } catch (Exception e) {
                try { if (localSock != null) localSock.close(); } catch (Exception ignored) {}
                notifyDisconnect(gen, e.getMessage() != null ? e.getMessage() : "连接断开");
                return;
            }
            try { if (localSock != null) localSock.close(); } catch (Exception ignored) {}
            notifyDisconnect(gen, "连接已关闭");
        }, "PocketPerf-Client-" + gen).start();
    }

    private void handleLine(int gen, String line) {
        if (connGen.get() != gen) return;
        try {
            Map<String, Object> msg = JsonUtil.parseObject(line);
            String type = JsonUtil.str(msg, "type", "");

            if ("hello_ack".equals(type)) {
                boolean ok = JsonUtil.bool(msg, "ok", false);
                if (ok) {
                    Models.DeviceCaps caps = Models.DeviceCaps.fromMap(JsonUtil.map(msg, "device"));
                    String dv = JsonUtil.str(msg, "daemonVersion", "");
                    if (!dv.isEmpty()) caps.daemonVersion = dv;
                    Map<String, Object> st = JsonUtil.map(msg, "state");
                    Listener l = listener;
                    if (l != null) mainHandler.post(() -> {
                        if (connGen.get() == gen) l.onConnected(caps, st);
                    });
                }
                return;
            }

            if (msg.containsKey("id")) {
                int id = JsonUtil.numInt(msg, "id", -1);
                RpcCallback cb = pending.remove(id);
                if (cb != null) {
                    mainHandler.post(() -> cb.onResult(msg));
                }
            }

            if ("telemetry".equals(type)) {
                Models.TelemetrySample sample = Models.TelemetrySample.fromMap(msg);
                Listener l = listener;
                if (l != null) mainHandler.post(() -> {
                    if (connGen.get() == gen) l.onTelemetry(sample);
                });
            } else if ("state_update".equals(type)) {
                Map<String, Object> st = JsonUtil.map(msg, "state");
                Listener l = listener;
                if (l != null && st != null) mainHandler.post(() -> {
                    if (connGen.get() == gen) l.onStateUpdate(st);
                });
            }
        } catch (Exception ignored) {}
    }

    public void sendRpc(Map<String, Object> payload, RpcCallback cb) {
        if (!connected) return;
        int id = nextId.getAndIncrement();
        payload.put("id", id);
        if (cb != null) pending.put(id, cb);
        sendRaw(payload);
    }

    private void sendRaw(Map<String, Object> payload) {
        if (writeExec.isShutdown()) return;
        String json = JsonUtil.stringify(payload);
        try {
            writeExec.execute(() -> {
                try {
                    BufferedWriter bw = writer;
                    if (bw != null) {
                        bw.write(json);
                        bw.write('\n');
                        bw.flush();
                    }
                } catch (Exception ignored) {
                    closeSocket();
                }
            });
        } catch (Exception ignored) {}
    }

    public void applyPreset(String preset) {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "apply_preset");
        m.put("preset", preset);
        sendRpc(m, null);
    }

    public void setSchedProfile(String profile) {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "set_sched_profile");
        m.put("profile", profile);
        sendRpc(m, null);
    }

    public void setCpuCluster(int clusterId, int minKhz, int maxKhz, String gov, boolean locked) {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "set_cpu_cluster");
        m.put("clusterId", clusterId);
        m.put("minKhz", minKhz);
        m.put("maxKhz", maxKhz);
        if (gov != null && !gov.isEmpty()) m.put("governor", gov);
        m.put("lock", locked);
        sendRpc(m, null);
    }

    public void setGpu(long minHz, long maxHz, String gov, boolean locked) {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "set_gpu");
        m.put("minHz", minHz);
        m.put("maxHz", maxHz);
        if (gov != null && !gov.isEmpty()) m.put("governor", gov);
        m.put("lock", locked);
        sendRpc(m, null);
    }

    public void setFan(String mode, int manualPct, List<Models.FanPoint> curve) {
        setFan(mode, manualPct, 100, curve);
    }

    public void setFan(String mode, int manualPct, int maxPct, List<Models.FanPoint> curve) {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "set_fan");
        m.put("mode", mode);
        m.put("manualPct", manualPct);
        m.put("maxPct", Models.clamp(maxPct, 20, 100));
        if (curve != null) {
            List<Object> pts = new ArrayList<>();
            for (Models.FanPoint p : curve) pts.add(p.toMap());
            m.put("curve", pts);
        }
        sendRpc(m, null);
    }

    public void setAutoTdp(boolean enabled, int targetFps, String aggressiveness, int maxTempC, double maxPowerW) {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "set_auto_tdp");
        m.put("enabled", enabled);
        m.put("targetFps", targetFps);
        m.put("aggressiveness", aggressiveness);
        m.put("maxTempC", maxTempC);
        m.put("maxPowerW", maxPowerW);
        sendRpc(m, null);
    }

    public void setThermalControl(boolean relaxEnabled, int safetySocTempC, int safetyBatTempC) {
        setThermalControl(relaxEnabled, safetySocTempC, safetyBatTempC, true, 88, 17.5, true);
    }

    public void setThermalControl(boolean relaxEnabled, int safetySocTempC, int safetyBatTempC,
                                  boolean cruiseEnabled, int cruiseSocTempC, double cruiseMaxPowerW,
                                  boolean autoRecover) {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "set_thermal_control");
        m.put("relaxEnabled", relaxEnabled);
        m.put("safetySocTempC", safetySocTempC);
        m.put("safetyBatTempC", safetyBatTempC);
        m.put("cruiseEnabled", cruiseEnabled);
        m.put("cruiseSocTempC", cruiseSocTempC);
        m.put("cruiseMaxPowerW", cruiseMaxPowerW);
        m.put("autoRecover", autoRecover);
        sendRpc(m, null);
    }

    public void setGuard(boolean enabled) {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "set_guard");
        m.put("enabled", enabled);
        sendRpc(m, null);
    }

    public void resetOverrideCount() {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "reset_override_count");
        sendRpc(m, null);
    }

    public void setRemoteAccess(boolean lanEnabled, boolean regenPin) {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "set_remote_access");
        m.put("lanEnabled", lanEnabled);
        m.put("regeneratePin", regenPin);
        sendRpc(m, null);
    }

    public void startRecord(String label) {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "start_record");
        m.put("label", label != null ? label : "");
        sendRpc(m, null);
    }

    public void stopRecord(RpcCallback cb) {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "stop_record");
        sendRpc(m, cb);
    }

    public void saveProfile(String pkg, String label) {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "save_profile");
        m.put("pkg", pkg);
        m.put("label", label);
        sendRpc(m, null);
    }

    public void saveProfile(Models.AppProfile profile, boolean applyNow) {
        if (profile == null || profile.pkg == null || profile.pkg.isEmpty()) return;
        Map<String, Object> m = profile.toMap();
        m.put("type", "save_profile");
        if (applyNow) m.put("applyNow", true);
        sendRpc(m, null);
    }

    public void applyProfile(String pkg) {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "apply_profile");
        m.put("pkg", pkg);
        sendRpc(m, null);
    }

    public void deleteProfile(String pkg) {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "delete_profile");
        m.put("pkg", pkg);
        sendRpc(m, null);
    }

    public void deleteSession(String sessionId, RpcCallback cb) {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "delete_session");
        m.put("sessionId", sessionId);
        sendRpc(m, cb);
    }

    public void listSessions(RpcCallback cb) {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "list_sessions");
        sendRpc(m, cb);
    }

    private void notifyDisconnect(int gen, String reason) {
        // Ignore stale disconnect callbacks from superseded socket generations
        if (connGen.get() != gen) return;
        connected = false;
        pending.clear();
        closeSocket();
        Listener l = listener;
        if (l != null) {
            mainHandler.post(() -> {
                if (connGen.get() == gen) l.onDisconnected(reason);
            });
        }
        if (wantRunning) {
            mainHandler.removeCallbacks(reconnectTask);
            mainHandler.postDelayed(reconnectTask, 2500L);
        }
    }

    public void disconnect() {
        wantRunning = false;
        connGen.incrementAndGet();
        mainHandler.removeCallbacks(reconnectTask);
        connected = false;
        pending.clear();
        closeSocket();
    }

    public void shutdown() {
        disconnect();
        writeExec.shutdownNow();
    }

    private void closeSocket() {
        try { if (socket != null) socket.close(); } catch (Exception ignored) {}
        socket = null;
        writer = null;
    }
}
