package com.pressguard.notifier;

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
        if ("com.pressguard.notifier.STOP".equals(action)) {
            service.setAction("STOP");
            context.startForegroundService(service);
        } else if ("com.pressguard.notifier.START".equals(action)) {
            context.startForegroundService(service);
        } else if ("com.pressguard.notifier.DIAL".equals(action)) {
            Intent dial = new Intent(context, EmergencyActivity.class);
            dial.putExtras(intent);
            dial.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                context.startActivity(dial);
            } catch (Throwable t) {
                android.util.Log.w("PressGuardApp", "DIAL broadcast failed: " + t);
            }
        }
    }
}
