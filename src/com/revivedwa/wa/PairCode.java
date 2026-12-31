package com.revivedwa.wa;

import com.revivedwa.crypto.AesGcm;
import com.revivedwa.crypto.Curve25519;
import com.revivedwa.crypto.Hash;
import java.security.GeneralSecurityException;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** The crypto of "link with phone number": an 8-character code that protects the key exchange with the main phone. */
public final class PairCode {
    private PairCode() {}

    private static final String ALPHABET = "123456789ABCDEFGHJKLMNPQRSTVWXYZ";
    public static final int ITERATIONS = 2 << 16;

    /** 5 random bytes become 8 characters (5 bits each, no padding). */
    public static String encode(byte[] five) {
        StringBuilder sb = new StringBuilder();
        long acc = 0;
        for (int i = 0; i < 5; i++) acc = (acc << 8) | (five[i] & 0xFF);
        for (int i = 7; i >= 0; i--) sb.append(ALPHABET.charAt((int) ((acc >> (i * 5)) & 31)));
        return sb.toString();
    }

    private static final int[] K = { 0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da, 0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070, 0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3, 0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2 };
    private static final int[] H0 = { 0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19 };

    private static void compress(int[] st, int[] blk, int[] w) {
        for (int i = 0; i < 16; i++) w[i] = blk[i];
        for (int i = 16; i < 64; i++) {
            int x = w[i - 15], y = w[i - 2];
            int s0 = ((x >>> 7) | (x << 25)) ^ ((x >>> 18) | (x << 14)) ^ (x >>> 3);
            int s1 = ((y >>> 17) | (y << 15)) ^ ((y >>> 19) | (y << 13)) ^ (y >>> 10);
            w[i] = w[i - 16] + s0 + w[i - 7] + s1;
        }
        int a = st[0], b = st[1], c = st[2], d = st[3], e = st[4], f = st[5], g = st[6], h = st[7];
        for (int i = 0; i < 64; i++) {
            int S1 = ((e >>> 6) | (e << 26)) ^ ((e >>> 11) | (e << 21)) ^ ((e >>> 25) | (e << 7));
            int t1 = h + S1 + ((e & f) ^ (~e & g)) + K[i] + w[i];
            int S0 = ((a >>> 2) | (a << 30)) ^ ((a >>> 13) | (a << 19)) ^ ((a >>> 22) | (a << 10));
            int t2 = S0 + ((a & b) ^ (a & c) ^ (b & c));
            h = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2;
        }
        st[0] += a; st[1] += b; st[2] += c; st[3] += d; st[4] += e; st[5] += f; st[6] += g; st[7] += h;
    }

    private static int[] words(byte[] b, int off, int n) {
        int[] r = new int[n];
        for (int i = 0; i < n; i++) r[i] = ((b[off + 4 * i] & 0xFF) << 24) | ((b[off + 4 * i + 1] & 0xFF) << 16) | ((b[off + 4 * i + 2] & 0xFF) << 8) | (b[off + 4 * i + 3] & 0xFF);
        return r;
    }

    /** PBKDF2-HMAC-SHA256, one 32-byte block. Hand-rolled (two SHA-256 compressions per round) because 131072 rounds through javax.crypto are far too slow on a Gingerbread phone. */
    public static byte[] pbkdf2(byte[] password, byte[] salt, int iterations) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(password, "HmacSHA256"));
            mac.update(salt);
            mac.update(new byte[] { 0, 0, 0, 1 });
            byte[] u1 = mac.doFinal();
            if (password.length > 64) throw new IllegalArgumentException("password too long");
            byte[] ip = new byte[64], op = new byte[64];
            for (int i = 0; i < 64; i++) { byte k = i < password.length ? password[i] : 0; ip[i] = (byte) (k ^ 0x36); op[i] = (byte) (k ^ 0x5c); }
            int[] w = new int[64];
            int[] istate = H0.clone(), ostate = H0.clone();
            compress(istate, words(ip, 0, 16), w);
            compress(ostate, words(op, 0, 16), w);
            int[] u = words(u1, 0, 8);
            int[] t = u.clone();
            int[] blk = new int[16], st = new int[8];
            for (int it = 1; it < iterations; it++) {
                System.arraycopy(u, 0, blk, 0, 8);
                blk[8] = 0x80000000; for (int i = 9; i < 15; i++) blk[i] = 0; blk[15] = 768;
                System.arraycopy(istate, 0, st, 0, 8);
                compress(st, blk, w);
                System.arraycopy(st, 0, blk, 0, 8);
                blk[8] = 0x80000000; for (int i = 9; i < 15; i++) blk[i] = 0; blk[15] = 768;
                System.arraycopy(ostate, 0, st, 0, 8);
                compress(st, blk, w);
                System.arraycopy(st, 0, u, 0, 8);
                for (int j = 0; j < 8; j++) t[j] ^= u[j];
            }
            byte[] out = new byte[32];
            for (int i = 0; i < 8; i++) { out[4 * i] = (byte) (t[i] >>> 24); out[4 * i + 1] = (byte) (t[i] >>> 16); out[4 * i + 2] = (byte) (t[i] >>> 8); out[4 * i + 3] = (byte) t[i]; }
            return out;
        } catch (GeneralSecurityException e) { throw new RuntimeException(e); }
    }

    /** AES-CTR built on the plain AES block cipher, so it does not depend on the phone's provider supporting CTR mode. */
    public static byte[] ctr(byte[] key, byte[] iv, byte[] data) {
        try {
            Cipher c = Cipher.getInstance("AES/ECB/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            byte[] ctrBlock = iv.clone();
            byte[] out = new byte[data.length];
            for (int off = 0; off < data.length; off += 16) {
                byte[] ks = c.doFinal(ctrBlock);
                int n = Math.min(16, data.length - off);
                for (int i = 0; i < n; i++) out[off + i] = (byte) (data[off + i] ^ ks[i]);
                for (int i = 15; i >= 0; i--) { if (++ctrBlock[i] != 0) break; }
            }
            return out;
        } catch (GeneralSecurityException e) { throw new RuntimeException(e); }
    }

    /** salt(32) + iv(16) + AES-CTR(PBKDF2(code, salt), iv, ephemeral public key) = 80 bytes. */
    public static byte[] wrapEphemeral(String code, byte[] salt, byte[] iv, byte[] ephemeralPub) {
        byte[] key = pbkdf2(code.getBytes(), salt, ITERATIONS);
        return Hash.concat(salt, iv, ctr(key, iv, ephemeralPub));
    }

    /** Reads the main phone's ephemeral public key out of its 80-byte wrapped form. */
    public static byte[] unwrapPrimary(String code, byte[] wrapped) {
        byte[] salt = new byte[32], iv = new byte[16], enc = new byte[32];
        System.arraycopy(wrapped, 0, salt, 0, 32);
        System.arraycopy(wrapped, 32, iv, 0, 16);
        System.arraycopy(wrapped, 48, enc, 0, 32);
        return ctr(pbkdf2(code.getBytes(), salt, ITERATIONS), iv, enc);
    }

    public static final class Finish {
        public byte[] wrappedKeyBundle;
        public byte[] advSecret;
    }

    /** Builds the key bundle for the main phone and the adv secret that authenticates the later pair-success. */
    public static Finish finish(byte[] ephemeralPriv, byte[] primaryEphemeralPub, byte[] identityPriv, byte[] identityPub,
            byte[] primaryIdentityPub, byte[] advRandom, byte[] bundleSalt, byte[] bundleNonce) {
        byte[] shared = Curve25519.x25519(ephemeralPriv, primaryEphemeralPub);
        byte[] bundleKey = Hash.hkdf(shared, bundleSalt, "link_code_pairing_key_bundle_encryption_key".getBytes(), 32);
        byte[] plain = Hash.concat(identityPub, primaryIdentityPub, advRandom);
        byte[] sealed = new AesGcm(bundleKey).seal(bundleNonce, plain, new byte[0]);
        Finish f = new Finish();
        f.wrappedKeyBundle = Hash.concat(bundleSalt, bundleNonce, sealed);
        byte[] idShared = Curve25519.x25519(identityPriv, primaryIdentityPub);
        f.advSecret = Hash.hkdf(Hash.concat(shared, idShared, advRandom), new byte[0], "adv_secret".getBytes(), 32);
        return f;
    }
}
