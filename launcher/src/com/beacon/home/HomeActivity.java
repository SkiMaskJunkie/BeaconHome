package com.beacon.home;

import android.Manifest;
import android.app.Activity;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.Color;
import android.widget.ScrollView;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.EditText;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * beacon, Veil-style: artwork (or a living video scene) fills the wall, a calm hero tells you
 * what's next, and three pill rows hold Continue watching, Nuvio's streaming services and your apps.
 */
public class HomeActivity extends Activity implements SharedPreferences.OnSharedPreferenceChangeListener {
    private static float EDGE = 64;
    /**
     * Backdrop width: 1920 px in full colour (sharp on 1080p and 4K TVs), or 1280 px in 16-bit colour in Reduced
     * memory mode (about a quarter of the memory per picture).
     */
    static int wallW(Context c) { return U.lowMem(c) ? 1280 : 1920; }

    /** TMDB size asked for a backdrop: TMDB has no 1920 size, so full quality takes the original (decoded to 1920). */
    static String wallSize(Context c) { return U.lowMem(c) ? "w1280" : "original"; }

    private SharedPreferences prefs;
    private FrameLayout root, ui;
    private String mode;
    private ScenePlayer player;
    private HeroWall wall;
    private Shade shade;

    // top bar
    private TextView clock, weatherText, memText;
    private FrameLayout memBar;
    private View memFill;
    private final Runnable memTick = new Runnable() {
        @Override public void run() {
            updateMemory();
            if (started) U.MAIN.postDelayed(this, 15000);
        }
    };
    private Icon weatherIcon;
    private View inputBtn;

    // hero
    private LinearLayout hero;
    private TextView heroLabel, heroTitle, heroLine, heroRemaining;
    private ImageView heroLogo;
    private LinearLayout heroProgRow;
    private View heroProgFill;
    private Object heroKey;
    private int heroToken;

    // rows
    private LinearLayout cwBlock, cwRow, svcRow, appsRow;
    /** The streaming row's heading ("Streaming services", or the Nuvio collection shown there). */
    private TextView svcHead;
    /** The streaming row shows a Nuvio collection's folders (not the streaming services). */
    private boolean svcShowsCollection;
    /** The profile whose collection the row was drawn for. */
    private int svcDrawnFor = Integer.MIN_VALUE;
    private boolean appCircle, appCards;
    private String pendingFocusPkg;
    private boolean pendingFocusMenu;
    private FrameLayout dockBox;
    private TextView dockLabel;
    private Icon dockArrow;          // the small chevron left of the dock: All apps is down there
    private float dockArrowY;
    private android.animation.ObjectAnimator dockArrowNod;
    private boolean dockArrowHooked;
    private LinearLayout volumeRow;
    private TextView cwCount, cwTonight;
    private int defaultFocusId = View.NO_ID;
    private boolean firstFocusDone;

    // data
    private List<Apps.App> apps = new ArrayList<>();
    private Nuvio.Result nuvio;
    private long nuvioAt;

    /**
     * Nuvio rewrites its home-screen rows in the TV provider when you switch profile. Watching that
     * provider lets Continue Watching follow the change at once, with no need to reopen Nuvio first.
     */
    private final Runnable nuvioReload = () -> { loadNuvio(true); loadChannelRow(); };
    private final android.database.ContentObserver nuvioObserver = new android.database.ContentObserver(U.MAIN) {
        @Override public void onChange(boolean selfChange) {
            nuvioAt = 0; // stale: reload now if Home is showing, otherwise as soon as it comes back
            if (!started) return;
            U.MAIN.removeCallbacks(nuvioReload);
            // Nuvio writes the rows in a burst; wait for it to finish. Just after a profile switch it rewrites them
            // in several bursts over a few seconds, so wait longer then and redraw once instead of every time.
            U.MAIN.postDelayed(nuvioReload, android.os.SystemClock.elapsedRealtime() < cwSwitchSettleUntil ? 2500 : 1200);
        }
    };
    private final List<Nuvio.Item> cwItems = new ArrayList<>();
    private final java.util.Set<String> cwKeys = new java.util.HashSet<>();
    private boolean cwLoadedOnce;
    private TextView cwHead;
    // Star ratings by item key, looked up once per title. Kept here, not on the item: Continue watching reloads hand
    // over fresh items, which would lose a rating stored on the old ones.
    private final java.util.Map<Object, String> cwRatings = new java.util.HashMap<>();
    private TextView cwSel;   // the backdrop title's full episode name or time left, above the heading

    // state
    private boolean ambient, started, coldStart = true, swallowUp, receiversOn;
    private long lastInput = System.currentTimeMillis();
    private ConnectivityManager.NetworkCallback netCb;
    private View gifHost;
    private AnimatedImageDrawable gifPlaying;

    private final Runnable idleTick = new Runnable() {
        @Override public void run() {
            if (!started) return;
            int mins = prefs.getInt(U.P_AMBIENT_MIN, 3);
            if (!ambient && !Setup.showing && !WhatsNew.showing && mins > 0 && System.currentTimeMillis() - lastInput > mins * 60000L) enterAmbient();
            U.MAIN.postDelayed(this, 10000);
        }
    };

    /**
     * Safety net next to the provider observer: while Home is on screen, look for new Continue watching data
     * every 20 seconds. It is one small provider query; the row is only redrawn when something actually changed.
     */
    private final Runnable cwPoll = new Runnable() {
        @Override public void run() {
            if (!started) return;
            if (!ambient && !menuOpen && System.currentTimeMillis() - nuvioAt > 15000) loadNuvio(true);
            U.MAIN.postDelayed(this, cwPollMs());
        }
    };
    /** Reduced memory mode checks once a minute; the provider observer already reports changes straight away. */
    private long cwPollMs() { return lowMem ? 60000 : 20000; }
    private boolean observing;
    private boolean lowMem;            // Reduced memory mode (System menu)
    private boolean picturesFreed;     // row pictures were let go while Home was out of sight
    private int freedRow = -1, freedIdx = -1;

    private void observeNuvio() {
        if (observing) return;
        try {
            getContentResolver().registerContentObserver(android.media.tv.TvContract.WatchNextPrograms.CONTENT_URI, true, nuvioObserver);
            getContentResolver().registerContentObserver(android.media.tv.TvContract.PreviewPrograms.CONTENT_URI, true, nuvioObserver);
            observing = true;
        } catch (Throwable ignored) {} // permission not granted yet: retried on the next resume
    }

    private String cwSig = "";

    private final Runnable resumeWall = () -> { if (started && !ambient && wall != null) wall.resume(); };

    private final BroadcastReceiver timeRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { updateClock(); }
    };
    /** An app was installed or removed while Home was out of sight: the rows are refreshed when it comes back. */
    private boolean appsStale;
    private final java.util.Set<String> stalePkgs = new java.util.HashSet<>();
    /**
     * Listens for the whole life of Home, not just while it shows: apps are usually uninstalled from Settings,
     * with Home out of sight, and a listener that only ran while Home showed missed it, leaving the app on the dock.
     */
    private final BroadcastReceiver pkgRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String pkg = i.getData() == null ? null : i.getData().getSchemeSpecificPart();
            if (!started) { appsStale = true; if (pkg != null) stalePkgs.add(pkg); return; }
            onPackagesChanged(pkg);
        }
    };

    private void onPackagesChanged(String pkg) {
        loadApps();
        if (menuOpen) refreshMenuValues();   // e.g. the Live TV row after an update installs
        if (pkg != null && (pkg.equals(U.nuvio()) || U.beaconBuild(pkg))) {
            profilePkg = null;            // observe it again
            observeProfiles();
            refreshProfilesAfresh(1500);  // give the new version a moment to start
        }
    }

    /** Catch up on apps installed or removed while Home was out of sight. */
    private void catchUpPackages() {
        if (!appsStale) return;
        appsStale = false;
        String nuvio = null;
        for (String p : stalePkgs) if (p.equals(U.nuvio()) || U.beaconBuild(p)) nuvio = p;
        stalePkgs.clear();
        onPackagesChanged(nuvio);
    }

    // ================================================================== lifecycle

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        U.init(this);
        V.init(this);
        prefs = U.prefs(this);
        lowMem = U.lowMem(this);
        Img.setLowMem(lowMem);
        applyIntentExtras(getIntent());
        prefs.registerOnSharedPreferenceChangeListener(this);
        NuvioProfiles.onCwSignIn = () -> { if (cwRow != null && !isDestroyed()) fillContinue(); };
        root = new FrameLayout(this);
        root.setBackgroundColor(V.BG);
        setContentView(root);
        Sfx.attach(this);
        getWindow().setBackgroundDrawable(null); // root paints the background; skip one full-screen fill per frame
        V.unclipAll(root);
        askPermissions();
        Setup.keepOldDock(this);   // before the dock is built: updates keep the Pills dock, new installs get Circles
        build();
        watchPackages();
        loadApps();
        observeNuvio();
        watchWake();
        Img.trim(this);
        keepRecommendationsOff();
        if (Setup.shouldShow(this)) {
            WhatsNew.markSeen(this);   // a new install gets the setup wizard, not "What's new"
            U.MAIN.postDelayed(() -> { if (!isFinishing()) Setup.show(this); }, 700);
        }
    }

    // ------------------------------------------------------------------ "What's new" after an update

    /** Once Home is back up after an update with new highlights, the "What's new" card pops up (once). */
    private void maybeWhatsNew() {
        if (WhatsNew.showing || !WhatsNew.pending(this)) return;
        U.MAIN.removeCallbacks(whatsNewSoon);
        U.MAIN.postDelayed(whatsNewSoon, 1500);
    }

    private final Runnable whatsNewSoon = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed() || !started || WhatsNew.showing || !WhatsNew.pending(HomeActivity.this)) return;
            // Not over the wizard, the menu or the screensaver: try again a little later
            if (Setup.showing || menuOpen || ambient) { U.MAIN.postDelayed(this, 3000); return; }
            WhatsNew.show(HomeActivity.this);
        }
    };

    /** The "What's new" card closed: count it as input, so the screensaver doesn't start straight away. */
    void whatsNewClosed() { lastInput = System.currentTimeMillis(); }

    private static boolean recsChecked, helperChecked;

    /**
     * Google TV recommendations stay off: they're a background service only Google's home uses. Making beacon
     * the home screen turns them off; if something turned them back on, this switches them off again quietly,
     * but only once network debugging was already allowed (so no prompt pops up).
     */
    private void keepRecommendationsOff() {
        if (recsChecked) return;
        recsChecked = true;
        if (!pkgEnabled(TVREC) || !beaconIsHome() || !new java.io.File(getFilesDir(), "adbkey").exists()) return;
        final android.content.Context app = getApplicationContext();
        U.IO.execute(() -> AdbLocal.exec(app, "pm disable-user --user 0 " + TVREC));
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        // Back from an app (not a wake or a fresh start): the selection the TV put back, usually the app you opened, stays put.
        backFromApp = !wakePending;
        cwLead = wakePending;
        endCwHold();
        if (!helperChecked) { helperChecked = true; NuvioBeaconInstaller.updateHomeButtonIfOld(this); }
        lastInput = System.currentTimeMillis();
        if (picturesFreed) restorePictures();
        registerReceivers();
        catchUpPackages();
        updateClock();
        loadWeather();
        startBackground();
        U.MAIN.removeCallbacks(idleTick);
        U.MAIN.postDelayed(idleTick, 10000);
        U.MAIN.removeCallbacks(cwPoll);
        U.MAIN.postDelayed(cwPoll, cwPollMs());
        checkWallSoon(WALL_CHECK_MS);
        startNowPlaying();
    }

    @Override protected void onResume() {
        super.onResume();
        lastInput = System.currentTimeMillis();
        observeNuvio();
        if (System.currentTimeMillis() - nuvioAt > 5000) loadNuvio(true);
        if (wakePending) refreshAfterWake(); else NuvioProfiles.requestCwRefresh(this);
        NuvioProfiles.sendBadgeDefault(this);
        loadCollections();
        loadChannelRow();
        observeProfiles();
        refreshProfilesAfresh(0);
        refreshUpdatePill();
        refreshCheckDot();
        if (menuOpen) refreshMenuValues();
        if (Updater.due(this)) U.MAIN.postDelayed(() -> Updater.check(this, (info, ok) -> refreshUpdatePill()), 6000);
        maybeWhatsNew();
    }

    /** While a newer beacon build is known, the menu pill's mark glows in colour; back to the plain mark once installed. */
    private void refreshUpdatePill() {
        if (menuMarkBox == null) return;
        boolean on = Updater.pending(this);
        boolean glowing = menuMarkBox.getChildAt(0) instanceof Setup.PulseMark;
        if (on) startUpdNotice(); else stopUpdNotice();
        if (on == glowing) return;
        menuMarkBox.removeAllViews();
        if (on) {
            menuMarkBox.addView(new Setup.PulseMark(this, true), new FrameLayout.LayoutParams(V.dp(24), V.dp(24), Gravity.CENTER));
            if (menuPill != null) menuPill.setContentDescription(t(R.string.update_available));
        } else {
            menuMarkBox.addView(menuMark, new FrameLayout.LayoutParams(V.dp(14), V.dp(14), Gravity.CENTER));
            if (menuPill != null) menuPill.setContentDescription(t(R.string.menu_customise));
        }
    }

    // ------------------------------------------------------------------ "Update ready" notice

    private View updLabBox, updLabRow, updCap;
    private Animator updAnim;
    private boolean updLooping;
    private static final long UPD_EVERY = 9000, UPD_HOLD = 4000;

    /** Every 9 s while an update waits on Home: "Update ready" shows for about 4 s, then tucks away again. */
    private final Runnable updCycle = new Runnable() {
        @Override public void run() {
            if (!updLooping) return;
            if (started && !menuOpen && !ambient && !Setup.showing && !WhatsNew.showing) playUpdNotice();
            U.MAIN.postDelayed(this, UPD_EVERY);
        }
    };

    private void startUpdNotice() {
        if (updLooping || updLabBox == null) return;
        updLooping = true;
        U.MAIN.postDelayed(updCycle, 1500);
    }

    private void stopUpdNotice() {
        updLooping = false;
        U.MAIN.removeCallbacks(updCycle);
        hideUpdNotice();
    }

    /** Puts both forms away at once (menu opening, leaving Home, update installed). */
    private void hideUpdNotice() {
        if (updAnim != null) updAnim.cancel();
        updAnim = null;
        if (updLabBox != null && updLabBox.getLayoutParams().width != 0) {
            updLabBox.getLayoutParams().width = 0;
            updLabBox.requestLayout();
        }
        if (updCap != null) {
            updCap.animate().cancel();
            updCap.setAlpha(0f);
            updCap.setVisibility(View.INVISIBLE);
        }
    }

    private void playUpdNotice() {
        if (updAnim != null && updAnim.isRunning()) return;
        boolean music = npBox != null && npBox.getVisibility() == View.VISIBLE;
        if (music) playUpdCaption(); else playUpdLabel();
    }

    /** No music: the pill opens sideways to say it, holds, closes. */
    private void playUpdLabel() {
        updLabRow.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        final int full = updLabRow.getMeasuredWidth();
        ValueAnimator open = ValueAnimator.ofInt(0, full).setDuration(420);
        open.setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f));
        ValueAnimator close = ValueAnimator.ofInt(full, 0).setDuration(360);
        close.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
        close.setStartDelay(UPD_HOLD);
        ValueAnimator.AnimatorUpdateListener w = a -> {
            updLabBox.getLayoutParams().width = (int) a.getAnimatedValue();
            updLabBox.requestLayout();
        };
        open.addUpdateListener(w);
        close.addUpdateListener(w);
        AnimatorSet set = new AnimatorSet();
        set.playSequentially(open, close);
        updAnim = set;
        set.start();
    }

    /** Music playing: slides down out from behind the pill, centred under it, holds, slides back in. */
    private void playUpdCaption() {
        final View cap = updCap;
        View left = (View) menuPill.getParent();
        cap.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(V.dp(26), View.MeasureSpec.EXACTLY));
        int cw = cap.getMeasuredWidth(), ch = V.dp(26);
        float pillTop = left.getTop() + menuPill.getTop();
        cap.setPivotX(cw / 2f);
        cap.setPivotY(0f);
        cap.setTranslationX(menuPill.getLeft() + (menuPill.getWidth() - cw) / 2f);
        float hidden = pillTop + (menuPill.getHeight() - ch) / 2f, shown = pillTop + menuPill.getHeight() + V.dp(6);
        cap.setTranslationY(hidden);
        cap.setScaleX(0.7f);
        cap.setScaleY(0.7f);
        cap.setAlpha(0f);
        cap.setVisibility(View.VISIBLE);
        ObjectAnimator in = ObjectAnimator.ofPropertyValuesHolder(cap,
                PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, hidden, shown),
                PropertyValuesHolder.ofFloat(View.SCALE_X, 0.7f, 1f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.7f, 1f),
                PropertyValuesHolder.ofFloat(View.ALPHA, 0f, 1f)).setDuration(440);
        in.setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f));
        ObjectAnimator out = ObjectAnimator.ofPropertyValuesHolder(cap,
                PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, shown, hidden),
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 0.7f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 0.7f),
                PropertyValuesHolder.ofFloat(View.ALPHA, 1f, 1f, 0f)).setDuration(380);
        out.setInterpolator(new android.view.animation.AccelerateInterpolator(1.4f));
        out.setStartDelay(UPD_HOLD);
        AnimatorSet set = new AnimatorSet();
        set.playSequentially(in, out);
        set.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) { cap.setVisibility(View.INVISIBLE); }
        });
        updAnim = set;
        set.start();
    }

    /** Text in the compass's cyan-to-purple; turns to plain dark text when its pill is filled white (Fill focus style). */
    static final class GradText extends TextView {
        GradText(Context c, String s, float sp) {
            super(c);
            setText(s);
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, V.dpf(sp));
            setTypeface(V.font(c, 800));
            setIncludeFontPadding(false);
            setSingleLine(true);
            setTextColor(V.TEXT);
        }

        @Override protected void onDraw(Canvas c) {
            boolean light = android.graphics.Color.luminance(getCurrentTextColor()) > 0.5f;
            getPaint().setShader(light ? new LinearGradient(0, 0, getWidth(), 0, 0xFF7FE3FF, 0xFFB79BFF, Shader.TileMode.CLAMP) : null);
            super.onDraw(c);
        }
    }

    /** The glowing menu pill: opens Updates & apps on Update beacon, ready to install with one more press. */
    private void openMenuToUpdate() {
        menuPage = "updates";
        showMenu();
        if (pendingUpdate == null) checkOrInstallUpdate();
    }

    @Override protected void onStop() {
        super.onStop();
        started = false;
        if (menuOpen) closeMenu();   // leaving Home (a film, another app) closes the menu too
        if (np != null) np.stop();
        hideUpdNotice();
        if (player != null) player.stop();
        if (wall != null) wall.pause();
        stopGif();
        U.MAIN.removeCallbacks(idleTick);
        U.MAIN.removeCallbacks(cwPoll);
        U.MAIN.removeCallbacks(memTick);
        U.MAIN.removeCallbacks(resumeWall);
        U.MAIN.removeCallbacks(wallCheck);
        unregisterReceivers();
        if (ambient) exitAmbient(false);
        if (lowMem) freePictures();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            // Home is out of sight (a film is playing): hand back cached pictures and animations.
            Img.clear();
            stopGif();
            // Reduced memory mode always lets the row pictures go; otherwise only when the TV says it's short of
            // memory, so on a roomy box coming back to Home stays instant and on a small stick the film gets the room.
            if (lowMem || level >= TRIM_MEMORY_BACKGROUND) freePictures();
        } else if (!started && level >= TRIM_MEMORY_RUNNING_LOW) {
            freePictures();
        }
    }

    // ------------------------------------------------------------------ reduced memory mode

    /** The System switch changed: apply it at once, without rebuilding Home. */
    /** Continue watching shows up to 20 titles, 12 in Reduced memory mode (every item is built up front, pictures and all). */
    private int cwMax() { return lowMem ? 12 : 20; }

    private void applyLowMem() {
        lowMem = U.lowMem(this);
        Img.setLowMem(lowMem);
        if (wall != null) wall.setStill(lowMem);
        if (lowMem) svcLogos.clear();
        else prefetchServiceLogos();
        if (started) { U.MAIN.removeCallbacks(cwPoll); U.MAIN.postDelayed(cwPoll, cwPollMs()); }
        if (cwRow != null) { cwSig = ""; fillContinue(); }
    }

    /**
     * Home is out of sight (usually a film is playing): let go of the pictures in the rows, the logos kept ready
     * for the hero and the colour glows seen before, so the player has that memory. The backdrop and the dark
     * fades on screen stay, so coming back never shows a blank screen; the rows are filled again on return.
     */
    private void freePictures() {
        if (picturesFreed) return;
        svcLogos.clear();
        if (lowMem) CW_LOGOS.evictAll();   // a roomy box keeps them, so coming back never flashes plain titles
        if (shade != null) shade.dropCache();
        Img.clear();
        View f = getCurrentFocus();
        freedRow = -1; freedIdx = -1;
        LinearLayout[] rows = {cwRow, svcRow};
        for (int r = 0; r < rows.length; r++) {
            if (rows[r] == null) continue;
            if (f != null && f.getParent() == rows[r]) { freedRow = r; freedIdx = rows[r].indexOfChild(f); }
            dropImages(rows[r]);
        }
        picturesFreed = true;
    }

    private static void dropImages(View v) {
        if (v instanceof ImageView) {
            if (((ImageView) v).getDrawable() instanceof android.graphics.drawable.BitmapDrawable) ((ImageView) v).setImageDrawable(null);
        } else if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) dropImages(g.getChildAt(i));
        }
    }

    /** Back on Home: fill the rows again (pictures come from the disk cache) and put focus back where it was. */
    private void restorePictures() {
        picturesFreed = false;
        if (cwRow == null) return;
        fillContinue();
        fillServices();
        stopAtEdges(cwRow);
        stopAtEdges(svcRow);
        LinearLayout row = freedRow == 0 ? cwRow : freedRow == 1 ? svcRow : null;
        if (row != null && row.getChildCount() > 0) {
            final View t = row.getChildAt(Math.max(0, Math.min(freedIdx, row.getChildCount() - 1)));
            t.post(t::requestFocus);
        }
        freedRow = -1; freedIdx = -1;
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        NuvioProfiles.onCwSignIn = null;
        try { getContentResolver().unregisterContentObserver(nuvioObserver); } catch (Throwable ignored) {}
        try { getContentResolver().unregisterContentObserver(profileObserver); } catch (Throwable ignored) {}
        U.MAIN.removeCallbacks(profileReload);
        U.MAIN.removeCallbacks(profileRetry);
        U.MAIN.removeCallbacks(nuvioReload);
        prefs.unregisterOnSharedPreferenceChangeListener(this);
        try { unregisterReceiver(wakeRx); } catch (Throwable ignored) {}
        try { unregisterReceiver(pkgRx); } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------------ wake refresh

    /** The TV woke (screen on, screensaver ended): Continue watching is fetched afresh once it's online. */
    private boolean wakePending;
    private final BroadcastReceiver wakeRx = new BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, Intent i) {
            String a = i.getAction();
            // Screen off: the next time Home shows counts as a wake. Home often resumes before the
            // screen-on broadcast arrives, and its ordinary refresh must not stand in for the wake one.
            if (Intent.ACTION_SCREEN_OFF.equals(a)) { wakePending = true; wakeTries = 0; U.MAIN.removeCallbacks(wakeCheck); return; }
            wakePending = true;
            backFromApp = false;   // waking up hands the selection back to Continue watching
            cwLead = true;
            endCwHold();
            U.MAIN.removeCallbacks(wakeCheck);
            U.MAIN.post(wakeCheck);
            // Waking up counts as a refresh: the row starts again from the most recently watched item.
            U.MAIN.post(() -> { if (started && !isDestroyed()) cwToFirst(false); });
        }
    };
    /** Wi-Fi often takes a few seconds to come back after sleep, so wait for a working connection first. */
    private final Runnable wakeCheck = this::refreshAfterWake;
    private int wakeTries;

    private void watchWake() {
        wakePending = true;   // a fresh start (after a reboot, or Android closed beacon while asleep) counts too
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_DREAMING_STOPPED);
        try { registerReceiver(wakeRx, f); } catch (Throwable ignored) {}
    }

    private void refreshAfterWake() {
        if (!wakePending) return;
        U.MAIN.removeCallbacks(wakeCheck);
        if (online()) {
            wakePending = false;
            wakeTries = 0;
            NuvioProfiles.requestCwRefresh(this, true);
            return;
        }
        // Not online yet: look again shortly (the network callback also calls in while Home is showing).
        if (++wakeTries <= 20) U.MAIN.postDelayed(wakeCheck, 3000);
        else wakeTries = 0;   // gave up for now; the next time the network comes back, Home still asks
    }

    private boolean online() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
            return nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        } catch (Throwable t) {
            return true;
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        applyIntentExtras(intent);
        // `started` is false while another app covers Home, so true here = Home pressed on Home.
        endRearrange(false);
        boolean alreadyHome = started;
        if (menuOpen) closeMenu();   // Home closes the beacon menu, wherever in it you are
        CheckUp.close();             // and the device check-up
        if (ambient) exitAmbient(true);
        if (alreadyHome) focusFirstApp(); else focusDefault();
    }

    @Override public void onBackPressed() {
        if (ambient) { exitAmbient(true); return; }
        if (menuOpen) { if (menuPage != null) menuBack(); else closeMenu(); return; }
        View f = getCurrentFocus();
        if (f != null && f.getId() != defaultFocusId) focusDefault(); else enterAmbient();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        lastInput = System.currentTimeMillis();
        if (e.getAction() == KeyEvent.ACTION_DOWN) { lastKeyAt = android.os.SystemClock.elapsedRealtime(); cwLead = false; }
        if (ambient) {
            if (ambientView != null && ambientView.musicKey(e)) return true; // music on screen: OK opens its controls
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                int k = e.getKeyCode();
                if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_VOLUME_MUTE) return super.dispatchKeyEvent(e);
                boolean select = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER;
                AmbientView shown = select ? ambientView : null;
                if (shown != null) shown.openCurrent();
                exitAmbient(true);
                swallowUp = true;
            }
            return true;
        }
        if (swallowUp && e.getAction() == KeyEvent.ACTION_UP) { swallowUp = false; return true; }
        Sfx.key(this, e);
        if (rearrangeView != null && handleRearrangeKey(e)) return true;
        if (!menuOpen && e.getAction() == KeyEvent.ACTION_DOWN && (e.getKeyCode() == KeyEvent.KEYCODE_DPAD_UP || e.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN)
                && moveBetweenRows(e.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1)) return true;
        if (!menuOpen && e.getAction() == KeyEvent.ACTION_DOWN && (e.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT || e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT)
                && atRowEnd(e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT : View.FOCUS_LEFT)) return true;
        if (wall != null && e.getAction() == KeyEvent.ACTION_DOWN) {
            wall.pause();
            U.MAIN.removeCallbacks(resumeWall);
            U.MAIN.postDelayed(resumeWall, 1500);
        }
        return super.dispatchKeyEvent(e);
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences p, String key) {
        if (key == null || key.startsWith("last_") || key.startsWith("count_") || key.equals("svc")) return;
        if ("theme_mode".equals(key)) { applyThemeMode(); return; }
        if ("theme".equals(key)) { applyThemeInstant(); return; }
        if (U.P_LOW_MEM.equals(key)) { applyLowMem(); return; }
        if (NuvioCollections.P_SRC.equals(key)) { refillServicesKeepingFocus(); loadCollections(); loadChannelRow(); if (menuOpen) refreshMenuValues(); return; }
        if (NuvioCollections.P_SRC_TITLE.equals(key)) return;
        if (L.P_LANG.equals(key)) { L.reset(); Streaming.forgetRows(); }
        if (L.P_LANG.equals(key) || U.P_MODE.equals(key) || "edge".equals(key) || "svc_off".equals(key) || "theme".equals(key) || "focus_glow".equals(key) || "surface".equals(key) || "app_style".equals(key)) {
            V.loadTheme(this);
            if (player != null) player.stop();
            build();
            if (started) startBackground();
            fillRows();
        } else if (U.P_SCENE_SECS.equals(key) || U.P_SCENES_OFF.equals(key) || U.P_LIFT.equals(key) || U.P_SOUND.equals(key)) {
            if (player != null) { player.stop(); configurePlayer(); if (started) player.start(false); }
        } else if (U.P_NAME.equals(key) || U.P_GREET.equals(key)) {
            if (heroKey == null || "greet".equals(heroKey)) showGreeting();
        } else if ("tmdb_key".equals(key)) {
            loadNuvio();
            fillRows();
        } else if (key.startsWith("cat_") || key.startsWith("hide_") || key.equals("pins")) {
            loadApps();
        }
    }

    private void applyIntentExtras(Intent i) {
        if (i == null) return;
        String m = i.getStringExtra("mode");
        if (U.MODE_NUVIO.equals(m) || U.MODE_SCENES.equals(m)) U.prefs(this).edit().putString(U.P_MODE, m).apply();
        String os = i.getStringExtra("open_service");
        if (os != null) startActivity(new Intent(this, ServiceActivity.class).putExtra("service", os));
        String tk = i.getStringExtra("tmdb");
        if (tk != null) U.prefs(this).edit().putString("tmdb_key", tk.trim()).apply();
        String nm = i.getStringExtra("name");
        if (nm != null) U.prefs(this).edit().putString(U.P_NAME, nm.trim()).apply();
        String lt = i.getStringExtra("livetv");   // your Live TV addon link (without /manifest.json)
        if (lt != null) U.prefs(this).edit().putString(GuideActivity.P_SRC, lt.trim().replaceAll("/manifest\\.json$", "")).apply();
    }

    /** The setup wizard changed how Continue watching looks. */
    /** The setup wizard's weather step copies Home's clock and weather so people see where they sit. */
    CharSequence clockText() { return clock == null ? "" : clock.getText(); }

    int weatherIconType() { return weatherIcon == null || weatherIcon.getVisibility() != View.VISIBLE ? 0 : weatherIcon.type(); }

    CharSequence weatherTemp() { return weatherText == null ? "" : weatherText.getText(); }

    /** Stand-in Continue watching items (package name), shown only while the setup wizard's Customize view step is up. */
    static final String SAMPLE_PKG = "beacon.sample";
    private boolean cwSamples;

    /**
     * The setup wizard's Customize view step: with nothing in Continue watching yet (no Nuvio, or nothing watched), Home
     * shows four sample titles in the row so the shapes can be tried. Gone again once the step closes.
     */
    void setupSamples(boolean on) {
        if (cwSamples == on || cwRow == null) { cwSamples = on; return; }
        cwSamples = on;
        cwSig = "";
        fillContinue();
    }

    private List<Nuvio.Item> sampleItems() {
        List<Nuvio.Item> out = new ArrayList<>();
        // made-up titles, each with its own logo (assets/cw-sample-logo-N.png) on art of a contrasting colour
        String[] names = {"Night Train", "The Long Road", "Harbour Lights", "Quiet Hours"};
        long[][] times = {{42, 118}, {12, 54}, {75, 96}, {20, 140}};
        for (int i = 0; i < 4; i++) {
            Nuvio.Item it = new Nuvio.Item();
            it.pkg = SAMPLE_PKG;
            it.title = names[i];
            if (i == 1) it.episode = "S2 E3";
            it.poster = it.thumb = "asset:cw-sample-" + (i + 1) + ".jpg";
            it.logo = "asset:cw-sample-logo-" + (i + 1) + ".png";
            it.positionMs = times[i][0] * 60000L;
            it.durationMs = times[i][1] * 60000L;
            out.add(it);
        }
        return out;
    }

    void setupChangedCw() { cwSig = ""; fillContinue(); }

    /** The setup wizard closed: count it as input, so the screensaver doesn't start straight away. */
    void setupClosed() {
        lastInput = System.currentTimeMillis();
        reopenMenu = false;
        setupTopBar();
    }

    /** While the setup wizard is up, Home's top bar hides so it doesn't show through the wizard's own header. */
    void setupTopBar() {
        if (topBar == null) return;
        topBar.animate().cancel();
        topBar.animate().alpha(Setup.showing ? 0f : 1f).setDuration(Setup.showing ? 0 : 250).start();
    }

    private void askPermissions() {
        List<String> need = new ArrayList<>();
        for (String p : new String[] {Manifest.permission.READ_EXTERNAL_STORAGE,
                "com.android.providers.tv.permission.READ_EPG_DATA", "android.permission.READ_TV_LISTINGS"}) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
        }
        if (!need.isEmpty()) try { requestPermissions(need.toArray(new String[0]), 7); } catch (Throwable ignored) {}
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (player != null) { player.stop(); configurePlayer(); if (started) player.start(true); }
        loadNuvio();
    }

    // ================================================================== build

    private boolean artMode() { return U.MODE_NUVIO.equals(mode); }

    private void build() {
        mode = U.mode(this);
        EDGE = V.edge(this);
        wallArt = null; memPanel = null; topHint = null; scrim = null; menuPanel = null; menuHost = null; menuOpen = false;
        root.removeAllViews();
        root.setBackgroundColor(V.BG);
        player = null;
        wall = null;
        heroKey = null;
        ambient = false;
        V.artAccent = null;

        if (artMode()) {
            wall = new HeroWall(this);
            wall.setDriftMs(24000);
            wall.setStill(lowMem);
            wall.enableGlass();
            root.addView(wall, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        } else {
            player = new ScenePlayer(this);
            root.addView(player, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            configurePlayer();
            player.setListener(new ScenePlayer.Listener() {
                @Override public void onScene(Scene s, int index, int count) {
                    if (V.artTint(HomeActivity.this)) setAccent(s.accent);
                    if (heroKey == null) showGreeting();
                }
                @Override public void onProgress(float f) {}
            });
        }
        shade = new Shade(this);
        root.addView(shade, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        shade.set(V.BG, null);

        ui = new FrameLayout(this);
        root.addView(ui, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        buildTopBar();
        if (Setup.showing) topBar.setAlpha(0f);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        ui.addView(col, U.flp(U.MATCH, U.WRAP, Gravity.BOTTOM, 0, 0, 0, 0));
        col.setPadding(0, 0, 0, V.dp(22 + (EDGE - 48) / 2));
        buildHero(col);
        col.addView(space(24));
        buildContinue(col);
        buildServices(col);
        col.addView(space(14));
        buildApps(col);
        showGreeting();
        updateClock();
        loadWeather();
        // a setting changed from the setup wizard rebuilds Home too, but mustn't open the menu behind it
        if (reopenMenu) { reopenMenu = false; if (!Setup.showing) U.MAIN.post(() -> showMenu(true)); }
        checkWallSoon(WALL_CHECK_MS);
    }

    // ------------------------------------------------------------------ fallback wallpaper

    /** Last Continue watching item highlighted, and its backdrop: the wallpaper when nothing else has put one up. */
    private static final String P_WALL_KEY = "last_wall_key", P_WALL_ART = "last_wall_art";
    /** Long enough for the item that gets focus to put up its own picture first, so the screen doesn't fade twice. */
    private static final long WALL_CHECK_MS = 700;
    private final Runnable wallCheck = this::ensureWall;

    private void checkWallSoon(long ms) {
        U.MAIN.removeCallbacks(wallCheck);
        U.MAIN.postDelayed(wallCheck, ms);
    }

    private void rememberWall(Nuvio.Item it, String art) {
        if (SAMPLE_PKG.equals(it.pkg)) return;
        if (TextUtils.isEmpty(art) || art.equals(prefs.getString(P_WALL_ART, null)) && it.key().equals(prefs.getString(P_WALL_KEY, null))) return;
        prefs.edit().putString(P_WALL_KEY, it.key()).putString(P_WALL_ART, art).apply();
    }

    /**
     * The fallback picture: the last highlighted Continue watching item if it's still in the row, otherwise the
     * left-most one. Before the row has loaded (just updated, or Android closed beacon while a film played) it's
     * the saved picture of the last highlighted item.
     */
    private String fallbackWall() {
        String key = prefs.getString(P_WALL_KEY, null);
        Nuvio.Item pick = null;
        for (Nuvio.Item it : cwItems) if (it.key().equals(key)) { pick = it; break; }
        if (pick == null && !cwItems.isEmpty() && !SAMPLE_PKG.equals(cwItems.get(0).pkg)) pick = cwItems.get(0);
        String a = pick == null ? null : Img.sized(pick.art(), wallSize(this));
        return !TextUtils.isEmpty(a) ? a : prefs.getString(P_WALL_ART, null);
    }

    /** Home has no wallpaper up (fresh start, a rebuild, or a picture that failed to load): put the fallback up. */
    private void ensureWall() {
        if (wall == null || wall.hasImage() || isDestroyed()) return;
        final String art = fallbackWall();
        if (TextUtils.isEmpty(art)) return;
        final HeroWall w = wall;
        Img.load(this, art, wallW(this), bm -> {
            if (bm == null || wall != w || w.hasImage()) return;
            wallArt = art;
            w.show(bm);
            if (root.getBackground() != null) root.setBackground(null);
            if (artMode() && V.artTint(this) && artColors.get(art) != null && (heroKey == null || "greet".equals(heroKey))) setAccent(artColors.get(art));
        });
    }

    /** beacon's text in the chosen language (System > Language). */
    private String t(int id, Object... a) { return L.s(this, id, a); }

    private View space(float dp) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, V.dp(dp)));
        return v;
    }

    // ------------------------------------------------------------------ now playing

    private NowPlaying np;
    private LinearLayout npBox;
    private NowPlayingViews.Cover npCover;
    private NowPlayingViews.Dots npDots;
    private TextView npTop, npSub;
    private View npTip;

    private void startNowPlaying() {
        if (np == null) np = new NowPlaying(this, this::showTrack);
        np.stop();
        np.start();
    }

    private void showTrack(NowPlaying.Track t) {
        if (npBox == null) return;
        boolean show = t != null;
        if (!show && npBox.hasFocus() && menuPill != null) menuPill.requestFocus();
        npCover.bind(t);
        npDots.bind(np, t);
        if (t != null) {
            // the song on top (bigger), the artist under it (no artist: the app's name), like music apps do
            npTop.setText(t.title);
            npSub.setText(!TextUtils.isEmpty(t.artist) ? t.artist : appName(t.pkg));
        }
        npBox.setVisibility(show ? View.VISIBLE : View.GONE);
        npBox.setContentDescription(t == null ? null : t.title + (t.artist != null ? ", " + t.artist : ""));
        if (!show) hideNpTip();
    }

    /** Beside the menu pill: the cover, then the dots with the song and artist under them. OK plays or pauses. */
    private View buildNowPlaying() {
        final LinearLayout box = U.row(this);
        box.setFocusable(true);
        box.setFocusableInTouchMode(true);
        box.setPadding(0, 0, V.dp(13), 0);
        box.setVisibility(View.GONE);
        npCover = new NowPlayingViews.Cover(this);
        box.addView(npCover, new LinearLayout.LayoutParams(V.dp(46), V.dp(46)));
        LinearLayout col = U.col(this);
        npDots = new NowPlayingViews.Dots(this);
        col.addView(npDots, new LinearLayout.LayoutParams(U.MATCH, V.dp(NowPlayingViews.Dots.HEIGHT_DP)));
        npTop = V.text(this, "", 10.5f, 700, V.TEXT);
        V.ellipsize(npTop);
        npTop.setMaxWidth(V.dp(180));
        heroShadow(npTop);
        col.addView(npTop, lp(U.WRAP, U.WRAP, 0, 2, 0, 0));
        npSub = V.dim(V.text(this, "", 8, 500, V.TEXT), 0.62f);
        V.ellipsize(npSub);
        npSub.setMaxWidth(V.dp(180));
        heroShadow(npSub);
        col.addView(npSub, lp(U.WRAP, U.WRAP, 0, 0, 0, 0)); // WRAP: a MATCH_PARENT line wouldn't count towards the width
        box.addView(col, lp(U.WRAP, U.WRAP, 9, 0, 0, 0));
        // selected: a glass pill with the accent outline round it all, and pause (or play) on the cover
        box.setOnFocusChangeListener((v, has) -> {
            if (has) {
                android.graphics.drawable.GradientDrawable g = V.shape(U.alpha(0xFF282B38, 0.92f), 23, 0);
                g.setStroke(V.dp(2), V.accent());
                box.setBackground(g);
                U.MAIN.postDelayed(showNpTipIfFocused, 300);
            } else {
                box.setBackground(null);
                U.MAIN.removeCallbacks(showNpTipIfFocused);
                hideNpTip();
            }
            npCover.setSelectedLook(has);
        });
        box.setOnClickListener(v -> { if (np != null) np.toggle(); });
        box.setLongClickable(true);
        box.setOnLongClickListener(v -> { Sfx.select(); hideNpTip(); showNpMenu(); return true; });
        npBox = box;
        return box;
    }

    private final Runnable showNpTipIfFocused = () -> { if (npBox != null && npBox.hasFocus()) showNpTip(); };

    /** Under the focused song: what OK and holding OK do. */
    private void showNpTip() {
        hideNpTip();
        NowPlaying.Track tr = np == null ? null : np.track();
        if (npBox == null || ui == null || menuOpen || tr == null) return;
        LinearLayout box = U.col(this);
        box.setPadding(V.dp(10), V.dp(6), V.dp(10), V.dp(7));
        box.setBackground(V.shape(U.alpha(0xFF1E212A, 0.92f), 9, 0));
        box.addView(V.dim(V.text(this, t(R.string.np_hint), 8.5f, 500, V.TEXT), 0.75f));
        int[] r = new int[2], u = new int[2];
        npBox.getLocationInWindow(r);
        ui.getLocationInWindow(u);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(U.WRAP, U.WRAP, Gravity.TOP | Gravity.START);
        lp.topMargin = r[1] - u[1] + npBox.getHeight() + V.dp(8);
        box.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        lp.leftMargin = Math.max(V.dp(8), Math.min(r[0] - u[0], ui.getWidth() - box.getMeasuredWidth() - V.dp(8))); // stays on screen
        box.setAlpha(0f);
        ui.addView(box, lp);
        box.animate().alpha(1f).setDuration(150).start();
        npTip = box;
    }

    private void hideNpTip() {
        if (npTip != null && ui != null) ui.removeView(npTip);
        npTip = null;
    }

    private String appName(String pkg) {
        try { return getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0)).toString(); }
        catch (Throwable t) { return pkg; }
    }

    /** Hold OK on Now playing: previous, play/pause, next, open the app that's playing, start the screensaver, close. */
    private void showNpMenu() {
        final NowPlaying.Track tr = np == null ? null : np.track();
        if (tr == null) return;
        new ActionSheet(this, tr.title)
                .add(t(R.string.np_previous), Icon.PREV, () -> np.previous())
                .add(t(tr.playing ? R.string.np_pause : R.string.np_play), Icon.PLAY, () -> np.toggle())
                .add(t(R.string.np_next), Icon.NEXT, () -> np.next())
                .add(t(R.string.np_open, appName(tr.pkg)), Icon.APPS, () -> {
                    Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(tr.pkg);
                    if (i == null) i = getPackageManager().getLaunchIntentForPackage(tr.pkg);
                    if (i != null) try { startActivity(i); } catch (Throwable ignored) {}
                })
                .add(t(R.string.ss_start), Icon.MOON, () -> U.MAIN.postDelayed(this::enterAmbient, 300))
                .add(t(R.string.np_close), Icon.CLOSE, () -> np.close())
                .show();
    }

    /**
     * Menu > System > Now playing. Turning it on the first time gives beacon notification access (to see what's
     * playing) and audio output levels (for the dots) through network debugging, the same way as the Ad Blocker.
     */
    private View nowPlayingRow() {
        final LinearLayout row = menuButton(Icon.PLAY, t(R.string.np_title), t(R.string.np_sub), () -> {});
        final TextView state = V.text(this, "", 10, 800, V.TEXT);
        final Runnable paint = () -> state.setText(t(NowPlaying.enabled(this) ? R.string.on_caps : R.string.off_caps));
        paint.run();
        trail(row, state, U.WRAP, U.WRAP);
        menuRefreshers.add(paint);
        row.setOnClickListener(v -> {
            if (NowPlaying.enabled(this)) {
                prefs.edit().putBoolean(NowPlaying.P_ON, false).apply();
                paint.run();
                startNowPlaying();
                return;
            }
            enableNowPlaying(paint);
        });
        return row;
    }

    /**
     * Turns Now playing on (menu row and the setup wizard): grants the access it needs through network debugging
     * if it hasn't got it yet, then starts it. [after] runs once it's settled, on or not.
     */
    void enableNowPlaying(final Runnable after) {
        prefs.edit().putBoolean(NowPlaying.P_ON, true).apply();
        if (NowPlaying.granted(this)) { startNowPlaying(); if (after != null) after.run(); return; }
        Toast.makeText(this, t(R.string.working), Toast.LENGTH_SHORT).show();
        final android.content.Context app = getApplicationContext();
        U.IO.execute(() -> {
            final String out = AdbLocal.exec(app, NowPlaying.grantCommand(app));
            U.MAIN.postDelayed(() -> {
                if (isDestroyed()) return;
                if (out == null || !NowPlaying.granted(this)) {
                    adbFailed();
                } else {
                    Toast.makeText(this, t(R.string.done), Toast.LENGTH_SHORT).show();
                    startNowPlaying();
                }
                if (after != null) after.run();
            }, 600);
        });
    }

    /** "Not now" in the setup wizard. */
    void disableNowPlaying() {
        prefs.edit().putBoolean(NowPlaying.P_ON, false).apply();
        startNowPlaying();
    }

    // ------------------------------------------------------------------ top bar

    private void buildTopBar() {
        FrameLayout bar = new FrameLayout(this);
        bar.setClipChildren(false);
        ui.addView(bar, U.flp(U.MATCH, V.dp(34), Gravity.TOP, 0, 0, 0, 0));
        topBar = bar;
        ((FrameLayout.LayoutParams) bar.getLayoutParams()).topMargin = V.dp(26 + (EDGE - 48) / 2);
        bar.setPadding(V.dp(EDGE), 0, V.dp(EDGE), 0);

        // Left: beacon menu pill (customise Home). While a newer beacon build waits, its mark turns into the
        // colour compass with glowing rings, and Select goes straight to Update beacon (Back: the whole menu).
        LinearLayout menu = V.pill(this, 34, 12, 12);
        menu.setClipChildren(false);
        FrameLayout markBox = new FrameLayout(this);
        markBox.setClipChildren(false);
        menuMark = new Icon(this, Icon.BEACON);
        markBox.addView(menuMark, new FrameLayout.LayoutParams(V.dp(14), V.dp(14), Gravity.CENTER));
        menu.addView(markBox, new LinearLayout.LayoutParams(V.dp(18), V.dp(18)));
        menuMarkBox = markBox;
        TextView mt = V.text(this, "beacon", 15, 800, V.TEXT);
        mt.setLetterSpacing(-0.02f);
        menu.addView(mt, lp(U.WRAP, U.WRAP, 5, 0, 6, 0));
        // "Update ready", tucked away at zero width; slides out of the pill while an update waits (no music playing)
        FrameLayout labBox = new FrameLayout(this) {
            // the label keeps its full width while the box opens round it, so it slides into view rather than squashing
            @Override protected void measureChildWithMargins(View ch, int ws, int wu, int hs, int hu) {
                super.measureChildWithMargins(ch, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), 0, hs, hu);
            }
        };
        LinearLayout labRow = U.row(this);
        View div = new View(this);
        div.setBackgroundColor(0x4DFFFFFF);
        labRow.addView(div, lp(V.dp(1), V.dp(15), 2, 0, 9, 0));
        labRow.addView(new GradText(this, t(R.string.update_ready), 13), lp(U.WRAP, U.WRAP, 0, 0, 7, 0));
        labBox.addView(labRow, new FrameLayout.LayoutParams(U.WRAP, U.MATCH, Gravity.START | Gravity.CENTER_VERTICAL));
        // The pill lets its glow spill (clipChildren off), which also stops this box clipping the label to its own
        // width; clip to the box's outline instead, so the label only shows as far as the box has opened.
        labBox.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        labBox.setClipToOutline(true);
        menu.addView(labBox, new LinearLayout.LayoutParams(0, U.MATCH));
        updLabBox = labBox;
        updLabRow = labRow;
        Icon chev = new Icon(this, Icon.CHEVRON_DOWN);
        menu.addView(chev, new LinearLayout.LayoutParams(V.dp(11), V.dp(11)));
        V.tint(menu, V.TEXT);
        menu.setContentDescription(t(R.string.menu_customise));
        menu.setOnClickListener(v -> {
            if (menuOpen) closeMenu();
            else if (Updater.pending(this)) openMenuToUpdate();
            else showMenu();
        });
        menuPill = menu;
        menu.setId(View.generateViewId());
        LinearLayout left = U.row(this);
        left.setClipChildren(false);
        left.addView(menu, new LinearLayout.LayoutParams(U.WRAP, V.dp(34)));
        final View npView = buildNowPlaying();
        left.addView(npView, lp(U.WRAP, V.dp(46), 20, 0, 0, 0));
        // While music plays (Now playing beside the pill), "Update ready" slides down out from behind the pill instead
        LinearLayout cap = U.row(this);
        android.graphics.drawable.GradientDrawable cg = V.shape(U.alpha(0xFF1E212C, 0.94f), 13, 0);
        cg.setStroke(V.dp(1), 0x997FE3FF);
        cap.setBackground(cg);
        cap.setPadding(V.dp(12), 0, V.dp(12), 0);
        cap.addView(new GradText(this, t(R.string.update_ready), 11.5f), new LinearLayout.LayoutParams(U.WRAP, U.WRAP));
        cap.setAlpha(0f);
        cap.setVisibility(View.INVISIBLE);
        cap.setElevation(0f);
        bar.addView(cap, U.flp(U.WRAP, V.dp(26), Gravity.START | Gravity.TOP));
        updCap = cap;
        bar.addView(left, U.flp(U.WRAP, U.WRAP, Gravity.START | Gravity.CENTER_VERTICAL));

        // Centre: clock + weather
        LinearLayout mid = U.row(this);
        clock = V.text(this, "", 17, 400, V.TEXT);
        clock.setLetterSpacing(0.02f);
        heroShadow(clock);
        mid.addView(clock);
        weatherIcon = new Icon(this, Icon.SUN);
        weatherIcon.setColor(U.alpha(V.TEXT, 0.9f));
        weatherIcon.setVisibility(View.GONE);
        mid.addView(weatherIcon, lp(V.dp(14), V.dp(14), 12, 0, 4, 0));
        weatherText = V.text(this, "", 14, 400, U.alpha(V.TEXT, 0.9f));
        heroShadow(weatherText);
        mid.addView(weatherText);
        bar.addView(mid, U.flp(U.WRAP, U.WRAP, Gravity.CENTER));
        // Now playing sits centred in the space between the menu pill and the clock (at least 20dp from the pill)
        View.OnLayoutChangeListener centreNp = (v, l, t, r, b, ol, ot, or, ob) -> {
            if (npView.getVisibility() != View.VISIBLE || mid.getWidth() == 0) return;
            int gap = mid.getLeft() - (left.getLeft() + menu.getRight());
            // a long song name shortens (ends in "...") rather than run into the clock: the text may take what's
            // left of the gap after 20dp each side, the cover and the padding, and never more than 180dp
            View textCol = (View) npTop.getParent();
            int other = npView.getWidth() - textCol.getWidth();
            int textCap = Math.max(V.dp(60), Math.min(V.dp(180), gap - V.dp(40) - other));
            if (npTop.getMaxWidth() != textCap) {
                npTop.setMaxWidth(textCap);
                npSub.setMaxWidth(textCap);
                npView.post(npView::requestLayout);
                return; // centred on the next pass, at the new width
            }
            int want = Math.max(V.dp(20), (gap - npView.getWidth()) / 2);
            LinearLayout.LayoutParams nl = (LinearLayout.LayoutParams) npView.getLayoutParams();
            if (nl.leftMargin != want) { nl.leftMargin = want; npView.post(npView::requestLayout); }
        };
        npView.addOnLayoutChangeListener(centreNp);
        mid.addOnLayoutChangeListener(centreNp);

        if (np != null) showTrack(np.track()); // Home rebuilt: keep showing the song
        refreshUpdatePill();

        // Right: profile, ad blocking, TV inputs, settings
        LinearLayout right = U.row(this);
        right.setClipChildren(false);
        // The active Nuvio profile's picture; Select lists the profiles to switch to. Shown whenever a Nuvio app that
        // offers its profiles to launchers is installed (Nuvio Beacon does; official Nuvio doesn't yet).
        right.addView(buildProfileButton(), lp(V.dp(30), V.dp(30), 9, 0, 0, 0));
        // Ad blocking: turn it on or off and see what's been blocked. Crossed out while it's off.
        adIcon = new Icon(this, AdBlock.OFF.equals(AdBlock.mode(this)) ? Icon.SHIELD_OFF : Icon.SHIELD);
        adStatsBtn = V.iconButton(this, adIcon, t(R.string.ad_block));
        adStatsBtn.setOnClickListener(v -> showAdStats());
        right.addView(adStatsBtn, lp(V.dp(30), V.dp(30), 9, 0, 0, 0));
        // The choosable button: Device check-up, TV inputs or Network (hold OK, or Menu > System > Top bar button)
        right.addView(buildTopButton(), lp(V.dp(30), V.dp(30), 9, 0, 0, 0));
        View gear = roundButton(Icon.GEAR, t(R.string.projector_settings), v -> openProjectorSettings());
        right.addView(gear, lp(V.dp(30), V.dp(30), 9, 0, 0, 0));
        bar.addView(right, U.flp(U.WRAP, U.WRAP, Gravity.END | Gravity.CENTER_VERTICAL));
        // Like the rows below: Right on the last button and Left on the menu pill stay put instead of jumping off the bar.
        gear.setId(View.generateViewId());
        gear.setNextFocusRightId(gear.getId());
        menu.setNextFocusLeftId(menu.getId());
    }


    // ------------------------------------------------------------------ ad blocking stats

    private View adStatsBtn;
    private Icon adIcon;

    private void refreshAdStatsButton() {
        if (adIcon != null) adIcon.setType(AdBlock.OFF.equals(AdBlock.mode(this)) ? Icon.SHIELD_OFF : Icon.SHIELD);
    }

    /**
     * The panel under the shield button: the current ad blocking, an "Ad Blocker" button that slides the
     * four choices out (and back in once one is picked), and, with NextDNS + API key, what it blocked.
     */
    private void showAdStats() {
        final android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.TOP | Gravity.END);
            android.view.WindowManager.LayoutParams a = w.getAttributes();
            int[] at = new int[2];
            adStatsBtn.getLocationOnScreen(at);
            int screenW = getResources().getDisplayMetrics().widthPixels;
            a.x = Math.max(0, screenW - (at[0] + adStatsBtn.getWidth()) - V.dp(8));
            a.y = at[1] + adStatsBtn.getHeight() + V.dp(8);
            w.setAttributes(a);
        }
        final LinearLayout col = U.col(this);
        col.setPadding(V.dp(16), V.dp(14), V.dp(16), V.dp(12));
        col.setBackground(V.shape(V.MENU_PANEL, 18, V.MENU_PANEL_LINE));
        final View focus = fillAdPanel(d, col);

        d.setContentView(col, new ViewGroup.LayoutParams(V.dp(300), U.WRAP));
        d.show();
        Sfx.watch(d.getWindow());
        Sfx.open();
        if (focus != null) focus.requestFocus();
    }

    /** The open set of choices in the ad-blocking panel (null while folded away). */
    private Runnable adChoicesFold;

    /** Builds (or rebuilds, after a change) the ad-blocking panel's contents. Returns the view to select. */
    private View fillAdPanel(final android.app.Dialog d, final LinearLayout col) {
        col.removeAllViews();
        adChoicesFold = null;
        final String mode = AdBlock.mode(this);
        final boolean next = AdBlock.NEXTDNS.equals(mode);
        final boolean on = !AdBlock.OFF.equals(mode);

        LinearLayout head = U.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        Icon sh = new Icon(this, on ? Icon.SHIELD : Icon.SHIELD_OFF);
        sh.setColor(V.TEXT);
        head.addView(sh, new LinearLayout.LayoutParams(V.dp(18), V.dp(18)));
        LinearLayout names = U.col(this);
        names.addView(V.text(this, on ? adBlockLabel() : t(R.string.ad_block), 14, 700, V.TEXT));
        names.addView(V.dim(V.text(this, t(R.string.encrypted_dns), 9.5f, 500, V.TEXT), 0.6f));
        head.addView(names, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
        ((LinearLayout.LayoutParams) names.getLayoutParams()).leftMargin = V.dp(10);
        TextView chip = V.text(this, on ? t(R.string.ad_active) : t(R.string.off).toUpperCase(L.locale(this)), 9, 800, on ? V.INK : V.TEXT);
        chip.setPadding(V.dp(8), V.dp(3), V.dp(8), V.dp(3));
        chip.setBackground(V.shape(on ? V.accent() : U.alpha(V.TEXT, 0.15f), 10, 0));
        head.addView(chip);
        col.addView(head, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        // One "Ad Blocker" button; Select slides the four choices out under it.
        final Icon chev = new Icon(this, Icon.CHEVRON_DOWN);
        final View toggle = adChoice(t(R.string.ad_blocker_btn), chev, null);
        col.addView(toggle, lp(U.MATCH, V.dp(36), 0, 10, 0, 0));

        final LinearLayout choices = U.col(this);
        choices.setVisibility(View.GONE);
        col.addView(choices, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        final View[] current = new View[1];
        String[] modes = {AdBlock.ADGUARD, AdBlock.ADGUARD_ME, AdBlock.NEXTDNS, AdBlock.OFF};
        int[] labels = {R.string.ad_block_adguard, R.string.ad_block_adguard_me, R.string.ad_block_nextdns, R.string.ad_block_off};
        final boolean[] open = {false};
        final Runnable fold = () -> {
            if (!open[0]) return;
            open[0] = false;
            adChoicesFold = null;
            slide(choices, false, null);
            chev.animate().rotation(0f).setDuration(220).start();
            toggle.requestFocus();
        };
        for (int i = 0; i < modes.length; i++) {
            final String m = modes[i];
            final Icon check = new Icon(this, Icon.CHECK);
            check.setVisibility(m.equals(mode) ? View.VISIBLE : View.INVISIBLE);
            View row = adChoice(t(labels[i]), check, () -> {
                if (AdBlock.ADGUARD_ME.equals(m) || AdBlock.NEXTDNS.equals(m)) {
                    // These ask for an ID first: fold the choices away, then hand over to that screen.
                    open[0] = false;
                    adChoicesFold = null;
                    chev.animate().rotation(0f).setDuration(220).start();
                    slide(choices, false, () -> {
                        d.dismiss();
                        if (AdBlock.ADGUARD_ME.equals(m)) editAdGuard(); else editNextDns();
                    });
                    return;
                }
                fold.run();
                if (m.equals(AdBlock.mode(this))) return;
                applyAdBlock(m, "", "", () -> {
                    if (!d.isShowing()) return;
                    View f = fillAdPanel(d, col);
                    if (f != null) f.requestFocus();
                });
            });
            choices.addView(row, lp(U.MATCH, V.dp(36), 10, 3, 0, 0));
            if (current[0] == null || m.equals(mode)) current[0] = row;
        }
        toggle.setOnClickListener(v -> {
            Sfx.select();
            if (open[0]) { fold.run(); return; }
            open[0] = true;
            adChoicesFold = fold;
            chev.animate().rotation(180f).setDuration(220).start();
            slide(choices, true, null);
            if (current[0] != null) current[0].requestFocus();
        });
        // Back folds the choices away before it closes the panel.
        d.setOnKeyListener((dlg, code, e) -> {
            if (code != android.view.KeyEvent.KEYCODE_BACK || adChoicesFold == null) return false;
            if (e.getAction() == android.view.KeyEvent.ACTION_UP) adChoicesFold.run();
            return true;
        });

        final LinearLayout body = U.col(this);
        if (on) col.addView(body, lp(U.MATCH, U.WRAP, 0, 12, 0, 0));
        if (!on) {
            // nothing more to show
        } else if (!next || !NextDnsStats.configured(this)) {
            body.addView(V.dim(V.text(this, t(next ? R.string.stats_need_key : R.string.stats_adguard), 11, 500, V.TEXT), 0.8f));
            if (AdBlock.ADGUARD.equals(mode)) body.addView(V.dim(V.text(this, t(R.string.adguard_misses), 11, 500, V.TEXT), 0.8f), lp(U.WRAP, U.WRAP, 0, 6, 0, 0));
        } else {
            body.addView(V.dim(V.text(this, t(R.string.stats_loading), 11, 500, V.TEXT), 0.7f));
            final android.content.Context app = getApplicationContext();
            U.IO.execute(() -> {
                final NextDnsStats.Stats st = NextDnsStats.load(app);
                U.MAIN.post(() -> { if (d.isShowing() && body.getParent() == col) fillAdStats(body, st); });
            });
        }
        return toggle;
    }

    /** Slides a block open (height grows, rows drift down into place) or shut, then runs {@code done}. */
    private void slide(final View v, final boolean open, final Runnable done) {
        v.animate().cancel();
        final ViewGroup.LayoutParams p = v.getLayoutParams();
        int w = ((View) v.getParent()).getWidth();
        v.measure(View.MeasureSpec.makeMeasureSpec(Math.max(1, w - ((View) v.getParent()).getPaddingLeft() - ((View) v.getParent()).getPaddingRight()), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        final int full = v.getMeasuredHeight();
        final int from = open ? 0 : (v.getVisibility() == View.VISIBLE ? v.getHeight() : 0), to = open ? full : 0;
        p.height = from;
        v.setLayoutParams(p);
        v.setVisibility(View.VISIBLE);
        v.setAlpha(open ? 0f : 1f);
        v.setTranslationY(open ? -V.dpf(10) : 0f);
        v.animate().alpha(open ? 1f : 0f).translationY(open ? 0f : -V.dpf(10)).setDuration(220).start();
        android.animation.ValueAnimator a = android.animation.ValueAnimator.ofInt(from, to);
        a.setDuration(220);
        a.setInterpolator(new android.view.animation.DecelerateInterpolator());
        a.addUpdateListener(an -> { p.height = (Integer) an.getAnimatedValue(); v.setLayoutParams(p); });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator an) {
                p.height = U.WRAP;
                v.setLayoutParams(p);
                if (!open) v.setVisibility(View.GONE);
                if (done != null) done.run();
            }
        });
        a.start();
    }

    /** One row in the ad-blocking panel: a pill row like the profile list, with an icon on the right (tick or chevron). */
    private View adChoice(String label, final Icon mark, final Runnable run) {
        final LinearLayout row = U.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(V.dp(12), 0, V.dp(12), 0);
        row.setFocusable(true);
        row.setFocusableInTouchMode(true);
        row.setBackground(V.shape(0, 25, 0));
        final TextView name = V.text(this, label, 12, 600, V.TEXT);
        V.ellipsize(name);
        row.addView(name, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
        mark.setColor(V.TEXT);
        row.addView(mark, lp(V.dp(13), V.dp(13), 8, 0, 0, 0));
        row.setOnFocusChangeListener((v, has) -> {
            row.setBackground(V.shape(has ? V.TEXT : 0, 25, 0));
            name.setTextColor(has ? V.INK : V.TEXT);
            mark.setColor(has ? V.INK : V.TEXT);
        });
        if (run != null) row.setOnClickListener(v -> { Sfx.select(); run.run(); });
        return row;
    }

    private void fillAdStats(LinearLayout body, NextDnsStats.Stats st) {
        body.removeAllViews();
        if (st.reaching != null) {
            LinearLayout pr = U.row(this);
            pr.setGravity(Gravity.CENTER_VERTICAL);
            Icon pi = new Icon(this, st.reaching ? Icon.CHECK : Icon.SHIELD_OFF);
            pi.setColor(st.reaching ? V.accent() : 0xFFFF8A65);
            pr.addView(pi, new LinearLayout.LayoutParams(V.dp(13), V.dp(13)));
            TextView pt = V.text(this, t(st.reaching ? R.string.dns_reaching : R.string.dns_not_reaching), 10.5f, 600, V.TEXT);
            pr.addView(pt, lp(0, U.WRAP, 8, 0, 0, 0));
            ((LinearLayout.LayoutParams) pt.getLayoutParams()).weight = 1f;
            body.addView(pr, lp(U.MATCH, U.WRAP, 0, 0, 0, 10));
        }
        if (st.error != null) {
            int msg = st.httpCode == 401 || st.httpCode == 403 ? R.string.stats_bad_key
                    : st.httpCode == 404 ? R.string.stats_bad_id
                    : st.httpCode == 0 ? R.string.stats_offline : R.string.stats_error;
            body.addView(V.dim(V.text(this, t(msg), 11, 500, V.TEXT), 0.8f));
            return;
        }
        java.text.NumberFormat nf = java.text.NumberFormat.getIntegerInstance(L.locale(this));
        body.addView(V.text(this, t(R.string.stats_head, nf.format(st.blocked)), 15, 700, V.TEXT));
        LinearLayout tiles = U.row(this);
        long pct = st.total == 0 ? 0 : Math.round(st.blocked * 100.0 / st.total);
        String[][] vals = {{nf.format(st.blocked), t(R.string.stat_blocked)}, {nf.format(st.total), t(R.string.stat_lookups)}, {pct + "%", t(R.string.stat_pct)}};
        for (int i = 0; i < vals.length; i++) {
            LinearLayout tile = U.col(this);
            tile.setPadding(V.dp(10), V.dp(8), V.dp(10), V.dp(8));
            tile.setBackground(V.shape(U.alpha(V.TEXT, 0.08f), 12, 0));
            tile.addView(V.text(this, vals[i][0], 15, 700, i == 0 ? V.accent() : V.TEXT));
            tile.addView(V.dim(V.text(this, vals[i][1], 9.5f, 500, V.TEXT), 0.65f));
            tiles.addView(tile, lp(0, U.WRAP, i == 0 ? 0 : 6, 0, 0, 0));
            ((LinearLayout.LayoutParams) tile.getLayoutParams()).weight = 1f;
        }
        body.addView(tiles, lp(U.MATCH, U.WRAP, 0, 10, 0, 0));
        if (!st.topBlocked.isEmpty()) {
            body.addView(V.dim(V.caps(this, t(R.string.most_blocked), 8.5f, V.TEXT), 0.6f), lp(U.WRAP, U.WRAP, 0, 12, 0, 4));
            for (String[] dmn : st.topBlocked) {
                LinearLayout r = U.row(this);
                TextView dn = V.text(this, dmn[0], 11, 500, V.TEXT);
                V.ellipsize(dn);
                r.addView(dn, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
                r.addView(V.dim(V.text(this, dmn[1], 11, 600, V.TEXT), 0.7f));
                body.addView(r, lp(U.MATCH, U.WRAP, 0, 2, 0, 0));
            }
        }
        body.addView(V.dim(V.caps(this, t(R.string.this_week), 8.5f, V.TEXT), 0.6f), lp(U.WRAP, U.WRAP, 0, 12, 0, 4));
        LinearLayout wk = U.row(this);
        wk.setGravity(Gravity.BOTTOM);
        LinearLayout wkText = U.col(this);
        wkText.addView(V.text(this, t(R.string.week_blocked, nf.format(st.weekBlocked)), 12, 600, V.TEXT));
        if (!TextUtils.isEmpty(st.topWeek)) {
            TextView tw = V.dim(V.text(this, t(R.string.week_top, st.topWeek), 10, 500, V.TEXT), 0.65f);
            V.ellipsize(tw);
            wkText.addView(tw);
        }
        wk.addView(wkText, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
        // Seven bars, oldest to today, scaled to the busiest day (today in the accent colour).
        long max = 1;
        for (long v : st.week) max = Math.max(max, v);
        LinearLayout bars = U.row(this);
        bars.setGravity(Gravity.BOTTOM);
        java.text.SimpleDateFormat dayFmt = new java.text.SimpleDateFormat("EEEEE", L.locale(this));
        java.util.Calendar day = java.util.Calendar.getInstance();
        day.add(java.util.Calendar.DAY_OF_YEAR, -6);
        for (int i = 0; i < 7; i++) {
            LinearLayout c = U.col(this);
            c.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
            View bar = new View(this);
            bar.setBackground(V.shape(i == 6 ? V.accent() : U.alpha(V.TEXT, 0.35f), 2, 0));
            int h = Math.max(V.dp(2), (int) (V.dp(26) * st.week[i] / max));
            c.addView(bar, new LinearLayout.LayoutParams(V.dp(6), h));
            c.addView(V.dim(V.text(this, dayFmt.format(day.getTime()), 8, 600, V.TEXT), i == 6 ? 0.9f : 0.5f), lp(U.WRAP, U.WRAP, 0, 3, 0, 0));
            day.add(java.util.Calendar.DAY_OF_YEAR, 1);
            bars.addView(c, lp(V.dp(12), U.WRAP, i == 0 ? 0 : 1, 0, 0, 0));
        }
        wk.addView(bars, lp(U.WRAP, U.WRAP, 10, 0, 0, 0));
        body.addView(wk, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        if (st.listHits > 0) body.addView(V.dim(V.text(this, t(R.string.list_hits, nf.format(st.listHits)), 10, 500, V.TEXT), 0.75f), lp(U.WRAP, U.WRAP, 0, 8, 0, 0));
    }

    // ------------------------------------------------------------------ Nuvio profile button

    private FrameLayout profileBtn;
    private ImageView profileImg;
    private TextView profileInitial;
    private Icon profileGlyph;
    /** A Nuvio app that offers profiles is installed (the button shows even before it answers). */
    private String profileSource;
    private List<NuvioProfiles.Profile> profiles;
    private String profilePkg;
    private int profileLoads;

    private final Runnable profileReload = this::refreshProfiles;

    private final android.database.ContentObserver profileObserver = new android.database.ContentObserver(U.MAIN) {
        @Override public void onChange(boolean selfChange) {
            U.MAIN.removeCallbacks(profileReload);
            U.MAIN.postDelayed(profileReload, 400);
        }
    };

    private View buildProfileButton() {
        final FrameLayout b = new FrameLayout(this);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setClipChildren(false);
        b.setPadding(V.dp(2), V.dp(2), V.dp(2), V.dp(2));
        b.setContentDescription(t(R.string.nuvio_profile));

        FrameLayout face = new FrameLayout(this);
        face.setBackground(V.shape(0xFF1E88E5, 15, 0));
        V.circle(face);
        profileInitial = V.text(this, "", 14, 800, V.TEXT);
        profileInitial.setGravity(Gravity.CENTER);
        face.addView(profileInitial, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        profileImg = V.image(this, ImageView.ScaleType.CENTER_CROP);
        face.addView(profileImg, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        profileGlyph = new Icon(this, Icon.PERSON);
        profileGlyph.setVisibility(View.GONE);
        face.addView(profileGlyph, U.flp(V.dp(17), V.dp(17), Gravity.CENTER));
        b.addView(face, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

        b.setBackground(V.shape(0, 15, 0));
        b.setOnFocusChangeListener((v, has) -> {
            b.setBackground(has ? ring() : V.shape(0, 15, 0));
            b.animate().scaleX(has ? 1.1f : 1f).scaleY(has ? 1.1f : 1f).setDuration(150).start();
        });
        b.setOnClickListener(v -> showProfileMenu());
        b.setVisibility(View.GONE);
        profileBtn = b;
        if (profiles != null) {
            // Home was rebuilt (language, layout, theme...): the profile is already known, so paint it now.
            paintProfileButton(NuvioProfiles.active(profiles));
            return b;
        }
        // The last known profile at once (before Nuvio answers); refreshed when it does. With nothing remembered
        // yet (first boot, or Nuvio still starting), a plain person shows until Nuvio answers.
        final List<NuvioProfiles.Profile> last = NuvioProfiles.cached(this);
        if (last != null) U.MAIN.post(() -> { if (profileBtn == b && profiles == null) showProfile(last); });
        else {
            if (profileSource == null) profileSource = NuvioProfiles.installedSource(this);
            paintProfileButton(null);
        }
        return b;
    }

    private static GradientDrawable ring() {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(0);
        g.setStroke(V.dp(2), V.TEXT);
        return g;
    }

    private void observeProfiles() {
        String pkg = U.nuvio();
        if (pkg.equals(profilePkg)) return;
        try { getContentResolver().unregisterContentObserver(profileObserver); } catch (Throwable ignored) {}
        try {
            for (String src : NuvioProfiles.sources())
                getContentResolver().registerContentObserver(NuvioProfiles.uri(src), true, profileObserver);
            profilePkg = pkg;
        } catch (Throwable ignored) {} // retried on the next resume
    }

    /** Re-reads Nuvio's profiles off the main thread and updates the button. */
    /** Waits between asks while Nuvio doesn't answer (it is starting up, or being updated). */
    private static final int[] PROFILE_RETRY_MS = {2000, 4000, 8000, 15000, 30000};
    private int profileRetries;
    private final Runnable profileRetry = this::refreshProfiles;

    /**
     * Re-reads Nuvio's profiles off the main thread and updates the button. While Nuvio doesn't answer (just
     * updated, or still starting), the last known profile stays on the button and beacon asks again a few times.
     */
    private void refreshProfiles() {
        final int load = ++profileLoads;
        U.IO.execute(() -> {
            final List<NuvioProfiles.Profile> list = NuvioProfiles.load(getApplicationContext());
            final List<NuvioProfiles.Profile> last = list == null ? NuvioProfiles.cached(getApplicationContext()) : null;
            final String source = list != null ? list.get(0).pkg : NuvioProfiles.installedSource(getApplicationContext());
            U.MAIN.post(() -> {
                if (load != profileLoads) return;
                profileSource = source;
                U.MAIN.removeCallbacks(profileRetry);
                if (list != null) {
                    profileRetries = 0;
                    NuvioProfiles.save(this, list);
                    showProfile(list);
                    return;
                }
                showProfile(last);   // null when there's nothing to fall back on: a plain person shows while Nuvio is installed
                if ((last != null || source != null) && profileRetries < PROFILE_RETRY_MS.length)
                    U.MAIN.postDelayed(profileRetry, PROFILE_RETRY_MS[profileRetries++]);
            });
        });
    }

    /** Asks Nuvio again from the start (after it was installed or updated, or on returning to Home). */
    private void refreshProfilesAfresh(long delayMs) {
        profileRetries = 0;
        U.MAIN.removeCallbacks(profileRetry);
        if (delayMs <= 0) refreshProfiles(); else U.MAIN.postDelayed(profileRetry, delayMs);
    }

    /** Name of the active Nuvio profile, shown on the Continue watching heading (null: plain heading). */
    private String cwOwner;

    /** "Anthony’s continue watching" when a Nuvio profile is known, else "Continue watching". */
    private String cwHeading() {
        if (TextUtils.isEmpty(cwOwner)) return t(R.string.cw);
        String n = cwOwner.trim();
        return t(n.toLowerCase(Locale.ROOT).endsWith("s") ? R.string.cw_named_s : R.string.cw_named, n);
    }

    /** Sets the heading: white text, with the profile's name (when there is one) in the given theme colour. */
    private void paintCwHead(int accent) {
        if (cwHead == null) return;
        String text = cwHeading();
        if (TextUtils.isEmpty(cwOwner)) { cwHead.setText(text); return; }
        android.text.SpannableString sp = new android.text.SpannableString(text);
        // the name (and in English its ’s), wherever the language puts it
        String n = cwOwner.trim();
        int start = Math.max(0, text.indexOf(n)), end = Math.min(text.length(), start + n.length());
        if (end < text.length() && text.charAt(end) == '\u2019') { end++; if (end < text.length() && text.charAt(end) == 's') end++; }
        sp.setSpan(new android.text.style.ForegroundColorSpan(accent), start, end,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        cwHead.setText(sp);
    }

    private void showProfile(List<NuvioProfiles.Profile> list) {
        if (profileBtn == null) return;
        profiles = list;
        final NuvioProfiles.Profile p = NuvioProfiles.active(list);
        // Just after a switch from beacon, Nuvio can still report the old profile for a moment: don't flip settings back.
        boolean stale = p != null && switchingTo >= 0 && p.id != switchingTo && android.os.SystemClock.elapsedRealtime() < switchingUntil;
        if (p != null && !stale) useProfileSettings(p.id);
        cwOwner = p == null ? null : p.name;
        int wasProfile = activeProfileId;
        activeProfileId = p == null ? -1 : p.id;
        if (p != null) rememberProfileColour(p);
        if (activeProfileId != wasProfile) syncCollectionProfile();
        loadCollections();
        paintCwHead(V.accent());
        paintProfileButton(p);
    }

    private void paintProfileButton(NuvioProfiles.Profile p) {
        if (profileBtn == null) return;
        if (p == null) {
            if (profileSource == null) {   // no Nuvio app that offers profiles is installed
                if (profileBtn.hasFocus() && menuPill != null) menuPill.requestFocus();
                profileBtn.setVisibility(View.GONE);
                return;
            }
            // Nuvio hasn't said whose profile is active yet: keep the button in place with a plain person.
            profileBtn.setContentDescription(t(R.string.nuvio_profile));
            ((View) profileImg.getParent()).setBackground(V.shape(U.alpha(V.TEXT, 0.16f), 15, 0));
            profileInitial.setText("");
            profileImg.setTag(null);
            profileImg.setImageDrawable(null);
            profileGlyph.setColor(U.alpha(V.TEXT, 0.85f));
            profileGlyph.setVisibility(View.VISIBLE);
            profileBtn.setVisibility(View.VISIBLE);
            return;
        }
        profileGlyph.setVisibility(View.GONE);
        profileBtn.setContentDescription(t(R.string.nuvio_profile_named, p.name));
        ((View) profileImg.getParent()).setBackground(V.shape(p.colorInt(), 15, 0));
        profileInitial.setText(p.initial());
        setAvatar(profileImg, p, 96);
        profileBtn.setVisibility(View.VISIBLE);
    }

    private int activeProfileId = -1;
    private int switchingTo = -1;
    private long switchingUntil;

    /**
     * Uses the settings of this Nuvio profile (see ProfilePrefs) and updates Home once for what looks different:
     * a rebuild for language, layout or surface, lighter updates for the rest. Nothing happens when they match.
     */
    private void useProfileSettings(int profileId) {
        java.util.Set<String> ch = ProfilePrefs.get(this).useProfile(String.valueOf(profileId));
        applySettingChanges(ch);
    }

    private void applySettingChanges(java.util.Set<String> ch) {
        if (ch.isEmpty()) return;
        if (ch.contains(Sfx.P_ON) || ch.contains(Sfx.P_VOL)) Sfx.reload(this);
        boolean lang = ch.contains(L.P_LANG);
        if (lang) { L.reset(); Streaming.forgetRows(); }
        boolean themed = ch.contains("theme") || ch.contains("theme_mode") || ch.contains("art_colours");
        boolean rebuild = lang;
        for (String k : new String[] {"edge", "svc_off", "focus_glow", "surface", "app_style"}) rebuild |= ch.contains(k);
        if (rebuild) {
            V.loadTheme(this);
            if (player != null) player.stop();
            build();
            if (started) startBackground();
            fillRows();
            paintProfileButton(NuvioProfiles.active(profiles));
            if (themed) applyThemeMode();
            return;
        }
        if (ch.contains("theme")) applyThemeInstant();
        if (ch.contains("theme_mode") || ch.contains("art_colours")) applyThemeMode();
        if (ch.contains("cw_style") || ch.contains("cw_rings") || ch.contains("cw_titles") || ch.contains(CwSources.P_ONLY) || ch.contains(CwSources.P_LIST)) { cwSig = ""; fillContinue(); }
        if (ch.contains("svc_order") || ch.contains("svc_hidden") || ch.contains("live_pos") || ch.contains("live_hidden")) refreshServices(null);
        else if (ch.contains(NuvioCollections.P_SRC)) refillServicesKeepingFocus();
        if (ch.contains("pins")) loadApps();
    }

    /** "Follow Nuvio": the accent of the active profile's Nuvio theme (the colour Nuvio highlights with). */
    private void rememberProfileColour(final NuvioProfiles.Profile p) {
        setProfileAccent(p.id, p.accentInt());
    }

    private void setProfileAccent(int profileId, int colour) {
        if (profileId != activeProfileId) return;
        if (prefs.getInt("last_nuvio_accent", 0) == colour) return;
        prefs.edit().putInt("last_nuvio_accent", colour).apply();
        if ("nuvio".equals(V.themeMode(this))) applyThemeMode();
    }

    private void setAvatar(final ImageView iv, NuvioProfiles.Profile p, int px) {
        final String uri = p.avatar;
        iv.setTag(uri);
        if (TextUtils.isEmpty(uri)) { iv.setImageDrawable(null); return; }
        Bitmap hit = Img.cached(uri, px);
        if (hit != null) { iv.setImageBitmap(hit); return; }
        iv.setImageDrawable(null);
        Img.load(this, uri, px, bmp -> { if (uri.equals(iv.getTag())) iv.setImageBitmap(bmp); });
    }

    /** A small sheet listing Nuvio's profiles; picking one makes it active in Nuvio too. */
    private void showProfileMenu() {
        final List<NuvioProfiles.Profile> list = profiles;
        if (list == null || list.isEmpty()) {
            // Nuvio hasn't answered yet: open its own profile screen (that starts it, and beacon fills in once it answers).
            refreshProfilesAfresh(0);
            if (profileSource == null || !NuvioProfiles.openPicker(this, profileSource))
                Toast.makeText(this, t(R.string.open_nuvio_failed), Toast.LENGTH_SHORT).show();
            return;
        }
        final android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.TOP | Gravity.END);
            android.view.WindowManager.LayoutParams a = w.getAttributes();
            int[] at = new int[2];
            profileBtn.getLocationOnScreen(at);
            int screenW = getResources().getDisplayMetrics().widthPixels;
            a.x = Math.max(0, screenW - (at[0] + profileBtn.getWidth()) - V.dp(8));
            a.y = at[1] + profileBtn.getHeight() + V.dp(8);
            w.setAttributes(a);
        }

        LinearLayout col = U.col(this);
        col.setPadding(V.dp(9), V.dp(9), V.dp(9), V.dp(9));
        col.setBackground(V.shape(V.MENU_PANEL, 18, V.MENU_PANEL_LINE));
        TextView title = V.text(this, t(U.beaconBuild(list.get(0).pkg) ? R.string.profiles_nb : R.string.profiles_nuvio), 10, 500, U.alpha(V.TEXT, 0.65f));
        title.setPadding(V.dp(8), V.dp(4), 0, V.dp(6));
        col.addView(title, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        View focus = null;
        for (final NuvioProfiles.Profile p : list) {
            final LinearLayout row = U.row(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(V.dp(6), 0, V.dp(12), 0);
            row.setFocusable(true);
            row.setFocusableInTouchMode(true);
            row.setBackground(V.shape(0, 25, 0));

            FrameLayout face = new FrameLayout(this);
            face.setBackground(V.shape(p.colorInt(), 14, 0));
            V.circle(face);
            TextView ini = V.text(this, p.initial(), 12, 800, V.TEXT);
            ini.setGravity(Gravity.CENTER);
            face.addView(ini, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            ImageView iv = V.image(this, ImageView.ScaleType.CENTER_CROP);
            face.addView(iv, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            setAvatar(iv, p, 96);
            row.addView(face, new LinearLayout.LayoutParams(V.dp(28), V.dp(28)));

            final TextView name = V.text(this, p.name, 12.5f, 600, V.TEXT);
            V.ellipsize(name);
            row.addView(name, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
            ((LinearLayout.LayoutParams) name.getLayoutParams()).leftMargin = V.dp(10);
            if (p.pin) {
                TextView pin = V.text(this, t(R.string.pin), 9.5f, 700, U.alpha(V.TEXT, 0.6f));
                row.addView(pin, lp(U.WRAP, U.WRAP, 8, 0, 0, 0));
            }
            final Icon check = new Icon(this, Icon.CHECK);
            check.setColor(V.TEXT);
            check.setVisibility(p.active ? View.VISIBLE : View.INVISIBLE);
            row.addView(check, lp(V.dp(13), V.dp(13), 8, 0, 0, 0));

            row.setOnFocusChangeListener((v, has) -> {
                row.setBackground(V.shape(has ? V.TEXT : 0, 25, 0));
                name.setTextColor(has ? V.INK : V.TEXT);
                check.setColor(has ? V.INK : V.TEXT);
            });
            row.setOnClickListener(v -> {
                Sfx.select();
                d.dismiss();
                if (!p.active) switchProfile(p);
            });
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(U.MATCH, V.dp(40));
            rp.topMargin = V.dp(4);
            col.addView(row, rp);
            if (focus == null || p.active) focus = row;
        }
        d.setContentView(col, new ViewGroup.LayoutParams(V.dp(240), U.WRAP));
        d.show();
        Sfx.watch(d.getWindow());
        Sfx.open();
        final View f = focus;
        if (f != null) f.post(f::requestFocus);
    }

    private void switchProfile(final NuvioProfiles.Profile p) {
        if (p.pin) { openNuvioProfiles(p); return; }
        U.IO.execute(() -> {
            final String r = NuvioProfiles.switchTo(getApplicationContext(), p);
            U.MAIN.post(() -> {
                if ("ok".equals(r)) {
                    // Show the new profile's name and colour now, before Continue watching reloads and flashes,
                    // so the flash never lands on the previous profile's colour.
                    activeProfileId = p.id;
                    cwOwner = p.name;
                    switchingTo = p.id;
                    switchingUntil = android.os.SystemClock.elapsedRealtime() + 5000;
                    useProfileSettings(p.id);
                    syncCollectionProfile();
                    loadCollections();
                    paintProfileButton(p);
                    rememberProfileColour(p);
                    paintCwHead(V.accent());
                    refreshProfiles();
                    U.MAIN.postDelayed(profileReload, 1200); // Nuvio can report the new active profile a moment late
                    // The row's own popup says "Switched to …'s profile"; if the row doesn't visibly change, say it anyway.
                    final long asked = android.os.SystemClock.elapsedRealtime();
                    U.MAIN.postDelayed(() -> { if (cwNoticeAt < asked && p.name != null && p.name.equals(cwOwner)) showCwNotice(); }, 6000);
                    nuvioAt = 0;
                    cwSwitchSettleUntil = android.os.SystemClock.elapsedRealtime() + CW_SWITCH_SETTLE_MS;
                    cwLead = true;
                    cwSwitchFlashed = false;   // a new switch gets its own flash
                    loadNuvio(true);
                } else if ("pin_required".equals(r)) {
                    openNuvioProfiles(p);
                } else {
                    Toast.makeText(this, t(R.string.switch_failed), Toast.LENGTH_SHORT).show();
                    refreshProfiles();
                }
            });
        });
    }

    /** PIN-protected profiles are chosen in Nuvio itself, so the PIN stays in Nuvio. */
    private void openNuvioProfiles(NuvioProfiles.Profile p) {
        if (NuvioProfiles.openPicker(this, p.pkg)) {
            Toast.makeText(this, t(R.string.has_pin, p.name), Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, t(R.string.open_nuvio_failed), Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------------ top bar button (check-up / TV inputs / network)

    static final String P_TOP_BTN = "top_btn";   // per device: "checkup", "inputs", "network"; unset = picked for the device
    static final String TB_CHECKUP = "checkup", TB_INPUTS = "inputs", TB_NETWORK = "network";
    private static final String[] TB_ALL = {TB_CHECKUP, TB_INPUTS, TB_NETWORK};

    private Icon topIcon;
    private View topDot, topHint;
    private Boolean realInputs;
    private CheckUp.Report checkReport;

    /** What the button does when nobody has picked: TV inputs on TVs with HDMI/antenna inputs, the check-up elsewhere (Shield). */
    private String topDefault() {
        if (realInputs == null) {
            boolean any = false;
            for (TvIn in : tvInputs()) if (!in.app) { any = true; break; }
            realInputs = any;
        }
        return realInputs ? TB_INPUTS : TB_CHECKUP;
    }

    String topMode() {
        String m = prefs.getString(P_TOP_BTN, null);
        for (String k : TB_ALL) if (k.equals(m)) return m;
        return topDefault();
    }

    private String topLabel(String m) {
        return TB_INPUTS.equals(m) ? t(R.string.inputs) : TB_NETWORK.equals(m) ? t(R.string.tb_network) : t(R.string.chk_title);
    }

    private int topGlyph(String m) {
        return TB_INPUTS.equals(m) ? Icon.INPUT : TB_NETWORK.equals(m) ? Icon.WIFI : Icon.PULSE;
    }

    private View buildTopButton() {
        String m = topMode();
        topIcon = new Icon(this, topGlyph(m));
        inputBtn = V.iconButton(this, topIcon, topLabel(m));
        FrameLayout b = (FrameLayout) inputBtn;
        b.setClipChildren(false);
        // An alert you haven't looked at yet (storage almost full...): a small dot, gone once the check-up has been opened
        topDot = new View(this);
        topDot.setBackground(V.shape(0xFFFFB454, 5, 0xFF1B1D26));
        topDot.setVisibility(View.GONE);
        FrameLayout.LayoutParams dp = new FrameLayout.LayoutParams(V.dp(9), V.dp(9), Gravity.TOP | Gravity.END);
        dp.topMargin = -V.dp(1);
        dp.rightMargin = -V.dp(1);
        b.addView(topDot, dp);
        inputBtn.setOnClickListener(v -> topButtonPressed());
        inputBtn.setLongClickable(true);
        inputBtn.setOnLongClickListener(v -> { Sfx.select(); hideTopHint(); showTopPicker(); return true; });
        final View.OnFocusChangeListener style = inputBtn.getOnFocusChangeListener();
        inputBtn.setOnFocusChangeListener((v, has) -> {
            if (style != null) style.onFocusChange(v, has);
            if (has) U.MAIN.postDelayed(showHintIfFocused, 350); else { U.MAIN.removeCallbacks(showHintIfFocused); hideTopHint(); }
        });
        return inputBtn;
    }

    private final Runnable showHintIfFocused = () -> { if (inputBtn != null && inputBtn.hasFocus()) showTopHint(); };

    private void topButtonPressed() {
        hideTopHint();
        String m = topMode();
        if (TB_INPUTS.equals(m)) showInputMenu();
        else if (TB_NETWORK.equals(m)) openNetworkSettings();
        else openCheckUp();
    }

    private void openNetworkSettings() {
        for (String a : new String[] {android.provider.Settings.ACTION_WIFI_SETTINGS, android.provider.Settings.ACTION_WIRELESS_SETTINGS, android.provider.Settings.ACTION_SETTINGS}) {
            try { startActivity(new Intent(a)); return; } catch (Throwable ignored) {}
        }
    }

    void openCheckUp() {
        hideTopHint();
        if (topDot != null) topDot.setVisibility(View.GONE);
        String ad = AdBlock.OFF.equals(AdBlock.mode(this)) ? null : adBlockLabel();
        CheckUp.show(this, ad, this::refreshCheckDot);
    }

    /** Measures in the background, then shows the dot if there's an alert no opened check-up has shown yet. */
    private void refreshCheckDot() {
        final android.content.Context app = getApplicationContext();
        U.IO.execute(() -> {
            final CheckUp.Report r = CheckUp.measure(app);
            final boolean dot = CheckUp.unseen(app, r);
            U.MAIN.post(() -> {
                checkReport = r;
                if (topDot != null) topDot.setVisibility(dot && TB_CHECKUP.equals(topMode()) ? View.VISIBLE : View.GONE);
            });
        });
    }

    private void setTopMode(String m) {
        prefs.edit().putString(P_TOP_BTN, m).apply();
        if (topIcon != null) topIcon.setType(topGlyph(m));
        if (inputBtn != null) inputBtn.setContentDescription(topLabel(m));
        refreshCheckDot();
    }

    /** Under the focused button: what it opens, an unseen alert, and that holding OK changes it. */
    private void showTopHint() {
        hideTopHint();
        if (inputBtn == null || ui == null || menuOpen) return;
        String m = topMode();
        LinearLayout box = U.col(this);
        box.setGravity(Gravity.END);
        box.setPadding(V.dp(10), V.dp(6), V.dp(10), V.dp(7));
        box.setBackground(V.shape(U.alpha(0xFF1E212A, 0.92f), 9, 0));
        box.addView(V.text(this, topLabel(m), 11, 700, V.TEXT));
        String alert = TB_CHECKUP.equals(m) && checkReport != null && topDot != null && topDot.getVisibility() == View.VISIBLE
                ? CheckUp.unseenLabel(this, checkReport) : null;
        if (alert != null) box.addView(V.text(this, alert, 9, 700, 0xFFFFB454));
        box.addView(V.dim(V.text(this, t(R.string.tb_hold), 8.5f, 500, V.TEXT), 0.65f));
        int[] b = new int[2], u = new int[2];
        inputBtn.getLocationInWindow(b);
        ui.getLocationInWindow(u);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(U.WRAP, U.WRAP, Gravity.TOP | Gravity.END);
        lp.topMargin = b[1] - u[1] + inputBtn.getHeight() + V.dp(8);
        lp.rightMargin = Math.max(V.dp(8), ui.getWidth() - (b[0] - u[0] + inputBtn.getWidth()) - V.dp(2));
        box.setAlpha(0f);
        ui.addView(box, lp);
        box.animate().alpha(1f).setDuration(150).start();
        topHint = box;
    }

    private void hideTopHint() {
        if (topHint != null && ui != null) ui.removeView(topHint);
        topHint = null;
    }

    /** Hold OK on the button: pick what it opens. The same choice is in Menu > System. */
    private void showTopPicker() {
        final android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.TOP | Gravity.END);
            android.view.WindowManager.LayoutParams a = w.getAttributes();
            int[] at = new int[2];
            inputBtn.getLocationOnScreen(at);
            int screenW = getResources().getDisplayMetrics().widthPixels;
            a.x = Math.max(0, screenW - (at[0] + inputBtn.getWidth()) - V.dp(8));
            a.y = at[1] + inputBtn.getHeight() + V.dp(8);
            w.setAttributes(a);
        }
        LinearLayout col = U.col(this);
        col.setPadding(V.dp(9), V.dp(11), V.dp(9), V.dp(9));
        col.setBackground(V.shape(V.MENU_PANEL, 18, V.MENU_PANEL_LINE));
        TextView title = V.text(this, t(R.string.tb_title), 12.5f, 800, V.TEXT);
        title.setPadding(V.dp(8), 0, 0, 0);
        col.addView(title, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        TextView also = V.dim(V.text(this, t(R.string.tb_also), 9, 500, V.TEXT), 0.62f);
        also.setPadding(V.dp(8), V.dp(1), 0, V.dp(6));
        col.addView(also, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        final String cur = topMode(), def = topDefault();
        View focus = null;
        for (final String m : TB_ALL) {
            final LinearLayout row = U.row(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(V.dp(6), 0, V.dp(12), 0);
            row.setFocusable(true);
            row.setFocusableInTouchMode(true);
            row.setBackground(V.shape(0, 21, 0));
            final FrameLayout face = new FrameLayout(this);
            face.setBackground(V.shape(V.GLASS_STRONG, 14, 0));
            V.circle(face);
            final Icon glyph = new Icon(this, topGlyph(m));
            glyph.setColor(V.TEXT);
            face.addView(glyph, U.flp(V.dp(15), V.dp(15), Gravity.CENTER));
            row.addView(face, new LinearLayout.LayoutParams(V.dp(28), V.dp(28)));
            LinearLayout tx = U.col(this);
            final TextView name = V.text(this, topLabel(m), 12, 700, V.TEXT);
            int subId = TB_INPUTS.equals(m) ? R.string.tb_inputs_sub : TB_NETWORK.equals(m) ? R.string.tb_network_sub : R.string.tb_checkup_sub;
            String sub = t(subId) + (m.equals(def) ? "  ·  " + t(R.string.tb_default) : "");
            final TextView subv = V.text(this, sub, 9, 500, U.alpha(V.TEXT, 0.62f));
            tx.addView(name);
            tx.addView(subv);
            row.addView(tx, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
            ((LinearLayout.LayoutParams) tx.getLayoutParams()).leftMargin = V.dp(10);
            final Icon tick = m.equals(cur) ? new Icon(this, Icon.CHECK) : null;
            if (tick != null) {
                tick.setColor(V.accent());
                row.addView(tick, lp(V.dp(14), V.dp(14), 8, 0, 0, 0));
            }
            row.setOnFocusChangeListener((v, has) -> {
                row.setBackground(V.shape(has ? V.TEXT : 0, 21, 0));
                name.setTextColor(has ? V.INK : V.TEXT);
                subv.setTextColor(has ? U.alpha(V.INK, 0.62f) : U.alpha(V.TEXT, 0.62f));
                if (tick != null) tick.setColor(has ? V.INK : V.accent());
            });
            row.setOnClickListener(v -> {
                Sfx.select();
                d.dismiss();
                setTopMode(m);
            });
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(U.MATCH, V.dp(42));
            rp.topMargin = V.dp(4);
            col.addView(row, rp);
            if (m.equals(cur)) focus = row;
        }
        d.setContentView(col, new ViewGroup.LayoutParams(V.dp(290), U.WRAP));
        d.show();
        Sfx.watch(d.getWindow());
        Sfx.open();
        final View f = focus;
        if (f != null) f.post(f::requestFocus);
    }

    /** Menu > System > Top bar button: the same three choices, stepped with Left/Right. */
    private View topButtonRow() {
        String[] labels = new String[TB_ALL.length];
        for (int i = 0; i < TB_ALL.length; i++) labels[i] = topLabel(TB_ALL[i]);
        return cycleRow(Icon.PULSE, t(R.string.tb_row), labels, () -> {
            String m = topMode();
            for (int i = 0; i < TB_ALL.length; i++) if (TB_ALL[i].equals(m)) return i;
            return 0;
        }, i -> setTopMode(TB_ALL[i]), false);
    }

    // ------------------------------------------------------------------ TV inputs

    /** One TV input the device offers (HDMI port, HDMI-CEC device, DisplayPort, antenna/cable tuner...). */
    private static final class TvIn {
        final TvInputInfo info;
        final String name, kind;
        final boolean app;
        TvIn(TvInputInfo info, String name, String kind, boolean app) { this.info = info; this.name = name; this.kind = kind; this.app = app; }
    }

    /** The inputs to list, physical ones first (in the device's order), then tuners. Hidden inputs are left out. */
    private List<TvIn> tvInputs() {
        List<TvIn> hw = new ArrayList<>(), tuners = new ArrayList<>(), apps = new ArrayList<>();
        try {
            TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
            if (tim == null) return hw;
            for (TvInputInfo info : tim.getTvInputList()) {
                try { if (info.isHidden(this)) continue; } catch (Throwable ignored) {}
                CharSequence label = null;
                try { label = info.loadCustomLabel(this); } catch (Throwable ignored) {}
                if (label == null || label.length() == 0) try { label = info.loadLabel(this); } catch (Throwable ignored) {}
                // Tuner inputs from ordinary apps (Pluto TV, Google TV's free channels...) are channel apps, not an antenna.
                boolean app = info.getType() == TvInputInfo.TYPE_TUNER && !systemInput(info);
                String kind = app ? t(R.string.input_app) : inputKind(info.getType());
                String name = label == null || label.length() == 0 ? (kind != null ? kind : info.getId()) : label.toString().trim();
                // Leave the type off when the name already says it ("HDMI 1").
                if (kind != null && name.toLowerCase(java.util.Locale.ROOT).contains(kind.toLowerCase(java.util.Locale.ROOT))) kind = null;
                (info.getType() == TvInputInfo.TYPE_TUNER ? (app ? apps : tuners) : hw).add(new TvIn(info, name, kind, app));
            }
        } catch (Throwable ignored) {}
        hw.addAll(tuners);
        hw.addAll(apps);
        return hw;
    }

    /** True when the input comes with the device (a real tuner or port), not from an app someone installed. */
    private static boolean systemInput(TvInputInfo info) {
        try {
            int f = info.getServiceInfo().applicationInfo.flags;
            return (f & (android.content.pm.ApplicationInfo.FLAG_SYSTEM | android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        } catch (Throwable t) { return true; }
    }

    private String inputKind(int type) {
        switch (type) {
            case TvInputInfo.TYPE_HDMI: return "HDMI";
            case TvInputInfo.TYPE_DISPLAY_PORT: return "DisplayPort";
            case TvInputInfo.TYPE_VGA: return "VGA";
            case TvInputInfo.TYPE_DVI: return "DVI";
            case TvInputInfo.TYPE_SCART: return "SCART";
            case TvInputInfo.TYPE_SVIDEO: return "S-Video";
            case TvInputInfo.TYPE_COMPONENT: return t(R.string.input_component);
            case TvInputInfo.TYPE_COMPOSITE: return t(R.string.input_composite);
            case TvInputInfo.TYPE_TUNER: return t(R.string.input_tuner);
            default: return null;
        }
    }

    /** The panel under the inputs button, laid out like the profile list: Select on an input switches to it. */
    private void showInputMenu() {
        final List<TvIn> list = tvInputs();
        final android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.TOP | Gravity.END);
            android.view.WindowManager.LayoutParams a = w.getAttributes();
            int[] at = new int[2];
            inputBtn.getLocationOnScreen(at);
            int screenW = getResources().getDisplayMetrics().widthPixels;
            a.x = Math.max(0, screenW - (at[0] + inputBtn.getWidth()) - V.dp(8));
            a.y = at[1] + inputBtn.getHeight() + V.dp(8);
            w.setAttributes(a);
        }

        LinearLayout col = U.col(this);
        col.setPadding(V.dp(9), V.dp(9), V.dp(9), V.dp(9));
        col.setBackground(V.shape(V.MENU_PANEL, 18, V.MENU_PANEL_LINE));
        TextView title = V.text(this, t(R.string.inputs), 10, 500, U.alpha(V.TEXT, 0.65f));
        title.setPadding(V.dp(8), V.dp(4), 0, V.dp(6));
        col.addView(title, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        View focus = null;
        if (list.isEmpty()) {
            // Streaming boxes like the Shield have no inputs of their own: say so rather than show an empty panel.
            final TextView none = V.text(this, t(R.string.inputs_none), 12, 500, U.alpha(V.TEXT, 0.8f));
            none.setPadding(V.dp(8), V.dp(4), V.dp(8), V.dp(8));
            none.setFocusable(true);
            none.setOnClickListener(v -> d.dismiss());
            col.addView(none, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
            focus = none;
        }
        for (final TvIn in : list) {
            final LinearLayout row = U.row(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(V.dp(6), 0, V.dp(12), 0);
            row.setFocusable(true);
            row.setFocusableInTouchMode(true);
            row.setBackground(V.shape(0, 25, 0));

            final FrameLayout face = new FrameLayout(this);
            face.setBackground(V.shape(V.GLASS_STRONG, 14, 0));
            V.circle(face);
            int type = in.info.getType();
            final Icon glyph = new Icon(this, type == TvInputInfo.TYPE_HDMI ? Icon.HDMI : in.app ? Icon.PLAY : type == TvInputInfo.TYPE_TUNER ? Icon.ANTENNA : Icon.INPUT);
            glyph.setColor(V.TEXT);
            face.addView(glyph, U.flp(V.dp(16), V.dp(16), Gravity.CENTER));
            row.addView(face, new LinearLayout.LayoutParams(V.dp(28), V.dp(28)));

            final TextView name = V.text(this, in.name, 12.5f, 600, V.TEXT);
            V.ellipsize(name);
            row.addView(name, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
            ((LinearLayout.LayoutParams) name.getLayoutParams()).leftMargin = V.dp(10);
            final TextView kind = in.kind == null ? null : V.text(this, in.kind, 9.5f, 700, U.alpha(V.TEXT, 0.6f));
            if (kind != null) row.addView(kind, lp(U.WRAP, U.WRAP, 8, 0, 0, 0));

            row.setOnFocusChangeListener((v, has) -> {
                row.setBackground(V.shape(has ? V.TEXT : 0, 25, 0));
                name.setTextColor(has ? V.INK : V.TEXT);
                if (kind != null) kind.setTextColor(has ? U.alpha(V.INK, 0.6f) : U.alpha(V.TEXT, 0.6f));
            });
            row.setOnClickListener(v -> {
                Sfx.select();
                d.dismiss();
                switchInput(in.info);
            });
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(U.MATCH, V.dp(40));
            rp.topMargin = V.dp(4);
            col.addView(row, rp);
            if (focus == null) focus = row;
        }
        d.setContentView(col, new ViewGroup.LayoutParams(V.dp(240), U.WRAP));
        d.show();
        Sfx.watch(d.getWindow());
        Sfx.open();
        final View f = focus;
        if (f != null) f.post(f::requestFocus);
    }

    /** Hands the input to the TV's own Live TV app: physical inputs by their passthrough channel, tuners at their first channel. */
    private void switchInput(TvInputInfo info) {
        if (info.isPassthroughInput()) {
            if (Apps.start(this, new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(info.getId())))) return;
        } else {
            long ch = -1;
            try (android.database.Cursor c = getContentResolver().query(TvContract.buildChannelsUriForInput(info.getId()),
                    new String[] {TvContract.Channels._ID}, null, null, null)) {
                if (c != null && c.moveToFirst()) ch = c.getLong(0);
            } catch (Throwable ignored) {}
            if (ch >= 0 && Apps.start(this, new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUri(ch)))) return;
            // No channels beacon can see: open the tuner's own app instead.
            try { if (Apps.launchPackage(this, info.getServiceInfo().packageName)) return; } catch (Throwable ignored) {}
        }
        Toast.makeText(this, t(R.string.input_failed), Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ beacon menu (Veil-style dropdown)

    private LinearLayout menuPanel;
    private View menuPill;
    private Icon menuMark;
    private FrameLayout menuMarkBox;
    private boolean menuOpen, reopenMenu;

    private void showMenu() { showMenu(false); }

    /** instant: no fade or slide (the menu reopening after a setting rebuilt Home, so it looks like it never closed). */
    private void showMenu(boolean instant) {
        if (menuOpen || ambient) return;
        menuOpen = true;
        hideUpdNotice();
        if (scrim == null) {
            scrim = new View(this);
            scrim.setAlpha(0f);
            ui.addView(scrim, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        }
        scrim.setBackgroundColor(0x8C000000);
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setFillViewport(false);
        menuPanel = U.col(this);
        menuPanel.setPadding(V.dp(16), V.dp(16), V.dp(16), V.dp(16));
        sv.addView(menuPanel, new FrameLayout.LayoutParams(U.MATCH, U.WRAP));
        // The whole panel uses the chosen surface, solid: frosted glass keeps its light edge, smoke is near-black
        // and slate a lifted grey-blue card, both with a soft shadow and no edge.
        sv.setBackground(V.shape(V.MENU_PANEL, 20, V.MENU_PANEL_LINE));
        if (V.surface != 0) sv.setElevation(V.dpf(10));
        sv.setClipToOutline(true);
        int top = V.dp(26 + (EDGE - 48) / 2 + 34 + 8);
        FrameLayout.LayoutParams lp = U.flp(V.dp(330), U.WRAP, Gravity.TOP | Gravity.START);
        lp.topMargin = top;
        lp.leftMargin = V.dp(EDGE);
        int maxH = getResources().getDisplayMetrics().heightPixels - top - V.dp(24);
        ui.addView(sv, lp);
        menuHost = sv;
        sv.setAlpha(0f);

        menuScroll = sv;
        menuMaxH = maxH;
        buildMenuPage(menuPage);

        // nothing behind the menu may take focus
        for (int i = 0; i < ui.getChildCount(); i++) {
            View c = ui.getChildAt(i);
            if (c != sv && c != scrim && c instanceof ViewGroup) ((ViewGroup) c).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }
        scrim.bringToFront();
        sv.bringToFront();
        scrim.animate().cancel();
        if (instant) {
            scrim.setAlpha(1f);
            sv.setAlpha(1f);
        } else {
            scrim.animate().alpha(1f).setDuration(200).start();
            sv.setTranslationY(-V.dpf(12));
            sv.animate().alpha(1f).translationY(0).setDuration(200).withLayer().start();
        }
        sv.post(this::fitMenu);
    }

    private ScrollView menuScroll;
    private int menuMaxH;
    private String menuPage; // null = the hub; otherwise "look", "rows", "ss", "nuvio", "system", "updates" or "news" (What's new)
    private View menuFirst;
    /** Rows that can be selected again by name: the hub's page rows (so Back lands on the page you left) and a few others. */
    private final java.util.Map<String, View> menuKeyed = new java.util.HashMap<>();
    /** The row to select when the menu next builds a page (a key of menuKeyed); used once. */
    private String menuFocusKey;
    /** The open section on the Features page ("ss" or "wx"), kept while the menu stays on that page. */
    private String openSection;
    private final java.util.Map<String, Runnable> sectionToggles = new java.util.HashMap<>();

    /** Keeps the panel as tall as its content, up to the screen, then focuses the first row. */
    private void fitMenu() {
        final ScrollView sv = menuScroll;
        if (sv == null || !menuOpen) return;
        sv.getLayoutParams().height = U.WRAP;
        sv.requestLayout();
        sv.post(() -> {
            if (menuScroll != sv) return;
            if (sv.getHeight() > menuMaxH) { sv.getLayoutParams().height = menuMaxH; sv.requestLayout(); }
            sv.scrollTo(0, 0);
            View target = menuFirst;
            View keyed = menuFocusKey == null ? null : menuKeyed.get(menuFocusKey);
            if (keyed != null) target = keyed;
            menuFocusKey = null;
            if (menuRestoreIdx >= 0 && menuPanel != null && menuRestoreIdx < menuPanel.getChildCount()) target = menuPanel.getChildAt(menuRestoreIdx);
            menuRestoreIdx = -1;
            if (target != null) target.requestFocus();
        });
    }

    /**
     * Refits the menu's height after something inside it grew or shrank (an opened changelog entry), without
     * scrolling back to the top or moving the selection: the anchor row stays where it is on screen.
     */
    private void refitMenuKeeping(final View anchor) { refitMenu(anchor, false); }

    /**
     * Refits the menu's height after something inside it grew or shrank. With toTop the anchor row scrolls up to
     * the top of the menu (an opened changelog entry, so its notes show below it); otherwise it stays where it is
     * on screen. The selection never moves.
     */
    private void refitMenu(final View anchor, final boolean toTop) {
        final ScrollView sv = menuScroll;
        if (sv == null || !menuOpen || menuPanel == null) return;
        final int before = topInPanel(anchor) - sv.getScrollY();
        sv.getLayoutParams().height = U.WRAP;
        sv.requestLayout();
        sv.post(() -> {
            if (menuScroll != sv) return;
            if (sv.getHeight() > menuMaxH) { sv.getLayoutParams().height = menuMaxH; sv.requestLayout(); }
            sv.post(() -> {
                if (menuScroll != sv) return;
                int top = topInPanel(anchor);
                if (toTop) sv.smoothScrollTo(0, Math.max(0, top - V.dp(8)));
                else sv.scrollTo(0, Math.max(0, top - before));
            });
        });
    }

    private int topInPanel(View v) {
        android.graphics.Rect r = new android.graphics.Rect();
        v.getDrawingRect(r);
        try { menuPanel.offsetDescendantRectToMyCoords(v, r); } catch (Throwable ignored) { return 0; }
        return r.top;
    }

    /** Closes every open changelog entry (opening one closes the others). */
    private final List<Runnable> changelogClosers = new ArrayList<>();

    private final List<Runnable> menuRefreshers = new ArrayList<>();
    private TextView updateSub;
    private String updateState; // null: not checked yet ("Tap to check for a new build")
    private Updater.Info pendingUpdate;
    private static final String TVLAUNCHER = "com.google.android.tvlauncher", TVREC = "com.google.android.tvrecommendations";
    /** Google TV's own home (onn, Chromecast, Google TV Streamer) and the setup app that steps in as home when it's off. */
    private static final String LAUNCHERX = "com.google.android.apps.tv.launcherx", SETUPWRAITH = "com.google.android.tungsten.setupwraith";

    /** Opens the beacon menu straight onto one page (the Update available pill uses this). */
    private void openMenuTo(String page) {
        if (menuOpen) { openMenuPage(page); }
        else { menuPage = page; showMenu(); }
        if ("updates".equals(page)) checkOrInstallUpdate();
    }

    private void refreshMenuValues() { for (Runnable r : menuRefreshers) r.run(); }

    /** A menu row that shows its current value on the right; Select runs the action and refreshes the value. */
    private LinearLayout valueRow(int icon, String title, final java.util.function.Supplier<String> value, final Runnable onClick) {
        final LinearLayout row = menuButton(icon, title, null, () -> {});
        final TextView state = V.text(this, value.get(), 10, 800, V.TEXT);
        V.ellipsize(state);
        state.setMaxWidth(V.dp(140));
        trail(row, state, U.WRAP, U.WRAP);
        menuRefreshers.add(() -> state.setText(value.get()));
        row.setOnClickListener(v -> { onClick.run(); state.setText(value.get()); });
        return row;
    }

    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Throwable t) { return "1.0"; }
    }

    private boolean pkgEnabled(String pkg) {
        try {
            int st = getPackageManager().getApplicationEnabledSetting(pkg);
            return st == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT || st == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        } catch (Throwable notInstalled) {
            return false;
        }
    }

    boolean beaconIsHome() {
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        android.content.pm.ResolveInfo r = getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
        return r != null && r.activityInfo != null && getPackageName().equals(r.activityInfo.packageName);
    }

    private int hiddenCount() {
        int n = 0;
        for (java.util.Map.Entry<String, ?> e : prefs.getAll().entrySet()) if (e.getKey().startsWith("hide_")) n++;
        return n;
    }

    /**
     * The debugging port couldn't be used. Older Android TV only needs Network debugging switched on. Android 11+
     * and Google TV (onn, Chromecast) only offer Wireless debugging, whose port changes and needs pairing, so a
     * computer has to open the fixed port once with "adb tcpip 5555" (it stays open until the next restart).
     */
    private void adbFailed() {
        if ("waiting".equals(AdbLocal.state)) {
            Toast.makeText(this, t(R.string.adb_allow), Toast.LENGTH_LONG).show();
        } else if (android.os.Build.VERSION.SDK_INT >= 30) {
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(t(R.string.adb_gtv_title))
                    .setMessage(t(R.string.adb_gtv_msg))
                    .setPositiveButton(t(R.string.done), null)
                    .show();
        } else {
            Toast.makeText(this, t(R.string.adb_off), Toast.LENGTH_LONG).show();
        }
    }

    /** Asks first, then runs the shell command on the device itself (through its network-debugging port). */
    private void confirmRun(String title, String message, final String cmd) {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(t(R.string.yes), (d, w) -> {
                    Toast.makeText(this, t(R.string.working), Toast.LENGTH_SHORT).show();
                    U.IO.execute(() -> {
                        final String out = AdbLocal.exec(getApplicationContext(), cmd);
                        U.MAIN.post(() -> {
                            if (out == null) {
                                adbFailed();
                            } else {
                                Toast.makeText(this, t(R.string.done), Toast.LENGTH_SHORT).show();
                            }
                            refreshMenuValues();
                        });
                    });
                })
                .setNegativeButton(t(R.string.cancel), null)
                .show();
    }

    String adBlockLabel() {
        String m = AdBlock.mode(this);
        return AdBlock.ADGUARD.equals(m) || AdBlock.ADGUARD_ME.equals(m) ? t(R.string.adguard_name) : AdBlock.NEXTDNS.equals(m) ? t(R.string.nextdns_name) : t(R.string.off);
    }


    /** My NextDNS: the phone QR code comes first; "Enter manually" opens the typing form. */
    void editNextDns() {
        nextDnsFromPhone(prefs.getString(AdBlock.P_ID, ""), prefs.getString(AdBlock.P_KEY, ""));
    }

    private void editNextDnsManual(String curId, String curKey) {
        final EditText id = new EditText(this), key = new EditText(this);
        id.setSingleLine(true);
        id.setHint(t(R.string.nextdns_id_hint));
        id.setText(curId);
        key.setSingleLine(true);
        key.setHint(t(R.string.nextdns_key_hint));
        key.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setText(curKey);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(V.dp(20), V.dp(4), V.dp(20), 0);
        box.addView(id);
        box.addView(key);
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(t(R.string.setup_ad_nextdns))
                .setMessage(t(R.string.nextdns_msg))
                .setView(box)
                .setPositiveButton(t(R.string.apply), (d, w) -> {
                    String i = AdBlock.cleanId(id.getText().toString());
                    if (i.isEmpty()) { Toast.makeText(this, t(R.string.nextdns_need_id), Toast.LENGTH_LONG).show(); return; }
                    applyAdBlock(AdBlock.NEXTDNS, i, key.getText().toString().trim());
                })
                .setNeutralButton(t(R.string.use_phone), (d, w) -> nextDnsFromPhone(id.getText().toString(), key.getText().toString()))
                .setNegativeButton(t(R.string.cancel), null)
                .show();
    }

    /** Shows a QR code; the phone that scans it gets a small page to paste the NextDNS ID and API key into. */
    private void nextDnsFromPhone(String curId, String curKey) {
        final android.app.AlertDialog[] dlg = new android.app.AlertDialog[1];
        final PhoneEntry pe = new PhoneEntry(t(R.string.nextdns_name), t(R.string.apply), t(R.string.phone_saved),
                new PhoneEntry.Field[] {
                        new PhoneEntry.Field("id", t(R.string.nextdns_id_hint), false, curId),
                        new PhoneEntry.Field("key", t(R.string.nextdns_key_hint), true, curKey),
                }, f -> {
                    if (dlg[0] != null) dlg[0].dismiss();
                    String i = AdBlock.cleanId(f.get("id"));
                    if (i.isEmpty()) { Toast.makeText(this, t(R.string.nextdns_need_id), Toast.LENGTH_LONG).show(); return; }
                    String k = f.get("key");
                    applyAdBlock(AdBlock.NEXTDNS, i, k == null ? "" : k.trim());
                });
        String url = pe.start(this);
        android.graphics.Bitmap qr = url == null ? null : Qr.bitmap(url, V.dp(240));
        if (qr == null) {
            // No home network, so the phone can't reach us: go straight to typing.
            pe.stop();
            Toast.makeText(this, t(R.string.phone_no_network), Toast.LENGTH_LONG).show();
            editNextDnsManual(curId, curKey);
            return;
        }
        // Shown pixel for pixel (no smoothing), so every module stays a crisp square for the phone's camera.
        android.graphics.drawable.BitmapDrawable qd = new android.graphics.drawable.BitmapDrawable(getResources(), qr);
        qd.setFilterBitmap(false);
        qd.setAntiAlias(false);
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageDrawable(qd);
        iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        box.setPadding(V.dp(20), V.dp(8), V.dp(20), V.dp(4));
        box.addView(iv, new LinearLayout.LayoutParams(qr.getWidth(), qr.getHeight()));
        box.addView(V.dim(V.text(this, url, 11, 500, V.TEXT), 0.7f), lp(U.WRAP, U.WRAP, 0, 8, 0, 0));
        final TextView status = V.text(this, t(R.string.phone_waiting), 12, 500, V.TEXT);
        status.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        box.addView(status, lp(U.WRAP, U.WRAP, 0, 6, 0, 0));
        pe.onOpened(() -> status.setText(t(R.string.phone_opened)));
        dlg[0] = new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(t(R.string.setup_ad_nextdns))
                .setMessage(t(R.string.phone_scan))
                .setView(box)
                .setNeutralButton(t(R.string.enter_manually), (d, w) -> editNextDnsManual(curId, curKey))
                .setNegativeButton(t(R.string.cancel), null)
                .setOnDismissListener(d -> pe.stop())
                .create();
        dlg[0].show();
        // Enter manually starts focused: OK goes to typing, Back still cancels.
        android.widget.Button man = dlg[0].getButton(android.content.DialogInterface.BUTTON_NEUTRAL);
        if (man != null) man.requestFocus();
    }

    void editAdGuard() {
        final EditText id = new EditText(this);
        id.setSingleLine(true);
        id.setHint(t(R.string.adguard_id_hint));
        id.setText(prefs.getString(AdBlock.P_AG_ID, ""));
        final TextView rules = V.text(this, AdBlock.adGuardRules(), 11, 500, V.TEXT);
        rules.setTextIsSelectable(true);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(V.dp(20), V.dp(4), V.dp(20), 0);
        box.addView(id);
        box.addView(rules, lp(U.MATCH, U.WRAP, 0, 8, 0, 0));
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(t(R.string.adguard_me_title))
                .setMessage(t(R.string.adguard_me_msg))
                .setView(box)
                .setPositiveButton(t(R.string.apply), (d, w) -> {
                    String i = AdBlock.cleanAdGuardId(id.getText().toString());
                    if (i.isEmpty()) { Toast.makeText(this, t(R.string.adguard_need_id), Toast.LENGTH_LONG).show(); return; }
                    applyAdBlock(AdBlock.ADGUARD_ME, i, "");
                })
                .setNegativeButton(t(R.string.cancel), null)
                .show();
    }

    void applyAdBlock(final String mode, final String id, final String key) { applyAdBlock(mode, id, key, null); }

    private void applyAdBlock(final String mode, final String id, final String key, final Runnable done) {
        Toast.makeText(this, t(R.string.working), Toast.LENGTH_SHORT).show();
        final android.content.Context app = getApplicationContext();
        final boolean off = AdBlock.OFF.equals(mode);
        // The first switch away from the TV's own DNS saves it, so Off can put it back.
        final boolean backup = !off && AdBlock.OFF.equals(AdBlock.mode(this));
        final String prevMode = prefs.getString(AdBlock.P_PREV_MODE, ""), prevHost = prefs.getString(AdBlock.P_PREV_HOST, "");
        U.IO.execute(() -> {
            final int added = AdBlock.NEXTDNS.equals(mode) && !key.isEmpty() ? AdBlock.addToNextDns(id, key) : 0;
            final String out = AdbLocal.exec(app, (backup ? AdBlock.BACKUP : "") + AdBlock.command(mode, id, prevMode, prevHost));
            U.MAIN.post(() -> {
                if (out == null) {
                    adbFailed();
                    return;
                }
                android.content.SharedPreferences.Editor e = prefs.edit().putString(AdBlock.P_MODE, mode);
                if (AdBlock.NEXTDNS.equals(mode)) e.putString(AdBlock.P_ID, id).putString(AdBlock.P_KEY, key);
                if (AdBlock.ADGUARD_ME.equals(mode)) e.putString(AdBlock.P_AG_ID, id);
                if (backup) {
                    String[] prev = AdBlock.parseBackup(out);
                    // Never save one of beacon's own servers as "the TV's DNS".
                    if (prev[1].endsWith("adguard-dns.com") || prev[1].endsWith("nextdns.io")) prev = new String[] {"", ""};
                    e.putString(AdBlock.P_PREV_MODE, prev[0]).putString(AdBlock.P_PREV_HOST, prev[1]);
                }
                if (off) e.remove(AdBlock.P_PREV_MODE).remove(AdBlock.P_PREV_HOST);
                e.apply();
                refreshAdStatsButton();
                String msg = AdBlock.OFF.equals(mode) ? t(R.string.ad_block_off_done) : t(R.string.ad_block_on, adBlockLabel());
                if (added > 0) msg += "\n" + t(R.string.ad_block_added, added);
                else if (added < 0) msg += "\n" + t(R.string.ad_block_add_failed);
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                refreshMenuValues();
                if (done != null) done.run();
            });
        });
    }

    /**
     * System > Home screen. Without a computer, beacon installs its small Home button helper app and opens
     * Accessibility so it can be switched on (works on Google TV, where beacon's own switch is restricted). The
     * network-debugging route below also switches Google's home off, where debugging can be reached.
     */
    void switchHomeScreen() {
        final String label = t(R.string.hb_label);
        if (!beaconIsHome() && HomeButtonService.helperOn(this)) {
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(t(R.string.home_screen))
                    .setMessage(t(R.string.hb_on_msg, label))
                    .setPositiveButton(t(R.string.hb_open), (d, w) -> openAccessibility())
                    .setNeutralButton(t(R.string.hb_debug), (d, w) -> switchHomeScreenAdb())
                    .setNegativeButton(t(R.string.cancel), null)
                    .show();
            return;
        }
        if (beaconIsHome()) { switchHomeScreenAdb(); return; }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(t(R.string.to_beacon_title))
                .setMessage(t(R.string.hb_msg, label))
                .setPositiveButton(t(R.string.hb_setup), (d, w) -> {
                    if (NuvioBeaconInstaller.installed(this, NuvioBeaconInstaller.HOME_BUTTON) != null && pkgEnabled("com.google.android.apps.tv.dreamx")) { openAccessibility(); return; }
                    Toast.makeText(this, t(R.string.working), Toast.LENGTH_SHORT).show();
                    NuvioBeaconInstaller.installAsset(this, NuvioBeaconInstaller.HOME_BUTTON, ok -> {
                        if (!ok) Toast.makeText(this, t(R.string.installer_failed), Toast.LENGTH_LONG).show();
                    });
                })
                .setNeutralButton(t(R.string.hb_debug), (d, w) -> switchHomeScreenAdb())
                .setNegativeButton(t(R.string.cancel), null)
                .show();
    }

    private void openAccessibility() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
            Toast.makeText(this, t(R.string.hb_turn_on, t(R.string.hb_label)), Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {}
    }

    private void switchHomeScreenAdb() {
        final String me = getPackageName() + "/" + HomeButtonService.class.getName();
        if (beaconIsHome()) {
            confirmRun(t(R.string.to_google_title), t(R.string.to_google_msg),
                    "pm enable " + TVLAUNCHER + "; pm enable " + LAUNCHERX + "; pm enable " + SETUPWRAITH
                            // Google TV's home has no fixed class name, so ask the system for it
                            + "; H=$(cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME"
                            + " | grep -oE '(" + LAUNCHERX + "|" + TVLAUNCHER + ")/[^ ]+' | head -n 1)"
                            + "; [ -n \"$H\" ] && cmd package set-home-activity \"$H\""
                            // take only beacon's Home-button helper out, keep any other accessibility services
                            + "; S=$(settings get secure enabled_accessibility_services | tr ':' '\\n' | grep -v '^com[.]beacon[.]home' | grep -v '^null$' | paste -sd ':' -)"
                            + "; if [ -n \"$S\" ]; then settings put secure enabled_accessibility_services \"$S\"; else settings delete secure enabled_accessibility_services; settings put secure accessibility_enabled 0; fi"
                            + "; am start -a android.intent.action.MAIN -c android.intent.category.HOME");
        } else {
            confirmRun(t(R.string.to_beacon_title), t(R.string.to_beacon_msg),
                    // Android 13+ blocks the accessibility switch for apps installed from a file ("restricted
                    // setting"): that's why beacon's switch turns itself straight back off in Settings
                    "appops set " + getPackageName() + " ACCESS_RESTRICTED_SETTINGS allow"
                            + "; cmd package set-home-activity " + getPackageName() + "/" + HomeActivity.class.getName()
                            // add beacon's Home-button helper, keeping any other accessibility services
                            + "; S=$(settings get secure enabled_accessibility_services)"
                            + "; case \"$S\" in *" + me + "*) ;; ''|null) settings put secure enabled_accessibility_services " + me + ";;"
                            + " *) settings put secure enabled_accessibility_services \"$S:" + me + "\";; esac"
                            + "; settings put secure accessibility_enabled 1"
                            // Google TV only lets go of the Home button once its own home is off; with it off, its
                            // setup app takes over as home instead, so that goes off too
                            + "; pm disable-user --user 0 " + TVREC + "; pm disable-user --user 0 " + TVLAUNCHER
                            + "; pm disable-user --user 0 " + LAUNCHERX + "; pm disable-user --user 0 " + SETUPWRAITH
                            + "; am start -n " + getPackageName() + "/" + HomeActivity.class.getName());
        }
    }

    private String appLabel(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private String nuvioLabel() {
        String p = U.nuvio(this);
        String l = appLabel(p);
        if (U.NUVIO.equals(p)) return t(l == null ? R.string.official_missing : R.string.official);
        return l == null ? t(R.string.not_installed_suffix, p) : l;
    }

    /** Lets you choose which Nuvio app (the official one or a fork) beacon reads Continue watching from and opens titles in. */
    /**
     * System > Language: Device language (the default, follows the TV), English, Español or Русский. Picking one
     * rebuilds Home in that language and reopens the menu on this row.
     */
    private LinearLayout languageRow() {
        final LinearLayout[] self = new LinearLayout[1];
        self[0] = valueRow(Icon.GLOBE, t(R.string.language), () -> L.name(this, L.code(this)), () -> {
            String cur = L.code(this);
            ActionSheet sh = new ActionSheet(this, t(R.string.language));
            for (final String code : L.CODES) {
                sh.add((code.equals(cur) ? "\u2713 " : "") + L.name(this, code), Icon.GLOBE, () -> {
                    if (code.equals(L.code(this))) return;
                    if (menuPanel != null) menuRestoreIdx = menuPanel.indexOfChild(self[0]);
                    reopenMenu = true;
                    L.set(this, code);
                });
            }
            sh.show();
        });
        return self[0];
    }

    /**
     * Profile settings: "Shared" while this Nuvio profile follows the shared settings, "Some its own" once it has
     * changed something another profile had already set. Select offers to drop its own and follow the shared ones.
     */
    private LinearLayout profileSettingsRow() {
        final ProfilePrefs pp = ProfilePrefs.get(this);
        final LinearLayout[] self = new LinearLayout[1];
        self[0] = valueRow(Icon.NUVIO, t(R.string.prof_settings), () -> t(pp.ownCount() > 0 ? R.string.prof_own : R.string.prof_shared), () -> {
            final String who = cwOwner == null ? "" : cwOwner.trim();
            if (pp.ownCount() == 0) { Toast.makeText(this, t(R.string.prof_is_shared, who), Toast.LENGTH_SHORT).show(); return; }
            ActionSheet sh = new ActionSheet(this, t(R.string.prof_settings));
            sh.add(t(R.string.prof_use_shared), Icon.CHECK, () -> {
                java.util.Set<String> ch = pp.useShared();
                Toast.makeText(this, t(R.string.prof_now_shared, who), Toast.LENGTH_SHORT).show();
                if (menuPanel != null) menuRestoreIdx = menuPanel.indexOfChild(self[0]);
                reopenMenu = true;
                applySettingChanges(ch);
                if (reopenMenu && menuOpen) { reopenMenu = false; buildMenuPage(menuPage); }
            });
            sh.show();
        });
        return self[0];
    }

    private void pickNuvio() {
        final String cur = U.nuvio(this);
        ActionSheet sh = new ActionSheet(this, t(R.string.which_nuvio));
        sh.add((U.NUVIO.equals(cur) ? "\u2713 " : "") + t(R.string.nuvio_official) + (appLabel(U.NUVIO) == null ? t(R.string.not_installed_dot) : ""), Icon.NUVIO, () -> setNuvioApp(U.NUVIO));
        java.util.Set<String> seen = new java.util.HashSet<>();
        seen.add(U.NUVIO);
        seen.add(getPackageName());
        for (Apps.App a : Apps.load(this)) {
            if (a.shortcut != null) continue;
            String hay = (a.pkg + " " + a.label).toLowerCase(Locale.ROOT);
            if (!hay.contains("nuvio") || !seen.add(a.pkg)) continue;
            final String pkg = a.pkg;
            // The fork is called Nuvio Beacon (older builds were labelled just "Nuvio").
            String label = U.NUVIO_BEACON.equals(pkg) ? "Nuvio Beacon" : U.NUVIO_BEACON_IPTV.equals(pkg) ? "Nuvio Beacon + IPTV" : a.label;
            sh.add((pkg.equals(cur) ? "\u2713 " : "") + label, Icon.NUVIO, () -> setNuvioApp(pkg));
        }
        sh.add(t(R.string.another_app), Icon.APPS, this::pickAnyApp);
        sh.show();
    }

    private void pickAnyApp() {
        final String cur = U.nuvio(this);
        ActionSheet sh = new ActionSheet(this, t(R.string.choose_nuvio_app));
        List<Apps.App> all = new ArrayList<>(Apps.load(this));
        java.util.Collections.sort(all, (x, y) -> String.valueOf(x.label).compareToIgnoreCase(String.valueOf(y.label)));
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Apps.App a : all) {
            if (a.shortcut != null || a.pkg.equals(getPackageName()) || !seen.add(a.pkg)) continue;
            final String pkg = a.pkg;
            sh.add((pkg.equals(cur) ? "\u2713 " : "") + a.label, Icon.APPS, () -> setNuvioApp(pkg));
        }
        sh.show();
    }

    private void setNuvioApp(String pkg) {
        U.setNuvio(this, pkg);
        cwSig = "";
        String l = appLabel(pkg);
        Toast.makeText(this, t(R.string.using_app, l == null ? pkg : l), Toast.LENGTH_LONG).show();
        refreshMenuValues();
        loadNuvio(false);
    }

    private void setUpdateState(String t) {
        updateState = t;
        if (updateSub == null) return;
        if (t != null && Updater.pending(this)) {
            android.text.SpannableString sp = new android.text.SpannableString(t);
            sp.setSpan(new android.text.style.ForegroundColorSpan(0xFF7FE3FF), 0, sp.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            updateSub.setText(sp);
        } else updateSub.setText(t);
    }

    // ------------------------------------------------------------------ Nuvio Beacon download (Updates page)

    private TextView nbSub;
    private String nbState;

    private boolean nbBusy;

    private void setNbState(String t) {
        nbState = t;
        if (nbSub != null) nbSub.setText(t);
    }

    /** Downloads and installs Nuvio Beacon when it isn't installed yet; does nothing once it is (it updates itself). */
    private void downloadNuvioBeacon() {
        // Once installed, Nuvio Beacon updates itself; with test builds on, this row also installs its test builds,
        // which Nuvio Beacon's own updater never offers.
        final String have = NuvioBeaconInstaller.installed(this);
        if (nbBusy || (have != null && !Updater.testBuilds(this))) return;
        nbBusy = true;
        setNbState(t(R.string.checking_github));
        NuvioBeaconInstaller.latest(this, (r, ok) -> {
            if (!ok || r == null) {
                nbBusy = false;
                setNbState(t(!ok ? R.string.github_retry : R.string.no_build));
                return;
            }
            if (have != null && !NuvioBeaconInstaller.newer(r.tag, have)) {
                nbBusy = false;
                setNbState(t(R.string.ver_uptodate, have));
                return;
            }
            setNbState(t(R.string.downloading, 0));
            NuvioBeaconInstaller.downloadAndInstall(this, r, pct -> setNbState(t(R.string.downloading, pct)), msg -> {
                nbBusy = false;
                setNbState(msg);
            });
        });
    }

    private TextView nbiSub, nbiMark;
    private String nbiState;
    private boolean nbiBusy, nbiChecking;
    /** The newest Nuvio Beacon + IPTV release seen on GitHub, and when it was looked up (checked again after 10 minutes). */
    private NuvioBeaconInstaller.Release nbiLatest;
    private long nbiCheckedAt;

    private void setNbiState(String t) {
        nbiState = t;
        if (nbiSub != null) nbiSub.setText(t);
    }

    private boolean nbiUpdateReady() {
        String have = NuvioBeaconInstaller.installed(this, NuvioBeaconInstaller.NUVIO_IPTV);
        return have != null && nbiLatest != null && NuvioBeaconInstaller.newer(nbiLatest.tag, have);
    }

    /** Title, subtitle and the right-hand mark for the Nuvio Beacon + IPTV row: Download, Update (with versions) or up to date. */
    private void refreshNbiRow() {
        String have = NuvioBeaconInstaller.installed(this, NuvioBeaconInstaller.NUVIO_IPTV);
        boolean update = nbiUpdateReady();
        if (nbiMark != null) nbiMark.setText(have == null ? "" : t(update ? R.string.mark_update : R.string.mark_installed));
        if (nbiBusy) return;
        if (have == null) setNbiState(t(R.string.nbi_sub));
        else if (update) setNbiState(t(R.string.lt_update_avail, nbiLatest.tag.replaceFirst("^v", ""), have));
        else if (nbiChecking) setNbiState(t(R.string.ver_checking, have));
        else if (nbiLatest != null) setNbiState(t(R.string.ver_uptodate, have));
        else setNbiState(t(R.string.ver_select, have));
    }

    /** Looks up the newest Nuvio Beacon + IPTV release in the background when Nuvio Beacon + IPTV is installed and the last look is stale. */
    private void checkNbiUpdate(boolean force) {
        final NuvioBeaconInstaller.Target t = NuvioBeaconInstaller.NUVIO_IPTV;
        if (nbiBusy || nbiChecking || NuvioBeaconInstaller.installed(this, t) == null) return;
        if (!force && nbiLatest != null && System.currentTimeMillis() - nbiCheckedAt < 10 * 60 * 1000) return;
        nbiChecking = true;
        refreshNbiRow();
        NuvioBeaconInstaller.latest(this, t, (r, ok) -> {
            nbiChecking = false;
            if (ok && r != null) { nbiLatest = r; nbiCheckedAt = System.currentTimeMillis(); }
            refreshNbiRow();
            if (!ok && force && !nbiBusy) setNbiState(t(R.string.github_retry));
        });
    }

    /** Not installed: downloads and installs it. Installed: installs the newer release if there is one, else checks again. */
    private void downloadNuvioBeaconIptv() {
        final NuvioBeaconInstaller.Target t = NuvioBeaconInstaller.NUVIO_IPTV;
        if (nbiBusy || nbiChecking) return;
        String have = NuvioBeaconInstaller.installed(this, t);
        if (have != null && !nbiUpdateReady()) { checkNbiUpdate(true); return; }
        nbiBusy = true;
        if (have != null) { installNbi(t, nbiLatest); return; }
        setNbiState(t(R.string.checking_github));
        NuvioBeaconInstaller.latest(this, t, (r, ok) -> {
            if (!ok || r == null) {
                nbiBusy = false;
                setNbiState(t(!ok ? R.string.github_retry : R.string.no_build));
                return;
            }
            nbiLatest = r;
            nbiCheckedAt = System.currentTimeMillis();
            installNbi(t, r);
        });
    }

    private void installNbi(NuvioBeaconInstaller.Target t, NuvioBeaconInstaller.Release r) {
        setNbiState(t(R.string.downloading, 0));
        NuvioBeaconInstaller.downloadAndInstall(this, t, r, pct -> setNbiState(t(R.string.downloading, pct)), msg -> {
            nbiBusy = false;
            setNbiState(msg);
        });
    }

    private TextView ltSub, ltTitle, ltMark;
    private String ltState;
    private boolean ltBusy, ltChecking;
    /** The newest Live TV release seen on GitHub, and when it was looked up (checked again after 10 minutes). */
    private NuvioBeaconInstaller.Release ltLatest;
    private long ltCheckedAt;

    private void setLtState(String t) {
        ltState = t;
        if (ltSub != null) ltSub.setText(t);
    }

    private boolean ltUpdateReady() {
        String have = NuvioBeaconInstaller.installed(this, NuvioBeaconInstaller.LIVE_TV);
        return have != null && ltLatest != null && NuvioBeaconInstaller.newer(ltLatest.tag, have);
    }

    /** Title, subtitle and the right-hand mark for the Live TV row: Download, Update (with versions) or up to date. */
    private void refreshLiveTvRow() {
        String have = NuvioBeaconInstaller.installed(this, NuvioBeaconInstaller.LIVE_TV);
        boolean update = ltUpdateReady();
        if (ltTitle != null) ltTitle.setText(t(update ? R.string.lt_update : R.string.lt_download));
        if (ltMark != null) ltMark.setText(have == null ? "" : t(update ? R.string.mark_update : R.string.mark_installed));
        if (ltBusy) return;
        if (have == null) setLtState(t(R.string.lt_sub));
        else if (update) setLtState(t(R.string.lt_update_avail, ltLatest.tag.replaceFirst("^v", ""), have));
        else if (ltChecking) setLtState(t(R.string.ver_checking, have));
        else if (ltLatest != null) setLtState(t(R.string.ver_uptodate, have));
        else setLtState(t(R.string.ver_select, have));
    }

    /** Looks up the newest Live TV release in the background when Live TV is installed and the last look is stale. */
    private void checkLiveTvUpdate(boolean force) {
        final NuvioBeaconInstaller.Target t = NuvioBeaconInstaller.LIVE_TV;
        if (ltBusy || ltChecking || NuvioBeaconInstaller.installed(this, t) == null) return;
        if (!force && ltLatest != null && System.currentTimeMillis() - ltCheckedAt < 10 * 60 * 1000) return;
        ltChecking = true;
        refreshLiveTvRow();
        NuvioBeaconInstaller.latest(this, t, (r, ok) -> {
            ltChecking = false;
            if (ok && r != null) { ltLatest = r; ltCheckedAt = System.currentTimeMillis(); }
            refreshLiveTvRow();
            if (!ok && force && !ltBusy) setLtState(t(R.string.github_retry));
        });
    }

    /** Not installed: downloads and installs it. Installed: installs the newer release if there is one, else checks again. */
    private void downloadLiveTv() {
        final NuvioBeaconInstaller.Target t = NuvioBeaconInstaller.LIVE_TV;
        if (ltBusy || ltChecking) return;
        String have = NuvioBeaconInstaller.installed(this, t);
        if (have != null && !ltUpdateReady()) { checkLiveTvUpdate(true); return; }
        ltBusy = true;
        if (have != null) { installLiveTv(t, ltLatest); return; }
        setLtState(t(R.string.checking_github));
        NuvioBeaconInstaller.latest(this, t, (r, ok) -> {
            if (!ok || r == null) {
                ltBusy = false;
                setLtState(t(!ok ? R.string.github_retry : R.string.no_build));
                return;
            }
            ltLatest = r;
            ltCheckedAt = System.currentTimeMillis();
            installLiveTv(t, r);
        });
    }

    private void installLiveTv(NuvioBeaconInstaller.Target t, NuvioBeaconInstaller.Release r) {
        setLtState(t(R.string.downloading, 0));
        NuvioBeaconInstaller.downloadAndInstall(this, t, r, pct -> setLtState(t(R.string.downloading, pct)), msg -> {
            ltBusy = false;
            setLtState(msg);
        });
    }

    private TextView stSub, stTitle, stMark;
    private String stState;
    private boolean stBusy, stChecking;
    /** The newest SmartTube release seen on GitHub, and when it was looked up (checked again after 10 minutes). */
    private NuvioBeaconInstaller.Release stLatest;
    private long stCheckedAt;

    private void setStState(String t) {
        stState = t;
        if (stSub != null) stSub.setText(t);
    }

    private boolean stUpdateReady() {
        String have = NuvioBeaconInstaller.installed(this, NuvioBeaconInstaller.SMARTTUBE);
        return have != null && stLatest != null && NuvioBeaconInstaller.newer(NuvioBeaconInstaller.tagVersion(NuvioBeaconInstaller.SMARTTUBE, stLatest.tag), have);
    }

    /** Title, subtitle and the right-hand mark for the SmartTube row: Download, Update (with versions) or up to date. */
    private void refreshSmartTubeRow() {
        String have = NuvioBeaconInstaller.installed(this, NuvioBeaconInstaller.SMARTTUBE);
        boolean update = stUpdateReady();
        if (stTitle != null) stTitle.setText(t(update ? R.string.st_update : R.string.st_download));
        if (stMark != null) stMark.setText(have == null ? "" : t(update ? R.string.mark_update : R.string.mark_installed));
        if (stBusy) return;
        if (have == null) setStState(t(R.string.st_sub));
        else if (update) setStState(t(R.string.lt_update_avail, NuvioBeaconInstaller.tagVersion(NuvioBeaconInstaller.SMARTTUBE, stLatest.tag).replaceFirst("^v", ""), have));
        else if (stChecking) setStState(t(R.string.ver_checking, have));
        else if (stLatest != null) setStState(t(R.string.ver_uptodate, have));
        else setStState(t(R.string.ver_select, have));
    }

    /** Looks up the newest SmartTube release in the background when SmartTube is installed and the last look is stale. */
    private void checkSmartTubeUpdate(boolean force) {
        final NuvioBeaconInstaller.Target t = NuvioBeaconInstaller.SMARTTUBE;
        if (stBusy || stChecking || NuvioBeaconInstaller.installed(this, t) == null) return;
        if (!force && stLatest != null && System.currentTimeMillis() - stCheckedAt < 10 * 60 * 1000) return;
        stChecking = true;
        refreshSmartTubeRow();
        NuvioBeaconInstaller.latest(this, t, (r, ok) -> {
            stChecking = false;
            if (ok && r != null) { stLatest = r; stCheckedAt = System.currentTimeMillis(); }
            refreshSmartTubeRow();
            if (!ok && force && !stBusy) setStState(t(R.string.github_retry));
        });
    }

    /** Not installed: downloads and installs it. Installed: installs the newer release if there is one, else checks again. */
    private void downloadSmartTube() {
        final NuvioBeaconInstaller.Target t = NuvioBeaconInstaller.SMARTTUBE;
        if (stBusy || stChecking) return;
        String have = NuvioBeaconInstaller.installed(this, t);
        if (have != null && !stUpdateReady()) { checkSmartTubeUpdate(true); return; }
        stBusy = true;
        if (have != null) { installSmartTube(t, stLatest); return; }
        setStState(t(R.string.checking_github));
        NuvioBeaconInstaller.latest(this, t, (r, ok) -> {
            if (!ok || r == null) {
                stBusy = false;
                setStState(t(!ok ? R.string.github_retry : R.string.no_build));
                return;
            }
            stLatest = r;
            stCheckedAt = System.currentTimeMillis();
            installSmartTube(t, r);
        });
    }

    private void installSmartTube(NuvioBeaconInstaller.Target t, NuvioBeaconInstaller.Release r) {
        setStState(t(R.string.downloading, 0));
        NuvioBeaconInstaller.downloadAndInstall(this, t, r, pct -> setStState(t(R.string.downloading, pct)), msg -> {
            stBusy = false;
            setStState(msg);
        });
    }

    private TextView prSub, prTitle, prMark;
    private String prState;
    private boolean prBusy, prChecking;
    /** The newest Prism release seen on GitHub, and when it was looked up (checked again after 10 minutes). */
    private NuvioBeaconInstaller.Release prLatest;
    private long prCheckedAt;

    private void setPrState(String t) {
        prState = t;
        if (prSub != null) prSub.setText(t);
    }

    private boolean prUpdateReady() {
        String have = NuvioBeaconInstaller.installed(this, NuvioBeaconInstaller.PRISM);
        return have != null && prLatest != null && NuvioBeaconInstaller.newer(NuvioBeaconInstaller.tagVersion(NuvioBeaconInstaller.PRISM, prLatest.tag), have);
    }

    /** Title, subtitle and the right-hand mark for the Prism row: Download, Update (with versions) or up to date. */
    private void refreshPrismRow() {
        String have = NuvioBeaconInstaller.installed(this, NuvioBeaconInstaller.PRISM);
        boolean update = prUpdateReady();
        if (prTitle != null) prTitle.setText(t(update ? R.string.pr_title : R.string.pr_title));
        if (prMark != null) prMark.setText(have == null ? "" : t(update ? R.string.mark_update : R.string.mark_installed));
        if (prBusy) return;
        if (have == null) setPrState(t(R.string.pr_sub));
        else if (update) setPrState(t(R.string.lt_update_avail, NuvioBeaconInstaller.tagVersion(NuvioBeaconInstaller.PRISM, prLatest.tag).replaceFirst("^v", ""), have));
        else if (prChecking) setPrState(t(R.string.ver_checking, have));
        else if (prLatest != null) setPrState(t(R.string.ver_uptodate, have));
        else setPrState(t(R.string.ver_select, have));
    }

    /** Looks up the newest Prism release in the background when Prism is installed and the last look is stale. */
    private void checkPrismUpdate(boolean force) {
        final NuvioBeaconInstaller.Target t = NuvioBeaconInstaller.PRISM;
        if (prBusy || prChecking || NuvioBeaconInstaller.installed(this, t) == null) return;
        if (!force && prLatest != null && System.currentTimeMillis() - prCheckedAt < 10 * 60 * 1000) return;
        prChecking = true;
        refreshPrismRow();
        NuvioBeaconInstaller.latest(this, t, (r, ok) -> {
            prChecking = false;
            if (ok && r != null) { prLatest = r; prCheckedAt = System.currentTimeMillis(); }
            refreshPrismRow();
            if (!ok && force && !prBusy) setPrState(t(R.string.github_retry));
        });
    }

    /** Not installed: downloads and installs it. Installed: installs the newer release if there is one, else checks again. */
    private void downloadPrism() {
        final NuvioBeaconInstaller.Target t = NuvioBeaconInstaller.PRISM;
        if (prBusy || prChecking) return;
        String have = NuvioBeaconInstaller.installed(this, t);
        if (have != null && !prUpdateReady()) { checkPrismUpdate(true); return; }
        prBusy = true;
        if (have != null) { installPrism(t, prLatest); return; }
        setPrState(t(R.string.checking_github));
        NuvioBeaconInstaller.latest(this, t, (r, ok) -> {
            if (!ok || r == null) {
                prBusy = false;
                setPrState(t(!ok ? R.string.github_retry : R.string.no_build));
                return;
            }
            prLatest = r;
            prCheckedAt = System.currentTimeMillis();
            installPrism(t, r);
        });
    }

    private void installPrism(NuvioBeaconInstaller.Target t, NuvioBeaconInstaller.Release r) {
        setPrState(t(R.string.downloading, 0));
        NuvioBeaconInstaller.downloadAndInstall(this, t, r, pct -> setPrState(t(R.string.downloading, pct)), msg -> {
            prBusy = false;
            setPrState(msg);
        });
    }

    private TextView ttSub, ttTitle, ttMark;
    private String ttState;
    private boolean ttBusy, ttChecking;
    /** The newest TizenTube release seen on GitHub, and when it was looked up (checked again after 10 minutes). */
    private NuvioBeaconInstaller.Release ttLatest;
    private long ttCheckedAt;

    private void setTtState(String t) {
        ttState = t;
        if (ttSub != null) ttSub.setText(t);
    }

    private boolean ttUpdateReady() {
        String have = NuvioBeaconInstaller.installed(this, NuvioBeaconInstaller.TIZENTUBE);
        return have != null && ttLatest != null && NuvioBeaconInstaller.newer(ttLatest.tag, have);
    }

    /** Title, subtitle and the right-hand mark for the TizenTube row: Download, Update (with versions) or up to date. */
    private void refreshTizenTubeRow() {
        String have = NuvioBeaconInstaller.installed(this, NuvioBeaconInstaller.TIZENTUBE);
        boolean update = ttUpdateReady();
        if (ttTitle != null) ttTitle.setText(t(update ? R.string.tt_update : R.string.tt_download));
        if (ttMark != null) ttMark.setText(have == null ? "" : t(update ? R.string.mark_update : R.string.mark_installed));
        if (ttBusy) return;
        if (have == null) setTtState(t(NuvioBeaconInstaller.fitsDevice(NuvioBeaconInstaller.TIZENTUBE) ? R.string.tt_sub : R.string.tt_no_cpu));
        else if (update) setTtState(t(R.string.lt_update_avail, ttLatest.tag.replaceFirst("^v", ""), have));
        else if (ttChecking) setTtState(t(R.string.ver_checking, have));
        else if (ttLatest != null) setTtState(t(R.string.ver_uptodate, have));
        else setTtState(t(R.string.ver_select, have));
    }

    /** Looks up the newest TizenTube release in the background when TizenTube is installed and the last look is stale. */
    private void checkTizenTubeUpdate(boolean force) {
        final NuvioBeaconInstaller.Target t = NuvioBeaconInstaller.TIZENTUBE;
        if (ttBusy || ttChecking || NuvioBeaconInstaller.installed(this, t) == null) return;
        if (!force && ttLatest != null && System.currentTimeMillis() - ttCheckedAt < 10 * 60 * 1000) return;
        ttChecking = true;
        refreshTizenTubeRow();
        NuvioBeaconInstaller.latest(this, t, (r, ok) -> {
            ttChecking = false;
            if (ok && r != null) { ttLatest = r; ttCheckedAt = System.currentTimeMillis(); }
            refreshTizenTubeRow();
            if (!ok && force && !ttBusy) setTtState(t(R.string.github_retry));
        });
    }

    /** Not installed: downloads and installs it. Installed: installs the newer release if there is one, else checks again. */
    private void downloadTizenTube() {
        final NuvioBeaconInstaller.Target t = NuvioBeaconInstaller.TIZENTUBE;
        if (ttBusy || ttChecking) return;
        String have = NuvioBeaconInstaller.installed(this, t);
        if (have != null && !ttUpdateReady()) { checkTizenTubeUpdate(true); return; }
        if (!NuvioBeaconInstaller.fitsDevice(t)) { setTtState(t(R.string.tt_no_cpu)); return; }
        ttBusy = true;
        if (have != null) { installTizenTube(t, ttLatest); return; }
        setTtState(t(R.string.checking_github));
        NuvioBeaconInstaller.latest(this, t, (r, ok) -> {
            if (!ok || r == null) {
                ttBusy = false;
                setTtState(t(!ok ? R.string.github_retry : R.string.no_build));
                return;
            }
            ttLatest = r;
            ttCheckedAt = System.currentTimeMillis();
            installTizenTube(t, r);
        });
    }

    private void installTizenTube(NuvioBeaconInstaller.Target t, NuvioBeaconInstaller.Release r) {
        setTtState(t(R.string.downloading, 0));
        NuvioBeaconInstaller.downloadAndInstall(this, t, r, pct -> setTtState(t(R.string.downloading, pct)), msg -> {
            ttBusy = false;
            setTtState(msg);
        });
    }

    /** A changelog row: title, date and summary; Select opens it to list the main changes (and a picture). */
    private View changelogEntry(final Changelog.Entry e) {
        final LinearLayout box = U.col(this);
        final LinearLayout head = menuButton(Icon.BEACON, e.title, e.date + "  \u00b7  " + e.summary, () -> {});
        final Icon chev = new Icon(this, Icon.CHEVRON_DOWN);
        trail(head, chev, V.dp(14), V.dp(14));
        box.addView(head, new LinearLayout.LayoutParams(U.MATCH, V.dp(48)));

        final LinearLayout body = U.col(this);
        body.setPadding(V.dp(12), V.dp(10), V.dp(12), V.dp(10));
        body.setBackground(V.shape(V.MENU_ROW, 14, 0));
        body.setFocusable(true);
        body.setFocusableInTouchMode(true);
        if (!TextUtils.isEmpty(e.image)) {
            final ImageView iv = V.image(this, ImageView.ScaleType.CENTER_CROP);
            V.round(iv, 10);
            body.addView(iv, lp(U.MATCH, V.dp(150), 0, 0, 0, 10));
            Img.load(this, e.image, 640, b -> { if (b != null) iv.setImageBitmap(b); });
        }
        for (int i = 0; i < e.changes.length; i++) {
            LinearLayout line = U.row(this);
            line.setGravity(Gravity.TOP);
            Icon ic = new Icon(this, e.icons[i]);
            ic.setColor(U.alpha(V.TEXT, 0.85f));
            line.addView(ic, lp(V.dp(12), V.dp(12), 0, 2, 0, 0));
            TextView t = V.text(this, e.changes[i], 10.5f, 500, U.alpha(V.TEXT, 0.88f));
            line.addView(t, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
            ((LinearLayout.LayoutParams) t.getLayoutParams()).leftMargin = V.dp(9);
            body.addView(line, lp(U.MATCH, U.WRAP, 0, i == 0 ? 0 : 7, 0, 0));
        }
        body.setVisibility(View.GONE);
        // The opened notes take focus (a ring around them) so the menu scrolls to show them; Select closes them.
        body.setOnFocusChangeListener((v, has) -> body.setBackground(has
                ? V.shape(V.MENU_ROW, 14, U.alpha(V.accent(), 0.9f)) : V.shape(V.MENU_ROW, 14, 0)));
        final Runnable close = () -> { body.setVisibility(View.GONE); chev.setRotation(0f); };
        changelogClosers.add(close);
        final Runnable toggle = () -> {
            boolean open = body.getVisibility() != View.VISIBLE;
            // Keep the selection where it is: work out the heading's place first, then close the others.
            head.requestFocus();
            if (open) for (Runnable r : changelogClosers) if (r != close) r.run();
            body.setVisibility(open ? View.VISIBLE : View.GONE);
            chev.setRotation(open ? 180f : 0f);
            refitMenu(head, open);   // opening: the title moves to the top with its notes below; closing: stays put
        };
        head.setOnClickListener(v -> { Sfx.select(); toggle.run(); });
        body.setOnClickListener(v -> { Sfx.select(); toggle.run(); });
        box.addView(body, lp(U.MATCH, U.WRAP, 0, 6, 0, 0));
        return box;
    }

    /** A QR code to the full changelog page on GitHub, captioned "See full change log". */
    private View changelogQr() {
        android.graphics.Bitmap qr = Qr.bitmap(Changelog.FULL_URL, V.dp(150));
        if (qr == null) return null;
        // Shown pixel for pixel (no smoothing), so every module stays a crisp square for the phone's camera.
        android.graphics.drawable.BitmapDrawable qd = new android.graphics.drawable.BitmapDrawable(getResources(), qr);
        qd.setFilterBitmap(false);
        qd.setAntiAlias(false);
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(qd);
        V.round(iv, 8);
        LinearLayout box = U.col(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.addView(iv, new LinearLayout.LayoutParams(qr.getWidth(), qr.getHeight()));
        TextView cap = V.dim(V.text(this, t(R.string.changelog_full), 10.5f, 600, V.TEXT), 0.8f);
        cap.setGravity(Gravity.CENTER_HORIZONTAL);
        box.addView(cap, lp(U.WRAP, U.WRAP, 0, 8, 0, 0));
        return box;
    }

    private TextView aboutSub;
    private int aboutPresses;
    private long aboutPressedAt;

    private String aboutSub() {
        return t(R.string.version_x, versionName()) + "  ·  " + (Updater.testBuilds(this) ? t(R.string.test_builds) : t(R.string.ad_free));
    }

    /**
     * Hidden: OK pressed 7 times in a row on About switches test builds on or off (like Android's developer options).
     * The last 4 presses show a countdown pop-up ("You're 3 presses away from test builds" / "...from leaving test builds").
     * With them on, beacon offers builds that haven't been released to everyone yet (see {@link Updater#P_TEST}).
     */
    private void aboutPressed() {
        long now = System.currentTimeMillis();
        aboutPresses = now - aboutPressedAt < 1500 ? aboutPresses + 1 : 1;
        aboutPressedAt = now;
        if (aboutPresses < 7) {
            // countdown like Android's developer options, only for the last 4 presses
            int left = 7 - aboutPresses;
            if (left <= 4) {
                int id = Updater.testBuilds(this) ? R.plurals.test_builds_leave_in : R.plurals.test_builds_join_in;
                showAboutToast(L.p(this, id, left), Toast.LENGTH_SHORT);
            }
            return;
        }
        aboutPresses = 0;
        boolean on = !Updater.testBuilds(this);
        prefs.edit().putBoolean(Updater.P_TEST, on).apply();
        // forget what was found so far, so every row looks again with the new setting
        pendingUpdate = null;
        updateState = null;
        if (updateSub != null) updateSub.setText(t(R.string.update_tap));
        ltLatest = null;
        stLatest = null;
        prLatest = null;
        prefs.edit().remove(Updater.P_PEND_CODE).remove(Updater.P_PEND_PUB).apply();
        if (aboutSub != null) aboutSub.setText(aboutSub());
        showAboutToast(t(on ? R.string.test_builds_on : R.string.test_builds_off), Toast.LENGTH_LONG);
    }

    private Toast aboutToast;

    /** Replaces the last countdown pop-up straight away instead of queueing behind it. */
    private void showAboutToast(String msg, int length) {
        if (aboutToast != null) aboutToast.cancel();
        aboutToast = Toast.makeText(this, msg, length);
        aboutToast.show();
    }

    private void checkOrInstallUpdate() {
        if (pendingUpdate != null) { downloadAndInstall(pendingUpdate); return; }
        setUpdateState(t(R.string.checking));
        Updater.check(this, (info, ok) -> {
            if (!ok) { setUpdateState(t(R.string.github_unreachable)); return; }
            if (info == null) { setUpdateState(t(R.string.up_to_date_build, String.valueOf(Updater.installedCode(this)))); return; }
            pendingUpdate = info;
            setUpdateState(t(R.string.new_build, Updater.why(this, info)));
        });
    }

    private void downloadAndInstall(final Updater.Info info) {
        setUpdateState(t(R.string.downloading, 0));
        Updater.download(this, info, pct -> setUpdateState(t(R.string.downloading, pct)), (apk, lowSpace) -> {
            if (apk == null) { setUpdateState(t(lowSpace ? R.string.update_low_space : R.string.download_failed)); return; }
            if (Updater.install(this, apk)) setUpdateState(t(R.string.confirm_install));
            else setUpdateState(t(R.string.installer_failed));
        });
    }

    private void openMenuPage(String page) {
        buildMenuPage(page);
        if (menuPanel != null) menuPanel.post(this::fitMenu);
    }

    private View hubRow(int icon, String title, String sub, Runnable r) {
        LinearLayout row = menuButton(icon, title, sub, r);
        trail(row, new Icon(this, Icon.RIGHT), V.dp(14), V.dp(14));
        return row;
    }

    /** A row that points at a waiting beacon update: the pulsing colour compass on the right, its line in cyan. */
    private void glowRow(LinearLayout row) {
        FrameLayout box = new FrameLayout(this);
        box.setClipChildren(false);
        row.setClipChildren(false);
        box.addView(new Setup.PulseMark(this, true), new FrameLayout.LayoutParams(V.dp(30), V.dp(30), Gravity.CENTER));
        trail(row, box, V.dp(22), V.dp(22));
        View tx = row.getChildAt(1);
        if (tx instanceof LinearLayout && ((LinearLayout) tx).getChildCount() > 1) {
            View st = ((LinearLayout) tx).getChildAt(1);
            if (st instanceof TextView) {
                // a colour span, so focus re-tinting the row leaves the line cyan
                TextView tv = (TextView) st;
                android.text.SpannableString sp = new android.text.SpannableString(tv.getText());
                sp.setSpan(new android.text.style.ForegroundColorSpan(0xFF7FE3FF), 0, sp.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                tv.setText(sp);
            }
        }
    }

    /**
     * Puts something on the right edge of a menu row (an arrow, a chevron or a value). The title and subtext take
     * the rest of the row and cut long text short, so whatever sits on the right lines up in every row.
     */
    private void trail(LinearLayout row, View end, int w, int h) {
        View tx = row.getChildAt(1);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, U.WRAP, 1f);
        p.leftMargin = V.dp(10);
        p.rightMargin = V.dp(8);
        tx.setLayoutParams(p);
        row.addView(end, new LinearLayout.LayoutParams(w, h));
        V.tint(row, V.TEXT);
    }

    /** A hub row: opens one of the menu's pages. Back from that page lands on this row again. */
    private void addHubRow(String page, int icon, String title, String sub, int bottom) {
        View row;
        if ("updates".equals(page) && Updater.pending(this)) {
            // an update is waiting: the row carries the pulsing compass instead of the arrow
            LinearLayout r = menuButton(icon, title, sub, () -> openMenuPage(page));
            glowRow(r);
            row = r;
        } else {
            row = hubRow(icon, title, sub, () -> openMenuPage(page));
        }
        menuKeyed.put(page, row);
        menuPanel.addView(row, lp(U.MATCH, V.dp(48), 0, 0, 0, bottom));
    }

    /** Back inside the menu: closes an open section (Features, Youtube no-ads) first, otherwise returns to the hub on the page's row. */
    private void menuBack() {
        if (("rows".equals(menuPage) || "system".equals(menuPage) || "updates".equals(menuPage)) && openSection != null) {
            Runnable tg = sectionToggles.get(openSection);
            if (tg != null) { tg.run(); return; }
        }
        if ("news".equals(menuPage)) { menuFocusKey = "news"; openMenuPage("updates"); return; }
        menuFocusKey = menuPage;
        openMenuPage(null);
    }

    /**
     * A Features section (Screensaver, Weather): Select opens it in place, like a changelog entry. Opening moves
     * its heading to the top of the menu with its settings below and closes the other section; Back closes it.
     */
    private View section(final String key, int icon, String title, final java.util.function.Supplier<String> sub,
                         java.util.function.Consumer<LinearLayout> fill) {
        final LinearLayout box = U.col(this);
        final LinearLayout head = menuButton(icon, title, sub.get(), () -> {});
        final TextView subView = (TextView) ((LinearLayout) head.getChildAt(1)).getChildAt(1);
        final Icon chev = new Icon(this, Icon.CHEVRON_DOWN);
        trail(head, chev, V.dp(14), V.dp(14));
        box.addView(head, new LinearLayout.LayoutParams(U.MATCH, V.dp(48)));
        final LinearLayout body = U.col(this);
        body.setPadding(V.dp(10), 0, 0, 0);
        fill.accept(body);
        body.setVisibility(View.GONE);
        box.addView(body, lp(U.MATCH, U.WRAP, 0, 8, 0, 0));
        final Runnable close = () -> {
            body.setVisibility(View.GONE);
            chev.setRotation(0f);
            subView.setText(sub.get());
            if (key.equals(openSection)) openSection = null;
        };
        changelogClosers.add(close);
        final Runnable toggle = () -> {
            boolean open = body.getVisibility() != View.VISIBLE;
            head.requestFocus();
            if (open) for (Runnable r : changelogClosers) if (r != close) r.run();
            if (open) {
                body.setVisibility(View.VISIBLE);
                chev.setRotation(180f);
                openSection = key;
            } else close.run();
            refitMenu(head, open);   // opening: the heading moves to the top with its settings below; closing: stays put
        };
        head.setOnClickListener(v -> toggle.run());
        sectionToggles.put(key, toggle);
        menuKeyed.put(key, head);
        if (key.equals(openSection)) {   // the menu was rebuilt with this section open
            body.setVisibility(View.VISIBLE);
            chev.setRotation(180f);
        }
        return box;
    }

    private String ssSub() {
        int mins = prefs.getInt(U.P_AMBIENT_MIN, 3);
        return t(R.string.hub_ss_sub, mins == 0 ? t(R.string.off) : t(R.string.after_min, mins));
    }

    private String capWord(String s) {
        java.util.Locale loc = getResources().getConfiguration().locale;
        String a = s.toLowerCase(loc);
        return a.isEmpty() ? a : a.substring(0, 1).toUpperCase(loc) + a.substring(1);
    }

    /** Hub line for Appearance: surface · focus · theme colours, as set now. */
    String lookSub() {
        String[] surf = {t(R.string.surf_glass), t(R.string.surf_smoke), t(R.string.surf_slate)};
        String mode = V.themeMode(this);
        int th = 1;
        for (int i = 0; i < THEME_MODES.length; i++) if (THEME_MODES[i].equals(mode)) th = i;
        String[] themes = {t(R.string.theme_nuvio), t(R.string.theme_art), t(R.string.theme_choose)};
        return capWord(surf[Math.max(0, Math.min(2, prefs.getInt("surface", 0)))]) + " \u00b7 "
                + capWord(t(prefs.getBoolean("focus_glow", true) ? R.string.focus_glow : R.string.focus_fill)) + " \u00b7 " + capWord(themes[th]);
    }

    /** Hub line for Home rows: Continue watching style · streaming row contents · dock style. */
    private String rowsSub() {
        return capWord(styleNames()[cwStyle()]) + " \u00b7 " + svcRowLabel() + " \u00b7 "
                + capWord(styleNames()[Math.max(0, Math.min(2, prefs.getInt("app_style", Setup.DOCK_DEFAULT)))]);
    }

    private String nuvioSub() {
        ProfilePrefs pp = ProfilePrefs.get(this);
        String s = nuvioLabel();
        if (pp.hasProfile() && !TextUtils.isEmpty(cwOwner)) s += " \u00b7 " + t(pp.ownCount() > 0 ? R.string.prof_own : R.string.prof_shared);
        return s;
    }

    private String systemSub() {
        return L.name(this, L.code(this)) + " \u00b7 " + t(Sfx.isEnabled() ? R.string.nav_sounds_on : R.string.nav_sounds_off);
    }

    /** Updates & apps > Get apps: Nuvio Beacon, Nuvio Beacon + IPTV, Live TV, then SmartTube and TizenTube. */
    private void addGetAppsRows(LinearLayout into) {
        if (!nbBusy) nbState = t(R.string.nb_sub);
        LinearLayout nb = menuButton(Icon.DOWNLOAD, t(R.string.nb_download), nbState, this::downloadNuvioBeacon);
        nbSub = (TextView) ((LinearLayout) nb.getChildAt(1)).getChildAt(1);
        final TextView nbMark = V.text(this, NuvioBeaconInstaller.installed(this) != null ? t(R.string.mark_installed) : "", 10, 800, V.TEXT);
        trail(nb, nbMark, U.WRAP, U.WRAP);
        menuRefreshers.add(() -> nbMark.setText(NuvioBeaconInstaller.installed(this) != null ? t(R.string.mark_installed) : ""));
        into.addView(nb, lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
        LinearLayout nbi = menuButton(Icon.DOWNLOAD, t(R.string.nbi_download), nbiBusy ? nbiState : t(R.string.nbi_sub), this::downloadNuvioBeaconIptv);
        nbiSub = (TextView) ((LinearLayout) nbi.getChildAt(1)).getChildAt(1);
        nbiMark = V.text(this, "", 10, 800, V.TEXT);
        trail(nbi, nbiMark, U.WRAP, U.WRAP);
        refreshNbiRow();
        menuRefreshers.add(this::refreshNbiRow);
        into.addView(nbi, lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
        LinearLayout lt = menuButton(Icon.DOWNLOAD, t(R.string.lt_download), ltBusy ? ltState : t(R.string.lt_sub), this::downloadLiveTv);
        ltTitle = (TextView) ((LinearLayout) lt.getChildAt(1)).getChildAt(0);
        ltSub = (TextView) ((LinearLayout) lt.getChildAt(1)).getChildAt(1);
        ltMark = V.text(this, "", 10, 800, V.TEXT);
        trail(lt, ltMark, U.WRAP, U.WRAP);
        refreshLiveTvRow();
        menuRefreshers.add(this::refreshLiveTvRow);
        into.addView(lt, lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
        into.addView(menuLabel(t(R.string.yt_title)));
        addYoutubeRows(into);
    }

    String wxSub() {
        String city = prefs.getString("wx_city", "");
        return t(prefs.getBoolean("weather", true) ? R.string.wx_shown : R.string.wx_hidden) + " \u00b7 "
                + (TextUtils.isEmpty(city) ? t(R.string.wx_auto_loc) : city) + " \u00b7 " + (U.celsius(prefs) ? "\u00b0C" : "\u00b0F");
    }

    /** Screensaver settings, shown inside the Screensaver section of Features. */
    private void addScreensaverRows(LinearLayout into) {
        into.addView(menuButton(Icon.PLAY, t(R.string.ss_start), t(R.string.ss_start_sub), () -> {
            closeMenu();
            U.MAIN.postDelayed(this::enterAmbient, 350);
        }), lp(U.MATCH, V.dp(48), 0, 0, 0, 14));

        into.addView(menuLabel(t(R.string.ss_after)));
        final int[] mins = {0, 1, 3, 5, 10, 20};
        String[] names = {t(R.string.off), t(R.string.chip_min, 1), t(R.string.chip_min, 3), t(R.string.chip_min, 5), t(R.string.chip_min, 10), t(R.string.chip_min, 20)};
        int cur = prefs.getInt(U.P_AMBIENT_MIN, 3), sel = 2;
        for (int i = 0; i < mins.length; i++) if (mins[i] == cur) sel = i;
        into.addView(chipRow(names, sel, i -> {
            prefs.edit().putInt(U.P_AMBIENT_MIN, mins[i]).apply();
            lastInput = System.currentTimeMillis();
        }), lp(U.MATCH, V.dp(30), 0, 0, 0, 14));

        into.addView(menuLabel(t(R.string.art_every)));
        final int[] secs = {8, 12, 20, 30, 60};
        String[] sNames = {t(R.string.chip_sec, 8), t(R.string.chip_sec, 12), t(R.string.chip_sec, 20), t(R.string.chip_sec, 30), t(R.string.chip_min, 1)};
        int curS = prefs.getInt(U.P_HERO_SECS, 12), selS = 1;
        for (int i = 0; i < secs.length; i++) if (secs[i] == curS) selS = i;
        into.addView(chipRow(sNames, selS, i -> prefs.edit().putInt(U.P_HERO_SECS, secs[i]).apply()),
                lp(U.MATCH, V.dp(30), 0, 0, 0, 14));

        addScreensaverSourceRows(into);

        if (NuvioBeaconInstaller.installed(this, NuvioBeaconInstaller.HOME_BUTTON) != null && pkgEnabled("com.google.android.apps.tv.dreamx")) {
            // Google TV: the Home button helper opens beacon's screensaver in place of Ambient mode
            into.addView(valueRow(Icon.MOON, t(R.string.ss_gtv), () -> t(ambientActivityOn() ? R.string.ss_on : R.string.off), () -> {
                getPackageManager().setComponentEnabledSetting(new android.content.ComponentName(this, AmbientActivity.class),
                        ambientActivityOn() ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                        PackageManager.DONT_KILL_APP);
            }), lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
        }
        into.addView(menuButton(Icon.MOON, t(R.string.ss_system), t(R.string.ss_system_sub), this::openDreamSettings), lp(U.MATCH, V.dp(48), 0, 0, 0, 0));
    }

    /** Screensaver > Shows: Continue watching on/off, and which Nuvio rows and streaming services (SsSources). */
    private void addScreensaverSourceRows(LinearLayout into) {
        into.addView(menuLabel(t(R.string.ss_src_shows)));
        into.addView(valueRow(Icon.BEACON, t(R.string.ss_src_cw),
                () -> t(SsSources.on(this, SsSources.P_CW) ? R.string.on_caps : R.string.off_caps),
                () -> prefs.edit().putBoolean(SsSources.P_CW, !SsSources.on(this, SsSources.P_CW)).apply()),
                lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
        // Nuvio Beacon publishes only its Continue Watching row to the TV's Home screen, which the switch above
        // covers; this row only shows if a Nuvio build ever publishes other rows.
        if (!SsSources.rowNames(nuvio).isEmpty()) into.addView(valueRow(Icon.NUVIO, t(R.string.ss_src_rows),
                () -> SsSources.summary(this, SsSources.P_ROWS, SsSources.P_ROWS_OFF, SsSources.rowNames(nuvio)), () -> {
            List<String> names = SsSources.rowNames(nuvio);
            SsPickDialog.show(this, t(R.string.ss_src_rows), SsSources.P_ROWS, SsSources.P_ROWS_OFF, names, names, this::refreshMenuValues);
        }), lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
        into.addView(valueRow(Icon.MOON, t(R.string.ss_src_amb),
                () -> t(SsSources.on(this, SsSources.P_AMB) ? R.string.on_caps : R.string.off_caps),
                () -> prefs.edit().putBoolean(SsSources.P_AMB, !SsSources.on(this, SsSources.P_AMB)).apply()),
                lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
        into.addView(valueRow(Icon.SPEAKER, t(R.string.ss_src_music),
                () -> t(SsSources.on(this, SsSources.P_MUSIC) ? R.string.on_caps : R.string.off_caps),
                () -> prefs.edit().putBoolean(SsSources.P_MUSIC, !SsSources.on(this, SsSources.P_MUSIC)).apply()),
                lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
        into.addView(valueRow(Icon.APPS, t(R.string.ss_src_svc), () -> {
            List<String> keys = new ArrayList<>();
            for (Streaming.Service sv : SsSources.services(this)) keys.add(sv.key);
            return SsSources.summary(this, SsSources.P_SVC, SsSources.P_SVC_OFF, keys);
        }, () -> {
            List<String> keys = new ArrayList<>(), names = new ArrayList<>();
            for (Streaming.Service sv : SsSources.services(this)) { keys.add(sv.key); names.add(sv.name); }
            SsPickDialog.show(this, t(R.string.ss_src_svc), SsSources.P_SVC, SsSources.P_SVC_OFF, keys, names, this::refreshMenuValues);
        }), lp(U.MATCH, V.dp(48), 0, 0, 0, 14));
    }

    /** SmartTube Beacon and Prism (YouTube Music) downloads, shown inside the Youtube no-ads section of Updates & downloads. */
    private void addYoutubeRows(LinearLayout into) {
        LinearLayout st = menuButton(Icon.DOWNLOAD, t(R.string.st_download), stBusy ? stState : t(R.string.st_sub), this::downloadSmartTube);
        stTitle = (TextView) ((LinearLayout) st.getChildAt(1)).getChildAt(0);
        stSub = (TextView) ((LinearLayout) st.getChildAt(1)).getChildAt(1);
        stMark = V.text(this, "", 10, 800, V.TEXT);
        trail(st, stMark, U.WRAP, U.WRAP);
        refreshSmartTubeRow();
        menuRefreshers.add(this::refreshSmartTubeRow);
        // TizenTube is no longer offered here (Anthony, Dec 17); SmartTube Beacon is the YouTube app
        into.addView(st, lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
        // Prism (Yigder/Prism), YouTube Music, right under SmartTube Beacon (Anthony, Dec 20)
        LinearLayout pr = menuButton(Icon.DOWNLOAD, t(R.string.pr_title), prBusy ? prState : t(R.string.pr_sub), this::downloadPrism);
        prTitle = (TextView) ((LinearLayout) pr.getChildAt(1)).getChildAt(0);
        prSub = (TextView) ((LinearLayout) pr.getChildAt(1)).getChildAt(1);
        prMark = V.text(this, "", 10, 800, V.TEXT);
        trail(pr, prMark, U.WRAP, U.WRAP);
        refreshPrismRow();
        menuRefreshers.add(this::refreshPrismRow);
        into.addView(pr, lp(U.MATCH, V.dp(48), 0, 0, 0, 0));
    }

    /** Weather settings, shown inside the Weather section of Features. */
    private void addWeatherRows(LinearLayout into) {
        into.addView(toggleButton(Icon.SUN, t(R.string.wx_show), "weather", true), lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
        into.addView(cycleRow(Icon.SUN, t(R.string.wx_unit), new String[] {t(R.string.wx_fahrenheit), t(R.string.wx_celsius)},
                () -> U.celsius(prefs) ? 1 : 0, i -> { prefs.edit().putBoolean(U.P_WX_CELSIUS, i == 1).apply(); loadWeather(); }, false),
                lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
        String city = prefs.getString("wx_city", "");
        into.addView(menuButton(Icon.SEARCH, t(R.string.wx_location), TextUtils.isEmpty(city) ? t(R.string.wx_auto_search) : t(R.string.wx_search_another, city), () -> {
            closeMenu();
            U.MAIN.postDelayed(this::editWeatherCity, 250);
        }), lp(U.MATCH, V.dp(48), 0, 0, 0, 0));
    }

    private void buildMenuPage(String page) {
        if (menuPanel == null) return;
        if (!"rows".equals(page) && !"system".equals(page) && !"updates".equals(page)) openSection = null;
        menuPage = page;
        menuPanel.removeAllViews();
        menuFirst = null;
        menuRefreshers.clear();
        changelogClosers.clear();
        menuKeyed.clear();
        sectionToggles.clear();
        String[] titles = {"look", t(R.string.page_look), "rows", t(R.string.page_rows), "ss", t(R.string.page_screensaver), "nuvio", t(R.string.page_nuvio),
                "system", t(R.string.page_system), "updates", t(R.string.page_apps), "news", t(R.string.whats_new)};
        String title = "beacon";
        for (int i = 0; i < titles.length; i += 2) if (titles[i].equals(page)) title = titles[i + 1];
        menuPanel.addView(V.text(this, title, 24, 800, V.TEXT));
        menuPanel.addView(V.dim(V.caps(this, page == null ? t(R.string.homescreen_settings) : "beacon", 9, V.TEXT), 0.55f), lp(U.WRAP, U.WRAP, 0, 2, 0, 14));

        if (page == null) {
            // Six pages, one subject each; the line under each says what it's set to now
            addHubRow("look", Icon.SLIDERS, t(R.string.page_look), lookSub(), 8);
            addHubRow("rows", Icon.GRID4, t(R.string.page_rows), rowsSub(), 8);
            addHubRow("ss", Icon.MOON, t(R.string.page_screensaver), ssSub(), 8);
            addHubRow("nuvio", Icon.NUVIO, t(R.string.page_nuvio), nuvioSub(), 8);
            addHubRow("system", Icon.GEAR, t(R.string.page_system), systemSub(), 8);
            addHubRow("updates", Icon.DOWNLOAD, t(R.string.page_apps), Updater.pending(this) ? t(R.string.hub_updates_pending) : t(R.string.version_x, versionName()), 14);
            menuFirst = menuKeyed.get("look");
            menuPanel.addView(V.dim(V.text(this, "beacon " + versionName() + "  ·  " + t(R.string.ad_free), 9, 500, V.TEXT), 0.5f), lp(U.WRAP, U.WRAP, 4, 0, 0, 12));
            menuPanel.addView(menuButton(Icon.LEFT, t(R.string.back_to_close), null, this::closeMenu), lp(U.MATCH, V.dp(40), 0, 0, 0, 0));
            return;
        }

        if ("look".equals(page)) {
            // Only how beacon looks; the theme colours still peek out half hidden above their row
            View themeBlock = buildThemeColors();
            menuPanel.addView(themeBlock, lp(U.MATCH, U.WRAP, 0, 0, 0, 8));
            menuFirst = menuFocusDot ? selectedThemeDot() : themeOption;
            menuFocusDot = false;
            menuPanel.addView(focusStyleToggle(), lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
            menuPanel.addView(surfaceToggle(), lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
            final int[] edges = {48, 64, 80};
            View edgeRow = cycleRow(Icon.SLIDERS, t(R.string.edge_margin), new String[] {t(R.string.size_small), t(R.string.size_medium), t(R.string.size_large)}, () -> {
                int v = Math.min(80, prefs.getInt("edge", 48));
                for (int i = 0; i < edges.length; i++) if (edges[i] == v) return i;
                return 0;
            }, i -> prefs.edit().putInt("edge", edges[i]).apply(), true);
            menuPanel.addView(edgeRow, lp(U.MATCH, V.dp(48), 0, 0, 0, 14));
        } else if ("rows".equals(page)) {
            // Home's rows top to bottom. Continue watching holds its look and its sources together.
            menuPanel.addView(section("cw", Icon.PLAY, t(R.string.cw), this::cwSub, into -> {
                addCwRows(into);
                into.addView(new View(this), lp(U.MATCH, V.dp(8), 0, 0, 0, 0));
                addCwSourceRows(into);
            }), lp(U.MATCH, U.WRAP, 0, 0, 0, 8));
            menuFirst = menuKeyed.get("cw");
            menuPanel.addView(section("svcrow", Icon.EYE, t(R.string.svc_row), this::svcRowSub, this::addSvcRowRows), lp(U.MATCH, U.WRAP, 0, 0, 0, 8));
            menuPanel.addView(appStyleToggle(), lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
            menuPanel.addView(section("wx", Icon.SUN, t(R.string.page_weather), this::wxSub, this::addWeatherRows), lp(U.MATCH, U.WRAP, 0, 0, 0, 14));
            if (openSection != null && menuKeyed.get(openSection) != null) menuFirst = menuKeyed.get(openSection);
        } else if ("ss".equals(page)) {
            LinearLayout ss = U.col(this);
            addScreensaverRows(ss);
            menuPanel.addView(ss, lp(U.MATCH, U.WRAP, 0, 0, 0, 14));
            menuFirst = ss.getChildAt(0);
        } else if ("nuvio".equals(page)) {
            menuFirst = valueRow(Icon.NUVIO, t(R.string.nuvio_app), this::nuvioLabel, this::pickNuvio);
            menuPanel.addView(menuFirst, lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
            if (ProfilePrefs.get(this).hasProfile() && !TextUtils.isEmpty(cwOwner))
                menuPanel.addView(profileSettingsRow(), lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
            // Nuvio Beacon shows beacon's Slate badges on streams when a profile has no badge link of its own
            menuPanel.addView(toggleButton(Icon.NUVIO, t(R.string.beacon_badges), t(R.string.beacon_badges_sub), NuvioProfiles.P_BADGES, true),
                    lp(U.MATCH, V.dp(48), 0, 0, 0, 14));
        } else if ("system".equals(page)) {
            menuFirst = valueRow(Icon.COMPASS, t(R.string.home_screen), () -> beaconIsHome() || HomeButtonService.helperOn(this) ? "beacon" : "Google TV", this::switchHomeScreen);
            menuPanel.addView(menuFirst, lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
            menuPanel.addView(languageRow(), lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
            menuPanel.addView(section("sounds", Icon.SPEAKER, t(R.string.sounds),
                    () -> t(Sfx.isEnabled() ? R.string.nav_sounds_on : R.string.nav_sounds_off), into -> {
                into.addView(soundToggle(), lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
                volumeRow = buildVolumeRow();
                volumeRow.setAlpha(Sfx.isEnabled() ? 1f : 0.45f);
                into.addView(volumeRow, lp(U.MATCH, V.dp(48), 0, 0, 0, 0));
            }), lp(U.MATCH, U.WRAP, 0, 0, 0, 8));
            menuPanel.addView(topButtonRow(), lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
            menuPanel.addView(menuButton(Icon.PULSE, t(R.string.chk_title), t(R.string.tb_checkup_sub), () -> {
                closeMenu();
                U.MAIN.postDelayed(this::openCheckUp, 250);
            }), lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
            menuPanel.addView(nowPlayingRow(), lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
            menuPanel.addView(toggleButton(Icon.ORBIT, t(R.string.low_mem), U.P_LOW_MEM, false), lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
            View hidden = valueRow(Icon.APPS, t(R.string.hidden_apps), () -> L.p(this, R.plurals.hidden_count, hiddenCount()), () -> {
                android.content.SharedPreferences.Editor e = prefs.edit();
                for (String k : new ArrayList<>(prefs.getAll().keySet())) if (k.startsWith("hide_")) e.remove(k);
                e.apply();
                Toast.makeText(this, t(R.string.apps_back), Toast.LENGTH_SHORT).show();
            });
            menuPanel.addView(hidden, lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
            menuPanel.addView(menuButton(Icon.COMPASS, t(R.string.setup_again), t(R.string.setup_again_sub), () -> {
                closeMenu();
                U.MAIN.postDelayed(() -> Setup.show(this), 250);
            }), lp(U.MATCH, V.dp(48), 0, 0, 0, 14));
            if ("sounds".equals(openSection) && menuKeyed.get("sounds") != null) menuFirst = menuKeyed.get("sounds");
        } else if ("updates".equals(page)) {
            LinearLayout ur = menuButton(Icon.CHECK, t(R.string.update_beacon), updateState != null ? updateState : t(R.string.update_tap), this::checkOrInstallUpdate);
            updateSub = (TextView) ((LinearLayout) ur.getChildAt(1)).getChildAt(1);
            if (Updater.pending(this)) glowRow(ur);
            menuFirst = ur;
            menuPanel.addView(ur, lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
            menuPanel.addView(toggleButton(Icon.CHECK, t(R.string.check_updates), Updater.P_AUTO, true), lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
            // Every download in one section: Nuvio Beacon, + IPTV, Live TV, then the YouTube apps
            menuPanel.addView(section("apps", Icon.DOWNLOAD, t(R.string.get_apps), () -> t(R.string.get_apps_sub), this::addGetAppsRows),
                    lp(U.MATCH, U.WRAP, 0, 0, 0, 8));
            checkNbiUpdate(false);
            checkLiveTvUpdate(false);
            checkSmartTubeUpdate(false);
            checkPrismUpdate(false);
            View news = hubRow(Icon.INFO, t(R.string.whats_new), Changelog.ENTRIES.length > 0 ? Changelog.ENTRIES[0].title + " · " + Changelog.ENTRIES[0].date : null,
                    () -> openMenuPage("news"));
            menuKeyed.put("news", news);
            menuPanel.addView(news, lp(U.MATCH, V.dp(48), 0, 0, 0, 14));
            if ("apps".equals(openSection) && menuKeyed.get("apps") != null) menuFirst = menuKeyed.get("apps");
        } else if ("news".equals(page)) {
            // The latest update's highlights (the "What's new" card), the latest 10 updates, then a QR code to the
            // full list on GitHub (CHANGELOG.md, built from Changelog.java)
            View hl = menuButton(Icon.COMPASS, t(R.string.wn_highlights), t(R.string.wn_highlights_sub), () -> {
                closeMenu();
                U.MAIN.postDelayed(() -> WhatsNew.show(this), 250);
            });
            menuFirst = hl;
            menuPanel.addView(hl, lp(U.MATCH, V.dp(48), 0, 0, 0, 14));
            for (int i = 0; i < Math.min(Changelog.SHOWN, Changelog.ENTRIES.length); i++) {
                View e = changelogEntry(Changelog.ENTRIES[i]);
                if (menuFirst == null) menuFirst = e;
                menuPanel.addView(e, lp(U.MATCH, U.WRAP, 0, 0, 0, 8));
            }
            View full = changelogQr();
            if (full != null) menuPanel.addView(full, lp(U.MATCH, U.WRAP, 0, 6, 0, 0));
            menuPanel.addView(new View(this), lp(U.MATCH, V.dp(6), 0, 0, 0, 0));
            // OK x7 on About switches test builds on/off (hidden, see aboutPressed)
            LinearLayout about = menuButton(Icon.INFO, t(R.string.about), aboutSub(), this::aboutPressed);
            aboutSub = (TextView) ((LinearLayout) about.getChildAt(1)).getChildAt(1);
            menuPanel.addView(about, lp(U.MATCH, V.dp(48), 0, 0, 0, 14));
        }
        menuPanel.addView(menuButton(Icon.LEFT, t(R.string.back), null, this::menuBack), lp(U.MATCH, V.dp(40), 0, 0, 0, 0));
    }

    private View menuHost;

    private void closeMenu() {
        if (!menuOpen) return;
        menuOpen = false;
        menuPage = null;          // the next opening always starts on the hub, like the first time
        menuRestoreIdx = -1;
        menuFocusKey = null;
        openSection = null;
        reopenMenu = false;
        menuScroll = null;
        menuFirst = null;
        final View host = menuHost;
        menuHost = null;
        menuPanel = null;
        for (int i = 0; i < ui.getChildCount(); i++) {
            View c = ui.getChildAt(i);
            if (c instanceof ViewGroup) ((ViewGroup) c).setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        }
        if (scrim != null) scrim.animate().alpha(0f).setDuration(160).start();
        if (host != null) host.animate().alpha(0f).translationY(-V.dpf(8)).setDuration(160).withEndAction(() -> ui.removeView(host)).start();
        if (menuPill != null) menuPill.requestFocus();
    }

    void editWeatherCity() {
        final EditText et = new EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        et.setSingleLine(true);
        et.setHint(t(R.string.wx_hint));
        et.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(t(R.string.wx_location))
                .setView(et)
                .setPositiveButton(t(R.string.search), (d, w) -> searchCity(et.getText().toString().trim()))
                .setNeutralButton(t(R.string.automatic), (d, w) -> {
                    prefs.edit().remove("wx_lat").remove("wx_lon").remove("wx_city").putBoolean("weather", true).apply();
                    loadWeather();
                })
                .setNegativeButton(t(R.string.cancel), null)
                .show();
    }

    private void searchCity(final String q) {
        if (q.isEmpty()) return;
        U.IO.execute(() -> {
            try {
                JSONObject r = new JSONObject(Http.get("https://geocoding-api.open-meteo.com/v1/search?count=6&language=" + L.locale(this).getLanguage().replace("in", "id") + "&format=json&name="
                        + java.net.URLEncoder.encode(q, "UTF-8")));
                final org.json.JSONArray res = r.optJSONArray("results");
                U.MAIN.post(() -> {
                    if (res == null || res.length() == 0) { Toast.makeText(this, t(R.string.no_place, q), Toast.LENGTH_LONG).show(); return; }
                    ActionSheet sheet = new ActionSheet(this, t(R.string.choose_location));
                    for (int i = 0; i < res.length(); i++) {
                        final JSONObject o = res.optJSONObject(i);
                        if (o == null) continue;
                        StringBuilder sb = new StringBuilder(o.optString("name"));
                        String reg = o.optString("admin1"), ctry = o.optString("country_code");
                        if (!reg.isEmpty()) sb.append(", ").append(reg);
                        if (!ctry.isEmpty()) sb.append(", ").append(ctry);
                        final String label = sb.toString();
                        sheet.add(label, Icon.SEARCH, () -> {
                            prefs.edit().putLong("wx_lat", Double.doubleToLongBits(o.optDouble("latitude")))
                                    .putLong("wx_lon", Double.doubleToLongBits(o.optDouble("longitude")))
                                    .putString("wx_city", o.optString("name")).putBoolean("weather", true).apply();
                            loadWeather();
                            Toast.makeText(this, t(R.string.wx_set, label), Toast.LENGTH_SHORT).show();
                        });
                    }
                    sheet.show();
                });
            } catch (Throwable t) {
                U.MAIN.post(() -> Toast.makeText(this, t(R.string.search_failed), Toast.LENGTH_LONG).show());
            }
        });
    }

    private boolean ambientActivityOn() {
        return getPackageManager().getComponentEnabledSetting(new android.content.ComponentName(this, AmbientActivity.class))
                != PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
    }

    private void openDreamSettings() {
        String[] tries = {"android.settings.DREAM_SETTINGS", "android.settings.DISPLAY_SETTINGS", Settings.ACTION_SETTINGS};
        for (String a : tries) {
            try { closeMenu(); startActivity(new Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return; } catch (Throwable ignored) {}
        }
        Toast.makeText(this, t(R.string.dream_hint), Toast.LENGTH_LONG).show();
    }

    private TextView menuLabel(String t) {
        TextView v = V.dim(V.caps(this, t, 8, V.TEXT), 0.55f);
        v.setLetterSpacing(0.12f);
        v.setPadding(0, 0, 0, V.dp(6));
        return v;
    }

    private LinearLayout menuButton(int icon, String title, String sub, Runnable r) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(V.dp(9), 0, V.dp(12), 0);
        row.setFocusable(true);
        row.setFocusableInTouchMode(true);
        row.setBackground(V.shape(V.MENU_ROW, 14, V.LINE));
        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(V.shape(0x22FFFFFF, 9, 0));
        Icon ic = new Icon(this, icon);
        tile.addView(ic, new FrameLayout.LayoutParams(V.dp(15), V.dp(15), Gravity.CENTER));
        row.addView(tile, new LinearLayout.LayoutParams(V.dp(28), V.dp(28)));
        LinearLayout tx = U.col(this);
        TextView tt = V.text(this, title, 12, 700, V.TEXT);
        V.ellipsize(tt);
        tx.addView(tt);
        if (sub != null) {
            TextView st = V.dim(V.text(this, sub, 9, 500, V.TEXT), 0.6f);
            V.ellipsize(st);
            tx.addView(st);
        }
        row.addView(tx, lp(U.WRAP, U.WRAP, 10, 0, 0, 0));
        V.tint(row, V.TEXT);
        // same focus look as Home: accent glow, or the solid fill when "Focus style" is set to Fill
        row.setOnFocusChangeListener((v, has) -> V.stylePill(row, has, 14,
                () -> tile.setBackground(V.shape(has && !V.glowFocus ? 0x22000000 : 0x22FFFFFF, 9, 0)), V.MENU_ROW));
        row.setOnClickListener(v -> r.run());
        return row;
    }

    /** Navigation sounds on/off. Plays its own up/down chime, so the automatic select pop is skipped. */
    private View soundToggle() {
        final LinearLayout row = menuButton(Icon.SPEAKER, t(R.string.nav_sounds), null, () -> {});
        row.setTag(Sfx.QUIET);
        final TextView state = V.text(this, "", 10, 800, V.TEXT);
        final Runnable paint = () -> state.setText(t(Sfx.isEnabled() ? R.string.on_caps : R.string.off_caps));
        paint.run();
        View sp = new View(this);
        row.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));
        row.addView(state);
        V.tint(row, V.TEXT);
        row.setOnClickListener(v -> {
            boolean on = !Sfx.isEnabled();
            if (on) { Sfx.setEnabled(this, true); Sfx.on(); }
            else { Sfx.off(); Sfx.setEnabled(this, false); }
            paint.run();
            if (volumeRow != null) volumeRow.setAlpha(on ? 1f : 0.45f);
        });
        return row;
    }

    /** Volume as 8 rising bars: Left/Right change it by one step and play a tick at the new level. */
    private LinearLayout buildVolumeRow() {
        final LinearLayout row = menuButton(Icon.SPEAKER, t(R.string.volume), null, () -> Sfx.preview());
        row.setTag(Sfx.QUIET);
        View sp = new View(this);
        row.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));
        final LinearLayout bars = U.row(this);
        bars.setGravity(Gravity.CENTER_VERTICAL);
        final View[] seg = new View[Sfx.LEVELS];
        for (int i = 0; i < Sfx.LEVELS; i++) {
            View b = new View(this);
            seg[i] = b;
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(V.dp(5), V.dp(6 + i * 2));
            bp.leftMargin = i == 0 ? 0 : V.dp(3);
            bars.addView(b, bp);
        }
        row.addView(bars);
        final Runnable paint = () -> {
            int base = row.hasFocus() ? (V.glowFocus ? V.accent() : V.INK) : V.TEXT;
            for (int i = 0; i < seg.length; i++) seg[i].setBackground(V.shape(i < Sfx.level() ? base : U.alpha(base, 0.25f), 2, 0));
        };
        paint.run();
        final View.OnFocusChangeListener baseFocus = row.getOnFocusChangeListener();
        row.setOnFocusChangeListener((v, has) -> { if (baseFocus != null) baseFocus.onFocusChange(v, has); paint.run(); });
        row.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            int d = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
            if (d == 0) return false;
            int n = Math.max(1, Math.min(Sfx.LEVELS, Sfx.level() + d));
            if (n != Sfx.level()) { Sfx.setLevel(this, n); paint.run(); Sfx.preview(); }
            return true;
        });
        return row;
    }

    // ------------------------------------------------------------ Continue watching sources (Features)

    private String cwSrcSub() {
        return CwSources.othersOn(this) == 0 ? t(R.string.cws_nuvio_only) : t(R.string.cws_sub_mix, CwSources.othersOn(this));
    }

    private void cwSourcesChanged() {
        cwSig = "";
        fillContinue();
    }

    private void addCwSourceRows(LinearLayout into) {
        View apps = valueRow(Icon.APPS, t(R.string.cws_apps), () -> {
            int on = 0;
            for (CwSources.Entry e : CwSources.list(this)) if (e.on) on++;
            return t(R.string.cws_apps_on, on);
        }, () -> CwAppsDialog.show(this, () -> { cwSourcesChanged(); refreshMenuValues(); }));
        menuKeyed.put("cwapps", apps);
        into.addView(apps, lp(U.MATCH, V.dp(48), 0, 0, 0, 0));
    }

    // ------------------------------------------------------------ Streaming row (Features)

    private String svcRowSub() {
        return svcRowLabel() + " \u00b7 " + t(R.string.svc_art) + " " + t(prefs.getBoolean(P_SVC_ART, true) ? R.string.on_caps : R.string.off_caps);
    }

    private void addSvcRowRows(LinearLayout into) {
        View svc = valueRow(Icon.EYE, t(R.string.svc_contents), this::svcRowLabel, () -> { menuFocusKey = "svc"; pickSvcRow(); });
        menuKeyed.put("svc", svc);
        into.addView(svc, lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
        // Off: the streaming row leaves the backdrop alone, so Continue watching's picture stays up
        into.addView(toggleButton(Icon.EYE, t(R.string.svc_art), t(R.string.svc_art_sub), P_SVC_ART, true),
                lp(U.MATCH, V.dp(48), 0, 0, 0, 0));
    }

    private View toggleButton(int icon, String title, String key, boolean def) {
        return toggleButton(icon, title, null, key, def);
    }

    private View toggleButton(int icon, String title, String sub, String key, boolean def) {
        final LinearLayout row = menuButton(icon, title, sub, () -> {});
        final TextView state = V.text(this, "", 10, 800, V.TEXT);
        final Runnable paint = () -> state.setText(t(prefs.getBoolean(key, def) ? R.string.on_caps : R.string.off_caps));
        paint.run();
        trail(row, state, U.WRAP, U.WRAP);
        row.setOnClickListener(v -> {
            if ("svc_off".equals(key)) reopenMenu = true; // the row appears or disappears: rebuild Home and reopen the menu
            prefs.edit().putBoolean(key, !prefs.getBoolean(key, def)).apply();
            paint.run();
            if ("weather".equals(key)) loadWeather();
            if (NuvioProfiles.P_BADGES.equals(key)) NuvioProfiles.sendBadgeDefault(this);
            if (P_CW_ANIM.equals(key)) syncCwTitles();
        });
        return row;
    }

    private String[] styleNames() { return new String[] {t(R.string.style_pills), t(R.string.style_circles), t(R.string.style_cards)}; }

    private int cwStyle() {
        int d = prefs.getBoolean("cw_rings", true) ? 1 : 0;
        return Math.max(0, Math.min(2, prefs.getInt("cw_style", d)));
    }

    private String[] cwTitleNames() { return new String[] {t(R.string.cwt_text), t(R.string.cwt_white), t(R.string.cwt_color)}; }

    /** Continue watching titles: 0 text, 1 white logo (default), 2 colour logo. */
    private int cwTitles() { return Math.max(0, Math.min(2, prefs.getInt("cw_titles", 1))); }

    String cwSub() {
        java.util.Locale loc = getResources().getConfiguration().locale;
        String a = styleNames()[cwStyle()].toLowerCase(loc), b = cwTitleNames()[cwTitles()].toLowerCase(loc);
        return a.substring(0, 1).toUpperCase(loc) + a.substring(1) + " \u00b7 " + b.substring(0, 1).toUpperCase(loc) + b.substring(1);
    }

    /** Continue watching section rows. Style: Pills, Circles (progress rings) or Cards (posters). Titles: text or logo. */
    private void addCwRows(LinearLayout into) {
        into.addView(cycleRow(Icon.BEACON, t(R.string.cwt_style), styleNames(), this::cwStyle, i -> {
            prefs.edit().putInt("cw_style", i).apply();
            cwSig = "";
            fillContinue();
        }, false), lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
        into.addView(cycleRow(Icon.EYE, t(R.string.cwt_titles), cwTitleNames(), this::cwTitles, i -> {
            prefs.edit().putInt("cw_titles", i).apply();
            cwSig = "";
            fillContinue();
        }, false), lp(U.MATCH, V.dp(48), 0, 0, 0, 8));
        into.addView(toggleButton(Icon.PLAY, t(R.string.cw_anim), t(R.string.cw_anim_sub), P_CW_ANIM, false),
                lp(U.MATCH, V.dp(48), 0, 0, 0, 0));
    }

    /** Pill and button surface: frosted glass, smoke or slate (the last two have no borders). Left/Right change it. */
    private View surfaceToggle() {
        return cycleRow(Icon.BEACON, t(R.string.surface), new String[] {t(R.string.surf_glass), t(R.string.surf_smoke), t(R.string.surf_slate)},
                () -> prefs.getInt("surface", 0),
                i -> prefs.edit().putInt("surface", i).apply(), true);
    }

    /** Dock style: Pills (name beside each icon), Circles (a dock of round icons, name above the selected one) or Cards (banners). */
    private View appStyleToggle() {
        return cycleRow(Icon.APPS, t(R.string.dock_style), styleNames(),
                () -> prefs.getInt("app_style", Setup.DOCK_DEFAULT),
                i -> prefs.edit().putInt("app_style", i).apply(), true);
    }

    private int menuRestoreIdx = -1;

    /**
     * A menu row with a few choices: Left/Right step through them (Select steps forward too), with small arrows
     * on either side of the value. If changing it rebuilds Home, the menu reopens with this row still selected.
     */
    private LinearLayout cycleRow(int icon, String title, final String[] labels, final java.util.function.IntSupplier cur,
                                  final java.util.function.IntConsumer set, final boolean rebuilds) {
        final LinearLayout row = menuButton(icon, title, null, () -> {});
        View sp = new View(this);
        row.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));
        row.addView(new Icon(this, Icon.LEFT), new LinearLayout.LayoutParams(V.dp(10), V.dp(10)));
        final TextView state = V.text(this, labels[cur.getAsInt()], 10, 800, V.TEXT);
        state.setGravity(Gravity.CENTER);
        row.addView(state, lp(U.WRAP, U.WRAP, 6, 0, 6, 0));
        row.addView(new Icon(this, Icon.RIGHT), new LinearLayout.LayoutParams(V.dp(10), V.dp(10)));
        V.tint(row, V.TEXT);
        final java.util.function.IntConsumer move = dir -> {
            int n = (cur.getAsInt() + dir + labels.length) % labels.length;
            if (rebuilds && menuPanel != null) menuRestoreIdx = menuPanel.indexOfChild(row);
            if (rebuilds) reopenMenu = true;
            set.accept(n);
            state.setText(labels[n]);
            Sfx.select();
        };
        row.setOnClickListener(v -> move.accept(1));
        row.setOnKeyListener((v, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) { move.accept(-1); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { move.accept(1); return true; }
            return false;
        });
        menuRefreshers.add(() -> state.setText(labels[cur.getAsInt()]));
        return row;
    }

    /**
     * Picture-first Continue watching tile, with the title (text or the title's logo, per Titles) in the lower left and
     * progress along the bottom. One and a half times the size when the Streaming row is off and there is room for it.
     */
    private View cwCard(final Nuvio.Item it, final int idx, final boolean big) {
        final float k = big ? 1.5f : 1f;   // 1.5x (186x99) when the Streaming row is off
        final int w = V.dp(124 * k), h = V.dp(66 * k);
        final FrameLayout t = new FrameLayout(this);
        t.setFocusable(true);
        t.setFocusableInTouchMode(true);
        t.setBackground(V.shape(0x1AFFFFFF, 12, 0));
        V.round(t, 12);
        t.setLayoutParams(new LinearLayout.LayoutParams(w, h));
        ImageView iv = V.image(this, ImageView.ScaleType.CENTER_CROP);
        t.addView(iv, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        Img.load(this, Img.sized(it.cardArt(), "w500"), w, b -> { if (b != null) iv.setImageBitmap(b); });
        t.addView(Ui.gradient(this, GradientDrawable.Orientation.TOP_BOTTOM, 0x00000000, 0xD0000000), new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        final int titles = cwTitles();
        long left = it.durationMs > 0 ? Math.max(0, it.durationMs - it.positionMs) : 0;
        String sub;
        if (titles > 0) {
            // Logos: like Pills and Circles, just "S2 E3" for episodes, else the time left.
            if (!TextUtils.isEmpty(it.episode)) {
                java.util.regex.Matcher m = EP_NUM.matcher(it.episode);
                sub = m.find() ? m.group() : it.episode;
            } else sub = remainingLine(it);
        } else {
            sub = !TextUtils.isEmpty(it.episode) ? it.episode : remainingLine(it);
            if (left > 0) sub = (!TextUtils.isEmpty(it.episode) ? it.episode + "  \u00b7  " : "") + t(R.string.time_left, Nuvio.duration(this, left));
        }
        LinearLayout tx = U.col(this);
        tx.setGravity(Gravity.BOTTOM | Gravity.START);
        TextView title = V.text(this, it.title, 9.5f * k, 700, 0xFFFFFFFF);
        V.ellipsize(title);
        title.setTag(CW_TITLE);
        tx.addView(title, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        final ImageView logo = new ImageView(this);
        logo.setScaleType(ImageView.ScaleType.FIT_START);
        logo.setVisibility(View.GONE);
        if (titles == 1) logo.setColorFilter(0xFFFFFFFF, android.graphics.PorterDuff.Mode.SRC_IN);
        logo.setTag(CW_TITLE);
        final int logoW = Math.round(w * 0.62f), logoH = V.dp(17 * k);
        tx.addView(logo, new LinearLayout.LayoutParams(logoW, logoH));
        TextView st = V.text(this, sub == null ? t(R.string.movie) : sub, (titles > 0 ? 7.5f : 8) * k, titles > 0 ? 400 : 500, 0xDDFFFFFF);
        V.ellipsize(st);
        st.setTag(CW_TITLE);   // the line above the heading carries it while the backdrop shows this title
        tx.addView(st, lp(U.MATCH, U.WRAP, 0, 2 * k, 0, 0));
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(U.MATCH, U.MATCH);
        tlp.setMargins(V.dp(8 * k), V.dp(4 * k), V.dp(8 * k), V.dp(11 * k));
        t.addView(tx, tlp);
        if (titles > 0) cwLogo(it, logoW, titles == 1, c -> {
            // Fit the logo in its box, keeping its shape; the title text stays until (and unless) a logo turns up.
            int lw = Math.min(logoW, Math.round(logoH * (c.getWidth() / (float) c.getHeight())));
            int lh = Math.round(lw * (c.getHeight() / (float) c.getWidth()));
            logo.setImageBitmap(c);
            logo.setLayoutParams(new LinearLayout.LayoutParams(lw, lh));
            logo.setVisibility(View.VISIBLE);
            logo.setAlpha(cwOnBackdrop(it) ? 0f : 1f);   // the logo can turn up after the backdrop showed it
            title.setVisibility(View.GONE);
        });
        if (it.progress() > 0) {
            FrameLayout bar = new FrameLayout(this);
            bar.setBackground(V.shape(0x59FFFFFF, 2, 0));
            View fill = new View(this);
            fill.setBackground(new V.AccentBar(2));
            fill.setPivotX(0);
            fill.setScaleX(it.progress());
            bar.addView(fill, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            FrameLayout.LayoutParams blp = U.flp(U.MATCH, V.dp(3 * k), Gravity.BOTTOM);
            blp.setMargins(V.dp(8 * k), 0, V.dp(8 * k), V.dp(5 * k));
            t.addView(bar, blp);
        }
        final View ring = new View(this);
        ring.setBackground(new V.Glow(12, 0f, 1));
        ring.setAlpha(0f);
        t.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        t.setContentDescription(it.title);
        t.setOnFocusChangeListener((v, has) -> {
            t.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f)
                    .setDuration(170).setInterpolator(new DecelerateInterpolator()).start();
            ring.animate().alpha(has ? 1f : 0f).setDuration(150).start();
            V.tileGlow(t, has, 12, 1.06f);
            if (has) {
                cwCount.setText(cwItems.size() > 1 ? t(R.string.x_of_y, idx + 1, cwItems.size()) : "");
                showItem(it, "");
            }
        });
        t.setOnClickListener(v -> Nuvio.open(this, it));
        t.setOnLongClickListener(v -> cwMenu(it));
        return t;
    }

    /** Focus look on the home screen: accent glow (new) or the original solid fill. Left/Right change it. */
    private View focusStyleToggle() {
        return cycleRow(Icon.BEACON, t(R.string.focus_style), new String[] {t(R.string.focus_glow), t(R.string.focus_fill)},
                () -> prefs.getBoolean("focus_glow", true) ? 0 : 1,
                i -> prefs.edit().putBoolean("focus_glow", i == 0).apply(), true);
    }

    /** Focused chip: accent glow like the rest of the menu, or the solid fill. */
    private void focusChip(TextView c) {
        if (V.glowFocus) {
            c.setBackground(V.glowShape(15, V.MENU_ROW));
            c.setTextColor(V.TEXT);
            V.glow(c, true);
        } else {
            c.setBackground(V.shape(V.TEXT, 15, 0));
            c.setTextColor(V.INK);
        }
    }

    private LinearLayout chipRow(String[] labels, int selected, java.util.function.IntConsumer onPick) {
        final LinearLayout row = U.row(this);
        final TextView[] chips = new TextView[labels.length];
        final int[] sel = {selected};
        final Runnable paint = () -> {
            for (int i = 0; i < chips.length; i++) {
                boolean on = i == sel[0];
                if (!chips[i].hasFocus()) {
                    chips[i].setBackground(on ? V.shape(U.alpha(V.accent(), 0.28f), 15, V.accent()) : V.shape(V.MENU_ROW, 15, V.LINE));
                    chips[i].setTextColor(V.TEXT);
                }
            }
        };
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            final TextView c = V.text(this, labels[i], 10, 700, V.TEXT);
            c.setGravity(Gravity.CENTER);
            c.setFocusable(true);
            c.setFocusableInTouchMode(true);
            chips[i] = c;
            c.setOnFocusChangeListener((v, has) -> {
                if (has) focusChip(c); else paint.run();
            });
            c.setOnClickListener(v -> { sel[0] = idx; onPick.accept(idx); paint.run(); focusChip(c); });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, U.MATCH, 1f);
            p.rightMargin = i < labels.length - 1 ? V.dp(5) : 0;
            row.addView(c, p);
        }
        paint.run();
        return row;
    }

    private LinearLayout themeRow() {
        final LinearLayout row = U.row(this);
        themeDots.clear();
        String cur = prefs.getString("theme", "ember");
        for (final String[] t : V.THEMES) {
            final boolean on = t[0].equals(cur);
            final int acc = Color.parseColor(t[3]);
            final View b = new View(this);
            b.setFocusable(true);
            b.setFocusableInTouchMode(true);
            b.setContentDescription(t[1]);
            final android.graphics.drawable.GradientDrawable idle = new android.graphics.drawable.GradientDrawable();
            idle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            idle.setColor(acc);
            idle.setStroke(V.dp(on ? 2.5f : 1), on ? V.TEXT : 0x55FFFFFF);
            b.setBackground(idle);
            b.setOnFocusChangeListener((v, has) -> {
                b.animate().scaleX(has ? 1.25f : 1f).scaleY(has ? 1.25f : 1f).setDuration(140).start();
                android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
                g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
                g.setColor(acc);
                g.setStroke(V.dp(has ? 3 : on ? 2.5f : 1), has || on ? V.TEXT : 0x55FFFFFF);
                b.setBackground(g);
            });
            b.setOnClickListener(v -> { menuFocusDot = true; prefs.edit().putString("theme", t[0]).apply(); });
            themeDots.add(b);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(V.dp(24), V.dp(24));
            p.rightMargin = V.dp(9);
            row.addView(b, p);
        }
        return row;
    }

    // ------------------------------------------------------------------ theme colors

    private final List<View> themeDots = new ArrayList<>();
    private View themeOption, themeDotRow, themeWrap;
    private boolean menuFocusDot, themeOpen;
    private android.animation.ValueAnimator themeAnim;
    private static final String[] THEME_MODES = {"nuvio", "artwork", "choose"};
    private static final float PEEK_DP = 12, OPEN_DP = 30; // how far the option sits below the colour circles

    private View selectedThemeDot() {
        String cur = prefs.getString("theme", "ember");
        for (int i = 0; i < V.THEMES.length && i < themeDots.size(); i++) if (V.THEMES[i][0].equals(cur)) return themeDots.get(i);
        return themeDots.isEmpty() ? themeOption : themeDots.get(0);
    }

    private void setDotsFocusable(boolean on) {
        for (View d : themeDots) { d.setFocusable(on); d.setFocusableInTouchMode(on); }
    }

    /**
     * "Theme colors": Follow Nuvio / From artwork / Choose. The colour circles sit half hidden behind the option
     * (peeking over its top edge) and slide out when Choose is picked, with the selection moving up to the chosen colour.
     */
    private View buildThemeColors() {
        final FrameLayout box = new FrameLayout(this);
        box.setClipChildren(false);
        box.setClipToPadding(false);
        final LinearLayout dots = themeRow();
        themeDotRow = dots;
        FrameLayout.LayoutParams dp = new FrameLayout.LayoutParams(U.WRAP, V.dp(24));
        dp.leftMargin = V.dp(16);
        box.addView(dots, dp);
        themeOption = cycleRow(Icon.EYE, t(R.string.theme_colors), new String[] {t(R.string.theme_nuvio), t(R.string.theme_art), t(R.string.theme_choose)}, () -> {
            String m = V.themeMode(this);
            for (int i = 0; i < THEME_MODES.length; i++) if (THEME_MODES[i].equals(m)) return i;
            return 1;
        }, i -> {
            prefs.edit().putString("theme_mode", THEME_MODES[i]).apply();
            setThemeOpen(i == 2, true);
        }, false);
        // A solid panel-coloured cover sits under the option so nothing of the circles shows through it.
        final FrameLayout wrap = new FrameLayout(this);
        themeWrap = wrap;
        View cover = new View(this);
        cover.setBackgroundColor(V.MENU_PANEL);
        wrap.addView(cover, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        wrap.addView(themeOption, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        FrameLayout.LayoutParams op = new FrameLayout.LayoutParams(U.MATCH, V.dp(48));
        box.addView(wrap, op); // added last, so it covers the lower half of the circles
        themeOpen = "choose".equals(V.themeMode(this));
        op.topMargin = V.dp(themeOpen ? OPEN_DP : PEEK_DP);
        setDotsFocusable(themeOpen);
        return box;
    }

    private void setThemeOpen(final boolean open, boolean animate) {
        if (themeWrap == null || open == themeOpen && animate) return;
        themeOpen = open;
        if (themeAnim != null) themeAnim.cancel();
        final FrameLayout.LayoutParams op = (FrameLayout.LayoutParams) themeWrap.getLayoutParams();
        final int from = op.topMargin, to = V.dp(open ? OPEN_DP : PEEK_DP);
        if (open) setDotsFocusable(true);
        final Runnable done = () -> {
            op.topMargin = to;
            themeWrap.setLayoutParams(op);
            if (!open) setDotsFocusable(false);
            refitMenuKeeping(themeOption);
            if (open) { View d = selectedThemeDot(); if (d != null) d.requestFocus(); } // selection moves up to the chosen colour
        };
        if (!animate) { done.run(); return; }
        themeAnim = android.animation.ValueAnimator.ofFloat(0f, 1f);
        themeAnim.setDuration(240);
        themeAnim.setInterpolator(new android.view.animation.DecelerateInterpolator());
        themeAnim.addUpdateListener(a -> {
            op.topMargin = Math.round(from + (to - from) * (Float) a.getAnimatedValue());
            themeWrap.setLayoutParams(op);
        });
        themeAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            private boolean cancelled;
            @Override public void onAnimationCancel(android.animation.Animator an) { cancelled = true; }
            @Override public void onAnimationEnd(android.animation.Animator an) { if (!cancelled) done.run(); }
        });
        themeAnim.start();
    }

    /** The theme-colours source changed: refresh the accent without rebuilding Home (so the menu animation can play). */
    private void applyThemeMode() {
        final int before = V.accent();
        if (V.artAccent == null) V.artAccent = before; // keep showing the old colour until the fade below starts (loadTheme changes the base colour)
        V.loadTheme(this);
        if ("nuvio".equals(V.themeMode(this))) refreshProfiles(); // read the active profile's colour now, in case none is remembered yet
        if (shade != null && !V.artTint(this)) setAccent(null); // fades to the Nuvio profile's colour or the chosen theme
    }

    /** A new theme was picked: swap colours in place in one frame (no rebuild of Home, so nothing flickers). */
    private void applyThemeInstant() {
        if (accentFade != null) accentFade.cancel();
        V.artAccent = null;
        V.loadTheme(this);
        if (root.getBackground() != null) root.setBackgroundColor(V.BG);
        if (shade != null) shade.set(V.BG, null);
        if (heroLabel != null) heroLabel.setTextColor(V.accent());
        paintCwHead(V.accent());
        redrawAll(root);
        if (menuOpen && menuHost != null) { // rebuild the open menu in the new colours, swapping it in the same frame
            ui.removeView(menuHost);
            menuOpen = false;
            menuHost = null; menuPanel = null; menuScroll = null; menuFirst = null;
            menuFocusDot = true;
            showMenu(true);
        }
    }

    private View scrim, topBar;

    // ------------------------------------------------------------------ memory panel

    private LinearLayout memPanel;
    private final Runnable openMem = this::showMem;

    private void showMem() {
        if (memPanel == null) {
            memPanel = U.col(this);
            memPanel.setPadding(V.dp(16), V.dp(16), V.dp(16), V.dp(16));
            memPanel.setBackground(V.shape(U.alpha(U.mix(V.BG, 0xFFFFFFFF, 0.16f), 0.98f), 20, 0x40FFFFFF));
            FrameLayout.LayoutParams lp = U.flp(V.dp(330), U.WRAP, Gravity.TOP | Gravity.END);
            lp.topMargin = V.dp(26 + (EDGE - 48) / 2 + 34 + 8);
            lp.rightMargin = V.dp(EDGE + 3 * 39);
            if (scrim == null) {
                scrim = new View(this);
                scrim.setBackgroundColor(0x8C000000);
                scrim.setAlpha(0f);
                ui.addView(scrim, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            }
            ui.addView(memPanel, lp);
            memPanel.setAlpha(0f);
        }
        scrim.bringToFront();
        topBar.bringToFront();
        memPanel.bringToFront();
        fillMem(MemStats.cached(), null);
        scrim.animate().cancel();
        scrim.animate().alpha(1f).setDuration(200).start();
        memPanel.animate().cancel();
        memPanel.setTranslationY(-V.dpf(12));
        memPanel.animate().alpha(1f).translationY(0).setDuration(200).withLayer().start();
        memLoading = true;
        U.IO.execute(() -> {
            final MemStats.Stats st = MemStats.load(getApplicationContext(), false);
            U.MAIN.post(() -> { memLoading = false; if (memPanel != null && memPanel.getAlpha() > 0) fillMem(st, null); });
        });
        U.MAIN.postDelayed(() -> {
            if (memLoading && "waiting".equals(AdbLocal.state) && memPanel != null && memPanel.getAlpha() > 0) {
                MemStats.Stats w = new MemStats.Stats();
                w.noPermission = true;
                MemStats.Stats c = MemStats.cached();
                if (c != null) { w.totalKb = c.totalKb; w.availKb = c.availKb; }
                fillMem(c == null ? null : w, null);
                if (c == null) fillMem(w, null);
            }
        }, 1500);
    }

    private void hideMem() {
        if (scrim != null) { scrim.animate().cancel(); scrim.animate().alpha(0f).setDuration(120).start(); }
        if (memPanel != null) memPanel.animate().alpha(0f).translationY(-V.dpf(12)).setDuration(120).withLayer().start();
    }

    private boolean freeing, memLoading;

    private void freeUpMemory() {
        if (freeing) return;
        freeing = true;
        if (memPanel != null) fillMem(MemStats.cached(), t(R.string.closing_bg));
        U.IO.execute(() -> {
            final long freed = MemStats.freeUp(getApplicationContext());
            final MemStats.Stats st = MemStats.cached();
            U.MAIN.post(() -> {
                freeing = false;
                updateMemory();
                if (memPanel != null && memPanel.getAlpha() > 0) fillMem(st, freed > 1024 ? t(R.string.freed, MemStats.mb(freed)) : t(R.string.nothing_free));
            });
        });
    }

    private void fillMem(MemStats.Stats st, String note) {
        memPanel.removeAllViews();
        LinearLayout head = U.row(this);
        LinearLayout ht = U.col(this);
        ht.addView(V.text(this, t(R.string.memory), 13, 800, V.TEXT));
        String sub = st == null ? t(R.string.checking) : t(R.string.mem_free_of, MemStats.mb(st.availKb), MemStats.mb(st.totalKb));
        ht.addView(V.dim(V.text(this, sub, 9, 500, V.TEXT), 0.7f), lp(U.WRAP, U.WRAP, 0, 2, 0, 0));
        head.addView(ht, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
        memPanel.addView(head);
        if (st != null) {
            FrameLayout track = new FrameLayout(this);
            track.setBackground(V.shape(0x33FFFFFF, 3, 0));
            View fill = new View(this);
            float used = 1f - st.availKb / (float) Math.max(1, st.totalKb);
            fill.setBackground(V.shape(used > 0.85f ? 0xFFFF6B5C : V.accent(), 3, 0));
            track.addView(fill, new FrameLayout.LayoutParams(Math.round(V.dp(298) * used), U.MATCH));
            memPanel.addView(track, lp(U.MATCH, V.dp(5), 0, 10, 0, 0));
        }
        if (st != null && st.noPermission) {
            String msg;
            if ("waiting".equals(AdbLocal.state)) msg = t(R.string.mem_waiting);
            else if ("denied".equals(AdbLocal.state)) msg = t(R.string.mem_denied);
            else msg = t(R.string.mem_off);
            memPanel.addView(V.dim(V.text(this, msg, 10, 500, V.TEXT), 0.8f), lp(U.MATCH, U.WRAP, 0, 12, 0, 0));
        } else if (st != null) {
            memPanel.addView(V.dim(V.caps(this, t(R.string.using_most), 8, V.TEXT), 0.6f), lp(U.WRAP, U.WRAP, 0, 14, 0, 6));
            long max = st.apps.isEmpty() ? 1 : st.apps.get(0).kb;
            int shown = 0;
            for (MemStats.App a : st.apps) {
                if (shown >= 7) break;
                shown++;
                LinearLayout r = U.row(this);
                TextView n = V.text(this, a.label + (a.self ? t(R.string.this_home) : ""), 10, 600, V.TEXT);
                V.ellipsize(n);
                r.addView(n, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
                FrameLayout bar = new FrameLayout(this);
                View f = new View(this);
                f.setBackground(V.shape(a.system ? 0x59FFFFFF : V.accent(), 2, 0));
                bar.addView(f, new FrameLayout.LayoutParams(Math.max(V.dp(2), Math.round(V.dp(60) * a.kb / (float) max)), U.MATCH));
                r.addView(bar, lp(V.dp(60), V.dp(4), 8, 0, 8, 0));
                TextView mbv = V.dim(V.text(this, MemStats.mb(a.kb), 10, 500, V.TEXT), 0.75f);
                mbv.setGravity(Gravity.END);
                r.addView(mbv, new LinearLayout.LayoutParams(V.dp(52), U.WRAP));
                memPanel.addView(r, lp(U.MATCH, U.WRAP, 0, 3, 0, 3));
            }
        }
        String foot = note != null ? note : t(R.string.mem_foot);
        memPanel.addView(V.dim(V.text(this, foot, 8.5f, 500, V.TEXT), note != null ? 0.9f : 0.5f), lp(U.WRAP, U.WRAP, 0, 12, 0, 0));
    }

    private void updateMemory() {
        if (memText == null) return;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            float used = 1f - mi.availMem / (float) mi.totalMem;
            memFill.setScaleX(Math.max(0.02f, Math.min(1f, used)));
            memFill.setBackground(V.shape(used > 0.85f ? 0xFFFF6B5C : V.accent(), 2, 0));
            String free = mi.availMem >= 1L << 30
                    ? String.format(java.util.Locale.US, "%.1f GB", mi.availMem / (float) (1L << 30))
                    : (mi.availMem >> 20) + " MB";
            memText.setText(t(R.string.x_free, free));
        } catch (Throwable ignored) {}
    }

    private View roundButton(int icon, String label, View.OnClickListener l) {
        View b = V.iconButton(this, new Icon(this, icon), label);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams lp(int w, int h, float l, float t, float r, float b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(V.dp(l), V.dp(t), V.dp(r), V.dp(b));
        return p;
    }

    // ------------------------------------------------------------------ hero

    /** Soft dark shadow under text that sits on the hero art, so it reads on bright pictures (Dec 13 2026). */
    private static void heroShadow(TextView t) {
        if (!Shade.TEXT_SHADOWS) return;
        t.setShadowLayer(V.dpf(4), 0, V.dpf(1), 0xA0000000);
    }

    private void buildHero(LinearLayout col) {
        hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        // Fading a view group normally draws it into a temporary image cut to its own box, which cropped the
        // title artwork where it overhangs the box (the top or bottom slice appeared only when the fade ended).
        // Fading each child directly keeps the overhang visible all the way through.
        hero.forceHasOverlappingRendering(false);
        hero.setPadding(V.dp(EDGE), 0, V.dp(EDGE), 0);
        heroLabel = V.caps(this, "", 10, V.accent());
        heroShadow(heroLabel);
        hero.addView(heroLabel);
        heroLogo = new HeroLogo(this);
        heroLogo.setScaleType(ImageView.ScaleType.FIT_START);
        heroLogo.setAdjustViewBounds(true);
        heroLogo.setMaxHeight(V.dp(78));
        heroLogo.setMaxWidth(V.dp(420));
        heroLogo.setVisibility(View.GONE);
        cwArtKey = null;
        hero.addView(heroLogo, lp(U.WRAP, U.WRAP, 0, 8, 0, 0));
        heroTitle = V.text(this, "", 44, 800, V.TEXT);
        heroTitle.setLetterSpacing(-0.03f);
        heroShadow(heroTitle);
        heroTitle.setMaxLines(1);
        heroTitle.setEllipsize(TextUtils.TruncateAt.END);
        // one row: long titles shrink to fit instead of wrapping or being cut off
        heroTitle.setAutoSizeTextTypeUniformWithConfiguration(18, 44, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        hero.addView(heroTitle, lp(V.dp(600), U.WRAP, 0, 6, 0, 0));
        heroLine = V.text(this, "", 14, 400, U.alpha(V.TEXT, 0.85f));
        heroShadow(heroLine);
        V.ellipsize(heroLine);
        heroLine.setMaxWidth(V.dp(560));
        hero.addView(heroLine, lp(U.WRAP, U.WRAP, 0, 8, 0, 0));
        heroProgRow = U.row(this);
        FrameLayout track = new FrameLayout(this);
        track.setBackground(V.shape(0x40FFFFFF, 2, 0));
        heroProgFill = new View(this);
        heroProgFill.setBackground(new V.AccentBar(2));
        heroProgFill.setPivotX(0);
        track.addView(heroProgFill, new FrameLayout.LayoutParams(V.dp(120), U.MATCH));
        heroProgRow.addView(track, new LinearLayout.LayoutParams(V.dp(120), V.dp(2.5f)));
        heroRemaining = V.text(this, "", 11, 400, U.alpha(V.TEXT, 0.8f));
        heroShadow(heroRemaining);
        heroProgRow.addView(heroRemaining, lp(U.WRAP, U.WRAP, 9, 0, 0, 0));
        hero.addView(heroProgRow, lp(U.WRAP, U.WRAP, 0, 10, 0, 0));
        col.addView(hero, new LinearLayout.LayoutParams(U.MATCH, V.dp(150)));
        hero.setGravity(Gravity.BOTTOM);
        hero.setClipChildren(false);
        hero.setClipToPadding(false);
    }

    /** Hero text glides in: old fades out quickly, new fades in and rises 12 dp. */
    private Runnable pendingHero;

    private void setHero(final Object key, final String label, final String title, final String logoUrl, final String line,
                         final float progress, final String remaining, final String art) {
        if (key != null && key.equals(heroKey)) { if (pendingHero != null) U.MAIN.removeCallbacks(pendingHero); return; }
        if (pendingHero != null) U.MAIN.removeCallbacks(pendingHero);
        pendingHero = () -> setHeroNow(key, label, title, logoUrl, line, progress, remaining, art);
        U.MAIN.postDelayed(pendingHero, heroKey == null && "greet".equals(key) ? 0 : 140);
    }

    private Object wantKey;
    private String wantLogo;
    private boolean heroSwapping;

    private Object cwArtKey;    // key of the Continue watching item whose title artwork is on the backdrop
    private Object cwHeroKey;   // key of the Continue watching item the hero is (about to be) showing
    private boolean heroCw;     // true while the hero shows a Continue watching item: bigger artwork, no extra lines

    /** Features > Streaming row art (personal). Off: streaming row tiles keep whatever backdrop is already up. */
    static final String P_SVC_ART = "svc_art";

    /** The backdrop a streaming row tile shows, or null (keep the current one) when Streaming row art is off. */
    private String svcArt(String art) { return prefs.getBoolean(P_SVC_ART, true) ? art : null; }

    private static final String LIVE_LOGO = "asset:live-tv-logo-v3.png";
    private static final String LIVE_BACKDROP = "asset:live-backdrop-v9.jpg";

    /** Streaming service logos (and Live TV), decoded once when the row is built so the hero never waits for them. */
    private final java.util.Map<String, Bitmap> svcLogos = new java.util.concurrent.ConcurrentHashMap<>();

    /** The box a streaming service's logo (and anything but Continue watching) is shown in, over the hero. */
    private static int svcLogoW() { return V.dp(420); }
    private static int svcLogoH() { return V.dp(78); }

    private void prefetchServiceLogos() {
        final java.util.List<String> urls = new java.util.ArrayList<>();
        urls.add(LIVE_LOGO);
        for (Streaming.Service sv : Streaming.visible(this)) if (!TextUtils.isEmpty(sv.logo)) urls.add(sv.logo);
        final Context ac = getApplicationContext();
        // and the colour of each backdrop, so the glow around the picture is ready when the tile is focused
        final java.util.List<String> arts = new java.util.ArrayList<>();
        if (artMode() && V.artTint(this) && prefs.getBoolean(P_SVC_ART, true)) {
            arts.add(LIVE_BACKDROP);
            for (Streaming.Service sv : Streaming.visible(this)) if (!TextUtils.isEmpty(sv.hero)) arts.add(sv.hero);
        }
        U.IO.execute(() -> {
            for (String u : urls) {
                if (lowMem) break;   // reduced memory mode: logos are loaded when they're shown, not kept ready
                if (svcLogos.containsKey(u)) continue;
                Bitmap b = Img.loadFitSync(ac, u, svcLogoW(), svcLogoH());   // at the size the hero shows it
                if (b != null) svcLogos.put(u, b);
            }
            for (final String a : arts) {
                Bitmap small = Img.loadSync(ac, a, 160);
                if (small == null) continue;
                final Integer c = ArtColor.extract(small);
                U.MAIN.post(() -> { if (!artColors.containsKey(a)) artColors.put(a, c); });
            }
        });
    }

    private void loadHeroLogo(final int token, final String url) {
        final boolean cw = heroCw;
        Bitmap pre = cw ? null : svcLogos.get(url);
        if (pre != null) { showHeroLogo(token, cw, pre); return; }
        // decoded at the size it is drawn: the box below for Continue watching, 420 x 78 dp for everything else
        int boxW = cw ? (int) Math.ceil(getResources().getDisplayMetrics().widthPixels * 0.36f) : svcLogoW();
        int boxH = cw ? V.dp(151) : svcLogoH();
        Img.loadFit(this, url, boxW, boxH, bm -> {
            if (token != heroToken) return;
            if (bm == null) { heroTitle.setVisibility(View.VISIBLE); return; }   // no artwork after all: fall back to the name
            showHeroLogo(token, cw, bm);
        });
    }

    private void showHeroLogo(final int token, final boolean cw, final Bitmap bm) {
        if (token != heroToken) return;
        ViewGroup.LayoutParams lpl = heroLogo.getLayoutParams();
        if (lpl instanceof LinearLayout.LayoutParams) ((LinearLayout.LayoutParams) lpl).topMargin = cw ? 0 : V.dp(8);
        if (cw) {
            // Fit into the box between the beacon menu and the Continue watching heading, kept in proportion.
            // Never wider than about 36% of the screen, measured from the left edge (10% smaller than before).
            float maxW = getResources().getDisplayMetrics().widthPixels * 0.36f;
            float maxH = V.dp(151);
            float k = Math.min(maxW / Math.max(1, bm.getWidth()), maxH / Math.max(1, bm.getHeight()));
            lpl.width = Math.round(bm.getWidth() * k);
            lpl.height = Math.round(bm.getHeight() * k);
            heroLogo.setMaxHeight(V.dp(151));
            heroLogo.setMaxWidth(Integer.MAX_VALUE);
        } else {
            // streaming services and everything else: the original size
            lpl.width = U.WRAP;
            lpl.height = U.WRAP;
            heroLogo.setMaxHeight(svcLogoH());
            heroLogo.setMaxWidth(svcLogoW());
        }
        heroLogo.setLayoutParams(lpl);
        heroLogo.setImageBitmap(bm);
        // Hidden until it has been sized and placed, then faded in whole (no part of it appearing late).
        heroLogo.animate().cancel();
        heroLogo.setAlpha(cw ? 0f : 1f);
        heroLogo.setVisibility(View.VISIBLE);
        heroTitle.setVisibility(View.GONE);
        cwArtKey = cw ? heroKey : null;
        syncCwTitles();
        centerHeroLogo(cw);
    }

    /**
     * Continue watching artwork is centred (by measurement) between the bottom of the beacon menu button and the top of
     * the "Continue watching" heading, whatever size the hero area ends up. Everything else stays where it was.
     */
    private void centerHeroLogo(final boolean cw) {
        heroLogo.setTranslationY(0);
        heroLogo.setScaleX(1f);
        heroLogo.setScaleY(1f);
        if (!cw || menuPill == null || cwBlock == null) { heroLogo.setAlpha(1f); return; }
        final android.view.ViewTreeObserver vto = heroLogo.getViewTreeObserver();
        vto.addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                android.view.ViewTreeObserver o = heroLogo.getViewTreeObserver();
                if (o.isAlive()) o.removeOnPreDrawListener(this);
                if (!heroCw || heroLogo.getHeight() <= 0) { heroLogo.setAlpha(1f); return true; }
                int[] a = new int[2], b = new int[2], c = new int[2];
                menuPill.getLocationInWindow(a);
                cwBlock.getLocationInWindow(b);
                heroLogo.getLocationInWindow(c);
                float top = a[1] + menuPill.getHeight();
                float bottom = b[1] - cwBlock.getTranslationY();
                // Shrink it (from its left edge) if it's taller than the gap, keeping space above and below.
                float room = (bottom - top) - 2 * V.dp(12);
                float k = room > 0 && heroLogo.getHeight() > room ? room / heroLogo.getHeight() : 1f;
                heroLogo.setPivotX(0);
                heroLogo.setPivotY(heroLogo.getHeight() / 2f);
                heroLogo.setScaleX(k);
                heroLogo.setScaleY(k);
                // where the logo sits now, ignoring the hero's slide-in and any shift already applied
                float centre = c[1] - hero.getTranslationY() - heroLogo.getTranslationY() + heroLogo.getHeight() / 2f;
                heroLogo.setTranslationY((top + bottom) / 2f - centre);
                getWindow().getDecorView().invalidate();   // the artwork can overhang the hero box: repaint all of it
                if (heroLogo.getAlpha() < 1f) heroLogo.animate().alpha(1f).setDuration(160).start();
                return true;
            }
        });
    }

    /** A logo found after the hero was already queued: shown now if the text has landed, else when it does. */
    private void applyHeroLogo(Object key, String url) {
        wantKey = key;
        wantLogo = url;
        if (key != null && key.equals(heroKey) && !heroSwapping) loadHeroLogo(heroToken, url);
    }

    private void setHeroNow(Object key, String label, String title, String logoUrl, String line,
                            float progress, String remaining, String art) {
        if (key != null && key.equals(heroKey)) return;
        heroKey = key;
        final int token = ++heroToken;
        heroSwapping = true;
        hero.animate().cancel();
        hero.animate().alpha(0f).setDuration(140).withEndAction(() -> {
            if (token != heroToken) return;
            heroCw = key != null && key.equals(cwHeroKey);
            ViewGroup.LayoutParams hlp = hero.getLayoutParams();
            int wantH = V.dp(heroCw ? 176 : 150);
            if (hlp.height != wantH) { hlp.height = wantH; hero.setLayoutParams(hlp); }
            hero.setGravity(heroCw ? Gravity.CENTER_VERTICAL : Gravity.BOTTOM); // Continue watching art sits centred between the menu and the heading
            heroLabel.setText(label);
            heroLabel.setVisibility(TextUtils.isEmpty(label) ? View.GONE : View.VISIBLE);
            heroLabel.setTextColor(V.accent());
            heroTitle.setText(title);
            final String logo = !TextUtils.isEmpty(logoUrl) ? logoUrl
                    : key != null && key.equals(wantKey) && wantLogo != null ? wantLogo : null;
            // When artwork is on its way the name stays hidden, so it never flashes up before the logo.
            heroTitle.setVisibility(logo == null ? View.VISIBLE : View.GONE);
            heroLogo.setVisibility(View.GONE);
            heroLogo.setImageDrawable(null);
            if (cwArtKey != null) { cwArtKey = null; syncCwTitles(); }
            heroLine.setText(line == null ? "" : line);
            U.gone(heroLine, TextUtils.isEmpty(line));
            heroProgRow.setVisibility(!heroCw && (progress > 0 || !TextUtils.isEmpty(remaining)) ? View.VISIBLE : View.GONE);
            heroProgFill.setScaleX(Math.max(0.01f, progress));
            heroProgFill.setVisibility(progress > 0 ? View.VISIBLE : View.INVISIBLE);
            ((View) heroProgFill.getParent()).setVisibility(progress > 0 ? View.VISIBLE : View.GONE);
            heroRemaining.setText(remaining == null ? "" : remaining);
            heroRemaining.setVisibility(View.VISIBLE);
            heroSwapping = false;
            // Logos already decoded are put in place before the fade, so they arrive with the rest.
            if (logo != null) loadHeroLogo(token, logo);
            // A quick fade in place (no slide up).
            hero.setTranslationY(0);
            hero.animate().alpha(ambient ? 0f : 1f).setStartDelay(0).setDuration(180)
                    .setInterpolator(new DecelerateInterpolator(1.2f)).start();
        }).start();
        if (!TextUtils.isEmpty(art)) {
            // Full-screen fades are the heaviest thing this GPU draws, so the backdrop only changes once
            // focus has rested; flicking along a row moves just the text. The colour glow follows after
            // the backdrop has finished fading, never at the same time.
            final boolean first = wall == null || !wall.hasImage();
            U.MAIN.postDelayed(() -> {
                if (token != heroToken) return;
                if (art.equals(wallArt) && !first) return; // same picture already up: don't fade or re-zoom it
                Img.load(this, art, wallW(this), bm -> {
                    if (bm == null) { checkWallSoon(0); return; }   // picture couldn't load (no network yet): never leave the screen bare
                    if (token != heroToken) return;
                    if (art.equals(wallArt) && !first) return;
                    if (wall != null) {
                        wallArt = art;
                        wall.show(bm);
                        if (root.getBackground() != null) root.setBackground(null); // the picture covers the screen now
                    }
                });
            }, first ? 0 : 420);
            // The colour does not wait for the backdrop: it is read from a small copy of the picture almost at once.
            if (artMode() && V.artTint(this)) {
                if (artColors.containsKey(art)) {
                    setAccent(artColors.get(art));   // colour already known for this picture: no waiting
                } else U.MAIN.postDelayed(() -> {
                    if (token != heroToken) return;
                    Img.load(this, art, 160, small -> {
                        if (token != heroToken || small == null) return;
                        U.IO.execute(() -> {
                            final Integer c = ArtColor.extract(small);
                            U.MAIN.post(() -> { artColors.put(art, c); if (token == heroToken) setAccent(c); });
                        });
                    });
                }, 80);
            }
        }
    }

    /** Colour read from each backdrop (null when it has none worth using), so going back to a tile is instant. */
    private final java.util.Map<String, Integer> artColors = new java.util.HashMap<>();

    private android.animation.ValueAnimator accentFade;

    /** Fades the accent colour (focus outlines, labels, glow) to the new one instead of snapping. */
    private void setAccent(Integer raw) {
        if (accentFade != null) accentFade.cancel();
        final int from = V.accent();
        final int to = raw == null ? V.themeAccent : ArtColor.asAccent(raw);
        final Integer target = raw == null ? null : to;
        shade.set(V.BG, raw == null ? null : ArtColor.asGlow(raw));
        if (from == to) { V.artAccent = target; Ui.accent = V.accent(); heroLabel.setTextColor(V.accent()); paintCwHead(V.accent()); redrawAll(root); return; }
        final android.animation.ArgbEvaluator ev = new android.animation.ArgbEvaluator();
        accentFade = android.animation.ValueAnimator.ofFloat(0f, 1f);
        accentFade.setDuration(260);
        accentFade.addUpdateListener(a -> {
            V.artAccent = (Integer) ev.evaluate(a.getAnimatedFraction(), from, to);
            heroLabel.setTextColor(V.artAccent);
            paintCwHead(V.artAccent);
            Ui.accent = V.artAccent;
            redrawAll(root);
        });
        accentFade.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator an) { V.artAccent = target; Ui.accent = V.accent(); }
        });
        accentFade.start();
    }

    private static void redrawAll(View v) {
        if (v == null) return;
        v.invalidate();
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) redrawAll(g.getChildAt(i));
        }
    }

    /** Nothing to say until something is selected: the hero area starts out blank. */
    private void showGreeting() {
        heroKey = null;
        setHero("greet", "", "", null, "", 0, null, null);
    }

    // ------------------------------------------------------------------ rows

    private TextView header(LinearLayout block, String title) {
        LinearLayout h = U.row(this);
        h.setGravity(Gravity.BOTTOM);
        h.setPadding(V.dp(EDGE), 0, V.dp(EDGE), 0);
        h.addView(V.text(this, title, 12, 700, V.TEXT));
        TextView extra = V.text(this, "", 9, 400, U.alpha(V.TEXT, 0.6f));
        h.addView(extra, lp(U.WRAP, U.WRAP, 7, 0, 0, 1));
        block.addView(h);
        return extra;
    }

    private LinearLayout row(LinearLayout block, float spacing) {
        HorizontalScrollView hs = new AnchoredRow(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setHorizontalFadingEdgeEnabled(false);
        hs.setFocusable(false);
        hs.setClipToPadding(false);
        LinearLayout r = U.row(this);
        r.setPadding(V.dp(EDGE), V.dp(6), V.dp(EDGE), V.dp(8));
        r.setClipChildren(false);
        r.setTag(spacing);
        hs.addView(r, new FrameLayout.LayoutParams(U.WRAP, U.WRAP));
        // Room for the focus glow: the scroller clips what it draws, so pad it and pull the layout back with margins.
        int gp = V.dp(30);
        hs.setPadding(0, gp, 0, gp);
        hs.setClipChildren(false);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
        hp.topMargin = -gp;
        hp.bottomMargin = -gp;
        block.addView(hs, hp);
        return r;
    }

    private void buildContinue(LinearLayout col) {
        cwBlock = U.col(this);
        cwSel = V.dim(V.text(this, "", 12.5f, 400, V.TEXT), 0.72f);
        V.ellipsize(cwSel);
        heroShadow(cwSel);
        cwSel.setPadding(V.dp(EDGE + 6), 0, V.dp(EDGE), 0);   // indented a little from the heading
        cwSel.setVisibility(View.INVISIBLE);
        cwBlock.addView(cwSel, lp(U.MATCH, U.WRAP, 0, 0, 0, 2));
        LinearLayout h = U.row(this);
        h.setGravity(Gravity.BOTTOM);
        h.setPadding(V.dp(EDGE), 0, V.dp(EDGE), 0);
        cwHead = V.text(this, "", 18, 800, V.TEXT);   // white, with the profile's name in the theme colour
        heroShadow(cwHead);
        paintCwHead(V.accent());
        h.addView(cwHead);
        cwCount = V.text(this, "", 10, 400, U.alpha(V.TEXT, 0.6f));
        heroShadow(cwCount);
        h.addView(cwCount, lp(U.WRAP, U.WRAP, 10, 0, 0, 4));
        cwTonight = V.text(this, "", 10, 400, U.alpha(V.TEXT, 0.6f));
        heroShadow(cwTonight);
        h.addView(cwTonight, lp(U.WRAP, U.WRAP, 8, 0, 0, 4));
        cwBlock.addView(h);
        cwRow = row(cwBlock, 11);
        // Pills opening and closing must not slide the selected item along: it stays right under the heading.
        if (cwRow.getParent() instanceof AnchoredRow) ((AnchoredRow) cwRow.getParent()).live = true;
        cwBlock.addView(space(8));
        col.addView(cwBlock, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        cwBlock.setVisibility(View.GONE);
        // The gap the artwork sits in changes when rows above or below appear or go: fit it again.
        cwBlock.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (t != ot && heroCw && heroLogo != null && heroLogo.getVisibility() == View.VISIBLE) centerHeroLogo(true);
        });
    }

    private void buildServices(LinearLayout col) {
        LinearLayout block = U.col(this);
        TextView svcExtra = header(block, t(R.string.svc_header));
        svcExtra.setText(t(R.string.on_nuvio));
        svcSub = svcExtra;
        svcHead = (TextView) ((LinearLayout) svcExtra.getParent()).getChildAt(0);
        svcRow = row(block, 12);
        if (prefs.getBoolean("svc_off", false)) block.setVisibility(View.GONE); // gone, not just invisible: the rows above move down
        col.addView(block, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
    }

    private void buildApps(LinearLayout col) {
        LinearLayout block = U.col(this);
        appCircle = prefs.getInt("app_style", Setup.DOCK_DEFAULT) == 1;
        appCards = prefs.getInt("app_style", Setup.DOCK_DEFAULT) == 2;
        // A box with no height of its own above the dock. What floats around the dock (the Circle name label, the All apps
        // arrow) lives in it, so it takes no space: the dock stays centred on the screen and the rows above never move.
        dockBox = new FrameLayout(this);
        dockBox.setClipChildren(false);
        block.setClipChildren(false);
        dockLabel = null;
        if (appCircle) {
            // Circle dock: the selected app's name floats in a small label above the dock.
            dockLabel = V.text(this, "", 12, 600, V.TEXT);
            dockLabel.setSingleLine(true);
            dockLabel.setGravity(Gravity.CENTER);
            dockLabel.setPadding(V.dp(11), 0, V.dp(11), 0);
            dockLabel.setBackground(V.glass(V.GLASS_STRONG, 10, V.LINE));
            dockLabel.setVisibility(View.INVISIBLE);
            // The label floats over the gap above the dock (block and box must not clip it).
            FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(U.WRAP, V.dp(18), Gravity.TOP | Gravity.START);
            dl.topMargin = -V.dp(7); // label spans -7..11, dock starts at 14
            dockBox.addView(dockLabel, dl);
        }
        dockArrow = new Icon(this, Icon.CHEVRON_DOWN);
        dockArrow.setColor(U.alpha(V.TEXT, 0.5f));
        dockArrow.setVisibility(View.INVISIBLE);
        dockArrow.setFocusable(false);
        dockArrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        dockBox.addView(dockArrow, new FrameLayout.LayoutParams(V.dp(ARROW), V.dp(ARROW), Gravity.TOP | Gravity.START));
        block.addView(dockBox, new LinearLayout.LayoutParams(U.MATCH, 0));
        appsRow = row(block, 10);
        // The arrow follows the dock's left edge when the dock lays out again or scrolls.
        appsRow.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> appsRow.post(this::placeDockArrow));
        if (appsRow.getParent() instanceof HorizontalScrollView)
            ((HorizontalScrollView) appsRow.getParent()).setOnScrollChangeListener((v, x, y, ox, oy) -> placeDockArrow());
        if (!dockArrowHooked) {
            // Lights up in the theme colour (and nods down) while something on the dock is selected.
            dockArrowHooked = true;
            getWindow().getDecorView().getViewTreeObserver().addOnGlobalFocusChangeListener((was, now) -> paintDockArrow());
        }
        // Both styles are centred on the screen. A dock too wide to fit between the screen margins (any number of apps can be
        // pinned) lines up on the left margin instead, like the streaming row, and scrolls right. The scroller's padding is
        // that margin, less the dock's own padding, so the first app sits where the first streaming tile does and the last
        // one stops the same distance from the right edge.
        if ((appCircle || appCards) && appsRow.getParent() instanceof View) {
            final View hs = (View) appsRow.getParent();
            final int m = Math.max(0, V.dp(EDGE) - V.dp(appCards ? CARD_PAD : 5));
            hs.setPadding(m, hs.getPaddingTop(), m, hs.getPaddingBottom());
            final FrameLayout.LayoutParams cp = (FrameLayout.LayoutParams) appsRow.getLayoutParams();
            cp.gravity = Gravity.CENTER_HORIZONTAL;
            appsRow.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> {
                int room = hs.getWidth() - hs.getPaddingLeft() - hs.getPaddingRight();
                int want = appsRow.getWidth() > room ? Gravity.START : Gravity.CENTER_HORIZONTAL;
                if (hs.getWidth() > 0 && cp.gravity != want) { cp.gravity = want; appsRow.requestLayout(); }
            });
        }
        if (appCircle && appsRow.getParent() instanceof View) {
            FrameLayout.LayoutParams ap = (FrameLayout.LayoutParams) appsRow.getLayoutParams();
            // 14 + 52 - 10 = the 56 a pill row takes, so nothing above shifts; the dock's last 10dp hangs into the bottom margin.
            ap.topMargin = V.dp(14);
            ap.bottomMargin = -V.dp(10);
        }
        if (appCards && appsRow.getParent() instanceof View) {
            // Cards: banners fill the band under the streaming row. 2 + 60 - 6 = the same 56 a pill row takes, and the
            // bottom edge lands where the circle dock's does, so the space to the bottom of the screen is the same.
            FrameLayout.LayoutParams ap = (FrameLayout.LayoutParams) appsRow.getLayoutParams();
            ap.topMargin = V.dp(CARD_TOP);
            ap.bottomMargin = -V.dp(6);
        }
        col.addView(block, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
    }

    /** Cards: a 5dp-padded dock behind them. 1 (top margin) + 5 + 51 (card) + 5 - 6 (hangs into the bottom margin) = the 56dp every style takes. */
    private static final float CARD_TOP = 1, CARD_H = 51, CARD_PAD = 5, CARD_GAP = 10, CARD_MIN_W = 74;

    /** Width of a banner card: as wide as the band allows (16:9), shrinking so n cards fit, but never below CARD_MIN_W. */
    private float cardWidth(int n) {
        float avail = getResources().getDisplayMetrics().widthPixels / V.scale - 2 * EDGE - 2 * CARD_PAD;
        float full = CARD_H * 16f / 9f;
        float fit = (avail - (n - 1) * CARD_GAP) / Math.max(1, n);
        return Math.max(CARD_MIN_W, Math.min(full, fit));
    }

    private void addToRow(LinearLayout r, View v) {
        float sp = (Float) r.getTag();
        if (v.getId() == View.NO_ID) v.setId(View.generateViewId());
        LinearLayout.LayoutParams p = v.getLayoutParams() instanceof LinearLayout.LayoutParams
                ? (LinearLayout.LayoutParams) v.getLayoutParams()
                : new LinearLayout.LayoutParams(U.WRAP, U.WRAP);
        p.rightMargin = V.dp(sp);
        r.addView(v, p);
    }

    private void fillRows() {
        if (cwRow == null) return;
        boolean hadFocus = getCurrentFocus() != null && ui.hasFocus();
        fillContinue();
        fillServices();
        fillApps();
        stopAtEdges(cwRow);
        stopAtEdges(svcRow);
        stopAtEdges(appsRow);
        defaultFocusId = cwRow.getChildCount() > 0 ? cwRow.getChildAt(0).getId()
                : svcRow.getChildCount() > 0 ? svcRow.getChildAt(0).getId()
                : appsRow.getChildCount() > 0 ? appsRow.getChildAt(0).getId() : View.NO_ID;
        if (pendingFocusPkg != null || pendingFocusMenu) {
            final String want = pendingFocusPkg;
            pendingFocusPkg = null;
            pendingFocusMenu = false;
            View target = null;
            for (int i = 0; want != null && i < appsRow.getChildCount(); i++) if (want.equals(appsRow.getChildAt(i).getTag())) target = appsRow.getChildAt(i);
            if (target == null && menuPill != null) target = menuPill;
            if (target != null) {
                final View tv = target;
                tv.post(() -> tv.requestFocus());
                return;
            }
        }
        if (!hadFocus || (!firstFocusDone && !apps.isEmpty())) {
            focusDefault();
            if (!apps.isEmpty()) firstFocusDone = true;
        }
    }

    private final int[] rowMemory = {-1, -1, -1};
    /** Set on a profile switch: Continue watching is entered at its first item until you leave that row once. */
    private boolean cwFresh;
    private int memIdx(int row) { return row == 0 && cwFresh ? 0 : rowMemory[row]; }

    /**
     * Up/Down between Home's rows returns to the item you were last on in the row you're going to
     * (instead of the nearest one by position). Returns false when there's nothing remembered yet.
     */
    private int lastRowIdx = -1; // the row we last left going up to the top bar
    private View lastTop; // the top-bar button we last left going down to the rows

    private boolean inTopBar(View v) {
        for (android.view.ViewParent p = v.getParent(); p != null; p = p.getParent()) if (p == topBar) return true;
        return v == topBar;
    }

    private boolean moveBetweenRows(int dir) {
        LinearLayout[] rows = {cwRow, svcRow, appsRow};
        View f = getCurrentFocus();
        if (f == null || ambient) return false;
        if (dir > 0 && topBar != null && inTopBar(f)) {
            // Down from the top bar goes back to the row we came from, at the place we left it
            lastTop = f; // Up from the rows comes back to this button
            int li = lastRowIdx;
            if (li < 0 || rows[li] == null || rows[li].getChildCount() == 0 || memIdx(li) < 0) return false;
            View t = rows[li].getChildAt(Math.min(memIdx(li), rows[li].getChildCount() - 1));
            if (t == null) return false;
            t.requestFocus();
            return true;
        }
        int from = -1;
        for (int i = 0; i < rows.length; i++) if (rows[i] != null && f.getParent() == rows[i]) from = i;
        if (from < 0) return false;
        rowMemory[from] = rows[from].indexOfChild(f);
        if (from == 0) cwFresh = false; // you've been in the row since the switch
        if (dir < 0) {
            boolean rowAbove = false;
            for (int to = from - 1; to >= 0; to--) if (rows[to] != null && rows[to].getChildCount() > 0) rowAbove = true;
            if (!rowAbove) {
                lastRowIdx = from; // Up from the first row heads to the top bar
                // ...to the button you were last on there, else the beacon menu pill (not whichever button sits nearest)
                View t = lastTop != null && lastTop.isAttachedToWindow() && lastTop.isShown() && lastTop.isFocusable() ? lastTop : menuPill;
                if (t != null && t.isShown()) { t.requestFocus(); return true; }
                return false;
            }
        }
        for (int to = from + dir; to >= 0 && to < rows.length; to += dir) {
            LinearLayout r = rows[to];
            if (r == null || r.getChildCount() == 0) continue;
            // Never visited since the app started (e.g. after a reboot): enter the row at its first item,
            // not whichever tile happens to sit nearest above/below the item we're leaving.
            View target = r.getChildAt(Math.max(0, Math.min(memIdx(to), r.getChildCount() - 1)));
            if (target == null) return false;
            target.requestFocus();
            return true;
        }
        return false;
    }

    /** Focus the left-most pinned app on the bottom row (falls back to the normal default). */
    private void focusFirstApp() {
        final View v = appsRow != null && appsRow.getChildCount() > 0 ? appsRow.getChildAt(0) : null;
        if (v == null) { focusDefault(); return; }
        v.post(() -> {
            v.requestFocus();
            if (appsRow.getParent() instanceof HorizontalScrollView) ((HorizontalScrollView) appsRow.getParent()).smoothScrollTo(0, 0);
        });
    }

    /**
     * Left/Right on a Home row never leave it: at the first or last tile (or when the row has nothing further
     * that way) the key is swallowed. Covers held keys and tiles added after the row was built, which the
     * per-tile nextFocus ids in stopAtEdges can miss.
     */
    private boolean atRowEnd(int dir) {
        View f = getCurrentFocus();
        if (f == null || ambient) return false;
        LinearLayout row = null;
        for (LinearLayout r : new LinearLayout[] {cwRow, svcRow, appsRow}) if (r != null && f.getParent() == r) row = r;
        if (row == null) return false;
        return android.view.FocusFinder.getInstance().findNextFocus(row, f, dir) == null;
    }

    /** Left/Right stop at the first and last item of a row instead of jumping to another row. */
    private static void stopAtEdges(LinearLayout row) {
        int n = row.getChildCount();
        if (n == 0) return;
        View first = row.getChildAt(0), last = row.getChildAt(n - 1);
        first.setNextFocusLeftId(first.getId());
        last.setNextFocusRightId(last.getId());
    }

    private void focusDefault() {
        if (defaultFocusId == View.NO_ID) return;
        final View v = findViewById(defaultFocusId);
        if (v != null) v.post(() -> {
            v.requestFocus();
            ViewGroup p = (ViewGroup) v.getParent();
            if (p != null && p.getParent() instanceof HorizontalScrollView) ((HorizontalScrollView) p.getParent()).smoothScrollTo(0, 0);
        });
    }

    // --- continue watching (from Nuvio's own Continue Watching list)

    /** Long press on a Continue watching item: the same options as in Nuvio (Nuvio Beacon only). */
    private boolean cwMenu(final Nuvio.Item it) {
        if (!CwActions.available(it)) return false;
        ActionSheet sheet = new ActionSheet(this, it.title);
        sheet.add(t(R.string.go_details), Icon.INFO, () -> CwActions.details(this, it));
        if (!it.watchNext) sheet.add(t(R.string.from_start), Icon.PLAY, () -> CwActions.fromBeginning(this, it));
        sheet.add(t(R.string.mark_watched), Icon.CHECK, () -> CwActions.markWatched(this, it, ok -> cwActionDone(it, ok, t(R.string.marked_watched))));
        sheet.add(t(R.string.remove_cw), Icon.UNPIN, () -> CwActions.remove(this, it, ok -> cwActionDone(it, ok, t(R.string.removed))));
        sheet.show();
        return true;
    }

    /** After Remove / Mark as watched, Nuvio rewrites its row over the next few seconds (sometimes more than once): it gets this long to catch up. */
    private static final long CW_HOLD_MS = 60000;
    private long cwHoldUntil;
    /** When the last of those actions finished: anything read from Nuvio's row before then is out of date. */
    private volatile long cwActedAt;
    /** Titles just removed: left out until the hold ends, in case Nuvio's first rewrite still lists them. */
    private final java.util.Set<String> cwGone = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private void endCwHold() { cwHoldUntil = 0; cwGone.clear(); }

    /** The item is gone from Nuvio's row: drop it here too, keeping the selection in the same place. */
    private void cwActionDone(Nuvio.Item it, boolean ok, String msg) {
        if (!ok) { Toast.makeText(this, t(R.string.nuvio_failed), Toast.LENGTH_SHORT).show(); return; }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        if (nuvio == null) return;
        cwActedAt = android.os.SystemClock.elapsedRealtime();
        cwHoldUntil = cwActedAt + CW_HOLD_MS;
        final String gone = it.key();
        cwGone.add(gone);
        nuvio.continueWatching.removeIf(x -> gone.equals(x.key()));
        nuvio.otherContinue.removeIf(x -> gone.equals(x.key()));
        // Counted as already shown, so Nuvio's own rewrite without this title isn't news (nor a profile switch).
        cwSig = cwSigOf(nuvio);
        detectCwSwitch(nuvio);
        fillContinue();
        rememberFirstWall();
    }

    /** What's in the row, in order: every title's key, or just its show (the same for all its episodes). */
    private List<String> cwItemKeys(boolean show) {
        List<String> out = new ArrayList<>();
        for (Nuvio.Item it : cwItems) out.add(show ? it.pkg + "|" + it.title : it.key());
        return out;
    }

    /**
     * Redraws Continue watching. The selection (or the place Up/Down returns to) stays on the title it was on, wherever
     * that title is now, or goes to its neighbour if it's gone.
     */
    private void fillContinue() {
        List<String> before = cwItemKeys(false), showsBefore = cwItemKeys(true);
        View f = getCurrentFocus();
        int at = f != null && f.getParent() == cwRow ? cwRow.indexOfChild(f) : -1;
        // While the row is empty Android would hand the selection to some other button for a moment, changing the
        // big picture on the way: nothing takes it until the row is back.
        int focusability = ui.getDescendantFocusability();
        if (at >= 0) ui.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        try { drawContinue(); } finally { ui.setDescendantFocusability(focusability); }
        stopAtEdges(cwRow);
        defaultFocusId = cwRow.getChildCount() > 0 ? cwRow.getChildAt(0).getId()
                : svcRow != null && svcRow.getChildCount() > 0 ? svcRow.getChildAt(0).getId() : defaultFocusId;
        List<String> after = cwItemKeys(false), showsAfter = cwItemKeys(true);
        rowMemory[0] = CwPlace.find(before, showsBefore, rowMemory[0], after, showsAfter);
        if (at < 0) return;
        int to = CwPlace.find(before, showsBefore, at, after, showsAfter);
        if (to < 0 && cwRow.getChildCount() > 0) to = 0;   // the sign-in card
        if (to >= 0 && to < cwRow.getChildCount()) cwRow.getChildAt(to).requestFocus();
        else focusDefault();
    }

    private void drawContinue() {
        cwRow.removeAllViews();
        cwItems.clear();
        if (nuvio != null) for (Nuvio.Item it : CwSources.mix(this, nuvio.continueWatching, nuvio.otherContinue)) { if (cwItems.size() < cwMax()) cwItems.add(it); }
        if (cwItems.isEmpty() && cwSamples) cwItems.addAll(sampleItems());
        final String signIn = cwItems.isEmpty() ? NuvioProfiles.cwSignedOut : null;
        cwBlock.setVisibility(cwItems.isEmpty() && signIn == null ? View.GONE : View.VISIBLE);
        if (signIn != null) {
            // Nuvio is installed here but nobody has signed in to it on this TV, so there's nothing to fetch.
            // One sign-in is enough: after that the row keeps itself up to date without opening Nuvio.
            LinearLayout p = V.pill(this, 54, 20, 20, V.ROW);
            String app = "Nuvio";
            try { app = getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(signIn, 0)).toString(); } catch (Throwable ignored) {}
            p.addView(V.text(this, t(R.string.cw_sign_in, app), 12, 700, V.TEXT));
            p.setOnClickListener(v -> { if (!Apps.launchPackage(this, signIn)) Toast.makeText(this, t(R.string.open_nuvio_failed), Toast.LENGTH_SHORT).show(); });
            addToRow(cwRow, p);
        }
        int queued = 0;
        for (int i = 0; i < cwItems.size(); i++) {
            final Nuvio.Item it = cwItems.get(i);
            final int idx = i;
            long left = it.durationMs > 0 ? Math.max(0, it.durationMs - it.positionMs) : 0;
            queued += left / 60000;
            final int style = cwStyle();
            if (style >= 2) {
                boolean big = prefs.getBoolean("svc_off", false);
                View card = cwCard(it, idx, big);
                addToRow(cwRow, card);
                if (big) ((LinearLayout.LayoutParams) card.getLayoutParams()).rightMargin = V.dp(18);   // a little more room between the bigger cards
                continue;
            }
            final boolean rings = style == 1;
            final float S = cwPillScale();
            final float padS = rings ? 3 * S : 6 * S, padE = rings ? 20 * S : 17 * S;
            LinearLayout p = rings ? V.pill(this, 62 * S, padS, padE, V.ROW) : V.pill(this, 54 * S, padS, padE, V.ROW);
            if (rings) {
                FrameLayout box = new FrameLayout(this);
                final ProgressRing ring = new ProgressRing(this, it.progress());
                box.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
                FrameLayout thumb = new FrameLayout(this);
                thumb.setBackground(V.shape(0x1AFFFFFF, 21, 0));
                V.circle(thumb);
                ImageView iv = V.image(this, ImageView.ScaleType.CENTER_CROP);
                thumb.addView(iv, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
                Img.load(this, Img.sized(it.cardArt(), "w500"), V.dp(80 * S), b2 -> { if (b2 != null) iv.setImageBitmap(b2); });
                box.addView(thumb, U.flp(V.dp(49 * S), V.dp(49 * S), Gravity.CENTER));
                p.addView(box, new LinearLayout.LayoutParams(V.dp(58 * S), V.dp(58 * S)));
            } else {
            FrameLayout thumb = new FrameLayout(this);
            thumb.setBackground(V.shape(0x1AFFFFFF, 21, 0));
            V.round(thumb, -1);
            ImageView iv = V.image(this, ImageView.ScaleType.CENTER_CROP);
            thumb.addView(iv, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            Img.load(this, Img.sized(it.cardArt(), "w500"), V.dp(92 * S), b -> { if (b != null) iv.setImageBitmap(b); });
            if (it.progress() > 0) {
                View shadeV = Ui.gradient(this, GradientDrawable.Orientation.TOP_BOTTOM, 0x00000000, 0x8C000000);
                thumb.addView(shadeV, U.flp(U.MATCH, V.dp(14 * S), Gravity.BOTTOM));
                FrameLayout bar = new FrameLayout(this);
                bar.setBackground(V.shape(0x59FFFFFF, 2, 0));
                View fill = new View(this);
                fill.setBackground(new V.AccentBar(2));
                fill.setPivotX(0);
                fill.setScaleX(it.progress());
                bar.addView(fill, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
                FrameLayout.LayoutParams blp = U.flp(U.MATCH, V.dp(2 * S), Gravity.BOTTOM);
                blp.setMargins(V.dp(13 * S), 0, V.dp(13 * S), V.dp(5 * S));
                thumb.addView(bar, blp);
            }
            p.addView(thumb, new LinearLayout.LayoutParams(V.dp(74 * S), V.dp(42 * S)));
            }
            final int titles = cwTitles();
            if (titles > 0) {
                p.addView(cwLogoText(it, rings, titles == 2), lp(U.WRAP, U.WRAP, 10 * S, 0, 0, 0));
            } else {
            LinearLayout tx = U.col(this);
            TextView t = V.text(this, it.title, 12 * S, 700, V.TEXT);
            V.ellipsize(t);
            t.setTag(CW_TITLE);
            String sub = !TextUtils.isEmpty(it.episode) ? it.episode : remainingLine(it);
            if (rings && !TextUtils.isEmpty(it.episode) && it.durationMs > 0) sub = it.episode + "  ·  " + remainingLine(it);
            TextView s = V.dim(V.text(this, sub == null ? t(R.string.movie) : sub, 9.5f * S, 500, V.TEXT), 0.72f);
            V.ellipsize(s);
            // Fixed width from the longer line (wrap_content cut titles short on this TV).
            int tw = (int) Math.ceil(Math.max(t.getPaint().measureText(t.getText().toString()),
                    s.getPaint().measureText(s.getText().toString()))) + V.dp(2);
            tw = Math.min(tw, V.dp(220 * S));
            tx.addView(t, new LinearLayout.LayoutParams(tw, U.WRAP));
            tx.addView(s, lp(tw, U.WRAP, 0, 3 * S, 0, 0));
            p.addView(tx, lp(U.WRAP, U.WRAP, 10 * S, 0, 0, 0));
            }
            final float r = (rings ? 31 : 27) * S;
            p.setTag(R_CW_PAD, new float[] {padS, padE});
            p.setOnFocusChangeListener((v, has) -> {
                V.stylePill(p, has, r, null, V.ROW);
                if (has) {
                    cwCount.setText(cwItems.size() > 1 ? t(R.string.x_of_y, idx + 1, cwItems.size()) : "");
                    showItem(it, "");
                }
            });
            p.setOnClickListener(v -> Nuvio.open(this, it));
            p.setOnLongClickListener(v -> cwMenu(it));
            addToRow(cwRow, p);
        }
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        syncCwTitles();
        cwTonight.setText((hour >= 17 || hour < 3) && queued >= 10 ? t(R.string.tonight, Nuvio.duration(this, queued * 60000L)) : "");
    }

    private static final java.util.regex.Pattern EP_NUM = java.util.regex.Pattern.compile("^S\\d+ E\\d+");

    /**
     * Continue watching Titles = White logo / Color logo (Pills and Circles; Cards use cwCard): the title's own logo, centred in the
     * card, with a small line under it (time left, or just "S2 E3" for episodes). White logos follow the text colour
     * (dark on the Fill focus); colour logos keep their own colours. Shows the title as text until a logo turns up,
     * and keeps it when there is none.
     */
    private View cwLogoText(Nuvio.Item it, boolean rings, boolean colour) {
        LinearLayout tx = U.col(this);
        final float S = cwPillScale();
        TextView t = V.text(this, it.title, 12 * S, 700, V.TEXT);
        V.ellipsize(t);
        t.setTag(CW_TITLE);
        String sub;
        if (!TextUtils.isEmpty(it.episode)) {
            java.util.regex.Matcher m = EP_NUM.matcher(it.episode);
            sub = m.find() ? m.group() : it.episode;
        } else sub = remainingLine(it);
        TextView s = V.dim(V.text(this, sub == null ? t(R.string.movie) : sub, 8.5f * S, 400, V.TEXT), 0.72f);
        V.ellipsize(s);
        final int maxW = V.dp(125 * S), logoH = V.dp((rings ? 21 : 17) * S), indent = V.dp(4 * S), gap = V.dp(3 * S);
        int tw = (int) Math.ceil(Math.max(t.getPaint().measureText(t.getText().toString()),
                s.getPaint().measureText(s.getText().toString()) + indent)) + V.dp(2);
        tw = Math.min(tw, V.dp(220 * S));
        tx.addView(t, new LinearLayout.LayoutParams(tw, U.WRAP));
        final ImageView logo = new ImageView(this);
        logo.setScaleType(ImageView.ScaleType.FIT_START);
        if (!colour) {
            logo.setColorFilter(V.TEXT, android.graphics.PorterDuff.Mode.SRC_IN);   // logos in white, like the text
            logo.setTag(V.R_TINT, Boolean.TRUE);   // and dark on the white Fill focus, like the text
        }
        logo.setVisibility(View.GONE);
        logo.setTag(CW_TITLE);
        tx.addView(logo, new LinearLayout.LayoutParams(maxW, logoH));
        tx.addView(s, lp(tw, U.WRAP, 0, 3 * S, 0, 0));
        s.setPadding(0, 0, 0, 0);
        cwLogo(it, maxW, !colour, c -> {
            int w = Math.min(maxW, Math.round(logoH * (c.getWidth() / (float) c.getHeight())));
            int h = Math.round(w * (c.getHeight() / (float) c.getWidth()));
            logo.setImageBitmap(c);
            logo.setLayoutParams(new LinearLayout.LayoutParams(w, h));
            logo.setVisibility(View.VISIBLE);
            t.setVisibility(View.GONE);
            int sw = (int) Math.ceil(s.getPaint().measureText(s.getText().toString())) + indent + V.dp(2);
            s.setLayoutParams(lp(Math.max(w, sw), U.WRAP, 0, 3 * S, 0, 0));
            s.setPadding(indent, 0, 0, 0);
            // Push the pair down by the line's height so the logo itself sits in the middle of the card.
            s.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
            tx.setPadding(0, s.getMeasuredHeight() + gap, 0, 0);
        });
        return tx;
    }

    /** Tag on a Continue watching item's title text or logo: hidden while its title artwork is on the backdrop. */
    private static final String CW_TITLE = "cw_title";

    /**
     * Fades the title (text or logo) of a Continue watching item in or out. When the item's title artwork is already
     * big on the backdrop, its own card, pill or circle shows only the line under it. Fading, not hiding, keeps the
     * item the same size so the row doesn't shift.
     */
    private static void cwTitleShown(View v, boolean shown) {
        if (CW_TITLE.equals(v.getTag())) v.animate().alpha(shown ? 1f : 0f).setDuration(150).start();
        else if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) cwTitleShown(g.getChildAt(i), shown);
        }
    }

    /** Whether this Continue watching item's title artwork is on the backdrop right now. */
    private boolean cwOnBackdrop(Nuvio.Item it) { return cwArtKey != null && cwArtKey.equals(it.key()); }

    /** Hides the title in whichever Continue watching item has its title artwork on the backdrop; shows the rest. */
    private void syncCwTitles() {
        if (cwRow == null) return;
        syncCwSel();
        boolean cards = cwStyle() >= 2;
        for (int i = 0; i < cwRow.getChildCount() && i < cwItems.size(); i++) {
            View v = cwRow.getChildAt(i);
            boolean on = cwOnBackdrop(cwItems.get(i));
            if (cards) cwTitleShown(v, !on);
            else cwCollapse(v, on && cwAnim());   // Animations off: pills and circles keep their titles
        }
    }

    /**
     * The title on the backdrop gets its full episode name (or, for a film, the time left) on a small line above the
     * Continue watching heading, so its own pill, circle or card can leave it out.
     */
    private void syncCwSel() {
        if (cwSel == null || cwSel.getVisibility() == View.GONE) return;
        Nuvio.Item on = null;
        for (Nuvio.Item it : cwItems) if (cwOnBackdrop(it)) { on = it; break; }
        String line = null;
        if (on != null) {
            if (!TextUtils.isEmpty(on.episode)) {
                // "S2 E1: I Wanna Be Your Dog"
                java.util.regex.Matcher m = EP_NUM.matcher(on.episode);
                String rest = m.find() ? on.episode.substring(m.end()).trim() : null;
                line = rest == null ? on.episode : rest.isEmpty() ? m.group() : m.group() + ": " + rest;
            } else line = remainingLine(on);
            if (line == null) line = t(R.string.movie);
            final Object rk = on.key();
            String rating = !TextUtils.isEmpty(on.rating) ? on.rating : cwRatings.get(rk);
            if (!TextUtils.isEmpty(rating)) line += "   " + rating;
            else if (!cwRatings.containsKey(rk)) {
                cwRatings.put(rk, null);   // asked
                final Nuvio.Item it = on;
                U.IO.execute(() -> {
                    // TMDB when the item has an id; Nuvio's Continue watching has none, so then IMDb's via Cinemeta.
                    String r = it.tmdbId > 0 ? Streaming.tmdbRating(getApplicationContext(), it) : null;
                    if (r == null) r = Streaming.ratingByTitle(getApplicationContext(), it);
                    final String got = r;
                    U.MAIN.post(() -> { cwRatings.put(rk, got == null ? "" : got); if (got != null) syncCwSel(); });
                });
            }
        }
        cwSel.setText(line == null ? "" : line);
        cwSel.setVisibility(line == null ? View.INVISIBLE : View.VISIBLE);
    }

    /** Features > Continue watching row > Animations: pills/circles fold around the backdrop's title (off by default). */
    static final String P_CW_ANIM = "cw_anim";
    private boolean cwAnim() { return prefs.getBoolean(P_CW_ANIM, false); }

    /** Pills and Circles are 25% bigger when the Streaming row is off (Anthony, Dec 7), normal size otherwise. */
    private float cwPillScale() { return prefs.getBoolean("svc_off", false) ? 1.25f : 1f; }
    /** Tag on a Continue watching pill: its {start, end} padding in dp. */
    private static final int R_CW_PAD = 0x7f0f01c3;

    /**
     * Pills and Circles: while an item's title artwork is on the backdrop, its words (title or logo, and the line under
     * it) go and the pill closes in around the thumbnail in a quick slide; it opens again when the backdrop moves on.
     */
    private void cwCollapse(View v, boolean collapse) {
        if (!(v instanceof LinearLayout) || ((LinearLayout) v).getChildCount() < 2 || !(v.getTag(R_CW_PAD) instanceof float[])) return;
        final LinearLayout p = (LinearLayout) v;
        final View tx = p.getChildAt(1);
        if (Boolean.valueOf(collapse).equals(tx.getTag(R_CW_PAD))) return;   // already that way
        tx.setTag(R_CW_PAD, collapse);
        float[] pad = (float[]) p.getTag(R_CW_PAD);
        final int padS = V.dp(pad[0]), padE = V.dp(pad[1]), gapW = V.dp(10 * cwPillScale());
        final LinearLayout.LayoutParams l = (LinearLayout.LayoutParams) tx.getLayoutParams();
        tx.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        final int full = tx.getMeasuredWidth();
        final int from = l.width == 0 ? 0 : tx.getWidth() > 0 ? tx.getWidth() : full;
        final int to = collapse ? 0 : full;
        Object old = tx.getTag(R_CW_ANIM);
        if (old instanceof android.animation.ValueAnimator) ((android.animation.ValueAnimator) old).cancel();
        if (!p.isLaidOut()) {   // not on screen yet: no animation
            l.width = collapse ? 0 : U.WRAP;
            l.leftMargin = collapse ? 0 : gapW;
            tx.setLayoutParams(l);
            tx.setAlpha(collapse ? 0f : 1f);
            p.setPadding(padS, 0, collapse ? padS : padE, 0);
            return;
        }
        android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(160);
        a.setInterpolator(new DecelerateInterpolator());
        final float a0 = tx.getAlpha();
        a.addUpdateListener(an -> {
            float f = (Float) an.getAnimatedValue();
            l.width = Math.round(from + (to - from) * f);
            float open = Math.min(1f, l.width / (float) Math.max(1, full));   // how open the pill is now
            l.leftMargin = Math.round(gapW * open);
            tx.setLayoutParams(l);
            tx.setAlpha(a0 + ((collapse ? 0f : 1f) - a0) * f);
            p.setPadding(padS, 0, Math.round(padS + (padE - padS) * open), 0);
        });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator an) {
                if (tx.getTag(R_CW_ANIM) != an) return;
                if (!collapse) { l.width = U.WRAP; tx.setLayoutParams(l); }   // back to fitting its words (a logo may arrive later)
            }
        });
        tx.setTag(R_CW_ANIM, a);
        a.start();
    }

    private static final int R_CW_ANIM = 0x7f0f01c4;

    /**
     * Continue watching logos, kept apart from Img's cache, which is emptied whenever Home goes out of sight. Without
     * them, the row redrawn on coming back (fresh Continue watching, or pictures put back) showed each title as plain
     * text for a moment and then swapped in its logo, so the pills jumped in width. A dozen small logos: well under 2 MB.
     */
    private static final android.util.LruCache<String, Bitmap> CW_LOGOS = new android.util.LruCache<String, Bitmap>(3 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) { return Math.max(1, b.getByteCount() / 1024); }
    };

    /**
     * The title's logo, trimmed, at most maxW wide: looked up (TMDB, then by title) when Nuvio didn't send one.
     * White: it will be painted one flat colour, so logos that would turn into a blob are shaded first.
     */
    private void cwLogo(final Nuvio.Item it, final int maxW, final boolean white, final java.util.function.Consumer<Bitmap> got) {
        final String key = it.key() + "@" + maxW + (white ? "w" : "");
        Bitmap kept = CW_LOGOS.get(key);
        if (kept != null) { got.accept(kept); return; }   // straight in: the row never shows the plain title first
        final Runnable show = () -> Img.load(this, Img.sized(it.logo, "w300"), maxW, b -> {
            if (b == null) return;
            Bitmap c = white ? LogoShade.apply(trimClear(b)) : trimClear(b);
            CW_LOGOS.put(key, c);
            got.accept(c);
        });
        if (!TextUtils.isEmpty(it.logo)) show.run();
        else U.IO.execute(() -> {
            Context ac = getApplicationContext();
            String l = it.tmdbId > 0 ? Streaming.tmdbLogo(ac, it) : null;
            if (l == null) l = Streaming.logoByTitle(ac, it);
            final String found = l;
            if (found != null) U.MAIN.post(() -> { it.logo = found; show.run(); });
        });
    }

    /** Crops the see-through margin some logo sources pad their artwork with. */
    private static Bitmap trimClear(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        int x0 = w, y0 = h, x1 = -1, y1 = -1;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            if ((px[y * w + x] >>> 24) > 8) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y; }
        }
        if (x1 < 0 || (x0 == 0 && y0 == 0 && x1 == w - 1 && y1 == h - 1)) return b;
        return Bitmap.createBitmap(b, x0, y0, x1 - x0 + 1, y1 - y0 + 1);
    }

    /** Thin accent arc around a circular thumbnail showing how far through you are. */
    private static final class ProgressRing extends View {
        private final float frac;
        private final android.graphics.Paint track = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint arc = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF box = new android.graphics.RectF();
        ProgressRing(android.content.Context c, float frac) {
            super(c);
            this.frac = frac;
            float w = V.dpf(2.5f);
            track.setStyle(android.graphics.Paint.Style.STROKE); track.setStrokeWidth(w); track.setColor(0x3CFFFFFF);
            arc.setStyle(android.graphics.Paint.Style.STROKE); arc.setStrokeWidth(w);
            arc.setStrokeCap(android.graphics.Paint.Cap.ROUND);
        }
        @Override protected void onDraw(android.graphics.Canvas c) {
            float in = V.dpf(2.5f);
            box.set(in, in, getWidth() - in, getHeight() - in);
            c.drawOval(box, track);
            arc.setColor(V.accent());   // the accent as it is now, so rings follow the theme colour and its fades
            if (frac > 0) c.drawArc(box, -90, 360f * frac, false, arc);
        }
    }

    private String remainingLine(Nuvio.Item it) {
        if (it.durationMs <= 0) return it.meta(this);
        long left = Math.max(0, it.durationMs - it.positionMs);
        return t(R.string.time_left, Nuvio.duration(this, left));
    }

    private void showItem(Nuvio.Item it, String label) {
        String line = !TextUtils.isEmpty(it.episode) ? it.episode : it.meta(this);
        String remaining = null;
        if (it.durationMs > 0) {
            long left = Math.max(0, it.durationMs - it.positionMs);
            Calendar c = Calendar.getInstance();
            c.add(Calendar.MILLISECOND, (int) left);
            remaining = t(R.string.left_done_by, Nuvio.duration(this, left), DateFormat.getTimeFormat(this).format(c.getTime()));
        }
        final boolean art = true;   // title artwork is always on
        String logo = art ? it.logo : null;
        cwHeroKey = it.key();
        final String wallPic = Img.sized(it.art(), wallSize(this));
        rememberWall(it, wallPic);
        setHero(it.key(), label, it.title, logo, "", 0, null, wallPic);
        if (art && TextUtils.isEmpty(logo)) {
            final Object k = it.key();
            U.IO.execute(() -> {
                Context ac = getApplicationContext();
                String l = it.tmdbId > 0 ? Streaming.tmdbLogo(ac, it) : null;
                if (l == null) l = Streaming.logoByTitle(ac, it);
                final String found = l;
                if (found != null) U.MAIN.post(() -> { it.logo = found; applyHeroLogo(k, found); });
            });
        }
    }

    // --- streaming services (Nuvio Personalized folders)

    private void fillServices() {
        svcRow.removeAllViews();
        svcShowsCollection = false;
        if (svcSub != null) svcSub.setText(t(R.string.on_nuvio));
        if (prefs.getBoolean("svc_off", false)) return;
        int th = V.dp(63), tw = V.dp(112);
        if (collMode()) {
            List<NuvioCollections.Collection> list = NuvioCollections.cached(this, activeProfileId);
            NuvioCollections.Collection coll = NuvioCollections.find(list, prefs.getString(NuvioCollections.P_SRC, ""));
            // Not heard from Nuvio Beacon yet: the row waits for it. A collection that's gone: the services come back.
            if (coll != null || list == null) { fillCollection(coll, tw, th); return; }
        }
        if (chMode()) {
            String src = prefs.getString(NuvioCollections.P_SRC, "");
            // Not read yet: the row waits for it. An app (or its row) that's gone: the services come back.
            if (chRow == null || !src.equals(chRowSrc)) { fillChannel(null, tw, th); loadChannelRow(); return; }
            if (chRow.channel != null) { fillChannel(chRow, tw, th); return; }
        }
        if (svcHead != null) svcHead.setText(t(R.string.svc_header));
        prefetchServiceLogos();
        for (final String key : homeServiceKeys()) {
            if (LIVE_KEY.equals(key)) { addLiveTile(tw, th); continue; }
            final Streaming.Service sv = Streaming.find(key);
            final FrameLayout t = new FrameLayout(this);
            t.setTag(sv.key);
            t.setOnLongClickListener(v -> { svcMenu(sv.key, sv.name); return true; });
            t.setFocusable(true);
            t.setFocusableInTouchMode(true);
            t.setLayoutParams(new LinearLayout.LayoutParams(tw, th));
            V.round(t, 12);
            t.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[] {U.mix(sv.color, 0xFF000000, 0.55f), 0xFF08090C}));
            final TextView name = V.text(this, sv.name, 12, 800, V.TEXT);
            name.setGravity(Gravity.CENTER);
            name.setMaxLines(2);
            t.addView(name, U.flp(U.MATCH, U.WRAP, Gravity.CENTER, 4, 0, 4, 0));
            final ImageView cover = V.image(this, ImageView.ScaleType.CENTER_CROP);
            t.addView(cover, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            Img.load(this, sv.cover, tw, b -> { if (b != null) { cover.setImageBitmap(b); name.setVisibility(View.GONE); } });
            final ImageView gif = V.image(this, ImageView.ScaleType.CENTER_CROP);
            gif.setAlpha(0f);
            t.addView(gif, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            final View ring = new View(this);
            ring.setBackground(new V.Glow(11, 0f, 1));
            ring.setAlpha(0f);
            t.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            t.setContentDescription(sv.name);
            t.setOnFocusChangeListener((v, has) -> {
                t.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f)
                        .setDuration(170).setInterpolator(new DecelerateInterpolator()).start();
                ring.animate().alpha(has ? 1f : 0f).setDuration(150).start();
                V.tileGlow(t, has, 12, 1.08f);
                if (has) {
                    playGif(t, gif, Streaming.gif(sv.key), tw, th);
                    setHero("svc:" + sv.key, t(R.string.streaming_on_nuvio), sv.name, sv.logo,
                            t(R.string.svc_hero_sub), 0, null, svcArt(sv.hero));
                } else if (gifHost == t) {
                    stopGif();
                }
            });
            t.setOnClickListener(v -> openService(sv.key));
            addToRow(svcRow, t);
        }
        if (!Streaming.hidden(this).isEmpty() || liveHidden()) addPlusTile(tw, th);
    }

    // --- a Nuvio collection in the streaming row (Features > Streaming row > Choose a collection)

    /** The streaming row is set to a Nuvio collection rather than the streaming services. */
    private boolean collMode() {
        String src = prefs.getString(NuvioCollections.P_SRC, "");
        return !prefs.getBoolean("svc_off", false) && !TextUtils.isEmpty(src) && !HomeChannels.isChannel(src);
    }

    /** The streaming row is set to a row another app publishes to the Home screen (SmartTube's Recommended, say). */
    private boolean chMode() {
        return !prefs.getBoolean("svc_off", false) && HomeChannels.isChannel(prefs.getString(NuvioCollections.P_SRC, ""));
    }

    // --- another app's Home screen row in the streaming row (Features > Streaming row > Apps on the Home screen)

    private TextView svcSub;          // "on Nuvio" next to the streaming row's heading
    private HomeChannels.Row chRow;   // last read, for chRowSrc
    private String chRowSrc, chSig = "";

    /** Reads the chosen row from the TV provider and redraws the streaming row if anything in it changed. */
    private void loadChannelRow() {
        if (!chMode()) return;
        final String src = prefs.getString(NuvioCollections.P_SRC, "");
        final int max = U.lowMem(this) ? HomeChannels.MAX_LOW_MEM : HomeChannels.MAX;
        final Context ac = getApplicationContext();
        U.IO.execute(() -> {
            final HomeChannels.Row r = HomeChannels.load(ac, src, max);
            final String sig = src + "@" + r.sig();
            U.MAIN.post(() -> {
                if (isFinishing() || !src.equals(prefs.getString(NuvioCollections.P_SRC, ""))) return;
                if (sig.equals(chSig) && src.equals(chRowSrc)) return; // nothing new
                chSig = sig;
                chRow = r;
                chRowSrc = src;
                if (chMode()) refillServicesKeepingFocus();
            });
        });
    }

    /** The row's titles. [row] null: not read yet. */
    private void fillChannel(HomeChannels.Row row, int tw, int th) {
        svcShowsCollection = true;
        svcDrawnFor = activeProfileId;
        if (svcHead != null) {
            String title = row != null && row.channel != null ? row.channel.name : prefs.getString(NuvioCollections.P_SRC_TITLE, "");
            svcHead.setText(TextUtils.isEmpty(title) ? t(R.string.svc_header) : title);
        }
        // "on SmartTube", not "on Nuvio"
        if (svcSub != null) svcSub.setText(row != null && row.channel != null ? t(R.string.on_app, row.channel.app) : "");
        // Live TV belongs to the streaming services view only.
        if (row != null && row.channel != null) {
            for (Nuvio.Item it : row.items) addChannelTile(row.channel, it, tw, th);
            if (row.more > 0) addMoreTile(row, tw, th);
        }
    }

    private void addChannelTile(final HomeChannels.Channel ch, final Nuvio.Item it, int tw, int th) {
        // 16:9, 3:2 and 4:3 pictures as wide as a service tile; square and poster ones square
        final int w = it.posterAspect <= 2 ? tw : th;
        final FrameLayout t = new FrameLayout(this);
        t.setTag("ch:" + it.key());
        t.setOnLongClickListener(v -> { pickSvcRow(); return true; });
        t.setFocusable(true);
        t.setFocusableInTouchMode(true);
        t.setLayoutParams(new LinearLayout.LayoutParams(w, th));
        V.round(t, 12);
        t.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {0xFF20242E, 0xFF08090C}));
        final TextView name = V.text(this, it.title, 11, 800, V.TEXT);
        name.setGravity(Gravity.CENTER);
        name.setMaxLines(2);
        t.addView(name, U.flp(U.MATCH, U.WRAP, Gravity.CENTER, 4, 0, 4, 0));
        final ImageView cover = V.image(this, ImageView.ScaleType.CENTER_CROP);
        t.addView(cover, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        Img.load(this, it.cardArt(), w, b -> { if (b != null) { cover.setImageBitmap(b); name.setVisibility(View.GONE); } });
        final View ring = new View(this);
        ring.setBackground(new V.Glow(11, 0f, 1));
        ring.setAlpha(0f);
        t.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        t.setContentDescription(it.title);
        t.setOnFocusChangeListener((v, has) -> {
            t.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f)
                    .setDuration(170).setInterpolator(new DecelerateInterpolator()).start();
            ring.animate().alpha(has ? 1f : 0f).setDuration(150).start();
            V.tileGlow(t, has, 12, 1.08f);
            if (has) {
                if (gifHost != null) stopGif();
                String line = !TextUtils.isEmpty(it.episode) ? it.episode : t(R.string.opens_in, ch.app);
                setHero("ch:" + it.key(), ch.title(), it.title, null, line, it.progress(), null, svcArt(it.art()));
            }
        });
        t.setOnClickListener(v -> Nuvio.open(this, it));
        addToRow(svcRow, t);
    }

    /**
     * Last tile when the app has more titles than the row shows: the first hidden title's picture, darker toward
     * the right, with "See all ›" on the right. Opens the app (at that row when it links to it), which starts from
     * the first title, hence "all" rather than a count (Anthony, Dec 15: SmartTube keeps loading more anyway).
     */
    private void addMoreTile(final HomeChannels.Row row, int tw, int th) {
        final HomeChannels.Channel ch = row.channel;
        final FrameLayout t = new FrameLayout(this);
        t.setTag("ch:more");
        t.setOnLongClickListener(v -> { pickSvcRow(); return true; });
        t.setFocusable(true);
        t.setFocusableInTouchMode(true);
        t.setLayoutParams(new LinearLayout.LayoutParams(tw, th));
        V.round(t, 12);
        t.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {0xFF20242E, 0xFF08090C}));
        final ImageView pic = V.image(this, ImageView.ScaleType.CENTER_CROP);
        t.addView(pic, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        final String art = row.moreArt.isEmpty() ? null : row.moreArt.get(0);
        if (art != null) Img.load(this, art, tw, b -> { if (b != null) pic.setImageBitmap(b); });
        View shade = new View(this);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] {0x730A0A10, 0xD90A0A10}));
        t.addView(shade, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        TextView label = V.text(this, t(R.string.see_all), 12, 800, V.TEXT);
        label.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        t.addView(label, U.flp(U.WRAP, U.WRAP, Gravity.END | Gravity.CENTER_VERTICAL, 0, 0, 7, 0));
        final View ring = new View(this);
        ring.setBackground(new V.Glow(11, 0f, 1));
        ring.setAlpha(0f);
        t.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        final String desc = t(R.string.see_all_in, ch.app);
        t.setContentDescription(desc);
        t.setOnFocusChangeListener((v, has) -> {
            t.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f)
                    .setDuration(170).setInterpolator(new DecelerateInterpolator()).start();
            ring.animate().alpha(has ? 1f : 0f).setDuration(150).start();
            V.tileGlow(t, has, 12, 1.08f);
            if (has) {
                if (gifHost != null) stopGif();
                setHero("ch:more:" + ch.src(), ch.title(), desc, null, t(R.string.opens_in, ch.app), 0, null, svcArt(art));
            }
        });
        t.setOnClickListener(v -> HomeChannels.open(this, ch));
        addToRow(svcRow, t);
    }

    /** Lists the rows apps publish to the Home screen, to pick one for the streaming row. */
    void chooseChannel() {
        final Context ac = getApplicationContext();
        U.IO.execute(() -> {
            final List<HomeChannels.Channel> list = HomeChannels.list(ac);
            U.MAIN.post(() -> {
                if (isFinishing()) return;
                if (list.isEmpty()) { Toast.makeText(this, t(R.string.home_rows_none), Toast.LENGTH_LONG).show(); return; }
                String cur = chMode() ? prefs.getString(NuvioCollections.P_SRC, "") : "";
                ActionSheet sh = new ActionSheet(this, t(R.string.home_rows));
                for (final HomeChannels.Channel c : list) {
                    sh.add((c.src().equals(cur) ? "\u2713 " : "") + c.title(), Icon.APPS, () -> setSvcRow(false, c.src(), c.title()));
                }
                sh.show();
            });
        });
    }

    /** The collection's folders. [coll] null: Nuvio Beacon hasn't answered yet. */
    private void fillCollection(NuvioCollections.Collection coll, int tw, int th) {
        svcShowsCollection = true;
        svcDrawnFor = activeProfileId;
        if (svcHead != null) {
            String title = coll != null ? coll.title : prefs.getString(NuvioCollections.P_SRC_TITLE, "");
            svcHead.setText(TextUtils.isEmpty(title) ? t(R.string.svc_header) : title);
        }
        // Live TV belongs to the streaming services view only.
        if (coll != null) for (NuvioCollections.Folder f : coll.folders) addFolderTile(coll, f, tw, th);
    }

    private void addFolderTile(final NuvioCollections.Collection coll, final NuvioCollections.Folder f, int tw, int th) {
        final int w = f.landscape() ? tw : th;   // landscape folders as wide as a service tile, square and poster ones square
        final FrameLayout t = new FrameLayout(this);
        t.setTag("f:" + f.id);
        t.setOnLongClickListener(v -> { pickSvcRow(); return true; });
        t.setFocusable(true);
        t.setFocusableInTouchMode(true);
        t.setLayoutParams(new LinearLayout.LayoutParams(w, th));
        V.round(t, 12);
        t.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {0xFF20242E, 0xFF08090C}));
        // No picture (or until it loads): the emoji and/or the name.
        final LinearLayout label = U.col(this);
        label.setGravity(Gravity.CENTER);
        if (!TextUtils.isEmpty(f.emoji)) label.addView(V.text(this, f.emoji, f.hideTitle ? 24 : 18, 400, V.TEXT));
        if (!f.hideTitle || TextUtils.isEmpty(f.emoji)) {
            TextView name = V.text(this, f.title, 11, 800, V.TEXT);
            name.setGravity(Gravity.CENTER);
            name.setMaxLines(2);
            label.addView(name);
        }
        t.addView(label, U.flp(U.MATCH, U.WRAP, Gravity.CENTER, 4, 0, 4, 0));
        final ImageView cover = V.image(this, ImageView.ScaleType.CENTER_CROP);
        t.addView(cover, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        if (!TextUtils.isEmpty(f.cover)) {
            Img.load(this, f.cover, w, b -> { if (b != null) { cover.setImageBitmap(b); label.setVisibility(View.GONE); } });
        }
        final ImageView gif = V.image(this, ImageView.ScaleType.CENTER_CROP);
        gif.setTag("gif");
        gif.setAlpha(0f);
        t.addView(gif, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        final View ring = new View(this);
        ring.setBackground(new V.Glow(11, 0f, 1));
        ring.setAlpha(0f);
        t.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        t.setContentDescription(f.title);
        t.setOnFocusChangeListener((v, has) -> {
            t.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f)
                    .setDuration(170).setInterpolator(new DecelerateInterpolator()).start();
            ring.animate().alpha(has ? 1f : 0f).setDuration(150).start();
            V.tileGlow(t, has, 12, 1.08f);
            if (has) {
                // Reduced memory mode keeps the still cover (no animated focus GIF).
                playGif(t, gif, U.lowMem(this) ? null : f.gif, w, th);
                setHero("coll:" + coll.id + "/" + f.id, coll.title, f.title, f.logo,
                        t(R.string.coll_hero_sub), 0, null, svcArt(f.backdrop != null ? f.backdrop : f.cover));
            } else if (gifHost == t) {
                stopGif();
            }
        });
        t.setOnClickListener(v -> {
            if (!NuvioCollections.open(this, coll.id, f.id)) Toast.makeText(this, t(R.string.coll_failed), Toast.LENGTH_SHORT).show();
        });
        addToRow(svcRow, t);
    }

    /** Asks Nuvio Beacon for the profile's collections (at most every few minutes) and redraws the row if they changed. */
    private void loadCollections() {
        if (!collMode()) return;
        NuvioCollections.refresh(this, activeProfileId, r -> {
            if (r != null && r.changed && collMode() && !isFinishing()) refillServicesKeepingFocus();
        });
    }

    /** After a profile switch: a row showing a collection shows the new profile's (its own choice, from its own list). */
    private void syncCollectionProfile() {
        if (svcShowsCollection ? svcDrawnFor != activeProfileId : collMode() || chMode()) refillServicesKeepingFocus();
    }

    /** Redraws the streaming row; focus stays on the same tile when it was in the row. */
    private void refillServicesKeepingFocus() {
        if (svcRow == null || picturesFreed) return;
        View f = getCurrentFocus();
        Object tag = f != null && f.getParent() == svcRow ? f.getTag() : null;
        int idx = f != null && f.getParent() == svcRow ? svcRow.indexOfChild(f) : -1;
        fillServices();
        stopAtEdges(svcRow);
        if (idx < 0 || svcRow.getChildCount() == 0) return;
        View target = null;
        for (int i = 0; i < svcRow.getChildCount(); i++) if (tag != null && tag.equals(svcRow.getChildAt(i).getTag())) target = svcRow.getChildAt(i);
        if (target == null) target = svcRow.getChildAt(Math.min(idx, svcRow.getChildCount() - 1));
        final View tf = target;
        tf.post(tf::requestFocus);
    }

    /** What Features > Streaming row shows: Off, Streaming services, or the collection's name. */
    String svcRowLabel() {
        if (prefs.getBoolean("svc_off", false)) return t(R.string.off);
        if (!collMode() && !chMode()) return t(R.string.svc_header);
        String title = prefs.getString(NuvioCollections.P_SRC_TITLE, "");
        return TextUtils.isEmpty(title) ? t(R.string.collection) : title;
    }

    private void pickSvcRow() {
        boolean off = prefs.getBoolean("svc_off", false), coll = collMode(), chan = chMode();
        ActionSheet sh = new ActionSheet(this, t(R.string.svc_row));
        sh.add((off ? "\u2713 " : "") + t(R.string.off), Icon.EYE, () -> setSvcRow(true, null, null));
        sh.add((!off && !coll && !chan ? "\u2713 " : "") + t(R.string.svc_header), Icon.NUVIO, () -> setSvcRow(false, "", ""));
        sh.add((coll ? "\u2713 " + svcRowLabel() + "  \u00b7  " : "") + t(R.string.choose_collection), Icon.APPS, this::chooseCollection);
        sh.add((chan ? "\u2713 " + svcRowLabel() + "  \u00b7  " : "") + t(R.string.home_rows), Icon.APPS, this::chooseChannel);
        sh.show();
    }

    /** Lists the active Nuvio Beacon profile's collections (fresh from the account) to pick one for the streaming row. */
    void chooseCollection() {
        Toast.makeText(this, t(R.string.coll_loading), Toast.LENGTH_SHORT).show();
        NuvioCollections.fetch(this, true, true, r -> {
            if (isFinishing()) return;
            if (r == null) { Toast.makeText(this, t(R.string.coll_failed), Toast.LENGTH_LONG).show(); return; }
            if (r.list.isEmpty()) { Toast.makeText(this, t(R.string.coll_none), Toast.LENGTH_LONG).show(); return; }
            String cur = collMode() ? prefs.getString(NuvioCollections.P_SRC, "") : "";
            ActionSheet sh = new ActionSheet(this, t(R.string.choose_collection));
            for (final NuvioCollections.Collection c : r.list) {
                String name = TextUtils.isEmpty(c.title) ? t(R.string.collection) : c.title;
                sh.add((c.id.equals(cur) ? "\u2713 " : "") + name, Icon.APPS, () -> setSvcRow(false, c.id, c.title));
            }
            sh.show();
            if (r.changed && collMode()) refillServicesKeepingFocus();
        });
    }

    /** Off, the streaming services (src "") or a collection (its id and name). */
    void setSvcRow(boolean off, String src, String title) {
        boolean wasOff = prefs.getBoolean("svc_off", false);
        SharedPreferences.Editor e = prefs.edit();
        if (!off) e.putString(NuvioCollections.P_SRC, src).putString(NuvioCollections.P_SRC_TITLE, title == null ? "" : title);
        e.putBoolean("svc_off", off);
        if (wasOff != off) reopenMenu = true; // the row appears or disappears: Home is rebuilt and the menu reopened
        e.apply();
        refreshMenuValues();
    }

    /** The Live TV tile's key in the streaming row (it isn't a Nuvio service, so its place and hiding are kept apart). */
    private static final String LIVE_KEY = "live";

    private boolean liveHidden() { return prefs.getBoolean("live_hidden", false); }

    /** The keys of the tiles shown in the streaming row, in order: Live TV (unless hidden) at its saved place. */
    private List<String> homeServiceKeys() {
        List<String> out = new ArrayList<>();
        for (Streaming.Service sv : Streaming.visible(this)) out.add(sv.key);
        if (!liveHidden()) out.add(Math.max(0, Math.min(prefs.getInt("live_pos", 0), out.size())), LIVE_KEY);
        return out;
    }

    /** Saves a new order for the streaming row, Live TV included. */
    private void saveHomeServiceOrder(List<String> order) {
        List<String> rest = new ArrayList<>(order);
        int live = rest.indexOf(LIVE_KEY);
        if (live >= 0) { rest.remove(live); prefs.edit().putInt("live_pos", live).apply(); }
        Streaming.setVisibleOrder(this, rest);
    }

    private void addPlusTile(int tw, int th) {
        final FrameLayout t = new FrameLayout(this);
        t.setTag("+");
        t.setFocusable(true);
        t.setFocusableInTouchMode(true);
        t.setLayoutParams(new LinearLayout.LayoutParams(tw, th));
        V.round(t, 12);
        t.setBackground(V.glass(V.GLASS, 12, V.LINE));
        Icon plus = new Icon(this, Icon.PLUS);
        plus.setColor(V.TEXT);
        t.addView(plus, new FrameLayout.LayoutParams(V.dp(22), V.dp(22), Gravity.CENTER));
        final View ring = new View(this);
        ring.setBackground(new V.Glow(11, 0f, 1));
        ring.setAlpha(0f);
        t.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        t.setContentDescription(t(R.string.add_svc_back));
        t.setOnFocusChangeListener((v, has) -> {
            t.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f)
                    .setDuration(170).setInterpolator(new DecelerateInterpolator()).start();
            ring.animate().alpha(has ? 1f : 0f).setDuration(150).start();
                V.tileGlow(t, has, 12, 1.08f);
        });
        t.setOnClickListener(v -> hiddenMenu());
        addToRow(svcRow, t);
    }

    private void hiddenMenu() {
        final List<Streaming.Service> hid = new ArrayList<>();
        java.util.Set<String> h = Streaming.hidden(this);
        if (!svcShowsCollection) for (Streaming.Service s : Streaming.ordered(this)) if (h.contains(s.key)) hid.add(s);
        final boolean live = liveHidden();
        if (hid.isEmpty() && !live) return;
        ActionSheet sheet = new ActionSheet(this, t(R.string.add_back_home));
        if (hid.size() + (live ? 1 : 0) > 1) sheet.add(t(R.string.add_all), Icon.PLUS, () -> {
            Streaming.showAll(this);
            prefs.edit().putBoolean("live_hidden", false).apply();
            refreshServices(null);
        });
        if (live) sheet.add(t(R.string.live_tv), Icon.PLUS, () -> { prefs.edit().putBoolean("live_hidden", false).apply(); refreshServices(LIVE_KEY); });
        for (final Streaming.Service s : hid) sheet.add(s.name, Icon.PLUS, () -> { Streaming.setHidden(this, s.key, false); refreshServices(s.key); });
        sheet.show();
    }

    /** Rebuilds the streaming row and puts focus on the tile with this key (or the first tile). */
    private void refreshServices(final String focusKey) {
        fillServices();
        stopAtEdges(svcRow);
        U.MAIN.post(() -> {
            View target = null;
            for (int i = 0; i < svcRow.getChildCount(); i++) {
                View c = svcRow.getChildAt(i);
                if (focusKey != null && focusKey.equals(c.getTag())) { target = c; break; }
            }
            if (target == null && svcRow.getChildCount() > 0) target = svcRow.getChildAt(0);
            if (target != null) target.requestFocus();
        });
    }

    // ------------------------------------------------------------------ rearrange (apps and streaming tiles)

    private View rearrangeView;
    private LinearLayout rearrangeRow;
    private long rearrangeAt;

    private boolean movable(View c) {
        return c != null && c.getTag() instanceof String && !"+".equals(c.getTag());
    }

    /** Pick the tile up: Left/Right slide it along its row, OK puts it down, Back puts everything back. */
    private void startRearrange(LinearLayout row, final String tag) {
        View target = null;
        for (int i = 0; i < row.getChildCount(); i++) if (tag.equals(row.getChildAt(i).getTag())) target = row.getChildAt(i);
        if (target == null) return;
        rearrangeRow = row;
        rearrangeView = target;
        rearrangeAt = System.currentTimeMillis();
        target.requestFocus();
        liftTile(target, true);
        showRearrangeHint(row);
    }

    private View rearrangeHint;

    /**
     * The "how to move it" bubble, in the menu colours (solid, from the surface setting) with the keys in the theme
     * colour. It floats just above the row being rearranged so every tile in it stays in view.
     */
    private void showRearrangeHint(final LinearLayout row) {
        hideRearrangeHint();
        int ac = V.accent();
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
        String[][] parts = {{t(R.string.rh_lr), t(R.string.rh_move)}, {t(R.string.rh_ok), t(R.string.rh_place)}, {t(R.string.rh_back), t(R.string.rh_cancel)}};
        for (String[] p : parts) {
            int st = sb.length();
            sb.append(p[0]);
            sb.setSpan(new android.text.style.ForegroundColorSpan(ac), st, sb.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.append(p[1]);
        }
        TextView t = V.text(this, "", 11, 600, V.TEXT);
        t.setText(sb);
        t.setSingleLine(true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(V.dp(14), V.dp(8), V.dp(14), V.dp(8));
        t.setBackground(V.shape(V.MENU_PANEL, 14, V.MENU_PANEL_LINE));
        t.setElevation(V.dpf(6));
        t.setAlpha(0f);
        rearrangeHint = t;
        root.addView(t, new FrameLayout.LayoutParams(U.WRAP, U.WRAP, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        t.post(() -> {
            if (rearrangeHint != t) return;
            int[] r = new int[2], o = new int[2];
            row.getLocationInWindow(r);
            root.getLocationInWindow(o);
            // clear the lifted tile, and the circle dock's name label that floats above it
            int gap = V.dp(row == appsRow && appCircle ? 30 : 14);
            t.setTranslationY(Math.max(V.dp(8), r[1] - o[1] - gap - t.getHeight()));
            t.animate().alpha(1f).setDuration(160).start();
        });
    }

    private void hideRearrangeHint() {
        final View t = rearrangeHint;
        rearrangeHint = null;
        if (t == null) return;
        t.animate().cancel();
        t.animate().alpha(0f).setDuration(120).withEndAction(() -> root.removeView(t)).start();
    }

    private void liftTile(final View v, boolean up) {
        v.animate().cancel();
        v.animate().scaleX(up ? 1.18f : 1.08f).scaleY(up ? 1.18f : 1.08f).translationY(up ? -V.dpf(5) : 0).setDuration(150).start();
    }

    private boolean handleRearrangeKey(KeyEvent e) {
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (down) slideTile(k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
            return true;
        }
        if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) return true;
        if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER || k == KeyEvent.KEYCODE_BUTTON_A) {
            // the OK press that chose "Rearrange" is still ending: ignore it
            if (!down && System.currentTimeMillis() - rearrangeAt > 450) endRearrange(true);
            return true;
        }
        if (k == KeyEvent.KEYCODE_BACK) {
            if (!down) endRearrange(false);
            return true;
        }
        return false;
    }

    private void slideTile(int dir) {
        LinearLayout row = rearrangeRow;
        View v = rearrangeView;
        int i = row.indexOfChild(v), j = i + dir;
        if (j < 0 || j >= row.getChildCount() || !movable(row.getChildAt(j))) return;
        // Move the neighbour round the lifted tile instead of taking the lifted tile out of the row: removing the
        // focused view would hand the selection to the first thing on screen (the beacon menu) for a moment.
        View w = row.getChildAt(j);
        ViewGroup.LayoutParams lp = w.getLayoutParams();
        row.removeView(w);
        row.addView(w, i, lp);
        if (!v.isFocused()) v.requestFocus();
        // The selection never changes hands, so the row doesn't scroll by itself: once the swap is laid out, ask it
        // to bring the lifted tile back to its usual spot, or it slides off the edge of the screen.
        v.post(() -> { if (rearrangeView == v) v.requestRectangleOnScreen(new android.graphics.Rect(0, 0, v.getWidth(), v.getHeight())); });
        liftTile(v, true);
        Sfx.move(1.3f);
    }

    private void endRearrange(boolean save) {
        final View v = rearrangeView;
        final LinearLayout row = rearrangeRow;
        if (v == null || row == null) return;
        rearrangeView = null;
        rearrangeRow = null;
        hideRearrangeHint();
        final String tag = (String) v.getTag();
        List<String> order = new ArrayList<>();
        for (int i = 0; i < row.getChildCount(); i++) if (movable(row.getChildAt(i))) order.add((String) row.getChildAt(i).getTag());
        if (save) {
            if (row == svcRow) saveHomeServiceOrder(order);
            else {
                List<String> cur = Apps.pins(this, apps);
                for (String p : cur) if (!order.contains(p)) order.add(p); // uninstalled pins stay, at the end
                if (!order.equals(cur)) {
                    // saving the pins reloads the apps and rebuilds the dock: keep the selection on the tile just placed
                    pendingFocusPkg = tag;
                    Apps.savePins(this, order);
                }
            }
        }
        if (save && row == svcRow) {
            // the tiles already sit in the saved order: just put this one down, so the selection never leaves it
            liftTile(v, false);
            stopAtEdges(svcRow);
            if (!v.isFocused()) v.requestFocus();
            return;
        }
        // rebuild from what's saved (this also puts everything back when cancelled)
        if (row == svcRow) { fillServices(); stopAtEdges(svcRow); } else { fillApps(); stopAtEdges(appsRow); }
        U.MAIN.post(() -> {
            for (int i = 0; i < row.getChildCount(); i++) if (tag.equals(row.getChildAt(i).getTag())) { row.getChildAt(i).requestFocus(); break; }
        });
    }

    /** Long-press sheet for a streaming row tile (a Nuvio service, or Live TV when key is LIVE_KEY). */
    private void svcMenu(final String key, String title) {
        List<String> l = homeServiceKeys();
        final int at = l.indexOf(key);
        ActionSheet sheet = new ActionSheet(this, title);
        if (l.size() > 1 && at >= 0 && !svcShowsCollection) sheet.add(t(R.string.rearrange), Icon.APPS, () -> startRearrange(svcRow, key));
        final String next = at >= 0 && at + 1 < l.size() ? l.get(at + 1) : at > 0 ? l.get(at - 1) : null;
        if (svcShowsCollection) sheet.add(t(R.string.svc_row), Icon.EYE, this::pickSvcRow);
        sheet.add(t(R.string.hide_home), Icon.UNPIN, () -> {
            if (LIVE_KEY.equals(key)) {
                // keep its place for when it comes back
                prefs.edit().putBoolean("live_hidden", true).putInt("live_pos", Math.max(0, at)).apply();
            } else {
                // remember where Live TV sits among the other tiles once this one is gone
                int live = l.indexOf(LIVE_KEY);
                if (live > at && at >= 0) prefs.edit().putInt("live_pos", live - 1).apply();
                Streaming.setHidden(this, key, true);
            }
            refreshServices(next);
        });
        sheet.show();
    }

    private void addLiveTile(int tw, int th) {
        final FrameLayout t = new FrameLayout(this);
        t.setTag(LIVE_KEY);
        t.setOnLongClickListener(v -> { svcMenu(LIVE_KEY, t(R.string.live_tv)); return true; });
        t.setFocusable(true);
        t.setFocusableInTouchMode(true);
        t.setLayoutParams(new LinearLayout.LayoutParams(tw, th));
        V.round(t, 12);
        // The Live TV app's banner: the red live dot in pulse rings on navy, "live tv" beside it.
        t.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {0xFF182C3C, 0xFF0A1118}));
        Bitmap art = null;
        try (java.io.InputStream in = getAssets().open("live-tv-tile.png")) {
            art = android.graphics.BitmapFactory.decodeStream(in); // small, bundled: decoded here so the tile never flashes empty
        } catch (Exception ignored) {}
        if (art != null) {
            ImageView iv = V.image(this, ImageView.ScaleType.CENTER_CROP);
            iv.setImageBitmap(art);
            t.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        } else {
            TextView name = V.text(this, t(R.string.live_tv), 13, 800, V.TEXT);
            name.setSingleLine(true);
            t.addView(name, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        }
        final ImageView gif = V.image(this, ImageView.ScaleType.CENTER_CROP);
        gif.setTag("gif");
        gif.setAlpha(0f);
        t.addView(gif, new FrameLayout.LayoutParams(-1, -1));
        final View ring = new View(this);   // on top, so the outline is never hidden by the animation
        ring.setBackground(new V.Glow(11, 0f, 1));
        ring.setAlpha(0f);
        t.addView(ring, new FrameLayout.LayoutParams(-1, -1));
        t.setContentDescription(t(R.string.live_guide));
        t.setOnFocusChangeListener((v, has) -> {
            t.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f)
                    .setDuration(170).setInterpolator(new DecelerateInterpolator()).start();
            ring.animate().alpha(has ? 1f : 0f).setDuration(150).start();
                V.tileGlow(t, has, 12, 1.08f);
            if (has) {
                playGif(t, gif, "asset:live-tv-hover-v3.webp", tw, th); // the live dot grows, rings fire out, "live tv" statics away, the dot shrinks away
                setHero("svc:live", t(R.string.live_tv), t(R.string.tv_guide), LIVE_LOGO,
                        t(R.string.live_hero_sub), 0, null, svcArt(LIVE_BACKDROP));
            } else if (gifHost == t) {
                stopGif();
            }
        });
        t.setOnClickListener(v -> startActivity(new Intent(this, GuideActivity.class)));
        addToRow(svcRow, t);
    }

    private void playGif(final View host, final ImageView target, String url, int w, int h) {
        stopGif();
        gifHost = host;
        if (url == null) return;
        Anim.load(this, url, w, h, d -> {
            if (gifHost != host || !host.hasFocus() || d == null) return;
            target.setImageDrawable(d);
            if (d instanceof AnimatedImageDrawable) { gifPlaying = (AnimatedImageDrawable) d; gifPlaying.start(); }
            target.animate().alpha(1f).setDuration(220).start();
        });
    }

    private void stopGif() {
        if (gifPlaying != null) { try { gifPlaying.stop(); } catch (Throwable ignored) {} gifPlaying = null; }
        if (gifHost != null) {
            ViewGroup gh = (ViewGroup) gifHost;
            View g = gh.getChildAt(2);
            for (int i = 0; i < gh.getChildCount(); i++) if ("gif".equals(gh.getChildAt(i).getTag())) g = gh.getChildAt(i);
            if (g instanceof ImageView) { g.animate().alpha(0f).setDuration(150).start(); final ImageView gi = (ImageView) g; g.postDelayed(() -> { if (gifHost == null || gifHost != gi.getParent()) gi.setImageDrawable(null); }, 200); }
        }
        gifHost = null;
    }

    private void openService(String key) {
        Streaming.Service s = Streaming.find(key);
        if (!Streaming.canBrowse(this, s)) { Apps.launchPackage(this, U.nuvio()); return; }
        startActivity(new Intent(this, ServiceActivity.class).putExtra("service", key));
    }

    // --- apps (pinned) + All apps

    /** All apps arrow: its size and the gap between it and the dock (dp). */
    private static final float ARROW = 20, ARROW_GAP = 13;

    /** Put the All apps arrow just left of the dock, centred on it. It is not part of the row, so it never shifts the centring. */
    private void placeDockArrow() {
        if (dockArrow == null || dockBox == null || appsRow == null) return;
        View first = appsRow.getChildCount() > 0 ? appsRow.getChildAt(0) : null;
        // With nothing pinned the row is just the All apps button, which says so itself.
        if (first == null || first.getTag() == null || appsRow.getWidth() == 0) { dockArrow.setVisibility(View.INVISIBLE); return; }
        int[] row = new int[2], box = new int[2];
        appsRow.getLocationOnScreen(row);
        dockBox.getLocationOnScreen(box);
        // Circle and Cards: the dock is the row's own background. Pill: no background, so the first pill is the edge.
        boolean pill = !appCircle && !appCards;
        float x = row[0] + (pill ? first.getLeft() : 0);
        float cy = row[1] + (pill ? first.getTop() + first.getHeight() / 2f : appsRow.getHeight() / 2f);
        int size = V.dp(ARROW);
        float left = x - V.dp(ARROW_GAP) - size;
        dockArrowY = cy - box[1] - size / 2f;
        dockArrow.setTranslationX(left - box[0]);
        if (dockArrowNod == null || !dockArrowNod.isRunning()) dockArrow.setTranslationY(dockArrowY);
        // Scrolled off (a long row that starts at the left edge and has scrolled): hide it rather than draw it half off screen.
        dockArrow.setVisibility(left >= 0 ? View.VISIBLE : View.INVISIBLE);
    }

    /** Faint white while the dock isn't selected; theme colour plus three small nods down while it is. */
    private void paintDockArrow() {
        if (dockArrow == null || appsRow == null) return;
        boolean on = appsRow.hasFocus();
        boolean was = dockArrow.getTag() == Boolean.TRUE;
        dockArrow.setTag(on);
        dockArrow.setColor(on ? V.accent() : U.alpha(V.TEXT, 0.5f));
        if (on == was) return;
        if (dockArrowNod != null) dockArrowNod.cancel();
        dockArrow.setTranslationY(dockArrowY);
        if (!on) return;
        dockArrowNod = android.animation.ObjectAnimator.ofFloat(dockArrow, View.TRANSLATION_Y, dockArrowY, dockArrowY + V.dp(4), dockArrowY);
        dockArrowNod.setDuration(650);
        dockArrowNod.setRepeatCount(2);
        dockArrowNod.setStartDelay(120);
        dockArrowNod.start();
    }

    /** Circle style: put the name label above the focused icon, kept inside the dock. */
    private void placeDockLabel(final View it, final String name) {
        if (dockLabel == null) return;
        dockLabel.setText(name);
        dockLabel.setVisibility(View.VISIBLE);
        dockLabel.post(() -> {
            int[] a = new int[2], b = new int[2], c = new int[2];
            it.getLocationOnScreen(a);
            dockBox.getLocationOnScreen(b);
            appsRow.getLocationOnScreen(c);
            float centre = a[0] - b[0] + it.getWidth() / 2f;
            float w = dockLabel.getWidth();
            float left = centre - w / 2f;
            float dockL = c[0] - b[0], dockR = dockL + appsRow.getWidth();
            if (left + w > dockR) left = dockR - w;
            if (left < dockL) left = dockL;
            dockLabel.setTranslationX(left);
        });
    }

    private void fillApps() {
        appsRow.removeAllViews();
        appsRow.setTag(appCards ? CARD_GAP : 10f);
        final List<Apps.App> pins = pinned();
        // The apps band always takes the same 56dp whatever the style, row size or number of apps, so the rows above never move.
        if (appsRow.getParent() instanceof View && appsRow.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams fp = (FrameLayout.LayoutParams) appsRow.getLayoutParams();
            fp.topMargin = pins.isEmpty() ? 0 : appCircle ? V.dp(14) : appCards ? V.dp(CARD_TOP) : 0;
            fp.bottomMargin = pins.isEmpty() ? 0 : appCircle ? -V.dp(10) : appCards ? -V.dp(6) : 0;
        }
        appsRow.setMinimumHeight(appCards && !pins.isEmpty() ? V.dp(CARD_H + 2 * CARD_PAD) : appCircle && !pins.isEmpty() ? V.dp(52) : 0);
        if (appCircle || appCards) {
            appsRow.setGravity(Gravity.CENTER_VERTICAL);
        } else {
            // Pill: the row is at least as wide as the screen and its pills are centred inside it. When the pills (and their
            // names) are wider than the screen the row simply grows, so it starts at the left edge and scrolls instead.
            appsRow.setMinimumWidth(getResources().getDisplayMetrics().widthPixels);
            appsRow.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL);
        }
        if (appCards) {
            appsRow.setPadding(V.dp(CARD_PAD), V.dp(CARD_PAD), V.dp(CARD_PAD), V.dp(CARD_PAD));
            appsRow.setBackground(V.glass(V.GLASS_STRONG, 15, V.LINE));
        }
        if (appCircle) {
            appsRow.setPadding(V.dp(5), V.dp(5), V.dp(5), V.dp(5));
            appsRow.setBackground(V.glass(V.GLASS_STRONG, 20, V.LINE));
        }
        for (final Apps.App a : pins) {
            if (appCards) {
                final float cw = cardWidth(pins.size()), ch = cw * 9f / 16f;
                final int tw = V.dp(cw), th = V.dp(ch);
                final FrameLayout t = new FrameLayout(this);
                t.setFocusable(true);
                t.setFocusableInTouchMode(true);
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(tw, th);
                t.setLayoutParams(tp);
                V.round(t, 10);
                if (a.banner != null) {
                    t.setBackgroundColor(0xFF1A1C22);
                    ImageView iv = V.image(this, ImageView.ScaleType.CENTER_CROP);
                    iv.setImageDrawable(Apps.bannerFor(this, a, tw, th));
                    t.addView(iv, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
                } else {
                    t.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                            new int[] {U.mix(a.color, 0xFFFFFFFF, 0.1f), U.mix(a.color, 0xFF000000, 0.5f)}));
                    ImageView iv = V.image(this, ImageView.ScaleType.FIT_CENTER);
                    iv.setImageDrawable(a.icon);
                    int is = Math.round(th * 0.46f);
                    t.addView(iv, U.flp(is, is, Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, th * 0.10f / U.k, 0, 0));
                    TextView tv = V.text(this, a.label, 9.5f, 600, V.TEXT);
                    tv.setGravity(Gravity.CENTER);
                    V.ellipsize(tv);
                    t.addView(tv, U.flp(U.MATCH, U.WRAP, Gravity.BOTTOM, 4, 0, 4, 5));
                }
                if (a.sourceIcon != null) t.addView(Shortcuts.badge(this, a.sourceIcon, 16), U.flp(V.dp(16), V.dp(16), Gravity.TOP | Gravity.START, 4, 4, 0, 0));
                final View ring = new View(this);
                ring.setBackground(new V.Glow(9, 0f, 1));
                ring.setAlpha(0f);
                t.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
                t.setContentDescription(a.label);
                t.setTag(a.pkg);
                t.setOnFocusChangeListener((v, has) -> {
                    t.animate().scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f)
                            .setDuration(170).setInterpolator(new DecelerateInterpolator()).start();
                    ring.animate().alpha(has ? 1f : 0f).setDuration(150).start();
                    V.tileGlow(t, has, 10, 1.08f);
                });
                t.setOnClickListener(v -> Apps.launch(this, a));
                t.setOnLongClickListener(v -> { appMenu(a); return true; });
                t.setOnKeyListener((v, keyCode, ev) -> {
                    if (keyCode != KeyEvent.KEYCODE_DPAD_DOWN) return false;
                    if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0)
                        startActivity(new Intent(this, AllAppsActivity.class));
                    return true;
                });
                addToRow(appsRow, t);
                continue;
            }
            if (appCircle) {
                final FrameLayout it = new FrameLayout(this);
                it.setFocusable(true);
                it.setFocusableInTouchMode(true);
                it.setLayoutParams(new LinearLayout.LayoutParams(V.dp(42), V.dp(42)));
                ImageView ic = V.image(this, ImageView.ScaleType.CENTER_CROP);
                ic.setImageDrawable(a.icon);
                ic.setBackground(V.shape(V.GLASS_STRONG, 19, 0));
                V.circle(ic);
                it.addView(ic, new FrameLayout.LayoutParams(V.dp(38), V.dp(38), Gravity.CENTER));
                it.setContentDescription(a.label);
                it.setTag(a.pkg);
                it.setOnFocusChangeListener((v, has) -> {
                    it.setBackground(has ? new V.Glow(21, 0.14f, 0) : null);
                    it.animate().scaleX(has ? 1.15f : 1f).scaleY(has ? 1.15f : 1f).setDuration(160).start();
                    if (has) placeDockLabel(it, a.label);
                    else it.post(() -> { if (!appsRow.hasFocus() && dockLabel != null) dockLabel.setVisibility(View.INVISIBLE); });
                });
                it.setOnClickListener(v -> Apps.launch(this, a));
                it.setOnLongClickListener(v -> { appMenu(a); return true; });
                it.setOnKeyListener((v, keyCode, ev) -> {
                    if (keyCode != KeyEvent.KEYCODE_DPAD_DOWN) return false;
                    if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0)
                        startActivity(new Intent(this, AllAppsActivity.class));
                    return true;
                });
                addToRow(appsRow, it);
                continue;
            }
            LinearLayout p = V.pill(this, 42, 6, 16, V.ROW);
            ImageView ic = V.image(this, ImageView.ScaleType.CENTER_CROP);
            ic.setImageDrawable(a.icon);
            ic.setBackground(V.shape(V.GLASS_STRONG, 15, 0));
            V.circle(ic);
            p.addView(ic, new LinearLayout.LayoutParams(V.dp(30), V.dp(30)));
            p.addView(V.text(this, a.label, 11.5f, 600, V.TEXT), lp(U.WRAP, U.WRAP, 10, 0, 0, 0));
            p.setContentDescription(a.label);
            p.setTag(a.pkg);
            p.setOnClickListener(v -> Apps.launch(this, a));
            p.setOnLongClickListener(v -> { appMenu(a); return true; });
            p.setOnKeyListener((v, keyCode, ev) -> {
                if (keyCode != KeyEvent.KEYCODE_DPAD_DOWN) return false;
                if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0)
                    startActivity(new Intent(this, AllAppsActivity.class));
                return true; // Down on the bottom row never goes anywhere else
            });
            addToRow(appsRow, p);
        }
        // The All apps button only remains when nothing is pinned (the row needs something to focus).
        if (appsRow.getChildCount() > 0) {
            ((ViewGroup.MarginLayoutParams) appsRow.getChildAt(appsRow.getChildCount() - 1).getLayoutParams()).rightMargin = 0;
        }
        if (appsRow.getChildCount() > 0) return;
        if (appCircle || appCards) { appsRow.setBackground(null); appsRow.setPadding(V.dp(EDGE), V.dp(6), V.dp(EDGE), V.dp(8)); }
        LinearLayout all = V.pill(this, 42, 6, 18);
        FrameLayout dot = new FrameLayout(this);
        dot.setBackground(V.shape(0x24FFFFFF, 15, 0));
        Icon g = new Icon(this, Icon.GRID4);
        dot.addView(g, U.flp(V.dp(13), V.dp(13), Gravity.CENTER));
        all.addView(dot, new LinearLayout.LayoutParams(V.dp(30), V.dp(30)));
        all.addView(V.text(this, t(R.string.all_apps), 11.5f, 600, V.TEXT), lp(U.WRAP, U.WRAP, 10, 0, 0, 0));
        V.tint(all, V.TEXT);
        all.setOnClickListener(v -> startActivity(new Intent(this, AllAppsActivity.class)));
        all.setOnKeyListener((v, keyCode, ev) -> {
            if (keyCode != KeyEvent.KEYCODE_DPAD_DOWN) return false;
            if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0)
                startActivity(new Intent(this, AllAppsActivity.class));
            return true;
        });
        addToRow(appsRow, all);
    }

    /** Pinned apps, in the order you set (Pin to Home adds to the end; Move left / right reorders). */
    private List<Apps.App> pinned() {
        return Apps.pinned(this, apps);
    }

    private void appMenu(final Apps.App a) {
        final List<Apps.App> pins = pinned();
        int at = -1;
        for (int i = 0; i < pins.size(); i++) if (pins.get(i).pkg.equals(a.pkg)) at = i;
        ActionSheet sheet = new ActionSheet(this, a.label).add(t(R.string.open), Icon.PLAY, () -> Apps.launch(this, a));
        sheet.add("Customize (icon / name)", Icon.SLIDERS, () -> AppCustom.showDialog(this, a, this::loadApps));
        if (pins.size() > 1 && at >= 0) sheet.add(t(R.string.rearrange), Icon.APPS, () -> startRearrange(appsRow, a.pkg));
        sheet.add(t(R.string.unpin_home), Icon.UNPIN, () -> {
            // Selection goes to the next app on the left, else the next on the right, else up to the beacon menu.
            pendingFocusPkg = null;
            pendingFocusMenu = true;
            for (int i = 0; i < appsRow.getChildCount(); i++) {
                if (!a.pkg.equals(appsRow.getChildAt(i).getTag())) continue;
                Object l = i > 0 ? appsRow.getChildAt(i - 1).getTag() : null;
                Object r = i + 1 < appsRow.getChildCount() ? appsRow.getChildAt(i + 1).getTag() : null;
                if (l instanceof String) { pendingFocusPkg = (String) l; pendingFocusMenu = false; }
                else if (r instanceof String) { pendingFocusPkg = (String) r; pendingFocusMenu = false; }
            }
            Apps.unpin(this, apps, a.pkg);
        });
        sheet.show();
    }

    // ================================================================== data

    private void loadApps() {
        U.IO.execute(() -> {
            final List<Apps.App> list = Apps.load(getApplicationContext());
            U.MAIN.post(() -> { apps = list; fillRows(); });
        });
    }

    /**
     * Nuvio doesn't say which profile is active, but switching profile replaces most of the Continue
     * Watching list. When under 40% of the titles carry over, treat it as a profile switch.
     */
    private boolean detectCwSwitch(Nuvio.Result r) {
        java.util.Set<String> now = new java.util.HashSet<>();
        int n = 0;
        for (Nuvio.Item it : r.continueWatching) {
            if (n++ >= 12) break;
            if (it.title != null) now.add(it.title);
        }
        // Nuvio empties the row before writing the new profile's titles: an empty moment is not a switch.
        if (now.isEmpty()) return false;
        boolean sw = false;
        if (cwLoadedOnce) {
            int inter = 0;
            for (String s : now) if (cwKeys.contains(s)) inter++;
            int union = cwKeys.size() + now.size() - inter;
            sw = union > 0 && inter / (float) union < 0.4f;
        }
        cwLoadedOnce = true;
        cwKeys.clear();
        cwKeys.addAll(now);
        return sw;
    }

    /** After a switch the row starts again from its first item, wherever it was scrolled to. */
    /** After a profile switch, put the selection on the first Continue watching item. */
    private void selectFirstCw() {
        if (menuOpen || ambient || !started || cwRow == null || cwRow.getChildCount() == 0) return;
        View first = cwRow.getChildAt(0);
        if (first == null || !first.isFocusable()) return;
        first.requestFocus();
        // Pills open around the selection and the row can still be laying out new titles: make sure it ends up
        // scrolled fully left, so the first title is never left hanging off the left edge.
        scrollCwToStart();
        U.MAIN.postDelayed(() -> { if (cwRow != null && cwRow.getChildCount() > 0 && cwRow.getChildAt(0).hasFocus()) scrollCwToStart(); }, 350);
    }

    /** When a key was last pressed on Home (not reset by Home reopening, unlike lastInput). */
    private long lastKeyAt;
    /** Pressing keys more recently than this means you're finding your way somewhere: Continue watching doesn't take the selection. */
    private static final long CW_BUSY_MS = 6000;
    /**
     * Home came back from another app (not a wake or a fresh start, and the TV hasn't slept since). Nuvio rewrites Continue
     * watching a few seconds after you return from watching something; that update must not pull the selection
     * off the app you came back to, so the row is only scrolled back to its start.
     */
    private boolean backFromApp;
    /**
     * The TV woke (or beacon just started) or the profile changed, and no key has been pressed since: updates to
     * Continue watching take the selection to the newest title. Once you press a key they leave it where it is.
     */
    private boolean cwLead = true;
    /** The last read found Nuvio's list empty, and it's being looked at once more. */
    private boolean cwEmptySeen;

    /** The row goes back to its start, so Up/Down lands on its first (most recently watched) item. */
    private void cwRowToStart() {
        rowMemory[0] = 0;
        cwFresh = true;
        rememberFirstWall();
        scrollCwToStart();
    }

    /**
     * The TV woke, or the profile changed: the row goes back to its start and its first (most recently
     * watched) item is highlighted. If you're busy in another row, the top bar or a menu, the selection stays
     * with you and the row is just scrolled back.
     */
    private void cwToFirst(boolean force) {
        if (cwRow == null || cwRow.getChildCount() == 0) return;
        cwRowToStart();
        View f = getCurrentFocus();
        boolean onCw = force || f != null && f.getParent() == cwRow;
        boolean idle = android.os.SystemClock.elapsedRealtime() - lastKeyAt > CW_BUSY_MS;
        boolean free = !menuOpen && !ambient && rearrangeView == null && hasWindowFocus();
        // Already in the row (a pop-up over it included), or a profile switch: the selection moves to the first item.
        if (onCw || free && (f == null || idle && !backFromApp)) cwRow.post(this::selectFirstCw);
    }

    /** The fallback backdrop follows the row's first item, not the one highlighted before a change. */
    private void rememberFirstWall() {
        if (cwItems.isEmpty()) return;
        Nuvio.Item first = cwItems.get(0);
        rememberWall(first, Img.sized(first.art(), wallSize(this)));
    }

    private void scrollCwToStart() {
        if (!(cwRow.getParent() instanceof HorizontalScrollView)) return;
        final HorizontalScrollView hs = (HorizontalScrollView) cwRow.getParent();
        hs.scrollTo(0, 0);
        hs.post(() -> hs.scrollTo(0, 0));
    }

    /** The flash: the row slides and fades in fresh, the heading pulses in the accent colour. */
    private void flashCw() {
        cwBlock.animate().cancel();
        cwBlock.setAlpha(0.15f);
        cwBlock.setTranslationX(V.dpf(36));
        cwBlock.animate().alpha(1f).translationX(0).setDuration(450).start();
        if (cwHead != null) {
            // The flash pulses the profile's name white and settles it back on the theme colour.
            // It heads for whatever the theme colour is on each frame, so a colour change mid-flash (the new
            // profile's colour arriving) is followed smoothly instead of landing on the old colour first.
            final android.animation.ArgbEvaluator ev = new android.animation.ArgbEvaluator();
            android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(0f, 1f);
            a.setDuration(1100);
            a.addUpdateListener(an -> paintCwHead((Integer) ev.evaluate(an.getAnimatedFraction(), V.TEXT, V.accent())));
            a.start();
        }
        cwBlock.post(this::showCwNotice);
    }

    private View cwNotice;

    /** The popup over the row after a profile switch: "Switched to Anthony’s profile" (or "Continue watching updated" with no name). */
    private long cwNoticeAt;

    private void showCwNotice() {
        cwNoticeAt = android.os.SystemClock.elapsedRealtime();
        if (TextUtils.isEmpty(cwOwner)) { showNotice(t(R.string.cw_updated)); return; }
        String n = cwOwner.trim();
        showNotice(t(n.toLowerCase(Locale.ROOT).endsWith("s") ? R.string.switched_profile_s : R.string.switched_profile, n));
    }

    private void showNotice(String text) {
        if (cwNotice != null) { ui.removeView(cwNotice); cwNotice = null; }
        // A see-through pill like the other pills on the home screen, sitting just above the Continue watching row.
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.HORIZONTAL);
        sheet.setGravity(Gravity.CENTER_VERTICAL);
        sheet.setPadding(V.dp(14), 0, V.dp(18), 0);
        sheet.setBackground(V.glass(V.GLASS, 25, V.LINE));
        Icon ic = new Icon(this, Icon.BEACON);
        ic.setColor(V.accent());
        sheet.addView(ic, new LinearLayout.LayoutParams(V.dp(13), V.dp(13)));
        TextView tv = V.text(this, text, 12f, 600, V.TEXT);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(U.WRAP, U.WRAP);
        tp.leftMargin = V.dp(9);
        sheet.addView(tv, tp);

        int[] a = new int[2], b = new int[2];
        cwBlock.getLocationInWindow(a);
        ui.getLocationInWindow(b);
        int h = V.dp(36);
        int top = cwBlock.getVisibility() == View.VISIBLE ? a[1] - b[1] - h - V.dp(8) : ui.getHeight() * 5 / 10;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(U.WRAP, h, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = Math.max(V.dp(40), top);
        ui.addView(sheet, lp);
        cwNotice = sheet;
        sheet.setAlpha(0f);
        sheet.setTranslationY(V.dpf(14));
        sheet.animate().alpha(1f).translationY(0).setDuration(240).start();
        final View me = sheet;
        U.MAIN.postDelayed(() -> {
            if (cwNotice != me) return;
            me.animate().alpha(0f).translationY(-V.dpf(8)).setDuration(260).withEndAction(() -> {
                if (cwNotice == me) cwNotice = null;
                ui.removeView(me);
            }).start();
        }, 2600);
    }

    /** How long after a profile switch Nuvio keeps rewriting its rows (in stages: cleared, first titles, the rest, next up). */
    private static final long CW_SWITCH_SETTLE_MS = 12000;
    /** Until then, row updates are folded into the one switch: no second flash, no jump back to the first item. */
    private long cwSwitchSettleUntil;
    private boolean cwSwitchFlashed;

    /** What the rows show, as text: the same text means there's nothing to redraw. */
    private static String cwSigOf(Nuvio.Result r) {
        StringBuilder sg = new StringBuilder();
        for (Nuvio.Item it : r.continueWatching) sg.append(it.key()).append('@').append(Math.round(it.progress() * 100)).append(';');
        sg.append('|');
        for (Nuvio.Item it : r.otherContinue) sg.append(it.key()).append('@').append(Math.round(it.progress() * 100)).append(';');
        sg.append('|');
        for (Nuvio.Item it : r.picks) sg.append(it.key()).append(';');
        return sg.toString();
    }

    private void loadNuvio() { loadNuvio(false); }

    /**
     * quiet = nothing is redrawn (and focus is left alone) unless the data changed. Every automatic reload is
     * quiet; only a setting that changes how the row looks redraws it regardless.
     */
    private void loadNuvio(final boolean quiet) {
        nuvioAt = System.currentTimeMillis();
        if (android.os.SystemClock.elapsedRealtime() >= cwHoldUntil) endCwHold();
        U.IO.execute(() -> {
            final long readAt = android.os.SystemClock.elapsedRealtime();
            final Nuvio.Result r = Nuvio.load(getApplicationContext());
            Nuvio.applyWallpapers(getApplicationContext(), r, false);
            CwSources.noteSeen(getApplicationContext(), r.otherContinue);
            r.continueWatching.removeIf(it -> cwGone.contains(it.key()));
            r.otherContinue.removeIf(it -> cwGone.contains(it.key()));
            final String sig = cwSigOf(r);
            final Runnable show = () -> {
                if (readAt <= cwActedAt) { loadNuvio(quiet); return; } // read before a title was removed: look again
                if (quiet && sig.equals(cwSig) && nuvio != null) return; // nothing new
                // Nuvio can empty its list for a moment while rewriting it. Look again before believing it, so the
                // row doesn't vanish and take the selection with it.
                if (!r.continueWatching.isEmpty()) cwEmptySeen = false;
                else if (quiet && !cwEmptySeen && nuvio != null && !nuvio.continueWatching.isEmpty()) {
                    cwEmptySeen = true;
                    U.MAIN.removeCallbacks(nuvioReload);
                    U.MAIN.postDelayed(nuvioReload, 2500);
                    return;
                }
                cwSig = sig;
                nuvio = r;
                // Redrawing the row drops the selection and puts it back: that's beacon moving it, not you, so no tick.
                Sfx.hush(900);
                View f = getCurrentFocus();
                boolean onCw = f != null && f.getParent() == cwRow;
                boolean switched = detectCwSwitch(r);
                long nowMs = android.os.SystemClock.elapsedRealtime();
                if (nowMs >= cwSwitchSettleUntil) cwSwitchFlashed = false;
                if (switched || nowMs < cwSwitchSettleUntil) {
                    // The rest of a switch already shown arrives as a plain update: one flash per switch.
                    if (cwSwitchFlashed) switched = false;
                    else if (switched) { cwSwitchFlashed = true; cwSwitchSettleUntil = Math.max(cwSwitchSettleUntil, nowMs + CW_SWITCH_SETTLE_MS); }
                }
                if (switched && cwHoldUntil != 0) {
                    // Another profile's row: a title removed from the last one may well belong in it.
                    boolean hid = !cwGone.isEmpty();
                    endCwHold();
                    if (hid) loadNuvio(true);
                }
                if (switched) cwLead = true;
                fillContinue();   // leaves the selection on the title you're on
                rememberFirstWall();
                checkWallSoon(WALL_CHECK_MS);
                if (switched) flashCw();
                // Another profile's titles, or the TV just woke and you haven't touched it: the newest title is selected.
                if (cwLead) cwToFirst(onCw || switched || nowMs < cwSwitchSettleUntil);
                // You're elsewhere on Home: the row waits at its start, unless it's only catching up with a title you removed.
                else if (!onCw && nowMs >= cwHoldUntil) cwRowToStart();
            };
            U.MAIN.post(show);
            // episodes not seen before: fetch their series wallpaper, then refresh once
            // (only the big picture above the rows uses it, so just that is refreshed, not the whole row)
            if (Nuvio.applyWallpapers(getApplicationContext(), r, true) > 0) U.MAIN.post(() -> {
                if (r != nuvio) return;
                View f = getCurrentFocus();
                int i = f != null && f.getParent() == cwRow ? cwRow.indexOfChild(f) : -1;
                if (i >= 0 && i < cwItems.size()) { heroKey = null; showItem(cwItems.get(i), ""); }
            });
        });
    }

    void loadWeather() {
        if (!prefs.getBoolean("weather", true)) { weatherIcon.setVisibility(View.GONE); weatherText.setText(""); return; }
        U.IO.execute(() -> {
            try {
                double lat = Double.longBitsToDouble(prefs.getLong("wx_lat", Double.doubleToLongBits(Double.NaN)));
                double lon = Double.longBitsToDouble(prefs.getLong("wx_lon", Double.doubleToLongBits(Double.NaN)));
                if (Double.isNaN(lat)) {
                    JSONObject loc;
                    try {
                        loc = new JSONObject(Http.get("https://ipapi.co/json/"));
                        lat = loc.getDouble("latitude");
                        lon = loc.getDouble("longitude");
                    } catch (Throwable first) {
                        loc = new JSONObject(Http.get("https://ipwho.is/")); // second opinion if the first is rate-limited
                        lat = loc.getDouble("latitude");
                        lon = loc.getDouble("longitude");
                    }
                    prefs.edit().putLong("wx_lat", Double.doubleToLongBits(lat)).putLong("wx_lon", Double.doubleToLongBits(lon))
                            .putString("wx_city", loc.optString("city")).apply();
                }
                JSONObject w = new JSONObject(Http.get("https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon
                        + "&current=temperature_2m,weather_code,is_day&temperature_unit=" + (U.celsius(prefs) ? "celsius" : "fahrenheit"))).getJSONObject("current");
                final int temp = (int) Math.round(w.getDouble("temperature_2m"));
                final int code = w.optInt("weather_code");
                final boolean day = w.optInt("is_day", 1) == 1;
                U.MAIN.post(() -> {
                    weatherIcon.setType(code >= 51 ? Icon.RAIN : code >= 2 ? Icon.CLOUD : day ? Icon.SUN : Icon.MOON);
                    weatherIcon.setVisibility(View.VISIBLE);
                    weatherText.setText(temp + "°");
                });
            } catch (Throwable ignored) {}
        });
    }

    // ================================================================== background

    private void configurePlayer() {
        if (player == null) return;
        player.configure(Scene.rotation(this), prefs.getInt(U.P_SCENE_SECS, 30),
                prefs.getBoolean(U.P_LIFT, true), prefs.getBoolean(U.P_SOUND, false));
    }

    private void startBackground() {
        if (player != null) {
            if (player.count() == 0) configurePlayer();
            player.start(coldStart && prefs.getBoolean(U.P_START_MARS, true));
            coldStart = false;
        }
        if (wall != null) wall.resume();
        loadNuvio(true);
    }

    // ================================================================== ambient

    private AmbientView ambientView;
    private String wallArt;

    private void enterAmbient() {
        if (ambient) return;
        ambient = true;
        stopGif();
        if (wall != null) wall.pause();
        final AmbientView av = new AmbientView(this);
        final List<Nuvio.Item> cwNow = new ArrayList<>(cwItems);
        final List<Nuvio.Item> pool = SsSources.own(this, nuvio, cwNow);
        av.setItems(pool);
        av.setAlpha(0f);
        root.addView(av, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        av.start();
        av.animate().alpha(1f).setDuration(900).start();
        ambientView = av;
        Nuvio.Result nr = nuvio;
        if (nr != null) {
            final Nuvio.Result fr = nr;
            U.IO.execute(() -> {
                final List<Nuvio.Item> more = SsSources.extras(getApplicationContext(), pool);
                U.MAIN.post(() -> { if (ambientView == av) av.addItems(more); });
                if (Nuvio.applyWallpapers(getApplicationContext(), fr, true) > 0) U.MAIN.post(() -> {
                    if (ambientView == av) {
                        List<Nuvio.Item> p2 = SsSources.own(this, fr, cwNow);
                        p2.addAll(more); // keep the streaming titles added above
                        av.setItems(p2);
                    }
                });
            });
        }
        ui.animate().cancel();
        ui.animate().alpha(0f).setDuration(900).withLayer().start();
        shade.animate().alpha(0.35f).setDuration(900).start();
        if (player != null) player.animateLift(0f);
    }

    private void exitAmbient(boolean animate) {
        ambient = false;
        final AmbientView av = ambientView;
        ambientView = null;
        if (av != null) {
            av.stop();
            av.animate().cancel();
            if (animate) av.animate().alpha(0f).setDuration(420).withEndAction(() -> root.removeView(av)).start();
            else root.removeView(av);
        }
        if (wall != null) wall.resume();
        int d = animate ? 420 : 0;
        ui.animate().cancel();
        ui.animate().alpha(1f).setDuration(d).withLayer().start();
        hero.setAlpha(1f);
        shade.animate().alpha(1f).setDuration(d).start();
        if (player != null) player.animateLift(1f);
        if (getCurrentFocus() == null) focusDefault();
    }

    // ================================================================== top bar data

    private void updateClock() {
        if (clock == null) return;
        clock.setText(DateFormat.getTimeFormat(this).format(new Date()));
    }

    private void registerReceivers() {
        if (receiversOn) return;
        receiversOn = true;
        IntentFilter tf = new IntentFilter();
        tf.addAction(Intent.ACTION_TIME_TICK);
        tf.addAction(Intent.ACTION_TIME_CHANGED);
        tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(timeRx, tf);
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            netCb = new ConnectivityManager.NetworkCallback() {
                @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities c) {
                    U.MAIN.post(() -> { if (wakePending) refreshAfterWake(); });
                }
            };
            cm.registerDefaultNetworkCallback(netCb);
        } catch (Throwable ignored) {}
    }

    /** Apps installed, removed or updated: listened for from start to finish (see pkgRx). */
    private void watchPackages() {
        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pf.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pf.addDataScheme("package");
        registerReceiver(pkgRx, pf);
    }

    private void unregisterReceivers() {
        if (!receiversOn) return;
        receiversOn = false;
        try { unregisterReceiver(timeRx); } catch (Throwable ignored) {}
        try { if (netCb != null) ((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).unregisterNetworkCallback(netCb); } catch (Throwable ignored) {}
        netCb = null;
    }

    // ================================================================== actions

    private void openSetting(String action) {
        if (!Apps.start(this, new Intent(action))) Apps.start(this, new Intent(Settings.ACTION_SETTINGS));
    }

    private void openProjectorSettings() {
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.setComponent(new ComponentName("com.android.tv.settings", "com.android.tv.settings.MainSettings"));
        if (!Apps.start(this, i)) openSetting(Settings.ACTION_SETTINGS);
    }


    /**
     * Rows scroll so the focused card always sits at the left margin (like Google TV / Apple TV),
     * so nothing is ever pushed against the screen edge where the focus ring and scale get clipped.
     */
    static final class AnchoredRow extends HorizontalScrollView {
        /**
         * Items in the row change width while you move (Continue watching pills folding and opening): the row then
         * slides itself, aiming every frame at where the selected item is now, not where it was when the move began,
         * and keeps it pinned at the margin while the pills around it finish moving.
         */
        boolean live;
        private android.animation.ValueAnimator glide;
        private View glideTo;

        AnchoredRow(Context c) { super(c); setSmoothScrollingEnabled(true); }

        @Override protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect r) {
            if (getChildCount() == 0) return 0;
            if (live && selected() != null) { slide(); return 0; }
            return aim(r.left) - getScrollX();
        }

        private int aim(int left) {
            // The scroller's own padding (the docks' margin) counts: the row can scroll that much further.
            int max = Math.max(0, getChildAt(0).getWidth() + getPaddingLeft() + getPaddingRight() - getWidth());
            return Math.max(0, Math.min(max, left - V.dp(EDGE)));
        }

        /** The row's selected item, if the selection is in this row. */
        private View selected() {
            View c = getChildCount() == 0 ? null : getChildAt(0);
            return c instanceof ViewGroup ? ((ViewGroup) c).getFocusedChild() : null;
        }

        private void slide() {
            View f = selected();
            if (f == null) return;
            if (glide != null && glide.isRunning()) {
                if (glideTo == f) return;   // already on its way there
                glide.cancel();
            }
            final int from = getScrollX();
            if (aim(getChildAt(0).getLeft() + f.getLeft()) == from) return;
            glideTo = f;
            final android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(0f, 1f);
            a.setDuration(220);
            a.setInterpolator(new DecelerateInterpolator());
            a.addUpdateListener(an -> {
                View g = selected();
                if (g == null) { an.cancel(); return; }
                int to = aim(getChildAt(0).getLeft() + g.getLeft());   // where it is now: pills may have opened or closed since the start
                scrollTo(Math.round(from + (to - from) * (Float) an.getAnimatedValue()), 0);
            });
            glide = a;
            a.start();
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            if (!live || glide != null && glide.isRunning()) return;
            View f = selected();
            if (f == null || !f.isLaidOut()) return;
            int to = aim(getChildAt(0).getLeft() + f.getLeft());
            if (to != getScrollX()) scrollTo(to, 0);
        }

        @Override protected void onDetachedFromWindow() {
            if (glide != null) glide.cancel();
            super.onDetachedFromWindow();
        }
    }
}
