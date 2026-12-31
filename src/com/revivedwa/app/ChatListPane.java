package com.revivedwa.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.format.DateFormat;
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
import com.revivedwa.wa.WaClient;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** The list of chats (or groups) with its header, search and tab bar. */
final class ChatListPane {
    interface Host {
        void openChat(String jid);
        void chatDeleted(String jid);
    }

    private final Activity activity;
    private final Host host;
    LinearLayout root;
    private ListView list;
    private TextView statusView, emptyView;
    private EditText searchBox;
    private LinearLayout searchRow, tabHolder;
    private ImageView searchIcon;
    private final List<Db.ChatRow> rows = new ArrayList<Db.ChatRow>();
    private final List<Db.ChatRow> shown = new ArrayList<Db.ChatRow>();
    private final List<String> names = new ArrayList<String>();
    private ChatAdapter adapter;
    private boolean showGroups;
    private final String selected;
    private final int avatarPx;

    ChatListPane(Activity activity, Host host, boolean groups, String selected) {
        this.activity = activity;
        this.host = host;
        this.showGroups = groups;
        this.selected = selected;
        avatarPx = Ui.dp(activity, 52);
        build();
        refresh();
    }

    boolean showingGroups() { return showGroups; }

    void redrawPictures() { list.invalidateViews(); }

    private void build() {
        root = Ui.screen(activity);

        // ---- header: logo, name + status, search
        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setBackgroundColor(Ui.bar());
        head.setPadding(Ui.dp(activity, 10), 0, Ui.dp(activity, 10), 0);
        ImageView logo = new ImageView(activity);
        logo.setImageBitmap(Ui.bitmap(activity, "logo"));
        
        head.addView(logo, new LinearLayout.LayoutParams(Ui.dp(activity, 38), Ui.dp(activity, 38)));
        LinearLayout titles = new LinearLayout(activity);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(Ui.dp(activity, 10), 0, 0, 0);
        TextView title = new TextView(activity);
        title.setText("RevivedWA");
        title.setTextSize(19);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.WHITE);
        statusView = new TextView(activity);
        statusView.setTextSize(13);
        statusView.setTextColor(0xFFB2DFDB);
        titles.addView(title);
        titles.addView(statusView);
        head.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        searchIcon = Ui.icon(activity, "ic_search", 26, 0);
        searchIcon.setPadding(Ui.dp(activity, 5), Ui.dp(activity, 5), Ui.dp(activity, 5), Ui.dp(activity, 5));
        searchIcon.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(activity, 40), Ui.dp(activity, 40)));
        searchIcon.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { toggleSearch(); } });
        head.addView(searchIcon);
        root.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, Ui.dp(activity, 56)));

        // ---- search box (hidden until the magnifier is tapped)
        searchRow = new LinearLayout(activity);
        searchRow.setPadding(Ui.dp(activity, 10), Ui.dp(activity, 6), Ui.dp(activity, 10), Ui.dp(activity, 6));
        searchRow.setBackgroundColor(Ui.panel());
        searchBox = new EditText(activity);
        searchBox.setSingleLine(true);
        searchBox.setHint("Search");
        searchBox.setTextColor(0xff000000);
        searchBox.setBackgroundResource(android.R.drawable.edit_text);
        searchBox.setHintTextColor(0xff777777);
        searchBox.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int c, int d) { }
            public void onTextChanged(CharSequence s, int a, int c, int d) { }
            public void afterTextChanged(Editable e) { refresh(); }
        });
        searchRow.addView(searchBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        searchRow.setVisibility(View.GONE);
        root.addView(searchRow);

        // ---- the list
        emptyView = new TextView(activity);
        emptyView.setTextSize(16);
        emptyView.setTextColor(Ui.sub());
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(Ui.dp(activity, 24), Ui.dp(activity, 56), Ui.dp(activity, 24), 0);
        root.addView(emptyView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, 0, 1));

        list = new ListView(activity);
        list.setDivider(new android.graphics.drawable.ColorDrawable(Ui.divider()));
        list.setDividerHeight(1);
        list.setCacheColorHint(0);
        list.setScrollingCacheEnabled(false);
        list.setAnimationCacheEnabled(false);
        adapter = new ChatAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) { host.openChat(shown.get(pos).jid); }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            public boolean onItemLongClick(AdapterView<?> p, View v, int pos, long id) { confirmDeleteChat(shown.get(pos)); return true; }
        });
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, 0, 1));

        tabHolder = new LinearLayout(activity);
        root.addView(tabHolder, 1);
        android.widget.FrameLayout body = new android.widget.FrameLayout(activity);
        int at = root.indexOfChild(emptyView);   // the first of the two removed views
        root.removeView(list);
        root.removeView(emptyView);
        body.addView(emptyView, new android.widget.FrameLayout.LayoutParams(-1, -1));
        body.addView(list, new android.widget.FrameLayout.LayoutParams(-1, -1));
        TextView add = new TextView(activity);
        add.setText("+");
        add.setTextSize(30);
        add.setTextColor(Color.WHITE);
        add.setGravity(Gravity.CENTER);
        add.setBackgroundDrawable(Ui.circle(Ui.accent()));
        add.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { newChatDialog(); } });
        android.widget.FrameLayout.LayoutParams fp = new android.widget.FrameLayout.LayoutParams(Ui.dp(activity, 56), Ui.dp(activity, 56), Gravity.BOTTOM | Gravity.RIGHT);
        fp.setMargins(0, 0, Ui.dp(activity, 16), Ui.dp(activity, 16));
        body.addView(add, fp);
        root.addView(body, at, new LinearLayout.LayoutParams(-1, 0, 1));
        drawTabBar();
    }

    private void drawTabBar() {
        tabHolder.removeAllViews();
        tabHolder.addView(Ui.tabBar(activity, showGroups ? 1 : 0), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** 0 = Chats, 1 = Groups, 2 = New chat (opens the number dialog). */
    void selectTab(int tab) {
        if (tab == 2) { newChatDialog(); return; }
        showGroups = tab == 1;
        drawTabBar();
        refresh();
    }

    private void toggleSearch() {
        boolean open = searchRow.getVisibility() != View.VISIBLE;
        searchRow.setVisibility(open ? View.VISIBLE : View.GONE);
        if (open) {
            searchBox.requestFocus();
            ((android.view.inputmethod.InputMethodManager) activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)).showSoftInput(searchBox, 0);
        } else {
            searchBox.setText("");
            ((android.view.inputmethod.InputMethodManager) activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(searchBox.getWindowToken(), 0);
        }
    }

    private String statusText() {
        App app = App.instance;
        switch (app.state) {
            case WaClient.STATE_ONLINE: return "Status: Online";
            case WaClient.STATE_CONNECTING:
            case WaClient.STATE_HANDSHAKE:
            case WaClient.STATE_PAIRING: return "Status: Connecting...";
            case WaClient.STATE_RECONNECT: return "Status: Reconnecting...";
            case WaClient.STATE_ERROR: return "Status: Offline (problem)";
            default: return "Status: Offline";
        }
    }

    void refresh() {
        App app = App.instance;
        statusView.setText(statusText());
        if (Ui.merged(activity)) showGroups = false;
        drawTabBar();
        rows.clear();
        shown.clear();
        names.clear();
        String q = searchBox.getText().toString().trim().toLowerCase();
        try {
            Db db = app.db();
            rows.addAll(db.chats());
            for (Db.ChatRow r : rows) {
                if (!Ui.merged(activity) && r.jid.endsWith("@g.us") != showGroups) continue;
                String name = db.displayName(r.jid);
                if (q.length() > 0 && name.toLowerCase().indexOf(q) < 0 && (r.lastText == null || r.lastText.toLowerCase().indexOf(q) < 0)) continue;
                shown.add(r);
                names.add(name);
            }
        } catch (RuntimeException e) {
            statusView.setText("Database problem: " + e);
        }
        emptyView.setText(q.length() > 0 ? "No match."
                : showGroups ? "No groups yet.\n\nYour WhatsApp groups appear here when RevivedWA is online."
                : "No chats yet.\n\nTap the + button and type a phone number with country code, or wait for someone to message you.");
        adapter.notifyDataSetChanged();
        emptyView.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
        list.setVisibility(shown.isEmpty() ? View.GONE : View.VISIBLE);
    }

    void newChatDialog() {
        final EditText input = new EditText(activity);
        input.setHint("e.g. 15551234567");
        input.setInputType(InputType.TYPE_CLASS_PHONE);
        new AlertDialog.Builder(activity).setTitle("New chat")
                .setMessage("Phone number with country code, digits only (no + or spaces).")
                .setView(input)
                .setPositiveButton("Start", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dlg, int w) {
                        String digits = input.getText().toString().replaceAll("[^0-9]", "");
                        if (digits.length() < 6) { Toast.makeText(activity, "That doesn't look like a phone number.", Toast.LENGTH_LONG).show(); return; }
                        startChatWith(digits);
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void confirmDeleteChat(final Db.ChatRow r) {
        new AlertDialog.Builder(activity).setTitle("Delete this chat?")
                .setMessage("All its messages are removed from this phone only.")
                .setPositiveButton("Delete", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { App.instance.db().deleteChat(r.jid); refresh(); host.chatDeleted(r.jid); }
                }).setNegativeButton("Cancel", null).show();
    }

    private void startChatWith(final String digits) {
        final App app = App.instance;
        WaClient c = app.client;
        if (c == null || app.state != WaClient.STATE_ONLINE) {
            host.openChat(digits + "@s.whatsapp.net");   // the message will fail until we are online
            return;
        }
        Toast.makeText(activity, "Looking up the number...", Toast.LENGTH_SHORT).show();
        c.resolveNumber(digits, new WaClient.Callback<String>() {
            public void done(final String chat, final String error) {
                app.ui.post(new Runnable() {
                    public void run() { host.openChat(chat != null ? chat : digits + "@s.whatsapp.net"); }
                });
            }
        });
    }

    private final class ChatAdapter extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public Object getItem(int i) { return shown.get(i); }
        public long getItemId(int i) { return i; }

        public View getView(int i, View convert, ViewGroup parent) {
            LinearLayout row;
            ImageView avatar;
            TextView name, last, time, badge;
            if (convert == null) {
                row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(Ui.dp(activity, 12), Ui.dp(activity, 9), Ui.dp(activity, 12), Ui.dp(activity, 9));
                avatar = new ImageView(activity);
                row.addView(avatar, new LinearLayout.LayoutParams(avatarPx, avatarPx));
                LinearLayout mid = new LinearLayout(activity);
                mid.setOrientation(LinearLayout.VERTICAL);
                mid.setPadding(Ui.dp(activity, 14), 0, Ui.dp(activity, 8), 0);
                name = new TextView(activity);
                name.setTextSize(17);
                name.setTypeface(Typeface.DEFAULT_BOLD);
                name.setTextColor(Ui.text());
                name.setSingleLine(true);
                last = new TextView(activity);
                last.setTextSize(14);
                last.setTextColor(Ui.sub());
                last.setSingleLine(true);
                mid.addView(name);
                mid.addView(last);
                row.addView(mid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                LinearLayout right = new LinearLayout(activity);
                right.setOrientation(LinearLayout.VERTICAL);
                right.setGravity(Gravity.RIGHT);
                time = new TextView(activity);
                time.setTextSize(12);
                time.setTextColor(Ui.sub());
                badge = new TextView(activity);
                badge.setTextSize(12);
                badge.setTextColor(Color.WHITE);
                badge.setTypeface(Typeface.DEFAULT_BOLD);
                badge.setGravity(Gravity.CENTER);
                badge.setBackgroundDrawable(Ui.circle(Ui.accent()));
                badge.setMinWidth(Ui.dp(activity, 22));
                badge.setMinHeight(Ui.dp(activity, 22));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                blp.topMargin = Ui.dp(activity, 4);
                time.setSingleLine(true);
                right.addView(time, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                right.addView(badge, blp);
                row.addView(right);
                row.setTag(new View[] { avatar, name, last, time, badge });
            } else {
                row = (LinearLayout) convert;
                View[] v = (View[]) row.getTag();
                avatar = (ImageView) v[0]; name = (TextView) v[1]; last = (TextView) v[2]; time = (TextView) v[3]; badge = (TextView) v[4];
            }
            Db.ChatRow r = shown.get(i);
            row.setBackgroundColor(r.jid.equals(selected) && Panes.wide(activity) ? Ui.panel() : 0);
            avatar.setImageBitmap(Avatars.get(activity, r.jid, avatarPx));
            Emoji.setText(name, names.get(i));
            Emoji.setText(last, r.lastText == null ? "" : r.lastText);
            time.setText(r.lastTs > 0 ? DateFormat.getTimeFormat(activity).format(new Date(r.lastTs * 1000)) : "");
            if (r.unread > 0) { badge.setVisibility(View.VISIBLE); badge.setText(String.valueOf(r.unread)); }
            else badge.setVisibility(View.GONE);
            return row;
        }
    }
}
