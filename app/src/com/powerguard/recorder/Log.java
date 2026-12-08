package com.powerguard.recorder;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

final class Log {
    private static final String DIR = "/data/adb/powerguard";
    private static final File FILE = new File(DIR, "powerguard.log");
    private static final long MAX = 2L * 1024 * 1024;

    private Log() {
    }

    static void i(String msg) {
        write("I", msg);
    }

    static void w(String msg) {
        write("W", msg);
    }

    private static synchronized void write(String level, String msg) {
        String line = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date())
                + " " + level + " " + msg + "\n";
        android.util.Log.println(level.equals("W") ? android.util.Log.WARN : android.util.Log.INFO,
                "PowerGuard", msg);
        try {
            File dir = new File(DIR);
            if (!dir.exists()) dir.mkdirs();
            if (FILE.length() > MAX) {
                File old = new File(DIR, "powerguard.log.1");
                old.delete();
                FILE.renameTo(old);
            }
            try (FileWriter fw = new FileWriter(FILE, true)) {
                fw.write(line);
            }
        } catch (Throwable ignored) {
        }
    }
}
