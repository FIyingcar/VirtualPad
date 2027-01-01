package com.whale.vpad;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.UUID;

/** 所有可调参数的存取（SharedPreferences）。 */
public final class Prefs {
    private Prefs() {}

    public static final String SP = "vpad";

    public static final String ID_STEER = "steer";
    public static final String ID_DRIFT = "drift";
    public static final String ID_NITRO = "nitro";
    public static final String ID_EMO = "emo";
    public static final String ID_GEAR = "gear";
    /** 布局/游戏里的显隐切换按钮，位置可拖，但不属于面板可调项。 */
    public static final String ID_TOGGLE = "toggle";

    /** 可在布局页里调的控制项（齿轮除外）。 */
    public static final String[] CONTROLS = {ID_STEER, ID_DRIFT, ID_NITRO, ID_EMO};

    /** 布局页里可选中调整的项 = 控件 + 眼睛（眼睛可调大小/透明度，不可转发按键）。 */
    public static final String[] ADJUSTABLE = {ID_STEER, ID_DRIFT, ID_NITRO, ID_EMO, ID_TOGGLE};

    public static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    // ---------- 默认位置（占横屏屏幕宽/高的比例） ----------

    public static float defX(String id) {
        switch (id) {
            case ID_STEER: return 0.14f;
            case ID_DRIFT: return 0.64f;
            case ID_NITRO: return 0.74f;
            case ID_EMO: return 0.95f;
            case ID_GEAR: return 0.965f;
            case ID_TOGGLE: return 0.06f;
        }
        return 0.5f;
    }

    public static float defY(String id) {
        switch (id) {
            case ID_STEER: return 0.72f;
            case ID_DRIFT: return 0.84f;
            case ID_NITRO: return 0.84f;
            case ID_EMO: return 0.30f;
            case ID_GEAR: return 0.075f;
            case ID_TOGGLE: return 0.30f;
        }
        return 0.5f;
    }

    // ---------- 尺寸基准 ----------

    public static float baseDp(String id) {
        switch (id) {
            case ID_STEER: return 190f;
            case ID_DRIFT:
            case ID_NITRO:
            case ID_EMO: return 60f;
            case ID_GEAR: return 40f;
            case ID_TOGGLE: return 42f;
        }
        return 60f;
    }

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static int sizePx(Context c, String id) {
        return Math.max(1, Math.round(dp(c, baseDp(id) * scale(c, id))));
    }

    // ---------- 单个控件参数 ----------

    public static boolean enabled(Context c, String id) {
        return sp(c).getBoolean("en_" + id, true);
    }

    public static void setEnabled(Context c, String id, boolean v) {
        sp(c).edit().putBoolean("en_" + id, v).apply();
    }

    /** 0.5 ~ 2.0 */
    public static float scale(Context c, String id) {
        return sp(c).getFloat("sc_" + id, 1f);
    }

    public static void setScale(Context c, String id, float v) {
        if (v < 0.5f) v = 0.5f;
        if (v > 2f) v = 2f;
        sp(c).edit().putFloat("sc_" + id, v).apply();
    }

    /** 0.35 ~ 1.0：下限 0.35，避免调到近乎隐形后找不到控件（存量低值读取时自动抬升）。 */
    public static float alpha(Context c, String id) {
        float a = sp(c).getFloat("al_" + id, 0.86f);
        if (a < 0.35f) a = 0.35f;
        if (a > 1f) a = 1f;
        return a;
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

    public static void resetPos(Context c, String id) {
        sp(c).edit().remove("px_" + id).remove("py_" + id).apply();
    }

    public static void resetAllPos(Context c) {
        SharedPreferences.Editor e = sp(c).edit();
        for (String id : CONTROLS) e.remove("px_" + id).remove("py_" + id);
        e.remove("px_" + ID_GEAR).remove("py_" + ID_GEAR);
        e.apply();
    }

    /** 恢复全部默认：位置、大小、透明度、曲线、死区、显隐状态。 */
    public static void resetAll(Context c) {
        SharedPreferences.Editor e = sp(c).edit();
        for (String id : ADJUSTABLE) {
            e.remove("px_" + id).remove("py_" + id);
            e.remove("sc_" + id).remove("al_" + id);
        }
        e.remove("px_" + ID_GEAR).remove("py_" + ID_GEAR);
        e.remove("curve").remove("dz").remove("hud_hidden");
        e.apply();
    }

    // ---------- 其他按键的显隐 ----------

    public static boolean hudHidden(Context c) {
        return sp(c).getBoolean("hud_hidden", false);
    }

    public static void setHudHidden(Context c, boolean v) {
        sp(c).edit().putBoolean("hud_hidden", v).apply();
    }

    // ---------- 转向曲线 ----------

    /** 5 个控制点（x = 0, 1/4, 2/4, 3/4, 1 处的输出 y），首尾固定为 0 / 1。 */
    public static float[] curve(Context c) {
        float[] r = {0f, 0.25f, 0.5f, 0.75f, 1f};
        String s = sp(c).getString("curve", "");
        if (s != null && !s.isEmpty()) {
            String[] p = s.split(",");
            if (p.length == 5) {
                for (int i = 1; i < 4; i++) {
                    try { r[i] = Float.parseFloat(p[i].trim()); } catch (Exception e) { /* ignore */ }
                }
            }
        }
        r[0] = 0f;
        r[4] = 1f;
        for (int i = 0; i < 5; i++) {
            if (r[i] < 0f) r[i] = 0f;
            if (r[i] > 1f) r[i] = 1f;
        }
        for (int i = 1; i < 5; i++) if (r[i] < r[i - 1]) r[i] = r[i - 1];
        for (int i = 3; i >= 0; i--) if (r[i] > r[i + 1]) r[i] = r[i + 1];
        return r;
    }

    public static void setCurve(Context c, float[] p) {
        sp(c).edit().putString("curve", p[0] + "," + p[1] + "," + p[2] + "," + p[3] + "," + p[4]).apply();
    }

    public static float deadzone(Context c) {
        float dz = sp(c).getFloat("dz", 0.06f);
        if (dz < 0f) dz = 0f;
        if (dz > 0.4f) dz = 0.4f;
        return dz;
    }

    public static void setDeadzone(Context c, float v) {
        if (v < 0f) v = 0f;
        if (v > 0.4f) v = 0.4f;
        sp(c).edit().putFloat("dz", v).apply();
    }

    /** r 为摇杆推出比例 0..1，返回经过死区与曲线后的输出 0..1。 */
    public static float evalCurve(float[] pts, float dz, float r) {
        if (r <= dz) return 0f;
        float t = (r - dz) / (1f - dz);
        if (t > 1f) t = 1f;
        float x = t * 4f;
        int i = (int) x;
        if (i >= 4) return pts[4];
        float f = x - i;
        return pts[i] + (pts[i + 1] - pts[i]) * f;
    }

    // ---------- 布局导出 / 导入（JSON，走剪贴板分享） ----------

    /** 全部可分享参数打包为 JSON 字符串。 */
    public static String exportLayout(Context c) {
        try {
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("version", 1);
            for (String id : CONTROLS) {
                org.json.JSONObject p = new org.json.JSONObject();
                p.put("x", posX(c, id));
                p.put("y", posY(c, id));
                p.put("sc", scale(c, id));
                p.put("al", alpha(c, id));
                o.put(id, p);
            }
            org.json.JSONObject t = new org.json.JSONObject();
            t.put("x", posX(c, ID_TOGGLE));
            t.put("y", posY(c, ID_TOGGLE));
            t.put("sc", scale(c, ID_TOGGLE));
            t.put("al", alpha(c, ID_TOGGLE));
            o.put(ID_TOGGLE, t);
            float[] cv = curve(c);
            o.put("curve", cv[0] + "," + cv[1] + "," + cv[2] + "," + cv[3] + "," + cv[4]);
            o.put("dz", deadzone(c));
            return o.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 从 JSON 恢复布局；返回是否成功（部分字段缺失时跳过该字段）。 */
    public static boolean importLayout(Context c, String json) {
        try {
            org.json.JSONObject o = new org.json.JSONObject(json);
            for (String id : CONTROLS) {
                if (!o.has(id)) continue;
                org.json.JSONObject p = o.getJSONObject(id);
                setPos(c, id, (float) p.optDouble("x", defX(id)), (float) p.optDouble("y", defY(id)));
                setScale(c, id, (float) p.optDouble("sc", 1f));
                setAlpha(c, id, (float) p.optDouble("al", 0.86f));
            }
            if (o.has(ID_TOGGLE)) {
                org.json.JSONObject t = o.getJSONObject(ID_TOGGLE);
                setPos(c, ID_TOGGLE, (float) t.optDouble("x", defX(ID_TOGGLE)),
                        (float) t.optDouble("y", defY(ID_TOGGLE)));
                setScale(c, ID_TOGGLE, (float) t.optDouble("sc", 1f));
                setAlpha(c, ID_TOGGLE, (float) t.optDouble("al", 0.86f));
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

    // ---------- 布局页悬浮面板位置（按屏幕比例记录的位移量） ----------

    public static float barX(Context c) { return sp(c).getFloat("bar_x", 0f); }
    public static float barY(Context c) { return sp(c).getFloat("bar_y", 0f); }

    public static void setBarPos(Context c, float x, float y) {
        sp(c).edit().putFloat("bar_x", x).putFloat("bar_y", y).apply();
    }

    // ---------- 选中项 / 运行状态 / 令牌 ----------

    public static String selected(Context c) {
        String s = sp(c).getString("sel", ID_STEER);
        for (String id : ADJUSTABLE) if (id.equals(s)) return s;
        return ID_STEER;
    }

    public static void setSelected(Context c, String id) {
        sp(c).edit().putString("sel", id).apply();
    }

    // ---------- 触摸原始坐标映射（8 种候选里的哪一个，-1=尚未校准） ----------

    public static int touchHyp(Context c) {
        int v = sp(c).getInt("touch_hyp", -1);
        return (v >= 0 && v < 8) ? v : -1;
    }

    public static void setTouchHyp(Context c, int hyp) {
        if (hyp < 0 || hyp >= 8) return;
        if (sp(c).getInt("touch_hyp", -1) == hyp) return;
        sp(c).edit().putInt("touch_hyp", hyp).apply();
    }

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
            t = UUID.randomUUID().toString().replace("-", "");
            p.edit().putString("token", t).commit();
        }
        return t;
    }
}
