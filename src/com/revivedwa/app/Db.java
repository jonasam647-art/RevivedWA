package com.revivedwa.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import com.revivedwa.wa.DeviceStore;
import com.revivedwa.wa.MessageStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.HashMap;

/** SQLite-backed storage: Signal sessions and prekeys, messages, chats, contacts. */
public final class Db extends SQLiteOpenHelper implements MessageStore {
    private final DeviceStore dev;

    public Db(Context c, DeviceStore dev) {
        super(c, "gwa.db", null, 10);
        this.dev = dev;
        getWritableDatabase();
    }

    public void onCreate(SQLiteDatabase d) {
        d.execSQL("CREATE TABLE sessions (addr TEXT PRIMARY KEY, rec BLOB)");
        d.execSQL("CREATE TABLE prekeys (id INTEGER PRIMARY KEY, priv BLOB, pub BLOB, uploaded INTEGER)");
        d.execSQL("CREATE TABLE messages (id TEXT, chat TEXT, sender TEXT, from_me INTEGER, text TEXT, kind TEXT, ts INTEGER, status INTEGER, error TEXT, reply_id TEXT, reply_sender TEXT, reply_text TEXT, PRIMARY KEY (chat, id))");
        d.execSQL("CREATE INDEX messages_id ON messages (id)");
        d.execSQL("CREATE INDEX messages_chat_ts ON messages (chat, ts)");
        d.execSQL("CREATE TABLE chats (jid TEXT PRIMARY KEY, last_text TEXT, last_ts INTEGER, unread INTEGER)");
        d.execSQL("CREATE TABLE contacts (jid TEXT PRIMARY KEY, name TEXT)");
        d.execSQL("CREATE TABLE lids (lid TEXT PRIMARY KEY, pn TEXT)");
        d.execSQL("CREATE INDEX lids_pn ON lids (pn)");
        createMedia(d);
        createGroups(d);
        createReactions(d);
    }

    private static void createReactions(SQLiteDatabase d) {
        d.execSQL("CREATE TABLE IF NOT EXISTS reactions (msg_id TEXT, who TEXT, emoji TEXT, ts INTEGER, PRIMARY KEY (msg_id, who))");
    }

    private static void createGroups(SQLiteDatabase d) {
        d.execSQL("CREATE TABLE IF NOT EXISTS senderkeys (name TEXT PRIMARY KEY, rec BLOB)");
        d.execSQL("CREATE TABLE IF NOT EXISTS skdist (grp TEXT, addr TEXT, PRIMARY KEY (grp, addr))");
        d.execSQL("CREATE TABLE IF NOT EXISTS tctokens (jid TEXT PRIMARY KEY, token BLOB)");
        d.execSQL("CREATE TABLE IF NOT EXISTS groups (jid TEXT PRIMARY KEY, subject TEXT, lid_mode INTEGER, members TEXT, updated INTEGER)");
    }

    private static void createMedia(SQLiteDatabase d) {
        d.execSQL("CREATE TABLE IF NOT EXISTS media (id TEXT PRIMARY KEY, mime TEXT, caption TEXT, url TEXT, direct_path TEXT, "
                + "key BLOB, sha BLOB, encsha BLOB, length INTEGER, w INTEGER, h INTEGER, thumb BLOB, path TEXT, key_ts INTEGER, "
                + "kind TEXT DEFAULT 'image', seconds INTEGER DEFAULT 0, ptt INTEGER DEFAULT 0, waveform BLOB, sidecar BLOB, filename TEXT, pages INTEGER DEFAULT 0)");
    }

    public void onUpgrade(SQLiteDatabase d, int o, int n) {
        if (o < 10) createReactions(d);
        if (o < 2) { createMedia(d); createGroups(d); return; }
        if (o < 4) {
            d.execSQL("ALTER TABLE media ADD COLUMN kind TEXT DEFAULT 'image'");
            d.execSQL("ALTER TABLE media ADD COLUMN seconds INTEGER DEFAULT 0");
            d.execSQL("ALTER TABLE media ADD COLUMN ptt INTEGER DEFAULT 0");
            d.execSQL("ALTER TABLE media ADD COLUMN waveform BLOB");
        }
        if (o < 5) d.execSQL("ALTER TABLE media ADD COLUMN sidecar BLOB");
        if (o < 6) {
            d.execSQL("ALTER TABLE media ADD COLUMN filename TEXT");
            d.execSQL("ALTER TABLE media ADD COLUMN pages INTEGER DEFAULT 0");
        }
        if (o < 7) createGroups(d);
        if (o < 9) d.execSQL("CREATE TABLE IF NOT EXISTS tctokens (jid TEXT PRIMARY KEY, token BLOB)");
        if (o < 8) {
            d.execSQL("ALTER TABLE messages ADD COLUMN reply_id TEXT");
            d.execSQL("ALTER TABLE messages ADD COLUMN reply_sender TEXT");
            d.execSQL("ALTER TABLE messages ADD COLUMN reply_text TEXT");
        }
    }

    private SQLiteDatabase w() { return getWritableDatabase(); }

    // ---------------------------------------------------------------- SignalStore
    public synchronized byte[] loadSession(String a) {
        Cursor c = w().rawQuery("SELECT rec FROM sessions WHERE addr=?", new String[] { a });
        try { return c.moveToFirst() ? c.getBlob(0) : null; } finally { c.close(); }
    }

    public synchronized void storeSession(String a, byte[] r) {
        ContentValues v = new ContentValues();
        v.put("addr", a);
        v.put("rec", r);
        w().replace("sessions", null, v);
    }

    public synchronized boolean containsSession(String a) { return loadSession(a) != null; }

    public synchronized void deleteSession(String a) { w().delete("sessions", "addr=?", new String[] { a }); }

    public byte[] identityPriv() { return dev.identityPriv; }
    public byte[] identityPub() { return dev.identityPub; }
    public int registrationId() { return dev.regId; }
    public int signedPreKeyId() { return dev.spkId; }
    public byte[] signedPreKeyPriv(int id) { return id == dev.spkId ? dev.spkPriv : null; }

    public synchronized byte[][] loadPreKey(int id) {
        Cursor c = w().rawQuery("SELECT priv, pub FROM prekeys WHERE id=?", new String[] { String.valueOf(id) });
        try { return c.moveToFirst() ? new byte[][] { c.getBlob(0), c.getBlob(1) } : null; } finally { c.close(); }
    }

    public synchronized void removePreKey(int id) { w().delete("prekeys", "id=?", new String[] { String.valueOf(id) }); }

    // ---------------------------------------------------------------- MessageStore
    public synchronized boolean messageExists(String chat, String id) {
        Cursor c = w().rawQuery("SELECT 1 FROM messages WHERE chat=? AND id=?", new String[] { chat, id });
        try { return c.moveToFirst(); } finally { c.close(); }
    }

    public synchronized void saveMessage(Msg m) {
        ContentValues v = new ContentValues();
        v.put("id", m.id);
        v.put("chat", m.chat);
        v.put("sender", m.sender);
        v.put("from_me", Integer.valueOf(m.fromMe ? 1 : 0));
        v.put("text", m.text);
        v.put("kind", m.kind);
        v.put("ts", Long.valueOf(m.ts));
        v.put("status", Integer.valueOf(m.status));
        v.put("error", m.error);
        v.put("reply_id", m.replyId);
        v.put("reply_sender", m.replySender);
        v.put("reply_text", m.replyText);
        w().replace("messages", null, v);
    }

    public synchronized void updateStatus(String id, int status, String error) {
        ContentValues v = new ContentValues();
        v.put("status", Integer.valueOf(status));
        v.put("error", error);
        w().update("messages", v, "id=?", new String[] { id });
    }

    private static Msg readMsg(Cursor c) {
        Msg m = new Msg();
        m.id = c.getString(0);
        m.chat = c.getString(1);
        m.sender = c.getString(2);
        m.fromMe = c.getInt(3) != 0;
        m.text = c.getString(4);
        m.kind = c.getString(5);
        m.ts = c.getLong(6);
        m.status = c.getInt(7);
        m.error = c.getString(8);
        m.replyId = c.getString(9);
        m.replySender = c.getString(10);
        m.replyText = c.getString(11);
        return m;
    }

    private static final String MSG_COLS = "id, chat, sender, from_me, text, kind, ts, status, error, reply_id, reply_sender, reply_text";

    /** Line for the chat list: what the newest remaining message says. */
    private void fixLastText(String chat) {
        Cursor c = w().rawQuery("SELECT kind, text, ts FROM messages WHERE chat=? AND kind<>'revoke' AND kind<>'reaction' ORDER BY ts DESC, rowid DESC LIMIT 1", new String[] { chat });
        String text = "";
        long ts = 0;
        try {
            if (c.moveToFirst()) {
                String kind = c.getString(0), t = c.getString(1) == null ? "" : c.getString(1);
                ts = c.getLong(2);
                if ("deleted".equals(kind)) text = "This message was deleted";
                else if ("image".equals(kind)) text = t.length() > 0 ? t : "[Photo]";
                else if ("video".equals(kind)) text = "[Video]";
                else if ("audio".equals(kind)) text = "[Voice message]";
                else if ("sticker".equals(kind)) text = "[Sticker]";
                else if ("document".equals(kind)) text = "[Document]";
                else text = t;
            }
        } finally { c.close(); }
        ContentValues v = new ContentValues();
        v.put("last_text", text);
        if (ts > 0) v.put("last_ts", Long.valueOf(ts));
        w().update("chats", v, "jid=?", new String[] { chat });
    }

    /** Removes a whole chat from this phone. */
    public synchronized void deleteChat(String chat) {
        String alias = aliasOf(chat);
        SQLiteDatabase d = w();
        d.beginTransaction();
        try {
            for (String c : new String[] { chat, alias == null ? chat : alias }) {
                d.execSQL("DELETE FROM media WHERE id IN (SELECT id FROM messages WHERE chat=?)", new Object[] { c });
                d.execSQL("DELETE FROM reactions WHERE msg_id IN (SELECT id FROM messages WHERE chat=?)", new Object[] { c });
                d.execSQL("DELETE FROM messages WHERE chat=?", new Object[] { c });
                d.execSQL("DELETE FROM chats WHERE jid=?", new Object[] { c });
            }
            d.setTransactionSuccessful();
        } finally { d.endTransaction(); }
    }

    public synchronized void markDeleted(String id) {
        Msg m = findMessage(id);
        if (m == null) return;
        ContentValues v = new ContentValues();
        v.put("kind", "deleted");
        v.put("text", "");
        v.putNull("reply_id");
        v.putNull("reply_text");
        w().update("messages", v, "id=?", new String[] { id });
        w().delete("media", "id=?", new String[] { id });
        w().delete("reactions", "msg_id=?", new String[] { id });
        fixLastText(m.chat);
    }

    public synchronized void deleteMessage(String id) {
        Msg m = findMessage(id);
        if (m == null) return;
        w().delete("messages", "id=?", new String[] { id });
        w().delete("media", "id=?", new String[] { id });
        w().delete("reactions", "msg_id=?", new String[] { id });
        fixLastText(m.chat);
    }

    public synchronized List<Msg> pendingReads(String chat) {
        String alias = aliasOf(chat);
        Cursor c = w().rawQuery("SELECT " + MSG_COLS + " FROM messages WHERE chat IN (?, ?) AND from_me=0 AND status<5 AND kind<>'notice' ORDER BY ts, rowid",
                new String[] { chat, alias == null ? chat : alias });
        List<Msg> out = new ArrayList<Msg>();
        try { while (c.moveToNext()) out.add(readMsg(c)); } finally { c.close(); }
        return out;
    }

    public synchronized void markReadSent(List<String> ids) {
        SQLiteDatabase d = w();
        d.beginTransaction();
        try {
            for (String id : ids) d.execSQL("UPDATE messages SET status=5 WHERE id=? AND from_me=0", new Object[] { id });
            d.setTransactionSuccessful();
        } finally { d.endTransaction(); }
    }

    public synchronized Msg findMessage(String id) {
        Cursor c = w().rawQuery("SELECT " + MSG_COLS + " FROM messages WHERE id=? LIMIT 1", new String[] { id });
        try { return c.moveToFirst() ? readMsg(c) : null; } finally { c.close(); }
    }

    /** The same person under their other address (phone number <-> LID), if we know it. */
    public synchronized String aliasOf(String chat) {
        int at = chat.indexOf('@');
        if (at <= 0) return null;
        String user = chat.substring(0, at);
        if (chat.endsWith("@lid")) {
            String pn = pnForLid(user);
            return pn == null ? null : pn + "@s.whatsapp.net";
        }
        if (chat.endsWith("@s.whatsapp.net")) {
            String lid = lidForPn(user);
            return lid == null ? null : lid + "@lid";
        }
        return null;
    }

    public synchronized List<Msg> unsent(long ts) {
        Cursor c = w().rawQuery("SELECT " + MSG_COLS + " FROM messages WHERE from_me=1 AND kind IN ('text','image','video','audio','document','sticker') AND status IN (-1,0) AND ts>" + ts + " ORDER BY ts, rowid", null);
        List<Msg> out = new ArrayList<Msg>();
        try { while (c.moveToNext()) out.add(readMsg(c)); } finally { c.close(); }
        return out;
    }

    public synchronized List<Msg> messages(String chat, int limit) {
        String alias = aliasOf(chat);
        Cursor c = w().rawQuery("SELECT " + MSG_COLS + " FROM messages WHERE chat IN (?, ?) AND kind<>'revoke' AND kind<>'reaction' ORDER BY ts DESC, rowid DESC LIMIT " + limit,
                new String[] { chat, alias == null ? chat : alias });
        List<Msg> out = new ArrayList<Msg>();
        try { while (c.moveToNext()) out.add(0, readMsg(c)); } finally { c.close(); }
        Map<String, String> re = new HashMap<String, String>();
        Cursor r = w().rawQuery("SELECT msg_id, who, emoji FROM reactions WHERE msg_id IN (SELECT id FROM messages WHERE chat IN (?, ?)) ORDER BY ts, rowid",
                new String[] { chat, alias == null ? chat : alias });
        try {
            while (r.moveToNext()) {
                String id = r.getString(0), before = re.get(id);
                re.put(id, (before == null ? "" : before) + r.getString(1) + "\t" + r.getString(2) + "\n");
            }
        } finally { r.close(); }
        for (Msg m : out) m.reactions = re.get(m.id);
        return out;
    }

    public synchronized void setReaction(String msgId, String who, String emoji, long ts) {
        if (emoji == null || emoji.length() == 0) {
            w().delete("reactions", "msg_id=? AND who=?", new String[] { msgId, who });
            return;
        }
        ContentValues v = new ContentValues();
        v.put("msg_id", msgId);
        v.put("who", who);
        v.put("emoji", emoji);
        v.put("ts", Long.valueOf(ts));
        w().replace("reactions", null, v);
    }

    public synchronized void touchChat(String chat, String lastText, long ts, boolean incoming) {
        Cursor c = w().rawQuery("SELECT unread, last_ts FROM chats WHERE jid=?", new String[] { chat });
        int unread = 0;
        long lastTs = 0;
        boolean exists = false;
        try {
            if (c.moveToFirst()) { exists = true; unread = c.getInt(0); lastTs = c.getLong(1); }
        } finally { c.close(); }
        ContentValues v = new ContentValues();
        v.put("jid", chat);
        if (!exists || ts >= lastTs) {
            v.put("last_text", lastText);
            v.put("last_ts", Long.valueOf(ts));
        }
        v.put("unread", Integer.valueOf(incoming ? unread + 1 : unread));
        if (exists) w().update("chats", v, "jid=?", new String[] { chat });
        else w().insert("chats", null, v);
    }

    public synchronized void markRead(String chat) {
        ContentValues v = new ContentValues();
        v.put("unread", Integer.valueOf(0));
        w().update("chats", v, "jid=? AND unread>0", new String[] { chat });
        String alias = aliasOf(chat);
        if (alias != null) w().update("chats", v, "jid=? AND unread>0", new String[] { alias });
    }

    public static final class ChatRow {
        public String jid, lastText;
        public long lastTs;
        public int unread;
    }

    public synchronized List<ChatRow> chats() {
        Cursor c = w().rawQuery("SELECT jid, last_text, last_ts, unread FROM chats ORDER BY last_ts DESC", null);
        List<ChatRow> out = new ArrayList<ChatRow>();
        try {
            while (c.moveToNext()) {
                ChatRow r = new ChatRow();
                r.jid = c.getString(0);
                r.lastText = c.getString(1);
                r.lastTs = c.getLong(2);
                r.unread = c.getInt(3);
                out.add(r);
            }
        } finally { c.close(); }
        // one row per person: merge the phone-number and LID versions of the same chat
        List<ChatRow> merged = new ArrayList<ChatRow>();
        java.util.Set<String> used = new java.util.HashSet<String>();
        for (ChatRow r : out) {
            if (used.contains(r.jid)) continue;
            String alias = aliasOf(r.jid);
            ChatRow other = null;
            if (alias != null) for (ChatRow x : out) if (x.jid.equals(alias)) other = x;
            if (other == null) { merged.add(r); used.add(r.jid); continue; }
            ChatRow lidRow = r.jid.endsWith("@lid") ? r : other;
            ChatRow latest = r.lastTs >= other.lastTs ? r : other;
            ChatRow m = new ChatRow();
            m.jid = lidRow.jid;
            m.lastText = latest.lastText;
            m.lastTs = latest.lastTs;
            m.unread = r.unread + other.unread;
            merged.add(m);
            used.add(r.jid);
            used.add(other.jid);
        }
        java.util.Collections.sort(merged, new java.util.Comparator<ChatRow>() {
            public int compare(ChatRow a, ChatRow b) { return a.lastTs < b.lastTs ? 1 : (a.lastTs > b.lastTs ? -1 : 0); }
        });
        return merged;
    }

    public synchronized void saveContactName(String jid, String name) {
        ContentValues v = new ContentValues();
        v.put("jid", jid);
        v.put("name", name);
        w().replace("contacts", null, v);
    }

    public String contactNameOf(String jid) { return contactName(jid); }

    public synchronized String contactName(String jid) {
        Cursor c = w().rawQuery("SELECT name FROM contacts WHERE jid=?", new String[] { jid });
        try { return c.moveToFirst() ? c.getString(0) : null; } finally { c.close(); }
    }

    public synchronized void mapLid(String lid, String pn) {
        ContentValues v = new ContentValues();
        v.put("lid", lid);
        v.put("pn", pn);
        w().replace("lids", null, v);
    }

    public synchronized String lidForPn(String pn) {
        Cursor c = w().rawQuery("SELECT lid FROM lids WHERE pn=? LIMIT 1", new String[] { pn });
        try { return c.moveToFirst() ? c.getString(0) : null; } finally { c.close(); }
    }

    public synchronized String pnForLid(String lid) {
        Cursor c = w().rawQuery("SELECT pn FROM lids WHERE lid=?", new String[] { lid });
        try { return c.moveToFirst() ? c.getString(0) : null; } finally { c.close(); }
    }

    /** Best human-readable name for a chat. */
    public String displayName(String chatJid) {
        if (chatJid.endsWith("@g.us")) {
            com.revivedwa.wa.GroupInfo g = findGroup(chatJid);
            return g != null && g.subject.length() > 0 ? g.subject : "Group";
        }
        String n = contactName(chatJid);
        if (n != null && n.length() > 0) return n;
        int at = chatJid.indexOf('@');
        String user = at > 0 ? chatJid.substring(0, at) : chatJid;
        if (chatJid.endsWith("@lid")) {
            String pn = pnForLid(user);
            if (pn != null) {
                String pnName = contactName(pn + "@s.whatsapp.net");
                if (pnName != null) return pnName;
                return "+" + pn;
            }
            return user;
        }
        return "+" + user;
    }

    // ---------------------------------------------------------------- groups
    public synchronized byte[] loadSenderKey(String name) {
        Cursor c = w().rawQuery("SELECT rec FROM senderkeys WHERE name=?", new String[] { name });
        try { return c.moveToFirst() ? c.getBlob(0) : null; } finally { c.close(); }
    }

    public synchronized void storeSenderKey(String name, byte[] rec) {
        ContentValues v = new ContentValues();
        v.put("name", name);
        v.put("rec", rec);
        w().replace("senderkeys", null, v);
    }

    public synchronized byte[] privacyToken(String jid) {
        Cursor c = w().rawQuery("SELECT token FROM tctokens WHERE jid=?", new String[] { jid });
        try { return c.moveToFirst() ? c.getBlob(0) : null; } finally { c.close(); }
    }

    public synchronized void savePrivacyToken(String jid, byte[] token) {
        ContentValues v = new ContentValues();
        v.put("jid", jid);
        v.put("token", token);
        w().replace("tctokens", null, v);
    }

    public synchronized boolean senderKeySent(String group, String addr) {
        Cursor c = w().rawQuery("SELECT 1 FROM skdist WHERE grp=? AND addr=?", new String[] { group, addr });
        try { return c.moveToFirst(); } finally { c.close(); }
    }

    public synchronized void markSenderKeySent(String group, String addr) {
        ContentValues v = new ContentValues();
        v.put("grp", group);
        v.put("addr", addr);
        w().replace("skdist", null, v);
    }

    public synchronized void clearSenderKeySent(String group, String addr) {
        if (addr == null) w().delete("skdist", "grp=?", new String[] { group });
        else w().delete("skdist", "grp=? AND addr=?", new String[] { group, addr });
    }

    public synchronized void saveGroup(com.revivedwa.wa.GroupInfo g) {
        ContentValues v = new ContentValues();
        v.put("jid", g.jid);
        v.put("subject", g.subject);
        v.put("lid_mode", Integer.valueOf(g.lidMode ? 1 : 0));
        v.put("members", g.encodeMembers());
        v.put("updated", Long.valueOf(System.currentTimeMillis() / 1000));
        w().replace("groups", null, v);
    }

    public synchronized com.revivedwa.wa.GroupInfo findGroup(String jid) {
        Cursor c = w().rawQuery("SELECT subject, lid_mode, members, updated FROM groups WHERE jid=?", new String[] { jid });
        try {
            if (!c.moveToFirst()) return null;
            com.revivedwa.wa.GroupInfo g = new com.revivedwa.wa.GroupInfo();
            g.jid = jid;
            g.subject = c.getString(0) == null ? "" : c.getString(0);
            g.lidMode = c.getInt(1) != 0;
            g.decodeMembers(c.getString(2));
            g.updated = c.getLong(3);
            return g;
        } finally { c.close(); }
    }

    // ---------------------------------------------------------------- attachments
    public synchronized void saveMedia(String msgId, com.revivedwa.wa.Media m) {
        ContentValues v = new ContentValues();
        v.put("id", msgId);
        v.put("mime", m.mime);
        v.put("caption", m.caption);
        v.put("url", m.url);
        v.put("direct_path", m.directPath);
        v.put("key", m.key);
        v.put("sha", m.sha);
        v.put("encsha", m.encSha);
        v.put("length", Long.valueOf(m.length));
        v.put("w", Integer.valueOf(m.width));
        v.put("h", Integer.valueOf(m.height));
        v.put("thumb", m.thumb);
        v.put("path", m.localPath);
        v.put("key_ts", Long.valueOf(m.keyTimestamp));
        v.put("kind", m.kind);
        v.put("seconds", Integer.valueOf(m.seconds));
        v.put("ptt", Integer.valueOf(m.ptt ? 1 : 0));
        v.put("waveform", m.waveform);
        v.put("sidecar", m.sidecar);
        v.put("filename", m.fileName);
        v.put("pages", Integer.valueOf(m.pageCount));
        w().replace("media", null, v);
    }

    public synchronized com.revivedwa.wa.Media findMedia(String msgId) {
        Cursor c = w().rawQuery("SELECT mime, caption, url, direct_path, key, sha, encsha, length, w, h, thumb, path, key_ts, kind, seconds, ptt, waveform, sidecar, filename, pages FROM media WHERE id=?",
                new String[] { msgId });
        try {
            if (!c.moveToFirst()) return null;
            com.revivedwa.wa.Media m = new com.revivedwa.wa.Media();
            m.mime = c.getString(0);
            m.caption = c.getString(1);
            m.url = c.getString(2);
            m.directPath = c.getString(3);
            m.key = c.getBlob(4);
            m.sha = c.getBlob(5);
            m.encSha = c.getBlob(6);
            m.length = c.getLong(7);
            m.width = c.getInt(8);
            m.height = c.getInt(9);
            m.thumb = c.getBlob(10);
            m.localPath = c.getString(11);
            m.keyTimestamp = c.getLong(12);
            m.kind = c.getString(13) == null ? "image" : c.getString(13);
            m.seconds = c.getInt(14);
            m.ptt = c.getInt(15) != 0;
            m.waveform = c.getBlob(16);
            m.sidecar = c.getBlob(17);
            m.fileName = c.getString(18);
            m.pageCount = c.getInt(19);
            return m;
        } finally { c.close(); }
    }

    public synchronized void setMediaPath(String msgId, String path) {
        ContentValues v = new ContentValues();
        v.put("path", path);
        w().update("media", v, "id=?", new String[] { msgId });
    }

    // ---------------------------------------------------------------- prekeys
    public synchronized int maxPreKeyId() {
        Cursor c = w().rawQuery("SELECT MAX(id) FROM prekeys", null);
        try { return c.moveToFirst() && !c.isNull(0) ? c.getInt(0) : 0; } finally { c.close(); }
    }

    public synchronized void addPreKeys(List<PreKeyRec> keys) {
        SQLiteDatabase d = w();
        d.beginTransaction();
        try {
            for (PreKeyRec k : keys) {
                ContentValues v = new ContentValues();
                v.put("id", Integer.valueOf(k.id));
                v.put("priv", k.priv);
                v.put("pub", k.pub);
                v.put("uploaded", Integer.valueOf(0));
                d.replace("prekeys", null, v);
            }
            d.setTransactionSuccessful();
        } finally { d.endTransaction(); }
    }

    public synchronized List<PreKeyRec> pendingPreKeys() {
        Cursor c = w().rawQuery("SELECT id, priv, pub FROM prekeys WHERE uploaded=0 ORDER BY id", null);
        List<PreKeyRec> out = new ArrayList<PreKeyRec>();
        try {
            while (c.moveToNext()) {
                PreKeyRec k = new PreKeyRec();
                k.id = c.getInt(0);
                k.priv = c.getBlob(1);
                k.pub = c.getBlob(2);
                out.add(k);
            }
        } finally { c.close(); }
        return out;
    }

    public synchronized void markPreKeysUploaded(int maxId) {
        ContentValues v = new ContentValues();
        v.put("uploaded", Integer.valueOf(1));
        w().update("prekeys", v, "id<=?", new String[] { String.valueOf(maxId) });
    }

    public synchronized void wipe() {
        SQLiteDatabase d = w();
        d.delete("sessions", null, null);
        d.delete("prekeys", null, null);
        d.delete("messages", null, null);
        d.delete("chats", null, null);
        d.delete("contacts", null, null);
        d.delete("lids", null, null);
        d.delete("media", null, null);
    }
}
