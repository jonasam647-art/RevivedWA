import com.revivedwa.crypto.*;
import com.revivedwa.signal.*;
import java.util.*;

public class MemorySignalStore implements SignalStore {
    public byte[] idPriv = Curve25519.clamp(Hash.random(32));
    public byte[] idPub = Curve25519.publicKey(idPriv);
    public int regId = 1 + new Random().nextInt(16000);
    public int spkId = 22;
    public byte[] spkPriv = Curve25519.clamp(Hash.random(32));
    public byte[] spkPub = Curve25519.publicKey(spkPriv);
    public Map<Integer, byte[][]> prekeys = new HashMap<Integer, byte[][]>();
    public Map<String, byte[]> sessions = new HashMap<String, byte[]>();
    public Map<String, byte[]> senderKeys = new HashMap<String, byte[]>();
    public Set<String> senderKeySentTo = new HashSet<String>();
    public byte[] loadSenderKey(String n) { return senderKeys.get(n); }
    public void storeSenderKey(String n, byte[] r) { senderKeys.put(n, r); }
    public boolean senderKeySent(String g, String a) { return senderKeySentTo.contains(g + "|" + a); }
    public void markSenderKeySent(String g, String a) { senderKeySentTo.add(g + "|" + a); }
    public void clearSenderKeySent(String g, String a) {
        if (a != null) { senderKeySentTo.remove(g + "|" + a); return; }
        for (java.util.Iterator<String> i = senderKeySentTo.iterator(); i.hasNext();) if (i.next().startsWith(g + "|")) i.remove();
    }
    public byte[] loadSession(String a) { return sessions.get(a); }
    public void storeSession(String a, byte[] r) { sessions.put(a, r); }
    public boolean containsSession(String a) { return sessions.containsKey(a); }
    public void deleteSession(String a) { sessions.remove(a); }
    public byte[] identityPriv() { return idPriv; }
    public byte[] identityPub() { return idPub; }
    public int registrationId() { return regId; }
    public int signedPreKeyId() { return spkId; }
    public byte[] signedPreKeyPriv(int id) { return id == spkId ? spkPriv : null; }
    public byte[][] loadPreKey(int id) { return prekeys.get(id); }
    public void removePreKey(int id) { prekeys.remove(id); }
}
