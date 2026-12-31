package com.revivedwa.crypto;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** WhatsApp attachment encryption: AES-256-CBC + truncated HMAC-SHA256, streamed through files to keep memory low. */
public final class MediaCrypto {
    private MediaCrypto() {}

    public static final String INFO_HISTORY = "WhatsApp History Keys";
    public static final String INFO_IMAGE = "WhatsApp Image Keys";
    public static final String INFO_AUDIO = "WhatsApp Audio Keys";
    public static final String INFO_VIDEO = "WhatsApp Video Keys";
    public static final String INFO_DOCUMENT = "WhatsApp Document Keys";
    private static final int MAC_LEN = 10;

    /** @return {iv(16), cipherKey(32), macKey(32)} */
    static byte[][] keys(byte[] mediaKey, String info) {
        byte[] okm = Hash.hkdf(mediaKey, new byte[32], info.getBytes(), 112);
        return new byte[][] { Bytes.copyOfRange(okm, 0, 16), Bytes.copyOfRange(okm, 16, 48), Bytes.copyOfRange(okm, 48, 80) };
    }

    public static final class Encrypted {
        public byte[] mediaKey, plainSha, encSha;
        public long plainLength, uploadLength;
    }

    private static Mac hmac(byte[] key) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        return m;
    }

    /** Encrypts plain -> out as ciphertext||mac10. */
    public static Encrypted encrypt(File plain, File out, String info) throws IOException {
        try {
            Encrypted r = new Encrypted();
            r.mediaKey = Hash.random(32);
            byte[][] k = keys(r.mediaKey, info);
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(k[1], "AES"), new IvParameterSpec(k[0]));
            Mac mac = hmac(k[2]);
            mac.update(k[0]);
            MessageDigest plainSha = MessageDigest.getInstance("SHA-256");
            MessageDigest encSha = MessageDigest.getInstance("SHA-256");
            InputStream in = new FileInputStream(plain);
            OutputStream o = new FileOutputStream(out);
            try {
                byte[] buf = new byte[16384];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    plainSha.update(buf, 0, n);
                    total += n;
                    byte[] ct = c.update(buf, 0, n);
                    if (ct != null && ct.length > 0) { mac.update(ct); encSha.update(ct); o.write(ct); r.uploadLength += ct.length; }
                }
                byte[] last = c.doFinal();
                if (last.length > 0) { mac.update(last); encSha.update(last); o.write(last); r.uploadLength += last.length; }
                byte[] tag = Bytes.copyOf(mac.doFinal(), MAC_LEN);
                encSha.update(tag);
                o.write(tag);
                r.uploadLength += MAC_LEN;
                r.plainLength = total;
            } finally { in.close(); o.close(); }
            r.plainSha = plainSha.digest();
            r.encSha = encSha.digest();
            return r;
        } catch (GeneralSecurityException e) {
            throw new IOException("encryption failed: " + e);
        }
    }

    /** The "streaming sidecar" WhatsApp senders attach to videos: a 10-byte HMAC per 64 KB chunk of the encrypted file. */
    public static byte[] sidecar(File enc, byte[] mediaKey, String info) throws IOException {
        try {
            byte[][] k = keys(mediaKey, info);
            final int chunk = 64 * 1024;
            byte[] buf = new byte[chunk + 16];
            System.arraycopy(k[0], 0, buf, 0, 16);
            int filled = 16;
            Mac mac = hmac(k[2]);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            InputStream in = new FileInputStream(enc);
            try {
                while (true) {
                    int want = buf.length - filled, n = 0, r;
                    while (n < want && (r = in.read(buf, filled + n, want - n)) > 0) n += r;
                    boolean eof = n < want;
                    if (n == 0 && out.size() > 0) break;
                    filled += n;
                    mac.reset();
                    mac.update(buf, 0, filled);
                    byte[] m = mac.doFinal();
                    out.write(m, 0, 10);
                    if (eof) break;
                    System.arraycopy(buf, chunk, buf, 0, 16);
                    filled = 16;
                }
            } finally { in.close(); }
            return out.toByteArray();
        } catch (GeneralSecurityException e) {
            throw new IOException("sidecar failed: " + e);
        }
    }

    /** Verifies and decrypts enc (ciphertext||mac10) into out. expectedEncSha may be null. @return SHA-256 of the plaintext. */
    public static byte[] decrypt(File enc, File out, byte[] mediaKey, byte[] expectedEncSha, String info) throws IOException {
        try {
            long size = enc.length();
            if (size <= MAC_LEN) throw new IOException("downloaded file is too short");
            long ctLen = size - MAC_LEN;
            byte[][] k = keys(mediaKey, info);
            Mac mac = hmac(k[2]);
            mac.update(k[0]);
            MessageDigest encSha = MessageDigest.getInstance("SHA-256");
            RandomAccessFile raf = new RandomAccessFile(enc, "r");
            byte[] tag = new byte[MAC_LEN];
            try {
                byte[] buf = new byte[16384];
                long left = ctLen;
                while (left > 0) {
                    int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n < 0) throw new IOException("unexpected end of file");
                    mac.update(buf, 0, n);
                    encSha.update(buf, 0, n);
                    left -= n;
                }
                raf.readFully(tag);
                encSha.update(tag);
            } finally { raf.close(); }
            if (expectedEncSha != null && !Hash.equal(encSha.digest(), expectedEncSha)) throw new IOException("the downloaded file is corrupted (checksum mismatch)");
            if (!Hash.equal(Bytes.copyOf(mac.doFinal(), MAC_LEN), tag)) throw new IOException("the downloaded file failed its integrity check (MAC)");

            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(k[1], "AES"), new IvParameterSpec(k[0]));
            MessageDigest plainSha = MessageDigest.getInstance("SHA-256");
            InputStream in = new FileInputStream(enc);
            OutputStream o = new FileOutputStream(out);
            try {
                byte[] buf = new byte[16384];
                long left = ctLen;
                while (left > 0) {
                    int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n < 0) throw new IOException("unexpected end of file");
                    left -= n;
                    byte[] pt = c.update(buf, 0, n);
                    if (pt != null && pt.length > 0) { plainSha.update(pt); o.write(pt); }
                }
                byte[] last = c.doFinal();
                if (last.length > 0) { plainSha.update(last); o.write(last); }
            } finally { in.close(); o.close(); }
            return plainSha.digest();
        } catch (GeneralSecurityException e) {
            throw new IOException("decryption failed: " + e);
        }
    }
}
