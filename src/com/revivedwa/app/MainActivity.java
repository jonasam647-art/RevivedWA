package com.revivedwa.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.revivedwa.net.Diagnostics;
import com.revivedwa.wa.Log;
import com.revivedwa.wa.WaClient;
import java.util.List;

/** "Connect": shows the pairing QR code. Linking starts by itself. */
public class MainActivity extends Activity {
    private TextView banner, status;
    private TextView again;
    private ImageView qr;
    private LinearLayout qrSteps, codePanel;
    private TextView toggle, codeView, codeInfo;
    private android.widget.EditText phone;
    private TextView getCode;
    private String shownCode;
    private boolean openedChats;
    private int screenW;
    private final Runnable refresher = new Runnable() { public void run() { refresh(); } };
    private final Runnable ticker = new Runnable() {
        public void run() { refresh(); App.instance.ui.postDelayed(this, 1000); }
    };

    private LinearLayout connectBody;
    private final java.util.List<View> connectParts = new java.util.ArrayList<View>();   // in portrait order

    /** Portrait: one column. Landscape: instructions on the left, the QR code and status on the right. */
    private void arrange() {
        boolean wide = Panes.wide(this);
        for (View v : connectParts) {
            ViewGroup parent = (ViewGroup) v.getParent();
            if (parent != null) parent.removeView(v);
        }
        connectBody.removeAllViews();
        connectBody.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        ViewGroup.LayoutParams q = qr.getLayoutParams();
        q.height = wide ? getResources().getDisplayMetrics().heightPixels - Ui.dp(this, 170) : ViewGroup.LayoutParams.WRAP_CONTENT;
        qr.setLayoutParams(q);
        if (!wide) {
            for (View v : connectParts) connectBody.addView(v);
            return;
        }
        LinearLayout left = new LinearLayout(this), right = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(Ui.dp(this, 18), 0, 0, 0);
        for (View v : connectParts) (v == qr || v == status || v == again ? right : left).addView(v);
        connectBody.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        connectBody.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    }

    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (connectBody != null) arrange();
    }

    public void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        DisplayMetrics dm = new DisplayMetrics();
        getWindowManager().getDefaultDisplay().getMetrics(dm);
        screenW = dm.widthPixels;

        LinearLayout root = Ui.screen(this);
        View dots = Ui.dotsButton(this);
        dots.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                new android.app.AlertDialog.Builder(MainActivity.this).setItems(new String[] { "Logs", "Advanced (connection settings and test)" },
                        new android.content.DialogInterface.OnClickListener() {
                            public void onClick(android.content.DialogInterface d, int which) {
                                startActivity(new Intent(MainActivity.this, which == 0 ? LogActivity.class : SettingsActivity.class));
                            }
                        }).show();
            }
        });
        root.addView(Ui.topBar(this, "Connect", true, dots));
        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 20);
        body.setPadding(pad, pad, pad, pad);
        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, 0, 1));

        TextView head = new TextView(this);
        head.setText("To connect RevivedWA:");
        head.setTextSize(20);
        head.setTextColor(Ui.dark ? Ui.accent() : Ui.bar());
        head.setPadding(0, 0, 0, Ui.dp(this, 10));
        body.addView(head);
        qrSteps = new LinearLayout(this);
        qrSteps.setOrientation(LinearLayout.VERTICAL);
        String[] steps = { "Open WhatsApp on your primary phone", "Go to Settings or Menu (:)", "Tap Linked devices > Link a device", "Scan the QR code below" };
        for (int i = 0; i < steps.length; i++) qrSteps.addView(stepLine((i + 1) + ".  " + steps[i]));
        body.addView(qrSteps);

        // "Link with phone number": the app shows a code, the person types it on the main phone
        codePanel = new LinearLayout(this);
        codePanel.setOrientation(LinearLayout.VERTICAL);
        codePanel.setVisibility(View.GONE);
        String[] csteps = { "Open WhatsApp on your primary phone", "Go to Settings > Linked devices > Link a device", "Tap \"Link with phone number instead\"", "Type the code that appears here" };
        for (int i = 0; i < csteps.length; i++) codePanel.addView(stepLine((i + 1) + ".  " + csteps[i]));
        TextView plabel = new TextView(this);
        plabel.setText("Phone number of the main phone (with country code, digits only, e.g. 9715XXXXXXXX):");
        plabel.setTextSize(15);
        plabel.setTextColor(Ui.sub());
        plabel.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 6));
        codePanel.addView(plabel);
        phone = new android.widget.EditText(this);
        phone.setInputType(android.text.InputType.TYPE_CLASS_PHONE);
        phone.setSingleLine(true);
        phone.setTextSize(20);
        phone.setTextColor(Ui.text());
        phone.setHintTextColor(Ui.sub());
        phone.setHint("Phone number");
        phone.setBackgroundDrawable(Ui.rounded(Ui.panel(), Ui.dp(this, 2)));
        phone.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));
        codePanel.addView(phone, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        getCode = Ui.button(this, "Get code", Ui.accent());
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = Ui.dp(this, 12);
        getCode.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { requestCode(); } });
        codePanel.addView(getCode, glp);
        codeView = new TextView(this);
        codeView.setTextSize(34);
        codeView.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        codeView.setTextColor(Color.WHITE);
        codeView.setGravity(Gravity.CENTER);
        codeView.setBackgroundDrawable(Ui.rounded(Ui.bar(), Ui.dp(this, 3)));
        codeView.setPadding(0, Ui.dp(this, 18), 0, Ui.dp(this, 18));
        codeView.setVisibility(View.GONE);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = Ui.dp(this, 16);
        codePanel.addView(codeView, clp);
        codeInfo = new TextView(this);
        codeInfo.setTextSize(15);
        codeInfo.setTextColor(Ui.sub());
        codeInfo.setGravity(Gravity.CENTER_HORIZONTAL);
        codeInfo.setPadding(0, Ui.dp(this, 10), 0, 0);
        codePanel.addView(codeInfo);
        body.addView(codePanel);

        qr = new ImageView(this);
        qr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int qp = Ui.dp(this, 14);
        qr.setPadding(qp, qp, qp, qp);
        qr.setBackgroundDrawable(Ui.rounded(0xFFFCFCFC, Ui.dp(this, 2)));
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qlp.topMargin = Ui.dp(this, 18);
        qr.setVisibility(View.GONE);
        body.addView(qr, qlp);

        status = new TextView(this);
        status.setTextSize(15);
        status.setTextColor(Ui.sub());
        status.setGravity(Gravity.CENTER_HORIZONTAL);
        status.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 6));
        body.addView(status);

        again = Ui.button(this, "Get a new code", Ui.accent());
        again.setVisibility(View.GONE);
        again.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { startLinking(); } });
        body.addView(again);

        toggle = new TextView(this);
        toggle.setTextSize(16);
        toggle.setTextColor(Ui.linkColor());
        toggle.setGravity(Gravity.CENTER_HORIZONTAL);
        toggle.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 6));
        toggle.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                App app = App.instance;
                if (app.codeMode) {
                    app.codeMode = false;
                    app.pairCode = null;
                    app.pairProblem = null;
                    app.stopClient();
                    startLinking();
                } else {
                    app.codeMode = true;
                    app.pairCode = null;
                    app.pairProblem = null;
                    app.stopClient();
                    app.setState(WaClient.STATE_IDLE, "");
                }
                refresh();
            }
        });
        body.addView(toggle);

        banner = new TextView(this);
        banner.setTextSize(13);
        banner.setGravity(Gravity.CENTER_HORIZONTAL);
        banner.setPadding(0, Ui.dp(this, 10), 0, 0);
        banner.setVisibility(View.GONE);
        body.addView(banner);

        connectBody = body;
        connectParts.clear();
        for (int i = 0; i < body.getChildCount(); i++) connectParts.add(body.getChildAt(i));
        arrange();
        setContentView(root);
        new Thread(new Runnable() {
            public void run() {
                App.instance.ensureStore();
                App.instance.ui.post(new Runnable() { public void run() { startLinking(); refresh(); } });
            }
        }).start();
        runStartupCheck();
    }

    private TextView stepLine(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(18);
        t.setTextColor(Ui.text());
        t.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        return t;
    }

    private void requestCode() {
        String digits = phone.getText().toString().replaceAll("[^0-9]", "");
        if (digits.length() < 7 || digits.startsWith("0")) {
            App.instance.pairProblem = "Enter the number in international format: country code first, no + and no leading 0 (for example 9715XXXXXXXX).";
            refresh();
            return;
        }
        android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(phone.getWindowToken(), 0);
        App app = App.instance;
        if (app.store == null) return;
        app.setState(WaClient.STATE_CONNECTING, "Connecting to WhatsApp...");
        app.requestPairCode(digits);
        refresh();
    }

    private void runStartupCheck() {
        new Thread(new Runnable() {
            public void run() {
                final Diagnostics.Result r = Diagnostics.run(App.instance.config, new Diagnostics.Out() {
                    public void line(String s) { Log.d("startup", s); }
                });
                App.instance.ui.post(new Runnable() {
                    public void run() {
                        if (r.ok) App.instance.config.preferredMode = r.mode;
                        else {
                            banner.setVisibility(View.VISIBLE);
                            banner.setTextColor(Color.rgb(240, 120, 90));
                            banner.setText("Connection problem: " + r.headline + "\nSettings > Advanced > Test connection has details.");
                        }
                    }
                });
            }
        }).start();
    }

    protected void onResume() {
        super.onResume();
        App.instance.observer = refresher;
        refresh();
        App.instance.ui.postDelayed(ticker, 1000);
    }

    protected void onPause() {
        super.onPause();
        App.instance.observer = null;
        App.instance.ui.removeCallbacks(ticker);
    }

    /** Starts asking WhatsApp for pairing codes (nothing happens if linking is already running). */
    private void startLinking() {
        App app = App.instance;
        if (app.store == null || app.store.isPaired()) return;
        if (app.codeMode) return;
        if (app.client != null && app.client.isRunning()) return;
        status.setText("Starting...");
        app.startClient();
    }

    private void refresh() {
        App app = App.instance;
        boolean paired = app.store != null && app.store.isPaired();
        boolean running = app.client != null && app.client.isRunning();
        String t = app.stateText;
        if (paired && app.state == WaClient.STATE_ONLINE && !openedChats) {
            openedChats = true;
            Intent i = new Intent(this, ChatsActivity.class);
            i.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
            finish();
            return;
        }
        toggle.setText(app.codeMode ? "Use the QR code instead" : "Can't scan? Link with phone number instead");
        toggle.setVisibility(paired ? View.GONE : View.VISIBLE);
        qrSteps.setVisibility(app.codeMode ? View.GONE : View.VISIBLE);
        codePanel.setVisibility(app.codeMode ? View.VISIBLE : View.GONE);
        if (app.codeMode) {
            qr.setVisibility(View.GONE);
            again.setVisibility(View.GONE);
            String code = app.pairCode;
            if (code != null) {
                long left = 150 - (System.currentTimeMillis() - app.pairCodeTime) / 1000;
                if (left <= 0) {
                    app.pairCode = null;
                    app.pairProblem = "The code expired. Tap \"Get code\" for a new one.";
                    app.stopClient();
                    code = null;
                } else {
                    codeView.setText(code);
                    codeInfo.setText("Type this code in WhatsApp on your main phone. It expires in " + left + "s.");
                }
            }
            codeView.setVisibility(code != null ? View.VISIBLE : View.GONE);
            codeInfo.setVisibility(code != null ? View.VISIBLE : View.GONE);
            getCode.setText(code != null ? "Get a new code" : "Get code");
            boolean problem = app.pairProblem != null && code == null;
            status.setTextColor(problem || app.state == WaClient.STATE_ERROR ? Color.rgb(240, 110, 90) : Ui.sub());
            status.setText(problem ? app.pairProblem : code != null ? (app.state == WaClient.STATE_PAIRING || app.state == WaClient.STATE_ERROR ? app.stateText : "") : (app.stateText == null ? "" : app.stateText));
            return;
        }
        status.setTextColor(app.state == WaClient.STATE_ERROR ? Color.rgb(240, 110, 90) : Ui.sub());
        again.setVisibility(!paired && !running && app.store != null ? View.VISIBLE : View.GONE);

        List<String> codes = app.codes;
        if (codes != null && !codes.isEmpty() && app.state == WaClient.STATE_WAIT_SCAN) {
            long el = (System.currentTimeMillis() - app.codesTime) / 1000;
            int idx; long left;
            if (el < 60) { idx = 0; left = 60 - el; } else { idx = 1 + (int) ((el - 60) / 20); left = 20 - ((el - 60) % 20); }
            if (idx >= codes.size()) {
                qr.setVisibility(View.GONE);
                app.stopClient();
                app.setState(WaClient.STATE_IDLE, "The QR code expired.");
                status.setText("The QR code expired.");
                return;
            }
            String code = codes.get(idx);
            if (!code.equals(shownCode)) {
                try {
                    Bitmap bm = QrBitmap.make(code, screenW - Ui.dp(this, 80));
                    qr.setImageBitmap(bm);
                    shownCode = code;
                } catch (Exception e) {
                    Log.e("ui", "QR render failed", e);
                    status.setText("Could not draw the QR code: " + e);
                }
            }
            qr.setVisibility(View.VISIBLE);
            status.setText("Waiting for the scan - the code refreshes in " + left + "s");
        } else {
            qr.setVisibility(View.GONE);
            shownCode = null;
            status.setText(t == null ? "" : t);
        }
    }
}
