package com.revivedwa.app;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

public class AboutActivity extends Activity {
    private Panes split;

    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        split.update();
    }

    protected void onResume() {
        super.onResume();
        split.update();
    }

    public void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        LinearLayout root = Ui.screen(this);
        root.addView(Ui.topBar(this, "About", true));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setPadding(Ui.dp(this, 24), Ui.dp(this, 24), Ui.dp(this, 24), Ui.dp(this, 24));
        ImageView logo = new ImageView(this);
        logo.setImageBitmap(Ui.bitmap(this, "logo"));
        body.addView(logo, new LinearLayout.LayoutParams(Ui.dp(this, 200), Ui.dp(this, 200)));
        body.addView(line("RevivedWA", 32, true, 20));
        String v = "";
        try { v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException ignored) { }
        body.addView(line("Version " + v, 22, false, 8));
        body.addView(line("Revive your old phone", 25, false, 34));
        body.addView(line("A lightweight WhatsApp companion for Android 2.3 and newer. It links to your account like "
                + "WhatsApp Web, so your main phone stays your main device.", 16, false, 22));
        TextView legal = line("Unofficial app. RevivedWA is not affiliated with, endorsed by or connected to WhatsApp or Meta. "
                + "Using it may break WhatsApp's terms and could get your account banned.", 14, false, 18);
        legal.setTextColor(Ui.sub());
        body.addView(legal);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(body, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, 0, 1));
        View tabs = Ui.tabBar(this, 3);
        tabs.setTag("pageTabs");
        root.addView(tabs, 1);
        split = Panes.page(this, root);
        setContentView(split);
    }

    private TextView line(String s, int size, boolean bold, int topDp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        if (bold) t.setTypeface(Ui.bold());
        t.setTextColor(Ui.text());
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Ui.dp(this, topDp), 0, 0);
        return t;
    }
}
