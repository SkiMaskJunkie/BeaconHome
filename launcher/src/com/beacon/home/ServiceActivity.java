package com.beacon.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * One streaming service (e.g. Netflix) as it appears in Nuvio. The top half is a fixed spotlight:
 * the focused title's backdrop sits top-right and fades into the page, with its logo and details on
 * the left. Rows of posters scroll only inside the bottom half, so nothing moves behind them.
 */
public class ServiceActivity extends Activity {
    private static final float EDGE = 48, TOP_H = 292, BACK_W = 640, GAP = 10;
    /** TMDB gives 20 titles a page: a row shows page 1 at once and fetches pages 2 and 3 as you near its end. */
    private static final int MAX_PAGES = 3, MAX_TITLES = 60, LOAD_AHEAD = 8;

    private Streaming.Service svc;
    /** Set when this page shows one genre of the service (opened from the service page's genre tiles). */
    private Streaming.Genre genre;
    private final ImageView[] back = new ImageView[2];
    private int backFront = -1;
    private LinearLayout info, grid;
    private ImageView titleLogo;
    private TextView kicker, titleText, meta, desc, status;
    private ScrollView scroll;
    private List<Nuvio.Item> items = new ArrayList<>();
    private List<Streaming.Row> rows = new ArrayList<>();
    private int shown = -1, pending = -1;
    private final Runnable showPending = () -> { if (pending >= 0) show(pending); };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        U.init(this);
        V.init(this);
        svc = Streaming.find(getIntent().getStringExtra("service"));
        genre = Streaming.genre(getIntent().getStringExtra("genre"));

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(V.BG);
        getWindow().setBackgroundDrawable(null);

        // Spotlight backdrop: fixed size, top-right, blended into the page on its left and bottom.
        FrameLayout backBox = new FrameLayout(this);
        for (int i = 0; i < 2; i++) {
            back[i] = new ImageView(this);
            back[i].setScaleType(ImageView.ScaleType.CENTER_CROP);
            back[i].setAlpha(0f);
            backBox.addView(back[i], new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        }
        View fadeL = new View(this);
        fadeL.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {V.BG, U.alpha(V.BG, 0.75f), U.alpha(V.BG, 0.25f), 0x00000000}));
        backBox.addView(fadeL, U.flp(V.dp(300), U.MATCH, Gravity.START));
        View fadeB = new View(this);
        fadeB.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[] {V.BG, U.alpha(V.BG, 0.6f), 0x00000000}));
        backBox.addView(fadeB, U.flp(U.MATCH, V.dp(110), Gravity.BOTTOM));
        View fadeT = new View(this);
        fadeT.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {U.alpha(V.BG, 0.55f), 0x00000000}));
        backBox.addView(fadeT, U.flp(U.MATCH, V.dp(70), Gravity.TOP));
        root.addView(backBox, U.flp(V.dp(BACK_W), V.dp(TOP_H), Gravity.TOP | Gravity.END));

        // Left: service badge, then the focused title's logo and details.
        info = U.col(this);
        LinearLayout badge = U.row(this);
        final ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(V.shape(svc.color, 6, 0));
        cover.setClipToOutline(true);
        badge.addView(cover, new LinearLayout.LayoutParams(V.dp(46), V.dp(26)));
        Img.load(this, svc.cover, V.dp(46), bm -> { if (bm != null) cover.setImageBitmap(bm); });
        LinearLayout bt = U.col(this);
        bt.addView(V.text(this, svc.name, 13, 800, V.TEXT));
        bt.addView(V.dim(V.caps(this, L.s(this, R.string.on_nuvio_caps), 7.5f, V.TEXT), 0.6f));
        badge.addView(bt, lpm(U.WRAP, U.WRAP, 10, 0, 0, 0));
        info.addView(badge);

        kicker = V.caps(this, "", 8.5f, V.accent());
        info.addView(kicker, lpm(U.WRAP, U.WRAP, 0, 26, 0, 0));
        titleLogo = new ImageView(this);
        titleLogo.setScaleType(ImageView.ScaleType.FIT_START);
        titleLogo.setVisibility(View.GONE);
        info.addView(titleLogo, lpm(V.dp(300), V.dp(78), 0, 8, 0, 0));
        titleText = V.text(this, "", 32, 800, V.TEXT);
        titleText.setLetterSpacing(-0.02f);
        titleText.setMaxLines(2);
        titleText.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(titleText, lpm(V.dp(400), U.WRAP, 0, 6, 0, 0));
        meta = V.dim(V.text(this, "", 10.5f, 500, V.TEXT), 0.8f);
        info.addView(meta, lpm(U.WRAP, U.WRAP, 0, 10, 0, 0));
        desc = V.dim(V.text(this, "", 10.5f, 400, V.TEXT), 0.75f);
        desc.setMaxLines(3);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        desc.setLineSpacing(V.dpf(2.5f), 1f);
        info.addView(desc, lpm(V.dp(380), U.WRAP, 0, 8, 0, 0));
        root.addView(info, U.flp(U.WRAP, U.WRAP, Gravity.TOP | Gravity.START, 0, 0, 0, 0));
        FrameLayout.LayoutParams ip = (FrameLayout.LayoutParams) info.getLayoutParams();
        ip.leftMargin = V.dp(EDGE);
        ip.topMargin = V.dp(34);

        // Rows: their own fixed area below the spotlight.
        scroll = new AnchoredScroll(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(false);
        grid = U.col(this);
        grid.setPadding(0, V.dp(6), 0, V.dp(160));
        scroll.addView(grid, new FrameLayout.LayoutParams(U.MATCH, U.WRAP));
        FrameLayout.LayoutParams sp = U.flp(U.MATCH, U.MATCH, Gravity.TOP);
        sp.topMargin = V.dp(TOP_H);
        root.addView(scroll, sp);

        status = V.dim(V.text(this, genre != null ? L.s(this, R.string.loading_genre, genre.label(this), svc.name) : L.s(this, R.string.loading_svc, svc.name), 11, 500, V.TEXT), 0.7f);
        FrameLayout.LayoutParams stp = U.flp(U.WRAP, U.WRAP, Gravity.TOP | Gravity.START);
        stp.leftMargin = V.dp(EDGE);
        stp.topMargin = V.dp(TOP_H + 20);
        root.addView(status, stp);

        setContentView(root);
        Sfx.attach(this);
        // Only the rows may draw past their edges (focus outlines); the spotlight and the rows area
        // itself stay clipped so nothing slides over the top half.
        V.unclipAll(grid);

        // Start on the service's own backdrop and logo, like Nuvio's folder page (a genre page: the genre's name).
        kicker.setText(genre != null ? L.s(this, R.string.svc_genre, svc.name) : L.s(this, R.string.streaming_on_nuvio));
        titleText.setText(genre != null ? genre.label(this) : svc.name);
        Img.load(this, svc.hero, HomeActivity.wallW(this), bm -> { if (bm != null && shown < 0) showBack(bm); });
        if (genre == null && svc.logo != null) Img.loadFit(this, svc.logo, V.dp(300), V.dp(78), bm -> {
            if (bm != null && shown < 0) { titleLogo.setImageBitmap(bm); titleLogo.setVisibility(View.VISIBLE); titleText.setVisibility(View.GONE); }
        });
        Streaming.Cb loaded = rs -> {
            List<Nuvio.Item> list = new ArrayList<>();
            for (Streaming.Row r : rs) list.addAll(r.items);
            items = list;
            rows = rs;
            if (list.isEmpty()) {
                status.setText(L.s(this, R.string.svc_load_failed, svc.name));
                return;
            }
            status.setVisibility(View.GONE);
            buildGrid();
        };
        if (genre != null) Streaming.loadGenre(this, svc.key, genre.name, loaded);
        else Streaming.load(this, svc.key, loaded);
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) Img.clear();
    }

    private LinearLayout.LayoutParams lpm(int w, int h, float l, float t, float r, float b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(V.dp(l), V.dp(t), V.dp(r), V.dp(b));
        return p;
    }

    // ------------------------------------------------------------------ rows

    private void buildGrid() {
        grid.removeAllViews();
        items = new ArrayList<>();
        lowMem = U.lowMem(this);
        View f = null;
        for (Streaming.Row r : rows) {
            View first = section(r);
            if (f == null) f = first;
        }
        if (genre == null) genreSection();
        if (f != null) { final View ff = f; ff.post(ff::requestFocus); }
    }

    /** One row of genre tiles under the service's rows; each opens that genre's movies and series on the service. */
    private void genreSection() {
        TextView h = V.text(this, L.s(this, R.string.genres), 12, 700, V.TEXT);
        LinearLayout.LayoutParams hp = lpm(U.WRAP, U.WRAP, 0, 10, 0, 0);
        hp.leftMargin = V.dp(EDGE);
        grid.addView(h, hp);
        HorizontalScrollView hs = new HomeActivity.AnchoredRow(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setHorizontalFadingEdgeEnabled(false);
        hs.setFocusable(false);
        LinearLayout row = U.row(this);
        row.setPadding(V.dp(EDGE), V.dp(8), V.dp(EDGE), V.dp(10));
        hs.addView(row);
        grid.addView(hs, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        V.unclipAll(hs);
        int w = V.dp(118), ht = V.dp(84);
        for (int k = 0; k < Streaming.GENRES.length; k++) {
            final Streaming.Genre g = Streaming.GENRES[k];
            View tile = genreTile(g);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(w, ht);
            cp.rightMargin = k == Streaming.GENRES.length - 1 ? 0 : V.dp(10);
            row.addView(tile, cp);
        }
    }

    private View genreTile(final Streaming.Genre g) {
        final LinearLayout tile = U.col(this);
        tile.setGravity(Gravity.CENTER);
        tile.setFocusable(true);
        tile.setFocusableInTouchMode(true);
        tile.setBackground(V.shape(0xFF181A20, 10, 0));
        final Icon ic = new Icon(this, g.icon);
        ic.setColor(V.accent());
        tile.addView(ic, new LinearLayout.LayoutParams(V.dp(26), V.dp(26)));
        TextView t = V.text(this, g.label(this), 11, 700, V.TEXT);
        tile.addView(t, lpm(U.WRAP, U.WRAP, 0, 8, 0, 0));
        tile.setContentDescription(g.label(this));
        tile.setOnFocusChangeListener((v, has) -> {
            v.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f).setDuration(160)
                    .setInterpolator(new DecelerateInterpolator()).start();
            GradientDrawable bg = V.shape(0xFF181A20, 10, 0);
            if (has) bg.setStroke(V.dp(1.5f), V.TEXT);
            tile.setBackground(bg);
            if (has) showGenre(g);
        });
        tile.setOnClickListener(v -> startActivity(new android.content.Intent(this, ServiceActivity.class)
                .putExtra("service", svc.key).putExtra("genre", g.name)));
        return tile;
    }

    /** The spotlight while a genre tile is focused: the genre's name over the service's backdrop. */
    private void showGenre(Streaming.Genre g) {
        U.MAIN.removeCallbacks(showPending);
        pending = -1;
        shown = -2;
        kicker.setText(L.s(this, R.string.svc_genre, svc.name));
        titleText.setText(g.label(this));
        titleText.setVisibility(View.VISIBLE);
        titleLogo.setVisibility(View.GONE);
        titleLogo.setImageDrawable(null);
        boolean tv = g.tv > 0;
        meta.setText(L.s(this, tv ? R.string.movies_and_series : R.string.movies));
        U.gone(meta, false);
        desc.setText(L.s(this, tv ? R.string.genre_desc_tv : R.string.genre_desc, g.label(this).toLowerCase(L.locale(this)), svc.name));
    }

    private boolean lowMem;

    /** One poster in a row; its picture loads only while it is on screen or close to it. */
    private static final class Card {
        FrameLayout view;
        ImageView iv;
        TextView label;
        String art;
        boolean wanted;
    }

    /** A row on the page and its paging: how many TMDB pages it has, which titles it holds, its posters. */
    private static final class RowState {
        Streaming.Row src;
        HorizontalScrollView hs;
        LinearLayout strip;
        final Set<String> seen = new HashSet<>();
        final List<Card> cards = new ArrayList<>();
        int page = 1;
        boolean loading, done;
    }

    private int posterH() { return V.dp(132); }
    private int posterW() { return Math.round(posterH() * 2f / 3f); }

    private static String key(Nuvio.Item it) { return it.type + ":" + (it.tmdbId > 0 ? "" + it.tmdbId : it.imdbId); }

    private View section(Streaming.Row r) {
        if (r.items.isEmpty()) return null;
        TextView h = V.text(this, r.title, 12, 700, V.TEXT);
        LinearLayout.LayoutParams hp = lpm(U.WRAP, U.WRAP, 0, grid.getChildCount() == 0 ? 0 : 10, 0, 0);
        hp.leftMargin = V.dp(EDGE);
        grid.addView(h, hp);
        final RowState rs = new RowState();
        rs.src = r;
        rs.done = r.moreUrl == null;
        rs.hs = new HomeActivity.AnchoredRow(this);
        rs.hs.setHorizontalScrollBarEnabled(false);
        rs.hs.setHorizontalFadingEdgeEnabled(false);
        rs.hs.setFocusable(false);
        rs.strip = U.row(this);
        // Every card has a gap on its right, so the row's end padding is one gap shorter.
        rs.strip.setPadding(V.dp(EDGE), V.dp(8), V.dp(EDGE - GAP), V.dp(10));
        rs.hs.addView(rs.strip);
        grid.addView(rs.hs, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        rs.hs.setOnScrollChangeListener((v, x, y, ox, oy) -> pictures(rs));
        View first = null;
        for (Nuvio.Item it : r.items) {
            if (rs.cards.size() >= MAX_TITLES) break;
            View card = addCard(rs, it);
            if (first == null) first = card;
        }
        if (rs.cards.size() >= MAX_TITLES) rs.done = true;
        pictures(rs);
        return first;
    }

    /** Adds one title to the end of a row (skipping one the row already has); returns its card, or null. */
    private View addCard(final RowState rs, final Nuvio.Item it) {
        if (!rs.seen.add(key(it))) return null;
        items.add(it);
        final int i = items.size() - 1;
        final int pw = posterW(), ph = posterH();
        final Card c = posterCard(it, pw, ph);
        final int pos = rs.cards.size();
        rs.cards.add(c);
        c.view.setOnFocusChangeListener((v, has) -> {
            v.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f).setDuration(160)
                    .setInterpolator(new DecelerateInterpolator()).start();
            v.findViewWithTag("ring").setAlpha(has ? 1f : 0f);
            if (!has) return;
            pending = i;
            U.MAIN.removeCallbacks(showPending);
            U.MAIN.postDelayed(showPending, 220);
            if (pos >= rs.cards.size() - LOAD_AHEAD) loadMore(rs);
        });
        c.view.setOnClickListener(v -> Streaming.open(this, it));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(pw, ph);
        cp.rightMargin = V.dp(GAP);
        rs.strip.addView(c.view, cp);
        return c.view;
    }

    /** Quietly fetches the row's next TMDB page and adds its new titles at the end. Focus and sound stay as they are. */
    private void loadMore(final RowState rs) {
        if (rs.loading || rs.done) return;
        rs.loading = true;
        final int page = rs.page + 1;
        final android.content.Context app = getApplicationContext();
        U.IO.execute(() -> {
            final List<Nuvio.Item> got = Streaming.morePage(app, rs.src, page);
            U.MAIN.post(() -> {
                rs.loading = false;
                if (isFinishing() || isDestroyed()) return;
                if (got == null) return;   // offline: try again next time you get near the end
                rs.page = page;
                for (Nuvio.Item it : got) {
                    if (rs.cards.size() >= MAX_TITLES) break;
                    addCard(rs, it);
                }
                if (got.isEmpty() || page >= MAX_PAGES || rs.cards.size() >= MAX_TITLES) rs.done = true;
                pictures(rs);
            });
        });
    }

    /**
     * Loads the posters on screen and just ahead of it. In Reduced memory mode, posters scrolled well out of view
     * are let go and load again when you come back to them.
     */
    private void pictures(RowState rs) {
        int w = rs.hs.getWidth() > 0 ? rs.hs.getWidth() : getResources().getDisplayMetrics().widthPixels;
        int x = rs.hs.getScrollX(), step = posterW() + V.dp(GAP), start = V.dp(EDGE);
        int from = x - w / 2, to = x + w + w / 2;
        for (int k = 0; k < rs.cards.size(); k++) {
            Card c = rs.cards.get(k);
            int left = start + k * step;
            boolean near = left + step > from && left < to;
            if (near && !c.wanted) {
                c.wanted = true;
                final Card cc = c;
                Img.load(this, c.art, posterW(), b -> {
                    if (b != null && cc.wanted) { cc.iv.setImageBitmap(b); cc.label.setVisibility(View.GONE); }
                });
            } else if (!near && c.wanted && lowMem && (left + step < x - w * 2 || left > x + w * 3)) {
                c.wanted = false;
                c.iv.setImageDrawable(null);
                c.label.setVisibility(View.VISIBLE);
            }
        }
    }

    /** Tall poster card; focus lifts it slightly and draws a white outline. Its picture loads later (see pictures). */
    private Card posterCard(Nuvio.Item it, int w, int h) {
        final Card c = new Card();
        final FrameLayout card = new FrameLayout(this);
        card.setFocusable(true);
        card.setFocusableInTouchMode(true);
        card.setBackground(V.shape(0xFF181A20, 8, 0));
        card.setClipToOutline(true);
        final ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        card.addView(iv, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        final TextView t = V.text(this, it.title, 10, 600, U.alpha(V.TEXT, 0.8f));
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(3);
        card.addView(t, U.flp(U.MATCH, U.WRAP, Gravity.CENTER, 6, 0, 6, 0));
        final View ring = new View(this);
        ring.setTag("ring");
        ring.setBackground(V.shape(0x00000000, 8, 0));
        ((GradientDrawable) ring.getBackground()).setStroke(V.dp(1.5f), V.TEXT);
        ring.setAlpha(0f);
        card.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        card.setContentDescription(it.title);
        c.view = card;
        c.iv = iv;
        c.label = t;
        c.art = it.posterTall != null ? it.posterTall : it.cardArt();
        return c;
    }

    // ------------------------------------------------------------------ spotlight

    private void show(final int i) {
        if (i < 0 || i >= items.size() || i == shown) return;
        shown = i;
        final Nuvio.Item it = items.get(i);
        kicker.setText(L.s(this, "series".equals(it.type) ? R.string.series : R.string.film));
        titleText.setText(it.title);
        titleText.setVisibility(View.VISIBLE);
        titleLogo.setVisibility(View.GONE);
        titleLogo.setImageDrawable(null);
        final Img.Cb logoCb = bm -> {
            if (shown != i || bm == null) return;
            titleLogo.setImageBitmap(bm);
            titleLogo.setVisibility(View.VISIBLE);
            titleText.setVisibility(View.GONE);
        };
        if (!TextUtils.isEmpty(it.logo)) Img.loadFit(this, it.logo, V.dp(300), V.dp(78), logoCb);
        else if (it.tmdbId > 0) U.IO.execute(() -> {
            String l = Streaming.tmdbLogo(getApplicationContext(), it);
            if (l != null) U.MAIN.post(() -> { it.logo = l; Img.loadFit(this, l, V.dp(300), V.dp(78), logoCb); });
        });
        String m = it.meta(this);
        meta.setText(TextUtils.isEmpty(m) ? "" : m);
        U.gone(meta, TextUtils.isEmpty(m));
        desc.setText(it.desc == null ? "" : it.desc);
        info.setAlpha(0.35f);
        info.animate().alpha(1f).setDuration(260).setInterpolator(new DecelerateInterpolator()).withLayer().start();
        Img.load(this, Img.sized(it.art(), HomeActivity.wallSize(this)), HomeActivity.wallW(this), bm -> { if (shown == i && bm != null) showBack(bm); });
    }

    private void showBack(android.graphics.Bitmap bm) {
        final int next = backFront < 0 ? 0 : 1 - backFront;
        final int old = backFront;
        ImageView n = back[next];
        n.animate().cancel();
        n.setImageBitmap(bm);
        n.setAlpha(0f);
        n.animate().alpha(1f).setDuration(320).start();
        if (old >= 0) {
            final ImageView o = back[old];
            o.animate().cancel();
            o.animate().alpha(0f).setDuration(320).withEndAction(() -> { if (backFront != old) o.setImageDrawable(null); }).start();
        }
        backFront = next;
    }

    /** Vertical scroller that keeps the focused row's title at the top of the rows area. */
    static final class AnchoredScroll extends ScrollView {
        AnchoredScroll(Context c) { super(c); }
        @Override protected int computeScrollDeltaToGetChildRectOnScreen(Rect r) {
            if (getChildCount() == 0) return 0;
            int max = Math.max(0, getChildAt(0).getHeight() - getHeight());
            int target = Math.max(0, Math.min(max, r.top - V.dp(30)));
            return target - getScrollY();
        }
    }

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        Sfx.key(this, e);
        return super.dispatchKeyEvent(e);
    }
}
