package com.example.keepalive;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 第 2 层保活：看门狗。
 *
 * 核心问题：用户把 App 从最近任务划掉时，整个进程（含前台服务和里面所有线程）
 * 会被系统直接杀掉，内存里的定时器全部消失。
 *
 * 只有 AlarmManager 的闹钟由系统掌管 —— 进程死了也照样到点发广播，
 * 广播再把服务拉起来。这是唯一能跨进程死亡的机制。
 *
 * 每 60 秒一次，响完立刻续下一次，形成不断链的自愈链。
 */
public final class Watchdog {

    private static final int REQ = 1001;
    public static final long PERIOD_MS = 60_000L;

    private Watchdog() { }

    private static PendingIntent pi(Context c) {
        Intent i = new Intent(c, WatchdogReceiver.class);
        i.setAction("com.example.keepalive.WATCHDOG");
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) { flags |= PendingIntent.FLAG_IMMUTABLE; }
        return PendingIntent.getBroadcast(c, REQ, i, flags);
    }

    public static void arm(Context c) {
        armAfter(c, PERIOD_MS);
    }

    public static void armAfter(Context c, long delayMs) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) { return; }
        long at = System.currentTimeMillis() + Math.max(1000L, delayMs);
        PendingIntent p = pi(c);
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                // Android 12+ 精确闹钟要用户授权，没授权就退化成非精确，但依然会响
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p);
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p);
                }
            } else if (Build.VERSION.SDK_INT >= 23) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, at, p);
            }
        } catch (Throwable t) {
            try { am.set(AlarmManager.RTC_WAKEUP, at, p); } catch (Throwable ignored) { }
        }
    }

    /** 用户主动停止：撤掉闹钟，别在用户不想要的时候还自动拉起 */
    public static void disarm(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) { return; }
        try { am.cancel(pi(c)); } catch (Throwable ignored) { }
    }
}
