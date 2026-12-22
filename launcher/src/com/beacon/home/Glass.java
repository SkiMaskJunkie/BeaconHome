package com.beacon.home;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewParent;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * The blur behind Home's pills, docks and buttons. The TV chips beacon runs on have no cheap live blur, so nothing is
 * blurred while drawing: each backdrop is shrunk to a tiny picture and blurred once, off the main thread, and every
 * surface paints the piece of it that sits behind itself, under its own fill. To the GPU that's one small picture per
 * pill. With no backdrop up, surfaces look as they do without blur.
 * Used by the HeroWall that has it switched on (Home's); surfaces in dialogs and other screens never blur.
 */
final class Glass {
    /** The blurred copy covers the whole screen at this size; 10 screen pixels to one on a 1080p TV. */
    static final int BW = 192, BH = 108;

    /** The one on screen (Home's), or null. */
    private static Glass current;

    private final View wall;
    private final Canvas canvas = new Canvas();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint shadePaint = new Paint();
    private final Matrix m = new Matrix();
    private Bitmap shade;            // Home's dark fades, at this size
    private Bitmap shown, spare;     // swapped on every update, so a picture being drawn is never written to
    private final List<Backing> backings = new ArrayList<>();
    private final float[] at = new float[3], wallAt = new float[3];

    Glass(View wall) {
        this.wall = wall;
        shadePaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP));
    }

    void attach() {
        current = this;
        wall.getViewTreeObserver().addOnPreDrawListener(follow);
    }

    void detach() {
        wall.getViewTreeObserver().removeOnPreDrawListener(follow);
        if (current == this) current = null;
        backings.clear();
    }

    /** Before each frame: a surface that moved (its row scrolled, it grew with focus) paints its new piece. */
    private final android.view.ViewTreeObserver.OnPreDrawListener follow = () -> {
        if (shown == null) return true;
        Iterator<Backing> it = backings.iterator();
        while (it.hasNext()) {
            Backing b = it.next();
            View v = b.host();
            if (v == null || !v.isAttachedToWindow()) { it.remove(); b.listed = false; continue; }
            locate(v, at);
            if (at[0] != b.x || at[1] != b.y || at[2] != b.scale) v.invalidate();
        }
        return true;
    };

    // ------------------------------------------------------------------ the blurred picture

    /** A small blurred copy of a backdrop, cropped to the screen's shape like the backdrop itself. Not on the main thread. */
    static Bitmap blur(Bitmap src) {
        try {
            Bitmap half = fill(src, BW * 2, BH * 2);
            Bitmap small = fill(half, BW, BH);
            half.recycle();
            int[] px = new int[BW * BH], tmp = new int[BW * BH];
            small.getPixels(px, 0, BW, 0, 0, BW, BH);
            // three passes come close to a Gaussian of about 28 screen pixels on a 1080p TV
            boxBlur(px, tmp, BW, BH, 3);
            boxBlur(px, tmp, BW, BH, 2);
            boxBlur(px, tmp, BW, BH, 2);
            small.setPixels(px, 0, BW, 0, 0, BW, BH);
            return small;
        } catch (Throwable t) {
            return null;   // no blur for this picture
        }
    }

    private static Bitmap fill(Bitmap src, int w, int h) {
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        float s = Math.max(w / (float) src.getWidth(), h / (float) src.getHeight());
        Matrix m = new Matrix();
        m.setScale(s, s);
        m.postTranslate((w - src.getWidth() * s) / 2f, (h - src.getHeight() * s) / 2f);
        new Canvas(out).drawBitmap(src, m, new Paint(Paint.FILTER_BITMAP_FLAG));
        return out;
    }

    /** Starts the next picture; layers go on with {@link #layer} and {@link #end} puts it on screen. */
    void begin() {
        if (spare == null) spare = Bitmap.createBitmap(BW, BH, Bitmap.Config.ARGB_8888);
        canvas.setBitmap(spare);
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
    }

    /** One blurred backdrop, moved and faded exactly like the full-size view showing it. */
    void layer(Bitmap blurred, View full) {
        float k = BW / (float) Math.max(1, wall.getWidth());
        m.setScale(full.getScaleX(), full.getScaleY(), full.getPivotX() * k, full.getPivotY() * k);
        m.postTranslate(full.getTranslationX() * k, full.getTranslationY() * k);
        paint.setAlpha(Math.round(255 * full.getAlpha()));
        canvas.drawBitmap(blurred, m, paint);
    }

    void end() {
        if (shade == null) shade = bakeShade();
        canvas.drawBitmap(shade, 0, 0, shadePaint);
        Bitmap next = spare;
        spare = shown;
        shown = next;
        for (Backing b : backings) {
            View v = b.host();
            // scrolled out of sight: it repaints when it moves back in
            if (v != null && b.x < wall.getWidth() && b.x + v.getWidth() * b.scale > 0) v.invalidate();
        }
    }

    /** Back to surfaces without blur. */
    void clear() {
        shown = null;
        for (Backing b : backings) { View v = b.host(); if (v != null) v.invalidate(); }
    }

    private static Bitmap bakeShade() {
        int[] px = new int[BW * BH];
        for (int y = 0; y < BH; y++) for (int x = 0; x < BW; x++)
            px[y * BW + x] = Math.round(255 * Shade.heroAlpha(x + 0.5f, y + 0.5f, BW, BH)) << 24;
        return Bitmap.createBitmap(px, BW, BH, Bitmap.Config.ARGB_8888);
    }

    /** Separable box blur on opaque ARGB pixels, in place. */
    private static void boxBlur(int[] p, int[] t, int w, int h, int r) {
        for (int y = 0; y < h; y++) blurLine(p, y * w, 1, w, t, r);
        for (int x = 0; x < w; x++) blurLine(p, x, w, h, t, r);
    }

    private static void blurLine(int[] p, int off, int step, int n, int[] t, int r) {
        int div = r * 2 + 1, rr = 0, rg = 0, rb = 0;
        for (int i = 0; i < n; i++) t[i] = p[off + i * step];
        for (int i = -r; i <= r; i++) {
            int c = t[Math.min(n - 1, Math.max(0, i))];
            rr += (c >> 16) & 255; rg += (c >> 8) & 255; rb += c & 255;
        }
        for (int i = 0; i < n; i++) {
            p[off + i * step] = 0xFF000000 | ((rr / div) << 16) | ((rg / div) << 8) | (rb / div);
            int in = t[Math.min(n - 1, i + r + 1)], out = t[Math.max(0, i - r)];
            rr += ((in >> 16) & 255) - ((out >> 16) & 255);
            rg += ((in >> 8) & 255) - ((out >> 8) & 255);
            rb += (in & 255) - (out & 255);
        }
    }

    // ------------------------------------------------------------------ surfaces

    /** Where a view's top left corner is in its window, and how much it's scaled (its own scale and its parents'). */
    private static void locate(View v, float[] out) {
        float x = 0, y = 0, s = 1;
        while (true) {
            float sx = v.getScaleX();
            x = (x - v.getPivotX()) * sx + v.getPivotX() + v.getLeft() + v.getTranslationX();
            y = (y - v.getPivotY()) * v.getScaleY() + v.getPivotY() + v.getTop() + v.getTranslationY();
            s *= sx;
            ViewParent p = v.getParent();
            if (!(p instanceof View)) break;
            v = (View) p;
            x -= v.getScrollX();
            y -= v.getScrollY();
        }
        out[0] = x; out[1] = y; out[2] = s;
    }

    /** The blurred piece behind one drawable that is a view's background. */
    static final class Backing {
        private final Drawable owner;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Matrix place = new Matrix();
        private Bitmap of;
        private BitmapShader shader;
        private float x, y, scale;
        private boolean listed;
        private Glass in;

        Backing(Drawable owner) { this.owner = owner; }

        private View host() {
            Object c = owner.getCallback();
            return c instanceof View ? (View) c : null;
        }

        void draw(Canvas c, RectF r, float radius) {
            Glass g = current;
            View v = host();
            if (g == null || v == null || v.getRootView() != g.wall.getRootView()) return;
            if (!listed || in != g) { g.backings.add(this); listed = true; in = g; }
            locate(v, g.at);
            x = g.at[0]; y = g.at[1]; scale = g.at[2];
            if (g.shown == null || scale <= 0) return;
            if (of != g.shown) {
                of = g.shown;
                shader = new BitmapShader(of, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            }
            locate(g.wall, g.wallAt);
            place.setScale(g.wall.getWidth() / (float) BW, g.wall.getHeight() / (float) BH);
            place.postTranslate(g.wallAt[0] - x, g.wallAt[1] - y);
            place.postScale(1f / scale, 1f / scale);
            shader.setLocalMatrix(place);
            p.setShader(shader);
            c.drawRoundRect(r, radius, radius, p);
        }
    }

    /** A see-through surface with the blur under its fill. */
    static final class Surface extends GradientDrawable {
        private final Backing back = new Backing(this);
        private final RectF r = new RectF();
        private final float radius;

        Surface(float radius) { this.radius = radius; setCornerRadius(radius); }

        @Override public void draw(Canvas c) {
            r.set(getBounds());
            back.draw(c, r, Math.min(radius, Math.min(r.width(), r.height()) / 2f));
            super.draw(c);
        }
    }
}
