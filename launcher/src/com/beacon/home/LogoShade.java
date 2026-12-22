package com.beacon.home;

import android.graphics.Bitmap;

/**
 * Keeps white title logos readable. Painting a logo one flat white leaves only its outline, which is fine for plain
 * lettering but turns letters sitting on a solid block (X-Men '97) into a white blob. For those, the logo's own light
 * and dark is moved into its transparency: the letters stay solid and what's behind them turns see-through, so one flat
 * colour over the top, white or dark, still shows the letters.
 */
final class LogoShade {
    private LogoShade() {}

    /** Logos are measured at about the size they're shown, so fine texture that can't be seen doesn't count. */
    private static final int BOX_W = 440, BOX_H = 68;
    /** Brightness step between neighbouring pixels that counts as an edge. */
    private static final int STEP = 60;
    /** Edges hidden by flat white, compared with the length of the outline, from which a logo counts as a blob. */
    private static final float HIDDEN = 0.8f;
    /** How much lighter the rim must be than the rest for the letters to count as the dark part. */
    private static final int RIM = 12;
    /** How solid the parts behind the letters stay. */
    private static final float FLOOR = 0.18f;

    /** The logo itself when it reads well in flat white, or a shaded copy when it would turn into a blob. */
    static Bitmap apply(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        float k = Math.min(1f, Math.min(BOX_W / (float) w, BOX_H / (float) h));
        int sw = Math.max(1, Math.round(w * k)), sh = Math.max(1, Math.round(h * k));
        Bitmap s = Bitmap.createScaledBitmap(b, sw, sh, true);
        int[] px = new int[sw * sh];
        s.getPixels(px, 0, sw, 0, 0, sw, sh);
        if (s != b) s.recycle();
        if (hidden(px, sw, sh) < HIDDEN) return b;
        boolean dark = darkLetters(px, sw, sh);
        px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        shade(px, dark);
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    }

    /** Brightness edges inside the logo, as a share of its outline. */
    static float hidden(int[] px, int w, int h) {
        int inner = 0, outline = 0;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int p = px[y * w + x];
            for (int d = 0; d < 2; d++) {
                if (d == 0 ? x + 1 >= w : y + 1 >= h) continue;
                int q = px[d == 0 ? y * w + x + 1 : (y + 1) * w + x];
                boolean a = solid(p), b = solid(q);
                if (a != b) outline++;
                else if (a && Math.abs(luma(p) - luma(q)) > STEP) inner++;
            }
        }
        return inner / (float) Math.max(1, outline);
    }

    /** Whether the letters are darker than what's around them: the logo's rim, which belongs to the block, is lighter. */
    static boolean darkLetters(int[] px, int w, int h) {
        long rim = 0, rest = 0;
        int rims = 0, rests = 0;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int p = px[y * w + x];
            if (!solid(p)) continue;
            boolean edge = x < 2 || y < 2 || x >= w - 2 || y >= h - 2 || !solid(px[y * w + x - 2]) || !solid(px[y * w + x + 2])
                    || !solid(px[(y - 2) * w + x]) || !solid(px[(y + 2) * w + x]);
            if (edge) { rim += luma(p); rims++; } else { rest += luma(p); rests++; }
        }
        return rims > 0 && rests > 0 && rim / rims > rest / rests + RIM;
    }

    /** Moves the logo's brightness into its transparency, stretched so the letters are fully solid. */
    static void shade(int[] px, boolean darkLetters) {
        int[] count = new int[256];
        int n = 0;
        for (int p : px) if (solid(p)) { count[luma(p)]++; n++; }
        if (n == 0) return;
        int lo = level(count, n / 10), hi = level(count, n - 1 - n / 10);
        if (hi <= lo) return;
        for (int i = 0; i < px.length; i++) {
            float t = Math.max(0f, Math.min(1f, (luma(px[i]) - lo) / (float) (hi - lo)));
            if (darkLetters) t = 1 - t;
            t = t * t * (3 - 2 * t);
            px[i] = (Math.round((px[i] >>> 24) * (FLOOR + (1 - FLOOR) * t)) << 24) | 0xFFFFFF;
        }
    }

    /** The brightness of the nth darkest pixel. */
    private static int level(int[] count, int nth) {
        int seen = 0;
        for (int v = 0; v < 256; v++) { seen += count[v]; if (seen > nth) return v; }
        return 255;
    }

    private static boolean solid(int p) { return (p >>> 24) > 204; }

    private static int luma(int p) { return (299 * ((p >> 16) & 255) + 587 * ((p >> 8) & 255) + 114 * (p & 255)) / 1000; }
}
