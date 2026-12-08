package com.pressguard.recorder;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;

final class InputDevices {
    static final int EV_KEY = 1;
    static final int KEY_POWER = 116;
    static final int KEY_VOLUMEDOWN = 114;
    static final int KEY_VOLUMEUP = 115;

    static final class Device {
        final String name;
        final String path;
        final boolean hasPower;
        final boolean hasVolume;

        Device(String name, String path, boolean hasPower, boolean hasVolume) {
            this.name = name;
            this.path = path;
            this.hasPower = hasPower;
            this.hasVolume = hasVolume;
        }
    }

    private InputDevices() {
    }

    static List<Device> scan() {
        List<Device> devices = new ArrayList<>();
        String name = null;
        String handlers = null;
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/bus/input/devices"))) {
            String line;
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (t.startsWith("N: Name=")) {
                    name = unquote(t.substring(8));
                    handlers = null;
                } else if (t.startsWith("H: Handlers=")) {
                    handlers = t.substring(12).trim();
                } else if (t.isEmpty()) {
                    collect(name, handlers, devices);
                    name = null;
                    handlers = null;
                }
            }
            collect(name, handlers, devices);
        } catch (Throwable e) {
            Log.w("cannot read /proc/bus/input/devices: " + e);
        }
        return devices;
    }

    private static void collect(String name, String handlers, List<Device> out) {
        if (name == null || handlers == null || !handlers.contains("event")) return;
        for (String token : handlers.split("\\s+")) {
            if (!token.startsWith("event")) continue;
            File node = new File("/dev/input/" + token);
            if (!node.exists()) continue;

            String keyBits = readKeyBits(token);
            boolean power = keyBits == null || isBitSet(keyBits, KEY_POWER);
            boolean volume = keyBits == null
                    || isBitSet(keyBits, KEY_VOLUMEDOWN)
                    || isBitSet(keyBits, KEY_VOLUMEUP);
            out.add(new Device(name, node.getAbsolutePath(), power, volume));
        }
    }

    private static String readKeyBits(String eventName) {
        try (BufferedReader br = new BufferedReader(new FileReader(
                "/sys/class/input/" + eventName + "/device/capabilities/key"))) {
            return br.readLine();
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean isBitSet(String hexWords, int bit) {
        if (hexWords == null) return false;
        String[] words = hexWords.trim().split("\\s+");
        int wordIndex = bit / 64;
        int bitIndex = bit % 64;
        if (wordIndex >= words.length) return false;
        try {
            long v = Long.parseUnsignedLong(words[words.length - 1 - wordIndex], 16);
            return ((v >>> bitIndex) & 1L) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String unquote(String s) {
        int a = s.indexOf('"');
        int b = s.lastIndexOf('"');
        if (a >= 0 && b > a) return s.substring(a + 1, b);
        return s.trim();
    }
}
