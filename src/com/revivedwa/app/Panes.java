package com.revivedwa.app;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Landscape layout: two panes side by side. Portrait shows only the screen's own content. */
final class Panes extends LinearLayout {
    /** Builds the second pane; only called the first time the phone is in landscape. */
    interface Maker { View make(); }

    private final View main;
    private final FrameLayout sideHolder;
    private final View divider;
    private final Maker maker;
    private View side;

    static boolean wide(Context c) {
        return c.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    Panes(Context c, View main, boolean mainIsLeft, Maker maker) {
        super(c);
        setOrientation(HORIZONTAL);
        setBackgroundColor(Ui.bg());
        this.main = main;
        this.maker = maker;
        sideHolder = new FrameLayout(c);
        divider = new View(c);
        divider.setBackgroundColor(Ui.divider());
        LayoutParams m = new LayoutParams(0, ViewGroup.LayoutParams.FILL_PARENT, mainIsLeft ? 2 : 3);
        LayoutParams s = new LayoutParams(0, ViewGroup.LayoutParams.FILL_PARENT, mainIsLeft ? 3 : 2);
        LayoutParams d = new LayoutParams(Math.max(1, Ui.dp(c, 1)), ViewGroup.LayoutParams.FILL_PARENT);
        if (mainIsLeft) { addView(main, m); addView(divider, d); addView(sideHolder, s); }
        else { addView(sideHolder, s); addView(divider, d); addView(main, m); }
        update();
    }

    /** Call after the orientation changed (and on resume). */
    void update() {
        boolean wide = wide(getContext()) && maker != null;
        if (wide && side == null) {
            side = maker.make();
            if (side != null) sideHolder.addView(side, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.FILL_PARENT));
        }
        boolean show = wide && side != null;
        sideHolder.setVisibility(show ? VISIBLE : GONE);
        divider.setVisibility(show ? VISIBLE : GONE);
        View tabs = main.findViewWithTag("pageTabs");     // the side pane already has the tab bar
        if (tabs != null) tabs.setVisibility(show ? GONE : VISIBLE);
    }

    /** What the empty right pane shows. */
    static View placeholder(Activity a, String text) {
        LinearLayout v = new LinearLayout(a);
        v.setOrientation(VERTICAL);
        v.setGravity(Gravity.CENTER);
        v.setBackgroundColor(Ui.bg());
        ImageView logo = new ImageView(a);
        logo.setImageBitmap(Ui.bitmap(a, "logo"));
        v.addView(logo, new LinearLayout.LayoutParams(Ui.dp(a, 110), Ui.dp(a, 110)));
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextSize(17);
        t.setTextColor(Ui.sub());
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(a, 16), Ui.dp(a, 14), Ui.dp(a, 16), 0);
        v.addView(t);
        return v;
    }

    /** A settings page (Logs, Advanced, About): the settings menu goes on the left, once the phone is linked. */
    static Panes page(final Activity a, View content) {
        App app = App.instance;
        boolean linked = app.store != null && app.store.isPaired();
        return new Panes(a, content, false, linked ? new Maker() {
            public View make() { return SettingsMenu.build(a); }
        } : null);
    }
}
