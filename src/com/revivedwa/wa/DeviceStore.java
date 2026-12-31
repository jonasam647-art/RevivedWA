package com.revivedwa.wa;

import com.revivedwa.crypto.Curve25519;
import com.revivedwa.crypto.Hash;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/** Everything that identifies this companion device: its keys and, once linked, the account data. */
public final class DeviceStore {
    private static final int MAGIC = 0x47574131; // "GWA1"

    public byte[] noisePriv, noisePub;
    public byte[] identityPriv, identityPub;
    public byte[] spkPriv, spkPub, spkSig;
    public int spkId = 1;
    public int regId;
    public byte[] advSecret;

    // set after pairing
    public String jid = "";
    public String lid = "";
    public String platform = "";
    public String businessName = "";
    public byte[] accDetails = new byte[0], accSig = new byte[0], accSigKey = new byte[0], devSig = new byte[0];

    public static DeviceStore generate() {
        DeviceStore d = new DeviceStore();
        d.noisePriv = Curve25519.clamp(Hash.random(32));
        d.noisePub = Curve25519.publicKey(d.noisePriv);
        d.identityPriv = Curve25519.clamp(Hash.random(32));
        d.identityPub = Curve25519.publicKey(d.identityPriv);
        d.spkPriv = Curve25519.clamp(Hash.random(32));
        d.spkPub = Curve25519.publicKey(d.spkPriv);
        byte[] toSign = Hash.concat(new byte[] { 5 }, d.spkPub);
        d.spkSig = Curve25519.sign(d.identityPriv, toSign, Hash.random(64));
        byte[] r = Hash.random(4);
        d.regId = ((r[0] & 0x7F) << 24) | ((r[1] & 0xFF) << 16) | ((r[2] & 0xFF) << 8) | (r[3] & 0xFF);
        d.advSecret = Hash.random(32);
        return d;
    }

    public boolean isPaired() { return jid.length() > 0; }

    private static void wb(DataOutputStream o, byte[] b) throws IOException { o.writeInt(b.length); o.write(b); }
    private static byte[] rb(DataInputStream i) throws IOException {
        int n = i.readInt();
        if (n < 0 || n > 65536) throw new IOException("corrupt store");
        byte[] b = new byte[n];
        i.readFully(b);
        return b;
    }

    public void save(File f) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        DataOutputStream o = new DataOutputStream(new FileOutputStream(tmp));
        try {
            o.writeInt(MAGIC);
            wb(o, noisePriv); wb(o, noisePub); wb(o, identityPriv); wb(o, identityPub);
            wb(o, spkPriv); wb(o, spkPub); wb(o, spkSig);
            o.writeInt(spkId); o.writeInt(regId);
            wb(o, advSecret);
            o.writeUTF(jid); o.writeUTF(lid); o.writeUTF(platform); o.writeUTF(businessName);
            wb(o, accDetails); wb(o, accSig); wb(o, accSigKey); wb(o, devSig);
            o.flush();
        } finally { o.close(); }
        if (!tmp.renameTo(f)) {
            f.delete();
            if (!tmp.renameTo(f)) throw new IOException("could not save device data");
        }
    }

    public static DeviceStore load(File f) throws IOException {
        DataInputStream i = new DataInputStream(new FileInputStream(f));
        try {
            if (i.readInt() != MAGIC) throw new IOException("unknown store format");
            DeviceStore d = new DeviceStore();
            d.noisePriv = rb(i); d.noisePub = rb(i); d.identityPriv = rb(i); d.identityPub = rb(i);
            d.spkPriv = rb(i); d.spkPub = rb(i); d.spkSig = rb(i);
            d.spkId = i.readInt(); d.regId = i.readInt();
            d.advSecret = rb(i);
            d.jid = i.readUTF(); d.lid = i.readUTF(); d.platform = i.readUTF(); d.businessName = i.readUTF();
            d.accDetails = rb(i); d.accSig = rb(i); d.accSigKey = rb(i); d.devSig = rb(i);
            return d;
        } finally { i.close(); }
    }
}
