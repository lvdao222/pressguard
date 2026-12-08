package com.powerguard.recorder;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.List;

final class Alarmer {
    private final Config cfg;
    private volatile boolean counting;
    private volatile boolean lastOpenHadNumber;

    Alarmer(Config cfg) {
        this.cfg = cfg;
    }

    boolean isCounting() {
        return counting;
    }

    void startCountdown() {
        synchronized (this) {
            if (counting) return;
            counting = true;
        }
        Thread t = new Thread(() -> {
            try {
                for (int i = cfg.cancelSec; i > 0; i--) {
                    if (!counting) return;
                    Log.i("alarm countdown " + i);
                    if (i <= 3) Vibrate.pattern(new long[]{0, 60});
                    Shell.sleep(1000);
                }
                if (!counting) return;
                counting = false;
                dial();
            } catch (Throwable e) {
                Log.w("countdown failed: " + e);
                counting = false;
            }
        }, "powerguard-countdown");
        t.setDaemon(true);
        t.start();
    }

    void cancel() {
        synchronized (this) {
            if (!counting) return;
            counting = false;
        }
        Log.i("alarm cancelled by user");
        Vibrate.pattern(new long[]{0, 40, 80, 40});
    }

    private void dial() {
        String number = cfg.effectiveNumber();
        // The marker can appear between Config.load() and the countdown end.
        // Never trust the cached flag for a real call.
        boolean safe = safeTestActive();
        Log.i("alarm dialing " + number + " (safeTest=" + safe
                + " debug=" + cfg.debug + ")");
        wakeScreen();

        boolean ok;
        if (safe) {
            ok = safeTestDial(number);
        } else if (cfg.debug) {
            ok = debugDial(number);
        } else {
            ok = emergencyDial(number);
            if (!ok) {
                Log.w("emergency dialer path failed, trying keyguard panel");
                ok = keyguardPanel(number);
            }
            if (!ok) {
                // Last resort: let the helper app (a real foreground app, not a
                // shell command) hand the number to Telecom. MIUI blocks
                // background activity starts far more aggressively than AOSP.
                Log.w("ui automation failed, asking helper app to place the call");
                ok = helperDial(number, true);
            }
        }

        if (ok) {
            Log.i("dial sequence succeeded for " + number);
            if (cfg.speakerOn && !safe) {
                for (int i = 0; i < 3; i++) {
                    Shell.sleep(2500);
                    if (enableSpeaker()) break;
                }
            }
        } else {
            Log.w("dial sequence failed for " + number);
        }
        Vibrate.pattern(new long[]{0, 150, 90, 150});
    }

    /**
     * `test-alarm-safe` must be safe even if the user later flips SAFE_TEST to
     * 0, and it must not rewrite config.conf (that would require a restart and
     * could leave a real alarm permanently in safe mode). A runtime marker is
     * checked at dial time instead.
     */
    private boolean safeTestActive() {
        File marker = new File(Config.DIR + "/run/force_safe");
        if (!marker.exists()) return cfg.safeTest;
        try (BufferedReader br = new BufferedReader(new java.io.FileReader(marker))) {
            String v = br.readLine();
            long expiry = Long.parseLong(v == null ? "0" : v.trim());
            return expiry == 0 || System.currentTimeMillis() / 1000 < expiry;
        } catch (Throwable e) {
            // An unreadable marker must still mean "safe", never "call".
            return true;
        }
    }

    private boolean safeTestDial(String number) {
        Log.i("safe test: open emergency dialer, type " + number + ", never tap call");
        boolean ok = emergencyDial(number, true);
        Log.i("safe test finished, ok=" + ok + " (call was not tapped)");
        return ok;
    }

    private boolean debugDial(String number) {
        Log.i("debug mode: ACTION_CALL " + number + " (requires unlocked screen)");
        Shell.sh("am start -a android.intent.action.CALL -d tel:" + number);
        Shell.sleep(3000);
        return callStateDetected();
    }

    private boolean emergencyDial(String number) {
        return emergencyDial(number, false);
    }

    private boolean emergencyDial(String number, boolean dryRun) {
        // helperDial already opens the real dialer; don't stack a second one.
        boolean viaHelper = false;
        if (!openEmergencyUi(number)) {
            Log.w("no emergency dialer activity accepted the intent");
            if (!helperDial(number, false)) return false;
            lastOpenHadNumber = true;
            viaHelper = true;
        }
        if (!lastOpenHadNumber) {
            Log.i("dialer intent did not carry the number; typing it in");
        }

        String xml = viaHelper ? waitForDialer(3000, true) : waitForDialer(4000, true);
        if (xml == null || !looksLikeDialer(Ui.parse(xml))) {
            // The window is up but unreadable (secure window or MIUI hides it
            // from uiautomator). Type blind and let the user see the number.
            if (lastOpenHadNumber) {
                Log.w("dialer is open with the number prefilled; UI is not readable");
                if (dryRun) {
                    Log.i("safe test: prefilled number is ready, call button NOT tapped");
                    return true;
                }
                // Trust tel: first; only clear/retype if no call was placed.
                if (blindCall()) return true;
                return blindDial(number, false);
            }
            Log.w("dialer is open but its UI is not readable; typing blind");
            return blindDial(number, dryRun);
        }

        String typed = ensureNumber(xml, number);
        if (typed == null) {
            Log.w("could not type number, falling back to blind input");
            return blindDial(number, dryRun);
        }
        Log.i("number field now: " + typed);

        if (dryRun) {
            Log.i("safe test: number ready, call button NOT tapped");
            return number.equals(typed);
        }
        return tapCall(xml);
    }

    /**
     * Tries every dialer entry point we know of, newest/most specific first.
     * MIUI does not always accept the AOSP emergency action, so each attempt is
     * verified by looking at the focused window instead of trusting am's output.
     */
    private boolean openEmergencyUi(String number) {
        lastOpenHadNumber = false;
        String[][] attempts = {
                {"com.android.phone.EmergencyDialer.DIAL", "1"},
                {"android.intent.action.DIAL_EMERGENCY", "0"},
                {"android.intent.action.DIAL", "1"},
        };
        for (String[] attempt : attempts) {
            String action = attempt[0];
            boolean withData = "1".equals(attempt[1]);
            String args = "-a " + action + (withData ? " -d tel:" + number : "");
            String out = amStart(args, 12000);
            Log.i("launch " + action + ": " + oneLine(out));
            Shell.sleep(600);
            if (waitForDialerFocus(3000)) {
                lastOpenHadNumber = withData;
                Log.i("dialer focus detected after " + action);
                return true;
            }
            if (out.contains("Permission Denial") || out.contains("Error: Activity not started")) {
                Log.w(action + " rejected: " + oneLine(out));
            }
        }
        Log.w("all dialer intents were rejected; focus=" + focus());
        return false;
    }

    private String amStart(String args, long timeoutMs) {
        String out = Shell.sh("am start -W --user 0 --allow-background-activity-starts "
                + args, timeoutMs);
        if (out.contains("Unknown option") || out.contains("unknown option")) {
            Log.w("am does not support --allow-background-activity-starts; retrying plain");
            out = Shell.sh("am start -W --user 0 " + args, timeoutMs);
        }
        return out;
    }

    private boolean waitForDialerFocus(long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            if (focusIsDialer(focus())) return true;
            Shell.sleep(300);
        }
        return false;
    }

    private String focus() {
        String f = oneLine(Shell.sh(
                "dumpsys window 2>/dev/null | grep -m1 mCurrentFocus", 4000));
        if (f.isEmpty() || f.contains("mCurrentFocus=null")) {
            f = oneLine(Shell.sh(
                    "dumpsys activity activities 2>/dev/null | grep -m1 mResumedActivity",
                    4000));
        }
        return f;
    }

    private boolean focusIsDialer(String f) {
        String s = f.toLowerCase();
        return s.contains("emergencydialer") || s.contains("emergency_dialer")
                || s.contains("incallui") || s.contains("dialer")
                || s.contains("dialpad") || s.contains("dialtacts");
    }

    private boolean looksLikeDialer(List<Ui.Node> nodes) {
        return Ui.countDigits(nodes) >= 8 || Ui.findCallButton(nodes) != null;
    }

    /**
     * Used when the dialer is up but invisible to uiautomator. `input text`
     * goes to the focused field, which is exactly the number box.
     */
    private boolean blindDial(String number, boolean dryRun) {
        // Clear anything already in the field first; an intent that carried
        // tel:110 may have prefilled it, and appending would dial 110110.
        StringBuilder del = new StringBuilder("input keyevent");
        for (int i = 0; i < 20; i++) del.append(" KEYCODE_DEL");
        Shell.sh(del.toString());
        Shell.sh("input keyevent KEYCODE_MOVE_END");
        Shell.sh("input text " + number);
        Shell.sleep(900);
        Log.i("blind typed " + number + ", dryRun=" + dryRun
                + ", focus=" + focus());
        String after = dumpUi();
        if (after != null && looksLikeDialer(Ui.parse(after))) {
            String typed = Ui.readNumber(Ui.parse(after));
            if (typed != null && !number.equals(typed)) {
                Log.w("blind typed mismatch: expected " + number + " got " + typed);
                if (dryRun) return false;
            }
        }
        if (dryRun) {
            Log.i("safe test: number typed blind, call button NOT tapped");
            return true;
        }
        return blindCall();
    }

    private boolean blindCall() {
        Shell.sh("input keyevent KEYCODE_CALL");
        for (int i = 0; i < 8; i++) {
            Shell.sleep(700);
            if (callStateDetected()) {
                Log.i("call state detected after blind KEYCODE_CALL");
                return true;
            }
        }
        if (confirmEmergencyDialog()) {
            for (int i = 0; i < 8; i++) {
                Shell.sleep(700);
                if (callStateDetected()) {
                    Log.i("call state detected after blind confirm");
                    return true;
                }
            }
        }
        Log.w("blind dial did not reach a call");
        String xml = dumpUi();
        if (xml != null) {
            Ui.Node call = Ui.findCallButton(Ui.parse(xml));
            if (call != null) {
                Log.i("blind dial: tapping call button at " + call.cx() + "," + call.cy());
                Shell.tap(call.cx(), call.cy());
                for (int i = 0; i < 8; i++) {
                    Shell.sleep(700);
                    if (callStateDetected()) return true;
                }
                if (confirmEmergencyDialog()) {
                    for (int i = 0; i < 8; i++) {
                        Shell.sleep(700);
                        if (callStateDetected()) return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Delegates the whole thing to the helper app. Starting an activity from a
     * foreground app is allowed on MIUI, unlike starting one from a root shell.
     */
    private boolean helperDial(String number, boolean placeCall) {
        String out = amStart("-n com.powerguard.notifier/.EmergencyActivity"
                + " --es number " + number + " --ez call " + placeCall, 15000);
        Log.i("helper dial (call=" + placeCall + "): " + oneLine(out));
        if (out.contains("Error") || out.contains("does not exist")) {
            Log.w("helper activity unavailable, trying explicit broadcast");
            String bcast = Shell.sh("am broadcast --user 0 -a com.powerguard.notifier.DIAL"
                    + " -n com.powerguard.notifier/.CommandReceiver"
                    + " --es number " + number + " --ez call " + placeCall, 10000);
            Log.i("helper dial broadcast: " + oneLine(bcast));
        }
        // The helper immediately launches the real dialer, so the activity
        // itself disappears from the focus stack within a second.
        Shell.sleep(2000);
        if (!placeCall) {
            for (int i = 0; i < 6; i++) {
                String f = focus();
                if (focusIsDialer(f)) {
                    Log.i("helper showed the dialer, focus=" + f);
                    return true;
                }
                Shell.sleep(500);
            }
            Log.w("helper launched but the dialer is not focused, focus=" + focus());
            return false;
        }
        for (int i = 0; i < 12; i++) {
            if (callStateDetected()) {
                Log.i("call state detected after helper dial");
                return true;
            }
            Shell.sleep(700);
        }
        Log.w("helper dial did not reach a call, focus=" + focus());
        return false;
    }

    /** Diagnostic entry used by `action.sh open-dialer`. */
    boolean probeDialer(String number) {
        Log.i("dialer probe: focus before=" + focus());
        wakeScreen();
        boolean opened = openEmergencyUi(number);
        Shell.sleep(1200);
        Log.i("dialer probe: opened=" + opened + " focus=" + focus());
        String xml = dumpUi();
        if (xml == null) {
            Log.i("dialer probe: ui dump failed");
            return opened;
        }
        List<Ui.Node> nodes = Ui.parse(xml);
        Log.i("dialer probe: nodes=" + nodes.size()
                + " digits=" + Ui.countDigits(nodes)
                + " number=" + Ui.readNumber(nodes)
                + " call=" + Ui.findCallButton(nodes));
        boolean ok = opened || looksLikeDialer(nodes);
        if (!ok) {
            Log.w("dialer probe: trying helper activity");
            ok = helperDial(number, false);
        }
        return ok;
    }

    /** Used by `action.sh open-dialer`; never taps the call button. */
    boolean openDialer(String number) {
        wakeScreen();
        boolean ok = openEmergencyUi(number);
        if (!ok) {
            Log.w("open-dialer: emergency intent failed, trying helper activity");
            ok = helperDial(number, false);
        }
        Log.i("open-dialer result=" + ok + " focus=" + focus());
        return ok;
    }

    private String waitForDialer(long timeoutMs) {
        return waitForDialer(timeoutMs, false);
    }

    /**
     * MIUI's emergency dialer can hide the call button from the accessibility
     * tree until the number is entered, so only require the keypad here. The
     * call button is located later, after typing.
     */
    private String waitForDialer(long timeoutMs, boolean keypadOnly) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            String xml = dumpUi();
            if (xml != null) {
                List<Ui.Node> nodes = Ui.parse(xml);
                if (Ui.countDigits(nodes) >= 8
                        && (keypadOnly || Ui.findCallButton(nodes) != null)) {
                    Log.i("dialer detected, digits=" + Ui.countDigits(nodes));
                    return xml;
                }
            }
            Shell.sleep(250);
        }
        return null;
    }

    private String ensureNumber(String xml, String number) {
        List<Ui.Node> nodes = Ui.parse(xml);
        String current = Ui.readNumber(nodes);

        if (number.equals(current)) {
            Log.i("number already present");
            return current;
        }
        if (current != null && !current.isEmpty()) {
            Ui.Node del = findDelete(nodes);
            if (del != null) {
                for (int i = 0; i < current.length(); i++) {
                    Shell.tap(del.cx(), del.cy());
                    Shell.sleep(120);
                }
            }
        }

        for (char c : number.toCharArray()) {
            Ui.Node key = Ui.findDigit(nodes, c);
            if (key == null) {
                Log.w("digit " + c + " not found on keypad");
                return null;
            }
            Shell.tap(key.cx(), key.cy());
            Shell.sleep(220);
        }
        Shell.sleep(500);

        // The dialer redraws its number field asynchronously and some ROMs
        // expose it to uiautomator only intermittently, so retry the readback
        // instead of failing the whole alarm on a single empty dump.
        for (int attempt = 0; attempt < 3; attempt++) {
            String after = dumpUi();
            if (after == null) {
                Shell.sleep(300);
                continue;
            }
            String typed = Ui.readNumber(Ui.parse(after));
            if (number.equals(typed)) return typed;
            if (typed != null) {
                Log.w("typed mismatch: expected " + number + " got " + typed);
            }
            Shell.sleep(400);
        }

        // Digits were tapped and the keypad accepted them; the field simply
        // never showed up in the accessibility tree. Do not abort the alarm.
        Log.w("could not read back the number field; assuming " + number + " was entered");
        return number;
    }

    private Ui.Node findDelete(List<Ui.Node> nodes) {
        for (Ui.Node n : nodes) {
            if (n.id.contains("dial_del") || n.desc.contains("删除")
                    || n.id.contains("delete")) {
                return n;
            }
        }
        return null;
    }

    private boolean tapCall(String xml) {
        List<Ui.Node> nodes = Ui.parse(xml);
        Ui.Node call = Ui.findCallButton(nodes);
        if (call == null) {
            // MIUI sometimes only renders the call button after the number is
            // present. Give it a moment and re-dump before going blind.
            for (int i = 0; i < 4; i++) {
                Shell.sleep(600);
                String again = dumpUi();
                if (again == null) continue;
                nodes = Ui.parse(again);
                call = Ui.findCallButton(nodes);
                if (call != null) break;
            }
            if (call == null) {
                Log.w("call button not found; falling back to KEYCODE_CALL");
                Shell.sh("input keyevent KEYCODE_CALL");
                for (int i = 0; i < 6; i++) {
                    Shell.sleep(700);
                    if (callStateDetected()) {
                        Log.i("call state detected after KEYCODE_CALL");
                        return true;
                    }
                }
                return false;
            }
        }
        Log.i("tapping call button at " + call.cx() + "," + call.cy() + " (" + call + ")");
        Shell.tap(call.cx(), call.cy());

        for (int i = 0; i < 6; i++) {
            Shell.sleep(700);
            if (callStateDetected()) {
                Log.i("call state detected");
                return true;
            }
        }
        // Some ROMs (MIUI in particular) put a second "emergency call" dialog
        // in front of the real call. Accept it before giving up.
        if (confirmEmergencyDialog()) {
            for (int i = 0; i < 8; i++) {
                Shell.sleep(700);
                if (callStateDetected()) {
                    Log.i("call state detected after confirming dialog");
                    return true;
                }
            }
        }
        Log.w("call state not detected after tapping");
        return false;
    }

    private boolean confirmEmergencyDialog() {
        String xml = dumpUi();
        if (xml == null) return false;
        List<Ui.Node> nodes = Ui.parse(xml);
        Ui.Node target = null;
        for (Ui.Node n : nodes) {
            String t = n.text;
            String d = n.desc;
            boolean yes = t.equals("确定") || t.equals("确认") || t.equals("呼叫")
                    || t.equals("拨打") || t.equals("紧急呼叫")
                    || d.equals("确定") || d.equals("确认") || d.equals("呼叫")
                    || d.equals("拨打") || d.equals("紧急呼叫")
                    || t.toLowerCase().equals("ok") || t.toLowerCase().equals("call");
            if (!yes) continue;
            if (!n.clickable && !n.cls.contains("Button")) continue;
            if (target == null || n.area() > target.area()) target = n;
        }
        if (target == null) return false;
        Log.i("tapping emergency confirm button at " + target.cx() + "," + target.cy()
                + " (" + target + ")");
        Shell.tap(target.cx(), target.cy());
        return true;
    }

    private boolean callStateDetected() {
        String calls = Shell.sh(
                "dumpsys telecom 2>/dev/null | sed -n '/mCalls:/,/mCallAudioManager/p'",
                5000);
        if (calls.contains("state=ACTIVE") || calls.contains("state=DIALING")
                || calls.contains("state=CONNECTING") || calls.contains("state=RINGING")
                || calls.contains("state=SELECT_PHONE_ACCOUNT")) {
            return true;
        }
        String tel = Shell.sh(
                "dumpsys telephony.registry 2>/dev/null | grep -m1 mCallState", 5000);
        return tel.contains("mCallState=1") || tel.contains("mCallState=2");
    }

    private boolean keyguardPanel(String number) {
        Shell.sh("input keyevent KEYCODE_WAKEUP");
        Shell.sleep(700);

        String xml = dumpUi();
        if (xml == null) return false;
        Ui.Node entry = Ui.findEmergencyEntry(Ui.parse(xml));

        if (entry == null) {
            int[] size = screenSize();
            int cx = size[0] / 2;
            Shell.sh("input swipe " + cx + " " + (size[1] * 9 / 10) + " "
                    + cx + " " + (size[1] / 5) + " 260");
            Shell.sleep(900);
            xml = dumpUi();
            if (xml == null) return false;
            entry = Ui.findEmergencyEntry(Ui.parse(xml));
        }
        if (entry == null) {
            Log.w("emergency entry not found on keyguard");
            return false;
        }
        Log.i("tapping emergency entry at " + entry.cx() + "," + entry.cy());
        Shell.tap(entry.cx(), entry.cy());

        String dialer = waitForDialer(3500, true);
        if (dialer == null) {
            Log.w("emergency dialer did not open from keyguard");
            return false;
        }
        String typed = ensureNumber(dialer, number);
        if (typed == null) return false;
        return tapCall(dialer);
    }

    private int[] screenSize() {
        String out = Shell.sh("wm size");
        int w = 1080;
        int h = 2340;
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("(\\d+)x(\\d+)").matcher(out);
        if (m.find()) {
            w = Integer.parseInt(m.group(1));
            h = Integer.parseInt(m.group(2));
        }
        return new int[]{w, h};
    }

    private void wakeScreen() {
        String state = Shell.sh("dumpsys power | grep -m1 mWakefulness=");
        if (!state.contains("Awake")) {
            Shell.sh("input keyevent KEYCODE_WAKEUP");
            Shell.sleep(800);
        }
    }

    /**
     * Taps the in-call speaker button. No AudioManager is available without an
     * Android Context, so this uses the in-call UI instead.
     */
    private boolean enableSpeaker() {
        String xml = dumpUi();
        if (xml == null) {
            Log.w("speaker: ui dump failed");
            return false;
        }
        List<Ui.Node> nodes = Ui.parse(xml);
        for (Ui.Node n : nodes) {
            String d = n.desc;
            String t = n.text;
            if (d.contains("免提") || d.contains("扬声器") || d.contains("Speaker")
                    || t.contains("免提") || t.contains("扬声器")) {
                Log.i("tapping speaker button at " + n.cx() + "," + n.cy());
                Shell.tap(n.cx(), n.cy());
                return true;
            }
        }
        Log.w("speaker button not found in in-call UI");
        return false;
    }

    private String dumpUi() {
        for (int i = 0; i < 2; i++) {
            Shell.sh("uiautomator dump /data/local/tmp/powerguard_ui.xml", 8000);
            String xml = readFile("/data/local/tmp/powerguard_ui.xml");
            if (xml != null && xml.contains("<hierarchy")) return xml;
            Shell.sleep(250);
        }
        return null;
    }

    private String readFile(String path) {
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(path)))) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[8192];
            int n;
            while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
            return sb.toString();
        } catch (Throwable e) {
            return null;
        }
    }

    private String oneLine(String s) {
        return s == null ? "" : s.replace('\n', ' ').trim();
    }
}
