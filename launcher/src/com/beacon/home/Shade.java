package com.beacon.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Random;

/**
 * Home's dark fades and artwork-colour glow, baked once into a dithered half-resolution image
 * (Veil's trick: full-screen gradient shaders are slow on TV GPUs; one image is as cheap as a photo).
 * Two layers crossfade when the glow colour changes.
 */
final class Shade extends FrameLayout {
    private final ImageView base, a, b;
    private boolean showingA = true;
    private Integer lastGlow = -1;
    private int lastBg;
    private boolean haveBase;
    private int seq;

    Shade(Context c) {
        super(c);
        base = new ImageView(c);
        a = new ImageView(c);
        b = new ImageView(c);
        for (ImageView iv : new ImageView[] {base, a, b}) {
            iv.setScaleType(ImageView.ScaleType.FIT_XY);
            addView(iv, new LayoutParams(U.MATCH, U.MATCH));
        }
        a.setAlpha(0f);
        b.setAlpha(0f);
        // Home is rebuilt when some settings change (surface, layout, language...). Show the last shading straight
        // away so it never vanishes while the new one is baked (baking takes a moment on TV chips).
        // After an update or a boot nothing is in memory yet: load the copy saved on disk, so the shading is there
        // in the very first frame instead of seconds later (baking waits behind the start-up downloads).
        synchronized (Shade.class) {
            if (lastBase == null) loadSaved(c, V.BG, Math.max(320, U.W / 2), Math.max(180, U.H / 2));
            if (lastBase != null) base.setImageBitmap(lastBase);
        }
        appCtx = c.getApplicationContext();
    }

    private final Context appCtx;

    /** Bump when the look of the fades changes, so an old saved copy is never shown. */
    private static final int LOOK = 4;

    private static File savedFile(Context c, int bg, int w, int h) {
        return new File(c.getFilesDir(), "shade-" + LOOK + "-" + Integer.toHexString(bg) + "-" + w + "x" + h + ".png");
    }

    /** Fills lastBase from disk when a copy for this colour and size was saved before. Caller holds the lock. */
    private static void loadSaved(Context c, int bg, int w, int h) {
        try {
            File f = savedFile(c, bg, w, h);
            if (!f.isFile()) return;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inScaled = false;
            Bitmap bm = BitmapFactory.decodeFile(f.getPath(), o);
            if (bm == null || bm.getWidth() != w || bm.getHeight() != h) return;
            lastBase = bm; lastBaseBg = bg; lastBaseW = w; lastBaseH = h;
        } catch (Throwable ignored) {}
    }

    /** Saves a freshly baked copy (and drops older ones), off the main thread. */
    private static void save(Context c, Bitmap bm, int bg, int w, int h) {
        try {
            File keep = savedFile(c, bg, w, h);
            File[] old = c.getFilesDir().listFiles();
            if (old != null) for (File f : old) if (f.getName().startsWith("shade-") && !f.equals(keep)) f.delete();
            File tmp = new File(keep.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) { bm.compress(Bitmap.CompressFormat.PNG, 100, out); }
            if (!tmp.renameTo(keep)) tmp.delete();
        } catch (Throwable ignored) {}
    }

    /** The most recently baked dark fades, kept across Home rebuilds, with the colour and size they were baked for. */
    private static Bitmap lastBase;
    private static int lastBaseBg, lastBaseW, lastBaseH;

    /**
     * The dark fades are baked once per background colour and never move. Only the colour glow is a separate
     * layer that cross-fades, so the picture never dips darker mid-change (two see-through fades stacked
     * double the darkness until the old one goes).
     */
    void set(final int bg, final Integer glow) {
        final boolean newBg = !haveBase || bg != lastBg;
        final boolean newGlow = !(glow == null ? lastGlow == null : glow.equals(lastGlow));
        if (!newBg && !newGlow) return;
        lastGlow = glow;
        lastBg = bg;
        haveBase = true;
        final int tk = ++seq;
        final int w = Math.max(320, U.W / 2), h = Math.max(180, U.H / 2);
        // A glow seen before is reused straight away; new ones are baked at quarter size (it's a soft blur, so
        // that looks the same and takes a quarter of the time).
        final Bitmap known = glow == null ? null : glows.get(glow);
        Bitmap cachedBase = null;
        synchronized (Shade.class) {
            if (newBg && lastBase != null && lastBaseBg == bg && lastBaseW == w && lastBaseH == h) cachedBase = lastBase;
        }
        if (newBg && cachedBase == null && appCtx != null) {
            synchronized (Shade.class) {
                loadSaved(appCtx, bg, w, h);
                if (lastBase != null && lastBaseBg == bg && lastBaseW == w && lastBaseH == h) cachedBase = lastBase;
            }
        }
        if (cachedBase != null) {
            // Same colour and size as before: no need to bake again.
            base.setImageBitmap(cachedBase);
            if (!newGlow) return;
            if (glow == null || known != null) { swapGlow(known); return; }
        }
        final boolean bakeBase = newBg && cachedBase == null;
        if (!bakeBase && newGlow && (glow == null || known != null)) { swapGlow(known); return; }
        final int gw = Math.max(160, U.W / 4), gh = Math.max(90, U.H / 4);
        final Context ctx = appCtx;
        // Its own thread: the shared pool is busy with downloads at start-up, which held the shading back for seconds.
        Thread t = new Thread(() -> {
            final Bitmap bb = bakeBase ? bake(w, h, bg, null) : null;
            if (bb != null) synchronized (Shade.class) { lastBase = bb; lastBaseBg = bg; lastBaseW = w; lastBaseH = h; }
            final Bitmap gb = !newGlow || glow == null ? null : known != null ? known : bakeGlow(gw, gh, glow);
            U.MAIN.post(() -> {
                if (bb != null) base.setImageBitmap(bb);
                if (gb != null) glows.put(glow, gb);
                if (!newGlow || tk != seq) return;
                swapGlow(gb);
            });
            if (bb != null && ctx != null) save(ctx, bb, bg, w, h);
        }, "beacon-shade");
        t.setPriority(Thread.NORM_PRIORITY + 1);
        t.start();
    }

    /** The last few glows, by colour. */
    private final android.util.LruCache<Integer, Bitmap> glows = new android.util.LruCache<>(12);

    /** Forget the glows baked before (the one on screen stays); they are baked again if needed. */
    void dropCache() { glows.evictAll(); }

    private void swapGlow(Bitmap gb) {
        ImageView in = showingA ? b : a, out = showingA ? a : b;
        showingA = !showingA;
        in.animate().cancel();
        out.animate().cancel();
        if (gb != null) {
            in.setImageBitmap(gb);
            in.setAlpha(0f);
            in.animate().alpha(1f).setDuration(300).start();
        }
        final ImageView o = out;
        out.animate().alpha(0f).setDuration(300).withEndAction(() -> { if (o.getAlpha() == 0f) o.setImageDrawable(null); }).start();
    }

    /** Just the glow (colour with its own soft alpha), to sit over the fades. */
    static Bitmap bakeGlow(int w, int h, int glow) {
        int[] px = new int[w * h];
        Random rnd = new Random(7);
        float cx = w * 0.18f, cy = h * 1.02f, radius = w * 0.62f;
        int R = Color.red(glow), G = Color.green(glow), B = Color.blue(glow);
        for (int y = 0; y < h; y++) {
            float dy = y - cy;
            for (int x = 0; x < w; x++) {
                float dx = x - cx;
                float ga = ramp((float) Math.sqrt(dx * dx + dy * dy) / radius, G_STOPS, G_ALPHA);
                int A = Math.max(0, Math.min(255, (int) (ga * 255f + rnd.nextFloat() - 0.5f)));
                px[y * w + x] = (A << 24) | (R << 16) | (G << 8) | B;
            }
        }
        Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bm.setPixels(px, 0, w, 0, 0, w, h);
        return bm;
    }

    private static float ramp(float t, float[] stops, float[] values) {
        if (t <= stops[0]) return values[0];
        for (int i = 1; i < stops.length; i++) {
            if (t <= stops[i]) {
                float f = (t - stops[i - 1]) / (stops[i] - stops[i - 1]);
                return values[i - 1] + (values[i] - values[i - 1]) * f;
            }
        }
        return values[values.length - 1];
    }

    /**
     * Hero shading (Dec 13 2026, "pre-Dec 4 mix, fade starts higher"): the original left and bottom fades at their
     * pre-Dec 4 strength, kept only outside a clear box. The box runs from about a fifth of the way in to past the
     * right edge, between the top bar and just below the Continue watching row; the shadow fades in across its edge.
     * The art-colour glow sits on top as before. Sizes are for a 1920x1080 screen and scale with the image.
     */
    private static final float[] H_STOPS = {0f, 0.42f, 0.78f};
    private static final float[] H_ALPHA = {0.94f, 0.6f, 0.05f};
    private static final float[] V_STOPS = {0f, 0.22f, 0.55f, 0.8f, 1f};
    private static final float[] V_ALPHA = {0.5f, 0f, 0.5f, 0.97f, 1f};
    private static final float BOX_X0 = 400f, BOX_Y0 = 100f, BOX_Y1 = 880f, BOX_R = 320f;
    private static final float FADE_IN = 170f, FADE_OUT = 260f;
    private static final float BOTTOM_FROM = 0.34f, BOTTOM_TO = 0.86f;

    private static float smooth(float e0, float e1, float t) {
        float x = Math.max(0f, Math.min(1f, (t - e0) / (e1 - e0)));
        return x * x * (3f - 2f * x);
    }

    /** Shade opacity at (x, y) in an image of w x h. */
    static float heroAlpha(float x, float y, int w, int h) {
        float k = w / 1920f;
        float px = x / k, py = y * (1080f / h);
        // the original fades
        float orig = 1f - (1f - ramp(px / 1920f, H_STOPS, H_ALPHA)) * (1f - ramp(py / 1080f, V_STOPS, V_ALPHA));
        // where they are kept: outside the clear box, plus a band rising from the bottom
        float x0 = BOX_X0, y0 = BOX_Y0, y1 = BOX_Y1, r = BOX_R, x1 = 1920f + 600f;
        float cx = Math.max(x0 + r, Math.min(x1 - r, px));
        float cy = Math.max(y0 + r, Math.min(y1 - r, py));
        float qx = Math.abs(px - cx), qy = Math.abs(py - cy);
        float sd = (qx == 0f && qy == 0f)
                ? -Math.min(px - x0, Math.min(py - y0, y1 - py))
                : (float) Math.sqrt(qx * qx + qy * qy) - r;   // > 0 outside the clear box
        float keep = 1f - (1f - smooth(-FADE_IN, FADE_OUT, sd)) * (1f - smooth(BOTTOM_FROM, BOTTOM_TO, py / 1080f));
        return orig * keep;
    }

    private static final float[] G_STOPS = {0f, 0.55f, 1f};
    private static final float[] G_ALPHA = {0.16f, 0.05f, 0f};

    static Bitmap bake(int w, int h, int bg, Integer glow) {
        int[] px = new int[w * h];
        Random rnd = new Random(42);
        float cx = w * 0.18f, cy = h * 1.02f, radius = w * 0.62f;
        float br = Color.red(bg), bgG = Color.green(bg), bb = Color.blue(bg);
        float gr = glow == null ? 0 : Color.red(glow), gg = glow == null ? 0 : Color.green(glow), gb = glow == null ? 0 : Color.blue(glow);
        for (int y = 0; y < h; y++) {
            float dy = y - cy;
            for (int x = 0; x < w; x++) {
                float a = heroAlpha(x + 0.5f, y + 0.5f, w, h);
                float r = br, g = bgG, bl = bb;
                float outA = a;
                if (glow != null) {
                    float dx = x - cx;
                    float ga = ramp((float) Math.sqrt(dx * dx + dy * dy) / radius, G_STOPS, G_ALPHA);
                    // glow over the fade (source-over, premultiplied)
                    float na = ga + outA * (1f - ga);
                    if (na > 0) {
                        r = (gr * ga + r * outA * (1f - ga)) / na;
                        g = (gg * ga + g * outA * (1f - ga)) / na;
                        bl = (gb * ga + bl * outA * (1f - ga)) / na;
                    }
                    outA = na;
                }
                int A = Math.max(0, Math.min(255, (int) (outA * 255f + rnd.nextFloat() - 0.5f)));
                int R = Math.max(0, Math.min(255, (int) (r + rnd.nextFloat() - 0.5f)));
                int G = Math.max(0, Math.min(255, (int) (g + rnd.nextFloat() - 0.5f)));
                int B = Math.max(0, Math.min(255, (int) (bl + rnd.nextFloat() - 0.5f)));
                px[y * w + x] = (A << 24) | (R << 16) | (G << 8) | B;
            }
        }
        Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bm.setPixels(px, 0, w, 0, 0, w, h);
        return bm;
    }
}
