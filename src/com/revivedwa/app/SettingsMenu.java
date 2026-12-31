package com.revivedwa.app;

import android.app.Activity;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** The settings list: the whole screen in portrait, the left pane in landscape. */
final class SettingsMenu {
    private SettingsMenu() {}

    static LinearLayout build(final Activity a) {
        LinearLayout root = Ui.screen(a);
        root.addView(Ui.topBar(a, "RevivedWA", false));
        ScrollView sv = new ScrollView(a);
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, 0, 0, Ui.dp(a, 24));
        sv.addView(body);

        LinearLayout me = Ui.settingsRow(a, null, "RevivedWA\nLinked device", false);
        android.widget.ImageView logo = new android.widget.ImageView(a);
        logo.setImageBitmap(Ui.bitmap(a, "logo"));
        me.addView(logo, 0, new LinearLayout.LayoutParams(Ui.dp(a, 56), Ui.dp(a, 56)));
        body.addView(me);
        body.addView(section(a, "APPEARANCE"));

        LinearLayout dark = Ui.settingsRow(a, "ic_settings", "Dark mode", false);
        dark.getChildAt(0).setVisibility(View.INVISIBLE);
        final Ui.Toggle toggle = new Ui.Toggle(a, Ui.dark);
        toggle.setOnChanged(new Runnable() {
            public void run() {
                Ui.setDark(a, toggle.isOn());
                a.finish();
                a.startActivity(a.getIntent());        // redraw this screen with the other colours
                a.overridePendingTransition(0, 0);
            }
        });
        dark.addView(toggle);
        body.addView(dark);

        body.addView(section(a, "CHATS"));

        LinearLayout snd = Ui.settingsRow(a, "ic_settings", "Chat sounds", false);
        snd.getChildAt(0).setVisibility(View.INVISIBLE);
        final android.content.SharedPreferences sp = a.getSharedPreferences("sounds", 0);
        final Ui.Toggle st = new Ui.Toggle(a, sp.getBoolean("on", true));
        st.setOnChanged(new Runnable() { public void run() { sp.edit().putBoolean("on", st.isOn()).commit(); } });
        snd.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { st.performClick(); } });
        snd.addView(st);
        body.addView(snd);
        LinearLayout mix = Ui.settingsRow(a, "ic_groups", "Groups in Chats", false);
        mix.getChildAt(0).setVisibility(View.INVISIBLE);
        final Ui.Toggle mt = new Ui.Toggle(a, Ui.merged(a));
        mt.setOnChanged(new Runnable() { public void run() {
            a.getSharedPreferences("chats", 0).edit().putBoolean("merge", mt.isOn()).commit();
            a.finish();
            a.startActivity(a.getIntent());
            a.overridePendingTransition(0, 0);
        } });
        mix.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { mt.performClick(); } });
        mix.addView(mt);
        body.addView(mix);
        body.addView(section(a, "CONNECTION"));
        body.addView(row(a, "Advanced", "ic_settings", SettingsActivity.class));
        body.addView(section(a, "HELP"));
        body.addView(row(a, "Logs", "ic_chat", LogActivity.class));
        body.addView(Ui.line(a));
        body.addView(row(a, "About", "ic_groups", AboutActivity.class));

        TextView out = Ui.button(a, "Log out", Ui.red());
        out.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { Logout.confirm(a); } });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(a, 28);
        lp.leftMargin = lp.rightMargin = Ui.dp(a, 16);
        body.addView(out, lp);

        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, 0, 1));
        root.addView(Ui.tabBar(a, 3), 1);
        return root;
    }

    private static View section(Activity a, String label) {
        TextView t = new TextView(a);
        t.setText(label);
        t.setTextSize(13);
        t.setTypeface(Ui.bold());
        t.setTextColor(Ui.accent());
        t.setBackgroundColor(Ui.panel());
        t.setPadding(Ui.dp(a, 16), Ui.dp(a, 7), Ui.dp(a, 16), Ui.dp(a, 7));
        return t;
    }

    private static View row(final Activity a, String label, String icon, final Class<?> target) {
        LinearLayout r = Ui.settingsRow(a, icon, label, true);
        if (a.getClass() == target && Panes.wide(a)) r.setBackgroundColor(Ui.panel());
        r.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (a.getClass() == target) return;
                a.startActivity(new Intent(a, target));
                if (!(a instanceof SettingsHomeActivity)) a.finish();     // one page at a time beside the menu
                if (Panes.wide(a)) a.overridePendingTransition(0, 0);
            }
        });
        return r;
    }
}
