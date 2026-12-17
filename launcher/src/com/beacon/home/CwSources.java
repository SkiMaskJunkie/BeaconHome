package com.beacon.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Which apps feed beacon's Continue watching row, and in what order (Features > Continue watching).
 *
 * The Watch Next items of the apps switched on in Included apps make up the row: the list's order is the priority,
 * so every item of an app higher up comes before any item of an app lower down; within one app the most recently
 * watched comes first.
 *
 * The list holds the Nuvio app (as {@link #NUVIO}, so it follows a change of Nuvio build) plus every app beacon has
 * seen publish to Watch Next on this TV. New apps join at the bottom, switched on; Nuvio stays on top, so its
 * items come first. The old "Nuvio only" switch is gone: a profile that had it on gets every app ticked, once ({@link #migrate}).
 */
final class CwSources {
    static final String P_ONLY = "cw_nuvio_only";   // personal, default true; retired, read once by migrate()
    static final String P_LIST = "cw_apps";         // personal: "pkg:1,pkg:0" in priority order
    static final String P_SEEN = "cw_seen";         // device: apps seen publishing to Watch Next
    static final String NUVIO = "@nuvio";

    static final class Entry {
        final String key;
        boolean on;
        Entry(String key, boolean on) { this.key = key; this.on = on; }
        String pkg() { return NUVIO.equals(key) ? U.nuvio() : key; }
    }

    private CwSources() {}

    /** A profile that had "Nuvio only" on gets every app switched on in the list, then the switch is cleared. */
    private static void migrate(Context c, SharedPreferences p) {
        if (!p.getBoolean(P_ONLY, true)) return;
        List<String> parts = new ArrayList<>();
        for (String part : split(p.getString(P_LIST, ""))) {
            int i = part.lastIndexOf(':');
            String k = i > 0 ? part.substring(0, i) : part;
            parts.add(k + ":1");
        }
        p.edit().putString(P_LIST, TextUtils.join(",", parts)).putBoolean(P_ONLY, false).apply();
    }

    /** Remembers the apps that published Watch Next items (never the Nuvio app itself, it is always listed). */
    static void noteSeen(Context c, List<Nuvio.Item> others) {
        SharedPreferences p = U.prefs(c);
        List<String> seen = split(p.getString(P_SEEN, ""));
        boolean changed = false;
        for (Nuvio.Item it : others) {
            if (TextUtils.isEmpty(it.pkg) || it.pkg.equals(U.nuvio()) || seen.contains(it.pkg)) continue;
            seen.add(it.pkg);
            changed = true;
        }
        if (changed) p.edit().putString(P_SEEN, TextUtils.join(",", seen)).apply();
    }

    /** The list in priority order: saved entries first, then newly seen apps; uninstalled apps are left out. */
    static List<Entry> list(Context c) {
        SharedPreferences p = U.prefs(c);
        migrate(c, p);
        Map<String, Entry> out = new LinkedHashMap<>();
        for (String part : split(p.getString(P_LIST, ""))) {
            int i = part.lastIndexOf(':');
            String k = i > 0 ? part.substring(0, i) : part;
            out.put(k, new Entry(k, i <= 0 || !"0".equals(part.substring(i + 1))));
        }
        if (!out.containsKey(NUVIO)) {   // Nuvio goes on top unless it has been moved
            Map<String, Entry> m = new LinkedHashMap<>();
            m.put(NUVIO, new Entry(NUVIO, true));
            m.putAll(out);
            out = m;
        }
        for (String pkg : split(p.getString(P_SEEN, ""))) if (!out.containsKey(pkg) && !pkg.equals(U.nuvio())) out.put(pkg, new Entry(pkg, true));
        List<Entry> list = new ArrayList<>();
        for (Entry e : out.values()) if (NUVIO.equals(e.key) || installed(c, e.key)) list.add(e);
        return list;
    }

    static void save(Context c, List<Entry> list) {
        List<String> parts = new ArrayList<>();
        for (Entry e : list) parts.add(e.key + ":" + (e.on ? "1" : "0"));
        U.prefs(c).edit().putString(P_LIST, TextUtils.join(",", parts)).apply();
    }

    /** How many apps besides Nuvio are switched on. */
    static int othersOn(Context c) {
        int n = 0;
        for (Entry e : list(c)) if (e.on && !NUVIO.equals(e.key)) n++;
        return n;
    }

    /** The row's items: every switched-on app's, in list order. */
    static List<Nuvio.Item> mix(Context c, List<Nuvio.Item> nuvio, List<Nuvio.Item> others) {
        List<Nuvio.Item> out = new ArrayList<>();
        for (Entry e : list(c)) {
            if (!e.on) continue;
            if (NUVIO.equals(e.key)) { out.addAll(nuvio); continue; }
            for (Nuvio.Item it : others) if (e.key.equals(it.pkg)) out.add(it);   // already newest first
        }
        return out;
    }

    static String label(Context c, Entry e) {
        String pkg = e.pkg();
        try {
            PackageManager pm = c.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable t) {
            return NUVIO.equals(e.key) ? "Nuvio" : pkg;
        }
    }

    private static boolean installed(Context c, String pkg) {
        try { c.getPackageManager().getApplicationInfo(pkg, 0); return true; } catch (Throwable t) { return false; }
    }

    private static List<String> split(String s) {
        List<String> out = new ArrayList<>();
        if (TextUtils.isEmpty(s)) return out;
        for (String x : s.split(",")) if (!x.trim().isEmpty()) out.add(x.trim());
        return out;
    }
}
