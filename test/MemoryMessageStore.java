import com.revivedwa.wa.*;
import java.util.*;

public class MemoryMessageStore extends MemorySignalStore implements MessageStore {
    public final Map<String, Msg> msgs = new LinkedHashMap<String, Msg>();
    public final Map<String, String> lids = new HashMap<String, String>();
    public final Map<String, String> names = new HashMap<String, String>();
    public final List<PreKeyRec> keys = new ArrayList<PreKeyRec>();
    public final Set<Integer> uploaded = new HashSet<Integer>();
    public Set<String> chats = new LinkedHashSet<String>();
    public MemoryMessageStore(DeviceStore d) { this.idPriv = d.identityPriv; this.idPub = d.identityPub; this.regId = d.regId; this.spkId = d.spkId; this.spkPriv = d.spkPriv; this.spkPub = d.spkPub; }
    public final Map<String, Media> medias = new HashMap<String, Media>();
    public final Map<String, GroupInfo> groupsMap = new HashMap<String, GroupInfo>();
    public List<Msg> pendingReads(String chat) {
        List<Msg> out = new ArrayList<Msg>();
        for (Msg m : msgs.values()) if (chat.equals(m.chat) && !m.fromMe && m.status < 5 && !"notice".equals(m.kind)) out.add(m);
        return out;
    }
    public final Map<String, byte[]> tokens = new HashMap<String, byte[]>();
    public byte[] privacyToken(String jid) { return tokens.get(jid); }
    public void savePrivacyToken(String jid, byte[] t) { tokens.put(jid, t); }
    public void markDeleted(String id) { Msg m = msgs.get(id); if (m != null) { m.kind = "deleted"; m.text = ""; } }
    public void deleteMessage(String id) { msgs.remove(id); }
    public void markReadSent(List<String> ids) { for (String id : ids) { Msg m = msgs.get(id); if (m != null && !m.fromMe) m.status = 5; } }
    public void saveGroup(GroupInfo g) { groupsMap.put(g.jid, g); }
    public GroupInfo findGroup(String j) { return groupsMap.get(j); }
    public void saveMedia(String id, Media m) { medias.put(id, m); }
    public Media findMedia(String id) { return medias.get(id); }
    public void setMediaPath(String id, String p) { Media m = medias.get(id); if (m != null) m.localPath = p; }
    public boolean messageExists(String chat, String id) { Msg m = msgs.get(id); return m != null && m.chat.equals(chat); }
    public void saveMessage(Msg m) { msgs.put(m.id, m); }
    public void updateStatus(String id, int s, String e) { Msg m = msgs.get(id); if (m != null) { m.status = s; m.error = e; } }
    public Msg findMessage(String id) { return msgs.get(id); }
    public void touchChat(String chat, String t, long ts, boolean in) { chats.add(chat); }
    public void saveContactName(String jid, String n) { names.put(jid, n); }
    public String contactNameOf(String jid) { return names.get(jid); }
    public void mapLid(String lid, String pn) { lids.put(pn, lid); }
    public String lidForPn(String pn) { return lids.get(pn); }
    public String pnForLid(String lid) { for (Map.Entry<String, String> e : lids.entrySet()) if (e.getValue().equals(lid)) return e.getKey(); return null; }
    public int maxPreKeyId() { int m = 0; for (PreKeyRec k : keys) m = Math.max(m, k.id); return m; }
    public void addPreKeys(List<PreKeyRec> ks) { keys.addAll(ks); for (PreKeyRec k : ks) prekeys.put(k.id, new byte[][] { k.priv, k.pub }); }
    public List<PreKeyRec> pendingPreKeys() { List<PreKeyRec> o = new ArrayList<PreKeyRec>(); for (PreKeyRec k : keys) if (!uploaded.contains(k.id)) o.add(k); return o; }
    public void markPreKeysUploaded(int max) { for (PreKeyRec k : keys) if (k.id <= max) uploaded.add(k.id); }
    public final java.util.Map<String, String> reactions = new java.util.HashMap<String, String>();
    public synchronized void setReaction(String msgId, String who, String emoji, long ts) {
        if (emoji == null || emoji.length() == 0) reactions.remove(msgId + "|" + who);
        else reactions.put(msgId + "|" + who, emoji);
    }
    public java.util.List<Msg> unsent(long ts) { return new java.util.ArrayList<Msg>(); }
}
