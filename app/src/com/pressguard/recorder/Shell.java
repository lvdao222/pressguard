package com.pressguard.recorder;

import java.io.BufferedReader;
import java.io.InputStreamReader;

final class Shell {
    private Shell() {
    }

    static String sh(String cmd) {
        return sh(cmd, 0);
    }

    static String sh(String cmd, long timeoutMs) {
        Process p = null;
        try {
            p = new ProcessBuilder("/system/bin/sh", "-c", cmd)
                    .redirectErrorStream(true).start();
            final Process proc = p;
            if (timeoutMs > 0) {
                final Thread killer = new Thread(() -> {
                    try {
                        Thread.sleep(timeoutMs);
                    } catch (InterruptedException ignored) {
                    }
                    try {
                        proc.destroy();
                    } catch (Throwable ignored) {
                    }
                });
                killer.setDaemon(true);
                killer.start();
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
            }
            p.waitFor();
            return sb.toString();
        } catch (Throwable t) {
            Log.w("shell failed: " + cmd + " -> " + t);
            return "";
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static void tap(int x, int y) {
        sh("input tap " + x + " " + y);
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
