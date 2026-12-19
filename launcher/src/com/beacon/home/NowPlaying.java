package com.beacon.home;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.audiofx.Visualizer;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * Now playing: whatever another app is playing in the background (Spotify, YouTube Music, SmartTube, ...),
 * read from Android's media sessions. Needs notification access for {@link MediaListener}, which beacon
 * switches on itself through network debugging (Menu > System > Now playing). Also feeds the dots ring with
 * the music's levels from Android's audio visualizer when beacon may record audio output (never the microphone).
 */
final class NowPlaying {
    static final String P_ON = "np_on";
    /** A paused player disappears from Home after this long. */
    static final long HIDE_AFTER_PAUSE_MS = 5 * 60_000L;
    /** Frequency bands, low to high, that the ring mirrors around both sides. */
    static final int BANDS = 21;

    static final class Track {
        final String pkg, title, artist;
        final Bitmap art;
        final boolean playing;
        /** Song length in ms, 0 when the app doesn't say. */
        long duration;
        Track(String pkg, String title, String artist, Bitmap art, boolean playing) {
            this.pkg = pkg; this.title = title; this.artist = artist; this.art = art; this.playing = playing;
        }
    }

    interface Listener { void onTrack(Track t); }

    private final Context ctx;
    private final Listener listener;
    private final MediaSessionManager msm;
    private final ComponentName component;
    private List<MediaController> controllers = new ArrayList<>();
    // Shared by Home and the screensaver (each has its own NowPlaying): a song paused 4 minutes ago must not get
    // a fresh 5 minutes just because the screensaver started, or because Home came back.
    private static final HashMap<String, Long> pausedSeen = new HashMap<>();
    /** The song closed from the hold-OK menu ("pkg|title"): hidden until another song comes on. */
    private static String closed;
    private Track track;
    private Bitmap lastSrc, lastArt;
    private boolean started;
    private final Runnable recheck = this::recompute;

    /** Latest band levels 0..1 (null: no real levels, the ring makes its own). Written on the visualizer's thread. */
    volatile float[] levels;
    private final float[] smooth = new float[BANDS];
    private final float[] floor = new float[BANDS], top = new float[BANDS], raw = new float[BANDS];
    private float beatAvg;
    private boolean seen;

    private final MediaController.Callback callback = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState state) { recompute(); }
        @Override public void onMetadataChanged(MediaMetadata metadata) { recompute(); }
        @Override public void onSessionDestroyed() { recompute(); }
    };
    private final MediaSessionManager.OnActiveSessionsChangedListener sessions = list -> attach(list);

    /** Size the cover is kept at (small on Home, big in the screensaver). */
    private final int artPx;

    NowPlaying(Context c, Listener l) { this(c, l, 64); }

    NowPlaying(Context c, Listener l, int artDp) {
        artPx = V.dp(artDp);
        ctx = c.getApplicationContext();
        listener = l;
        msm = (MediaSessionManager) ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
        component = new ComponentName(ctx, MediaListener.class);
    }

    /** True once Android lets beacon see media sessions (notification access for MediaListener). */
    static boolean granted(Context c) {
        try {
            String s = android.provider.Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
            return s != null && s.contains(c.getPackageName() + "/");
        } catch (Throwable t) { return false; }
    }

    static boolean enabled(Context c) { return U.prefs(c).getBoolean(P_ON, true) && granted(c); }

    /** Shell command (run through network debugging) that gives beacon both permissions. */
    static String grantCommand(Context c) {
        String p = c.getPackageName();
        return "cmd notification allow_listener " + p + "/" + MediaListener.class.getName()
                + " ; pm grant " + p + " android.permission.RECORD_AUDIO";
    }

    void start() {
        if (started || msm == null || !enabled(ctx)) { if (!started) publish(null); return; }
        try {
            msm.addOnActiveSessionsChangedListener(sessions, component, U.MAIN);
            started = true;
            attach(msm.getActiveSessions(component));
        } catch (Throwable t) {
            publish(null);
        }
    }

    void stop() {
        U.MAIN.removeCallbacks(recheck);
        if (started) try { msm.removeOnActiveSessionsChangedListener(sessions); } catch (Throwable ignored) {}
        started = false;
        for (MediaController c : controllers) try { c.unregisterCallback(callback); } catch (Throwable ignored) {}
        controllers = new ArrayList<>();
        stopViz();
    }

    Track track() { return track; }

    /** The app that is playing, by name (for "Now playing · Spotify"). */
    String appName(String pkg) {
        try { return ctx.getPackageManager().getApplicationLabel(ctx.getPackageManager().getApplicationInfo(pkg, 0)).toString(); }
        catch (Throwable t) { return pkg; }
    }

    void toggle() {
        MediaController c = current();
        if (c == null) return;
        PlaybackState s = c.getPlaybackState();
        if (s != null && s.getState() == PlaybackState.STATE_PLAYING) c.getTransportControls().pause();
        else c.getTransportControls().play();
    }

    /** Hides Now playing (Home and screensaver) until another song comes on. */
    void close() {
        if (track == null) return;
        closed = track.pkg + "|" + track.title;
        publish(null);
    }

    void next() { MediaController c = current(); if (c != null) c.getTransportControls().skipToNext(); }

    void previous() { MediaController c = current(); if (c != null) c.getTransportControls().skipToPrevious(); }

    private void attach(List<MediaController> list) {
        for (MediaController c : controllers) try { c.unregisterCallback(callback); } catch (Throwable ignored) {}
        controllers = new ArrayList<>();
        if (list != null) for (MediaController c : list) {
            if (ctx.getPackageName().equals(c.getPackageName())) continue;
            controllers.add(c);
            c.registerCallback(callback, U.MAIN);
        }
        recompute();
    }

    /** Whatever is playing; otherwise the most recent paused one that still has a song. */
    private MediaController current() {
        for (MediaController c : controllers) {
            PlaybackState s = c.getPlaybackState();
            if (s != null && s.getState() == PlaybackState.STATE_PLAYING) return c;
        }
        for (MediaController c : controllers) {
            PlaybackState s = c.getPlaybackState();
            if (s != null && c.getMetadata() != null && (s.getState() == PlaybackState.STATE_PAUSED || s.getState() == PlaybackState.STATE_BUFFERING)) return c;
        }
        return null;
    }

    private void recompute() {
        U.MAIN.removeCallbacks(recheck);
        MediaController c = current();
        MediaMetadata md = c == null ? null : c.getMetadata();
        if (c == null || md == null) { publish(null); return; }
        PlaybackState st = c.getPlaybackState();
        boolean playing = st != null && st.getState() == PlaybackState.STATE_PLAYING;
        long now = SystemClock.elapsedRealtime();
        if (playing) {
            pausedSeen.remove(c.getPackageName());
        } else {
            Long seen = pausedSeen.get(c.getPackageName());
            // when it paused, by the app's own report (the last position update), if that's earlier
            long at = st != null ? st.getLastPositionUpdateTime() : 0;
            if (at > 0 && at <= now && (seen == null || at < seen)) seen = at;
            if (seen == null) seen = now;
            pausedSeen.put(c.getPackageName(), seen);
            long pausedFor = now - seen;
            if (pausedFor >= HIDE_AFTER_PAUSE_MS) { publish(null); return; }
            U.MAIN.postDelayed(recheck, HIDE_AFTER_PAUSE_MS - pausedFor + 500);
        }
        String title = md.getString(MediaMetadata.METADATA_KEY_TITLE);
        if (title == null || title.trim().isEmpty()) title = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        if (title == null || title.trim().isEmpty()) { publish(null); return; }
        String key = c.getPackageName() + "|" + title;
        if (closed != null) {
            if (closed.equals(key)) { publish(null); return; }
            closed = null; // another song: show again
        }
        String artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST);
        if (artist == null) artist = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        if (artist == null) artist = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        Bitmap src = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (src == null) src = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (src == null) src = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        Bitmap art;
        if (src == null) {
            // players often send the new song first and its cover a moment later: keep the last cover meanwhile
            art = track != null && c.getPackageName().equals(track.pkg) ? track.art : null;
        } else if (src == lastSrc) {
            art = lastArt;
        } else {
            // a small copy, so a big cover doesn't sit in memory
            int s = Math.min(artPx, Math.max(src.getWidth(), src.getHeight()));
            try { art = Bitmap.createScaledBitmap(src, s, s, true); } catch (Throwable t) { art = null; }
            lastSrc = src;
            lastArt = art;
        }
        Track t = new Track(c.getPackageName(), title, artist, art, playing);
        t.duration = Math.max(0, md.getLong(MediaMetadata.METADATA_KEY_DURATION));
        publish(t);
    }

    /** Where the song is now in ms, worked out from the app's last report; -1 when unknown. */
    long position() {
        MediaController c = current();
        PlaybackState s = c == null ? null : c.getPlaybackState();
        if (s == null || s.getPosition() < 0) return -1;
        long pos = s.getPosition();
        if (s.getState() == PlaybackState.STATE_PLAYING && s.getLastPositionUpdateTime() > 0)
            pos += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
        return Math.max(0, pos);
    }

    private void publish(Track t) {
        track = t;
        if (t != null && t.playing) startViz(); else stopViz();
        listener.onTrack(t);
    }

    // ---------------------------------------------------------------- music levels

    // Android lets only one visualizer on the output work reliably: Home and the screensaver each made their
    // own, and Home's went quiet for good once the screensaver's took over. Now one is shared by every
    // NowPlaying that wants levels, and released when the last one lets go.
    private static final java.util.concurrent.CopyOnWriteArrayList<NowPlaying> VIZ_USERS = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static Visualizer shared;
    private static final Runnable VIZ_RETRY = NowPlaying::openShared;

    private void startViz() {
        if (VIZ_USERS.contains(this)) { if (shared == null) openShared(); return; }
        VIZ_USERS.add(this);
        openShared();
    }

    private void stopViz() {
        VIZ_USERS.remove(this);
        levels = null;
        if (VIZ_USERS.isEmpty()) closeShared();
    }

    private static void openShared() {
        U.MAIN.removeCallbacks(VIZ_RETRY);
        if (shared != null || VIZ_USERS.isEmpty()) return;
        Context c = VIZ_USERS.get(0).ctx;
        if (c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return;
        try {
            Visualizer v = new Visualizer(0); // 0: everything the device is playing
            int[] range = Visualizer.getCaptureSizeRange();
            v.setCaptureSize(Math.max(range[0], Math.min(range[1], 512)));
            v.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                @Override public void onWaveFormDataCapture(Visualizer vz, byte[] w, int rate) {}
                @Override public void onFftDataCapture(Visualizer vz, byte[] fft, int rate) {
                    for (NowPlaying n : VIZ_USERS) n.levels = n.bands(fft);
                }
            }, Math.min(Visualizer.getMaxCaptureRate(), 20000), false, true);
            v.setEnabled(true);
            shared = v;
        } catch (Throwable t) {
            shared = null;
            U.MAIN.postDelayed(VIZ_RETRY, 2000); // busy for a moment (another app, or ours closing): try again
        }
    }

    private static void closeShared() {
        U.MAIN.removeCallbacks(VIZ_RETRY);
        if (shared != null) try { shared.setEnabled(false); shared.release(); } catch (Throwable ignored) {}
        shared = null;
    }

    /**
     * FFT bytes -> BANDS levels 0..1, lively like a hi-fi meter: each band is measured in decibels against its
     * own recent quietest and loudest moments (treble is far quieter than bass, so one shared scale left it
     * at a dot or two), then given contrast and a kick on each beat. Quick to jump, quick to fall.
     */
    private float[] bands(byte[] fft) {
        int n = fft.length / 2;
        float[] out = new float[BANDS];
        for (int b = 0; b < BANDS; b++) {
            // log-spaced bins from ~40 Hz up; the lowest bands get at least one bin each
            int lo = Math.max(1, (int) Math.floor(Math.pow(n, 0.15 + 0.85 * b / BANDS)));
            int hi = Math.max(lo + 1, (int) Math.floor(Math.pow(n, 0.15 + 0.85 * (b + 1) / BANDS)));
            float mag = 0f;
            for (int k = lo; k < hi && k < n; k++) {
                float re = fft[2 * k], im = fft[2 * k + 1];
                mag = Math.max(mag, (float) Math.hypot(re, im));
            }
            float db = 20f * (float) Math.log10(mag + 1f);   // 0 .. ~45
            if (!seen) { floor[b] = db; top[b] = db + 6f; }
            top[b] = Math.max(db, top[b] - 0.4f);             // loudest recently, sinks ~8 dB a second
            floor[b] = Math.min(db, floor[b] + 0.3f);         // quietest recently, rises ~6 dB a second
            float range = Math.max(6f, top[b] - floor[b]);
            float v = Math.max(0f, Math.min(1f, (db - floor[b]) / range));
            raw[b] = db < 3f ? 0f : (float) Math.pow(v, 1.6);  // contrast: quiet sinks to one dot, peaks reach the top
        }
        // each beat (bass and low mids jumping above their average) kicks every column up, then it drops
        float beat = 0f;
        for (int b = 0; b < 8; b++) beat += raw[b];
        beat /= 8f;
        float kick = Math.max(0f, beat - beatAvg);
        beatAvg = beatAvg * 0.9f + beat * 0.1f;
        for (int b = 0; b < BANDS; b++) {
            float v = raw[b] == 0f ? 0f : Math.min(1f, 0.85f * raw[b] + kick);
            float s = smooth[b];
            s = v > s ? v : s * 0.5f + v * 0.5f;
            smooth[b] = s;
            out[b] = s;
        }
        seen = true;
        return out;
    }
}
