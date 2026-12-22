package com.beacon.home;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

/** Full-screen artwork that slowly drifts (Ken Burns) and cross-fades between titles. */
final class HeroWall extends FrameLayout {
    private final ImageView[] iv = new ImageView[2];
    private final ObjectAnimator[] drift = new ObjectAnimator[2];
    private int front = -1;
    private int flip;
    private final View fallback;
    private long driftMs = 14000;
    private boolean still;   // reduced memory mode: no pan-and-zoom, so the screen isn't redrawn 30 times a second

    HeroWall(Context c) {
        super(c);
        setBackgroundColor(Color.BLACK);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {0xFF06070C, 0xFF151A3A, 0xFF3A1D3F, 0xFF8A4A2A});
        fallback = new View(c);
        fallback.setBackground(g);
        addView(fallback, new LayoutParams(U.MATCH, U.MATCH));
        for (int i = 0; i < 2; i++) {
            iv[i] = new ImageView(c);
            iv[i].setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv[i].setAlpha(0f);
            iv[i].setPivotX(U.W / 2f);
            iv[i].setPivotY(U.H / 2f);
            addView(iv[i], new LayoutParams(U.MATCH, U.MATCH));
        }
    }

    private long fadeMs = -1;

    void setDriftMs(long ms) { driftMs = ms; }

    void setFadeMs(long ms) { fadeMs = ms; }

    void setStill(boolean on) {
        if (still == on) return;
        still = on;
        removeCallbacks(driftTick);
        if (on) {
            for (ImageView v : iv) { v.setScaleX(1f); v.setScaleY(1f); v.setTranslationX(0); v.setTranslationY(0); }
            post(glassTick);
        } else if (!paused && driftView != null) {
            driftStart = System.currentTimeMillis();
            post(driftTick);
        }
    }

    boolean hasImage() { return front >= 0; }

    void show(Bitmap b) {
        if (b == null) return;
        int next = front < 0 ? 0 : 1 - front;
        final ImageView n = iv[next];
        n.animate().cancel();
        n.setImageBitmap(b);
        n.bringToFront();
        n.setAlpha(0f);
        final long fd = fadeMs > 0 ? fadeMs : (front < 0 ? 500 : 700);
        n.animate().alpha(1f).setDuration(fd).start();
        if (drift[next] != null) drift[next].cancel();
        flip++;
        final int old = front;
        if (old >= 0) {
            // Start exactly where the old picture is, so the cross-fade never jumps or re-zooms.
            ImageView o0 = iv[old];
            n.setScaleX(o0.getScaleX());
            n.setScaleY(o0.getScaleY());
            n.setTranslationX(o0.getTranslationX());
            n.setTranslationY(o0.getTranslationY());
        } else {
            n.setScaleX(1f);
            n.setScaleY(1f);
            n.setTranslationX(0);
            n.setTranslationY(0);
            driftStart = System.currentTimeMillis();
        }
        driftView = n;
        removeCallbacks(driftTick);
        if (!paused && !still) post(driftTick);
        front = next;
        blurFor(next, b);
        if (old >= 0) {
            final ImageView o = iv[old];
            postDelayed(() -> {
                if (front != old) {
                    o.setAlpha(0f);
                    o.setImageDrawable(null); // let the old picture's memory go
                    blurs[old] = null;
                    if (drift[old] != null) drift[old].cancel();
                }
            }, fd + 60);
        }
    }

    private ImageView driftView;
    private long driftStart;
    private boolean paused;

    /** Slow pan-and-zoom at 30 fps (it moves far less than a pixel a frame, so 30 looks the same). */
    private final Runnable driftTick = new Runnable() {
        @Override public void run() {
            if (paused || still || driftView == null) return;
            long cycle = Math.max(4000, driftMs * 2);
            float t = ((System.currentTimeMillis() - driftStart) % cycle) / (float) cycle;
            float d = t < 0.5f ? t * 2f : 2f - t * 2f;            // 0 -> 1 -> 0
            d = d * d * (3f - 2f * d);                              // ease in/out
            float z = 1f + 0.08f * d;
            driftView.setScaleX(z);
            driftView.setScaleY(z);
            driftView.setTranslationX(-getWidth() * 0.035f * d);
            driftView.setTranslationY(-getHeight() * 0.012f * d);
            postDelayed(this, 33);
        }
    };

    private long pausedAt;

    void pause() {
        if (!paused) pausedAt = System.currentTimeMillis();
        paused = true;
        removeCallbacks(driftTick);
    }

    void resume() {
        if (paused && pausedAt > 0) driftStart += System.currentTimeMillis() - pausedAt;
        pausedAt = 0;
        paused = false;
        removeCallbacks(driftTick);
        if (driftView != null && !still) post(driftTick);
        removeCallbacks(glassTick);
        post(glassTick);
    }

    // ------------------------------------------------------------------ blur behind Home's surfaces

    /** While a new picture fades in the blur follows every other frame; the slow drift needs far fewer steps. */
    private static final long GLASS_FADE_MS = 33, GLASS_DRIFT_MS = 330;

    private Glass glass;
    private final Bitmap[] blurs = new Bitmap[2];   // small blurred copy of the picture in each view
    private final int[] blurSeq = new int[2];

    /** Home's wall: pills and buttons over it blur it (see Glass). Call before it's added to the screen. */
    void enableGlass() { glass = new Glass(this); }

    /** Blurs the picture just put in view i, on its own thread (the shared pool can be busy with downloads for seconds). */
    private void blurFor(final int i, final Bitmap b) {
        if (glass == null) return;
        blurs[i] = null;
        final int sq = ++blurSeq[i];
        Thread t = new Thread(() -> {
            final Bitmap small = Glass.blur(b);
            U.MAIN.post(() -> {
                if (sq != blurSeq[i]) return;
                blurs[i] = small;
                if (small == null) { glass.clear(); return; }   // couldn't be made: no blur rather than the last picture's
                removeCallbacks(glassTick);
                glassTick.run();
            });
        }, "glass");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    private final Runnable glassTick = new Runnable() {
        @Override public void run() {
            if (glass == null || front < 0 || blurs[front] == null || getWidth() == 0) return;
            int old = 1 - front;
            glass.begin();
            if (blurs[old] != null && iv[old].getDrawable() != null) glass.layer(blurs[old], iv[old]);
            glass.layer(blurs[front], iv[front]);
            glass.end();
            removeCallbacks(this);
            if (iv[front].getAlpha() < 1f) postDelayed(this, GLASS_FADE_MS);
            else if (!paused && !still) postDelayed(this, GLASS_DRIFT_MS);
        }
    };

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (glass != null) glass.attach();
    }

    @Override protected void onDetachedFromWindow() {
        if (glass != null) glass.detach();
        super.onDetachedFromWindow();
    }
}
