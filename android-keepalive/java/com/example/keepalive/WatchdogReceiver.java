package com.example.keepalive;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 闹钟响 → 检查服务是否还活着 → 不在就拉起来 → 再定下一次闹钟。
 * 即使进程已经被系统杀掉，这个广播仍然会被投递（App 会被冷启动）。
 */
public class WatchdogReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (Prefs.enabled(context)) {
            Intent s = new Intent(context, LoopService.class);
            try {
                if (Build.VERSION.SDK_INT >= 26) {
                    context.startForegroundService(s);
                } else {
                    context.startService(s);
                }
            } catch (Throwable t) {
                // 系统此刻可能因后台限制拒绝启动，30 秒后再试，别放弃
                Watchdog.armAfter(context, 30_000L);
                return;
            }
        }
        // 无论这次拉没拉起来，都续上下一环，保证链条不断
        Watchdog.arm(context);
    }
}
