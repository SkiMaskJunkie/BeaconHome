package com.beacon.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/** All apps, Veil-style: big app banners on a calm background, one alphabetical list. */
public class AllAppsActivity extends Activity {
    private LinearLayout list;
    private SharedPreferences prefs;
    private List<Apps.App> allApps = new java.util.ArrayList<>();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        U.init(this);
        V.init(this);
        prefs = U.prefs(this);
        FrameLayout root = new FrameLayout(this);
        this.root = root;
        root.setBackgroundColor(V.BG);
        View glow = Ui.gradient(this, GradientDrawable.Orientation.BL_TR, U.alpha(V.accent(), 0.10f), 0x00000000, 0x00000000);
        root.addView(glow, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setVerticalFadingEdgeEnabled(true);
        sv.setFadingEdgeLength(V.dp(30));
        sv.setClipToPadding(false);
        list = U.col(this);
        list.setPadding(V.dp(48), V.dp(34), V.dp(48), V.dp(40));
        list.setClipChildren(false);
        sv.addView(list, new FrameLayout.LayoutParams(U.MATCH, U.WRAP));
        root.addView(sv, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        setContentView(root);
        Sfx.attach(this);
        V.fit(this, 1);
        U.IO.execute(() -> {
            final List<Apps.App> apps = Apps.load(getApplicationContext());
            U.MAIN.post(() -> build(apps));
        });
    }

    private boolean loaded;
    private int restoreIdx = -1;

    /** Coming back from App info or an uninstall: drop apps that are gone (and show new ones) right away. */
    @Override protected void onResume() {
        super.onResume();
        if (!loaded) return;
        U.IO.execute(() -> {
            final List<Apps.App> apps = Apps.load(getApplicationContext());
            U.MAIN.post(() -> {
                if (isFinishing() || samePackages(apps, allApps)) return;
                int idx = 0, n = 0;
                for (int r = 1; r < list.getChildCount(); r++) {
                    ViewGroup row = (ViewGroup) list.getChildAt(r);
                    for (int c = 0; c < row.getChildCount(); c++) { if (row.getChildAt(c).hasFocus()) idx = n; n++; }
                }
                restoreIdx = idx;
                build(apps);
            });
        });
    }

    private static boolean samePackages(List<Apps.App> a, List<Apps.App> b) {
        if (a.size() != b.size()) return false;
        java.util.Set<String> s = new java.util.HashSet<>();
        for (Apps.App x : b) s.add(x.pkg);
        for (Apps.App x : a) if (!s.contains(x.pkg)) return false;
        return true;
    }

    private void build(List<Apps.App> apps) {
        loaded = true;
        list.removeAllViews();
        firstRow = null; // a rebuild (after an uninstall) makes new rows; the old top row is gone
        list.addView(V.text(this, L.s(this, R.string.all_apps), 24, 800, V.TEXT));
        allApps = apps;
        View first = null;
        List<Apps.App> sorted = new java.util.ArrayList<>(apps);
        java.util.Collections.sort(sorted, (x, y) -> x.label.compareToIgnoreCase(y.label));
        {
            List<Apps.App> in = sorted;
            ((LinearLayout.LayoutParams) list.getChildAt(0).getLayoutParams()).bottomMargin = V.dp(16);
            int per = 5, gap = V.dp(12);
            int w = (U.W - V.dp(96) - gap * (per - 1)) / per, ht = Math.round(w * 9f / 16f);
            LinearLayout row = null;
            for (int i = 0; i < in.size(); i++) {
                if (i % per == 0) {
                    row = U.row(this);
                    row.setClipChildren(false);
                    if (firstRow == null) firstRow = row;
                    LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
                    rp.bottomMargin = gap;
                    list.addView(row, rp);
                }
                View t = tile(in.get(i), w, ht);
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(w, ht);
                tp.rightMargin = i % per == per - 1 ? 0 : gap;
                row.addView(t, tp);
                if (first == null) first = t;
            }
        }
        if (restoreIdx >= 0) { // after an uninstall: keep the selection where it was (or on the last icon)
            List<View> tiles = new java.util.ArrayList<>();
            for (int r = 1; r < list.getChildCount(); r++) {
                ViewGroup row = (ViewGroup) list.getChildAt(r);
                for (int c = 0; c < row.getChildCount(); c++) tiles.add(row.getChildAt(c));
            }
            View target = tiles.isEmpty() ? null : tiles.get(Math.min(restoreIdx, tiles.size() - 1));
            restoreIdx = -1;
            if (target != null) first = target;
        }
        if (first != null) { final View f = first; f.post(f::requestFocus); }
    }

    private FrameLayout root;
    private View limitNotice;

    /** "Only 10 apps on Home": an error sound from the sound scheme and a themed pill that fades away. */
    private void showLimit() {
        Sfx.error();
        if (limitNotice != null) root.removeView(limitNotice);
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(V.dp(16), 0, V.dp(20), 0);
        pill.setBackground(V.shape(V.MENU_PANEL, 22, V.MENU_PANEL_LINE));
        pill.setElevation(V.dpf(6));
        Icon ic = new Icon(this, Icon.PIN);
        ic.setColor(V.accent());
        pill.addView(ic, new LinearLayout.LayoutParams(V.dp(14), V.dp(14)));
        TextView tv = V.text(this, L.s(this, R.string.pin_limit, Apps.MAX_PINNED), 12.5f, 600, V.TEXT);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(U.WRAP, U.WRAP);
        tp.leftMargin = V.dp(10);
        pill.addView(tv, tp);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(U.WRAP, V.dp(44), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = V.dp(40);
        root.addView(pill, lp);
        limitNotice = pill;
        pill.setAlpha(0f);
        pill.setTranslationY(V.dpf(12));
        pill.animate().alpha(1f).translationY(0).setDuration(220).start();
        final View me = pill;
        U.MAIN.postDelayed(() -> {
            if (limitNotice != me) return;
            me.animate().alpha(0f).setDuration(260).withEndAction(() -> { root.removeView(me); if (limitNotice == me) limitNotice = null; }).start();
        }, 2800);
    }

    private View firstRow;

    private View tile(final Apps.App a, int w, int h) {
        final FrameLayout t = new FrameLayout(this);
        t.setFocusable(true);
        t.setFocusableInTouchMode(true);
        V.round(t, 14);
        if (a.banner != null) {
            t.setBackgroundColor(0xFF1A1C22);
            ImageView iv = V.image(this, ImageView.ScaleType.CENTER_CROP);
            iv.setImageDrawable(Apps.bannerFor(this, a, w, h));
            t.addView(iv, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        } else {
            t.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[] {U.mix(a.color, 0xFFFFFFFF, 0.1f), U.mix(a.color, 0xFF000000, 0.5f)}));
            ImageView iv = V.image(this, ImageView.ScaleType.FIT_CENTER);
            iv.setImageDrawable(a.icon);
            int is = Math.round(h * 0.42f);
            t.addView(iv, U.flp(is, is, Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, h * 0.14f / U.k, 0, 0));
            TextView tv = V.text(this, a.label, 12, 600, V.TEXT);
            tv.setGravity(Gravity.CENTER);
            V.ellipsize(tv);
            t.addView(tv, U.flp(U.MATCH, U.WRAP, Gravity.BOTTOM, 8, 0, 8, 9));
        }
        if (a.sourceIcon != null) t.addView(Shortcuts.badge(this, a.sourceIcon, 22), U.flp(V.dp(22), V.dp(22), Gravity.TOP | Gravity.START, 7, 7, 0, 0));
        // Veil's pin badge: a small accent circle with a pin, top right, on apps pinned to Home.
        final FrameLayout badge = new FrameLayout(this);
        badge.setBackground(V.shape(V.accent(), 10, 0));
        Icon pinIc = new Icon(this, Icon.PIN);
        pinIc.setColor(V.INK);
        badge.addView(pinIc, U.flp(V.dp(11), V.dp(11), Gravity.CENTER));
        t.addView(badge, U.flp(V.dp(20), V.dp(20), Gravity.TOP | Gravity.END, 0, 7, 7, 0));
        badge.setVisibility(Apps.isPinned(this, allApps, a.pkg) ? View.VISIBLE : View.GONE);
        final View ring = new View(this);
        GradientDrawable g = V.shape(0, 14, 0);
        g.setStroke(V.dp(2), V.TEXT);
        ring.setBackground(g);
        ring.setAlpha(0f);
        t.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        t.setOnFocusChangeListener((v, has) -> {
            v.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f).translationZ(has ? V.dpf(12) : 0)
                    .setDuration(160).setInterpolator(new DecelerateInterpolator()).start();
            ring.animate().alpha(has ? 1f : 0f).setDuration(140).start();
        });
        // Up from the top row goes back to Home.
        t.setOnKeyListener((v, keyCode, ev) -> {
            if (keyCode != KeyEvent.KEYCODE_DPAD_UP || v.getParent() != firstRow) return false;
            if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) finish();
            return true;
        });
        t.setOnClickListener(v -> Apps.launch(this, a));
        t.setOnLongClickListener(v -> {
            final boolean pinned = Apps.isPinned(this, allApps, a.pkg);
            ActionSheet sheet = new ActionSheet(this, a.label);
            if (pinned) sheet.add(L.s(this, R.string.unpin_home), Icon.UNPIN, () -> { Apps.unpin(this, allApps, a.pkg); badge.setVisibility(View.GONE); });
            else sheet.add(L.s(this, R.string.pin_home), Icon.PIN, () -> { if (Apps.pin(this, allApps, a.pkg)) badge.setVisibility(View.VISIBLE); else showLimit(); });
            sheet.add(L.s(this, R.string.open), Icon.PLAY, () -> Apps.launch(this, a));
            sheet.add(L.s(this, R.string.app_info), Icon.INFO, () -> Apps.start(this, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.sourcePkg()))));
            if (a.shortcut != null) sheet.add(L.s(this, R.string.remove_shortcut), Icon.UNPIN, () -> { Shortcuts.remove(this, allApps, a); recreate(); });
            else sheet.add(L.s(this, R.string.hide), Icon.EYE, () -> { prefs.edit().putBoolean("hide_" + a.pkg, true).apply(); recreate(); });
            sheet.show();
            return true;
        });
        t.setContentDescription(a.label);
        return t;
    }

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        Sfx.key(this, e);
        return super.dispatchKeyEvent(e);
    }
}
