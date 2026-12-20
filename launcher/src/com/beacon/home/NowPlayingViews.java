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

    /** The song's cover as a circle (or a rounded square, see {@link #setCorner}). Selected: a white ring and a pause (or play) symbol over a dark veil. */
    static final class Cover extends View {
        private final Paint cover = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG),
                ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path tri = new Path();
        private Bitmap art;
        private boolean playing, selected;
        private float corner = -1; // px; below 0 = a circle
        private final android.graphics.RectF box = new android.graphics.RectF();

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

        /** A square with this corner radius instead of a circle. */
        void setCorner(float px) { corner = px; invalidate(); }

        /** The circle or rounded square, inset by {@code in}. */
        private void shape(Canvas c, float in, Paint p) {
            float w = getWidth(), h = getHeight();
            if (corner < 0) { c.drawCircle(w / 2f, h / 2f, Math.min(w, h) / 2f - in, p); return; }
            float side = Math.min(w, h);
            box.set((w - side) / 2f + in, (h - side) / 2f + in, (w + side) / 2f - in, (h + side) / 2f - in);
            float rr = Math.max(0, corner - in);
            c.drawRoundRect(box, rr, rr, p);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f, r = Math.min(w, h) / 2f;
            if (art != null) {
                Matrix m = new Matrix();
                float sc = 2 * r / Math.min(art.getWidth(), art.getHeight());
                m.setScale(sc, sc);
                m.postTranslate(cx - art.getWidth() * sc / 2f, cy - art.getHeight() * sc / 2f);
                cover.getShader().setLocalMatrix(m);
                shape(c, 0, cover);
            } else {
                fill.setColor(0xFF2A2D3A);
                shape(c, 0, fill);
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
            shape(c, 0, fill);
            ring.setColor(0xFFFFFFFF);
            ring.setStrokeWidth(V.dpf(1.5f));
            shape(c, V.dpf(0.75f), ring);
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
        /** 1 on Home; bigger in the screensaver. */
        private final float sc;

        Dots(Context c) { this(c, 1f); }

        Dots(Context c, float scale) {
            super(c);
            sc = scale;
            still = noAnimations(c);
        }

        void bind(NowPlaying src, NowPlaying.Track t) {
            source = src;
            playing = t != null && t.playing;
            invalidate();
        }

        @Override protected void onMeasure(int wSpec, int hSpec) {
            // takes the width its column gives it (the longer of the two text lines), never asks for more
            setMeasuredDimension(MeasureSpec.getMode(wSpec) == MeasureSpec.EXACTLY ? MeasureSpec.getSize(wSpec) : 0, V.dp(HEIGHT_DP * sc));
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), step = V.dpf(4.5f * sc), rad = V.dpf(1.15f * sc), gap = V.dpf(3.1f * sc);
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
                s += (target - s) * (target > s ? 0.7f : 0.45f);
                if (Math.abs(target - s) > 0.01f) moving = true;
                shown[i] = s;
                int col = mix(0xFF7FD6F5, 0xFFA472FF, p);
                int k = 1 + Math.round((MAX - 1) * s);
                float x = rad + i * step;
                for (int j = 0; j < k; j++) {
                    dot.setColor(col);
                    dot.setAlpha(Math.round(255 * (1f - j * 0.15f)));
                    c.drawCircle(x, h - rad - V.dpf(0.5f * sc) - j * gap, rad, dot);
                }
            }
            if ((playing && !still) || moving) {
                long wait = Math.max(0, 33 - (now - lastFrame)); // about 30 frames a second, only while it moves
                lastFrame = now + wait;
                postInvalidateDelayed(wait);
            }
        }

        /** Made-up music when the real levels aren't available: a beat on the left, ripples across. */
        static float fake(float x, float t) {
            float bass = (float) Math.pow(Math.max(0, Math.sin(t * 9.1)), 2) * (1 - x) * (1 - x);
            float v = 0.25f + 0.55f * bass + 0.18f * (float) Math.sin(x * 11 + t * 13)
                    + 0.14f * (float) Math.sin(x * 23 - t * 17) + 0.1f * (float) Math.sin(x * 5 + t * 7);
            return Math.max(0.06f, Math.min(1f, v));
        }
    }

    /**
     * The screensaver's background while music plays: the cover's colours, softly blurred, with five lights in
     * those colours that flow around like a lava lamp. The music sets how fast each one drifts (bass, low mids,
     * mids, upper mids, treble) and lifts its glow a little, so it moves with the song without pulsing.
     * Cheap on purpose: the blur is worked out once per song on a 64x36 copy, the lights are five gradient circles
     * (new colour each frame), about 30 frames a second only while it plays. Animations off: still.
     */
    static final class Glow extends View {
        private static final int N = 5;
        private static final float[][] SPOT = {{0.22f, 0.32f}, {0.76f, 0.28f}, {0.52f, 0.78f}, {0.90f, 0.72f}, {0.40f, 0.50f}};
        private static final int[][] BAND = {{0, 3}, {4, 7}, {8, 11}, {12, 15}, {16, 20}};
        private static final float[] STOPS = {0f, 0.2f, 0.4f, 0.6f, 0.8f, 1f};
        private static final float[] FALL = {1f, 0.82f, 0.52f, 0.24f, 0.07f, 0f}; // roughly a bell curve: no edge
        private static final int BW = 64, BH = 36;
        private final Paint bgPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        private final float[] hsv = new float[3];
        private final int[] cols = new int[STOPS.length];
        private final Paint[] light = new Paint[N];
        private final float[] shown = new float[N], phase = new float[N];
        private final android.graphics.Rect src = new android.graphics.Rect(0, 0, BW, BH);
        private final android.graphics.RectF dst = new android.graphics.RectF();
        private final boolean still;
        private Bitmap blur, art;
        private int[] colours;
        private NowPlaying source;
        private boolean playing;
        private long lastFrame, lastTick;

        Glow(Context c) {
            super(c);
            still = noAnimations(c);
            // the blurred cover is only the backdrop: dimmed so the moving lights carry the colour
            bgPaint.setColorFilter(new android.graphics.LightingColorFilter(0x5A5A5A, 0));
            for (int i = 0; i < N; i++) {
                light[i] = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
                phase[i] = i * 1.9f;
            }
        }

        void bind(NowPlaying src, NowPlaying.Track t) {
            source = src;
            playing = t != null && t.playing;
            Bitmap a = t != null ? t.art : null;
            if (a != art) {
                art = a;
                blur = null;
                colours = null;
                if (a != null) try {
                    Bitmap small = Bitmap.createScaledBitmap(a, BW, BH, true);
                    int[] px = new int[BW * BH];
                    small.getPixels(px, 0, BW, 0, 0, BW, BH);
                    for (int k = 0; k < 3; k++) { boxBlur(px, BW, BH, 5, true); boxBlur(px, BW, BH, 5, false); }
                    blur = Bitmap.createBitmap(px, BW, BH, Bitmap.Config.ARGB_8888);
                    colours = pickColours(small);
                } catch (Throwable ignored) {}
            }
            invalidate();
        }

        /** One pass of a box blur along rows or columns; three of each come close to a gaussian. */
        private static void boxBlur(int[] px, int w, int h, int r, boolean rows) {
            int len = rows ? w : h, lines = rows ? h : w;
            int[] rr = new int[len], gg = new int[len], bb = new int[len];
            for (int l = 0; l < lines; l++) {
                for (int i = 0; i < len; i++) {
                    int p = px[rows ? l * w + i : i * w + l];
                    rr[i] = (p >> 16) & 255; gg[i] = (p >> 8) & 255; bb[i] = p & 255;
                }
                int sr = 0, sg = 0, sb = 0, n = 2 * r + 1;
                for (int i = -r; i <= r; i++) { int j = Math.max(0, Math.min(len - 1, i)); sr += rr[j]; sg += gg[j]; sb += bb[j]; }
                for (int i = 0; i < len; i++) {
                    px[rows ? l * w + i : i * w + l] = 0xFF000000 | ((sr / n) << 16) | ((sg / n) << 8) | (sb / n);
                    int out = Math.max(0, i - r), in = Math.min(len - 1, i + r + 1);
                    sr += rr[in] - rr[out]; sg += gg[in] - gg[out]; sb += bb[in] - bb[out];
                }
            }
        }

        /** Average colours of five parts of the cover, made brighter and richer so they glow. */
        private static int[] pickColours(Bitmap b) {
            int[] out = new int[N];
            int w = b.getWidth(), h = b.getHeight();
            float[][] q = {{0, 0, .5f, .5f}, {.5f, 0, 1, .5f}, {0, .5f, .5f, 1}, {.5f, .5f, 1, 1}, {.25f, .25f, .75f, .75f}};
            for (int i = 0; i < N; i++) {
                long r = 0, g = 0, bl = 0;
                int n = 0;
                for (int y = (int) (q[i][1] * h); y < (int) (q[i][3] * h); y++)
                    for (int x = (int) (q[i][0] * w); x < (int) (q[i][2] * w); x++) {
                        int p = b.getPixel(x, y);
                        r += (p >> 16) & 255; g += (p >> 8) & 255; bl += p & 255; n++;
                    }
                int col = n == 0 ? 0xFF7FD6F5 : 0xFF000000 | ((int) (r / n) << 16) | ((int) (g / n) << 8) | (int) (bl / n);
                float[] hsv = new float[3];
                android.graphics.Color.colorToHSV(col, hsv);
                // spread the hues so the lights differ even on a one-colour cover
                hsv[0] = (hsv[0] + (i - 2) * 28f + 360f) % 360f;
                hsv[1] = Math.max(0.55f, Math.min(1f, hsv[1] * 1.5f + 0.1f));
                hsv[2] = Math.max(0.8f, Math.min(1f, hsv[2] * 1.5f));
                out[i] = android.graphics.Color.HSVToColor(hsv);
            }
            return out;
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (blur != null) {
                dst.set(-w * 0.08f, -h * 0.08f, w * 1.08f, h * 1.08f);
                c.drawBitmap(blur, src, dst, bgPaint);
            }
            if (colours == null) return;
            float r0 = Math.max(w, h) * 0.42f;
            long now = SystemClock.uptimeMillis();
            float dt = lastTick == 0 ? 0 : Math.min(0.1f, (now - lastTick) / 1000f);
            lastTick = now;
            float[] real = source != null ? source.levels : null;
            boolean moving = false;
            for (int i = 0; i < N; i++) {
                float target;
                if (!playing) target = 0f;
                else if (still) target = 0.4f;
                else if (real != null) {
                    float sum = 0;
                    for (int b = BAND[i][0]; b <= BAND[i][1]; b++) sum += real[Math.min(NowPlaying.BANDS - 1, b)];
                    target = sum / (BAND[i][1] - BAND[i][0] + 1);
                } else target = 0.35f + 0.25f * (float) Math.sin(now / 1700.0 + i * 1.3);
                float s = shown[i];
                s += (target - s) * (target > s ? 0.2f : 0.08f); // quick to rise, eases back: lively, no flicker
                if (Math.abs(target - s) > 0.005f) moving = true;
                shown[i] = s;
                if (playing && !still) phase[i] += dt * (0.35f + 3.2f * s); // louder = flows much faster
                float p = phase[i];
                // each light wanders a wide loop of its own (two waves per axis), so the shapes keep melting together
                float x = SPOT[i][0] + 0.28f * (float) Math.sin(p * 0.7f + i) + 0.1f * (float) Math.sin(p * 1.9f + 2 * i);
                float y = SPOT[i][1] + 0.24f * (float) Math.cos(p * 0.6f + 2 * i) + 0.08f * (float) Math.cos(p * 1.7f + i);
                float scale = 0.6f + 0.75f * s + 0.12f * (float) Math.sin(p * 0.5f + i);
                // the colour itself drifts too: hue swings up to about 50 degrees, faster with the music
                android.graphics.Color.colorToHSV(colours[i], hsv);
                hsv[0] = (hsv[0] + 50f * (float) Math.sin(p * 0.45f + i * 1.3f) + 360f) % 360f;
                int col = android.graphics.Color.HSVToColor(hsv) & 0x00FFFFFF;
                float alpha = Math.min(1f, 0.3f + 0.75f * s);
                for (int k = 0; k < cols.length; k++) cols[k] = (Math.round(255 * FALL[k] * alpha) << 24) | col;
                light[i].setShader(new android.graphics.RadialGradient(0, 0, r0, cols, STOPS, Shader.TileMode.CLAMP));
                c.save();
                c.translate(x * w, y * h);
                c.scale(scale * 1.3f, scale); // a little wider than tall: softer, less like circles
                c.drawCircle(0, 0, r0, light[i]);
                c.restore();
            }
            if ((playing && !still) || moving) {
                long wait = Math.max(0, 33 - (now - lastFrame));
                lastFrame = now + wait;
                postInvalidateDelayed(wait);
            } else lastTick = 0;
        }
    }

    /**
     * The screensaver's music controls: previous, play/pause and next in one frosted glass capsule.
     * The selected button is a white pill that slides from button to button: its front edge leaves first
     * and its back edge follows a beat later, so it stretches a little on the way. Glyphs under it turn dark.
     */
    static final class Capsule extends View {
        static final int PREV = 0, PLAY = 1, NEXT = 2;
        static final int W_DP = 202, H_DP = 72;
        private static final float PAD = 7, SLOT = 58, GAP = 7, SLIDE_MS = 320, LAG = 0.28f;
        private final Paint glass = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG),
                sel = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG),
                glyph = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF r = new android.graphics.RectF();
        private final android.graphics.RectF ring2 = new android.graphics.RectF();
        private final Path tri = new Path(), clip = new Path();
        private final android.view.animation.Interpolator ease = new android.view.animation.PathInterpolator(.3f, .7f, .2f, 1f);
        private android.animation.ValueAnimator slide;
        private int focus = PLAY, from = PLAY;
        private float progress = 1f, press = 1f;
        private boolean playing;

        Capsule(Context c) {
            super(c);
            glass.setColor(0x24FFFFFF);
            edge.setColor(0x38FFFFFF);
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(V.dpf(0.75f));
            sel.setColor(0xFFFFFFFF);
            ring.setColor(0x8C7FD6F5);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(V.dpf(2));
        }

        int focus() { return focus; }

        void setPlaying(boolean p) { if (p != playing) { playing = p; invalidate(); } }

        /** Selects a button; slides there unless {@code animate} is false (or animations are off). */
        void setFocus(int to, boolean animate) {
            to = Math.max(PREV, Math.min(NEXT, to));
            if (to == focus) return;
            if (slide != null) slide.cancel();
            from = focus;
            focus = to;
            if (!animate || noAnimations(getContext())) { from = to; progress = 1f; invalidate(); return; }
            progress = 0f;
            slide = android.animation.ValueAnimator.ofFloat(0f, 1f);
            slide.setDuration((long) (SLIDE_MS / (1 - LAG)));
            slide.setInterpolator(new android.view.animation.LinearInterpolator());
            slide.addUpdateListener(a -> { progress = (float) a.getAnimatedValue(); invalidate(); });
            slide.start();
        }

        /** A quick squeeze of the selected pill when OK is pressed. */
        void press() {
            if (noAnimations(getContext())) return;
            android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(0.92f, 1f);
            a.setDuration(180);
            a.addUpdateListener(v -> { press = (float) v.getAnimatedValue(); invalidate(); });
            a.start();
        }

        @Override protected void onMeasure(int wSpec, int hSpec) { setMeasuredDimension(V.dp(W_DP), V.dp(H_DP)); }

        private float slotLeft(int i) { return V.dpf(PAD + i * (SLOT + GAP)); }

        private float eased(float x) { return ease.getInterpolation(Math.max(0f, Math.min(1f, x))); }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), z = V.dpf(SLOT), top = (h - z) / 2f;
            r.set(0, 0, w, h);
            c.drawRoundRect(r, h / 2f, h / 2f, glass);
            r.inset(V.dpf(0.4f), V.dpf(0.4f));
            c.drawRoundRect(r, h / 2f, h / 2f, edge);
            for (int i = 0; i < 3; i++) drawGlyph(c, i, slotLeft(i) + z / 2f, h / 2f, 0xFFFFFFFF);

            // the pill: leading edge runs ahead, trailing edge follows LAG later
            float a = slotLeft(from), b = slotLeft(focus);
            float lead = a + (b - a) * eased(progress / (1 - LAG)), trail = a + (b - a) * eased((progress - LAG) / (1 - LAG));
            float left = Math.min(lead, trail), right = Math.max(lead, trail) + z;
            float cx = (left + right) / 2f, cy = h / 2f, hw = (right - left) / 2f * press, hh = z / 2f * press;
            r.set(cx - hw, cy - hh, cx + hw, cy + hh);
            c.drawRoundRect(r, hh, hh, sel);
            android.graphics.RectF ringR = ring2;
            ringR.set(r);
            ringR.inset(-V.dpf(1), -V.dpf(1));
            c.drawRoundRect(ringR, hh + V.dpf(1), hh + V.dpf(1), ring);
            clip.reset();
            clip.addRoundRect(r, hh, hh, Path.Direction.CW);
            c.save();
            c.clipPath(clip);
            for (int i = 0; i < 3; i++) drawGlyph(c, i, slotLeft(i) + z / 2f, cy, 0xFF15171F);
            c.restore();
        }

        private void drawGlyph(Canvas c, int kind, float cx, float cy, int colour) {
            glyph.setColor(colour);
            float s = V.dpf(8.5f);
            if (kind == PLAY && playing) { // pause: two rounded bars
                float bw = s * 0.42f, gap = s * 0.4f, rr = bw * 0.35f;
                c.drawRoundRect(cx - gap / 2f - bw, cy - s, cx - gap / 2f, cy + s, rr, rr, glyph);
                c.drawRoundRect(cx + gap / 2f, cy - s, cx + gap / 2f + bw, cy + s, rr, rr, glyph);
                return;
            }
            if (kind == PLAY) { triangle(c, cx + s * 0.12f, cy, s, 1); return; }
            float dir = kind == NEXT ? 1 : -1, bw = s * 0.22f;
            triangle(c, cx - dir * s * 0.12f, cy, s * 0.85f, dir);
            float bx = cx + dir * s * 0.7f;
            c.drawRoundRect(Math.min(bx, bx + dir * bw), cy - s * 0.85f, Math.max(bx, bx + dir * bw), cy + s * 0.85f, bw * 0.4f, bw * 0.4f, glyph);
        }

        /** A triangle pointing right (dir 1) or left (-1), centred on cx. */
        private void triangle(Canvas c, float cx, float cy, float s, float dir) {
            tri.reset();
            tri.moveTo(cx - dir * s * 0.8f, cy - s);
            tri.lineTo(cx + dir * s * 0.8f, cy);
            tri.lineTo(cx - dir * s * 0.8f, cy + s);
            tri.close();
            c.drawPath(tri, glyph);
        }
    }

    /**
     * The song's progress under the title in the screensaver: a thin bar, cyan to purple like the dots.
     * With the music controls up it also shows a knob, the time played (left) and the time left (right).
     * Hidden when the app doesn't say how long the song is.
     */
    static final class Progress extends View {
        static final int HEIGHT_DP = 34;
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG),
                knob = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF r = new android.graphics.RectF();
        private NowPlaying source;
        private long duration;
        private boolean detail, playing;
        private float shaderW = -1;

        Progress(Context c) {
            super(c);
            track.setColor(0x2EFFFFFF);
            knob.setColor(0xFFFFFFFF);
            knob.setShadowLayer(V.dpf(5), 0, 0, 0xCC7FD6F5);
            setLayerType(LAYER_TYPE_SOFTWARE, null); // the knob's glow
            text.setTypeface(V.font(c, 600));
            text.setTextSize(V.dpf(13));
            text.setColor(0xD9F2F5F8);
            text.setFontFeatureSettings("tnum");
        }

        void bind(NowPlaying src, NowPlaying.Track t) {
            source = src;
            duration = t == null ? 0 : t.duration;
            playing = t != null && t.playing;
            setVisibility(duration > 0 ? VISIBLE : INVISIBLE);
            invalidate();
        }

        /** Knob and times on (while the music controls are up) or off. */
        void setDetail(boolean d) { detail = d; invalidate(); }

        @Override protected void onMeasure(int wSpec, int hSpec) {
            setMeasuredDimension(MeasureSpec.getMode(wSpec) == MeasureSpec.EXACTLY ? MeasureSpec.getSize(wSpec) : 0, V.dp(HEIGHT_DP));
        }

        @Override protected void onDraw(Canvas c) {
            if (duration <= 0 || source == null) return;
            long pos = source.position();
            if (pos < 0) return;
            pos = Math.min(pos, duration);
            float w = getWidth(), pad = V.dpf(5), y = V.dpf(10), bh = V.dpf(3);
            if (shaderW != w) {
                shaderW = w;
                fill.setShader(new android.graphics.LinearGradient(pad, 0, w - pad, 0, 0xFF7FD6F5, 0xFFA472FF, Shader.TileMode.CLAMP));
            }
            float x0 = pad, x1 = w - pad, px = x0 + (x1 - x0) * pos / (float) duration;
            r.set(x0, y - bh / 2, x1, y + bh / 2);
            c.drawRoundRect(r, bh / 2, bh / 2, track);
            r.set(x0, y - bh / 2, Math.max(x0 + bh, px), y + bh / 2);
            c.drawRoundRect(r, bh / 2, bh / 2, fill);
            if (detail) {
                c.drawCircle(px, y, V.dpf(4.5f), knob);
                float ty = y + V.dpf(22);
                text.setTextAlign(Paint.Align.LEFT);
                c.drawText(clock(pos), x0, ty, text);
                text.setTextAlign(Paint.Align.RIGHT);
                c.drawText("-" + clock(duration - pos), x1, ty, text);
            }
            if (playing) postInvalidateDelayed(detail ? 250 : 1000);
        }

        private static String clock(long ms) {
            long s = ms / 1000;
            return s >= 3600 ? String.format(java.util.Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                    : String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60);
        }
    }

    static int mix(int a, int b, float p) {
        int r = Math.round(((a >> 16) & 255) + (((b >> 16) & 255) - ((a >> 16) & 255)) * p);
        int g = Math.round(((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * p);
        int bl = Math.round((a & 255) + ((b & 255) - (a & 255)) * p);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }
}
