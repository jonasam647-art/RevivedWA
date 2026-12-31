package com.revivedwa.wa;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** WhatsApp "binary XML" (WABinary) encoder and decoder. */
public final class BinaryCodec {
    private BinaryCodec() {}

    static final int LIST_EMPTY = 0, DICT0 = 236, INTEROP_JID = 245, FB_JID = 246, AD_JID = 247,
            LIST8 = 248, LIST16 = 249, JID_PAIR = 250, HEX8 = 251, BINARY8 = 252, BINARY20 = 253,
            BINARY32 = 254, NIBBLE8 = 255, PACKED_MAX = 127;

    private static final Map<String, Integer> SINGLE_IDX = new HashMap<String, Integer>();
    private static final Map<String, int[]> DOUBLE_IDX = new HashMap<String, int[]>();

    static {
        for (int i = 0; i < Tokens.SINGLE.length; i++) {
            if (Tokens.SINGLE[i].length() > 0) SINGLE_IDX.put(Tokens.SINGLE[i], Integer.valueOf(i));
        }
        for (int d = 0; d < Tokens.DOUBLE.length; d++) {
            for (int i = 0; i < Tokens.DOUBLE[d].length; i++) {
                DOUBLE_IDX.put(Tokens.DOUBLE[d][i], new int[] { d, i });
            }
        }
    }

    public static class CodecException extends IOException {
        public CodecException(String m) { super(m); }
    }

    // ------------------------------------------------------------------ decoding

    private static final class Reader {
        final byte[] d;
        int i;
        Reader(byte[] d) { this.d = d; }

        int u8() throws CodecException {
            if (i >= d.length) throw new CodecException("unexpected end of data");
            return d[i++] & 0xFF;
        }
        int u16() throws CodecException { int a = u8(); return (a << 8) | u8(); }
        int u20() throws CodecException { int a = u8() & 15; int b = u8(); int c = u8(); return (a << 16) | (b << 8) | c; }
        int u32() throws CodecException { int a = u16(); return (a << 16) | u16(); }

        byte[] raw(int n) throws CodecException {
            if (n < 0 || i + n > d.length) throw new CodecException("unexpected end of data");
            byte[] r = new byte[n];
            System.arraycopy(d, i, r, 0, n);
            i += n;
            return r;
        }

        Object bytesOrString(int n, boolean asString) throws CodecException {
            byte[] r = raw(n);
            if (!asString) return r;
            try { return new String(r, "UTF-8"); } catch (UnsupportedEncodingException e) { throw new CodecException("utf8"); }
        }

        int listSize(int tag) throws CodecException {
            switch (tag) {
                case LIST_EMPTY: return 0;
                case LIST8: return u8();
                case LIST16: return u16();
                default: throw new CodecException("bad list tag " + tag + " at " + i);
            }
        }

        String packed(int tag) throws CodecException {
            int start = u8();
            StringBuilder sb = new StringBuilder();
            for (int k = 0; k < (start & 127); k++) {
                int b = u8();
                sb.append(unpack(tag, (b & 0xF0) >> 4));
                sb.append(unpack(tag, b & 0x0F));
            }
            if ((start >> 7) != 0) sb.setLength(sb.length() - 1);
            return sb.toString();
        }

        char unpack(int tag, int v) throws CodecException {
            if (tag == NIBBLE8) {
                if (v < 10) return (char) ('0' + v);
                if (v == 10) return '-';
                if (v == 11) return '.';
                if (v == 15) return '\0';
            } else {
                if (v < 10) return (char) ('0' + v);
                if (v < 16) return (char) ('A' + v - 10);
            }
            throw new CodecException("bad packed nibble " + v);
        }

        Object read(boolean asString) throws CodecException {
            int tag = u8();
            switch (tag) {
                case LIST_EMPTY: return null;
                case LIST8: case LIST16: return readList(tag);
                case BINARY8: return bytesOrString(u8(), asString);
                case BINARY20: return bytesOrString(u20(), asString);
                case BINARY32: return bytesOrString(u32(), asString);
                case DICT0: case DICT0 + 1: case DICT0 + 2: case DICT0 + 3: {
                    int idx = u8();
                    String[] dict = Tokens.DOUBLE[tag - DICT0];
                    if (idx >= dict.length) throw new CodecException("bad double token " + (tag - DICT0) + "/" + idx);
                    return dict[idx];
                }
                case FB_JID: {
                    Object user = read(true);
                    int dev = u16();
                    Object server = read(true);
                    return new Jid(String.valueOf(user), String.valueOf(server), 0, dev);
                }
                case INTEROP_JID: {
                    Object user = read(true);
                    int dev = u16();
                    u16(); // integrator
                    Object server = read(true);
                    return new Jid(String.valueOf(user), String.valueOf(server), 0, dev);
                }
                case JID_PAIR: {
                    Object user = read(true);
                    Object server = read(true);
                    if (server == null) throw new CodecException("jid without server");
                    return new Jid(user == null ? "" : user.toString(), server.toString(), 0, 0);
                }
                case AD_JID: {
                    int agent = u8();
                    int device = u8();
                    Object user = read(true);
                    return Jid.fromAd(String.valueOf(user), agent, device);
                }
                case NIBBLE8: case HEX8: return packed(tag);
                default:
                    if (tag >= 1 && tag < Tokens.SINGLE.length) return Tokens.SINGLE[tag];
                    throw new CodecException("invalid token " + tag + " at " + i);
            }
        }

        List<Node> readList(int tag) throws CodecException {
            int n = listSize(tag);
            List<Node> out = new ArrayList<Node>(n);
            for (int k = 0; k < n; k++) out.add(readNode());
            return out;
        }

        Node readNode() throws CodecException {
            int sizeTag = u8();
            int size = listSize(sizeTag);
            Object desc = read(true);
            if (size == 0 || !(desc instanceof String) || ((String) desc).length() == 0) throw new CodecException("invalid node");
            Node n = new Node((String) desc);
            int attrCount = (size - 1) >> 1;
            for (int k = 0; k < attrCount; k++) {
                Object key = read(true);
                if (!(key instanceof String)) throw new CodecException("non-string attribute key");
                Object val = read(true);
                n.attrs.put((String) key, val);
            }
            if (size % 2 == 1) return n;
            n.content = read(false);
            return n;
        }
    }

    public static Node decode(byte[] data) throws IOException {
        Reader r = new Reader(data);
        return r.readNode();
    }

    // ------------------------------------------------------------------ encoding

    private static final class Writer {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();

        void b(int v) { out.write(v); }
        void bytes(byte[] v) { out.write(v, 0, v.length); }
        void i16(int v) { b(v >> 8); b(v); }
        void i20(int v) { b((v >> 16) & 15); b(v >> 8); b(v); }
        void i32(int v) { b(v >> 24); b(v >> 16); b(v >> 8); b(v); }

        void byteLength(int n) {
            if (n < 256) { b(BINARY8); b(n); }
            else if (n < (1 << 20)) { b(BINARY20); i20(n); }
            else { b(BINARY32); i32(n); }
        }

        void listStart(int n) {
            if (n == 0) b(LIST_EMPTY);
            else if (n < 256) { b(LIST8); b(n); }
            else { b(LIST16); i16(n); }
        }

        void string(String s) {
            Integer si = SINGLE_IDX.get(s);
            if (si != null) { b(si.intValue()); return; }
            int[] di = DOUBLE_IDX.get(s);
            if (di != null) { b(DICT0 + di[0]); b(di[1]); return; }
            if (validNibble(s)) { packed(s, NIBBLE8); return; }
            if (validHex(s)) { packed(s, HEX8); return; }
            raw(s);
        }

        void raw(String s) {
            byte[] u;
            try { u = s.getBytes("UTF-8"); } catch (UnsupportedEncodingException e) { throw new RuntimeException(e); }
            byteLength(u.length);
            bytes(u);
        }

        boolean validNibble(String s) {
            if (s.length() > PACKED_MAX) return false;
            for (int k = 0; k < s.length(); k++) {
                char c = s.charAt(k);
                if (!((c >= '0' && c <= '9') || c == '-' || c == '.')) return false;
            }
            return true;
        }

        boolean validHex(String s) {
            if (s.length() > PACKED_MAX) return false;
            for (int k = 0; k < s.length(); k++) {
                char c = s.charAt(k);
                if (!((c >= '0' && c <= '9') || (c >= 'A' && c <= 'F'))) return false;
            }
            return true;
        }

        int pack(int type, char c) {
            if (type == NIBBLE8) {
                if (c == '-') return 10;
                if (c == '.') return 11;
                if (c == 0) return 15;
                return c - '0';
            }
            if (c >= '0' && c <= '9') return c - '0';
            if (c >= 'A' && c <= 'F') return 10 + c - 'A';
            return 15;
        }

        void packed(String s, int type) {
            b(type);
            int rounded = (s.length() + 1) / 2;
            if (s.length() % 2 != 0) rounded |= 128;
            b(rounded);
            for (int k = 0; k + 1 < s.length(); k += 2) {
                b((pack(type, s.charAt(k)) << 4) | pack(type, s.charAt(k + 1)));
            }
            if (s.length() % 2 != 0) b((pack(type, s.charAt(s.length() - 1)) << 4) | pack(type, (char) 0));
        }

        void jid(Jid j) {
            if (j.isAd()) {
                b(AD_JID);
                b(j.wireAgent());
                b(j.device);
                string(j.user);
            } else {
                b(JID_PAIR);
                if (j.user.length() == 0) b(LIST_EMPTY); else string(j.user);
                string(j.server);
            }
        }

        void value(Object v) {
            if (v == null) b(LIST_EMPTY);
            else if (v instanceof Jid) jid((Jid) v);
            else if (v instanceof String) string((String) v);
            else if (v instanceof byte[]) { byte[] d = (byte[]) v; byteLength(d.length); bytes(d); }
            else if (v instanceof Integer || v instanceof Long) string(v.toString());
            else if (v instanceof Boolean) string(v.toString());
            else if (v instanceof List) {
                @SuppressWarnings("unchecked") List<Node> l = (List<Node>) v;
                listStart(l.size());
                for (Node n : l) node(n);
            } else throw new IllegalArgumentException("cannot encode " + v.getClass());
        }

        int countAttrs(Node n) {
            int c = 0;
            for (Object v : n.attrs.values()) if (v != null && !"".equals(v)) c++;
            return c;
        }

        void node(Node n) {
            int has = n.content != null ? 1 : 0;
            listStart(2 * countAttrs(n) + 1 + has);
            string(n.tag);
            for (Map.Entry<String, Object> e : n.attrs.entrySet()) {
                Object v = e.getValue();
                if (v == null || "".equals(v)) continue;
                string(e.getKey());
                value(v);
            }
            if (n.content != null) value(n.content);
        }
    }

    /** Encodes with the leading zero "flags" byte already in place (uncompressed). */
    public static byte[] encode(Node n) {
        Writer w = new Writer();
        w.b(0);
        w.node(n);
        return w.out.toByteArray();
    }
}
