package com.pressguard.notifier;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * Invisible activity used only as a fallback when a background service start
 * is rejected. Android allows a background activity start for apps holding
 * SYSTEM_ALERT_WINDOW, and starting the service from an activity puts the app
 * in the foreground so the foreground-service start is always legal.
 */
public class SilentStartActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent i = new Intent(this, RecorderService.class);
        Intent source = getIntent();
        String action = source == null ? null : source.getAction();
        if ("com.pressguard.notifier.STOP".equals(action)) {
            i.setAction("STOP");
        }
        if (source != null && source.hasExtra("sample_rate")) {
            i.putExtra("sample_rate", source.getIntExtra("sample_rate", 0));
        }
        startForegroundService(i);
        finish();
        overridePendingTransition(0, 0);
    }
}
