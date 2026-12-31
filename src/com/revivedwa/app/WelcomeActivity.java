package com.revivedwa.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** First screen of a phone that is not linked yet. */
public class WelcomeActivity extends Activity {
    private LinearLayout columns, left, right;

    private LinearLayout column() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        return c;
    }

    /** Portrait: logo above the text. Landscape: logo on the left, text and button on the right. */
    private void arrange() {
        boolean wide = Panes.wide(this);
        columns.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        columns.setPadding(Ui.dp(this, 24), Ui.dp(this, wide ? 16 : 30), Ui.dp(this, 24), Ui.dp(this, wide ? 16 : 24));
        int fill = ViewGroup.LayoutParams.FILL_PARENT, wrap = ViewGroup.LayoutParams.WRAP_CONTENT;
        left.setGravity(wide ? Gravity.CENTER : Gravity.CENTER_HORIZONTAL);
        left.setLayoutParams(wide ? new LinearLayout.LayoutParams(0, fill, 1) : new LinearLayout.LayoutParams(fill, wrap));
        right.setLayoutParams(wide ? new LinearLayout.LayoutParams(0, fill, 1) : new LinearLayout.LayoutParams(fill, 0, 1));
    }

    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        arrange();
    }

    public void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setFillViewport(true);                 // tall screens: Next sits at the bottom; short ones: scroll down to it
        LinearLayout root = Ui.screen(this);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(Ui.dp(this, 24), Ui.dp(this, 30), Ui.dp(this, 24), Ui.dp(this, 24));
        sv.addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.FILL_PARENT));

        columns = root;
        LinearLayout top = column(), bottom = column();
        ImageView logo = new ImageView(this);
        logo.setImageBitmap(Ui.bitmap(this, "logo"));
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        top.addView(logo, new LinearLayout.LayoutParams(Ui.dp(this, 190), Ui.dp(this, 190)));
        root.addView(top);
        root.addView(bottom);
        left = top;
        right = bottom;

        TextView name = new TextView(this);
        name.setText("RevivedWA");
        name.setTextSize(30);
        name.setTypeface(Ui.bold());
        name.setTextColor(Ui.text());
        name.setGravity(Gravity.CENTER);
        name.setPadding(0, Ui.dp(this, 18), 0, Ui.dp(this, 8));
        bottom.addView(name);

        TextView tag = new TextView(this);
        tag.setText("A simple lightweight WhatsApp\nfor Android 2.3+");
        tag.setTextSize(18);
        tag.setTextColor(Ui.text());
        tag.setGravity(Gravity.CENTER);
        bottom.addView(tag);

        TextView hint = new TextView(this);
        hint.setText("Tap next to view the\npairing QR code");
        hint.setTextSize(18);
        hint.setTextColor(Ui.text());
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, Ui.dp(this, 30), 0, 0);
        bottom.addView(hint);

        View spacer = new View(this);
        bottom.addView(spacer, new LinearLayout.LayoutParams(1, Ui.dp(this, 24), 1));

        TextView next = Ui.button(this, "Next", Ui.accent());
        next.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startActivity(new Intent(WelcomeActivity.this, MainActivity.class)); }
        });
        bottom.addView(next, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.setBackgroundColor(0);
        sv.setBackgroundDrawable(Ui.wallpaper(this));
        arrange();
        setContentView(sv);
    }

    protected void onResume() {
        super.onResume();
        CrashReport.showIfAny(this);
        App app = App.instance;
        if (app.store != null && app.store.isPaired()) {   // linked in the meantime
            Intent i = new Intent(this, ChatsActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
            finish();
        }
    }
}
