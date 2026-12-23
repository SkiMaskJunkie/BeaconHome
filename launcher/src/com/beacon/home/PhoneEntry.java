package com.beacon.home;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Lets a phone on the same Wi-Fi fill in a form for the TV (typing a 40-character API key with a remote is no fun).
 * A tiny web server on the TV serves one page at a random path, shown as a QR code; when the phone sends the form,
 * the values go to the callback and the server stops. It also stops after 10 minutes or when stop() is called.
 */
final class PhoneEntry {
    interface Result { void got(Map<String, String> fields); }
    interface ResultWithFiles { void got(Map<String, String> fields, Map<String, byte[]> files); }
    /** Called on the main thread the first time a phone opens the page. */
    interface Opened { void opened(); }

    /** One form field: name, label, whether it's a password-style box, its current value, or a file picker. */
    static final class Field {
        final String name, label, value;
        final boolean secret, file;
        Field(String name, String label, boolean secret, String value) {
            this(name, label, secret, value, false);
        }
        Field(String name, String label, boolean secret, String value, boolean file) {
            this.name = name; this.label = label; this.secret = secret;
            this.value = value == null ? "" : value; this.file = file;
        }
    }

    private final String title, saveLabel, doneText;
    private final Field[] fields;
    private final Result result;
    private final ResultWithFiles resultWithFiles;
    private final String token;
    private volatile ServerSocket server;
    private volatile boolean done, seen;
    private volatile Opened onOpened;

    PhoneEntry(String title, String saveLabel, String doneText, Field[] fields, Result result) {
        this.title = title;
        this.saveLabel = saveLabel;
        this.doneText = doneText;
        this.fields = fields;
        this.result = result;
        this.resultWithFiles = null;
        byte[] r = new byte[9];
        new SecureRandom().nextBytes(r);
        StringBuilder t = new StringBuilder();
        for (byte b : r) t.append(String.format("%02x", b & 0xff));
        token = t.toString();
    }

    PhoneEntry(String title, String saveLabel, String doneText, Field[] fields, ResultWithFiles result) {
        this.title = title;
        this.saveLabel = saveLabel;
        this.doneText = doneText;
        this.fields = fields;
        this.result = null;
        this.resultWithFiles = result;
        byte[] r = new byte[9];
        new SecureRandom().nextBytes(r);
        StringBuilder t = new StringBuilder();
        for (byte b : r) t.append(String.format("%02x", b & 0xff));
        token = t.toString();
    }

    void onOpened(Opened o) { onOpened = o; }

    /** Starts listening; returns the URL to put in the QR code, or null when the TV has no local network address. */
    String start(android.content.Context ctx) {
        String ip = localIp(ctx);
        if (ip == null) return null;
        try {
            final ServerSocket ss = new ServerSocket(0);
            server = ss;
            Thread th = new Thread(() -> loop(ss), "beacon-phone-entry");
            th.setDaemon(true);
            th.start();
            U.MAIN.postDelayed(this::stop, 10 * 60_000L);
            return "http://" + ip + ":" + ss.getLocalPort() + "/" + token;
        } catch (Throwable t) {
            return null;
        }
    }

    void stop() {
        done = true;
        ServerSocket ss = server;
        server = null;
        if (ss != null) try { ss.close(); } catch (Throwable ignored) {}
    }

    /**
     * Each connection gets its own short-lived thread: phone browsers open spare connections that send nothing (and
     * Chrome may first try https), and served one at a time those held the real page up for 8 seconds each.
     */
    private void loop(ServerSocket ss) {
        while (!done) {
            final Socket s;
            try {
                s = ss.accept();
            } catch (Throwable t) {
                if (ss.isClosed()) return;
                continue;
            }
            try {
                Thread th = new Thread(() -> {
                    try (Socket c = s) {
                        c.setSoTimeout(8000);
                        handle(c);
                    } catch (Throwable ignored) {}
                }, "beacon-phone-entry-conn");
                th.setDaemon(true);
                th.start();
            } catch (Throwable t) {
                try { s.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private void handle(Socket s) throws Exception {
        InputStream in = new java.io.BufferedInputStream(s.getInputStream());
        // A TLS hello (Chrome trying https first): close straight away so the browser falls back to http quickly.
        in.mark(1);
        int first0 = in.read();
        if (first0 < 0 || first0 == 0x16) return;
        in.reset();
        String head = readHead(in);
        if (head == null) return;
        String first = head.substring(0, Math.max(0, head.indexOf("\r\n")));
        String[] parts = first.split(" ");
        if (parts.length < 2 || !parts[1].equals("/" + token)) { reply(s, "404 Not Found", "Not found"); return; }
        if (parts[0].equals("POST")) {
            int len = 0;
            String contentType = "";
            for (String line : head.split("\r\n")) {
                String low = line.toLowerCase(java.util.Locale.ROOT);
                if (low.startsWith("content-length:")) len = Integer.parseInt(line.substring(15).trim());
                else if (low.startsWith("content-type:")) contentType = line.substring(13).trim();
            }
            boolean isMultipart = contentType.toLowerCase(java.util.Locale.ROOT).contains("multipart/form-data");
            int maxLen = isMultipart ? 12 * 1024 * 1024 : 4096;
            if (len <= 0 || len > maxLen) { reply(s, "400 Bad Request", "Bad request (file too large or empty)"); return; }
            byte[] body = new byte[len];
            int got = 0;
            while (got < len) {
                int n = in.read(body, got, len - got);
                if (n < 0) break;
                got += n;
            }
            final Map<String, String> f = new HashMap<>();
            final Map<String, byte[]> files = new HashMap<>();
            if (isMultipart) {
                parseMultipart(body, got, contentType, f, files);
            } else {
                for (String kv : new String(body, 0, got, StandardCharsets.UTF_8).split("&")) {
                    int eq = kv.indexOf('=');
                    if (eq > 0) f.put(URLDecoder.decode(kv.substring(0, eq), "UTF-8"), URLDecoder.decode(kv.substring(eq + 1), "UTF-8").trim());
                }
            }
            synchronized (this) {
                if (done) { reply(s, "200 OK", page(true)); return; }
                done = true;
            }
            reply(s, "200 OK", page(true));
            U.MAIN.post(() -> {
                stop();
                if (resultWithFiles != null) resultWithFiles.got(f, files);
                else if (result != null) result.got(f);
            });
        } else {
            reply(s, "200 OK", page(false));
            if (!seen) {
                seen = true;
                final Opened o = onOpened;
                if (o != null) U.MAIN.post(o::opened);
            }
        }
    }

    private static String readHead(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c, state = 0;
        while ((c = in.read()) >= 0) {
            b.write(c);
            if (b.size() > 8192) return null;
            state = c == '\r' ? (state == 2 ? 3 : 1) : (c == '\n' && (state == 1 || state == 3)) ? state + 1 : 0;
            if (state == 4) return b.toString("UTF-8");
        }
        return null;
    }

    private static void reply(Socket s, String status, String html) throws Exception {
        byte[] body = html.getBytes(StandardCharsets.UTF_8);
        OutputStream out = s.getOutputStream();
        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\n"
                + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    private static void parseMultipart(byte[] body, int len, String contentType, Map<String, String> fields, Map<String, byte[]> files) {
        String boundary = null;
        for (String p : contentType.split(";")) {
            String t = p.trim();
            if (t.toLowerCase(java.util.Locale.ROOT).startsWith("boundary=")) {
                boundary = t.substring(9).trim();
                if (boundary.startsWith("\"") && boundary.endsWith("\"") && boundary.length() >= 2)
                    boundary = boundary.substring(1, boundary.length() - 1);
                break;
            }
        }
        if (boundary == null || boundary.isEmpty()) return;
        byte[] sep = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
        byte[] crlf2 = new byte[] { '\r', '\n', '\r', '\n' };
        int pos = indexOf(body, len, sep, 0);
        while (pos >= 0) {
            int partStart = pos + sep.length;
            if (partStart + 1 < len && body[partStart] == '-' && body[partStart + 1] == '-') break;
            if (partStart + 1 < len && body[partStart] == '\r' && body[partStart + 1] == '\n') partStart += 2;
            int nextPos = indexOf(body, len, sep, partStart);
            if (nextPos < 0) break;
            int partEnd = nextPos;
            if (partEnd >= 2 && body[partEnd - 2] == '\r' && body[partEnd - 1] == '\n') partEnd -= 2;

            int hdrEnd = indexOf(body, partEnd, crlf2, partStart);
            if (hdrEnd > partStart) {
                String hdr = new String(body, partStart, hdrEnd - partStart, StandardCharsets.UTF_8);
                int dataStart = hdrEnd + 4;
                int dataLen = Math.max(0, partEnd - dataStart);
                String name = null;
                boolean isFile = false;
                for (String hl : hdr.split("\r\n")) {
                    if (hl.toLowerCase(java.util.Locale.ROOT).startsWith("content-disposition:")) {
                        name = extractParam(hl, "name");
                        String fn = extractParam(hl, "filename");
                        if (fn != null) isFile = true;
                    }
                }
                if (name != null) {
                    if (isFile) {
                        if (dataLen > 0) {
                            byte[] raw = new byte[dataLen];
                            System.arraycopy(body, dataStart, raw, 0, dataLen);
                            files.put(name, raw);
                        }
                    } else {
                        fields.put(name, new String(body, dataStart, dataLen, StandardCharsets.UTF_8).trim());
                    }
                }
            }
            pos = nextPos;
        }
    }

    private static String extractParam(String header, String key) {
        String target = key.toLowerCase(java.util.Locale.ROOT) + "=\"";
        String low = header.toLowerCase(java.util.Locale.ROOT);
        int i = low.indexOf(target);
        if (i < 0) return null;
        int start = i + target.length();
        int end = header.indexOf('"', start);
        return end >= start ? header.substring(start, end) : null;
    }

    private static int indexOf(byte[] data, int len, byte[] pat, int from) {
        outer:
        for (int i = from; i <= len - pat.length; i++) {
            for (int j = 0; j < pat.length; j++) {
                if (data[i + j] != pat[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private String page(boolean saved) {
        boolean hasFile = false;
        for (Field f : fields) if (f.file) { hasFile = true; break; }
        StringBuilder h = new StringBuilder("<!doctype html><html><head><meta charset=utf-8>"
                + "<meta name=viewport content='width=device-width,initial-scale=1'><title>beacon</title><style>"
                + "body{margin:0;font:16px system-ui,sans-serif;background:#0b0f1a;color:#eef2ff;padding:24px 16px}"
                + "h1{font-size:20px;margin:0 0 20px}label{display:block;font-size:14px;opacity:.75;margin:16px 0 6px}"
                + "input{box-sizing:border-box;width:100%;padding:12px;border-radius:10px;border:1px solid #33405e;background:#141b2d;color:#fff;font-size:16px}"
                + "button{margin-top:24px;width:100%;padding:14px;border:0;border-radius:10px;background:#5ad1ff;color:#0b0f1a;font-size:17px;font-weight:600}"
                + "</style></head><body><h1>beacon · ").append(esc(title)).append("</h1>");
        if (saved) {
            h.append("<p>").append(esc(doneText)).append("</p>");
        } else {
            h.append("<form method=post").append(hasFile ? " enctype='multipart/form-data'" : "")
                    .append(" action='/").append(token).append("'>");
            for (Field f : fields) {
                h.append("<label>").append(esc(f.label)).append("</label>");
                if (f.file) {
                    h.append("<input type=file accept='image/*' name='").append(f.name).append("'>");
                } else {
                    h.append("<input").append(f.secret ? " type=password" : "")
                            .append(" name='").append(f.name)
                            .append("' autocomplete=off autocapitalize=off spellcheck=false value='").append(esc(f.value)).append("'>");
                }
            }
            h.append("<button type=submit>").append(esc(saveLabel)).append("</button></form>");
        }
        return h.append("</body></html>").toString();
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;").replace("\"", "&quot;");
    }

    /**
     * The TV's address on the home network. Asks Android which network is the Wi-Fi or Ethernet one first; listing the
     * network interfaces directly can pick Wi-Fi Direct (p2p, 192.168.49.x) or come back empty on newer Android.
     */
    static String localIp(android.content.Context ctx) {
        try {
            android.net.ConnectivityManager cm = ctx.getSystemService(android.net.ConnectivityManager.class);
            java.util.List<android.net.Network> nets = new java.util.ArrayList<>();
            android.net.Network active = cm.getActiveNetwork();
            if (active != null) nets.add(active);
            for (android.net.Network n : cm.getAllNetworks()) if (!n.equals(active)) nets.add(n);
            for (android.net.Network n : nets) {
                android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc == null || !(nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                        || nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
                android.net.LinkProperties lp = cm.getLinkProperties(n);
                if (lp == null) continue;
                for (android.net.LinkAddress la : lp.getLinkAddresses()) {
                    InetAddress a = la.getAddress();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress() && !a.isLinkLocalAddress()) return a.getHostAddress();
                }
            }
        } catch (Throwable ignored) {}
        try {
            String fallback = null;
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String name = ni.getName();
                if (ni.isLoopback() || name.startsWith("tun") || name.startsWith("p2p") || name.startsWith("ap")
                        || name.startsWith("rmnet") || name.startsWith("dummy") || name.startsWith("docker")) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses()))
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        if (name.startsWith("wlan") || name.startsWith("eth")) return a.getHostAddress();
                        if (fallback == null) fallback = a.getHostAddress();
                    }
            }
            return fallback;
        } catch (Throwable ignored) {}
        return null;
    }
}
