package com.revivedwa.crypto;

import java.security.GeneralSecurityException;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/** AES-GCM (96-bit IV, 128-bit tag) built on AES/ECB since Android 2.3 has no GCM. */
public final class AesGcm {
    private final Cipher ecb;
    private final long hh, hl;

    public AesGcm(byte[] key) {
        try {
            ecb = Cipher.getInstance("AES/ECB/NoPadding");
            ecb.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            byte[] h = ecb.doFinal(new byte[16]);
            hh = getLong(h, 0);
            hl = getLong(h, 8);
        } catch (GeneralSecurityException e) {
            throw new RuntimeException(e);
        }
    }

    private static long getLong(byte[] b, int o) {
        long v = 0;
        for (int i = 0; i < 8; i++) v = (v << 8) | (b[o + i] & 0xFF);
        return v;
    }

    private static void putLong(byte[] b, int o, long v) {
        for (int i = 7; i >= 0; i--) { b[o + i] = (byte) v; v >>>= 8; }
    }

    private void mulH(long[] y) {
        long zh = 0, zl = 0, vh = hh, vl = hl;
        long yh = y[0], yl = y[1];
        for (int i = 0; i < 128; i++) {
            long bit = (i < 64) ? ((yh >>> (63 - i)) & 1L) : ((yl >>> (127 - i)) & 1L);
            if (bit != 0) { zh ^= vh; zl ^= vl; }
            boolean lsb = (vl & 1L) != 0;
            vl = (vl >>> 1) | (vh << 63);
            vh >>>= 1;
            if (lsb) vh ^= 0xE100000000000000L;
        }
        y[0] = zh; y[1] = zl;
    }

    private void ghashUpdate(long[] y, byte[] data, int off, int len) {
        byte[] blk = new byte[16];
        for (int i = 0; i < len; i += 16) {
            int n = Math.min(16, len - i);
            if (n == 16) System.arraycopy(data, off + i, blk, 0, 16);
            else { java.util.Arrays.fill(blk, (byte) 0); System.arraycopy(data, off + i, blk, 0, n); }
            y[0] ^= getLong(blk, 0);
            y[1] ^= getLong(blk, 8);
            mulH(y);
        }
    }

    public byte[] seal(byte[] iv, byte[] plain, byte[] aad) {
        byte[] ks = new byte[plain.length];
        byte[] out = new byte[plain.length + 16];
        byte[] ej0 = tagAndKeystreamKs(iv, ks);
        for (int i = 0; i < plain.length; i++) out[i] = (byte) (plain[i] ^ ks[i]);
        byte[] tag = tagFor(iv, aad, out, 0, plain.length, ej0);
        System.arraycopy(tag, 0, out, plain.length, 16);
        return out;
    }

    /** returns E(J0) and fills ks with keystream */
    private byte[] tagAndKeystreamKs(byte[] iv, byte[] ks) {
        int nblocks = (ks.length + 15) / 16;
        byte[] ctr = new byte[16 * (nblocks + 1)];
        for (int b = 0; b <= nblocks; b++) {
            System.arraycopy(iv, 0, ctr, b * 16, 12);
            int c = b == 0 ? 1 : b + 1;
            ctr[b * 16 + 12] = (byte) (c >>> 24);
            ctr[b * 16 + 13] = (byte) (c >>> 16);
            ctr[b * 16 + 14] = (byte) (c >>> 8);
            ctr[b * 16 + 15] = (byte) c;
        }
        byte[] enc;
        try { enc = ecb.doFinal(ctr); } catch (GeneralSecurityException e) { throw new RuntimeException(e); }
        System.arraycopy(enc, 16, ks, 0, ks.length);
        byte[] ej0 = new byte[16];
        System.arraycopy(enc, 0, ej0, 0, 16);
        return ej0;
    }

    private byte[] tagFor(byte[] iv, byte[] aad, byte[] ct, int off, int len, byte[] ej0) {
        long[] y = new long[2];
        if (aad != null) ghashUpdate(y, aad, 0, aad.length);
        ghashUpdate(y, ct, off, len);
        y[0] ^= (aad == null ? 0 : aad.length) * 8L;
        y[1] ^= len * 8L;
        mulH(y);
        byte[] tag = new byte[16];
        putLong(tag, 0, y[0]);
        putLong(tag, 8, y[1]);
        for (int i = 0; i < 16; i++) tag[i] ^= ej0[i];
        return tag;
    }

    /** @return plaintext, or null if the tag does not verify */
    public byte[] open(byte[] iv, byte[] sealed, byte[] aad) {
        if (sealed.length < 16) return null;
        int len = sealed.length - 16;
        byte[] ks = new byte[len];
        byte[] ej0 = tagAndKeystreamKs(iv, ks);
        byte[] tag = tagFor(iv, aad, sealed, 0, len, ej0);
        int diff = 0;
        for (int i = 0; i < 16; i++) diff |= tag[i] ^ sealed[len + i];
        if (diff != 0) return null;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) out[i] = (byte) (sealed[i] ^ ks[i]);
        return out;
    }
}
