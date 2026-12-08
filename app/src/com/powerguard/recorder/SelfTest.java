package com.powerguard.recorder;

import java.io.File;
import java.util.List;

final class SelfTest {
    private SelfTest() {
    }

    static void run(Config cfg) {
        p("PowerGuard selftest");
        p("uid=" + android.os.Process.myUid() + " pid=" + android.os.Process.myPid());
        p("model=" + one(Shell.sh("getprop ro.product.model"))
                + " android=" + one(Shell.sh("getprop ro.build.version.release"))
                + " sdk=" + one(Shell.sh("getprop ro.build.version.sdk"))
                + " rom=" + one(Shell.sh("getprop ro.miui.ui.version.name")));
        p("config: recordAfter=" + cfg.recordAfter + " alarmAfter=" + cfg.alarmAfter
                + " safeTest=" + cfg.safeTest + " debug=" + cfg.debug
                + " number=" + cfg.effectiveNumber());

        p("--- input devices ---");
        List<InputDevices.Device> devices = InputDevices.scan();
        if (devices.isEmpty()) p("NO input devices found");
        for (InputDevices.Device d : devices) {
            p("name=" + d.name + " path=" + d.path + " power=" + d.hasPower
                    + " volume=" + d.hasVolume + " open=" + openable(d.path));
        }

        p("--- recording ---");
        Recorder recorder = new Recorder();
        long t0 = System.currentTimeMillis();
        boolean started = recorder.start(cfg);
        p("start=" + started + " after " + (System.currentTimeMillis() - t0) + "ms");
        if (started) {
            Shell.sleep(2500);
            String path = recorder.path();
            recorder.stop();
            File f = path == null ? null : new File(path);
            p("file=" + path + " exists=" + (f != null && f.exists())
                    + " size=" + (f == null ? 0 : f.length()));
        }

        p("--- ui / emergency dialer ---");
        p("resolve: " + one(Shell.sh(
                "cmd package resolve-activity --brief -a com.android.phone.EmergencyDialer.DIAL -d tel:110")));
        p("start: " + one(Shell.sh(
                "am start -W -a com.android.phone.EmergencyDialer.DIAL -d tel:110", 15000)));
        Shell.sleep(1500);
        String xml = dumpUi();
        if (xml == null) {
            p("ui dump FAILED");
        } else {
            List<Ui.Node> nodes = Ui.parse(xml);
            p("nodes=" + nodes.size() + " digits=" + Ui.countDigits(nodes)
                    + " number=" + Ui.readNumber(nodes)
                    + " call=" + describe(Ui.findCallButton(nodes)));
        }
        p("focus=" + one(Shell.sh("dumpsys window | grep -m1 mCurrentFocus")));
        Shell.sh("input keyevent KEYCODE_BACK");

        p("--- mic errors ---");
        p(one(Shell.sh("logcat -d -t 300 | grep -iE 'AudioRecord|RECORD_AUDIO|AppOps' | tail -6")));
        p("DONE");
    }

    private static String describe(Ui.Node n) {
        return n == null ? "null" : n.cx() + "," + n.cy();
    }

    static void record(Config cfg, int seconds) {
        p("PowerGuard record test, " + seconds + "s");
        p("uid=" + android.os.Process.myUid());
        p("helper app: " + one(Shell.sh("pm path com.powerguard.notifier 2>&1")));
        p("target dir: " + one(Shell.sh("ls -ld " + Config.RECORD_DIR + " 2>&1")));

        Recorder recorder = new Recorder();
        long t0 = System.currentTimeMillis();
        boolean started = recorder.start(cfg);
        p("start=" + started + " after " + (System.currentTimeMillis() - t0) + "ms");
        if (!started) {
            p("FAILED: helper app and root fallback both refused to record");
            p("service: " + one(Shell.sh(
                    "am start-foreground-service -n com.powerguard.notifier/.RecorderService 2>&1")));
            return;
        }

        p("recording file: " + recorder.path());
        Shell.sleep(seconds * 1000L);
        recorder.stop();
        Shell.sleep(1500);

        File f = recorder.currentFile();
        p("result: " + (f == null ? "none" : f.getAbsolutePath()
                + " exists=" + f.exists() + " size=" + f.length()));
        p("target dir: " + one(Shell.sh("ls -l " + Config.RECORD_DIR + " 2>&1 | tail -3")));
        p("app log: " + one(Shell.sh(
                "tail -6 /data/data/com.powerguard.notifier/files/powerguard-app.log 2>&1")));
        p("DONE");
    }

    static void probeDialer(Config cfg, String number) {
        p("PowerGuard dialer probe, number=" + number);
        p("model=" + one(Shell.sh("getprop ro.product.model"))
                + " rom=" + one(Shell.sh("getprop ro.miui.ui.version.name")));
        p("safeTest=" + cfg.safeTest);
        p("resolve EmergencyDialer.DIAL: " + one(Shell.sh(
                "cmd package resolve-activity --brief -a "
                        + "com.android.phone.EmergencyDialer.DIAL -d tel:" + number)));
        p("resolve DIAL_EMERGENCY: " + one(Shell.sh(
                "cmd package resolve-activity --brief -a "
                        + "android.intent.action.DIAL_EMERGENCY")));
        p("default dialer: " + one(Shell.sh(
                "cmd telecom get-default-dialer 2>&1")));

        Alarmer alarmer = new Alarmer(cfg);
        boolean ok = alarmer.probeDialer(number);
        p("probe result: " + ok);
        p("focus: " + one(Shell.sh("dumpsys window | grep -m1 mCurrentFocus")));
        p("DONE");
    }

    static void openDialer(Config cfg, String number) {
        p("PowerGuard open dialer, number=" + number + " (call button is not tapped)");
        p("model=" + one(Shell.sh("getprop ro.product.model"))
                + " rom=" + one(Shell.sh("getprop ro.miui.ui.version.name")));
        Alarmer alarmer = new Alarmer(cfg);
        boolean ok = alarmer.openDialer(number);
        p("open result: " + ok);
        p("focus: " + one(Shell.sh("dumpsys window | grep -m1 mCurrentFocus")));
        p("DONE");
    }

    private static boolean openable(String path) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(path)) {
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private static String dumpUi() {
        for (int i = 0; i < 2; i++) {
            Shell.sh("uiautomator dump /data/local/tmp/pg_selftest_ui.xml", 20000);
            try (java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(
                            new java.io.FileInputStream("/data/local/tmp/pg_selftest_ui.xml")))) {
                StringBuilder sb = new StringBuilder();
                char[] buf = new char[8192];
                int n;
                while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
                String xml = sb.toString();
                if (xml.contains("<hierarchy")) return xml;
            } catch (Throwable ignored) {
            }
            Shell.sleep(300);
        }
        return null;
    }

    private static String one(String s) {
        return s == null ? "" : s.replace('\n', ' ').trim();
    }

    private static void p(String msg) {
        System.out.println(msg);
        Log.i("[selftest] " + msg);
    }
}
