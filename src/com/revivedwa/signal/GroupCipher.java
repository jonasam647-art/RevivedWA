package com.revivedwa.signal;

import com.revivedwa.crypto.Bytes;
import com.revivedwa.crypto.Curve25519;
import com.revivedwa.crypto.Hash;
import com.revivedwa.proto.Pb;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * WhatsApp group encryption (libsignal "sender keys").
 * Each sender in a group has one chain per key id. The key is handed to every other member inside a normal
 * pairwise-encrypted message (SenderKeyDistributionMessage), then each group message is one "skmsg".
 */
public final class GroupCipher {
    private GroupCipher() {}

    private static final int VERSION = 3;
    private static final int MAX_STATES = 5;
    private static final int MAX_SKIP = 2000;
    private static final int MAX_STORED_KEYS = 2000;

    /** One key chain of one sender. */
    static final class State {
        int keyId;
        byte[] chainKey;
        int iteration;               // the next message key to hand out is for this iteration
        byte[] signPub;              // 32 bytes
        byte[] signPriv;             // 32 bytes, only for our own chain
        final LinkedHashMap<Integer, byte[]> skipped = new LinkedHashMap<Integer, byte[]>();
    }

    /** The up-to-5 chains we know for one (group, sender). Newest first. */
    static final class Record {
        final List<State> states = new ArrayList<State>();

        byte[] serialize() {
            try {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                DataOutputStream o = new DataOutputStream(bo);
                o.writeByte(1);
                o.writeByte(states.size());
                for (State s : states) {
                    o.writeInt(s.keyId);
                    o.writeInt(s.iteration);
                    o.writeInt(s.chainKey.length); o.write(s.chainKey);
                    o.writeInt(s.signPub.length); o.write(s.signPub);
                    o.writeInt(s.signPriv == null ? 0 : s.signPriv.length);
                    if (s.signPriv != null) o.write(s.signPriv);
                    o.writeInt(s.skipped.size());
                    for (Map.Entry<Integer, byte[]> e : s.skipped.entrySet()) { o.writeInt(e.getKey().intValue()); o.write(e.getValue()); }
                }
                return bo.toByteArray();
            } catch (IOException e) { throw new RuntimeException(e); }
        }

        static Record parse(byte[] b) throws SignalException {
            Record r = new Record();
            if (b == null) return r;
            try {
                DataInputStream in = new DataInputStream(new ByteArrayInputStream(b));
                if (in.readUnsignedByte() != 1) throw new SignalException("unknown sender key record version");
                int n = in.readUnsignedByte();
                for (int i = 0; i < n; i++) {
                    State s = new State();
                    s.keyId = in.readInt();
                    s.iteration = in.readInt();
                    s.chainKey = new byte[in.readInt()]; in.readFully(s.chainKey);
                    s.signPub = new byte[in.readInt()]; in.readFully(s.signPub);
                    int pl = in.readInt();
                    if (pl > 0) { s.signPriv = new byte[pl]; in.readFully(s.signPriv); }
                    int sk = in.readInt();
                    for (int k = 0; k < sk; k++) { int it = in.readInt(); byte[] seed = new byte[32]; in.readFully(seed); s.skipped.put(Integer.valueOf(it), seed); }
                    r.states.add(s);
                }
                return r;
            } catch (IOException e) { throw new SignalException("corrupt sender key record"); }
        }

        State find(int keyId) {
            for (State s : states) if (s.keyId == keyId) return s;
            return null;
        }

        void add(State s) {
            states.add(0, s);
            while (states.size() > MAX_STATES) states.remove(states.size() - 1);
        }
    }

    // ------------------------------------------------------------------ key schedule

    private static byte[] messageKeySeed(byte[] chainKey) { return Hash.hmacSha256(chainKey, new byte[] { 1 }); }
    private static byte[] nextChainKey(byte[] chainKey) { return Hash.hmacSha256(chainKey, new byte[] { 2 }); }

    /** @return {iv(16), cipherKey(32)} for a message key seed */
    private static byte[][] expand(byte[] seed) {
        byte[] okm = Hash.hkdf(seed, new byte[32], "WhisperGroup".getBytes(), 48);
        byte[] iv = new byte[16], key = new byte[32];
        System.arraycopy(okm, 0, iv, 0, 16);
        System.arraycopy(okm, 16, key, 0, 32);
        return new byte[][] { iv, key };
    }

    private static byte[] aes(boolean enc, byte[] key, byte[] iv, byte[] data) throws SignalException {
        try {
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(enc ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return c.doFinal(data);
        } catch (java.security.GeneralSecurityException e) {
            throw new SignalException("group cipher failure: " + e.getMessage());
        }
    }

    private static byte[] djb(byte[] pub32) {
        byte[] o = new byte[33];
        o[0] = 5;
        System.arraycopy(pub32, 0, o, 1, 32);
        return o;
    }

    private static byte[] unDjb(byte[] k) throws SignalException {
        if (k == null || k.length != 33 || k[0] != 5) throw new SignalException("bad signing key encoding");
        byte[] o = new byte[32];
        System.arraycopy(k, 1, o, 0, 32);
        return o;
    }

    // ------------------------------------------------------------------ distribution

    /**
     * The SenderKeyDistributionMessage for our own chain in this group (creating the chain on first use).
     * Serialized as libsignal does: version byte, then protobuf {id, iteration, chainKey, signingKey}.
     */
    public static synchronized byte[] distributionMessage(SignalStore store, String chainName) throws SignalException {
        Record r = Record.parse(store.loadSenderKey(chainName));
        State s = r.states.isEmpty() ? null : r.states.get(0);
        if (s == null || s.signPriv == null) {
            s = new State();
            s.keyId = 1 + new java.security.SecureRandom().nextInt(0x7FFFFFFE);
            s.chainKey = Hash.random(32);
            s.iteration = 0;
            s.signPriv = Curve25519.clamp(Hash.random(32));
            s.signPub = Curve25519.publicKey(s.signPriv);
            r.add(s);
            store.storeSenderKey(chainName, r.serialize());
        }
        byte[] body = new Pb.Writer().uint(1, s.keyId).uint(2, s.iteration).bytes(3, s.chainKey).bytes(4, djb(s.signPub)).toBytes();
        return Hash.concat(new byte[] { (byte) ((VERSION << 4) | VERSION) }, body);
    }

    /** Stores the chain another member sent us. */
    public static synchronized void processDistribution(SignalStore store, String chainName, byte[] skdm) throws SignalException {
        if (skdm == null || skdm.length < 2) throw new SignalException("empty sender key distribution message");
        if ((skdm[0] & 0xFF) >> 4 != VERSION) throw new SignalException("unsupported sender key version " + ((skdm[0] & 0xFF) >> 4));
        List<Pb.Field> f;
        try { f = Pb.parse(com.revivedwa.crypto.Bytes.copyOfRange(skdm, 1, skdm.length)); }
        catch (RuntimeException e) { throw new SignalException("bad sender key distribution message"); }
        byte[] chain = Pb.getBytes(f, 3);
        byte[] sign = Pb.getBytes(f, 4);
        if (chain == null || chain.length != 32) throw new SignalException("bad chain key");
        State s = new State();
        s.keyId = (int) Pb.getUint(f, 1, 0);
        s.iteration = (int) Pb.getUint(f, 2, 0);
        s.chainKey = chain;
        s.signPub = unDjb(sign);
        Record r = Record.parse(store.loadSenderKey(chainName));
        State old = r.find(s.keyId);
        if (old != null) {
            // already know this chain: keep whichever is further along
            if (old.iteration >= s.iteration) return;
            r.states.remove(old);
        }
        r.add(s);
        store.storeSenderKey(chainName, r.serialize());
    }

    // ------------------------------------------------------------------ encrypt / decrypt

    /** Encrypts for the group with our own chain; the result is the "skmsg" payload (signed). */
    public static synchronized byte[] encrypt(SignalStore store, String chainName, byte[] plaintext) throws SignalException {
        Record r = Record.parse(store.loadSenderKey(chainName));
        if (r.states.isEmpty() || r.states.get(0).signPriv == null) throw new SignalException("no sender key for our own chain yet");
        State s = r.states.get(0);
        byte[] seed = messageKeySeed(s.chainKey);
        byte[][] ivKey = expand(seed);
        byte[] ct = aes(true, ivKey[1], ivKey[0], plaintext);
        int it = s.iteration;
        byte[] body = new Pb.Writer().uint(1, s.keyId).uint(2, it).bytes(3, ct).toBytes();
        byte[] signed = Hash.concat(new byte[] { (byte) ((VERSION << 4) | VERSION) }, body);
        byte[] sig = Curve25519.sign(s.signPriv, signed, Hash.random(64));
        s.chainKey = nextChainKey(s.chainKey);
        s.iteration = it + 1;
        store.storeSenderKey(chainName, r.serialize());
        return Hash.concat(signed, sig);
    }

    public static synchronized byte[] decrypt(SignalStore store, String chainName, byte[] data) throws SignalException {
        if (data == null || data.length < 1 + 64 + 2) throw new SignalException("group message too short");
        if ((data[0] & 0xFF) >> 4 != VERSION) throw new SignalException("unsupported group message version");
        byte[] signed = com.revivedwa.crypto.Bytes.copyOfRange(data, 0, data.length - 64);
        byte[] sig = com.revivedwa.crypto.Bytes.copyOfRange(data, data.length - 64, data.length);
        List<Pb.Field> f;
        try { f = Pb.parse(com.revivedwa.crypto.Bytes.copyOfRange(signed, 1, signed.length)); }
        catch (RuntimeException e) { throw new SignalException("bad group message"); }
        int keyId = (int) Pb.getUint(f, 1, 0);
        int iteration = (int) Pb.getUint(f, 2, 0);
        byte[] ct = Pb.getBytes(f, 3);
        if (ct == null) throw new SignalException("group message has no ciphertext");
        Record r = Record.parse(store.loadSenderKey(chainName));
        State s = r.find(keyId);
        if (s == null) throw new SignalException("no sender key " + keyId + " for " + chainName, false, true);
        if (!Curve25519.verify(s.signPub, signed, sig)) throw new SignalException("group message signature is invalid");
        byte[] seed;
        if (iteration < s.iteration) {
            seed = s.skipped.remove(Integer.valueOf(iteration));
            if (seed == null) throw new SignalException("duplicate or too-old group message (iteration " + iteration + ", chain at " + s.iteration + ")", true, false);
        } else {
            if (iteration - s.iteration > MAX_SKIP) throw new SignalException("group message is too far ahead (" + iteration + " vs " + s.iteration + ")");
            byte[] ck = s.chainKey;
            for (int i = s.iteration; i < iteration; i++) {
                s.skipped.put(Integer.valueOf(i), messageKeySeed(ck));
                ck = nextChainKey(ck);
            }
            seed = messageKeySeed(ck);
            s.chainKey = nextChainKey(ck);
            s.iteration = iteration + 1;
            while (s.skipped.size() > MAX_STORED_KEYS) { java.util.Iterator<Integer> it = s.skipped.keySet().iterator(); it.next(); it.remove(); }
        }
        byte[][] ivKey = expand(seed);
        byte[] plain = aes(false, ivKey[1], ivKey[0], ct);
        store.storeSenderKey(chainName, r.serialize());
        return plain;
    }
}
