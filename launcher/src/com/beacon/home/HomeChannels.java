package com.beacon.home;

import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.text.TextUtils;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The rows other apps publish to the Android TV home screen (SmartTube's Recommended and Subscriptions, Plex,
 * Pluto TV, ...), so one of them can fill the streaming row (Features > Streaming row > Contents).
 *
 * A choice is saved in the streaming row's source pref as "ch:" + package + "/" + row name. Apps delete and
 * recreate their channels (new ids) whenever they like, so the name is what stays the same.
 */
final class HomeChannels {
    private static final String TAG = "BeaconChannels";
    static final String PREFIX = "ch:";

    /**
     * Tiles shown at most. Each one keeps a decoded 112x63dp picture (about 250 KB on a 4K Shield), so 20 costs
     * roughly 5 MB, inside the 20 MB picture cache with Continue watching beside it. Reduced memory mode (8 MB
     * cache) keeps 12. Apps rarely publish more than 20-30 per row anyway.
     */
    static final int MAX = 20, MAX_LOW_MEM = 12;

    static final class Channel {
        long id;
        String pkg, name, app;
        int count;
        String src() { return PREFIX + pkg + "/" + name; }
        String title() { return TextUtils.isEmpty(name) || name.equals(app) ? app : app + "  ·  " + name; }
    }

    private HomeChannels() {}

    static boolean isChannel(String src) { return src != null && src.startsWith(PREFIX); }

    /** Every home-screen row that has something in it, grouped by app. Not beacon's own; Nuvio's are fine. */
    static List<Channel> list(Context c) {
        Map<Long, Channel> byId = new LinkedHashMap<>();
        Map<String, String> labels = new HashMap<>();
        PackageManager pm = c.getPackageManager();
        try (Cursor cur = c.getContentResolver().query(TvContract.Channels.CONTENT_URI,
                new String[] {TvContract.Channels._ID, TvContract.Channels.COLUMN_PACKAGE_NAME,
                        TvContract.Channels.COLUMN_DISPLAY_NAME, TvContract.Channels.COLUMN_TYPE}, null, null, null)) {
            if (cur != null) while (cur.moveToNext()) {
                // Only the home-screen kind; tuner channels (Live Channels, HDMI inputs) aren't rows.
                if (!TvContract.Channels.TYPE_PREVIEW.equals(cur.getString(3))) continue;
                Channel ch = new Channel();
                ch.id = cur.getLong(0);
                ch.pkg = cur.getString(1);
                ch.name = cur.getString(2);
                if (TextUtils.isEmpty(ch.pkg) || ch.pkg.equals(c.getPackageName())) continue;
                if (!labels.containsKey(ch.pkg)) {
                    String l;
                    try { l = pm.getApplicationLabel(pm.getApplicationInfo(ch.pkg, 0)).toString(); }
                    catch (Throwable t) { l = null; } // uninstalled, its rows not cleaned up yet
                    labels.put(ch.pkg, l);
                }
                ch.app = labels.get(ch.pkg);
                if (ch.app == null) continue;
                if (TextUtils.isEmpty(ch.name)) ch.name = ch.app;
                byId.put(ch.id, ch);
            }
        } catch (Throwable t) {
            Log.w(TAG, "channels", t);
            return new ArrayList<>();
        }
        try (Cursor cur = c.getContentResolver().query(TvContract.PreviewPrograms.CONTENT_URI,
                new String[] {TvContract.PreviewPrograms.COLUMN_CHANNEL_ID}, null, null, null)) {
            if (cur != null) while (cur.moveToNext()) {
                Channel ch = byId.get(cur.getLong(0));
                if (ch != null) ch.count++;
            }
        } catch (Throwable t) {
            Log.w(TAG, "counts", t);
        }
        List<Channel> out = new ArrayList<>();
        for (Channel ch : byId.values()) if (ch.count > 0) out.add(ch);
        java.util.Collections.sort(out, (a, b) -> {
            int k = a.app.compareToIgnoreCase(b.app);
            return k != 0 ? k : Long.compare(a.id, b.id); // an app's rows in the order it made them
        });
        return out;
    }

    static final class Row {
        Channel channel;   // null: the app or its row is gone
        final List<Nuvio.Item> items = new ArrayList<>();
        String sig() {
            StringBuilder sb = new StringBuilder(channel == null ? "-" : channel.src());
            for (Nuvio.Item it : items) sb.append('|').append(it.key()).append('#').append(it.cardArt());
            return sb.toString();
        }
    }

    /** The chosen row's titles, in the app's order, at most [max]. Runs on a background thread. */
    static Row load(Context c, String src, int max) {
        Row r = new Row();
        if (!isChannel(src)) return r;
        for (Channel ch : list(c)) if (ch.src().equals(src)) { r.channel = ch; break; }
        if (r.channel == null) return r;
        try (Cursor cur = c.getContentResolver().query(TvContract.buildPreviewProgramsUriForChannel(r.channel.id),
                null, null, null, null)) {
            if (cur != null) {
                List<Nuvio.Item> all = new ArrayList<>();
                List<Long> weights = new ArrayList<>();
                while (cur.moveToNext()) {
                    Nuvio.Item it = Nuvio.read(cur, false);
                    if (it == null || TextUtils.isEmpty(it.cardArt())) continue;
                    if (TextUtils.isEmpty(it.pkg)) it.pkg = r.channel.pkg;
                    it.channel = r.channel.name;
                    all.add(it);
                    weights.add(Nuvio.getLong(cur, TvContract.PreviewPrograms.COLUMN_WEIGHT));
                }
                // Apps order their rows by weight (highest first); equal weights keep the order they were written in.
                Integer[] idx = new Integer[all.size()];
                for (int i = 0; i < idx.length; i++) idx[i] = i;
                java.util.Arrays.sort(idx, (a, b) -> Long.compare(weights.get(b), weights.get(a)));
                for (Integer i : idx) { if (r.items.size() >= max) break; r.items.add(all.get(i)); }
            }
        } catch (Throwable t) {
            Log.w(TAG, "programs", t);
        }
        return r;
    }
}
