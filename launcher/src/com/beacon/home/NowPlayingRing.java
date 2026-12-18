package com.beacon.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

/**
 * Now playing on Home: the song's cover as a circle, inside a ring of dots that jump with the music.
 * Each of the 40 spokes holds 1 to 5 dots, fading outwards, coloured cyan to purple like the compass. The
 * left and right halves mirror each other: bass at the top, higher notes down both sides. With the
 * device's real levels ({@link NowPlaying#levels}) the dots follow the song; without them they move on
 * their own. Paused, every spoke settles to one dot.
 */
final class NowPlayingRing extends View {
    static final int COVER_DP = 46, SIZE_DP = 90;
    private static final int SPOKES = 40, MAX_DOTS = 5;

    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG), cover = new Paint(Paint.ANTI_ALIAS_FLAG),
            ring = new Paint(Paint.ANTI_ALIAS_FLAG), empty = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int[] colours = new int[SPOKES];
    private final float[] shown = new float[SPOKES];
    private NowPlaying source;
    private Bitmap art;
    private boolean playing;
    private long lastFrame, t0 = SystemClock.uptimeMillis();
    private final boolean still;

    NowPlayingRing(Context c) {
        super(c);
        setFocusable(true);
        setFocusableInTouchMode(true);
        ring.setStyle(Paint.Style.STROKE);
        empty.setColor(0xFF2A2D3A);
        for (int i = 0; i < SPOKES; i++) {
            double a = -Math.PI / 2 + i * 2 * Math.PI / SPOKES;
            float p = (float) ((Math.cos(a - Math.PI / 4) + 1) / 2); // top-left cyan, bottom-right purple
            colours[i] = mix(0xFF7FD6F5, 0xFFA472FF, p);
        }
        float scale = 1f;
        try { scale = android.provider.Settings.Global.getFloat(c.getContentResolver(), android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f); } catch (Throwable ignored) {}
        still = scale == 0f;
    }

    void bind(NowPlaying src, NowPlaying.Track t) {
        source = src;
        playing = t != null && t.playing;
        Bitmap b = t == null ? null : t.art;
        if (b != art) {
            art = b;
            cover.setShader(b == null ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        }
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f, r = V.dp(COVER_DP) / 2f;
        long now = SystemClock.uptimeMillis();
        float[] real = source != null ? source.levels : null;
        float t = (now - t0) / 1000f;
        boolean anyMoving = false;
        for (int i = 0; i < SPOKES; i++) {
            int k = Math.min(i, SPOKES - i); // mirrored: 0 at the top, SPOKES/2 at the bottom
            float target;
            if (!playing) target = 0f;
            else if (real != null) target = real[Math.min(NowPlaying.BANDS - 1, k * NowPlaying.BANDS / (SPOKES / 2 + 1))];
            else target = still ? 0.35f : fake(k / (float) (SPOKES / 2), t);
            float s = shown[i];
            s += (target - s) * (target > s ? 0.6f : 0.25f);
            if (Math.abs(target - s) > 0.01f) anyMoving = true;
            shown[i] = s;
        }
        // focus: a white ring round the cover and the accent outside it
        boolean f = isFocused();
        float dotR = V.dpf(1.2f), gap = V.dpf(3.75f), first = r + V.dpf(f ? 7f : 4.5f);
        for (int i = 0; i < SPOKES; i++) {
            double a = -Math.PI / 2 + i * 2 * Math.PI / SPOKES;
            float ca = (float) Math.cos(a), sa = (float) Math.sin(a);
            int n = 1 + Math.round((MAX_DOTS - 1) * shown[i]);
            for (int j = 0; j < n; j++) {
                float d = first + j * gap;
                dot.setColor(colours[i]);
                dot.setAlpha(Math.round(255 * (1f - j * 0.16f)));
                c.drawCircle(cx + ca * d, cy + sa * d, dotR, dot);
            }
        }
        if (art != null) {
            Matrix m = new Matrix();
            float sc = 2 * r / Math.min(art.getWidth(), art.getHeight());
            m.setScale(sc, sc);
            m.postTranslate(cx - art.getWidth() * sc / 2f, cy - art.getHeight() * sc / 2f);
            cover.getShader().setLocalMatrix(m);
            c.drawCircle(cx, cy, r, cover);
        } else {
            c.drawCircle(cx, cy, r, empty);
            // a simple note
            dot.setColor(0xCCFFFFFF);
            c.drawCircle(cx - r * 0.18f, cy + r * 0.28f, r * 0.16f, dot);
            ring.setColor(0xCCFFFFFF);
            ring.setStrokeWidth(r * 0.08f);
            c.drawLine(cx - r * 0.04f, cy + r * 0.28f, cx - r * 0.04f, cy - r * 0.38f, ring);
            c.drawLine(cx - r * 0.04f, cy - r * 0.38f, cx + r * 0.26f, cy - r * 0.26f, ring);
        }
        if (f) {
            ring.setStrokeWidth(V.dpf(2f));
            ring.setColor(0xFFFFFFFF);
            c.drawCircle(cx, cy, r + V.dpf(1f), ring);
            ring.setColor(V.accent());
            c.drawCircle(cx, cy, r + V.dpf(3f), ring);
        }
        if ((playing && !still) || anyMoving) {
            // about 30 frames a second, only while it moves
            long wait = Math.max(0, 33 - (now - lastFrame));
            lastFrame = now + wait;
            postInvalidateDelayed(wait);
        }
    }

    @Override protected void onFocusChanged(boolean gain, int dir, android.graphics.Rect prev) {
        super.onFocusChanged(gain, dir, prev);
        invalidate();
    }

    /** Made-up music for when the real levels aren't available: a beat at the top and ripples down the sides. */
    private static float fake(float x, float t) {
        float bass = (float) Math.pow(Math.max(0, Math.sin(t * 9.1)), 2) * (1 - x) * (1 - x);
        float v = 0.25f + 0.55f * bass + 0.18f * (float) Math.sin(x * 11 + t * 13)
                + 0.14f * (float) Math.sin(x * 23 - t * 17) + 0.1f * (float) Math.sin(x * 5 + t * 7);
        return Math.max(0.06f, Math.min(1f, v));
    }

    private static int mix(int a, int b, float p) {
        int r = Math.round(((a >> 16) & 255) + (((b >> 16) & 255) - ((a >> 16) & 255)) * p);
        int g = Math.round(((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * p);
        int bl = Math.round((a & 255) + ((b & 255) - (a & 255)) * p);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }
}
