package com.powerguard.recorder;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Best-effort vibration without an Android Context. Different vendors expose
 * the vibrator through different sysfs nodes, so every path is optional.
 */
final class Vibrate {
    private static final String[] NODES = {
            "/sys/class/leds/vibrator/activate",
            "/sys/class/timed_output/vibrator/enable",
            "/sys/devices/virtual/timed_output/vibrator/enable",
            "/sys/class/leds/timed_output/enable"
    };

    private Vibrate() {
    }

    static void pattern(long[] timings) {
        Thread t = new Thread(() -> {
            for (int i = 0; i < timings.length; i++) {
                long ms = timings[i];
                if (ms <= 0) continue;
                boolean on = i % 2 == 1;
                if (on) pulse(ms);
                else Shell.sleep(ms);
            }
        }, "powerguard-vibrate");
        t.setDaemon(true);
        t.start();
    }

    private static void pulse(long ms) {
        for (String node : NODES) {
            File f = new File(node);
            if (!f.exists()) continue;
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(String.valueOf(ms).getBytes());
                out.flush();
                Shell.sleep(ms);
                return;
            } catch (Throwable ignored) {
            }
        }
        Shell.sh("cmd vibrator_manager vibrate " + ms + " 2>/dev/null");
    }
}
