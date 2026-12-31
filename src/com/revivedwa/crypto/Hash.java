package com.revivedwa.crypto;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Small helpers over the JCE primitives that exist on Android 2.3. */
public final class Hash {
    private Hash() {}

    private static final SecureRandom RNG = new SecureRandom();

    public static byte[] random(int n) {
        byte[] b = new byte[n];
        synchronized (RNG) { RNG.nextBytes(b); }
        return b;
    }

    public static byte[] digest(String alg, byte[]... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance(alg);
            for (byte[] p : parts) md.update(p);
            return md.digest();
        } catch (GeneralSecurityException e) { throw new RuntimeException(e); }
    }

    public static byte[] sha256(byte[]... parts) { return digest("SHA-256", parts); }
    public static byte[] sha1(byte[]... parts) { return digest("SHA-1", parts); }
    public static byte[] md5(byte[]... parts) { return digest("MD5", parts); }

    public static byte[] hmacSha256(byte[] key, byte[]... parts) {
        try {
            // HMAC pads keys with zeros, so an empty key is the same as 32 zero bytes
            byte[] k = key.length == 0 ? new byte[32] : key;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(k, "HmacSHA256"));
            for (byte[] p : parts) mac.update(p);
            return mac.doFinal();
        } catch (GeneralSecurityException e) { throw new RuntimeException(e); }
    }

    /** HKDF-SHA256 with empty info, returning len bytes. */
    public static byte[] hkdf(byte[] ikm, byte[] salt, int len) { return hkdf(ikm, salt, new byte[0], len); }

    public static byte[] hkdf(byte[] ikm, byte[] salt, byte[] info, int len) {
        byte[] prk = hmacSha256(salt, ikm);
        byte[] out = new byte[len];
        byte[] t = new byte[0];
        int pos = 0;
        for (int i = 1; pos < len; i++) {
            t = hmacSha256(prk, t, info, new byte[] { (byte) i });
            int n = Math.min(t.length, len - pos);
            System.arraycopy(t, 0, out, pos, n);
            pos += n;
        }
        return out;
    }

    public static boolean equal(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) return false;
        int d = 0;
        for (int i = 0; i < a.length; i++) d |= a[i] ^ b[i];
        return d == 0;
    }

    public static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int o = 0;
        for (byte[] p : parts) { System.arraycopy(p, 0, out, o, p.length); o += p.length; }
        return out;
    }

    private static final char[] HEX = "0123456789abcdef".toCharArray();
    public static String hex(byte[] b) { return hex(b, 0, b.length); }
    public static String hex(byte[] b, int off, int len) {
        char[] c = new char[len * 2];
        for (int i = 0; i < len; i++) {
            c[i * 2] = HEX[(b[off + i] >> 4) & 15];
            c[i * 2 + 1] = HEX[b[off + i] & 15];
        }
        return new String(c);
    }

    public static byte[] unhex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return b;
    }

    private static final String B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    public static String base64(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < d.length; i += 3) {
            int b0 = d[i] & 0xFF;
            int b1 = i + 1 < d.length ? d[i + 1] & 0xFF : 0;
            int b2 = i + 2 < d.length ? d[i + 2] & 0xFF : 0;
            sb.append(B64.charAt(b0 >> 2));
            sb.append(B64.charAt(((b0 & 3) << 4) | (b1 >> 4)));
            sb.append(i + 1 < d.length ? B64.charAt(((b1 & 15) << 2) | (b2 >> 6)) : '=');
            sb.append(i + 2 < d.length ? B64.charAt(b2 & 63) : '=');
        }
        return sb.toString();
    }
}
