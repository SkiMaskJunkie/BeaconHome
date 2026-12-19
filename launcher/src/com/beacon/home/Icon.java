package com.beacon.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** Line icons drawn in code on a 24x24 grid, so the APK needs no icon assets. */
final class Icon extends View {
    static final int WIFI = 1, WIFI_OFF = 2, ETHERNET = 3, HDMI = 4, GEAR = 5, SLIDERS = 6, WALL = 7,
            SEARCH = 8, PLAY = 9, INFO = 10, PREV = 11, NEXT = 12, EYE = 13, APPS = 14, CHECK = 15, NUVIO = 16,
            SUN = 17, MOON = 18, CLOUD = 19, RAIN = 20, SHIELD = 21, SHIELD_OFF = 22, CHEVRON_DOWN = 23, GRID4 = 24, ORBIT = 25, PIN = 26, UNPIN = 27, LEFT = 28, RIGHT = 29, PLUS = 30, BEACON = 31, SPEAKER = 32, DOWNLOAD = 33, LIGHTHOUSE = 34,
            // genres (streaming service pages)
            G_ACTION = 35, G_COMEDY = 36, G_DRAMA = 37, G_SCIFI = 38, G_HORROR = 39, G_THRILLER = 40, G_CRIME = 41,
            G_ANIMATION = 42, G_DOCUMENTARY = 43, G_FAMILY = 44, G_ROMANCE = 45, G_MYSTERY = 46,
            GLOBE = 47, COMPASS = 48, PERSON = 49, INPUT = 50, ANTENNA = 51,
            PULSE = 52, POWER = 53, CLOSE = 54;

    private int type;
    private int level = 4;
    private int color = 0xFFFFFFFF;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF r = new RectF();

    Icon(Context c, int type) {
        super(c);
        this.type = type;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        fill.setStyle(Paint.Style.FILL);
    }

    void setType(int t) { type = t; invalidate(); }

    int type() { return type; }
    void setLevel(int l) { level = l; invalidate(); }
    void setColor(int c) { color = c; invalidate(); }

    /** A four-point star with curved sides around the centre, drawn with the fill paint. */
    private void star(Canvas c, float rad, float waist, float rot) {
        path.reset();
        for (int i = 0; i < 4; i++) {
            double a = Math.toRadians(rot + 90 * i - 90), b = Math.toRadians(rot + 90 * i);
            float tx = 12 + rad * (float) Math.cos(a), ty = 12 + rad * (float) Math.sin(a);
            float qx = 12 + rad * waist * 1.4f * (float) Math.cos(a + Math.PI / 4), qy = 12 + rad * waist * 1.4f * (float) Math.sin(a + Math.PI / 4);
            if (i == 0) path.moveTo(tx, ty);
            path.quadTo(qx, qy, 12 + rad * (float) Math.cos(b), 12 + rad * (float) Math.sin(b));
        }
        path.close();
        c.drawPath(path, fill);
    }

    @Override protected void onDraw(Canvas c) {
        float sz = Math.min(getWidth(), getHeight());
        float u = sz / 24f;
        c.save();
        c.translate((getWidth() - sz) / 2f, (getHeight() - sz) / 2f);
        c.scale(u, u);
        p.setStrokeWidth(1.8f);
        p.setColor(color);
        fill.setColor(color);
        switch (type) {
            case WIFI: case WIFI_OFF: {
                int dim = U.alpha(color, 0.28f);
                for (int i = 0; i < 3; i++) {
                    float rad = 4f + i * 4.2f;
                    r.set(12 - rad, 19 - rad, 12 + rad, 19 + rad);
                    p.setColor(level > i + 1 && type == WIFI ? color : dim);
                    c.drawArc(r, 225, 90, false, p);
                }
                fill.setColor(level > 0 && type == WIFI ? color : dim);
                c.drawCircle(12, 19, 1.6f, fill);
                if (type == WIFI_OFF) { p.setColor(color); c.drawLine(4, 4, 20, 20, p); }
                break;
            }
            case ETHERNET:
                r.set(4, 6, 20, 18);
                c.drawRoundRect(r, 2, 2, p);
                c.drawLine(8, 18, 8, 14, p); c.drawLine(12, 18, 12, 14, p); c.drawLine(16, 18, 16, 14, p);
                break;
            case HDMI:
                path.reset();
                path.moveTo(3, 8); path.lineTo(21, 8); path.lineTo(21, 13); path.lineTo(18, 16);
                path.lineTo(6, 16); path.lineTo(3, 13); path.close();
                c.drawPath(path, p);
                c.drawLine(7, 11.5f, 17, 11.5f, p);
                break;
            case GEAR: {
                c.drawCircle(12, 12, 3.2f, p);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI * 2 * i / 8;
                    float x1 = 12 + (float) Math.cos(a) * 6.4f, y1 = 12 + (float) Math.sin(a) * 6.4f;
                    float x2 = 12 + (float) Math.cos(a) * 9f, y2 = 12 + (float) Math.sin(a) * 9f;
                    c.drawLine(x1, y1, x2, y2, p);
                }
                c.drawCircle(12, 12, 6.4f, p);
                break;
            }
            case SLIDERS:
                c.drawLine(4, 7, 20, 7, p); c.drawLine(4, 12, 20, 12, p); c.drawLine(4, 17, 20, 17, p);
                fill.setColor(color);
                c.drawCircle(15, 7, 2.3f, fill); c.drawCircle(8, 12, 2.3f, fill); c.drawCircle(13, 17, 2.3f, fill);
                break;
            case WALL:
                r.set(3, 5, 21, 19);
                c.drawRoundRect(r, 2.5f, 2.5f, p);
                path.reset();
                path.moveTo(5, 17); path.lineTo(10, 11); path.lineTo(13.5f, 14.5f); path.lineTo(15.5f, 12.5f); path.lineTo(19, 17);
                c.drawPath(path, p);
                c.drawCircle(16, 9, 1.4f, fill);
                break;
            case SEARCH:
                c.drawCircle(10.5f, 10.5f, 6, p);
                c.drawLine(15, 15, 20, 20, p);
                break;
            case PLAY:
                path.reset();
                path.moveTo(7, 4.5f); path.lineTo(19.5f, 12); path.lineTo(7, 19.5f); path.close();
                c.drawPath(path, fill);
                break;
            case INFO:
                c.drawCircle(12, 12, 9, p);
                c.drawLine(12, 11, 12, 16.5f, p);
                c.drawCircle(12, 7.6f, 1.1f, fill);
                break;
            case PREV:
                path.reset(); path.moveTo(14.5f, 6); path.lineTo(8.5f, 12); path.lineTo(14.5f, 18);
                c.drawPath(path, p);
                break;
            case NEXT:
                path.reset(); path.moveTo(9.5f, 6); path.lineTo(15.5f, 12); path.lineTo(9.5f, 18);
                c.drawPath(path, p);
                break;
            case EYE:
                path.reset();
                path.moveTo(2.5f, 12); path.quadTo(12, 3, 21.5f, 12); path.quadTo(12, 21, 2.5f, 12); path.close();
                c.drawPath(path, p);
                c.drawCircle(12, 12, 3, p);
                break;
            case APPS:
                for (int y = 0; y < 3; y++) for (int x = 0; x < 3; x++) c.drawCircle(6 + x * 6, 6 + y * 6, 1.7f, fill);
                break;
            case CHECK:
                path.reset(); path.moveTo(5, 12.5f); path.lineTo(10, 17.5f); path.lineTo(19, 7);
                c.drawPath(path, p);
                break;
            case SUN:
                c.drawCircle(12, 12, 4, p);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI * 2 * i / 8;
                    c.drawLine(12 + (float) Math.cos(a) * 7, 12 + (float) Math.sin(a) * 7, 12 + (float) Math.cos(a) * 9.5f, 12 + (float) Math.sin(a) * 9.5f, p);
                }
                break;
            case MOON:
                path.reset();
                path.moveTo(20.5f, 13.5f);
                path.cubicTo(19.5f, 18f, 15f, 21f, 10.5f, 20.5f);
                path.cubicTo(5f, 19.8f, 2f, 14f, 3.8f, 9f);
                path.cubicTo(5f, 5.6f, 8f, 3.4f, 11.2f, 3f);
                path.cubicTo(8.5f, 6.5f, 9.5f, 12f, 13.5f, 14.5f);
                path.cubicTo(15.8f, 15.8f, 18.5f, 15.6f, 20.5f, 13.5f);
                c.drawPath(path, p);
                break;
            case CLOUD: case RAIN:
                path.reset();
                path.moveTo(7, 17); path.cubicTo(3.5f, 17, 3, 12, 6.5f, 11.2f);
                path.cubicTo(7, 6.5f, 13.5f, 5.5f, 15.2f, 9.6f);
                path.cubicTo(19.5f, 9.2f, 21.5f, 14.5f, 18, 17); path.close();
                c.drawPath(path, p);
                if (type == RAIN) { c.drawLine(8, 19.5f, 7.2f, 21.5f, p); c.drawLine(12, 19.5f, 11.2f, 21.5f, p); c.drawLine(16, 19.5f, 15.2f, 21.5f, p); }
                break;
            case SHIELD: case SHIELD_OFF:
                path.reset();
                path.moveTo(12, 3); path.lineTo(19, 6); path.lineTo(19, 12);
                path.cubicTo(19, 16.5f, 16, 19.5f, 12, 21); path.cubicTo(8, 19.5f, 5, 16.5f, 5, 12);
                path.lineTo(5, 6); path.close();
                c.drawPath(path, p);
                if (type == SHIELD) { path.reset(); path.moveTo(9, 12); path.lineTo(11, 14); path.lineTo(15, 10); c.drawPath(path, p); }
                else c.drawLine(4, 4, 20, 20, p);
                break;
            case CHEVRON_DOWN:
                path.reset(); path.moveTo(6, 9); path.lineTo(12, 15); path.lineTo(18, 9);
                c.drawPath(path, p);
                break;
            case GRID4:
                c.drawCircle(7, 7, 2.2f, fill); c.drawCircle(17, 7, 2.2f, fill);
                c.drawCircle(7, 17, 2.2f, fill); c.drawCircle(17, 17, 2.2f, fill);
                break;
            case BEACON:
                // pulse rings: a solid dot with two fading rings
                c.drawCircle(12, 12, 2.8f, fill);
                p.setColor(U.alpha(color, 0.75f)); c.drawCircle(12, 12, 6.6f, p);
                p.setColor(U.alpha(color, 0.4f)); c.drawCircle(12, 12, 10.1f, p);
                p.setColor(color);
                break;
            case LIGHTHOUSE:
                // beacon's mark: a lighthouse under two signal arcs, standing on a curved shore
                p.setStrokeWidth(1.6f);
                r.set(12 - 4.4f, 8 - 4.4f, 12 + 4.4f, 8 + 4.4f);
                c.drawArc(r, 150, 240, false, p);
                p.setColor(U.alpha(color, 0.7f));
                r.set(12 - 7.6f, 8 - 7.6f, 12 + 7.6f, 8 + 7.6f);
                c.drawArc(r, 145, 250, false, p);
                p.setColor(color);
                path.reset(); // lantern
                path.moveTo(12, 5.2f); path.lineTo(13.7f, 6.5f); path.lineTo(13.7f, 9f); path.lineTo(10.3f, 9f); path.lineTo(10.3f, 6.5f); path.close();
                c.drawPath(path, fill);
                r.set(9.6f, 9.5f, 14.4f, 10.6f); // gallery
                c.drawRoundRect(r, 0.4f, 0.4f, fill);
                path.reset(); // tower
                path.moveTo(10.5f, 11.1f); path.lineTo(13.5f, 11.1f); path.lineTo(15.1f, 20f); path.lineTo(8.9f, 20f); path.close();
                c.drawPath(path, fill);
                path.reset(); // shore
                path.moveTo(5.5f, 21.6f); path.quadTo(12, 19.6f, 18.5f, 21.6f);
                c.drawPath(path, p);
                p.setStrokeWidth(1.8f);
                break;
            case COMPASS: {
                // beacon's mark: an eight-point star inside three fading pulse rings
                p.setStrokeWidth(1.3f);
                float[] ring = {5.6f, 8.0f, 10.4f}, ringA = {1f, 0.6f, 0.3f};
                for (int i = 0; i < 3; i++) { p.setColor(U.alpha(color, ringA[i])); c.drawCircle(12, 12, ring[i], p); }
                fill.setColor(U.alpha(color, 0.55f));
                star(c, 2.9f, 0.14f, 45);
                fill.setColor(color);
                star(c, 4.2f, 0.12f, 0);
                p.setColor(color);
                p.setStrokeWidth(1.8f);
                break;
            }
            case ORBIT:
                c.drawCircle(12, 12, 4.2f, fill);
                r.set(2.5f, 8.5f, 21.5f, 15.5f);
                c.save(); c.rotate(-24, 12, 12); c.drawOval(r, p); c.restore();
                break;
            case PIN: case UNPIN:
                c.drawLine(12, 17, 12, 22, p);
                path.reset(); path.moveTo(8, 3); path.lineTo(16, 3); path.lineTo(15, 10); path.lineTo(18, 13);
                path.lineTo(6, 13); path.lineTo(9, 10); path.close();
                c.drawPath(path, p);
                if (type == UNPIN) c.drawLine(4, 4, 20, 20, p);
                break;
            case LEFT:
                path.reset(); path.moveTo(15, 6); path.lineTo(9, 12); path.lineTo(15, 18);
                c.drawPath(path, p);
                break;
            case G_ACTION:   // lightning bolt
                path.reset(); path.moveTo(13.5f, 2.5f); path.lineTo(5f, 13.5f); path.lineTo(11.5f, 13.5f);
                path.lineTo(10.5f, 21.5f); path.lineTo(19f, 10f); path.lineTo(12.5f, 10f); path.close();
                c.drawPath(path, p);
                break;
            case G_COMEDY: case G_DRAMA: {   // smiling / sad face
                c.drawCircle(12, 12, 9, p);
                c.drawCircle(9f, 10f, 1.1f, fill);
                c.drawCircle(15f, 10f, 1.1f, fill);
                if (type == G_COMEDY) { r.set(7.5f, 9.5f, 16.5f, 16.5f); c.drawArc(r, 25, 130, false, p); }
                else { r.set(8f, 14.5f, 16f, 20f); c.drawArc(r, 205, 130, false, p); }
                break;
            }
            case G_SCIFI:   // ringed planet
                c.drawCircle(12, 12, 5.5f, p);
                c.save();
                c.rotate(-22, 12, 12);
                r.set(2f, 9.2f, 22f, 14.8f);
                c.drawArc(r, 200, 140, false, p);
                c.drawArc(r, 20, 140, false, p);
                c.restore();
                break;
            case G_HORROR:   // ghost
                path.reset(); path.moveTo(5f, 20.5f); path.lineTo(5f, 11f);
                path.cubicTo(5f, 6.5f, 8f, 3.5f, 12f, 3.5f); path.cubicTo(16f, 3.5f, 19f, 6.5f, 19f, 11f);
                path.lineTo(19f, 20.5f); path.lineTo(16.67f, 18.5f); path.lineTo(14.33f, 20.5f); path.lineTo(12f, 18.5f);
                path.lineTo(9.67f, 20.5f); path.lineTo(7.33f, 18.5f); path.close();
                c.drawPath(path, p);
                c.drawCircle(9.5f, 10.5f, 1.2f, fill);
                c.drawCircle(14.5f, 10.5f, 1.2f, fill);
                break;
            case G_THRILLER:   // crosshair
                c.drawCircle(12, 12, 7, p);
                c.drawCircle(12, 12, 2.2f, p);
                c.drawLine(12, 2.5f, 12, 6.5f, p); c.drawLine(12, 17.5f, 12, 21.5f, p);
                c.drawLine(2.5f, 12, 6.5f, 12, p); c.drawLine(17.5f, 12, 21.5f, 12, p);
                break;
            case G_CRIME:   // badge
                path.reset(); path.moveTo(12f, 3f); path.lineTo(19f, 6f); path.lineTo(19f, 11f);
                path.cubicTo(19f, 16f, 16f, 19.5f, 12f, 21f); path.cubicTo(8f, 19.5f, 5f, 16f, 5f, 11f);
                path.lineTo(5f, 6f); path.close();
                c.drawPath(path, p);
                c.drawCircle(12, 11.5f, 2.2f, p);
                break;
            case G_ANIMATION:   // sparkle
                path.reset(); path.moveTo(11f, 3.5f); path.quadTo(11.5f, 11.5f, 19f, 12.5f);
                path.quadTo(11.5f, 13.5f, 11f, 21.5f); path.quadTo(10.5f, 13.5f, 3f, 12.5f);
                path.quadTo(10.5f, 11.5f, 11f, 3.5f); path.close();
                c.drawPath(path, p);
                c.drawCircle(18.5f, 5.5f, 1.3f, fill);
                break;
            case G_DOCUMENTARY:   // globe
                c.drawCircle(12, 12, 9, p);
                r.set(8f, 3f, 16f, 21f);
                c.drawOval(r, p);
                c.drawLine(3, 12, 21, 12, p);
                break;
            case G_FAMILY:   // house
                path.reset(); path.moveTo(3.5f, 11.5f); path.lineTo(12f, 4f); path.lineTo(20.5f, 11.5f);
                c.drawPath(path, p);
                path.reset(); path.moveTo(6f, 10f); path.lineTo(6f, 20f); path.lineTo(18f, 20f); path.lineTo(18f, 10f);
                c.drawPath(path, p);
                path.reset(); path.moveTo(10.3f, 20f); path.lineTo(10.3f, 15f); path.lineTo(13.7f, 15f); path.lineTo(13.7f, 20f);
                c.drawPath(path, p);
                break;
            case G_ROMANCE:   // heart
                path.reset(); path.moveTo(12f, 20.5f);
                path.cubicTo(4f, 15f, 2.5f, 10.5f, 4.5f, 7.2f); path.cubicTo(6.5f, 4f, 10.5f, 4.5f, 12f, 7.5f);
                path.cubicTo(13.5f, 4.5f, 17.5f, 4f, 19.5f, 7.2f); path.cubicTo(21.5f, 10.5f, 20f, 15f, 12f, 20.5f);
                path.close();
                c.drawPath(path, p);
                break;
            case GLOBE:       // System > Language
                c.drawCircle(12, 12, 9, p);
                r.set(8.2f, 3f, 15.8f, 21f);
                c.drawOval(r, p);
                c.drawLine(3, 12, 21, 12, p);
                c.drawLine(4.6f, 7.5f, 19.4f, 7.5f, p);
                c.drawLine(4.6f, 16.5f, 19.4f, 16.5f, p);
                break;
            case G_MYSTERY:   // question mark
                path.reset(); path.moveTo(8.8f, 9f);
                path.cubicTo(8.8f, 6.3f, 10.4f, 4.5f, 12.3f, 4.5f); path.cubicTo(14.4f, 4.5f, 15.8f, 6.1f, 15.8f, 8.1f);
                path.cubicTo(15.8f, 10.9f, 12.3f, 11.3f, 12.3f, 14.5f);
                c.drawPath(path, p);
                c.drawCircle(12.3f, 18.8f, 1.3f, fill);
                break;
            case DOWNLOAD:
                c.drawLine(12, 4, 12, 15, p);
                path.reset(); path.moveTo(7, 10.5f); path.lineTo(12, 15.5f); path.lineTo(17, 10.5f);
                c.drawPath(path, p);
                path.reset(); path.moveTo(5, 16); path.lineTo(5, 19.5f); path.lineTo(19, 19.5f); path.lineTo(19, 16);
                c.drawPath(path, p);
                break;
            case CLOSE:
                c.drawLine(6.5f, 6.5f, 17.5f, 17.5f, p);
                c.drawLine(17.5f, 6.5f, 6.5f, 17.5f, p);
                break;
            case PLUS:
                c.drawLine(12, 5, 12, 19, p);
                c.drawLine(5, 12, 19, 12, p);
                break;
            case RIGHT:
                path.reset(); path.moveTo(9, 6); path.lineTo(15, 12); path.lineTo(9, 18);
                c.drawPath(path, p);
                break;
            case SPEAKER:
                path.reset();
                path.moveTo(4, 9.5f); path.lineTo(8, 9.5f); path.lineTo(13, 5); path.lineTo(13, 19); path.lineTo(8, 14.5f); path.lineTo(4, 14.5f); path.close();
                c.drawPath(path, p);
                r.set(9, 8, 17, 16); c.drawArc(r, -50, 100, false, p);
                r.set(6, 5, 20, 19); c.drawArc(r, -50, 100, false, p);
                break;
            case INPUT:    // TV inputs button: a box open on the left, with an arrow coming in that stays inside the box
                path.reset();
                path.moveTo(3.5f, 9.3f); path.lineTo(3.5f, 8); path.quadTo(3.5f, 6, 5.5f, 6); path.lineTo(18.5f, 6);
                path.quadTo(20.5f, 6, 20.5f, 8); path.lineTo(20.5f, 16); path.quadTo(20.5f, 18, 18.5f, 18);
                path.lineTo(5.5f, 18); path.quadTo(3.5f, 18, 3.5f, 16); path.lineTo(3.5f, 14.7f);
                c.drawPath(path, p);
                c.drawLine(3.5f, 12, 14.5f, 12, p);
                path.reset(); path.moveTo(11.5f, 9); path.lineTo(14.5f, 12); path.lineTo(11.5f, 15);
                c.drawPath(path, p);
                break;
            case PULSE:    // device check-up: a heartbeat line
                path.reset();
                path.moveTo(2.5f, 12); path.lineTo(7, 12); path.lineTo(9.5f, 6); path.lineTo(14, 18); path.lineTo(16.5f, 12); path.lineTo(21.5f, 12);
                c.drawPath(path, p);
                break;
            case POWER:    // restart / power menu
                r.set(5, 5.5f, 19, 19.5f);
                c.drawArc(r, -60, 300, false, p);
                c.drawLine(12, 3.5f, 12, 11, p);
                break;
            case ANTENNA:  // antenna / cable tuner input
                r.set(4, 10, 20, 20);
                c.drawRoundRect(r, 2, 2, p);
                c.drawLine(12, 10, 7.5f, 4, p);
                c.drawLine(12, 10, 16.5f, 4, p);
                break;
            case PERSON:   // profile button before Nuvio has said whose profile is active
                c.drawCircle(12, 8.5f, 3.6f, p);
                r.set(5.5f, 14f, 18.5f, 27f); c.drawArc(r, 180, 180, false, p);
                break;
            case NUVIO:
                c.drawCircle(12, 12, 9, p);
                path.reset();
                path.moveTo(10, 8.5f); path.lineTo(16, 12); path.lineTo(10, 15.5f); path.close();
                c.drawPath(path, fill);
                break;
        }
        c.restore();
    }
}
