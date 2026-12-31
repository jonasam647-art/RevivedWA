package com.revivedwa.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Environment;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** A tiny file browser, because Gingerbread phones often have no file manager app to answer "choose a file". */
public class FilePickerActivity extends Activity {
    private File dir;
    private final List<File> items = new ArrayList<File>();
    private TextView pathView;
    private BaseAdapter adapter;

    public void onCreate(Bundle b) {
        super.onCreate(b);
        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (8 * d);
        Ui.init(this);
        LinearLayout root = Ui.screen(this);
        root.addView(Ui.topBar(this, "Choose a file", true));
        pathView = new TextView(this);
        pathView.setTextSize(12);
        pathView.setTextColor(Ui.sub());
        pathView.setPadding(pad, pad, pad, pad);
        root.addView(pathView);
        ListView list = new ListView(this);
        adapter = new BaseAdapter() {
            public int getCount() { return items.size() + (parentOk() ? 1 : 0); }
            public Object getItem(int i) { return null; }
            public long getItemId(int i) { return i; }
            public View getView(int i, View convert, ViewGroup parent) {
                TextView t = new TextView(FilePickerActivity.this);
                float dd = getResources().getDisplayMetrics().density;
                t.setPadding((int) (12 * dd), (int) (12 * dd), (int) (12 * dd), (int) (12 * dd));
                t.setTextSize(16);
                t.setTextColor(Ui.text());
                File f = fileAt(i);
                if (f == null) { t.setText("[ .. up ]"); t.setTypeface(Typeface.DEFAULT_BOLD); }
                else if (f.isDirectory()) { t.setText("[ " + f.getName() + " ]"); t.setTypeface(Typeface.DEFAULT_BOLD); }
                else t.setText(f.getName() + "\n" + size(f.length()));
                return t;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                File f = fileAt(pos);
                if (f == null) { go(dir.getParentFile()); return; }
                if (f.isDirectory()) { go(f); return; }
                Intent r = new Intent();
                r.putExtra("path", f.getPath());
                setResult(RESULT_OK, r);
                finish();
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, 0, 1));
        setContentView(root);
        File start = Environment.getExternalStorageDirectory();
        String last = getIntent().getStringExtra("start");
        if (last != null && new File(last).isDirectory()) start = new File(last);
        go(start);
    }

    private boolean parentOk() { return dir != null && dir.getParentFile() != null && dir.getParentFile().canRead(); }

    private File fileAt(int pos) {
        if (parentOk()) { if (pos == 0) return null; pos--; }
        return items.get(pos);
    }

    private void go(File d) {
        if (d == null) return;
        File[] fs = d.listFiles();
        if (fs == null) { Toast.makeText(this, "Can't open that folder.", Toast.LENGTH_SHORT).show(); return; }
        dir = d;
        items.clear();
        items.addAll(Arrays.asList(fs));
        java.util.Collections.sort(items, new Comparator<File>() {
            public int compare(File a, File b) {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                return a.getName().toLowerCase().compareTo(b.getName().toLowerCase());
            }
        });
        pathView.setText(d.getPath() + (items.isEmpty() ? "   (empty)" : ""));
        adapter.notifyDataSetChanged();
    }

    public void onBackPressed() {
        File ext = Environment.getExternalStorageDirectory();
        if (dir != null && !dir.equals(ext) && parentOk()) { go(dir.getParentFile()); return; }
        super.onBackPressed();
    }

    static String size(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return Math.max(1, b / 1024) + " KB";
        return String.format("%.1f MB", b / 1048576.0);
    }
}
