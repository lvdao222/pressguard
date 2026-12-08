package com.powerguard.recorder;

import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;

/**
 * Prevents two guard processes from reading the same evdev node and doubling
 * every press. The lock is an OS-level file lock, so it is released
 * automatically if the process is killed.
 */
final class SingleInstance {
    private static FileLock lock;

    private SingleInstance() {
    }

    static boolean acquire() {
        try {
            RandomAccessFile raf = new RandomAccessFile(Config.DIR + "/run/guard.lock", "rw");
            FileChannel ch = raf.getChannel();
            lock = ch.tryLock();
            if (lock == null) {
                // The lock can linger for a few seconds while the previous
                // process is in its shutdown hook. Retry briefly instead of
                // exiting and leaving the device unguarded.
                for (int i = 0; i < 10; i++) {
                    try {
                        Thread.sleep(300);
                    } catch (InterruptedException ignored) {
                    }
                    lock = ch.tryLock();
                    if (lock != null) return true;
                }
                raf.close();
                return false;
            }
            return true;
        } catch (Throwable t) {
            Log.w("cannot take guard lock: " + t);
            // Running without the lock is better than not running at all.
            return true;
        }
    }
}
