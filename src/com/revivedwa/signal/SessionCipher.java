package com.revivedwa.signal;

import com.revivedwa.crypto.Bytes;
import com.revivedwa.crypto.Curve25519;
import com.revivedwa.crypto.Hash;
import com.revivedwa.proto.Pb;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Signal protocol session establishment (X3DH) and Double Ratchet message encryption/decryption. */
public final class SessionCipher {
    public static final int TYPE_MSG = 2;
    public static final int TYPE_PREKEY = 3;
    private static final int MAX_SKIP = 2000;
    private static final int CURRENT_VERSION = 3;

    public static final class Encrypted {
        public final int type;
        public final byte[] data;
        Encrypted(int type, byte[] data) { this.type = type; this.data = data; }
    }

    private final SignalStore store;
    private final String address;

    public SessionCipher(SignalStore store, String address) { this.store = store; this.address = address; }

    // ------------------------------------------------------------------ helpers

    private static byte[] ser(byte[] pub) { return Hash.concat(new byte[] { 5 }, pub); }

    private static byte[] deser(byte[] k) throws SignalException {
        if (k == null || k.length != 33 || k[0] != 5) throw new SignalException("bad public key encoding");
        return Bytes.copyOfRange(k, 1, 33);
    }

    private static byte[] dh(byte[] priv, byte[] pub) { return Curve25519.x25519(priv, pub); }

    private static byte[] ascii(String s) {
        try { return s.getBytes("US-ASCII"); } catch (java.io.UnsupportedEncodingException e) { throw new RuntimeException(e); }
    }

    private static final byte[] ZERO32 = new byte[32];

    private static byte[][] split64(byte[] b) { return new byte[][] { Bytes.copyOfRange(b, 0, 32), Bytes.copyOfRange(b, 32, 64) }; }

    /** @return {newRootKey, chainKey} */
    private static byte[][] createChain(byte[] rootKey, byte[] theirRatchetPub, byte[] ourPriv) {
        byte[] shared = dh(ourPriv, theirRatchetPub);
        return split64(Hash.hkdf(shared, rootKey, ascii("WhisperRatchet"), 64));
    }

    private static SessionState.MsgKey messageKeys(byte[] chainKey, int index) {
        byte[] input = Hash.hmacSha256(chainKey, new byte[] { 1 });
        byte[] okm = Hash.hkdf(input, ZERO32, ascii("WhisperMessageKeys"), 80);
        SessionState.MsgKey k = new SessionState.MsgKey();
        k.index = index;
        k.cipher = Bytes.copyOfRange(okm, 0, 32);
        k.mac = Bytes.copyOfRange(okm, 32, 64);
        k.iv = Bytes.copyOfRange(okm, 64, 80);
        return k;
    }

    private static byte[] nextChainKey(byte[] chainKey) { return Hash.hmacSha256(chainKey, new byte[] { 2 }); }

    private static byte[] mac(byte[] senderId, byte[] receiverId, byte[] macKey, byte[] serialized) {
        return Bytes.copyOf(Hash.hmacSha256(macKey, ser(senderId), ser(receiverId), serialized), 8);
    }

    private static byte[] cbc(boolean enc, byte[] key, byte[] iv, byte[] data) throws SignalException {
        try {
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(enc ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return c.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new SignalException("cipher failure: " + e.getMessage());
        }
    }

    private static byte[] discontinuity() {
        byte[] b = new byte[32];
        Arrays.fill(b, (byte) 0xFF);
        return b;
    }

    private SessionRecord load() throws SignalException {
        byte[] raw = store.loadSession(address);
        return raw == null ? new SessionRecord() : SessionRecord.deserialize(raw);
    }

    // ------------------------------------------------------------------ Alice: build from bundle

    /** Start a session with a remote device using its published prekey bundle. */
    public void processBundle(PreKeyBundle b) throws SignalException {
        if (!Curve25519.verify(b.identity, ser(b.signedPreKey), b.signedPreKeySig))
            throw new SignalException("signed prekey signature is invalid");
        byte[] ourIdPriv = store.identityPriv(), ourIdPub = store.identityPub();
        byte[] baseKeyPriv = Curve25519.clamp(Hash.random(32));
        byte[] baseKeyPub = Curve25519.publicKey(baseKeyPriv);
        byte[] sendPriv = Curve25519.clamp(Hash.random(32));
        byte[] sendPub = Curve25519.publicKey(sendPriv);

        byte[] secrets = Hash.concat(discontinuity(),
                dh(ourIdPriv, b.signedPreKey),
                dh(baseKeyPriv, b.identity),
                dh(baseKeyPriv, b.signedPreKey),
                b.preKey != null ? dh(baseKeyPriv, b.preKey) : new byte[0]);
        byte[][] derived = split64(Hash.hkdf(secrets, ZERO32, ascii("WhisperText"), 64));
        byte[][] sending = createChain(derived[0], b.signedPreKey, sendPriv);

        SessionState s = new SessionState();
        s.version = CURRENT_VERSION;
        s.remoteIdentity = b.identity;
        s.localIdentity = ourIdPub;
        s.addChain(b.signedPreKey, derived[1]);
        s.hasSenderChain = true;
        s.senderRatchetPriv = sendPriv; s.senderRatchetPub = sendPub;
        s.senderChainKey = sending[1]; s.senderChainIndex = 0;
        s.rootKey = sending[0];
        s.hasPending = true;
        s.pendingPreKeyId = b.preKey != null ? b.preKeyId : -1;
        s.pendingSignedPreKeyId = b.signedPreKeyId;
        s.pendingBaseKey = baseKeyPub;
        s.localRegId = store.registrationId();
        s.remoteRegId = b.registrationId;
        s.aliceBaseKey = baseKeyPub;

        SessionRecord r = load();
        r.archiveCurrent();
        r.current = s;
        store.storeSession(address, r.serialize());
    }

    // ------------------------------------------------------------------ encrypt

    public Encrypted encrypt(byte[] plaintext) throws SignalException {
        if (!store.containsSession(address)) throw new SignalException("no session with " + address, false, true);
        SessionRecord r = load();
        SessionState s = r.current;
        if (s == null || !s.hasSenderChain) throw new SignalException("no usable session with " + address, false, true);
        SessionState.MsgKey mk = messageKeys(s.senderChainKey, s.senderChainIndex);
        byte[] ct = cbc(true, mk.cipher, mk.iv, plaintext);
        byte[] body = new Pb.Writer().bytes(1, ser(s.senderRatchetPub)).uint(2, s.senderChainIndex)
                .uint(3, s.previousCounter).bytes(4, ct).toBytes();
        byte[] versioned = Hash.concat(new byte[] { (byte) ((CURRENT_VERSION << 4) | CURRENT_VERSION) }, body);
        byte[] whisper = Hash.concat(versioned, mac(s.localIdentity, s.remoteIdentity, mk.mac, versioned));
        Encrypted out;
        if (s.hasPending) {
            Pb.Writer w = new Pb.Writer();
            if (s.pendingPreKeyId >= 0) w.uint(1, s.pendingPreKeyId);
            w.bytes(2, ser(s.pendingBaseKey)).bytes(3, ser(s.localIdentity)).bytes(4, whisper)
                    .uint(5, s.localRegId).uint(6, s.pendingSignedPreKeyId);
            out = new Encrypted(TYPE_PREKEY, Hash.concat(new byte[] { (byte) ((CURRENT_VERSION << 4) | CURRENT_VERSION) }, w.toBytes()));
        } else {
            out = new Encrypted(TYPE_MSG, whisper);
        }
        s.senderChainKey = nextChainKey(s.senderChainKey);
        s.senderChainIndex++;
        store.storeSession(address, r.serialize());
        return out;
    }

    // ------------------------------------------------------------------ decrypt

    /** Decrypt a type "pkmsg" payload (builds the session if needed). */
    public byte[] decryptPreKey(byte[] data) throws SignalException {
        if (data.length < 2 || ((data[0] & 0xFF) >> 4) != CURRENT_VERSION) throw new SignalException("unsupported prekey message version");
        List<Pb.Field> f = Pb.parse(Bytes.copyOfRange(data, 1, data.length));
        int preKeyId = hasField(f, 1) ? (int) Pb.getUint(f, 1, -1) : -1;
        byte[] baseKey = deser(Pb.getBytes(f, 2));
        byte[] identity = deser(Pb.getBytes(f, 3));
        byte[] whisper = Pb.getBytes(f, 4);
        int regId = (int) Pb.getUint(f, 5, 0);
        int spkId = (int) Pb.getUint(f, 6, 0);
        if (whisper == null) throw new SignalException("prekey message without payload");

        SessionRecord r = load();
        boolean known = false;
        if (r.current != null && r.current.aliceBaseKey != null && Arrays.equals(r.current.aliceBaseKey, baseKey)) known = true;
        for (SessionState p : r.previous) if (p.aliceBaseKey != null && Arrays.equals(p.aliceBaseKey, baseKey)) known = true;
        boolean usedOneTime = false;
        if (!known) {
            byte[] spkPriv = store.signedPreKeyPriv(spkId);
            if (spkPriv == null) throw new SignalException("unknown signed prekey " + spkId);
            byte[] opkPriv = null;
            if (preKeyId >= 0) {
                byte[][] opk = store.loadPreKey(preKeyId);
                if (opk == null) throw new SignalException("unknown one-time prekey " + preKeyId);
                opkPriv = opk[0];
            }
            byte[] ourIdPriv = store.identityPriv();
            byte[] secrets = Hash.concat(discontinuity(),
                    dh(spkPriv, identity),
                    dh(ourIdPriv, baseKey),
                    dh(spkPriv, baseKey),
                    opkPriv != null ? dh(opkPriv, baseKey) : new byte[0]);
            byte[][] derived = split64(Hash.hkdf(secrets, ZERO32, ascii("WhisperText"), 64));
            SessionState s = new SessionState();
            s.version = CURRENT_VERSION;
            s.localIdentity = store.identityPub();
            s.remoteIdentity = identity;
            s.hasSenderChain = true;
            s.senderRatchetPriv = spkPriv;
            s.senderRatchetPub = Curve25519.publicKey(spkPriv);
            s.senderChainKey = derived[1];
            s.senderChainIndex = 0;
            s.rootKey = derived[0];
            s.localRegId = store.registrationId();
            s.remoteRegId = regId;
            s.aliceBaseKey = baseKey;
            r.archiveCurrent();
            r.current = s;
            usedOneTime = preKeyId >= 0;
        }
        byte[] plain = decryptWithRecord(r, whisper);
        store.storeSession(address, r.serialize());
        if (usedOneTime) store.removePreKey(preKeyId);
        return plain;
    }

    private static boolean hasField(List<Pb.Field> f, int n) {
        for (Pb.Field x : f) if (x.number == n) return true;
        return false;
    }

    /** Decrypt a type "msg" payload. */
    public byte[] decrypt(byte[] data) throws SignalException {
        SessionRecord r = load();
        if (r.current == null && r.previous.isEmpty()) throw new SignalException("no session with " + address, false, true);
        byte[] plain = decryptWithRecord(r, data);
        store.storeSession(address, r.serialize());
        return plain;
    }

    private byte[] decryptWithRecord(SessionRecord r, byte[] whisper) throws SignalException {
        SignalException last = null;
        if (r.current != null) {
            SessionState copy = r.current.copy();
            try {
                byte[] p = decryptState(copy, whisper);
                r.current = copy;
                return p;
            } catch (SignalException e) { last = e; if (e.duplicate) throw e; }
        }
        for (int i = 0; i < r.previous.size(); i++) {
            SessionState copy = r.previous.get(i).copy();
            try {
                byte[] p = decryptState(copy, whisper);
                r.previous.remove(i);
                r.archiveCurrent();
                r.current = copy;
                return p;
            } catch (SignalException e) { if (e.duplicate) throw e; if (last == null) last = e; }
        }
        throw last != null ? last : new SignalException("no session", false, true);
    }

    private byte[] decryptState(SessionState s, byte[] whisper) throws SignalException {
        if (whisper.length < 1 + 8) throw new SignalException("message too short");
        int version = (whisper[0] & 0xFF) >> 4;
        if (version != CURRENT_VERSION) throw new SignalException("unsupported message version " + version);
        byte[] body = Bytes.copyOfRange(whisper, 1, whisper.length - 8);
        byte[] theirMac = Bytes.copyOfRange(whisper, whisper.length - 8, whisper.length);
        List<Pb.Field> f = Pb.parse(body);
        byte[] ratchetPub = deser(Pb.getBytes(f, 1));
        int counter = (int) Pb.getUint(f, 2, 0);
        byte[] ct = Pb.getBytes(f, 4);
        if (ct == null) throw new SignalException("message without ciphertext");
        if (!s.hasSenderChain) throw new SignalException("session has no sender chain");

        SessionState.Chain chain = s.findChain(ratchetPub);
        if (chain == null) {
            byte[][] recv = createChain(s.rootKey, ratchetPub, s.senderRatchetPriv);
            byte[] newPriv = Curve25519.clamp(Hash.random(32));
            byte[] newPub = Curve25519.publicKey(newPriv);
            byte[][] sending = createChain(recv[0], ratchetPub, newPriv);
            s.rootKey = sending[0];
            s.addChain(ratchetPub, recv[1]);
            s.previousCounter = Math.max(s.senderChainIndex - 1, 0);
            s.senderRatchetPriv = newPriv;
            s.senderRatchetPub = newPub;
            s.senderChainKey = sending[1];
            s.senderChainIndex = 0;
            chain = s.findChain(ratchetPub);
        }
        SessionState.MsgKey mk = null;
        if (chain.index > counter) {
            for (int i = 0; i < chain.keys.size(); i++) {
                if (chain.keys.get(i).index == counter) { mk = chain.keys.remove(i); break; }
            }
            if (mk == null) throw new SignalException("duplicate or old message (counter " + counter + ", chain at " + chain.index + ")", true, false);
        } else {
            if (counter - chain.index > MAX_SKIP) throw new SignalException("message too far in the future");
            while (chain.index < counter) {
                chain.keys.add(messageKeys(chain.chainKey, chain.index));
                chain.chainKey = nextChainKey(chain.chainKey);
                chain.index++;
                while (chain.keys.size() > MAX_SKIP) chain.keys.remove(0);
            }
            mk = messageKeys(chain.chainKey, chain.index);
            chain.chainKey = nextChainKey(chain.chainKey);
            chain.index++;
        }
        byte[] expect = mac(s.remoteIdentity, s.localIdentity, mk.mac, Bytes.copyOfRange(whisper, 0, whisper.length - 8));
        if (!Hash.equal(expect, theirMac)) throw new SignalException("bad MAC");
        byte[] plain = cbc(false, mk.cipher, mk.iv, ct);
        s.hasPending = false;
        s.pendingBaseKey = null;
        return plain;
    }
}
