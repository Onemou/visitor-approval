package com.example.keepalive;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** 第 4 层保活：开机自启。用户上次打开着，重启手机后自动接着跑。 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Prefs.enabled(context)) { return; }
        Intent i = new Intent(context, LoopService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(i);
            } else {
                context.startService(i);
            }
        } catch (Throwable ignored) { }
        Watchdog.arm(context);
    }
}
