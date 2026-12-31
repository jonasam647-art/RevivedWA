package com.revivedwa.app;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.View;

/** The home screen: the list of chats (or groups); in landscape the open chat goes beside it. */
public class ChatsActivity extends Activity implements ChatListPane.Host {
    private ChatListPane pane;
    private Panes split;
    private boolean builtDark;
    private final Runnable refresher = new Runnable() { public void run() { pane.refresh(); } };

    public void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        // Decide before anything is drawn: a phone that is not linked yet goes to the welcome screen, never to the chat list.
        App app0 = App.instance;
        if (!app0.storeFile().exists()) { goWelcome(); return; }
        app0.ensureStore();
        if (app0.store == null || !app0.store.isPaired()) { goWelcome(); return; }
        build(getIntent().getIntExtra("tab", 0) == 1 ? 1 : 0);
        if (getIntent().getIntExtra("tab", 0) == 2) App.instance.ui.post(new Runnable() { public void run() { pane.newChatDialog(); } });
    }

    private void build(int tab) {
        builtDark = Ui.dark;
        pane = new ChatListPane(this, this, tab == 1, null);
        split = new Panes(this, pane.root, true, new Panes.Maker() {
            public View make() { return Panes.placeholder(ChatsActivity.this, "Choose a chat on the left"); }
        });
        setContentView(split);
    }

    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        if (pane != null && i.hasExtra("tab")) pane.selectTab(i.getIntExtra("tab", 0));
    }

    public void selectTab(int tab) { if (pane != null) pane.selectTab(tab); }

    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (split != null) { split.update(); pane.refresh(); }
    }

    public void openChat(String chat) {
        Intent i = new Intent(this, ConversationActivity.class);
        i.putExtra("chat", chat);
        startActivity(i);
        if (Panes.wide(this)) overridePendingTransition(0, 0);
    }

    public void chatDeleted(String chat) { }

    protected void onResume() {
        super.onResume();
        CrashReport.showIfAny(this);
        if (pane == null) return;           // onCreate sent us to the welcome screen
        Ui.init(this);
        if (builtDark != Ui.dark) build(pane.showingGroups() ? 1 : 0);      // the theme was switched in Settings
        Emoji.setOnLoaded(new Runnable() { public void run() { pane.redrawPictures(); } });
        App app = App.instance;
        if (!app.storeFile().exists()) { goWelcome(); return; }
        app.visibleChat = null;
        app.dataObserver = refresher;
        app.observer = refresher;
        if (app.store == null || !app.store.isPaired()) {
            goWelcome();
            return;
        } else if (!app.isClientRunning()) {
            // opening the app connects by itself
            app.setWantConnected(true);
            startService(new Intent(this, WaService.class));
        }
        split.update();
        pane.refresh();
    }

    private void goWelcome() {
        startActivity(new Intent(this, WelcomeActivity.class));
        finish();       // the welcome screen becomes the first screen, so Back leaves the app
    }

    protected void onPause() {
        super.onPause();
        if (pane == null) return;
        Emoji.setOnLoaded(null);
        App app = App.instance;
        if (app.dataObserver == refresher) app.dataObserver = null;
        if (app.observer == refresher) app.observer = null;
    }
}
