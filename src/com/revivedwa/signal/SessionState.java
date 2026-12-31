package com.revivedwa.signal;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** One Double Ratchet state (libsignal-compatible semantics, private serialisation). */
final class SessionState {
    static final class MsgKey {
        int index; byte[] cipher, mac, iv;
    }

    static final class Chain {
        byte[] ratchetPub;
        byte[] chainKey;
        int index;
        final List<MsgKey> keys = new ArrayList<MsgKey>();
    }

    int version = 3;
    byte[] localIdentity, remoteIdentity;
    byte[] rootKey;
    int previousCounter;
    byte[] senderRatchetPriv, senderRatchetPub;
    byte[] senderChainKey;
    int senderChainIndex;
    boolean hasSenderChain;
    final List<Chain> receiverChains = new ArrayList<Chain>();
    boolean hasPending;
    int pendingPreKeyId = -1;
    int pendingSignedPreKeyId;
    byte[] pendingBaseKey;
    int localRegId, remoteRegId;
    byte[] aliceBaseKey;

    Chain findChain(byte[] ratchetPub) {
        for (Chain c : receiverChains) if (java.util.Arrays.equals(c.ratchetPub, ratchetPub)) return c;
        return null;
    }

    void addChain(byte[] ratchetPub, byte[] chainKey) {
        Chain c = new Chain();
        c.ratchetPub = ratchetPub; c.chainKey = chainKey; c.index = 0;
        receiverChains.add(c);
        while (receiverChains.size() > 5) receiverChains.remove(0);
    }

    private static void wb(DataOutputStream o, byte[] b) throws IOException {
        if (b == null) { o.writeInt(-1); return; }
        o.writeInt(b.length); o.write(b);
    }

    private static byte[] rb(DataInputStream i) throws IOException {
        int n = i.readInt();
        if (n < 0) return null;
        byte[] b = new byte[n];
        i.readFully(b);
        return b;
    }

    void write(DataOutputStream o) throws IOException {
        o.writeInt(version);
        wb(o, localIdentity); wb(o, remoteIdentity); wb(o, rootKey);
        o.writeInt(previousCounter);
        o.writeBoolean(hasSenderChain);
        wb(o, senderRatchetPriv); wb(o, senderRatchetPub); wb(o, senderChainKey); o.writeInt(senderChainIndex);
        o.writeInt(receiverChains.size());
        for (Chain c : receiverChains) {
            wb(o, c.ratchetPub); wb(o, c.chainKey); o.writeInt(c.index);
            o.writeInt(c.keys.size());
            for (MsgKey k : c.keys) { o.writeInt(k.index); wb(o, k.cipher); wb(o, k.mac); wb(o, k.iv); }
        }
        o.writeBoolean(hasPending);
        o.writeInt(pendingPreKeyId); o.writeInt(pendingSignedPreKeyId); wb(o, pendingBaseKey);
        o.writeInt(localRegId); o.writeInt(remoteRegId);
        wb(o, aliceBaseKey);
    }

    static SessionState read(DataInputStream i) throws IOException {
        SessionState s = new SessionState();
        s.version = i.readInt();
        s.localIdentity = rb(i); s.remoteIdentity = rb(i); s.rootKey = rb(i);
        s.previousCounter = i.readInt();
        s.hasSenderChain = i.readBoolean();
        s.senderRatchetPriv = rb(i); s.senderRatchetPub = rb(i); s.senderChainKey = rb(i); s.senderChainIndex = i.readInt();
        int n = i.readInt();
        for (int a = 0; a < n; a++) {
            Chain c = new Chain();
            c.ratchetPub = rb(i); c.chainKey = rb(i); c.index = i.readInt();
            int m = i.readInt();
            for (int b = 0; b < m; b++) {
                MsgKey k = new MsgKey();
                k.index = i.readInt(); k.cipher = rb(i); k.mac = rb(i); k.iv = rb(i);
                c.keys.add(k);
            }
            s.receiverChains.add(c);
        }
        s.hasPending = i.readBoolean();
        s.pendingPreKeyId = i.readInt(); s.pendingSignedPreKeyId = i.readInt(); s.pendingBaseKey = rb(i);
        s.localRegId = i.readInt(); s.remoteRegId = i.readInt();
        s.aliceBaseKey = rb(i);
        return s;
    }

    SessionState copy() {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            write(new DataOutputStream(b));
            return read(new DataInputStream(new ByteArrayInputStream(b.toByteArray())));
        } catch (IOException e) { throw new RuntimeException(e); }
    }
}
