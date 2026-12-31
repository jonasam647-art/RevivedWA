package com.revivedwa.wa;

import com.revivedwa.crypto.Curve25519;
import com.revivedwa.crypto.Hash;
import com.revivedwa.crypto.Noise;
import com.revivedwa.net.FrameReader;
import com.revivedwa.net.WsClient;
import com.revivedwa.proto.Pb;
import java.io.IOException;
import java.util.List;

/** Runs the Noise XX handshake against the WhatsApp server and returns an encrypted session. */
public final class Handshake {
    private Handshake() {}

    private static final String TAG = "noise";
    public static final byte[] WA_HEADER = { 'W', 'A', 6, Tokens.DICT_VERSION };

    /** Root key that signs WhatsApp's Noise certificate chain. */
    private static final byte[] CERT_ROOT_KEY = Hash.unhex("142375574d0a587166aae71ebe516437c4a28b73e3695c6ce1f7f9545da8ee6b");

    public static final class HandshakeFailure extends IOException {
        public HandshakeFailure(String m) { super(m); }
    }

    /** An encrypted connection: send nodes, read nodes. */
    public static final class Session {
        final WsClient ws;
        final FrameReader reader;
        final Noise.Transport transport;
        private final java.util.LinkedList<byte[]> pending = new java.util.LinkedList<byte[]>();

        Session(WsClient ws, FrameReader reader, Noise.Transport t, List<byte[]> leftover) {
            this.ws = ws; this.reader = reader; this.transport = t;
            pending.addAll(leftover);
        }

        public synchronized void sendNode(Node n) throws IOException {
            byte[] plain = BinaryCodec.encode(n);
            byte[] ct = transport.encrypt(plain);
            ws.sendBinary(frame(ct, null));
        }

        /** Blocks until the next node arrives; null if the server closed the connection. */
        public Node readNode() throws IOException {
            while (true) {
                byte[] f;
                synchronized (pending) { f = pending.isEmpty() ? null : pending.removeFirst(); }
                if (f == null) {
                    byte[] msg = ws.readMessage();
                    if (msg == null) return null;
                    synchronized (pending) { pending.addAll(reader.feed(msg)); }
                    continue;
                }
                byte[] pt = transport.decrypt(f);
                if (pt == null) throw new IOException("could not decrypt a frame from the server");
                byte[] body = unpack(pt);
                return BinaryCodec.decode(body);
            }
        }

        public void close() { ws.close(); }
    }

    static byte[] unpack(byte[] data) throws IOException {
        if (data.length == 0) throw new IOException("empty frame");
        int flags = data[0] & 0xFF;
        byte[] body = new byte[data.length - 1];
        System.arraycopy(data, 1, body, 0, body.length);
        if ((flags & 2) != 0) {
            java.util.zip.Inflater inf = new java.util.zip.Inflater();
            inf.setInput(body);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            try {
                while (!inf.finished()) {
                    int n = inf.inflate(buf);
                    if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                    out.write(buf, 0, n);
                }
            } catch (java.util.zip.DataFormatException e) {
                throw new IOException("bad compressed frame: " + e.getMessage());
            } finally { inf.end(); }
            return out.toByteArray();
        }
        return body;
    }

    static byte[] frame(byte[] data, byte[] header) {
        int hl = header == null ? 0 : header.length;
        byte[] out = new byte[hl + 3 + data.length];
        if (hl > 0) System.arraycopy(header, 0, out, 0, hl);
        out[hl] = (byte) (data.length >> 16);
        out[hl + 1] = (byte) (data.length >> 8);
        out[hl + 2] = (byte) data.length;
        System.arraycopy(data, 0, out, hl + 3, data.length);
        return out;
    }

    private static byte[] readFrame(WsClient ws, FrameReader reader, List<byte[]> spill) throws IOException {
        while (true) {
            byte[] msg = ws.readMessage();
            if (msg == null) throw new HandshakeFailure("the server closed the connection during the handshake");
            List<byte[]> frames = reader.feed(msg);
            if (!frames.isEmpty()) {
                for (int i = 1; i < frames.size(); i++) spill.add(frames.get(i));
                return frames.get(0);
            }
        }
    }

    /** Step 1+2 only: proves the server speaks WhatsApp's protocol. Used by the diagnostics. */
    public static final class Hello {
        public final Noise noise;
        public final byte[] ephPriv, ephPub;
        public final byte[] serverEphemeral, serverStaticCt, certCt;
        public final FrameReader reader;
        public final List<byte[]> spill;
        Hello(Noise n, byte[] ep, byte[] epub, byte[] se, byte[] ss, byte[] c, FrameReader r, List<byte[]> sp) {
            noise = n; ephPriv = ep; ephPub = epub; serverEphemeral = se; serverStaticCt = ss; certCt = c; reader = r; spill = sp;
        }
    }

    public static Hello hello(WsClient ws) throws IOException {
        byte[] ephPriv = Curve25519.clamp(Hash.random(32));
        byte[] ephPub = Curve25519.publicKey(ephPriv);
        Noise nh = new Noise(WA_HEADER);
        nh.authenticate(ephPub);
        byte[] hello = new Pb.Writer().message(2, new Pb.Writer().bytes(1, ephPub)).toBytes();
        ws.sendBinary(frame(hello, WA_HEADER));
        FrameReader reader = new FrameReader();
        List<byte[]> spill = new java.util.ArrayList<byte[]>();
        byte[] resp = readFrame(ws, reader, spill);
        List<Pb.Field> hm;
        try { hm = Pb.parse(resp); } catch (RuntimeException e) { throw new HandshakeFailure("the server's answer was not a WhatsApp handshake (" + resp.length + " bytes)"); }
        byte[] sh = Pb.getBytes(hm, 3);
        if (sh == null) throw new HandshakeFailure("the server's answer had no ServerHello");
        List<Pb.Field> shf = Pb.parse(sh);
        byte[] se = Pb.getBytes(shf, 1), ss = Pb.getBytes(shf, 2), pay = Pb.getBytes(shf, 3);
        if (se == null || se.length != 32 || ss == null || pay == null) throw new HandshakeFailure("incomplete ServerHello");
        return new Hello(nh, ephPriv, ephPub, se, ss, pay, reader, spill);
    }

    public static Session finish(Hello h, WsClient ws, DeviceStore store, byte[] clientPayload) throws IOException {
        Noise nh = h.noise;
        nh.authenticate(h.serverEphemeral);
        nh.mixSharedSecret(h.ephPriv, h.serverEphemeral);
        byte[] staticPlain = nh.decrypt(h.serverStaticCt);
        if (staticPlain == null || staticPlain.length != 32) throw new HandshakeFailure("could not decrypt the server's key (handshake keys out of sync)");
        nh.mixSharedSecret(h.ephPriv, staticPlain);
        byte[] cert = nh.decrypt(h.certCt);
        if (cert == null) throw new HandshakeFailure("could not decrypt the server certificate");
        String problem = verifyCert(cert, staticPlain);
        if (problem != null) throw new HandshakeFailure("the server certificate did not check out: " + problem);
        Log.d(TAG, "server certificate chain verified");
        byte[] encPub = nh.encrypt(store.noisePub);
        nh.mixSharedSecret(store.noisePriv, h.serverEphemeral);
        byte[] encPayload = nh.encrypt(clientPayload);
        byte[] fin = new Pb.Writer().message(4, new Pb.Writer().bytes(1, encPub).bytes(2, encPayload)).toBytes();
        ws.sendBinary(frame(fin, null));
        Noise.Transport t = nh.finish();
        return new Session(ws, h.reader, t, h.spill);
    }

    /** @return null if the chain is valid, otherwise a short reason */
    static String verifyCert(byte[] certChain, byte[] staticKey) {
        try {
            List<Pb.Field> cc = Pb.parse(certChain);
            byte[] leaf = Pb.getBytes(cc, 1), inter = Pb.getBytes(cc, 2);
            if (leaf == null || inter == null) return "missing parts";
            List<Pb.Field> lf = Pb.parse(leaf), inf = Pb.parse(inter);
            byte[] leafDetails = Pb.getBytes(lf, 1), leafSig = Pb.getBytes(lf, 2);
            byte[] interDetails = Pb.getBytes(inf, 1), interSig = Pb.getBytes(inf, 2);
            if (leafDetails == null || leafSig == null || interDetails == null || interSig == null) return "missing parts";
            if (leafSig.length != 64 || interSig.length != 64) return "bad signature length";
            if (!Curve25519.verify(CERT_ROOT_KEY, interDetails, interSig)) return "intermediate signature invalid";
            List<Pb.Field> id = Pb.parse(interDetails);
            if (Pb.getUint(id, 2, 0) != 0) return "unexpected intermediate issuer";
            byte[] interKey = Pb.getBytes(id, 3);
            if (interKey == null || interKey.length != 32) return "bad intermediate key";
            if (!Curve25519.verify(interKey, leafDetails, leafSig)) return "leaf signature invalid";
            List<Pb.Field> ld = Pb.parse(leafDetails);
            if (Pb.getUint(ld, 2, -1) != Pb.getUint(id, 1, -2)) return "leaf issuer mismatch";
            byte[] leafKey = Pb.getBytes(ld, 3);
            if (!Hash.equal(leafKey, staticKey)) return "certificate key does not match the server key";
            long now = System.currentTimeMillis() / 1000;
            long nb = Pb.getUint(ld, 4, 0), na = Pb.getUint(ld, 5, Long.MAX_VALUE);
            if ((nb != 0 && now < nb) || now > na) Log.w(TAG, "certificate validity window does not include this device's clock - is the date/time on the phone right?");
            return null;
        } catch (RuntimeException e) {
            return "malformed: " + e.getMessage();
        }
    }
}
