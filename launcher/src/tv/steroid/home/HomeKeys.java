package tv.steroid.home;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Hold Home on the remote for Recent apps, like HyperOS. Android lets a launcher see the Home button
 * only through an accessibility service, so this one listens to key presses and acts on Home alone:
 * a short press still goes Home (passed on as the system's own Home action), a hold opens Recents.
 * Every other key goes straight through untouched. Switched on by scripts/buchi.sh install.
 */
public class HomeKeys extends AccessibilityService {
    static final long HOLD = 450;   // ms from the first press: a hold
    static final long GAP = 260;    // ms of silence after a release: the press is over
    final Handler h = new Handler(Looper.getMainLooper());
    // Xiaomi's remote doesn't keep the O button "down" while you hold it: it sends press, release,
    // press, release... for as long as it's held (seen with getevent: KEY_HOMEPAGE DOWN/UP pairs).
    // So a hold is either a press still down after HOLD, or presses that keep coming for HOLD.
    boolean busy, down, fired;
    int presses;

    final Runnable decide = () -> {
        if (!busy || fired) return;
        if (down || presses >= 2) {   // still held, or the remote is repeating it: a hold
            fired = true;
            try { Recents.captureHome(); } catch (Throwable ignored) {}   // async, returns at once
            try {
                startActivity(new Intent(this, Recents.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
                android.util.Log.i("SteroidHome", "hold Home: Recent apps");
            } catch (Exception e) { fired = false; }
        }
    };

    final Runnable over = () -> {   // the button has been quiet for GAP after a release
        h.removeCallbacks(decide);
        if (busy && !fired) performGlobalAction(GLOBAL_ACTION_HOME);   // a normal press: Home, as always
        busy = false; down = false; fired = false; presses = 0;
    };

    @Override protected boolean onKeyEvent(KeyEvent e) {
        if (e.getKeyCode() != KeyEvent.KEYCODE_HOME) return false;   // never touch any other key
        // nothing slow here: Android waits on this for every Home press
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            h.removeCallbacks(over);
            if (e.getRepeatCount() == 0) {
                if (!busy) { busy = true; fired = false; presses = 0; h.postDelayed(decide, HOLD); }
                presses++;
            }
            down = true;
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_UP) {
            down = false;
            if (!busy) { performGlobalAction(GLOBAL_ACTION_HOME); return true; }   // stray release
            h.removeCallbacks(over);
            h.postDelayed(over, GAP);
            return true;
        }
        return false;
    }

    /**
     * Keeps hold Home switched on for good. Android turns an accessibility service off whenever its app
     * is force-stopped, and never restarts one it marked "crashed". The launcher calls this every time it
     * comes to the front and starts the service again if it isn't really running, keeping any others.
     * Needs WRITE_SECURE_SETTINGS, which only adb can grant (scripts/buchi.sh install does it once).
     */
    static long lastFix = -60000;

    static void ensure(android.content.Context c) {
        if (c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        try {
            final android.content.ContentResolver r = c.getContentResolver();
            final String me = c.getPackageName() + "/" + HomeKeys.class.getName();
            String have = android.provider.Settings.Secure.getString(r, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            boolean listed = have != null && (":" + have + ":").contains(":" + me + ":");
            boolean on = android.provider.Settings.Secure.getInt(r, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1;
            if (listed && on && running(c)) return;   // switched on and actually running: nothing to do
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - lastFix < 15000) return;          // just restarted it: give Android time to start it
            lastFix = now;
            // Not running: never switched on, switched off, or marked "crashed" (Android then never starts
            // it again by itself). Taking it off the list and putting it back makes Android start it fresh.
            final String others = without(have, me);
            android.provider.Settings.Secure.putString(r, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others);
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                try {
                    android.provider.Settings.Secure.putString(r, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                        others.isEmpty() ? me : others + ":" + me);
                    android.provider.Settings.Secure.putInt(r, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 1);
                    android.util.Log.i("SteroidHome", "hold Home (re)started");
                } catch (Exception e) { android.util.Log.w("SteroidHome", "couldn't start hold Home: " + e); }
            }, 600);
        } catch (Exception e) { android.util.Log.w("SteroidHome", "couldn't switch hold Home on: " + e); }
    }

    /** Is the service really running (bound), not just listed? Crashed services are listed but not running. */
    static boolean running(android.content.Context c) {
        try {
            android.view.accessibility.AccessibilityManager am =
                (android.view.accessibility.AccessibilityManager) c.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE);
            for (android.accessibilityservice.AccessibilityServiceInfo i :
                    am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK))
                if (i.getResolveInfo() != null && i.getResolveInfo().serviceInfo != null
                    && HomeKeys.class.getName().equals(i.getResolveInfo().serviceInfo.name)) return true;
        } catch (Exception ignored) {}
        return false;
    }

    static String without(String list, String me) {
        if (list == null || list.equals("null")) return "";
        StringBuilder b = new StringBuilder();
        for (String p : list.split(":")) if (!p.isEmpty() && !p.equals(me)) b.append(b.length() == 0 ? "" : ":").append(p);
        return b.toString();
    }

    @Override protected void onServiceConnected() { android.util.Log.i("SteroidHome", "hold Home service running"); }

    // ---------- the TV's Bluetooth pairing window ----------
    // Xiaomi's pairing window (com.android.tv.settings BluetoothPairingDialog) opens with nothing
    // focused, so the remote can't reach Pair or Cancel; after 30 s the device gives up and the TV
    // starts the search again, over and over. When that window opens, focus goes on its Pair button.
    // If you started the pairing from Steroid's Bluetooth panel (pairing.txt names the device, written
    // seconds before), Pair is pressed for you, but only when the window names that same device.
    static final String TVS = "com.android.tv.settings";
    static final java.util.regex.Pattern PAIR = java.util.regex.Pattern.compile(
        "(?i)\\s*(pair|ok|connect|confirm|yes|accept|配对|确定|连接)\\s*");
    int pairTries;

    @Override public void onAccessibilityEvent(AccessibilityEvent ev) {
        if (ev == null || ev.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        if (!TVS.contentEquals(String.valueOf(ev.getPackageName()))) return;
        if (!String.valueOf(ev.getClassName()).contains("PairingDialog")) return;
        pairTries = 0;
        h.removeCallbacks(pairFocus);
        h.postDelayed(pairFocus, 200);
    }

    final Runnable pairFocus = new Runnable() { public void run() {
        boolean done = false;
        try { done = fixPairing(); } catch (Throwable e) { android.util.Log.w("SteroidBT", "pairing window: " + e); }
        if (!done && ++pairTries < 12) h.postDelayed(this, 300);
    }};

    boolean fixPairing() {
        android.view.accessibility.AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || !TVS.contentEquals(String.valueOf(root.getPackageName()))) return false;
        java.util.List<android.view.accessibility.AccessibilityNodeInfo> all = new java.util.ArrayList<>();
        collect(root, all, 0);
        StringBuilder text = new StringBuilder();
        android.view.accessibility.AccessibilityNodeInfo pair = null, firstAction = null;
        for (android.view.accessibility.AccessibilityNodeInfo n : all) {
            CharSequence t = n.getText();
            if (t != null) text.append(t).append('\n');
            android.view.accessibility.AccessibilityNodeInfo act = actionable(n);
            if (act == null) continue;
            if (firstAction == null) firstAction = act;
            if (pair == null && t != null && PAIR.matcher(t).matches()) pair = act;
        }
        boolean named = pair != null;           // a button that says Pair (or OK, Connect...)
        if (pair == null) pair = firstAction;   // else the first choice, which in these windows is Pair
        if (pair == null) return false;          // not drawn yet: try again shortly
        String asked = fromPanel();
        if (named && asked != null && text.toString().contains(asked)) {
            new java.io.File(getFilesDir(), "pairing.txt").delete();
            boolean ok = pair.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
            android.util.Log.i("SteroidBT", "pairing window: Pair pressed for " + asked + " (" + ok + ")");
            return ok;
        }
        if (pair.isFocused()) return true;
        boolean ok = pair.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS);
        android.util.Log.i("SteroidBT", "pairing window: focus on Pair (" + ok + ")");
        return ok;
    }

    static void collect(android.view.accessibility.AccessibilityNodeInfo n, java.util.List<android.view.accessibility.AccessibilityNodeInfo> out, int depth) {
        if (n == null || depth > 25 || out.size() > 300) return;
        out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) collect(n.getChild(i), out, depth + 1);
    }

    /** The node itself or the nearest parent that can be focused or pressed. */
    static android.view.accessibility.AccessibilityNodeInfo actionable(android.view.accessibility.AccessibilityNodeInfo n) {
        for (int k = 0; n != null && k < 4; k++, n = n.getParent())
            if (n.isVisibleToUser() && n.isEnabled() && (n.isFocusable() || n.isClickable())) return n;
        return null;
    }

    /** The device name Steroid's panel asked to pair, if that was in the last minute. */
    String fromPanel() {
        java.io.File f = new java.io.File(getFilesDir(), "pairing.txt");
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > 60_000) return null;
        try { String s = new String(java.nio.file.Files.readAllBytes(f.toPath()), "UTF-8").trim(); return s.isEmpty() ? null : s; }
        catch (Exception e) { return null; }
    }

    @Override public void onInterrupt() { h.removeCallbacks(decide); h.removeCallbacks(over); h.removeCallbacks(pairFocus); busy = false; }
}
