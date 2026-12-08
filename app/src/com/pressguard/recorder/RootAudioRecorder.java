package com.pressguard.recorder;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Last-resort recorder that runs inside the root process. Used only when the
 * helper app cannot start, so a broken notification permission never means a
 * silently lost recording. Writes into the module directory (always writable)
 * and leaves the file there for Recorder to relocate.
 */
final class RootAudioRecorder {
    private final int sampleRate;
    private final File requestedFile;
    private final File stopFile;
    private AudioRecord record;
    private Thread thread;
    private volatile boolean active;
    private File file;

    RootAudioRecorder(int sampleRate) {
        this(sampleRate, null, null);
    }

    RootAudioRecorder(int sampleRate, File requestedFile, File stopFile) {
        this.sampleRate = sampleRate > 0 ? sampleRate : 16000;
        this.requestedFile = requestedFile;
        this.stopFile = stopFile;
    }

    File file() {
        return file;
    }

    boolean isActive() {
        return active;
    }

    boolean start() {
        File out = requestedFile;
        if (out == null) {
            File dir = new File(Config.RECORD_STAGING);
            if (!dir.isDirectory() && !dir.mkdirs()) {
                Log.w("root recorder: cannot create " + dir);
                return false;
            }
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            out = new File(dir, "REC-" + stamp + ".wav");
        }
        File parent = out.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            Log.w("root recorder: cannot create " + parent);
            return false;
        }
        if (stopFile != null) stopFile.delete();

        int[] sources = {
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.CAMCORDER
        };
        for (int source : sources) {
            if (open(source)) {
                Log.i("root recorder: source=" + source);
                break;
            }
        }
        if (record == null) {
            Log.w("root recorder: no usable audio source");
            return false;
        }

        file = out;
        active = true;
        thread = new Thread(this::loop, "pg-root-recorder");
        thread.setDaemon(true);
        thread.start();
        Log.i("root recorder: writing " + out.getAbsolutePath());
        return true;
    }

    /**
     * Runs in a dedicated child process. The parent creates stopFile to ask
     * for a clean shutdown, so the WAV header is always patched before exit.
     */
    void recordBlocking() {
        if (!start()) return;
        while (active) {
            if (stopFile != null && stopFile.exists()) {
                Log.i("root recorder: stop file detected");
                break;
            }
            Shell.sleep(200);
        }
        stop();
    }

    void stop() {
        if (!active && record == null) return;
        active = false;
        try {
            if (record != null) record.stop();
        } catch (Throwable ignored) {
        }
        try {
            if (thread != null) thread.join(1500);
        } catch (Throwable ignored) {
        }
        try {
            if (record != null) record.release();
        } catch (Throwable ignored) {
        }
        record = null;
        if (file != null) {
            Log.i("root recorder: closed " + file.getAbsolutePath()
                    + " size=" + file.length());
        }
    }

    private boolean open(int source) {
        try {
            int min = AudioRecord.getMinBufferSize(sampleRate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) min = sampleRate;
            AudioRecord r = new AudioRecord(source, sampleRate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(min * 4, sampleRate));
            if (r.getState() != AudioRecord.STATE_INITIALIZED) {
                r.release();
                return false;
            }
            r.startRecording();
            if (r.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                r.release();
                return false;
            }
            record = r;
            return true;
        } catch (Throwable t) {
            Log.w("root recorder: source " + source + " failed: " + t);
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
                if (stopFile != null && stopFile.exists()) break;
                int n = record.read(buf, 0, buf.length);
                if (n > 0) fos.write(buf, 0, n);
                else if (n < 0) {
                    Log.w("root recorder: read error " + n);
                    break;
                }
            }
        } catch (Throwable t) {
            Log.w("root recorder loop failed: " + t);
        } finally {
            patchHeader();
        }
    }

    private void writeHeader(FileOutputStream fos, int dataSize) throws Exception {
        byte[] h = header(dataSize);
        fos.write(h);
    }

    private void patchHeader() {
        if (file == null || !file.exists()) return;
        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
            int size = (int) Math.max(0, raf.length() - 44);
            raf.seek(0);
            raf.write(header(size));
        } catch (Throwable ignored) {
        }
    }

    private byte[] header(int dataSize) {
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
        return h;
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
