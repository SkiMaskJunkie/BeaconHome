package com.beacon.home;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * "What's new": after an update with big changes, a card pops up once over Home with one page per highlight
 * (a picture on the left, what it is and where to find it on the right) and Dismiss / Next, then Done.
 *
 * To announce new highlights: change {@link #PAGES} and raise {@link #EDITION}. Updates that leave EDITION alone
 * show nothing. New installs never see it (the setup wizard covers them). It can be opened again from
 * Menu > Updates & downloads > What's new.
 */
final class WhatsNew {
    /** Raise this when PAGES changes, so people who saw the last set see the new one once. */
    static final int EDITION = 2;
    private static final String P_SEEN = "whats_new_seen"; // device-wide: the last edition shown

    /** While the card is up, Home's screensaver timer waits. */
    static boolean showing;

    private static final class Page {
        final int title, body, where1, where2, whereFmt;
        final int[] points;
        final String image, image2;
        final int label, label2;
        /** Optional notice in a box under the points (filled with "Updates & downloads" and "Get apps"). */
        int warn;

        Page warn(int fmt) { warn = fmt; return this; }

        Page(int title, int body, int[] points, int whereFmt, int where1, int where2, String image, int label, String image2, int label2) {
            this.title = title;
            this.body = body;
            this.points = points;
            this.whereFmt = whereFmt;
            this.where1 = where1;
            this.where2 = where2;
            this.image = image;
            this.label = label;
            this.image2 = image2;
            this.label2 = label2;
        }
    }

    /** Edition 2 (Dec 2026): Now playing (Home + screensaver, pictures fade between them), the setup wizard, SmartTube Beacon. */
    private static final Page[] PAGES = {
            new Page(R.string.np_title, R.string.wn_np_body,
                    new int[] {R.string.wn_np_1, R.string.wn_np_2, R.string.wn_np_3},
                    R.string.wn_turn_on_in, R.string.page_system, R.string.np_title,
                    "asset:wn-np-home.jpg", R.string.wn_on_home, "asset:wn-np-saver.jpg", R.string.wn_in_saver),
            new Page(R.string.wn_setup_title, R.string.wn_setup_body,
                    new int[] {R.string.wn_setup_1, R.string.wn_setup_2, R.string.wn_setup_3},
                    R.string.wn_run_from, R.string.page_system, R.string.setup_again,
                    "asset:wn-setup.jpg", 0, null, 0),
            new Page(R.string.st_download, R.string.wn_st_body,
                    new int[] {R.string.wn_st_1, R.string.wn_st_2},
                    0, 0, 0,
                    "asset:wn-st-home.jpg", R.string.wn_st_home, "asset:wn-st-player.jpg", R.string.wn_st_player)
                    .warn(R.string.wn_st_again),
    };

    private WhatsNew() {}

    private static SharedPreferences base(Context c) { return c.getSharedPreferences("home", Context.MODE_PRIVATE); }

    /** A new install: nothing to announce, now or later for this edition. */
    static void markSeen(Context c) { base(c).edit().putInt(P_SEEN, EDITION).apply(); }

    /** True once after an update that brought a new edition. */
    static boolean pending(Context c) {
        if (PAGES.length == 0 || base(c).getInt(P_SEEN, 0) >= EDITION) return false;
        // Belt and braces: never on a new install, even if setup didn't run (it marks the edition seen too)
        try {
            android.content.pm.PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            if (pi.firstInstallTime == pi.lastUpdateTime) { markSeen(c); return false; }
        } catch (Throwable ignored) {}
        return true;
    }

    static void show(HomeActivity h) {
        if (showing || PAGES.length == 0) return;
        markSeen(h);
        new Run(h).open();
    }

    private static final class Run {
        final HomeActivity h;
        Dialog d;
        FrameLayout root;
        int page;
        /** Swaps the two pictures back and forth on pages that have two. */
        final Runnable swap = new Runnable() {
            @Override public void run() { flip(); }
        };
        ImageView img1, img2;
        TextView chip;
        boolean second;
        Page cur;

        Run(HomeActivity h) { this.h = h; }

        String t(int id, Object... a) { return L.s(h, id, a); }

        void open() {
            d = new Dialog(h, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
            Window w = d.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.setDimAmount(0f);
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            }
            root = new FrameLayout(h);
            root.setBackgroundColor(0xB8000000);
            d.setContentView(root);
            d.setCancelable(false);
            d.setOnKeyListener((dlg, keyCode, ev) -> {
                if (keyCode != KeyEvent.KEYCODE_BACK) return false;
                if (ev.getAction() == KeyEvent.ACTION_UP) d.dismiss();
                return true;
            });
            d.setOnDismissListener(x -> {
                showing = false;
                U.MAIN.removeCallbacks(swap);
                h.whatsNewClosed();
            });
            showing = true;
            d.show();
            Sfx.watch(d.getWindow());
            go(0);
        }

        void go(int i) {
            page = i;
            cur = PAGES[i];
            U.MAIN.removeCallbacks(swap);
            second = false;
            root.removeAllViews();
            View card = card();
            FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(V.dp(700), V.dp(420), Gravity.CENTER);
            root.addView(card, cp);
            V.unclipAll(root);
            View f = root.findViewWithTag("primary");
            if (f != null) f.post(f::requestFocus);
            if (cur.image2 != null) U.MAIN.postDelayed(swap, 4000);
        }

        View card() {
            FrameLayout card = new FrameLayout(h);
            GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {0xF5202532, 0xF712151E});
            bg.setCornerRadius(V.dpf(20));
            bg.setStroke(1, 0x14FFFFFF);
            card.setBackground(bg);
            card.setElevation(V.dpf(12));

            // header: mark, "What's new  in this update", page dots
            LinearLayout head = new LinearLayout(h);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.addView(new Setup.PulseMark(h, true), lp(V.dp(22), V.dp(22), 0, 0, V.dp(8), 0));
            head.addView(V.text(h, t(R.string.whats_new), 12, 800, V.TEXT));
            head.addView(V.dim(V.text(h, t(R.string.wn_in_update), 10, 500, V.TEXT), 0.65f), lp(U.WRAP, U.WRAP, V.dp(8), 0, 0, 0));
            head.addView(new View(h), new LinearLayout.LayoutParams(0, 1, 1f));
            if (PAGES.length > 1) {
                head.addView(V.dim(V.text(h, t(R.string.wn_page_of, page + 1, PAGES.length), 9, 600, V.TEXT), 0.65f), lp(U.WRAP, U.WRAP, 0, 0, V.dp(6), 0));
                for (int i = 0; i < PAGES.length; i++) {
                    View dot = new View(h);
                    dot.setBackground(i == page
                            ? gradient(new int[] {0xFF7FE3FF, 0xFFA78BFA}, 2.5f)
                            : V.shape(0x38FFFFFF, 2.5f, 0));
                    head.addView(dot, lp(i == page ? V.dp(17) : V.dp(5), V.dp(5), V.dp(4), 0, 0, 0));
                }
            }
            FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(U.MATCH, V.dp(26), Gravity.TOP);
            hp.setMargins(V.dp(28), V.dp(22), V.dp(28), 0);
            card.addView(head, hp);

            // body: picture | text
            LinearLayout body = new LinearLayout(h);
            body.addView(picture(), lp(V.dp(370), V.dp(208), 0, V.dp(5), 0, 0));
            LinearLayout col = U.col(h);
            TextView tag = V.caps(h, t(R.string.wn_new), 7.5f, 0xFF0F1820);
            tag.setPadding(V.dp(7), V.dp(3), V.dp(7), V.dp(3));
            tag.setBackground(gradient(new int[] {0xFF7FE3FF, 0xFFA78BFA}, 10));
            col.addView(tag, lp(U.WRAP, U.WRAP, 0, 0, 0, 0));
            TextView title = V.text(h, t(cur.title), 23, 800, V.TEXT);
            col.addView(title, lp(U.MATCH, U.WRAP, 0, V.dp(9), 0, V.dp(8)));
            TextView text = V.dim(V.text(h, t(cur.body), 10.5f, 500, V.TEXT), 0.8f);
            text.setLineSpacing(0, 1.35f);
            col.addView(text, lp(U.MATCH, U.WRAP, 0, 0, 0, V.dp(11)));
            for (int p : cur.points) {
                LinearLayout row = new LinearLayout(h);
                Icon ck = new Icon(h, Icon.CHECK);
                ck.setColor(0xFF8FD3FF);
                row.addView(ck, lp(V.dp(12), V.dp(12), 0, V.dp(1), V.dp(7), 0));
                TextView pt = V.text(h, t(p), 10, 600, V.TEXT);
                pt.setLineSpacing(0, 1.25f);
                row.addView(pt, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
                col.addView(row, lp(U.MATCH, U.WRAP, 0, 0, 0, V.dp(7)));
            }
            if (cur.whereFmt != 0) {
                TextView where = V.dim(V.text(h, t(cur.whereFmt, t(cur.where1), t(cur.where2)), 8.5f, 600, V.TEXT), 0.7f);
                col.addView(where, lp(U.MATCH, U.WRAP, 0, V.dp(2), 0, 0));
            }
            if (cur.warn != 0) {
                LinearLayout box = new LinearLayout(h);
                box.setPadding(V.dp(9), V.dp(7), V.dp(9), V.dp(7));
                box.setBackground(V.shape(0x29FFC857, 9, 0x66FFC857));
                Icon dl = new Icon(h, Icon.DOWNLOAD);
                dl.setColor(0xFFFFD27A);
                box.addView(dl, lp(V.dp(12), V.dp(12), 0, V.dp(1), V.dp(7), 0));
                TextView wt = V.text(h, t(cur.warn, t(R.string.page_updates), t(R.string.get_apps)), 9, 600, 0xFFFFE6B0);
                wt.setLineSpacing(0, 1.15f);
                box.addView(wt, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
                col.addView(box, lp(U.MATCH, U.WRAP, 0, V.dp(3), 0, 0));
            }
            body.addView(col, new LinearLayout.LayoutParams(0, U.WRAP, 1f) {{ leftMargin = V.dp(28); }});
            FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(U.MATCH, U.WRAP, Gravity.TOP);
            bp.setMargins(V.dp(28), V.dp(65), V.dp(28), 0);
            card.addView(body, bp);

            // footer: where to find this again, then Dismiss + Next (Done on the last page)
            LinearLayout foot = new LinearLayout(h);
            foot.setGravity(Gravity.CENTER_VERTICAL);
            TextView hint = V.dim(V.text(h, t(R.string.wn_find_again, t(R.string.page_updates), t(R.string.whats_new)), 8, 500, V.TEXT), 0.5f);
            foot.addView(hint, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
            boolean last = page == PAGES.length - 1;
            if (!last) foot.addView(button(t(R.string.wn_dismiss), false, () -> d.dismiss()), lp(U.WRAP, V.dp(30), V.dp(8), 0, 0, 0));
            foot.addView(button(t(last ? R.string.wn_done : R.string.wn_next), true, () -> {
                if (page + 1 < PAGES.length) go(page + 1); else d.dismiss();
            }), lp(U.WRAP, V.dp(30), V.dp(8), 0, 0, 0));
            FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(U.MATCH, U.WRAP, Gravity.BOTTOM);
            fp.setMargins(V.dp(28), 0, V.dp(28), V.dp(20));
            card.addView(foot, fp);
            return card;
        }

        View picture() {
            FrameLayout f = new FrameLayout(h);
            f.setBackground(V.shape(0xFF000000, 12, 0x1FFFFFFF));
            V.round(f, 12);
            img1 = image(cur.image);
            f.addView(img1, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            img2 = null;
            chip = null;
            if (cur.image2 != null) {
                img2 = image(cur.image2);
                img2.setAlpha(0f);
                f.addView(img2, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            }
            if (cur.label != 0) {
                chip = V.text(h, t(cur.label), 8, 700, V.TEXT);
                chip.setPadding(V.dp(8), V.dp(4), V.dp(8), V.dp(4));
                chip.setBackground(V.shape(0xC70A0C12, 10, 0x24FFFFFF));
                FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(U.WRAP, U.WRAP, Gravity.BOTTOM | Gravity.END);
                cp.setMargins(0, 0, V.dp(8), V.dp(8));
                f.addView(chip, cp);
            }
            return f;
        }

        ImageView image(String uri) {
            final ImageView iv = new ImageView(h);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Img.load(h, uri, V.dp(370), b -> { if (b != null) iv.setImageBitmap(b); });
            return iv;
        }

        /** Fades to the other picture over a second, holds it about 4 s, and back again. */
        void flip() {
            if (d == null || !d.isShowing() || img2 == null) return;
            second = !second;
            img2.animate().cancel();
            img2.animate().alpha(second ? 1f : 0f).setDuration(1000).start();
            if (chip != null) {
                final String next = t(second ? cur.label2 : cur.label);
                chip.animate().cancel();
                chip.animate().alpha(0f).setDuration(300).withEndAction(() -> {
                    chip.setText(next);
                    chip.animate().alpha(1f).setDuration(300).start();
                }).start();
            }
            U.MAIN.postDelayed(swap, 5000);
        }

        LinearLayout button(String label, boolean primary, Runnable r) {
            LinearLayout p = V.pill(h, 30, 20, 20, V.ROW);
            p.setGravity(Gravity.CENTER);
            p.setMinimumWidth(V.dp(92));
            p.addView(V.text(h, label, 10.5f, 700, V.TEXT));
            V.tint(p, V.TEXT);
            if (primary) p.setTag("primary");
            p.setOnClickListener(v -> { Sfx.select(); r.run(); });
            return p;
        }

        static GradientDrawable gradient(int[] colors, float radiusDp) {
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors);
            g.setCornerRadius(V.dpf(radiusDp));
            return g;
        }

        static LinearLayout.LayoutParams lp(int w, int hgt, int l, int t, int r, int b) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, hgt);
            p.setMargins(l, t, r, b);
            return p;
        }
    }
}
