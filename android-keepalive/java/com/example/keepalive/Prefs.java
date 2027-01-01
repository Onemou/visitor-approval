package com.example.keepalive;

import android.content.Context;
import android.content.SharedPreferences;

/** 只存一个开关：用户是否希望后台循环一直跑。 */
public final class Prefs {

    private static final String FILE = "keepalive";

    private Prefs() { }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static boolean enabled(Context c) {
        return sp(c).getBoolean("enabled", false);
    }

    public static void setEnabled(Context c, boolean v) {
        sp(c).edit().putBoolean("enabled", v).apply();
    }

    public static int beats(Context c) {
        return sp(c).getInt("beats", 0);
    }

    public static void setBeats(Context c, int v) {
        sp(c).edit().putInt("beats", v).apply();
    }
}
