package com.revivedwa.app;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import com.revivedwa.wa.Config;
import com.revivedwa.wa.DeviceStore;
import com.revivedwa.wa.Log;
import com.revivedwa.wa.Media;
import com.revivedwa.wa.MessageStore;
import com.revivedwa.wa.Messenger;
import com.revivedwa.wa.WaClient;
import java.io.File;
import java.util.List;

/** Process-wide state: settings, device keys, database and the running client (survives Activity changes). */
public class App extends Application {
    public static App instance;

    public final Handler ui = new Handler(Looper.getMainLooper());
    public Config config = new Config();
    public DeviceStore store;
    public WaClient client;
    private Db db;

    public volatile int state = WaClient.STATE_IDLE;
    public volatile String stateText = "Not linked yet. Tap 'Link device' to show a QR code.";
    public volatile List<String> codes;
    public volatile long codesTime;
    // "link with phone number"
    public volatile boolean codeMode;
    public volatile String pairCode, pairProblem;
    public volatile long pairCodeTime;

    /** Starts a fresh connection and asks WhatsApp for a pairing code for this number. */
    public void requestPairCode(String phone) {
        pairCode = null;
        pairProblem = null;
        codeMode = true;
        startClient();
        client.requestPairCode(phone, new WaClient.CodeListener() {
            public void onCode(String c) { pairCode = c; pairCodeTime = System.currentTimeMillis(); notifyObserver(); }
            public void onProblem(String t) { pairProblem = t; pairCode = null; notifyObserver(); }
        });
    }
    /** Link screen / status observer. */
    public volatile Runnable observer;
    /** Chat list / conversation observer (messages or statuses changed). */
    public volatile Runnable dataObserver;
    /** Foreground service: refreshes its notification text. */
    public volatile Runnable serviceWatcher;
    /** Chat that is on screen right now (no notification for it). */
    public volatile String visibleChat;

    private int notifCounter = 100;
    /** Attachment transfer progress by message id (0..100). */
    public final java.util.Map<String, Integer> progress = new java.util.concurrent.ConcurrentHashMap<String, Integer>();

    public void onCreate() {
        super.onCreate();
        instance = this;
        // newer Android: keep sharing files by path (we target API 24)
        if (android.os.Build.VERSION.SDK_INT >= 24)
            android.os.StrictMode.setVmPolicy(new android.os.StrictMode.VmPolicy.Builder().build());
        CrashReport.install(this);
        Log.setSink(new Log.Sink() {
            public void write(String level, String tag, String msg) {
                int p = level.equals("E") ? android.util.Log.ERROR : level.equals("W") ? android.util.Log.WARN
                        : level.equals("D") ? android.util.Log.DEBUG : android.util.Log.INFO;
                android.util.Log.println(p, "RevivedWA", tag + ": " + msg);
            }
        });
        loadConfig();
        Log.i("app", "RevivedWA v" + versionName() + " starting, WhatsApp version " + config.versionString());
    }

    /** Folder on the SD card for this app (Context.getExternalFilesDir needs Android 2.2, so older phones build the same path by hand). */
    public File extFiles(String type) {
        if (android.os.Build.VERSION.SDK_INT >= 8) return ExtApi8.dir(this, type);
        File d = new File(android.os.Environment.getExternalStorageDirectory(), "Android/data/" + getPackageName() + "/files/" + type);
        d.mkdirs();
        return d;
    }

    public String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return "?"; }
    }

    /** Videos live on the SD card when possible (so other players can open them); otherwise in private storage. */
    public File videoDir() {
        try {
            if (android.os.Environment.MEDIA_MOUNTED.equals(android.os.Environment.getExternalStorageState())) {
                File d = extFiles("Movies");
                if (d != null) { d.mkdirs(); if (d.isDirectory()) return d; }
            }
        } catch (RuntimeException ignored) { }
        File d = new File(getFilesDir(), "video");
        d.mkdirs();
        return d;
    }

    /** Received documents live on the SD card when possible, so a PDF viewer or the package installer can read them. */
    public File docDir() {
        try {
            if (android.os.Environment.MEDIA_MOUNTED.equals(android.os.Environment.getExternalStorageState())) {
                File d = extFiles("Documents");
                if (d != null) { d.mkdirs(); if (d.isDirectory()) return d; }
            }
        } catch (RuntimeException ignored) { }
        File d = new File(getFilesDir(), "docs");
        d.mkdirs();
        if (android.os.Build.VERSION.SDK_INT >= 9) { try { FileApi9.openUp(d); } catch (RuntimeException ignored) { } }
        return d;
    }

    /** Received stickers (SD card when available). */
    public File stickerDir() {
        File d = null;
        try {
            if (android.os.Environment.MEDIA_MOUNTED.equals(android.os.Environment.getExternalStorageState())) d = extFiles("Stickers");
        } catch (RuntimeException ignored) { }
        if (d == null) d = new File(getFilesDir(), "stickers");
        d.mkdirs();
        return d;
    }

    /** The stickers the person kept ("My stickers"). */
    public File savedStickerDir() {
        File d = new File(stickerDir(), "saved");
        d.mkdirs();
        return d;
    }

    public File storeFile() { return new File(getFilesDir(), "device.bin"); }

    public void loadConfig() {
        SharedPreferences p = getSharedPreferences("gwa", MODE_PRIVATE);
        config.proxy = p.getString("proxy", "");
        config.preferredMode = p.getInt("mode", -1);
        config.showServiceNotice = p.getBoolean("show_service_notice", false);
        String v = p.getString("version", "");
        config.version = Config.DEFAULT_VERSION.clone();
        if (v.length() > 0) {
            String[] sp = v.split("\\.");
            if (sp.length == 3) {
                try {
                    config.version = new int[] { Integer.parseInt(sp[0].trim()), Integer.parseInt(sp[1].trim()), Integer.parseInt(sp[2].trim()) };
                } catch (NumberFormatException ignored) { }
            }
        }
    }

    public void saveConfig() {
        SharedPreferences.Editor e = getSharedPreferences("gwa", MODE_PRIVATE).edit();
        e.putString("proxy", config.proxy);
        e.putInt("mode", config.preferredMode);
        e.putBoolean("show_service_notice", config.showServiceNotice);
        e.putString("version", config.versionString());
        e.commit();
    }

    public boolean wantConnected() { return getSharedPreferences("gwa", MODE_PRIVATE).getBoolean("want_connected", false); }

    public void setWantConnected(boolean v) {
        getSharedPreferences("gwa", MODE_PRIVATE).edit().putBoolean("want_connected", v).commit();
    }

    /** Loads the stored device or creates one. Slow on first run (key generation), so call off the UI thread. */
    public synchronized DeviceStore ensureStore() {
        if (store != null) return store;
        try {
            if (storeFile().exists()) store = DeviceStore.load(storeFile());
        } catch (Exception e) {
            Log.e("app", "could not read device data, creating new", e);
        }
        if (store == null) {
            store = DeviceStore.generate();
            saveStore();
        }
        return store;
    }

    public synchronized void saveStore() {
        try { store.save(storeFile()); } catch (Exception e) { Log.e("app", "could not save device data", e); }
    }

    public synchronized Db db() {
        if (db == null) db = new Db(this, ensureStore());
        return db;
    }

    public synchronized void unlink() {
        stopClient();
        setWantConnected(false);
        try { if (db != null) { db.wipe(); db.close(); } } catch (Exception ignored) { }
        db = null;
        deleteDatabase("gwa.db");
        storeFile().delete();
        store = null;
        codes = null;
        setState(WaClient.STATE_IDLE, "Not linked yet. Tap 'Link device' to show a QR code.");
    }

    public void setState(int s, String text) {
        state = s;
        stateText = text;
        notifyObserver();
    }

    public void notifyObserver() {
        final Runnable o = observer;
        if (o != null) ui.post(o);
        final Runnable sw = serviceWatcher;
        if (sw != null) ui.post(sw);
        notifyData();
    }

    private boolean dataPending;
    private final Runnable dataFlush = new Runnable() {
        public void run() {
            synchronized (App.this) { dataPending = false; }
            Runnable o = dataObserver;
            if (o != null) o.run();
        }
    };

    /** Something changed in the messages. Bursts of changes are merged so the screen redraws a few times a second at most. */
    public void notifyData() {
        synchronized (this) { if (dataPending) return; dataPending = true; }
        ui.postDelayed(dataFlush, 150);
    }

    /** Light-weight observer for transfer progress (only updates the percentage text). */
    public volatile Runnable progressObserver;
    private long lastProgressPost;

    public boolean isClientRunning() { return client != null && client.isRunning(); }

    public synchronized void startClient() {
        stopClient();
        final DeviceStore st = ensureStore();
        final MessageStore ms = db();
        codes = null;
        client = new WaClient(st, config, new WaClient.Listener() {
            public void onState(int s, String text) {
                if (s == WaClient.STATE_STOPPED && state == WaClient.STATE_IDLE) return;
                setState(s, text);
                if (s == WaClient.STATE_ONLINE || s == WaClient.STATE_ERROR) { saveConfig(); }
            }
            public void onQrCodes(List<String> c) { codesTime = System.currentTimeMillis(); codes = c; notifyObserver(); }
            public void onPersist(DeviceStore s) { saveStore(); }
        }, ms, new Messenger.Events() {
            public void onMessage(final MessageStore.Msg m, final boolean incoming) {
                final boolean justSent = !incoming && m.fromMe && m.status == 0;
                ui.post(new Runnable() {
                    public void run() {
                        notifyData();
                        String vc = visibleChat;
                        boolean sameChat = vc != null && (vc.equals(m.chat) || m.chat.equals(db().aliasOf(vc)) || vc.equals(db().aliasOf(m.chat)));
                        boolean fresh = System.currentTimeMillis() - m.ts * 1000L < 7 * 24 * 3600 * 1000L;
                        if (sameChat && fresh && incoming) play("snd_recv");
                        if (sameChat && justSent) play("snd_send");
                        if (incoming && !sameChat && fresh) notifyIncoming(m);
                    }
                });
            }
            public void onStatus(String id, int status) { notifyData(); }
            public void onProgress(String id, int percent) {
                if (percent < 0) { progress.remove(id); notifyData(); return; }
                progress.put(id, Integer.valueOf(percent));
                long now = android.os.SystemClock.uptimeMillis();
                if (now - lastProgressPost >= 400) {
                    lastProgressPost = now;
                    Runnable po = progressObserver;
                    if (po != null) ui.post(po);
                }
            }
        });
        client.setMediaDir(new File(getFilesDir(), "media"));
        client.setVideoDir(videoDir());
        client.setDocDir(docDir());
        client.setStickerDir(stickerDir());
        client.start();
    }

    public synchronized void stopClient() {
        if (client != null) { client.stop(); client = null; }
    }

    // ------------------------------------------------------------------ notifications

    /** Players still sounding. Holding them stops Android collecting them halfway through. */
    private final java.util.Set<android.media.MediaPlayer> playing = new java.util.HashSet<android.media.MediaPlayer>();
    private final android.media.AudioManager.OnAudioFocusChangeListener focus =
            new android.media.AudioManager.OnAudioFocusChangeListener() {
                public void onAudioFocusChange(int change) { }   // short sound: always let it finish
            };

    private synchronized void play(String sound) {
        if (!getSharedPreferences("sounds", 0).getBoolean("on", true)) return;
        try {
            android.media.MediaPlayer p = android.media.MediaPlayer.create(this, getResources().getIdentifier(sound, "raw", getPackageName()));
            if (p == null) return;
            // ask other audio to get quieter while ours plays
            ((android.media.AudioManager) getSystemService(AUDIO_SERVICE)).requestAudioFocus(focus,
                    android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
            p.setOnCompletionListener(new android.media.MediaPlayer.OnCompletionListener() {
                public void onCompletion(android.media.MediaPlayer mp) { finished(mp); }
            });
            p.setOnErrorListener(new android.media.MediaPlayer.OnErrorListener() {
                public boolean onError(android.media.MediaPlayer mp, int what, int extra) { finished(mp); return true; }
            });
            playing.add(p);
            p.start();
        } catch (RuntimeException e) { Log.w("app", "no sound: " + e.getMessage()); }
    }

    private synchronized void finished(android.media.MediaPlayer p) {
        playing.remove(p);
        p.release();
        if (playing.isEmpty()) ((android.media.AudioManager) getSystemService(AUDIO_SERVICE)).abandonAudioFocus(focus);
    }

    @SuppressWarnings("deprecation")
    private void notifyIncoming(MessageStore.Msg m) {
        try {
            String name = db().displayName(m.chat);
            Intent i = new Intent(this, ConversationActivity.class);
            i.putExtra("chat", m.chat);
            i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, Math.abs(m.chat.hashCode()), i, PendingIntent.FLAG_UPDATE_CURRENT);
            String shown = "video".equals(m.kind) ? "[Video]" : "audio".equals(m.kind) ? "[Voice message]" : "document".equals(m.kind) ? "[Document]"
                    : "sticker".equals(m.kind) ? "[Sticker]" : (m.text == null || m.text.length() == 0) ? ("image".equals(m.kind) ? "[Photo]" : "") : m.text;
            if (m.chat.endsWith("@g.us") && m.sender != null) {
                com.revivedwa.wa.Jid sj = com.revivedwa.wa.Jid.parse(m.sender);
                shown = db().displayName(sj.withoutDevice().toString()) + ": " + shown;
            }
            Notification n = new Notification(this.getResources().getIdentifier("icon", "drawable", this.getPackageName()), name + ": " + shown, System.currentTimeMillis());
            Notifs.setInfo(n, this, name, shown, pi);
            n.flags |= Notification.FLAG_AUTO_CANCEL | Notification.FLAG_ONLY_ALERT_ONCE;
            n.defaults |= Notification.DEFAULT_SOUND | Notification.DEFAULT_VIBRATE | Notification.DEFAULT_LIGHTS;
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).notify(Math.abs(m.chat.hashCode()), n);
        } catch (RuntimeException e) {
            Log.e("app", "notification failed", e);
        }
    }

    public void clearNotification(String chat) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        nm.cancel(Math.abs(chat.hashCode()));
        String alias = db().aliasOf(chat);
        if (alias != null) nm.cancel(Math.abs(alias.hashCode()));
    }
}
