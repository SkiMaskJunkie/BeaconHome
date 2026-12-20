package com.beacon.home;

import android.content.Context;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Menu > Screensaver > Shows: which sources fill the screensaver. Switches for Continue watching, Nuvio's Home rows,
 * Nuvio's own Ambient Mode catalogs and the streaming services; for the rows and services, which ones. Device-wide like the other screensaver
 * settings. Rows and services are stored as the ones switched OFF, so new ones join on their own.
 *
 * If the choices leave nothing to show (everything off, or only an empty Continue watching), the screensaver
 * falls back to Nuvio's rows and then the streaming services, so it never sits on a blank screen.
 */
final class SsSources {
    static final String P_CW = "ss_cw", P_ROWS = "ss_rows", P_SVC = "ss_svc", P_AMB = "ss_nuvio_ambient", P_MUSIC = "ss_music";
    static final String P_ROWS_OFF = "ss_rows_off", P_SVC_OFF = "ss_svc_off";
    private static final String SEP = "\u001f";

    private SsSources() {}

    /** On by default: Continue watching, Now playing music, Nuvio Ambient Mode catalogs (and Nuvio rows). Streaming services start off. */
    static boolean on(Context c, String key) { return U.prefs(c).getBoolean(key, !P_SVC.equals(key)); }

    static Set<String> off(Context c, String key) {
        String raw = U.prefs(c).getString(key, "");
        Set<String> s = new HashSet<>();
        if (!TextUtils.isEmpty(raw)) s.addAll(Arrays.asList(raw.split(SEP)));
        return s;
    }

    static void setOff(Context c, String key, Set<String> off) {
        U.prefs(c).edit().putString(key, TextUtils.join(SEP, off)).apply();
    }

    /** Every source switched off: treated as all on (the screensaver needs something). */
    private static boolean allOff(Context c) { return !on(c, P_CW) && !on(c, P_ROWS) && !on(c, P_SVC) && !on(c, P_AMB); }

    /** Nuvio's own "Continue Watching" Home row name, in the languages Nuvio Beacon names it in. */
    private static final Set<String> CW_NAMES = new HashSet<>(Arrays.asList(
            "continue watching", "continuar assistindo", "continuar a ver", "continuar viendo", "seguir viendo",
            "continuer à regarder", "kontynuuj oglądanie", "lanjutkan menonton", "tiếp tục xem", "izlemeye devam et",
            "продолжить просмотр", "weiterschauen", "weiter ansehen", "continua a guardare", "देखना जारी रखें"));

    /**
     * Nuvio's Continue Watching row, which the Continue watching switch already covers: known by its name, or by
     * most of its titles being on Continue watching.
     */
    static boolean isCwRow(Nuvio.Result r, String channel) {
        if (channel == null) return false;
        if (CW_NAMES.contains(channel.trim().toLowerCase(java.util.Locale.ROOT))) return true;
        Set<String> cw = new HashSet<>();
        for (Nuvio.Item it : r.continueWatching) cw.add(String.valueOf(it.title));
        if (cw.isEmpty()) return false;
        int n = 0, hit = 0;
        for (Nuvio.Item it : r.picks) if (channel.equals(it.channel)) { n++; if (cw.contains(String.valueOf(it.title))) hit++; }
        return n > 0 && hit * 2 >= n;
    }

    /** Names of Nuvio's Home rows that the screensaver can draw from, in Nuvio's order (not its Continue Watching). */
    static List<String> rowNames(Nuvio.Result r) {
        Set<String> s = new LinkedHashSet<>();
        if (r != null) for (Nuvio.Item it : r.picks) if (!TextUtils.isEmpty(it.channel)) s.add(it.channel);
        List<String> out = new ArrayList<>();
        for (String n : s) if (!isCwRow(r, n)) out.add(n);
        return out;
    }

    /** Streaming services the screensaver can draw from (those on the streaming row we can list titles for). */
    static List<Streaming.Service> services(Context c) {
        List<Streaming.Service> out = new ArrayList<>();
        for (Streaming.Service s : Streaming.visible(c)) if (Streaming.canBrowse(c, s)) out.add(s);
        return out;
    }

    /**
     * The titles beacon already has: Continue watching ([cw] plus Nuvio's, if switched on) and Nuvio's Home rows
     * (the chosen ones, if switched on). When the streaming services are off too and this comes out empty, it's
     * every Nuvio title instead.
     */
    static List<Nuvio.Item> own(Context c, Nuvio.Result r, List<Nuvio.Item> cw) {
        boolean all = allOff(c);
        List<Nuvio.Item> out = new ArrayList<>();
        boolean cwOn = all || on(c, P_CW);
        if (cwOn) {
            if (cw != null) out.addAll(cw);
            if (r != null) out.addAll(r.continueWatching);
        }
        if (r != null) {
            // Nuvio's Continue Watching row follows the Continue watching switch, not the rows list
            Set<String> cwRows = new HashSet<>();
            for (Nuvio.Item it : r.picks) if (it.channel != null && !cwRows.contains(it.channel) && isCwRow(r, it.channel)) cwRows.add(it.channel);
            boolean rowsOn = all || on(c, P_ROWS);
            Set<String> hide = all ? new HashSet<>() : off(c, P_ROWS_OFF);
            for (Nuvio.Item it : r.picks) {
                boolean cwRow = it.channel != null && cwRows.contains(it.channel);
                if (cwRow ? cwOn : rowsOn && (it.channel == null || !hide.contains(it.channel))) out.add(it);
            }
        }
        if (!hasArt(out) && !all && !on(c, P_SVC) && !on(c, P_AMB) && r != null) {
            out.addAll(r.continueWatching);
            out.addAll(r.picks);
        }
        return out;
    }

    /**
     * Titles to add (run off the main thread): Nuvio's Ambient Mode titles and the streaming services', each when
     * switched on. The services are left out when switched off, unless nothing else shows.
     */
    static List<Nuvio.Item> extras(Context c, List<Nuvio.Item> own) {
        boolean all = allOff(c);
        List<Nuvio.Item> amb = all || on(c, P_AMB) ? nuvioAmbient(c) : new ArrayList<>();
        List<Nuvio.Item> mine = new ArrayList<>(own);
        mine.addAll(amb);
        amb.addAll(services(c, mine, all));
        return amb;
    }

    private static List<Nuvio.Item> services(Context c, List<Nuvio.Item> own, boolean all) {
        if (!all && !on(c, P_SVC)) return hasArt(own) ? new ArrayList<>() : Streaming.ambientExtras(c, own, null);
        Set<String> hide = all ? null : off(c, P_SVC_OFF);
        List<Nuvio.Item> out = Streaming.ambientExtras(c, own, hide);
        if (out.isEmpty() && hide != null && !hide.isEmpty() && !hasArt(own)) out = Streaming.ambientExtras(c, own, null);
        return out;
    }

    /**
     * The titles Nuvio Beacon's own Ambient Mode shows (the catalogs chosen in Nuvio's Settings > Ambient Mode, or its
     * hero catalogs). Empty when Nuvio Beacon is too old to say, or can't reach its catalogs.
     */
    static List<Nuvio.Item> nuvioAmbient(Context c) {
        List<Nuvio.Item> out = new ArrayList<>();
        try {
            android.os.Bundle b = c.getApplicationContext().getContentResolver()
                    .call(NuvioProfiles.uri(U.beaconApp()), "ambient_slides", null, new android.os.Bundle());
            String json = b == null ? null : b.getString("json");
            if (json == null) return out;
            org.json.JSONArray arr = new org.json.JSONObject(json).optJSONArray("slides");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", ""), bd = o.optString("backdrop", "");
                int colon = id.indexOf(':');
                if (colon <= 0 || TextUtils.isEmpty(bd)) continue;
                Nuvio.Item it = new Nuvio.Item();
                it.pkg = U.nuvio();
                it.type = id.substring(0, colon);
                it.imdbId = id.substring(colon + 1);
                if (it.imdbId.startsWith("tmdb:")) try { it.tmdbId = Long.parseLong(it.imdbId.substring(5)); } catch (NumberFormatException ignored) {}
                it.title = o.optString("title", "");
                if (TextUtils.isEmpty(it.title)) continue;
                it.poster = bd;
                String lg = o.optString("logo", "");
                if (!TextUtils.isEmpty(lg)) it.logo = lg;
                org.json.JSONArray g = o.optJSONArray("genres");
                if (g != null && g.length() > 0) {
                    List<String> gs = new ArrayList<>();
                    for (int k = 0; k < g.length(); k++) gs.add(g.optString(k));
                    it.genre = TextUtils.join(", ", gs);
                }
                out.add(it);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static boolean hasArt(List<Nuvio.Item> l) {
        for (Nuvio.Item it : l) if (!TextUtils.isEmpty(it.art())) return true;
        return false;
    }

    /** Menu value for a row/service source: Off, All, or "2 of 5". */
    static String summary(Context c, String onKey, String offKey, List<String> keys) {
        if (!on(c, onKey)) return L.s(c, R.string.off_caps);
        Set<String> hide = off(c, offKey);
        int n = 0;
        for (String k : keys) if (!hide.contains(k)) n++;
        if (keys.isEmpty() || n == keys.size()) return L.s(c, R.string.ss_src_all);
        return L.s(c, R.string.x_of_y, n, keys.size());
    }
}
