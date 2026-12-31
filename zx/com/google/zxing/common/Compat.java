package com.google.zxing.common;

import java.nio.ByteBuffer;
import java.nio.charset.Charset;

/** String.getBytes(Charset) needs API 9; this works on Android 2.1. */
public final class Compat {
    private Compat() {}
    public static String string(byte[] b, Charset cs) { return cs.decode(ByteBuffer.wrap(b)).toString(); }
    public static byte[] bytes(String s, Charset cs) {
        ByteBuffer bb = cs.encode(s);
        byte[] b = new byte[bb.remaining()];
        bb.get(b);
        return b;
    }
}
