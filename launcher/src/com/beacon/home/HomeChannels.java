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
     * Tiles shown at most, before the "See all" tile. Each one keeps a decoded 112x63dp picture (about 250 KB on a
     * 4K Shield). SmartTube usually publishes about 15 per row, so 14 leaves the 15th for the "See all" tile
     * (Anthony, Dec 15). Reduced memory mode keeps 12.
     */
    static final int MAX = 14, MAX_LOW_MEM = 12;

    static final class Channel {
        long id;
        String pkg, name, app, link;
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
                        TvContract.Channels.COLUMN_DISPLAY_NAME, TvContract.Channels.COLUMN_TYPE,
                        TvContract.Channels.COLUMN_APP_LINK_INTENT_URI}, null, null, null)) {
            if (cur != null) while (cur.moveToNext()) {
                // Only the home-screen kind; tuner channels (Live Channels, HDMI inputs) aren't rows.
                if (!TvContract.Channels.TYPE_PREVIEW.equals(cur.getString(3))) continue;
                Channel ch = new Channel();
                ch.id = cur.getLong(0);
                ch.pkg = cur.getString(1);
                ch.name = cur.getString(2);
                ch.link = cur.getString(4);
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
        /** Titles past the limit: how many, and the first one's picture for the "See all" tile. */
        int more;
        final List<String> moreArt = new ArrayList<>();
        String sig() {
            StringBuilder sb = new StringBuilder(channel == null ? "-" : channel.src());
            sb.append("+").append(more);
            for (String a : moreArt) sb.append('|').append(a);
            for (Nuvio.Item it : items) sb.append('|').append(it.key()).append('#').append(it.cardArt());
            return sb.toString();
        }
    }

    /** Opens the app at that row when it gives a link for it, otherwise just the app. */
    static boolean open(Context c, Channel ch) {
        if (!TextUtils.isEmpty(ch.link)) {
            try {
                android.content.Intent i = android.content.Intent.parseUri(ch.link, android.content.Intent.URI_INTENT_SCHEME);
                if (i.getPackage() == null && i.getComponent() == null) i.setPackage(ch.pkg);
                if (Apps.start(c, i)) { Apps.noteLaunch(c, ch.pkg); return true; }
            } catch (Throwable t) {
                Log.w(TAG, "row link", t);
            }
        }
        return Apps.launchPackage(c, ch.pkg);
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
                for (Integer i : idx) {
                    if (r.items.size() < max) { r.items.add(all.get(i)); continue; }
                    r.more++;
                    if (r.moreArt.isEmpty()) r.moreArt.add(all.get(i).cardArt());
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "programs", t);
        }
        return r;
    }
}
