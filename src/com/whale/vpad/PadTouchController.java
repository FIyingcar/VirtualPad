package com.whale.vpad;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.List;

/**
 * 游戏内悬浮控件的输入大脑。
 *
 * 数据来源是核心服务（root，PadServer）直接读取物理触摸屏 evdev 节点后上报的原始触点流
 * （归一化 0..1 的 x/y）。它不受窗口触摸目标限制，所以：
 *   - 手指可以从屏幕任意空白处滑到控件上触发（悬停触发）；
 *   - 控件以外的触摸完全不经过我们，游戏原生按钮照常可用；
 *   - 摇杆拖到边缘只会饱和在满偏，不会归零/卡住（只有抬指或手指进入其它控件才释放）。
 *
 * 原始触摸是竖屏面板坐标，游戏横屏时两轴互换；具体方向在拿到控件窗口的真实触摸坐标时
 * 自动校准（8 种候选变换投票），换机型/换方向都不用改代码。
 */
public class PadTouchController {

    /** 输出出口。 */
    public interface Sink {
        void button(int bit, boolean down);
        void axis(int id, float x, float y);
        void toggleHud();
        void buzz();
        /** 映射校准出新的候选（0..7）时回调，供持久化，重建控件后不用重学。 */
        void persistHyp(int hyp);
    }

    /** 一个控件。 */
    public static class Item {
        public String id;
        public int kind;
        public float cx, cy, r;      // 屏幕像素坐标与命中半径
        public PadKeyView view;

        int owner = -1;              // 当前占有该控件的手指 id
        boolean pressed;
        float knobX, knobY;
        long enterAt;
        boolean longFired;
        Runnable holdRun;
    }

    private static final int BTN_A = 0;
    private static final int BTN_X = 3;
    private static final int BTN_Y = 4;
    private static final long EMO_HOLD_MS = 420;

    private final List<Item> items = new ArrayList<>();
    private Handler h = new Handler(Looper.getMainLooper());
    private final Sink sink;
    private float[] curve;
    private float dz;
    private float screenW = 1, screenH = 1;

    // 映射校准
    private int hyp = 0;
    private final int[] votes = new int[8];
    private int voteHyp = -1;
    private int[] lastIds = new int[0];
    private float[] lastU = new float[0];
    private float[] lastV = new float[0];
    private long lastRawAt = 0;
    private float pendX = Float.NaN, pendY = Float.NaN;
    private long pendAt = 0;

    private final float[] tmp = new float[2];

    public PadTouchController(Sink sink, float[] curve, float dz, float screenW, float screenH) {
        this(sink, curve, dz, screenW, screenH, 0);
    }

    public PadTouchController(Sink sink, float[] curve, float dz, float screenW, float screenH,
                              int startHyp) {
        this.sink = sink;
        this.curve = curve;
        this.dz = dz;
        this.screenW = screenW;
        this.screenH = screenH;
        if (startHyp >= 0 && startHyp < 8) hyp = startHyp;
    }

    public void addItem(Item it) { items.add(it); }

    /** 触摸帧处理改用专用线程的 Handler（默认主线程）；须在 addItem 之前调用。 */
    public void setHandler(Handler hh) { if (hh != null) this.h = hh; }

    // ------------------------------------------------------------ 坐标映射

    /**
     * 8 种候选：原始触摸板是竖屏面板，(u,v) 归一化坐标。
     * 游戏横屏时屏幕 x 对应原始 v（长边）、屏幕 y 对应原始 u（短边），四种翻转组合；
     * 另外四种未交换轴的组合也作为兜底候选，由校准投票挑出正确的一个。
     */
    private void map(int k, float u, float v, float[] out) {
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
        out[0] = x * screenW;
        out[1] = y * screenH;
    }

    /** 控件窗口收到真实触摸时（坐标准确），用来校准原始坐标的映射方向。 */
    public synchronized void onProbe(int action, float sx, float sy) {
        // 只在按下瞬间投票：按下时手指还没动，窗口坐标与原始触摸帧才严格对得上；
        // 滑动中的 MOVE/UP 相对原始帧有滞后，会投出上下翻转之类的错误方向，
        // 一旦写库变成 touch_hyp 错值，摇杆就整个错位（触摸没反应）。
        if (action != android.view.MotionEvent.ACTION_DOWN) return;
        long now = SystemClock.uptimeMillis();
        android.util.Log.i("vpad", "probe sx=" + sx + " sy=" + sy + " n=" + lastIds.length
                + " dt=" + (now - lastRawAt));
        if (lastIds.length == 0 || now - lastRawAt > 120) {
            // 窗口触摸事件偶发比核心上报的原始帧先到：先记下等下一帧再比
            pendX = sx;
            pendY = sy;
            pendAt = now;
            return;
        }
        vote(sx, sy);
    }

    private void vote(float sx, float sy) {
        // 只有「单指」才投票：多指时上一帧的 lastU/lastV 很可能是别的手指（例如左手正在推摇杆、
        // 右手去按按钮），拿按钮坐标去和摇杆手指的位置比，会把方向投成上下翻转。
        if (lastIds.length != 1) return;
        int best = -1;
        float bestD = Float.MAX_VALUE;
        for (int k = 0; k < 8; k++) {
            float dmin = Float.MAX_VALUE;
            for (int i = 0; i < lastIds.length; i++) {
                map(k, lastU[i], lastV[i], tmp);
                float dx = tmp[0] - sx, dy = tmp[1] - sy;
                float d = dx * dx + dy * dy;
                if (d < dmin) dmin = d;
            }
            if (dmin < bestD) { bestD = dmin; best = k; }
        }
        if (best < 0) return;
        float dist = (float) Math.sqrt(bestD);
        android.util.Log.i("vpad", "vote best=" + best + " dist=" + dist + " hyp=" + hyp
                + " votes=" + votes[best]);
        if (dist > 30f) return;     // 只有几乎完全重合才算数
        if (best == hyp) {
            votes[best] = 2;
            return;
        }
        if (best == voteHyp) votes[best]++;
        else { voteHyp = best; votes[best] = 1; }
        if (votes[best] >= 3) {     // 连续 3 次按下都指向同一候选才切换
            hyp = best;
            for (int i = 0; i < 8; i++) votes[i] = 0;
            votes[best] = 2;
            try { sink.persistHyp(best); } catch (Throwable t) { /* ignore */ }
        }
    }

    // ------------------------------------------------------------ 原始触摸流入口（主线程）

    public synchronized void onFingers(int[] ids, float[] u, float[] v) {
        lastIds = ids;
        lastU = u;
        lastV = v;
        long now = SystemClock.uptimeMillis();
        lastRawAt = now;
        if (!Float.isNaN(pendX) && now - pendAt < 300) {
            float px = pendX, py = pendY;
            pendX = Float.NaN;
            vote(px, py);
        }

        int n = ids.length;
        float[][] pos = new float[n][2];
        for (int i = 0; i < n; i++) {
            map(hyp, u[i], v[i], tmp);
            pos[i][0] = tmp[0];
            pos[i][1] = tmp[1];
        }

        // 先处理已有归属的手指
        for (int k = 0; k < items.size(); k++) {
            Item it = items.get(k);
            if (it.owner < 0) continue;
            int fi = indexOf(ids, it.owner);
            switch (it.kind) {
                case PadKeyView.KIND_STEER:
                    if (fi < 0) {
                        releaseItem(it);
                    } else {
                        driveSteer(it, pos[fi][0], pos[fi][1]);
                    }
                    break;
                case PadKeyView.KIND_NITRO:
                case PadKeyView.KIND_DRIFT: {
                    if (fi < 0) {
                        releaseItem(it);
                    } else {
                        float dx = pos[fi][0] - it.cx, dy = pos[fi][1] - it.cy;
                        float rl = it.r * 1.3f;
                        if (dx * dx + dy * dy > rl * rl) releaseItem(it);
                    }
                    break;
                }
                case PadKeyView.KIND_EMO: {
                    if (fi < 0) {
                        finishEmo(it);   // 抬指：根据是否长按决定触发表情或切换表情
                    } else {
                        float dx = pos[fi][0] - it.cx, dy = pos[fi][1] - it.cy;
                        float rl = it.r * 1.35f;
                        if (dx * dx + dy * dy > rl * rl) releaseItem(it);   // 滑出作废
                    }
                    break;
                }
                case PadKeyView.KIND_TOGGLE: {
                    if (fi < 0) {
                        // 抬指：短按且在眼睛范围内 → 切换显隐
                        long dt = now - it.enterAt;
                        it.owner = -1;
                        it.pressed = false;
                        if (dt < 500) {
                            sink.buzz();
                            refresh(it);
                            sink.toggleHud();
                            return;   // 控件可能已被重建，本轮结束
                        }
                        refresh(it);
                    } else {
                        float dx = pos[fi][0] - it.cx, dy = pos[fi][1] - it.cy;
                        float rl = it.r * 1.6f;
                        if (dx * dx + dy * dy > rl * rl) {
                            it.owner = -1;
                            it.pressed = false;
                            refresh(it);
                        }
                    }
                    break;
                }
            }
        }

        // 再给空闲控件找新进入的手指
        for (int k = 0; k < items.size(); k++) {
            Item it = items.get(k);
            if (it.owner >= 0) continue;
            int fi = -1;
            for (int i = 0; i < n; i++) {
                if (ownerOf(ids[i]) != null) continue;   // 这根手指已经被别的控件占用
                float dx = pos[i][0] - it.cx, dy = pos[i][1] - it.cy;
                if (dx * dx + dy * dy <= it.r * it.r) { fi = i; break; }
            }
            if (fi < 0) continue;
            it.owner = ids[fi];
            switch (it.kind) {
                case PadKeyView.KIND_STEER:
                    driveSteer(it, pos[fi][0], pos[fi][1]);
                    break;
                case PadKeyView.KIND_NITRO:
                case PadKeyView.KIND_DRIFT:
                    it.pressed = true;
                    sink.buzz();
                    sink.button(it.kind == PadKeyView.KIND_DRIFT ? BTN_X : BTN_A, true);
                    refresh(it);
                    break;
                case PadKeyView.KIND_EMO:
                    it.pressed = true;
                    it.enterAt = now;
                    it.longFired = false;
                    sink.buzz();
                    scheduleEmoHold(it);
                    refresh(it);
                    break;
                case PadKeyView.KIND_TOGGLE:
                    it.enterAt = now;
                    it.pressed = true;
                    refresh(it);
                    break;
            }
        }
    }

    // ------------------------------------------------------------ 控件行为

    private void driveSteer(Item it, float x, float y) {
        float dx = x - it.cx, dy = y - it.cy;
        float dist = (float) Math.sqrt(dx * dx + dy * dy);
        // 边缘只做钳制（满偏），绝不归零 —— 拖出控件范围依然保持满偏
        float cl = dist > it.r ? it.r / dist : 1f;
        it.knobX = dx * cl;
        it.knobY = dy * cl;
        float mag = Math.min(1f, dist / it.r);
        float out = Prefs.evalCurve(curve, dz, mag);
        float ox = 0f, oy = 0f;
        if (dist > 1e-3f) {
            ox = dx / dist * out;
            oy = dy / dist * out;
        }
        it.pressed = true;
        sink.axis(0, ox, oy);
        refresh(it);
    }

    private void scheduleEmoHold(final Item it) {
        cancelEmoHold(it);
        Runnable r = new Runnable() {
            @Override public void run() {
                if (it.owner >= 0 && it.pressed && !it.longFired) {
                    it.longFired = true;
                    sink.buzz();
                    sink.button(BTN_Y, true);
                    refresh(it);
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

    private void finishEmo(Item it) {
        cancelEmoHold(it);
        boolean longFired = it.longFired;
        it.owner = -1;
        it.pressed = false;
        it.longFired = false;
        if (longFired) {
            sink.button(BTN_Y, false);
        } else {
            pulseEmoteSwitch();
        }
        refresh(it);
    }

    private void pulseEmoteSwitch() {
        sink.axis(1, 0.9f, 0f);
        h.postDelayed(new Runnable() {
            @Override public void run() { sink.axis(1, 0f, 0f); }
        }, 110);
    }

    private void releaseItem(Item it) {
        switch (it.kind) {
            case PadKeyView.KIND_STEER:
                it.knobX = 0;
                it.knobY = 0;
                it.pressed = false;
                sink.axis(0, 0f, 0f);
                break;
            case PadKeyView.KIND_NITRO:
            case PadKeyView.KIND_DRIFT:
                if (it.pressed) {
                    it.pressed = false;
                    sink.button(it.kind == PadKeyView.KIND_DRIFT ? BTN_X : BTN_A, false);
                }
                break;
            case PadKeyView.KIND_EMO:
                cancelEmoHold(it);
                if (it.longFired) sink.button(BTN_Y, false);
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
        if (it.view != null) {
            it.view.setVisual(it.pressed, it.knobX, it.knobY, it.view.hudHidden);
        }
    }

    private int indexOf(int[] ids, int fid) {
        for (int i = 0; i < ids.length; i++) if (ids[i] == fid) return i;
        return -1;
    }

    private Item ownerOf(int fid) {
        for (Item it : items) if (it.owner == fid) return it;
        return null;
    }

    /** 停止/重建前调用：释放所有仍按着的按键与轴。 */
    public synchronized void reset() {
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            cancelEmoHold(it);
            if (it.owner >= 0 || it.pressed || it.longFired) {
                switch (it.kind) {
                    case PadKeyView.KIND_NITRO:
                    case PadKeyView.KIND_DRIFT:
                        sink.button(it.kind == PadKeyView.KIND_DRIFT ? BTN_X : BTN_A, false);
                        break;
                    case PadKeyView.KIND_EMO:
                        if (it.longFired) sink.button(BTN_Y, false);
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
        sink.axis(0, 0f, 0f);
    }
}
