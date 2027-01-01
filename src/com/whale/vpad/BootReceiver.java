package com.whale.vpad;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 开机自启：上次运行中的话（should_run=true），开机后拉起悬浮层服务。
 * 注意：Android 15 起 BOOT_COMPLETED 启动 specialUse 前台服务可能被系统限制，
 * 失败时静默放弃——用户打开应用或进入游戏后看门狗/轮询会自动恢复。
 */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        if (!Prefs.shouldRun(context)) return;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(new Intent(context, OverlayService.class));
            } else {
                context.startService(new Intent(context, OverlayService.class));
            }
        } catch (Throwable t) {
            // 系统限制或权限缺失，交给看门狗与下次打开应用时恢复
        }
    }
}
