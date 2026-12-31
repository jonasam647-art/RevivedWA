package com.revivedwa.app;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;
import android.widget.ScrollView;
import android.widget.TextView;
import com.revivedwa.net.Diagnostics;
import com.revivedwa.wa.Config;

public class SettingsActivity extends Activity {
    private EditText proxy, version;
    private CheckBox showNotice;
    private TextView result;
    private Button test;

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
        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (10 * d);
        Ui.init(this);
        LinearLayout outer = Ui.screen(this);
        outer.addView(Ui.topBar(this, "Advanced", true));
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root);
        outer.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, 0, 1));

        TextView l1 = new TextView(this);
        l1.setText("Proxy address (optional)");
        l1.setPadding(0, pad, 0, 0);
        root.addView(l1);
        proxy = new EditText(this);
        proxy.setSingleLine(true);
        proxy.setHint("empty = connect directly");
        proxy.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        proxy.setText(App.instance.config.proxy);
        root.addView(proxy);
        TextView help = new TextView(this);
        help.setText("Leave this empty if you don't know. Only fill it in (like 127.0.0.1:8080) if you connect through a proxy. The app tries every way of using it by itself.");
        help.setTextSize(12);
        root.addView(help);

        test = new Button(this);
        test.setText("Test connection");
        test.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { runTest(); } });
        root.addView(test);

        result = new TextView(this);
        result.setTypeface(Typeface.MONOSPACE);
        result.setTextSize(12);
        result.setText("Press 'Test connection' to check the connection to WhatsApp.");
        root.addView(result);

        showNotice = new CheckBox(this);
        showNotice.setText("Show a notification while RevivedWA runs in the background (it never shows connection status). Off = nothing is shown, but Android may stop the connection when memory is low. Takes effect the next time you connect.");
        showNotice.setChecked(App.instance.config.showServiceNotice);
        showNotice.setPadding(0, pad, 0, 0);
        root.addView(showNotice);

        TextView adv = new TextView(this);
        adv.setText("Advanced");
        adv.setTypeface(Typeface.DEFAULT_BOLD);
        adv.setPadding(0, pad * 2, 0, 0);
        root.addView(adv);
        TextView l2 = new TextView(this);
        l2.setText("WhatsApp Web version sent to the server");
        root.addView(l2);
        version = new EditText(this);
        version.setSingleLine(true);
        version.setText(App.instance.config.versionString());
        root.addView(version);

        Button save = new Button(this);
        save.setText("Save");
        save.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { apply(); finish(); } });
        root.addView(save, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        Ui.restyle(root);
        split = Panes.page(this, outer);
        setContentView(split);
    }

    private void apply() {
        Config c = App.instance.config;
        String p = proxy.getText().toString().trim();
        if (!p.equals(c.proxy)) c.preferredMode = -1;
        c.proxy = p;
        c.showServiceNotice = showNotice.isChecked();
        String v = version.getText().toString().trim();
        if (v.length() == 0) {
            c.version = Config.DEFAULT_VERSION.clone();
        } else {
            int[] parsed = parseVersion(v);
            if (parsed != null) c.version = parsed;
            else Toast.makeText(this, "The version \"" + v + "\" is not three numbers separated by dots (like 2.3000.1054751086), so the old value " + c.versionString() + " was kept.", Toast.LENGTH_LONG).show();
        }
        App.instance.saveConfig();
    }

    /** "a.b.c" with three plain non-negative numbers, or null. */
    private static int[] parseVersion(String v) {
        String[] sp = v.split("\\.", -1);
        if (sp.length != 3) return null;
        int[] r = new int[3];
        for (int i = 0; i < 3; i++) {
            String part = sp[i].trim();
            if (part.length() == 0) return null;
            for (int j = 0; j < part.length(); j++) if (part.charAt(j) < '0' || part.charAt(j) > '9') return null;
            try { r[i] = Integer.parseInt(part); } catch (NumberFormatException e) { return null; }
        }
        return r;
    }

    private void runTest() {
        apply();
        test.setEnabled(false);
        result.setText("");
        final Config cfg = App.instance.config;
        new Thread(new Runnable() {
            public void run() {
                final Diagnostics.Result r = Diagnostics.run(cfg, new Diagnostics.Out() {
                    public void line(final String s) {
                        App.instance.ui.post(new Runnable() { public void run() { result.append(s + "\n"); } });
                    }
                });
                if (r.ok) { cfg.preferredMode = r.mode; App.instance.saveConfig(); }
                App.instance.ui.post(new Runnable() { public void run() { test.setEnabled(true); } });
            }
        }).start();
    }
}
