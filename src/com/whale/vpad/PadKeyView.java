package com.whale.vpad;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/**
 * 单个控件的独立小窗视图：只负责绘制 + 消费落在控件区域内的触摸（防止透传给下面的游戏）。
 *
 * 按压/摇杆逻辑不在这里——由 {@link PadTouchController} 根据核心服务（root）上报的
 * 物理触摸屏原始事件流（evdev）统一驱动：
 *   - 手指从屏幕任意位置滑到控件上即触发（悬停触发）；
 *   - 控件以外的屏幕没有任何窗口遮挡，游戏自己的按钮照常由系统原生触达；
 *   - 控件窗口本身收到的触摸只用于校准原始坐标与屏幕坐标的映射关系。
 */
public class PadKeyView extends View {
    public static final int KIND_STEER = 0;
    public static final int KIND_NITRO = 1;
    public static final int KIND_DRIFT = 2;
    public static final int KIND_EMO = 3;
    public static final int KIND_TOGGLE = 4;

    public int kind;
    public boolean hudHidden;

    // 控制器下发的显示状态（控制器在专用触摸线程里改，volatile 保证绘制线程可见）
    private volatile boolean pressed;
    private volatile float knobX, knobY;

    /** 校准回调：把控件窗口里收到的真实屏幕坐标报给控制器，用来对齐原始触摸坐标。 */
    public interface TouchProbe { void onProbe(int action, float screenX, float screenY); }
    public TouchProbe probe;
    /** 控件窗口中心在屏幕上的像素坐标（校准换算用）。 */
    public float screenCx, screenCy;

    private final Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public PadKeyView(Context c) {
        super(c);
        setBackgroundColor(0);
    }

    /** 更新外观状态（按下 / 摇杆偏移 / 眼睛开合）。可从任意线程调用。 */
    public void setVisual(boolean pressed, float knobX, float knobY, boolean hudHidden) {
        this.pressed = pressed;
        this.knobX = knobX;
        this.knobY = knobY;
        this.hudHidden = hudHidden;
        postInvalidate();   // 线程安全（触摸线程也会调到这里）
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
        // 消费掉触摸（本控件窗口范围内的触摸不再传给下面的游戏）；
        // 具体按压/摇杆逻辑由原始触摸事件流统一处理，这里只上报坐标用于校准映射。
        TouchProbe p = probe;
        if (p != null) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE || a == MotionEvent.ACTION_UP) {
                int i = e.getActionIndex();
                float sx = screenCx + (e.getX(i) - getWidth() / 2f);
                float sy = screenCy + (e.getY(i) - getHeight() / 2f);
                p.onProbe(a, sx, sy);
            }
        }
        return true;
    }
}
