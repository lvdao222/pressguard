package com.powerguard.recorder;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal uiautomator XML parser. Works across ROMs by matching on text,
 * content description and class instead of hard-coded resource ids.
 */
final class Ui {
    private static final Pattern NODE = Pattern.compile("<node\\b[^>]*>");
    private static final Pattern BOUNDS =
            Pattern.compile("bounds=\"\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]\"");

    static final class Node {
        final String text;
        final String id;
        final String desc;
        final String cls;
        final boolean clickable;
        final int x1, y1, x2, y2;

        Node(String text, String id, String desc, String cls, boolean clickable,
             int x1, int y1, int x2, int y2) {
            this.text = text == null ? "" : text;
            this.id = id == null ? "" : id;
            this.desc = desc == null ? "" : desc;
            this.cls = cls == null ? "" : cls;
            this.clickable = clickable;
            this.x1 = x1;
            this.y1 = y1;
            this.x2 = x2;
            this.y2 = y2;
        }

        int cx() {
            return (x1 + x2) / 2;
        }

        int cy() {
            return (y1 + y2) / 2;
        }

        int w() {
            return Math.max(0, x2 - x1);
        }

        int h() {
            return Math.max(0, y2 - y1);
        }

        long area() {
            return (long) w() * h();
        }

        @Override
        public String toString() {
            return "text=" + text + " id=" + id + " desc=" + desc + " b=" + cx() + "," + cy();
        }
    }

    private Ui() {
    }

    static List<Node> parse(String xml) {
        List<Node> nodes = new ArrayList<>();
        if (xml == null) return nodes;
        Matcher m = NODE.matcher(xml);
        while (m.find()) {
            String tag = m.group();
            int[] b = bounds(tag);
            if (b == null) continue;
            nodes.add(new Node(attr(tag, "text"), attr(tag, "resource-id"),
                    attr(tag, "content-desc"), attr(tag, "class"),
                    "true".equals(attr(tag, "clickable")),
                    b[0], b[1], b[2], b[3]));
        }
        return nodes;
    }

    static int maxY(List<Node> nodes) {
        int max = 0;
        for (Node n : nodes) max = Math.max(max, n.y2);
        return max;
    }

    static int maxX(List<Node> nodes) {
        int max = 0;
        for (Node n : nodes) max = Math.max(max, n.x2);
        return max;
    }

    static int countDigits(List<Node> nodes) {
        int h = maxY(nodes);
        int count = 0;
        for (Node n : nodes) {
            boolean digit = (n.text.length() == 1
                    && Character.isDigit(n.text.charAt(0)))
                    || (n.desc.length() == 1
                    && Character.isDigit(n.desc.charAt(0)));
            if (digit && n.cy() > h * 0.30) {
                count++;
            }
        }
        return count;
    }

    static Node findDigit(List<Node> nodes, char digit) {
        int h = maxY(nodes);
        Node best = null;
        for (Node n : nodes) {
            boolean match = n.text.equals(String.valueOf(digit))
                    || n.desc.equals(String.valueOf(digit));
            if (!match) continue;
            if (n.cy() < h * 0.30) continue;
            if (best == null || n.area() > best.area()) best = n;
        }
        return best;
    }

    static Node findCallButton(List<Node> nodes) {
        int h = maxY(nodes);
        int w = maxX(nodes);
        Node best = null;
        for (Node n : nodes) {
            String t = n.text;
            String d = n.desc;
            String id = n.id;
            // "紧急呼叫" is a valid call button on MIUI's emergency dialer.
            // Only skip the keyguard *entry* text, which appears near the top.
            if ((t.contains("紧急") || d.contains("紧急")) && n.cy() < h * 0.55) continue;
            boolean byDesc = d.contains("拨号") || d.contains("拨打")
                    || d.equals("呼叫") || d.toLowerCase().contains("call");
            boolean byText = (t.equals("拨号") || t.equals("拨打")
                    || t.equals("呼叫") || t.equalsIgnoreCase("call"))
                    && n.cy() > h * 0.45;
            boolean byId = id.contains("dial_call") || id.contains("call_button")
                    || id.contains("dial_button") || id.contains("emergency_call")
                    || id.contains("callButton");
            if (!byDesc && !byText && !byId) continue;
            if (n.cy() < h * 0.45) continue;
            if (best == null || n.area() > best.area()) best = n;
        }
        if (best != null) return best;

        // Geometric fallback: large clickable button near the bottom centre.
        if (countDigits(nodes) < 8) return null;
        for (Node n : nodes) {
            if (!n.clickable) continue;
            if (n.cy() < h * 0.70) continue;
            if (Math.abs(n.cx() - w / 2) > w * 0.30) continue;
            if (n.w() < w * 0.10) continue;
            if (best == null || n.area() > best.area()) best = n;
        }
        return best;
    }

    static Node findNumberField(List<Node> nodes) {
        int h = maxY(nodes);
        for (Node n : nodes) {
            if (n.cls.contains("EditText") && n.cy() < h * 0.45) return n;
        }
        for (Node n : nodes) {
            if (n.id.contains("digits") && n.cy() < h * 0.45) return n;
        }
        for (Node n : nodes) {
            if (n.text.matches("\\d{2,8}") && n.cy() < h * 0.35) return n;
        }
        return null;
    }

    /** Reads the dialled number from the top of the screen, or null if empty. */
    static String readNumber(List<Node> nodes) {
        int h = maxY(nodes);
        for (Node n : nodes) {
            if (n.cy() < h * 0.40
                    && n.text.matches("[+*#\\d\\s\\-]{1,24}")
                    && !n.text.trim().isEmpty()) {
                String digits = n.text.replaceAll("[^+*#\\d]", "");
                if (n.cls.contains("EditText") || n.id.contains("digits")
                        || digits.length() >= 3) {
                    return digits;
                }
            }
        }
        return null;
    }

    static Node findEmergencyEntry(List<Node> nodes) {
        for (Node n : nodes) {
            if (n.text.contains("紧急呼叫") || n.desc.contains("紧急呼叫")
                    || n.text.toLowerCase().contains("emergency call")
                    || n.desc.toLowerCase().contains("emergency call")) {
                return n;
            }
        }
        for (Node n : nodes) {
            if (n.text.equals("紧急") || n.desc.equals("紧急")) return n;
        }
        return null;
    }

    private static String attr(String tag, String name) {
        Matcher m = Pattern.compile(name + "=\"([^\"]*)\"").matcher(tag);
        return m.find() ? m.group(1) : "";
    }

    private static int[] bounds(String tag) {
        Matcher m = BOUNDS.matcher(tag);
        if (!m.find()) return null;
        return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4))};
    }
}
