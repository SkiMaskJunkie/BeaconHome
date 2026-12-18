package com.beacon.home;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.KeyEvent;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.List;

/**
 * beacon's screensaver as a screen of its own, for Google TV (onn, Chromecast), whose Settings only offer
 * Google's Ambient mode and hide every other screensaver. The beacon Home button helper opens this just before
 * Ambient mode would start (and straight over it, if Ambient mode got there first). It shows the same ambient
 * screen as BeaconDream; any key closes it and goes back to whatever was on screen, Select opens the title.
 *
 * While it shows, it keeps the screen on, so Ambient mode doesn't come back over it. After the TV's own "turn
 * off the display" time it lets go: the TV then goes to sleep as usual.
 *
 * Switching it off (Screensaver menu) disables this component; the helper checks for that.
 */
public class AmbientActivity extends Activity {
    private AmbientView view;
    private final Runnable letGo = () -> {
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        finish();
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        U.W = Math.max(dm.widthPixels, dm.heightPixels);
        U.H = Math.min(dm.widthPixels, dm.heightPixels);
        U.k = U.W / 1280f;
        V.init(this);
        U.nuvio(this);
        view = new AmbientView(this);
        setContentView(view);
        U.MAIN.postDelayed(letGo, keepOnMs(this));
    }

    /**
     * How long to keep the screen on: until the TV's own sleep time ("Turn off display" in its energy settings,
     * counted from the last key press, so minus the time it waited before the screensaver), at least a minute.
     * Unknown: an hour. Never: four hours, so a forgotten TV still turns off.
     */
    static long keepOnMs(Context c) {
        long screenOff = 0, sleep;
        try { screenOff = Settings.System.getLong(c.getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT); } catch (Throwable ignored) {}
        try { sleep = Settings.Secure.getLong(c.getContentResolver(), "sleep_timeout"); } catch (Throwable t) { sleep = 0; }
        if (sleep < 0) return 4 * 3600_000L;
        if (sleep == 0) return 3600_000L;
        return Math.min(4 * 3600_000L, Math.max(60_000L, sleep - screenOff));
    }

    @Override protected void onStart() {
        super.onStart();
        view.start();
        final Context app = getApplicationContext();
        U.IO.execute(() -> {
            try {
                final Nuvio.Result r = Nuvio.load(app);
                Nuvio.applyWallpapers(app, r, true);
                final List<Nuvio.Item> pool = new ArrayList<>(r.continueWatching);
                pool.addAll(r.picks);
                U.MAIN.post(() -> { if (view != null) view.setItems(pool); });
                final List<Nuvio.Item> more = Streaming.ambientExtras(app, pool);
                U.MAIN.post(() -> { if (view != null) view.addItems(more); });
            } catch (Throwable ignored) {}
        });
    }

    @Override protected void onStop() {
        if (view != null) view.stop();
        super.onStop();
        // gone from the screen (another app, Home, the TV slept): don't come back to it later
        U.MAIN.removeCallbacks(letGo);
        if (!isFinishing()) finish();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_VOLUME_MUTE) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
            boolean select = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER;
            if (select && view != null && view.musicShowing()) { view.toggleMusic(); return true; } // music: OK plays/pauses
            if (select && view != null) view.openCurrent();
            finish();
            overridePendingTransition(0, android.R.anim.fade_out);
        }
        return true;
    }
}
