package com.whale.vpad;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * 全屏悬浮层的自绘工具：所有控件绘制均为静态函数，由 PadOverlayView 统一调用。
 * 无彩色设计：暗底 + 细白线，按下反白。
 */
public final class PadViews {
    private PadViews() {}

    public interface ButtonListener {
        void onButton(int bit, boolean down);
    }

    public interface StickListener {
        /** 输出值：x/y ∈ [-1, 1]（已过死区与曲线）。 */
        void onStick(float x, float y);
    }

    public interface AxisListener {
        void onAxis(float x, float y);
    }

    // ---------------------------------------------------------------- 通用

    /** 编辑模式下被选中控件外圈的琥珀色虚线。 */
    public static void drawSelection(Canvas cv, Paint pt, float l, float t, float r, float b, boolean on, float d) {
        if (!on) return;
        float inset = 2.5f * d;
        RectF rf = new RectF(l + inset, t + inset, r - inset, b - inset);
        float rad = Math.min(r - l, b - t) * 0.14f;
        pt.setShader(null);
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(2.2f * d);
        pt.setColor(Ui.AMBER);
        android.graphics.DashPathEffect de = new android.graphics.DashPathEffect(new float[]{7f * d, 5f * d}, 0f);
        pt.setPathEffect(de);
        cv.drawRoundRect(rf, rad, rad, pt);
        pt.setPathEffect(null);
    }

    // ---------------------------------------------------------------- 转向摇杆

    /** 转向摇杆：底盘 + 外圈 + 十字 + 摇杆帽。 */
    public static void drawStick(Canvas cv, Paint pt, Paint knob, float cx, float cy, float r,
                                 float knobX, float knobY, float d) {
        pt.setShader(null);
        pt.setStyle(Paint.Style.FILL);
        pt.setColor(0x26101822);
        cv.drawCircle(cx, cy, r, pt);
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(Math.max(2f, 3f * d));
        pt.setColor(0xE6E9F1F8);
        cv.drawCircle(cx, cy, r - pt.getStrokeWidth() / 2f, pt);
        pt.setStrokeWidth(Math.max(1f, 1.2f * d));
        pt.setColor(0x59E9F1F8);
        cv.drawCircle(cx, cy, r * 0.5f, pt);
        cv.drawLine(cx - r * 0.82f, cy, cx + r * 0.82f, cy, pt);
        cv.drawLine(cx, cy - r * 0.82f, cx, cy + r * 0.82f, pt);
        float kr = r * 0.30f;
        float kx = cx + knobX, ky = cy + knobY;
        knob.setShader(new RadialGradient(kx - kr * 0.3f, ky - kr * 0.35f, kr * 1.6f,
                0xFFF4F8FB, 0xFFB9C7D4, Shader.TileMode.CLAMP));
        knob.setStyle(Paint.Style.FILL);
        cv.drawCircle(kx, ky, kr, knob);
        pt.setShader(null);
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(Math.max(1.5f, 1.8f * d));
        pt.setColor(0xE6FFFFFF);
        cv.drawCircle(kx, ky, kr, pt);
    }

    /** 表情键：暗底圆 + 笑脸（两点眼 + 微笑弧线）。 */
    public static void drawSmiley(Canvas cv, Paint pt, float cx, float cy, float r, boolean pressed, float d) {
        pt.setShader(null);
        pt.setStyle(Paint.Style.FILL);
        pt.setColor(pressed ? 0xF2F4F8FB : 0x66101822);
        cv.drawCircle(cx, cy, r, pt);
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(Math.max(1.5f, 1.6f * d));
        pt.setColor(pressed ? 0xFFFFFFFF : 0xD9E9F1F8);
        cv.drawCircle(cx, cy, r, pt);
        int line = pressed ? 0xFF0B1118 : 0xFFF4F8FB;
        pt.setColor(line);
        pt.setStrokeCap(Paint.Cap.ROUND);
        pt.setStyle(Paint.Style.FILL);
        float ey = cy - r * 0.22f;
        float ex = r * 0.26f;
        cv.drawCircle(cx - ex, ey, Math.max(1.6f, r * 0.075f), pt);
        cv.drawCircle(cx + ex, ey, Math.max(1.6f, r * 0.075f), pt);
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(Math.max(2f, r * 0.09f));
        Path smile = new Path();
        smile.moveTo(cx - r * 0.34f, cy + r * 0.14f);
        smile.quadTo(cx, cy + r * 0.52f, cx + r * 0.34f, cy + r * 0.14f);
        cv.drawPath(smile, pt);
        pt.setStrokeCap(Paint.Cap.BUTT);
    }

    /** 表情键激活态（按住变迷你摇杆）。 */
    public static void drawEmoStick(Canvas cv, Paint pt, float cx, float cy, float r,
                                    float knobX, float knobY, float d) {
        pt.setShader(null);
        pt.setStyle(Paint.Style.FILL);
        pt.setColor(0x66F4F8FB);
        cv.drawCircle(cx, cy, r * 0.96f, pt);
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(Math.max(1.5f, 1.8f * d));
        pt.setColor(0xFFF4F8FB);
        cv.drawCircle(cx, cy, r * 0.96f - pt.getStrokeWidth() / 2f, pt);
        pt.setStrokeWidth(Math.max(1f, 1.1f * d));
        pt.setColor(0x99F4F8FB);
        cv.drawCircle(cx, cy, r * 0.5f, pt);
        cv.drawLine(cx - r * 0.8f, cy, cx + r * 0.8f, cy, pt);
        cv.drawLine(cx, cy - r * 0.8f, cx, cy + r * 0.8f, pt);
        pt.setStyle(Paint.Style.FILL);
        pt.setColor(0xFFF4F8FB);
        cv.drawCircle(cx + knobX, cy + knobY, r * 0.30f, pt);
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(Math.max(1.5f, 1.6f * d));
        pt.setColor(0xFF8A99A8);
        cv.drawCircle(cx + knobX, cy + knobY, r * 0.30f, pt);
    }

    // ---------------------------------------------------------------- 单色按键

    /** 氮气气瓶：圆形底 + 竖直气瓶（瓶身胶囊、顶部阀杆 + 两道环带）。 */
    public static void drawBottle(Canvas cv, Paint pt, float cx, float cy, float r, boolean pressed, float d) {
        pt.setShader(null);
        pt.setStyle(Paint.Style.FILL);
        pt.setColor(pressed ? 0xF2F4F8FB : 0x66101822);
        cv.drawCircle(cx, cy, r, pt);
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(Math.max(1.5f, 1.6f * d));
        pt.setColor(pressed ? 0xFFFFFFFF : 0xD9E9F1F8);
        cv.drawCircle(cx, cy, r, pt);

        pt.setColor(pressed ? 0xFF0B1118 : 0xFFF4F8FB);
        pt.setStrokeCap(Paint.Cap.ROUND);
        float bw = r * 0.62f;
        float top = cy - r * 0.30f;
        float bot = cy + r * 0.72f;
        float rad = bw / 2f;
        RectF body = new RectF(cx - rad, top, cx + rad, bot);
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(Math.max(2f, r * 0.10f));
        cv.drawRoundRect(body, rad, rad, pt);
        cv.drawLine(cx, top, cx, top - r * 0.16f, pt);
        cv.drawLine(cx - r * 0.16f, top - r * 0.16f, cx + r * 0.16f, top - r * 0.16f, pt);
        pt.setStrokeWidth(Math.max(1.2f, r * 0.07f));
        cv.drawLine(cx - rad * 0.82f, cy + r * 0.04f, cx + rad * 0.82f, cy + r * 0.04f, pt);
        cv.drawLine(cx - rad * 0.82f, cy + r * 0.28f, cx + rad * 0.82f, cy + r * 0.28f, pt);
        pt.setStrokeCap(Paint.Cap.BUTT);
    }

    /** 漂移刹车板：圆形底 + 宽扁圆角踏板 + 防滑竖纹。 */
    public static void drawBrake(Canvas cv, Paint pt, float cx, float cy, float r, boolean pressed, float d) {
        pt.setShader(null);
        pt.setStyle(Paint.Style.FILL);
        pt.setColor(pressed ? 0xF2F4F8FB : 0x66101822);
        cv.drawCircle(cx, cy, r, pt);
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(Math.max(1.5f, 1.6f * d));
        pt.setColor(pressed ? 0xFFFFFFFF : 0xD9E9F1F8);
        cv.drawCircle(cx, cy, r, pt);

        pt.setColor(pressed ? 0xFF0B1118 : 0xFFF4F8FB);
        pt.setStrokeCap(Paint.Cap.ROUND);
        float pw = r * 1.10f;
        float ph = r * 0.92f;
        RectF pedal = new RectF(cx - pw / 2f, cy - ph / 2f, cx + pw / 2f, cy + ph / 2f);
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(Math.max(2f, r * 0.10f));
        cv.drawRoundRect(pedal, ph * 0.30f, ph * 0.30f, pt);
        pt.setStrokeWidth(Math.max(1.2f, r * 0.07f));
        for (int i = -1; i <= 1; i++) {
            float x = cx + i * pw * 0.22f;
            cv.drawLine(x, cy - ph * 0.24f, x, cy + ph * 0.24f, pt);
        }
        pt.setStrokeCap(Paint.Cap.BUTT);
    }

    // ---------------------------------------------------------------- 显隐按钮（眼睛）

    /** 显隐按钮（眼睛）。隐藏状态用高对比样式，保证任何游戏画面上醒目可点。 */
    public static void drawEye(Canvas cv, Paint pt, float cx, float cy, float r, boolean hudHidden, float d) {
        pt.setShader(null);
        pt.setStyle(Paint.Style.FILL);
        pt.setColor(hudHidden ? 0xEE1A2430 : 0xAA101822);
        cv.drawCircle(cx, cy, r * 0.92f, pt);
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(Math.max(1f, (hudHidden ? 1.8f : 1.3f) * d));
        pt.setColor(hudHidden ? 0xFFF4F8FB : 0x66FFFFFF);
        cv.drawCircle(cx, cy, r * 0.92f - pt.getStrokeWidth() / 2f, pt);
        pt.setStrokeWidth(Math.max(1.8f, 2.0f * d));
        pt.setColor(0xFFF4F8FB);
        pt.setStrokeCap(Paint.Cap.ROUND);
        float ew = r * 0.56f, eh = r * 0.30f;
        Path eye = new Path();
        eye.moveTo(cx - ew, cy);
        eye.quadTo(cx, cy - eh * 1.7f, cx + ew, cy);
        eye.quadTo(cx, cy + eh * 1.7f, cx - ew, cy);
        cv.drawPath(eye, pt);
        if (!hudHidden) {
            pt.setStyle(Paint.Style.FILL);
            cv.drawCircle(cx, cy, r * 0.16f, pt);
        } else {
            pt.setStyle(Paint.Style.STROKE);
            pt.setStrokeWidth(Math.max(2.4f, 2.8f * d));
            cv.drawLine(cx - r * 0.48f, cy - r * 0.48f, cx + r * 0.48f, cy + r * 0.48f, pt);
        }
        pt.setStrokeCap(Paint.Cap.BUTT);
    }
}
