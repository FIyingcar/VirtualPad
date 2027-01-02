package com.whale.vpad;

/** 控件的静态定义：id、类型、HID 按钮位。位置/尺寸等默认值见 Prefs。 */
public final class Control {
    private Control() {}

    public static final String STEER = "steer";
    public static final String DRIFT = "drift";
    public static final String NITRO = "nitro";
    public static final String EMO = "emo";
    public static final String TOGGLE = "toggle";

    /** 可开关的操控键（眼睛收起时隐藏的那些）。 */
    public static final String[] RUNTIME = {STEER, DRIFT, NITRO, EMO};
    /** 布局页可选中调整的全部控件（含眼睛）。 */
    public static final String[] ALL = {STEER, DRIFT, NITRO, EMO, TOGGLE};

    public static final int KIND_STEER = 0;
    public static final int KIND_DRIFT = 1;
    public static final int KIND_NITRO = 2;
    public static final int KIND_EMO = 3;
    public static final int KIND_TOGGLE = 4;

    /** Xbox 360 手柄按钮位（HID 报告里的 bit）。 */
    public static final int HID_A = 0;
    public static final int HID_X = 3;
    public static final int HID_Y = 4;

    public static int kindOf(String id) {
        if (STEER.equals(id)) return KIND_STEER;
        if (DRIFT.equals(id)) return KIND_DRIFT;
        if (NITRO.equals(id)) return KIND_NITRO;
        if (EMO.equals(id)) return KIND_EMO;
        return KIND_TOGGLE;
    }

    /** 按下时发给手柄的按钮位；无对应按钮（摇杆/眼睛）返回 -1。 */
    public static int hidBit(int kind) {
        if (kind == KIND_NITRO) return HID_A;
        if (kind == KIND_DRIFT) return HID_X;
        if (kind == KIND_EMO) return HID_Y;
        return -1;
    }
}
