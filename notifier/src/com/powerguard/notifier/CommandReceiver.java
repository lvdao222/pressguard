package com.powerguard.notifier;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
public class CommandReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (action == null) return;

        Intent service = new Intent(context, RecorderService.class);
        if ("com.powerguard.notifier.STOP".equals(action)) {
            service.setAction("STOP");
            context.startForegroundService(service);
        } else if ("com.powerguard.notifier.START".equals(action)) {
            context.startForegroundService(service);
        } else if ("com.powerguard.notifier.DIAL".equals(action)) {
            Intent dial = new Intent(context, EmergencyActivity.class);
            dial.putExtras(intent);
            dial.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                context.startActivity(dial);
            } catch (Throwable t) {
                android.util.Log.w("PowerGuardApp", "DIAL broadcast failed: " + t);
            }
        }
    }
}
