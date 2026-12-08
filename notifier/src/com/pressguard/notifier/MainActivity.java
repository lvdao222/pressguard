package com.pressguard.notifier;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.graphics.Typeface;
import android.util.TypedValue;
import java.io.File;

public class MainActivity extends Activity {
    private static final int REQ_AUDIO = 1001;
    private static final int REQ_NOTIF = 1002;

    private TextView status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(24);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(Color.parseColor("#101418"));

        TextView title = new TextView(this);
        title.setText("PressGuard");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        status = new TextView(this);
        status.setTextColor(Color.parseColor("#9AA4AE"));
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        status.setPadding(0, dp(12), 0, dp(20));
        root.addView(status);

        root.addView(button("授予麦克风权限", v -> requestAudio()));
        root.addView(button("允许通知", v -> requestNotifications()));
        root.addView(button("关闭电池优化", v -> requestBattery()));
        root.addView(button("录音测试（5 秒）", v -> testRecord()));
        root.addView(button("停止录音", v -> stop()));

        TextView note = new TextView(this);
        note.setText("\n电源键监听由 root 模块负责，本应用只负责录音和通知。\n"
                + "录音时通知栏会出现“停止录音”按钮，点它即可保存。\n"
                + "录音保存在 /sdcard/PressGuard/，不会自动删除。");
        note.setTextColor(Color.parseColor("#6E7A85"));
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        root.addView(note);

        setContentView(root);
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private Button button(String text, android.view.View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private void refresh() {
        boolean audio = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        boolean notif = Build.VERSION.SDK_INT < 33
                || checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                == PackageManager.PERMISSION_GRANTED;
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean ignoring = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());

        File beat = new File(getFilesDir(), "heartbeat.txt");
        boolean recording = beat.exists()
                && System.currentTimeMillis() - beat.lastModified() < 12000;

        status.setText("录音状态：" + (recording ? "正在录音" : "空闲")
                + "\n麦克风：" + (audio ? "已授权" : "未授权")
                + "\n通知：" + (notif ? "已允许" : "未允许")
                + "\n电池优化：" + (ignoring ? "已关闭" : "未关闭"));
    }

    private void requestAudio() {
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
    }

    private void requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
        } else {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        }
    }

    private void requestBattery() {
        Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
        i.setData(Uri.parse("package:" + getPackageName()));
        try {
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    private void testRecord() {
        startForegroundService(new Intent(this, RecorderService.class));
    }

    private void stop() {
        Intent i = new Intent(this, RecorderService.class);
        i.setAction("STOP");
        startForegroundService(i);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        refresh();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
