package com.example.keepalive;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/**
 * 第 1 层保活：前台服务。
 *
 * 有了常驻通知，进程优先级会拉到"前台"，正常的内存回收不会先动它。
 * 真正的循环在 LoopEngine，这里只管两件事：挂着不被杀、通知栏显示状态。
 */
public class LoopService extends Service implements LoopEngine.Listener {

    private static final int ID = 2001;
    private static final String CH = "keepalive_status";

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CH) == null) {
            NotificationChannel ch = new NotificationChannel(CH, "后台运行状态", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        LoopEngine e = LoopEngine.get(this);
        e.addListener(this);
        if (Prefs.enabled(this)) {
            e.start();
        }
        startForeground(ID, build(e));
        // 每起一次服务都续上看门狗，保证闹钟链条一直在
        Watchdog.arm(this);
        return START_STICKY;
    }

    /**
     * 用户从最近任务里把 App 划掉时回调。
     * 此时进程随时会死，安排一个 5 秒后的闹钟让系统把自己重新拉起来。
     */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        LoopEngine e = LoopEngine.get(this);
        if (Prefs.enabled(this)) {
            Watchdog.armAfter(this, 5_000L);
            try { startForeground(ID, build(e)); } catch (Throwable ignored) { }
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onChanged() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) { nm.notify(ID, build(LoopEngine.get(this))); }
    }

    private Notification build(LoopEngine e) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));

        String title = "后台守护 · " + (e.isRunning() ? "运行中" : "已停止");
        String text = e.phase() + " ｜ 累计 " + e.beats() + " 拍";

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi);
        return b.build();
    }

    @Override
    public void onDestroy() {
        LoopEngine.get(this).removeListener(this);
        // 服务被系统回收时留个后手：只要用户还开着，10 秒后再拉起来
        if (Prefs.enabled(this)) {
            Watchdog.armAfter(this, 10_000L);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
