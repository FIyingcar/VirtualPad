package com.whale.vpad;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;

/**
 * 悬浮层服务：单个全屏窗口（PadOverlayView）承载全部控件，只在游戏前台显示。
 * 编辑（布局页）模式下不显示本服务窗口——编辑用的控件视图由 SettingsActivity
 * 挂在自己窗口内（全屏悬浮窗压在布局页上会把触摸全吞掉，穿透不可靠）。
 */
public class OverlayService extends Service implements SharedPreferences.OnSharedPreferenceChangeListener {
    public static final String ACTION_STOP = "com.whale.vpad.ACTION_STOP";
    /** 狂野飙车9 各渠道包名：国服（灵犀）与国际服（Gameloft）。 */
    public static final String[] GAME_PKGS = {
            "com.aligames.kuang.kybc.tap",                          // 国服
            "com.gameloft.android.ANMP.GloftA9HM",                  // 国际服 Asphalt 9: Legends
    };

    public static boolean isGamePkg(String pkg) {
        if (pkg == null) return false;
        for (String p : GAME_PKGS) if (p.equals(pkg)) return true;
        return false;
    }

    /** 按键布局页（SettingsActivity）是否在前台，同进程直接置位。 */
    public static volatile boolean settingsVisible = false;
    /** 布局页里弹出对话框时临时隐藏悬浮层，避免控件挡住对话框。 */
    public static volatile boolean dialogOpen = false;
    /** 服务实例，供主界面判断运行状态。 */
    public static volatile OverlayService inst = null;

    private static final long POLL_MS = 400;

    private WindowManager wm;
    private PowerManager power;
    private UsageStatsManager usm;
    private final java.util.ArrayList<View> keys = new java.util.ArrayList<>();
    private PadTouchController ctrl;
    private final Handler h = new Handler(Looper.getMainLooper());
    private boolean built = false;
    private boolean destroyed = false;
    // 显示状态防抖：连续 2 次轮询一致才切换，避免游戏切页/旋转瞬间反复销毁重建造成闪烁
    private boolean showTarget = false;
    private int showCount = 0;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (destroyed) return;
            try { tick(); } catch (Throwable t) { /* ignore */ }
            h.postDelayed(this, POLL_MS);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        inst = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        power = (PowerManager) getSystemService(POWER_SERVICE);
        usm = (UsageStatsManager) getSystemService(USAGE_STATS_SERVICE);
        Prefs.sp(this).registerOnSharedPreferenceChangeListener(this);
        Injector.setTouchListener(new Injector.TouchListener() {
            @Override public void onFingers(final int[] ids, final float[] u, final float[] v) {
                h.post(new Runnable() {
                    @Override public void run() {
                        PadTouchController c = ctrl;
                        if (c != null) c.onFingers(ids, u, v);
                    }
                });
            }
        });
        Injector.start(this);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            Prefs.setShouldRun(this, false);
            Injector.stop();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        Prefs.setShouldRun(this, true);
        startFg();
        scheduleJob();
        h.removeCallbacks(poll);
        h.post(poll);
        return START_STICKY;
    }

    private void startFg() {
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

    private void scheduleJob() {
        try {
            JobScheduler js = (JobScheduler) getSystemService(JOB_SCHEDULER_SERVICE);
            JobInfo job = new JobInfo.Builder(7001, new ComponentName(this, KeepAliveJobService.class))
                    .setPeriodic(15 * 60 * 1000L)
                    .build();
            js.schedule(job);
        } catch (Exception e) { /* ignore */ }
    }

    // ------------------------------------------------------------ 显示条件判断

    private boolean coreWanted = false;
    /** 游戏离开前台后的宽限期计时（防止瞬时前台切换反复拆建虚拟手柄）。 */
    private long gameAbsentAt = 0;
    private static final long CORE_GRACE_MS = 25000;

    private void tick() {
        boolean interactive = power != null && power.isInteractive();
        boolean landscape = isLandscape();
        String fg = interactive ? queryForeground() : null;
        boolean gameFg = interactive && isGamePkg(fg);

        // 核心生命周期：游戏在前台就确保虚拟手柄在跑；离开后给 25 秒宽限期。
        // 之前是「不在游戏前台就立刻拆掉手柄」——切个通知/弹窗/焦点瞬间变化就拆一次，
        // 回来又重新建，游戏里表现为手柄一会儿好使一会儿抽风。
        if (gameFg) {
            gameAbsentAt = 0;
            if (!coreWanted) {
                Injector.start(this);
                coreWanted = true;
            }
            if (!Injector.isConnected() || !Injector.isUhidOk()) Core.ensureStarted(this);
        } else if (coreWanted || Injector.isConnected()) {
            if (gameAbsentAt == 0) gameAbsentAt = android.os.SystemClock.uptimeMillis();
            if (android.os.SystemClock.uptimeMillis() - gameAbsentAt > CORE_GRACE_MS) {
                Injector.stop();
                coreWanted = false;
                gameAbsentAt = 0;
            }
        }

        // 悬浮层只在核心就绪（已连接且手柄创建成功）时显示：
        // 核心没就绪时若还挂着全屏窗，触摸会被吞掉又发不出去，游戏自己的按钮全“死”；
        // 隐藏后游戏回到原生触控，核心恢复后悬浮层自动回来。
        boolean coreUp = Injector.isConnected() && Injector.isUhidOk();
        boolean show = gameFg && landscape && coreUp && !dialogOpen;

        // 防抖：连续 2 次轮询状态一致才真正切换，避免游戏切页/旋转瞬间闪烁
        if (show != showTarget) {
            showTarget = show;
            showCount = 1;
        } else {
            showCount++;
        }
        if (showCount < 2) return;
        boolean target = showTarget;

        if (target) {
            if (!built) buildAll();
        } else if (built) {
            removeAll();
            built = false;
        }
    }

    private String fgCache = null;

    /** 取最近一次「回到前台」事件的包名；60 秒内没有新事件则沿用上次结果（避免长时间停留时误判）。 */
    private String queryForeground() {
        if (usm == null) return null;
        long now = System.currentTimeMillis();
        try {
            UsageEvents ev = usm.queryEvents(now - 60000, now);
            if (ev != null) {
                UsageEvents.Event e = new UsageEvents.Event();
                String last = null;
                while (ev.hasNextEvent()) {
                    ev.getNextEvent(e);
                    int t = e.getEventType();
                    if (t == UsageEvents.Event.ACTIVITY_RESUMED || t == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                        last = e.getPackageName();
                    }
                }
                if (last != null) { fgCache = last; return fgCache; }
            }
            if (fgCache == null) {
                // 进程刚被拉起（例如被系统清掉后由看门狗拉回）：60 秒内没有 RESUMED 事件，
                // 但游戏可能早就在前台了——逐步放宽窗口找最近的 RESUMED 兜底，否则永远判不出游戏前台
                long[] spans = {600000, 3600000, 86400000};
                for (long span : spans) {
                    UsageEvents ev2 = usm.queryEvents(now - span, now);
                    if (ev2 == null) continue;
                    UsageEvents.Event e2 = new UsageEvents.Event();
                    String last2 = null;
                    while (ev2.hasNextEvent()) {
                        ev2.getNextEvent(e2);
                        int t = e2.getEventType();
                        if (t == UsageEvents.Event.ACTIVITY_RESUMED || t == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                            last2 = e2.getPackageName();
                        }
                    }
                    if (last2 != null) { fgCache = last2; return fgCache; }
                }
            }
            return fgCache;
        } catch (Throwable t) {
            return fgCache;
        }
    }

    private boolean isLandscape() {
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Rect r = wm.getMaximumWindowMetrics().getBounds();
            return r.width() > r.height();
        }
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        return m.widthPixels > m.heightPixels;
    }

    // ------------------------------------------------------------ 每个控件一个独立小窗

    private int[] screenSize() {
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Rect r = wm.getMaximumWindowMetrics().getBounds();
            return new int[]{r.width(), r.height()};
        }
        int[] wh = new int[2];
        android.util.DisplayMetrics m = new android.util.DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        wh[0] = m.widthPixels;
        wh[1] = m.heightPixels;
        return wh;
    }

    private void buildAll() {
        removeAll();
        if (!Settings.canDrawOverlays(this)) return;
        boolean hidden = Prefs.hudHidden(this);
        int[] sz = screenSize();
        final PadTouchController.Sink sink = new PadTouchController.Sink() {
            @Override public void button(int bit, boolean down) { Injector.sendButton(bit, down); }
            @Override public void axis(int id, float x, float y) { Injector.sendAxis(id, x, y); }
            @Override public void toggleHud() {
                Prefs.setHudHidden(OverlayService.this, !Prefs.hudHidden(OverlayService.this));
            }
            @Override public void buzz() {
                try {
                    if (!keys.isEmpty()) {
                        keys.get(0).performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                    }
                } catch (Throwable t) { /* ignore */ }
            }
        };
        ctrl = new PadTouchController(sink, Prefs.curve(this), Prefs.deadzone(this), sz[0], sz[1]);
        for (String id : Prefs.CONTROLS) {
            if (hidden || !Prefs.enabled(this, id)) continue;
            addKey(id, sz, hidden);
        }
        addKey(Prefs.ID_TOGGLE, sz, hidden);   // 眼睛始终显示
        built = true;
        Injector.setTouchStream(true);         // 开启核心原始触摸流推送（悬停触发的数据来源）
    }

    /** 给单个控件建一个恰好包住它的小悬浮窗：只做显示与拦截触摸，输入逻辑由原始触摸流驱动。 */
    private void addKey(String id, int[] sz, boolean hidden) {
        int kind;
        if (Prefs.ID_STEER.equals(id)) kind = PadKeyView.KIND_STEER;
        else if (Prefs.ID_NITRO.equals(id)) kind = PadKeyView.KIND_NITRO;
        else if (Prefs.ID_DRIFT.equals(id)) kind = PadKeyView.KIND_DRIFT;
        else if (Prefs.ID_EMO.equals(id)) kind = PadKeyView.KIND_EMO;
        else kind = PadKeyView.KIND_TOGGLE;

        int size = Prefs.sizePx(this, id);
        float density = getResources().getDisplayMetrics().density;
        int pad = Math.round(8f * density);
        int win = size + pad * 2;
        int cx = Math.round(Prefs.posX(this, id) * sz[0]);
        int cy = Math.round(Prefs.posY(this, id) * sz[1]);

        final PadKeyView v = new PadKeyView(this);
        v.kind = kind;
        v.hudHidden = hidden;
        v.screenCx = cx;
        v.screenCy = cy;
        v.setAlpha(Prefs.alpha(this, id));
        v.probe = new PadKeyView.TouchProbe() {
            @Override public void onProbe(int action, float sx, float sy) {
                PadTouchController c = ctrl;
                if (c != null) c.onProbe(action, sx, sy);
            }
        };
        // 命中/绘制半径：窗口半宽减去绘制留边（与 PadKeyView.radius() 一致）
        int drawnR = Math.max(1, Math.round(win / 2f - 6f * density));
        PadTouchController.Item it = new PadTouchController.Item();
        it.id = id;
        it.kind = kind;
        it.cx = cx;
        it.cy = cy;
        it.r = drawnR;
        it.view = v;
        if (ctrl != null) ctrl.addItem(it);
        v.setVisual(false, 0f, 0f, hidden);

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                win, win,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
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
            wm.addView(v, lp);
            keys.add(v);
        } catch (Exception e) { /* ignore */ }
    }

    private void removeAll() {
        if (ctrl != null) {
            ctrl.reset();
            ctrl = null;
        }
        Injector.setTouchStream(false);
        if (!keys.isEmpty()) {
            Injector.sendReset();   // 窗口移除时复位所有按键/摇杆状态
            for (View v : keys) {
                try { wm.removeView(v); } catch (Exception e) { /* ignore */ }
            }
            keys.clear();
        }
        built = false;
    }

    // ------------------------------------------------------------ 参数变更 / 旋转

    private void applyPrefs() {
        if (!built) return;
        // 位置/大小/透明度/显隐变了就重建小窗（只在改配置时发生，不随触摸重建，不会闪）
        removeAll();
        buildAll();
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences sp, String key) {
        if (!built) return;
        if ("token".equals(key) || "should_run".equals(key)) return;
        h.post(new Runnable() {
            @Override public void run() { applyPrefs(); }
        });
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // 旋转会让小窗位置失效；tick 的显示条件（横屏+游戏前台）变化时会自动重建全部小窗
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        if (Prefs.shouldRun(this)) KeepAliveJobService.scheduleNow(this);
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        destroyed = true;
        h.removeCallbacks(poll);
        if (inst == this) inst = null;
        built = false;
        try { Prefs.sp(this).unregisterOnSharedPreferenceChangeListener(this); } catch (Exception e) { /* ignore */ }
        removeAll();
        if (!Prefs.shouldRun(this)) Injector.stop();
        super.onDestroy();
    }

    private void toast(String s) {
        Toast.makeText(getApplicationContext(), s, Toast.LENGTH_SHORT).show();
    }
}
