// SPDX-License-Identifier: GPL-3.0-only
package com.pocketperf.daemon;

import com.pocketperf.protocol.JsonUtil;
import com.pocketperf.protocol.Models;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * PocketPerf Privileged Core Engine (runs via /system/bin/app_process).
 * Launched ONCE by Fit 8E xsu, Odin 3 PServerBinder, su, or ADB shell.
 * Serves both the on-device Android UI/OSD (127.0.0.1) and Windows Desktop Console (USB adb forward or LAN Wi-Fi + PIN).
 */
public final class DaemonMain {

    private final int port;
    private final File dataDir;
    private final String backendLabel;

    private final SysfsReader sysfs = new SysfsReader();
    private final FpsCollector fpsCollector = new FpsCollector();
    private final TuningController tuning = new TuningController(sysfs);
    private final ProfileManager profiles;
    private final SessionRecorder recorder;
    private final PinRateLimiter pinLimiter = new PinRateLimiter(5, 15_000L);

    private static final int MAX_CLIENTS = 16;
    private static final int PRE_AUTH_TIMEOUT_MS = 10_000;

    private final Set<ClientSession> clients = new CopyOnWriteArraySet<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "PocketPerf-Loop");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService beaconExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "PocketPerf-Beacon");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean beaconInFlight = new AtomicBoolean(false);

    private volatile boolean running = true;
    private volatile boolean lanEnabled = false;
    private volatile String lanPin;
    private volatile int sampleIntervalMs = 500;
    private volatile ServerSocket serverSocket;
    private volatile DatagramSocket udpDiscoverySocket;
    private ScheduledFuture<?> loopFuture;
    private long lastBeaconMs = 0L;

    public DaemonMain(int port, File dataDir, String backendLabel, boolean lanEnabled, String pin) {
        this.port = port;
        this.dataDir = dataDir;
        this.backendLabel = backendLabel;
        if (!dataDir.exists()) dataDir.mkdirs();
        // Load persisted LAN config first, then let explicit CLI flags override
        loadLanConfig();
        if (lanEnabled) this.lanEnabled = true;
        if (pin != null && pin.length() == 6) {
            this.lanPin = pin;
        } else if (this.lanPin == null || this.lanPin.length() != 6) {
            this.lanPin = generatePin();
        }
        saveLanConfig();
        this.profiles = new ProfileManager(dataDir);
        this.recorder = new SessionRecorder(dataDir);
    }

    public static void main(String[] args) {
        int port = Models.DEFAULT_PORT;
        File dataDir = new File("/data/local/tmp/pocketperf");
        String backend = "unknown";
        boolean lan = false;
        String pin = null;

        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if ("--port".equals(a) && i + 1 < args.length) {
                port = SysfsReader.parseIntSafe(args[++i], Models.DEFAULT_PORT);
            } else if ("--data-dir".equals(a) && i + 1 < args.length) {
                dataDir = new File(args[++i]);
            } else if ("--backend".equals(a) && i + 1 < args.length) {
                backend = args[++i];
            } else if ("--lan".equals(a)) {
                lan = true;
            } else if ("--pin".equals(a) && i + 1 < args.length) {
                pin = args[++i];
            }
        }

        DaemonMain daemon = new DaemonMain(port, dataDir, backend, lan, pin);
        daemon.start();
    }

    public void start() {
        int uid = detectUid();
        boolean canControl = (uid == 0);
        writePidFile();

        sysfs.discover(backendLabel, uid, canControl);
        sysfs.getCaps().daemonVersion = Models.DAEMON_VERSION;
        sysfs.getCaps().lanEnabled = lanEnabled;
        sysfs.getCaps().lanPin = lanPin;
        tuning.initFromCurrentHardware();

        System.out.println("[PocketPerf] Daemon v" + Models.DAEMON_VERSION
                + " ready | model=" + sysfs.getCaps().model
                + " soc=" + sysfs.getCaps().soc
                + " backend=" + backendLabel
                + " uid=" + uid
                + " port=" + port
                + " lan=" + lanEnabled);
        System.out.flush();

        Runtime.getRuntime().addShutdownHook(new Thread(this::shutdown));

        startUdpDiscoveryResponder();
        rescheduleTelemetryLoop();
        acceptLoop();
    }

    private void rescheduleTelemetryLoop() {
        if (loopFuture != null) {
            loopFuture.cancel(false);
        }
        loopFuture = scheduler.scheduleAtFixedRate(this::runTickSafely, 150, sampleIntervalMs, TimeUnit.MILLISECONDS);
    }

    private void runTickSafely() {
        try {
            long nowMs = System.currentTimeMillis();
            Models.TelemetrySample sample = new Models.TelemetrySample();
            sample.tsMs = nowMs;

            // 1. Collect real rendering FPS & foreground app
            fpsCollector.sampleInto(sample, nowMs);

            // 2. Per-app auto profile switch
            if (profiles.onForegroundPackage(sample.fgPkg, tuning)) {
                broadcastStateUpdate();
            }

            // 3. Collect CPU/GPU/Power/Thermal/Fan/RAM (stamp monotonic clock before reading sysfs for race-free guard!)
            sample.sampledMonoNs = System.nanoTime();
            sysfs.populateTelemetry(sample, tuning.getFanConfig().mode);

            // 4. Run Thermal Watchdog, Auto-TDP closed loop, Skin-linked Fan curve, and Anti-Override Guard
            if (tuning.onTelemetryTick(sample)) {
                broadcastStateUpdate();
            }
            // When pwm1 is bind-mount shielded against vendor overwrites, report our true applied PWM
            // (while sample.fan.rpm continues reading real hardware fan1_input tachometer!)
            if (tuning.isFanShieldMounted() && tuning.getLastAppliedFanPct() >= 0) {
                sample.fan.pct = tuning.getLastAppliedFanPct();
                sample.fan.pwm = tuning.getLastAppliedFanPwmRaw();
            }

            sample.activeProfile = profiles.getActiveProfilePkg();
            sample.recording = recorder.isRecording();
            sample.recordElapsedSec = recorder.getElapsedSec();

            // 5 & 6. Serialize once, record if active, and push telemetry non-blockingly to authenticated clients
            String serializedSample = (sample.recording || !clients.isEmpty())
                    ? JsonUtil.stringify(sample.toMap()) : null;
            if (sample.recording) {
                if (recorder.onSample(sample, serializedSample)) {
                    broadcastStateUpdate();
                }
            }
            if (!clients.isEmpty() && serializedSample != null) {
                for (ClientSession c : clients) {
                    if (c.authenticated) {
                        c.sendTelemetry(serializedSample);
                    }
                }
            }

            // 7. Broadcast LAN discovery UDP beacon asynchronously every 2s if LAN mode is enabled
            if (lanEnabled && (nowMs - lastBeaconMs) >= 2000L) {
                lastBeaconMs = nowMs;
                if (beaconInFlight.compareAndSet(false, true)) {
                    beaconExec.execute(() -> {
                        try {
                            String prevIp = sysfs.getCaps().lanIp;
                            sysfs.refreshLanIp();
                            if (!sysfs.getCaps().lanIp.equals(prevIp)) {
                                broadcastStateUpdate();
                            }
                            sendLanBeacon();
                        } catch (Throwable ignored) {
                        } finally {
                            beaconInFlight.set(false);
                        }
                    });
                }
            }
        } catch (Throwable t) {
            System.err.println("[PocketPerf] tick error: " + t);
        }
    }

    private void acceptLoop() {
        while (running) {
            ServerSocket ss = null;
            try {
                InetAddress bindAddr = lanEnabled
                        ? InetAddress.getByName("0.0.0.0")
                        : InetAddress.getByName("127.0.0.1");
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(bindAddr, port), 16);
                this.serverSocket = ss;
                System.out.println("[PocketPerf] Listening on " + bindAddr.getHostAddress() + ":" + port);

                while (running && !ss.isClosed()) {
                    Socket sock = ss.accept();
                    if (clients.size() >= MAX_CLIENTS) {
                        try { sock.close(); } catch (Exception ignored) {}
                        continue;
                    }
                    sock.setTcpNoDelay(true);
                    try { sock.setSendBufferSize(65536); } catch (Exception ignored) {}
                    try { sock.setSoTimeout(PRE_AUTH_TIMEOUT_MS); } catch (Exception ignored) {}
                    ClientSession session = new ClientSession(sock);
                    clients.add(session);
                    Thread t = new Thread(session, "PocketPerf-Client-" + sock.getPort());
                    t.setDaemon(true);
                    t.start();
                }
            } catch (Exception e) {
                if (!running) break;
                System.err.println("[PocketPerf] acceptLoop bind/accept error: " + e.getMessage());
                try { Thread.sleep(300); } catch (InterruptedException ignored) {}
            } finally {
                if (ss != null) {
                    try { ss.close(); } catch (Exception ignored) {}
                }
            }
        }
    }

    private void rebindServerSocket() {
        sysfs.refreshLanIp();
        sysfs.getCaps().lanEnabled = lanEnabled;
        sysfs.getCaps().lanPin = lanPin;
        ServerSocket ss = this.serverSocket;
        if (ss != null && !ss.isClosed()) {
            try { ss.close(); } catch (Exception ignored) {}
        }
        if (lanEnabled) {
            lastBeaconMs = 0L;
        }
    }

    private Map<String, Object> buildBeaconPayload() {
        Map<String, Object> m = JsonUtil.obj();
        m.put("type", "pocketperf_beacon");
        m.put("v", Models.PROTOCOL_VERSION);
        m.put("model", sysfs.getCaps().model);
        m.put("soc", sysfs.getCaps().soc);
        m.put("port", port);
        m.put("backend", sysfs.getCaps().backend);
        m.put("uid", sysfs.getCaps().uid);
        m.put("ip", sysfs.getCaps().lanIp);
        return m;
    }

    private void sendLanBeacon() {
        byte[] payload = JsonUtil.stringify(buildBeaconPayload()).getBytes(StandardCharsets.UTF_8);
        boolean sentAny = false;
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress local = ia.getAddress();
                    if (!(local instanceof Inet4Address) || local.isLoopbackAddress()) continue;
                    // Bind directly to the interface IPv4 address so Android policy routing sends out wlan0!
                    try (DatagramSocket ds = new DatagramSocket(0, local)) {
                        ds.setBroadcast(true);
                        InetAddress bcast = ia.getBroadcast();
                        if (bcast != null) {
                            ds.send(new DatagramPacket(payload, payload.length, bcast, Models.DISCOVERY_UDP_PORT));
                            sentAny = true;
                        }
                        try {
                            ds.send(new DatagramPacket(payload, payload.length,
                                    InetAddress.getByName("255.255.255.255"), Models.DISCOVERY_UDP_PORT));
                            sentAny = true;
                        } catch (Exception ignored) {}
                    } catch (Exception ignored) {}
                }
            }
        } catch (Exception ignored) {}
        if (!sentAny) {
            try (DatagramSocket ds = new DatagramSocket()) {
                ds.setBroadcast(true);
                ds.send(new DatagramPacket(payload, payload.length,
                        InetAddress.getByName("255.255.255.255"), Models.DISCOVERY_UDP_PORT));
            } catch (Exception ignored) {}
        }
    }

    /**
     * Listens on UDP 27184 for active `pocketperf_discover` probes from Windows PCs
     * and replies unicast back to the probe's source IP:port (automatically passes Windows Stateful Firewall!).
     */
    private void startUdpDiscoveryResponder() {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[512];
            while (running) {
                try (DatagramSocket ds = new DatagramSocket(null)) {
                    ds.setReuseAddress(true);
                    ds.bind(new InetSocketAddress(InetAddress.getByName("0.0.0.0"), Models.DISCOVERY_UDP_PORT));
                    this.udpDiscoverySocket = ds;
                    while (running && !ds.isClosed()) {
                        DatagramPacket req = new DatagramPacket(buf, buf.length);
                        ds.receive(req);
                        if (!lanEnabled) continue;
                        String msg = new String(req.getData(), req.getOffset(), req.getLength(), StandardCharsets.UTF_8);
                        if (msg.contains("pocketperf_discover")) {
                            sysfs.refreshLanIp();
                            byte[] resp = JsonUtil.stringify(buildBeaconPayload()).getBytes(StandardCharsets.UTF_8);
                            DatagramPacket reply = new DatagramPacket(resp, resp.length, req.getAddress(), req.getPort());
                            ds.send(reply);
                        }
                    }
                } catch (Exception e) {
                    if (!running) break;
                    try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
                }
            }
        }, "PocketPerf-UdpDiscovery");
        t.setDaemon(true);
        t.start();
    }

    private void loadLanConfig() {
        File f = new File(dataDir, "lan_config.json");
        if (!f.isFile()) return;
        String raw = SysfsReader.readSmallFile(f.getPath());
        if (raw.isEmpty()) return;
        try {
            Map<String, Object> m = JsonUtil.parseObject(raw);
            this.lanEnabled = JsonUtil.bool(m, "lanEnabled", false);
            String p = JsonUtil.str(m, "lanPin", "");
            if (p.length() == 6) this.lanPin = p;
        } catch (Exception ignored) {}
    }

    private void saveLanConfig() {
        try {
            Map<String, Object> m = JsonUtil.obj();
            m.put("lanEnabled", lanEnabled);
            m.put("lanPin", lanPin);
            File f = new File(dataDir, "lan_config.json");
            try (FileOutputStream fos = new FileOutputStream(f, false)) {
                fos.write(JsonUtil.stringify(m).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {}
    }

    private Map<String, Object> buildFullState() {
        Map<String, Object> st = JsonUtil.obj();
        tuning.fillStateMap(st);
        st.put("sampleIntervalMs", sampleIntervalMs);
        st.put("activeProfile", profiles.getActiveProfilePkg());
        st.put("recording", recorder.isRecording());
        st.put("recordElapsedSec", recorder.getElapsedSec());
        st.put("lanEnabled", lanEnabled);
        st.put("lanIp", sysfs.getCaps().lanIp);
        st.put("lanPin", lanPin);
        List<Object> profs = new ArrayList<>();
        for (Models.AppProfile ap : profiles.listProfiles()) profs.add(ap.toMap());
        st.put("profiles", profs);
        return st;
    }

    private void broadcastStateUpdate() {
        Map<String, Object> ev = JsonUtil.obj();
        ev.put("type", "state_update");
        ev.put("state", buildFullState());
        String line = JsonUtil.stringify(ev);
        for (ClientSession c : clients) {
            if (c.authenticated) {
                c.sendControl(line);
            }
        }
    }

    private void handleCommand(ClientSession client, Map<String, Object> req) {
        Object id = req.get("id");
        String type = JsonUtil.str(req, "type", "");

        if ("discover".equals(type)) {
            if (lanEnabled || client.isLoopback) {
                sysfs.refreshLanIp();
                client.sendControl(JsonUtil.stringify(buildBeaconPayload()));
            }
            return;
        }

        if ("hello".equals(type) || "auth".equals(type)) {
            String pin = JsonUtil.str(req, "pin", "");
            long nowMs = System.currentTimeMillis();
            if (!client.isLoopback && pinLimiter.isLocked(nowMs)) {
                long remSec = pinLimiter.remainingLockoutSec(nowMs);
                sendAck(client, id, "hello_ack", false,
                        "Too many failed PIN attempts; retry in " + remSec + "s", null);
                client.close();
                return;
            }
            if (client.isLoopback || constantTimeEquals(lanPin, pin)) {
                if (!client.isLoopback) {
                    pinLimiter.recordSuccess();
                }
                client.authenticated = true;
                try { client.socket.setSoTimeout(0); } catch (Exception ignored) {}
                sysfs.refreshLanIp();
                sysfs.getCaps().lanEnabled = lanEnabled;
                sysfs.getCaps().lanPin = lanPin;

                Map<String, Object> ack = JsonUtil.obj();
                if (id != null) ack.put("id", id);
                ack.put("type", "hello_ack");
                ack.put("ok", true);
                ack.put("protocolVersion", Models.PROTOCOL_VERSION);
                ack.put("daemonVersion", Models.DAEMON_VERSION);
                ack.put("device", sysfs.getCaps().toMap());
                ack.put("state", buildFullState());
                client.sendControl(JsonUtil.stringify(ack));
            } else {
                boolean lockedNow = pinLimiter.recordFailure(nowMs);
                String err = lockedNow
                        ? "Too many failed PIN attempts; locked for 15s"
                        : "Invalid LAN pairing PIN";
                sendAck(client, id, "hello_ack", false, err, null);
                if (lockedNow) {
                    client.close();
                }
            }
            return;
        }

        if (!client.authenticated) {
            sendAck(client, id, "ack", false, "Authentication required", null);
            return;
        }

        if ("ping".equals(type)) {
            Map<String, Object> extra = JsonUtil.obj();
            extra.put("tsMs", System.currentTimeMillis());
            sendAck(client, id, "pong", true, "", extra);
            return;
        }

        if ("get_state".equals(type)) {
            Map<String, Object> extra = JsonUtil.obj();
            extra.put("state", buildFullState());
            sendAck(client, id, "ack", true, "", extra);
            return;
        }

        if ("set_cpu_cluster".equals(type)) {
            int cid = JsonUtil.numInt(req, "clusterId", -1);
            Integer minK = req.containsKey("minKhz") ? JsonUtil.numInt(req, "minKhz", 0) : null;
            Integer maxK = req.containsKey("maxKhz") ? JsonUtil.numInt(req, "maxKhz", 0) : null;
            String gov = req.containsKey("governor") ? JsonUtil.str(req, "governor", "") : null;
            Integer mask = req.containsKey("onlineMask") ? JsonUtil.numInt(req, "onlineMask", -1) : null;
            Boolean lock = req.containsKey("lock") ? JsonUtil.bool(req, "lock", false) : null;
            boolean ok = tuning.setCpuCluster(cid, minK, maxK, gov, mask, lock);
            sendAck(client, id, "ack", ok, ok ? "" : "Failed to apply CPU cluster tuning", null);
            broadcastStateUpdate();
            return;
        }

        if ("set_gpu".equals(type)) {
            Long minH = req.containsKey("minHz") ? JsonUtil.numLong(req, "minHz", 0) : null;
            Long maxH = req.containsKey("maxHz") ? JsonUtil.numLong(req, "maxHz", 0) : null;
            String gov = req.containsKey("governor") ? JsonUtil.str(req, "governor", "") : null;
            Boolean lock = req.containsKey("lock") ? JsonUtil.bool(req, "lock", false) : null;
            boolean ok = tuning.setGpu(minH, maxH, gov, lock);
            sendAck(client, id, "ack", ok, ok ? "" : "Failed to apply GPU tuning", null);
            broadcastStateUpdate();
            return;
        }

        if ("set_fan".equals(type)) {
            Models.FanConfig fc = Models.FanConfig.fromMap(req);
            boolean ok = tuning.setFan(fc);
            sendAck(client, id, "ack", ok, ok ? "" : "Fan hardware unavailable or read-only", null);
            broadcastStateUpdate();
            return;
        }

        if ("set_auto_tdp".equals(type)) {
            Models.AutoTdpConfig cfg = Models.AutoTdpConfig.fromMap(req);
            tuning.setAutoTdp(cfg);
            sendAck(client, id, "ack", true, "", null);
            broadcastStateUpdate();
            return;
        }

        if ("set_thermal_control".equals(type)) {
            Models.ThermalControlConfig tc = Models.ThermalControlConfig.fromMap(req);
            boolean ok = tuning.setThermalControl(tc);
            sendAck(client, id, "ack", ok, ok ? "" : "Thermal control requires privileged backend", null);
            broadcastStateUpdate();
            return;
        }

        if ("apply_preset".equals(type)) {
            String preset = JsonUtil.str(req, "preset", "");
            tuning.applyPreset(preset);
            sendAck(client, id, "ack", true, "", null);
            broadcastStateUpdate();
            return;
        }

        if ("set_sched_profile".equals(type)) {
            String profile = JsonUtil.str(req, "profile", "stock");
            boolean ok = tuning.setSchedProfile(profile);
            sendAck(client, id, "ack", ok, ok ? "" : "Invalid or read-only sched profile", null);
            broadcastStateUpdate();
            return;
        }

        if ("set_guard".equals(type)) {
            tuning.setGuardEnabled(JsonUtil.bool(req, "enabled", true));
            sendAck(client, id, "ack", true, "", null);
            broadcastStateUpdate();
            return;
        }

        if ("reset_override_count".equals(type)) {
            tuning.resetOverrideCount();
            sendAck(client, id, "ack", true, "", null);
            broadcastStateUpdate();
            return;
        }

        if ("set_sample_rate".equals(type)) {
            int ms = Models.clamp(JsonUtil.numInt(req, "intervalMs", 500), 200, 2000);
            sampleIntervalMs = ms;
            rescheduleTelemetryLoop();
            sendAck(client, id, "ack", true, "", null);
            broadcastStateUpdate();
            return;
        }

        if ("save_profile".equals(type)) {
            Models.AppProfile ap = Models.AppProfile.fromMap(req);
            boolean presetBound = TuningController.isBuiltInPreset(ap.preset);
            if (!presetBound) {
                // Capture current live tuning snapshot for custom / current-state profile saves
                if (ap.preset == null || ap.preset.isEmpty()) {
                    ap.preset = tuning.getActivePreset();
                }
                if (ap.cpuTargets.isEmpty()) {
                    for (Models.CpuClusterTarget c : tuning.getCpuTargets()) ap.cpuTargets.add(c.copy());
                }
                if (ap.gpuTarget.maxHz <= 0) {
                    ap.gpuTarget = tuning.getGpuTarget().copy();
                }
                if (!req.containsKey("fan") || ap.fan == null || "inherit".equalsIgnoreCase(ap.fan.mode)) {
                    ap.fan = tuning.getFanConfig().copy();
                }
                if (!req.containsKey("autoTdp")) {
                    ap.autoTdp = tuning.getAutoTdpConfig().copy();
                }
                if (ap.thermalControl == null) {
                    ap.thermalControl = tuning.getThermalControl().copy();
                }
                if (ap.schedProfile == null || ap.schedProfile.isEmpty()) {
                    ap.schedProfile = tuning.getSchedProfile();
                }
            }
            profiles.saveProfile(ap);
            if (JsonUtil.bool(req, "applyNow", false)) {
                tuning.applyAppProfile(ap);
            }
            sendAck(client, id, "ack", true, "", null);
            broadcastStateUpdate();
            return;
        }

        if ("apply_profile".equals(type)) {
            String pkg = JsonUtil.str(req, "pkg", "");
            Models.AppProfile ap = profiles.getProfile(pkg);
            if (ap != null) {
                tuning.applyAppProfile(ap);
                sendAck(client, id, "ack", true, "", null);
                broadcastStateUpdate();
            } else {
                sendAck(client, id, "ack", false, "Profile not found", null);
            }
            return;
        }

        if ("delete_profile".equals(type)) {
            boolean ok = profiles.deleteProfile(JsonUtil.str(req, "pkg", ""));
            sendAck(client, id, "ack", ok, "", null);
            broadcastStateUpdate();
            return;
        }

        if ("list_packages".equals(type)) {
            Map<String, Object> extra = JsonUtil.obj();
            extra.put("packages", ProfileManager.listInstalledPackages());
            sendAck(client, id, "packages_ack", true, "", extra);
            return;
        }

        if ("start_record".equals(type)) {
            String label = JsonUtil.str(req, "label", "");
            String recId = recorder.start(label, fpsCollector.getCurrentPkg(), sysfs.getCaps().model);
            Map<String, Object> extra = JsonUtil.obj();
            extra.put("sessionId", recId);
            sendAck(client, id, "ack", true, "", extra);
            broadcastStateUpdate();
            return;
        }

        if ("stop_record".equals(type)) {
            Models.SessionSummary summary = recorder.stop();
            Map<String, Object> extra = JsonUtil.obj();
            if (summary != null) extra.put("summary", summary.toMap());
            sendAck(client, id, "record_stopped", summary != null, "", extra);
            broadcastStateUpdate();
            return;
        }

        if ("list_sessions".equals(type)) {
            List<Object> list = new ArrayList<>();
            for (Models.SessionSummary s : recorder.listSessions()) list.add(s.toMap());
            Map<String, Object> extra = JsonUtil.obj();
            extra.put("sessions", list);
            sendAck(client, id, "sessions_ack", true, "", extra);
            return;
        }

        if ("get_session".equals(type)) {
            String sid = JsonUtil.str(req, "sessionId", "");
            Map<String, Object> data = recorder.loadSessionFull(sid);
            sendAck(client, id, "session_data", data != null, data == null ? "Session not found" : "", data);
            return;
        }

        if ("delete_session".equals(type)) {
            boolean ok = recorder.deleteSession(JsonUtil.str(req, "sessionId", ""));
            sendAck(client, id, "ack", ok, "", null);
            return;
        }

        if ("set_remote_access".equals(type)) {
            if (!client.isLoopback) {
                sendAck(client, id, "ack", false, "LAN settings can only be changed locally", null);
                return;
            }
            boolean nextLan = JsonUtil.bool(req, "lanEnabled", lanEnabled);
            boolean regen = JsonUtil.bool(req, "regeneratePin", false);
            if (regen) {
                lanPin = generatePin();
                pinLimiter.recordSuccess();
            }
            boolean needRebind = (nextLan != lanEnabled);
            lanEnabled = nextLan;
            saveLanConfig();
            sysfs.refreshLanIp();
            sysfs.getCaps().lanEnabled = lanEnabled;
            sysfs.getCaps().lanPin = lanPin;
            if (needRebind) {
                rebindServerSocket();
            } else if (lanEnabled) {
                lastBeaconMs = 0L;
            }
            sendAck(client, id, "ack", true, "", null);
            broadcastStateUpdate();
            return;
        }

        if ("shutdown".equals(type) && client.isLoopback) {
            sendAck(client, id, "ack", true, "", null);
            new Thread(() -> {
                try { Thread.sleep(60); } catch (InterruptedException ignored) {}
                shutdown();
            }, "PocketPerf-Shutdown").start();
            return;
        }

        sendAck(client, id, "ack", false, "Unknown command: " + type, null);
    }

    private void sendAck(ClientSession c, Object id, String type, boolean ok, String error, Map<String, Object> extra) {
        Map<String, Object> m = JsonUtil.obj();
        if (id != null) m.put("id", id);
        m.put("type", type);
        m.put("ok", ok);
        if (error != null && !error.isEmpty()) m.put("error", error);
        if (extra != null) m.putAll(extra);
        c.sendControl(JsonUtil.stringify(m));
    }

    private void shutdown() {
        running = false;
        // Release listening sockets FIRST so an upgraded daemon can bind port 27183 immediately
        ServerSocket ss = this.serverSocket;
        if (ss != null) {
            try { ss.close(); } catch (Exception ignored) {}
        }
        DatagramSocket ds = this.udpDiscoverySocket;
        if (ds != null) {
            try { ds.close(); } catch (Exception ignored) {}
        }
        for (ClientSession c : clients) c.close();
        clients.clear();
        scheduler.shutdownNow();
        beaconExec.shutdownNow();
        if (recorder.isRecording()) recorder.stop();
        tuning.restoreThermalOnShutdown();
    }

    private void writePidFile() {
        try {
            String stat = SysfsReader.readSmallFile("/proc/self/stat");
            int sp = stat.indexOf(' ');
            String pid = sp > 0 ? stat.substring(0, sp).trim() : "";
            if (!pid.isEmpty()) {
                File pf = new File(dataDir, "daemon.pid");
                try (FileOutputStream fos = new FileOutputStream(pf)) {
                    fos.write(pid.getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (Throwable ignored) {}
    }

    private static int detectUid() {
        String out = SysfsReader.execQuick("id -u", 400).trim();
        return SysfsReader.parseIntSafe(out, -1);
    }

    private static String generatePin() {
        SecureRandom r = new SecureRandom();
        return String.format(Locale.US, "%06d", r.nextInt(1_000_000));
    }

    public static boolean constantTimeEquals(String expected, String provided) {
        if (expected == null || provided == null) return false;
        byte[] a = expected.getBytes(StandardCharsets.UTF_8);
        byte[] b = provided.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(a, b);
    }

    /**
     * Simple thread-safe lockout limiter to block LAN 6-digit PIN brute-force attempts.
     */
    public static final class PinRateLimiter {
        private final int maxFailures;
        private final long lockoutMs;
        private int consecutiveFailures = 0;
        private long lockedUntilMs = 0L;

        public PinRateLimiter(int maxFailures, long lockoutMs) {
            this.maxFailures = Math.max(1, maxFailures);
            this.lockoutMs = Math.max(1000L, lockoutMs);
        }

        public synchronized boolean isLocked(long nowMs) {
            return nowMs < lockedUntilMs;
        }

        public synchronized long remainingLockoutSec(long nowMs) {
            long rem = lockedUntilMs - nowMs;
            if (rem <= 0L) return 0L;
            return (rem + 999L) / 1000L;
        }

        public synchronized void recordSuccess() {
            consecutiveFailures = 0;
            lockedUntilMs = 0L;
        }

        public synchronized boolean recordFailure(long nowMs) {
            if (nowMs >= lockedUntilMs && consecutiveFailures >= maxFailures) {
                consecutiveFailures = 0;
            }
            consecutiveFailures++;
            if (consecutiveFailures >= maxFailures) {
                lockedUntilMs = nowMs + lockoutMs;
                return true;
            }
            return false;
        }
    }

    /**
     * Bounded, strictly non-blocking outbound queue for a connected client session.
     * Prevents a frozen background Android app (Android 16 Cached Apps Freezer) or stalled Wi-Fi peer
     * from ever blocking the PocketPerf-Loop telemetry/thermal/fan scheduler thread.
     * Pure concurrency logic exposed for JVM unit testing.
     */
    public static final class OutboundQueue {
        public static final int ENQUEUED = 0;
        public static final int DROPPED = 1;
        public static final int EVICT_STALLED = 2;

        private static final class Entry {
            final String line;
            final boolean telemetry;
            Entry(String line, boolean telemetry) {
                this.line = line;
                this.telemetry = telemetry;
            }
        }

        private final int maxTotal;
        private final int maxTelemetry;
        private final int maxConsecutiveDrops;
        private final Deque<Entry> queue = new ArrayDeque<>();
        private int pendingTelemetry = 0;
        private int consecutiveDrops = 0;
        private boolean closed = false;

        public OutboundQueue(int maxTotal, int maxTelemetry, int maxConsecutiveDrops) {
            this.maxTotal = Math.max(2, maxTotal);
            this.maxTelemetry = Math.max(1, maxTelemetry);
            this.maxConsecutiveDrops = Math.max(1, maxConsecutiveDrops);
        }

        public synchronized int offerTelemetry(String line) {
            if (closed || line == null) return EVICT_STALLED;
            if (pendingTelemetry >= maxTelemetry || queue.size() >= maxTotal) {
                consecutiveDrops++;
                if (consecutiveDrops >= maxConsecutiveDrops) {
                    return EVICT_STALLED;
                }
                return DROPPED;
            }
            consecutiveDrops = 0;
            queue.addLast(new Entry(line, true));
            pendingTelemetry++;
            notifyAll();
            return ENQUEUED;
        }

        public synchronized int offerControl(String line) {
            if (closed || line == null) return EVICT_STALLED;
            if (queue.size() >= maxTotal) {
                // Evict oldest telemetry frame to make room for ACK / state_update
                java.util.Iterator<Entry> it = queue.iterator();
                boolean freed = false;
                while (it.hasNext()) {
                    Entry e = it.next();
                    if (e.telemetry) {
                        it.remove();
                        pendingTelemetry = Math.max(0, pendingTelemetry - 1);
                        freed = true;
                        break;
                    }
                }
                if (!freed) {
                    return EVICT_STALLED;
                }
            }
            queue.addLast(new Entry(line, false));
            notifyAll();
            return ENQUEUED;
        }

        public synchronized String takeNext() throws InterruptedException {
            while (!closed && queue.isEmpty()) {
                wait();
            }
            if (closed && queue.isEmpty()) return null;
            Entry e = queue.pollFirst();
            if (e != null && e.telemetry) {
                pendingTelemetry = Math.max(0, pendingTelemetry - 1);
            }
            return e != null ? e.line : null;
        }

        public synchronized String pollNextImmediate() {
            Entry e = queue.pollFirst();
            if (e != null && e.telemetry) {
                pendingTelemetry = Math.max(0, pendingTelemetry - 1);
            }
            return e != null ? e.line : null;
        }

        public synchronized int size() {
            return queue.size();
        }

        public synchronized void close() {
            closed = true;
            queue.clear();
            pendingTelemetry = 0;
            notifyAll();
        }
    }

    private final class ClientSession implements Runnable {
        final Socket socket;
        final boolean isLoopback;
        final OutboundQueue outbound = new OutboundQueue(32, 4, 20);
        volatile boolean authenticated;
        volatile boolean closed;

        ClientSession(Socket socket) {
            this.socket = socket;
            InetAddress addr = socket.getInetAddress();
            this.isLoopback = addr != null && addr.isLoopbackAddress();
            this.authenticated = false;
        }

        @Override
        public void run() {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
                Thread writerThread = new Thread(() -> runWriteLoop(bw), "PocketPerf-Write-" + socket.getPort());
                writerThread.setDaemon(true);
                writerThread.start();

                String line;
                while (running && !closed && (line = br.readLine()) != null) {
                    line = line.trim();
                    if (line.isEmpty()) continue;
                    try {
                        Map<String, Object> req = JsonUtil.parseObject(line);
                        handleCommand(this, req);
                    } catch (Exception ex) {
                        sendAck(this, null, "error", false, "Bad JSON: " + ex.getMessage(), null);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                close();
            }
        }

        private void runWriteLoop(BufferedWriter bw) {
            try {
                while (running && !closed) {
                    String json = outbound.takeNext();
                    if (json == null) break;
                    bw.write(json);
                    bw.write('\n');
                    bw.flush();
                }
            } catch (Exception ignored) {
            } finally {
                close();
            }
        }

        void sendTelemetry(String json) {
            int res = outbound.offerTelemetry(json);
            if (res == OutboundQueue.EVICT_STALLED) {
                System.err.println("[PocketPerf] Evicting stalled/frozen client " + socket.getRemoteSocketAddress());
                close();
            }
        }

        void sendControl(String json) {
            int res = outbound.offerControl(json);
            if (res == OutboundQueue.EVICT_STALLED) {
                close();
            }
        }

        void close() {
            if (closed) return;
            closed = true;
            clients.remove(this);
            outbound.close();
            try { socket.close(); } catch (Exception ignored) {}
        }
    }
}
