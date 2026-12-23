package com.beacon.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/**
 * Per-app custom display name, icon, and banner stored locally on the TV.
 * Values are entered via QR code (phone on the same Wi-Fi) or manually with the remote.
 */
final class AppCustom {
    private static final String P_LABEL = "custom_label_";
    private static final String P_ICON_URL = "custom_icon_url_";
    private static final String P_BANNER_URL = "custom_banner_url_";

    private AppCustom() {}

    private static String safeName(String pkg) {
        return pkg.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    static File iconFile(Context c, String pkg) {
        File dir = new File(c.getFilesDir(), "custom_icons");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, safeName(pkg) + ".png");
    }

    static File bannerFile(Context c, String pkg) {
        File dir = new File(c.getFilesDir(), "custom_banners");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, safeName(pkg) + ".png");
    }

    static boolean hasCustom(Context c, SharedPreferences prefs, String pkg) {
        return !TextUtils.isEmpty(prefs.getString(P_LABEL + pkg, ""))
                || iconFile(c, pkg).exists()
                || bannerFile(c, pkg).exists();
    }

    /** Applies any saved custom name, icon, or banner to an app entry. */
    static void apply(Context c, SharedPreferences prefs, Apps.App a) {
        if (a == null || a.pkg == null) return;
        String lbl = prefs.getString(P_LABEL + a.pkg, "");
        if (!TextUtils.isEmpty(lbl)) a.label = lbl;

        File ic = iconFile(c, a.pkg);
        if (ic.exists()) {
            try {
                Bitmap bm = BitmapFactory.decodeFile(ic.getAbsolutePath());
                if (bm != null) {
                    a.icon = new BitmapDrawable(c.getResources(), bm);
                    a.color = Apps.dominant(a.icon);
                }
            } catch (Throwable ignored) {}
        }

        File bn = bannerFile(c, a.pkg);
        if (bn.exists()) {
            try {
                Bitmap bm = BitmapFactory.decodeFile(bn.getAbsolutePath());
                if (bm != null) {
                    a.banner = new BitmapDrawable(c.getResources(), bm);
                }
            } catch (Throwable ignored) {}
        }
    }

    /** Clears custom name, icon, and banner for the given app package. */
    static void reset(Context c, SharedPreferences prefs, String pkg) {
        prefs.edit()
                .remove(P_LABEL + pkg)
                .remove(P_ICON_URL + pkg)
                .remove(P_BANNER_URL + pkg)
                .apply();
        File ic = iconFile(c, pkg);
        if (ic.exists()) ic.delete();
        File bn = bannerFile(c, pkg);
        if (bn.exists()) bn.delete();
        Apps.clearBannerCache();
    }

    /** Decodes raw image bytes (from phone upload or download), scales down if oversized, and saves as PNG. */
    private static void saveImageBytes(byte[] data, File out, int maxDim) throws Exception {
        Bitmap bm = BitmapFactory.decodeByteArray(data, 0, data.length);
        if (bm == null) throw new Exception("Not a valid image");
        int w = bm.getWidth(), h = bm.getHeight();
        if (w > maxDim || h > maxDim) {
            float scale = Math.min(maxDim / (float) w, maxDim / (float) h);
            int nw = Math.max(1, Math.round(w * scale));
            int nh = Math.max(1, Math.round(h * scale));
            Bitmap scaled = Bitmap.createScaledBitmap(bm, nw, nh, true);
            if (scaled != bm) bm.recycle();
            bm = scaled;
        }
        File tmp = new File(out.getParentFile(), out.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            bm.compress(Bitmap.CompressFormat.PNG, 95, fos);
        } finally {
            bm.recycle();
        }
        if (out.exists()) out.delete();
        if (!tmp.renameTo(out)) throw new Exception("Failed to save image");
    }

    /** Downloads an image URL, scales it down if oversized, and saves it as a local PNG. */
    private static void downloadImage(String rawUrl, File out, int maxDim) throws Exception {
        String url = rawUrl.trim();
        HttpURLConnection con = null;
        byte[] data;
        for (int hops = 0; hops < 5; hops++) {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setConnectTimeout(10000);
            con.setReadTimeout(20000);
            con.setInstanceFollowRedirects(true);
            con.setRequestProperty("User-Agent", "BeaconHome/2.0 (Android TV)");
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
            try (InputStream in = con.getInputStream();
                 ByteArrayOutputStream bo = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                data = bo.toByteArray();
            } finally {
                con.disconnect();
            }
            saveImageBytes(data, out, maxDim);
            return;
        }
        throw new Exception("Too many redirects");
    }

    /** Shows QR code dialog (with manual fallback and Reset option) to customize an app's name, icon, or banner. */
    static void showDialog(final Activity act, final Apps.App app, final Runnable onChanged) {
        final SharedPreferences prefs = U.prefs(act);
        final String curLabel = prefs.getString(P_LABEL + app.pkg, app.label);
        final String curIconUrl = prefs.getString(P_ICON_URL + app.pkg, "");
        final String curBannerUrl = prefs.getString(P_BANNER_URL + app.pkg, "");
        final boolean isCustom = hasCustom(act, prefs, app.pkg);

        final AlertDialog[] dlg = new AlertDialog[1];
        final PhoneEntry pe = new PhoneEntry("Customize " + app.label, "Save", "Saved! Check your TV.",
                new PhoneEntry.Field[] {
                        new PhoneEntry.Field("name", "Display name", false, curLabel),
                        new PhoneEntry.Field("icon_file", "Upload icon picture from your phone (optional)", false, "", true),
                        new PhoneEntry.Field("banner_file", "Upload banner picture from your phone (optional, 16:9)", false, "", true),
                        new PhoneEntry.Field("icon", "Or custom icon image URL (optional)", false, curIconUrl),
                        new PhoneEntry.Field("banner", "Or custom banner image URL (optional, 16:9)", false, curBannerUrl),
                }, (f, files) -> {
                    if (dlg[0] != null) dlg[0].dismiss();
                    save(act, prefs, app, f.get("name"), f.get("icon"), f.get("banner"),
                            files.get("icon_file"), files.get("banner_file"), onChanged);
                });
        String url = pe.start(act);
        Bitmap qr = url == null ? null : Qr.bitmap(url, V.dp(220));
        if (qr == null) {
            pe.stop();
            showManual(act, prefs, app, curLabel, curIconUrl, curBannerUrl, isCustom, onChanged);
            return;
        }
        android.graphics.drawable.BitmapDrawable qd = new android.graphics.drawable.BitmapDrawable(act.getResources(), qr);
        qd.setFilterBitmap(false);
        qd.setAntiAlias(false);
        ImageView iv = new ImageView(act);
        iv.setImageDrawable(qd);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(V.dp(20), V.dp(8), V.dp(20), V.dp(4));
        box.addView(iv, new LinearLayout.LayoutParams(qr.getWidth(), qr.getHeight()));
        box.addView(V.dim(V.text(act, url, 11, 500, V.TEXT), 0.7f), lp(0, 8, 0, 0));
        final TextView st = V.text(act, "Waiting for phone...", 12, 500, V.TEXT);
        st.setGravity(Gravity.CENTER_HORIZONTAL);
        box.addView(st, lp(0, 6, 0, 0));
        pe.onOpened(() -> st.setText("Phone connected — edit name or paste image URLs and tap Save."));

        AlertDialog.Builder b = new AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Customize " + app.label)
                .setMessage("Scan with your phone on the same Wi-Fi to rename, upload a picture from your phone, or paste image URLs.")
                .setView(box)
                .setNeutralButton("Enter manually", (d, w) -> showManual(act, prefs, app, curLabel, curIconUrl, curBannerUrl, isCustom, onChanged))
                .setNegativeButton("Cancel", null)
                .setOnDismissListener(d -> pe.stop());
        if (isCustom) {
            b.setPositiveButton("Reset default", (d, w) -> {
                reset(act, prefs, app.pkg);
                Toast.makeText(act, "Reset " + app.pkg + " to default", Toast.LENGTH_SHORT).show();
                if (onChanged != null) onChanged.run();
            });
        }
        dlg[0] = b.create();
        dlg[0].show();
        Button man = dlg[0].getButton(DialogInterface.BUTTON_NEUTRAL);
        if (man != null) man.requestFocus();
    }

    private static void showManual(
            final Activity act,
            final SharedPreferences prefs,
            final Apps.App app,
            String curLabel,
            String curIconUrl,
            String curBannerUrl,
            boolean isCustom,
            final Runnable onChanged) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(V.dp(20), V.dp(8), V.dp(20), V.dp(4));

        final EditText nameIn = new EditText(act);
        nameIn.setSingleLine(true);
        nameIn.setHint("App display name");
        nameIn.setText(curLabel);

        final EditText iconIn = new EditText(act);
        iconIn.setSingleLine(true);
        iconIn.setHint("https://example.com/icon.png (optional)");
        iconIn.setText(curIconUrl);

        final EditText bannerIn = new EditText(act);
        bannerIn.setSingleLine(true);
        bannerIn.setHint("https://example.com/banner.png (optional)");
        bannerIn.setText(curBannerUrl);

        box.addView(V.text(act, "Display name", 12, 700, V.TEXT));
        box.addView(nameIn, lpW(0, 2, 0, 10));
        box.addView(V.text(act, "Custom icon URL (optional)", 12, 700, V.TEXT));
        box.addView(iconIn, lpW(0, 2, 0, 10));
        box.addView(V.text(act, "Custom banner URL (optional, 16:9)", 12, 700, V.TEXT));
        box.addView(bannerIn, lpW(0, 2, 0, 4));

        AlertDialog.Builder b = new AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Customize " + app.label)
                .setView(box)
                .setPositiveButton("Save", (d, w) -> save(act, prefs, app,
                        nameIn.getText().toString(),
                        iconIn.getText().toString(),
                        bannerIn.getText().toString(),
                        null, null,
                        onChanged))
                .setNegativeButton("Cancel", null);
        if (isCustom) {
            b.setNeutralButton("Reset default", (d, w) -> {
                reset(act, prefs, app.pkg);
                if (onChanged != null) onChanged.run();
            });
        }
        b.show();
    }

    private static void save(
            final Activity act,
            final SharedPreferences prefs,
            final Apps.App app,
            String rawName,
            String rawIconUrl,
            String rawBannerUrl,
            final byte[] iconBytes,
            final byte[] bannerBytes,
            final Runnable onChanged) {
        final String name = rawName == null ? "" : rawName.trim();
        final String iconUrl = rawIconUrl == null ? "" : rawIconUrl.trim();
        final String bannerUrl = rawBannerUrl == null ? "" : rawBannerUrl.trim();
        final String prevIconUrl = prefs.getString(P_ICON_URL + app.pkg, "");
        final String prevBannerUrl = prefs.getString(P_BANNER_URL + app.pkg, "");

        final SharedPreferences.Editor ed = prefs.edit();
        if (name.isEmpty()) ed.remove(P_LABEL + app.pkg);
        else ed.putString(P_LABEL + app.pkg, name);

        final boolean hasIconFile = iconBytes != null && iconBytes.length > 0;
        final boolean hasBannerFile = bannerBytes != null && bannerBytes.length > 0;
        final boolean fetchIcon = !hasIconFile && !iconUrl.isEmpty() && (!iconUrl.equals(prevIconUrl) || !iconFile(act, app.pkg).exists());
        final boolean fetchBanner = !hasBannerFile && !bannerUrl.isEmpty() && (!bannerUrl.equals(prevBannerUrl) || !bannerFile(act, app.pkg).exists());

        if (!hasIconFile && iconUrl.isEmpty()) {
            ed.remove(P_ICON_URL + app.pkg);
            File ic = iconFile(act, app.pkg);
            if (ic.exists()) ic.delete();
        }
        if (!hasBannerFile && bannerUrl.isEmpty()) {
            ed.remove(P_BANNER_URL + app.pkg);
            File bn = bannerFile(act, app.pkg);
            if (bn.exists()) bn.delete();
        }
        ed.apply();

        if (!hasIconFile && !hasBannerFile && !fetchIcon && !fetchBanner) {
            Apps.clearBannerCache();
            Toast.makeText(act, "Updated " + (name.isEmpty() ? app.label : name), Toast.LENGTH_SHORT).show();
            if (onChanged != null) onChanged.run();
            return;
        }

        Toast.makeText(act, (hasIconFile || hasBannerFile) ? "Saving custom image..." : "Downloading custom image...", Toast.LENGTH_SHORT).show();
        final Context ctx = act.getApplicationContext();
        U.IO.execute(() -> {
            String err = null;
            if (hasIconFile) {
                try {
                    saveImageBytes(iconBytes, iconFile(ctx, app.pkg), 512);
                    prefs.edit().remove(P_ICON_URL + app.pkg).apply();
                } catch (Exception e) {
                    err = "Icon upload: " + e.getMessage();
                }
            } else if (fetchIcon) {
                try {
                    if (!isHttp(iconUrl)) throw new Exception("Icon URL must start with http:// or https://");
                    downloadImage(iconUrl, iconFile(ctx, app.pkg), 512);
                    prefs.edit().putString(P_ICON_URL + app.pkg, iconUrl).apply();
                } catch (Exception e) {
                    err = "Icon: " + e.getMessage();
                }
            }
            if (hasBannerFile) {
                try {
                    saveImageBytes(bannerBytes, bannerFile(ctx, app.pkg), 960);
                    prefs.edit().remove(P_BANNER_URL + app.pkg).apply();
                } catch (Exception e) {
                    String m = "Banner upload: " + e.getMessage();
                    err = err == null ? m : err + " | " + m;
                }
            } else if (fetchBanner) {
                try {
                    if (!isHttp(bannerUrl)) throw new Exception("Banner URL must start with http:// or https://");
                    downloadImage(bannerUrl, bannerFile(ctx, app.pkg), 960);
                    prefs.edit().putString(P_BANNER_URL + app.pkg, bannerUrl).apply();
                } catch (Exception e) {
                    String m = "Banner: " + e.getMessage();
                    err = err == null ? m : err + " | " + m;
                }
            }
            final String ferr = err;
            U.MAIN.post(() -> {
                Apps.clearBannerCache();
                if (ferr != null) Toast.makeText(act, ferr, Toast.LENGTH_LONG).show();
                else Toast.makeText(act, "Updated " + (name.isEmpty() ? app.label : name), Toast.LENGTH_SHORT).show();
                if (onChanged != null && !act.isFinishing()) onChanged.run();
            });
        });
    }

    private static boolean isHttp(String u) {
        String l = u.toLowerCase(Locale.ROOT);
        return l.startsWith("http://") || l.startsWith("https://");
    }

    private static LinearLayout.LayoutParams lp(int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.setMargins(V.dp(l), V.dp(t), V.dp(r), V.dp(b));
        return p;
    }

    private static LinearLayout.LayoutParams lpW(int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(V.dp(l), V.dp(t), V.dp(r), V.dp(b));
        return p;
    }
}
