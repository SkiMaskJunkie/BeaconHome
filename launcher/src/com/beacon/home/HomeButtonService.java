package com.beacon.home;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Makes the remote's Home button open beacon (after Veil's HomeButtonService). It only looks at
 * the Home key and at which app's window comes to the front; it never reads screen content.
 */
public class HomeButtonService extends AccessibilityService {
    /** The running service, while Android has it switched on (used to open the power menu from the check-up). */
    private static volatile HomeButtonService live;

    static boolean canPowerMenu() { return live != null; }

    /** Opens Android's power menu (Restart, Power off...), like holding the remote's power button. */
    static boolean powerMenu() {
        HomeButtonService s = live;
        try { return s != null && s.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG); } catch (Throwable t) { return false; }
    }

    @Override public boolean onUnbind(Intent i) { live = null; return super.onUnbind(i); }

    @Override public void onDestroy() { live = null; super.onDestroy(); }

    @Override protected void onServiceConnected() {
        live = this;
        android.util.Log.i("BeaconHomeKey", "connected");
        // just updated: this service restarts with the new version, so bring beacon back to the front
        if (Updater.reopenWanted(this)) {
            Updater.reopenDone(this);
            goHome();
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(this::goHome, 2500);
        }
    }

    @Override public boolean onKeyEvent(KeyEvent e) {
        android.util.Log.i("BeaconHomeKey", "key " + e.getKeyCode() + " action " + e.getAction());
        if (e.getKeyCode() != KeyEvent.KEYCODE_HOME) return false;
        if (helperOn()) return false; // the separate Home button helper app does this job
        if (e.getAction() == KeyEvent.ACTION_UP && !e.isCanceled()) {
            // A quick second press opens the recent apps list, like the TV does without beacon.
            if (e.getDownTime() - lastHomeUp < DOUBLE_PRESS_MS) {
                lastHomeUp = 0;
                if (!performGlobalAction(GLOBAL_ACTION_RECENTS)) goHome();
            } else {
                lastHomeUp = e.getEventTime();
                goHome();
            }
        }
        return true;
    }

    /** Time allowed between the first Home press ending and the second one starting for a double press. */
    static final long DOUBLE_PRESS_MS = 450;
    private long lastHomeUp;

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence p = e.getPackageName(), c = e.getClassName();
        if (p == null || c == null) return;
        String pkg = p.toString(), cls = c.toString();
        android.util.Log.i("BeaconHomeKey", "window " + pkg + " / " + cls);
        // Only the stock home *screen* itself, not its other screens.
        if ((pkg.equals("com.google.android.tvlauncher") && cls.endsWith("MainActivity"))
                || (pkg.equals("com.google.android.apps.tv.launcherx") && cls.endsWith("HomeActivity"))) {
            if (!helperOn()) goHome();
        }
    }

    @Override public void onInterrupt() {}

    /** True while beacon's separate Home button helper app (com.beacon.homebutton) is switched on. */
    static boolean helperOn(android.content.Context c) {
        try {
            String s = android.provider.Settings.Secure.getString(c.getContentResolver(), android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return s != null && s.contains(NuvioBeaconInstaller.HOME_BUTTON.pkg + "/");
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean helperOn() { return helperOn(this); }

    private void goHome() {
        try {
            startActivity(new Intent(this, HomeActivity.class).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        } catch (Throwable ignored) {
            // never crash; the stock home stays as a fallback
        }
    }
}
