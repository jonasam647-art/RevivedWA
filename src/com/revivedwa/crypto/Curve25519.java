package com.revivedwa.crypto;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Pure-Java X25519 plus the Signal-style "XEdDSA" sign/verify (Curve25519 keys used for
 * Ed25519 signatures), compatible with libsignal's curve25519_sign / curve25519_verify.
 * Uses BigInteger for clarity; only a handful of operations are needed per session.
 */
public final class Curve25519 {
    private Curve25519() {}

    private static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    private static final BigInteger L = BigInteger.ONE.shiftLeft(252)
            .add(new BigInteger("27742317777372353535851937790883648493"));
    private static final BigInteger D;
    private static final BigInteger D2;
    private static final BigInteger SQRT_M1;
    private static final BigInteger A24 = BigInteger.valueOf(121665);
    private static final Pt BASE;
    private static final Pt IDENT;

    private static final class Pt {
        final BigInteger x, y, z, t;
        Pt(BigInteger x, BigInteger y, BigInteger z, BigInteger t) { this.x = x; this.y = y; this.z = z; this.t = t; }
    }

    static {
        D = BigInteger.valueOf(-121665).multiply(inv(BigInteger.valueOf(121666))).mod(P);
        D2 = D.shiftLeft(1).mod(P);
        SQRT_M1 = BigInteger.valueOf(2).modPow(P.subtract(BigInteger.ONE).shiftRight(2), P);
        BigInteger by = BigInteger.valueOf(4).multiply(inv(BigInteger.valueOf(5))).mod(P);
        BigInteger bx = recoverX(by, 0);
        BASE = new Pt(bx, by, BigInteger.ONE, bx.multiply(by).mod(P));
        IDENT = new Pt(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO);
    }

    private static BigInteger inv(BigInteger a) { return a.modPow(P.subtract(BigInteger.valueOf(2)), P); }

    private static BigInteger recoverX(BigInteger y, int sign) {
        BigInteger y2 = y.multiply(y).mod(P);
        BigInteger u = y2.subtract(BigInteger.ONE).mod(P);
        BigInteger v = D.multiply(y2).add(BigInteger.ONE).mod(P);
        BigInteger x2 = u.multiply(inv(v)).mod(P);
        BigInteger x = x2.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P);
        if (!x.multiply(x).mod(P).equals(x2)) x = x.multiply(SQRT_M1).mod(P);
        if (!x.multiply(x).mod(P).equals(x2)) return null;
        if (x.signum() == 0 && sign == 1) return null;
        if ((x.testBit(0) ? 1 : 0) != sign) x = P.subtract(x);
        return x;
    }

    static BigInteger decodeLE(byte[] b, int off, int len) {
        byte[] r = new byte[len];
        for (int i = 0; i < len; i++) r[len - 1 - i] = b[off + i];
        return new BigInteger(1, r);
    }

    static byte[] encodeLE(BigInteger v, int len) {
        byte[] be = v.toByteArray();
        byte[] out = new byte[len];
        for (int i = 0; i < len && i < be.length; i++) out[i] = be[be.length - 1 - i];
        return out;
    }

    // ---------------------------------------------------------------- X25519

    public static byte[] x25519(byte[] k, byte[] u) {
        if (k.length != 32 || u.length != 32) throw new IllegalArgumentException("bad key length");
        byte[] kc = k.clone();
        kc[0] &= 248; kc[31] &= 127; kc[31] |= 64;
        BigInteger kk = decodeLE(kc, 0, 32);
        byte[] uc = u.clone();
        uc[31] &= 127;
        BigInteger x1 = decodeLE(uc, 0, 32).mod(P);
        BigInteger x2 = BigInteger.ONE, z2 = BigInteger.ZERO, x3 = x1, z3 = BigInteger.ONE;
        boolean swap = false;
        for (int t = 254; t >= 0; t--) {
            boolean kt = kk.testBit(t);
            if (swap != kt) {
                BigInteger tmp = x2; x2 = x3; x3 = tmp;
                tmp = z2; z2 = z3; z3 = tmp;
            }
            swap = kt;
            BigInteger a = x2.add(z2).mod(P);
            BigInteger aa = a.multiply(a).mod(P);
            BigInteger b = x2.subtract(z2).mod(P);
            BigInteger bb = b.multiply(b).mod(P);
            BigInteger e = aa.subtract(bb).mod(P);
            BigInteger c = x3.add(z3).mod(P);
            BigInteger d = x3.subtract(z3).mod(P);
            BigInteger da = d.multiply(a).mod(P);
            BigInteger cb = c.multiply(b).mod(P);
            BigInteger s1 = da.add(cb).mod(P);
            BigInteger s2 = da.subtract(cb).mod(P);
            x3 = s1.multiply(s1).mod(P);
            z3 = x1.multiply(s2.multiply(s2).mod(P)).mod(P);
            x2 = aa.multiply(bb).mod(P);
            z2 = e.multiply(aa.add(A24.multiply(e)).mod(P)).mod(P);
        }
        if (swap) {
            BigInteger tmp = x2; x2 = x3; x3 = tmp;
            tmp = z2; z2 = z3; z3 = tmp;
        }
        byte[] out = encodeLE(x2.multiply(inv(z2)).mod(P), 32);
        boolean zero = true;
        for (int i = 0; i < 32; i++) if (out[i] != 0) zero = false;
        if (zero) throw new IllegalArgumentException("x25519: low order point");
        return out;
    }

    public static byte[] publicKey(byte[] priv) {
        byte[] nine = new byte[32];
        nine[0] = 9;
        return x25519(priv, nine);
    }

    public static byte[] clamp(byte[] priv) {
        byte[] r = priv.clone();
        r[0] &= 248; r[31] &= 127; r[31] |= 64;
        return r;
    }

    // ---------------------------------------------------------------- Edwards

    private static Pt add(Pt p, Pt q) {
        BigInteger a = p.y.subtract(p.x).multiply(q.y.subtract(q.x)).mod(P);
        BigInteger b = p.y.add(p.x).multiply(q.y.add(q.x)).mod(P);
        BigInteger c = p.t.multiply(D2).mod(P).multiply(q.t).mod(P);
        BigInteger d = p.z.multiply(q.z).shiftLeft(1).mod(P);
        BigInteger e = b.subtract(a), f = d.subtract(c), g = d.add(c), h = b.add(a);
        return new Pt(e.multiply(f).mod(P), g.multiply(h).mod(P), f.multiply(g).mod(P), e.multiply(h).mod(P));
    }

    private static Pt mul(Pt p, BigInteger k) {
        Pt r = IDENT;
        for (int i = k.bitLength() - 1; i >= 0; i--) {
            r = add(r, r);
            if (k.testBit(i)) r = add(r, p);
        }
        return r;
    }

    private static byte[] encode(Pt p) {
        BigInteger zi = inv(p.z);
        BigInteger x = p.x.multiply(zi).mod(P);
        BigInteger y = p.y.multiply(zi).mod(P);
        byte[] out = encodeLE(y, 32);
        if (x.testBit(0)) out[31] |= (byte) 0x80;
        return out;
    }

    private static Pt decode(byte[] enc) {
        byte[] c = enc.clone();
        int sign = (c[31] >> 7) & 1;
        c[31] &= 0x7F;
        BigInteger y = decodeLE(c, 0, 32);
        if (y.compareTo(P) >= 0) return null;
        BigInteger x = recoverX(y, sign);
        if (x == null) return null;
        return new Pt(x, y, BigInteger.ONE, x.multiply(y).mod(P));
    }

    private static MessageDigest sha512() {
        try { return MessageDigest.getInstance("SHA-512"); }
        catch (NoSuchAlgorithmException e) { throw new RuntimeException(e); }
    }

    // ---------------------------------------------------------------- signatures

    /** libsignal curve25519_sign. priv must be a clamped Curve25519 private key, rnd 64 random bytes. */
    public static byte[] sign(byte[] priv, byte[] msg, byte[] rnd) {
        if (priv.length != 32 || rnd.length != 64) throw new IllegalArgumentException();
        BigInteger a = decodeLE(priv, 0, 32);
        byte[] aenc = encode(mul(BASE, a));
        int signBit = aenc[31] & 0x80;
        MessageDigest h1 = sha512();
        byte[] prefix = new byte[32];
        prefix[0] = (byte) 0xFE;
        for (int i = 1; i < 32; i++) prefix[i] = (byte) 0xFF;
        h1.update(prefix);
        h1.update(priv);
        h1.update(msg);
        h1.update(rnd);
        BigInteger r = decodeLE(h1.digest(), 0, 64).mod(L);
        byte[] renc = encode(mul(BASE, r));
        MessageDigest h2 = sha512();
        h2.update(renc);
        h2.update(aenc);
        h2.update(msg);
        BigInteger h = decodeLE(h2.digest(), 0, 64).mod(L);
        BigInteger s = h.multiply(a).add(r).mod(L);
        byte[] sig = new byte[64];
        System.arraycopy(renc, 0, sig, 0, 32);
        System.arraycopy(encodeLE(s, 32), 0, sig, 32, 32);
        sig[63] &= 0x7F;
        sig[63] |= (byte) signBit;
        return sig;
    }

    /** libsignal curve25519_verify. pub is a 32-byte Curve25519 public key. */
    public static boolean verify(byte[] pub, byte[] msg, byte[] sig) {
        if (pub.length != 32 || sig.length != 64) return false;
        byte[] pc = pub.clone();
        pc[31] &= 0x7F;
        BigInteger u = decodeLE(pc, 0, 32).mod(P);
        BigInteger denom = u.add(BigInteger.ONE).mod(P);
        if (denom.signum() == 0) return false;
        BigInteger y = u.subtract(BigInteger.ONE).mod(P).multiply(inv(denom)).mod(P);
        byte[] edpub = encodeLE(y, 32);
        edpub[31] &= 0x7F;
        edpub[31] |= (byte) (sig[63] & 0x80);
        byte[] sc = sig.clone();
        sc[63] &= 0x7F;
        if ((sc[63] & 224) != 0) return false;
        Pt a = decode(edpub);
        if (a == null) return false;
        BigInteger s = decodeLE(sc, 32, 32);
        MessageDigest h2 = sha512();
        h2.update(sc, 0, 32);
        h2.update(edpub);
        h2.update(msg);
        BigInteger h = decodeLE(h2.digest(), 0, 64).mod(L);
        Pt negA = new Pt(P.subtract(a.x).mod(P), a.y, a.z, P.subtract(a.t).mod(P));
        Pt rr = add(mul(BASE, s), mul(negA, h));
        byte[] renc = encode(rr);
        int diff = 0;
        for (int i = 0; i < 32; i++) diff |= renc[i] ^ sc[i];
        return diff == 0;
    }
}
