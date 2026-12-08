package com.powerguard.recorder;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.HashMap;
import java.util.Map;

final class Config {
    static final String DIR = "/data/adb/powerguard";
    static final String FILE = DIR + "/config.conf";
    static final String RECORD_DIR = "/sdcard/PowerGuard";
    static final String RECORD_STAGING = DIR + "/records";

    int recordAfter = 5;
    int alarmAfter = 20;
    int recordWindowSec = 5;
    int alarmWindowSec = 20;
    int longPressMs = 1500;
    int maxRecordSec = 0;
    int cancelSec = 8;
    String alarmNumber = "110";
    String debugNumber = "10086";
    boolean debug = false;
    boolean safeTest = true;
    boolean speakerOn = true;
    int sampleRate = 16000;
    long minFreeBytes = 200L * 1024 * 1024;

    static Config load() {
        Config c = new Config();
        Map<String, String> kv = new HashMap<>();
        try (BufferedReader br = new BufferedReader(new FileReader(FILE))) {
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int eq = line.indexOf('=');
                if (eq > 0) {
                    kv.put(line.substring(0, eq).trim().toUpperCase(),
                            line.substring(eq + 1).trim());
                }
            }
        } catch (Exception ignored) {
        }
        c.recordAfter = getInt(kv, "RECORD_AFTER", c.recordAfter);
        c.alarmAfter = getInt(kv, "ALARM_AFTER", c.alarmAfter);
        c.recordWindowSec = getInt(kv, "RECORD_WINDOW_SEC", c.recordWindowSec);
        c.alarmWindowSec = getInt(kv, "ALARM_WINDOW_SEC", c.alarmWindowSec);
        c.longPressMs = getInt(kv, "LONG_PRESS_MS", c.longPressMs);
        c.maxRecordSec = getInt(kv, "MAX_RECORD_SEC", c.maxRecordSec);
        c.cancelSec = getInt(kv, "CANCEL_SEC", c.cancelSec);
        c.sampleRate = getInt(kv, "SAMPLE_RATE", c.sampleRate);
        c.minFreeBytes = getInt(kv, "MIN_FREE_MB", 200) * 1024L * 1024L;
        c.alarmNumber = get(kv, "ALARM_NUMBER", c.alarmNumber);
        c.debugNumber = get(kv, "DEBUG_NUMBER", c.debugNumber);
        c.debug = getBool(kv, "DEBUG", c.debug);
        c.safeTest = getBool(kv, "SAFE_TEST", c.safeTest);
        c.speakerOn = getBool(kv, "SPEAKER_ON_ALARM", c.speakerOn);
        return c;
    }

    String effectiveNumber() {
        return debug ? debugNumber : alarmNumber;
    }

    private static String get(Map<String, String> kv, String key, String def) {
        String v = kv.get(key);
        return v == null || v.isEmpty() ? def : v;
    }

    private static int getInt(Map<String, String> kv, String key, int def) {
        try {
            return Integer.parseInt(get(kv, key, String.valueOf(def)));
        } catch (Exception e) {
            return def;
        }
    }

    private static boolean getBool(Map<String, String> kv, String key, boolean def) {
        String v = get(kv, key, String.valueOf(def));
        return "1".equals(v) || "true".equalsIgnoreCase(v) || "yes".equalsIgnoreCase(v);
    }
}
