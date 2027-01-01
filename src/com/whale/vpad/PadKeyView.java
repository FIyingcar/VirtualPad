package com.whale.vpad;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * 单个控件的独立小窗视图：每个控件一个恰好包住它的小悬浮窗。
 * 控件之外的屏幕区域没有任何窗口遮挡 → 游戏自己的按钮触摸由系统原生直达。
 */
public class PadKeyView extends View {
    public static final int KIND_STEER = 0;
    public static final int KIND_NITRO = 1;
    public static final int KIND_DRIFT = 2;
    public static final int KIND_EMO = 3;
    public static final int KIND_TOGGLE = 4;

    /** 表情键：点按 = 右摇杆拨一下切换表情；长按 = 按住 Y 键(bit4) 触发表情。 */
    private static final int BTN_EMO_Y = 4;
    private static final long EMO_HOLD_MS = 420;

    public int kind;
    public int bit;            // 按钮 HID 位
    public boolean hudHidden;  // 眼睛图标画「闭眼」用

    // 回调（由 OverlayService 注入）
    public PadViews.ButtonListener button;
    public PadViews.StickListener steer;
    public PadViews.AxisListener emo;
    public Runnable onToggle;

    private float[] curve = {0f, 0.25f, 0.5f, 0.75f, 1f};
    private float dz = 0.06f;

    private boolean pressed;
    private float knobX, knobY;
    private int activePid = -1;
    private boolean longFired, cancelled, toggleDone;
    private float downX, downY;

    private final Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable emoHold = new Runnable() {
        @Override public void run() {
            if (kind == KIND_EMO && activePid >= 0 && !cancelled) {
                longFired = true;
                if (button != null) button.onButton(BTN_EMO_Y, true);
                invalidate();
            }
        }
    };

    public PadKeyView(Context c) {
        super(c);
        setBackgroundColor(0);
    }

    public void setCurve(float[] c, float deadzone) {
        curve = c;
        dz = deadzone;
    }

    private void buzz() {
        try { performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable t) { /* ignore */ }
    }

    private float radius() {
        return getWidth() / 2f - edgePad();
    }

    private float edgePad() {
        return 6f * getResources().getDisplayMetrics().density;
    }

    @Override protected void onDraw(Canvas cv) {
        float d = getResources().getDisplayMetrics().density;
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float r = radius();
        if (r <= 0) return;
        switch (kind) {
            case KIND_STEER:
                PadViews.drawStick(cv, pt, knobPaint, cx, cy, r, knobX, knobY, d);
                break;
            case KIND_NITRO:
                PadViews.drawBottle(cv, pt, cx, cy, r, pressed, d);
                break;
            case KIND_DRIFT:
                PadViews.drawBrake(cv, pt, cx, cy, r, pressed, d);
                break;
            case KIND_EMO:
                PadViews.drawSmiley(cv, pt, cx, cy, r, pressed, d);
                break;
            case KIND_TOGGLE:
                PadViews.drawEye(cv, pt, cx, cy, r, hudHidden, d);
                break;
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                activePid = e.getPointerId(0);
                handleDown(e.getX(0), e.getY(0));
                return true;
            case MotionEvent.ACTION_MOVE: {
                int idx = e.findPointerIndex(activePid);
                if (idx >= 0) handleMove(e.getX(idx), e.getY(idx));
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                int idx = e.findPointerIndex(activePid);
                if (idx >= 0) handleUp(e.getX(idx), e.getY(idx));
                activePid = -1;
                return true;
            }
            default:
                return true;
        }
    }

    private void handleDown(float x, float y) {
        switch (kind) {
            case KIND_STEER:
                updateKnob(x, y);
                break;
            case KIND_NITRO:
            case KIND_DRIFT:
                pressed = true;
                buzz();
                if (button != null) button.onButton(bit, true);
                invalidate();
                break;
            case KIND_EMO:
                pressed = true;
                longFired = false;
                cancelled = false;
                downX = x;
                downY = y;
                buzz();
                h.removeCallbacks(emoHold);
                h.postDelayed(emoHold, EMO_HOLD_MS);
                invalidate();
                break;
            case KIND_TOGGLE:
                buzz();
                toggleDone = true;
                if (onToggle != null) onToggle.run();
                break;
        }
    }

    private void handleMove(float x, float y) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        switch (kind) {
            case KIND_STEER: {
                float rad = radius() + 8f;
                float dx = x - cx, dy = y - cy;
                if (dx * dx + dy * dy > rad * rad) {
                    // 移出范围：松手归零
                    knobX = 0;
                    knobY = 0;
                    if (steer != null) steer.onStick(0f, 0f);
                } else {
                    updateKnob(x, y);
                }
                break;
            }
            case KIND_NITRO:
            case KIND_DRIFT: {
                boolean in = x >= 0 && y >= 0 && x <= getWidth() && y <= getHeight();
                if (!in && pressed) {
                    pressed = false;
                    if (button != null) button.onButton(bit, false);
                    invalidate();
                }
                break;
            }
            case KIND_EMO: {
                if (!longFired && !cancelled) {
                    float mdx = x - downX, mdy = y - downY;
                    float slop = 24f * getResources().getDisplayMetrics().density;
                    if (mdx * mdx + mdy * mdy > slop * slop) {
                        cancelled = true;
                        h.removeCallbacks(emoHold);
                    }
                }
                break;
            }
        }
    }

    private void handleUp(float x, float y) {
        h.removeCallbacks(emoHold);
        switch (kind) {
            case KIND_STEER:
                knobX = 0;
                knobY = 0;
                if (steer != null) steer.onStick(0f, 0f);
                invalidate();
                break;
            case KIND_NITRO:
            case KIND_DRIFT:
                if (pressed) {
                    pressed = false;
                    if (button != null) button.onButton(bit, false);
                    invalidate();
                }
                break;
            case KIND_EMO:
                if (pressed) {
                    pressed = false;
                    if (longFired) {
                        longFired = false;
                        if (button != null) button.onButton(BTN_EMO_Y, false);
                    } else if (!cancelled) {
                        // 点按：右摇杆向右拨一下再回中 = 切换表情
                        if (emo != null) emo.onAxis(0.9f, 0f);
                        h.postDelayed(new Runnable() {
                            @Override public void run() {
                                if (emo != null) emo.onAxis(0f, 0f);
                            }
                        }, 110);
                    }
                    cancelled = false;
                    invalidate();
                }
                break;
            case KIND_TOGGLE:
                toggleDone = false;
                break;
        }
    }

    private void updateKnob(float x, float y) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float r = radius();
        float dx = x - cx, dy = y - cy;
        float dist = (float) Math.sqrt(dx * dx + dy * dy);
        float cl = dist > r ? r / dist : 1f;
        knobX = dx * cl;
        knobY = dy * cl;
        float mag = Math.min(1f, dist / r);
        float out = Prefs.evalCurve(curve, dz, mag);
        float ox = 0f, oy = 0f;
        if (dist > 1e-3f) {
            ox = dx / dist * out;
            oy = dy / dist * out;
        }
        if (steer != null) steer.onStick(ox, oy);
        invalidate();
    }
}
