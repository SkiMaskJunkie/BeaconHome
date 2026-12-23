package com.beacon.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Loads Live TV channels from a custom M3U playlist (such as Dispatcharr) and
 * optionally matches programme listings from an XMLTV EPG URL.
 */
final class M3uGuide {
    static final String CC = "m3u";
    static final String P_MODE = "guide_m3u_mode";
    static final String P_M3U_URL = "guide_m3u_url";
    static final String P_EPG_URL = "guide_epg_url";
    static final String P_XC_HOST = "guide_xc_host";
    static final String P_XC_USER = "guide_xc_user";
    static final String P_XC_PASS = "guide_xc_pass";
    static final String P_XC_FMT = "guide_xc_fmt";

    private static final Pattern ATTR = Pattern.compile("([A-Za-z0-9_-]+)\\s*=\\s*(?:\"([^\"]*)\"|([^\\s,]+))");
    private static final Pattern XMLTV_TS = Pattern.compile("^(\\d{14})(?:\\s*([+-])(\\d{2})(\\d{2}))?");
    private static final long PAST_SEC = 4L * 3600L;
    private static final long FUTURE_SEC = 48L * 3600L;

    private M3uGuide() {}

    static boolean isMode(SharedPreferences p) { return p.getBoolean(P_MODE, false); }
    static String m3uUrl(SharedPreferences p) { return p.getString(P_M3U_URL, "").trim(); }
    static String epgUrl(SharedPreferences p) { return p.getString(P_EPG_URL, "").trim(); }
    static String xcHost(SharedPreferences p) { return p.getString(P_XC_HOST, "").trim(); }
    static String xcUser(SharedPreferences p) { return p.getString(P_XC_USER, "").trim(); }
    static String xcPass(SharedPreferences p) { return p.getString(P_XC_PASS, "").trim(); }
    static String xcFmt(SharedPreferences p) {
        String f = p.getString(P_XC_FMT, "ts").trim().toLowerCase(Locale.ROOT);
        return ("m3u8".equals(f) || "hls".equals(f)) ? "m3u8" : "ts";
    }

    private static String normHost(String host) {
        String h = host == null ? "" : host.trim();
        while (h.endsWith("/")) h = h.substring(0, h.length() - 1);
        if (!h.isEmpty() && !h.toLowerCase(Locale.ROOT).startsWith("http://") && !h.toLowerCase(Locale.ROOT).startsWith("https://")) {
            h = "http://" + h;
        }
        return h;
    }

    private static String enc(String s) {
        try { return java.net.URLEncoder.encode(s == null ? "" : s.trim(), "UTF-8"); } catch (Exception e) { return s == null ? "" : s.trim(); }
    }

    static String buildXtreamM3uUrl(String host, String user, String pass, String fmt) {
        String f = (fmt != null && (fmt.trim().equalsIgnoreCase("m3u8") || fmt.trim().equalsIgnoreCase("hls"))) ? "m3u8" : "ts";
        return normHost(host) + "/get.php?username=" + enc(user) + "&password=" + enc(pass) + "&type=m3u_plus&output=" + f;
    }

    static String buildXtreamEpgUrl(String host, String user, String pass) {
        return normHost(host) + "/xmltv.php?username=" + enc(user) + "&password=" + enc(pass);
    }

    static File m3uCache(Context c) { return new File(c.getCacheDir(), "guide_dispatcharr.m3u"); }
    static File epgCache(Context c) { return new File(c.getCacheDir(), "guide_dispatcharr.xmltv"); }

    static final class Parsed {
        final List<GuideActivity.Ch> channels = new ArrayList<>();
        final Map<String, String> groups = new HashMap<>();
    }

    /** Downloads a URL to a file (transparently handling HTTP redirects and gzip). */
    static void download(String rawUrl, File out) throws Exception {
        String url = rawUrl.trim();
        HttpURLConnection con = null;
        for (int hops = 0; hops < 5; hops++) {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setConnectTimeout(15000);
            con.setReadTimeout(45000);
            con.setInstanceFollowRedirects(true);
            con.setRequestProperty("User-Agent", "BeaconHome/2.0 (Android TV)");
            con.setRequestProperty("Accept-Encoding", "gzip");
            int code = con.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = con.getHeaderField("Location");
                con.disconnect();
                if (loc == null || loc.isEmpty()) throw new Exception("HTTP " + code);
                url = new URL(new URL(url), loc).toString();
                continue;
            }
            if (code != 200) {
                con.disconnect();
                throw new Exception("HTTP " + code);
            }
            File tmp = new File(out.getParentFile(), out.getName() + ".tmp");
            String enc = con.getContentEncoding();
            try (InputStream raw = con.getInputStream();
                 InputStream in = (enc != null && enc.toLowerCase(Locale.ROOT).contains("gzip"))
                         ? new GZIPInputStream(raw) : raw;
                 FileOutputStream fos = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
            } finally {
                con.disconnect();
            }
            if (!tmp.renameTo(out)) {
                // Fallback if destination already exists on some filesystems
                if (out.exists()) out.delete();
                if (!tmp.renameTo(out)) throw new Exception("Failed to save cache file");
            }
            return;
        }
        throw new Exception("Too many redirects");
    }

    /** Reads a cached M3U file as UTF-8 text. */
    static String readFile(File f) throws Exception {
        try (InputStream in = maybeGzip(new FileInputStream(f));
             ByteArrayOutputStream bo = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static InputStream maybeGzip(InputStream raw) throws Exception {
        BufferedInputStream bin = new BufferedInputStream(raw);
        bin.mark(2);
        int b1 = bin.read();
        int b2 = bin.read();
        bin.reset();
        if (b1 == 0x1f && b2 == 0x8b) return new GZIPInputStream(bin);
        return bin;
    }

    /** Parses an M3U playlist string into GuideActivity channels + group names. */
    static Parsed parseM3u(String text) {
        Parsed res = new Parsed();
        if (text == null) return res;
        // Strip UTF-8 BOM if present
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') text = text.substring(1);
        String[] lines = text.split("\\r?\\n");
        Set<String> usedIds = new HashSet<>();

        String curTvgId = null, curName = null, curLogo = null, curGroup = null, curChno = null;
        String curUa = null, curRef = null;
        boolean hasExtinf = false;
        boolean anyChno = false;

        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;

            if (line.startsWith("#EXTINF:")) {
                hasExtinf = true;
                curTvgId = null; curName = null; curLogo = null; curGroup = null; curChno = null;
                curUa = null; curRef = null;

                int comma = findTitleComma(line);
                String meta = comma >= 0 ? line.substring(8, comma) : line.substring(8);
                String title = comma >= 0 ? line.substring(comma + 1).trim() : "";

                Matcher m = ATTR.matcher(meta);
                String tvgName = null;
                while (m.find()) {
                    String k = m.group(1).toLowerCase(Locale.ROOT);
                    String v = m.group(2) != null ? m.group(2).trim() : m.group(3).trim();
                    if ("tvg-id".equals(k) || "channel-id".equals(k)) curTvgId = v;
                    else if ("tvg-name".equals(k)) tvgName = v;
                    else if ("tvg-logo".equals(k)) curLogo = v;
                    else if ("group-title".equals(k)) curGroup = v;
                    else if ("tvg-chno".equals(k) || "channel-number".equals(k)) curChno = v;
                }
                curName = !title.isEmpty() ? title : (tvgName != null && !tvgName.isEmpty() ? tvgName : "Channel");
                continue;
            }

            if (line.startsWith("#EXTVLCOPT:")) {
                String opt = line.substring(11).trim();
                int eq = opt.indexOf('=');
                if (eq > 0) {
                    String k = opt.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                    String v = opt.substring(eq + 1).trim();
                    if ("http-user-agent".equals(k)) curUa = v;
                    else if ("http-referrer".equals(k) || "http-referer".equals(k)) curRef = v;
                }
                continue;
            }

            if (line.startsWith("#EXTGRP:")) {
                String g = line.substring(8).trim();
                if (!g.isEmpty() && TextUtils.isEmpty(curGroup)) curGroup = g;
                continue;
            }

            if (line.startsWith("#")) continue;

            // Stream URL line
            if (!hasExtinf) continue;
            hasExtinf = false;
            if (!line.contains("://")) continue;

            GuideActivity.Ch c = new GuideActivity.Ch();
            c.cc = CC;
            String baseId = !TextUtils.isEmpty(curTvgId) ? curTvgId : slug(curName);
            if (baseId.isEmpty()) baseId = "ch" + (res.channels.size() + 1);
            String id = baseId;
            int dup = 2;
            while (!usedIds.add(id)) {
                id = baseId + "_" + dup++;
            }
            c.id = id;
            c.name = curName != null ? curName : "Channel " + (res.channels.size() + 1);
            c.logo = TextUtils.isEmpty(curLogo) ? null : curLogo;
            c.works = true;
            c.srcs = new String[] { CC };
            c.langs = new String[] { "all" };

            if (!TextUtils.isEmpty(curGroup)) {
                String gSlug = slug(curGroup);
                if (!gSlug.isEmpty()) {
                    c.cats = new String[] { gSlug };
                    res.groups.put(gSlug, curGroup.trim());
                }
            }

            int num = 0;
            if (!TextUtils.isEmpty(curChno)) {
                try {
                    num = Integer.parseInt(curChno.trim().replaceAll("\\..*$", ""));
                    if (num > 0) anyChno = true;
                } catch (Exception ignored) {}
            }
            c.num = num;

            JSONObject s = new JSONObject();
            try {
                s.put("u", line);
                if (!TextUtils.isEmpty(curUa)) s.put("a", curUa);
                if (!TextUtils.isEmpty(curRef)) s.put("r", curRef);
            } catch (Exception ignored) {}
            JSONArray sa = new JSONArray();
            sa.put(s);
            c.streams = sa;

            res.channels.add(c);
        }

        if (anyChno) {
            Collections.sort(res.channels, (a, b) -> {
                int na = a.num > 0 ? a.num : Integer.MAX_VALUE;
                int nb = b.num > 0 ? b.num : Integer.MAX_VALUE;
                if (na != nb) return Integer.compare(na, nb);
                return a.name.compareToIgnoreCase(b.name);
            });
        }
        for (int i = 0; i < res.channels.size(); i++) {
            if (res.channels.get(i).num <= 0) res.channels.get(i).num = i + 1;
        }
        return res;
    }

    /** Finds the comma separating #EXTINF attributes from the channel title (ignoring commas inside quotes). */
    private static int findTitleComma(String line) {
        boolean inQuote = false;
        for (int i = 8; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') inQuote = !inQuote;
            else if (ch == ',' && !inQuote) return i;
        }
        return -1;
    }

    private static String slug(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).trim().replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
    }

    /** Parses an XMLTV EPG file and attaches matching programmes to the provided channels. */
    static int attachXmltv(File xmltvFile, List<GuideActivity.Ch> channels) {
        if (xmltvFile == null || !xmltvFile.exists() || channels.isEmpty()) return 0;

        // Build fast lookup maps: exact id, lowercase id, and lowercase display name
        Map<String, List<GuideActivity.Ch>> byId = new HashMap<>();
        Map<String, List<GuideActivity.Ch>> byName = new HashMap<>();
        for (GuideActivity.Ch c : channels) {
            add(byId, c.id, c);
            if (c.id != null) add(byId, c.id.toLowerCase(Locale.ROOT), c);
            if (c.name != null) add(byName, c.name.trim().toLowerCase(Locale.ROOT), c);
        }

        // Also map xmltv <channel id="..."> display-names to our channels as a fallback
        Map<String, List<GuideActivity.Ch>> xmlIdToCh = new HashMap<>();

        long nowSec = System.currentTimeMillis() / 1000L;
        long minEnd = nowSec - PAST_SEC;
        long maxStart = nowSec + FUTURE_SEC;

        SimpleDateFormat utcFmt = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US);
        utcFmt.setTimeZone(TimeZone.getTimeZone("UTC"));

        int matchedProgs = 0;
        try (InputStream in = maybeGzip(new FileInputStream(xmltvFile))) {
            XmlPullParser p = Xml.newPullParser();
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
            p.setInput(in, "UTF-8");

            int ev = p.getEventType();
            String curXmlChId = null;
            List<GuideActivity.Ch> curTargets = null;
            GuideActivity.Prog curProg = null;
            String curTag = null;
            StringBuilder text = new StringBuilder();

            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    String tag = p.getName();
                    curTag = tag;
                    text.setLength(0);

                    if ("channel".equals(tag)) {
                        curXmlChId = p.getAttributeValue(null, "id");
                    } else if ("programme".equals(tag)) {
                        String chAttr = p.getAttributeValue(null, "channel");
                        curTargets = lookup(chAttr, byId, xmlIdToCh);
                        if (curTargets != null) {
                            long s = parseXmltvTime(p.getAttributeValue(null, "start"), utcFmt);
                            long e = parseXmltvTime(p.getAttributeValue(null, "stop"), utcFmt);
                            if (s > 0 && e > s && e >= minEnd && s <= maxStart) {
                                curProg = new GuideActivity.Prog();
                                curProg.s = s;
                                curProg.e = e;
                            } else {
                                curProg = null;
                            }
                        } else {
                            curProg = null;
                        }
                    } else if (curProg != null && "icon".equals(tag)) {
                        String src = p.getAttributeValue(null, "src");
                        if (!TextUtils.isEmpty(src) && curProg.img == null) curProg.img = src;
                    }
                } else if (ev == XmlPullParser.TEXT) {
                    if (curTag != null && (curProg != null || curXmlChId != null)) {
                        text.append(p.getText());
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    String tag = p.getName();
                    String val = text.toString().trim();
                    if (curXmlChId != null && "display-name".equals(tag) && !val.isEmpty()) {
                        List<GuideActivity.Ch> hits = byName.get(val.toLowerCase(Locale.ROOT));
                        if (hits != null) {
                            for (GuideActivity.Ch c : hits) add(xmlIdToCh, curXmlChId, c);
                        }
                    } else if ("channel".equals(tag)) {
                        curXmlChId = null;
                    } else if (curProg != null) {
                        if ("title".equals(tag) && curProg.t == null) curProg.t = val;
                        else if ("sub-title".equals(tag) && curProg.sub == null) curProg.sub = val;
                        else if ("desc".equals(tag) && curProg.desc == null) curProg.desc = val;
                        else if ("category".equals(tag) && curProg.cat == null) curProg.cat = val;
                        else if ("programme".equals(tag)) {
                            if (!TextUtils.isEmpty(curProg.t) && curTargets != null) {
                                for (GuideActivity.Ch c : curTargets) {
                                    c.progs.add(curProg);
                                    c.guide = true;
                                    c.full = true;
                                }
                                matchedProgs++;
                            }
                            curProg = null;
                            curTargets = null;
                        }
                    }
                    curTag = null;
                }
                ev = p.next();
            }
        } catch (Exception ignored) {
            // Return whatever programmes parsed before any error
        }

        for (GuideActivity.Ch c : channels) {
            if (!c.progs.isEmpty()) {
                Collections.sort(c.progs, (a, b) -> {
                    int cmp = Long.compare(a.s, b.s);
                    return cmp != 0 ? cmp : Long.compare(a.e, b.e);
                });
                // Remove duplicate/overlapping entries from XMLTV
                List<GuideActivity.Prog> clean = new ArrayList<>(c.progs.size());
                GuideActivity.Prog last = null;
                for (GuideActivity.Prog pr : c.progs) {
                    if (last != null && pr.s == last.s && pr.e == last.e
                            && (pr.t != null && pr.t.equals(last.t))) {
                        continue;
                    }
                    if (last != null && pr.s < last.e) {
                        if (pr.e <= last.e) continue;
                        last.e = pr.s;
                        if (last.e <= last.s) {
                            clean.set(clean.size() - 1, pr);
                            last = pr;
                            continue;
                        }
                    }
                    clean.add(pr);
                    last = pr;
                }
                c.progs = clean;
            }
        }
        return matchedProgs;
    }

    private static List<GuideActivity.Ch> lookup(
            String chAttr,
            Map<String, List<GuideActivity.Ch>> byId,
            Map<String, List<GuideActivity.Ch>> xmlIdToCh) {
        if (chAttr == null || chAttr.isEmpty()) return null;
        List<GuideActivity.Ch> l = byId.get(chAttr);
        if (l != null) return l;
        l = byId.get(chAttr.toLowerCase(Locale.ROOT));
        if (l != null) return l;
        return xmlIdToCh.get(chAttr);
    }

    private static void add(Map<String, List<GuideActivity.Ch>> map, String key, GuideActivity.Ch ch) {
        if (key == null || key.isEmpty()) return;
        List<GuideActivity.Ch> l = map.get(key);
        if (l == null) {
            l = new ArrayList<>(1);
            map.put(key, l);
        }
        if (!l.contains(ch)) l.add(ch);
    }

    private static long parseXmltvTime(String s, SimpleDateFormat utcFmt) {
        if (s == null) return 0;
        Matcher m = XMLTV_TS.matcher(s.trim());
        if (!m.find()) return 0;
        try {
            Date d = utcFmt.parse(m.group(1));
            if (d == null) return 0;
            long sec = d.getTime() / 1000L;
            String sign = m.group(2);
            if (sign != null) {
                int hh = Integer.parseInt(m.group(3));
                int mm = Integer.parseInt(m.group(4));
                long offset = hh * 3600L + mm * 60L;
                // XMLTV offset is local minus UTC, so subtract it to get UTC
                sec += "+".equals(sign) ? -offset : offset;
            }
            return sec;
        } catch (Exception e) {
            return 0;
        }
    }
}
