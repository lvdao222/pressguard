package com.powerguard.recorder;

import java.io.File;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class Guard {
    private final Config cfg;
    private final Recorder recorder;
    private final Alarmer alarmer;

    private final ArrayDeque<Long> recordPresses = new ArrayDeque<>();
    private final ArrayDeque<Long> alarmPresses = new ArrayDeque<>();
    private boolean recordTriggered;
    private boolean alarmFired;
    private long lastAlarmAt;

    private volatile boolean running = true;

    Guard(Config cfg, Recorder recorder, Alarmer alarmer) {
        this.cfg = cfg;
        this.recorder = recorder;
        this.alarmer = alarmer;
    }

    void start() {
        Thread control = new Thread(this::watchControl, "pg-control");
        control.setDaemon(true);
        control.start();

        Thread supervisor = new Thread(this::supervise, "pg-supervisor");
        supervisor.setDaemon(true);
        supervisor.start();

        Thread heartbeat = new Thread(this::heartbeat, "pg-heartbeat");
        heartbeat.setDaemon(true);
        heartbeat.start();
    }

    void stop() {
        running = false;
        recorder.stop();
    }

    private void heartbeat() {
        while (running) {
            Shell.sleep(60000);
            if (running) Log.i("alive, presses=" + alarmPresses.size()
                    + " recording=" + recorder.isActive());
        }
    }

    private void supervise() {
        Recorder.migrateStale();
        List<InputDevices.Device> devices = InputDevices.scan();
        InputDevices.Device power = firstPower(devices);
        while (running && power == null) {
            Log.w("no power-key device yet; rescanning in 10s");
            Shell.sleep(10000);
            devices = InputDevices.scan();
            power = firstPower(devices);
        }
        if (!running) return;

        Log.i("power device: " + power.name + " " + power.path
                + " (volume=" + power.hasVolume + ")");
        final InputDevices.Device chosen = power;
        Thread t = new Thread(() -> read(chosen, true), "pg-power");
        t.start();

        Set<String> seen = new HashSet<>();
        seen.add(chosen.path);
        for (InputDevices.Device d : devices) {
            if (!d.hasVolume || seen.contains(d.path)) continue;
            seen.add(d.path);
            Log.i("volume device: " + d.name + " " + d.path);
            Thread vt = new Thread(() -> read(d, false), "pg-volume-" + d.path);
            vt.setDaemon(true);
            vt.start();
        }

        Log.i("guard ready, recordAfter=" + cfg.recordAfter + " alarmAfter=" + cfg.alarmAfter
                + " safeTest=" + cfg.safeTest + " debug=" + cfg.debug
                + " number=" + cfg.effectiveNumber());

        // `test-record` and real use both depend on the helper being alive.
        // Check once at startup so a missing permission is visible in the log
        // instead of only showing up as "nothing happened" on the device.
        Thread check = new Thread(() -> {
            Shell.sleep(3000);
            String pkg = Shell.sh("pm path com.powerguard.notifier 2>&1");
            if (!pkg.contains("package:")) {
                Log.w("helper app is NOT installed; recording has no notification");
                return;
            }
            String rec = Shell.sh("appops get com.powerguard.notifier RECORD_AUDIO 2>&1");
            Log.i("helper record permission: " + rec.trim());
            Recorder.migrateStale();
        }, "pg-helper-check");
        check.setDaemon(true);
        check.start();
    }

    private InputDevices.Device firstPower(List<InputDevices.Device> devices) {
        for (InputDevices.Device d : devices) {
            if (d.hasPower && openable(d.path)) return d;
        }
        return null;
    }

    private boolean openable(String path) {
        try (FileInputStream in = new FileInputStream(path)) {
            return true;
        } catch (Throwable t) {
            Log.w("cannot open " + path + ": " + t);
            return false;
        }
    }

    /**
     * Reads one evdev node. On MTK devices power and volume share a node, so a
     * single reader must handle both key codes; opening the node twice would
     * split the event stream between threads.
     */
    private void read(InputDevices.Device dev, boolean handlePower) {
        while (running) {
            try (FileInputStream in = new FileInputStream(dev.path)) {
                byte[] buf = new byte[24];
                long downAt = 0;
                boolean down = false;
                while (running) {
                    int n = in.read(buf);
                    if (n != 24) continue;
                    ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
                    int type = bb.getShort(16) & 0xffff;
                    int code = bb.getShort(18) & 0xffff;
                    int value = bb.getInt(20);
                    if (type != InputDevices.EV_KEY) continue;

                    if (handlePower && code == InputDevices.KEY_POWER) {
                        long now = System.currentTimeMillis();
                        if (value == 1) {
                            down = true;
                            downAt = now;
                        } else if (value == 0 && down) {
                            down = false;
                            long held = now - downAt;
                            if (held >= cfg.longPressMs) {
                                Log.i("long press " + held + "ms ignored");
                            } else {
                                onShortPress(now);
                            }
                        }
                    } else if (code == InputDevices.KEY_VOLUMEDOWN && value == 1) {
                        onVolumeDown();
                    }
                }
            } catch (Throwable t) {
                if (running) {
                    Log.w("read " + dev.path + " failed: " + t);
                    Shell.sleep(1500);
                }
            }
        }
    }

    private synchronized void onVolumeDown() {
        if (alarmer.isCounting()) {
            Log.i("volume-down cancels alarm countdown");
            alarmer.cancel();
            // Re-arm immediately: cancelling means "not this time", so a fresh
            // run of presses should be able to trigger the alarm again without
            // waiting out the anti-spam window.
            alarmFired = false;
            lastAlarmAt = 0;
            // Aborting the alarm also ends the recording it belongs to, so the
            // file is saved immediately instead of recording until morning.
            if (recorder.isActive()) {
                Log.i("stopping recording together with the cancelled alarm");
                recorder.stop();
            }
            return;
        }
        if (recorder.isActive()) {
            Log.i("volume-down stops recording");
            recorder.stop();
        }
    }

    private synchronized void onShortPress(long now) {
        long recordCutoff = now - cfg.recordWindowSec * 1000L;
        while (!recordPresses.isEmpty() && recordPresses.peekFirst() < recordCutoff) {
            recordPresses.pollFirst();
        }
        long alarmCutoff = now - cfg.alarmWindowSec * 1000L;
        while (!alarmPresses.isEmpty() && alarmPresses.peekFirst() < alarmCutoff) {
            alarmPresses.pollFirst();
        }

        if (recordPresses.isEmpty()) recordTriggered = false;
        if (alarmPresses.isEmpty() && now - lastAlarmAt > 30000L) alarmFired = false;

        recordPresses.addLast(now);
        alarmPresses.addLast(now);

        Log.i("short press: record=" + recordPresses.size() + "/" + cfg.recordAfter
                + " alarm=" + alarmPresses.size() + "/" + cfg.alarmAfter);

        if (!alarmFired && alarmPresses.size() >= cfg.alarmAfter) {
            alarmFired = true;
            lastAlarmAt = now;
            startAlarm();
            return;
        }
        if (!recordTriggered && recordPresses.size() >= cfg.recordAfter) {
            recordTriggered = true;
            startRecording();
        }
    }

    private void startRecording() {
        Thread t = new Thread(() -> {
            if (recorder.start(cfg)) {
                Log.i("recording triggered");
                Vibrate.pattern(new long[]{0, 60, 90, 60});
            }
        }, "pg-start-record");
        t.setDaemon(true);
        t.start();
    }

    private void startAlarm() {
        // The countdown must start immediately; starting the recorder can block
        // for several seconds on ROMs that throttle foreground services, and
        // delaying the alarm is far worse than missing a few seconds of audio.
        alarmer.startCountdown();
        Thread t = new Thread(() -> {
            Log.i("alarm triggered");
            if (!recorder.isActive()) recorder.start(cfg);
        }, "pg-start-alarm");
        t.setDaemon(true);
        t.start();
        Vibrate.pattern(new long[]{0, 200, 150, 200, 150, 400});
    }

    /** Used by the remote test commands so a second run is not rate-limited. */
    synchronized void resetTestState() {
        recordPresses.clear();
        alarmPresses.clear();
        recordTriggered = false;
        alarmFired = false;
        lastAlarmAt = 0;
    }

    private void watchControl() {
        File injectPress = new File(Config.DIR + "/run/inject_presses");
        File injectCancel = new File(Config.DIR + "/run/inject_cancel");
        File claimedPress = new File(Config.DIR + "/run/inject_presses.tmp");
        File claimedCancel = new File(Config.DIR + "/run/inject_cancel.tmp");
        while (running) {
            try {
                // Claim the request with a rename first. Two guard processes
                // (a stale one that has not exited yet) would otherwise both
                // read the same file and fire the trigger twice.
                if (injectPress.exists() && injectPress.renameTo(claimedPress)) {
                    String v = readSmall(claimedPress);
                    claimedPress.delete();
                    // Test commands must be repeatable: the real 30s anti-spam
                    // window should not make the second test look broken.
                    resetTestState();
                    if (alarmer.isCounting()) {
                        Log.i("control: cancelling the previous test countdown");
                        alarmer.cancel();
                    }
                    int n = parseInt(v, 5);
                    Log.i("control: injecting " + n + " short presses");
                    for (int i = 0; i < n; i++) {
                        onShortPress(System.currentTimeMillis());
                        Shell.sleep(400);
                    }
                }
                if (injectCancel.exists() && injectCancel.renameTo(claimedCancel)) {
                    claimedCancel.delete();
                    Log.i("control: injecting cancel");
                    onVolumeDown();
                }
            } catch (Throwable e) {
                Log.w("control loop: " + e);
            }
            Shell.sleep(500);
        }
    }


    private String readSmall(File f) {
        try (java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.FileReader(f))) {
            return br.readLine();
        } catch (Throwable e) {
            return null;
        }
    }

    private int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable e) {
            return def;
        }
    }
}
