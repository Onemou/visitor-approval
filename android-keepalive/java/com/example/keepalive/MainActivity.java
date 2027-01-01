package com.example.keepalive;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 演示界面：一个开关 + 两行状态 + 两个系统权限引导。
 *
 * 真机上判断保活是否生效，最直接的办法是：
 *   打开开关 → 划掉最近任务 → 十秒内通知栏应该自己回来。
 */
public class MainActivity extends Activity implements LoopEngine.Listener {

    private TextView tvState;
    private TextView tvBeats;
    private Button btnToggle;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        tvState = findViewById(R.id.tv_state);
        tvBeats = findViewById(R.id.tv_beats);
        btnToggle = findViewById(R.id.btn_toggle);

        btnToggle.setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) { toggle(); }
        });

        findViewById(R.id.btn_battery).setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) { openBatteryWhitelist(); }
        });

        findViewById(R.id.btn_autostart).setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) { openAppDetail(); }
        });

        // Android 13 起通知要显式申请，不申请前台服务的通知会被静默吞掉
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{ Manifest.permission.POST_NOTIFICATIONS }, 100);
        }
    }

    private void toggle() {
        boolean on = Prefs.enabled(this);
        Prefs.setEnabled(this, !on);

        Intent i = new Intent(this, LoopService.class);
        if (!on) {
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(i);
            } else {
                startService(i);
            }
            Watchdog.arm(this);
            Toast.makeText(this, "已开始守护，划掉后台试试", Toast.LENGTH_SHORT).show();
        } else {
            Watchdog.disarm(this);
            stopService(i);
            LoopEngine.get(this).stop();
            Toast.makeText(this, "已停止守护", Toast.LENGTH_SHORT).show();
        }
        refresh();
    }

    private void openBatteryWhitelist() {
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
                return;
            }
        } catch (Throwable ignored) { }
        try {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        } catch (Throwable t) {
            Toast.makeText(this, "该机型没有这个设置页，请到系统设置里手动关闭电池优化", Toast.LENGTH_LONG).show();
        }
    }

    /** 国产 ROM 的"自启动 / 后台弹出"开关都在应用详情页里，只能引导用户手动开 */
    private void openAppDetail() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "打开应用详情页失败", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean inBatteryWhitelist() {
        if (Build.VERSION.SDK_INT < 23) { return true; }
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void refresh() {
        LoopEngine e = LoopEngine.get(this);
        btnToggle.setText(Prefs.enabled(this) ? "停止守护" : "开始守护");
        tvState.setText("状态：" + e.phase()
                + (inBatteryWhitelist() ? "　· 已免电池优化" : "　· 未免电池优化"));
        tvBeats.setText("累计心跳：" + e.beats() + " 拍");
    }

    @Override
    public void onChanged() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() { refresh(); }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        LoopEngine.get(this).addListener(this);
        refresh();
    }

    @Override
    protected void onPause() {
        LoopEngine.get(this).removeListener(this);
        super.onPause();
    }
}
