package com.revivedwa.wa;

import com.revivedwa.crypto.Curve25519;
import com.revivedwa.crypto.Hash;
import com.revivedwa.net.Connector;
import com.revivedwa.net.Explain;
import com.revivedwa.proto.Pb;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Companion-device client (stage 1): connects, runs the Noise handshake, publishes pairing QR codes,
 * completes pairing when the main phone scans one, then reconnects as the linked device.
 */
public final class WaClient implements Runnable, Messenger.Link {
    private static final String TAG = "wa";

    public static final int STATE_IDLE = 0, STATE_CONNECTING = 1, STATE_HANDSHAKE = 2, STATE_WAIT_SCAN = 3,
            STATE_PAIRING = 4, STATE_RECONNECT = 5, STATE_ONLINE = 6, STATE_ERROR = 7, STATE_STOPPED = 8;

    public interface Listener {
        void onState(int state, String text);
        void onQrCodes(List<String> codes);
        /** Called on the client thread whenever the store changed and must be written to disk. */
        void onPersist(DeviceStore store);
    }

    private final DeviceStore store;
    private final Config cfg;
    private final Listener listener;
    private volatile boolean stopped;
    private volatile Handshake.Session session;
    private Thread thread;
    private Thread keepAlive;
    private volatile boolean reconnectAsLogin;
    private volatile boolean pairConfirmed;
    private volatile boolean everOnline;

    // stage 2
    private final MessageStore ms;
    private final Messenger.Events events;
    private Messenger messenger;
    private ExecutorService worker;
    private ExecutorService mediaWorker;
    private final Map<String, Waiter> waiters = new ConcurrentHashMap<String, Waiter>();

    private static final class Waiter {
        Node result;
        boolean closed;
    }

    public interface Callback<T> { void done(T result, String error); }

    /** Answers for "link with phone number": the 8-character code to type on the main phone, or what went wrong. */
    public interface CodeListener { void onCode(String code); void onProblem(String text); }

    private volatile CodeListener codeListener;
    private volatile String codePhone;
    private volatile boolean pairDeviceSeen;
    private volatile String linkCode, linkPhone;
    private volatile byte[] linkEphPriv, linkRef;

    /** Asks WhatsApp for a pairing code for the main phone's number (digits with country code). */
    public void requestPairCode(String phone, CodeListener l) {
        codeListener = l;
        codePhone = phone;
        if (pairDeviceSeen && !store.isPaired()) startCodePairing();
    }

    private void codeProblem(String text) {
        Log.w(TAG, "code pairing: " + text);
        CodeListener l = codeListener;
        if (l != null) l.onProblem(text);
    }

    private boolean codeInFlight;

    private void startCodePairing() {
        final String phone = codePhone;
        if (phone == null) return;
        synchronized (this) {
            if (codeInFlight || linkCode != null) return;
            codeInFlight = true;
        }
        new Thread(new Runnable() {
            public void run() {
                try {
                    state(STATE_WAIT_SCAN, "Asking WhatsApp for your code...");
                    byte[] ePriv = Curve25519.clamp(Hash.random(32));
                    byte[] ePub = Curve25519.publicKey(ePriv);
                    String code = PairCode.encode(Hash.random(5));
                    byte[] wrapped = PairCode.wrapEphemeral(code, Hash.random(32), Hash.random(16), ePub);
                    String[] displays = { "Chrome (RevivedWA)", "Chrome (Linux)" };
                    Node resp = null;
                    for (int di = 0; di < displays.length; di++) {
                        Node hello = new Node("iq").attr("to", Jid.SERVER).attr("type", "set").attr("xmlns", "md")
                                .child(new Node("link_code_companion_reg")
                                        .attr("jid", new Jid(phone, Jid.DEFAULT_SERVER, 0, 0))
                                        .attr("stage", "companion_hello")
                                        .attr("should_show_push_notification", "true")
                                        .child(new Node("link_code_pairing_wrapped_companion_ephemeral_pub").content(wrapped))
                                        .child(new Node("companion_server_auth_key_pub").content(store.noisePub))
                                        .child(new Node("companion_platform_id").content("1"))
                                        .child(new Node("companion_platform_display").content(displays[di]))
                                        .child(new Node("link_code_pairing_nonce").content(new byte[] { 0 })));
                        resp = request(hello, 30000);
                        Node er = resp.child("error");
                        if (!"error".equals(resp.str("type")) || er == null || !"400".equals(er.str("code")) || di == displays.length - 1) break;
                        Log.i(TAG, "display name " + displays[di] + " was refused, trying " + displays[di + 1]);
                    }
                    Node reg = resp.child("link_code_companion_reg");
                    Node ref = reg == null ? null : reg.child("link_code_pairing_ref");
                    if ("error".equals(resp.str("type")) || ref == null || ref.bytes() == null) {
                        Node err = resp.child("error");
                        String c = err == null ? "" : err.str("code");
                        codeProblem("WhatsApp did not accept that number" + (c == null || c.length() == 0 ? "." : " (error " + c + ").")
                                + " Use the full international number without + or leading 0, and make sure it has WhatsApp.");
                        return;
                    }
                    linkEphPriv = ePriv;
                    linkRef = ref.bytes();
                    linkPhone = phone;
                    linkCode = code;
                    CodeListener l = codeListener;
                    if (l != null) l.onCode(code.substring(0, 4) + "-" + code.substring(4));
                    state(STATE_WAIT_SCAN, "Type the code into WhatsApp on your main phone.");
                } catch (IOException e) {
                    if (!stopped) codeProblem("Could not get a code: " + e.getMessage());
                } catch (RuntimeException e) {
                    Log.e(TAG, "code pairing failed", e);
                    codeProblem("Could not get a code: " + e);
                } finally {
                    synchronized (WaClient.this) { codeInFlight = false; }
                }
            }
        }, "wa-paircode").start();
    }

    /** The main phone accepted the code: finish the key exchange (slow key derivation, so not on the read thread). */
    private void handleCodeNotification(final Node n) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    Node reg = n.child("link_code_companion_reg");
                    if ("refresh_code".equals(reg.str("stage"))) { codeProblem("That code expired. Get a new one."); return; }
                    String code = linkCode;
                    byte[] ephPriv = linkEphPriv, myRef = linkRef;
                    if (code == null || ephPriv == null || myRef == null) { Log.w(TAG, "code notification without a pending code"); return; }
                    Node refN = reg.child("link_code_pairing_ref");
                    if (refN == null || !Hash.equal(refN.bytes(), myRef)) { Log.w(TAG, "code notification for another pairing"); return; }
                    Node wp = reg.child("link_code_pairing_wrapped_primary_ephemeral_pub");
                    Node pid = reg.child("primary_identity_pub");
                    if (wp == null || wp.bytes() == null || wp.bytes().length < 80 || pid == null || pid.bytes() == null) {
                        codeProblem("WhatsApp sent an unexpected reply while linking.");
                        return;
                    }
                    state(STATE_PAIRING, "Code accepted. Finishing the link...");
                    byte[] primaryPub = PairCode.unwrapPrimary(code, wp.bytes());
                    PairCode.Finish f = PairCode.finish(ephPriv, primaryPub, store.identityPriv, store.identityPub, pid.bytes(),
                            Hash.random(32), Hash.random(32), Hash.random(12));
                    store.advSecret = f.advSecret;
                    Node fin = new Node("iq").attr("to", Jid.SERVER).attr("type", "set").attr("xmlns", "md")
                            .child(new Node("link_code_companion_reg")
                                    .attr("jid", new Jid(linkPhone, Jid.DEFAULT_SERVER, 0, 0))
                                    .attr("stage", "companion_finish")
                                    .child(new Node("link_code_pairing_wrapped_key_bundle").content(f.wrappedKeyBundle))
                                    .child(new Node("companion_identity_public").content(store.identityPub))
                                    .child(new Node("link_code_pairing_ref").content(myRef)));
                    Node r = request(fin, 30000);
                    if ("error".equals(r.str("type"))) codeProblem("WhatsApp rejected the link: " + clip(r.summary(), 120));
                } catch (IOException e) {
                    if (!stopped) codeProblem("Linking failed: " + e.getMessage());
                } catch (RuntimeException e) {
                    Log.e(TAG, "code pairing finish failed", e);
                    codeProblem("Linking failed: " + e);
                }
            }
        }, "wa-paircode2").start();
    }

    public WaClient(DeviceStore store, Config cfg, Listener listener) { this(store, cfg, listener, null, null); }

    public WaClient(DeviceStore store, Config cfg, Listener listener, MessageStore ms, Messenger.Events events) {
        this.store = store; this.cfg = cfg; this.listener = listener; this.ms = ms; this.events = events;
        if (ms != null) messenger = new Messenger(this, store, ms, events, cfg);
    }

    // ---- Messenger.Link
    public void send(Node n) throws IOException {
        Handshake.Session s = session;
        if (s == null) throw new IOException("not connected");
        s.sendNode(n);
    }

    public Node request(Node n, long timeoutMs) throws IOException {
        Handshake.Session s = session;
        if (s == null) throw new IOException("not connected");
        String id = n.str("id");
        if (id == null) { id = newId(); n.attr("id", id); }
        Waiter w = new Waiter();
        waiters.put(id, w);
        try {
            s.sendNode(n);
            long end = System.currentTimeMillis() + timeoutMs;
            synchronized (w) {
                while (w.result == null && !w.closed) {
                    long rem = end - System.currentTimeMillis();
                    if (rem <= 0) throw new IOException("WhatsApp did not answer in time");
                    try { w.wait(rem); } catch (InterruptedException e) { throw new IOException("interrupted"); }
                }
                if (w.result == null) throw new IOException("connection lost while waiting for an answer");
                return w.result;
            }
        } finally {
            waiters.remove(id);
        }
    }

    private void failWaiters() {
        for (Waiter w : waiters.values()) synchronized (w) { w.closed = true; w.notifyAll(); }
    }

    public boolean isOnline() { return online; }
    private volatile boolean online;

    /** Sends a text message in the background; the result arrives via Events/Callback. */
    public void sendText(final String chat, final String text) {
        ExecutorService w = worker;
        if (w == null || messenger == null) return;
        w.submit(new Runnable() { public void run() { messenger.sendText(chat, text); } });
    }

    public void setMediaDir(java.io.File dir) { if (messenger != null) messenger.setMediaDir(dir); }

    public void sendImage(final String chat, final java.io.File jpeg, final int w, final int h, final byte[] thumb, final String caption) {
        ExecutorService ex = mediaWorker;
        if (ex == null || messenger == null) return;
        ex.submit(new Runnable() { public void run() { messenger.sendImage(chat, jpeg, w, h, thumb, caption); } });
    }

    public void setVideoDir(java.io.File dir) { if (messenger != null) messenger.setVideoDir(dir); }

    public void sendVideo(final String chat, final java.io.File video, final String mime, final int seconds, final int w, final int h, final byte[] thumb, final String caption) {
        ExecutorService ex = mediaWorker;
        if (ex == null || messenger == null) return;
        ex.submit(new Runnable() { public void run() { messenger.sendVideo(chat, video, mime, seconds, w, h, thumb, caption); } });
    }

    /** Re-reads the list of groups from the server (shows new groups in the Groups tab). */
    public void refreshGroups() {
        if (messenger == null) return;
        runWorker(new Runnable() { public void run() { try { messenger.listGroups(); } catch (java.io.IOException e) { Log.w("grp", "group list failed: " + e.getMessage()); } } });
    }

    public void markRead(final String chat) {
        if (messenger == null) return;
        runWorker(new Runnable() { public void run() { messenger.markRead(chat); } });
    }

    public void markPlayed(final String msgId) {
        if (messenger == null) return;
        runWorker(new Runnable() { public void run() { messenger.markPlayed(msgId); } });
    }

    public void sendReply(final String chat, final String text, final String replyToId) {
        ExecutorService ex = worker;
        if (ex == null || messenger == null) return;
        ex.submit(new Runnable() { public void run() { messenger.sendText(chat, text, replyToId); } });
    }

    /** Delete for everyone; the callback gets null when WhatsApp accepted it, otherwise a short reason. */
    public void deleteForEveryone(final String chat, final String msgId, final Callback<String> cb) {
        ExecutorService ex = worker;
        if (ex == null || messenger == null) { cb.done(null, "Not connected."); return; }
        ex.submit(new Runnable() {
            public void run() {
                String err = messenger.revoke(chat, msgId);
                cb.done(err == null ? "ok" : null, err);
            }
        });
    }

    /** React to a message ("" removes); the callback gets null on success, otherwise a short reason. */
    public void react(final String chat, final String msgId, final String emoji, final Callback<String> cb) {
        ExecutorService ex = worker;
        if (ex == null || messenger == null || !online) { cb.done(null, "Not connected."); return; }
        ex.submit(new Runnable() {
            public void run() {
                String err = messenger.react(chat, msgId, emoji);
                cb.done(err == null ? "ok" : null, err);
            }
        });
    }

    /** Removes this device from the account's linked devices; the callback gets "ok" or a reason. */
    public void logout(final Callback<String> cb) {
        if (!online || store.jid == null) { cb.done(null, "Not connected."); return; }
        new Thread(new Runnable() {
            public void run() {
                try {
                    Node iq = new Node("iq").attr("to", Jid.SERVER).attr("type", "set").attr("xmlns", "md")
                            .child(new Node("remove-companion-device").attr("jid", Jid.parse(store.jid)).attr("reason", "user_initiated"));
                    Node r = request(iq, 20000);
                    if ("error".equals(r.str("type"))) cb.done(null, "WhatsApp refused the request.");
                    else cb.done("ok", null);
                } catch (IOException e) {
                    cb.done(null, e.getMessage());
                } catch (RuntimeException e) {
                    cb.done(null, e.toString());
                }
            }
        }, "wa-logout").start();
    }

    /** Downloads a profile picture; the callback gets "ok:<id>", "none" or "denied" (or an error text). */
    public void fetchProfilePicture(final String chat, final String existingId, final java.io.File out, final Callback<String> cb) {
        ExecutorService ex = mediaWorker;
        if (ex == null || messenger == null) { cb.done(null, "not connected"); return; }
        ex.submit(new Runnable() {
            public void run() {
                try {
                    Messenger.PicResult r = messenger.fetchProfilePicture(chat, existingId, out);
                    cb.done(r.status == Messenger.PicResult.OK ? "ok:" + (r.id == null ? "" : r.id) : r.status == Messenger.PicResult.NONE ? "none" : "denied", null);
                } catch (java.io.IOException e) {
                    cb.done(null, e.getMessage());
                } catch (RuntimeException e) {
                    cb.done(null, e.toString());
                }
            }
        });
    }

    public void setStickerDir(java.io.File dir) { if (messenger != null) messenger.setStickerDir(dir); }

    public void sendSticker(final String chat, final java.io.File webp, final int w, final int h, final boolean animated) {
        ExecutorService ex = mediaWorker;
        if (ex == null || messenger == null) return;
        ex.submit(new Runnable() { public void run() { messenger.sendSticker(chat, webp, w, h, animated); } });
    }

    public void setDocDir(java.io.File dir) { if (messenger != null) messenger.setDocDir(dir); }

    public void sendDocument(final String chat, final java.io.File file, final String fileName, final String mime, final int pages, final String caption) {
        ExecutorService ex = mediaWorker;
        if (ex == null || messenger == null) return;
        ex.submit(new Runnable() { public void run() { messenger.sendDocument(chat, file, fileName, mime, pages, caption); } });
    }

    public void sendAudio(final String chat, final java.io.File ogg, final int seconds, final byte[] waveform) {
        ExecutorService ex = mediaWorker;
        if (ex == null || messenger == null) return;
        ex.submit(new Runnable() { public void run() { messenger.sendAudio(chat, ogg, seconds, waveform); } });
    }

    public void downloadImage(final String msgId, final Callback<String> cb) { downloadMedia(msgId, cb); }

    public void downloadMedia(final String msgId, final Callback<String> cb) {
        ExecutorService ex = mediaWorker;
        if (ex == null || messenger == null) { cb.done(null, "Not connected."); return; }
        ex.submit(new Runnable() {
            public void run() {
                try { cb.done(messenger.downloadMedia(msgId).getPath(), null); }
                catch (IOException e) { Log.e(TAG, "image download failed", e); cb.done(null, e.getMessage()); }
                catch (RuntimeException e) { Log.e(TAG, "image download crashed", e); cb.done(null, e.toString()); }
            }
        });
    }

    public void resolveNumber(final String digits, final Callback<String> cb) {
        ExecutorService w = worker;
        if (w == null || messenger == null) { cb.done(null, "Not connected yet."); return; }
        w.submit(new Runnable() {
            public void run() {
                try { cb.done(messenger.resolveChatForNumber(digits), null); }
                catch (IOException e) { cb.done(null, e.getMessage()); }
            }
        });
    }

    public synchronized void start() {
        if (thread != null && thread.isAlive()) return;
        stopped = false;
        thread = new Thread(this, "wa-client");
        thread.start();
    }

    public void stop() {
        stopped = true;
        final Handshake.Session s = session;
        if (s != null) new Thread(new Runnable() { public void run() { s.close(); } }).start();
    }

    public boolean isRunning() { return thread != null && thread.isAlive(); }

    private void state(int st, String text) {
        Log.i(TAG, "state " + st + ": " + text);
        listener.onState(st, text);
    }

    public void run() {
        int failures = 0;
        worker = ms != null ? Executors.newSingleThreadExecutor() : null;
        mediaWorker = ms != null ? Executors.newSingleThreadExecutor() : null;
        try {
            while (!stopped) {
                boolean login = store.isPaired();
                long t0 = System.currentTimeMillis();
                try {
                    runOnce(login);
                    if (everOnline && System.currentTimeMillis() - t0 > 30000) failures = 0;
                } catch (Handshake.HandshakeFailure e) {
                    Log.e(TAG, "handshake failed", e);
                    if (!login || ++failures > 5) { state(STATE_ERROR, "Secure handshake with WhatsApp failed: " + e.getMessage()); return; }
                } catch (Connector.Failure e) {
                    Log.e(TAG, "connect failed", e);
                    if (!login) {
                        StringBuilder sb = new StringBuilder("Couldn't reach WhatsApp.\n");
                        for (String a : e.attempts) sb.append("- ").append(a).append('\n');
                        sb.append("Open Settings > Test connection for help.");
                        state(STATE_ERROR, sb.toString());
                        return;
                    }
                    failures++;
                } catch (IOException e) {
                    if (stopped) break;
                    Log.e(TAG, "connection error", e);
                    if (!login && !reconnectAsLogin) { state(STATE_ERROR, "Connection lost: " + Explain.brief(e)); return; }
                    if (!reconnectAsLogin) failures++;
                } catch (RuntimeException e) {
                    Log.e(TAG, "internal error", e);
                    state(STATE_ERROR, "Internal error: " + e);
                    return;
                } finally {
                    online = false;
                    failWaiters();
                }
                if (stopped) break;
                if (reconnectAsLogin || store.isPaired()) {
                    boolean quick = reconnectAsLogin;
                    reconnectAsLogin = false;
                    long delay = quick ? 1000 : Math.min(15000L, 1000L << Math.min(failures, 4));
                    state(STATE_RECONNECT, quick ? "Reconnecting as your linked device..." : "Disconnected. Reconnecting in " + (delay / 1000) + "s...");
                    long end = System.currentTimeMillis() + delay;
                    while (!stopped && System.currentTimeMillis() < end) { try { Thread.sleep(250); } catch (InterruptedException ignored) { } }
                    continue;
                }
                state(STATE_ERROR, "The server closed the connection before pairing finished. Try again.");
                return;
            }
        } finally {
            Handshake.Session s = session;
            if (s != null) s.close();
            ExecutorService w = worker;
            worker = null;
            if (w != null) w.shutdownNow();
            ExecutorService mw = mediaWorker;
            mediaWorker = null;
            if (mw != null) mw.shutdownNow();
            if (stopped) state(STATE_STOPPED, "Stopped.");
        }
    }

    private void runOnce(boolean login) throws IOException {
        pairDeviceSeen = false;
        state(STATE_CONNECTING, login ? "Connecting as linked device..." : "Connecting to WhatsApp...");
        Connector.Opened o = Connector.open(cfg);
        if (cfg.preferredMode != o.mode) { cfg.preferredMode = o.mode; }
        o.ws.setTimeout(20000);
        state(STATE_HANDSHAKE, "Connected (" + Connector.modeName(o.mode) + "). Secure handshake...");
        long t0 = System.currentTimeMillis();
        Handshake.Hello hello = Handshake.hello(o.ws);
        byte[] payload = login ? ClientPayloads.login(store, cfg.version) : ClientPayloads.registration(store, cfg.version);
        Handshake.Session s = Handshake.finish(hello, o.ws, store, payload);
        session = s;
        Log.i(TAG, "handshake complete in " + (System.currentTimeMillis() - t0) + " ms (" + (login ? "login" : "registration") + ")");
        o.ws.setTimeout(75000);
        if (!login) state(STATE_HANDSHAKE, "Handshake done. Waiting for a QR code from WhatsApp...");
        else state(STATE_HANDSHAKE, "Handshake done. Logging in...");
        startKeepAlive(s);
        try {
            while (!stopped) {
                Node n = s.readNode();
                if (n == null) { Log.i(TAG, "server closed the connection"); return; }
                handle(s, n);
            }
        } finally {
            stopKeepAlive();
            s.close();
        }
    }

    private void startKeepAlive(final Handshake.Session s) {
        stopKeepAlive();
        keepAlive = new Thread(new Runnable() {
            public void run() {
                try {
                    while (!stopped && session == s) {
                        Thread.sleep(20000 + (long) (Math.random() * 10000));
                        if (stopped || session != s) return;
                        Node ping = new Node("iq").attr("id", newId()).attr("to", Jid.SERVER).attr("type", "get").attr("xmlns", "w:p");
                        s.sendNode(ping);
                    }
                } catch (InterruptedException e) {
                    // stopped
                } catch (IOException e) {
                    Log.w(TAG, "keepalive send failed: " + e.getMessage());
                    s.close();
                }
            }
        }, "wa-keepalive");
        keepAlive.setDaemon(true);
        keepAlive.start();
    }

    private void stopKeepAlive() {
        Thread k = keepAlive;
        keepAlive = null;
        if (k != null) k.interrupt();
    }

    private static int idCounter = 0;
    private static synchronized String newId() { return "gwa-" + (++idCounter) + "-" + Hash.hex(Hash.random(2)); }

    // ------------------------------------------------------------------ node handling

    private void handle(Handshake.Session s, Node n) throws IOException {
        Log.d(TAG, "<- " + clip(n.summary(), 400));
        String tag = n.tag;
        String nid = n.str("id");
        if (nid != null && (tag.equals("ack") || (tag.equals("iq") && ("result".equals(n.str("type")) || "error".equals(n.str("type")))))) {
            Waiter w = waiters.get(nid);
            if (w != null) { synchronized (w) { w.result = n; w.notifyAll(); } return; }
        }
        if (tag.equals("notification") && n.child("link_code_companion_reg") != null) {
            try {
                s.sendNode(new Node("ack").attr("class", "notification").attr("id", n.str("id")).attr("to", n.jid("from"))
                        .attr("type", n.str("type")));
            } catch (IOException e) { Log.w(TAG, "could not ack: " + e.getMessage()); }
            handleCodeNotification(n);
            return;
        }
        if (messenger != null && store.isPaired() && online) {
            if (tag.equals("message")) {
                try { messenger.handleMessage(n); } finally { messenger.ack(n); }
                return;
            }
            if (tag.equals("receipt")) {
                final Node f = n;
                runWorker(new Runnable() { public void run() { try { messenger.handleReceipt(f); } finally { messenger.ack(f); } } });
                return;
            }
            if (tag.equals("notification")) {
                final Node f = n;
                runWorker(new Runnable() { public void run() { try { messenger.handleNotification(f); } finally { messenger.ack(f); } } });
                return;
            }
            if (tag.equals("call")) messenger.handleCall(n);
            if (tag.equals("call") || tag.equals("status") || tag.equals("appdata")) { messenger.ack(n); return; }
        }
        if (tag.equals("iq")) { handleIq(s, n); return; }
        if (tag.equals("success")) { handleSuccess(n); return; }
        if (tag.equals("failure")) { handleFailure(n); return; }
        if (tag.equals("stream:error")) { handleStreamError(n); return; }
        if (tag.equals("ib")) {
            for (Node c : n.children()) {
                if (c.tag.equals("downgrade_webclient"))
                    state(STATE_ERROR, "WhatsApp says multi-device linking is not enabled on the main phone. Update WhatsApp there.");
            }
            return;
        }
    }

    private void runWorker(Runnable r) {
        ExecutorService w = worker;
        if (w != null) { try { w.submit(r); } catch (RuntimeException ignored) { } }
    }

    private static String clip(String s, int max) { return s.length() > max ? s.substring(0, max) + "..." : s; }

    private void handleIq(Handshake.Session s, Node iq) throws IOException {
        String from = iq.str("from");
        String type = iq.str("type");
        if ("urn:xmpp:ping".equals(iq.str("xmlns")) && "get".equals(type)) {
            s.sendNode(new Node("iq").attr("to", iq.jid("from")).attr("id", iq.str("id")).attr("type", "result"));
            return;
        }
        if (from == null || !from.equals(Jid.DEFAULT_SERVER)) return;
        if (iq.child("pair-device") != null) handlePairDevice(s, iq);
        else if (iq.child("pair-success") != null) handlePairSuccess(s, iq);
    }

    private void handlePairDevice(Handshake.Session s, Node iq) throws IOException {
        s.sendNode(new Node("iq").attr("to", Jid.SERVER).attr("id", iq.str("id")).attr("type", "result"));
        List<String> codes = new ArrayList<String>();
        for (Node ref : iq.child("pair-device").children()) {
            if (!ref.tag.equals("ref")) continue;
            byte[] r = ref.bytes();
            if (r == null) continue;
            codes.add("https://wa.me/settings/linked_devices#" + new String(r, "UTF-8") + ","
                    + Hash.base64(store.noisePub) + "," + Hash.base64(store.identityPub) + ","
                    + Hash.base64(store.advSecret) + ",9");
        }
        Log.i(TAG, "got " + codes.size() + " QR code(s) from the server");
        pairDeviceSeen = true;
        if (codePhone != null && linkCode == null) {
            listener.onQrCodes(codes);
            startCodePairing();
            return;
        }
        state(STATE_WAIT_SCAN, "Scan the QR code with WhatsApp on your main phone.");
        listener.onQrCodes(codes);
    }

    private void pairError(Handshake.Session s, String id, int code, String text) {
        try {
            s.sendNode(new Node("iq").attr("to", Jid.SERVER).attr("type", "error").attr("id", id)
                    .child(new Node("error").attr("code", Integer.valueOf(code)).attr("text", text)));
        } catch (IOException e) { Log.w(TAG, "could not send pair error: " + e.getMessage()); }
    }

    private void handlePairSuccess(Handshake.Session s, Node iq) throws IOException {
        state(STATE_PAIRING, "Your phone scanned the code. Finishing pairing...");
        String reqId = iq.str("id");
        Node ps = iq.child("pair-success");
        Node di = ps.child("device-identity");
        Node dev = ps.child("device");
        Node biz = ps.child("biz");
        Node plat = ps.child("platform");
        byte[] container = di == null ? null : di.bytes();
        Jid jid = dev == null ? null : dev.jid("jid");
        Jid lid = dev == null ? null : dev.jid("lid");
        if (container == null || jid == null) {
            pairError(s, reqId, 500, "internal-error");
            throw new IOException("pair-success was missing the device identity");
        }
        List<Pb.Field> hmacMsg = Pb.parse(container);
        byte[] details = Pb.getBytes(hmacMsg, 1);
        byte[] hmac = Pb.getBytes(hmacMsg, 2);
        boolean hostedAccount = Pb.getUint(hmacMsg, 3, 0) == 1;
        if (details == null || hmac == null) { pairError(s, reqId, 500, "internal-error"); throw new IOException("bad device identity container"); }
        byte[] expected = hostedAccount
                ? Hash.hmacSha256(store.advSecret, new byte[] { 6, 5 }, details)
                : Hash.hmacSha256(store.advSecret, details);
        if (!Hash.equal(expected, hmac)) {
            pairError(s, reqId, 401, "hmac-mismatch");
            throw new IOException("pairing: HMAC mismatch (the QR secret does not match)");
        }
        List<Pb.Field> signed = Pb.parse(details);
        byte[] devDetails = Pb.getBytes(signed, 1);
        byte[] accKey = Pb.getBytes(signed, 2);
        byte[] accSig = Pb.getBytes(signed, 3);
        if (devDetails == null || accKey == null || accSig == null || accKey.length != 32 || accSig.length != 64) {
            pairError(s, reqId, 500, "internal-error");
            throw new IOException("pairing: malformed signed device identity");
        }
        List<Pb.Field> dd = Pb.parse(devDetails);
        boolean hostedDevice = Pb.getUint(dd, 5, 0) == 1;
        long keyIndex = Pb.getUint(dd, 3, 0);
        byte[] accPrefix = hostedDevice ? new byte[] { 6, 5 } : new byte[] { 6, 0 };
        if (!Curve25519.verify(accKey, Hash.concat(accPrefix, devDetails, store.identityPub), accSig)) {
            pairError(s, reqId, 401, "signature-mismatch");
            throw new IOException("pairing: account signature did not verify");
        }
        byte[] devSig = Curve25519.sign(store.identityPriv,
                Hash.concat(new byte[] { 6, 1 }, devDetails, store.identityPub, accKey), Hash.random(64));

        store.jid = jid.toString();
        store.lid = lid == null ? "" : lid.toString();
        store.platform = plat == null || plat.str("name") == null ? "" : plat.str("name");
        store.businessName = biz == null || biz.str("name") == null ? "" : biz.str("name");
        store.accDetails = devDetails;
        store.accSig = accSig;
        store.accSigKey = accKey;
        store.devSig = devSig;
        listener.onPersist(store);

        // The reply carries the identity without the account signature key (as WhatsApp Web does).
        byte[] selfSigned = new Pb.Writer().bytes(1, devDetails).bytes(3, accSig).bytes(4, devSig).toBytes();
        Node reply = new Node("iq").attr("to", Jid.SERVER).attr("type", "result").attr("id", reqId)
                .child(new Node("pair-device-sign")
                        .child(new Node("device-identity").attr("key-index", Long.valueOf(keyIndex)).content(selfSigned)));
        s.sendNode(reply);
        pairConfirmed = true;
        reconnectAsLogin = true;
        Log.i(TAG, "pairing confirmed for " + store.jid);
        state(STATE_PAIRING, "Paired as " + store.jid + ". Reconnecting...");
    }

    private void handleSuccess(Node n) {
        everOnline = true;
        Jid lid = n.jid("lid");
        if (lid != null && store.lid.length() == 0) { store.lid = lid.toString(); listener.onPersist(store); }
        online = true;
        state(STATE_ONLINE, "Online as " + store.jid + ".");
        if (messenger != null) {
            runWorker(new Runnable() { public void run() { messenger.onLogin(); messenger.resend(false); } });
            ExecutorService mw = mediaWorker;
            if (mw != null) mw.submit(new Runnable() { public void run() { messenger.resend(true); } });
        }
    }

    private void handleFailure(Node n) {
        String reason = n.str("reason");
        Log.e(TAG, "login failure: " + n.summary());
        String text;
        if ("401".equals(reason)) text = "WhatsApp says this device was logged out (401). Link it again.";
        else if ("403".equals(reason)) text = "WhatsApp refused the login (403: account banned or restricted).";
        else if ("405".equals(reason)) text = "WhatsApp says this client version is too old (405). Update the WhatsApp version in Settings > Advanced.";
        else if ("503".equals(reason)) text = "WhatsApp is busy (503). Try again in a minute.";
        else text = "WhatsApp refused the connection (reason " + reason + ").";
        state(STATE_ERROR, text);
        stopped = true;
        Handshake.Session s = session;
        if (s != null) s.close();
    }

    private void handleStreamError(Node n) {
        String code = n.str("code");
        Log.w(TAG, "stream error: " + n.summary());
        if ("515".equals(code)) {
            // expected right after pairing: reconnect as the freshly linked device
            reconnectAsLogin = true;
            Handshake.Session s = session;
            if (s != null) s.close();
        } else if ("401".equals(code)) {
            state(STATE_ERROR, "WhatsApp removed this linked device (401). Link it again.");
            stopped = true;
            Handshake.Session s = session;
            if (s != null) s.close();
        } else if ("503".equals(code)) {
            Log.w(TAG, "server asked us to come back later");
        } else if (n.child("conflict") != null) {
            state(STATE_ERROR, "This linked device was replaced by another connection.");
            stopped = true;
            Handshake.Session s = session;
            if (s != null) s.close();
        }
    }
}
