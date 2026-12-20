package com.beacon.home;

import android.app.Activity;
import android.content.pm.LauncherApps;
import android.content.pm.ShortcutInfo;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Android opens this when an app asks to add a shortcut to the home screen (for example Artemis' "Create shortcut"
 * for a Steam game). beacon takes it straight away, puts it in All apps and on the Home row.
 * Apps only ask when beacon is the TV's default Home app.
 */
public class ConfirmPinActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        try { take(); } catch (Throwable ignored) {}
        finish();
    }

    private void take() {
        LauncherApps la = (LauncherApps) getSystemService(LAUNCHER_APPS_SERVICE);
        LauncherApps.PinItemRequest req = la.getPinItemRequest(getIntent());
        if (req == null || !req.isValid() || req.getRequestType() != LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT) return;
        ShortcutInfo si = req.getShortcutInfo();
        if (si == null || !req.accept()) return;
        String key = Shortcuts.key(si.getPackage(), si.getId());
        CharSequence l = si.getShortLabel();
        String label = l == null || l.length() == 0 ? si.getId() : l.toString();
        U.prefs(this).edit().remove("hide_" + key).apply(); // added again after being hidden: show it
        Apps.pin(this, Apps.load(getApplicationContext()), key);
        Shortcuts.bump(this);
        Toast.makeText(this, L.s(this, R.string.shortcut_added_home, label),
                Toast.LENGTH_LONG).show();
    }
}
