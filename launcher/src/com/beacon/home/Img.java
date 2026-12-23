package com.beacon.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Log;
import android.util.LruCache;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/** Tiny image loader: memory cache + disk cache, background threads, no libraries. */
final class Img {
    interface Cb { void done(Bitmap b); }

    private static final String TAG = "BeaconImg";
    // 40 MB keeps about four full-quality (1920 px) backdrops ready, plus cards and logos.
    private static final int FULL_KB = (int) Math.min(40 * 1024, Runtime.getRuntime().maxMemory() / 1024 / 5);
    private static final int LOW_KB = Math.min(8 * 1024, FULL_KB);
    private static final LruCache<String, Bitmap> mem = new LruCache<String, Bitmap>(FULL_KB) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount() / 1024; }
    };

    private Img() {}

    /** TMDB serves several sizes; ask for one that suits the place it's shown. */
    static String sized(String uri, String size) {
        if (uri == null) return null;
        int i = uri.indexOf("image.tmdb.org/t/p/");
        if (i < 0) return uri;
        int start = i + "image.tmdb.org/t/p/".length();
        int end = uri.indexOf('/', start);
        if (end < 0) return uri;
        return uri.substring(0, start) + size + uri.substring(end);
    }

    static void clear() { mem.evictAll(); }

    /** Clears both the in-memory and disk image caches (e.g., on manual playlist refresh). */
    static void clearAll(Context c) {
        mem.evictAll();
        try {
            File dir = new File(c.getCacheDir(), "img");
            File[] fs = dir.listFiles();
            if (fs != null) for (File f : fs) f.delete();
        } catch (Throwable ignored) {}
    }

    /** Reduced memory mode keeps at most 8 MB of decoded pictures instead of 20 MB. */
    static void setLowMem(boolean on) { mem.resize(on ? LOW_KB : FULL_KB); }

    static Bitmap cached(String uri, int reqW) {
        return uri == null ? null : mem.get(uri + "@" + reqW);
    }

    /** Width picked for a picture fitted into a box (uri|maxW|maxH), so a later look-up finds it in memory. */
    private static final java.util.Map<String, Integer> fitW = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Logos are shown inside a box (say 420 x 78 dp), so a wide picture is limited by the box's height and is drawn
     * far narrower than the box. Decoding it at the box's full width kept three to ten times the pixels that ever
     * reach the screen; this decodes it at exactly the size it is drawn (never smaller), so it looks the same.
     */
    static Bitmap cachedFit(String uri, int maxW, int maxH) {
        if (uri == null) return null;
        Integer w = fitW.get(uri + "|" + maxW + "|" + maxH);
        return w == null ? null : cached(uri, w);
    }

    static void loadFit(Context c, String uri, int maxW, int maxH, Cb cb) {
        if (TextUtils.isEmpty(uri)) { cb.done(null); return; }
        Bitmap hit = cachedFit(uri, maxW, maxH);
        if (hit != null) { cb.done(hit); return; }
        final Context app = c.getApplicationContext();
        U.IO.execute(() -> {
            Bitmap b = loadFitSync(app, uri, maxW, maxH);
            U.MAIN.post(() -> cb.done(b));
        });
    }

    static Bitmap loadFitSync(Context c, String uri, int maxW, int maxH) {
        if (TextUtils.isEmpty(uri)) return null;
        String fk = uri + "|" + maxW + "|" + maxH;
        Integer known = fitW.get(fk);
        if (known != null) return loadSync(c, uri, known);
        int w = maxW;
        try {
            File f = ready(c, uri);
            if (f == null) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (o.outWidth > 0 && o.outHeight > 0 && maxH > 0) {
                // the width it is drawn at: the box's width, or less when the box's height is the limit
                w = Math.min(maxW, (int) Math.ceil(maxH * o.outWidth / (double) o.outHeight));
                w = Math.max(1, Math.min(w, o.outWidth));   // never above the picture's own size (no upscaling)
            }
        } catch (Throwable t) {
            Log.w(TAG, "fit " + uri, t);
        }
        fitW.put(fk, w);
        return loadSync(c, uri, w);
    }

    /** The picture's file in the disk cache, fetched (or copied from the APK) when needed; null if it can't be had. */
    private static File ready(Context c, String uri) throws Exception {
        File f = file(c, uri);
        // Pictures bundled in the APK are copied to the cache once; copy again after an update so a
        // changed picture under the same name isn't hidden behind the old copy.
        if (!f.exists() || f.length() == 0 || uri.startsWith("asset:") && f.lastModified() < installed(c)) fetch(c, uri, f);
        return f.exists() ? f : null;
    }

    static void load(Context c, String uri, int reqW, Cb cb) {
        if (TextUtils.isEmpty(uri)) { cb.done(null); return; }
        Bitmap hit = cached(uri, reqW);
        if (hit != null) { cb.done(hit); return; }
        final Context app = c.getApplicationContext();
        U.IO.execute(() -> {
            Bitmap b = loadSync(app, uri, reqW);
            U.MAIN.post(() -> cb.done(b));
        });
    }

    static Bitmap loadSync(Context c, String uri, int reqW) {
        if (TextUtils.isEmpty(uri)) return null;
        String key = uri + "@" + reqW;
        Bitmap hit = mem.get(key);
        if (hit != null) return hit;
        try {
            File f = ready(c, uri);
            if (f == null) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int sample = 1;
            while (o.outWidth / (sample * 2) >= reqW) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            // Reduced-memory backdrops (1280 px) are opaque: RGB_565 halves memory and upload time. Full-quality
            // backdrops (1920 px) keep full colour so skies and dark fades don't band; logos keep alpha.
            o.inPreferredConfig = reqW >= 900 && reqW < 1900 && !uri.endsWith(".png") ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888;
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            // Power-of-two sampling can leave a picture far bigger than needed (a 2000 px poster for a
            // 160 px card); scale it to the exact size so memory matches what's on screen.
            if (b != null && b.getWidth() > reqW * 1.2f) {
                int h = Math.max(1, Math.round(b.getHeight() * reqW / (float) b.getWidth()));
                Bitmap s = Bitmap.createScaledBitmap(b, reqW, h, true);
                if (s != b) b.recycle();
                b = s;
            }
            if (b != null && reqW >= 900) b.prepareToDraw();
            if (b != null) mem.put(key, b);
            else f.delete();
            return b;
        } catch (Throwable t) {
            Log.w(TAG, "load " + uri, t);
            return null;
        }
    }

    private static long installedAt;

    /** When this version of beacon was installed (or updated). */
    private static long installed(Context c) {
        if (installedAt == 0) {
            try { installedAt = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime; }
            catch (Exception e) { installedAt = 1; }
        }
        return installedAt;
    }

    static File file(Context c, String uri) throws Exception {
        File dir = new File(c.getCacheDir(), "img");
        if (!dir.exists()) dir.mkdirs();
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] d = md.digest(uri.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (byte x : d) sb.append(String.format("%02x", x));
        return new File(dir, sb.toString());
    }

    static void fetchTo(Context c, String uri, File out) throws Exception { fetch(c, uri, out); }

    private static void fetch(Context c, String uri, File out) throws Exception {
        File tmp = new File(out.getPath() + ".part");
        InputStream in = null;
        HttpURLConnection con = null;
        try {
            if (uri.startsWith("http://") || uri.startsWith("https://")) {
                URL url = new URL(uri);
                for (int hop = 0; hop < 4; hop++) {
                    con = (HttpURLConnection) url.openConnection();
                    con.setConnectTimeout(7000);
                    con.setReadTimeout(12000);
                    con.setInstanceFollowRedirects(true);
                    con.setRequestProperty("User-Agent", "BeaconHome/1.0 (Android TV)");
                    int code = con.getResponseCode();
                    if (code >= 300 && code < 400 && con.getHeaderField("Location") != null) {
                        url = new URL(url, con.getHeaderField("Location"));
                        con.disconnect();
                        continue;
                    }
                    if (code != 200) throw new Exception("HTTP " + code);
                    break;
                }
                in = con.getInputStream();
            } else if (uri.startsWith("asset:")) {
                in = c.getAssets().open(uri.substring(6)); // artwork bundled in the APK
            } else {
                in = c.getContentResolver().openInputStream(Uri.parse(uri));
            }
            if (in == null) return;
            try (OutputStream os = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            }
            if (!tmp.renameTo(out)) tmp.delete();
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) {}
            if (con != null) con.disconnect();
        }
    }

    /** Remove disk-cached art older than two weeks so the cache doesn't grow forever. */
    static void trim(Context c) {
        U.IO.execute(() -> {
            File dir = new File(c.getCacheDir(), "img");
            File[] fs = dir.listFiles();
            if (fs == null) return;
            long cutoff = System.currentTimeMillis() - 14L * 24 * 3600 * 1000;
            for (File f : fs) if (f.lastModified() < cutoff) f.delete();
        });
    }
}
