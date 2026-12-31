package com.revivedwa.app;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import com.revivedwa.wa.Media;
import com.revivedwa.wa.MessageStore;
import com.revivedwa.wa.WaClient;
import java.text.DateFormat;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Date;
import java.util.List;

public class ConversationActivity extends Activity {
    private String chat;
    private ListView list;
    private EditText input;
    private TextView title, sub;
    private ImageView headAvatar, actionBtn;
    private final List<MessageStore.Msg> msgs = new ArrayList<MessageStore.Msg>();
    private MsgAdapter adapter;
    private VoiceRecorder recorder;
    private LinearLayout inputBar, recBar;
    private TextView recTimer;
    private ImageView recSend;
    private boolean finishingRecording;
    private String redrawnFor;
    private final java.util.Map<String, Bitmap> thumbs = new HashMap<String, Bitmap>();
    private final java.util.Set<String> downloading = new java.util.HashSet<String>();
    private final Runnable refresher = new Runnable() { public void run() { refresh(); } };

    // caches so scrolling and redraws don't hit the database or the SD card for every row
    private final HashMap<String, Media> mediaCache = new HashMap<String, Media>();
    private final HashMap<String, Boolean> fileCache = new HashMap<String, Boolean>();
    private final HashMap<String, String> nameCache = new HashMap<String, String>();
    private String titleText;
    private long titleAt;
    private int lastSig = Integer.MIN_VALUE;
    private long lastReadRequest;

    // transfer progress text that can be updated without rebuilding the list
    private static final class ProgressTarget { TextView tv; String prefix; }
    private final HashMap<String, java.util.List<ProgressTarget>> progressViews = new HashMap<String, java.util.List<ProgressTarget>>();
    private final Runnable progressUpdater = new Runnable() {
        public void run() {
            for (java.util.Map.Entry<String, java.util.List<ProgressTarget>> e : progressViews.entrySet()) {
                Integer p = App.instance.progress.get(e.getKey());
                if (p == null) continue;
                for (ProgressTarget t : e.getValue()) t.tv.setText(t.prefix + p + "%");
            }
        }
    };

    // the voice note that is playing (its seek bar and label are updated in place)
    private SeekBar playSeek;
    private TextView playInfo;
    private String playingId;
    private int playDurMs;
    private boolean seeking;

    // replying
    private MessageStore.Msg replyTo;
    private LinearLayout replyBar;
    private TextView replyLabel;

    private Media mediaOf(String id) {
        Media m = mediaCache.get(id);
        if (m == null && !mediaCache.containsKey(id)) { m = App.instance.db().findMedia(id); mediaCache.put(id, m); }
        return m;
    }

    private boolean fileThere(String path) {
        if (path == null) return false;
        Boolean b = fileCache.get(path);
        if (b == null) { b = Boolean.valueOf(new File(path).exists()); fileCache.put(path, b); }
        return b.booleanValue();
    }

    private void invalidateMedia(String id) {
        Media m = mediaCache.remove(id);
        if (m != null && m.localPath != null) fileCache.remove(m.localPath);
        fileCache.clear();
        lastSig = Integer.MIN_VALUE;      // the next refresh must redraw the rows
    }

    public void onCreate(Bundle b) {
        super.onCreate(b);
        chat = getIntent().getStringExtra("chat");
        if (chat == null) { finish(); return; }
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (8 * d);

        Ui.init(this);
        LinearLayout root = Ui.screen(this);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setBackgroundColor(Ui.bar());
        head.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
        ImageView back = Ui.icon(this, "ic_back", 26, 0);
        back.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
        back.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 38), Ui.dp(this, 40)));
        back.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { finish(); } });
        head.addView(back);
        headAvatar = new ImageView(this);
        head.addView(headAvatar, new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(Ui.dp(this, 12), 0, 0, 0);
        title = new TextView(this);
        title.setTextSize(18);
        title.setTypeface(Ui.bold());
        title.setTextColor(Color.WHITE);
        title.setSingleLine(true);
        sub = new TextView(this);
        sub.setTextSize(12);
        sub.setTextColor(0xFFB2DFDB);
        sub.setSingleLine(true);
        titles.addView(title);
        titles.addView(sub);
        head.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, Ui.dp(this, 58)));

        root.setBackgroundDrawable(Ui.wallpaper(this));
        list = new ListView(this);
        list.setCacheColorHint(0);
        list.setDivider(null);
        list.setCacheColorHint(0);
        list.setScrollingCacheEnabled(false);       // saves memory on small phones
        list.setAnimationCacheEnabled(false);
        list.setStackFromBottom(true);
        list.setTranscriptMode(ListView.TRANSCRIPT_MODE_NORMAL);   // only follows new messages when already at the bottom
        adapter = new MsgAdapter();
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, 0, 1));

        replyBar = new LinearLayout(this);
        replyBar.setOrientation(LinearLayout.HORIZONTAL);
        replyBar.setBackgroundColor(Ui.panel());
        replyBar.setPadding(pad, pad / 2, pad, pad / 2);
        replyBar.setGravity(Gravity.CENTER_VERTICAL);
        replyBar.setVisibility(View.GONE);
        replyLabel = new TextView(this);
        replyLabel.setTextSize(13);
        replyLabel.setTextColor(Ui.sub());
        replyLabel.setSingleLine(true);
        replyLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView replyX = new TextView(this);
        replyX.setText("\u2715");
        replyX.setTextSize(20);
        replyX.setTextColor(Ui.text());
        replyX.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 6), 0);
        replyX.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { setReply(null); } });
        replyBar.addView(replyLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        replyBar.addView(replyX);
        root.addView(replyBar);

        LinearLayout bar = new LinearLayout(this);
        inputBar = bar;
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0);
        bar.setPadding(Ui.dp(this, 6), Ui.dp(this, 5), Ui.dp(this, 6), Ui.dp(this, 5));
        ImageView attach = Ui.icon(this, "ic_attach", 26, Ui.text());
        attach.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        attach.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42)));
        attach.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { attachDialog(); } });
        input = new EditText(this);
        input.setHint("Message");
        input.setHintTextColor(Ui.sub());
        input.setTextColor(Ui.text());
        input.setBackgroundDrawable(null);
        input.setMaxLines(4);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        Emoji.watch(input);
        final EmojiPicker.Listener pick = new EmojiPicker.Listener() {
            public void onEmoji(String t) {
                int a = Math.max(0, input.getSelectionStart()), b = Math.max(0, input.getSelectionEnd());
                input.getText().replace(Math.min(a, b), Math.max(a, b), t);
            }
        };
        final View emojiBtn = new EmojiPicker.Cell(this);
        ((EmojiPicker.Cell) emojiBtn).tab = 0;
        emojiBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { toggleEmojiPanel(pick); } });
        input.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { hideEmojiPanel(); } });
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackgroundDrawable(Ui.rounded(Ui.inputBg(), Ui.dp(this, 4)));
        pill.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 10), 0);
        pill.addView(emojiBtn, new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40)));
        pill.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        actionBtn = new ImageView(this);
        actionBtn.setBackgroundDrawable(Ui.circle(Ui.accent()));
        actionBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int ap = Ui.dp(this, 10);
        actionBtn.setPadding(ap, ap, ap, ap);
        actionBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { if (input.getText().toString().trim().length() > 0) doSend(); else startRecording(); }
        });
        input.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int c, int d) { }
            public void onTextChanged(CharSequence s, int a, int c, int d) { }
            public void afterTextChanged(android.text.Editable e) { updateAction(); }
        });
        updateAction();
        bar.addView(attach);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        plp.rightMargin = Ui.dp(this, 6);
        bar.addView(pill, plp);
        bar.addView(actionBtn, new LinearLayout.LayoutParams(Ui.dp(this, 46), Ui.dp(this, 46)));
        root.addView(bar);
        emojiHolder = new LinearLayout(this);
        emojiHolder.setVisibility(View.GONE);
        root.addView(emojiHolder, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, (int) (230 * d)));

        recBar = new LinearLayout(this);
        recBar.setOrientation(LinearLayout.HORIZONTAL);
        recBar.setGravity(Gravity.CENTER_VERTICAL);
        recBar.setVisibility(View.GONE);
        recBar.setBackgroundColor(0);
        recBar.setPadding(inputBar.getPaddingLeft(), inputBar.getPaddingTop(), inputBar.getPaddingRight(), inputBar.getPaddingBottom());
        recTimer = new TextView(this);
        recTimer.setTextSize(17);
        recTimer.setTextColor(Color.rgb(255, 90, 80));
        recTimer.setGravity(Gravity.CENTER_VERTICAL);
        recTimer.setSingleLine(true);
        recTimer.setBackgroundDrawable(Ui.rounded(Ui.inputBg(), Ui.dp(this, 4)));
        recTimer.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 10), 0);
        TextView recCancel = new TextView(this);
        recCancel.setText("Cancel");
        recCancel.setTextSize(16);
        recCancel.setTypeface(Ui.bold());
        recCancel.setTextColor(Ui.red());
        recCancel.setGravity(Gravity.CENTER);
        recCancel.setBackgroundDrawable(Ui.rounded(Ui.panel(), Ui.dp(this, 4)));
        recCancel.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        recCancel.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { cancelRecording("Recording cancelled."); } });
        recSend = new ImageView(this);
        recSend.setImageBitmap(Ui.bitmap(this, "ic_send"));
        recSend.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        recSend.setBackgroundDrawable(Ui.circle(Ui.accent()));
        recSend.setPadding(ap, ap, ap, ap);
        recSend.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { finishRecording(); } });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, Ui.dp(this, 46), 1);
        tlp.rightMargin = Ui.dp(this, 6);
        recBar.addView(recTimer, tlp);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 46));
        clp.rightMargin = Ui.dp(this, 6);
        recBar.addView(recCancel, clp);
        recBar.addView(recSend, new LinearLayout.LayoutParams(Ui.dp(this, 46), Ui.dp(this, 46)));
        root.addView(recBar);
        builtDark = Ui.dark;
        split = new Panes(this, root, false, new Panes.Maker() {
            public View make() {
                sidePane = new ChatListPane(ConversationActivity.this, chatHost, chat.endsWith("@g.us"), chat);
                return sidePane.root;
            }
        });
        setContentView(split);
        sizeEmojiPanel();
        input.post(new Runnable() { public void run() { handleShare(); } });
    }

    // ---- landscape: the chat list sits to the left of the conversation
    private Panes split;
    private ChatListPane sidePane;       // created the first time the phone is in landscape
    private boolean builtDark;

    private final ChatListPane.Host chatHost = new ChatListPane.Host() {
        public void openChat(String jid) {
            if (jid.equals(chat)) return;
            startActivity(new Intent(ConversationActivity.this, ConversationActivity.class).putExtra("chat", jid));
            finish();
            overridePendingTransition(0, 0);
        }
        public void chatDeleted(String jid) { if (jid.equals(chat)) finish(); }
    };

    /** A tab tapped in the left pane: Chats, Groups and New chat stay here. */
    boolean paneTab(int tab) {
        if (sidePane == null || tab > 2) return false;
        sidePane.selectTab(tab);
        return true;
    }

    /** How wide the conversation itself is (bubbles and pictures are sized from this). */
    private int contentWidth() {
        int w = getResources().getDisplayMetrics().widthPixels;
        return Panes.wide(this) ? w * 3 / 5 : w;
    }

    private void sizeEmojiPanel() {
        float d = getResources().getDisplayMetrics().density;
        int h = (int) (230 * d);
        if (Panes.wide(this)) h = Math.min(h, getResources().getDisplayMetrics().heightPixels * 2 / 5);
        ViewGroup.LayoutParams lp = emojiHolder.getLayoutParams();
        lp.height = h;
        emojiHolder.setLayoutParams(lp);
    }

    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (split == null) return;
        split.update();
        sizeEmojiPanel();
        Object[] anchor = saveAnchor();
        list.setAdapter(adapter);       // rows are rebuilt for the new width
        restoreAnchor(anchor);
        if (sidePane != null && Panes.wide(this)) sidePane.refresh();
    }

    protected void onResume() {
        super.onResume();
        if (chat == null) return;
        if (builtDark != Ui.dark) {      // the theme was switched in Settings
            finish();
            startActivity(getIntent());
            return;
        }
        split.update();
        App app = App.instance;
        app.visibleChat = chat;
        app.dataObserver = refresher;
        app.observer = refresher;
        app.progressObserver = progressUpdater;
        Emoji.setOnLoaded(new Runnable() {
            public void run() {
                list.invalidateViews();      // only redraw: never rebuild rows or reset the emoji grid
                if (sidePane != null) sidePane.redrawPictures();
                if (emojiPicker != null) emojiPicker.refreshViews();
                if (reactionPicker != null) reactionPicker.refreshViews();
            }
        });
        if (VoicePlayer.currentId() != null) app.ui.postDelayed(ticker, 300);   // keep the voice note's time moving after coming back
        app.clearNotification(chat);
        app.db().markRead(chat);
        mediaCache.clear();
        fileCache.clear();
        titleText = null;
        lastSig = Integer.MIN_VALUE;
        refresh();
    }

    protected void onPause() {
        super.onPause();
        if (recorder != null && !finishingRecording) cancelRecording("Recording cancelled (you left the chat).");
        App.instance.ui.removeCallbacks(ticker);
        playingSticker = null;
        App app = App.instance;
        if (chat != null && chat.equals(app.visibleChat)) app.visibleChat = null;
        if (app.progressObserver == progressUpdater) app.progressObserver = null;
        Emoji.setOnLoaded(null);
        if (app.dataObserver == refresher) app.dataObserver = null;
        if (app.observer == refresher) app.observer = null;
    }

    private final Runnable ticker = new Runnable() {
        public void run() {
            VoiceRecorder r = recorder;
            if (r != null && !finishingRecording) {
                long ms = r.elapsedMs();
                recTimer.setText("Recording  " + (ms / 60000) + ":" + String.format("%02d", (ms / 1000) % 60));
                if (r.reachedLimit()) { finishRecording(); return; }
            }
            String cur = VoicePlayer.currentId();
            if (cur == null) redrawnFor = null;
            if (cur != null) {
                if (!cur.equals(playingId) && !cur.equals(redrawnFor)) { redrawnFor = cur; redraw(); }   // a different note started: redraw once
                else if (cur.equals(playingId) && playSeek != null && !seeking) {
                    int pos = VoicePlayer.positionMs();
                    int dur = Math.max(playDurMs, VoicePlayer.durationMs());
                    if (dur > playSeek.getMax()) playSeek.setMax(dur);
                    playSeek.setProgress(Math.min(pos, playSeek.getMax()));
                    String st = VoicePlayer.status();
                    playInfo.setText("Playing".equals(st) || st.length() == 0 ? mmss(pos) + " / " + mmss(dur) : st);
                }
            }
            if (recorder != null || cur != null) App.instance.ui.postDelayed(this, 300);
        }
    };

    private void startRecording() {
        final App app = App.instance;
        if (recorder != null) return;
        if (app.client == null || app.state != WaClient.STATE_ONLINE) {
            Toast.makeText(this, "Not online yet - wait until the status says Online, then try again.", Toast.LENGTH_LONG).show();
            return;
        }
        VoicePlayer.stop();
        try {
            File dir = new File(getFilesDir(), "media");
            dir.mkdirs();
            recorder = VoiceRecorder.start(new File(dir, "voice-" + System.currentTimeMillis() + ".ogg"));
        } catch (Exception e) {
            recorder = null;
            Toast.makeText(this, "Can't record: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        finishingRecording = false;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        inputBar.setVisibility(View.GONE);
        recBar.setVisibility(View.VISIBLE);
        recSend.setEnabled(true);
        recTimer.setText("Recording  0:00");
        app.ui.postDelayed(ticker, 500);
    }

    private void endRecordingUi() {
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        recBar.setVisibility(View.GONE);
        inputBar.setVisibility(View.VISIBLE);
        recorder = null;
        finishingRecording = false;
    }

    private void cancelRecording(String why) {
        final VoiceRecorder r = recorder;
        if (r == null) return;
        recorder = null;                      // nothing else may touch it any more
        endRecordingUi();
        Toast.makeText(this, why, Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                try { r.cancel(); } catch (Throwable e) { com.revivedwa.wa.Log.e("voice", "cancelling the recording failed", e); }
            }
        }, "voice-cancel").start();
    }

    private void finishRecording() {
        final VoiceRecorder r = recorder;
        if (r == null || finishingRecording) return;
        finishingRecording = true;
        recSend.setEnabled(false);
        recTimer.setText("Finishing...");
        final App app = App.instance;
        new Thread(new Runnable() {
            public void run() {
                String problem = null;
                VoiceRecorder.Result res = null;
                try { res = r.stop(); } catch (Exception e) { problem = "Recording failed: " + e.getMessage(); }
                final VoiceRecorder.Result fres = res;
                final String fproblem = problem;
                app.ui.post(new Runnable() {
                    public void run() {
                        endRecordingUi();
                        if (fproblem != null) { Toast.makeText(ConversationActivity.this, fproblem, Toast.LENGTH_LONG).show(); return; }
                        if (fres == null) { Toast.makeText(ConversationActivity.this, "Too short - hold the recording a bit longer.", Toast.LENGTH_SHORT).show(); return; }
                        WaClient c = app.client;
                        if (c == null || app.state != WaClient.STATE_ONLINE) { Toast.makeText(ConversationActivity.this, "Lost the connection - not sent.", Toast.LENGTH_LONG).show(); return; }
                        c.sendAudio(chat, fres.file, fres.seconds, fres.waveform);
                    }
                });
            }
        }).start();
    }

    private void seekAudio(MessageStore.Msg m, int ms) {
        if (VoicePlayer.isPlaying(m.id)) VoicePlayer.seekTo(ms);
        else playAudio(m, ms);
    }

    private void playAudio(final MessageStore.Msg m) { playAudio(m, 0); }

    private void playAudio(final MessageStore.Msg m, final int startMs) {
        final App app = App.instance;
        if (VoicePlayer.isPlaying(m.id)) { VoicePlayer.stop(); return; }
        Media md = app.db().findMedia(m.id);
        if (md == null) { Toast.makeText(this, "No audio data for this message.", Toast.LENGTH_SHORT).show(); return; }
        if (md.localPath != null && new File(md.localPath).exists()) {
            VoicePlayer.toggle(this, m.id, md.localPath, md.mime, startMs);
            app.ui.postDelayed(ticker, 300);
            if (!m.fromMe && app.client != null && app.state == WaClient.STATE_ONLINE) app.client.markPlayed(m.id);
            return;
        }
        WaClient c = app.client;
        if (c == null || app.state != WaClient.STATE_ONLINE) {
            Toast.makeText(this, "Not online yet - try again when the status says Online.", Toast.LENGTH_LONG).show();
            return;
        }
        if (!downloading.add(m.id)) return;
        Toast.makeText(this, "Downloading recording...", Toast.LENGTH_SHORT).show();
        redraw();
        final String mime = md.mime;
        c.downloadMedia(m.id, new WaClient.Callback<String>() {
            public void done(final String path, final String error) {
                app.ui.post(new Runnable() {
                    public void run() {
                        downloading.remove(m.id); invalidateMedia(m.id);
                        if (path == null) { Toast.makeText(ConversationActivity.this, "Download failed: " + error, Toast.LENGTH_LONG).show(); refresh(); return; }
                        refresh();
                        VoicePlayer.toggle(ConversationActivity.this, m.id, path, mime, startMs);
                        app.ui.postDelayed(ticker, 300);
                        if (!m.fromMe && app.client != null && app.state == WaClient.STATE_ONLINE) app.client.markPlayed(m.id);
                    }
                });
            }
        });
    }

    private static String mmss(long ms) { return (ms / 60000) + ":" + String.format("%02d", (ms / 1000) % 60); }


    /** Redraws the list but keeps what the person is looking at (unless they are at the very bottom). */
    private Object[] saveAnchor() {
        int n = list.getChildCount();
        if (n == 0 || msgs.isEmpty()) return null;
        View lastChild = list.getChildAt(n - 1);
        boolean atBottom = list.getLastVisiblePosition() >= msgs.size() - 1 && lastChild.getBottom() <= list.getHeight() + 2;
        if (atBottom) return null;
        int first = list.getFirstVisiblePosition();
        if (first < 0 || first >= msgs.size()) return null;
        return new Object[] { msgs.get(first).id, Integer.valueOf(list.getChildAt(0).getTop()) };
    }

    private void restoreAnchor(Object[] a) {
        if (a == null) return;
        for (int i = 0; i < msgs.size(); i++) {
            if (msgs.get(i).id.equals(a[0])) { list.setSelectionFromTop(i, ((Integer) a[1]).intValue()); return; }
        }
    }

    private void redraw() {
        Object[] a = saveAnchor();
        adapter.notifyDataSetChanged();
        restoreAnchor(a);
    }

    private void refresh() {
        if (sidePane != null && Panes.wide(this)) sidePane.refresh();
        App app = App.instance;
        Db db = app.db();
        boolean online = app.state == WaClient.STATE_ONLINE && app.isClientRunning();
        long nowMs = System.currentTimeMillis();
        if (titleText == null || nowMs - titleAt > 3000) { titleText = db.displayName(chat); titleAt = nowMs; }
        title.setText(titleText);
        String st = online ? "" : "not connected - messages can't be sent";
        if (chat.endsWith("@g.us")) {
            com.revivedwa.wa.GroupInfo gi = db.findGroup(chat);
            if (gi != null && gi.members.size() > 0) st = gi.members.size() + " members" + (online ? "" : " - not connected");
        }
        sub.setText(st);
        sub.setVisibility(st.length() == 0 ? View.GONE : View.VISIBLE);
        sub.setTextColor(online ? 0xFFB2DFDB : 0xFFFFC27A);
        headAvatar.setImageBitmap(Avatars.get(this, chat, Ui.dp(this, 40)));
        java.util.List<MessageStore.Msg> fresh = db.messages(chat, 120);
        int sig = fresh.size();
        for (MessageStore.Msg m : fresh) sig = sig * 31 + m.id.hashCode() * 7 + m.status + (m.text == null ? 0 : m.text.length()) + (m.reactions == null ? 0 : m.reactions.hashCode());
        sig = sig * 31 + (app.progress.isEmpty() ? 0 : 1);
        String vp = VoicePlayer.currentId();
        sig = sig * 31 + (vp == null ? 0 : vp.hashCode()) + VoicePlayer.status().hashCode() * 17 + downloading.size() * 13;
        nameCache.clear();
        if (sig != lastSig) {
            lastSig = sig;
            Object[] anchor = saveAnchor();
            msgs.clear();
            msgs.addAll(fresh);
            adapter.notifyDataSetChanged();
            restoreAnchor(anchor);
        }
        if (app.visibleChat != null && app.visibleChat.equals(chat)) {
            db.markRead(chat);
            app.clearNotification(chat);
            // tell the senders we read their messages (the blue double tick), at most every few seconds
            boolean unreadIncoming = false;
            for (MessageStore.Msg m : fresh) if (!m.fromMe && m.status < 5 && !"notice".equals(m.kind)) { unreadIncoming = true; break; }
            long now = System.currentTimeMillis();
            if (unreadIncoming && online && now - lastReadRequest > 3000) {
                lastReadRequest = now;
                app.client.markRead(chat);
            }
        }
    }

    private void doSend() {
        String text = input.getText().toString().trim();
        if (text.length() == 0) return;
        App app = App.instance;
        WaClient c = app.client;
        if (c == null || app.state != WaClient.STATE_ONLINE) {
            Toast.makeText(this, "Not online yet - wait until the status says Online, then try again.", Toast.LENGTH_LONG).show();
            return;
        }
        input.setText("");
        if (replyTo != null) { c.sendReply(chat, text, replyTo.id); setReply(null); }
        else c.sendText(chat, text);
    }

    private Bitmap stopBmp;

    private Bitmap stopBitmap() {
        if (stopBmp == null) {
            stopBmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(stopBmp);
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setColor(Color.WHITE);
            c.drawRect(new android.graphics.RectF(8, 8, 40, 40), p);
        }
        return stopBmp;
    }

    /** The round button: a microphone while the box is empty, "send" when there is text. */
    private void updateAction() {
        boolean has = input.getText().toString().trim().length() > 0;
        actionBtn.setImageBitmap(Ui.bitmap(this, has ? "ic_send" : "ic_mic"));
    }

    private void setReply(MessageStore.Msg m) {
        replyTo = m;
        if (m == null) { replyBar.setVisibility(View.GONE); return; }
        String who = m.fromMe ? "You" : senderName(m.sender == null ? chat : m.sender);
        String what = m.text != null && m.text.length() > 0 ? m.text : labelFor(m);
        Emoji.setText(replyLabel, "Replying to " + who + ": " + what);
        replyBar.setVisibility(View.VISIBLE);
        input.requestFocus();
        android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        imm.showSoftInput(input, 0);
    }

    private static String labelFor(MessageStore.Msg m) {
        if ("image".equals(m.kind)) return "Photo";
        if ("video".equals(m.kind)) return "Video";
        if ("audio".equals(m.kind)) return "Voice message";
        if ("sticker".equals(m.kind)) return "Sticker";
        if ("document".equals(m.kind)) return "Document";
        return "Message";
    }

    /** What happens when a message is pressed and held. */
    private void showMessageMenu(final MessageStore.Msg m) {
        final java.util.List<String> items = new ArrayList<String>();
        final java.util.List<Runnable> acts = new ArrayList<Runnable>();
        if (!"deleted".equals(m.kind)) {
            items.add("Reply");
            acts.add(new Runnable() { public void run() { setReply(m); } });
        }
        if (m.text != null && m.text.length() > 0 && !"notice".equals(m.kind) && !"deleted".equals(m.kind)) {
            items.add("Copy text");
            acts.add(new Runnable() { public void run() {
                android.text.ClipboardManager cm = (android.text.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setText(m.text);
                Toast.makeText(ConversationActivity.this, "Copied.", Toast.LENGTH_SHORT).show();
            } });
        }
        Media md = "sticker".equals(m.kind) || "document".equals(m.kind) ? mediaOf(m.id) : null;
        if (md != null && fileThere(md.localPath)) {
            if ("sticker".equals(m.kind)) {
                items.add("Save to my stickers");
                final String path = md.localPath;
                acts.add(new Runnable() { public void run() { saveSticker(new File(path)); } });
            } else {
                items.add("Copy to Download folder");
                acts.add(new Runnable() { public void run() { copyDocumentToDownload(m); } });
            }
        }
        items.add("Delete for me");
        acts.add(new Runnable() { public void run() { confirmDelete(m, false); } });
        if (m.fromMe && !"deleted".equals(m.kind) && !"unavailable".equals(m.kind) && !"undecryptable".equals(m.kind)) {
            items.add("Delete for everyone");
            acts.add(new Runnable() { public void run() { confirmDelete(m, true); } });
        }
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this).setItems(items.toArray(new String[0]), new android.content.DialogInterface.OnClickListener() {
            public void onClick(android.content.DialogInterface d, int which) { acts.get(which).run(); }
        });
        final android.app.Dialog[] open = new android.app.Dialog[1];
        if (canReact(m)) b.setCustomTitle(reactionBar(m, open));
        open[0] = b.show();
    }

    // ------------------------------------------------------------------ reactions

    private static final String[] QUICK_REACTIONS = { "\uD83D\uDC4D", "\u2764\uFE0F", "\uD83D\uDE02", "\uD83D\uDE2E", "\uD83D\uDE22", "\uD83D\uDE4F" };

    private static boolean canReact(MessageStore.Msg m) {
        if ("notice".equals(m.kind) || "deleted".equals(m.kind) || "unavailable".equals(m.kind) || "undecryptable".equals(m.kind)) return false;
        return !m.fromMe || m.status >= 1;
    }

    private static String myReaction(MessageStore.Msg m) {
        if (m.reactions == null) return null;
        String[] lines = m.reactions.split("\n");
        for (int i = 0; i < lines.length; i++) if (lines[i].startsWith("me\t")) return lines[i].substring(3);
        return null;
    }

    private View reactionBar(final MessageStore.Msg m, final android.app.Dialog[] open) {
        final LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8));
        String mine = myReaction(m);
        for (int i = 0; i <= QUICK_REACTIONS.length; i++) {
            final String emoji = i < QUICK_REACTIONS.length ? QUICK_REACTIONS[i] : null;
            View t;
            if (emoji == null) {
                TextView plus = new TextView(this);
                plus.setText("+");
                plus.setTextSize(22);
                plus.setTextColor(Color.LTGRAY);
                plus.setGravity(Gravity.CENTER);
                t = plus;
            } else {
                EmojiPicker.Cell c = new EmojiPicker.Cell(this);
                c.cell = Emoji.cellOf(this, emoji);
                t = c;
            }
            final boolean selected = emoji != null && emoji.equals(mine);
            if (selected) t.setBackgroundDrawable(Ui.rounded(Ui.accent(), Ui.dp(this, 18)));
            t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                if (open[0] != null) open[0].dismiss();
                if (emoji == null) pickReaction(m);
                else react(m, selected ? "" : emoji);
            } });
            bar.addView(t, new LinearLayout.LayoutParams(0, Ui.dp(this, 36), 1));    // the picture is 3/4 of the slot: 27dp at most
        }
        int[] delays = { 150, 600, 1500 };      // the emoji pictures load in the background
        for (int i = 0; i < delays.length; i++) bar.postDelayed(new Runnable() {
            public void run() { for (int k = 0; k < bar.getChildCount(); k++) bar.getChildAt(k).invalidate(); }
        }, delays[i]);
        return bar;
    }

    private void pickReaction(final MessageStore.Msg m) {
        final android.app.Dialog d = new android.app.Dialog(this);
        d.setTitle("React");
        EmojiPicker picker = new EmojiPicker(this, new EmojiPicker.Listener() {
            public void onEmoji(String text) {
                if (text == null || text.length() == 0) return;
                d.dismiss();
                react(m, text);
            }
        });
        d.setContentView(picker, new ViewGroup.LayoutParams(Ui.dp(this, 300),
                Math.min(Ui.dp(this, 320), getResources().getDisplayMetrics().heightPixels - Ui.dp(this, 90))));
        reactionPicker = picker;
        d.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            public void onDismiss(android.content.DialogInterface x) { reactionPicker = null; }
        });
        d.show();
    }

    private void react(MessageStore.Msg m, String emoji) {
        App app = App.instance;
        if (app.client == null || app.state != WaClient.STATE_ONLINE) {
            Toast.makeText(this, "Not online yet - wait until the status says Online, then try again.", Toast.LENGTH_LONG).show();
            return;
        }
        app.client.react(chat, m.id, emoji, new WaClient.Callback<String>() {
            public void done(String result, final String error) {
                if (error != null) App.instance.ui.post(new Runnable() {
                    public void run() { Toast.makeText(App.instance, "Could not react: " + error, Toast.LENGTH_LONG).show(); }
                });
            }
        });
    }

    /** The small pill under a bubble showing the reactions to it (added to the row, hidden when there are none). */
    private void showReactionChip(View v, final MessageStore.Msg m) {
        if (!(v instanceof LinearLayout)) return;
        LinearLayout row = (LinearLayout) v;
        TextView chip = (TextView) row.findViewWithTag("react");
        if (m.reactions == null || "deleted".equals(m.kind)) {
            if (chip != null) chip.setVisibility(View.GONE);
            return;
        }
        if (chip == null) {
            chip = new TextView(this);
            chip.setTag("react");
            chip.setTextSize(14);
            row.addView(chip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        String[] lines = m.reactions.split("\n");
        java.util.List<String> shown = new ArrayList<String>();
        int total = 0;
        for (int i = 0; i < lines.length; i++) {
            int tab = lines[i].indexOf('\t');
            if (tab < 0) continue;
            total++;
            String e = lines[i].substring(tab + 1);
            if (!shown.contains(e)) shown.add(e);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < shown.size() && i < 4; i++) sb.append(shown.get(i));
        if (total > 1) sb.append(' ').append(total);
        Emoji.setText(chip, sb.toString());
        chip.setVisibility(View.VISIBLE);
        chip.setTextColor(Ui.text());
        chip.setBackgroundDrawable(Ui.rounded(Ui.panel(), Ui.dp(this, 12)));
        chip.setPadding(Ui.dp(this, 8), Ui.dp(this, 2), Ui.dp(this, 8), Ui.dp(this, 3));
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) chip.getLayoutParams();
        lp.gravity = m.fromMe ? Gravity.RIGHT : Gravity.LEFT;
        lp.leftMargin = Ui.dp(this, 14);
        lp.rightMargin = Ui.dp(this, 14);
        chip.setLayoutParams(lp);
        chip.setOnClickListener(new View.OnClickListener() { public void onClick(View view) { whoReacted(m); } });
    }

    private void whoReacted(final MessageStore.Msg m) {
        String[] lines = m.reactions.split("\n");
        final java.util.List<CharSequence> items = new ArrayList<CharSequence>();
        final java.util.List<Boolean> mine = new ArrayList<Boolean>();
        for (int i = 0; i < lines.length; i++) {
            int tab = lines[i].indexOf('\t');
            if (tab < 0) continue;
            String who = lines[i].substring(0, tab);
            boolean me = "me".equals(who);
            items.add(Emoji.render(this, lines[i].substring(tab + 1) + "  " + (me ? "You (tap to remove)" : senderName(who))));
            mine.add(Boolean.valueOf(me));
        }
        new android.app.AlertDialog.Builder(this).setTitle("Reactions")
                .setItems(items.toArray(new CharSequence[0]), new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int which) {
                        if (mine.get(which).booleanValue()) react(m, "");
                    }
                }).show();
    }

    private void confirmDelete(final MessageStore.Msg m, final boolean everyone) {
        new android.app.AlertDialog.Builder(this)
                .setTitle(everyone ? "Delete for everyone?" : "Delete for me?")
                .setMessage(everyone ? "This message will be removed for everyone in the chat." : "This message will be removed from this phone only.")
                .setPositiveButton("Delete", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) { if (everyone) deleteForEveryone(m); else deleteForMe(m); }
                }).setNegativeButton("Cancel", null).show();
    }

    private void deleteForMe(MessageStore.Msg m) {
        App app = App.instance;
        Media md = app.db().findMedia(m.id);
        if (md != null && md.localPath != null) { try { new File(md.localPath).delete(); } catch (RuntimeException ignored) { } }
        if (replyTo != null && replyTo.id.equals(m.id)) setReply(null);
        app.db().deleteMessage(m.id);
        invalidateMedia(m.id);
        thumbs.remove(m.id);
        refresh();
    }

    private void deleteForEveryone(final MessageStore.Msg m) {
        final App app = App.instance;
        WaClient c = app.client;
        if (c == null || app.state != WaClient.STATE_ONLINE) { Toast.makeText(this, "Not connected - can't delete for everyone.", Toast.LENGTH_LONG).show(); return; }
        Toast.makeText(this, "Deleting...", Toast.LENGTH_SHORT).show();
        c.deleteForEveryone(chat, m.id, new WaClient.Callback<String>() {
            public void done(final String ok, final String error) {
                app.ui.post(new Runnable() {
                    public void run() {
                        if (ok == null) { Toast.makeText(ConversationActivity.this, "Could not delete for everyone: " + error, Toast.LENGTH_LONG).show(); return; }
                        invalidateMedia(m.id);
                        thumbs.remove(m.id);
                        refresh();
                    }
                });
            }
        });
    }

    private void scrollToMessage(String id) {
        for (int i = 0; i < msgs.size(); i++) if (msgs.get(i).id.equals(id)) { list.setSelection(i); return; }
        Toast.makeText(this, "That message is further up (older messages aren't loaded).", Toast.LENGTH_SHORT).show();
    }

    private void attachDialog() {
        final String[] items = { "Photo from gallery", "Record a video", "Video from gallery", "Document / file (PDF, APK...)", "File via another app", "Sticker" };
        new android.app.AlertDialog.Builder(this).setItems(items, new android.content.DialogInterface.OnClickListener() {
            public void onClick(android.content.DialogInterface d, int which) {
                if (which == 0) pickPhoto();
                else if (which == 3) pickDocument(true);
                else if (which == 4) pickDocument(false);
                else if (which == 5) showStickerTray();
                else pickVideo(which == 1);
            }
        }).show();
    }

    // ------------------------------------------------------------------ stickers
    private String playingSticker;
    private final java.util.Set<String> animLoading = new java.util.HashSet<String>();

    /** Tap on a moving sticker: decode its frames (once) and play them. */
    private void playSticker(final String path, final ImageView iv) {
        android.graphics.drawable.AnimationDrawable cached = StickerUtil.cachedAnimation(path);
        if (cached != null) {
            playingSticker = path;
            redraw();
            return;
        }
        if (!animLoading.add(path)) return;
        Toast.makeText(this, "Loading the animation...", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                android.graphics.drawable.AnimationDrawable ad = null;
                String err = null;
                try { ad = StickerUtil.loadAnimation(ConversationActivity.this, path); }
                catch (Throwable e) { err = e.toString(); com.revivedwa.wa.Log.e("sticker", "animation decode failed for " + path, e); }
                final boolean ok = ad != null;
                final String fe = err;
                App.instance.ui.post(new Runnable() {
                    public void run() {
                        animLoading.remove(path);
                        if (!ok) { Toast.makeText(ConversationActivity.this, "Can't play this sticker: " + fe, Toast.LENGTH_LONG).show(); return; }
                        playingSticker = path;
                        redraw();
                    }
                });
            }
        }, "sticker-anim").start();
    }

    private final java.util.Set<String> stickerLoading = new java.util.HashSet<String>();
    private final java.util.Set<String> stickerFailed = new java.util.HashSet<String>();
    private final java.util.Map<String, String> stickerWhy = new java.util.HashMap<String, String>();

    private void loadStickerBitmap(final String path) {
        if (stickerFailed.contains(path) || !stickerLoading.add(path)) return;
        StickerUtil.load(this, path, new StickerUtil.Callback() {
            public void onBitmap(String p, Bitmap b) {
                stickerLoading.remove(p);
                if (b == null) { stickerFailed.add(p); return; }
                redraw();
            }
        });
    }

    private void autoDownloadSticker(final MessageStore.Msg m) {
        final App app = App.instance;
        WaClient c = app.client;
        if (stickerFailed.contains(m.id) || c == null || app.state != WaClient.STATE_ONLINE) return;
        if (!downloading.add(m.id)) return;
        c.downloadMedia(m.id, new WaClient.Callback<String>() {
            public void done(final String path, final String error) {
                app.ui.post(new Runnable() {
                    public void run() {
                        downloading.remove(m.id); invalidateMedia(m.id);
                        if (path == null) { stickerFailed.add(m.id); stickerWhy.put(m.id, error == null ? "unknown error" : error.length() > 90 ? error.substring(0, 90) : error); redraw(); return; }
                        redraw();
                    }
                });
            }
        });
    }

    private void stickerMenu(final MessageStore.Msg m) {
        final Media md = App.instance.db().findMedia(m.id);
        if (md == null || md.localPath == null || !new File(md.localPath).exists()) {
            Toast.makeText(this, "The sticker is still downloading.", Toast.LENGTH_SHORT).show();
            return;
        }
        new android.app.AlertDialog.Builder(this).setItems(new String[] { "Save to my stickers" }, new android.content.DialogInterface.OnClickListener() {
            public void onClick(android.content.DialogInterface d, int which) { saveSticker(new File(md.localPath)); }
        }).show();
    }

    private boolean saveSticker(File src) {
        try {
            File dir = App.instance.savedStickerDir();
            File dst = new File(dir, "s" + System.currentTimeMillis() + ".webp");
            java.io.InputStream in = new java.io.FileInputStream(src);
            java.io.OutputStream out = new java.io.FileOutputStream(dst);
            try { byte[] buf = new byte[16384]; int n; while ((n = in.read(buf)) > 0) out.write(buf, 0, n); }
            finally { in.close(); out.close(); }
            Toast.makeText(this, "Saved to My stickers.", Toast.LENGTH_SHORT).show();
            return true;
        } catch (java.io.IOException e) {
            Toast.makeText(this, "Could not save: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return false;
        }
    }

    private android.app.AlertDialog trayDialog;

    private void showStickerTray() {
        final App app = App.instance;
        File[] files = app.savedStickerDir().listFiles();
        final java.util.List<File> list = new java.util.ArrayList<File>();
        if (files != null) for (File f : files) if (f.isFile() && f.getName().endsWith(".webp")) list.add(f);
        java.util.Collections.sort(list, new java.util.Comparator<File>() {
            public int compare(File a, File b) { return a.lastModified() < b.lastModified() ? 1 : a.lastModified() > b.lastModified() ? -1 : 0; }
        });
        final float d = getResources().getDisplayMetrics().density;
        android.widget.GridView grid = new android.widget.GridView(this);
        grid.setNumColumns(3);
        grid.setVerticalSpacing((int) (6 * d));
        grid.setAdapter(new BaseAdapter() {
            public int getCount() { return list.size(); }
            public Object getItem(int i) { return null; }
            public long getItemId(int i) { return i; }
            public View getView(int i, View v, ViewGroup p) {
                ImageView iv = v instanceof ImageView ? (ImageView) v : new ImageView(ConversationActivity.this);
                iv.setLayoutParams(new android.widget.AbsListView.LayoutParams((int) (96 * d), (int) (96 * d)));
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                final String path = list.get(i).getPath();
                iv.setTag(path);
                Bitmap b = StickerUtil.cached(path);
                if (b != null) iv.setImageBitmap(b);
                else {
                    iv.setImageDrawable(null);
                    final ImageView target = iv;
                    StickerUtil.load(ConversationActivity.this, path, new StickerUtil.Callback() {
                        public void onBitmap(String p2, Bitmap bm) { if (bm != null && p2.equals(target.getTag())) target.setImageBitmap(bm); }
                    });
                }
                return iv;
            }
        });
        grid.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            public void onItemClick(android.widget.AdapterView<?> p, View v, int pos, long id) {
                File f = list.get(pos);
                WaClient c = app.client;
                if (c == null || app.state != WaClient.STATE_ONLINE) { Toast.makeText(ConversationActivity.this, "Not connected.", Toast.LENGTH_LONG).show(); return; }
                int[] wh = StickerUtil.probe(f);
                if (wh == null) { Toast.makeText(ConversationActivity.this, "That file is not a valid sticker.", Toast.LENGTH_LONG).show(); return; }
                if (trayDialog != null) trayDialog.dismiss();
                c.sendSticker(chat, f, wh[0], wh[1], wh[2] != 0);
            }
        });
        final java.util.List<File> fl = list;
        grid.setOnItemLongClickListener(new android.widget.AdapterView.OnItemLongClickListener() {
            public boolean onItemLongClick(android.widget.AdapterView<?> p, View v, final int pos, long id) {
                new android.app.AlertDialog.Builder(ConversationActivity.this).setMessage("Remove this sticker from My stickers?")
                        .setPositiveButton("Remove", new android.content.DialogInterface.OnClickListener() {
                            public void onClick(android.content.DialogInterface dd, int w) { fl.get(pos).delete(); if (trayDialog != null) trayDialog.dismiss(); showStickerTray(); }
                        }).setNegativeButton("Cancel", null).show();
                return true;
            }
        });
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this).setTitle(list.isEmpty() ? "My stickers (empty)" : "My stickers")
                .setView(grid)
                .setPositiveButton("Add .webp file", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface dd, int w) { startActivityForResult(new Intent(ConversationActivity.this, FilePickerActivity.class), 12); }
                }).setNegativeButton("Close", null);
        if (list.isEmpty()) b.setMessage("No stickers yet.\n\nTap a sticker someone sent you and choose 'Save to my stickers', or add a 512x512 .webp sticker file from the SD card.");
        trayDialog = b.show();
    }

    private void addStickerFile(File f) {
        int[] wh = StickerUtil.probe(f);
        if (wh == null) { Toast.makeText(this, "That is not a WebP file.", Toast.LENGTH_LONG).show(); return; }
        if (wh[0] != 512 || wh[1] != 512) { Toast.makeText(this, "WhatsApp stickers must be 512x512 pixels (this one is " + wh[0] + "x" + wh[1] + ").", Toast.LENGTH_LONG).show(); return; }
        if (f.length() > 1024 * 1024) { Toast.makeText(this, "That sticker file is too big (over 1 MB).", Toast.LENGTH_LONG).show(); return; }
        if (saveSticker(f)) showStickerTray();
    }

    private LinearLayout emojiHolder;
    private EmojiPicker emojiPicker;
    private EmojiPicker reactionPicker;     // the one inside the "React" dialog, while it is open

    private void toggleEmojiPanel(EmojiPicker.Listener l) {
        if (emojiHolder.getVisibility() == View.VISIBLE) { hideEmojiPanel(); return; }
        if (emojiPicker == null) {
            emojiPicker = new EmojiPicker(this, l);
            emojiHolder.addView(emojiPicker, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.FILL_PARENT));
        }
        android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        emojiHolder.setVisibility(View.VISIBLE);
    }

    private void hideEmojiPanel() { if (emojiHolder != null) emojiHolder.setVisibility(View.GONE); }

    public void onBackPressed() {
        if (emojiHolder != null && emojiHolder.getVisibility() == View.VISIBLE) { hideEmojiPanel(); return; }
        super.onBackPressed();
    }

    private void pickDocument(boolean builtIn) {
        App app = App.instance;
        if (app.client == null || app.state != WaClient.STATE_ONLINE) {
            Toast.makeText(this, "Not online yet - wait until the status says Online, then try again.", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            if (builtIn) {
                startActivityForResult(new Intent(this, FilePickerActivity.class), 10);
            } else {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.setType("*/*");
                i.addCategory(Intent.CATEGORY_OPENABLE);
                startActivityForResult(Intent.createChooser(i, "Choose a file"), 11);
            }
        } catch (RuntimeException e) {
            Toast.makeText(this, "No file manager found. Use the built-in file list instead.", Toast.LENGTH_LONG).show();
        }
    }

    private static final long MAX_DOC_BYTES = 100L * 1024 * 1024;

    private static String mimeForName(String name) {
        String n = name.toLowerCase();
        int dot = n.lastIndexOf('.');
        String ext = dot >= 0 ? n.substring(dot + 1) : "";
        if (ext.equals("apk")) return "application/vnd.android.package-archive";
        if (ext.equals("pdf")) return "application/pdf";
        String m = ext.length() == 0 ? null : android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (m != null) return m;
        if (ext.equals("docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if (ext.equals("xlsx")) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        if (ext.equals("pptx")) return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
        if (ext.equals("txt")) return "text/plain";
        if (ext.equals("zip")) return "application/zip";
        return "application/octet-stream";
    }

    /** Resolves a picked file to a real file; content:// URIs without a path are copied to the documents folder first. */
    private void sendPickedDocument(final File direct, final Uri uri) { sendPickedDocument(direct, uri, true); }

    private void sendPickedDocument(final File direct, final Uri uri, final boolean confirm) {
        final String caption = input.getText().toString().trim();
        final App app = App.instance;
        new Thread(new Runnable() {
            public void run() {
                try {
                    File f = direct;
                    String name = direct != null ? direct.getName() : null;
                    if (f == null) {
                        if ("file".equals(uri.getScheme())) { f = new File(uri.getPath()); name = f.getName(); }
                        else {
                            android.database.Cursor cur = null;
                            try {
                                cur = getContentResolver().query(uri, new String[] { "_display_name", "_data" }, null, null, null);
                                if (cur != null && cur.moveToFirst()) {
                                    name = cur.getString(0);
                                    String p = cur.getString(1);
                                    if (p != null && new File(p).isFile()) f = new File(p);
                                }
                            } catch (RuntimeException ignored) {
                            } finally { if (cur != null) cur.close(); }
                            if (name == null) { String p = uri.getLastPathSegment(); name = p == null ? "file" : p; }
                            if (f == null) {
                                File dir = new File(getFilesDir(), "media"); dir.mkdirs();
                                f = new File(dir, "out-" + System.currentTimeMillis() + ".bin");
                                java.io.InputStream in = getContentResolver().openInputStream(uri);
                                if (in == null) throw new java.io.IOException("can't read that file");
                                java.io.OutputStream out = new java.io.FileOutputStream(f);
                                try {
                                    byte[] buf = new byte[16384]; int n; long total = 0;
                                    while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); total += n; if (total > MAX_DOC_BYTES) throw new java.io.IOException("file is larger than 100 MB"); }
                                } finally { try { in.close(); } catch (java.io.IOException ignored) { } out.close(); }
                            }
                        }
                    }
                    if (f == null || !f.isFile() || !f.canRead()) throw new java.io.IOException("can't read that file");
                    if (f.length() == 0) throw new java.io.IOException("the file is empty");
                    if (f.length() > MAX_DOC_BYTES) throw new java.io.IOException("files over 100 MB aren't supported on this phone");
                    final File ff = f;
                    final String fname = com.revivedwa.wa.Messenger.safeFileName(name, "file");
                    final String mime = mimeForName(fname);
                    if (!confirm) {
                        app.ui.post(new Runnable() { public void run() {
                            WaClient c = app.client;
                            if (c == null || app.state != WaClient.STATE_ONLINE) { Toast.makeText(ConversationActivity.this, "Not online yet - wait until the status says Online, then try again.", Toast.LENGTH_LONG).show(); return; }
                            c.sendDocument(chat, ff, fname, mime, 0, caption);
                        } });
                        return;
                    }
                    app.ui.post(new Runnable() {
                        public void run() {
                            new android.app.AlertDialog.Builder(ConversationActivity.this).setTitle("Send this file?")
                                    .setMessage(fname + "\n" + FilePickerActivity.size(ff.length()) + "\n\nTo: " + app.db().displayName(chat))
                                    .setPositiveButton("Send", new android.content.DialogInterface.OnClickListener() {
                                        public void onClick(android.content.DialogInterface d, int w) {
                                            WaClient c = app.client;
                                            if (c == null || app.state != WaClient.STATE_ONLINE) { Toast.makeText(ConversationActivity.this, "Lost the connection - not sent.", Toast.LENGTH_LONG).show(); return; }
                                            input.setText("");
                                            c.sendDocument(chat, ff, fname, mime, 0, caption);
                                        }
                                    }).setNegativeButton("Cancel", null).show();
                        }
                    });
                } catch (final Exception e) {
                    app.ui.post(new Runnable() { public void run() { Toast.makeText(ConversationActivity.this, "Could not send the file: " + e.getMessage(), Toast.LENGTH_LONG).show(); } });
                }
            }
        }).start();
    }

    private void openDocument(final MessageStore.Msg m) {
        final App app = App.instance;
        final Media md = app.db().findMedia(m.id);
        if (md == null) { Toast.makeText(this, "No file data for this message.", Toast.LENGTH_SHORT).show(); return; }
        if (md.localPath != null && new File(md.localPath).exists()) { launchDocument(new File(md.localPath), md); return; }
        WaClient c = app.client;
        if (c == null || app.state != WaClient.STATE_ONLINE) {
            Toast.makeText(this, "Not online yet - try again when the status says Online.", Toast.LENGTH_LONG).show();
            return;
        }
        if (!downloading.add(m.id)) return;
        Toast.makeText(this, "Downloading file...", Toast.LENGTH_SHORT).show();
        redraw();
        c.downloadMedia(m.id, new WaClient.Callback<String>() {
            public void done(final String path, final String error) {
                app.ui.post(new Runnable() {
                    public void run() {
                        downloading.remove(m.id); invalidateMedia(m.id);
                        if (path == null) { Toast.makeText(ConversationActivity.this, "Download failed: " + error, Toast.LENGTH_LONG).show(); refresh(); return; }
                        refresh();
                        Toast.makeText(ConversationActivity.this, "Saved: " + path, Toast.LENGTH_LONG).show();
                        launchDocument(new File(path), md);
                    }
                });
            }
        });
    }

    private void launchDocument(final File f, Media md) {
        final boolean apk = (md.mime != null && md.mime.indexOf("android.package-archive") >= 0)
                || (md.fileName != null && md.fileName.toLowerCase().endsWith(".apk"));
        final Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.fromFile(f), apk ? "application/vnd.android.package-archive" : (md.mime == null ? "application/octet-stream" : md.mime));
        if (apk) {
            new android.app.AlertDialog.Builder(this).setTitle("Install this app?")
                    .setMessage(f.getName() + "\n\nOnly install apps from people you trust. Android may ask you to allow \"Unknown sources\" in Settings > Applications first.")
                    .setPositiveButton("Install", new android.content.DialogInterface.OnClickListener() {
                        public void onClick(android.content.DialogInterface d, int w) { startViewer(i, f); }
                    }).setNegativeButton("Cancel", null).show();
        } else startViewer(i, f);
    }

    private void startViewer(Intent i, File f) {
        try { startActivity(i); }
        catch (RuntimeException e) {
            Toast.makeText(this, "No app on this phone can open this file. It is saved at " + f.getPath() + " (long-press the message to copy it to Download).", Toast.LENGTH_LONG).show();
        }
    }

    private void copyDocumentToDownload(final MessageStore.Msg m) {
        Media md = App.instance.db().findMedia(m.id);
        if (md == null || md.localPath == null || !new File(md.localPath).exists()) { Toast.makeText(this, "Open the file first so it is downloaded.", Toast.LENGTH_SHORT).show(); return; }
        try {
            File src = new File(md.localPath);
            File dl = new File(android.os.Environment.getExternalStorageDirectory(), "Download");
            dl.mkdirs();
            String name = com.revivedwa.wa.Messenger.safeFileName(md.fileName, src.getName());
            File dst = new File(dl, name);
            for (int n = 1; dst.exists(); n++) dst = new File(dl, "(" + n + ") " + name);
            java.io.InputStream in = new java.io.FileInputStream(src);
            java.io.OutputStream out = new java.io.FileOutputStream(dst);
            try { byte[] buf = new byte[16384]; int k; while ((k = in.read(buf)) > 0) out.write(buf, 0, k); }
            finally { in.close(); out.close(); }
            Toast.makeText(this, "Copied to " + dst.getPath(), Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Copy failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void pickVideo(boolean record) {
        App app = App.instance;
        if (app.client == null || app.state != WaClient.STATE_ONLINE) {
            Toast.makeText(this, "Not online yet - wait until the status says Online, then try again.", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            if (record) {
                Intent i = new Intent(android.provider.MediaStore.ACTION_VIDEO_CAPTURE);
                i.putExtra(android.provider.MediaStore.EXTRA_VIDEO_QUALITY, 1);
                i.putExtra(android.provider.MediaStore.EXTRA_SIZE_LIMIT, 40L * 1024 * 1024);
                startActivityForResult(i, 8);
            } else {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.setType("video/*");
                startActivityForResult(Intent.createChooser(i, "Choose a video"), 9);
            }
        } catch (RuntimeException e) {
            Toast.makeText(this, "No app found for that on this phone.", Toast.LENGTH_LONG).show();
        }
    }

    private void sendPickedVideo(final Uri uri) {
        final String caption = input.getText().toString().trim();
        input.setText("");
        Toast.makeText(this, "Checking the video...", Toast.LENGTH_SHORT).show();
        final App app = App.instance;
        new Thread(new Runnable() {
            public void run() {
                try {
                    final VideoUtil.Prepared p = VideoUtil.prepare(ConversationActivity.this, uri, app.videoDir());
                    app.ui.post(new Runnable() {
                        public void run() {
                            if (p.problem == null) { doSendVideo(p, caption); return; }
                            new android.app.AlertDialog.Builder(ConversationActivity.this).setTitle("This video may not play for them")
                                    .setMessage("Problem: " + p.problem + ".\n\nThis phone can't convert videos, so it would be sent as it is, and the other person may see \"something is wrong with the file\".\n\n(" + p.details + ")")
                                    .setPositiveButton("Send anyway", new android.content.DialogInterface.OnClickListener() {
                                        public void onClick(android.content.DialogInterface d, int w) { doSendVideo(p, caption); }
                                    }).setNegativeButton("Cancel", null).show();
                        }
                    });
                } catch (final Exception e) {
                    app.ui.post(new Runnable() { public void run() { Toast.makeText(ConversationActivity.this, "Could not send the video: " + e.getMessage(), Toast.LENGTH_LONG).show(); } });
                }
            }
        }).start();
    }

    private void doSendVideo(VideoUtil.Prepared p, String caption) {
        WaClient c = App.instance.client;
        if (c == null || App.instance.state != WaClient.STATE_ONLINE) { Toast.makeText(this, "Lost the connection - not sent.", Toast.LENGTH_LONG).show(); return; }
        c.sendVideo(chat, p.file, p.mime, p.seconds, p.width, p.height, p.thumb, caption);
    }

    private void openVideo(final MessageStore.Msg m) {
        final App app = App.instance;
        final Media md = app.db().findMedia(m.id);
        if (md == null) { Toast.makeText(this, "No video data for this message.", Toast.LENGTH_SHORT).show(); return; }
        if (md.localPath != null && new File(md.localPath).exists()) {
            Intent i = new Intent(this, VideoPlayerActivity.class);
            i.putExtra("path", md.localPath);
            i.putExtra("mime", md.mime);
            startActivity(i);
            return;
        }
        WaClient c = app.client;
        if (c == null || app.state != WaClient.STATE_ONLINE) {
            Toast.makeText(this, "Not online yet - try again when the status says Online.", Toast.LENGTH_LONG).show();
            return;
        }
        if (!downloading.add(m.id)) return;
        Toast.makeText(this, "Downloading video...", Toast.LENGTH_SHORT).show();
        redraw();
        c.downloadMedia(m.id, new WaClient.Callback<String>() {
            public void done(final String path, final String error) {
                app.ui.post(new Runnable() {
                    public void run() {
                        downloading.remove(m.id); invalidateMedia(m.id);
                        if (path == null) { Toast.makeText(ConversationActivity.this, "Download failed: " + error, Toast.LENGTH_LONG).show(); refresh(); return; }
                        refresh();
                        Intent i = new Intent(ConversationActivity.this, VideoPlayerActivity.class);
                        i.putExtra("path", path);
                        i.putExtra("mime", md.mime);
                        startActivity(i);
                    }
                });
            }
        });
    }

    private static String sizeText(long bytes) {
        if (bytes <= 0) return "";
        if (bytes < 1024 * 1024) return Math.max(1, bytes / 1024) + " KB";
        return String.format("%.1f MB", bytes / 1048576.0);
    }

    private void pickPhoto() {
        App app = App.instance;
        if (app.client == null || app.state != WaClient.STATE_ONLINE) {
            Toast.makeText(this, "Not online yet - wait until the status says Online, then try again.", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        try {
            startActivityForResult(Intent.createChooser(i, "Choose a picture"), 7);
        } catch (RuntimeException e) {
            Toast.makeText(this, "No gallery app found on this phone.", Toast.LENGTH_LONG).show();
        }
    }

    /** Shrinks a picture and sends it (a thread does the work). */
    private void sendPhotoUri(final Uri uri, final String caption) {
        Toast.makeText(this, "Preparing picture...", Toast.LENGTH_SHORT).show();
        final App app = App.instance;
        new Thread(new Runnable() {
            public void run() {
                try {
                    File dir = new File(getFilesDir(), "media");
                    dir.mkdirs();
                    File out = new File(dir, "out-" + System.currentTimeMillis() + ".jpg");
                    ImageUtil.Prepared p = ImageUtil.prepare(ConversationActivity.this, uri, out);
                    WaClient c = app.client;
                    if (c == null) throw new java.io.IOException("not connected");
                    c.sendImage(chat, out, p.width, p.height, p.thumb, caption);
                } catch (final Exception e) {
                    app.ui.post(new Runnable() { public void run() { Toast.makeText(ConversationActivity.this, "Could not send the picture: " + e.getMessage(), Toast.LENGTH_LONG).show(); } });
                }
            }
        }).start();
    }

    /** Things shared to RevivedWA from other apps arrive here: text goes into the message box, files are sent after a question. */
    private void handleShare() {
        Intent in = getIntent();
        String text = in.getStringExtra("share_text");
        final java.util.ArrayList<String> paths = in.getStringArrayListExtra("share_paths");
        final java.util.ArrayList<String> mimes = in.getStringArrayListExtra("share_mimes");
        if (paths == null || paths.isEmpty()) {
            if (text != null) { in.removeExtra("share_text"); input.setText(text); input.setSelection(input.getText().length()); }
            return;
        }
        final String caption = text == null ? "" : text;
        in.removeExtra("share_paths"); in.removeExtra("share_mimes"); in.removeExtra("share_names"); in.removeExtra("share_text");
        new android.app.AlertDialog.Builder(this).setTitle("Send to " + App.instance.db().displayName(chat) + "?")
                .setMessage(paths.size() == 1 ? new File(paths.get(0)).getName() : paths.size() + " files")
                .setPositiveButton("Send", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        for (int i = 0; i < paths.size(); i++) {
                            File f = new File(paths.get(i));
                            String mime = mimes == null || i >= mimes.size() || mimes.get(i) == null ? "" : mimes.get(i);
                            String cap = i == 0 ? caption : "";
                            if (mime.startsWith("image/") && !mime.equals("image/gif")) sendPhotoUri(Uri.fromFile(f), cap);
                            else if (mime.startsWith("video/")) sendPickedVideo(Uri.fromFile(f));
                            else sendPickedDocument(f, null, false);
                        }
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if ((req == 8 || req == 9) && res == RESULT_OK) {
            if (data == null || data.getData() == null) { Toast.makeText(this, "The camera didn't return the video. Try choosing it from the gallery.", Toast.LENGTH_LONG).show(); return; }
            sendPickedVideo(data.getData());
            return;
        }
        if (req == 12 && res == RESULT_OK && data != null && data.getStringExtra("path") != null) { addStickerFile(new File(data.getStringExtra("path"))); return; }
        if (req == 10 && res == RESULT_OK && data != null && data.getStringExtra("path") != null) { sendPickedDocument(new File(data.getStringExtra("path")), null); return; }
        if (req == 11 && res == RESULT_OK && data != null && data.getData() != null) { sendPickedDocument(null, data.getData()); return; }
        if (req != 7 || res != RESULT_OK || data == null || data.getData() == null) return;
        final String caption = input.getText().toString().trim();
        input.setText("");
        sendPhotoUri(data.getData(), caption);
    }

    private final java.util.Set<String> thumbLoading = new java.util.HashSet<String>();

    /** The small preview comes from the embedded thumbnail at once; the sharper picture is decoded in the background. */
    private Bitmap bitmapFor(final String msgId, Media md) {
        Bitmap b = thumbs.get(msgId);
        if (b != null) return b;
        Bitmap low = ImageUtil.decodeBytes(md.thumb);
        if (low != null) { if (thumbs.size() > 14) thumbs.clear(); thumbs.put(msgId, low); }
        final String path = md.localPath;
        if (path != null && fileThere(path) && thumbLoading.add(msgId)) {
            new Thread(new Runnable() {
                public void run() {
                    final Bitmap full = ImageUtil.decodeFile(path, 240);
                    App.instance.ui.post(new Runnable() {
                        public void run() {
                            thumbLoading.remove(msgId);
                            if (full != null) { thumbs.put(msgId, full); redraw(); }
                        }
                    });
                }
            }, "thumb-decode").start();
        }
        return low;
    }

    private void showViewer(String path) {
        Intent i = new Intent(this, ImageViewerActivity.class);
        i.putExtra("path", path);
        startActivity(i);
    }

    private void openImage(final MessageStore.Msg m) {
        final App app = App.instance;
        Media md = app.db().findMedia(m.id);
        if (md == null) { Toast.makeText(this, "No picture data for this message.", Toast.LENGTH_SHORT).show(); return; }
        if (md.localPath != null && new File(md.localPath).exists()) {
            showViewer(md.localPath);
            return;
        }
        WaClient c = app.client;
        if (c == null || app.state != WaClient.STATE_ONLINE) {
            Toast.makeText(this, "Not online yet - try again when the status says Online.", Toast.LENGTH_LONG).show();
            return;
        }
        if (!downloading.add(m.id)) return;
        Toast.makeText(this, "Downloading picture...", Toast.LENGTH_SHORT).show();
        c.downloadImage(m.id, new WaClient.Callback<String>() {
            public void done(final String path, final String error) {
                app.ui.post(new Runnable() {
                    public void run() {
                        downloading.remove(m.id); invalidateMedia(m.id);
                        thumbs.remove(m.id);
                        if (path == null) {
                            Toast.makeText(ConversationActivity.this, "Download failed: " + error, Toast.LENGTH_LONG).show();
                            return;
                        }
                        refresh();
                        showViewer(path);
                    }
                });
            }
        });
    }

    /** Who wrote a group message: their saved/push name, else their number. */
    private String senderName(String senderJid) {
        String c = nameCache.get(senderJid);
        if (c != null) return c;
        com.revivedwa.wa.Jid j = com.revivedwa.wa.Jid.parse(senderJid);
        c = App.instance.db().displayName(j.withoutDevice().toString());
        nameCache.put(senderJid, c);
        return c;
    }

    private static int senderColor(String senderJid) {
        int h = com.revivedwa.wa.Jid.parse(senderJid).user.hashCode();
        float[] hsv = { Math.abs(h % 360), 0.45f, 1f };
        return Color.HSVToColor(hsv);
    }

    private String statusText(MessageStore.Msg m) {
        if (!m.fromMe) return "";
        switch (m.status) {
            case 0: { Integer pr = App.instance.progress.get(m.id); return pr != null ? "sending " + pr + "%" : "sending..."; }
            case 1:
            case 2:
            case 3: return "";   // shown as ticks
            default: return "FAILED: " + (m.error == null ? "unknown error" : m.error);
        }
    }

    /** The quoted part shown above a reply: author and the first lines of what was answered. */
    private View quoteView(final MessageStore.Msg m, float d, int pad) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        View bar = new View(this);
        bar.setBackgroundColor(Color.rgb(90, 190, 160));
        box.addView(bar, new LinearLayout.LayoutParams((int) (3 * d), ViewGroup.LayoutParams.FILL_PARENT));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(pad, 0, pad, 0);
        TextView who = new TextView(this);
        who.setTextSize(12);
        who.setTypeface(Typeface.DEFAULT_BOLD);
        who.setTextColor(Color.rgb(120, 220, 190));
        who.setText("me".equals(m.replySender) ? "You" : (m.replySender != null ? senderName(m.replySender) : ""));
        TextView what = new TextView(this);
        what.setTextSize(13);
        what.setTextColor(Ui.bubbleMeta());
        what.setMaxLines(2);
        what.setEllipsize(android.text.TextUtils.TruncateAt.END);
        Emoji.setText(what, m.replyText == null || m.replyText.length() == 0 ? "Message" : m.replyText);
        col.addView(who);
        col.addView(what);
        box.addView(col);
        box.setBackgroundColor(Color.argb(60, 0, 0, 0));
        box.setPadding(0, 0, 0, 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = pad / 2;
        box.setLayoutParams(lp);
        box.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { scrollToMessage(m.replyId); } });
        return box;
    }

    private void addProgress(String id, TextView tv, String prefix) {
        java.util.List<ProgressTarget> l = progressViews.get(id);
        if (l == null) { l = new ArrayList<ProgressTarget>(); progressViews.put(id, l); }
        ProgressTarget t = new ProgressTarget();
        t.tv = tv; t.prefix = prefix;
        l.add(t);
    }

    // ---- plain text rows are re-used while scrolling (less memory churn on weak phones)
    private static final class PlainHolder {
        LinearLayout row, bubble;
        TextView who, text, meta;
    }

    private final java.text.DateFormat timeFmt = DateFormat.getTimeInstance(DateFormat.SHORT);
    private final Date tmpDate = new Date();

    private String timeText(long ts) {
        tmpDate.setTime(ts * 1000);
        return timeFmt.format(tmpDate);
    }

    private static boolean isPlain(MessageStore.Msg m) {
        return ("text".equals(m.kind) || "deleted".equals(m.kind)) && m.replyId == null;
    }

    private View plainRow(final MessageStore.Msg m, View convert) {
        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (6 * d);
        PlainHolder h = convert != null && convert.getTag() instanceof PlainHolder ? (PlainHolder) convert.getTag() : null;
        if (h == null) {
            h = new PlainHolder();
            h.row = new LinearLayout(this);
            h.row.setOrientation(LinearLayout.VERTICAL);
            h.row.setPadding(pad, pad / 2, pad, pad / 2);
            h.bubble = new LinearLayout(this);
            h.bubble.setOrientation(LinearLayout.VERTICAL);
            h.who = new TextView(this);
            h.who.setTextSize(12);
            h.who.setTypeface(Typeface.DEFAULT_BOLD);
            h.text = new TextView(this);
            h.text.setTextSize(16);
            h.meta = new TextView(this);
            h.meta.setTextSize(11);
            h.meta.setGravity(Gravity.RIGHT);
            h.bubble.addView(h.who);
            h.bubble.addView(h.text);
            h.bubble.addView(h.meta);
            h.row.addView(h.bubble, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            h.row.setTag(h);
        }
        h.row.setGravity(m.fromMe ? Gravity.RIGHT : Gravity.LEFT);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) h.bubble.getLayoutParams();
        lp.gravity = m.fromMe ? Gravity.RIGHT : Gravity.LEFT;
        h.bubble.setBackgroundDrawable(Ui.bubble(this, m.fromMe ? Ui.bubbleOut() : Ui.bubbleIn(), m.fromMe));
        int tailPx = Ui.dp(this, 7);
        h.bubble.setPadding(pad * 2 + (m.fromMe ? 0 : tailPx), pad, pad * 2 + (m.fromMe ? tailPx : 0), pad);
        if (chat.endsWith("@g.us") && !m.fromMe && m.sender != null) {
            h.who.setVisibility(View.VISIBLE);
            h.who.setText(senderName(m.sender));
            h.who.setTextColor(senderColor(m.sender));
        } else h.who.setVisibility(View.GONE);
        if ("deleted".equals(m.kind)) {
            h.text.setText(m.fromMe ? "You deleted this message" : "This message was deleted");
            h.text.setTypeface(Typeface.DEFAULT, Typeface.ITALIC);
            h.text.setTextColor(Ui.bubbleMeta());
        } else {
            Emoji.setText(h.text, m.text == null ? "" : m.text);
            h.text.setTypeface(Typeface.DEFAULT, Typeface.NORMAL);
            h.text.setTextColor(Ui.bubbleText());
            Ui.linkify(h.text, h.bubble);
        }
        h.text.setMaxWidth((int) (contentWidth() * 0.8f));
        String time = timeText(m.ts);
        String st = statusText(m);
        h.meta.setText(st.length() > 0 ? time + "  " + st : time);
        if (m.fromMe && m.status == 0) addProgress(m.id, h.meta, time + "  sending ");
        h.meta.setTextColor(m.status < 0 ? Color.rgb(255, 140, 120) : Ui.bubbleMeta());
        if (m.fromMe && m.status >= 1 && m.status <= 3) {
            h.meta.setCompoundDrawablesWithIntrinsicBounds(null, null, Ui.ticks(this, m.status == 1 ? 1 : 2, m.status == 3 ? 0xFF4FC3F7 : Ui.bubbleMeta()), null);
            h.meta.setCompoundDrawablePadding(Ui.dp(this, 4));
        } else h.meta.setCompoundDrawables(null, null, null, null);
        h.bubble.setOnLongClickListener(new View.OnLongClickListener() { public boolean onLongClick(View v) { showMessageMenu(m); return true; } });
        return h.row;
    }

    private final class MsgAdapter extends BaseAdapter {
        public int getViewTypeCount() { return 2; }
        public int getItemViewType(int position) { return position < msgs.size() && isPlain(msgs.get(position)) ? 0 : 1; }
        public void notifyDataSetChanged() {
            progressViews.clear();
            playSeek = null; playInfo = null; playingId = null;
            super.notifyDataSetChanged();
        }
        public int getCount() { return msgs.size(); }
        public Object getItem(int i) { return msgs.get(i); }
        public long getItemId(int i) { return i; }

        public View getView(int i, View convert, ViewGroup parent) {
            View v = buildView(i, convert, parent);
            showReactionChip(v, msgs.get(i));
            return v;
        }

        private View buildView(int i, View convert, ViewGroup parent) {
            float d = getResources().getDisplayMetrics().density;
            int pad = (int) (6 * d);
            MessageStore.Msg m = msgs.get(i);
            if (isPlain(m)) return plainRow(m, convert);
            if ("notice".equals(m.kind)) {
                TextView note = new TextView(ConversationActivity.this);
                note.setText(m.text == null ? "" : m.text);
                note.setTextSize(12);
                note.setTypeface(Typeface.DEFAULT, Typeface.ITALIC);
                note.setTextColor(Ui.sub());
                note.setGravity(Gravity.CENTER);
                note.setPadding(pad * 2, pad, pad * 2, pad);
                return note;
            }
            LinearLayout row = new LinearLayout(ConversationActivity.this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(pad, pad / 2, pad, pad / 2);
            row.setGravity(m.fromMe ? Gravity.RIGHT : Gravity.LEFT);

            LinearLayout bubble = new LinearLayout(ConversationActivity.this);
            bubble.setOrientation(LinearLayout.VERTICAL);
            bubble.setBackgroundDrawable(Ui.bubble(ConversationActivity.this, m.fromMe ? Ui.bubbleOut() : Ui.bubbleIn(), m.fromMe));
            int tailPx = Ui.dp(ConversationActivity.this, 7);
            bubble.setPadding(pad * 2 + (m.fromMe ? 0 : tailPx), pad, pad * 2 + (m.fromMe ? tailPx : 0), pad);

            if (chat.endsWith("@g.us") && !m.fromMe && m.sender != null) {
                TextView who = new TextView(ConversationActivity.this);
                who.setText(senderName(m.sender));
                who.setTextSize(12);
                who.setTypeface(Typeface.DEFAULT_BOLD);
                who.setTextColor(senderColor(m.sender));
                bubble.addView(who);
            }

            final MessageStore.Msg fm = m;
            if (m.replyId != null) bubble.addView(quoteView(m, d, pad));
            bubble.setOnLongClickListener(new View.OnLongClickListener() { public boolean onLongClick(View v) { showMessageMenu(fm); return true; } });
            if ("audio".equals(m.kind)) {
                Media am = mediaOf(m.id);
                final boolean playing = VoicePlayer.isPlaying(m.id);
                int secs = am == null ? 0 : am.seconds;
                final int durMs = Math.max(playing ? VoicePlayer.durationMs() : 0, secs * 1000);
                LinearLayout arow = new LinearLayout(ConversationActivity.this);
                arow.setOrientation(LinearLayout.HORIZONTAL);
                arow.setGravity(Gravity.CENTER_VERTICAL);
                ImageView pb = new ImageView(ConversationActivity.this);
                pb.setBackgroundDrawable(Ui.circle(Ui.accent()));
                pb.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                int pp = Ui.dp(ConversationActivity.this, 9);
                pb.setPadding(pp, pp, pp, pp);
                pb.setImageBitmap(playing ? stopBitmap() : Ui.bitmap(ConversationActivity.this, "ic_play"));
                pb.setFocusable(false);
                pb.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { playAudio(fm); } });
                final TextView info = new TextView(ConversationActivity.this);
                final SeekBar sb = new SeekBar(ConversationActivity.this);
                Ui.styleSeek(sb);
                sb.setMax(Math.max(1, durMs));
                sb.setProgress(playing ? Math.min(VoicePlayer.positionMs(), Math.max(1, durMs)) : 0);
                sb.setEnabled(durMs > 0);
                sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                    public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                        if (fromUser) info.setText(mmss(progress) + " / " + mmss(Math.max(durMs, bar.getMax())));
                    }
                    public void onStartTrackingTouch(SeekBar bar) { seeking = true; }
                    public void onStopTrackingTouch(SeekBar bar) { seeking = false; seekAudio(fm, bar.getProgress()); }
                });
                String label = (am != null && am.ptt ? "Voice message" : "Audio") + (secs > 0 ? "  " + mmss(secs * 1000L) : "");
                if (playing) {
                    String st = VoicePlayer.status();
                    label = "Playing".equals(st) || st.length() == 0 ? mmss(VoicePlayer.positionMs()) + " / " + mmss(durMs) : st;
                    playSeek = sb; playInfo = info; playingId = m.id; playDurMs = durMs;
                } else if (am != null && !m.fromMe && !fileThere(am.localPath)) {
                    label += downloading.contains(m.id) ? "\nDownloading..." : "\nTap Play to download";
                }
                info.setText(label);
                info.setTextColor(Ui.bubbleMeta());
                info.setTextSize(13);
                arow.addView(pb, new LinearLayout.LayoutParams(Ui.dp(ConversationActivity.this, 40), Ui.dp(ConversationActivity.this, 40)));
                arow.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                bubble.addView(arow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                bubble.addView(info);
            } else if ("video".equals(m.kind)) {
                Media vmd = mediaOf(m.id);
                if (vmd != null) {
                    android.widget.FrameLayout fl = new android.widget.FrameLayout(ConversationActivity.this);
                    ImageView vi = new ImageView(ConversationActivity.this);
                    Bitmap vb = thumbs.get(m.id);
                    if (vb == null) { vb = ImageUtil.decodeBytes(vmd.thumb); if (vb != null) { if (thumbs.size() > 40) thumbs.clear(); thumbs.put(m.id, vb); } }
                    int boxW = (int) (200 * d);
                    float ratio = vmd.width > 0 && vmd.height > 0 ? (float) vmd.height / vmd.width : 0.6f;
                    ratio = Math.max(0.4f, Math.min(ratio, 1.6f));
                    vi.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    if (vb != null) vi.setImageBitmap(vb); else vi.setBackgroundColor(Color.DKGRAY);
                    fl.addView(vi, new android.widget.FrameLayout.LayoutParams(boxW, (int) (boxW * ratio)));
                    boolean haveV = vmd.localPath != null && fileThere(vmd.localPath);
                    Integer pr = App.instance.progress.get(m.id);
                    if (pr == null && !downloading.contains(m.id) && (haveV || m.fromMe)) {
                        ImageView play = Ui.icon(ConversationActivity.this, "ic_video_play", 52, 0);
                        fl.addView(play, new android.widget.FrameLayout.LayoutParams(Ui.dp(ConversationActivity.this, 52), Ui.dp(ConversationActivity.this, 52), Gravity.CENTER));
                    } else {
                        TextView ov = new TextView(ConversationActivity.this);
                        ov.setText(pr != null ? pr + "%" : downloading.contains(m.id) ? "..." : "DOWNLOAD");
                        addProgress(m.id, ov, "");
                        ov.setTextColor(Color.WHITE);
                        ov.setTextSize(15);
                        ov.setTypeface(Typeface.DEFAULT_BOLD);
                        ov.setBackgroundDrawable(Ui.rounded(Color.argb(150, 0, 0, 0), Ui.dp(ConversationActivity.this, 8)));
                        ov.setPadding(pad * 2, pad, pad * 2, pad);
                        fl.addView(ov, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
                    }
                    fl.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { openVideo(fm); } });
                    bubble.addView(fl);
                    TextView vinfo = new TextView(ConversationActivity.this);
                    vinfo.setText("Video  " + (vmd.seconds > 0 ? mmss(vmd.seconds * 1000L) : "") + (vmd.length > 0 ? "  " + sizeText(vmd.length) : ""));
                    vinfo.setTextSize(12);
                    vinfo.setTextColor(Ui.bubbleMeta());
                    bubble.addView(vinfo);
                }
            } else if ("sticker".equals(m.kind)) {
                final Media smd = mediaOf(m.id);
                bubble.setBackgroundDrawable(null);
                bubble.setPadding(0, 0, 0, 0);
                int box = (int) (150 * d);
                boolean haveS = smd != null && smd.localPath != null && fileThere(smd.localPath);
                boolean notImage = smd != null && smd.mime != null && !smd.mime.startsWith("image/");
                boolean dlFailed = !haveS && smd != null && stickerFailed.contains(m.id);
                if (notImage || dlFailed || (haveS && stickerFailed.contains(smd.localPath))) {
                    TextView t = new TextView(ConversationActivity.this);
                    String why;
                    if (notImage) why = "Animated sticker\n(this kind can't be shown)";
                    else if (dlFailed) why = "Sticker download failed\n" + stickerWhy.get(m.id) + "\n(tap to try again)";
                    else why = "Sticker can't be shown\n" + StickerUtil.error(smd.localPath);
                    t.setText(why);
                    t.setTextSize(12);
                    t.setPadding(pad * 2, pad, pad * 2, pad);
                    t.setTextColor(Ui.bubbleMeta());
                    t.setGravity(Gravity.CENTER);
                    t.setBackgroundDrawable(Ui.rounded(Ui.bubbleIn(), Ui.dp(ConversationActivity.this, 12)));
                    t.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            if (stickerFailed.remove(fm.id)) { stickerWhy.remove(fm.id); redraw(); }
                        }
                    });
                    t.setOnLongClickListener(new View.OnLongClickListener() { public boolean onLongClick(View v) { showMessageMenu(fm); return true; } });
                    bubble.addView(t, new LinearLayout.LayoutParams(box, ViewGroup.LayoutParams.WRAP_CONTENT));
                } else {
                    android.widget.FrameLayout sf = new android.widget.FrameLayout(ConversationActivity.this);
                    final ImageView si = new ImageView(ConversationActivity.this);
                    si.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    boolean animated = haveS && StickerUtil.isAnimated(smd.localPath);
                    final String spath = haveS ? smd.localPath : null;
                    if (haveS) {
                        android.graphics.drawable.AnimationDrawable ad = spath.equals(playingSticker) ? StickerUtil.cachedAnimation(spath) : null;
                        Bitmap sb = StickerUtil.cached(spath);
                        if (ad != null) { si.setImageDrawable(ad); ad.setVisible(true, true); final android.graphics.drawable.AnimationDrawable adf = ad; si.post(new Runnable() { public void run() { adf.start(); } }); }
                        else if (sb != null) si.setImageBitmap(sb);
                        else loadStickerBitmap(spath);
                    } else if (smd != null) {
                        autoDownloadSticker(fm);
                    }
                    if (si.getDrawable() == null) si.setBackgroundColor(Color.argb(60, 255, 255, 255));
                    sf.addView(si, new android.widget.FrameLayout.LayoutParams(box, box));
                    if (animated && !spath.equals(playingSticker)) {
                        ImageView badge = Ui.icon(ConversationActivity.this, "ic_video_play", 30, 0);
                        sf.addView(badge, new android.widget.FrameLayout.LayoutParams(Ui.dp(ConversationActivity.this, 30), Ui.dp(ConversationActivity.this, 30), Gravity.RIGHT | Gravity.BOTTOM));
                    }
                    bubble.addView(sf, new LinearLayout.LayoutParams(box, box));
                    si.setOnLongClickListener(new View.OnLongClickListener() { public boolean onLongClick(View v) { showMessageMenu(fm); return true; } });
                    final boolean anim = animated;
                    si.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) { if (anim && spath != null) playSticker(spath, si); else showMessageMenu(fm); }
                    });
                }
            } else if ("document".equals(m.kind)) {
                Media dmd = mediaOf(m.id);
                if (dmd != null) {
                    boolean haveD = dmd.localPath != null && fileThere(dmd.localPath);
                    String fn = dmd.fileName == null ? "File" : dmd.fileName;
                    String lower = fn.toLowerCase();
                    String tag = lower.endsWith(".pdf") ? "PDF" : lower.endsWith(".apk") ? "APK" : (lower.lastIndexOf('.') > 0 ? lower.substring(lower.lastIndexOf('.') + 1).toUpperCase() : "FILE");
                    if (tag.length() > 5) tag = "FILE";
                    LinearLayout drow = new LinearLayout(ConversationActivity.this);
                    drow.setOrientation(LinearLayout.HORIZONTAL);
                    drow.setGravity(Gravity.CENTER_VERTICAL);
                    TextView badge = new TextView(ConversationActivity.this);
                    badge.setText(tag);
                    badge.setTextColor(Color.WHITE);
                    badge.setTextSize(13);
                    badge.setTypeface(Typeface.DEFAULT_BOLD);
                    badge.setGravity(Gravity.CENTER);
                    badge.setBackgroundColor(Color.argb(160, 120, 60, 60));
                    badge.setPadding(pad, pad * 2, pad, pad * 2);
                    drow.addView(badge, new LinearLayout.LayoutParams((int) (52 * d), ViewGroup.LayoutParams.WRAP_CONTENT));
                    TextView dinfo = new TextView(ConversationActivity.this);
                    Integer dpr = App.instance.progress.get(m.id);
                    String sub = sizeText(dmd.length) + (dmd.pageCount > 0 ? "  " + dmd.pageCount + " pages" : "");
                    String act = dpr != null ? dpr + "%" : downloading.contains(m.id) ? "Downloading..." : haveD ? "Tap to open" : m.fromMe ? "" : "Tap to download";
                    dinfo.setText(fn + "\n" + sub + (act.length() > 0 ? "\n" + act : ""));
                    addProgress(m.id, dinfo, fn + "\n" + sub + "\n");
                    dinfo.setTextColor(Ui.bubbleText());
                    dinfo.setTextSize(14);
                    dinfo.setMaxWidth((int) (contentWidth() * 0.55f));
                    dinfo.setPadding(pad, 0, pad, 0);
                    drow.addView(dinfo);
                    drow.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { openDocument(fm); } });
                    drow.setOnLongClickListener(new View.OnLongClickListener() { public boolean onLongClick(View v) { showMessageMenu(fm); return true; } });
                    bubble.addView(drow);
                }
            } else if ("image".equals(m.kind)) {
                Media md = mediaOf(m.id);
                if (md != null) {
                    ImageView iv = new ImageView(ConversationActivity.this);
                    Bitmap b = bitmapFor(m.id, md);
                    boolean have = md.localPath != null && fileThere(md.localPath);
                    int boxW = (int) (200 * d);
                    float ratio = md.width > 0 && md.height > 0 ? (float) md.height / md.width : 0.75f;
                    ratio = Math.max(0.4f, Math.min(ratio, 1.6f));
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    if (b != null) iv.setImageBitmap(b);
                    else iv.setBackgroundColor(Color.DKGRAY);
                    bubble.addView(iv, new LinearLayout.LayoutParams(boxW, (int) (boxW * ratio)));
                    iv.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { openImage(fm); } });
                    if (!have && !m.fromMe) {
                        TextView hint = new TextView(ConversationActivity.this);
                        hint.setText("Tap to download" + (md.length > 0 ? " (" + Math.max(1, md.length / 1024) + " KB)" : ""));
                        hint.setTextSize(12);
                        hint.setTextColor(Ui.bubbleMeta());
                        bubble.addView(hint);
                    }
                }
            }
            TextView text = new TextView(ConversationActivity.this);
            if ("deleted".equals(m.kind)) {
                text.setText(m.fromMe ? "You deleted this message" : "This message was deleted");
                text.setTypeface(Typeface.DEFAULT, Typeface.ITALIC);
                text.setTextColor(Ui.bubbleMeta());
            } else {
                Emoji.setText(text, m.text == null ? "" : m.text);
                text.setTextColor(Ui.bubbleText());
                Ui.linkify(text, bubble);
            }
            text.setTextSize(16);
            if (!(("image".equals(m.kind) || "audio".equals(m.kind) || "video".equals(m.kind) || "document".equals(m.kind) || "sticker".equals(m.kind)) && (m.text == null || m.text.length() == 0))) bubble.addView(text);

            TextView meta = new TextView(ConversationActivity.this);
            String time = timeText(m.ts);
            String st = statusText(m);
            meta.setText(st.length() > 0 ? time + "  " + st : time);
            if (m.fromMe && m.status == 0) addProgress(m.id, meta, time + "  sending ");
            meta.setTextSize(11);
            meta.setTextColor(m.status < 0 ? Color.rgb(255, 140, 120) : Ui.bubbleMeta());
            meta.setGravity(Gravity.RIGHT);
            if (m.fromMe && m.status >= 1 && m.status <= 3) {
                meta.setCompoundDrawablesWithIntrinsicBounds(null, null, Ui.ticks(ConversationActivity.this, m.status == 1 ? 1 : 2, m.status == 3 ? 0xFF4FC3F7 : Ui.bubbleMeta()), null);
                meta.setCompoundDrawablePadding(Ui.dp(ConversationActivity.this, 4));
            }
            bubble.addView(meta);

            int maxW = (int) (contentWidth() * 0.8f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = m.fromMe ? Gravity.RIGHT : Gravity.LEFT;
            if ("audio".equals(m.kind)) lp.width = Math.min(maxW, (int) (300 * d));   // room for the whole seek bar
            row.addView(bubble, lp);
            text.setMaxWidth(maxW);
            return row;
        }
    }
}
