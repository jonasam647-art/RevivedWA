package com.revivedwa.app;

import android.app.Activity;
import android.app.ProgressDialog;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/** "Share to RevivedWA": pick a chat, then the shared text or files are handed to that chat's screen. */
public class ShareActivity extends Activity {
    private final List<Db.ChatRow> all = new ArrayList<Db.ChatRow>();
    private final List<Db.ChatRow> shown = new ArrayList<Db.ChatRow>();
    private final List<String> names = new ArrayList<String>();
    private ListView list;
    private EditText search;
    private BaseAdapter adapter;
    private int avatarPx;

    public void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        App app = App.instance;
        if (!app.storeFile().exists() || !ensure(app) || !app.store.isPaired()) {
            Toast.makeText(this, "Link RevivedWA to your WhatsApp first.", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        avatarPx = Ui.dp(this, 46);
        LinearLayout root = Ui.screen(this);
        root.addView(Ui.topBar(this, "Send to...", true));
        search = new EditText(this);
        search.setSingleLine(true);
        search.setHint("Search");
        search.setTextColor(0xff000000);
        search.setBackgroundResource(android.R.drawable.edit_text);
        search.setHintTextColor(0xff777777);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int c, int d) { }
            public void onTextChanged(CharSequence s, int a, int c, int d) { }
            public void afterTextChanged(Editable e) { filter(); }
        });
        LinearLayout sr = new LinearLayout(this);
        sr.setBackgroundColor(Ui.panel());
        sr.setPadding(Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 4));
        sr.addView(search, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sr);
        list = new ListView(this);
        list.setDivider(new android.graphics.drawable.ColorDrawable(Ui.divider()));
        list.setDividerHeight(1);
        list.setCacheColorHint(0);
        adapter = new BaseAdapter() {
            public int getCount() { return shown.size(); }
            public Object getItem(int i) { return null; }
            public long getItemId(int i) { return i; }
            public View getView(int i, View v, ViewGroup p) {
                LinearLayout row = new LinearLayout(ShareActivity.this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(Ui.dp(ShareActivity.this, 12), Ui.dp(ShareActivity.this, 8), Ui.dp(ShareActivity.this, 12), Ui.dp(ShareActivity.this, 8));
                ImageView av = new ImageView(ShareActivity.this);
                av.setImageBitmap(Avatars.get(ShareActivity.this, shown.get(i).jid, avatarPx));
                row.addView(av, new LinearLayout.LayoutParams(avatarPx, avatarPx));
                TextView t = new TextView(ShareActivity.this);
                Emoji.setText(t, names.get(i));
                t.setTextSize(17);
                t.setTextColor(Ui.text());
                t.setPadding(Ui.dp(ShareActivity.this, 14), 0, 0, 0);
                row.addView(t);
                return row;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) { choose(shown.get(pos).jid); }
        });
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, 0, 1));
        setContentView(root);
        Db db = app.db();
        all.addAll(db.chats());
        filter();
    }

    private void filter() {
        String q = search.getText().toString().trim().toLowerCase();
        shown.clear();
        names.clear();
        Db db = App.instance.db();
        for (Db.ChatRow r : all) {
            String n = db.displayName(r.jid);
            if (q.length() > 0 && n.toLowerCase().indexOf(q) < 0) continue;
            shown.add(r);
            names.add(n);
        }
        adapter.notifyDataSetChanged();
    }

    /** Copies what was shared into our own folder (the permission to read it ends with this screen), then opens the chat. */
    private void choose(final String chat) {
        final Intent in = getIntent();
        final String type = in.getType() == null ? "" : in.getType();
        final String text = in.getStringExtra(Intent.EXTRA_TEXT);
        final ArrayList<Uri> uris = new ArrayList<Uri>();
        if (Intent.ACTION_SEND_MULTIPLE.equals(in.getAction())) {
            ArrayList<Uri> l = in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (l != null) uris.addAll(l);
        } else {
            Uri u = (Uri) in.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) uris.add(u);
        }
        if (uris.isEmpty()) { open(chat, text, null, null, null); return; }
        final ProgressDialog pd = ProgressDialog.show(this, "", "Preparing...", true);
        new Thread(new Runnable() {
            public void run() {
                final ArrayList<String> paths = new ArrayList<String>(), mimes = new ArrayList<String>(), names = new ArrayList<String>();
                String err = null;
                File dir = new File(getFilesDir(), "share/" + System.currentTimeMillis());
                dir.mkdirs();
                for (Uri u : uris) {
                    try {
                        String name = displayName(u);
                        String mime = getContentResolver().getType(u);
                        if (mime == null) mime = type;
                        File out = new File(dir, com.revivedwa.wa.Messenger.safeFileName(name, "file"));
                        InputStream is = "file".equals(u.getScheme()) ? new java.io.FileInputStream(u.getPath()) : getContentResolver().openInputStream(u);
                        if (is == null) throw new IOException("can't read it");
                        OutputStream os = new FileOutputStream(out);
                        try { byte[] buf = new byte[16384]; int n; while ((n = is.read(buf)) > 0) os.write(buf, 0, n); }
                        finally { is.close(); os.close(); }
                        paths.add(out.getPath()); mimes.add(mime); names.add(out.getName());
                    } catch (IOException e) { err = e.getMessage(); }
                }
                final String fe = err;
                App.instance.ui.post(new Runnable() {
                    public void run() {
                        pd.dismiss();
                        if (paths.isEmpty()) { Toast.makeText(ShareActivity.this, "Could not read what was shared" + (fe == null ? "." : ": " + fe), Toast.LENGTH_LONG).show(); return; }
                        open(chat, text, paths, mimes, names);
                    }
                });
            }
        }).start();
    }

    private static boolean ensure(App app) {
        app.ensureStore();
        return app.store != null;
    }

    private String displayName(Uri u) {
        String name = null;
        if ("content".equals(u.getScheme())) {
            Cursor c = null;
            try {
                c = getContentResolver().query(u, new String[] { "_display_name" }, null, null, null);
                if (c != null && c.moveToFirst()) name = c.getString(0);
            } catch (RuntimeException ignored) {
            } finally { if (c != null) c.close(); }
        }
        if (name == null) name = u.getLastPathSegment();
        return name == null ? "file" : name;
    }

    private void open(String chat, String text, ArrayList<String> paths, ArrayList<String> mimes, ArrayList<String> names) {
        Intent i = new Intent(this, ConversationActivity.class);
        i.putExtra("chat", chat);
        if (text != null) i.putExtra("share_text", text);
        if (paths != null) {
            i.putStringArrayListExtra("share_paths", paths);
            i.putStringArrayListExtra("share_mimes", mimes);
            i.putStringArrayListExtra("share_names", names);
        }
        startActivity(i);
        finish();
    }
}
