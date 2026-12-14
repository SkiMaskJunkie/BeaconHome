package com.beacon.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.widget.ImageView;

/**
 * The hero's title artwork with a soft dark drop shadow under it, so it stays readable on bright art
 * (Dec 13 2026). The shadow is blurred once per picture and drawn just outside the image, which works because
 * the hero column does not clip its children.
 */
final class HeroLogo extends ImageView {
    private Bitmap src, tight, wide;
    private final int[] tightOff = new int[2], wideOff = new int[2];
    private final Paint tightPaint = new Paint(Paint.FILTER_BITMAP_FLAG), widePaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    HeroLogo(Context c) {
        super(c);
        tightPaint.setColor(0xFF000000);
        tightPaint.setAlpha(150);
        widePaint.setColor(0xFF000000);
        widePaint.setAlpha(120);
    }

    @Override public void setImageBitmap(Bitmap bm) {
        super.setImageBitmap(bm);
        if (bm == src) return;
        src = bm;
        tight = wide = null;
        if (bm == null || !Shade.TEXT_SHADOWS) return;
        try {
            // Sizes follow the picture so the shadow looks the same however big the logo is shown.
            float unit = Math.max(1f, bm.getWidth() / 300f);
            tight = blur(bm, 2.5f * unit, tightOff);
            wide = blur(bm, 9f * unit, wideOff);
        } catch (Throwable t) {
            tight = wide = null;   // never let a shadow stop the logo showing
        }
    }

    private static Bitmap blur(Bitmap bm, float radius, int[] off) {
        Paint p = new Paint();
        p.setMaskFilter(new BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL));
        return bm.extractAlpha(p, off);
    }

    @Override protected void onDraw(Canvas c) {
        Drawable d = getDrawable();
        if (src != null && d != null && tight != null && src.getWidth() > 0 && src.getHeight() > 0) {
            int save = c.save();
            c.translate(getPaddingLeft(), getPaddingTop());
            c.concat(getImageMatrix());
            c.scale(d.getBounds().width() / (float) src.getWidth(), d.getBounds().height() / (float) src.getHeight());
            float drop = Math.max(1f, src.getWidth() / 300f) * 1.5f;
            c.drawBitmap(wide, wideOff[0], wideOff[1] + drop, widePaint);
            c.drawBitmap(tight, tightOff[0], tightOff[1] + drop * 0.5f, tightPaint);
            c.restoreToCount(save);
        }
        super.onDraw(c);
    }
}
