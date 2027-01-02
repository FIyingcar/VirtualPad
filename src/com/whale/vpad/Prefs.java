package com.whale.vpad;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

/**
 * 所有配置的唯一读写入口（SharedPreferences）。
 * 键名与旧版逐字保持一致，升级后用户已调好的位置/尺寸/透明度/曲线照常生效。
 */
public final class Prefs {
    private Prefs() {}

    public static final String SP = "vpad";

    public static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------ 默认值

    /** 默认中心位置（占屏幕宽/高的比例）。 */
    public static float defX(String id) {
        switch (id) {
            case Control.STEER: return 0.14f;
            case Control.DRIFT: return 0.64f;
            case Control.NITRO: return 0.74f;
            case Control.EMO: return 0.95f;
            case Control.TOGGLE: return 0.06f;
        }
        return 0.5f;
    }

    public static float defY(String id) {
        switch (id) {
            case Control.STEER: return 0.72f;
            case Control.DRIFT: return 0.84f;
            case Control.NITRO: return 0.84f;
            case Control.EMO: return 0.30f;
            case Control.TOGGLE: return 0.30f;
        }
        return 0.5f;
    }

    /** 控件基础尺寸（dp，缩放系数为 1 时的直径）。 */
    public static float baseDp(String id) {
        switch (id) {
            case Control.STEER: return 190f;
            case Control.DRIFT:
            case Control.NITRO:
            case Control.EMO: return 60f;
            case Control.TOGGLE: return 42f;
        }
        return 60f;
    }

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------ 单个控件参数

    /** 尺寸系数 0.5 ~ 2.0。 */
    public static float scale(Context c, String id) {
        float v = sp(c).getFloat("sc_" + id, 1f);
        if (v < 0.5f) v = 0.5f;
        if (v > 2f) v = 2f;
        return v;
    }

    public static void setScale(Context c, String id, float v) {
        if (v < 0.5f) v = 0.5f;
        if (v > 2f) v = 2f;
        sp(c).edit().putFloat("sc_" + id, v).apply();
    }

    /** 不透明度 0.35 ~ 1.0（低于 0.35 几乎找不到控件）。 */
    public static float alpha(Context c, String id) {
        float v = sp(c).getFloat("al_" + id, 0.86f);
        if (v < 0.35f) v = 0.35f;
        if (v > 1f) v = 1f;
        return v;
    }

    public static void setAlpha(Context c, String id, float v) {
        if (v < 0.35f) v = 0.35f;
        if (v > 1f) v = 1f;
        sp(c).edit().putFloat("al_" + id, v).apply();
    }

    public static float posX(Context c, String id) {
        return sp(c).getFloat("px_" + id, defX(id));
    }

    public static float posY(Context c, String id) {
        return sp(c).getFloat("py_" + id, defY(id));
    }

    public static void setPos(Context c, String id, float fx, float fy) {
        if (fx < 0f) fx = 0f;
        if (fx > 1f) fx = 1f;
        if (fy < 0f) fy = 0f;
        if (fy > 1f) fy = 1f;
        sp(c).edit().putFloat("px_" + id, fx).putFloat("py_" + id, fy).apply();
    }

    /** 控件直径（px）。 */
    public static int sizePx(Context c, String id) {
        return Math.max(1, Math.round(baseDp(id) * scale(c, id) * c.getResources().getDisplayMetrics().density));
    }

    // ------------------------------------------------------------ 转向曲线 / 死区

    public static float[] curve(Context c) {
        String s = sp(c).getString("curve", "");
        if (s != null && !s.isEmpty()) {
            String[] p = s.split(",");
            if (p.length == 5) {
                try {
                    float[] r = new float[5];
                    for (int i = 0; i < 5; i++) r[i] = Float.parseFloat(p[i].trim());
                    return Curve.normalize(r);
                } catch (Exception ignored) { /* 落到默认 */ }
            }
        }
        return Curve.normalize(null);
    }

    public static void setCurve(Context c, float[] p) {
        float[] r = Curve.normalize(p);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            if (i > 0) sb.append(',');
            sb.append(r[i]);
        }
        sp(c).edit().putString("curve", sb.toString()).apply();
    }

    public static float deadzone(Context c) {
        float v = sp(c).getFloat("dz", 0.06f);
        if (v < 0f) v = 0f;
        if (v > 0.4f) v = 0.4f;
        return v;
    }

    public static void setDeadzone(Context c, float v) {
        if (v < 0f) v = 0f;
        if (v > 0.4f) v = 0.4f;
        sp(c).edit().putFloat("dz", v).apply();
    }

    // ------------------------------------------------------------ 显隐 / 编辑页

    /** 眼睛切到隐藏状态时，除眼睛外的控件全部不显示。 */
    public static boolean hudHidden(Context c) {
        return sp(c).getBoolean("hud_hidden", false);
    }

    public static void setHudHidden(Context c, boolean v) {
        sp(c).edit().putBoolean("hud_hidden", v).apply();
    }

    /** 布局页悬浮面板位置（屏幕比例下的位移量）。 */
    public static float barX(Context c) { return sp(c).getFloat("bar_x", 0f); }
    public static float barY(Context c) { return sp(c).getFloat("bar_y", 0f); }

    public static void setBarPos(Context c, float x, float y) {
        sp(c).edit().putFloat("bar_x", x).putFloat("bar_y", y).apply();
    }

    /** 布局页当前选中的控件 id。 */
    public static String selected(Context c) {
        String s = sp(c).getString("sel", Control.STEER);
        for (String id : Control.ALL) if (id.equals(s)) return s;
        return Control.STEER;
    }

    public static void setSelected(Context c, String id) {
        sp(c).edit().putString("sel", id).apply();
    }

    /** 恢复布局与手感的默认值（位置/尺寸/透明度/曲线/死区/显隐）。 */
    public static void resetAll(Context c) {
        SharedPreferences.Editor e = sp(c).edit();
        for (String id : Control.ALL) {
            e.remove("px_" + id).remove("py_" + id).remove("sc_" + id).remove("al_" + id);
        }
        e.remove("curve").remove("dz").remove("hud_hidden").remove("bar_x").remove("bar_y");
        e.apply();
    }

    // ------------------------------------------------------------ 运行状态 / 令牌

    public static boolean shouldRun(Context c) {
        return sp(c).getBoolean("should_run", false);
    }

    public static void setShouldRun(Context c, boolean v) {
        sp(c).edit().putBoolean("should_run", v).apply();
    }

    public static String token(Context c) {
        SharedPreferences p = sp(c);
        String t = p.getString("token", null);
        if (t == null || t.isEmpty()) {
            t = java.util.UUID.randomUUID().toString().replace("-", "");
            p.edit().putString("token", t).commit();
        }
        return t;
    }

    /**
     * 物理触摸屏原始坐标 → 屏幕坐标的方向编号（0..7，见 PadEngine.map）。
     *
     * 正常路径由 {@code OverlayService.hypForRotation} 按当前屏幕旋转自动决定（ROTATION_90 → 1，
     * ROTATION_270 → 2）；这里只作为取不到旋转时的兜底。
     * 2027-01-02 实测纠正：本机横屏 ROTATION_90 下真实手指 raw(701,4954) 落在屏幕(1230,545)，
     * 即 y = 1-u（hyp=1）。旧注释“本机横屏恒为 0”是错的，此前一直用 0 导致手指与控件错位。
     */
    public static int touchHyp(Context c) {
        int v = sp(c).getInt("touch_hyp", 1);
        if (v < 0 || v > 7) v = 1;
        return v;
    }

    // ------------------------------------------------------------ 布局导出 / 导入（JSON）

    public static String exportLayout(Context c) {
        try {
            JSONObject o = new JSONObject();
            o.put("version", 1);
            for (String id : Control.ALL) {
                JSONObject p = new JSONObject();
                p.put("x", posX(c, id));
                p.put("y", posY(c, id));
                p.put("sc", scale(c, id));
                p.put("al", alpha(c, id));
                o.put(id, p);
            }
            float[] cv = curve(c);
            o.put("curve", cv[0] + "," + cv[1] + "," + cv[2] + "," + cv[3] + "," + cv[4]);
            o.put("dz", deadzone(c));
            return o.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean importLayout(Context c, String json) {
        try {
            JSONObject o = new JSONObject(json);
            for (String id : Control.ALL) {
                if (!o.has(id)) continue;
                JSONObject p = o.getJSONObject(id);
                setPos(c, id, (float) p.optDouble("x", defX(id)), (float) p.optDouble("y", defY(id)));
                setScale(c, id, (float) p.optDouble("sc", 1f));
                setAlpha(c, id, (float) p.optDouble("al", 0.86f));
            }
            String cv = o.optString("curve", null);
            if (cv != null) {
                String[] ps = cv.split(",");
                if (ps.length == 5) {
                    float[] p = new float[5];
                    for (int i = 0; i < 5; i++) p[i] = Float.parseFloat(ps[i].trim());
                    setCurve(c, p);
                }
            }
            if (o.has("dz")) setDeadzone(c, (float) o.optDouble("dz", 0.06f));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
