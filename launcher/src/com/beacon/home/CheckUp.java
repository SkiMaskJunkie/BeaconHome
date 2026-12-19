package com.beacon.home;

import android.app.ActivityManager;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Device check-up: storage, memory, network and time since the last restart, with one-press fixes beacon is
 * allowed to make itself (its own leftover install files and picture cache, closing background apps, the power
 * menu) and shortcuts to Android's settings for the rest. Android doesn't let an app clear other apps' caches.
 *
 * The top bar button shows a dot while there's an alert you haven't seen: opening the check-up marks every
 * current alert as seen, even if the problem is still there. An alert that clears and comes back shows again.
 */
final class CheckUp {
    private CheckUp() {}

    static final String ALERT_STORAGE = "storage", ALERT_MEMORY = "memory", ALERT_UPTIME = "uptime", ALERT_FILES = "files";
    private static final String P_SEEN = "chk_seen";   // per device: alerts already shown in an opened check-up

    static final long GB = 1L << 30, MB = 1L << 20;
    private static final long DAY = 24L * 3600 * 1000;

    static final class Report {
        long storFree, storTotal, memAvail, memTotal, uptime, leftover, img;
        boolean memLow, wifi, ethernet, online;
        int wifiLevel, linkMbps, freqMhz;
        final Set<String> alerts = new LinkedHashSet<>();
    }

    // ------------------------------------------------------------------ measuring

    /** Reads everything (walks two small folders, so call it off the main thread). */
    static Report measure(Context c) {
        Report r = new Report();
        try {
            StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
            r.storFree = fs.getAvailableBytes();
            r.storTotal = fs.getTotalBytes();
        } catch (Throwable ignored) {}
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            r.memAvail = mi.availMem;
            r.memTotal = mi.totalMem;
            r.memLow = mi.lowMemory || (mi.totalMem > 0 && mi.availMem < Math.max(300 * MB, mi.totalMem / 8));
        } catch (Throwable ignored) {}
        r.uptime = SystemClock.elapsedRealtime();
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
            if (nc != null) {
                r.online = nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                r.ethernet = nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
                r.wifi = !r.ethernet && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
            }
            if (r.wifi) {
                WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                WifiInfo wi = wm.getConnectionInfo();
                if (wi != null) {
                    r.wifiLevel = WifiManager.calculateSignalLevel(wi.getRssi(), 4);   // 0 weak .. 3 strong
                    r.linkMbps = wi.getLinkSpeed();
                    r.freqMhz = wi.getFrequency();
                }
            }
        } catch (Throwable ignored) {}
        for (File f : leftovers(c)) r.leftover += f.length();
        r.img = size(new File(c.getCacheDir(), "img"));

        if (r.storTotal > 0 && (r.storFree < 1536 * MB || r.storFree < r.storTotal / 10)) r.alerts.add(ALERT_STORAGE);
        if (r.memLow) r.alerts.add(ALERT_MEMORY);
        if (r.leftover > 100 * MB) r.alerts.add(ALERT_FILES);
        if (r.uptime > 14 * DAY) r.alerts.add(ALERT_UPTIME);
        return r;
    }

    /** Install files beacon downloaded (its own updates and the apps it installs), left in its cache once done. */
    static List<File> leftovers(Context c) {
        List<File> out = new ArrayList<>();
        File[] fs = c.getCacheDir().listFiles();
        if (fs == null) return out;
        long cutoff = System.currentTimeMillis() - 10 * 60 * 1000;   // never one a download or install is using now
        for (File f : fs) if (f.isFile() && f.getName().endsWith(".apk") && f.lastModified() < cutoff) out.add(f);
        return out;
    }

    private static long size(File dir) {
        File[] fs = dir.listFiles();
        long n = 0;
        if (fs != null) for (File f : fs) n += f.isFile() ? f.length() : size(f);
        return n;
    }

    // ------------------------------------------------------------------ the alert dot

    /** True when there's an alert that no opened check-up has shown yet. Forgets alerts that have cleared. */
    static boolean unseen(Context c, Report r) {
        SharedPreferences p = c.getSharedPreferences("home", Context.MODE_PRIVATE);
        Set<String> seen = new HashSet<>(p.getStringSet(P_SEEN, new HashSet<>()));
        boolean changed = seen.retainAll(r.alerts);   // cleared, then back later: it counts as new again
        if (changed) p.edit().putStringSet(P_SEEN, seen).apply();
        for (String a : r.alerts) if (!seen.contains(a)) return true;
        return false;
    }

    /** The first alert not seen yet, for the hint under the button (null if none). */
    static String unseenLabel(Context c, Report r) {
        Set<String> seen = c.getSharedPreferences("home", Context.MODE_PRIVATE).getStringSet(P_SEEN, new HashSet<>());
        for (String a : r.alerts) if (!seen.contains(a)) return alertLabel(c, a);
        return null;
    }

    static void markSeen(Context c, Report r) {
        c.getSharedPreferences("home", Context.MODE_PRIVATE).edit().putStringSet(P_SEEN, new HashSet<>(r.alerts)).apply();
    }

    static String alertLabel(Context c, String a) {
        switch (a) {
            case ALERT_STORAGE: return L.s(c, R.string.chk_alert_storage);
            case ALERT_MEMORY: return L.s(c, R.string.chk_alert_memory);
            case ALERT_FILES: return L.s(c, R.string.chk_alert_files);
            default: return L.s(c, R.string.chk_alert_uptime);
        }
    }

    // ------------------------------------------------------------------ formatting

    static String bytes(long b) {
        if (b >= GB) return String.format(Locale.US, "%.1f GB", b / (float) GB);
        if (b >= MB) return (b / MB) + " MB";
        return Math.max(1, b / 1024) + " KB";
    }

    private static String since(Context c, long ms) {
        long days = ms / DAY;
        if (days >= 1) return L.p(c, R.plurals.chk_days, (int) days);
        return L.p(c, R.plurals.chk_hours, (int) Math.max(1, ms / 3600000L));
    }

    // ------------------------------------------------------------------ the panel

    /** Opens the check-up over Home. adLabel: what the ad blocker is set to ("AdGuard DNS"), or null when off. */
    static void show(HomeActivity h, String adLabel, Runnable onClose) {
        close();
        open = new Panel(h, adLabel, onClose);
        open.open();
    }

    /** The check-up on screen, if any. */
    private static Panel open;

    /** Closes the check-up if it's showing (the remote's Home button). True if there was one. */
    static boolean close() {
        Panel p = open;
        open = null;
        if (p == null || p.d == null || !p.d.isShowing()) return false;
        try { p.d.dismiss(); } catch (Throwable ignored) {}
        return true;
    }

    private static final class Panel {
        final HomeActivity h;
        final String adLabel;
        final Runnable onClose;
        Dialog d;
        LinearLayout body;
        Report rep;
        final Set<String> done = new HashSet<>();
        final java.util.Map<String, String> doneSub = new java.util.HashMap<>();
        String busy, focusKey;
        /** Network debugging already allows beacon, so "Memory by app" can list every app (null: not checked yet). */
        Boolean adbOk;
        /** Showing the Memory by app list instead of the check-up. */
        boolean memView;
        MemStats.Stats mem;

        Panel(HomeActivity h, String adLabel, Runnable onClose) { this.h = h; this.adLabel = adLabel; this.onClose = onClose; }

        String t(int id, Object... a) { return L.s(h, id, a); }

        void open() {
            d = new Dialog(h, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
            Window w = d.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.setDimAmount(0f);
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            }
            FrameLayout root = new FrameLayout(h);
            root.setBackgroundColor(0xB3000000);
            ScrollView sv = new ScrollView(h);
            sv.setVerticalScrollBarEnabled(false);
            sv.setBackground(V.shape(V.MENU_PANEL, 20, V.MENU_PANEL_LINE));
            if (V.surface != 0) sv.setElevation(V.dpf(10));
            sv.setClipToOutline(true);
            body = U.col(h);
            body.setPadding(V.dp(28), V.dp(24), V.dp(28), V.dp(20));
            body.setClipChildren(false);   // the focused row grows a little; keep its ring and glow whole
            body.setClipToPadding(false);
            sv.addView(body, new FrameLayout.LayoutParams(U.MATCH, U.WRAP));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(V.dp(800), U.WRAP, Gravity.CENTER);
            lp.topMargin = V.dp(20);
            lp.bottomMargin = V.dp(20);
            root.addView(sv, lp);
            d.setContentView(root);
            d.setOnDismissListener(x -> {
                if (CheckUp.open == this) CheckUp.open = null;
                if (onClose != null) onClose.run();
            });
            d.setOnKeyListener((dlg, code, ev) -> {
                if (code == KeyEvent.KEYCODE_BACK && ev.getAction() == KeyEvent.ACTION_UP) {
                    Sfx.back();
                    if (memView) { memView = false; focusKey = "mem"; fill("mem"); } else d.dismiss();
                    return true;
                }
                return code == KeyEvent.KEYCODE_BACK;
            });
            d.show();
            Sfx.watch(d.getWindow());
            Sfx.open();
            fill(null);
            reload();
        }

        void reload() {
            U.IO.execute(() -> {
                final Report r = measure(h.getApplicationContext());
                if (adbOk == null) adbOk = AdbLocal.authorized(h.getApplicationContext());
                U.MAIN.post(() -> {
                    if (d == null || !d.isShowing()) return;
                    boolean first = rep == null;
                    rep = r;
                    if (first) markSeen(h, r);   // opening the check-up clears the dot for what's wrong right now
                    fill(focusKey);
                });
            });
        }

        // -------------------------------------------------- layout

        void fill(String focus) {
            body.removeAllViews();
            if (memView) { fillMem(); return; }
            Report r = rep;
            LinearLayout head = U.row(h);
            head.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout names = U.col(h);
            names.addView(V.text(h, t(R.string.chk_title), 22, 800, V.TEXT));
            String dev = (Build.MODEL == null ? "Android" : Build.MODEL.trim()) + "  ·  Android " + Build.VERSION.RELEASE;
            names.addView(V.dim(V.text(h, dev, 11, 500, V.TEXT), 0.62f), lp(U.WRAP, U.WRAP, 0, 2, 0, 0));
            head.addView(names, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
            if (r != null) {
                int todo = todo(r);
                LinearLayout st = U.row(h);
                st.setGravity(Gravity.CENTER_VERTICAL);
                st.setPadding(V.dp(13), V.dp(7), V.dp(14), V.dp(7));
                st.setBackground(V.shape(0x12FFFFFF, 17, 0));
                View dot = new View(h);
                dot.setBackground(V.shape(todo == 0 ? GOOD : WARN, 4, 0));
                st.addView(dot, new LinearLayout.LayoutParams(V.dp(8), V.dp(8)));
                st.addView(V.text(h, todo == 0 ? t(R.string.chk_ok) : L.p(h, R.plurals.chk_todo, todo), 12, 700, V.TEXT), lp(U.WRAP, U.WRAP, 6, 0, 0, 0));
                head.addView(st);
            }
            body.addView(head, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

            if (r == null) {
                body.addView(V.dim(V.text(h, t(R.string.checking), 12, 500, V.TEXT), 0.7f), lp(U.WRAP, U.WRAP, 0, 24, 0, 24));
                View back = row(Icon.LEFT, t(R.string.back_to_close), null, null, null, () -> d.dismiss());
                body.addView(back, lp(U.MATCH, V.dp(42), 0, 0, 0, 0));
                back.requestFocus();
                return;
            }

            // Four cards: storage, memory, network, time since the last restart
            LinearLayout cards = U.row(h);
            boolean storWarn = r.alerts.contains(ALERT_STORAGE);
            cards.addView(card(t(R.string.chk_storage), bytes(r.storFree), t(R.string.chk_free),
                    t(R.string.chk_of, bytes(r.storTotal)) + (storWarn ? "  ·  " + t(R.string.chk_low) : ""),
                    null, r.storTotal > 0 ? 1f - r.storFree / (float) r.storTotal : -1, storWarn), cardLp(0));
            cards.addView(card(t(R.string.chk_memory), bytes(r.memAvail), t(R.string.chk_free), t(R.string.chk_of, bytes(r.memTotal)),
                    null, r.memTotal > 0 ? 1f - r.memAvail / (float) r.memTotal : -1, r.memLow), cardLp(11));
            String netBig = r.ethernet ? t(R.string.chk_ethernet) : r.wifi ? t(R.string.chk_wifi) : t(R.string.chk_offline);
            String band = r.wifi && r.freqMhz > 0 ? (r.freqMhz >= 5900 ? "6 GHz" : r.freqMhz >= 4900 ? "5 GHz" : "2.4 GHz") : null;
            String netSub = r.wifi ? t(r.wifiLevel >= 3 ? R.string.chk_sig_strong : r.wifiLevel == 2 ? R.string.chk_sig_good : R.string.chk_sig_weak)
                    + (r.linkMbps > 0 ? "  ·  " + t(R.string.chk_link, r.linkMbps) : "") : r.online ? t(R.string.chk_online) : t(R.string.chk_no_internet);
            String ads = adLabel != null ? t(R.string.chk_ads, adLabel) : t(R.string.chk_ads_off);
            cards.addView(card(t(R.string.chk_network), netBig, band == null ? null : "·  " + band, netSub, ads, -1,
                    !r.online || (r.wifi && r.wifiLevel <= 1)), cardLp(11));
            boolean up = r.alerts.contains(ALERT_UPTIME);
            cards.addView(card(t(R.string.chk_uptime), since(h, r.uptime), null, up ? t(R.string.chk_restart_hint) : t(R.string.chk_since),
                    null, -1, up), cardLp(11));
            body.addView(cards, lp(U.MATCH, U.WRAP, 0, 18, 0, 0));

            // Fixes, then the two shortcuts that are always there
            List<View> rows = new ArrayList<>();
            List<String> keys = new ArrayList<>();
            if (r.leftover > 0 || done.contains(ALERT_FILES)) {
                keys.add(ALERT_FILES);
                rows.add(fixRow(ALERT_FILES, Icon.DOWNLOAD, t(R.string.chk_files), t(R.string.chk_files_sub, bytes(r.leftover)), t(R.string.chk_delete), this::deleteLeftovers));
            }
            if (r.img > 20 * MB || done.contains("img")) {
                keys.add("img");
                rows.add(fixRow("img", Icon.WALL, t(R.string.chk_img), t(R.string.chk_img_sub, bytes(r.img)), t(R.string.chk_clear), this::clearPictures));
            }
            keys.add(ALERT_MEMORY);
            rows.add(fixRow(ALERT_MEMORY, Icon.ORBIT, t(R.string.chk_bg), t(R.string.chk_bg_sub), t(R.string.chk_close), this::closeApps));
            if (r.uptime > 7 * DAY) {
                boolean menu = HomeButtonService.canPowerMenu();
                keys.add(ALERT_UPTIME);
                rows.add(fixRow(ALERT_UPTIME, Icon.POWER, t(R.string.chk_restart),
                        t(menu ? R.string.chk_restart_sub : R.string.chk_restart_sub_hold, since(h, r.uptime)),
                        menu ? t(R.string.chk_restart_btn) : null, menu ? (Runnable) () -> {
                            d.dismiss();
                            U.MAIN.postDelayed(HomeButtonService::powerMenu, 250);
                        } : null));
            }
            keys.add("space");
            rows.add(fixRow("space", Icon.APPS, t(R.string.chk_space), t(R.string.chk_space_sub), t(R.string.chk_open),
                    () -> openSettings(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)));
            if (Boolean.TRUE.equals(adbOk)) {
                // Network debugging lets beacon see every app's memory; without it this stays Network settings
                keys.add("mem");
                rows.add(fixRow("mem", Icon.GRID4, t(R.string.chk_mem_apps), t(R.string.chk_mem_apps_sub), t(R.string.chk_open), this::openMem));
            } else {
                keys.add("net");
                rows.add(fixRow("net", Icon.WIFI, t(R.string.chk_net), t(R.string.chk_net_sub), t(R.string.chk_open),
                        () -> openSettings(r.wifi ? Settings.ACTION_WIFI_SETTINGS : Settings.ACTION_WIRELESS_SETTINGS)));
            }

            body.addView(V.dim(V.caps(h, todo(r) == 0 ? t(R.string.chk_nothing) : t(R.string.chk_suggested), 10, V.TEXT), 0.62f),
                    lp(U.WRAP, U.WRAP, 2, 20, 0, 8));
            View first = null, want = null;
            for (int i = 0; i < rows.size(); i++) {
                View v = rows.get(i);
                body.addView(v, lp(U.MATCH, V.dp(44), 0, 0, 0, 6));
                if (first == null && !done.contains(keys.get(i))) first = v;
                if (keys.get(i).equals(focus)) want = v;
            }
            View back = row(Icon.LEFT, t(R.string.back_to_close), null, null, null, () -> d.dismiss());
            body.addView(back, lp(U.MATCH, V.dp(40), 0, 6, 0, 0));
            View f = want != null ? want : first != null ? first : back;
            f.post(f::requestFocus);
        }

        void openMem() {
            memView = true;
            mem = null;
            fill(null);
            U.IO.execute(() -> {
                final MemStats.Stats st = MemStats.load(h.getApplicationContext(), true);
                U.MAIN.post(() -> { if (memView && d != null && d.isShowing()) { mem = st; fill(null); } });
            });
        }

        /** Every app's memory, biggest first (from "dumpsys meminfo" over network debugging). */
        void fillMem() {
            MemStats.Stats st = mem;
            body.addView(V.text(h, t(R.string.chk_mem_apps), 22, 800, V.TEXT));
            String sub = st == null ? t(R.string.checking) : t(R.string.mem_free_of, MemStats.mb(st.availKb), MemStats.mb(st.totalKb));
            body.addView(V.dim(V.text(h, sub, 11, 500, V.TEXT), 0.62f), lp(U.WRAP, U.WRAP, 0, 2, 0, 14));
            View first = null;
            if (st != null && st.noPermission) {
                body.addView(V.dim(V.text(h, t(R.string.chk_mem_none), 11, 500, V.TEXT), 0.8f), lp(U.WRAP, U.WRAP, 0, 4, 0, 12));
            } else if (st != null) {
                long max = 1;
                for (MemStats.App a : st.apps) max = Math.max(max, a.kb);
                int n = 0;
                for (MemStats.App a : st.apps) {
                    if (n++ >= 14) break;
                    LinearLayout r = U.row(h);
                    r.setGravity(Gravity.CENTER_VERTICAL);
                    r.setPadding(V.dp(14), 0, V.dp(14), 0);
                    r.setFocusable(true);
                    r.setFocusableInTouchMode(true);
                    r.setBackground(V.shape(V.MENU_ROW, 15, V.LINE));
                    TextView name = V.text(h, a.self ? "beacon" : a.label, 11.5f, a.self ? 800 : 600, V.TEXT);
                    V.ellipsize(name);
                    r.addView(name, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
                    FrameLayout bar = new FrameLayout(h);
                    bar.setBackground(V.shape(0x1AFFFFFF, 3, 0));
                    View f = new View(h);
                    f.setBackground(new V.AccentBar(3));
                    bar.addView(f, new FrameLayout.LayoutParams(Math.max(V.dp(3), Math.round(V.dp(220) * a.kb / (float) max)), U.MATCH));
                    r.addView(bar, lp(V.dp(220), V.dp(6), 12, 0, 12, 0));
                    TextView mb = V.dim(V.text(h, MemStats.mb(a.kb), 11, 700, V.TEXT), 0.85f);
                    mb.setGravity(Gravity.END);
                    r.addView(mb, new LinearLayout.LayoutParams(V.dp(64), U.WRAP));
                    final LinearLayout row = r;
                    r.setOnFocusChangeListener((v, has) -> V.stylePill(row, has, 15, null, V.MENU_ROW));
                    body.addView(r, lp(U.MATCH, V.dp(30), 0, 0, 0, 4));
                    if (first == null) first = r;
                }
            }
            View back = row(Icon.LEFT, t(R.string.back), null, null, null, () -> { memView = false; fill("mem"); });
            body.addView(back, lp(U.MATCH, V.dp(40), 0, 8, 0, 0));
            View f = first != null ? first : back;
            f.post(f::requestFocus);
        }

        /** How many things are worth doing: the alerts, less the ones fixed just now. */
        int todo(Report r) {
            int n = 0;
            for (String a : r.alerts) if (!done.contains(a)) n++;
            return n;
        }

        static final int GOOD = 0xFF5FD39A, WARN = 0xFFFFB454;

        LinearLayout.LayoutParams cardLp(float left) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, V.dp(104), 1f);
            p.leftMargin = V.dp(left);
            return p;
        }

        View card(String label, String big, String small, String sub, String sub2, float used, boolean warn) {
            FrameLayout f = new FrameLayout(h);
            f.setBackground(V.shape(0x10FFFFFF, 13, 0));
            LinearLayout c = U.col(h);
            c.setPadding(V.dp(14), V.dp(13), V.dp(14), V.dp(12));
            c.addView(V.dim(V.caps(h, label, 9, V.TEXT), 0.62f));
            LinearLayout line = U.row(h);
            line.setGravity(Gravity.BOTTOM);
            TextView b = V.text(h, big, 19, 800, V.TEXT);
            V.ellipsize(b);
            line.addView(b);
            if (small != null) line.addView(V.dim(V.text(h, small, 11, 600, V.TEXT), 0.62f), lp(U.WRAP, U.WRAP, 5, 0, 0, 2));
            c.addView(line, lp(U.MATCH, U.WRAP, 0, 5, 0, 0));
            TextView s = V.dim(V.text(h, sub, 9.5f, 500, V.TEXT), 0.62f);
            V.ellipsize(s);
            c.addView(s, lp(U.MATCH, U.WRAP, 0, 3, 0, 0));
            if (sub2 != null) {
                TextView s2 = V.dim(V.text(h, sub2, 9.5f, 500, V.TEXT), 0.62f);
                V.ellipsize(s2);
                c.addView(s2, lp(U.MATCH, U.WRAP, 0, 1, 0, 0));
            }
            if (used >= 0) {
                FrameLayout bar = new FrameLayout(h);
                bar.setBackground(V.shape(0x1FFFFFFF, 3, 0));
                View fillv = new View(h);
                fillv.setBackground(warn ? V.shape(WARN, 3, 0) : new V.AccentBar(3));
                bar.addView(fillv, new FrameLayout.LayoutParams(0, U.MATCH));
                bar.addOnLayoutChangeListener((v, l, tp, rr, bt, ol, ot, or, ob) -> {
                    int w = Math.max(V.dp(3), Math.round((rr - l) * Math.min(1f, used)));
                    if (fillv.getLayoutParams().width != w) {
                        fillv.getLayoutParams().width = w;
                        fillv.post(fillv::requestLayout);
                    }
                });
                c.addView(bar, lp(U.MATCH, V.dp(6), 0, 10, 0, 0));
            }
            f.addView(c, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            View dot = new View(h);
            dot.setBackground(V.shape(warn ? WARN : GOOD, 4, 0));
            FrameLayout.LayoutParams dp = new FrameLayout.LayoutParams(V.dp(7), V.dp(7), Gravity.TOP | Gravity.END);
            dp.topMargin = V.dp(15);
            dp.rightMargin = V.dp(14);
            f.addView(dot, dp);
            return f;
        }

        View fixRow(final String key, int icon, String title, String sub, String action, final Runnable run) {
            boolean isDone = done.contains(key);
            boolean isBusy = key.equals(busy);
            String s = isDone ? doneSub.get(key) : isBusy ? t(R.string.chk_working) : sub;
            View v = row(icon, title, s, isDone ? t(R.string.chk_done) : isBusy ? null : action, isDone ? GOOD : 0,
                    isDone || isBusy || run == null ? null : () -> { focusKey = key; run.run(); });
            if (isDone) v.setAlpha(0.55f);
            return v;
        }

        /** A wide pill row: icon, title + line under it, and an action on the right (solid white when focused). */
        View row(int icon, String title, String sub, String action, Integer actionColor, final Runnable click) {
            final LinearLayout row = new LinearLayout(h);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(V.dp(10), 0, V.dp(7), 0);
            row.setFocusable(true);
            row.setFocusableInTouchMode(true);
            row.setBackground(V.shape(V.MENU_ROW, 22, V.LINE));
            FrameLayout tile = new FrameLayout(h);
            tile.setBackground(V.shape(0x1FFFFFFF, 14, 0));
            tile.addView(new Icon(h, icon), new FrameLayout.LayoutParams(V.dp(14), V.dp(14), Gravity.CENTER));
            row.addView(tile, new LinearLayout.LayoutParams(V.dp(28), V.dp(28)));
            LinearLayout tx = U.col(h);
            TextView tt = V.text(h, title, 12.5f, 700, V.TEXT);
            V.ellipsize(tt);
            tx.addView(tt);
            if (sub != null) {
                TextView st = V.dim(V.text(h, sub, 9.5f, 500, V.TEXT), 0.62f);
                V.ellipsize(st);
                tx.addView(st);
            }
            row.addView(tx, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
            ((LinearLayout.LayoutParams) tx.getLayoutParams()).leftMargin = V.dp(12);
            final TextView act;
            if (action != null) {
                boolean tag = actionColor != null && actionColor != 0;
                act = tag ? V.caps(h, action, 9, actionColor) : V.text(h, action, 11, 800, V.TEXT);
                act.setGravity(Gravity.CENTER);
                if (!tag) {
                    act.setPadding(V.dp(15), 0, V.dp(15), 0);
                    act.setBackground(V.shape(0x1FFFFFFF, 15, 0));
                    row.addView(act, new LinearLayout.LayoutParams(U.WRAP, V.dp(30)));
                } else {
                    row.addView(act, lp(U.WRAP, U.WRAP, 0, 0, 10, 0));
                }
            } else act = null;
            V.tint(row, V.TEXT);
            if (act != null && actionColor != null && actionColor != 0) act.setTextColor(actionColor);
            final boolean button = act != null && (actionColor == null || actionColor == 0);
            row.setOnFocusChangeListener((v, has) -> V.stylePill(row, has, 22, () -> {
                if (button) {
                    act.setBackground(V.shape(has ? V.TEXT : 0x1FFFFFFF, 15, 0));
                    act.setTextColor(has ? V.INK : V.TEXT);
                }
            }, V.MENU_ROW));
            row.setOnClickListener(v -> { if (click != null) { Sfx.select(); click.run(); } });
            return row;
        }

        LinearLayout.LayoutParams lp(int w, int hgt, float l, float tp, float r, float b) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, hgt);
            p.setMargins(V.dp(l), V.dp(tp), V.dp(r), V.dp(b));
            return p;
        }

        // -------------------------------------------------- fixes

        void run(final String key, final java.util.function.Supplier<String> job) {
            if (busy != null) return;
            busy = key;
            fill(key);
            U.IO.execute(() -> {
                final String result = job.get();
                final Report r = measure(h.getApplicationContext());
                U.MAIN.post(() -> {
                    busy = null;
                    done.add(key);
                    doneSub.put(key, result);
                    if (ALERT_MEMORY.equals(key)) done.add(ALERT_MEMORY);
                    rep = r;
                    if (d == null || !d.isShowing()) return;
                    focusKey = null;   // move on to the next thing left to do
                    fill(null);
                });
            });
        }

        void deleteLeftovers() {
            run(ALERT_FILES, () -> {
                long n = 0;
                for (File f : leftovers(h)) { long l = f.length(); if (f.delete()) n += l; }
                return n > 0 ? t(R.string.chk_freed, bytes(n)) : t(R.string.chk_nothing_freed);
            });
        }

        void clearPictures() {
            run("img", () -> {
                long n = 0;
                File[] fs = new File(h.getCacheDir(), "img").listFiles();
                if (fs != null) for (File f : fs) { long l = f.length(); if (f.isFile() && f.delete()) n += l; }
                return n > 0 ? t(R.string.chk_freed, bytes(n)) : t(R.string.chk_nothing_freed);
            });
        }

        /** Closes the background processes of every app (never beacon, or the app on screen: that's beacon). */
        void closeApps() {
            run(ALERT_MEMORY, () -> {
                ActivityManager am = (ActivityManager) h.getSystemService(Context.ACTIVITY_SERVICE);
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                long before = mi.availMem;
                Set<String> pkgs = new HashSet<>();
                PackageManager pm = h.getPackageManager();
                try {
                    for (android.content.pm.ApplicationInfo ai : pm.getInstalledApplications(0)) {
                        if ((ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0) pkgs.add(ai.packageName);
                    }
                    for (String cat : new String[] {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
                        for (ResolveInfo ri : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(cat), 0))
                            pkgs.add(ri.activityInfo.packageName);
                    }
                } catch (Throwable ignored) {}
                pkgs.remove(h.getPackageName());
                for (String p : pkgs) try { am.killBackgroundProcesses(p); } catch (Throwable ignored) {}
                try { Thread.sleep(1200); } catch (InterruptedException ignored) {}
                am.getMemoryInfo(mi);
                long freed = mi.availMem - before;
                return freed > 8 * MB ? t(R.string.chk_freed, bytes(freed)) : t(R.string.chk_nothing_freed);
            });
        }

        void openSettings(String action) {
            d.dismiss();
            try {
                h.startActivity(new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Throwable e) {
                try { h.startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) {}
            }
        }
    }
}
