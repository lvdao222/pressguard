package com.pressguard.notifier;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.WindowManager;

/**
 * Thin trampoline for the root guard.
 *
 * Root can only start activities through `am`, and MIUI sometimes rejects a
 * background start from the shell UID. This app is a normal installed app, so
 * starting the emergency dialer from here goes through the same path as the
 * user tapping the dialer icon. It never places a call by itself unless the
 * caller explicitly asks for ACTION_CALL.
 */
public class EmergencyActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        Intent in = getIntent();
        String number = in == null ? "110" : in.getStringExtra("number");
        if (number == null || number.isEmpty()) number = "110";
        boolean call = in != null && in.getBooleanExtra("call", false);

        Uri uri = Uri.parse("tel:" + number);
        boolean launched = false;

        if (call) {
            // A real alarm wants the call placed, not just the dialer opened.
            // ACTION_CALL is the public path; CALL_EMERGENCY is the hidden one
            // some ROMs require for 110/112/119.
            launched = launch(new Intent(Intent.ACTION_CALL, uri), "ACTION_CALL");
            if (!launched) {
                launched = launch(new Intent("android.intent.action.CALL_EMERGENCY", uri),
                        "CALL_EMERGENCY");
            }
        }

        // MIUI's lock-screen emergency dialer is a separate activity. Opening
        // it explicitly avoids the normal dialer's "unlock first" restriction.
        if (!launched) {
            Intent emergency = new Intent("com.android.phone.EmergencyDialer.DIAL", uri);
            emergency.setComponent(new ComponentName(
                    "com.android.phone", "com.android.phone.EmergencyDialer"));
            launched = launch(emergency, "EmergencyDialer.DIAL");
        }
        if (!launched) {
            launched = launch(new Intent(Intent.ACTION_DIAL, uri), "ACTION_DIAL");
        }

        Log.i("PressGuardApp", "EmergencyActivity number=" + number
                + " call=" + call + " launched=" + launched);
        finish();
        overridePendingTransition(0, 0);
    }

    private boolean launch(Intent intent, String name) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            startActivity(intent);
            Log.i("PressGuardApp", "EmergencyActivity started " + name);
            return true;
        } catch (Throwable t) {
            Log.w("PressGuardApp", "EmergencyActivity " + name + " failed: " + t);
            return false;
        }
    }
}
