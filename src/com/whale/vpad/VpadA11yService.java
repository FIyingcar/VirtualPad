package com.whale.vpad;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.accessibility.AccessibilityEvent;

/**
 * 仅用于提供「无障碍悬浮窗」（TYPE_ACCESSIBILITY_OVERLAY）的显示层。
 * 无障碍悬浮窗不被 ColorOS 记作第三方悬浮小窗，行为更接近系统自己的悬浮层。
 * 未开启时 OverlayService 会回落到普通悬浮窗（TYPE_APPLICATION_OVERLAY），功能不受影响。
 *
 * 本服务不读取屏幕内容、不监听操作。
 */
public class VpadA11yService extends AccessibilityService {
    /** 已连接的无障碍服务实例；未开启时为 null。 */
    public static volatile VpadA11yService inst;

    /** 本服务的规范组件名（包名/类全名）。 */
    public static String selfName() {
        return VpadA11yService.class.getPackage().getName() + "/"
                + VpadA11yService.class.getName();
    }

    /**
     * 判断「已启用的无障碍服务」列表里的某项是不是本服务。
     * ColorOS 设置页的开关会把条目写成短名（com.whale.vpad/.VpadA11yService），
     * 直接字符串比较全名会判成「未启用」→ 误加重复条目/误报未开启，所以这里做规范化。
     */
    public static boolean isSelf(String entry) {
        if (entry == null) return false;
        String t = entry.trim();
        int i = t.indexOf('/');
        if (i <= 0 || i >= t.length() - 1) return false;
        String p = t.substring(0, i).trim();
        String c = t.substring(i + 1).trim();
        if (c.startsWith(".")) c = p + c;
        return p.equals(VpadA11yService.class.getPackage().getName())
                && c.equals(VpadA11yService.class.getName());
    }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        inst = this;
        notifyOverlay();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        // 不需要任何事件
    }

    @Override public void onInterrupt() {
        // 不需要中断处理
    }

    @Override public boolean onUnbind(Intent intent) {
        if (inst == this) inst = null;
        notifyOverlay();
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        if (inst == this) inst = null;
        notifyOverlay();
        super.onDestroy();
    }

    private void notifyOverlay() {
        OverlayService svc = OverlayService.inst;
        if (svc != null) svc.onA11yChanged();
    }
}
