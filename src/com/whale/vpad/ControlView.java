package com.whale.vpad;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/**
 * 单个控件的小窗视图：只负责画自己，并反映引擎下发的按下 / 摇杆偏移状态。
 * 触摸逻辑不在这里——由 {@link PadEngine} 读原始触点帧统一驱动。
 */
public class ControlView extends View {
    public final int kind;

    private volatile boolean pressed;
    private volatile float knobX, knobY;
    private volatile boolean hudHidden;
    private volatile boolean selected;   // 布局页里的选中虚线框

    private final Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public ControlView(Context c, int kind, boolean hudHidden) {
        super(c);
        this.kind = kind;
        this.hudHidden = hudHidden;
        setBackgroundColor(0);
    }

    /** 引擎回调（可来自触摸线程）：按下 / 摇杆偏移。 */
    public void setVisual(boolean pressed, float knobX, float knobY) {
        this.pressed = pressed;
        this.knobX = knobX;
        this.knobY = knobY;
        postInvalidate();
    }

    public void setHudHidden(boolean h) {
        hudHidden = h;
        postInvalidate();
    }

    public void setSelected(boolean s) {
        selected = s;
        postInvalidate();
    }

    /** 圆形控件的绘制留边（与悬浮窗加的 pad 对应）。 */
    public static float edgePad(Context c) {
        return 6f * c.getResources().getDisplayMetrics().density;
    }

    private float radius() {
        return getWidth() / 2f - edgePad(getContext());
    }

    @Override protected void onDraw(Canvas cv) {
        float d = getResources().getDisplayMetrics().density;
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float r = radius();
        if (r <= 0) return;
        switch (kind) {
            case Control.KIND_STEER:
                Icons.drawSteer(cv, pt, knobPaint, cx, cy, r, knobX, knobY, d);
                break;
            case Control.KIND_NITRO:
                Icons.drawNitro(cv, pt, cx, cy, r, pressed, d);
                break;
            case Control.KIND_DRIFT:
                Icons.drawDrift(cv, pt, cx, cy, r, pressed, d);
                break;
            case Control.KIND_EMO:
                Icons.drawEmo(cv, pt, cx, cy, r, pressed, d);
                break;
            case Control.KIND_TOGGLE:
                Icons.drawEye(cv, pt, cx, cy, r, hudHidden, d);
                break;
            default:
                break;
        }
        if (selected) {
            Icons.drawSelection(cv, pt, cx - r, cy - r, cx + r, cy + r, d);
        }
    }
}
