package com.beacon.home;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.text.TextUtils;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Downloads Nuvio Beacon (antgash/NuvioTVbeacon: Nuvio with launcher profile switching) from its newest GitHub
 * release and hands it to Android's installer, the same way beacon updates itself. It installs next to official
 * Nuvio; after a first install beacon switches its Nuvio app to it.
 */
final class NuvioBeaconInstaller {
    static final String REPO = "antgash/NuvioTVbeacon";
    static final String ACTION = "com.beacon.home.NUVIO_BEACON_RESULT";
    private static final String EXTRA_FIRST = "first_install";
    /** PendingIntent.FLAG_MUTABLE (API 31), written out because the build compiles against API 30. */
    private static final int FLAG_MUTABLE = 1 << 25;

    /** An app beacon can download from a GitHub repo's Releases and install. */
    static final class Target {
        final String repo, pkg, name, cacheFile;
        /** The release file to take when the repo names its APKs its own way (null: pick by processor). */
        final String asset;
        Target(String repo, String pkg, String name, String cacheFile) { this(repo, pkg, name, cacheFile, null); }
        Target(String repo, String pkg, String name, String cacheFile, String asset) { this.repo = repo; this.pkg = pkg; this.name = name; this.cacheFile = cacheFile; this.asset = asset; }
    }

    static final Target NUVIO = new Target(REPO, U.NUVIO_BEACON, "Nuvio Beacon", "nuvio-beacon.apk");
    /** Nuvio + IPTV with beacon's changes (antgash/NuvioBeacon-IPTV). */
    static final Target NUVIO_IPTV = new Target("antgash/NuvioBeacon-IPTV", U.NUVIO_BEACON_IPTV, "Nuvio Beacon + IPTV", "nuvio-beacon-iptv.apk");
    /** The stand-alone Live TV app (antgash/LiveTV); each release has a single LiveTV.apk. */
    static final Target LIVE_TV = new Target("antgash/LiveTV", "com.horizon.livetv", "Live TV", "livetv.apk", "LiveTV.apk");
    /**
     * SmartTube (antgash/SmartTube-Beacon): official SmartTube (yuliskov/SmartTube), YouTube for TV with no ads,
     * rebuilt every 6 hours and signed with beacon's key. Each release has arm64-v8a, armeabi-v7a, x86 and universal
     * APKs, picked by processor. Its tags are v{SmartTube version}-beacon.{build}. Since Dec 15 its app id is
     * org.smarttube.beacon ("SmartTube beacon"), so it installs next to the official SmartTube (org.smarttube.stable).
     * Shown in beacon as LumiTube (its new name and logo, Dec 21).
     */
    static final Target SMARTTUBE = new Target("antgash/SmartTube-Beacon", "org.smarttube.beacon", "LumiTube", "smarttube.apk");

    /**
     * Prism (Yigder/Prism): an unofficial YouTube Music app with a TV mode, someone else's repo and signing key. Its
     * releases carry Prism.apk (plus a Windows installer, and a "models-v1" data pre-release with no APK); tags are
     * v{version}, matching its versionName. App id com.prism.music.
     */
    static final Target PRISM = new Target("Yigder/Prism", "com.prism.music", "Prism", "prism.apk", "Prism.apk");

    /**
     * TizenTube (reisxd/TizenTubeCobalt): YouTube for TV built on Cobalt. Its releases hold only cobalt-arm.apk and
     * cobalt-arm64.apk. beacon takes the 32-bit one, which installs on nearly every Android TV device, and the 64-bit
     * one on devices that run only 64-bit ARM apps. On x86 (an emulator) neither installs: the asset is null and the
     * row says so instead of downloading.
     */
    static final Target TIZENTUBE = new Target("reisxd/TizenTubeCobalt", "io.gh.reisxd.tizentube.cobalt", "TizenTube", "tizentube.apk", tizenTubeAsset());

    private static String tizenTubeAsset() {
        boolean arm = false, arm64 = false;
        for (String abi : Build.SUPPORTED_ABIS) {
            if ("armeabi-v7a".equals(abi)) arm = true;
            if ("arm64-v8a".equals(abi)) arm64 = true;
        }
        return arm ? "cobalt-arm.apk" : arm64 ? "cobalt-arm64.apk" : null;
    }

    /** False when the app has no build for this device's processor (TizenTube on an x86 emulator). */
    static boolean fitsDevice(Target t) { return t != TIZENTUBE || t.asset != null; }

    /**
     * The app version a release tag stands for: v32.93-beacon.25 is SmartTube 32.93.25. Our SmartTube builds carry
     * the beacon build number as a last version part, so a new beacon build of the same SmartTube counts as an update.
     */
    static String tagVersion(Target t, String tag) {
        return t == SMARTTUBE && tag != null ? tag.replaceFirst("-beacon\\.", ".") : tag;
    }

    /**
     * beacon's Home button helper (homebutton/ in this repo), bundled in beacon's assets. beacon installs it itself
     * through Android's installer so its Accessibility switch isn't a "restricted setting" the way beacon's own is
     * when beacon came from a file (Downloader).
     */
    static final Target HOME_BUTTON = new Target(null, "com.beacon.homebutton", "beacon Home button", "homebutton.apk");
    /** The bundled helper's versionCode (homebutton/build.sh). 1003: stands in (Google TV only) for Google TV's
     *  screensaver. 1004: a Home double press opens recent apps again. */
    static final int HOME_BUTTON_VERSION = 1004;

    /**
     * An older helper is installed: update it from the bundled copy. beacon installed it, so on Android 12+ this
     * goes through without a confirmation screen; on older ones the installer asks once.
     */
    static void updateHomeButtonIfOld(Context c) {
        try {
            android.content.pm.PackageInfo pi = c.getPackageManager().getPackageInfo(HOME_BUTTON.pkg, 0);
            if (pi.versionCode >= HOME_BUTTON_VERSION) return;
        } catch (Throwable notInstalled) {
            return;
        }
        installAsset(c, HOME_BUTTON, ok -> {});
    }

    /** Copies a bundled APK out of beacon's assets and starts its install; false (on the main thread) if that failed. */
    static void installAsset(Context c, final Target t, java.util.function.Consumer<Boolean> started) {
        final Context app = c.getApplicationContext();
        final boolean first = installed(app, t) == null;
        U.IO.execute(() -> {
            File out = new File(app.getCacheDir(), t.cacheFile);
            boolean ok;
            try (InputStream in = app.getAssets().open(t.cacheFile); OutputStream o = new FileOutputStream(out)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                ok = true;
            } catch (Throwable x) {
                ok = false;
            }
            final boolean res = ok && install(app, out, first, t);
            U.MAIN.post(() -> started.accept(res));
        });
    }

    static final class Release {
        String tag, url;
        long size;
    }

    interface Found { void done(Release r, boolean ok); }

    /** Installed version name, or null when Nuvio Beacon isn't installed. */
    static String installed(Context c) { return installed(c, NUVIO); }

    static String installed(Context c, Target t) {
        try { return c.getPackageManager().getPackageInfo(t.pkg, 0).versionName; } catch (Throwable x) { return null; }
    }

    /**
     * Finds the newest stable release and the APK for this device; a beta (GitHub pre-release) only when the repo has
     * no stable release with an APK for it. Nuvio Beacon publishes both channels: a first install gets the stable one,
     * and Nuvio Beacon's own Settings > About > Update channel moves it to the beta. With test builds on
     * ({@link Updater#testBuilds}), unreleased test builds count too.
     */
    static void latest(Context c, Found cb) { latest(c, NUVIO, cb); }

    static void latest(Context c, final Target t, Found cb) {
        final boolean tests = Updater.testBuilds(c);
        final String have = installed(c, t);
        U.IO.execute(() -> {
            Release r = null;
            boolean ok = false;
            try {
                HttpURLConnection h = (HttpURLConnection) new URL("https://api.github.com/repos/" + t.repo + "/releases?per_page=30").openConnection();
                h.setConnectTimeout(10000);
                h.setReadTimeout(15000);
                h.setRequestProperty("Accept", "application/vnd.github+json");
                h.setRequestProperty("User-Agent", "beacon");
                if (h.getResponseCode() == 200) {
                    StringBuilder sb = new StringBuilder();
                    try (InputStream in = h.getInputStream()) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
                    }
                    JSONArray all = new JSONArray(sb.toString());
                    ok = true;
                    if (tests) {
                        // Test builds (pre-releases nobody else is offered): the highest version of any release. For
                        // Nuvio Beacon on the stable channel, only stable versions, so it doesn't jump to the beta.
                        boolean stableOnly = t == NUVIO && !TextUtils.isEmpty(have) && !have.contains("-");
                        for (int i = 0; i < all.length(); i++) {
                            JSONObject rel = all.getJSONObject(i);
                            if (rel.optBoolean("draft")) continue;
                            String tag = rel.optString("tag_name");
                            if (stableOnly && tag.replaceAll("^[^0-9]+", "").contains("-")) continue;
                            JSONObject apk = pickApk(rel.optJSONArray("assets"), t.asset);
                            if (apk == null) continue;
                            if (r != null && !newer(tagVersion(t, tag), tagVersion(t, r.tag).replaceAll("^[^0-9]+", ""))) continue;
                            r = new Release();
                            r.tag = tag;
                            r.url = apk.optString("browser_download_url");
                            r.size = apk.optLong("size");
                        }
                    }
                    // First pass: stable releases only. Second pass (none found): betas too.
                    for (int i = 0; i < 2 * all.length() && r == null; i++) {
                        JSONObject rel = all.getJSONObject(i % all.length());
                        if (rel.optBoolean("draft")) continue;
                        if (i < all.length() && rel.optBoolean("prerelease")) continue;
                        if (rel.optString("tag_name").startsWith("test-")) continue; // Nuvio Beacon's test builds
                        JSONObject apk = pickApk(rel.optJSONArray("assets"), t.asset);
                        if (apk == null) continue;
                        r = new Release();
                        r.tag = rel.optString("tag_name");
                        r.url = apk.optString("browser_download_url");
                        r.size = apk.optLong("size");
                    }
                }
                h.disconnect();
            } catch (Throwable ignored) {
            }
            // GitHub's release list can lag behind for a while after a release is published (Live TV v1.0.34 was
            // missing from it for over 15 minutes), so the repo's "latest" release is asked for as well.
            try {
                Release l = fromLatest(t);
                if (l != null) {
                    ok = true;
                    if (r == null || newer(l.tag, r.tag.replaceAll("^[^0-9]+", ""))) r = l;
                }
            } catch (Throwable ignored) {
            }
            // No answer from the API (GitHub allows 60 calls an hour per connection): the release page has no limit.
            if (r == null && t.asset != null) {
                try {
                    Release p = fromReleasePage(t);
                    if (p != null) { r = p; ok = true; }
                } catch (Throwable ignored) {
                }
            }
            final Release res = r;
            final boolean fine = ok;
            U.MAIN.post(() -> cb.done(res, fine));
        });
    }

    /** The repo's release marked "latest" from the API, with this device's APK; null if it has none. */
    private static Release fromLatest(Target t) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL("https://api.github.com/repos/" + t.repo + "/releases/latest").openConnection();
        try {
            h.setConnectTimeout(10000);
            h.setReadTimeout(15000);
            h.setRequestProperty("Accept", "application/vnd.github+json");
            h.setRequestProperty("User-Agent", "beacon");
            if (h.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (InputStream in = h.getInputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
            }
            JSONObject rel = new JSONObject(sb.toString());
            if (rel.optBoolean("draft") || rel.optBoolean("prerelease")) return null;
            JSONObject apk = pickApk(rel.optJSONArray("assets"), t.asset);
            if (apk == null) return null;
            Release r = new Release();
            r.tag = rel.optString("tag_name");
            r.url = apk.optString("browser_download_url");
            r.size = apk.optLong("size");
            return r;
        } finally {
            h.disconnect();
        }
    }

    /** Without the API: github.com/{repo}/releases/latest redirects to .../tag/{tag}, and the file is named t.asset. */
    private static Release fromReleasePage(Target t) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL("https://github.com/" + t.repo + "/releases/latest").openConnection();
        try {
            h.setInstanceFollowRedirects(false);
            h.setConnectTimeout(8000);
            h.setReadTimeout(10000);
            h.setRequestProperty("User-Agent", "beacon");
            String loc = h.getResponseCode() / 100 == 3 ? h.getHeaderField("Location") : null;
            if (loc == null) return null;
            int i = loc.indexOf("/tag/");
            if (i < 0) return null;
            String tag = loc.substring(i + 5);
            if (TextUtils.isEmpty(tag) || tag.contains("/")) return null;
            Release r = new Release();
            r.tag = tag;
            r.url = "https://github.com/" + t.repo + "/releases/download/" + tag + "/" + t.asset;
            return r;
        } finally {
            h.disconnect();
        }
    }

    /**
     * True when a release tag (v1.0.27) is a later version than the installed version name (1.0.25). A stable version
     * is later than its own betas: 1.2.0+beacon.1 comes after 1.2.0-beta.6.2+beacon.3.
     */
    static boolean newer(String tag, String installed) {
        if (TextUtils.isEmpty(tag)) return false;
        if (TextUtils.isEmpty(installed)) return true;
        String a = tag.replaceAll("^[^0-9]+", ""), b = installed.replaceAll("^[^0-9]+", "");
        String coreA = a.split("[-+]", 2)[0], coreB = b.split("[-+]", 2)[0];
        int core = compareNumbers(coreA, coreB);
        if (core != 0) return core > 0;
        boolean betaA = a.startsWith("-", coreA.length()), betaB = b.startsWith("-", coreB.length());
        if (betaA != betaB) return betaB;
        return compareNumbers(a, b) > 0;
    }

    /** Compares the numbers in two versions from left to right; a missing one counts as 0. */
    private static int compareNumbers(String x, String y) {
        String[] a = x.split("[^0-9]+"), b = y.split("[^0-9]+");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int c = Long.compare(i < a.length ? num(a[i]) : 0, i < b.length ? num(b[i]) : 0);
            if (c != 0) return c;
        }
        return 0;
    }

    private static long num(String s) { try { return Long.parseLong(s); } catch (Throwable x) { return 0; } }

    /** The APK for this device's processor (as Nuvio's own updater picks), else the universal one. */
    private static JSONObject pickApk(JSONArray assets, String named) {
        if (assets == null) return null;
        if (named != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a != null && named.equals(a.optString("name"))) return a;
            }
            return null;
        }
        for (String abi : Build.SUPPORTED_ABIS) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                String n = a == null ? "" : a.optString("name");
                if (n.endsWith(".apk") && n.contains(abi)) return a;
            }
        }
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.optJSONObject(i);
            String n = a == null ? "" : a.optString("name");
            if (n.endsWith(".apk") && n.contains("universal")) return a;
        }
        if (assets.length() == 1) { // a release with one APK (not split by processor)
            JSONObject a = assets.optJSONObject(0);
            if (a != null && a.optString("name").endsWith(".apk")) return a;
        }
        return null;
    }

    /** Downloads the APK into the cache, then starts the install. Progress and the outcome arrive on the main thread. */
    static void downloadAndInstall(Context c, Release r, Updater.Progress p, java.util.function.Consumer<String> state) { downloadAndInstall(c, NUVIO, r, p, state); }

    static void downloadAndInstall(Context c, final Target t, Release r, Updater.Progress p, java.util.function.Consumer<String> state) {
        final Context app = c.getApplicationContext();
        final boolean first = installed(app, t) == null;
        U.IO.execute(() -> {
            File out = new File(app.getCacheDir(), t.cacheFile);
            boolean ok = false;
            try {
                HttpURLConnection h = (HttpURLConnection) new URL(r.url).openConnection();
                h.setConnectTimeout(10000);
                h.setReadTimeout(30000);
                h.setRequestProperty("User-Agent", "beacon");
                long total = h.getContentLengthLong() > 0 ? h.getContentLengthLong() : r.size;
                try (InputStream in = h.getInputStream(); OutputStream o = new FileOutputStream(out)) {
                    byte[] buf = new byte[64 * 1024];
                    long got = 0;
                    int last = -1, n;
                    while ((n = in.read(buf)) > 0) {
                        o.write(buf, 0, n);
                        got += n;
                        final int pct = total > 0 ? (int) (got * 100 / total) : 0;
                        if (pct != last) { last = pct; U.MAIN.post(() -> p.at(pct)); }
                    }
                }
                h.disconnect();
                ok = r.size > 0 ? out.length() == r.size : out.length() > 50 * 1024; // the Live TV app is well under 1 MB
            } catch (Throwable ignored) {
            }
            if (!ok) { out.delete(); U.MAIN.post(() -> state.accept(L.s(c, R.string.download_failed))); return; }
            final boolean started = install(app, out, first, t);
            U.MAIN.post(() -> state.accept(L.s(c, started ? R.string.confirm_install : R.string.installer_failed)));
        });
    }

    private static boolean install(Context c, File apk, boolean first, Target t) {
        try {
            PackageInstaller pi = c.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            sp.setAppPackageName(t.pkg);
            if (Build.VERSION.SDK_INT >= 31) { // setRequireUserAction(USER_ACTION_NOT_REQUIRED): updates of apps beacon installed
                try { sp.getClass().getMethod("setRequireUserAction", int.class).invoke(sp, 2); } catch (Throwable ignored) {}
            }
            int id = pi.createSession(sp);
            try (PackageInstaller.Session s = pi.openSession(id)) {
                try (InputStream in = new FileInputStream(apk); OutputStream out = s.openWrite(t.cacheFile, 0, apk.length())) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    s.fsync(out);
                }
                Intent it = new Intent(c, Result.class).setAction(ACTION + "." + t.pkg).putExtra(EXTRA_FIRST, first)
                        .putExtra("app_pkg", t.pkg).putExtra("app_name", t.name).putExtra("app_cache", t.cacheFile);
                PendingIntent pend = PendingIntent.getBroadcast(c, id, it,
                        PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? FLAG_MUTABLE : 0));
                s.commit(pend.getIntentSender());
            }
            return true;
        } catch (Throwable ex) {
            return false;
        }
    }

    /** The installer's answer: shows its confirmation screen, reports failures, and after a first install uses it. */
    public static final class Result extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { c.startActivity(confirm); } catch (Throwable ignored) {}
                }
            } else if (st == PackageInstaller.STATUS_SUCCESS) {
                String pkg = i.getStringExtra("app_pkg"), name = i.getStringExtra("app_name");
                String cache = i.getStringExtra("app_cache");
                new File(c.getCacheDir(), cache == null ? "nuvio-beacon.apk" : cache).delete();
                boolean first = i.getBooleanExtra(EXTRA_FIRST, false);
                if (HOME_BUTTON.pkg.equals(pkg) && !first) {
                    // a quiet update of the helper: it stays switched on
                } else if (HOME_BUTTON.pkg.equals(pkg)) {
                    // straight on to the switch that makes the Home button open beacon
                    try {
                        c.startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (Throwable ignored) {}
                    Toast.makeText(c, L.s(c, R.string.hb_turn_on, L.s(c, R.string.hb_label)), Toast.LENGTH_LONG).show();
                } else if (U.NUVIO_BEACON_IPTV.equals(pkg)) {
                    if (first) {
                        U.setNuvio(c, U.NUVIO_BEACON_IPTV);
                        Toast.makeText(c, L.s(c, R.string.nbi_installed), Toast.LENGTH_LONG).show();
                    } else {
                        Toast.makeText(c, L.s(c, R.string.x_updated, name), Toast.LENGTH_SHORT).show();
                    }
                } else if (pkg == null || U.NUVIO_BEACON.equals(pkg)) {
                    if (first) {
                        U.setNuvio(c, U.NUVIO_BEACON);
                        Toast.makeText(c, L.s(c, R.string.nb_installed), Toast.LENGTH_LONG).show();
                    } else {
                        Toast.makeText(c, L.s(c, R.string.nb_updated), Toast.LENGTH_SHORT).show();
                    }
                } else {
                    Toast.makeText(c, L.s(c, first ? R.string.x_installed : R.string.x_updated, name), Toast.LENGTH_SHORT).show();
                }
            } else {
                String name = i.getStringExtra("app_name"), cache = i.getStringExtra("app_cache");
                new File(c.getCacheDir(), cache == null ? "nuvio-beacon.apk" : cache).delete();
                String msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                if (st == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE || (msg != null && msg.contains("NO_MATCHING_ABIS"))) {
                    Toast.makeText(c, L.s(c, R.string.x_wrong_cpu, name == null ? "Nuvio Beacon" : name), Toast.LENGTH_LONG).show();
                    return;
                }
                Toast.makeText(c, L.s(c, R.string.x_not_installed, name == null ? "Nuvio Beacon" : name) + (TextUtils.isEmpty(msg) ? "" : ": " + msg), Toast.LENGTH_LONG).show();
            }
        }
    }

    private NuvioBeaconInstaller() {}
}
