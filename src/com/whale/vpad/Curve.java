package com.whale.vpad;

/** 转向曲线：5 个控制点的分段线性插值，首尾固定 0/1。 */
public final class Curve {
    private Curve() {}

    /** 默认 = A9 推荐：小角度更线性，大角度略柔和，方便微调。 */
    public static final float[] DEFAULT = {0f, 0.16f, 0.42f, 0.72f, 1f};

    /**
     * 摇杆推出比例 r（0..1）经过死区与曲线后的输出（0..1）。
     */
    public static float eval(float[] p, float dz, float r) {
        if (r <= dz) return 0f;
        float t = (r - dz) / (1f - dz);
        if (t > 1f) t = 1f;
        float x = t * 4f;
        int i = (int) x;
        if (i >= 4) return p[4];
        return p[i] + (p[i + 1] - p[i]) * (x - i);
    }

    /** 规整成合法曲线：5 点、范围 0..1、单调、首尾钉死。 */
    public static float[] normalize(float[] in) {
        float[] r = new float[5];
        if (in != null && in.length == 5) System.arraycopy(in, 0, r, 0, 5);
        else System.arraycopy(DEFAULT, 0, r, 0, 5);
        r[0] = 0f;
        r[4] = 1f;
        for (int i = 1; i < 4; i++) {
            if (r[i] < 0f) r[i] = 0f;
            if (r[i] > 1f) r[i] = 1f;
        }
        for (int i = 1; i < 5; i++) if (r[i] < r[i - 1]) r[i] = r[i - 1];
        for (int i = 3; i >= 0; i--) if (r[i] > r[i + 1]) r[i] = r[i + 1];
        return r;
    }
}
