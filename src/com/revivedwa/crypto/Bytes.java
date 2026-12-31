package com.revivedwa.crypto;

/** Array helpers that exist on Android 2.1 (java.util.Arrays.copyOf/copyOfRange need API 9). */
public final class Bytes {
    private Bytes() {}
    public static byte[] copyOf(byte[] a, int n) {
        byte[] r = new byte[n];
        System.arraycopy(a, 0, r, 0, Math.min(n, a.length));
        return r;
    }
    public static byte[] copyOfRange(byte[] a, int from, int to) {
        if (from > to) throw new IllegalArgumentException(from + " > " + to);
        byte[] r = new byte[to - from];
        System.arraycopy(a, from, r, 0, Math.min(to, a.length) - from);
        return r;
    }
}
