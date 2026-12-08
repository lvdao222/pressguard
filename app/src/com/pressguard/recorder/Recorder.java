package com.pressguard.recorder;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

/**
 * Recording front-end.
 *
 * Primary path: the PressGuard helper APK owns a foreground service with the
 * microphone permission, the wake lock and the "stop" notification. Root only
 * starts/stops it and relocates the finished WAV into /sdcard/PressGuard.
 *
 * Fallback path: if the helper cannot start (not installed, ROM blocks
 * background FGS, notification permission denied), record directly from the
 * root process so the audio is never silently lost. That path has no
 * notification, which is why the helper exists in the first place.
 */
final class Recorder {
    private static final String PKG = "com.pressguard.notifier";
    private static final String SVC = PKG + "/.RecorderService";
    private static final String STOP = "com.pressguard.notifier.STOP";
    private static final String APP_LOG = "/data/data/" + PKG + "/files/pressguard-app.log";
    private static final String CURRENT = "/data/data/" + PKG + "/files/current.txt";
    private static final String HEARTBEAT = "/data/data/" + PKG + "/files/heartbeat.txt";
    private static final String DONE = "/data/data/" + PKG + "/files/done.txt";
    private static final String ERROR = "/data/data/" + PKG + "/files/error.txt";
    private static final String RUN = Config.DIR + "/run";
    private static final String ROOT_STOP = RUN + "/root_record_stop";

    static final String[] DIRS = {
            Config.RECORD_DIR,
            "/sdcard/Android/data/" + PKG + "/files/records",
            "/data/data/" + PKG + "/files/records",
            "/data/user/0/" + PKG + "/files/records",
            Config.RECORD_STAGING
    };

    private volatile boolean active;
    private long startedAt;
    private File file;
    private Thread limiter;
    private Thread watcher;
    private boolean viaApp;
    private Process rootProcess;
    private File rootStop;

    boolean isActive() {
        return active;
    }

    long elapsedMs() {
        return active ? System.currentTimeMillis() - startedAt : 0;
    }

    File currentFile() {
        return file;
    }

    String path() {
        return file == null ? null : file.getAbsolutePath();
    }

    /**
     * Moves recordings left in the staging folder by an older version or by a
     * crash, so nothing is stranded outside /sdcard/PressGuard.
     */
    static void migrateStale() {
        String livePath = null;
        try (BufferedReader br = new BufferedReader(new FileReader(CURRENT))) {
            String p = br.readLine();
            if (p != null) livePath = p.trim();
        } catch (Throwable ignored) {
        }
        File beat = new File(HEARTBEAT);
        boolean live = beat.exists()
                && System.currentTimeMillis() - beat.lastModified() < 12000;

        for (String dir : DIRS) {
            if (dir.equals(Config.RECORD_DIR)) continue;
            File[] list = new File(dir).listFiles();
            if (list == null) continue;
            for (File f : list) {
                if (!f.getName().startsWith("REC-") || f.length() <= 44) continue;
                if (live && f.getAbsolutePath().equals(livePath)) continue;
                Shell.sh("mkdir -p " + Config.RECORD_DIR + " && mv -f '"
                        + f.getAbsolutePath() + "' " + Config.RECORD_DIR + "/ 2>&1");
                if (new File(Config.RECORD_DIR, f.getName()).exists()) {
                    Log.i("migrated stale recording " + f.getName());
                }
            }
        }
    }

    synchronized boolean start(Config cfg) {
        if (active) return true;
        if (lowStorage(cfg)) {
            Log.w("free space below " + (cfg.minFreeBytes / 1024 / 1024) + "MB, skip recording");
            return false;
        }

        startedAt = System.currentTimeMillis();
        if (startHelper(cfg)) return true;
        String appError = readSmall(ERROR);
        if (appError != null) {
            Log.w("helper recording failed: " + appError);
        }
        if (!rootFallback(cfg)) return false;
        return true;
    }

    private boolean startHelper(Config cfg) {
        if (!installed()) {
            Log.w("helper app " + PKG + " is not installed");
            return false;
        }
        // A stale current.txt from a crashed helper would make the next
        // recording look like it started instantly.
        Shell.sh("rm -f " + CURRENT + " " + DONE + " " + HEARTBEAT
                + " " + ERROR + " 2>/dev/null");
        String out = Shell.sh("am start-foreground-service --user 0 -n " + SVC
                + " --ei sample_rate " + cfg.sampleRate + " 2>&1");
        Log.i("start service: " + oneLine(out));
        File f = waitForAppFile(startedAt, 15000);
        if (f == null) {
            // Some ROMs (MIUI in particular) silently drop background FGS
            // starts. Retry through an invisible activity, which puts the
            // app in the foreground for the duration of the start.
            Log.w("service start did not record; retrying via silent activity");
            String act = Shell.sh("am start -W --user 0 "
                    + "--allow-background-activity-starts -n "
                    + PKG + "/.SilentStartActivity"
                    + " --ei sample_rate " + cfg.sampleRate + " 2>&1", 15000);
            if (act.contains("Unknown option") || act.contains("unknown option")) {
                act = Shell.sh("am start -W --user 0 -n "
                        + PKG + "/.SilentStartActivity"
                        + " --ei sample_rate " + cfg.sampleRate + " 2>&1", 15000);
            }
            Log.i("silent activity: " + oneLine(act));
            f = waitForAppFile(System.currentTimeMillis(), 8000);
        }
        if (f != null) {
            file = f;
            viaApp = true;
            active = true;
            Log.i("recording via helper: " + f.getAbsolutePath());
            startWatcher();
            if (cfg.maxRecordSec > 0) startLimiter(cfg.maxRecordSec);
            return true;
        }
        Log.w("helper did not start recording; services=" + oneLine(Shell.sh(
                "dumpsys activity services " + PKG + " | grep -cE 'ServiceRecord'"))
                + " applog=" + tail(APP_LOG));
        // Only tear down if nothing is actually recording; a live service
        // means the start succeeded but was slow to publish its path.
        File live = fromCurrent();
        if (live == null) {
            Shell.sh("am stopservice -n " + SVC + " 2>&1");
        } else if (live.length() > 44) {
            file = live;
            viaApp = true;
            active = true;
            Log.i("recording via helper (slow start): " + live.getAbsolutePath());
            startWatcher();
            if (cfg.maxRecordSec > 0) startLimiter(cfg.maxRecordSec);
            return true;
        }
        return false;
    }

    /**
     * AudioRecord runs in a child JVM. On MIUI an AudioRecord constructor can
     * abort the whole process (signal 6), which would also kill the power-key
     * listener and prevent the 20-press alarm from ever firing.
     */
    private boolean rootFallback(Config cfg) {
        File dir = new File(Config.RECORD_STAGING);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            Log.w("root recorder: cannot create " + dir);
            return false;
        }
        String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(new java.util.Date());
        // Always write into the module's own storage first. It is guaranteed
        // writable even when MIUI's FUSE layer rejects root, and stop() moves
        // the finished file to /sdcard/PressGuard.
        ensureRecordDir();
        File out = new File(dir, "REC-" + stamp + ".wav");
        File stop = new File(ROOT_STOP);
        stop.delete();

        ProcessBuilder pb = new ProcessBuilder(
                "/system/bin/app_process", "/system/bin",
                "com.pressguard.recorder.Main", "record-helper",
                String.valueOf(cfg.sampleRate), out.getAbsolutePath(),
                stop.getAbsolutePath());
        File childLog = new File(Config.DIR, "root-recorder.log");
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(childLog));
        String cp = System.getenv("CLASSPATH");
        if (cp == null || cp.isEmpty()) {
            cp = "/data/adb/modules/pressguard/bin/classes.dex";
        }
        pb.environment().put("CLASSPATH", cp);
        pb.environment().put("ANDROID_DATA", "/data");
        pb.environment().put("ANDROID_ROOT", "/system");
        try {
            rootProcess = pb.start();
            rootStop = stop;
        } catch (Throwable t) {
            Log.w("root recorder: cannot start helper process: " + t);
            return false;
        }

        long end = System.currentTimeMillis() + 3500;
        while (System.currentTimeMillis() < end) {
            if (out.exists() && out.length() > 44) break;
            Shell.sleep(200);
        }
        if (!out.exists() || out.length() <= 44) {
            Log.w("root recorder: child did not produce audio");
            stopRoot();
            return false;
        }

        file = out;
        viaApp = false;
        active = true;
        Log.w("recording via root fallback (no notification): " + file.getAbsolutePath());
        if (cfg.maxRecordSec > 0) startLimiter(cfg.maxRecordSec);
        return true;
    }

    private boolean ensureRecordDir() {
        File dir = new File(Config.RECORD_DIR);
        if (dir.isDirectory()) return true;
        Shell.sh("mkdir -p " + Config.RECORD_DIR + " 2>&1");
        if (!dir.isDirectory()) return false;
        Shell.sh("chown 1023:1023 " + Config.RECORD_DIR + " 2>/dev/null; "
                + "chmod 0775 " + Config.RECORD_DIR + " 2>/dev/null");
        return true;
    }

    synchronized void stop() {
        if (!active) return;
        active = false;
        if (watcher != null) {
            watcher.interrupt();
            watcher = null;
        }
        if (limiter != null) {
            limiter.interrupt();
            limiter = null;
        }

        if (viaApp) {
            if (alive()) {
                String out = Shell.sh("am start-foreground-service --user 0 -a "
                        + STOP + " -n " + SVC + " 2>&1");
                Log.i("stop service: " + oneLine(out));
            } else {
                Log.i("helper already stopped itself");
            }
            waitForDone();
            Shell.sh("am stopservice -n " + SVC + " 2>&1");
        } else {
            stopRoot();
        }

        relocate();
        if (!viaApp && file != null && file.exists()) {
            Shell.sh("chown 1023:1023 '" + file.getAbsolutePath() + "' 2>/dev/null; "
                    + "chmod 0664 '" + file.getAbsolutePath() + "' 2>/dev/null");
        }
        Log.i("recording stopped, duration="
                + ((System.currentTimeMillis() - startedAt) / 1000) + "s file=" + path());
    }

    private void stopRoot() {
        if (rootStop != null) {
            try (java.io.FileOutputStream fos =
                         new java.io.FileOutputStream(rootStop)) {
                fos.write("stop".getBytes("US-ASCII"));
            } catch (Throwable t) {
                Log.w("root recorder: cannot write stop file: " + t);
            }
        }
        if (rootProcess != null) {
            try {
                if (!rootProcess.waitFor(4, java.util.concurrent.TimeUnit.SECONDS)) {
                    rootProcess.destroy();
                    if (!rootProcess.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                        rootProcess.destroyForcibly();
                    }
                }
            } catch (Throwable ignored) {
                rootProcess.destroyForcibly();
            }
            rootProcess = null;
        }
        if (rootStop != null) {
            rootStop.delete();
            rootStop = null;
        }
    }

    /**
     * The user can also stop from the notification, which root never sees.
     * Poll the service so Guard's state and the file relocation stay correct.
     */
    private void startWatcher() {
        watcher = new Thread(() -> {
            while (active) {
                Shell.sleep(1500);
                if (!active) return;
                if (viaApp) {
                    File live = fromCurrent();
                    if (live != null && !live.getAbsolutePath().equals(file.getAbsolutePath())) {
                        // The helper restarted itself (START_STICKY after a kill)
                        // and is now writing a new file. Follow it instead of
                        // finalising the orphaned one.
                        Log.w("helper started a new recording: " + live.getAbsolutePath());
                        file = live;
                    }
                }
                // The helper keeps a heartbeat while it records and writes a
                // done marker after it closes the file. Moving the file while
                // it is still open would truncate it, so only react to "done".
                if (new File(DONE).exists() && (closed() || !alive())) {
                    Log.i("helper service ended on its own (stopped from notification)");
                    active = false;
                    readDone();
                    waitStable();
                    relocate();
                    Log.i("recording saved by app: " + path());
                    return;
                }
            }
        }, "pg-record-watch");
        watcher.setDaemon(true);
        watcher.start();
    }

    private boolean alive() {
        File f = new File(HEARTBEAT);
        return f.exists() && System.currentTimeMillis() - f.lastModified() < 12000;
    }

    /**
     * done.txt is written only after the WAV is closed and its header patched.
     * If it matches the file we hold, the file is final even though the
     * service may still be tearing down (heartbeat up to 2s stale).
     */
    private boolean closed() {
        File done = new File(DONE);
        if (!done.exists() || file == null) return false;
        try (BufferedReader br = new BufferedReader(new FileReader(done))) {
            String path = br.readLine();
            String size = br.readLine();
            if (path == null || !file.getAbsolutePath().equals(path.trim())) return false;
            return Long.parseLong(size.trim()) == file.length();
        } catch (Throwable e) {
            return false;
        }
    }

    private void waitForDone() {
        long end = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < end) {
            if (new File(DONE).exists()) {
                readDone();
                return;
            }
            Shell.sleep(200);
        }
        Log.w("helper did not confirm the file was closed");
    }

    /** The helper reports the final size so root can verify the move. */
    private void readDone() {
        try (BufferedReader br = new BufferedReader(new FileReader(DONE))) {
            String path = br.readLine();
            String size = br.readLine();
            if (path != null && !path.trim().isEmpty()) {
                File f = new File(path.trim());
                if (f.exists()) {
                    file = f;
                    Log.i("helper reported done: " + path + " size=" + size);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void startLimiter(int seconds) {
        limiter = new Thread(() -> {
            Shell.sleep(seconds * 1000L);
            if (active) {
                Log.i("max record length reached (" + seconds + "s)");
                stop();
            }
        }, "pg-record-limit");
        limiter.setDaemon(true);
        limiter.start();
    }

    /**
     * The helper writes its target path to current.txt before it opens the
     * microphone, so this works even on ROMs where scoped storage hides the
     * file from root's directory listing.
     */
    private File waitForAppFile(long since, long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            File f = fromCurrent();
            if (f != null && f.length() > 44) return f;
            if (f == null) {
                File newest = newest(since - 3000);
                if (newest != null && newest.length() > 44) return newest;
            }
            Shell.sleep(200);
        }
        File last = fromCurrent();
        return last != null && last.length() > 44 ? last : null;
    }

    private File fromCurrent() {
        try (BufferedReader br = new BufferedReader(new FileReader(CURRENT))) {
            String p = br.readLine();
            if (p == null || p.trim().isEmpty()) return null;
            File f = new File(p.trim());
            return f.exists() ? f : null;
        } catch (Throwable e) {
            return null;
        }
    }

    private File newest(long since) {
        File best = null;
        for (String dir : DIRS) {
            File[] list = new File(dir).listFiles();
            if (list == null) continue;
            for (File f : list) {
                if (!f.getName().startsWith("REC-")) continue;
                if (f.lastModified() < since) continue;
                if (best == null || f.lastModified() > best.lastModified()) best = f;
            }
        }
        return best;
    }

    private void waitStable() {
        long last = -1;
        int stable = 0;
        for (int i = 0; i < 16 && stable < 2; i++) {
            Shell.sleep(250);
            long len = file == null ? -1 : file.length();
            stable = len == last ? stable + 1 : 0;
            last = len;
        }
    }

    private void relocate() {
        if (file == null || !file.exists()) return;
        File target = new File(Config.RECORD_DIR);
        if (file.getParentFile() != null
                && file.getParentFile().getAbsolutePath().equals(target.getAbsolutePath())) {
            return;
        }
        // Never move a file the helper still has open: the app would keep
        // writing into the unlinked inode and the moved file would be empty.
        if (viaApp && alive() && !closed()) {
            Log.w("helper still running; deferring file move");
            return;
        }
        String out = Shell.sh("mkdir -p " + Config.RECORD_DIR + " && mv -f '"
                + file.getAbsolutePath() + "' " + Config.RECORD_DIR + "/ 2>&1");
        File moved = new File(target, file.getName());
        if (moved.exists()) {
            file = moved;
            Log.i("recording moved to " + moved.getAbsolutePath());
        } else {
            Log.w("could not move recording: " + oneLine(out));
        }
    }

    private boolean lowStorage(Config cfg) {
        String out = Shell.sh("df /data 2>/dev/null | tail -1");
        String[] parts = out.trim().split("\\s+");
        if (parts.length < 4) return false;
        try {
            long availKb = Long.parseLong(parts[3]);
            return availKb * 1024L < cfg.minFreeBytes;
        } catch (Throwable e) {
            return false;
        }
    }

    private boolean installed() {
        String out = Shell.sh("pm path " + PKG + " 2>&1");
        return out.contains("package:");
    }

    private String tail(String path) {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append(" | ");
            }
        } catch (Throwable e) {
            return "(no app log)";
        }
        String all = sb.toString();
        return all.length() > 600 ? all.substring(all.length() - 600) : all;
    }

    private String readSmall(String path) {
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            return br.readLine();
        } catch (Throwable e) {
            return null;
        }
    }

    private String oneLine(String s) {
        return s == null ? "" : s.replace('\n', ' ').trim();
    }
}
