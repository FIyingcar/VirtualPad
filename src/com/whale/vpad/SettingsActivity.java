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
 * 编辑用的控件视图挂在本页窗口内（PadOverlayView，编辑模式）：直接拖动改位置、轻点选中；
 * 服务全屏悬浮窗在本页前台时不显示，避免吞掉本页的触摸。
 * 顶栏：选择控件、大小/透明度滑条、转向曲线、导出/导入/重置。
 */
public class SettingsActivity extends Activity {
    private static final String[] IDS = Prefs.ADJUSTABLE;
    private static final String[] CHIP_TEXT = {"转向", "漂移", "氮气", "表情", "眼睛"};

    private final TextView[] chips = new TextView[IDS.length];
    private String sel;
    private SeekBar sizeBar, alphaBar;
    private TextView sizeVal, alphaVal, curveRow;
    private boolean binding = false;
    /** 编辑层：控件视图挂在本 Activity 窗口内（服务悬浮窗编辑模式下不显示）。 */
    private PadOverlayView pad;
    /** 可拖动面板与根容器引用（拖位置 / 存位置用）。 */
    private FrameLayout rootRef;
    private LinearLayout topRef;

    /** 面板拖动把手：按住拖动改 translation，松手记录位置（按屏幕比例存，换分辨率也准）。 */
    private final View.OnTouchListener barDrag = new View.OnTouchListener() {
        float sx, sy, bx, by;
        @Override public boolean onTouch(View v, android.view.MotionEvent e) {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    sx = e.getRawX(); sy = e.getRawY();
                    bx = topRef.getTranslationX(); by = topRef.getTranslationY();
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    applyBarPos(bx + e.getRawX() - sx, by + e.getRawY() - sy);
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    if (rootRef != null && rootRef.getWidth() > 0 && topRef != null) {
                        Prefs.setBarPos(SettingsActivity.this,
                                topRef.getTranslationX() / rootRef.getWidth(),
                                topRef.getTranslationY() / rootRef.getHeight());
                    }
                    return true;
            }
            return false;
        }
    };

    /** 把面板移到 (tx, ty) 并夹在屏幕内。 */
    private void applyBarPos(float tx, float ty) {
        if (topRef == null || rootRef == null) return;
        int rw = rootRef.getWidth(), rh = rootRef.getHeight();
        if (rw <= 0 || rh <= 0 || topRef.getWidth() <= 0) return;
        float minX = -topRef.getLeft(), maxX = rw - topRef.getWidth() - topRef.getLeft();
        float minY = -topRef.getTop(), maxY = rh - topRef.getHeight() - topRef.getTop();
        if (tx < minX) tx = minX;
        if (tx > maxX) tx = maxX;
        if (ty < minY) ty = minY;
        if (ty > maxY) ty = maxY;
        topRef.setTranslationX(tx);
        topRef.setTranslationY(ty);
    }

    /** 任何相关参数变化后同步面板与编辑层。 */
    private void syncAll() {
        sel = Prefs.selected(this);
        refreshPanel();
        if (pad != null) pad.updateAll(this, true, Prefs.hudHidden(this));
    }

    /** 悬浮层里轻点控件 / 拖动控件会写 prefs，这里同步刷新面板与编辑层。 */
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener selListener =
            new android.content.SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override public void onSharedPreferenceChanged(android.content.SharedPreferences sp, String key) {
                    if (!"sel".equals(key) && !"hud_hidden".equals(key)
                            && !key.startsWith("sc_") && !key.startsWith("al_")
                            && !key.startsWith("px_") && !key.startsWith("py_")) return;
                    runOnUiThread(new Runnable() {
                        @Override public void run() { syncAll(); }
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
        syncAll();
        // 核心服务由 OverlayService 在游戏前台时自动拉起；布局页只需悬浮层服务在跑（保活链路）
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
        rootRef = root;

        // 编辑层：控件画在本 Activity 窗口内，先加入（z 序低）。
        // 顶栏后加入 → 盖在编辑层上，点顶栏就是顶栏，点控件拖控件，不依赖窗口穿透。
        pad = new PadOverlayView(this);
        pad.setEditMode(true);
        pad.onTap = new PadOverlayView.TapListener() {
            @Override public void onTap(String id) {
                Prefs.setSelected(SettingsActivity.this, id);
                refreshPanel();
            }
        };
        pad.onPos = new PadOverlayView.PosListener() {
            @Override public void onPos(String id, float fx, float fy) {
                Prefs.setPos(SettingsActivity.this, id, fx, fy);
            }
        };
        pad.onToggle = new Runnable() {
            @Override public void run() {
                Prefs.setHudHidden(SettingsActivity.this, !Prefs.hudHidden(SettingsActivity.this));
            }
        };
        pad.updateAll(this, true, Prefs.hudHidden(this));
        root.addView(pad, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 提示小字（加在面板之前 → z 序低于面板，面板拖过来能盖住）
        TextView hint = text("拖动控件改位置 · 轻点选中 · 拖把手移面板", 11, Ui.SUB, false);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        hlp.topMargin = dp(74);
        root.addView(hint, hlp);

        // 悬浮小面板：紧凑长方形，带把手可拖到屏幕任意位置（位置记忆）。
        // 第一行：把手 / 返回 / 控件页签 / 曲线 / 导出 / 导入 / 重置
        // 第二行：大小 / 透明 滑条
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setBackground(Ui.roundStroke(this, 0xE6141D28, 12, 0x554FC3F7, 1));
        top.setPadding(dp(5), dp(4), dp(5), dp(4));
        top.setOnTouchListener(barDrag);
        topRef = top;

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        // 拖动把手
        TextView grip = text("≡", 14, Ui.SUB, true);
        grip.setGravity(Gravity.CENTER);
        grip.setOnTouchListener(barDrag);
        row1.addView(grip, new LinearLayout.LayoutParams(dp(20), dp(26)));

        TextView back = text("‹", 15, Ui.ACCENT, true);
        back.setGravity(Gravity.CENTER);
        back.setBackground(Ui.roundStroke(this, 0xCC1A2735, 8, 0x334FC3F7, 1));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(34), dp(26));
        blp.setMargins(dp(2), 0, 0, 0);
        row1.addView(back, blp);

        for (int i = 0; i < IDS.length; i++) {
            final String id = IDS[i];
            TextView chip = text(CHIP_TEXT[i], 11, Ui.TEXT, true);
            chip.setGravity(Gravity.CENTER);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    sel = id;
                    Prefs.setSelected(SettingsActivity.this, id);
                    refreshPanel();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(40), dp(26));
            lp.setMargins(dp(2), 0, 0, 0);
            row1.addView(chip, lp);
            chips[i] = chip;
        }

        curveRow = text("曲线", 11, Ui.ACCENT, true);
        curveRow.setGravity(Gravity.CENTER);
        curveRow.setBackground(Ui.round(this, Ui.CARD2, 8));
        curveRow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openCurveDialog(); }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(40), dp(26));
        clp.setMargins(dp(4), 0, 0, 0);
        row1.addView(curveRow, clp);

        TextView exp = text("导出", 11, Ui.SUB, true);
        exp.setGravity(Gravity.CENTER);
        exp.setBackground(Ui.roundStroke(this, 0xCC1A2735, 8, 0x33FFFFFF, 1));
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
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(dp(40), dp(26));
        elp.setMargins(dp(2), 0, 0, 0);
        row1.addView(exp, elp);

        TextView imp = text("导入", 11, Ui.SUB, true);
        imp.setGravity(Gravity.CENTER);
        imp.setBackground(Ui.roundStroke(this, 0xCC1A2735, 8, 0x33FFFFFF, 1));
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
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(40), dp(26));
        ilp.setMargins(dp(2), 0, 0, 0);
        row1.addView(imp, ilp);

        TextView reset = text("重置", 11, Ui.SUB, true);
        reset.setGravity(Gravity.CENTER);
        reset.setBackground(Ui.roundStroke(this, 0xCC1A2735, 8, 0x33FFFFFF, 1));
        reset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Prefs.resetAll(SettingsActivity.this);
                applyBarPos(0f, 0f);
                sel = Prefs.selected(SettingsActivity.this);
                refreshPanel();
            }
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(40), dp(26));
        rlp.setMargins(dp(2), 0, 0, 0);
        row1.addView(reset, rlp);

        top.addView(row1);

        // 第二行：大小 / 透明 滑条
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);

        TextView l1 = text("大小", 11, Ui.SUB, false);
        LinearLayout.LayoutParams l1lp = new LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT);
        l1lp.setMargins(dp(2), 0, 0, 0);
        row2.addView(l1, l1lp);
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
        row2.addView(sizeBar, new LinearLayout.LayoutParams(dp(150), dp(26)));
        sizeVal = text("100%", 10, Ui.TEXT, true);
        sizeVal.setGravity(Gravity.END);
        row2.addView(sizeVal, new LinearLayout.LayoutParams(dp(32), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView l2 = text("透明", 11, Ui.SUB, false);
        LinearLayout.LayoutParams l2lp = new LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT);
        l2lp.setMargins(dp(10), 0, 0, 0);
        row2.addView(l2, l2lp);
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
        row2.addView(alphaBar, new LinearLayout.LayoutParams(dp(150), dp(26)));
        alphaVal = text("86%", 10, Ui.TEXT, true);
        alphaVal.setGravity(Gravity.END);
        row2.addView(alphaVal, new LinearLayout.LayoutParams(dp(32), ViewGroup.LayoutParams.WRAP_CONTENT));

        top.addView(row2);

        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.TOP | Gravity.START;
        tlp.leftMargin = dp(8);
        tlp.topMargin = dp(6);
        root.addView(top, tlp);

        // 恢复面板上次拖到的位置（首帧布局完成后按比例还原并夹在屏幕内）
        root.post(new Runnable() {
            @Override public void run() {
                if (rootRef == null || rootRef.getWidth() <= 0) return;
                applyBarPos(Prefs.barX(SettingsActivity.this) * rootRef.getWidth(),
                        Prefs.barY(SettingsActivity.this) * rootRef.getHeight());
            }
        });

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
