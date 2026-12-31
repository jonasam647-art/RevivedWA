package com.revivedwa.proto;

import java.io.ByteArrayOutputStream;
import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.List;

/** Tiny protobuf wire-format writer and reader (only what the pairing flow needs). */
public final class Pb {
    private Pb() {}

    public static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        private void varint(long v) {
            while ((v & ~0x7FL) != 0) { out.write((int) ((v & 0x7F) | 0x80)); v >>>= 7; }
            out.write((int) v);
        }

        public Writer uint(int field, long v) { varint(((long) field << 3) | 0); varint(v); return this; }
        public Writer bool(int field, boolean v) { return uint(field, v ? 1 : 0); }
        public Writer bytes(int field, byte[] v) {
            varint(((long) field << 3) | 2); varint(v.length); out.write(v, 0, v.length); return this;
        }
        public Writer string(int field, String s) {
            try { return bytes(field, s.getBytes("UTF-8")); } catch (UnsupportedEncodingException e) { throw new RuntimeException(e); }
        }
        public Writer message(int field, Writer sub) { return bytes(field, sub.toBytes()); }
        public Writer fixed32(int field, int v) {
            varint(((long) field << 3) | 5);
            out.write(v); out.write(v >> 8); out.write(v >> 16); out.write(v >> 24);
            return this;
        }
        public byte[] toBytes() { return out.toByteArray(); }
    }

    public static final class Field {
        public final int number;
        public final int wireType;
        public final long value;     // varint / fixed
        public final byte[] data;    // length-delimited
        Field(int n, int w, long v, byte[] d) { number = n; wireType = w; value = v; data = d; }
    }

    /** Parses all top-level fields of a message. */
    public static List<Field> parse(byte[] b) {
        List<Field> out = new ArrayList<Field>();
        int[] pos = { 0 };
        while (pos[0] < b.length) {
            long key = readVarint(b, pos);
            int num = (int) (key >>> 3);
            int wt = (int) (key & 7);
            switch (wt) {
                case 0: out.add(new Field(num, wt, readVarint(b, pos), null)); break;
                case 1: { long v = 0; for (int k = 7; k >= 0; k--) v = (v << 8) | (b[pos[0] + k] & 0xFF); pos[0] += 8; out.add(new Field(num, wt, v, null)); break; }
                case 2: {
                    int len = (int) readVarint(b, pos);
                    if (len < 0 || pos[0] + len > b.length) throw new IllegalArgumentException("truncated protobuf");
                    byte[] d = new byte[len];
                    System.arraycopy(b, pos[0], d, 0, len);
                    pos[0] += len;
                    out.add(new Field(num, wt, 0, d));
                    break;
                }
                case 5: { long v = 0; for (int k = 3; k >= 0; k--) v = (v << 8) | (b[pos[0] + k] & 0xFF); pos[0] += 4; out.add(new Field(num, wt, v, null)); break; }
                default: throw new IllegalArgumentException("unsupported wire type " + wt);
            }
        }
        return out;
    }

    private static long readVarint(byte[] b, int[] pos) {
        long v = 0;
        int shift = 0;
        while (true) {
            if (pos[0] >= b.length) throw new IllegalArgumentException("truncated varint");
            int c = b[pos[0]++] & 0xFF;
            v |= (long) (c & 0x7F) << shift;
            if ((c & 0x80) == 0) return v;
            shift += 7;
            if (shift > 63) throw new IllegalArgumentException("varint too long");
        }
    }

    public static byte[] getBytes(List<Field> fs, int number) {
        for (Field f : fs) if (f.number == number && f.wireType == 2) return f.data;
        return null;
    }

    public static long getUint(List<Field> fs, int number, long dflt) {
        for (Field f : fs) if (f.number == number && f.wireType == 0) return f.value;
        return dflt;
    }
}
