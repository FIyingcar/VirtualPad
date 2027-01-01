package com.whale.vpad;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/** 悬浮层里用到的自绘控件：转向摇杆、单色按键、表情键（按下变迷你摇杆）、设置按钮。 */
public final class PadViews {
    private PadViews() {}

    public interface DragListener {
        void onDragStart(View v, float rawX, float rawY);
        void onDrag(View v, float rawX, float rawY);
        void onDragEnd(View v);
    }

    public interface StickListener {
        /** 输出值：x/y ∈ [-1, 1]（已过死区与曲线）。 */
        void onStick(float x, float y);
    }

    public interface ButtonListener {
        void onButton(boolean down);
    }

    public interface AxisListener {
        void onAxis(float x, float y);
    }

    public static abstract class PadView extends View {
        public boolean editMode;
        public boolean selected;
        public DragListener dragListener;
        /** 编辑模式下「按下但没移动就松手」的点击回调（用于选中该控件）。 */
        public Runnable onTap;
        protected final Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean dragging;
        private boolean moved;
        private float downRawX, downRawY;

        public PadView(Context c) {
            super(c);
            setBackgroundColor(0);
        }

        /** 编辑模式下：拖动=移动位置，轻点=选中。返回 true 表示事件已被本逻辑消费。 */
        protected boolean dragStep(MotionEvent e) {
            if (!editMode) return false;
            int a = e.getActionMasked();
            float slop = 6f * getResources().getDisplayMetrics().density;
            if (a == MotionEvent.ACTION_DOWN) {
                dragging = true;
                moved = false;
                downRawX = e.getRawX();
                downRawY = e.getRawY();
                if (dragListener != null) dragListener.onDragStart(this, downRawX, downRawY);
                return true;
            }
            if (dragging && a == MotionEvent.ACTION_MOVE) {
                if (!moved) {
                    float dx = e.getRawX() - downRawX, dy = e.getRawY() - downRawY;
                    if (dx * dx + dy * dy > slop * slop) moved = true;
                }
                if (moved && dragListener != null) dragListener.onDrag(this, e.getRawX(), e.getRawY());
                return true;
            }
            if (dragging && (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL)) {
                dragging = false;
                if (dragListener != null) dragListener.onDragEnd(this);
                if (!moved && a == MotionEvent.ACTION_UP && onTap != null) onTap.run();
                return true;
            }
            return dragging;
        }

        /** 布局编辑时，被选中的控件外圈画一圈琥珀色虚线。 */
        protected void drawSelection(Canvas cv) {
            if (!selected) return;
            float d = getResources().getDisplayMetrics().density;
            float inset = 2.5f * d;
            RectF rf = new RectF(inset, inset, getWidth() - inset, getHeight() - inset);
            float rad = Math.min(getWidth(), getHeight()) * 0.14f;
            pt.setShader(null);
            pt.setStyle(Paint.Style.STROKE);
            pt.setStrokeWidth(2.2f * d);
            pt.setColor(Ui.AMBER);
            pt.setPathEffect(new DashPathEffect(new float[]{7f * d, 5f * d}, 0f));
            cv.drawRoundRect(rf, rad, rad, pt);
            pt.setPathEffect(null);
        }

        /** 按键按下时的轻微触感反馈（走系统触感设置，无需 VIBRATE 权限）。 */
        protected void tapBuzz() {
            try {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            } catch (Throwable t) { /* ignore */ }
        }

        /** 统一的无彩色按键画法：暗底 + 细白圈 + 白字，按下反白。 */
        protected static void drawMonoButton(Canvas cv, Paint pt, float w, float h, String label, boolean pressed, float d) {
            float pad = Math.min(w, h) * 0.075f;
            float cx = w / 2f, cy = h / 2f;
            float r = Math.min(w, h) / 2f - pad;

            pt.setShader(null);
            pt.setStyle(Paint.Style.FILL);
            pt.setColor(pressed ? 0xF2F4F8FB : 0x66101822);
            cv.drawCircle(cx, cy, r, pt);

            pt.setStyle(Paint.Style.STROKE);
            pt.setStrokeWidth(Math.max(1.5f, 1.6f * d));
            pt.setColor(pressed ? 0xFFFFFFFF : 0xD9E9F1F8);
            cv.drawCircle(cx, cy, r, pt);

            if (label != null && !label.isEmpty()) {
                pt.setStyle(Paint.Style.FILL);
                pt.setColor(pressed ? 0xFF0B1118 : 0xFFF4F8FB);
                pt.setTextAlign(Paint.Align.CENTER);
                pt.setTextSize(Math.min(w, h) * (label.length() > 1 ? 0.28f : 0.40f));
                pt.setFakeBoldText(true);
                Paint.FontMetrics fm = pt.getFontMetrics();
                cv.drawText(label, cx, cy - (fm.ascent + fm.descent) / 2f, pt);
                pt.setFakeBoldText(false);
            }
        }
    }

    // ---------------------------------------------------------------- 转向摇杆

    public static class StickView extends PadView {
        public StickListener listener;
        private float[] curve = {0f, 0.25f, 0.5f, 0.75f, 1f};
        private float dz = 0.06f;
        private float knobX, knobY;
        private int activeId = -1;
        private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);

        public StickView(Context c) { super(c); }

        public void setCurve(float[] pts, float deadzone) {
            curve = pts;
            dz = deadzone;
            invalidate();
        }

        @Override protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            float r = Math.min(w, h) / 2f;
            float cx = w / 2f, cy = h / 2f;
            if (r <= 0) return;
            float d = getResources().getDisplayMetrics().density;

            // 底盘
            pt.setShader(null);
            pt.setStyle(Paint.Style.FILL);
            pt.setColor(0x26101822);
            cv.drawCircle(cx, cy, r, pt);

            // 外圈
            pt.setStyle(Paint.Style.STROKE);
            pt.setStrokeWidth(Math.max(2f, 3f * d));
            pt.setColor(0xE6E9F1F8);
            cv.drawCircle(cx, cy, r - pt.getStrokeWidth() / 2f, pt);

            // 内圈 + 十字线
            pt.setStrokeWidth(Math.max(1f, 1.2f * d));
            pt.setColor(0x59E9F1F8);
            cv.drawCircle(cx, cy, r * 0.5f, pt);
            cv.drawLine(cx - r * 0.82f, cy, cx + r * 0.82f, cy, pt);
            cv.drawLine(cx, cy - r * 0.82f, cx, cy + r * 0.82f, pt);

            // 摇杆帽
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

            drawSelection(cv);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (dragStep(e)) return true;
            int action = e.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    activeId = e.getPointerId(0);
                    handle(e.getX(0), e.getY(0));
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    int idx = e.findPointerIndex(activeId);
                    if (idx >= 0) handle(e.getX(idx), e.getY(idx));
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    activeId = -1;
                    knobX = 0;
                    knobY = 0;
                    invalidate();
                    if (listener != null) listener.onStick(0f, 0f);
                    return true;
                default:
                    return true;
            }
        }

        private void handle(float x, float y) {
            int w = getWidth(), h = getHeight();
            float r = Math.min(w, h) / 2f;
            if (r <= 0) return;
            float cx = w / 2f, cy = h / 2f;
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
            invalidate();
            if (listener != null) listener.onStick(ox, oy);
        }
    }

    // ---------------------------------------------------------------- 单色按键

    public static class ButtonView extends PadView {
        public static final int KIND_TEXT = 0;
        public static final int KIND_BOTTLE = 1;   // 氮气：气瓶
        public static final int KIND_BRAKE = 2;    // 漂移：刹车板

        public ButtonListener listener;
        public int kind = KIND_TEXT;
        private boolean pressed;

        public ButtonView(Context c) { super(c); }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float d = getResources().getDisplayMetrics().density;
            if (kind == KIND_BOTTLE) drawBottle(cv, pt, w, h, pressed, d);
            else if (kind == KIND_BRAKE) drawBrake(cv, pt, w, h, pressed, d);
            else drawMonoButton(cv, pt, w, h, null, pressed, d);
            drawSelection(cv);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (dragStep(e)) return true;
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                pressed = true;
                invalidate();
                tapBuzz();
                if (listener != null) listener.onButton(true);
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (pressed) {
                    pressed = false;
                    invalidate();
                    if (listener != null) listener.onButton(false);
                }
                return true;
            }
            return true;
        }

        /**
         * 氮气气瓶：圆形底 + 竖直气瓶（瓶身胶囊、顶部阀杆 + 出气嘴），无彩色白线，按下反白。
         */
        private static void drawBottle(Canvas cv, Paint pt, float w, float h, boolean pressed, float d) {
            float pad = Math.min(w, h) * 0.075f;
            float cx = w / 2f, cy = h / 2f;
            float r = Math.min(w, h) / 2f - pad;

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

            // 瓶身（竖直胶囊）
            float bw = r * 0.62f;             // 瓶身宽
            float top = cy - r * 0.30f;       // 瓶肩
            float bot = cy + r * 0.72f;       // 瓶底
            float rad = bw / 2f;
            RectF body = new RectF(cx - rad, top, cx + rad, bot);
            pt.setStyle(Paint.Style.STROKE);
            pt.setStrokeWidth(Math.max(2f, r * 0.10f));
            cv.drawRoundRect(body, rad, rad, pt);

            // 瓶口 + 阀杆（顶部小 T）
            cv.drawLine(cx, top, cx, top - r * 0.16f, pt);
            cv.drawLine(cx - r * 0.16f, top - r * 0.16f, cx + r * 0.16f, top - r * 0.16f, pt);

            // 瓶身环带（两条横线）
            pt.setStrokeWidth(Math.max(1.2f, r * 0.07f));
            cv.drawLine(cx - rad * 0.82f, cy + r * 0.04f, cx + rad * 0.82f, cy + r * 0.04f, pt);
            cv.drawLine(cx - rad * 0.82f, cy + r * 0.28f, cx + rad * 0.82f, cy + r * 0.28f, pt);
            pt.setStrokeCap(Paint.Cap.BUTT);
        }

        /**
         * 漂移刹车板：圆形底 + 宽扁圆角踏板 + 防滑竖纹，无彩色白线，按下反白。
         */
        private static void drawBrake(Canvas cv, Paint pt, float w, float h, boolean pressed, float d) {
            float pad = Math.min(w, h) * 0.075f;
            float cx = w / 2f, cy = h / 2f;
            float r = Math.min(w, h) / 2f - pad;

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

            // 踏板（宽扁圆角矩形）
            float pw = r * 1.10f;             // 板宽
            float ph = r * 0.92f;             // 板高
            RectF pedal = new RectF(cx - pw / 2f, cy - ph / 2f, cx + pw / 2f, cy + ph / 2f);
            pt.setStyle(Paint.Style.STROKE);
            pt.setStrokeWidth(Math.max(2f, r * 0.10f));
            cv.drawRoundRect(pedal, ph * 0.30f, ph * 0.30f, pt);

            // 防滑竖纹（三条）
            pt.setStrokeWidth(Math.max(1.2f, r * 0.07f));
            for (int i = -1; i <= 1; i++) {
                float x = cx + i * pw * 0.22f;
                cv.drawLine(x, cy - ph * 0.24f, x, cy + ph * 0.24f, pt);
            }
            pt.setStrokeCap(Paint.Cap.BUTT);
        }
    }

    // ---------------------------------------------------------------- 表情键（笑脸，按下变成迷你摇杆）

    public static class EmoKeyView extends PadView {
        public AxisListener listener;
        private static final float DEADZONE = 0.14f;
        private boolean active;
        private int activeId = -1;
        private float knobX, knobY;

        public EmoKeyView(Context c) { super(c); }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float d = getResources().getDisplayMetrics().density;
            if (!active) {
                drawSmiley(cv, pt, w, h, false, d);
            } else {
                float r = Math.min(w, h) / 2f;
                float cx = w / 2f, cy = h / 2f;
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
                // 摇杆帽
                pt.setStyle(Paint.Style.FILL);
                pt.setColor(0xFFF4F8FB);
                cv.drawCircle(cx + knobX, cy + knobY, r * 0.30f, pt);
                pt.setStyle(Paint.Style.STROKE);
                pt.setStrokeWidth(Math.max(1.5f, 1.6f * d));
                pt.setColor(0xFF8A99A8);
                cv.drawCircle(cx + knobX, cy + knobY, r * 0.30f, pt);
            }
            drawSelection(cv);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (dragStep(e)) return true;
            int action = e.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    activeId = e.getPointerId(0);
                    active = true;
                    tapBuzz();
                    handle(e.getX(0), e.getY(0));
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    int idx = e.findPointerIndex(activeId);
                    if (idx >= 0) handle(e.getX(idx), e.getY(idx));
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    activeId = -1;
                    active = false;
                    knobX = 0;
                    knobY = 0;
                    invalidate();
                    if (listener != null) listener.onAxis(0f, 0f);
                    return true;
                default:
                    return true;
            }
        }

        private void handle(float x, float y) {
            int w = getWidth(), h = getHeight();
            float r = Math.min(w, h) / 2f;
            if (r <= 0) return;
            float cx = w / 2f, cy = h / 2f;
            float dx = x - cx, dy = y - cy;
            float dist = (float) Math.sqrt(dx * dx + dy * dy);
            float cl = dist > r ? r / dist : 1f;
            knobX = dx * cl;
            knobY = dy * cl;

            float mag = Math.min(1f, dist / r);
            float ox = 0f, oy = 0f;
            if (mag > DEADZONE && dist > 1e-3f) {
                float out = (mag - DEADZONE) / (1f - DEADZONE);
                ox = dx / dist * out;
                oy = dy / dist * out;
            }
            invalidate();
            if (listener != null) listener.onAxis(ox, oy);
        }

        /** 表情键平时的样子：暗底圆 + 笑脸（两点眼 + 微笑弧线），无彩色白线。 */
        private static void drawSmiley(Canvas cv, Paint pt, float w, float h, boolean pressed, float d) {
            float pad = Math.min(w, h) * 0.075f;
            float cx = w / 2f, cy = h / 2f;
            float r = Math.min(w, h) / 2f - pad;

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

            // 两点眼
            pt.setStyle(Paint.Style.FILL);
            float ey = cy - r * 0.22f;
            float ex = r * 0.26f;
            cv.drawCircle(cx - ex, ey, Math.max(1.6f, r * 0.075f), pt);
            cv.drawCircle(cx + ex, ey, Math.max(1.6f, r * 0.075f), pt);

            // 微笑弧线
            pt.setStyle(Paint.Style.STROKE);
            pt.setStrokeWidth(Math.max(2f, r * 0.09f));
            Path smile = new Path();
            smile.moveTo(cx - r * 0.34f, cy + r * 0.14f);
            smile.quadTo(cx, cy + r * 0.52f, cx + r * 0.34f, cy + r * 0.14f);
            cv.drawPath(smile, pt);
            pt.setStrokeCap(Paint.Cap.BUTT);
        }
    }

    // ---------------------------------------------------------------- 显隐切换按钮（眼睛）

    public static class ToggleView extends PadView {
        public Runnable onToggle;
        public boolean hudHidden;

        public ToggleView(Context c) { super(c); }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            float r = Math.min(w, h) / 2f;
            float cx = w / 2f, cy = h / 2f;
            if (r <= 0) return;
            float d = getResources().getDisplayMetrics().density;

            pt.setShader(null);
            pt.setStyle(Paint.Style.FILL);
            // 闭眼状态用更实的底色，保证在任何游戏画面上都醒目可点
            pt.setColor(hudHidden ? 0xEE1A2430 : 0xAA101822);
            cv.drawCircle(cx, cy, r * 0.92f, pt);
            pt.setStyle(Paint.Style.STROKE);
            pt.setStrokeWidth(Math.max(1f, (hudHidden ? 1.8f : 1.3f) * d));
            pt.setColor(hudHidden ? 0xFFF4F8FB : 0x66FFFFFF);
            cv.drawCircle(cx, cy, r * 0.92f - pt.getStrokeWidth() / 2f, pt);

            // 眼形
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
                // 闭眼：更粗的斜线 + 外圈加亮，一眼能看出"控件已隐藏、点这里恢复"
                pt.setStyle(Paint.Style.STROKE);
                pt.setStrokeWidth(Math.max(2.4f, 2.8f * d));
                cv.drawLine(cx - r * 0.48f, cy - r * 0.48f, cx + r * 0.48f, cy + r * 0.48f, pt);
            }
            pt.setStrokeCap(Paint.Cap.BUTT);
            drawSelection(cv);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            // 编辑模式（布局页）：拖动改位置，轻点切换显隐（走 dragStep 的 onTap）
            if (dragStep(e)) return true;
            // 游戏内：只允许点击切换，不允许拖动
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE
                    || a == MotionEvent.ACTION_CANCEL) {
                return true;
            }
            if (a == MotionEvent.ACTION_UP) {
                tapBuzz();
                if (onToggle != null) onToggle.run();
            }
            return true;
        }
    }

    // ---------------------------------------------------------------- 设置按钮（仅游戏内显示）

    public static class GearView extends PadView {
        public Runnable onTap;
        private float downX, downY;

        public GearView(Context c) { super(c); }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            float r = Math.min(w, h) / 2f;
            float cx = w / 2f, cy = h / 2f;
            if (r <= 0) return;
            float d = getResources().getDisplayMetrics().density;

            pt.setShader(null);
            pt.setStyle(Paint.Style.FILL);
            pt.setColor(0x99101822);
            cv.drawCircle(cx, cy, r * 0.92f, pt);
            pt.setStyle(Paint.Style.STROKE);
            pt.setStrokeWidth(Math.max(1f, 1.2f * d));
            pt.setColor(0x55FFFFFF);
            cv.drawCircle(cx, cy, r * 0.92f - pt.getStrokeWidth() / 2f, pt);

            // 三根滑杆图标（无彩色）
            pt.setStrokeWidth(Math.max(2f, r * 0.09f));
            pt.setColor(0xFFF4F8FB);
            pt.setStrokeCap(Paint.Cap.ROUND);
            float x1 = cx - r * 0.42f, x2 = cx + r * 0.42f;
            float[] ys = {cy - r * 0.30f, cy, cy + r * 0.30f};
            float[] kx = {cx + r * 0.14f, cx - r * 0.16f, cx + r * 0.06f};
            for (int i = 0; i < 3; i++) cv.drawLine(x1, ys[i], x2, ys[i], pt);
            pt.setStyle(Paint.Style.FILL);
            pt.setColor(0xFFF4F8FB);
            for (int i = 0; i < 3; i++) cv.drawCircle(kx[i], ys[i], r * 0.12f, pt);
            pt.setStrokeCap(Paint.Cap.BUTT);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downX = e.getRawX();
                downY = e.getRawY();
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                float dist = (float) Math.sqrt(dx * dx + dy * dy);
                if (dist < 18f * getResources().getDisplayMetrics().density) {
                    if (onTap != null) onTap.run();
                }
                return true;
            }
            return true;
        }
    }
}
