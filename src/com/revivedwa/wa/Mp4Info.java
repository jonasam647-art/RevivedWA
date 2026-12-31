package com.revivedwa.wa;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/** Reads just enough of an MP4/3GP file to tell which codecs it uses (so we can warn before sending something others can't play). */
public final class Mp4Info {
    public String brand = "";
    public String videoCodec = "";   // e.g. avc1, mp4v, s263, hvc1
    public String audioCodec = "";   // e.g. mp4a, samr, sawb
    public int width, height;
    public int avcProfile, avcLevel;
    public long durationMs;
    public boolean moovFirst;
    public boolean hasMoov;

    public String describe() {
        StringBuilder sb = new StringBuilder();
        sb.append("container=").append(brand.trim());
        sb.append(" video=").append(videoCodec.length() == 0 ? "none" : videoCodec);
        if (avcProfile != 0) sb.append("(profile ").append(avcProfile).append(" level ").append(avcLevel).append(')');
        sb.append(" audio=").append(audioCodec.length() == 0 ? "none" : audioCodec);
        sb.append(' ').append(width).append('x').append(height).append(' ').append(durationMs / 1000.0).append("s");
        sb.append(moovFirst ? " moov-first" : " moov-last");
        return sb.toString();
    }

    private static int be32(byte[] b, int o) { return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF); }
    private static int be16(byte[] b, int o) { return ((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF); }
    private static String fourcc(byte[] b, int o) { return new String(b, o, 4); }

    public static Mp4Info parse(File f) throws IOException {
        Mp4Info info = new Mp4Info();
        RandomAccessFile r = new RandomAccessFile(f, "r");
        try {
            long len = r.length();
            long pos = 0;
            boolean mdatSeen = false;
            byte[] hdr = new byte[16];
            while (pos + 8 <= len) {
                r.seek(pos);
                r.readFully(hdr, 0, 8);
                long size = be32(hdr, 0) & 0xFFFFFFFFL;
                String type = fourcc(hdr, 4);
                long header = 8;
                if (size == 1) { r.readFully(hdr, 8, 8); size = ((long) be32(hdr, 8) << 32) | (be32(hdr, 12) & 0xFFFFFFFFL); header = 16; }
                else if (size == 0) size = len - pos;
                if (size < header) break;
                if (type.equals("ftyp")) {
                    byte[] b = new byte[(int) Math.min(size - header, 64)];
                    r.readFully(b);
                    if (b.length >= 4) info.brand = fourcc(b, 0);
                } else if (type.equals("mdat")) {
                    mdatSeen = true;
                } else if (type.equals("moov") && size - header < (8L << 20)) {
                    byte[] b = new byte[(int) (size - header)];
                    r.readFully(b);
                    info.hasMoov = true;
                    info.moovFirst = !mdatSeen;
                    parseMoov(b, 0, b.length, info);
                }
                pos += size;
            }
        } finally { r.close(); }
        return info;
    }

    private static void parseMoov(byte[] b, int start, int end, Mp4Info info) {
        int p = start;
        while (p + 8 <= end) {
            long size = be32(b, p) & 0xFFFFFFFFL;
            String type = fourcc(b, p + 4);
            if (size < 8 || p + size > end) break;
            int body = p + 8, bodyEnd = (int) (p + size);
            if (type.equals("trak") || type.equals("mdia") || type.equals("minf") || type.equals("stbl")) {
                parseMoov(b, body, bodyEnd, info);
            } else if (type.equals("mvhd") && bodyEnd - body >= 20) {
                int version = b[body] & 0xFF;
                if (version == 0) {
                    long ts = be32(b, body + 12) & 0xFFFFFFFFL, dur = be32(b, body + 16) & 0xFFFFFFFFL;
                    if (ts > 0) info.durationMs = dur * 1000L / ts;
                }
            } else if (type.equals("stsd") && bodyEnd - body >= 16) {
                int entry = body + 8;
                String codec = fourcc(b, entry + 4);
                if (codec.equals("avc1") || codec.equals("avc3") || codec.equals("mp4v") || codec.equals("s263") || codec.equals("hvc1") || codec.equals("hev1") || codec.equals("vp09") || codec.equals("av01")) {
                    if (info.videoCodec.length() == 0) {
                        info.videoCodec = codec;
                        if (entry + 36 <= bodyEnd) { info.width = be16(b, entry + 32); info.height = be16(b, entry + 34); }
                        // child boxes of a visual sample entry start 78 bytes after the 8-byte header
                        int q = entry + 8 + 78, entryEnd = Math.min(bodyEnd, entry + (int) (be32(b, entry) & 0x7FFFFFFF));
                        while (q + 8 <= entryEnd) {
                            long cs = be32(b, q) & 0xFFFFFFFFL;
                            if (cs < 8 || q + cs > entryEnd) break;
                            if (fourcc(b, q + 4).equals("avcC") && cs >= 13) { info.avcProfile = b[q + 9] & 0xFF; info.avcLevel = b[q + 11] & 0xFF; }
                            q += (int) cs;
                        }
                    }
                } else if (codec.equals("mp4a") || codec.equals("samr") || codec.equals("sawb") || codec.equals("ac-3") || codec.equals("ec-3") || codec.equals("alac") || codec.equals("sowt") || codec.equals("Opus")) {
                    if (info.audioCodec.length() == 0) info.audioCodec = codec;
                }
            }
            p += (int) size;
        }
    }

    /** Problems that make it likely the other person's WhatsApp can't play this file, or null. */
    public String compatibilityProblem() {
        if (!hasMoov) return "the file has no video index (it looks incomplete or damaged)";
        if (videoCodec.length() == 0) return "no video track was found in it";
        if (!videoCodec.equals("avc1") && !videoCodec.equals("avc3"))
            return "it uses the " + codecName(videoCodec) + " video format; WhatsApp expects H.264";
        if (audioCodec.length() > 0 && !audioCodec.equals("mp4a"))
            return "it has " + codecName(audioCodec) + " audio; WhatsApp expects AAC";
        return null;
    }

    private static String codecName(String c) {
        if (c.equals("mp4v")) return "MPEG-4 (old)";
        if (c.equals("s263")) return "H.263 (old)";
        if (c.equals("samr")) return "AMR";
        if (c.equals("sawb")) return "AMR-WB";
        if (c.equals("hvc1") || c.equals("hev1")) return "H.265";
        return c;
    }
}
