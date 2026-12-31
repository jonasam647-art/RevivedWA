package com.revivedwa.app;

import android.app.Activity;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.View;

/** The Settings tab. */
public class SettingsHomeActivity extends Activity {
    private Panes split;
    private boolean builtDark;

    public void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        builtDark = Ui.dark;
        split = new Panes(this, SettingsMenu.build(this), true, new Panes.Maker() {
            public View make() { return Panes.placeholder(SettingsHomeActivity.this, "Choose a setting on the left"); }
        });
        setContentView(split);
    }

    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        split.update();
    }

    protected void onResume() {
        super.onResume();
        if (builtDark != Ui.dark) {      // the theme was switched on a settings page above this one
            finish();
            startActivity(getIntent());
            return;
        }
        split.update();
    }
}
