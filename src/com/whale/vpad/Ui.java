package com.whale.vpad;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;

/** 界面配色与圆角背景工具。 */
public final class Ui {
    private Ui() {}

    public static final int BG = 0xFF0B1118;
    public static final int CARD = 0xFF121C27;
    public static final int CARD2 = 0xFF1A2735;
    public static final int LINE = 0xFF243241;
    public static final int TEXT = 0xFFEAF2F8;
    public static final int SUB = 0xFF8FA3B5;
    public static final int ACCENT = 0xFF4FC3F7;
    public static final int ACCENT_DARK = 0xFF04212E;
    public static final int GOOD = 0xFF4ADE80;
    public static final int WARN = 0xFFFBBF24;
    public static final int BAD = 0xFFF87171;
    public static final int AMBER = 0xFFFFC857;

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static float density(Context c) {
        return c.getResources().getDisplayMetrics().density;
    }

    public static GradientDrawable round(Context c, int fill, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable roundStroke(Context c, int fill, float radiusDp, int stroke, float strokeDp) {
        GradientDrawable g = round(c, fill, radiusDp);
        g.setStroke(dp(c, strokeDp), stroke);
        return g;
    }

    public static GradientDrawable oval(int fill) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(fill);
        return g;
    }

    public static Drawable circleDot(Context c, int color, float sizeDp) {
        GradientDrawable g = oval(color);
        g.setBounds(0, 0, dp(c, sizeDp), dp(c, sizeDp));
        return g;
    }

    public static int alpha(int color, float a) {
        return (color & 0x00FFFFFF) | (Math.round(a * 255f) << 24);
    }

    public static int mix(int c1, int c2, float t) {
        int r = Math.round(Color.red(c1) + (Color.red(c2) - Color.red(c1)) * t);
        int g = Math.round(Color.green(c1) + (Color.green(c2) - Color.green(c1)) * t);
        int b = Math.round(Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * t);
        return Color.rgb(r, g, b);
    }
}
