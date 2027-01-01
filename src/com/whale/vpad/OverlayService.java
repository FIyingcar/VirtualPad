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
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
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
    /** 实际用于添加/移除控件小窗的 WindowManager（无障碍模式下是 VpadA11yService 的）。 */
    private WindowManager keyWm;
    /** 当前是否用无障碍悬浮窗（TYPE_ACCESSIBILITY_OVERLAY）显示控件。 */
    private boolean a11yMode = false;
    private PowerManager power;
    private UsageStatsManager usm;
    private final java.util.ArrayList<View> keys = new java.util.ArrayList<>();
    private PadTouchController ctrl;
    private final Handler h = new Handler(Looper.getMainLooper());
    /** 触摸帧专用线程：不跟主线程（绘制/窗口事件）抢时间，避免主线程卡顿时按键“粘住” */
    private HandlerThread touchThread;
    private Handler touchH;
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
        touchThread = new HandlerThread("vpad-touch", Process.THREAD_PRIORITY_URGENT_DISPLAY);
        touchThread.start();
        touchH = new Handler(touchThread.getLooper());
        Injector.setTouchListener(new Injector.TouchListener() {
            @Override public void onFingers(final int[] ids, final float[] u, final float[] v) {
                touchH.post(new Runnable() {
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
        // 无障碍服务未启用时尝试用 root 自动补上（控件用无障碍悬浮窗，游戏画面不会泛白）
        if (Core.ensureA11yEnabled(this)) a11yAskedAt = android.os.SystemClock.uptimeMillis();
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
        boolean wantA11y = a11yWanted();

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
            if (!built) {
                // 无障碍服务已启用（或刚请求自动开启）但还没绑定完成时先等它，最多等 3 秒，
                // 避免先用普通悬浮窗建一遍再重建成无障碍悬浮窗——那一下会让 ColorOS 的
                // 画质规则来回切，画面闪一下白。
                long sinceAsk = a11yAskedAt > 0
                        ? android.os.SystemClock.uptimeMillis() - a11yAskedAt : Long.MAX_VALUE;
                boolean mayGetA11y = wantA11y || sinceAsk < 4000;
                if (mayGetA11y && VpadA11yService.inst == null) {
                    if (a11yWaitStart == 0) a11yWaitStart = android.os.SystemClock.uptimeMillis();
                    if (android.os.SystemClock.uptimeMillis() - a11yWaitStart < 3000) return;
                }
                a11yWaitStart = 0;
                buildAll();
            }
        } else if (built) {
            removeAll();
            built = false;
        }
    }

    private long a11yWaitStart = 0;
    private long a11yAskedAt = 0;

    /** 无障碍服务是否已在系统设置里启用（服务刚启动还没绑定时也能判断）。 */
    private boolean a11yWanted() {
        if (VpadA11yService.inst != null) return true;
        try {
            String enabled = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled != null) {
                String me = getPackageName() + "/" + VpadA11yService.class.getName();
                for (String s : enabled.split(":")) {
                    if (s.trim().equalsIgnoreCase(me)) return true;
                }
            }
        } catch (Throwable t) { /* ignore */ }
        return false;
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
                // 可能从触摸线程调用；震动反馈回主线程做
                h.post(new Runnable() {
                    @Override public void run() {
                        try {
                            if (!keys.isEmpty()) {
                                keys.get(0).performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                            }
                        } catch (Throwable t) { /* ignore */ }
                    }
                });
            }
            @Override public void persistHyp(int hyp) {
                Prefs.setTouchHyp(OverlayService.this, hyp);
            }
        };
        ctrl = new PadTouchController(sink, Prefs.curve(this), Prefs.deadzone(this), sz[0], sz[1],
                Math.max(0, Prefs.touchHyp(this)));
        if (touchH != null) ctrl.setHandler(touchH);
        WindowManager useWm = wm;
        int winType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        // 无障碍悬浮窗（与 Scene 监视器同类）不会被 ColorOS Osense 记为第三方悬浮小窗，
        // 避免系统据此切换显示面板特性导致游戏画面发白。未开启无障碍时回落到普通悬浮窗。
        if (VpadA11yService.inst != null) {
            try {
                WindowManager awm = (WindowManager) VpadA11yService.inst.getSystemService(WINDOW_SERVICE);
                if (awm != null) {
                    useWm = awm;
                    winType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
                }
            } catch (Throwable t) { /* 回落 */ }
        }
        keyWm = useWm;
        a11yMode = (useWm != wm);
        for (String id : Prefs.CONTROLS) {
            if (hidden || !Prefs.enabled(this, id)) continue;
            addKey(id, sz, hidden, useWm, winType);
        }
        addKey(Prefs.ID_TOGGLE, sz, hidden, useWm, winType);   // 眼睛始终显示
        built = true;
        Injector.setTouchStream(true);         // 开启核心原始触摸流推送（悬停触发的数据来源）
    }

    /** 无障碍服务开启/关闭时由 VpadA11yService 通知：重建控件小窗（换窗口类型）。 */
    public void onA11yChanged() {
        h.post(new Runnable() {
            @Override public void run() {
                if (!built) return;
                boolean wantA11y = VpadA11yService.inst != null;
                if (wantA11y == a11yMode) return;
                applyPrefs();
            }
        });
    }

    /** 给单个控件建一个恰好包住它的小悬浮窗：只做显示与拦截触摸，输入逻辑由原始触摸流驱动。 */
    private void addKey(String id, int[] sz, boolean hidden, WindowManager target, int winType) {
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
                winType,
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
            target.addView(v, lp);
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
            WindowManager rm = keyWm != null ? keyWm : wm;
            for (View v : keys) {
                try { rm.removeView(v); } catch (Exception e) { /* ignore */ }
            }
            keys.clear();
        }
        keyWm = null;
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
        // touch_hyp 是触摸方向校准的结果，由 PadTouchController 即时采用，不涉及窗口属性；
        // 若这里也重建窗口，校准一旦写一次就会整套窗口拆掉重建（摇杆“莫名重启”）。
        if ("touch_hyp".equals(key)) return;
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
        Injector.setTouchListener(null);
        if (touchThread != null) {
            try { touchThread.quitSafely(); } catch (Throwable t) { /* ignore */ }
            touchThread = null;
            touchH = null;
        }
        super.onDestroy();
    }

    private void toast(String s) {
        Toast.makeText(getApplicationContext(), s, Toast.LENGTH_SHORT).show();
    }
}
