package com.revivedwa.wa;

import com.revivedwa.crypto.Curve25519;
import com.revivedwa.crypto.Hash;
import com.revivedwa.crypto.MediaCrypto;
import com.revivedwa.net.HttpsClient;
import com.revivedwa.proto.Pb;
import com.revivedwa.signal.GroupCipher;
import com.revivedwa.signal.PreKeyBundle;
import com.revivedwa.signal.SessionCipher;
import com.revivedwa.signal.SignalException;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Stage 2 messaging: prekeys, receiving and decrypting, sending text, receipts and retries. */
public final class Messenger {
    private static final String TAG = "msg";

    public interface Link {
        void send(Node n) throws IOException;
        /** Sends an iq (or message) and waits for the answer with the same id. */
        Node request(Node n, long timeoutMs) throws IOException;
    }

    public interface Events {
        void onMessage(MessageStore.Msg m, boolean incoming);
        void onStatus(String id, int status);
        /** Transfer progress of an attachment: 0..100, or -1 when finished or failed. */
        void onProgress(String msgId, int percent);
    }

    private final Config cfg;
    private File mediaDir = new File(System.getProperty("java.io.tmpdir"));
    private final Link link;
    private final DeviceStore dev;
    private final MessageStore ms;
    private final Events events;
    private final Object signalLock = new Object();
    private final Map<String, Integer> retryCounts = new HashMap<String, Integer>();
    private final Map<String, Integer> incomingRetryCounts = new HashMap<String, Integer>();

    public Messenger(Link link, DeviceStore dev, MessageStore ms, Events events, Config cfg) {
        this.link = link; this.dev = dev; this.ms = ms; this.events = events; this.cfg = cfg;
    }

    private File videoDir;
    private File docDir;
    private File stickerDir;

    public void setMediaDir(File d) { mediaDir = d; d.mkdirs(); }

    /** Where downloaded videos are kept (ideally on the SD card so other apps can open them). */
    public void setVideoDir(File d) { videoDir = d; if (d != null) d.mkdirs(); }

    public void setStickerDir(File d) { stickerDir = d; if (d != null) d.mkdirs(); }

    /** Where downloaded documents are kept (ideally on the SD card so other apps can open them). */
    public void setDocDir(File d) { docDir = d; if (d != null) d.mkdirs(); }

    // ------------------------------------------------------------------ identity helpers

    private Jid ownPn() { return Jid.parse(dev.jid); }
    private Jid ownLid() { return dev.lid.length() == 0 ? null : Jid.parse(dev.lid); }

    private boolean isOwnUser(Jid j) {
        if (j.user.equals(ownPn().user)) return true;
        Jid l = ownLid();
        return l != null && j.user.equals(l.user);
    }

    private boolean isOwnDevice(Jid j) {
        if (!isOwnUser(j)) return false;
        return j.device == ownPn().device;
    }

    private static String newId() {
        return "3EB0" + Hash.hex(Hash.random(9)).toUpperCase();
    }

    private static long parseLong(String s, long d) {
        try { return s == null ? d : Long.parseLong(s); } catch (NumberFormatException e) { return d; }
    }

    /** The same device addressed by phone number or by LID: whichever form already has a session is the right one. */
    private Jid alternateAddress(Jid j) {
        if (j.server.equals(Jid.LID_SERVER)) {
            String pn = ms.pnForLid(j.user);
            if (pn != null) return new Jid(pn, Jid.DEFAULT_SERVER, 0, j.device);
        } else if (j.server.equals(Jid.DEFAULT_SERVER)) {
            String lid = ms.lidForPn(j.user);
            if (lid != null) return new Jid(lid, Jid.LID_SERVER, 0, j.device);
        }
        return null;
    }

    /** @return the address that already holds a session for this device, or null */
    private String existingSessionAddress(Jid d) {
        if (ms.containsSession(d.toString())) return d.toString();
        Jid alt = alternateAddress(d);
        if (alt != null && ms.containsSession(alt.toString())) return alt.toString();
        return null;
    }

    private Jid encryptionJid(Jid j) {
        if (j.server.equals(Jid.DEFAULT_SERVER)) {
            String lid = ms.lidForPn(j.user);
            if (lid != null) return new Jid(lid, Jid.LID_SERVER, 0, j.device);
        }
        return j;
    }

    // ------------------------------------------------------------------ prekeys & activation

    /** After login: make sure the server has one-time prekeys, then go active. */
    /** Retries our messages of the last 24 hours that never reached the server. */
    public void resend(boolean media) {
        for (MessageStore.Msg m : ms.unsent(System.currentTimeMillis() / 1000 - 86400)) {
            if (media == "text".equals(m.kind)) continue;
            try {
                m.status = 0;
                ms.updateStatus(m.id, 0, null);
                events.onStatus(m.id, 0);
                if (media) {
                    Media md = ms.findMedia(m.id);
                    if (md == null) throw new IOException("attachment details are gone");
                    if (md.directPath == null && md.url == null) {
                        upload(m, md, new File(md.localPath));
                        ms.saveMedia(m.id, md);
                    }
                }
                doSend(m);
            } catch (Exception e) {
                Log.e(TAG, "resend failed", e);
                fail(m, e.getMessage());
            }
        }
    }

    /** An incoming call: this app cannot answer it, so note it in the chat. */
    public void handleCall(Node n) {
        Node offer = n.child("offer");
        Jid from = n.jid("from");
        if (offer == null || from == null || offer.str("call-id") == null) return;
        MessageStore.Msg m = new MessageStore.Msg();
        m.id = "call-" + offer.str("call-id");
        if (ms.findMessage(m.id) != null) return;
        m.chat = from.withoutDevice().toString();
        m.sender = m.chat;
        m.fromMe = false;
        m.text = offer.child("video") != null ? "[Incoming video call - check your phone]" : "[Incoming voice call - check your phone]";
        m.kind = "notice";
        m.ts = parseLong(n.str("t"), System.currentTimeMillis() / 1000);
        ms.saveMessage(m);
        ms.touchChat(m.chat, m.text, m.ts, true);
        events.onMessage(m, true);
    }

    // ---- chat history sent by the main phone after linking
    private void historySync(byte[] plain) {
        try {
            byte[] pm = Pb.getBytes(Pb.parse(plain), 12);
            if (pm == null) return;
            final byte[] note = Pb.getBytes(Pb.parse(pm), 6);
            if (note == null) return;
            new Thread(new Runnable() { public void run() {
                try { loadHistory(Pb.parse(note)); }
                catch (Throwable e) { Log.e(TAG, "history sync failed: " + e, null); }
            } }).start();
        } catch (RuntimeException e) { Log.w(TAG, "bad history notice: " + e.getMessage()); }
    }

    private static String utf(List<Pb.Field> f, int n) throws IOException {
        byte[] b = Pb.getBytes(f, n);
        return b == null ? null : new String(b, "UTF-8");
    }

    private synchronized void loadHistory(List<Pb.Field> f) throws Exception {
        byte[] data = Pb.getBytes(f, 11);
        File enc = new File(mediaDir, "history.enc"), dec = new File(mediaDir, "history.bin"), raw = new File(mediaDir, "history.pb");
        try {
            if (data == null) {
                String path = utf(f, 5) + "&hash=" + b64url(Pb.getBytes(f, 4)) + "&mms-type=md-msg-hist&__wa-mms=";
                if (path.indexOf('?') < 0) path = path.replaceFirst("&", "?");
                java.util.Map<String, String> h = new java.util.LinkedHashMap<String, String>();
                h.put("Origin", Config.ORIGIN);
                boolean got = false;
                for (String host : mediaConn(false).hosts) {
                    if (HttpsClient.request(cfg, "GET", host, path, h, null, enc, null).status == 200) { got = true; break; }
                }
                if (!got) throw new IOException("history download failed");
                MediaCrypto.decrypt(enc, dec, Pb.getBytes(f, 3), Pb.getBytes(f, 4), MediaCrypto.INFO_HISTORY);
            }
            // unpack to disk and read one entry at a time: old phones have very little memory
            java.io.InputStream in = new java.util.zip.InflaterInputStream(data != null
                    ? new java.io.ByteArrayInputStream(data) : new java.io.FileInputStream(dec));
            java.io.OutputStream out = new java.io.FileOutputStream(raw);
            byte[] buf = new byte[8192];
            try { for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n); } finally { in.close(); out.close(); }
            readHistory(raw, 7);   // names first
            readHistory(raw, 2);   // then conversations
            events.onStatus("history", 0);
        } finally { enc.delete(); dec.delete(); raw.delete(); }
    }

    private static long varint(java.io.InputStream in) throws IOException {
        long v = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            int b = in.read();
            if (b < 0) throw new java.io.EOFException();
            v |= (long) (b & 0x7f) << shift;
            if ((b & 0x80) == 0) return v;
        }
        throw new IOException("bad history data");
    }

    private void readHistory(File raw, int want) throws IOException {
        java.io.DataInputStream in = new java.io.DataInputStream(new java.io.BufferedInputStream(new java.io.FileInputStream(raw)));
        try {
            while (true) {
                long tag;
                try { tag = varint(in); } catch (java.io.EOFException end) { return; }
                int wire = (int) (tag & 7);
                if (wire == 0) { varint(in); continue; }
                long len = wire == 2 ? varint(in) : wire == 1 ? 8 : wire == 5 ? 4 : -1;
                if (len < 0) throw new IOException("bad history data");
                if (wire == 2 && tag >>> 3 == want && len <= 4 * 1024 * 1024) {
                    try {
                        byte[] item = new byte[(int) len];
                        in.readFully(item);
                        if (want == 2) loadConversation(Pb.parse(item));
                        else { List<Pb.Field> pn = Pb.parse(item); saveName(utf(pn, 1), utf(pn, 2)); }
                    } catch (OutOfMemoryError e) {
                        Log.e(TAG, "a history entry was too big for this phone", null);
                        return;
                    } catch (RuntimeException e) {
                        Log.w(TAG, "skipped a history entry: " + e);
                    }
                } else {
                    while (len > 0) {
                        long n = in.skip(len);
                        if (n <= 0) { if (in.read() < 0) return; n = 1; }
                        len -= n;
                    }
                }
            }
        } finally { in.close(); }
    }

    private void saveName(String id, String name) {
        if (id != null && name != null && name.length() > 0 && !"-".equals(name))
            ms.saveContactName(Jid.parse(id).withoutDevice().toString(), name);
    }

    private void loadConversation(List<Pb.Field> conv) throws IOException {
        String id = utf(conv, 1);
        if (id == null || id.startsWith("status@") || id.endsWith("@newsletter")) return;
        String chat = Jid.parse(id).withoutDevice().toString();
        String name = utf(conv, 13) != null ? utf(conv, 13) : utf(conv, 38);
        saveName(id, name);
        saveName(utf(conv, 39), name);
        saveName(utf(conv, 40), name);
        long last = Pb.getUint(conv, 12, 0);
        if (last > 0) ms.touchChat(chat, "", last - 1, false);
        for (Pb.Field hm : conv) {
            if (hm.number != 2 || hm.data == null) continue;
            byte[] info = Pb.getBytes(Pb.parse(hm.data), 1);
            if (info == null) continue;
            List<Pb.Field> wm = Pb.parse(info);
            byte[] keyBytes = Pb.getBytes(wm, 1), body = Pb.getBytes(wm, 2);
            if (keyBytes == null || body == null) continue;
            List<Pb.Field> key = Pb.parse(keyBytes);
            String msgId = utf(key, 3);
            if (msgId == null || ms.findMessage(msgId) != null) continue;
            Messages.Decoded d = Messages.decode(body);
            if ("revoke".equals(d.kind) || "reaction".equals(d.kind)) continue;
            String text = d.text != null ? d.text : d.media != null ? (d.media.caption == null ? "" : d.media.caption) : null;
            if (text == null) continue;
            MessageStore.Msg m = new MessageStore.Msg();
            m.id = msgId;
            m.chat = chat;
            m.fromMe = Pb.getUint(key, 2, 0) != 0;
            String who = utf(key, 4) != null ? utf(key, 4) : utf(wm, 5);
            m.sender = who != null ? who : chat;
            m.text = text;
            m.kind = d.kind;
            m.ts = Pb.getUint(wm, 3, 0);
            m.status = m.fromMe ? 1 : 0;
            ms.saveMessage(m);
            if (d.media != null) ms.saveMedia(msgId, d.media);
            ms.touchChat(chat, lastTextFor(m), m.ts, false);
        }
    }

    public void onLogin() {
        groupWorker.submit(new Runnable() {
            public void run() {
                try { listGroups(); }
                catch (IOException e) { Log.w(TAG, "could not list groups: " + e.getMessage()); }
                catch (RuntimeException e) { Log.e(TAG, "group list crashed", e); }
            }
        });
        try {
            int count = serverPreKeyCount();
            Log.i(TAG, "server has " + count + " one-time prekeys");
            if (count < 10) uploadPreKeys(40);
        } catch (IOException e) {
            Log.e(TAG, "prekey check failed", e);
        } catch (RuntimeException e) {
            Log.e(TAG, "prekey check failed", e);
        }
        try {
            link.request(new Node("iq").attr("to", Jid.SERVER).attr("type", "set").attr("xmlns", "passive")
                    .attr("id", newId()).child(new Node("active")), 20000);
            Log.i(TAG, "marked this device active");
        } catch (IOException e) {
            Log.e(TAG, "could not go active", e);
        }
    }

    private int serverPreKeyCount() throws IOException {
        Node r = link.request(new Node("iq").attr("to", Jid.SERVER).attr("type", "get").attr("xmlns", "encrypt")
                .attr("id", newId()).child(new Node("count")), 20000);
        Node c = r.child("count");
        if (c == null) return 0;
        return (int) parseLong(c.str("value"), 0);
    }

    private static byte[] id3(int id) { return new byte[] { (byte) (id >> 16), (byte) (id >> 8), (byte) id }; }
    private static byte[] be32(int v) { return new byte[] { (byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v }; }

    private Node preKeyNode(MessageStore.PreKeyRec k) {
        return new Node("key").child(new Node("id").content(id3(k.id))).child(new Node("value").content(k.pub));
    }

    private Node signedPreKeyNode() {
        return new Node("skey").child(new Node("id").content(id3(dev.spkId))).child(new Node("value").content(dev.spkPub))
                .child(new Node("signature").content(dev.spkSig));
    }

    private void uploadPreKeys(int n) throws IOException {
        synchronized (signalLock) {
            long t0 = System.currentTimeMillis();
            List<MessageStore.PreKeyRec> fresh = new ArrayList<MessageStore.PreKeyRec>();
            int next = Math.max(ms.maxPreKeyId(), 0) + 1;
            for (int i = 0; i < n; i++) {
                MessageStore.PreKeyRec k = new MessageStore.PreKeyRec();
                k.id = next + i;
                k.priv = Curve25519.clamp(Hash.random(32));
                k.pub = Curve25519.publicKey(k.priv);
                fresh.add(k);
            }
            ms.addPreKeys(fresh);
            Log.i(TAG, "generated " + n + " prekeys in " + (System.currentTimeMillis() - t0) + " ms");
        }
        List<MessageStore.PreKeyRec> pending = ms.pendingPreKeys();
        if (pending.isEmpty()) return;
        List<Node> keys = new ArrayList<Node>();
        int max = 0;
        for (MessageStore.PreKeyRec k : pending) { keys.add(preKeyNode(k)); max = Math.max(max, k.id); }
        Node iq = new Node("iq").attr("to", Jid.SERVER).attr("type", "set").attr("xmlns", "encrypt").attr("id", newId())
                .child(new Node("registration").content(be32(dev.regId)))
                .child(new Node("type").content(new byte[] { 5 }))
                .child(new Node("identity").content(dev.identityPub))
                .child(new Node("list").content(keys))
                .child(signedPreKeyNode());
        Node r = link.request(iq, 60000);
        if ("error".equals(r.str("type"))) throw new IOException("server refused prekey upload: " + r.summary());
        ms.markPreKeysUploaded(max);
        Log.i(TAG, "uploaded " + pending.size() + " prekeys");
    }

    // ------------------------------------------------------------------ server queries

    private Node usync(List<Jid> users, String mode, String context, List<Node> query) throws IOException {
        List<Node> list = new ArrayList<Node>();
        for (Jid u : users) list.add(new Node("user").attr("jid", u.withoutDevice()));
        Node iq = new Node("iq").attr("to", Jid.SERVER).attr("type", "get").attr("xmlns", "usync").attr("id", newId())
                .child(new Node("usync").attr("sid", newId()).attr("mode", mode).attr("last", "true").attr("index", "0").attr("context", context)
                        .child(new Node("query").content(query))
                        .child(new Node("list").content(list)));
        Node r = link.request(iq, 30000);
        if ("error".equals(r.str("type"))) throw new IOException("usync failed: " + r.summary());
        Node us = r.child("usync");
        Node l = us == null ? null : us.child("list");
        if (l == null) throw new IOException("usync answer had no list: " + r.summary());
        return l;
    }

    private static List<Jid> parseDevices(Jid user, Node devices) {
        List<Jid> out = new ArrayList<Jid>();
        if (devices == null) return out;
        Node dl = devices.child("device-list");
        if (dl == null) return out;
        for (Node d : dl.children()) {
            if (!d.tag.equals("device")) continue;
            if ("true".equals(d.str("is_hosted"))) continue;
            int id = (int) parseLong(d.str("id"), -1);
            if (id < 0) continue;
            out.add(new Jid(user.user, user.server, 0, id));
        }
        return out;
    }

    private static final long DEVICE_TTL_MS = 5 * 60 * 1000L;
    private final java.util.Map<String, Object[]> deviceCache = new java.util.HashMap<String, Object[]>();   // user -> {expiry, List<Jid>}

    private void forgetDevices(String userJid) {
        synchronized (deviceCache) { if (userJid == null) deviceCache.clear(); else deviceCache.remove(userJid); }
    }

    @SuppressWarnings("unchecked")
    private List<Jid> getDevices(List<Jid> users) throws IOException {
        List<Jid> out = new ArrayList<Jid>();
        List<Jid> need = new ArrayList<Jid>();
        long now = System.currentTimeMillis();
        synchronized (deviceCache) {
            for (Jid u : users) {
                Object[] e = deviceCache.get(u.withoutDevice().toString());
                if (e != null && ((Long) e[0]).longValue() > now) out.addAll((List<Jid>) e[1]); else need.add(u);
            }
        }
        if (need.isEmpty()) return out;
        List<Node> q = new ArrayList<Node>();
        q.add(new Node("devices").attr("version", "2"));
        Node list = usync(need, "query", "message", q);
        for (Node u : list.children()) {
            if (!u.tag.equals("user")) continue;
            Jid j = u.jid("jid");
            if (j == null) continue;
            List<Jid> devs = parseDevices(j, u.child("devices"));
            out.addAll(devs);
            if (!devs.isEmpty()) synchronized (deviceCache) { deviceCache.put(j.withoutDevice().toString(), new Object[] { Long.valueOf(now + DEVICE_TTL_MS), devs }); }
        }
        return out;
    }

    /** @return the LID user for a phone-number user, or null */
    private String lookupLid(Jid pn) throws IOException {
        List<Node> q = new ArrayList<Node>();
        q.add(new Node("business").child(new Node("verified_name")));
        q.add(new Node("status"));
        q.add(new Node("picture"));
        q.add(new Node("devices").attr("version", "2"));
        q.add(new Node("lid"));
        List<Jid> one = new ArrayList<Jid>();
        one.add(pn);
        Node list = usync(one, "full", "background", q);
        for (Node u : list.children()) {
            if (!u.tag.equals("user")) continue;
            Node l = u.child("lid");
            if (l == null) continue;
            Jid lid = l.jid("val");
            if (lid != null && lid.user.length() > 0) {
                ms.mapLid(lid.user, pn.user);
                return lid.user;
            }
        }
        return null;
    }

    /** Public: resolve a typed phone number to the chat id we should use. */
    public String resolveChatForNumber(String digits) throws IOException {
        Jid pn = new Jid(digits, Jid.DEFAULT_SERVER, 0, 0);
        String lid = ms.lidForPn(digits);
        if (lid == null) {
            try { lid = lookupLid(pn); } catch (IOException e) { Log.w(TAG, "LID lookup failed: " + e.getMessage()); }
        }
        return lid != null ? new Jid(lid, Jid.LID_SERVER, 0, 0).toString() : pn.toString();
    }

    private Map<String, PreKeyBundle> fetchBundles(List<Jid> devices) throws IOException {
        Map<String, PreKeyBundle> out = new HashMap<String, PreKeyBundle>();
        if (devices.isEmpty()) return out;
        List<Node> users = new ArrayList<Node>();
        for (Jid d : devices) users.add(new Node("user").attr("jid", d).attr("reason", "identity"));
        Node iq = new Node("iq").attr("to", Jid.SERVER).attr("type", "get").attr("xmlns", "encrypt").attr("id", newId())
                .child(new Node("key").content(users));
        Node r = link.request(iq, 30000);
        if ("error".equals(r.str("type"))) throw new IOException("prekey fetch failed: " + r.summary());
        Node list = r.child("list");
        if (list == null) throw new IOException("prekey answer had no list: " + r.summary());
        for (Node u : list.children()) {
            if (!u.tag.equals("user")) continue;
            Jid j = u.jid("jid");
            if (j == null) continue;
            try {
                out.put(j.toString(), parseBundle(u));
            } catch (IOException e) {
                Log.w(TAG, "no usable prekey bundle for " + j + ": " + e.getMessage());
            }
        }
        return out;
    }

    private static int id3val(Node n) throws IOException {
        byte[] b = n == null ? null : n.bytes();
        if (b == null || b.length != 3) throw new IOException("bad key id");
        return ((b[0] & 0xFF) << 16) | ((b[1] & 0xFF) << 8) | (b[2] & 0xFF);
    }

    static PreKeyBundle parseBundle(Node node) throws IOException {
        if (node.child("error") != null) throw new IOException("server error " + node.child("error").summary());
        PreKeyBundle b = new PreKeyBundle();
        Node reg = node.child("registration");
        byte[] rb = reg == null ? null : reg.bytes();
        if (rb == null || rb.length != 4) throw new IOException("bad registration id");
        b.registrationId = ((rb[0] & 0xFF) << 24) | ((rb[1] & 0xFF) << 16) | ((rb[2] & 0xFF) << 8) | (rb[3] & 0xFF);
        Node keys = node.child("keys");
        if (keys == null) keys = node;
        Node ident = keys.child("identity");
        b.identity = ident == null ? null : ident.bytes();
        if (b.identity == null || b.identity.length != 32) throw new IOException("bad identity key");
        Node pk = keys.child("key");
        if (pk != null) {
            b.preKeyId = id3val(pk.child("id"));
            Node v = pk.child("value");
            b.preKey = v == null ? null : v.bytes();
            if (b.preKey == null || b.preKey.length != 32) throw new IOException("bad prekey");
        }
        Node sk = keys.child("skey");
        if (sk == null) throw new IOException("no signed prekey");
        b.signedPreKeyId = id3val(sk.child("id"));
        Node sv = sk.child("value"), ss = sk.child("signature");
        b.signedPreKey = sv == null ? null : sv.bytes();
        b.signedPreKeySig = ss == null ? null : ss.bytes();
        if (b.signedPreKey == null || b.signedPreKey.length != 32 || b.signedPreKeySig == null || b.signedPreKeySig.length != 64)
            throw new IOException("bad signed prekey");
        return b;
    }

    // ------------------------------------------------------------------ sending

    private Node encNode(SessionCipher.Encrypted e, int count, String mediaType) {
        Node n = new Node("enc").attr("v", "2").attr("type", e.type == SessionCipher.TYPE_PREKEY ? "pkmsg" : "msg").content(e.data);
        if (count > 0) n.attr("count", Integer.valueOf(count));
        if (mediaType != null) n.attr("mediatype", mediaType);
        return n;
    }

    private String mediaTypeOf(MessageStore.Msg m) {
        if ("image".equals(m.kind)) return "image";
        if ("video".equals(m.kind)) return "video";
        if ("document".equals(m.kind)) return "document";
        if ("sticker".equals(m.kind)) return "sticker";
        if ("audio".equals(m.kind)) {
            Media md = ms.findMedia(m.id);
            return md != null && md.ptt ? "ptt" : "audio";
        }
        return null;
    }

    /** The unpadded waE2E.Message bytes for one of our own stored messages. */
    private byte[] plaintextFor(MessageStore.Msg m) {
        if ("image".equals(m.kind) || "audio".equals(m.kind) || "video".equals(m.kind) || "document".equals(m.kind) || "sticker".equals(m.kind)) {
            Media md = ms.findMedia(m.id);
            if (md == null) return null;
            return "audio".equals(m.kind) ? Messages.audio(md) : "video".equals(m.kind) ? Messages.video(md)
                    : "sticker".equals(m.kind) ? Messages.sticker(md)
                    : "document".equals(m.kind) ? Messages.document(md) : Messages.image(md);
        }
        if ("revoke".equals(m.kind)) return m.text == null ? null : Messages.revoke(m.chat, m.text);
        if ("reaction".equals(m.kind)) {
            int nl = m.text == null ? -1 : m.text.indexOf('\n');
            if (nl < 0) return null;
            String target = m.text.substring(0, nl), emoji = m.text.substring(nl + 1);
            MessageStore.Msg t = ms.findMessage(target);
            if (t == null) return null;
            String participant = null;
            if (m.chat.endsWith("@g.us") && !t.fromMe && t.sender != null) participant = Jid.parse(t.sender).withoutDevice().toString();
            return Messages.reaction(m.chat, target, t.fromMe, participant, emoji, System.currentTimeMillis());
        }
        if (m.text == null) return null;
        if (m.replyId != null) return Messages.reply(m.text, m.replyId, quotedAuthor(m), m.replyText);
        return Messages.text(m.text);
    }

    private Node deviceIdentityNode() {
        byte[] ident = new Pb.Writer().bytes(1, dev.accDetails).bytes(2, dev.accSigKey).bytes(3, dev.accSig).bytes(4, dev.devSig).toBytes();
        return new Node("device-identity").content(ident);
    }

    /** Sends a text message. Stores it first so the UI shows it immediately; updates its status afterwards. */
    public String sendText(String chatStr, String text) { return sendText(chatStr, text, null); }

    private static String clip(String s, int n) { return s == null ? "" : s.length() <= n ? s : s.substring(0, n); }

    /** What to show as the quoted line for one of our stored messages. */
    private static String previewOfStored(MessageStore.Msg q) {
        String t = q.text == null ? "" : q.text;
        String label = null;
        if ("image".equals(q.kind)) label = "Photo";
        else if ("video".equals(q.kind)) label = "Video";
        else if ("audio".equals(q.kind)) label = "Voice message";
        else if ("sticker".equals(q.kind)) label = "Sticker";
        else if ("document".equals(q.kind)) label = "Document";
        if (label == null) return clip(t, 200);
        return t.length() > 0 ? label + ": " + clip(t, 150) : label;
    }

    /** The jid text WhatsApp wants as the author of a quoted message. */
    private String quotedAuthor(MessageStore.Msg m) {
        if ("me".equals(m.replySender)) {
            GroupInfo gi = m.chat.endsWith("@g.us") ? ms.findGroup(m.chat) : null;
            boolean lid = gi != null ? gi.lidMode : m.chat.endsWith("@lid");
            Jid own = lid && ownLid() != null ? ownLid() : ownPn();
            return own.withoutDevice().toString();
        }
        if (m.replySender == null) return null;
        try { return Jid.parse(m.replySender).withoutDevice().toString(); } catch (RuntimeException e) { return m.replySender; }
    }

    public String sendText(String chatStr, String text, String replyToId) {
        long now = System.currentTimeMillis() / 1000;
        MessageStore.Msg m = new MessageStore.Msg();
        m.id = newId();
        m.chat = chatStr;
        m.sender = dev.jid;
        m.fromMe = true;
        m.text = text;
        m.kind = "text";
        m.ts = now;
        m.status = 0;
        if (replyToId != null) {
            MessageStore.Msg q = ms.findMessage(replyToId);
            if (q != null) {
                m.replyId = q.id;
                m.replySender = q.fromMe ? "me" : q.sender;
                m.replyText = previewOfStored(q);
            }
        }
        ms.saveMessage(m);
        ms.touchChat(chatStr, text, now, false);
        events.onMessage(m, false);
        try {
            doSend(m);
        } catch (IOException e) {
            Log.e(TAG, "send failed", e);
            fail(m, e.getMessage());
        } catch (SignalException e) {
            Log.e(TAG, "send failed (encryption)", e);
            fail(m, e.getMessage());
        } catch (RuntimeException e) {
            Log.e(TAG, "send failed (internal)", e);
            fail(m, e.toString());
        }
        return m.id;
    }

    private void fail(MessageStore.Msg m, String why) {
        m.status = -1;
        ms.updateStatus(m.id, -1, why);
        events.onStatus(m.id, -1);
    }

    private void doSend(MessageStore.Msg m) throws IOException, SignalException {
        if (m.chat.endsWith("@g.us")) { doSendGroup(m); return; }
        Jid chat = Jid.parse(m.chat);
        Jid to = chat;
        Jid peerPn = null;
        if (chat.server.equals(Jid.DEFAULT_SERVER)) {
            String lid = ms.lidForPn(chat.user);
            if (lid == null) {
                try { lid = lookupLid(chat); } catch (IOException e) { Log.w(TAG, "LID lookup failed, sending to the phone-number address: " + e.getMessage()); }
            }
            if (lid != null) { peerPn = chat; to = new Jid(lid, Jid.LID_SERVER, 0, 0); }
        } else if (chat.server.equals(Jid.LID_SERVER)) {
            String pn = ms.pnForLid(chat.user);
            if (pn != null) peerPn = new Jid(pn, Jid.DEFAULT_SERVER, 0, 0);
        }
        boolean lidMode = to.server.equals(Jid.LID_SERVER);
        Jid ownBase = (lidMode && ownLid() != null ? ownLid() : ownPn()).withoutDevice();
        List<Jid> users = new ArrayList<Jid>();
        users.add(to.withoutDevice());
        users.add(ownBase);
        List<Jid> devices = getDevices(users);
        Log.i(TAG, "sending " + m.id + " to " + to + " via " + devices.size() + " device(s)");

        List<Jid> targets = new ArrayList<Jid>();
        for (Jid d : devices) {
            if (isOwnDevice(d) && d.user.equals(ownBase.user)) continue;
            if (!targets.contains(d)) targets.add(d);
        }
        if (targets.isEmpty()) throw new IOException("the server returned no devices for " + to);

        List<Jid> missing = new ArrayList<Jid>();
        for (Jid d : targets) if (existingSessionAddress(d) == null) missing.add(d);
        Map<String, PreKeyBundle> bundles = fetchBundles(missing);

        byte[] plain = plaintextFor(m);
        if (plain == null) throw new IOException("nothing to send");
        byte[] dsm = Messages.deviceSent(to.toString(), plain);
        String mt = mediaTypeOf(m);
        List<Node> toNodes = new ArrayList<Node>();
        boolean needIdentity = false;
        for (Jid d : targets) {
            String addr = d.toString();
            String have = existingSessionAddress(d);
            if (have != null) addr = have;
            try {
                synchronized (signalLock) {
                    PreKeyBundle b = have != null ? null : bundles.get(addr);
                    SessionCipher c = new SessionCipher(ms, addr);
                    if (b != null) c.processBundle(b);
                    boolean own = d.user.equals(ownBase.user);
                    SessionCipher.Encrypted e = c.encrypt(Messages.pad(own ? dsm : plain));
                    if (e.type == SessionCipher.TYPE_PREKEY) needIdentity = true;
                    Node enc = encNode(e, 0, mt);
                    if ("reaction".equals(m.kind)) enc.attr("decrypt-fail", "hide");
                    toNodes.add(new Node("to").attr("jid", d).child(enc));
                }
            } catch (SignalException e) {
                Log.w(TAG, "could not encrypt for " + d + ": " + e.getMessage());
            }
        }
        if (toNodes.isEmpty()) throw new SignalException("could not encrypt the message for any device");
        Node msg = new Node("message").attr("id", m.id).attr("type", mt != null ? "media" : "reaction".equals(m.kind) ? "reaction" : "text").attr("to", to.withoutDevice());
        if ("revoke".equals(m.kind) || isRemoval(m)) msg.attr("edit", "7");
        if (peerPn != null) msg.attr("peer_recipient_pn", peerPn.withoutDevice());
        msg.child(new Node("participants").content(toNodes));
        if (needIdentity) msg.child(deviceIdentityNode());
        Node ack = link.request(msg, 40000);
        String err = ack.str("error");
        if (err != null) {
            Log.e(TAG, "server rejected message: " + ack.summary());
            throw new IOException("WhatsApp rejected the message (error " + err + ")");
        }
        long t = parseLong(ack.str("t"), m.ts);
        m.status = 1;
        ms.updateStatus(m.id, 1, null);
        events.onStatus(m.id, 1);
        Log.i(TAG, "message " + m.id + " accepted by server");
    }


    // ------------------------------------------------------------------ groups

    private final ExecutorService groupWorker = Executors.newSingleThreadExecutor(new ThreadFactory() {
        public Thread newThread(Runnable r) { Thread t = new Thread(r, "gwa-groups"); t.setDaemon(true); return t; }
    });
    private final Set<String> groupFetching = new HashSet<String>();

    /** Fetches a group's details in the background (never call fetchGroup from the read loop: it waits for the read loop). */
    private void fetchGroupLater(final String jid) {
        synchronized (groupFetching) { if (!groupFetching.add(jid)) return; }
        groupWorker.submit(new Runnable() {
            public void run() {
                try { fetchGroup(jid); }
                catch (IOException e) { Log.w(TAG, "could not read group " + jid + ": " + e.getMessage()); }
                catch (RuntimeException e) { Log.e(TAG, "group info crashed for " + jid, e); }
                finally { synchronized (groupFetching) { groupFetching.remove(jid); } }
            }
        });
    }

    private static String attrJidText(Node n, String k) {
        String v = n.str(k);
        return v != null && v.indexOf('@') > 0 ? v : null;
    }

    private GroupInfo parseGroup(Node g) {
        GroupInfo gi = new GroupInfo();
        String id = g.str("id");
        if (id == null) return null;
        gi.jid = id.indexOf('@') > 0 ? id : id + "@g.us";
        gi.subject = g.str("subject") == null ? "" : g.str("subject");
        gi.lidMode = "lid".equals(g.str("addressing_mode"));
        for (Node p : g.children()) {
            if (!p.tag.equals("participant")) continue;
            Jid j = p.jid("jid");
            if (j == null || j.user.length() == 0) continue;
            GroupInfo.Member m = new GroupInfo.Member();
            m.jid = j.withoutDevice().toString();
            String type = p.str("type");
            m.admin = "admin".equals(type) || "superadmin".equals(type);
            String pnText = attrJidText(p, "phone_number"), lidText = attrJidText(p, "lid");
            if (j.server.equals(Jid.LID_SERVER)) {
                m.lid = j.user;
                if (pnText != null) { m.pn = Jid.parse(pnText).user; ms.mapLid(j.user, m.pn); }
            } else {
                m.pn = j.user;
                if (lidText != null) { m.lid = Jid.parse(lidText).user; ms.mapLid(m.lid, j.user); }
            }
            gi.members.add(m);
        }
        return gi;
    }

    /** Asks the server for a group's name and members and remembers them. Blocking. */
    public GroupInfo fetchGroup(String groupJid) throws IOException {
        Node iq = new Node("iq").attr("to", Jid.parse(groupJid)).attr("type", "get").attr("xmlns", "w:g2").attr("id", newId())
                .child(new Node("query").attr("request", "interactive"));
        Node r = link.request(iq, 30000);
        if ("error".equals(r.str("type"))) throw new IOException("group info refused: " + r.summary());
        Node g = r.child("group");
        if (g == null) throw new IOException("group info answer had no group");
        GroupInfo gi = parseGroup(g);
        if (gi == null) throw new IOException("group info answer was unreadable");
        ms.saveGroup(gi);
        Log.i(TAG, "group " + gi.jid + " \"" + gi.subject + "\" has " + gi.members.size() + " member(s)" + (gi.lidMode ? " (LID)" : ""));
        return gi;
    }

    /** All groups we are in, so they show up in the chat list even before anyone writes. Blocking. */
    public void listGroups() throws IOException {
        Node iq = new Node("iq").attr("to", "g.us").attr("type", "get").attr("xmlns", "w:g2").attr("id", newId())
                .child(new Node("participating").child(new Node("participants")).child(new Node("description")));
        Node r = link.request(iq, 40000);
        if ("error".equals(r.str("type"))) throw new IOException("group list refused: " + r.summary());
        Node groups = r.child("groups");
        if (groups == null) { Log.i(TAG, "no groups in the answer"); return; }
        int n = 0;
        for (Node g : groups.children()) {
            if (!g.tag.equals("group")) continue;
            GroupInfo gi = parseGroup(g);
            if (gi == null) continue;
            ms.saveGroup(gi);
            ms.touchChat(gi.jid, "", parseLong(g.str("creation"), 0), false);
            n++;
        }
        Log.i(TAG, "you are in " + n + " group(s)");
    }

    /** Name under which our own sender-key chain for this group is stored. */
    private String groupChain(GroupInfo gi) {
        boolean lidMode = gi != null && gi.lidMode && ownLid() != null;
        return gi.jid + "|" + (lidMode ? ownLid() : ownPn());
    }

    private static String adString(Jid j) { return j.user + "." + j.agent + ":" + j.device + "@" + j.server; }

    /** The participant-list hash WhatsApp expects on group messages ("2:" + 6 bytes of SHA-256 over the sorted device list). */
    static String phash(List<Jid> devices) {
        List<String> l = new ArrayList<String>();
        for (Jid d : devices) l.add(adString(d));
        Collections.sort(l);
        StringBuilder sb = new StringBuilder();
        for (String s : l) sb.append(s);
        byte[] h = Hash.sha256(sb.toString().getBytes());
        byte[] six = new byte[6];
        System.arraycopy(h, 0, six, 0, 6);
        return "2:" + Hash.base64(six);
    }

    private static byte[] skdmMessage(String groupJid, byte[] skdm) {
        return new Pb.Writer().message(2, new Pb.Writer().string(1, groupJid).bytes(2, skdm)).toBytes();
    }

    /** Sends one of our stored messages to a group. */
    private void doSendGroup(MessageStore.Msg m) throws IOException, SignalException {
        doSendGroup(m, false);
    }

    private void doSendGroup(MessageStore.Msg m, boolean redistribute) throws IOException, SignalException {
        GroupInfo gi = ms.findGroup(m.chat);
        if (gi == null || gi.members.isEmpty()) gi = fetchGroup(m.chat);
        boolean lidMode = gi.lidMode && ownLid() != null;
        Jid ownBase = (lidMode ? ownLid() : ownPn()).withoutDevice();
        String chain = groupChain(gi);
        List<Jid> users = new ArrayList<Jid>();
        boolean haveSelf = false;
        for (GroupInfo.Member mem : gi.members) {
            Jid u = Jid.parse(mem.jid);
            if (u.user.equals(ownBase.user)) haveSelf = true;
            users.add(u);
        }
        if (!haveSelf) users.add(ownBase);
        List<Jid> devices = getDevices(users);
        if (devices.isEmpty()) throw new IOException("the server returned no devices for the group members");
        Log.i(TAG, "sending " + m.id + " to group " + m.chat + " (" + users.size() + " member(s), " + devices.size() + " device(s))");
        if (redistribute) ms.clearSenderKeySent(m.chat, null);

        byte[] skdm;
        synchronized (signalLock) { skdm = GroupCipher.distributionMessage(ms, chain); }
        byte[] skdmPlain = Messages.pad(skdmMessage(m.chat, skdm));

        List<Jid> targets = new ArrayList<Jid>();
        for (Jid d : devices) {
            if (isOwnDevice(d) && d.user.equals(ownBase.user)) continue;
            if (d.server.equals(Jid.HOSTED_SERVER) || d.server.equals(Jid.HOSTED_LID_SERVER)) continue;
            if (!targets.contains(d) && !ms.senderKeySent(m.chat, d.toString())) targets.add(d);
        }
        List<Jid> missing = new ArrayList<Jid>();
        for (Jid d : targets) if (existingSessionAddress(d) == null) missing.add(d);
        Map<String, PreKeyBundle> bundles = fetchBundles(missing);

        List<Node> toNodes = new ArrayList<Node>();
        List<Jid> distributed = new ArrayList<Jid>();
        boolean needIdentity = false;
        for (Jid d : targets) {
            String addr = d.toString();
            String have = existingSessionAddress(d);
            if (have != null) addr = have;
            try {
                synchronized (signalLock) {
                    PreKeyBundle b = have != null ? null : bundles.get(addr);
                    SessionCipher c = new SessionCipher(ms, addr);
                    if (b != null) c.processBundle(b);
                    SessionCipher.Encrypted e = c.encrypt(skdmPlain);
                    if (e.type == SessionCipher.TYPE_PREKEY) needIdentity = true;
                    toNodes.add(new Node("to").attr("jid", d).child(encNode(e, 0, null)));
                    distributed.add(d);
                }
            } catch (SignalException e) {
                Log.w(TAG, "could not hand the group key to " + d + ": " + e.getMessage());
            }
        }

        byte[] plain = plaintextFor(m);
        if (plain == null) throw new IOException("nothing to send");
        byte[] sk;
        synchronized (signalLock) { sk = GroupCipher.encrypt(ms, chain, Messages.pad(plain)); }
        String mt = mediaTypeOf(m);
        Node msg = new Node("message").attr("id", m.id).attr("type", mt != null ? "media" : "reaction".equals(m.kind) ? "reaction" : "text").attr("to", Jid.parse(m.chat))
                .attr("phash", phash(devices));
        if ("revoke".equals(m.kind) || isRemoval(m)) msg.attr("edit", "7");
        if (!toNodes.isEmpty()) msg.child(new Node("participants").content(toNodes));
        if (needIdentity) msg.child(deviceIdentityNode());
        Node skNode = new Node("enc").attr("v", "2").attr("type", "skmsg").content(sk);
        if (mt != null) skNode.attr("mediatype", mt);
        if ("reaction".equals(m.kind)) skNode.attr("decrypt-fail", "hide");
        msg.child(skNode);
        Node ack = link.request(msg, 60000);
        String err = ack.str("error");
        if (err != null) {
            Log.e(TAG, "server rejected group message: " + ack.summary());
            if (!redistribute && ("479".equals(err) || "421".equals(err) || "409".equals(err))) {
                Log.w(TAG, "retrying with the group key handed to everyone");
                fetchGroup(m.chat);
                doSendGroup(m, true);
                return;
            }
            throw new IOException("WhatsApp rejected the group message (error " + err + ")");
        }
        for (Jid d : distributed) ms.markSenderKeySent(m.chat, d.toString());
        String serverHash = ack.str("phash");
        if (serverHash != null && !serverHash.equals(msg.str("phash"))) {
            Log.i(TAG, "group member list changed (hash " + serverHash + "), refreshing");
            fetchGroupLater(m.chat);
        }
        m.status = 1;
        ms.updateStatus(m.id, 1, null);
        events.onStatus(m.id, 1);
        Log.i(TAG, "group message " + m.id + " accepted by server");
    }

    /** Processes a SenderKeyDistributionMessage (waE2E field 2) from a participant. */
    private void processSkdm(byte[] skdmField, String fallbackGroup, Jid senderEnc) {
        try {
            List<Pb.Field> f = Pb.parse(skdmField);
            byte[] gid = Pb.getBytes(f, 1);
            byte[] key = Pb.getBytes(f, 2);
            String group = gid == null ? fallbackGroup : new String(gid, "UTF-8");
            if (group == null || key == null) return;
            synchronized (signalLock) { GroupCipher.processDistribution(ms, group + "|" + senderEnc, key); }
            Log.i(TAG, "got the group key of " + senderEnc + " for " + group);
        } catch (SignalException e) {
            Log.w(TAG, "bad group key from " + senderEnc + ": " + e.getMessage());
        } catch (java.io.UnsupportedEncodingException e) {
            throw new RuntimeException(e);
        } catch (RuntimeException e) {
            Log.w(TAG, "unreadable group key from " + senderEnc + ": " + e);
        }
    }

    // ------------------------------------------------------------------ receiving

    public void handleMessage(Node n) throws IOException {
        Jid from = n.jid("from");
        String id = n.str("id");
        if (from == null || id == null) { Log.w(TAG, "message without from/id: " + n.summary()); return; }
        if (from.server.equals("broadcast") || from.server.equals("newsletter")) {
            Log.i(TAG, "ignoring " + from.server + " message " + id + " (status/channels are not supported)");
            return;
        }
        final boolean isGroup = from.server.equals("g.us");
        final Jid chatJid = from;           // the conversation (a group, or the other person)
        if (isGroup) {
            Jid part = n.jid("participant");
            if (part == null) { Log.w(TAG, "group message without participant: " + n.summary()); return; }
            from = part;                    // from now on "from" is the person who wrote it
        }
        long t = parseLong(n.str("t"), System.currentTimeMillis() / 1000);
        boolean fromMe = isOwnUser(from);
        Jid chat;
        if (isGroup) {
            chat = chatJid;
            if (from.server.equals(Jid.LID_SERVER)) { Jid pn = n.jid("participant_pn"); if (pn != null) ms.mapLid(from.user, pn.user); }
            else if (from.server.equals(Jid.DEFAULT_SERVER)) { Jid l = n.jid("participant_lid"); if (l != null) ms.mapLid(l.user, from.user); }
            String notify = n.str("notify");
            if (!fromMe && notify != null && notify.length() > 0 && !notify.equals("-")) ms.saveContactName(from.withoutDevice().toString(), notify);
            if (ms.findGroup(chat.toString()) == null) fetchGroupLater(chat.toString());
        } else if (fromMe) {
            Jid rcpt = n.jid("recipient");
            chat = (rcpt != null ? rcpt : from).withoutDevice();
            if (chat.server.equals(Jid.LID_SERVER)) { Jid pn = n.jid("peer_recipient_pn"); if (pn != null) ms.mapLid(chat.user, pn.user); }
            else if (chat.server.equals(Jid.DEFAULT_SERVER)) { Jid l = n.jid("peer_recipient_lid"); if (l != null) ms.mapLid(l.user, chat.user); }
        } else {
            chat = from.withoutDevice();
            if (from.server.equals(Jid.LID_SERVER)) { Jid pn = n.jid("sender_pn"); if (pn != null) ms.mapLid(from.user, pn.user); }
            else if (from.server.equals(Jid.DEFAULT_SERVER)) { Jid l = n.jid("sender_lid"); if (l != null) ms.mapLid(l.user, from.user); }
            String notify = n.str("notify");
            if (notify != null && notify.length() > 0 && !notify.equals("-")) ms.saveContactName(chat.toString(), notify);
        }
        Jid encFrom = encryptionJid(from);
        String chatStr = chat.toString();

        boolean failed = false;
        boolean sawEnc = false;
        List<MessageStore.Msg> got = new ArrayList<MessageStore.Msg>();
        MessageStore.Msg existing = ms.findMessage(id);
        if (!fromMe && existing != null && existing.chat.equals(chatStr) && !"undecryptable".equals(existing.kind)) {
            Log.d(TAG, "already have " + id + ", only acknowledging");
            sendReceipt(n, false);
            return;
        }
        // pairwise enc nodes first (they carry the group key), then the group message itself
        List<Node> encNodes = new ArrayList<Node>();
        for (Node enc : n.children()) if (enc.tag.equals("enc") && !"skmsg".equals(enc.str("type"))) encNodes.add(enc);
        for (Node enc : n.children()) if (enc.tag.equals("enc") && "skmsg".equals(enc.str("type"))) encNodes.add(enc);
        for (Node enc : encNodes) {
            sawEnc = true;
            String type = enc.str("type");
            byte[] data = enc.bytes();
            if (data == null || type == null) continue;
            final boolean groupMsg = type.equals("skmsg");
            if (groupMsg && !isGroup) { Log.i(TAG, "skipping skmsg outside a group in " + id); continue; }
            if (!groupMsg && !type.equals("pkmsg") && !type.equals("msg")) {
                Log.i(TAG, "skipping " + type + " enc in " + id);
                continue;
            }
            byte[] plain = null;
            SignalException lastErr = null;
            List<Jid> cands = new ArrayList<Jid>();
            cands.add(encFrom);
            if (!from.equals(encFrom)) cands.add(from);
            Jid alt = alternateAddress(from);
            if (alt != null && !cands.contains(alt)) cands.add(alt);
            boolean dup = false;
            for (int ci = 0; ci < cands.size() && plain == null && !dup; ci++) {
                String addr = cands.get(ci).toString();
                boolean isPre = type.equals("pkmsg");
                if (!groupMsg && !isPre && !ms.containsSession(addr)) continue;
                try {
                    synchronized (signalLock) {
                        if (groupMsg) plain = GroupCipher.decrypt(ms, chatStr + "|" + addr, data);
                        else {
                            SessionCipher c = new SessionCipher(ms, addr);
                            plain = isPre ? c.decryptPreKey(data) : c.decrypt(data);
                        }
                    }
                    if (ci > 0) Log.i(TAG, "decrypted using alternate address " + addr);
                } catch (SignalException e) {
                    if (e.duplicate) { dup = true; Log.w(TAG, "ignoring duplicate message " + id); }
                    else { lastErr = e; Log.w(TAG, "decrypt " + id + " with " + addr + " (" + type + ") failed: " + e.getMessage()); }
                } catch (RuntimeException e) {
                    lastErr = new SignalException("crash: " + e);
                    Log.e(TAG, "decrypt crashed for " + id, e);
                }
            }
            if (dup) continue;
            if (plain == null) {
                Log.w(TAG, "could not decrypt " + id + " from " + from + " (" + type + ", tried " + cands + "): "
                        + (lastErr == null ? "no session with any address" : lastErr.getMessage()));
                failed = true;
                if (existing == null && !"hide".equals(enc.str("decrypt-fail"))) {
                    MessageStore.Msg ph = new MessageStore.Msg();
                    ph.id = id; ph.chat = chatStr; ph.sender = from.toString(); ph.fromMe = fromMe;
                    ph.text = "[Message couldn't be decrypted - asked the sender to send it again]";
                    ph.kind = "undecryptable"; ph.ts = t; ph.status = fromMe ? 1 : 0;
                    got.add(ph);
                }
                continue;
            }
            if (!"3".equals(enc.str("v"))) plain = Messages.unpad(plain);
            if (fromMe) historySync(plain);
            Messages.Decoded d = Messages.decode(plain);
            if (d.skdm != null) processSkdm(d.skdm, isGroup ? chatStr : null, encFrom);
            Log.i(TAG, "decrypted " + id + " kind=" + d.kind + (d.text != null ? " (" + d.text.length() + " chars)" : ""));
            if ("revoke".equals(d.kind) && d.revokeId != null) {
                MessageStore.Msg tgt = ms.findMessage(d.revokeId);
                if (tgt != null && tgt.chat.equals(chatStr) && !"deleted".equals(tgt.kind)) {
                    ms.markDeleted(d.revokeId);
                    events.onStatus(d.revokeId, tgt.status);
                    Log.i(TAG, "message " + d.revokeId + " was deleted by its sender");
                } else Log.i(TAG, "delete request for unknown message " + d.revokeId);
                continue;
            }
            if ("reaction".equals(d.kind)) {
                if (d.reactionId != null) {
                    String who = fromMe ? "me" : from.withoutDevice().toString();
                    ms.setReaction(d.reactionId, who, d.reactionEmoji, t);
                    MessageStore.Msg tgt = ms.findMessage(d.reactionId);
                    events.onStatus(d.reactionId, tgt == null ? 0 : tgt.status);
                }
                continue;
            }
            String shownText = d.text;
            if (shownText == null) {
                if (d.kind.equals("image") && d.media != null) shownText = d.media.caption == null ? "" : d.media.caption;
                else if (d.kind.equals("image")) shownText = "[Photo - couldn't be read]";
                else if (d.kind.equals("video") && d.media != null) shownText = d.media.caption == null ? "" : d.media.caption;
                else if (d.kind.equals("video")) shownText = "[Video - couldn't be read]";
                else if (d.kind.equals("audio") && d.media != null) shownText = "";
                else if (d.kind.equals("audio")) shownText = "[Audio message - couldn't be read]";
                else if (d.kind.equals("document") && d.media != null) shownText = d.media.caption == null ? "" : d.media.caption;
                else if (d.kind.equals("document")) shownText = "[Document - couldn't be read]";
                else if (d.kind.equals("sticker")) shownText = "";
            }
            if (shownText == null) continue;
            Jid realChat = chat;
            if (fromMe && d.deviceSentDestination != null) {
                try { realChat = Jid.parse(d.deviceSentDestination).withoutDevice(); } catch (RuntimeException ignored) { }
            }
            MessageStore.Msg m = new MessageStore.Msg();
            m.id = id; m.chat = realChat.toString(); m.sender = from.toString(); m.fromMe = fromMe;
            m.text = shownText; m.kind = d.kind; m.ts = t; m.status = fromMe ? 1 : 0;
            if ((d.kind.equals("image") || d.kind.equals("audio") || d.kind.equals("video") || d.kind.equals("document") || d.kind.equals("sticker")) && d.media != null) m.media = d.media;
            if ("sticker".equals(d.kind) && d.media != null) Log.i(TAG, "sticker received: mime=" + d.media.mime + " animated=" + d.media.animated + " " + d.media.width + "x" + d.media.height + " length=" + d.media.length + " url=" + (d.media.url != null) + " path=" + (d.media.directPath != null));
            if (d.replyId != null) {
                m.replyId = d.replyId;
                m.replyText = d.replyPreview == null ? "" : d.replyPreview;
                m.replySender = d.replyParticipant;
                try { if (d.replyParticipant != null && isOwnUser(Jid.parse(d.replyParticipant))) m.replySender = "me"; } catch (RuntimeException ignored) { }
            }
            got.add(m);
        }
        Node unavailable = n.child("unavailable");
        if (!sawEnc && unavailable != null && existing == null) {
            String ut = unavailable.str("type");
            MessageStore.Msg ph = new MessageStore.Msg();
            ph.id = id; ph.chat = chatStr; ph.sender = from.toString(); ph.fromMe = fromMe;
            ph.text = "view_once".equals(ut)
                    ? "[View-once photo - open it on your main phone. WhatsApp doesn't deliver these to linked devices.]"
                    : "[Message not available on linked devices" + (ut != null ? " (" + ut + ")" : "") + " - open it on your phone]";
            ph.kind = "unavailable"; ph.ts = t; ph.status = fromMe ? 1 : 0;
            got.add(ph);
            Log.i(TAG, "message " + id + " is not delivered to linked devices (unavailable type=" + ut + ")");
        }
        for (MessageStore.Msg m : got) {
            MessageStore.Msg already = ms.findMessage(m.id);
            if (already != null && already.chat.equals(m.chat) && !"undecryptable".equals(already.kind)) continue;
            ms.saveMessage(m);
            if (m.media != null) ms.saveMedia(m.id, m.media);
            ms.touchChat(m.chat, lastTextFor(m), m.ts, !m.fromMe);
            events.onMessage(m, !m.fromMe);
        }
        if (failed) sendRetryReceipt(n, from, id);
        else if (sawEnc || n.child("unavailable") != null || n.child("plaintext") != null) sendReceipt(n, fromMe);
    }

    private static String lastTextFor(MessageStore.Msg m) {
        if (m.media != null && "audio".equals(m.media.kind)) return m.media.ptt ? "[Voice message]" : "[Audio]";
        if (m.media != null && "video".equals(m.media.kind)) return "[Video]";
        if (m.media != null && "sticker".equals(m.media.kind)) return "[Sticker]";
        if (m.media != null && "document".equals(m.media.kind)) return "[Document] " + (m.media.fileName == null ? "" : m.media.fileName);
        if (m.media != null && (m.text == null || m.text.length() == 0)) return "[Photo]";
        return m.text;
    }

    private Node baseReceipt(Node n, String id) {
        Node r = new Node("receipt").attr("id", id).attr("to", n.jid("from"));
        if (n.attrs.get("recipient") != null) r.attr("recipient", n.jid("recipient"));
        if (n.attrs.get("participant") != null) r.attr("participant", n.jid("participant"));
        return r;
    }

    private void sendReceipt(Node n, boolean fromMe) {
        try {
            Node r = baseReceipt(n, n.str("id"));
            if (fromMe) r.attr("type", "sender");   // otherwise: a normal delivery receipt (no type)
            link.send(r);
        } catch (IOException e) { Log.w(TAG, "could not send receipt: " + e.getMessage()); }
    }

    private final Set<String> playedSent = new HashSet<String>();

    /** Tells the senders that we have read everything in this chat (they see the blue double tick). Blocking-free: just sends. */
    public void markRead(String chat) {
        List<MessageStore.Msg> pend;
        try { pend = ms.pendingReads(chat); } catch (RuntimeException e) { Log.w(TAG, "could not list unread messages: " + e); return; }
        if (pend.isEmpty()) return;
        boolean group = chat.endsWith("@g.us");
        java.util.LinkedHashMap<String, List<MessageStore.Msg>> bySender = new java.util.LinkedHashMap<String, List<MessageStore.Msg>>();
        for (MessageStore.Msg m : pend) {
            String key;
            try { key = m.sender == null ? chat : Jid.parse(m.sender).withoutDevice().toString(); } catch (RuntimeException e) { key = chat; }
            List<MessageStore.Msg> l = bySender.get(key);
            if (l == null) { l = new ArrayList<MessageStore.Msg>(); bySender.put(key, l); }
            l.add(m);
        }
        int total = 0;
        for (java.util.Map.Entry<String, List<MessageStore.Msg>> e : bySender.entrySet()) {
            List<MessageStore.Msg> all = e.getValue();
            for (int from = 0; from < all.size(); from += 40) {
                List<MessageStore.Msg> part = all.subList(from, Math.min(all.size(), from + 40));
                try {
                    Node r = new Node("receipt").attr("id", part.get(0).id).attr("type", "read")
                            .attr("to", Jid.parse(group ? chat : e.getKey())).attr("t", String.valueOf(part.get(part.size() - 1).ts));
                    if (group) r.attr("participant", Jid.parse(e.getKey()));
                    if (part.size() > 1) {
                        List<Node> items = new ArrayList<Node>();
                        for (int i = 1; i < part.size(); i++) items.add(new Node("item").attr("id", part.get(i).id));
                        r.child(new Node("list").content(items));
                    }
                    link.send(r);
                    List<String> ids = new ArrayList<String>();
                    for (MessageStore.Msg m : part) ids.add(m.id);
                    ms.markReadSent(ids);
                    total += ids.size();
                } catch (IOException ex) {
                    Log.w(TAG, "could not send read receipt: " + ex.getMessage());
                    return;
                } catch (RuntimeException ex) {
                    Log.w(TAG, "read receipt failed: " + ex);
                }
            }
        }
        Log.i(TAG, "told the senders that " + total + " message(s) in " + chat + " were read");
    }

    /** The blue microphone: tell the sender that we played their voice note. */
    public void markPlayed(String msgId) {
        MessageStore.Msg m = ms.findMessage(msgId);
        if (m == null || m.fromMe || !"audio".equals(m.kind)) return;
        synchronized (playedSent) { if (!playedSent.add(msgId)) return; }
        try {
            boolean group = m.chat.endsWith("@g.us");
            String sender = m.sender == null ? m.chat : Jid.parse(m.sender).withoutDevice().toString();
            Node r = new Node("receipt").attr("id", msgId).attr("type", "played").attr("to", Jid.parse(group ? m.chat : sender))
                    .attr("t", String.valueOf(System.currentTimeMillis() / 1000));
            if (group) r.attr("participant", Jid.parse(sender));
            link.send(r);
        } catch (IOException e) { Log.w(TAG, "could not send played receipt: " + e.getMessage()); }
        catch (RuntimeException e) { Log.w(TAG, "played receipt failed: " + e); }
    }

    /** Every delivered stanza (message, receipt, notification, call, status...) must be acknowledged or the server stalls. */
    public void ack(Node n) {
        try {
            Node a = new Node("ack").attr("class", n.tag).attr("id", n.str("id")).attr("to", n.jid("from"));
            if (n.attrs.get("participant") != null) a.attr("participant", n.jid("participant"));
            if (n.attrs.get("recipient") != null) a.attr("recipient", n.jid("recipient"));
            if (!n.tag.equals("message") && n.str("type") != null) a.attr("type", n.str("type"));
            link.send(a);
        } catch (IOException e) { Log.w(TAG, "could not send ack: " + e.getMessage()); }
    }

    private void sendRetryReceipt(Node n, Jid from, String id) {
        int count;
        synchronized (retryCounts) {
            Integer c = retryCounts.get(id);
            count = (c == null ? 0 : c.intValue()) + 1;
            retryCounts.put(id, Integer.valueOf(count));
        }
        if (count >= 5) { Log.w(TAG, "giving up on retries for " + id); return; }
        try {
            Node r = baseReceipt(n, id);
            r.attr("type", "retry");
            r.child(new Node("retry").attr("count", Integer.valueOf(count)).attr("id", id).attr("t", n.str("t")).attr("v", Integer.valueOf(1)));
            r.child(new Node("registration").content(be32(dev.regId)));
            if (count > 1) {
                MessageStore.PreKeyRec k;
                synchronized (signalLock) {
                    k = new MessageStore.PreKeyRec();
                    k.id = Math.max(ms.maxPreKeyId(), 0) + 1;
                    k.priv = Curve25519.clamp(Hash.random(32));
                    k.pub = Curve25519.publicKey(k.priv);
                    List<MessageStore.PreKeyRec> one = new ArrayList<MessageStore.PreKeyRec>();
                    one.add(k);
                    ms.addPreKeys(one);
                    ms.markPreKeysUploaded(k.id);
                }
                r.child(new Node("keys").child(new Node("type").content(new byte[] { 5 }))
                        .child(new Node("identity").content(dev.identityPub))
                        .child(preKeyNode(k)).child(signedPreKeyNode()).child(deviceIdentityNode()));
            }
            link.send(r);
            Log.i(TAG, "sent retry receipt #" + count + " for " + id);
        } catch (IOException e) { Log.w(TAG, "could not send retry receipt: " + e.getMessage()); }
    }

    // ------------------------------------------------------------------ receipts / notifications for us

    public void handleReceipt(Node n) {
        String type = n.str("type");
        if ("retry".equals(type)) { handleRetryRequest(n); return; }
        List<String> ids = new ArrayList<String>();
        if (n.str("id") != null) ids.add(n.str("id"));
        Node list = n.child("list");
        if (list != null) for (Node it : list.children()) if (it.tag.equals("item") && it.str("id") != null) ids.add(it.str("id"));
        Jid from = n.jid("from");
        boolean selfRead = from != null && isOwnUser(from);
        int status = 0;
        if (type == null || type.equals("delivery") || type.equals("inactive") || type.equals("")) status = 2;
        else if (type.equals("read") || type.equals("played")) status = 3;
        else if (type.equals("read-self") || type.equals("sender")) status = 0;
        if (status > 0 && !selfRead) {
            for (String id : ids) {
                MessageStore.Msg m = ms.findMessage(id);
                if (m != null && m.fromMe && m.status >= 0 && m.status < status) {
                    ms.updateStatus(id, status, null);
                    events.onStatus(id, status);
                }
            }
        }
    }

    private void handleRetryRequest(Node n) {
        Node retry = n.child("retry");
        if (retry == null) return;
        String id = retry.str("id");
        int count = (int) parseLong(retry.str("count"), 1);
        Jid sender = n.attrs.get("participant") != null ? n.jid("participant") : n.jid("from");
        forgetDevices(sender.withoutDevice().toString());   // their devices may have changed
        MessageStore.Msg m = ms.findMessage(id);
        if (m == null || !m.fromMe || (!"text".equals(m.kind) && !"reaction".equals(m.kind) && !"image".equals(m.kind) && !"audio".equals(m.kind) && !"video".equals(m.kind) && !"document".equals(m.kind) && !"sticker".equals(m.kind) && !"revoke".equals(m.kind))) { Log.w(TAG, "retry request for unknown message " + id); return; }
        String key = sender + "/" + id;
        synchronized (incomingRetryCounts) {
            Integer c = incomingRetryCounts.get(key);
            int cc = c == null ? 1 : c.intValue() + 1;
            incomingRetryCounts.put(key, Integer.valueOf(cc));
            if (cc >= 6) { Log.w(TAG, "dropping retry request #" + cc + " for " + id); return; }
        }
        try {
            Jid target = encryptionJid(sender);
            PreKeyBundle b = null;
            if (n.child("keys") != null) b = parseBundle(n);
            else if (existingSessionAddress(target) == null || count >= 2) {
                List<Jid> one = new ArrayList<Jid>();
                one.add(sender);
                b = fetchBundles(one).get(sender.toString());
            }
            boolean own = isOwnUser(sender);
            byte[] plain = plaintextFor(m);
            if (plain == null) return;
            if (m.chat.endsWith("@g.us")) {
                // the device lacks our group key: send the message again pairwise, with the key attached
                GroupInfo gi = ms.findGroup(m.chat);
                if (gi == null) gi = fetchGroup(m.chat);
                byte[] skdm;
                synchronized (signalLock) { skdm = GroupCipher.distributionMessage(ms, groupChain(gi)); }
                plain = Hash.concat(plain, skdmMessage(m.chat, skdm));
                ms.markSenderKeySent(m.chat, sender.toString());
            } else if (own) plain = Messages.deviceSent(m.chat, plain);
            SessionCipher.Encrypted e;
            String ta = existingSessionAddress(target);
            if (ta == null) ta = target.toString();
            synchronized (signalLock) {
                SessionCipher c = new SessionCipher(ms, ta);
                if (b != null) c.processBundle(b);
                e = c.encrypt(Messages.pad(plain));
            }
            Node msg = new Node("message").attr("to", n.jid("from")).attr("type", mediaTypeOf(m) != null ? "media" : "text").attr("id", id)
                    .attr("t", Long.valueOf(m.ts)).attr("device_fanout", "false");
            if (n.attrs.get("participant") != null) msg.attr("participant", n.jid("participant"));
            if (n.attrs.get("recipient") != null) msg.attr("recipient", n.jid("recipient"));
            msg.child(encNode(e, count, mediaTypeOf(m)));
            if (e.type == SessionCipher.TYPE_PREKEY) msg.child(deviceIdentityNode());
            link.send(msg);
            Log.i(TAG, "re-sent " + id + " to " + sender + " (retry #" + count + ")");
        } catch (IOException e) {
            Log.w(TAG, "retry resend failed: " + e.getMessage());
        } catch (SignalException e) {
            Log.w(TAG, "retry resend failed: " + e.getMessage());
        }
    }

    public void handleNotification(Node n) {
        String type = n.str("type");
        Log.d(TAG, "notification " + type);
        if ("privacy_token".equals(type)) {
            Node tokens = n.child("tokens");
            if (tokens != null) for (Node t : tokens.children()) {
                if (!t.tag.equals("token") || !"trusted_contact".equals(t.str("type")) || t.bytes() == null) continue;
                Jid who = t.jid("jid") != null ? t.jid("jid") : n.jid("from");
                if (who != null) ms.savePrivacyToken(who.withoutDevice().toString(), t.bytes());
                Jid lid = n.jid("sender_lid");
                if (lid != null) ms.savePrivacyToken(lid.withoutDevice().toString(), t.bytes());
                Jid from = n.jid("from");
                if (from != null) ms.savePrivacyToken(from.withoutDevice().toString(), t.bytes());
            }
            return;
        }
        if ("devices".equals(type)) { forgetDevices(null); Log.i(TAG, "device lists changed, forgetting the cached ones"); return; }
        if ("w:gp2".equals(type)) {
            Jid g = n.jid("from");
            if (g != null && g.server.equals("g.us")) {
                try { fetchGroup(g.toString()); ms.clearSenderKeySent(g.toString(), null); }
                catch (IOException e) { Log.w(TAG, "could not refresh group " + g + ": " + e.getMessage()); }
                MessageStore.Msg info = groupNotice(n, g);
                if (info != null) {
                    ms.saveMessage(info);
                    ms.touchChat(info.chat, info.text, info.ts, false);
                    events.onMessage(info, false);
                }
            }
            return;
        }
        if ("encrypt".equals(type)) {
            Node c = n.child("count");
            if (c != null && parseLong(c.str("value"), 100) < 10) {
                try { uploadPreKeys(40); } catch (IOException e) { Log.w(TAG, "prekey refill failed: " + e.getMessage()); }
            }
        }
    }

    /** A one-line "X changed the subject / added Y" note for the chat, or null if the change isn't worth showing. */
    private MessageStore.Msg groupNotice(Node n, Jid group) {
        String text = null;
        for (Node c : n.children()) {
            String who = null;
            Jid actor = n.jid("participant");
            String actorName = actor == null ? "Someone" : nameOf(actor);
            if (c.tag.equals("subject")) text = actorName + " changed the group name to \"" + (c.str("subject") == null ? "" : c.str("subject")) + "\"";
            else if (c.tag.equals("add") || c.tag.equals("remove") || c.tag.equals("leave")) {
                List<String> names = new ArrayList<String>();
                for (Node p : c.children()) if (p.tag.equals("participant") && p.jid("jid") != null) names.add(nameOf(p.jid("jid")));
                String list = names.isEmpty() ? "someone" : join(names);
                if (c.tag.equals("add")) text = actorName + " added " + list;
                else if (c.tag.equals("remove")) text = actorName + " removed " + list;
                else text = list + " left";
            } else if (c.tag.equals("create")) text = "Group created";
            if (text != null) break;
        }
        if (text == null) return null;
        MessageStore.Msg m = new MessageStore.Msg();
        m.id = "gn-" + n.str("id");
        m.chat = group.toString();
        m.sender = group.toString();
        m.fromMe = true;            // not "unread" and not something to notify about
        m.text = "[" + text + "]";
        m.kind = "notice";
        m.ts = parseLong(n.str("t"), System.currentTimeMillis() / 1000);
        m.status = 0;
        return m;
    }

    private String nameOf(Jid j) {
        if (isOwnUser(j)) return "You";
        String full = j.withoutDevice().toString();
        String name = ms.contactNameOf(full);
        if (name != null && name.length() > 0) return name;
        if (j.server.equals(Jid.LID_SERVER)) {
            String pn = ms.pnForLid(j.user);
            if (pn != null) return "+" + pn;
            return "a member";
        }
        return "+" + j.user;
    }

    private static String join(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < l.size(); i++) { if (i > 0) sb.append(i == l.size() - 1 ? " and " : ", "); sb.append(l.get(i)); }
        return sb.toString();
    }

    // ------------------------------------------------------------------ attachments

    private static final class MediaConn {
        String auth;
        final List<String> hosts = new ArrayList<String>();
        long expires;
    }

    private MediaConn mediaConnCache;

    private synchronized MediaConn mediaConn(boolean force) throws IOException {
        if (!force && mediaConnCache != null && System.currentTimeMillis() < mediaConnCache.expires) return mediaConnCache;
        Node r = link.request(new Node("iq").attr("to", Jid.SERVER).attr("type", "set").attr("xmlns", "w:m")
                .attr("id", newId()).child(new Node("media_conn")), 30000);
        Node mc = r.child("media_conn");
        if (mc == null) throw new IOException("the server did not give media upload details: " + r.summary());
        MediaConn c = new MediaConn();
        c.auth = mc.str("auth");
        long ttl = parseLong(mc.str("ttl"), 300);
        c.expires = System.currentTimeMillis() + Math.max(30, ttl - 20) * 1000L;
        for (Node h : mc.children()) if (h.tag.equals("host") && h.str("hostname") != null) c.hosts.add(h.str("hostname"));
        if (c.auth == null || c.hosts.isEmpty()) throw new IOException("incomplete media details from the server: " + mc.summary());
        mediaConnCache = c;
        return c;
    }

    private static String b64url(byte[] b) { return Hash.base64(b).replace('+', '-').replace('/', '_'); }

    private static String enc(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8"); } catch (java.io.UnsupportedEncodingException e) { throw new RuntimeException(e); }
    }

    /** Minimal JSON string-field extractor (the upload answer is a flat object). */
    static String jsonString(String json, String key) {
        int k = json.indexOf("\"" + key + "\"");
        if (k < 0) return null;
        int c = json.indexOf(':', k);
        if (c < 0) return null;
        int i = c + 1;
        while (i < json.length() && json.charAt(i) == ' ') i++;
        if (i >= json.length() || json.charAt(i) != '"') return null;
        i++;
        StringBuilder sb = new StringBuilder();
        while (i < json.length()) {
            char ch = json.charAt(i++);
            if (ch == '"') return sb.toString();
            if (ch == '\\' && i < json.length()) {
                char e = json.charAt(i++);
                if (e == 'u' && i + 4 <= json.length()) { sb.append((char) Integer.parseInt(json.substring(i, i + 4), 16)); i += 4; }
                else if (e == 'n') sb.append('\n');
                else sb.append(e);
            } else sb.append(ch);
        }
        return null;
    }

    private static String extensionForMime(String mime) {
        if (mime == null) return null;
        if (mime.equals("application/pdf")) return ".pdf";
        if (mime.equals("application/vnd.android.package-archive")) return ".apk";
        if (mime.equals("application/zip")) return ".zip";
        if (mime.equals("text/plain")) return ".txt";
        return null;
    }

    private static String safeName(String id) { return id.replaceAll("[^A-Za-z0-9_-]", "_"); }

    private void upload(MessageStore.Msg m, Media md, File plain) throws IOException {
        final String mmsType = "audio".equals(md.kind) ? "audio" : "video".equals(md.kind) ? "video" : "document".equals(md.kind) ? "document" : "image";   // stickers upload as "image"
        final String keyInfo = "audio".equals(md.kind) ? MediaCrypto.INFO_AUDIO : "video".equals(md.kind) ? MediaCrypto.INFO_VIDEO
                : "document".equals(md.kind) ? MediaCrypto.INFO_DOCUMENT : MediaCrypto.INFO_IMAGE;
        final String progressId = m.id;
        final int[] lastPct = { -1 };
        HttpsClient.Progress prog = new HttpsClient.Progress() {
            public void onBytes(long done, long total) {
                if (total <= 0) return;
                int pct = (int) (done * 100 / total);
                if (pct != lastPct[0]) { lastPct[0] = pct; events.onProgress(progressId, pct); }
            }
        };
        File encFile = new File(mediaDir, safeName(m.id) + ".enc");
        try {
            long t0 = System.currentTimeMillis();
            MediaCrypto.Encrypted e = MediaCrypto.encrypt(plain, encFile, keyInfo);
            md.key = e.mediaKey; md.sha = e.plainSha; md.encSha = e.encSha; md.length = e.plainLength;
            md.keyTimestamp = System.currentTimeMillis() / 1000;
            if ("video".equals(md.kind)) md.sidecar = MediaCrypto.sidecar(encFile, e.mediaKey, keyInfo);
            Log.i(TAG, "encrypted " + e.plainLength + " bytes in " + (System.currentTimeMillis() - t0) + " ms");
            String token = Hash.base64(e.encSha).replace('+', '-').replace('/', '_');
            IOException last = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                MediaConn mc = mediaConn(attempt > 0);
                for (String host : mc.hosts) {
                    String path = "/mms/" + mmsType + "/" + token + "?auth=" + enc(mc.auth) + "&token=" + enc(token);
                    java.util.Map<String, String> h = new java.util.LinkedHashMap<String, String>();
                    h.put("Origin", Config.ORIGIN);
                    h.put("Referer", Config.ORIGIN + "/");
                    h.put("Content-Type", "application/octet-stream");
                    try {
                        HttpsClient.Response r = HttpsClient.request(cfg, "POST", host, path, h, encFile, null, prog);
                        String body = new String(r.body, "UTF-8");
                        if (r.status == 200) {
                            md.url = jsonString(body, "url");
                            md.directPath = jsonString(body, "direct_path");
                            if (md.directPath == null && md.url == null) throw new IOException("upload answer had no link: " + body);
                            Log.i(TAG, "uploaded " + mmsType + " to " + host);
                            return;
                        }
                        last = new IOException("the media server answered HTTP " + r.status + " " + (body.length() > 120 ? body.substring(0, 120) : body));
                        Log.w(TAG, "upload to " + host + " failed: " + last.getMessage());
                        if (r.status == 401 || r.status == 403) break; // auth expired: refresh and retry
                    } catch (IOException ex) {
                        last = ex;
                        Log.w(TAG, "upload to " + host + " failed: " + ex.getMessage());
                    }
                }
            }
            throw last != null ? last : new IOException("upload failed");
        } finally {
            encFile.delete();
            events.onProgress(m.id, -1);
        }
    }

    /** Sends a JPEG image. The file must already be scaled/compressed; thumb is a small JPEG preview. */
    public String sendImage(String chatStr, File jpeg, int w, int h, byte[] thumb, String caption) {
        long now = System.currentTimeMillis() / 1000;
        MessageStore.Msg m = new MessageStore.Msg();
        m.id = newId();
        m.chat = chatStr;
        m.sender = dev.jid;
        m.fromMe = true;
        m.text = caption == null ? "" : caption;
        m.kind = "image";
        m.ts = now;
        m.status = 0;
        Media md = new Media();
        md.caption = m.text; md.width = w; md.height = h; md.thumb = thumb; md.length = jpeg.length();
        md.localPath = jpeg.getPath();
        ms.saveMessage(m);
        ms.saveMedia(m.id, md);
        ms.touchChat(chatStr, m.text.length() == 0 ? "[Photo]" : m.text, now, false);
        events.onMessage(m, false);
        try {
            upload(m, md, jpeg);
            ms.saveMedia(m.id, md);
            doSend(m);
        } catch (IOException e) {
            Log.e(TAG, "image send failed", e);
            fail(m, e.getMessage());
        } catch (SignalException e) {
            Log.e(TAG, "image send failed (encryption)", e);
            fail(m, e.getMessage());
        } catch (RuntimeException e) {
            Log.e(TAG, "image send failed (internal)", e);
            fail(m, e.toString());
        }
        return m.id;
    }

    /** Sends an Ogg Opus voice note recorded on this phone. */
    public String sendAudio(String chatStr, File ogg, int seconds, byte[] waveform) {
        long now = System.currentTimeMillis() / 1000;
        MessageStore.Msg m = new MessageStore.Msg();
        m.id = newId();
        m.chat = chatStr;
        m.sender = dev.jid;
        m.fromMe = true;
        m.text = "";
        m.kind = "audio";
        m.ts = now;
        m.status = 0;
        Media md = new Media();
        md.kind = "audio"; md.mime = "audio/ogg; codecs=opus"; md.ptt = true; md.seconds = seconds; md.waveform = waveform;
        md.length = ogg.length(); md.localPath = ogg.getPath();
        ms.saveMessage(m);
        ms.saveMedia(m.id, md);
        ms.touchChat(chatStr, "[Voice message]", now, false);
        events.onMessage(m, false);
        try {
            upload(m, md, ogg);
            ms.saveMedia(m.id, md);
            doSend(m);
        } catch (IOException e) {
            Log.e(TAG, "voice note send failed", e);
            fail(m, e.getMessage());
        } catch (SignalException e) {
            Log.e(TAG, "voice note send failed (encryption)", e);
            fail(m, e.getMessage());
        } catch (RuntimeException e) {
            Log.e(TAG, "voice note send failed (internal)", e);
            fail(m, e.toString());
        }
        return m.id;
    }

    /** Sends a video file that is already in a format WhatsApp can play (MP4 with H.264/AAC). */
    public String sendVideo(String chatStr, File video, String mime, int seconds, int w, int h, byte[] thumb, String caption) {
        long now = System.currentTimeMillis() / 1000;
        MessageStore.Msg m = new MessageStore.Msg();
        m.id = newId();
        m.chat = chatStr;
        m.sender = dev.jid;
        m.fromMe = true;
        m.text = caption == null ? "" : caption;
        m.kind = "video";
        m.ts = now;
        m.status = 0;
        Media md = new Media();
        md.kind = "video"; md.mime = mime; md.seconds = seconds; md.width = w; md.height = h; md.thumb = thumb;
        md.caption = m.text; md.length = video.length(); md.localPath = video.getPath();
        ms.saveMessage(m);
        ms.saveMedia(m.id, md);
        ms.touchChat(chatStr, "[Video]", now, false);
        events.onMessage(m, false);
        try {
            upload(m, md, video);
            ms.saveMedia(m.id, md);
            doSend(m);
        } catch (IOException e) {
            Log.e(TAG, "video send failed", e);
            fail(m, e.getMessage());
        } catch (SignalException e) {
            Log.e(TAG, "video send failed (encryption)", e);
            fail(m, e.getMessage());
        } catch (RuntimeException e) {
            Log.e(TAG, "video send failed (internal)", e);
            fail(m, e.toString());
        }
        return m.id;
    }

    /** Sends any file (PDF, APK, ...) as a WhatsApp document. */
    public String sendDocument(String chatStr, File file, String fileName, String mime, int pageCount, String caption) {
        long now = System.currentTimeMillis() / 1000;
        MessageStore.Msg m = new MessageStore.Msg();
        m.id = newId();
        m.chat = chatStr;
        m.sender = dev.jid;
        m.fromMe = true;
        m.text = caption == null ? "" : caption;
        m.kind = "document";
        m.ts = now;
        m.status = 0;
        Media md = new Media();
        md.kind = "document"; md.mime = mime == null || mime.length() == 0 ? "application/octet-stream" : mime;
        md.fileName = fileName; md.pageCount = pageCount; md.caption = m.text;
        md.length = file.length(); md.localPath = file.getPath();
        ms.saveMessage(m);
        ms.saveMedia(m.id, md);
        ms.touchChat(chatStr, "[Document] " + fileName, now, false);
        events.onMessage(m, false);
        try {
            upload(m, md, file);
            ms.saveMedia(m.id, md);
            doSend(m);
        } catch (IOException e) {
            Log.e(TAG, "document send failed", e);
            fail(m, e.getMessage());
        } catch (SignalException e) {
            Log.e(TAG, "document send failed (encryption)", e);
            fail(m, e.getMessage());
        } catch (RuntimeException e) {
            Log.e(TAG, "document send failed (internal)", e);
            fail(m, e.toString());
        }
        return m.id;
    }

    /**
     * Delete for everyone: asks WhatsApp to remove one of our messages for all members of the chat.
     * @return null when it was accepted, else a short reason
     */
    public String revoke(String chatStr, String targetId) {
        MessageStore.Msg target = ms.findMessage(targetId);
        if (target == null || !target.fromMe || !target.chat.equals(chatStr)) return "That message can't be deleted for everyone.";
        MessageStore.Msg m = new MessageStore.Msg();
        m.id = newId();
        m.chat = chatStr;
        m.sender = dev.jid;
        m.fromMe = true;
        m.text = targetId;           // what is being revoked
        m.kind = "revoke";
        m.ts = System.currentTimeMillis() / 1000;
        m.status = 0;
        ms.saveMessage(m);
        try {
            doSend(m);
        } catch (IOException e) {
            Log.e(TAG, "delete for everyone failed", e);
            return e.getMessage();
        } catch (SignalException e) {
            Log.e(TAG, "delete for everyone failed (encryption)", e);
            return e.getMessage();
        } catch (RuntimeException e) {
            Log.e(TAG, "delete for everyone failed (internal)", e);
            return e.toString();
        }
        ms.markDeleted(targetId);
        events.onStatus(targetId, 1);
        return null;
    }

    private static boolean isRemoval(MessageStore.Msg m) {
        return "reaction".equals(m.kind) && m.text != null && m.text.endsWith("\n");
    }

    /**
     * React to a message with an emoji; an empty emoji removes our reaction.
     * @return null when it was accepted, else a short reason
     */
    public String react(String chatStr, String targetId, String emoji) {
        MessageStore.Msg target = ms.findMessage(targetId);
        if (target == null) return "That message is no longer here.";
        MessageStore.Msg m = new MessageStore.Msg();
        m.id = newId();
        m.chat = chatStr;
        m.sender = dev.jid;
        m.fromMe = true;
        m.text = targetId + "\n" + emoji;
        m.kind = "reaction";
        m.ts = System.currentTimeMillis() / 1000;
        m.status = 0;
        ms.saveMessage(m);
        try {
            doSend(m);
        } catch (IOException e) {
            Log.e(TAG, "reaction failed", e);
            return e.getMessage();
        } catch (SignalException e) {
            Log.e(TAG, "reaction failed (encryption)", e);
            return e.getMessage();
        } catch (RuntimeException e) {
            Log.e(TAG, "reaction failed (internal)", e);
            return e.toString();
        }
        MessageStore.Msg sent = ms.findMessage(m.id);
        if (sent != null && sent.status < 0) return sent.error == null ? "WhatsApp did not accept it." : sent.error;
        ms.setReaction(targetId, "me", emoji, m.ts);
        events.onStatus(targetId, target.status);
        return null;
    }

    // ------------------------------------------------------------------ profile pictures

    public static final class PicResult {
        public static final int OK = 0, NONE = 1, DENIED = 2;
        public int status;
        public String id;
    }

    private Jid profileTarget(String chat) {
        Jid j = Jid.parse(chat).withoutDevice();
        if (j.server.equals(Jid.LID_SERVER)) {
            String pn = ms.pnForLid(j.user);
            if (pn != null) return new Jid(pn, Jid.DEFAULT_SERVER, 0, 0);
        }
        return j;
    }

    private byte[] tokenFor(Jid target, String chat) {
        byte[] t = ms.privacyToken(target.toString());
        if (t == null) t = ms.privacyToken(chat);
        return t;
    }

    /**
     * Downloads the small profile picture of a contact or group into 'out'.
     * Blocking. NONE = no picture is set, DENIED = they don't let us see it.
     */
    public PicResult fetchProfilePicture(String chat, String existingId, File out) throws IOException {
        Jid target = profileTarget(chat);
        Node pic = new Node("picture").attr("type", "preview").attr("query", "url");
        if (existingId != null && existingId.length() > 0) pic.attr("id", existingId);
        byte[] tok = tokenFor(target, chat);
        if (tok != null) pic.child(new Node("tctoken").content(tok));
        Node iq = new Node("iq").attr("to", "s.whatsapp.net").attr("type", "get").attr("xmlns", "w:profile:picture")
                .attr("target", target).attr("id", newId()).child(pic);
        Node r = link.request(iq, 20000);
        PicResult res = new PicResult();
        if ("error".equals(r.str("type"))) {
            Node e = r.child("error");
            String code = e == null ? "" : e.str("code");
            if ("404".equals(code) || "item-not-found".equals(code)) { res.status = PicResult.NONE; return res; }
            if ("401".equals(code) || "403".equals(code)) { res.status = PicResult.DENIED; return res; }
            throw new IOException("profile picture request failed: " + r.summary());
        }
        Node p = r.child("picture");
        String url = p == null ? null : p.str("url");
        if (url == null) { res.status = PicResult.NONE; return res; }
        res.id = p.str("id");
        int s = url.indexOf("://");
        String rest = s >= 0 ? url.substring(s + 3) : url;
        int slash = rest.indexOf('/');
        String host = slash < 0 ? rest : rest.substring(0, slash);
        String path = slash < 0 ? "/" : rest.substring(slash);
        java.util.Map<String, String> h = new java.util.HashMap<String, String>();
        h.put("Origin", "https://web.whatsapp.com");
        h.put("Referer", "https://web.whatsapp.com/");
        File tmp = new File(out.getPath() + ".part");
        HttpsClient.Response resp = HttpsClient.request(cfg, "GET", host, path, h, null, tmp, null);
        if (resp.status != 200) { tmp.delete(); throw new IOException("profile picture download answered " + resp.status); }
        if (out.exists()) out.delete();
        if (!tmp.renameTo(out)) throw new IOException("could not save the profile picture");
        res.status = PicResult.OK;
        return res;
    }

    /** Sends a ready-made 512x512 WebP sticker. */
    public String sendSticker(String chatStr, File webp, int width, int height, boolean animated) {
        long now = System.currentTimeMillis() / 1000;
        MessageStore.Msg m = new MessageStore.Msg();
        m.id = newId();
        m.chat = chatStr;
        m.sender = dev.jid;
        m.fromMe = true;
        m.text = "";
        m.kind = "sticker";
        m.ts = now;
        m.status = 0;
        Media md = new Media();
        md.kind = "sticker"; md.mime = "image/webp";
        md.width = width; md.height = height; md.animated = animated;
        md.length = webp.length(); md.localPath = webp.getPath();
        ms.saveMessage(m);
        ms.saveMedia(m.id, md);
        ms.touchChat(chatStr, "[Sticker]", now, false);
        events.onMessage(m, false);
        try {
            upload(m, md, webp);
            ms.saveMedia(m.id, md);
            doSend(m);
        } catch (IOException e) {
            Log.e(TAG, "sticker send failed", e);
            fail(m, e.getMessage());
        } catch (SignalException e) {
            Log.e(TAG, "sticker send failed (encryption)", e);
            fail(m, e.getMessage());
        } catch (RuntimeException e) {
            Log.e(TAG, "sticker send failed (internal)", e);
            fail(m, e.toString());
        }
        return m.id;
    }

    /** A file name that is safe to create on the SD card: no path parts, no odd characters, never empty. */
    public static String safeFileName(String name, String fallback) {
        if (name == null) name = "";
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) name = name.substring(slash + 1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 32 || c == '/' || c == '\\' || c == ':' || c == '*' || c == '?' || c == '"' || c == '<' || c == '>' || c == '|') sb.append('_');
            else sb.append(c);
        }
        String s = sb.toString().trim();
        while (s.startsWith(".")) s = s.substring(1);
        if (s.length() > 120) {
            int dot = s.lastIndexOf('.');
            String ext = dot > 0 && s.length() - dot <= 10 ? s.substring(dot) : "";
            s = s.substring(0, 120 - ext.length()) + ext;
        }
        return s.length() == 0 ? fallback : s;
    }

    private static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            f = new File(dir, base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
        return new File(dir, base + "-" + System.currentTimeMillis() + ext);
    }

    /** Downloads and decrypts an image attachment. Blocking: call from a background thread. */
    public File downloadImage(String msgId) throws IOException { return downloadMedia(msgId); }

    public File downloadMedia(String msgId) throws IOException {
        Media md = ms.findMedia(msgId);
        if (md == null) throw new IOException("no attachment details stored for this message");
        if (md.localPath != null && new File(md.localPath).exists()) return new File(md.localPath);
        if (md.key == null || md.key.length != 32) throw new IOException("the attachment has no decryption key");
        File encFile = new File(mediaDir, safeName(msgId) + ".dl");
        boolean audio = "audio".equals(md.kind);
        boolean video = "video".equals(md.kind);
        boolean document = "document".equals(md.kind);
        boolean sticker = "sticker".equals(md.kind);
        String ext = sticker ? ".webp" : document ? "" : video ? (md.mime != null && md.mime.indexOf("3gpp") >= 0 ? ".3gp" : md.mime != null && md.mime.indexOf("quicktime") >= 0 ? ".mov" : ".mp4")
                : audio ? (md.mime != null && md.mime.indexOf("ogg") >= 0 ? ".ogg" : md.mime != null && md.mime.indexOf("mpeg") >= 0 ? ".mp3" : md.mime != null && md.mime.indexOf("amr") >= 0 ? ".amr" : ".m4a") : ".jpg";
        String mmsType = video ? "video" : audio ? "audio" : document ? "document" : "image";
        File dir = video && videoDir != null ? videoDir : document && docDir != null ? docDir : sticker && stickerDir != null ? stickerDir : mediaDir;
        File out;
        if (document) {
            String fn = safeFileName(md.fileName, "document-" + safeName(msgId));
            if (fn.indexOf('.') < 0) { String x = extensionForMime(md.mime); if (x != null) fn = fn + x; }
            out = uniqueFile(dir, fn);
        } else out = new File(dir, safeName(msgId) + ext);
        try {
            List<String[]> targets = new ArrayList<String[]>(); // {host, pathAndQuery}
            if (md.directPath != null && md.directPath.startsWith("/")) {
                String hash = md.encSha == null ? "" : b64url(md.encSha);
                MediaConn mc = mediaConn(false);
                for (String host : mc.hosts)
                    targets.add(new String[] { host, md.directPath + "&hash=" + hash + "&mms-type=" + mmsType + "&__wa-mms=" });
            }
            if (md.url != null && md.url.startsWith("https://")) {
                String rest = md.url.substring(8);
                int slash = rest.indexOf('/');
                if (slash > 0) targets.add(new String[] { rest.substring(0, slash), rest.substring(slash) });
            }
            if (targets.isEmpty()) throw new IOException("the attachment has no download link");
            IOException last = null;
            boolean got = false;
            final String dlId = msgId;
            final int[] lastDl = { -1 };
            HttpsClient.Progress dlProg = new HttpsClient.Progress() {
                public void onBytes(long done, long total) {
                    if (total <= 0) return;
                    int pct = (int) (done * 100 / total);
                    if (pct != lastDl[0]) { lastDl[0] = pct; events.onProgress(dlId, pct); }
                }
            };
            java.util.Map<String, String> h = new java.util.LinkedHashMap<String, String>();
            h.put("Origin", Config.ORIGIN);
            h.put("Referer", Config.ORIGIN + "/");
            for (String[] t : targets) {
                String host = t[0], path = t[1];
                try {
                    for (int redirects = 0; redirects < 3; redirects++) {
                        HttpsClient.Response r = HttpsClient.request(cfg, "GET", host, path, h, null, encFile, dlProg);
                        if (r.status == 200) { got = true; break; }
                        if (r.status >= 300 && r.status < 400 && r.location != null && r.location.startsWith("https://")) {
                            String rest = r.location.substring(8);
                            int slash = rest.indexOf('/');
                            if (slash > 0) { host = rest.substring(0, slash); path = rest.substring(slash); continue; }
                        }
                        last = new IOException("the media server answered HTTP " + r.status);
                        break;
                    }
                    if (got) break;
                } catch (IOException ex) {
                    last = ex;
                    Log.w(TAG, "download from " + host + " failed: " + ex.getMessage());
                }
            }
            if (!got) throw last != null ? last : new IOException("download failed");
            byte[] sha = MediaCrypto.decrypt(encFile, out, md.key, md.encSha, video ? MediaCrypto.INFO_VIDEO : audio ? MediaCrypto.INFO_AUDIO : document ? MediaCrypto.INFO_DOCUMENT : MediaCrypto.INFO_IMAGE);
            if (md.sha != null && !Hash.equal(sha, md.sha)) Log.w(TAG, "decrypted attachment checksum differs from the advertised one");
            ms.setMediaPath(msgId, out.getPath());
            Log.i(TAG, "downloaded " + md.kind + " " + msgId + " (" + out.length() + " bytes)");
            return out;
        } finally {
            encFile.delete();
            events.onProgress(msgId, -1);
        }
    }
}
