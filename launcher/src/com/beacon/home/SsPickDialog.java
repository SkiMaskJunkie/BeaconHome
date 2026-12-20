package com.beacon.home;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Menu > Screensaver: a pop-up bubble to choose which Nuvio rows or streaming services the screensaver draws from.
 * The first line switches the whole source on or off; each line below has its own ON / OFF field. Same look as the
 * Continue watching apps bubble (CwAppsDialog).
 */
final class SsPickDialog {
    private final Activity act;
    private final String title, onKey, offKey;
    private final List<String> keys, labels;
    private final Runnable changed;
    private final List<View> itemRows = new ArrayList<>();
    private Set<String> off;

    private SsPickDialog(Activity act, String title, String onKey, String offKey, List<String> keys, List<String> labels, Runnable changed) {
        this.act = act;
        this.title = title;
        this.onKey = onKey;
        this.offKey = offKey;
        this.keys = keys;
        this.labels = labels;
        this.changed = changed;
    }

    static void show(Activity act, String title, String onKey, String offKey, List<String> keys, List<String> labels, Runnable changed) {
        new SsPickDialog(act, title, onKey, offKey, keys, labels, changed).open();
    }

    private void open() {
        off = SsSources.off(act, offKey);
        Dialog d = new Dialog(act, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        Window w = d.getWindow();
        if (w != null) w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(V.dp(9), V.dp(9), V.dp(9), V.dp(9));
        col.setBackground(V.shape(V.MENU_PANEL, 18, V.MENU_PANEL_LINE));
        TextView t = V.text(act, title, 10, 500, U.alpha(V.TEXT, 0.65f));
        V.ellipsize(t);
        t.setPadding(V.dp(8), V.dp(4), 0, V.dp(6));
        col.addView(t, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        final View master = line(L.s(act, R.string.ss_src_use), 700, () -> SsSources.on(act, onKey), () -> {
            U.prefs(act).edit().putBoolean(onKey, !SsSources.on(act, onKey)).apply();
            dimItems();
        });
        col.addView(master, lineLp());

        LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < keys.size(); i++) {
            final String k = keys.get(i);
            View row = line(labels.get(i), 500, () -> !off.contains(k), () -> {
                if (!off.remove(k)) off.add(k);
                SsSources.setOff(act, offKey, off);
            });
            itemRows.add(row);
            list.addView(row, lineLp());
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(act);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(list);
        col.addView(sv, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        if (keys.size() > 7) sv.getLayoutParams().height = V.dp(7 * 38 + 4);
        if (keys.isEmpty()) {
            TextView none = V.text(act, L.s(act, R.string.ss_src_none), 8.5f, 400, U.alpha(V.TEXT, 0.55f));
            none.setPadding(V.dp(8), V.dp(8), V.dp(8), V.dp(4));
            col.addView(none, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        }
        dimItems();
        d.setContentView(col, new android.view.ViewGroup.LayoutParams(V.dp(300), U.WRAP));
        d.setOnDismissListener(x -> { if (changed != null) changed.run(); });
        d.show();
        master.post(master::requestFocus);
        Sfx.watch(d.getWindow());
        Sfx.open();
    }

    /** Lines below the switch fade while the whole source is off (they still keep their choices). */
    private void dimItems() {
        boolean on = SsSources.on(act, onKey);
        for (View v : itemRows) v.setAlpha(on ? 1f : 0.4f);
    }

    /** One line: name on the left, a focusable ON / OFF field on the right. */
    private View line(String name, int weight, java.util.function.BooleanSupplier isOn, Runnable flip) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(V.dp(8), 0, 0, 0);
        TextView n = V.text(act, name, 11, weight, V.TEXT);
        V.ellipsize(n);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, U.WRAP, 1f);
        np.rightMargin = V.dp(6);
        row.addView(n, np);
        final TextView state = V.text(act, "", 9.5f, 800, V.TEXT);
        state.setGravity(Gravity.CENTER);
        final Runnable paint = () -> state.setText(L.s(act, isOn.getAsBoolean() ? R.string.on_caps : R.string.off_caps));
        paint.run();
        final LinearLayout f = new LinearLayout(act);
        f.setGravity(Gravity.CENTER);
        f.setFocusable(true);
        f.setFocusableInTouchMode(true);
        f.setBackground(V.shape(0x1AFFFFFF, 14, 0));
        f.addView(state, new LinearLayout.LayoutParams(U.WRAP, U.WRAP));
        f.setOnFocusChangeListener((v, has) -> {
            f.setBackground(V.shape(has ? V.TEXT : 0x1AFFFFFF, 14, 0));
            V.tint(f, has ? V.INK : V.TEXT);
        });
        f.setOnClickListener(v -> { Sfx.select(); flip.run(); paint.run(); });
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(V.dp(52), V.dp(28));
        fp.leftMargin = V.dp(4);
        row.addView(f, fp);
        return row;
    }

    private static LinearLayout.LayoutParams lineLp() {
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(U.MATCH, V.dp(34));
        rp.topMargin = V.dp(4);
        return rp;
    }
}
