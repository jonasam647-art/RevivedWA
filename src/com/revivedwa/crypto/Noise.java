package com.revivedwa.crypto;

import java.io.UnsupportedEncodingException;

/** The Noise_XX_25519_AESGCM_SHA256 handshake state as WhatsApp uses it, and the resulting transport ciphers. */
public final class Noise {
    public static final byte[] START;
    static {
        try { START = "Noise_XX_25519_AESGCM_SHA256\0\0\0\0".getBytes("US-ASCII"); }
        catch (UnsupportedEncodingException e) { throw new RuntimeException(e); }
    }

    private byte[] hash;
    private byte[] salt;
    private AesGcm key;
    private int counter;

    public Noise(byte[] header) {
        hash = START.length == 32 ? START.clone() : Hash.sha256(START);
        salt = hash;
        key = new AesGcm(hash);
        authenticate(header);
    }

    public static byte[] iv(int count) {
        byte[] iv = new byte[12];
        iv[8] = (byte) (count >>> 24); iv[9] = (byte) (count >>> 16); iv[10] = (byte) (count >>> 8); iv[11] = (byte) count;
        return iv;
    }

    public void authenticate(byte[] data) { hash = Hash.sha256(hash, data); }

    public byte[] encrypt(byte[] plain) {
        byte[] ct = key.seal(iv(counter++), plain, hash);
        authenticate(ct);
        return ct;
    }

    /** @return plaintext or null if authentication failed */
    public byte[] decrypt(byte[] ct) {
        byte[] pt = key.open(iv(counter++), ct, hash);
        if (pt != null) authenticate(ct);
        return pt;
    }

    public void mixSharedSecret(byte[] priv, byte[] pub) { mixIntoKey(Curve25519.x25519(priv, pub)); }

    public void mixIntoKey(byte[] data) {
        counter = 0;
        byte[] okm = Hash.hkdf(data, salt, 64);
        salt = new byte[32];
        System.arraycopy(okm, 0, salt, 0, 32);
        byte[] read = new byte[32];
        System.arraycopy(okm, 32, read, 0, 32);
        key = new AesGcm(read);
    }

    public Transport finish() {
        byte[] okm = Hash.hkdf(new byte[0], salt, 64);
        byte[] w = new byte[32], r = new byte[32];
        System.arraycopy(okm, 0, w, 0, 32);
        System.arraycopy(okm, 32, r, 0, 32);
        return new Transport(new AesGcm(w), new AesGcm(r));
    }

    /** Post-handshake frame encryption with implicit counters. */
    public static final class Transport {
        private final AesGcm w, r;
        private int wc, rc;
        Transport(AesGcm w, AesGcm r) { this.w = w; this.r = r; }
        public synchronized byte[] encrypt(byte[] plain) { return w.seal(iv(wc++), plain, null); }
        public synchronized byte[] decrypt(byte[] ct) {
            byte[] pt = r.open(iv(rc), ct, null);
            rc++;
            return pt;
        }
    }
}
