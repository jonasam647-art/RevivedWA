package com.revivedwa.app;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Environment;
import android.text.ClipboardManager;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.revivedwa.wa.Log;
import java.io.File;
import java.io.FileOutputStream;

public class LogActivity extends Activity {
    private TextView text;
    private ScrollView scroll;
    private final Runnable auto = new Runnable() {
        public void run() { show(); App.instance.ui.postDelayed(this, 2000); }
    };

    private Panes split;

    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        split.update();
    }

    public void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        LinearLayout root = Ui.screen(this);
        root.addView(Ui.topBar(this, "Logs", true));
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Button copy = new Button(this);
        copy.setText("Copy");
        copy.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setText(Log.dump());
                Toast.makeText(LogActivity.this, "Log copied", Toast.LENGTH_SHORT).show();
            }
        });
        Button save = new Button(this);
        save.setText("Save to SD");
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    File f = new File(Environment.getExternalStorageDirectory(), "RevivedWA-log.txt");
                    FileOutputStream o = new FileOutputStream(f);
                    o.write(Log.dump().getBytes("UTF-8"));
                    o.close();
                    Toast.makeText(LogActivity.this, "Saved " + f.getPath(), Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(LogActivity.this, "Could not save: " + e, Toast.LENGTH_LONG).show();
                }
            }
        });
        Button clear = new Button(this);
        clear.setText("Clear");
        clear.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { Log.clear(); show(); } });
        bar.addView(copy, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bar.addView(save, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bar.addView(clear, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(bar);
        scroll = new ScrollView(this);
        text = new TextView(this);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextSize(10);
        text.setTextColor(Ui.text());
        scroll.addView(text);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, 0, 1));
        split = Panes.page(this, root);
        setContentView(split);
    }

    private void show() {
        text.setText(Log.dump());
        scroll.post(new Runnable() { public void run() { scroll.fullScroll(View.FOCUS_DOWN); } });
    }

    protected void onResume() { super.onResume(); split.update(); auto.run(); }
    protected void onPause() { super.onPause(); App.instance.ui.removeCallbacks(auto); }
}
