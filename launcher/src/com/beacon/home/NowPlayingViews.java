package com.beacon.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

/**
 * Now playing on Home, beside the beacon menu: the round cover, then a row of dot columns that rise with the
 * music (cyan to purple, 1 to 5 dots each), with the song and artist under it. The row is as wide as the
 * longer of those two lines.
 */
final class NowPlayingViews {
    private NowPlayingViews() {}

    static boolean noAnimations(Context c) {
        try { return android.provider.Settings.Global.getFloat(c.getContentResolver(), android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f; }
        catch (Throwable t) { return false; }
    }

    /** The song's cover as a circle. Selected: a white ring and a pause (or play) symbol over a dark veil. */
    static final class Cover extends View {
        private final Paint cover = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG),
                ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path tri = new Path();
        private Bitmap art;
        private boolean playing, selected;

        Cover(Context c) {
            super(c);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeCap(Paint.Cap.ROUND);
        }

        void bind(NowPlaying.Track t) {
            playing = t != null && t.playing;
            Bitmap b = t == null ? null : t.art;
            if (b != art) {
                art = b;
                cover.setShader(b == null ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            }
            invalidate();
        }

        void setSelectedLook(boolean s) { selected = s; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f, r = Math.min(w, h) / 2f;
            if (art != null) {
                Matrix m = new Matrix();
                float sc = 2 * r / Math.min(art.getWidth(), art.getHeight());
                m.setScale(sc, sc);
                m.postTranslate(cx - art.getWidth() * sc / 2f, cy - art.getHeight() * sc / 2f);
                cover.getShader().setLocalMatrix(m);
                c.drawCircle(cx, cy, r, cover);
            } else {
                fill.setColor(0xFF2A2D3A);
                c.drawCircle(cx, cy, r, fill);
                if (!selected) { // a simple note
                    fill.setColor(0xCCFFFFFF);
                    c.drawCircle(cx - r * 0.18f, cy + r * 0.28f, r * 0.16f, fill);
                    ring.setColor(0xCCFFFFFF);
                    ring.setStrokeWidth(r * 0.08f);
                    c.drawLine(cx - r * 0.04f, cy + r * 0.28f, cx - r * 0.04f, cy - r * 0.38f, ring);
                    c.drawLine(cx - r * 0.04f, cy - r * 0.38f, cx + r * 0.26f, cy - r * 0.26f, ring);
                }
            }
            if (!selected) return;
            fill.setColor(0x73000000);
            c.drawCircle(cx, cy, r, fill);
            ring.setColor(0xFFFFFFFF);
            ring.setStrokeWidth(V.dpf(1.5f));
            c.drawCircle(cx, cy, r - V.dpf(0.75f), ring);
            fill.setColor(0xFFFFFFFF);
            float s = r * 0.36f;
            if (playing) { // pause: two rounded bars
                float bw = s * 0.42f, gap = s * 0.38f, rr = bw * 0.35f;
                c.drawRoundRect(cx - gap / 2f - bw, cy - s, cx - gap / 2f, cy + s, rr, rr, fill);
                c.drawRoundRect(cx + gap / 2f, cy - s, cx + gap / 2f + bw, cy + s, rr, rr, fill);
            } else { // play
                tri.reset();
                tri.moveTo(cx - s * 0.7f, cy - s);
                tri.lineTo(cx + s, cy);
                tri.lineTo(cx - s * 0.7f, cy + s);
                tri.close();
                c.drawPath(tri, fill);
            }
        }
    }

    /** The dots: columns that rise from a baseline, left = bass, right = treble. Paused, one dot each. */
    static final class Dots extends View {
        static final int HEIGHT_DP = 15;
        private static final int MAX = 5;
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean still;
        private final long t0 = SystemClock.uptimeMillis();
        private NowPlaying source;
        private boolean playing;
        private float[] shown = new float[0];
        private long lastFrame;

        Dots(Context c) {
            super(c);
            still = noAnimations(c);
        }

        void bind(NowPlaying src, NowPlaying.Track t) {
            source = src;
            playing = t != null && t.playing;
            invalidate();
        }

        @Override protected void onMeasure(int wSpec, int hSpec) {
            // takes the width its column gives it (the longer of the two text lines), never asks for more
            setMeasuredDimension(MeasureSpec.getMode(wSpec) == MeasureSpec.EXACTLY ? MeasureSpec.getSize(wSpec) : 0, V.dp(HEIGHT_DP));
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), step = V.dpf(4.5f), rad = V.dpf(1.15f), gap = V.dpf(3.1f);
            int n = Math.max(2, (int) ((w - 2 * rad) / step) + 1);
            if (shown.length != n) shown = new float[n];
            long now = SystemClock.uptimeMillis();
            float[] real = source != null ? source.levels : null;
            float t = (now - t0) / 1000f;
            boolean moving = false;
            for (int i = 0; i < n; i++) {
                float p = i / (float) (n - 1);
                float target;
                if (!playing) target = 0f;
                else if (real != null) target = real[Math.min(NowPlaying.BANDS - 1, Math.round(p * (NowPlaying.BANDS - 1)))];
                else target = still ? 0.35f : fake(p, t);
                float s = shown[i];
                s += (target - s) * (target > s ? 0.65f : 0.35f);
                if (Math.abs(target - s) > 0.01f) moving = true;
                shown[i] = s;
                int col = mix(0xFF7FD6F5, 0xFFA472FF, p);
                int k = 1 + Math.round((MAX - 1) * s);
                float x = rad + i * step;
                for (int j = 0; j < k; j++) {
                    dot.setColor(col);
                    dot.setAlpha(Math.round(255 * (1f - j * 0.15f)));
                    c.drawCircle(x, h - rad - V.dpf(0.5f) - j * gap, rad, dot);
                }
            }
            if ((playing && !still) || moving) {
                long wait = Math.max(0, 33 - (now - lastFrame)); // about 30 frames a second, only while it moves
                lastFrame = now + wait;
                postInvalidateDelayed(wait);
            }
        }

        /** Made-up music when the real levels aren't available: a beat on the left, ripples across. */
        private static float fake(float x, float t) {
            float bass = (float) Math.pow(Math.max(0, Math.sin(t * 9.1)), 2) * (1 - x) * (1 - x);
            float v = 0.25f + 0.55f * bass + 0.18f * (float) Math.sin(x * 11 + t * 13)
                    + 0.14f * (float) Math.sin(x * 23 - t * 17) + 0.1f * (float) Math.sin(x * 5 + t * 7);
            return Math.max(0.06f, Math.min(1f, v));
        }
    }

    static int mix(int a, int b, float p) {
        int r = Math.round(((a >> 16) & 255) + (((b >> 16) & 255) - ((a >> 16) & 255)) * p);
        int g = Math.round(((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * p);
        int bl = Math.round((a & 255) + ((b & 255) - (a & 255)) * p);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }
}
