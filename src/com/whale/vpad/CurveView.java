package com.whale.vpad;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * 转向曲线编辑器：横轴=摇杆推出比例（0..1，红色区为死区），纵轴=输出转向量（0..1）。
 * 5 个控制点里首尾固定，中间 3 个可上下拖动，画的是分段线性曲线。
 */
public class CurveView extends View {
    public interface OnChange {
        void onChanged(float[] pts);
    }

    public OnChange onChange;
    public float deadzone = 0.06f;

    private final float[] pts = {0f, 0.25f, 0.5f, 0.75f, 1f};
    private int drag = -1;
    private final Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF chart = new RectF();
    private final float d;

    public CurveView(Context c) {
        super(c);
        d = c.getResources().getDisplayMetrics().density;
    }

    public void setCurve(float[] p) {
        if (p != null && p.length == 5) System.arraycopy(p, 0, pts, 0, 5);
        pts[0] = 0f;
        pts[4] = 1f;
        invalidate();
    }

    private float pointX(int i, float cw) {
        float t = i / 4f;
        return chart.left + cw * (deadzone + (1f - deadzone) * t);
    }

    @Override protected void onDraw(Canvas cv) {
        float w = getWidth(), h = getHeight();
        float pad = 12f * d;
        chart.set(pad, pad, w - pad, h - pad);
        float cw = chart.width(), ch = chart.height();
        if (cw <= 0 || ch <= 0) return;

        pt.setStyle(Paint.Style.FILL);
        pt.setColor(0xFF0E1620);
        cv.drawRoundRect(chart, 10f * d, 10f * d, pt);

        // 网格
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(1f);
        pt.setColor(0x1AFFFFFF);
        for (int i = 1; i < 4; i++) {
            float gx = chart.left + cw * i / 4f;
            float gy = chart.top + ch * i / 4f;
            cv.drawLine(gx, chart.top, gx, chart.bottom, pt);
            cv.drawLine(chart.left, gy, chart.right, gy, pt);
        }
        pt.setColor(0x33FFFFFF);
        cv.drawRoundRect(chart, 10f * d, 10f * d, pt);

        // 死区
        float dzx = chart.left + cw * deadzone;
        pt.setStyle(Paint.Style.FILL);
        pt.setColor(0x2EF87171);
        cv.drawRect(chart.left + 1f, chart.top + 1f, dzx, chart.bottom - 1f, pt);

        // 曲线
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(2.6f * d);
        pt.setStrokeCap(Paint.Cap.ROUND);
        pt.setColor(Ui.ACCENT);
        Path path = new Path();
        path.moveTo(chart.left, chart.bottom);
        path.lineTo(dzx, chart.bottom);
        for (int i = 0; i <= 80; i++) {
            float t = i / 80f;
            float r = deadzone + t * (1f - deadzone);
            float y = Prefs.evalCurve(pts, deadzone, r);
            path.lineTo(chart.left + cw * r, chart.bottom - ch * y);
        }
        cv.drawPath(path, pt);
        pt.setStrokeCap(Paint.Cap.BUTT);

        // 控制点
        pt.setStyle(Paint.Style.FILL);
        float rad = 7f * d;
        for (int i = 0; i < 5; i++) {
            float x = pointX(i, cw);
            float y = chart.bottom - ch * pts[i];
            if (i == drag) {
                pt.setColor(Ui.AMBER);
                cv.drawCircle(x, y, rad * 1.45f, pt);
            }
            pt.setColor(i == 0 || i == 4 ? 0x88FFFFFF : 0xFFFFFFFF);
            cv.drawCircle(x, y, i == 0 || i == 4 ? rad * 0.7f : rad, pt);
        }

        pt.setStyle(Paint.Style.FILL);
        pt.setColor(0x80A9BCCD);
        pt.setTextSize(10f * d);
        pt.setTextAlign(Paint.Align.LEFT);
        cv.drawText("转向输出", chart.left + 8f * d, chart.top + 15f * d, pt);
        pt.setTextAlign(Paint.Align.RIGHT);
        cv.drawText("摇杆推出", chart.right - 8f * d, chart.bottom - 7f * d, pt);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float cw = chart.width(), ch = chart.height();
        if (cw <= 0 || ch <= 0) return true;
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            float x = e.getX(), y = e.getY();
            int best = -1;
            float bestD = Float.MAX_VALUE;
            for (int i = 1; i <= 3; i++) {
                float px = pointX(i, cw);
                float py = chart.bottom - ch * pts[i];
                float dist = (float) Math.hypot(x - px, y - py);
                if (dist < bestD) {
                    bestD = dist;
                    best = i;
                }
            }
            if (bestD < 42f * d) {
                drag = best;
                invalidate();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE && drag > 0) {
            float y = (chart.bottom - e.getY()) / ch;
            if (y < 0f) y = 0f;
            if (y > 1f) y = 1f;
            float lo = pts[drag - 1];
            float hi = pts[drag + 1];
            if (y < lo) y = lo;
            if (y > hi) y = hi;
            pts[drag] = y;
            invalidate();
            return true;
        }
        if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && drag > 0) {
            drag = -1;
            invalidate();
            if (onChange != null) {
                float[] copy = new float[5];
                System.arraycopy(pts, 0, copy, 0, 5);
                onChange.onChanged(copy);
            }
            return true;
        }
        return true;
    }
}
