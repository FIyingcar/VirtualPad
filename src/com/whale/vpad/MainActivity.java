package com.whale.vpad;

import android.app.Activity;
import android.app.AppOpsManager;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Method;

import rikka.shizuku.Shizuku;

public class MainActivity extends Activity {
    private static final String TAG = "vpad";
    private static final int REQ_SHIZUKU = 4001;
    /** 仅用于「打开服务管理器」的便利跳转，不参与可用性判断（可用性只看 Shizuku API）。 */
    private static final String[] SERVICE_APPS = {
            "moe.shizuku.privileged.api",   // Shizuku
            "roro.stellar.manager",         // Stellar
            "com.rosan.dhizuku",            // Dhizuku
    };

    private final Handler h = new Handler(Looper.getMainLooper());
    private TextView tvPill, tvOverlayVal, tvUsageVal, tvShizukuVal, tvA11yVal, tvCoreVal;
    private View dotOverlay, dotUsage, dotShizuku, dotA11y, dotCore;
    private boolean pendingStart = false;

    private final Shizuku.OnRequestPermissionResultListener permListener =
            new Shizuku.OnRequestPermissionResultListener() {
                @Override public void onRequestPermissionResult(int requestCode, int grantResult) {
                    if (requestCode != REQ_SHIZUKU) return;
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        toast("Shizuku 已授权");
                        if (pendingStart) {
                            pendingStart = false;
                            startFlow();
                        }
                    } else {
                        pendingStart = false;
                        toast("Shizuku 授权被拒绝");
                    }
                    refresh();
                }
            };

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            refresh();
            h.postDelayed(this, 800);
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Injector.start(this);
        try {
            Shizuku.addRequestPermissionResultListener(permListener);
        } catch (Throwable t) { /* Shizuku 未安装时忽略 */ }
        setContentView(buildUi());
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        ensureServiceStarted();
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 9);
            } catch (Exception e) { /* ignore */ }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        ensureServiceStarted();
        h.removeCallbacks(ticker);
        h.post(ticker);
    }

    @Override protected void onPause() {
        super.onPause();
        h.removeCallbacks(ticker);
    }

    @Override protected void onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(permListener);
        } catch (Throwable t) { /* ignore */ }
        super.onDestroy();
    }

    // ------------------------------------------------------------ 界面

    private int dp(float v) { return Ui.dp(this, v); }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private View buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        sv.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(28), dp(20), dp(24));
        sv.addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 顶部：图标 + 名称 + 状态胶囊
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        head.addView(icon, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView name = text("A9摇杆", 23, Ui.TEXT, true);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nlp.leftMargin = dp(12);
        head.addView(name, nlp);
        tvPill = text("未运行", 12, Ui.SUB, true);
        tvPill.setPadding(dp(12), dp(6), dp(12), dp(6));
        head.addView(tvPill);
        root.addView(head);

        // 状态卡片
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.roundStroke(this, Ui.CARD, 20, Ui.LINE, 1));
        card.setPadding(dp(4), dp(6), dp(4), dp(6));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(22);
        root.addView(card, clp);

        dotOverlay = addRow(card, "悬浮窗权限", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!Settings.canDrawOverlays(MainActivity.this)) {
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Exception e) { /* ignore */ }
                }
            }
        });
        tvOverlayVal = (TextView) ((View) dotOverlay.getParent()).getTag();
        dotUsage = addRow(card, "使用情况访问", new View.OnClickListener() {
            @Override public void onClick(View v) {
                try { startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)); } catch (Exception e) { /* ignore */ }
            }
        });
        tvUsageVal = (TextView) ((View) dotUsage.getParent()).getTag();
        dotShizuku = addRow(card, "Shizuku", new View.OnClickListener() {
            @Override public void onClick(View v) { onShizukuRow(); }
        });
        tvShizukuVal = (TextView) ((View) dotShizuku.getParent()).getTag();
        dotA11y = addRow(card, "无障碍悬浮层", new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    toast("在「已下载的服务」里开启 A9摇杆悬浮层");
                } catch (Exception e) {
                    toast("无法打开无障碍设置");
                }
            }
        });
        tvA11yVal = (TextView) ((View) dotA11y.getParent()).getTag();
        dotCore = addRow(card, "核心服务", new View.OnClickListener() {
            @Override public void onClick(View v) { onCoreRow(); }
        });
        tvCoreVal = (TextView) ((View) dotCore.getParent()).getTag();

        // 次级按钮行
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(22);
        root.addView(row, rlp);

        TextView bLayout = text("按键布局", 15, Ui.ACCENT, true);
        bLayout.setGravity(Gravity.CENTER);
        bLayout.setBackground(Ui.round(this, Ui.CARD2, 16));
        bLayout.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        });
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, dp(48), 1f);
        l1.rightMargin = dp(6);
        row.addView(bLayout, l1);

        TextView bKeep = text("后台保活", 15, Ui.TEXT, true);
        bKeep.setGravity(Gravity.CENTER);
        bKeep.setBackground(Ui.round(this, Ui.CARD2, 16));
        bKeep.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onKeepAlive(); }
        });
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, dp(48), 1f);
        l2.leftMargin = dp(6);
        row.addView(bKeep, l2);

        TextView hint = text("服务随应用常驻：狂野飙车9 横屏在前台时自动显示按键并启动虚拟手柄。开启无障碍悬浮层可避免游戏画面发白。", 12, Ui.SUB, false);
        hint.setPadding(dp(4), dp(18), dp(4), 0);
        root.addView(hint);

        return sv;
    }

    private View addRow(LinearLayout card, String label, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), 0, dp(14), 0);
        row.setClickable(true);
        row.setOnClickListener(l);

        View dot = new View(this);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(9), dp(9));
        row.addView(dot, dlp);

        TextView tvLabel = text(label, 15, Ui.TEXT, false);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(12);
        row.addView(tvLabel, tlp);

        TextView tvVal = text("", 13, Ui.SUB, false);
        row.addView(tvVal);

        TextView arrow = text("  ›", 15, 0xFF54697D, false);
        row.addView(arrow);

        row.setTag(tvVal);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        card.addView(row, rowLp);
        return dot;
    }

    // ------------------------------------------------------------ 状态刷新

    private void refresh() {
        boolean overlayOk = Settings.canDrawOverlays(this);
        boolean usageOk = hasUsageAccess();
        boolean shizukuAlive = false;
        boolean shizukuGranted = false;
        int shizukuUid = -1;
        try {
            shizukuAlive = Shizuku.pingBinder();
            if (shizukuAlive) {
                shizukuGranted = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
                shizukuUid = Shizuku.getUid();
            }
        } catch (Throwable t) { /* ignore */ }
        boolean coreOk = Injector.isConnected() && Injector.isUhidOk();
        boolean coreLinked = Injector.isConnected();
        boolean running = OverlayService.inst != null;

        setRow(dotOverlay, tvOverlayVal, overlayOk, overlayOk ? "已授权" : "未授权", overlayOk ? Ui.GOOD : Ui.BAD);
        setRow(dotUsage, tvUsageVal, usageOk, usageOk ? "已授权" : "未授权", usageOk ? Ui.GOOD : Ui.BAD);

        if (!shizukuAlive) {
            setRow(dotShizuku, tvShizukuVal, false, "未检测到服务", Ui.BAD);
        } else if (!shizukuGranted) {
            setRow(dotShizuku, tvShizukuVal, false, "待授权", Ui.WARN);
        } else {
            String extra = shizukuUid == 0 ? "root 模式" : "shell 模式";
            setRow(dotShizuku, tvShizukuVal, true, "已连接 · " + extra, Ui.GOOD);
        }

        if (hasA11yEnabled()) {
            setRow(dotA11y, tvA11yVal, true, "已开启", Ui.GOOD);
        } else {
            setRow(dotA11y, tvA11yVal, false, "未开启", Ui.WARN);
        }

        if (coreOk) {
            setRow(dotCore, tvCoreVal, true, "已连接", Ui.GOOD);
        } else if (coreLinked) {
            // 连接在但虚拟设备未创建成功（uhid 异常），轮询会持续重试拉起
            setRow(dotCore, tvCoreVal, false, "设备异常·重试中", Ui.WARN);
        } else {
            setRow(dotCore, tvCoreVal, false, "未启动", coreLinked ? Ui.WARN : (running ? Ui.SUB : Ui.SUB));
        }

        if (running) {
            tvPill.setText("运行中");
            tvPill.setTextColor(Ui.GOOD);
            tvPill.setBackground(Ui.roundStroke(this, 0x1F4ADE80, 20, 0x554ADE80, 1));
        } else {
            tvPill.setText("未运行");
            tvPill.setTextColor(Ui.SUB);
            tvPill.setBackground(Ui.roundStroke(this, 0x141E2A38, 20, 0x332A3B4D, 1));
        }
    }

    private void setRow(View dot, TextView val, boolean ok, String text, int color) {
        dot.setBackground(Ui.oval(color));
        val.setText(text);
        val.setTextColor(ok ? Ui.SUB : color);
    }

    /** 无障碍服务是否已启用（用 secure 设置判断，服务刚连上时也准确）。 */
    private boolean hasA11yEnabled() {
        if (VpadA11yService.inst != null) return true;
        try {
            String enabled = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled != null) {
                String me = getPackageName() + "/" + VpadA11yService.class.getName();
                for (String s : enabled.split(":")) {
                    if (s.equalsIgnoreCase(me)) return true;
                }
            }
        } catch (Throwable t) { /* ignore */ }
        return false;
    }

    private boolean hasUsageAccess() {
        try {
            AppOpsManager aom = (AppOpsManager) getSystemService(APP_OPS_SERVICE);
            int mode;
            if (Build.VERSION.SDK_INT >= 29) {
                mode = aom.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                        android.os.Process.myUid(), getPackageName());
            } else {
                mode = aom.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                        android.os.Process.myUid(), getPackageName());
            }
            if (mode == AppOpsManager.MODE_DEFAULT) {
                mode = checkCallingOrSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS)
                        == PackageManager.PERMISSION_GRANTED ? AppOpsManager.MODE_ALLOWED : AppOpsManager.MODE_IGNORED;
            }
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean isShizukuInstalled() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------ 自动启动

    /** 应用在前台时保证悬浮层服务在跑；进狂野飙车9 后由它自动拉起虚拟手柄，不需要手动启动。 */
    private void ensureServiceStarted() {
        if (OverlayService.inst == null) {
            try {
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(new Intent(this, OverlayService.class));
                else startService(new Intent(this, OverlayService.class));
            } catch (Exception e) { /* ignore */ }
        }
        // Shizuku 未授权时静默请求（只弹系统授权框，不跳转页面）；授权后轮询会自动拉起核心服务
        try {
            if (Shizuku.pingBinder()
                    && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                pendingStart = false;
                Shizuku.requestPermission(REQ_SHIZUKU);
            }
        } catch (Throwable t) { /* ignore */ }
    }

    private void startFlow() {
        ensureServiceStarted();
    }

    private void onShizukuRow() {
        try {
            if (!Shizuku.pingBinder()) {
                toast("未检测到服务，正在打开可用的服务管理器");
                openShizuku();
                return;
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(REQ_SHIZUKU);
                return;
            }
            toast(Shizuku.getUid() == 0 ? "服务运行中（root 模式）" : "服务运行中（shell 模式）");
        } catch (Throwable t) {
            toast("服务状态异常：" + t.getMessage());
        }
    }

    private void onCoreRow() {
        if (Injector.isConnected()) {
            toast("虚拟手柄运行中（狂野飙车9 在前台）");
            return;
        }
        try {
            if (!Shizuku.pingBinder()) {
                toast("未检测到 Shizuku 兼容服务；狂野飙车9 在前台时会自动重试");
                return;
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(REQ_SHIZUKU);
                return;
            }
            Core.start(this);
            toast("已尝试启动；狂野飙车9 在前台时会自动保持连接");
        } catch (Throwable t) {
            toast("服务状态异常：" + t.getMessage());
        }
    }

    private void openShizuku() {
        for (String pkg : SERVICE_APPS) {
            try {
                Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
                if (i != null) {
                    startActivity(i);
                    return;
                }
            } catch (Exception e) { /* try next */ }
        }
        toast("手机上没找到可启动的服务管理器");
    }

    private void onKeepAlive() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            boolean ignoring = pm.isIgnoringBatteryOptimizations(getPackageName());
            if (!ignoring) {
                try {
                    startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                }
            } else {
                toast("已忽略电池优化；若系统仍清后台，请在应用详情里允许自启动与后台运行");
                openAppDetails();
            }
        } catch (Exception e) {
            openAppDetails();
        }
    }

    private void openAppDetails() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) { /* ignore */ }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
