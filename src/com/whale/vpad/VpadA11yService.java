package com.whale.vpad;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.accessibility.AccessibilityEvent;

/**
 * 仅用于提供「无障碍悬浮窗」（TYPE_ACCESSIBILITY_OVERLAY）的显示层。
 *
 * 为什么不直接用 TYPE_APPLICATION_OVERLAY：ColorOS 的 Osense 小窗场景（FloatWindowComplexScene）
 * 会把第三方应用的 APPLICATION_OVERLAY 窗口记为「悬浮小窗」，系统据此切换显示面板特性
 * （OplusDisplayFeatureUIR 等），游戏画面会整体发白。无障碍悬浮窗不参与该场景判定，
 * 表现和 Scene 的性能监视器一致。
 *
 * 本服务不读取屏幕内容、不监听操作。
 */
public class VpadA11yService extends AccessibilityService {
    /** 已连接的无障碍服务实例；未开启时为 null（OverlayService 回落到普通悬浮窗）。 */
    public static volatile VpadA11yService inst;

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
