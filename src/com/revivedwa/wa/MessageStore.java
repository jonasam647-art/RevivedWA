package com.revivedwa.wa;

import com.revivedwa.signal.SignalStore;
import java.util.List;

/** Storage the messaging layer needs (SQLite on Android, in-memory in tests). */
public interface MessageStore extends SignalStore {
    final class Msg {
        /** Filled when listing a chat: lines of "who<TAB>emoji", or null. */
        public String reactions;
        public String id, chat, sender, text, kind;
        public boolean fromMe;
        public long ts;          // seconds
        public int status;       // 0 sending, 1 sent, 2 delivered, 3 read, -1 failed
        public String error;
        public Media media;      // transient: set while saving an image message
        /** Set when this message is a reply: the id of the message it answers, who wrote that ("me" for us) and a preview. */
        public String replyId, replySender, replyText;
    }

    final class PreKeyRec {
        public int id;
        public byte[] priv, pub;
    }

    // messages and chats
    boolean messageExists(String chat, String id);
    void saveMessage(Msg m);
    /** Our text messages newer than ts that never reached the server. */
    java.util.List<Msg> unsent(long ts);
    void updateStatus(String id, int status, String error);
    Msg findMessage(String id);
    /** Incoming messages of a chat we have not yet told the sender we read. */
    java.util.List<Msg> pendingReads(String chat);
    /** Deleted for everyone: keep a "this message was deleted" line, drop the content. */
    void markDeleted(String id);
    /** One person's reaction to a message; who is "me" or their jid; an empty emoji removes it. */
    void setReaction(String msgId, String who, String emoji, long ts);
    /** Deleted for me: gone completely. */
    void deleteMessage(String id);
    void markReadSent(java.util.List<String> ids);
    void touchChat(String chat, String lastText, long ts, boolean incoming);

    // attachments
    void saveMedia(String msgId, Media m);
    Media findMedia(String msgId);
    void setMediaPath(String msgId, String path);

    // groups
    void saveGroup(GroupInfo g);
    GroupInfo findGroup(String jid);

    // contacts
    void saveContactName(String jid, String pushName);
    /** The push name or saved name for a user-level jid, or null. */
    String contactNameOf(String jid);
    void mapLid(String lid, String pn);   // user-level jids (no device)
    String lidForPn(String pn);
    String pnForLid(String lid);
    /** "Trusted contact" privacy tokens people send us; WhatsApp wants them back when we ask for a profile picture. */
    byte[] privacyToken(String jid);
    void savePrivacyToken(String jid, byte[] token);

    // one-time prekeys
    int maxPreKeyId();
    void addPreKeys(List<PreKeyRec> keys);
    List<PreKeyRec> pendingPreKeys();
    void markPreKeysUploaded(int maxId);
}
