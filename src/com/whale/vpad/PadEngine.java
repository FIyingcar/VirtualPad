package com.whale.vpad;

import android.os.Handler;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.List;

/**
 * 控件输入引擎：吃「物理触摸屏原始触点帧」，算出每个控件此刻的状态并输出手柄事件。
 *
 * 为什么用原始触点帧而不是控件窗口的触摸事件：窗口事件只在手指先落进窗口时才有，
 * 从空白处滑进控件不会触发。原始帧是整块屏幕的触点快照，所以可以实现：
 *   - 手指从任意空白处滑到控件上即触发（悬停触发）；
 *   - 摇杆拖出边缘只饱和在满偏、绝不归零；
 *   - 控件外的触摸完全归游戏原生处理，游戏自己的按钮照常可用。
 *
 * 坐标：物理触摸屏是竖屏面板（u/v 为短边/长边归一化），横屏时两轴互换。
 * 方向编号 hyp 由当前屏幕旋转决定（ROTATION_90 → 1 即 x=v,y=1-u；ROTATION_270 → 2），
 * 不再做运行时投票校准。
 *
 * 线程：全部方法都在悬浮层的触摸线程上调用；synchronized 只为主线程 build/reset 兜底，
 * 方法体内无 IO、无阻塞。
 */
public final class PadEngine {

    /** 手柄事件出口。 */
    public interface Output {
        void button(int bit, boolean down);
        void axis(int id, float x, float y);
        void toggleHud();
        void buzz();
    }

    /** 一个控件在引擎里的运行时状态。 */
    public static final class Item {
        public final String id;
        public final int kind;
        public final float cx, cy, r;   // 屏幕像素：中心与命中半径
        public final ControlView view;  // 悬浮窗里的绘制视图，可空

        int owner = -1;                 // 当前占有它的手指（槽号）
        boolean pressed;
        long enterAt;
        boolean longFired;              // 表情键：长按已触发（按住 Y 中）
        float knobX, knobY;
        Runnable holdRun;               // 表情键长按定时

        public Item(String id, int kind, float cx, float cy, float r, ControlView view) {
            this.id = id;
            this.kind = kind;
            this.cx = cx;
            this.cy = cy;
            this.r = r;
            this.view = view;
        }
    }

    private static final long EMO_HOLD_MS = 420;   // 长按多久触发「发 Y」
    private static final long EYE_TAP_MS = 500;    // 眼睛超过这么久算长按（不切显隐）

    private final List<Item> items = new ArrayList<>();
    private final Output out;
    private final Handler h;
    private final float[] curve;
    private final float dz;
    private final float screenW, screenH;
    private final int hyp;
    private final float[] tmp = new float[2];
    /** 控件被撤掉后置位：之后迟到的触摸帧一律丢弃（防止向已撤掉的控件发按下事件）。 */
    private boolean dead;

    public PadEngine(Output out, Handler handler, float[] curve, float dz,
                     float screenW, float screenH, int hyp) {
        this.out = out;
        this.h = handler;
        this.curve = curve;
        this.dz = dz;
        this.screenW = screenW;
        this.screenH = screenH;
        this.hyp = hyp;
    }

    public synchronized void add(Item it) { items.add(it); }

    // ------------------------------------------------------------ 坐标映射

    /**
     * 8 种候选（面板 u/v → 屏幕 x/y）。case 4..7 是未交换两轴的兜底，正常用不到。
     * hyp=0：屏幕 x 取原始 y，屏幕 y 取原始 x（本机横屏 rotation=1 的正确方向）。
     */
    private void map(int k, float u, float v, float[] o) {
        float x, y;
        switch (k) {
            case 0: x = v; y = u; break;
            case 1: x = v; y = 1 - u; break;
            case 2: x = 1 - v; y = u; break;
            case 3: x = 1 - v; y = 1 - u; break;
            case 4: x = u; y = v; break;
            case 5: x = u; y = 1 - v; break;
            case 6: x = 1 - u; y = v; break;
            default: x = 1 - u; y = 1 - v; break;
        }
        o[0] = x * screenW;
        o[1] = y * screenH;
    }

    // ------------------------------------------------------------ 每帧（触摸线程）

    /** 一帧触点快照：ids 为手指槽号，u/v 为归一化坐标（0..1）。 */
    public synchronized void onFrame(int[] ids, float[] u, float[] v) {
        if (dead) return;
        int n = ids.length;
        float[][] pos = new float[n][2];
        for (int i = 0; i < n; i++) {
            map(hyp, u[i], v[i], tmp);
            pos[i][0] = tmp[0];
            pos[i][1] = tmp[1];
        }
        long now = SystemClock.uptimeMillis();

        // 1) 已绑定的手指：驱动 or 释放
        for (int k = 0; k < items.size(); k++) {
            Item it = items.get(k);
            if (it.owner < 0) continue;
            int fi = indexOf(ids, it.owner);
            switch (it.kind) {
                case Control.KIND_STEER:
                    if (fi < 0) release(it);
                    else driveSteer(it, pos[fi][0], pos[fi][1]);
                    break;
                case Control.KIND_NITRO:
                case Control.KIND_DRIFT:
                    if (fi < 0) release(it);
                    else if (outOfRange(it, pos[fi][0], pos[fi][1], 1.3f)) release(it);
                    break;
                case Control.KIND_EMO:
                    if (fi < 0) finishEmo(it);                                    // 抬手：点按切表情 / 长按松 Y
                    else if (outOfRange(it, pos[fi][0], pos[fi][1], 1.35f)) release(it);  // 滑出作废
                    break;
                case Control.KIND_TOGGLE:
                    if (fi < 0) {
                        long dt = now - it.enterAt;
                        it.owner = -1;
                        it.pressed = false;
                        refresh(it);
                        if (dt < EYE_TAP_MS) {
                            out.buzz();
                            out.toggleHud();   // 可能触发重建，本轮到此为止
                            return;
                        }
                    } else if (outOfRange(it, pos[fi][0], pos[fi][1], 1.6f)) {
                        it.owner = -1;
                        it.pressed = false;
                        refresh(it);
                    }
                    break;
                default:
                    break;
            }
        }

        // 2) 空闲控件找新进入的手指（悬停触发）
        for (int k = 0; k < items.size(); k++) {
            Item it = items.get(k);
            if (it.owner >= 0) continue;
            int fi = -1;
            for (int i = 0; i < n; i++) {
                if (ownerOf(ids[i]) != null) continue;   // 这根手指已被别的控件占用
                float dx = pos[i][0] - it.cx, dy = pos[i][1] - it.cy;
                if (dx * dx + dy * dy <= it.r * it.r) { fi = i; break; }
            }
            if (fi < 0) continue;
            it.owner = ids[fi];
            switch (it.kind) {
                case Control.KIND_STEER:
                    driveSteer(it, pos[fi][0], pos[fi][1]);
                    break;
                case Control.KIND_NITRO:
                case Control.KIND_DRIFT:
                    it.pressed = true;
                    out.buzz();
                    out.button(Control.hidBit(it.kind), true);
                    refresh(it);
                    break;
                case Control.KIND_EMO:
                    it.pressed = true;
                    it.enterAt = now;
                    it.longFired = false;
                    out.buzz();
                    scheduleEmoHold(it);
                    refresh(it);
                    break;
                case Control.KIND_TOGGLE:
                    it.enterAt = now;
                    it.pressed = true;
                    refresh(it);
                    break;
                default:
                    break;
            }
        }
    }

    /** 撤掉控件时调用：先全部放开，再标记死亡（之后迟到的帧直接丢弃）。 */
    public synchronized void kill() {
        dead = true;
        reset();
    }

    /** 停止/重建前调用：释放所有仍按着的键与轴。 */
    public synchronized void reset() {
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            cancelEmoHold(it);
            if (it.owner >= 0 || it.pressed || it.longFired) {
                switch (it.kind) {
                    case Control.KIND_NITRO:
                    case Control.KIND_DRIFT:
                        out.button(Control.hidBit(it.kind), false);
                        break;
                    case Control.KIND_EMO:
                        if (it.longFired) out.button(Control.HID_Y, false);
                        break;
                    default:
                        break;
                }
                it.owner = -1;
                it.pressed = false;
                it.longFired = false;
                it.knobX = 0;
                it.knobY = 0;
                refresh(it);
            }
        }
        out.axis(0, 0f, 0f);
    }

    // ------------------------------------------------------------ 控件行为

    private boolean outOfRange(Item it, float x, float y, float factor) {
        float dx = x - it.cx, dy = y - it.cy;
        float rl = it.r * factor;
        return dx * dx + dy * dy > rl * rl;
    }

    private void driveSteer(Item it, float x, float y) {
        float dx = x - it.cx, dy = y - it.cy;
        float dist = (float) Math.sqrt(dx * dx + dy * dy);
        // 边缘只钳制到满偏，绝不归零 —— 拖出控件范围手把依然保持满舵
        float cl = dist > it.r ? it.r / dist : 1f;
        it.knobX = dx * cl;
        it.knobY = dy * cl;
        float mag = Math.min(1f, dist / it.r);
        float v = Curve.eval(curve, dz, mag);
        float ox = 0f, oy = 0f;
        if (dist > 1e-3f) {
            ox = dx / dist * v;
            oy = dy / dist * v;
        }
        it.pressed = true;
        out.axis(0, ox, oy);
        refresh(it);
    }

    private void scheduleEmoHold(final Item it) {
        cancelEmoHold(it);
        Runnable r = new Runnable() {
            @Override public void run() {
                synchronized (PadEngine.this) {
                    if (it.owner >= 0 && it.pressed && !it.longFired) {
                        it.longFired = true;
                        out.buzz();
                        out.button(Control.HID_Y, true);
                        refresh(it);
                    }
                }
            }
        };
        it.holdRun = r;
        h.postDelayed(r, EMO_HOLD_MS);
    }

    private void cancelEmoHold(Item it) {
        if (it.holdRun != null) {
            h.removeCallbacks(it.holdRun);
            it.holdRun = null;
        }
    }

    /** 表情键抬指：长按过 → 松 Y；否则点按 → 右摇杆向右拨一下（切表情）。 */
    private void finishEmo(Item it) {
        cancelEmoHold(it);
        boolean longFired = it.longFired;
        it.owner = -1;
        it.pressed = false;
        it.longFired = false;
        if (longFired) {
            out.button(Control.HID_Y, false);
        } else {
            pulseEmoteSwitch();
        }
        refresh(it);
    }

    private void pulseEmoteSwitch() {
        out.axis(1, 0.9f, 0f);
        h.postDelayed(new Runnable() {
            @Override public void run() { out.axis(1, 0f, 0f); }
        }, 110);
    }

    /** 释放一个控件（滑出 / 手指消失）：该松的键松掉、摇杆归零。 */
    private void release(Item it) {
        switch (it.kind) {
            case Control.KIND_STEER:
                it.knobX = 0;
                it.knobY = 0;
                it.pressed = false;
                out.axis(0, 0f, 0f);
                break;
            case Control.KIND_NITRO:
            case Control.KIND_DRIFT:
                if (it.pressed) {
                    it.pressed = false;
                    out.button(Control.hidBit(it.kind), false);
                }
                break;
            case Control.KIND_EMO:
                cancelEmoHold(it);
                if (it.longFired) out.button(Control.HID_Y, false);
                it.longFired = false;
                it.pressed = false;
                break;
            default:
                it.pressed = false;
                break;
        }
        it.owner = -1;
        refresh(it);
    }

    private void refresh(Item it) {
        if (it.view != null) it.view.setVisual(it.pressed, it.knobX, it.knobY);
    }

    private int indexOf(int[] ids, int fid) {
        for (int i = 0; i < ids.length; i++) if (ids[i] == fid) return i;
        return -1;
    }

    private Item ownerOf(int fid) {
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            if (it.owner == fid) return it;
        }
        return null;
    }
}
