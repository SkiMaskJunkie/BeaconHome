package com.beacon.home;

import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * The setup wizard: a few first-time choices on a fresh install (never after an update), and again from
 * Menu > System > Run setup again. Every step can be skipped, and each choice is the same setting the menu
 * changes, so Home updates behind the wizard as you pick. Steps that are already done (beacon is the Home
 * screen, Nuvio Beacon is installed, every extra app is installed) are left out.
 */
final class Setup {
    static final String P_DONE = "setup_done";        // per device: the wizard has been finished or skipped
    static final String P_PENDING = "setup_pending";  // a fresh install that hasn't finished the wizard yet
    static final String P_STEP = "setup_step";        // where to carry on if beacon restarts mid-setup
    private static final String P_DOCK_KEPT = "dock_default_kept";

    /** New installs get the Circles dock; existing users keep the Pills dock they've been using. */
    static final int DOCK_DEFAULT = 1;

    private static final String WELCOME = "welcome", HOME = "home", NUVIO = "nuvio", VIEW = "view", COLORS = "colors",
            ROW = "row", WEATHER = "weather", ADS = "ads", APPS = "apps", NP = "np", SS = "ss", DONE = "done";

    /** While the wizard is up, Home's screensaver timer waits. */
    static boolean showing;

    private Setup() {}

    // ------------------------------------------------------------------ when it shows

    /**
     * True only on a fresh install that hasn't finished setup. An update (or a user who had beacon before
     * this existed) is marked done straight away, and keeps the dock style it had.
     */
    static boolean shouldShow(Context c) {
        SharedPreferences p = U.prefs(c);
        if (p.getBoolean(P_DONE, false)) return false;
        if (p.getBoolean(P_PENDING, false)) return true;
        boolean fresh = false;
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            fresh = pi.firstInstallTime == pi.lastUpdateTime;
        } catch (Throwable ignored) {}
        if (fresh) {
            p.edit().putBoolean(P_PENDING, true).apply();
            return true;
        }
        p.edit().putBoolean(P_DONE, true).apply();
        return false;
    }

    /** Before the dock default changed to Circles: an existing install that never picked a dock style keeps Pills. */
    static void keepOldDock(Context c) {
        SharedPreferences base = c.getSharedPreferences("home", Context.MODE_PRIVATE);
        if (base.getBoolean(P_DOCK_KEPT, false)) return;
        SharedPreferences.Editor e = base.edit().putBoolean(P_DOCK_KEPT, true);
        boolean fresh = false;
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            fresh = pi.firstInstallTime == pi.lastUpdateTime;
        } catch (Throwable ignored) {}
        if (!fresh && !base.contains("app_style")) e.putInt("app_style", 0);
        e.apply();
    }

    /** A device with little memory, where the wizard suggests Reduced memory mode. */
    static boolean weakDevice(Context c) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            if (am.isLowRamDevice()) return true;
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.totalMem > 0 && mi.totalMem < 2600L * 1024 * 1024; // 2 GB devices report ~1.8-2.0 GB
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ the wizard

    static void show(HomeActivity h) { new Setup.Run(h).open(); }

    private static final class Run {
        final HomeActivity h;
        final SharedPreferences prefs;
        final List<String> steps = new ArrayList<>();
        Dialog d;
        FrameLayout root;
        View footerRow;
        String cur;
        // More apps: which ones are ticked
        /** Apps whose install has started from the Apps step (they show INSTALLING until they're in). */
        final java.util.Set<String> started = new java.util.HashSet<>();
        /** The Apps step's install button, while there is one; Down from it goes to Continue. */
        View appsInstall;
        /** Tag of the view to focus after the next build, in place of the step's first view. */
        String focusTag;
        boolean wantNuvio = true, wantLive = true, wantTube = true, wantIptv = false, wantTizen = false;

        Run(HomeActivity h) {
            this.h = h;
            this.prefs = U.prefs(h);
        }

        String t(int id, Object... a) { return L.s(h, id, a); }

        void open() {
            steps.clear();
            steps.add(HOME);   // always; when beacon is already Home it's ticked and Continue is selected
            steps.add(APPS);   // always: Nuvio Beacon first, then our other apps (installed ones are marked)
            steps.add(VIEW);
            steps.add(COLORS);
            steps.add(ROW);
            steps.add(WEATHER);
            steps.add(ADS);
            steps.add(NP);   // Now playing, just before the screensaver (it changes the screensaver too)
            steps.add(SS);

            d = new Dialog(h, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
            Window w = d.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.setDimAmount(0f);
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            }
            root = new FrameLayout(h);
            d.setContentView(root);
            d.setCancelable(false);
            final boolean[] armed = {false};
            d.setOnKeyListener((dlg, keyCode, ev) -> {
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && ev.getAction() == KeyEvent.ACTION_DOWN && intoFooter()) return true;
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    if (ev.getAction() == KeyEvent.ACTION_UP) back();
                    return true;
                }
                // The OK press that opened the wizard (Run setup again) mustn't also press its first button
                boolean select = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                        || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_BUTTON_A;
                if (armed[0] || !select) return false;
                if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) { armed[0] = true; return false; }
                if (ev.getAction() == KeyEvent.ACTION_UP) armed[0] = true;
                return true;
            });
            d.setOnDismissListener(x -> { showing = false; h.setupSamples(false); h.setupClosed(); });
            showing = true;
            h.setupTopBar();
            root.getViewTreeObserver().addOnWindowFocusChangeListener(has -> {
                if (!has || cur == null) return;
                View f = root.findFocus();
                Object tag = f == null ? null : f.getTag();
                refresh(tag instanceof String ? (String) tag : null);
            });
            d.show();
            Sfx.watch(d.getWindow());
            String saved = prefs.getString(P_STEP, WELCOME);
            go(steps.contains(saved) || DONE.equals(saved) ? saved : WELCOME);
        }

        void finish() {
            prefs.edit().putBoolean(P_DONE, true).remove(P_PENDING).remove(P_STEP).apply();
            if (d != null) d.dismiss();
        }

        void next() {
            int i = steps.indexOf(cur);
            go(WELCOME.equals(cur) ? (steps.isEmpty() ? DONE : steps.get(0)) : i >= 0 && i + 1 < steps.size() ? steps.get(i + 1) : DONE);
        }

        void back() {
            if (WELCOME.equals(cur)) { finish(); return; }
            int i = steps.indexOf(cur);
            if (DONE.equals(cur)) i = steps.size();
            go(i <= 0 ? WELCOME : steps.get(i - 1));
        }

        void go(String step) {
            cur = step;
            h.setupSamples(VIEW.equals(step));
            if (!APPS.equals(step)) started.clear();   // coming back later shows what actually got installed
            prefs.edit().putString(P_STEP, step).apply();
            build();
        }

        /** Rebuilds the current step (also after the language changes). */
        void build() {
            if (d == null || !d.isShowing()) return;
            root.removeAllViews();
            footerRow = null;
            appsInstall = null;
            boolean preview = VIEW.equals(cur) || COLORS.equals(cur) || ROW.equals(cur);
            // Most steps sit on a dark backdrop; the look steps leave Home showing on the left as a live preview.
            int bg = V.BG | 0xFF000000;
            if (preview) {
                root.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[] {0x00000000, U.alpha(bg, 0.55f), U.alpha(bg, 0.96f), U.alpha(bg, 0.98f)}));
            } else if (WELCOME.equals(cur)) {
                root.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[] {U.alpha(bg, 0.98f), U.alpha(bg, 0.9f), U.alpha(bg, 0.45f)}));
            } else {
                root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                        new int[] {U.alpha(bg, 0.97f), U.alpha(U.mix(bg, 0xFF000000, 0.35f), 0.98f)}));
            }
            root.addView(header(), new FrameLayout.LayoutParams(U.MATCH, U.WRAP, Gravity.TOP));

            LinearLayout col = U.col(h);
            FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(V.dp(preview ? 390 : 340), U.WRAP, preview ? Gravity.END : Gravity.START);
            cp.topMargin = V.dp(preview ? 84 : 92);
            if (preview) cp.rightMargin = V.dp(60); else cp.leftMargin = V.dp(60);
            root.addView(col, cp);

            LinearLayout side = null;
            if (!preview && !WELCOME.equals(cur)) {
                side = U.col(h);
                FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(V.dp(420), U.WRAP, Gravity.END);
                sp.topMargin = V.dp(92);
                sp.rightMargin = V.dp(60);
                root.addView(side, sp);
            }

            View first;
            switch (cur) {
                case HOME: first = stepHome(col, side); break;
                case VIEW: first = stepView(col); break;
                case COLORS: first = stepColors(col); break;
                case ROW: first = stepRow(col); break;
                case WEATHER: first = stepWeather(col); break;
                case ADS: first = stepAds(col, side); break;
                case APPS: first = stepApps(col, side); break;
                case NP: first = stepNowPlaying(col, side); break;
                case SS: first = stepScreensaver(col, side); break;
                case DONE: first = stepDone(col, side); break;
                default: first = stepWelcome(col); break;
            }
            if (side != null && side.getChildCount() == 0) root.removeView(side);
            if (!WELCOME.equals(cur) && !DONE.equals(cur)) root.addView(footer(preview), footerLp(preview));
            View cont = root.findViewWithTag("continue");
            if (appsInstall != null && cont != null) {
                // Apps: Down from the install button goes to Continue
                if (cont.getId() == View.NO_ID) cont.setId(View.generateViewId());
                appsInstall.setNextFocusDownId(cont.getId());
            }
            if (focusTag != null) {
                View ft = root.findViewWithTag(focusTag);
                if (ft != null) first = ft;
                focusTag = null;
            }
            V.unclipAll(root);
            final View f = first;
            if (f != null) f.post(f::requestFocus);
        }

        // ------------------------------------------------------------------ pieces

        View header() {
            LinearLayout row = new LinearLayout(h);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(V.dp(60), V.dp(30), V.dp(60), 0);
            Icon mark = new Icon(h, Icon.COMPASS);
            mark.setColor(V.TEXT);
            row.addView(mark, new LinearLayout.LayoutParams(V.dp(20), V.dp(20)));
            // "beacon" and "setup" sit on one baseline
            LinearLayout words = new LinearLayout(h);
            words.addView(V.text(h, "beacon", 14, 700, V.TEXT));
            TextView s = V.dim(V.text(h, t(R.string.setup_word), 11, 500, V.TEXT), 0.6f);
            words.addView(s, lp(U.WRAP, U.WRAP, 5, 0, 0, 0));
            row.addView(words, lp(U.WRAP, U.WRAP, 8, 0, 0, 0));
            int n = steps.indexOf(cur);
            if (n >= 0) {
                View gap = new View(h);
                row.addView(gap, new LinearLayout.LayoutParams(0, 1, 1f));
                row.addView(V.dim(V.text(h, t(R.string.setup_step, n + 1, steps.size()), 9.5f, 500, V.TEXT), 0.6f), lp(U.WRAP, U.WRAP, 0, 0, 10, 0));
                for (int i = 0; i < steps.size(); i++) {
                    View bar = new View(h);
                    bar.setBackground(V.shape(i <= n ? V.accent() : 0x29FFFFFF, 2, 0));
                    row.addView(bar, lp(V.dp(20), V.dp(3), i == 0 ? 0 : 4, 0, 0, 0));
                }
            }
            return row;
        }

        /** Down from the step into the footer lands on Continue, whichever footer button is nearest. */
        boolean intoFooter() {
            if (footerRow == null) return false;
            View f = root.findFocus();
            if (f == null || isIn(f, footerRow)) return false;
            View n = android.view.FocusFinder.getInstance().findNextFocus(root, f, View.FOCUS_DOWN);
            if (n == null || !isIn(n, footerRow)) return false;
            View c = footerRow.findViewWithTag("continue");
            if (c == null) return false;
            c.requestFocus();
            return true;
        }

        static boolean isIn(View v, View group) {
            for (View x = v; x != null; x = x.getParent() instanceof View ? (View) x.getParent() : null) if (x == group) return true;
            return false;
        }

        View footer(boolean preview) {
            LinearLayout row = new LinearLayout(h);
            footerRow = row;
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(small(t(R.string.back), Icon.LEFT, this::back), lp(U.WRAP, V.dp(26), 0, 0, 0, 0));
            // Picking an option only changes it; Continue moves on, so people can try the choices first
            LinearLayout c = small(t(R.string.setup_continue), Icon.RIGHT, this::next);
            c.setTag("continue");
            row.addView(c, lp(U.WRAP, V.dp(26), 8, 0, 0, 0));
            row.addView(small(t(R.string.setup_skip_setup), 0, () -> go(DONE)), lp(U.WRAP, V.dp(26), 8, 0, 0, 0));
            return row;
        }

        FrameLayout.LayoutParams footerLp(boolean preview) {
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(U.WRAP, U.WRAP, Gravity.BOTTOM | (preview ? Gravity.END : Gravity.START));
            p.bottomMargin = V.dp(26);
            if (preview) p.rightMargin = V.dp(60); else p.leftMargin = V.dp(60);
            return p;
        }

        void heading(LinearLayout col, int kicker, String title, String sub) {
            boolean preview = VIEW.equals(cur) || COLORS.equals(cur) || ROW.equals(cur);
            if (kicker != 0) col.addView(V.caps(h, t(kicker), 9, V.accent()), lp(U.WRAP, U.WRAP, 0, 0, 0, 8));
            TextView tt = V.text(h, title, preview ? 22 : 26, 800, V.TEXT);
            tt.setLineSpacing(0, 1.05f);
            col.addView(tt, lp(U.MATCH, U.WRAP, 0, 0, 0, 8));
            if (sub != null) {
                TextView st = V.dim(V.text(h, sub, 12, 500, V.TEXT), 0.7f);
                st.setLineSpacing(0, 1.3f);
                col.addView(st, lp(U.MATCH, U.WRAP, 0, 0, 0, 16));
            }
        }

        /** A big choice button: icon, title, optional line under it, optional tag, and a tick when it's the current choice. */
        LinearLayout option(int icon, String title, String sub, String tag, boolean chosen, Runnable r) {
            final LinearLayout p = V.pill(h, sub == null ? 36 : 44, 14, 14, V.ROW);
            if (icon != 0) {
                Icon ic = new Icon(h, icon);
                p.addView(ic, lp(V.dp(14), V.dp(14), 0, 0, 10, 0));
            }
            LinearLayout tx = U.col(h);
            TextView tt = V.text(h, title, 12.5f, 700, V.TEXT);
            V.ellipsize(tt);
            tx.addView(tt);
            if (sub != null) {
                TextView st = V.dim(V.text(h, sub, 9.5f, 500, V.TEXT), 0.7f);
                V.ellipsize(st);
                tx.addView(st, lp(U.WRAP, U.WRAP, 0, 2, 0, 0));
            }
            p.addView(tx, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
            if (tag != null) {
                TextView tg = V.caps(h, tag, 7.5f, V.TEXT);
                tg.setPadding(V.dp(7), V.dp(3), V.dp(7), V.dp(3));
                tg.setBackground(V.shape(0x1FFFFFFF, 10, 0));
                p.addView(tg, lp(U.WRAP, U.WRAP, 8, 0, 0, 0));
            }
            if (chosen) {
                Icon ck = new Icon(h, Icon.CHECK);
                p.addView(ck, lp(V.dp(13), V.dp(13), 8, 0, 0, 0));
            }
            V.tint(p, V.TEXT);
            p.setTag("opt#" + title);
            p.setOnClickListener(v -> {
                Sfx.select();
                String was = cur;
                Object key = p.getTag();   // read now: some steps retag their options
                r.run();
                if (was.equals(cur)) refresh(key instanceof String ? (String) key : null);
            });
            return p;
        }

        /** Redraws the step (ticks follow the new choice) and puts focus back on [tag]. */
        void refresh(String tag) {
            if (d == null || !d.isShowing()) return;
            build();
            View f = tag == null ? null : root.findViewWithTag(tag);
            if (f != null) f.post(f::requestFocus);
        }

        View addOption(LinearLayout col, int icon, String title, String sub, String tag, boolean chosen, Runnable r) {
            LinearLayout o = option(icon, title, sub, tag, chosen, r);
            col.addView(o, lp(U.MATCH, o.getLayoutParams().height, 0, 0, 0, 8));
            return o;
        }

        LinearLayout small(String label, int icon, Runnable r) {
            LinearLayout p = V.pill(h, 26, icon != 0 ? 8 : 12, 12, 0x14FFFFFF);
            if (icon != 0) p.addView(new Icon(h, icon), lp(V.dp(11), V.dp(11), 0, 0, 5, 0));
            p.addView(V.text(h, label, 10, 600, V.TEXT));
            V.tint(p, V.TEXT);
            p.setOnClickListener(v -> { Sfx.select(); r.run(); });
            return p;
        }

        /** A labelled row of chips; the current one has a tick. */
        View chips(LinearLayout col, String label, String[] names, int sel, java.util.function.IntConsumer pick) {
            LinearLayout row = new LinearLayout(h);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView lt = V.dim(V.text(h, label, 10.5f, 600, V.TEXT), 0.7f);
            row.addView(lt, new LinearLayout.LayoutParams(V.dp(70), U.WRAP));
            View first = null;
            for (int i = 0; i < names.length; i++) {
                final int idx = i;
                // same size as the Back / Continue / Skip setup buttons
                LinearLayout c = V.pill(h, 26, i == sel ? 8 : 12, 12, V.ROW);
                if (i == sel) c.addView(new Icon(h, Icon.CHECK), lp(V.dp(11), V.dp(11), 0, 0, 5, 0));
                c.addView(V.text(h, names[i], 10, 600, V.TEXT));
                V.tint(c, V.TEXT);
                c.setOnClickListener(v -> { Sfx.select(); pick.accept(idx); V.loadTheme(h); build(); refocusChip(label, idx); });
                c.setTag(label + "#" + i);
                row.addView(c, lp(U.WRAP, V.dp(26), i == 0 ? 0 : 6, 0, 0, 0));
                if (i == sel || first == null) first = c;
            }
            col.addView(row, lp(U.MATCH, U.WRAP, 0, 0, 0, 8));
            return first;
        }

        void refocusChip(String label, int idx) {
            final View v = root.findViewWithTag(label + "#" + idx);
            if (v != null) v.post(v::requestFocus);
        }

        void note(LinearLayout col, String s) {
            TextView n = V.dim(V.text(h, s, 9.5f, 500, V.TEXT), 0.6f);
            n.setLineSpacing(0, 1.3f);
            col.addView(n, lp(U.MATCH, U.WRAP, 0, 6, 0, 0));
        }

        // ------------------------------------------------------------------ steps

        View stepWelcome(LinearLayout col) {
            col.addView(new PulseMark(h), lp(V.dp(76), V.dp(76), 0, 10, 0, 14));
            TextView tt = V.text(h, t(R.string.setup_welcome), 34, 800, V.TEXT);
            col.addView(tt, lp(U.MATCH, U.WRAP, 0, 0, 0, 10));
            TextView st = V.dim(V.text(h, t(R.string.setup_welcome_sub), 12.5f, 500, V.TEXT), 0.7f);
            st.setLineSpacing(0, 1.3f);
            col.addView(st, lp(U.MATCH, U.WRAP, 0, 0, 0, 18));
            View first = addOption(col, Icon.PLAY, t(R.string.setup_start), null, null, false, this::next);
            addOption(col, Icon.RIGHT, t(R.string.setup_skip_all), null, null, false, this::finish);
            LinearLayout lang = small(t(R.string.setup_language, L.name(h, L.code(h))), Icon.GLOBE, () -> {
                String c = L.code(h);
                ActionSheet sh = new ActionSheet(h, t(R.string.language));
                for (final String code : L.CODES) {
                    sh.add((code.equals(c) ? "\u2713 " : "") + L.name(h, code), Icon.GLOBE, () -> {
                        if (code.equals(L.code(h))) return;
                        L.set(h, code);
                        U.MAIN.postDelayed(this::build, 150);
                    });
                }
                sh.show();
            });
            col.addView(lang, lp(U.WRAP, U.WRAP, 0, 6, 0, 0));
            return first;
        }

        View stepHome(LinearLayout col, LinearLayout side) {
            heading(col, R.string.setup_home_kicker, t(R.string.setup_home_title), t(R.string.setup_home_sub));
            boolean done = h.beaconIsHome() || HomeButtonService.helperOn(h);
            View first = addOption(col, Icon.COMPASS, t(R.string.setup_home_go), t(R.string.setup_home_go_sub),
                    done ? t(R.string.setup_home_done) : null, done,
                    h::switchHomeScreen);   // its own dialogs; the helper install then opens Accessibility
            note(col, t(R.string.setup_home_note));
            if (done && focusTag == null) focusTag = "continue";   // nothing to do here: straight on
            // The remote's Home button leading to beacon
            final ImageView pic = new ImageView(h);
            pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
            V.round(pic, 16);
            side.addView(pic, new LinearLayout.LayoutParams(U.MATCH, V.dp(420 * 725 / 840f)));
            Img.load(h, "asset:setup-home-button.jpg", V.dp(420), b -> { if (b != null) pic.setImageBitmap(b); });
            return first;
        }

        View stepView(LinearLayout col) {
            heading(col, R.string.page_look, t(R.string.setup_view_title), t(R.string.setup_view_sub));
            // Circles first: it's the default
            final int[] order = {1, 0, 2};
            String[] names = {t(R.string.style_circles), t(R.string.style_pills), t(R.string.style_cards)};
            int cw = prefs.getInt("cw_style", prefs.getBoolean("cw_rings", true) ? 1 : 0);
            int dock = prefs.getInt("app_style", DOCK_DEFAULT);
            View first = chips(col, t(R.string.cw), names, idxOf(order, cw), i -> { prefs.edit().putInt("cw_style", order[i]).apply(); h.setupChangedCw(); });
            chips(col, t(R.string.cwt_titles), new String[] {t(R.string.cwt_text), t(R.string.cwt_white), t(R.string.cwt_color)},
                    Math.max(0, Math.min(2, prefs.getInt("cw_titles", 1))), i -> { prefs.edit().putInt("cw_titles", i).apply(); h.setupChangedCw(); });
            chips(col, t(R.string.setup_dock), names, idxOf(order, dock), i -> prefs.edit().putInt("app_style", order[i]).apply());
            return first;
        }

        View stepColors(LinearLayout col) {
            heading(col, R.string.page_look, t(R.string.setup_colors_title), t(R.string.setup_colors_sub));
            String mode = V.themeMode(h);
            View first = addOption(col, Icon.NUVIO, t(R.string.setup_th_nuvio), t(R.string.setup_th_nuvio_sub), null, "nuvio".equals(mode),
                    () -> { prefs.edit().putString("theme_mode", "nuvio").apply(); rebuildKeep(0); });
            View art = addOption(col, Icon.WALL, t(R.string.setup_th_art), t(R.string.setup_th_art_sub), null, "artwork".equals(mode),
                    () -> { prefs.edit().putString("theme_mode", "artwork").apply(); rebuildKeep(1); });
            View choose = addOption(col, Icon.SLIDERS, t(R.string.setup_th_choose), t(R.string.setup_th_choose_sub), null, "choose".equals(mode),
                    () -> { prefs.edit().putString("theme_mode", "choose").apply(); rebuildKeep(2); });
            first.setTag("opt#0");
            art.setTag("opt#1");
            choose.setTag("opt#2");
            if ("choose".equals(mode)) {
                // the eight themes, as dots
                LinearLayout dots = new LinearLayout(h);
                dots.setGravity(Gravity.CENTER_VERTICAL);
                String curTheme = prefs.getString("theme", "ember");
                for (final String[] th : V.THEMES) {
                    final View dot = new View(h);
                    final int c = Color.parseColor(th[3]);
                    final boolean on = th[0].equals(curTheme);
                    dot.setFocusable(true);
                    dot.setFocusableInTouchMode(true);
                    dot.setBackground(dotShape(c, on, false));
                    dot.setOnFocusChangeListener((v, has) -> v.setBackground(dotShape(c, on, has)));
                    dot.setOnClickListener(v -> {
                        Sfx.select();
                        prefs.edit().putString("theme", th[0]).apply();
                        V.loadTheme(h);
                        build();
                        View f = root.findViewWithTag("dot#" + th[0]);
                        if (f != null) f.post(f::requestFocus);
                    });
                    dot.setTag("dot#" + th[0]);
                    dot.setContentDescription(th[1]);
                    dots.addView(dot, lp(V.dp(22), V.dp(22), 0, 0, 10, 0));
                }
                col.addView(dots, lp(U.MATCH, U.WRAP, 4, 2, 0, 12));
            }
            chips(col, t(R.string.surface), new String[] {t(R.string.surf_glass), t(R.string.surf_smoke), t(R.string.surf_slate)},
                    Math.max(0, Math.min(2, prefs.getInt("surface", 0))), i -> prefs.edit().putInt("surface", i).apply());
            chips(col, t(R.string.setup_highlight), new String[] {t(R.string.focus_glow), t(R.string.focus_fill)},
                    prefs.getBoolean("focus_glow", true) ? 0 : 1, i -> prefs.edit().putBoolean("focus_glow", i == 0).apply());
            return first;
        }

        GradientDrawable dotShape(int c, boolean on, boolean focused) {
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(c);
            if (focused || on) g.setStroke(V.dp(focused ? 3 : 2), focused ? 0xFFFFFFFF : 0x99FFFFFF);
            return g;
        }

        /** Theme choices rebuild the step (the colour changes everything); focus goes back to the button pressed. */
        void rebuildKeep(int idx) {
            V.loadTheme(h);
            build();
            View v = root.findViewWithTag("opt#" + idx);
            final View f = v;
            if (f != null) f.post(f::requestFocus);
        }

        View stepRow(LinearLayout col) {
            heading(col, R.string.setup_row_kicker, t(R.string.setup_row_title), t(R.string.setup_row_sub, t(R.string.page_rows)));
            boolean off = prefs.getBoolean("svc_off", false);
            String src = prefs.getString(NuvioCollections.P_SRC, "");
            boolean app = src.startsWith("ch:");
            String name = prefs.getString(NuvioCollections.P_SRC_TITLE, "");
            View first = addOption(col, Icon.NUVIO, t(R.string.svc_header), t(R.string.setup_row_svc_sub), t(R.string.setup_plays_nuvio), !off && TextUtils.isEmpty(src),
                    () -> h.setSvcRow(false, "", ""));
            addOption(col, Icon.APPS, t(R.string.setup_row_coll), !off && !app && !src.isEmpty() && !name.isEmpty() ? name : t(R.string.setup_row_coll_sub), null,
                    !off && !app && !src.isEmpty(), h::chooseCollection);
            addOption(col, Icon.GRID4, t(R.string.setup_row_app), !off && app && !name.isEmpty() ? name : t(R.string.setup_row_app_sub), null,
                    !off && app, h::chooseChannel);
            addOption(col, Icon.EYE, t(R.string.setup_row_none), t(R.string.setup_row_none_sub), null, off,
                    () -> h.setSvcRow(true, null, null));
            return first;
        }

        /** Home's clock and weather, where Home has them, kept in step while this step is up. */
        void topPreview() {
            LinearLayout mid = new LinearLayout(h);
            mid.setGravity(Gravity.CENTER_VERTICAL);
            final TextView clock = V.text(h, "", 17, 400, V.TEXT);
            clock.setLetterSpacing(0.02f);
            mid.addView(clock);
            final Icon wi = new Icon(h, Icon.SUN);
            wi.setColor(U.alpha(V.TEXT, 0.9f));
            mid.addView(wi, lp(V.dp(14), V.dp(14), 12, 0, 4, 0));
            final TextView wt = V.text(h, "", 14, 400, U.alpha(V.TEXT, 0.9f));
            mid.addView(wt);
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(U.WRAP, V.dp(34), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            p.topMargin = V.dp(26 + (V.edge(h) - 48) / 2f);
            root.addView(mid, p);
            final Runnable[] sync = new Runnable[1];
            sync[0] = () -> {
                if (mid.getParent() == null || d == null || !d.isShowing()) return;
                clock.setText(h.clockText());
                int type = h.weatherIconType();
                wi.setVisibility(type == 0 ? View.GONE : View.VISIBLE);
                if (type != 0) wi.setType(type);
                wt.setText(h.weatherTemp());
                mid.postDelayed(sync[0], 500);
            };
            sync[0].run();
        }

        View stepWeather(LinearLayout col) {
            topPreview();
            heading(col, R.string.setup_wx_kicker, t(R.string.setup_wx_title), t(R.string.setup_wx_sub));
            boolean on = prefs.getBoolean("weather", true);
            String city = prefs.getString("wx_city", "");
            View first = addOption(col, Icon.SUN, t(R.string.setup_wx_show), TextUtils.isEmpty(city) ? t(R.string.setup_wx_auto) : t(R.string.setup_wx_near, city), null, on,
                    () -> { prefs.edit().putBoolean("weather", true).apply(); h.loadWeather(); });
            addOption(col, Icon.PIN, t(R.string.setup_wx_change), t(R.string.setup_wx_change_sub), null, false, h::editWeatherCity);
            addOption(col, Icon.EYE, t(R.string.setup_wx_none), null, null, !on,
                    () -> { prefs.edit().putBoolean("weather", false).apply(); h.loadWeather(); });
            chips(col, t(R.string.wx_unit), new String[] {"\u00b0F", "\u00b0C"}, prefs.getBoolean("wx_celsius", false) ? 1 : 0,
                    i -> { prefs.edit().putBoolean("wx_celsius", i == 1).apply(); h.loadWeather(); });
            return first;
        }

        View stepAds(LinearLayout col, LinearLayout side) {
            heading(col, R.string.setup_ad_kicker, t(R.string.setup_ad_title), t(R.string.setup_ad_sub));
            String m = AdBlock.mode(h);
            View first = addOption(col, Icon.SHIELD, t(R.string.adguard_name), t(R.string.setup_ad_adguard_sub), t(R.string.setup_recommended), AdBlock.ADGUARD.equals(m), () -> {
                if (!AdBlock.ADGUARD.equals(AdBlock.mode(h))) h.applyAdBlock(AdBlock.ADGUARD, "", "");
            });
            addOption(col, Icon.SHIELD, t(R.string.setup_ad_nextdns), t(R.string.setup_ad_nextdns_sub), null, AdBlock.NEXTDNS.equals(m), h::editNextDns);
            addOption(col, Icon.SHIELD, t(R.string.setup_ad_agme), t(R.string.setup_ad_agme_sub), null, AdBlock.ADGUARD_ME.equals(m), h::editAdGuard);
            addOption(col, Icon.SHIELD_OFF, t(R.string.off), null, null, AdBlock.OFF.equals(m), () -> {
                if (!AdBlock.OFF.equals(AdBlock.mode(h))) h.applyAdBlock(AdBlock.OFF, "", "");
            });

            side.setBackground(V.shape(0x0DFFFFFF, 18, 0x14FFFFFF));
            side.setPadding(V.dp(26), V.dp(26), V.dp(26), V.dp(20));
            LinearLayout top = new LinearLayout(h);
            top.setGravity(Gravity.CENTER_VERTICAL);
            Icon sh = new Icon(h, Icon.SHIELD);
            sh.setColor(V.accent());
            top.addView(sh, new LinearLayout.LayoutParams(V.dp(30), V.dp(30)));
            top.addView(V.text(h, t(R.string.setup_ad_head), 16, 800, V.TEXT), lp(U.WRAP, U.WRAP, 12, 0, 0, 0));
            side.addView(top, lp(U.MATCH, U.WRAP, 0, 0, 0, 18));
            for (int s : new int[] {R.string.setup_ad_p1, R.string.setup_ad_p2, R.string.setup_ad_p3}) {
                TextView p = V.dim(V.text(h, t(s), 11.5f, 500, V.TEXT), 0.8f);
                p.setLineSpacing(0, 1.35f);
                side.addView(p, lp(U.MATCH, U.WRAP, 0, 0, 0, 12));
            }
            return first;
        }

        /**
         * Apps: Nuvio Beacon first and highlighted (beacon is built around it), then our other apps, each with a line
         * on what it is. Installed ones are marked and can't be ticked; the ticked ones install one after another.
         */
        View stepApps(LinearLayout col, LinearLayout side) {
            heading(col, R.string.setup_getapps_kicker, t(R.string.setup_getapps_title), t(R.string.setup_getapps_sub));
            final Object[][] apps = {
                    {NuvioBeaconInstaller.NUVIO, t(R.string.nb_download), t(R.string.setup_nb_desc), "nuvio"},
                    // the IPTV version hangs under Nuvio Beacon: optional, for people with an IPTV subscription
                    {NuvioBeaconInstaller.NUVIO_IPTV, t(R.string.nbi_download), t(R.string.setup_nbi_only), "iptv"},
                    {NuvioBeaconInstaller.LIVE_TV, t(R.string.lt_download), t(R.string.setup_lt_desc), "live"},
                    {NuvioBeaconInstaller.SMARTTUBE, t(R.string.st_download), t(R.string.setup_st_desc), "tube"}};
            final List<NuvioBeaconInstaller.Target> pick = new ArrayList<>();
            final List<String> pickKeys = new ArrayList<>();
            View firstRow = null;
            for (Object[] a : apps) {
                final NuvioBeaconInstaller.Target tg = (NuvioBeaconInstaller.Target) a[0];
                if (!NuvioBeaconInstaller.fitsDevice(tg)) continue;
                final String key = (String) a[3];
                boolean installed = NuvioBeaconInstaller.installed(h, tg) != null;
                if (installed) started.remove(key);
                boolean busy = started.contains(key);
                boolean on = !installed && !busy && want(key);
                if (on) { pick.add(tg); pickKeys.add(key); }
                View v = appRow(side, (String) a[1], (String) a[2], installed ? R.string.mark_installed : busy ? R.string.setup_installing : 0,
                        on, () -> flip(key), key, "nuvio".equals(key));
                if (firstRow == null) firstRow = v;
            }
            View install = null;
            if (!pick.isEmpty()) {
                install = addOption(col, Icon.DOWNLOAD, t(R.string.setup_install_n, pick.size()), null, null, false, () -> {
                    started.addAll(pickKeys);
                    focusTag = "continue";   // the apps install in the background: on to the next step
                    install(pick.toArray(new NuvioBeaconInstaller.Target[0]));
                });
                appsInstall = install;
            } else if (!started.isEmpty()) {
                note(col, t(R.string.setup_downloading));
            } else {
                note(col, t(NuvioBeaconInstaller.installed(h) != null ? R.string.setup_apps_none_ticked : R.string.setup_nb_skip_note));
            }
            note(col, t(R.string.setup_apps_note, t(R.string.page_apps)));
            // Left from an app, and Down from the last one, go to the install button
            if (install != null) {
                int target = install.getId();
                if (target == View.NO_ID) { target = View.generateViewId(); install.setId(target); }
                for (int i = 0; i < side.getChildCount(); i++) side.getChildAt(i).setNextFocusLeftId(target);
                if (side.getChildCount() > 0) side.getChildAt(side.getChildCount() - 1).setNextFocusDownId(target);
            }
            return firstRow;
        }

        boolean want(String key) {
            switch (key) {
                case "nuvio": return wantNuvio;
                case "live": return wantLive;
                case "tube": return wantTube;
                case "iptv": return wantIptv;
                default: return wantTizen;
            }
        }

        void flip(String key) {
            switch (key) {
                case "nuvio": wantNuvio = !wantNuvio; break;
                case "live": wantLive = !wantLive; break;
                case "tube": wantTube = !wantTube; break;
                case "iptv": wantIptv = !wantIptv; break;
                default: wantTizen = !wantTizen; break;
            }
        }

        View appRow(LinearLayout col, String name, String desc, int state, boolean on, Runnable flip, final String key, boolean star) {
            final boolean installed = state != 0;   // installed or installing: nothing to tick
            final LinearLayout p = V.pill(h, star ? 64 : 48, 14, 14, V.ROW);
            final float r = star ? 18 : 16;
            final int line = star ? U.alpha(V.accent(), 0.55f) : V.LINE;
            p.setBackground(V.shape(V.ROW, r, line));
            p.setOnFocusChangeListener((v, has) -> { V.stylePill(p, has, r, null, V.ROW); if (!has) p.setBackground(V.shape(V.ROW, r, line)); });
            LinearLayout tx = U.col(h);
            LinearLayout top = new LinearLayout(h);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(V.text(h, name, star ? 14 : 12.5f, 700, V.TEXT));
            final boolean child = "iptv".equals(key);
            if (star || child) {
                TextView tg = V.caps(h, t(star ? R.string.setup_highly_rec : R.string.setup_optional), 7.5f, star ? V.INK : V.TEXT);
                tg.setPadding(V.dp(7), V.dp(3), V.dp(7), V.dp(3));
                tg.setBackground(V.shape(star ? V.accent() : 0x1FFFFFFF, 10, 0));
                top.addView(tg, lp(U.WRAP, U.WRAP, 8, 0, 0, 0));
            }
            tx.addView(top);
            TextView d = V.dim(V.text(h, desc, star ? 10 : 9.5f, 500, V.TEXT), 0.7f);
            if (star) d.setMaxLines(2); else V.ellipsize(d);
            tx.addView(d, lp(U.MATCH, U.WRAP, 0, 2, 0, 0));
            p.addView(tx, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
            if (installed) {
                p.addView(V.dim(V.caps(h, t(state), 8, V.TEXT), 0.7f), lp(U.WRAP, U.WRAP, 10, 0, 0, 0));
            } else {
                FrameLayout box = new FrameLayout(h);
                box.setBackground(on ? V.shape(V.accent(), 5, 0) : V.shape(0, 5, 0x80FFFFFF));
                if (on) {
                    Icon ck = new Icon(h, Icon.CHECK);
                    ck.setColor(V.INK);
                    box.addView(ck, new FrameLayout.LayoutParams(V.dp(12), V.dp(12), Gravity.CENTER));
                }
                p.addView(box, lp(V.dp(18), V.dp(18), 10, 0, 0, 0));
            }
            V.tint(tx, V.TEXT);
            p.setTag("app#" + key);
            p.setOnClickListener(v -> {
                if (installed) return;
                Sfx.select();
                flip.run();
                build();
                View f = root.findViewWithTag("app#" + key);
                if (f != null) f.post(f::requestFocus);
            });
            col.addView(p, lp(U.MATCH, V.dp(star ? 72 : 50), child ? 28 : 0, star ? 0 : 0, 0, star ? 14 : 8));
            if (child) {
                // a thin elbow from Nuvio Beacon's row down to this one
                final android.graphics.drawable.Drawable elbow = new android.graphics.drawable.Drawable() {
                    final android.graphics.Paint pt = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                    @Override public void draw(android.graphics.Canvas c) {
                        pt.setStyle(android.graphics.Paint.Style.STROKE);
                        pt.setStrokeWidth(V.dpf(1.5f));
                        pt.setColor(U.alpha(V.accent(), 0.45f));
                        android.graphics.Rect b = getBounds();
                        float r = V.dpf(8);
                        android.graphics.Path path = new android.graphics.Path();
                        path.moveTo(b.left, b.top);
                        path.lineTo(b.left, b.bottom - r);
                        path.quadTo(b.left, b.bottom, b.left + r, b.bottom);
                        path.lineTo(b.right, b.bottom);
                        c.drawPath(path, pt);
                    }
                    @Override public void setAlpha(int a) {}
                    @Override public void setColorFilter(android.graphics.ColorFilter f) {}
                    @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
                };
                col.getOverlay().add(elbow);
                p.addOnLayoutChangeListener((v, l, t2, rr, b, ol, ot, or, ob) ->
                        elbow.setBounds(l - V.dp(16), t2 - V.dp(14), l, (t2 + b) / 2));
            }
            return p;
        }

        View stepScreensaver(LinearLayout col, LinearLayout side) {
            heading(col, R.string.setup_ss_kicker, t(R.string.setup_ss_title), t(R.string.setup_ss_sub));
            int min = prefs.getInt(U.P_AMBIENT_MIN, 3);
            View first = addOption(col, Icon.MOON, t(R.string.setup_ss_yes), null, null, min > 0, () -> {
                if (prefs.getInt(U.P_AMBIENT_MIN, 3) == 0) prefs.edit().putInt(U.P_AMBIENT_MIN, 3).apply();
            });
            // What beacon's screensaver looks like, while "Yes" is highlighted: your shows, fading to the music
            // screensaver and back every few seconds
            final FrameLayout shot = fadingShot("asset:setup-screensaver.jpg", R.string.setup_ss_shows,
                    "asset:wn-np-saver.jpg", R.string.setup_ss_music_chip, V.dp(420), V.dp(420 * 9 / 16f));
            shot.setAlpha(0f);
            side.addView(shot, new LinearLayout.LayoutParams(U.MATCH, V.dp(420 * 9 / 16f)));
            final View.OnFocusChangeListener style = first.getOnFocusChangeListener();
            first.setOnFocusChangeListener((v, has) -> {
                if (style != null) style.onFocusChange(v, has);
                shot.animate().cancel();
                shot.animate().alpha(has ? 1f : 0f).setDuration(220).start();
            });
            addOption(col, Icon.EYE, t(R.string.setup_ss_no), null, null, min == 0, () -> { prefs.edit().putInt(U.P_AMBIENT_MIN, 0).apply(); });
            // Music: the screensaver shows the song instead (with Now playing on)
            LinearLayout music = new LinearLayout(h);
            music.setPadding(V.dp(12), V.dp(10), V.dp(12), V.dp(10));
            music.setBackground(V.shape(U.alpha(V.accent(), 0.08f), 12, U.alpha(V.accent(), 0.25f)));
            Icon mi = new Icon(h, Icon.SPEAKER);
            mi.setColor(V.accent());
            music.addView(mi, lp(V.dp(14), V.dp(14), 0, 1, 9, 0));
            LinearLayout mt = U.col(h);
            mt.addView(V.text(h, t(R.string.setup_ss_music_title), 11, 800, V.TEXT));
            TextView ms = V.dim(V.text(h, t(R.string.setup_ss_music_sub), 9.5f, 500, V.TEXT), 0.72f);
            ms.setLineSpacing(0, 1.3f);
            mt.addView(ms, lp(U.MATCH, U.WRAP, 0, 2, 0, 0));
            music.addView(mt, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
            col.addView(music, lp(U.MATCH, U.WRAP, 0, 4, 0, 0));
            if (weakDevice(h)) {
                // Only on devices short of memory: the same switch as System > Reduced memory mode
                final boolean lm = U.lowMem(h);
                LinearLayout card = new LinearLayout(h);
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setPadding(V.dp(14), V.dp(12), V.dp(12), V.dp(12));
                card.setBackground(V.shape(0x1AF2C94C, 16, 0x59F2C94C));
                LinearLayout tx = U.col(h);
                tx.addView(V.text(h, t(R.string.setup_lowmem_title), 12.5f, 800, V.TEXT));
                TextView s = V.dim(V.text(h, t(R.string.setup_lowmem_sub), 9.5f, 500, V.TEXT), 0.75f);
                s.setLineSpacing(0, 1.3f);
                tx.addView(s, lp(U.MATCH, U.WRAP, 0, 3, 0, 0));
                card.addView(tx, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
                LinearLayout b = V.pill(h, 28, 12, 12, 0xFFF2C94C);
                if (lm) b.addView(new Icon(h, Icon.CHECK), lp(V.dp(10), V.dp(10), 0, 0, 5, 0));
                b.addView(V.text(h, t(lm ? R.string.setup_lowmem_on : R.string.setup_turn_on), 10, 800, V.INK));
                V.tint(b, V.INK);
                b.setOnFocusChangeListener((v, has) -> { V.stylePill(b, has, 14, null, 0xFFF2C94C); if (!has || !V.glowFocus) V.tint(b, V.INK); });
                b.setOnClickListener(v -> {
                    Sfx.select();
                    prefs.edit().putBoolean(U.P_LOW_MEM, !U.lowMem(h)).apply();
                    build();
                    View f = root.findViewWithTag("lowmem");
                    if (f != null) f.post(f::requestFocus);
                });
                b.setTag("lowmem");
                card.addView(b, lp(U.WRAP, U.WRAP, 10, 0, 0, 0));
                col.addView(card, lp(U.MATCH, U.WRAP, 0, 10, 0, 0));
            }
            return first;
        }

        /** Now playing: turn it on (grants its access through network debugging) or not now. */
        View stepNowPlaying(LinearLayout col, LinearLayout side) {
            heading(col, R.string.setup_np_kicker, t(R.string.setup_np_title), t(R.string.setup_np_sub));
            boolean on = NowPlaying.enabled(h);
            if (on && focusTag == null) focusTag = "continue";   // already on: straight on
            final String onKey = "opt#" + t(R.string.setup_np_on);
            View first = addOption(col, Icon.PLAY, t(R.string.setup_np_on), t(R.string.setup_np_on_sub), null, on,
                    () -> h.enableNowPlaying(() -> refresh(onKey)));
            addOption(col, Icon.EYE, t(R.string.setup_np_off), null, null, !on && U.prefs(h).contains(NowPlaying.P_ON) && !U.prefs(h).getBoolean(NowPlaying.P_ON, true),
                    h::disableNowPlaying);
            TextView note = V.dim(V.text(h, t(R.string.setup_np_note), 9.5f, 500, V.TEXT), 0.6f);
            note.setLineSpacing(0, 1.3f);
            col.addView(note, lp(U.MATCH, U.WRAP, 0, 4, 0, 0));
            // On Home and in the screensaver
            int w = V.dp(320), hh = V.dp(180);
            LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(w, hh);
            a.gravity = Gravity.CENTER_HORIZONTAL;
            side.addView(still("asset:wn-np-home.jpg", R.string.wn_on_home, w, hh), a);
            LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(w, hh);
            b.gravity = Gravity.CENTER_HORIZONTAL;
            b.topMargin = V.dp(12);
            side.addView(still("asset:wn-np-saver.jpg", R.string.wn_in_saver, w, hh), b);
            return first;
        }

        /** A rounded picture with a small label in its bottom-right corner. */
        FrameLayout still(String uri, int label, int w, int hh) {
            FrameLayout f = new FrameLayout(h);
            f.setBackground(V.shape(0xFF000000, 14, 0x1FFFFFFF));
            V.round(f, 14);
            final ImageView iv = new ImageView(h);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            f.addView(iv, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            Img.load(h, uri, w, bm -> { if (bm != null) iv.setImageBitmap(bm); });
            f.addView(chip(t(label)), chipLp());
            return f;
        }

        TextView chip(String s) {
            TextView c = V.text(h, s, 8, 700, V.TEXT);
            c.setPadding(V.dp(8), V.dp(4), V.dp(8), V.dp(4));
            c.setBackground(V.shape(0xC70A0C12, 10, 0x24FFFFFF));
            return c;
        }

        FrameLayout.LayoutParams chipLp() {
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(U.WRAP, U.WRAP, Gravity.BOTTOM | Gravity.END);
            p.setMargins(0, 0, V.dp(8), V.dp(8));
            return p;
        }

        /** Two pictures that fade into each other (1 s) every 5 s while the step is up, each with its label. */
        FrameLayout fadingShot(String uri1, final int label1, String uri2, final int label2, int w, int hh) {
            final FrameLayout f = still(uri1, label1, w, hh);
            final TextView c1 = (TextView) f.getChildAt(1);
            final ImageView two = new ImageView(h);
            two.setScaleType(ImageView.ScaleType.CENTER_CROP);
            two.setAlpha(0f);
            f.addView(two, 1, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            Img.load(h, uri2, w, bm -> { if (bm != null) two.setImageBitmap(bm); });
            final String step = cur;
            final boolean[] second = {false};
            final Runnable[] flip = new Runnable[1];
            flip[0] = () -> {
                if (d == null || !d.isShowing() || !step.equals(cur) || !f.isAttachedToWindow()) return;
                second[0] = !second[0];
                two.animate().cancel();
                two.animate().alpha(second[0] ? 1f : 0f).setDuration(1000).start();
                final String next = t(second[0] ? label2 : label1);
                c1.animate().cancel();
                c1.animate().alpha(0f).setDuration(300).withEndAction(() -> {
                    c1.setText(next);
                    c1.animate().alpha(1f).setDuration(300).start();
                }).start();
                f.postDelayed(flip[0], 5000);
            };
            f.postDelayed(flip[0], 4000);
            return f;
        }

        View stepDone(LinearLayout col, LinearLayout side) {
            FrameLayout tick = new FrameLayout(h);
            tick.setBackground(V.shape(U.alpha(V.accent(), 0.16f), 30, 0));
            Icon ck = new Icon(h, Icon.CHECK);
            ck.setColor(V.accent());
            tick.addView(ck, new FrameLayout.LayoutParams(V.dp(28), V.dp(28), Gravity.CENTER));
            col.addView(tick, lp(V.dp(60), V.dp(60), 0, 10, 0, 14));
            TextView tt = V.text(h, t(R.string.setup_done_title), 34, 800, V.TEXT);
            col.addView(tt, lp(U.MATCH, U.WRAP, 0, 0, 0, 10));
            TextView st = V.dim(V.text(h, t(R.string.setup_done_sub, t(R.string.page_system), t(R.string.setup_again)), 12.5f, 500, V.TEXT), 0.7f);
            st.setLineSpacing(0, 1.3f);
            col.addView(st, lp(U.MATCH, U.WRAP, 0, 0, 0, 18));
            View first = addOption(col, Icon.COMPASS, t(R.string.setup_go_home), null, null, false, this::finish);
            addOption(col, Icon.LEFT, t(R.string.back), null, null, false, this::back);

            side.setBackground(V.shape(0x0DFFFFFF, 18, 0x14FFFFFF));
            side.setPadding(V.dp(26), V.dp(22), V.dp(26), V.dp(14));
            side.addView(V.dim(V.caps(h, t(R.string.setup_choices), 9, V.TEXT), 0.6f), lp(U.WRAP, U.WRAP, 0, 0, 0, 8));
            String[][] rows = {
                    {t(R.string.home_screen), h.beaconIsHome() || HomeButtonService.helperOn(h) ? "beacon" : t(R.string.setup_not_yet)},
                    {"Nuvio Beacon", NuvioBeaconInstaller.installed(h) != null ? t(R.string.setup_installed) : t(R.string.setup_not_yet)},
                    {t(R.string.cw), h.cwSub()},
                    {t(R.string.setup_dock), cap(new String[] {t(R.string.style_pills), t(R.string.style_circles), t(R.string.style_cards)}[Math.max(0, Math.min(2, prefs.getInt("app_style", DOCK_DEFAULT)))])},
                    {t(R.string.page_look), h.lookSub()},
                    {t(R.string.svc_row), h.svcRowLabel()},
                    {t(R.string.page_weather), h.wxSub()},
                    {t(R.string.ad_blocker_btn), h.adBlockLabel()},
                    {t(R.string.page_screensaver), prefs.getInt(U.P_AMBIENT_MIN, 3) > 0 ? "beacon" : t(R.string.off)},
            };
            for (String[] r : rows) {
                LinearLayout line = new LinearLayout(h);
                line.setGravity(Gravity.CENTER_VERTICAL);
                line.addView(V.dim(V.text(h, r[0], 10.5f, 500, V.TEXT), 0.65f), new LinearLayout.LayoutParams(V.dp(130), U.WRAP));
                TextView v = V.text(h, r[1] == null ? "" : r[1], 10.5f, 700, V.TEXT);
                v.setGravity(Gravity.END);
                V.ellipsize(v);
                line.addView(v, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
                side.addView(line, lp(U.MATCH, V.dp(26), 0, 0, 0, 0));
                View rule = new View(h);
                rule.setBackgroundColor(0x14FFFFFF);
                side.addView(rule, lp(U.MATCH, 1, 0, 0, 0, 2));
            }
            return first;
        }

        String cap(String s) {
            if (TextUtils.isEmpty(s)) return s;
            String l = s.toLowerCase(h.getResources().getConfiguration().locale);
            return l.substring(0, 1).toUpperCase(h.getResources().getConfiguration().locale) + l.substring(1);
        }

        int idxOf(int[] a, int v) {
            for (int i = 0; i < a.length; i++) if (a[i] == v) return i;
            return 0;
        }

        /** Downloads the apps one after another; each asks to install when it's ready. */
        void install(final NuvioBeaconInstaller.Target[] list) {
            Toast.makeText(h, t(R.string.setup_downloading), Toast.LENGTH_LONG).show();
            installFrom(h.getApplicationContext(), list, 0);
        }

        static void installFrom(final Context app, final NuvioBeaconInstaller.Target[] list, final int i) {
            if (i >= list.length) return;
            final NuvioBeaconInstaller.Target t = list[i];
            NuvioBeaconInstaller.latest(app, t, (r, ok) -> {
                if (!ok || r == null) {
                    Toast.makeText(app, L.s(app, R.string.x_not_installed, t.name), Toast.LENGTH_LONG).show();
                    installFrom(app, list, i + 1);
                    return;
                }
                NuvioBeaconInstaller.downloadAndInstall(app, t, r, pct -> {}, msg -> installFrom(app, list, i + 1));
            });
        }

        LinearLayout.LayoutParams lp(int w, int hgt, int l, int tp, int r, int b) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, hgt);
            p.setMargins(V.dp(l), V.dp(tp), V.dp(r), V.dp(b));
            return p;
        }
    }

    // ------------------------------------------------------------------ the welcome mark

    /**
     * beacon's compass mark, drawn: the three rings take turns, inside to outside, to brighten, grow a little
     * and glow, then settle. Still when animations are switched off.
     */
    static final class PulseMark extends View {
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), glow = new Paint(Paint.ANTI_ALIAS_FLAG), star = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private float phase; // 0..1 over one 4.5 s wave
        private ValueAnimator anim;

        /** Small marks (menu pill, menu rows) lift the rings so they still read at 15-20dp. */
        private final boolean small;

        PulseMark(Context c) { this(c, false); }

        PulseMark(Context c, boolean small) {
            super(c);
            this.small = small;
            ring.setStyle(Paint.Style.STROKE);
            glow.setStyle(Paint.Style.STROKE);
            glow.setMaskFilter(new android.graphics.BlurMaskFilter(V.dpf(3), android.graphics.BlurMaskFilter.Blur.NORMAL));
            setLayerType(LAYER_TYPE_SOFTWARE, null); // the blur needs it; the view is small
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            float scale = 1f;
            try { scale = android.provider.Settings.Global.getFloat(getContext().getContentResolver(), android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f); } catch (Throwable ignored) {}
            if (scale == 0f) return;
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(4500);
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.setInterpolator(new LinearInterpolator());
            anim.addUpdateListener(a -> { phase = (float) a.getAnimatedValue(); invalidate(); });
            anim.start();
        }

        @Override protected void onDetachedFromWindow() {
            if (anim != null) anim.cancel();
            anim = null;
            super.onDetachedFromWindow();
        }

        /** 0 at rest, 1 at the peak: up over the first 15% of its turn, back down by 45%. */
        private static float wave(float p) {
            if (p < 0) p += 1f;
            if (p < 0.15f) return ease(p / 0.15f);
            if (p < 0.45f) return ease(1f - (p - 0.15f) / 0.30f);
            return 0f;
        }

        private static float ease(float x) { return (float) (0.5 - 0.5 * Math.cos(Math.PI * x)); }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), hgt = getHeight(), cx = w / 2f, cy = hgt / 2f, u = Math.min(w, hgt) / 100f * (small ? 0.74f : 1f); // small: room for the glow
            Shader sh = new LinearGradient(0, 0, w, hgt, 0xFF7FE3FF, 0xFFA78BFA, Shader.TileMode.CLAMP);
            ring.setShader(sh);
            glow.setShader(sh);
            star.setShader(sh);
            float[] radius = {30, 38, 46}, alpha = small ? new float[] {1f, 0.72f, 0.48f} : new float[] {0.8f, 0.48f, 0.24f}, width = {4f, 3.5f, 3f};
            for (int i = 0; i < 3; i++) {
                float k = wave(phase - i * 0.1f);
                float r = radius[i] * u * (1f + 0.05f * k);
                ring.setStrokeWidth(width[i] * u);
                ring.setAlpha(Math.round(255 * Math.min(1f, alpha[i] * (1f + 0.5f * k))));
                if (k > 0.01f) {
                    glow.setStrokeWidth(width[i] * u * 1.6f);
                    glow.setAlpha(Math.round(160 * k));
                    c.drawCircle(cx, cy, r, glow);
                }
                c.drawCircle(cx, cy, r, ring);
            }
            // the 8-point star
            path.reset();
            for (int i = 0; i < 16; i++) {
                float rr = (i % 4 == 0 ? 24f : i % 2 == 0 ? 14.9f : 7.2f) * u;
                double a = Math.PI * 2 * i / 16 - Math.PI / 2;
                float x = cx + (float) (rr * Math.cos(a)), y = cy + (float) (rr * Math.sin(a));
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            path.close();
            c.drawPath(path, star);
        }
    }
}
