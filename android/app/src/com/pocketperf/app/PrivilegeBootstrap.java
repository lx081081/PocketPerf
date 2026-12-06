// SPDX-License-Identifier: GPL-3.0-only
package com.pocketperf.app;

import android.content.Context;
import android.os.IBinder;
import android.os.Parcel;

import com.pocketperf.protocol.Models;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Multi-channel privilege bootstrapper that starts the persistent PocketPerf app_process daemon ONCE.
 * Supports:
 *   1. Already-running daemon (e.g. launched via USB ADB or previous session)
 *   2. Fit 8E built-in /product/bin/xsu (strict short script command to stay well within xsud packet limits)
 *   3. Odin 3 built-in PServerBinder (<= 240B Binder IPC command)
 *   4. Standard Root su (Magisk / KernelSU / APatch)
 */
public final class PrivilegeBootstrap {

    private static final String XSU_PATH = "/product/bin/xsu";
    private static final String[] SU_CANDIDATES = new String[] {
            "/system/bin/su",
            "/sbin/su",
            "/su/bin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su",
            "/system/xbin/su"
    };

    public static final class LaunchResult {
        public final boolean ok;
        public final String channel;
        public final String message;

        LaunchResult(boolean ok, String channel, String message) {
            this.ok = ok;
            this.channel = channel;
            this.message = message;
        }
    }

    private PrivilegeBootstrap() {}

    public static boolean isDaemonReachable(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 350);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    public static LaunchResult ensureDaemonRunning(Context ctx, boolean forceRestart) {
        if (!forceRestart && isDaemonReachable(Models.DEFAULT_PORT)) {
            return new LaunchResult(true, "running", "守护引擎已就绪");
        }

        String apkPath = ctx.getApplicationInfo().sourceDir;
        File dir = ctx.createDeviceProtectedStorageContext().getFilesDir();
        if (!dir.exists()) dir.mkdirs();

        // Write ultra-compact launcher script so xsu and PServer both invoke `sh <path>` (< 90 bytes!)
        File launcher = new File(dir, "pp_launch.sh");
        String script = "#!/system/bin/sh\n"
                + "DATA=/data/local/tmp/pocketperf\n"
                + "mkdir -p \"$DATA\"\n"
                + "if [ -f \"$DATA/daemon.pid\" ]; then\n"
                + "  OLD=$(cat \"$DATA/daemon.pid\" 2>/dev/null)\n"
                + "  [ -n \"$OLD\" ] && kill \"$OLD\" 2>/dev/null\n"
                + "fi\n"
                + "for p in $(ps -ef 2>/dev/null | grep 'com.pocketperf.daemon.DaemonMain' | grep -v grep | awk '{print $2}'); do\n"
                + "  kill \"$p\" 2>/dev/null\n"
                + "done\n"
                + "sleep 0.35\n"
                + "CLASSPATH=" + apkPath + " nohup /system/bin/app_process /system/bin "
                + "com.pocketperf.daemon.DaemonMain --port " + Models.DEFAULT_PORT
                + " --data-dir \"$DATA\" --backend \"$1\" >\"$DATA/daemon.log\" 2>&1 &\n"
                + "echo LAUNCHED\n";

        try (FileOutputStream fos = new FileOutputStream(launcher, false)) {
            fos.write(script.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new LaunchResult(false, "none", "无法写入启动脚本: " + e.getMessage());
        }
        launcher.setReadable(true, false);
        launcher.setExecutable(true, false);

        String path = launcher.getAbsolutePath();

        // 1. Try Fit 8E /product/bin/xsu
        File xsu = new File(XSU_PATH);
        if (xsu.exists() && xsu.canExecute()) {
            if (runBinaryCommand(XSU_PATH, "sh " + path + " xsu", 4500)) {
                if (waitForDaemon(3500)) {
                    return new LaunchResult(true, "xsu", "Fit 8E xsu 硬件通道就绪");
                }
            }
        }

        // 2. Try AYN Odin 3 PServerBinder (<= 240B command)
        IBinder pserver = getPServerBinder();
        if (pserver != null) {
            if (runPServerShort(pserver, "sh " + path + " pserver")) {
                if (waitForDaemon(3500)) {
                    return new LaunchResult(true, "pserver", "Odin 3 PServer 硬件通道就绪");
                }
            }
        }

        // 3. Try standard Root su
        for (String suPath : SU_CANDIDATES) {
            File f = new File(suPath);
            if (f.exists() && f.canExecute()) {
                if (runBinaryCommand(suPath, "sh " + path + " su", 4500)) {
                    if (waitForDaemon(3500)) {
                        return new LaunchResult(true, "su", "Root (su) 硬件通道就绪");
                    }
                }
            }
        }

        // Check once more if already up via ADB
        if (isDaemonReachable(Models.DEFAULT_PORT)) {
            return new LaunchResult(true, "adb", "已连接 ADB 守护引擎");
        }

        return new LaunchResult(false, "none",
                "未获取到本机性能控制权限（免 Root 通道或 Root）。\n也可以插上 USB 线，用电脑端 PocketPerf 直接连接使用。");
    }

    private static boolean waitForDaemon(long maxWaitMs) {
        long deadline = System.currentTimeMillis() + maxWaitMs;
        while (System.currentTimeMillis() < deadline) {
            if (isDaemonReachable(Models.DEFAULT_PORT)) return true;
            try { Thread.sleep(200); } catch (InterruptedException ignored) { break; }
        }
        return false;
    }

    private static boolean runBinaryCommand(String binary, String cmd, long timeoutMs) {
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(binary, "-c", cmd);
            pb.redirectErrorStream(true);
            proc = pb.start();
            try { proc.getOutputStream().close(); } catch (Throwable ignored) {}
            InputStream in = proc.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            Thread t = new Thread(() -> {
                byte[] chunk = new byte[1024];
                int n;
                try {
                    while ((n = in.read(chunk)) != -1) buf.write(chunk, 0, n);
                } catch (Throwable ignored) {}
            });
            t.start();
            boolean done = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!done) {
                proc.destroyForcibly();
                return false;
            }
            t.join(300);
            String out = buf.toString(StandardCharsets.UTF_8.name());
            return proc.exitValue() == 0 || out.contains("LAUNCHED");
        } catch (Throwable ignored) {
            if (proc != null) proc.destroyForcibly();
            return false;
        }
    }

    private static IBinder getPServerBinder() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method getService = sm.getDeclaredMethod("getService", String.class);
            Object obj = getService.invoke(null, "PServerBinder");
            return (obj instanceof IBinder) ? (IBinder) obj : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean runPServerShort(IBinder binder, String cmd) {
        byte[] utf8 = cmd.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > 240) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeStringArray(new String[] { cmd, "1" });
            return binder.transact(0, data, reply, 0);
        } catch (Throwable ignored) {
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
