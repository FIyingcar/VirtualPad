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
import android.graphics.Rect;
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

import java.util.HashMap;
import java.util.Map;

/**
 * 悬浮层服务。
 * 显示条件：横屏 且（狂野飙车9 在前台，或 本应用在前台（按键布局页））。
 * 狂野飙车9 在前台时为操控模式；本应用横屏布局页在前台时为编辑模式（可直接拖动控件）。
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
    private final Map<String, View> views = new HashMap<>();
    private final Map<String, WindowManager.LayoutParams> lps = new HashMap<>();
    private final Handler h = new Handler(Looper.getMainLooper());
    private boolean built = false;
    private boolean editMode = false;
    private boolean destroyed = false;

    private String dragId;
    private float dragRawX, dragRawY;
    private boolean dragMoved;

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

    private void tick() {
        boolean interactive = power != null && power.isInteractive();
        int[] sz = screenSize();
        boolean landscape = sz[0] > sz[1];
        String fg = interactive ? queryForeground() : null;
        boolean own = settingsVisible || getPackageName().equals(fg);
        boolean game = interactive && isGamePkg(fg);

        // 只在狂野飙车9 位于前台时启动虚拟手柄设备；它退到后台就销毁设备。
        // 若设备创建失败（uhid 异常），同样持续重试拉起，避免"连接在但手柄不存在"的假活状态。
        if (game) {
            if (!coreWanted) {
                Injector.start(this);
                coreWanted = true;
            }
            if (!Injector.isConnected() || !Injector.isUhidOk()) Core.ensureStarted(this);
        } else if (coreWanted || Injector.isConnected()) {
            Injector.stop();
            coreWanted = false;
        }

        boolean show = interactive && landscape && (game || own) && !dialogOpen;
        boolean edit = own;
        if (show) {
            if (!built || edit != editMode) {
                editMode = edit;
                buildAll();
            }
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
            if (ev == null) return fgCache;
            UsageEvents.Event e = new UsageEvents.Event();
            String last = null;
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e);
                int t = e.getEventType();
                if (t == UsageEvents.Event.ACTIVITY_RESUMED || t == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    last = e.getPackageName();
                }
            }
            if (last != null) fgCache = last;
            return fgCache;
        } catch (Throwable t) {
            return fgCache;
        }
    }

    private int[] screenSize() {
        if (Build.VERSION.SDK_INT >= 30) {
            Rect r = wm.getMaximumWindowMetrics().getBounds();
            return new int[]{r.width(), r.height()};
        }
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        return new int[]{m.widthPixels, m.heightPixels};
    }

    // ------------------------------------------------------------ 构建窗口

    private void buildAll() {
        removeAll();
        if (!Settings.canDrawOverlays(this)) return;
        String sel = Prefs.selected(this);
        boolean hidden = Prefs.hudHidden(this);
        for (String id : Prefs.CONTROLS) {
            if (Prefs.enabled(this, id) && !hidden) addControl(id, sel);
        }
        // 游戏内不再显示设置齿轮：进布局页从主界面进；编辑模式由布局页自动接管
        addToggle();
        built = true;
    }

    private void removeAll() {
        for (String id : new java.util.ArrayList<>(views.keySet())) {
            removeView(id);
        }
        lps.clear();
    }

    private void removeView(String id) {
        View v = views.remove(id);
        lps.remove(id);
        // 窗口被移除时它身上的按住/推杆状态一并释放，防止 UP 丢失导致按键残留
        Injector.sendReset();
        if (v != null) {
            try { wm.removeView(v); } catch (Exception e) { /* ignore */ }
        }
    }

    private String idOf(View v) {
        for (Map.Entry<String, View> en : views.entrySet()) {
            if (en.getValue() == v) return en.getKey();
        }
        return null;
    }

    private WindowManager.LayoutParams makeLp(int size, float fx, float fy, float alpha) {
        int[] s = screenSize();
        int x = Math.round(fx * s[0] - size / 2f);
        int y = Math.round(fy * s[1] - size / 2f);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_SPLIT_TOUCH,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = x;
        lp.y = y;
        lp.alpha = alpha;
        return lp;
    }

    private void addControl(final String id, String sel) {
        View v;
        if (Prefs.ID_STEER.equals(id)) {
            final PadViews.StickView sv = new PadViews.StickView(this);
            sv.setCurve(Prefs.curve(this), Prefs.deadzone(this));
            sv.listener = new PadViews.StickListener() {
                @Override public void onStick(float x, float y) {
                    Injector.sendAxis(0, x, y);
                }
            };
            v = sv;
        } else if (Prefs.ID_EMO.equals(id)) {
            final PadViews.EmoKeyView ev = new PadViews.EmoKeyView(this);
            ev.listener = new PadViews.AxisListener() {
                @Override public void onAxis(float x, float y) {
                    Injector.sendAxis(1, x, y);   // 右摇杆
                }
            };
            v = ev;
        } else {
            final PadViews.ButtonView bv = new PadViews.ButtonView(this);
            bv.kind = Prefs.ID_NITRO.equals(id) ? PadViews.ButtonView.KIND_BOTTLE
                    : Prefs.ID_DRIFT.equals(id) ? PadViews.ButtonView.KIND_BRAKE
                    : PadViews.ButtonView.KIND_TEXT;
            final int bit = bitFor(id);
            bv.listener = new PadViews.ButtonListener() {
                @Override public void onButton(boolean down) {
                    Injector.sendButton(bit, down);
                }
            };
            v = bv;
        }
        final PadViews.PadView pv = (PadViews.PadView) v;
        pv.editMode = editMode;
        pv.selected = editMode && id.equals(sel);
        pv.dragListener = dragListener;
        // 布局页里轻点控件 → 选中它（右侧面板自动切到对应栏）
        pv.onTap = new Runnable() {
            @Override public void run() {
                Prefs.setSelected(OverlayService.this, id);
            }
        };
        WindowManager.LayoutParams lp = makeLp(Prefs.sizePx(this, id),
                Prefs.posX(this, id), Prefs.posY(this, id), Prefs.alpha(this, id));
        views.put(id, v);
        lps.put(id, lp);
        try {
            wm.addView(v, lp);
        } catch (Exception e) {
            views.remove(id);
            lps.remove(id);
        }
    }

    private void addToggle() {
        final PadViews.ToggleView tv = new PadViews.ToggleView(this);
        tv.editMode = editMode;
        tv.hudHidden = Prefs.hudHidden(this);
        tv.dragListener = dragListener;
        final Runnable toggle = new Runnable() {
            @Override public void run() {
                Prefs.setHudHidden(OverlayService.this, !Prefs.hudHidden(OverlayService.this));
            }
        };
        tv.onToggle = toggle;
        tv.onTap = toggle;   // 编辑模式下轻点（dragStep 的 UP 分支）也能切换
        WindowManager.LayoutParams lp = makeLp(Prefs.sizePx(this, Prefs.ID_TOGGLE),
                Prefs.posX(this, Prefs.ID_TOGGLE), Prefs.posY(this, Prefs.ID_TOGGLE), 0.8f);
        views.put(Prefs.ID_TOGGLE, tv);
        lps.put(Prefs.ID_TOGGLE, lp);
        try {
            wm.addView(tv, lp);
        } catch (Exception e) {
            views.remove(Prefs.ID_TOGGLE);
            lps.remove(Prefs.ID_TOGGLE);
        }
    }

    private String labelFor(String id) {
        switch (id) {
            case Prefs.ID_DRIFT: return "漂移";
            case Prefs.ID_NITRO: return "氮气";
        }
        return "";
    }

    /** HID 按钮位：0=A(氮气), 3=X(漂移)。表情键按下后走右摇杆轴。 */
    private int bitFor(String id) {
        switch (id) {
            case Prefs.ID_DRIFT: return 3;
            case Prefs.ID_NITRO: return 0;
        }
        return 0;
    }

    // ------------------------------------------------------------ 拖动

    private final PadViews.DragListener dragListener = new PadViews.DragListener() {
        @Override public void onDragStart(View v, float rawX, float rawY) {
            dragId = idOf(v);
            dragRawX = rawX;
            dragRawY = rawY;
            dragMoved = false;
        }
        @Override public void onDrag(View v, float rawX, float rawY) {
            WindowManager.LayoutParams lp = lps.get(dragId);
            if (lp == null) return;
            int dx = Math.round(rawX - dragRawX);
            int dy = Math.round(rawY - dragRawY);
            dragRawX = rawX;
            dragRawY = rawY;
            lp.x += dx;
            lp.y += dy;
            dragMoved = true;
            // 边界保护：控件至少留 1/4 在屏内，拖不丢
            int[] s = screenSize();
            int minX = -lp.width * 3 / 4, maxX = s[0] - lp.width / 4;
            int minY = -lp.height * 3 / 4, maxY = s[1] - lp.height / 4;
            if (lp.x < minX) lp.x = minX;
            if (lp.x > maxX) lp.x = maxX;
            if (lp.y < minY) lp.y = minY;
            if (lp.y > maxY) lp.y = maxY;
            try { wm.updateViewLayout(v, lp); } catch (Exception e) { /* ignore */ }
        }
        @Override public void onDragEnd(View v) {
            WindowManager.LayoutParams lp = lps.get(dragId);
            if (lp == null || dragId == null || !dragMoved) { dragId = null; return; }
            int[] s = screenSize();
            float fx = (lp.x + lp.width / 2f) / s[0];
            float fy = (lp.y + lp.height / 2f) / s[1];
            Prefs.setPos(OverlayService.this, dragId, fx, fy);
            dragId = null;
        }
    };

    // ------------------------------------------------------------ 参数变更 / 旋转

    private void applyPrefs() {
        if (!built) return;
        int[] s = screenSize();
        String sel = Prefs.selected(this);
        boolean hidden = Prefs.hudHidden(this);
        for (String id : Prefs.CONTROLS) {
            boolean en = Prefs.enabled(this, id) && !hidden;
            View v = views.get(id);
            if (en && v == null) { addControl(id, sel); continue; }
            if (!en && v != null) { removeView(id); continue; }
            if (v == null) continue;
            WindowManager.LayoutParams lp = lps.get(id);
            if (lp == null) continue;
            int size = Prefs.sizePx(this, id);
            lp.width = size;
            lp.height = size;
            lp.x = Math.round(Prefs.posX(this, id) * s[0] - size / 2f);
            lp.y = Math.round(Prefs.posY(this, id) * s[1] - size / 2f);
            lp.alpha = Prefs.alpha(this, id);
            if (v instanceof PadViews.StickView) {
                ((PadViews.StickView) v).setCurve(Prefs.curve(this), Prefs.deadzone(this));
            }
            if (v instanceof PadViews.PadView) {
                PadViews.PadView pv = (PadViews.PadView) v;
                boolean selNow = editMode && id.equals(sel);
                if (pv.selected != selNow) {
                    pv.selected = selNow;
                    v.invalidate();
                }
            }
            try { wm.updateViewLayout(v, lp); } catch (Exception e) { /* ignore */ }
        }
        // 显隐切换按钮本身始终显示
        View tv = views.get(Prefs.ID_TOGGLE);
        if (tv == null) {
            addToggle();
        } else {
            WindowManager.LayoutParams tlp = lps.get(Prefs.ID_TOGGLE);
            if (tlp != null) {
                int ts = Prefs.sizePx(this, Prefs.ID_TOGGLE);
                tlp.width = ts;
                tlp.height = ts;
                tlp.x = Math.round(Prefs.posX(this, Prefs.ID_TOGGLE) * s[0] - ts / 2f);
                tlp.y = Math.round(Prefs.posY(this, Prefs.ID_TOGGLE) * s[1] - ts / 2f);
                try { wm.updateViewLayout(tv, tlp); } catch (Exception e) { /* ignore */ }
            }
            if (tv instanceof PadViews.ToggleView) {
                PadViews.ToggleView tg = (PadViews.ToggleView) tv;
                if (tg.hudHidden != hidden) {
                    tg.hudHidden = hidden;
                    tg.invalidate();
                }
            }
        }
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
        if (!built) return;
        h.post(new Runnable() {
            @Override public void run() { applyPrefs(); }
        });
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
