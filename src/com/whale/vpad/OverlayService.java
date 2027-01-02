package com.whale.vpad;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.Gravity;
import android.view.Surface;
import android.view.WindowManager;

import java.util.ArrayList;

/**
 * 悬浮层服务。职责只有三件：
 *   1. 判断此刻该不该显示控件（游戏在前台 + 横屏 + 虚拟手柄就绪 + 不在编辑页）；
 *   2. 该显示时给每个控件建一个恰好包住它的小悬浮窗，不该显示时全部撤掉；
 *   3. 把核心推上来的原始触点帧交给 {@link PadEngine}，并管理核心进程的启停。
 *
 * 每控件一个小窗而不是一个全屏窗：控件以外的屏幕没有任何遮挡，游戏自己的按钮照常原生触控。
 */
public class OverlayService extends Service implements SharedPreferences.OnSharedPreferenceChangeListener {
    public static final String ACTION_STOP = "com.whale.vpad.ACTION_STOP";

    /** 狂野飙车9 各渠道包名：国服（灵犀）/ 国际服（Gameloft）。 */
    public static final String[] GAME_PKGS = {
            "com.aligames.kuang.kybc.tap",
            "com.gameloft.android.ANMP.GloftA9HM",
    };

    public static boolean isGamePkg(String pkg) {
        if (pkg == null) return false;
        for (String p : GAME_PKGS) if (p.equals(pkg)) return true;
        return false;
    }

    /** 服务实例（主界面用来看运行状态）。 */
    public static volatile OverlayService inst = null;
    /** 布局页是否在前台（由 SettingsActivity 置位；此时不显示游戏控件）。 */
    public static volatile boolean editorVisible = false;
    /** 布局页里弹了对话框（曲线编辑）时临时隐藏，避免控件挡住对话框。 */
    public static volatile boolean dialogOpen = false;

    private static final long POLL_MS = 400;          // 状态巡检周期
    private static final long CORE_GRACE_MS = 25000;  // 游戏离开前台后，虚拟手柄再留 25 秒

    private WindowManager wm;
    /** 实际用于挂控件小窗的 WindowManager（无障碍模式下是 VpadA11yService 的）。 */
    private WindowManager keyWm;
    private PowerManager power;
    private UsageStatsManager usm;
    private Vibrator vibrator;

    private final Handler h = new Handler(Looper.getMainLooper());
    private HandlerThread inputThread;
    private Handler inputH;

    private final ArrayList<ControlView> keys = new ArrayList<>();
    private volatile PadEngine engine;

    private boolean built = false;
    private boolean destroyed = false;
    private long a11yKickAt = 0;
    /** 建窗时屏幕的旋转方向；横屏 90↔270 翻转后坐标轴方向会反过来，必须跟着重建引擎。 */
    private int builtRot = -1;

    // 显示条件防抖：连续 2 次巡检一致才真正切换，避免切页/旋转的瞬间反复建窗造成闪烁
    private boolean showTarget = false;
    private int showCount = 0;

    // 核心生命周期
    private boolean coreWanted = false;
    private long gameAbsentAt = 0;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (destroyed) return;
            try { tick(); } catch (Throwable t) { /* 单次巡检异常不许打断循环 */ }
            h.postDelayed(this, POLL_MS);
        }
    };

    // ------------------------------------------------------------ 生命周期

    @Override public void onCreate() {
        super.onCreate();
        inst = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        power = (PowerManager) getSystemService(POWER_SERVICE);
        usm = (UsageStatsManager) getSystemService(USAGE_STATS_SERVICE);
        vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        Prefs.sp(this).registerOnSharedPreferenceChangeListener(this);

        inputThread = new HandlerThread("vpad-input", Process.THREAD_PRIORITY_URGENT_DISPLAY);
        inputThread.start();
        inputH = new Handler(inputThread.getLooper());

        PadLink.setTouchListener(new PadLink.TouchListener() {
            @Override public void onFrame(final int[] ids, final float[] u, final float[] v) {
                inputH.post(new Runnable() {
                    @Override public void run() {
                        PadEngine e = engine;
                        if (e != null) e.onFrame(ids, u, v);
                    }
                });
            }
        });
        PadLink.start(this);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            Prefs.setShouldRun(this, false);
            PadLink.stop();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        Prefs.setShouldRun(this, true);
        startForeground();
        // 无障碍服务没开时尝试用 root 补开（控件用无障碍悬浮窗，不被系统当成第三方小窗）
        Core.ensureA11yEnabled(this);
        h.removeCallbacks(poll);
        h.post(poll);
        return START_STICKY;
    }

    @Override public void onDestroy() {
        destroyed = true;
        h.removeCallbacks(poll);
        if (inst == this) inst = null;
        try { Prefs.sp(this).unregisterOnSharedPreferenceChangeListener(this); } catch (Exception ignored) { }
        destroyOverlay();
        if (!Prefs.shouldRun(this)) PadLink.stop();
        PadLink.setTouchListener(null);
        if (inputThread != null) {
            try { inputThread.quitSafely(); } catch (Throwable ignored) { }
            inputThread = null;
            inputH = null;
        }
        super.onDestroy();
    }

    private void startForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        String ch = "vpad";
        if (nm.getNotificationChannel(ch) == null) {
            nm.createNotificationChannel(new NotificationChannel(ch, "悬浮手柄", NotificationManager.IMPORTANCE_LOW));
        }
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent piOpen = PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, OverlayService.class).setAction(ACTION_STOP);
        PendingIntent piStop = PendingIntent.getService(this, 2, stop, PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, ch)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("A9摇杆 · 运行中")
                .setContentText("狂野飙车9 横屏时自动显示按键")
                .setContentIntent(piOpen)
                .addAction(new Notification.Action.Builder(null, "停止", piStop).build())
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(101, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(101, n);
        }
    }

    // ------------------------------------------------------------ 状态巡检

    private void tick() {
        boolean interactive = power == null || power.isInteractive();
        boolean landscape = isLandscape();
        String fg = interactive ? queryForeground() : null;
        boolean gameFg = interactive && isGamePkg(fg);
        boolean coreUp = PadLink.isConnected() && PadLink.isUhidOk();

        // 核心生命周期：游戏在前台就保证虚拟手柄在跑；离开后给 25 秒宽限期再收
        if (gameFg) {
            gameAbsentAt = 0;
            if (!coreWanted) {
                PadLink.start(this);
                coreWanted = true;
            }
            if (!coreUp) Core.ensureStarted(this);
        } else if (coreWanted || PadLink.isConnected()) {
            if (gameAbsentAt == 0) gameAbsentAt = SystemClock.uptimeMillis();
            if (SystemClock.uptimeMillis() - gameAbsentAt > CORE_GRACE_MS) {
                PadLink.stop();
                coreWanted = false;
                gameAbsentAt = 0;
            }
        }

        // 控件只在「游戏前台 + 横屏 + 手柄就绪 + 无障碍悬浮窗可用 + 不在编辑」时出现。
        // 手柄没就绪时不显示：显示了也按不出东西，还挡住游戏自己的触控。
        // 无障碍没绑定时不显示也不回落普通悬浮窗（会白雾），同时低频尝试把它拉回来。
        boolean a11yUp = VpadA11yService.inst != null;
        if (!a11yUp) {
            // 不限前台：系统可能把无障碍服务标成 Crashed（开关还显示开着但不再绑定），
            // 先删后加重写启用列表是唯一能清掉该标记并让它重新绑定的办法，要一直试到回来。
            long now = SystemClock.uptimeMillis();
            if (now - a11yKickAt > 8000) { a11yKickAt = now; kickA11y(); }
        }
        boolean show = gameFg && landscape && coreUp && a11yUp && !editorVisible && !dialogOpen;

        if (show != showTarget) {
            showTarget = show;
            showCount = 1;
        } else {
            showCount++;
        }
        if (showCount < 2) return;

        if (showTarget) {
            if (!built) buildOverlay();
            else if (builtRot != currentRotation()) {   // 手机横过来了另一头：坐标轴反向，重建
                destroyOverlay();
                buildOverlay();
            }
        } else if (built) {
            destroyOverlay();
        }
    }

    private int currentRotation() {
        try {
            return ((WindowManager) getSystemService(WINDOW_SERVICE)).getDefaultDisplay().getRotation();
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * 物理触摸屏原始坐标 → 屏幕坐标的映射编号（见 PadEngine.map），按当前屏幕旋转方向取：
     *   ROTATION_90  (rotation=1): x=v, y=1-u   —— 实测本机：手指按屏幕(1230,545) 时 raw=(701,4954)
     *   ROTATION_270 (rotation=3): x=1-v, y=u
     * 竖屏/异常旋转时退回存档值。
     */
    private int hypForRotation(int rot) {
        if (rot == Surface.ROTATION_90) return 1;
        if (rot == Surface.ROTATION_270) return 2;
        return Prefs.touchHyp(this);
    }

    /**
     * 无障碍服务没绑上时的补救：没在启用列表就补启用；在列表里但没绑定（被系统解绑/竞态）
     * 就把列表重写一遍（先删后加）触发系统重新绑定。游戏前台且缺无障碍时每 8 秒最多一次。
     */
    private void kickA11y() {
        try {
            String cur = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            String me = VpadA11yService.selfName();
            boolean listed = false;
            StringBuilder without = new StringBuilder();
            if (cur != null) {
                for (String s : cur.split(":")) {
                    String t = s.trim();
                    if (t.isEmpty()) continue;
                    if (VpadA11yService.isSelf(t)) { listed = true; continue; }
                    if (without.length() > 0) without.append(':');
                    without.append(t);
                }
            }
            if (!listed) {
                Core.ensureA11yEnabled(this);
                return;
            }
            String w = without.toString();
            String with = w.isEmpty() ? me : w + ":" + me;
            Core.execRoot("settings put secure enabled_accessibility_services " + q(w)
                    + "; sleep 1; settings put secure enabled_accessibility_services " + q(with));
        } catch (Throwable ignored) { }
    }

    private static String q(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private boolean isLandscape() {
        if (Build.VERSION.SDK_INT >= 30) {
            Rect r = wm.getMaximumWindowMetrics().getBounds();
            return r.width() > r.height();
        }
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        return m.widthPixels > m.heightPixels;
    }

    private int[] screenSize() {
        if (Build.VERSION.SDK_INT >= 30) {
            Rect r = wm.getMaximumWindowMetrics().getBounds();
            return new int[]{r.width(), r.height()};
        }
        int[] wh = new int[2];
        android.util.DisplayMetrics m = new android.util.DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        wh[0] = m.widthPixels;
        wh[1] = m.heightPixels;
        return wh;
    }

    // ------------------------------------------------------------ 前台应用

    private String fgCache = null;

    /**
     * 最近回到前台的应用包名。10 秒内没有新事件就沿用上次结果（长时间停在游戏里不会误判），
     * 进程刚被拉起（缓存为空）时逐步放宽时间窗兜底找最近一次 RESUMED。
     */
    private String queryForeground() {
        if (usm == null) return null;
        long now = System.currentTimeMillis();
        try {
            String last = lastResumed(now - 10000, now);
            if (last == null) last = fgCache;
            if (last == null) {
                long[] spans = {60000, 600000, 3600000, 86400000};
                for (long span : spans) {
                    last = lastResumed(now - span, now);
                    if (last != null) break;
                }
            }
            if (last != null) fgCache = last;
            return fgCache;
        } catch (Throwable t) {
            return fgCache;
        }
    }

    private String lastResumed(long from, long to) {
        UsageEvents ev = usm.queryEvents(from, to);
        if (ev == null) return null;
        UsageEvents.Event e = new UsageEvents.Event();
        String last = null;
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e);
            int t = e.getEventType();
            if (t == UsageEvents.Event.ACTIVITY_RESUMED || t == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                last = e.getPackageName();
            }
        }
        return last;
    }

    // ------------------------------------------------------------ 控件窗口

    private void buildOverlay() {
        removeViews();

        // 控件只允许用无障碍悬浮窗：普通悬浮窗（TYPE_APPLICATION_OVERLAY）在 ColorOS 上会被
        // 当成第三方小窗，触发画质特性切换，游戏画面整体泛白。无障碍服务没绑定就干脆不建窗
        // （tick 里会尝试把它拉起来），绝不回落到普通悬浮窗。
        VpadA11yService a11y = VpadA11yService.inst;
        if (a11y == null) return;
        WindowManager useWm;
        try {
            useWm = (WindowManager) a11y.getSystemService(WINDOW_SERVICE);
        } catch (Throwable t) {
            useWm = null;
        }
        if (useWm == null) return;
        int winType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        keyWm = useWm;

        int[] sz = screenSize();
        boolean hidden = Prefs.hudHidden(this);
        float density = getResources().getDisplayMetrics().density;
        int pad = Math.round(8f * density);

        PadEngine.Output out = new PadEngine.Output() {
            @Override public void button(int bit, boolean down) { PadLink.sendButton(bit, down); }
            @Override public void axis(int id, float x, float y) { PadLink.sendAxis(id, x, y); }
            @Override public void toggleHud() {
                Prefs.setHudHidden(OverlayService.this, !Prefs.hudHidden(OverlayService.this));
            }
            @Override public void buzz() { vibrate(); }
        };
        int rot = currentRotation();
        builtRot = rot;
        PadEngine e = new PadEngine(out, inputH, Prefs.curve(this), Prefs.deadzone(this),
                sz[0], sz[1], hypForRotation(rot));

        for (String id : Control.ALL) {
            if (hidden && !Control.TOGGLE.equals(id)) continue;
            int kind = Control.kindOf(id);
            int size = Prefs.sizePx(this, id);
            int win = size + pad * 2;
            int cx = Math.round(Prefs.posX(this, id) * sz[0]);
            int cy = Math.round(Prefs.posY(this, id) * sz[1]);

            ControlView v = new ControlView(this, kind, hidden);
            v.setAlpha(Prefs.alpha(this, id));
            // 命中/绘制半径 = 窗口半宽减去绘制留边（与 ControlView.radius() 一致）
            int r = Math.max(1, Math.round(win / 2f - ControlView.edgePad(this)));

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    win, win, winType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_SPLIT_TOUCH
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = cx - win / 2;
            lp.y = cy - win / 2;
            try {
                useWm.addView(v, lp);
                keys.add(v);
                e.add(new PadEngine.Item(id, kind, cx, cy, r, v));   // 窗真的挂上了才接入引擎
            } catch (Exception ignored) { /* 加不进去就跳过这个控件 */ }
        }

        if (keys.isEmpty()) {
            built = false;
            return;
        }
        engine = e;
        built = true;
        PadLink.setTouchStream(true);   // 悬停触发的数据来源
    }

    /** 撤掉所有控件小窗，并把引擎里按着的键/轴全部放开。 */
    private void destroyOverlay() {
        PadEngine e = engine;
        engine = null;
        PadLink.setTouchStream(false);
        if (e != null) e.kill();
        if (built) PadLink.sendReset();
        removeViews();
        built = false;
    }

    /** 布局页出现时立即收起游戏控件（不等下一次巡检）。 */
    public void collapseNow() {
        h.post(new Runnable() {
            @Override public void run() {
                showTarget = false;
                showCount = 0;
                if (built) destroyOverlay();
            }
        });
    }

    private void removeViews() {
        if (!keys.isEmpty()) {
            WindowManager rm = keyWm != null ? keyWm : wm;
            for (ControlView v : keys) {
                try { rm.removeView(v); } catch (Exception ignored) { }
            }
            keys.clear();
        }
        keyWm = null;
    }

    private void vibrate() {
        try {
            if (vibrator == null || !vibrator.hasVibrator()) return;
            vibrator.vibrate(VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------ 配置变更 / 无障碍切换

    @Override public void onSharedPreferenceChanged(SharedPreferences sp, String key) {
        if (!built) return;
        if ("token".equals(key) || "should_run".equals(key) || "touch_hyp".equals(key)
                || "sel".equals(key) || "bar_x".equals(key) || "bar_y".equals(key)) return;
        // 位置/大小/透明度/显隐/曲线变了：整套小窗重建一次（只在改配置时发生，不会闪）
        h.post(new Runnable() {
            @Override public void run() {
                if (!built || destroyed) return;
                destroyOverlay();
                buildOverlay();
            }
        });
    }

    /** 无障碍服务开启/关闭时由 VpadA11yService 通知：换窗口类型重建。 */
    public void onA11yChanged() {
        h.post(new Runnable() {
            @Override public void run() {
                if (!built || destroyed) return;
                destroyOverlay();
                buildOverlay();
            }
        });
    }
}
