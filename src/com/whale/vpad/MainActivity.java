package com.whale.vpad;

import android.app.Activity;
import android.app.AppOpsManager;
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
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import rikka.shizuku.Shizuku;

/** 主界面：一眼看清 5 项组件状态，一键进布局页 / 申请保活。 */
public class MainActivity extends Activity {
    private static final int REQ_SHIZUKU = 4001;
    /** 仅用于「打开服务管理器」的便利跳转，不参与可用性判断。 */
    private static final String[] SERVICE_APPS = {
            "moe.shizuku.privileged.api",   // Shizuku
            "roro.stellar.manager",         // Stellar
            "com.rosan.dhizuku",            // Dhizuku
    };

    /** 状态行里的三个可更新部件。 */
    private static final class Row {
        View dot;
        TextView value;
    }

    private final Handler h = new Handler(Looper.getMainLooper());
    private TextView pill;
    private Row rOverlay, rUsage, rShizuku, rA11y, rCore;

    private final Shizuku.OnRequestPermissionResultListener permListener =
            new Shizuku.OnRequestPermissionResultListener() {
                @Override public void onRequestPermissionResult(int requestCode, int grantResult) {
                    if (requestCode != REQ_SHIZUKU) return;
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        toast("Shizuku 已授权");
                        ensureServiceStarted();
                    } else {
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
        PadLink.start(this);
        try {
            Shizuku.addRequestPermissionResultListener(permListener);
        } catch (Throwable t) { /* 未安装 Shizuku 时忽略 */ }
        setContentView(buildUi());
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        ensureServiceStarted();
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 9);
            } catch (Exception ignored) { }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        ensureServiceStarted();
        refresh();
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
        } catch (Throwable ignored) { }
        super.onDestroy();
    }

    // ------------------------------------------------------------ 界面搭建

    private int dp(float v) { return Ui.dp(this, v); }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setIncludeFontPadding(false);
        return t;
    }

    private View buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        sv.setFillViewport(true);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(30), dp(20), dp(28));
        sv.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- 顶部：图标 + 名称 + 运行状态
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        icon.setBackground(Ui.round(this, Ui.CARD2, 14));
        icon.setPadding(dp(6), dp(6), dp(6), dp(6));
        head.addView(icon, new LinearLayout.LayoutParams(dp(48), dp(48)));

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(12);
        titleBox.addView(text("A9摇杆", 23, Ui.TEXT, true));
        TextView sub = text("狂野飙车9 · 触控转手柄", 11, Ui.SUB, false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(3);
        titleBox.addView(sub, slp);
        head.addView(titleBox, tlp);

        pill = text("未运行", 12, Ui.SUB, true);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(13), dp(6), dp(13), dp(6));
        head.addView(pill);

        root.addView(head);

        // ---- 状态卡片（5 项组件）
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.roundStroke(this, Ui.CARD, 18, Ui.LINE, 1));
        card.setPadding(dp(4), dp(4), dp(4), dp(4));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(24);
        root.addView(card, clp);

        View d1 = addRow(card, "悬浮窗权限", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!Settings.canDrawOverlays(MainActivity.this)) {
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Exception ignored) { }
                }
            }
        });
        rOverlay = new Row();
        rOverlay.dot = d1;
        rOverlay.value = (TextView) d1.getTag();

        View d2 = addRow(card, "使用情况访问", new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
                } catch (Exception ignored) { }
            }
        });
        rUsage = new Row();
        rUsage.dot = d2;
        rUsage.value = (TextView) d2.getTag();

        View d3 = addRow(card, "Shizuku", new View.OnClickListener() {
            @Override public void onClick(View v) { onShizukuRow(); }
        });
        rShizuku = new Row();
        rShizuku.dot = d3;
        rShizuku.value = (TextView) d3.getTag();

        View d4 = addRow(card, "无障碍悬浮层", new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    toast("在「已下载的服务」里开启 A9摇杆悬浮层");
                } catch (Exception e) {
                    toast("无法打开无障碍设置");
                }
            }
        });
        rA11y = new Row();
        rA11y.dot = d4;
        rA11y.value = (TextView) d4.getTag();

        View d5 = addRow(card, "核心服务", new View.OnClickListener() {
            @Override public void onClick(View v) { onCoreRow(); }
        });
        rCore = new Row();
        rCore.dot = d5;
        rCore.value = (TextView) d5.getTag();

        // ---- 两个操作按钮
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(20);
        root.addView(btns, blp);

        TextView bLayout = text("按键布局", 15, Ui.ACCENT_DARK, true);
        bLayout.setGravity(Gravity.CENTER);
        bLayout.setBackground(Ui.round(this, Ui.ACCENT, 15));
        bLayout.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        });
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, dp(50), 1.15f);
        l1.rightMargin = dp(5);
        btns.addView(bLayout, l1);

        TextView bKeep = text("后台保活", 15, Ui.TEXT, true);
        bKeep.setGravity(Gravity.CENTER);
        bKeep.setBackground(Ui.roundStroke(this, Ui.CARD2, 15, Ui.LINE, 1));
        bKeep.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onKeepAlive(); }
        });
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, dp(50), 1f);
        l2.leftMargin = dp(5);
        btns.addView(bKeep, l2);

        // ---- 说明
        LinearLayout intro = new LinearLayout(this);
        intro.setOrientation(LinearLayout.VERTICAL);
        intro.setBackground(Ui.round(this, Ui.CARD, 14));
        intro.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(16);
        root.addView(intro, ilp);

        TextView i1 = text("服务随应用常驻：狂野飙车9 横屏在前台时自动显示控件并拉起虚拟手柄。", 12, Ui.SUB, false);
        i1.setLineSpacing(dp(3), 1f);
        intro.addView(i1);

        TextView i2 = text("控件只用无障碍悬浮窗显示；无障碍服务未开启时不会显示控件（普通悬浮窗会让游戏画面泛白）。", 12, 0xFF6F8496, false);
        i2.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams i2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        i2lp.topMargin = dp(5);
        intro.addView(i2, i2lp);

        // ---- 版本脚注（从安装包读，避免写死过期）
        String ver = "v3.4";
        try {
            ver = "v" + getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable ignored) { }
        TextView foot = text(ver, 10, 0xFF3E5265, false);
        foot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = dp(20);
        root.addView(foot, flp);

        return sv;
    }

    /** 往卡片里加一行：状态点 + 标题 + 右侧值 + 箭头；返回状态点（把值 TextView 挂在它的 tag 上）。 */
    private View addRow(LinearLayout card, String label, View.OnClickListener l) {
        if (card.getChildCount() > 0) {
            View divider = new View(this);
            divider.setBackgroundColor(Ui.LINE);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.7f)));
            dlp.leftMargin = dp(36);
            dlp.rightMargin = dp(12);
            card.addView(divider, dlp);
        }

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), 0, dp(12), 0);
        row.setClickable(true);
        row.setOnClickListener(l);

        View dot = new View(this);
        row.addView(dot, new LinearLayout.LayoutParams(dp(9), dp(9)));

        TextView tvLabel = text(label, 15, Ui.TEXT, false);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(13);
        row.addView(tvLabel, tlp);

        TextView tvVal = text("", 12, Ui.SUB, false);
        row.addView(tvVal);

        TextView arrow = text("›", 17, 0xFF54697D, false);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.leftMargin = dp(7);
        row.addView(arrow, alp);

        dot.setTag(tvVal);
        card.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50)));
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
        } catch (Throwable ignored) { }
        boolean coreOk = PadLink.isConnected() && PadLink.isUhidOk();
        boolean coreLinked = PadLink.isConnected();
        boolean running = OverlayService.inst != null;

        setRow(rOverlay, overlayOk, overlayOk ? "已授权" : "未授权", overlayOk ? Ui.GOOD : Ui.BAD);
        setRow(rUsage, usageOk, usageOk ? "已授权" : "未授权", usageOk ? Ui.GOOD : Ui.BAD);

        if (!shizukuAlive) {
            setRow(rShizuku, false, "未检测到服务", Ui.BAD);
        } else if (!shizukuGranted) {
            setRow(rShizuku, false, "待授权", Ui.WARN);
        } else {
            setRow(rShizuku, true, "已连接 · " + (shizukuUid == 0 ? "root 模式" : "shell 模式"), Ui.GOOD);
        }

        boolean a11y = hasA11yEnabled();
        boolean a11yUp = VpadA11yService.inst != null;
        if (a11yUp) setRow(rA11y, true, "已开启", Ui.GOOD);
        else if (a11y) setRow(rA11y, false, "已开启 · 未连接", Ui.WARN);
        else setRow(rA11y, false, "未开启", Ui.WARN);

        if (coreOk) {
            setRow(rCore, true, "已连接", Ui.GOOD);
        } else if (coreLinked) {
            setRow(rCore, false, "设备异常 · 重试中", Ui.WARN);
        } else {
            setRow(rCore, false, "未启动", Ui.SUB);
        }

        if (running) {
            pill.setText("运行中");
            pill.setTextColor(Ui.GOOD);
            pill.setBackground(Ui.roundStroke(this, 0x1F4ADE80, 20, 0x554ADE80, 1));
        } else {
            pill.setText("未运行");
            pill.setTextColor(Ui.SUB);
            pill.setBackground(Ui.roundStroke(this, 0x141E2A38, 20, 0x332A3B4D, 1));
        }
    }

    private void setRow(Row r, boolean ok, String value, int color) {
        r.dot.setBackground(Ui.oval(color));
        r.value.setText(value);
        r.value.setTextColor(ok ? Ui.SUB : color);
    }

    /** 无障碍服务是否已在系统设置里启用（服务还没绑定时也准确）。 */
    private boolean hasA11yEnabled() {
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
        } catch (Throwable ignored) { }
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
                        == PackageManager.PERMISSION_GRANTED
                        ? AppOpsManager.MODE_ALLOWED : AppOpsManager.MODE_IGNORED;
            }
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------ 自动启动 / 按钮

    /** 应用在前台时保证悬浮层服务在跑；进游戏后由它自动拉起虚拟手柄。 */
    private void ensureServiceStarted() {
        if (OverlayService.inst == null) {
            try {
                if (Build.VERSION.SDK_INT >= 26) {
                    startForegroundService(new Intent(this, OverlayService.class));
                } else {
                    startService(new Intent(this, OverlayService.class));
                }
            } catch (Exception ignored) { }
        }
        try {
            if (Shizuku.pingBinder()
                    && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(REQ_SHIZUKU);
            }
        } catch (Throwable ignored) { }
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
        if (PadLink.isConnected()) {
            toast("虚拟手柄运行中（狂野飙车9 在前台）");
            return;
        }
        try {
            if (!Shizuku.pingBinder()) {
                toast("未检测到 Shizuku 兼容服务；游戏在前台时会自动重试");
                return;
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(REQ_SHIZUKU);
                return;
            }
            Core.start(this);
            toast("已尝试启动；游戏在前台时会自动保持连接");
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
            } catch (Exception ignored) { /* 试下一个 */ }
        }
        toast("手机上没找到可启动的服务管理器");
    }

    private void onKeepAlive() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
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
        } catch (Exception ignored) { }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
