package com.whale.vpad;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 全屏悬浮层：单个窗口承载全部控件，统一绘制与多指触摸分派。
 *
 * - 触摸落在控件上：本地处理（转向摇杆 / 按钮按下 / 表情摇杆 / 眼睛切换）；
 * - 手指在屏幕上**滑动经过**按钮：滑入即触发、移出即释放（悬停触发，不用点击）；
 * - 没有落在任何控件上的触摸：原样转发给核心服务的虚拟触摸屏，游戏照常响应；
 * - 编辑模式（布局页）：拖动改位置，轻点选中，触摸不转发。
 */
public class PadOverlayView extends View {
    public static final int K_STEER = 0;
    public static final int K_NITRO = 1;
    public static final int K_DRIFT = 2;
    public static final int K_EMO = 3;
    public static final int K_TOGGLE = 4;

    /** 单个控件运行时状态。 */
    public static class Ctrl {
        String id;
        int kind;
        int bit;             // 按钮的 HID 位
        float fx, fy;        // 中心位置（占屏幕比例）
        int size;            // 边长 px
        float alpha;
        boolean enabled;
        // 运行时
        boolean pressed;
        boolean longFired;   // 表情键：长按已触发（Y 键按住中）
        boolean cancelled;   // 表情键：手指滑走，这次手势作废
        float downX, downY;  // 按下位置（判断滑动偏移）
        float knobX, knobY;
        int pointer = -1;
        boolean selected;
        // 编辑拖动
        float grabX, grabY;
        boolean moved;

        float cx(int w) { return fx * w; }
        float cy(int h) { return fy * h; }
    }

    /**
     * 表情键按官方手柄映射（A9 游戏控制器操作页）：
     *   点按 = 切换表情 → 右摇杆向右拨一下再回中；
     *   长按 = 触发表情 → 按住 Y 键（HID bit 4），松手释放。
     */
    private static final int BTN_EMO_Y = 4;
    private static final long EMO_HOLD_MS = 420;

    private final List<Ctrl> cs = new ArrayList<>();
    private boolean editMode;
    private boolean hudHidden;
    private float[] curve = {0f, 0.25f, 0.5f, 0.75f, 1f};
    private float dz = 0.06f;
    private Runnable emoHoldRun;

    private final Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Map<Integer, Ctrl> bound = new HashMap<>();
    private final Map<Integer, float[]> last = new HashMap<>();
    private final Map<Integer, Boolean> virtDown = new HashMap<>();
    private final Map<Integer, float[]> grab = new HashMap<>();

    // 回调
    public PadViews.ButtonListener button;
    public PadViews.StickListener steer;
    public PadViews.AxisListener emo;
    public Runnable onToggle;
    public interface TapListener { void onTap(String id); }
    public TapListener onTap;
    public interface PosListener { void onPos(String id, float fx, float fy); }
    public PosListener onPos;

    public PadOverlayView(Context c) {
        super(c);
        setBackgroundColor(0);
    }

    public void setCurve(float[] c, float deadzone) {
        curve = c;
        dz = deadzone;
    }

    public void setEditMode(boolean edit) { editMode = edit; }
    public void setHudHidden(boolean hidden) { hudHidden = hidden; }

    private Ctrl byId(String id) {
        for (Ctrl c : cs) if (c.id.equals(id)) return c;
        return null;
    }

    /** 从参数重建控件列表（保留摇杆帽等运行时状态）。 */
    public void updateAll(Context c, boolean edit, boolean hidden) {
        editMode = edit;
        hudHidden = hidden;
        curve = Prefs.curve(c);
        dz = Prefs.deadzone(c);
        List<Ctrl> next = new ArrayList<>();
        for (String id : Prefs.CONTROLS) {
            Ctrl o = byId(id);
            Ctrl n = o != null ? o : new Ctrl();
            n.id = id;
            n.enabled = Prefs.enabled(c, id);
            n.fx = Prefs.posX(c, id);
            n.fy = Prefs.posY(c, id);
            n.size = Prefs.sizePx(c, id);
            n.alpha = Prefs.alpha(c, id);
            n.kind = kindOf(id);
            n.bit = bitOf(id);
            n.selected = edit && Prefs.selected(c).equals(id);
            next.add(n);
        }
        if (hidden) {
            Ctrl o = byId(Prefs.ID_TOGGLE);
            Ctrl n = o != null ? o : new Ctrl();
            n.id = Prefs.ID_TOGGLE;
            n.kind = K_TOGGLE;
            n.enabled = true;
            n.fx = Prefs.posX(c, Prefs.ID_TOGGLE);
            n.fy = Prefs.posY(c, Prefs.ID_TOGGLE);
            n.size = Prefs.sizePx(c, Prefs.ID_TOGGLE);
            n.alpha = Prefs.alpha(c, Prefs.ID_TOGGLE);
            n.selected = edit && Prefs.selected(c).equals(Prefs.ID_TOGGLE);
            next.add(n);
        } else {
            Ctrl o = byId(Prefs.ID_TOGGLE);
            Ctrl n = o != null ? o : new Ctrl();
            n.id = Prefs.ID_TOGGLE;
            n.kind = K_TOGGLE;
            n.enabled = true;
            n.fx = Prefs.posX(c, Prefs.ID_TOGGLE);
            n.fy = Prefs.posY(c, Prefs.ID_TOGGLE);
            n.size = Prefs.sizePx(c, Prefs.ID_TOGGLE);
            n.alpha = Prefs.alpha(c, Prefs.ID_TOGGLE);
            n.selected = false;
            next.add(n);
        }
        cs.clear();
        cs.addAll(next);
        invalidate();
    }

    private static int kindOf(String id) {
        if (Prefs.ID_STEER.equals(id)) return K_STEER;
        if (Prefs.ID_NITRO.equals(id)) return K_NITRO;
        if (Prefs.ID_DRIFT.equals(id)) return K_DRIFT;
        if (Prefs.ID_EMO.equals(id)) return K_EMO;
        return K_TOGGLE;
    }

    private static int bitOf(String id) {
        if (Prefs.ID_NITRO.equals(id)) return 0;   // A
        if (Prefs.ID_DRIFT.equals(id)) return 3;   // X
        return 0;
    }

    // ---------------------------------------------------------------- 触摸

    private Ctrl hit(float x, float y) {
        int w = getWidth(), h = getHeight();
        for (Ctrl c : cs) {
            if (!c.enabled) continue;
            if (c.kind != K_TOGGLE && hudHidden) continue;
            float dx = x - c.cx(w), dy = y - c.cy(h);
            int rad = c.size / 2 + 8;
            if (dx * dx + dy * dy <= (float) rad * rad) return c;
        }
        return null;
    }

    private void buzz() {
        try {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        } catch (Throwable t) { /* ignore */ }
    }

    private void forwardDown(int pid, float x, float y) {
        virtDown.put(pid, true);
        Injector.sendTouch(0, pid, x / getWidth(), y / getHeight());
    }

    private void forwardMove(int pid, float x, float y) {
        if (Boolean.TRUE.equals(virtDown.get(pid))) {
            Injector.sendTouch(1, pid, x / getWidth(), y / getHeight());
        }
    }

    private void forwardUp(int pid, float x, float y) {
        if (Boolean.TRUE.equals(virtDown.get(pid))) {
            virtDown.put(pid, false);
            Injector.sendTouch(2, pid, x / getWidth(), y / getHeight());
        }
    }

    /** 绑定 pointer 到控件并触发。 */
    private void bind(int pid, Ctrl c, float x, float y) {
        forwardUp(pid, x, y);          // 之前转发到虚拟屏的手指先抬起
        bound.put(pid, c);
        c.pointer = pid;
        if (c.kind == K_STEER) {
            updateKnob(c, x, y);
        } else if (c.kind == K_EMO) {
            // 表情键：按下先不动作，看是点按（切换表情）还是长按（触发表情）
            c.pressed = true;
            c.longFired = false;
            c.cancelled = false;
            c.downX = x;
            c.downY = y;
            buzz();
            final Ctrl fc = c;
            if (emoHoldRun != null) removeCallbacks(emoHoldRun);
            emoHoldRun = new Runnable() {
                @Override public void run() {
                    if (fc.pressed && fc.pointer >= 0 && !fc.cancelled) {
                        fc.longFired = true;
                        if (button != null) button.onButton(BTN_EMO_Y, true);
                        invalidate();
                    }
                }
            };
            postDelayed(emoHoldRun, EMO_HOLD_MS);
        } else if (c.kind == K_NITRO || c.kind == K_DRIFT) {
            c.pressed = true;
            buzz();
            if (button != null) button.onButton(c.bit, true);
        }
        // toggle：按下瞬间切换（见 down()）
    }

    /** 释放绑定（fire=false 时不向虚拟手柄发释放，仅用于编辑拖动结束）。 */
    private void release(int pid, boolean fire) {
        Ctrl c = bound.get(pid);
        if (c == null) return;
        bound.remove(pid);
        c.pointer = -1;
        if (!fire) return;
        if (c.kind == K_NITRO || c.kind == K_DRIFT) {
            if (c.pressed) {
                c.pressed = false;
                if (button != null) button.onButton(c.bit, false);
            }
        } else if (c.kind == K_EMO) {
            endEmo(c, true);
        } else if (c.kind == K_STEER) {
            c.knobX = 0;
            c.knobY = 0;
            if (steer != null) steer.onStick(0f, 0f);
        }
    }

    /** 表情键手势结束：长按过 → 松 Y；点按 → 右摇杆拨一下切换表情；滑走作废 → 什么都不做。 */
    private void endEmo(Ctrl c, boolean fire) {
        if (emoHoldRun != null) {
            removeCallbacks(emoHoldRun);
            emoHoldRun = null;
        }
        if (!c.pressed) return;
        c.pressed = false;
        if (c.longFired) {
            c.longFired = false;
            if (fire && button != null) button.onButton(BTN_EMO_Y, false);
        } else if (fire && !c.cancelled) {
            if (emo != null) emo.onAxis(0.9f, 0f);
            postDelayed(new Runnable() {
                @Override public void run() {
                    if (emo != null) emo.onAxis(0f, 0f);
                }
            }, 110);
        }
        c.cancelled = false;
        invalidate();
    }

    private void updateKnob(Ctrl c, float x, float y) {
        int w = getWidth(), h = getHeight();
        float r = c.size / 2f;
        float cx = c.cx(w), cy = c.cy(h);
        float dx = x - cx, dy = y - cy;
        float dist = (float) Math.sqrt(dx * dx + dy * dy);
        float cl = dist > r ? r / dist : 1f;
        c.knobX = dx * cl;
        c.knobY = dy * cl;
        float mag = Math.min(1f, dist / r);
        float out = Prefs.evalCurve(curve, dz, mag);
        float ox = 0f, oy = 0f;
        if (dist > 1e-3f) {
            ox = dx / dist * out;
            oy = dy / dist * out;
        }
        if (steer != null) steer.onStick(ox, oy);
    }

    /**
     * 处理按下。返回是否消费这次手势：
     * 编辑模式下没碰到任何控件时不消费——事件穿透到下面的布局页 UI，
     * 否则全屏悬浮窗会把 chips / 滑条 / 按钮的触摸全吞掉（布局页按不动的元凶）。
     */
    private boolean down(int pid, float x, float y) {
        if (editMode) {
            Ctrl c = hit(x, y);
            if (c == null) {
                last.remove(pid);
                virtDown.remove(pid);
                bound.remove(pid);
                return false;
            }
            last.put(pid, new float[]{x, y});
            bound.put(pid, c);
            c.pointer = pid;
            c.moved = false;
            float[] g = new float[]{x - c.cx(getWidth()), y - c.cy(getHeight())};
            grab.put(pid, g);
            virtDown.put(pid, false);
            return true;
        }
        last.put(pid, new float[]{x, y});
        Ctrl c = hit(x, y);
        if (c == null) {
            bound.put(pid, null);
            forwardDown(pid, x, y);
        } else {
            if (c.kind == K_TOGGLE) {
                buzz();
                bound.put(pid, null);
                if (onToggle != null) onToggle.run();
            } else {
                bind(pid, c, x, y);
            }
        }
        return true;
    }

    private void move(int pid, float x, float y) {
        float[] l = last.get(pid);
        if (l == null) return;
        l[0] = x;
        l[1] = y;
        if (editMode) {
            Ctrl c = bound.get(pid);
            if (c != null) {
                float[] g = grab.get(pid);
                if (g != null) {
                    float fx = (x - g[0]) / getWidth();
                    float fy = (y - g[1]) / getHeight();
                    if (!c.moved) {
                        float ddx = x - (c.fx * getWidth() + g[0]);
                        float ddy = y - (c.fy * getHeight() + g[1]);
                        if (ddx * ddx + ddy * ddy > 36f) c.moved = true;
                    }
                    if (c.moved) {
                        c.fx = Math.max(0f, Math.min(1f, fx));
                        c.fy = Math.max(0f, Math.min(1f, fy));
                        invalidate();
                    }
                }
            }
            return;
        }
        Ctrl c = bound.get(pid);
        if (c != null) {
            // 已绑定：摇杆跟手；按钮移出范围则释放，之后可滑动触发别的控件
            int w = getWidth(), h = getHeight();
            float dx = x - c.cx(w), dy = y - c.cy(h);
            float dist2 = dx * dx + dy * dy;
            float rad = c.size / 2f + 8;
            if (c.kind == K_NITRO || c.kind == K_DRIFT) {
                if (dist2 > rad * rad) release(pid, true);
            } else if (c.kind == K_STEER) {
                if (dist2 > rad * rad) release(pid, true);
                else updateKnob(c, x, y);
            } else if (c.kind == K_EMO) {
                // 表情键：手指滑出按下点超过阈值作废这次手势（不触发长按、也不触发点按）
                if (!c.longFired && !c.cancelled) {
                    float mdx = x - c.downX, mdy = y - c.downY;
                    float slop = 24f * getResources().getDisplayMetrics().density;
                    if (mdx * mdx + mdy * mdy > slop * slop) {
                        c.cancelled = true;
                        if (emoHoldRun != null) { removeCallbacks(emoHoldRun); emoHoldRun = null; }
                    }
                }
            }
        } else {
            // 滑动触发：未绑定的手指滑到控件上即触发（表情键除外：滑过不误触）
            Ctrl h = hit(x, y);
            if (h != null && h.kind != K_TOGGLE && h.kind != K_EMO) {
                bind(pid, h, x, y);
            } else {
                forwardMove(pid, x, y);
            }
        }
    }

    private void up(int pid, float x, float y) {
        float[] l = last.get(pid);
        if (l == null) return;
        if (editMode) {
            Ctrl c = bound.get(pid);
            bound.remove(pid);
            grab.remove(pid);
            if (c != null) {
                if (!c.moved && onTap != null) {
                    onTap.onTap(c.id);
                } else if (c.moved && onPos != null) {
                    onPos.onPos(c.id, c.fx, c.fy);
                }
                c.pointer = -1;
            }
            last.remove(pid);
            virtDown.put(pid, false);
            invalidate();
            return;
        }
        Ctrl c = bound.get(pid);
        if (c != null) release(pid, true);
        forwardUp(pid, x, y);
        last.remove(pid);
        bound.remove(pid);
        virtDown.remove(pid);
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        // 关键：来自虚拟触摸屏的回环事件直接放行——全屏窗口在最上层，
        // PadServer 还原的游戏触摸会先到这里，不拦截否则转发会无限循环
        android.view.InputDevice dev = android.view.InputDevice.getDevice(e.getDeviceId());
        if (dev != null && "Virtual Touchscreen".equals(dev.getName())) {
            return false;
        }
        int a = e.getActionMasked();
        switch (a) {
            case MotionEvent.ACTION_DOWN:
                // 编辑模式且没碰到控件：返回 false 让触摸穿透到下面的布局页 UI
                if (!down(e.getPointerId(0), e.getX(0), e.getY(0))) return false;
                break;
            case MotionEvent.ACTION_POINTER_DOWN: {
                // 手势已归属本窗口，不穿透；新手指没碰到控件时 down() 只记空绑定
                int i = e.getActionIndex();
                down(e.getPointerId(i), e.getX(i), e.getY(i));
                break;
            }
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < e.getPointerCount(); i++) {
                    move(e.getPointerId(i), e.getX(i), e.getY(i));
                }
                break;
            case MotionEvent.ACTION_POINTER_UP: {
                int i = e.getActionIndex();
                up(e.getPointerId(i), e.getX(i), e.getY(i));
                break;
            }
            case MotionEvent.ACTION_UP:
                up(e.getPointerId(0), e.getX(0), e.getY(0));
                break;
            case MotionEvent.ACTION_CANCEL:
                for (int pid : new ArrayList<>(last.keySet())) {
                    float[] l = last.get(pid);
                    up(pid, l[0], l[1]);
                }
                break;
            default:
                return true;
        }
        if (!editMode) invalidate();
        return true;
    }

    // ---------------------------------------------------------------- 绘制

    @Override protected void onDraw(Canvas cv) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float d = getResources().getDisplayMetrics().density;
        for (Ctrl c : cs) {
            if (!c.enabled) continue;
            if (c.kind != K_TOGGLE && hudHidden) continue;
            float cx = c.cx(w), cy = c.cy(h);
            float r = c.size / 2f;
            int alphaPx = (int) (c.alpha * 255);
            int save = cv.saveLayerAlpha(cx - r - 2, cy - r - 2, cx + r + 2, cy + r + 2, alphaPx);
            switch (c.kind) {
                case K_STEER:
                    PadViews.drawStick(cv, pt, knobPaint, cx, cy, r, c.knobX, c.knobY, d);
                    break;
                case K_EMO:
                    PadViews.drawSmiley(cv, pt, cx, cy, r, c.pressed, d);
                    break;
                case K_NITRO:
                    PadViews.drawBottle(cv, pt, cx, cy, r, c.pressed, d);
                    break;
                case K_DRIFT:
                    PadViews.drawBrake(cv, pt, cx, cy, r, c.pressed, d);
                    break;
                case K_TOGGLE:
                    PadViews.drawEye(cv, pt, cx, cy, r, hudHidden, d);
                    break;
            }
            PadViews.drawSelection(cv, pt, cx - r, cy - r, cx + r, cy + r, c.selected, d);
            cv.restoreToCount(save);
        }
    }
}
