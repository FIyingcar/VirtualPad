package com.whale.vpad;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * 按键布局页（横屏全屏）。
 * 此页在前台时悬浮层自动显示并进入编辑模式：直接拖动屏幕上的控件即可改位置；
 * 中间的小面板用于选择控件并调整大小 / 透明度 / 转向曲线。
 */
public class SettingsActivity extends Activity {
    private static final String[] IDS = Prefs.CONTROLS;
    private static final String[] CHIP_TEXT = {"转向", "漂移", "氮气", "表情"};

    private final TextView[] chips = new TextView[IDS.length];
    private String sel;
    private SeekBar sizeBar, alphaBar;
    private TextView sizeVal, alphaVal, curveRow;
    private boolean binding = false;

    /** 悬浮层里轻点控件会写 prefs 的 sel，这里同步刷新面板。 */
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener selListener =
            new android.content.SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override public void onSharedPreferenceChanged(android.content.SharedPreferences sp, String key) {
                    if (!"sel".equals(key)) return;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            String now = Prefs.selected(SettingsActivity.this);
                            if (!now.equals(sel)) {
                                sel = now;
                                refreshPanel();
                            }
                        }
                    });
                }
            };

    private int dp(float v) { return Ui.dp(this, v); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        if (getActionBar() != null) getActionBar().hide();

        sel = Prefs.selected(this);
        Prefs.sp(this).registerOnSharedPreferenceChangeListener(selListener);
        setContentView(buildUi());
        refreshPanel();
    }

    @Override protected void onResume() {
        super.onResume();
        OverlayService.settingsVisible = true;
        // 编辑页必须看到全部控件：进来时自动取消隐藏（兜底防呆，眼睛按钮丢失也能从这里恢复）
        if (Prefs.hudHidden(this)) {
            Prefs.setHudHidden(this, false);
        }
        // 布局页编辑依赖悬浮层；服务没在跑就自动拉起，不要求先「启动手柄」
        if (OverlayService.inst == null) {
            try {
                if (Build.VERSION.SDK_INT >= 26) {
                    startForegroundService(new Intent(this, OverlayService.class));
                } else {
                    startService(new Intent(this, OverlayService.class));
                }
            } catch (Exception e) { /* ignore */ }
        }
    }

    @Override protected void onPause() {
        OverlayService.settingsVisible = false;
        OverlayService.dialogOpen = false;
        super.onPause();
    }

    @Override protected void onDestroy() {
        try {
            Prefs.sp(this).unregisterOnSharedPreferenceChangeListener(selListener);
        } catch (Exception e) { /* ignore */ }
        super.onDestroy();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private void toast(String s) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
    }

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);

        // 返回
        TextView back = text("‹ 返回", 13, Ui.ACCENT, true);
        back.setGravity(Gravity.CENTER);
        back.setBackground(Ui.roundStroke(this, 0xCC1A2735, 18, 0x334FC3F7, 1));
        back.setPadding(dp(14), dp(8), dp(16), dp(8));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.TOP | Gravity.START;
        blp.leftMargin = dp(14);
        blp.topMargin = dp(12);
        root.addView(back, blp);

        // 重置
        TextView reset = text("重置", 13, Ui.SUB, true);
        reset.setGravity(Gravity.CENTER);
        reset.setBackground(Ui.roundStroke(this, 0xCC1A2735, 18, 0x33FFFFFF, 1));
        reset.setPadding(dp(16), dp(8), dp(16), dp(8));
        reset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Prefs.resetAll(SettingsActivity.this);
                refreshPanel();
            }
        });
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.gravity = Gravity.TOP | Gravity.END;
        rlp.rightMargin = dp(14);
        rlp.topMargin = dp(12);
        root.addView(reset, rlp);

        // 导出 / 导入（布局 JSON 走剪贴板，方便换机分享）
        TextView exp = text("导出", 13, Ui.SUB, true);
        exp.setGravity(Gravity.CENTER);
        exp.setBackground(Ui.roundStroke(this, 0xCC1A2735, 18, 0x33FFFFFF, 1));
        exp.setPadding(dp(14), dp(8), dp(14), dp(8));
        exp.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String json = Prefs.exportLayout(SettingsActivity.this);
                if (json == null) { toast("导出失败"); return; }
                try {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("vpad_layout", json));
                    toast("布局已复制到剪贴板");
                } catch (Exception e) {
                    toast("剪贴板不可用");
                }
            }
        });
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.gravity = Gravity.TOP | Gravity.START;
        elp.leftMargin = dp(112);
        elp.topMargin = dp(12);
        root.addView(exp, elp);

        TextView imp = text("导入", 13, Ui.SUB, true);
        imp.setGravity(Gravity.CENTER);
        imp.setBackground(Ui.roundStroke(this, 0xCC1A2735, 18, 0x33FFFFFF, 1));
        imp.setPadding(dp(14), dp(8), dp(14), dp(8));
        imp.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    android.content.ClipData cd = cm.getPrimaryClip();
                    if (cd == null || cd.getItemCount() == 0) { toast("剪贴板是空的"); return; }
                    String json = String.valueOf(cd.getItemAt(0).getText());
                    if (Prefs.importLayout(SettingsActivity.this, json)) {
                        sel = Prefs.selected(SettingsActivity.this);
                        refreshPanel();
                        toast("布局已导入");
                    } else {
                        toast("剪贴板内容不是有效的布局数据");
                    }
                } catch (Exception e) {
                    toast("导入失败：" + e.getMessage());
                }
            }
        });
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.gravity = Gravity.TOP | Gravity.START;
        ilp.leftMargin = dp(112);
        ilp.topMargin = dp(52);
        root.addView(imp, ilp);

        // 顶部提示
        TextView hint = text("轻点控件选中并调整，拖动改位置", 12, Ui.SUB, false);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        hlp.topMargin = dp(16);
        root.addView(hint, hlp);

        // 中间控制面板
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(Ui.roundStroke(this, 0xF2141D28, 18, 0x554FC3F7, 1));
        panel.setPadding(dp(12), dp(12), dp(12), dp(12));

        // 控件选择
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < IDS.length; i++) {
            final String id = IDS[i];
            TextView chip = text(CHIP_TEXT[i], 11, Ui.TEXT, true);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(0, dp(6), 0, dp(6));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    sel = id;
                    Prefs.setSelected(SettingsActivity.this, id);
                    refreshPanel();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(32), 1f);
            lp.setMargins(dp(2), 0, dp(2), 0);
            chipRow.addView(chip, lp);
            chips[i] = chip;
        }
        panel.addView(chipRow);

        // 大小
        LinearLayout sizeRow = new LinearLayout(this);
        sizeRow.setOrientation(LinearLayout.HORIZONTAL);
        sizeRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView l1 = text("大小", 11, Ui.SUB, false);
        sizeRow.addView(l1, new LinearLayout.LayoutParams(dp(42), ViewGroup.LayoutParams.WRAP_CONTENT));
        sizeBar = new SeekBar(this);
        sizeBar.setMax(150);
        tintSeek(sizeBar);
        sizeBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int prog, boolean fromUser) {
                float sc = 0.5f + prog / 150f * 1.5f;
                sizeVal.setText(Math.round(sc * 100) + "%");
                if (fromUser && !binding) Prefs.setScale(SettingsActivity.this, sel, sc);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        sizeRow.addView(sizeBar, new LinearLayout.LayoutParams(0, dp(34), 1f));
        sizeVal = text("100%", 11, Ui.TEXT, true);
        sizeVal.setGravity(Gravity.END);
        sizeRow.addView(sizeVal, new LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(sizeRow);

        // 透明度
        LinearLayout alphaRow = new LinearLayout(this);
        alphaRow.setOrientation(LinearLayout.HORIZONTAL);
        alphaRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView l2 = text("透明", 11, Ui.SUB, false);
        alphaRow.addView(l2, new LinearLayout.LayoutParams(dp(42), ViewGroup.LayoutParams.WRAP_CONTENT));
        alphaBar = new SeekBar(this);
        alphaBar.setMax(65);
        tintSeek(alphaBar);
        alphaBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int prog, boolean fromUser) {
                float a = 0.35f + prog / 65f * 0.65f;
                alphaVal.setText(Math.round(a * 100) + "%");
                if (fromUser && !binding) Prefs.setAlpha(SettingsActivity.this, sel, a);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        alphaRow.addView(alphaBar, new LinearLayout.LayoutParams(0, dp(34), 1f));
        alphaVal = text("86%", 11, Ui.TEXT, true);
        alphaVal.setGravity(Gravity.END);
        alphaRow.addView(alphaVal, new LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(alphaRow);

        // 转向曲线按钮（仅转向摇杆时显示）
        curveRow = text("转向曲线…", 12, Ui.ACCENT, true);
        curveRow.setGravity(Gravity.CENTER);
        curveRow.setBackground(Ui.round(this, Ui.CARD2, 10));
        curveRow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openCurveDialog(); }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(32));
        clp.topMargin = dp(4);
        panel.addView(curveRow, clp);

        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(dp(330), ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.gravity = Gravity.CENTER;
        root.addView(panel, plp);

        return root;
    }

    private void tintSeek(SeekBar sb) {
        sb.setProgressTintList(ColorStateList.valueOf(Ui.ACCENT));
        sb.setThumbTintList(ColorStateList.valueOf(Ui.ACCENT));
        sb.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF243241));
    }

    private void refreshPanel() {
        binding = true;
        for (int i = 0; i < IDS.length; i++) {
            boolean on = IDS[i].equals(sel);
            chips[i].setTextColor(on ? Ui.ACCENT_DARK : Ui.SUB);
            chips[i].setBackground(Ui.round(this, on ? Ui.ACCENT : 0xFF1A2735, 9));
        }
        sizeBar.setProgress(Math.round((Prefs.scale(this, sel) - 0.5f) / 1.5f * 150f));
        sizeVal.setText(Math.round(Prefs.scale(this, sel) * 100) + "%");
        alphaBar.setProgress(Math.max(0, Math.min(65, Math.round((Prefs.alpha(this, sel) - 0.35f) / 0.65f * 65f))));
        alphaVal.setText(Math.round(Prefs.alpha(this, sel) * 100) + "%");
        curveRow.setVisibility(Prefs.ID_STEER.equals(sel) ? View.VISIBLE : View.GONE);
        binding = false;
    }

    // ------------------------------------------------------------ 转向曲线对话框

    private void openCurveDialog() {
        OverlayService.dialogOpen = true;
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override public void onDismiss(android.content.DialogInterface di) {
                OverlayService.dialogOpen = false;
            }
        });
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.roundStroke(this, 0xFF141D28, 18, 0xFF2A3B4D, 1));
        box.setPadding(dp(16), dp(12), dp(16), dp(14));

        // 标题行
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("转向曲线", 15, Ui.TEXT, true);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView done = text("完成", 13, Ui.ACCENT, true);
        done.setBackground(Ui.round(this, Ui.CARD2, 10));
        done.setPadding(dp(14), dp(5), dp(14), dp(5));
        done.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        });
        titleRow.addView(done);
        box.addView(titleRow);

        // 曲线
        final CurveView cv = new CurveView(this);
        LinearLayout.LayoutParams cvlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(150));
        cvlp.topMargin = dp(8);
        cv.setCurve(Prefs.curve(this));
        cv.deadzone = Prefs.deadzone(this);
        cv.onChange = new CurveView.OnChange() {
            @Override public void onChanged(float[] pts) { Prefs.setCurve(SettingsActivity.this, pts); }
        };
        box.addView(cv, cvlp);

        // 死区
        LinearLayout dzRow = new LinearLayout(this);
        dzRow.setOrientation(LinearLayout.HORIZONTAL);
        dzRow.setGravity(Gravity.CENTER_VERTICAL);
        dzRow.addView(text("死区", 11, Ui.SUB, false), new LinearLayout.LayoutParams(dp(42), ViewGroup.LayoutParams.WRAP_CONTENT));
        final SeekBar dz = new SeekBar(this);
        dz.setMax(40);
        dz.setProgress(Math.round(Prefs.deadzone(this) * 100));
        tintSeek(dz);
        final TextView dzVal = text(Math.round(Prefs.deadzone(this) * 100) + "%", 11, Ui.TEXT, true);
        dzVal.setGravity(Gravity.END);
        dz.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int prog, boolean fromUser) {
                dzVal.setText(prog + "%");
                cv.deadzone = prog / 100f;
                cv.invalidate();
                if (fromUser) Prefs.setDeadzone(SettingsActivity.this, prog / 100f);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        dzRow.addView(dz, new LinearLayout.LayoutParams(0, dp(34), 1f));
        dzRow.addView(dzVal, new LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(dzRow);

        // 预设
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final String[] names = {"A9推荐", "线性", "柔和", "激进", "S形"};
        final float[][] presets = {
                {0f, 0.16f, 0.42f, 0.72f, 1f},   // A9 推荐：小角度更线性，大角度略柔和，好微调
                {0f, 0.25f, 0.5f, 0.75f, 1f},
                {0f, 0.0625f, 0.25f, 0.5625f, 1f},
                {0f, 0.5f, 0.7071f, 0.866f, 1f},
                {0f, 0.1f, 0.5f, 0.9f, 1f}
        };
        for (int i = 0; i < names.length; i++) {
            final float[] ps = presets[i];
            TextView b = text(names[i], 12, Ui.TEXT, true);
            b.setGravity(Gravity.CENTER);
            b.setBackground(Ui.round(this, Ui.CARD2, 10));
            b.setPadding(0, dp(7), 0, dp(7));
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    cv.setCurve(ps);
                    Prefs.setCurve(SettingsActivity.this, ps);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(3), dp(4), dp(3), 0);
            row.addView(b, lp);
        }
        box.addView(row);

        d.setContentView(box);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0));
            WindowManager.LayoutParams wlp = w.getAttributes();
            wlp.width = dp(430);
            wlp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            w.setAttributes(wlp);
        }
        d.show();
    }
}
