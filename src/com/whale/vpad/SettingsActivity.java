package com.whale.vpad;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.HashMap;

/**
 * 布局页（横屏沉浸）。直接拖控件改位置、轻点选中；顶部是可拖动的工具面板。
 * 编辑用的控件视图就长在本页的窗口里，不在游戏悬浮层里（悬浮层在布局页前台时被收起）。
 */
public class SettingsActivity extends Activity {
    private static final String[] CHIP_TEXT = {"转向", "漂移", "氮气", "表情", "眼睛"};

    private final HashMap<String, ControlView> views = new HashMap<>();
    private final TextView[] chips = new TextView[Control.ALL.length];

    private FrameLayout rootRef;
    private FrameLayout layerRef;
    private LinearLayout topRef;

    private String sel;
    private SeekBar sizeBar, alphaBar;
    private TextView sizeVal, alphaVal, curveBtn;
    private boolean binding = false;

    // ------------------------------------------------------------ 面板拖动

    private final View.OnTouchListener barDrag = new View.OnTouchListener() {
        float sx, sy, bx, by;

        @Override public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    sx = e.getRawX();
                    sy = e.getRawY();
                    bx = topRef.getTranslationX();
                    by = topRef.getTranslationY();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    applyBarPos(bx + e.getRawX() - sx, by + e.getRawY() - sy);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (rootRef != null && rootRef.getWidth() > 0 && topRef != null) {
                        Prefs.setBarPos(SettingsActivity.this,
                                topRef.getTranslationX() / rootRef.getWidth(),
                                topRef.getTranslationY() / rootRef.getHeight());
                    }
                    return true;
                default:
                    return false;
            }
        }
    };

    /** 状态栏高度（像素）；ColorOS 横屏也可能保留状态栏，面板不许钻到它下面。 */
    private int statusBarPx() {
        try {
            int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) return getResources().getDimensionPixelSize(id);
        } catch (Throwable ignored) { }
        return 0;
    }

    /** 把面板移到 (tx, ty) 并夹在屏幕内。 */
    private void applyBarPos(float tx, float ty) {
        if (topRef == null || rootRef == null) return;
        int rw = rootRef.getWidth(), rh = rootRef.getHeight();
        if (rw <= 0 || rh <= 0 || topRef.getWidth() <= 0) return;
        float minX = -topRef.getLeft(), maxX = rw - topRef.getWidth() - topRef.getLeft();
        float minY = -topRef.getTop() + statusBarPx(), maxY = rh - topRef.getHeight() - topRef.getTop();
        if (tx < minX) tx = minX;
        if (tx > maxX) tx = maxX;
        if (ty < minY) ty = minY;
        if (ty > maxY) ty = maxY;
        topRef.setTranslationX(tx);
        topRef.setTranslationY(ty);
    }

    // ------------------------------------------------------------ 生命周期

    private int dp(float v) { return Ui.dp(this, v); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        immerse();
        sel = Prefs.selected(this);
        Prefs.sp(this).registerOnSharedPreferenceChangeListener(selListener);
        setContentView(buildUi());
        syncAll();
    }

    @Override protected void onResume() {
        super.onResume();
        OverlayService.editorVisible = true;
        // 立刻把游戏控件收起来（不等巡检周期），顺便让面板能盖在编辑层上
        if (OverlayService.inst != null) OverlayService.inst.collapseNow();
        // 编辑页必须能看到全部控件：进来时自动取消隐藏（眼睛丢了的兜底）
        if (Prefs.hudHidden(this)) Prefs.setHudHidden(this, false);
        syncAll();
        if (OverlayService.inst == null) {
            try {
                if (Build.VERSION.SDK_INT >= 26) {
                    startForegroundService(new Intent(this, OverlayService.class));
                } else {
                    startService(new Intent(this, OverlayService.class));
                }
            } catch (Exception ignored) { }
        }
    }

    @Override protected void onPause() {
        OverlayService.editorVisible = false;
        OverlayService.dialogOpen = false;
        super.onPause();
    }

    @Override protected void onDestroy() {
        try {
            Prefs.sp(this).unregisterOnSharedPreferenceChangeListener(selListener);
        } catch (Exception ignored) { }
        super.onDestroy();
    }

    private void immerse() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) immerse();
    }

    // ------------------------------------------------------------ 配置同步

    private final SharedPreferences.OnSharedPreferenceChangeListener selListener =
            new SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override public void onSharedPreferenceChanged(SharedPreferences sp, String key) {
                    if (key == null) return;
                    if (!"sel".equals(key) && !"hud_hidden".equals(key)
                            && !key.startsWith("sc_") && !key.startsWith("al_")
                            && !key.startsWith("px_") && !key.startsWith("py_")) return;
                    runOnUiThread(new Runnable() {
                        @Override public void run() { syncAll(); }
                    });
                }
            };

    /** 任何相关参数变化后：刷新页签/滑条，重新摆放编辑层的控件。 */
    private void syncAll() {
        sel = Prefs.selected(this);
        if (sizeBar == null) return;
        binding = true;
        for (int i = 0; i < Control.ALL.length; i++) {
            boolean on = Control.ALL[i].equals(sel);
            chips[i].setTextColor(on ? Ui.ACCENT_DARK : Ui.SUB);
            chips[i].setBackground(Ui.round(this, on ? Ui.ACCENT : 0xFF1A2735, 9));
        }
        sizeBar.setProgress(Math.round((Prefs.scale(this, sel) - 0.5f) / 1.5f * 150f));
        sizeVal.setText(Math.round(Prefs.scale(this, sel) * 100) + "%");
        alphaBar.setProgress(Math.max(0, Math.min(65,
                Math.round((Prefs.alpha(this, sel) - 0.35f) / 0.65f * 65f))));
        alphaVal.setText(Math.round(Prefs.alpha(this, sel) * 100) + "%");
        curveBtn.setVisibility(Control.STEER.equals(sel) ? View.VISIBLE : View.GONE);
        binding = false;
        layoutControls();
    }

    /** 按 prefs 把编辑层的每个控件摆到对应位置与大小。 */
    private void layoutControls() {
        if (layerRef == null) return;
        int lw = layerRef.getWidth(), lh = layerRef.getHeight();
        if (lw <= 0 || lh <= 0) return;
        int pad = Math.round(8f * getResources().getDisplayMetrics().density);
        for (String id : Control.ALL) {
            ControlView v = views.get(id);
            if (v == null) continue;
            int win = Prefs.sizePx(this, id) + pad * 2;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
            if (lp == null) {
                lp = new FrameLayout.LayoutParams(win, win);
            } else {
                lp.width = win;
                lp.height = win;
            }
            lp.leftMargin = Math.round(Prefs.posX(this, id) * lw - win / 2f);
            lp.topMargin = Math.round(Prefs.posY(this, id) * lh - win / 2f);
            v.setLayoutParams(lp);
            v.setAlpha(Prefs.alpha(this, id));
            v.setSelected(id.equals(sel));
        }
    }

    private void select(String id) {
        if (id.equals(sel)) return;
        sel = id;
        Prefs.setSelected(this, id);
        syncAll();
    }

    // ------------------------------------------------------------ 界面

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setIncludeFontPadding(false);
        return t;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        rootRef = root;

        // 编辑层：每个控件一个小视图，位置/大小即游戏里的实际值
        final FrameLayout layer = new FrameLayout(this);
        layerRef = layer;
        root.addView(layer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        layer.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                  int ol, int ot, int or_, int ob) {
                if ((r - l) != (or_ - ol) || (b - t) != (ob - ot)) layoutControls();
            }
        });

        int pad = Math.round(8f * getResources().getDisplayMetrics().density);
        for (final String id : Control.ALL) {
            ControlView v = new ControlView(this, Control.kindOf(id), false);
            v.setAlpha(Prefs.alpha(this, id));
            v.setOnTouchListener(new ControlDrag(id, v));
            layer.addView(v, new FrameLayout.LayoutParams(
                    Prefs.sizePx(this, id) + pad * 2, Prefs.sizePx(this, id) + pad * 2));
            views.put(id, v);
        }

        // 底部提示
        TextView hint = text("拖动控件改位置 · 轻点选中 · 拖面板把手移面板", 11, 0xFF7C90A3, false);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(10);
        root.addView(hint, hlp);

        // 可拖动面板
        root.addView(buildPanel(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START));

        root.post(new Runnable() {
            @Override public void run() {
                if (rootRef == null || rootRef.getWidth() <= 0) return;
                applyBarPos(Prefs.barX(SettingsActivity.this) * rootRef.getWidth(),
                        Prefs.barY(SettingsActivity.this) * rootRef.getHeight());
            }
        });
        return root;
    }

    /** 拖动一个控件：按下即选中，移动超过阈值则跟手摆位，松手写回配置。 */
    private final class ControlDrag implements View.OnTouchListener {
        private final String id;
        private final ControlView v;
        private float downX, downY, startFx, startFy;
        private boolean moved;

        ControlDrag(String id, ControlView v) {
            this.id = id;
            this.v = v;
        }

        @Override public boolean onTouch(View view, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    startFx = Prefs.posX(SettingsActivity.this, id);
                    startFy = Prefs.posY(SettingsActivity.this, id);
                    moved = false;
                    select(id);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!moved) {
                        float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                        float slop = dp(4);
                        if (dx * dx + dy * dy > slop * slop) moved = true;
                    }
                    if (moved) {
                        int lw = layerRef.getWidth(), lh = layerRef.getHeight();
                        if (lw <= 0 || lh <= 0) return true;
                        moveView(clamp01(startFx + (e.getRawX() - downX) / lw),
                                clamp01(startFy + (e.getRawY() - downY) / lh));
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (moved) {
                        int lw = layerRef.getWidth(), lh = layerRef.getHeight();
                        if (lw > 0 && lh > 0) {
                            Prefs.setPos(SettingsActivity.this, id,
                                    clamp01(startFx + (e.getRawX() - downX) / lw),
                                    clamp01(startFy + (e.getRawY() - downY) / lh));
                        }
                    }
                    moved = false;
                    return true;
                default:
                    return false;
            }
        }

        /** 拖动过程中只挪视图，不写配置（避免每帧写 prefs 触发重建/抖动）。 */
        private void moveView(float fx, float fy) {
            int lw = layerRef.getWidth(), lh = layerRef.getHeight();
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
            if (lp == null) return;
            int win = lp.width;
            lp.leftMargin = Math.round(fx * lw - win / 2f);
            lp.topMargin = Math.round(fy * lh - win / 2f);
            v.setLayoutParams(lp);
        }
    }

    private static float clamp01(float v) {
        if (v < 0f) return 0f;
        if (v > 1f) return 1f;
        return v;
    }

    // ------------------------------------------------------------ 顶部面板

    private View buildPanel() {
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setBackground(Ui.roundStroke(this, 0xE6141D28, 12, 0x554FC3F7, 1));
        top.setPadding(dp(5), dp(4), dp(5), dp(4));
        top.setOnTouchListener(barDrag);
        topRef = top;

        // ---- 第一行：把手 / 返回 / 页签 / 曲线 / 导出 / 导入 / 重置
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        TextView grip = text("≡", 15, Ui.SUB, true);
        grip.setGravity(Gravity.CENTER);
        grip.setOnTouchListener(barDrag);
        row1.addView(grip, new LinearLayout.LayoutParams(dp(22), dp(26)));

        TextView back = text("‹", 16, Ui.ACCENT, true);
        back.setGravity(Gravity.CENTER);
        back.setBackground(Ui.roundStroke(this, 0xCC1A2735, 8, 0x334FC3F7, 1));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(34), dp(26));
        blp.setMargins(dp(2), 0, 0, 0);
        row1.addView(back, blp);

        for (int i = 0; i < Control.ALL.length; i++) {
            final String id = Control.ALL[i];
            TextView chip = text(CHIP_TEXT[i], 11, Ui.TEXT, true);
            chip.setGravity(Gravity.CENTER);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { select(id); }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(42), dp(26));
            lp.setMargins(dp(2), 0, 0, 0);
            row1.addView(chip, lp);
            chips[i] = chip;
        }

        curveBtn = text("曲线", 11, Ui.ACCENT, true);
        curveBtn.setGravity(Gravity.CENTER);
        curveBtn.setBackground(Ui.round(this, Ui.CARD2, 8));
        curveBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openCurveDialog(); }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(40), dp(26));
        clp.setMargins(dp(5), 0, 0, 0);
        row1.addView(curveBtn, clp);

        TextView exp = text("导出", 11, Ui.SUB, true);
        exp.setGravity(Gravity.CENTER);
        exp.setBackground(Ui.roundStroke(this, 0xCC1A2735, 8, 0x33FFFFFF, 1));
        exp.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String json = Prefs.exportLayout(SettingsActivity.this);
                if (json == null) { toast("导出失败"); return; }
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("vpad_layout", json));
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
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    ClipData cd = cm.getPrimaryClip();
                    if (cd == null || cd.getItemCount() == 0) { toast("剪贴板是空的"); return; }
                    String json = String.valueOf(cd.getItemAt(0).getText());
                    if (Prefs.importLayout(SettingsActivity.this, json)) {
                        toast("布局已导入");
                        syncAll();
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
                syncAll();
                toast("已恢复默认布局");
            }
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(40), dp(26));
        rlp.setMargins(dp(2), 0, 0, 0);
        row1.addView(reset, rlp);

        top.addView(row1);

        // ---- 第二行：大小 / 透明 滑条
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);

        TextView l1 = text("大小", 11, Ui.SUB, false);
        LinearLayout.LayoutParams l1lp = new LinearLayout.LayoutParams(dp(30), ViewGroup.LayoutParams.WRAP_CONTENT);
        l1lp.setMargins(dp(3), 0, 0, 0);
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
        row2.addView(sizeVal, new LinearLayout.LayoutParams(dp(34), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView l2 = text("透明", 11, Ui.SUB, false);
        LinearLayout.LayoutParams l2lp = new LinearLayout.LayoutParams(dp(30), ViewGroup.LayoutParams.WRAP_CONTENT);
        l2lp.setMargins(dp(12), 0, 0, 0);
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
        row2.addView(alphaVal, new LinearLayout.LayoutParams(dp(34), ViewGroup.LayoutParams.WRAP_CONTENT));

        top.addView(row2);
        return top;
    }

    private void tintSeek(SeekBar sb) {
        sb.setProgressTintList(ColorStateList.valueOf(Ui.ACCENT));
        sb.setThumbTintList(ColorStateList.valueOf(Ui.ACCENT));
        sb.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF243241));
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
        titleRow.addView(text("转向曲线", 15, Ui.TEXT, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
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
        dzRow.addView(text("死区", 11, Ui.SUB, false),
                new LinearLayout.LayoutParams(dp(42), ViewGroup.LayoutParams.WRAP_CONTENT));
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
                {0f, 0.16f, 0.42f, 0.72f, 1f},
                {0f, 0.25f, 0.5f, 0.75f, 1f},
                {0f, 0.0625f, 0.25f, 0.5625f, 1f},
                {0f, 0.5f, 0.7071f, 0.866f, 1f},
                {0f, 0.1f, 0.5f, 0.9f, 1f}
        };
        for (int i = 0; i < names.length; i++) {
            final float[] ps = presets[i];
            TextView btn = text(names[i], 12, Ui.TEXT, true);
            btn.setGravity(Gravity.CENTER);
            btn.setBackground(Ui.round(this, Ui.CARD2, 10));
            btn.setPadding(0, dp(7), 0, dp(7));
            btn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    cv.setCurve(ps);
                    Prefs.setCurve(SettingsActivity.this, ps);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(3), dp(4), dp(3), 0);
            row.addView(btn, lp);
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
