package com.revivedwa.audio;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/** Minimal Ogg container reader/writer for Opus streams (RFC 3533 / RFC 7845). */
public final class OggOpus {
    private OggOpus() {}

    public static final class Stream {
        public int channels = 1;
        public int preSkip;
        public int inputRate = 48000;
        public final List<byte[]> packets = new ArrayList<byte[]>();
    }

    private static final int[] CRC = new int[256];
    static {
        for (int i = 0; i < 256; i++) {
            int r = i << 24;
            for (int k = 0; k < 8; k++) r = (r & 0x80000000) != 0 ? (r << 1) ^ 0x04C11DB7 : (r << 1);
            CRC[i] = r;
        }
    }

    static int crc(byte[] d, int off, int len) {
        int c = 0;
        for (int i = 0; i < len; i++) c = (c << 8) ^ CRC[((c >>> 24) ^ (d[off + i] & 0xFF)) & 0xFF];
        return c;
    }

    // ------------------------------------------------------------------ reading

    private static int le32(byte[] b, int o) { return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24); }

    /** Parses a complete Ogg Opus file held in memory. */
    public static Stream read(byte[] d) throws IOException {
        Stream s = new Stream();
        int pos = 0;
        ByteArrayOutputStream cur = new ByteArrayOutputStream();
        boolean headSeen = false, tagsSeen = false;
        while (pos + 27 <= d.length) {
            if (d[pos] != 'O' || d[pos + 1] != 'g' || d[pos + 2] != 'g' || d[pos + 3] != 'S') throw new IOException("not an Ogg file (lost sync at byte " + pos + ")");
            int nseg = d[pos + 26] & 0xFF;
            if (pos + 27 + nseg > d.length) throw new IOException("truncated Ogg page");
            int dataLen = 0;
            for (int i = 0; i < nseg; i++) dataLen += d[pos + 27 + i] & 0xFF;
            int dataStart = pos + 27 + nseg;
            if (dataStart + dataLen > d.length) throw new IOException("truncated Ogg page data");
            int off = dataStart;
            for (int i = 0; i < nseg; i++) {
                int sl = d[pos + 27 + i] & 0xFF;
                cur.write(d, off, sl);
                off += sl;
                if (sl < 255) {
                    byte[] pkt = cur.toByteArray();
                    cur.reset();
                    if (!headSeen) {
                        if (pkt.length < 19 || pkt[0] != 'O' || pkt[1] != 'p' || pkt[2] != 'u' || pkt[3] != 's' || pkt[4] != 'H') throw new IOException("this is not an Opus stream");
                        s.channels = pkt[9] & 0xFF;
                        s.preSkip = (pkt[10] & 0xFF) | ((pkt[11] & 0xFF) << 8);
                        s.inputRate = le32(pkt, 12);
                        headSeen = true;
                    } else if (!tagsSeen) {
                        tagsSeen = true;
                    } else {
                        s.packets.add(pkt);
                    }
                }
            }
            pos = dataStart + dataLen;
        }
        if (!headSeen) throw new IOException("no Opus header found");
        return s;
    }

    // ------------------------------------------------------------------ writing

    /** Writes an Ogg Opus stream; call packet() for every 20 ms frame (960 samples at 48 kHz) and finish() at the end. */
    public static final class Writer {
        private final OutputStream out;
        private final int serial;
        private int seq;
        private long granule;
        private final List<byte[]> pending = new ArrayList<byte[]>();
        private final int preSkip;
        private boolean finished;

        public Writer(OutputStream out, int channels, int inputRate, int preSkip) throws IOException {
            this.out = out;
            this.serial = new java.util.Random().nextInt();
            this.preSkip = preSkip;
            granule = 0;
            byte[] head = new byte[19];
            byte[] magic = { 'O', 'p', 'u', 's', 'H', 'e', 'a', 'd' };
            System.arraycopy(magic, 0, head, 0, 8);
            head[8] = 1;
            head[9] = (byte) channels;
            head[10] = (byte) preSkip; head[11] = (byte) (preSkip >> 8);
            head[12] = (byte) inputRate; head[13] = (byte) (inputRate >> 8); head[14] = (byte) (inputRate >> 16); head[15] = (byte) (inputRate >> 24);
            head[16] = 0; head[17] = 0; head[18] = 0;
            List<byte[]> one = new ArrayList<byte[]>();
            one.add(head);
            page(one, 0x02, 0);
            byte[] vendor = "RevivedWA".getBytes("US-ASCII");
            byte[] tags = new byte[8 + 4 + vendor.length + 4];
            byte[] tm = { 'O', 'p', 'u', 's', 'T', 'a', 'g', 's' };
            System.arraycopy(tm, 0, tags, 0, 8);
            tags[8] = (byte) vendor.length;
            System.arraycopy(vendor, 0, tags, 12, vendor.length);
            one = new ArrayList<byte[]>();
            one.add(tags);
            page(one, 0, 0);
        }

        private void page(List<byte[]> pkts, int type, long gp) throws IOException {
            ByteArrayOutputStream segs = new ByteArrayOutputStream();
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            for (byte[] p : pkts) {
                int n = p.length;
                while (n >= 255) { segs.write(255); n -= 255; }
                segs.write(n);
                data.write(p, 0, p.length);
            }
            byte[] sg = segs.toByteArray();
            if (sg.length > 255) throw new IOException("Ogg page overflow");
            byte[] db = data.toByteArray();
            byte[] pg = new byte[27 + sg.length + db.length];
            pg[0] = 'O'; pg[1] = 'g'; pg[2] = 'g'; pg[3] = 'S';
            pg[5] = (byte) type;
            for (int i = 0; i < 8; i++) pg[6 + i] = (byte) (gp >>> (8 * i));
            for (int i = 0; i < 4; i++) pg[14 + i] = (byte) (serial >>> (8 * i));
            int sn = seq++;
            for (int i = 0; i < 4; i++) pg[18 + i] = (byte) (sn >>> (8 * i));
            pg[26] = (byte) sg.length;
            System.arraycopy(sg, 0, pg, 27, sg.length);
            System.arraycopy(db, 0, pg, 27 + sg.length, db.length);
            int c = crc(pg, 0, pg.length);
            for (int i = 0; i < 4; i++) pg[22 + i] = (byte) (c >>> (8 * i));
            out.write(pg);
        }

        private void flush(boolean last) throws IOException {
            if (pending.isEmpty() && !last) return;
            page(new ArrayList<byte[]>(pending), last ? 0x04 : 0, granule);
            pending.clear();
        }

        /** Adds one encoded frame covering samples48k samples at 48 kHz. */
        public void packet(byte[] opus, int samples48k) throws IOException {
            pending.add(opus);
            granule += samples48k;
            if (pending.size() >= 25) flush(false);
        }

        public void finish(long extraGranule) throws IOException {
            if (finished) return;
            finished = true;
            granule += extraGranule;
            flush(true);
            out.flush();
        }
    }
}
