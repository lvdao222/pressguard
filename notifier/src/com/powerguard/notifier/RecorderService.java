package com.powerguard.notifier;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class RecorderService extends Service {
    // v2: the first release used IMPORTANCE_LOW, which Android files under
    // "silent notifications" where users never see it. Channel settings are
    // immutable once created, so the id has to change.
    static final String CHANNEL = "powerguard_recording_v2";
    static final String CHANNEL_DONE = "powerguard_done_v2";
    static final int NOTIFY_ID = 0x5047;
    static final int NOTIFY_DONE_ID = 0x5048;

    private AudioRecord record;
    private Thread thread;
    private Thread beat;
    private volatile boolean active;
    private volatile boolean finished;
    private File file;
    private PowerManager.WakeLock lock;
    private long startedAt;
    private int sampleRate = 16000;
    private String lastError;

    @Override
    public void onCreate() {
        super.onCreate();
        createChannels();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        int requestedRate = intent == null ? 0
                : intent.getIntExtra("sample_rate", 0);
        boolean stop = "STOP".equals(action)
                || "com.powerguard.notifier.STOP".equals(action);
        // Always promote to foreground first: a service started with
        // startForegroundService must call startForeground within 5s even when
        // the command is an immediate stop.
        try {
            startForeground(NOTIFY_ID, buildNotification("正在录音", "点击停止并保存"));
        } catch (Throwable t) {
            log("startForeground failed: " + t);
            // Do not call fail() here: it removes the foreground state and
            // stopSelf() before the service has been promoted can crash the
            // process on Android 13.
            try (FileWriter fw = new FileWriter(new File(getFilesDir(), "error.txt"), false)) {
                fw.write("前台通知启动失败：" + t);
            } catch (Throwable ignored) {
            }
            if (stop) {
                stopRecording();
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        if (stop) {
            stopRecording();
            stopSelf();
            return START_NOT_STICKY;
        }
        // Apply only after the stop path: a stop intent must never be able to
        // change the sample rate of an in-flight recording.
        if (requestedRate >= 8000 && requestedRate <= 48000) {
            sampleRate = requestedRate;
        }
        if (active) {
            // Root may have lost track of us (process restart, missed stop).
            // Re-publish the path so it can re-attach instead of assuming the
            // start failed and spinning up a second recorder.
            if (file != null) writeCurrent(file);
            log("start requested while already recording, re-announced " + file);
            return START_STICKY;
        }
        startRecording();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        stopRecording();
        super.onDestroy();
    }

    private void startRecording() {
        finished = false;
        File dir = pickDir();
        if (dir == null) {
            fail("无法创建录音目录");
            return;
        }
        log("dir=" + dir.getAbsolutePath());
        String error = null;

        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        file = new File(dir, "REC-" + stamp + ".wav");
        new File(getFilesDir(), "done.txt").delete();

        int[] sources = {
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.CAMCORDER
        };
        for (int source : sources) {
            if (open(source)) {
                log("source=" + source);
                break;
            }
            error = lastError;
        }
        if (record == null) {
            fail("麦克风不可用：" + (error == null ? "未知错误" : error));
            return;
        }
        // Only advertise the path once the microphone is actually open, so a
        // failed start never looks like a successful one to the root process.
        writeCurrent(file);

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PowerGuard:rec");
            lock.setReferenceCounted(false);
            lock.acquire();
        }

        active = true;
        startedAt = System.currentTimeMillis();
        thread = new Thread(this::loop, "pg-recorder");
        thread.start();
        beat = new Thread(this::heartbeat, "pg-beat");
        beat.setDaemon(true);
        beat.start();
        log("recording " + file.getAbsolutePath());
    }

    /**
     * Root cannot reliably ask the framework whether this service is alive
     * (dumpsys is slow and sometimes reports nothing), so publish a heartbeat
     * it can read. A stale heartbeat means the recording really ended.
     */
    private void heartbeat() {
        File f = new File(getFilesDir(), "heartbeat.txt");
        while (active) {
            try (FileWriter fw = new FileWriter(f, false)) {
                fw.write(String.valueOf(System.currentTimeMillis()));
            } catch (Throwable ignored) {
            }
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                return;
            }
        }
        f.delete();
    }

    /** Root reads this to learn the exact file the app is writing. */
    private void writeCurrent(File f) {
        try (FileWriter fw = new FileWriter(new File(getFilesDir(), "current.txt"), false)) {
            fw.write(f.getAbsolutePath());
        } catch (Throwable t) {
            log("cannot write current.txt: " + t);
        }
    }

    private void clearCurrent() {
        try {
            new File(getFilesDir(), "current.txt").delete();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Written only after the WAV is closed and its header patched. Root waits
     * for this before moving the file, which avoids copying a file that is
     * still being written.
     */
    private void writeDone() {
        File f = file;
        File done = new File(getFilesDir(), "done.txt");
        try (FileWriter fw = new FileWriter(done, false)) {
            fw.write(f == null ? "" : f.getAbsolutePath());
            fw.write("\n");
            fw.write(String.valueOf(f == null ? 0 : f.length()));
            fw.write("\n");
        } catch (Throwable t) {
            log("cannot write done.txt: " + t);
        }
    }

    private File pickDir() {
        // Always record into app-private storage. Shared storage is subject to
        // scoped storage and MIUI's own restrictions, which fail at random and
        // would silently lose the recording. Root moves the file to
        // /sdcard/PowerGuard once recording stops.
        File fallback = new File(getFilesDir(), "records");
        if (fallback.isDirectory() || fallback.mkdirs()) {
            return fallback;
        }
        return null;
    }

    private boolean open(int source) {
        lastError = null;
        try {
            int min = AudioRecord.getMinBufferSize(sampleRate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) min = sampleRate;
            AudioRecord r = new AudioRecord(source, sampleRate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(min * 4, sampleRate));
            if (r.getState() != AudioRecord.STATE_INITIALIZED) {
                lastError = "AudioRecord 初始化失败";
                r.release();
                return false;
            }
            r.startRecording();
            if (r.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                lastError = "startRecording 未进入录音状态";
                r.release();
                return false;
            }
            record = r;
            return true;
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            return false;
        }
    }

    private void loop() {
        int min = AudioRecord.getMinBufferSize(sampleRate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        byte[] buf = new byte[Math.max(min * 2, sampleRate)];
        try (FileOutputStream fos = new FileOutputStream(file)) {
            writeHeader(fos, 0);
            while (active) {
                int n = record.read(buf, 0, buf.length);
                if (n > 0) {
                    fos.write(buf, 0, n);
                } else if (n < 0) {
                    log("read error " + n);
                    break;
                }
            }
        } catch (Throwable t) {
            log("loop failed: " + t);
        } finally {
            patchHeader();
            log("closed " + file.getAbsolutePath() + " size=" + file.length());
        }
    }

    private synchronized void stopRecording() {
        if (!active && record == null) return;
        File saved = file;
        active = false;
        try {
            if (record != null) record.stop();
        } catch (Throwable ignored) {
        }
        try {
            if (thread != null) thread.join(1500);
        } catch (Throwable ignored) {
        }
        // The reader thread can still be mid-write on slow storage; wait until
        // the file size stops changing before declaring the file final.
        long last = -1;
        for (int i = 0; i < 12 && saved != null && saved.exists(); i++) {
            long len = saved.length();
            if (len == last && len > 44) break;
            last = len;
            try {
                Thread.sleep(120);
            } catch (InterruptedException ignored) {
            }
        }
        try {
            if (record != null) record.release();
        } catch (Throwable ignored) {
        }
        record = null;
        patchHeader();
        clearCurrent();
        writeDone();
        file = null;

        if (lock != null && lock.isHeld()) lock.release();
        lock = null;

        stopForeground(STOP_FOREGROUND_REMOVE);
        if (finished) return;
        finished = true;

        if (saved != null && saved.exists() && saved.length() > 44) {
            long sec = (System.currentTimeMillis() - startedAt) / 1000;
            log("saved " + saved.getAbsolutePath() + " " + sec + "s");
            NotificationManager nm =
                    (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFY_DONE_ID, buildDoneNotification(
                        "录音已保存", saved.getName() + " · " + sec + " 秒"));
            }
        } else {
            log("no audio captured");
            NotificationManager nm =
                    (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFY_DONE_ID, buildDoneNotification(
                        "录音失败", "没有采集到音频，请检查麦克风权限"));
            }
        }
    }

    private void writeHeader(FileOutputStream fos, int dataSize) throws Exception {
        int channels = 1;
        int bits = 16;
        byte[] h = new byte[44];
        put(h, 0, "RIFF");
        putInt(h, 4, 36 + dataSize);
        put(h, 8, "WAVE");
        put(h, 12, "fmt ");
        putInt(h, 16, 16);
        putShort(h, 20, 1);
        putShort(h, 22, channels);
        putInt(h, 24, sampleRate);
        putInt(h, 28, sampleRate * channels * bits / 8);
        putShort(h, 32, channels * bits / 8);
        putShort(h, 34, bits);
        put(h, 36, "data");
        putInt(h, 40, dataSize);
        fos.write(h);
    }

    private void patchHeader() {
        if (file == null || !file.exists()) return;
        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
            int size = (int) Math.max(0, raf.length() - 44);
            byte[] h = new byte[44];
            raf.readFully(h);
            putInt(h, 4, 36 + size);
            putInt(h, 40, size);
            raf.seek(0);
            raf.write(h);
        } catch (Throwable ignored) {
        }
    }

    private void createChannels() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "录音状态",
                NotificationManager.IMPORTANCE_DEFAULT);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setShowBadge(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);

        NotificationChannel done = new NotificationChannel(CHANNEL_DONE, "录音结果",
                NotificationManager.IMPORTANCE_DEFAULT);
        done.setSound(null, null);
        done.enableVibration(false);
        done.setShowBadge(false);
        nm.createNotificationChannel(done);
    }

    private Notification buildNotification(String title, String text) {
        Intent stop = new Intent(this, RecorderService.class);
        stop.setAction("com.powerguard.notifier.STOP");
        PendingIntent pi = PendingIntent.getForegroundService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(new Notification.Action.Builder(null, "停止录音", pi).build())
                .setContentIntent(openApp());
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            // Without this the system may defer the FGS notification by ~10s,
            // which looks exactly like "no notification at all".
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    private Notification buildDoneNotification(String title, String text) {
        return new Notification.Builder(this, CHANNEL_DONE)
                .setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setAutoCancel(true)
                .setContentIntent(openApp())
                .build();
    }

    private PendingIntent openApp() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(this, 2, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void fail(String msg) {
        log("ERROR " + msg);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIFY_DONE_ID, buildDoneNotification("录音失败", msg));
        // Root polls current.txt. Write the error there so the guard log and
        // action.sh output show the real reason instead of a silent timeout.
        try (FileWriter fw = new FileWriter(new File(getFilesDir(), "error.txt"), false)) {
            fw.write(msg);
        } catch (Throwable ignored) {
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    /** App-private log that root can read back through adb / action.sh. */
    private void log(String msg) {
        android.util.Log.i("PowerGuardApp", msg);
        String line = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
                .format(new Date()) + " " + msg + "\n";
        try (FileWriter fw = new FileWriter(new File(getFilesDir(), "powerguard-app.log"), true)) {
            fw.write(line);
        } catch (Throwable ignored) {
        }
    }

    private static void put(byte[] b, int off, String s) {
        for (int i = 0; i < s.length(); i++) b[off + i] = (byte) s.charAt(i);
    }

    private static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >> 8) & 0xff);
        b[off + 2] = (byte) ((v >> 16) & 0xff);
        b[off + 3] = (byte) ((v >> 24) & 0xff);
    }

    private static void putShort(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >> 8) & 0xff);
    }
}
