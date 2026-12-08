package com.pressguard.recorder;

public class Main {
    public static void main(String[] args) {
        try {
            if (args.length > 0 && "record-helper".equals(args[0])) {
                recordHelper(args);
                return;
            }
            boolean oneShot = args.length > 0
                    && ("selftest".equals(args[0]) || "record".equals(args[0])
                    || "probe-dialer".equals(args[0])
                    || "open-dialer".equals(args[0])
                    || "record-helper".equals(args[0]));
            if (!oneShot && !SingleInstance.acquire()) {
                Log.w("another PressGuard instance is already running; exiting");
                System.exit(0);
            }
            Log.i("PressGuard starting (pid=" + android.os.Process.myPid()
                    + ", uid=" + android.os.Process.myUid() + ")");
            Config cfg = Config.load();

            if (args.length > 0 && "selftest".equals(args[0])) {
                SelfTest.run(cfg);
                System.exit(0);
            }
            if (args.length > 0 && "record".equals(args[0])) {
                int sec = args.length > 1 ? Integer.parseInt(args[1]) : 5;
                SelfTest.record(cfg, sec);
                System.exit(0);
            }
            if (args.length > 0 && "probe-dialer".equals(args[0])) {
                String number = args.length > 1 ? args[1] : cfg.effectiveNumber();
                SelfTest.probeDialer(cfg, number);
                System.exit(0);
            }
            if (args.length > 0 && "open-dialer".equals(args[0])) {
                String number = args.length > 1 ? args[1] : cfg.effectiveNumber();
                SelfTest.openDialer(cfg, number);
                System.exit(0);
            }

            Recorder recorder = new Recorder();
            Alarmer alarmer = new Alarmer(cfg);
            Guard guard = new Guard(cfg, recorder, alarmer);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                Log.i("shutdown hook");
                guard.stop();
            }, "pg-shutdown"));
            guard.start();

            while (true) {
                Thread.sleep(60000);
            }
        } catch (Throwable t) {
            Log.w("fatal: " + t);
            t.printStackTrace();
            System.exit(1);
        }
    }

    /**
     * Child-process entry for the root recording fallback. Keeping AudioRecord
     * out of the guard process means a vendor codec crash cannot take down the
     * power-key listener and the alarm path with it.
     */
    private static void recordHelper(String[] args) {
        try {
            int rate = Integer.parseInt(args[1]);
            java.io.File out = new java.io.File(args[2]);
            java.io.File stop = new java.io.File(args[3]);
            Log.i("root record child starting, rate=" + rate
                    + " out=" + out + " stop=" + stop);
            RootAudioRecorder recorder = new RootAudioRecorder(rate, out, stop);
            recorder.recordBlocking();
            Log.i("root record child finished");
        } catch (Throwable t) {
            Log.w("root record child failed: " + t);
            t.printStackTrace();
        }
    }
}
