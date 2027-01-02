package com.whale.vpad;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Method;

import rikka.shizuku.Shizuku;

/** 通过 Shizuku 以 shell/root 身份拉起核心服务进程（PadServer）。 */
public final class Core {
    private Core() {}

    private static final String TAG = "vpad";
    private static Process proc;
    private static long lastTry = 0;

    public static synchronized void start(Context c) {
        lastTry = 0;
        ensureStarted(c);
    }

    /** 核心服务未连接（或虚拟设备未创建成功）时尝试拉起（6 秒内不重复尝试）。 */
    public static synchronized void ensureStarted(Context c) {
        if (PadLink.isConnected() && PadLink.isUhidOk()) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastTry < 6000) return;
        lastTry = now;
        try {
            if (Shizuku.pingBinder()) {
                if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return;
                launch(c);
                return;
            }
        } catch (Throwable t) {
            Log.w(TAG, "core ensureStarted(shizuku): " + t);
        }
        // Shizuku 不可用（未安装 / 未启动）时兜底：直接经 su 拉起，适合已 root 且给本应用授过权的机器
        tryDirectSu(c);
    }

    private static void tryDirectSu(Context c) {
        try {
            String apk = c.getApplicationInfo().sourceDir;
            int uid = android.os.Process.myUid();
            String cmdStr = "CLASSPATH=" + apk + " /system/bin/app_process /system/bin "
                    + "com.whale.vpad.PadServer " + uid + " " + PadLink.authToken(c) + " "
                    + PadLink.PORT + " >/data/local/tmp/vpad.log 2>&1";
            proc = Runtime.getRuntime().exec(new String[]{"su", "-c", cmdStr});
            Log.i(TAG, "core launched via direct su");
        } catch (Throwable t) {
            Log.w(TAG, "core direct su: " + t);
        }
    }

    private static void launch(Context c) throws Exception {        String apk = c.getApplicationInfo().sourceDir;
        int uid = android.os.Process.myUid();
        String bin = "/system/bin/app_process /system/bin com.whale.vpad.PadServer "
                + uid + " " + PadLink.authToken(c) + " " + PadLink.PORT;
        int sUid = -1;
        try { sUid = Shizuku.getUid(); } catch (Throwable t) { /* ignore */ }
        String[] cmd;
        if (sUid == 0) {
            // Shizuku 以 root 运行：直接以 root 起（保持前台，进程随 Shizuku 远程进程存活）
            cmd = new String[]{"/system/bin/sh", "-c",
                    "CLASSPATH=" + apk + " " + bin + " >/data/local/tmp/vpad.log 2>&1"};
        } else {
            // Shizuku 以 shell 运行：经 su 提权
            cmd = new String[]{"/system/bin/sh", "-c",
                    "exec /system/bin/su -c \"CLASSPATH=" + apk + " " + bin + "\""};
        }
        Method m = Shizuku.class.getDeclaredMethod("newProcess",
                String[].class, String[].class, String.class);
        m.setAccessible(true);
        proc = (Process) m.invoke(null, cmd, null, "/");
        Log.i(TAG, "core launched via shizuku(uid=" + sUid + ")");
    }

    // ------------------------------------------------------------ root 命令 / 自动开启无障碍

    private static String shq(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /** 以 root 执行一条 shell 命令（Shizuku 不可用时回落 su），后台线程执行、不阻塞调用方。 */
    public static void execRoot(final String cmd) {
        new Thread(new Runnable() {
            @Override public void run() {
                Process p = null;
                try {
                    if (Shizuku.pingBinder()
                            && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                        int sUid = -1;
                        try { sUid = Shizuku.getUid(); } catch (Throwable t) { /* ignore */ }
                        String[] args = sUid == 0
                                ? new String[]{"/system/bin/sh", "-c", cmd}
                                : new String[]{"/system/bin/sh", "-c", "exec /system/bin/su -c " + shq(cmd)};
                        Method m = Shizuku.class.getDeclaredMethod("newProcess",
                                String[].class, String[].class, String.class);
                        m.setAccessible(true);
                        p = (Process) m.invoke(null, args, null, "/");
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "execRoot(shizuku): " + t);
                }
                if (p == null) {
                    try {
                        p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
                    } catch (Throwable t) {
                        Log.w(TAG, "execRoot(su): " + t);
                        return;
                    }
                }
                try {
                    java.io.InputStream in = p.getInputStream();
                    byte[] buf = new byte[256];
                    while (in.read(buf) > 0) { /* drain */ }
                    p.waitFor();
                } catch (Throwable t) { /* ignore */ }
            }
        }, "vpad-exec").start();
    }

    /**
     * 无障碍服务没启用时用 root 把它加进「已启用的无障碍服务」。
     * 控件窗口只有是无障碍悬浮窗（TYPE_ACCESSIBILITY_OVERLAY）时才不会被 ColorOS 当成第三方小窗，
     * 从而避开导致游戏画面泛白的画质规则切换。无 root / 未授权时静默失败（主界面可手动开启）。
     *
     * @return true 表示本次已发起补加（异步生效），调用方可短暂等待服务绑定
     */
    public static boolean ensureA11yEnabled(final Context c) {
        final Context app = c.getApplicationContext();
        String enabled = null;
        try {
            enabled = android.provider.Settings.Secure.getString(
                    app.getContentResolver(),
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        } catch (Throwable t) { /* ignore */ }
        String me = app.getPackageName() + "/" + VpadA11yService.class.getName();
        if (enabled != null) {
            for (String s : enabled.split(":")) {
                if (s.trim().equalsIgnoreCase(me)) return false;
            }
        }
        final String next = (enabled == null || enabled.trim().isEmpty()) ? me : enabled.trim() + ":" + me;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    execRoot("settings put secure enabled_accessibility_services " + shq(next)
                            + " ; settings put secure accessibility_enabled 1");
                    Log.i(TAG, "a11y auto-enable requested");
                } catch (Throwable t) {
                    Log.w(TAG, "ensureA11yEnabled: " + t);
                }
            }
        }, "vpad-a11y").start();
        return true;
    }
}
