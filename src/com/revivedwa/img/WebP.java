package com.revivedwa.img;

import java.io.IOException;

/** Reads WebP files (lossy, lossless, with alpha, and the first frame of animated ones) into ARGB pixels. Pure Java 6. */
public final class WebP {
    private WebP() {}

    public static final class Image {
        public int width, height;
        public int[] argb;          // non-premultiplied
        public boolean animated;
        public boolean hasAlpha;
    }

    private static int le32(byte[] b, int o) { return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24); }
    private static int le24(byte[] b, int o) { return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16); }
    private static boolean tag(byte[] b, int o, String t) { return b[o] == t.charAt(0) && b[o + 1] == t.charAt(1) && b[o + 2] == t.charAt(2) && b[o + 3] == t.charAt(3); }

    public static boolean looksLikeWebP(byte[] d) { return d != null && d.length >= 16 && tag(d, 0, "RIFF") && tag(d, 8, "WEBP"); }

    /** @return {width, height, animated(0/1)} without decoding pixels, or throws */
    public static int[] size(byte[] d) throws IOException {
        if (!looksLikeWebP(d)) throw new IOException("not a WebP file");
        int pos = 12;
        while (pos + 8 <= d.length) {
            int len = le32(d, pos + 4);
            int body = pos + 8;
            if (len < 0 || body + len > d.length) len = d.length - body;
            if (tag(d, pos, "VP8X") && len >= 10) return new int[] { le24(d, body + 4) + 1, le24(d, body + 7) + 1, (d[body] & 2) != 0 ? 1 : 0 };
            if (tag(d, pos, "VP8 ")) { int[] wh = Vp8Decoder.info(d, body, len); return new int[] { wh[0], wh[1], 0 }; }
            if (tag(d, pos, "VP8L")) { int[] i = Vp8lDecoder.info(d, body, len); return new int[] { i[0], i[1], 0 }; }
            pos = body + len + (len & 1);
        }
        throw new IOException("no image data in WebP");
    }

    public static Image decode(byte[] d) throws IOException {
        if (!looksLikeWebP(d)) throw new IOException("not a WebP file");
        if (!hasFrames(d)) return decodeStill(d, 12, d.length);
        int pos = 12;
        int canvasW = 0, canvasH = 0;
        boolean animation = false;
        while (pos + 8 <= d.length) {
            int len = le32(d, pos + 4);
            int body = pos + 8;
            if (len < 0 || body + len > d.length) len = d.length - body;
            if (tag(d, pos, "VP8X") && len >= 10) {
                animation = (d[body] & 2) != 0;
                canvasW = le24(d, body + 4) + 1;
                canvasH = le24(d, body + 7) + 1;
            } else if (tag(d, pos, "ANMF") && len >= 16) {
                return decodeFrame(d, pos, body, len, canvasW, canvasH);
            } else if (tag(d, pos, "ALPH") || tag(d, pos, "VP8 ") || tag(d, pos, "VP8L")) {
                if (animation) { pos = body + len + (len & 1); continue; }
                return decodeStill(d, pos, d.length);
            }
            pos = body + len + (len & 1);
        }
        throw new IOException("no image data in WebP");
    }

    private static boolean hasFrames(byte[] d) {
        int pos = 12;
        while (pos + 8 <= d.length) {
            int len = le32(d, pos + 4);
            if (tag(d, pos, "ANMF")) return true;
            if (len < 0) return false;
            pos += 8 + len + (len & 1);
        }
        return false;
    }

    /** Receives the frames of an animation, each fully composed on the canvas. */
    public interface FrameSink {
        /** @return false to stop reading more frames */
        boolean frame(int[] argb, int width, int height, int durationMs);
    }

    /** Decodes every frame of an animated WebP, composing them like a browser would (disposal and blending). */
    public static void decodeAnimation(byte[] d, FrameSink sink, int maxFrames) throws IOException {
        if (!looksLikeWebP(d)) throw new IOException("not a WebP file");
        int pos = 12, cw = 0, ch = 0, count = 0;
        int[] canvas = null;
        int prevX = 0, prevY = 0, prevW = 0, prevH = 0;
        boolean prevDisposeBg = false;
        while (pos + 8 <= d.length && count < maxFrames) {
            int len = le32(d, pos + 4);
            int body = pos + 8;
            if (len < 0 || body + len > d.length) len = d.length - body;
            if (tag(d, pos, "VP8X") && len >= 10) { cw = le24(d, body + 4) + 1; ch = le24(d, body + 7) + 1; }
            else if (tag(d, pos, "ANMF") && len >= 16) {
                if (canvas == null) { if (cw <= 0 || ch <= 0) throw new IOException("animation without a canvas size"); canvas = new int[cw * ch]; }
                int fx = le24(d, body) * 2, fy = le24(d, body + 3) * 2;
                int duration = le24(d, body + 12);
                int flags = d[body + 15] & 0xFF;
                boolean disposeBg = (flags & 1) != 0, noBlend = (flags & 2) != 0;
                Image fr = decodeStill(d, body + 16, body + len);
                if (prevDisposeBg) clearRect(canvas, cw, ch, prevX, prevY, prevW, prevH);
                for (int y = 0; y < fr.height && fy + y < ch; y++) {
                    for (int x = 0; x < fr.width && fx + x < cw; x++) {
                        int src = fr.argb[y * fr.width + x];
                        int o = (fy + y) * cw + fx + x;
                        canvas[o] = noBlend ? src : blend(src, canvas[o]);
                    }
                }
                prevX = fx; prevY = fy; prevW = fr.width; prevH = fr.height; prevDisposeBg = disposeBg;
                count++;
                if (!sink.frame(canvas.clone(), cw, ch, duration)) return;
            }
            pos = body + len + (len & 1);
        }
        if (count == 0) throw new IOException("no frames in the animation");
    }

    private static void clearRect(int[] c, int cw, int ch, int x0, int y0, int w, int h) {
        for (int y = y0; y < y0 + h && y < ch; y++) for (int x = x0; x < x0 + w && x < cw; x++) c[y * cw + x] = 0;
    }

    /** libwebp's non-premultiplied "source over". */
    private static int blend(int src, int dst) {
        int sa = src >>> 24;
        if (sa == 255) return src;
        if (sa == 0) return dst;
        int da = dst >>> 24;
        int dfa = (da * (256 - sa)) >> 8;
        int ba = sa + dfa;
        long scale = (1L << 24) / ba;
        int r = (int) ((((src >> 16) & 0xFF) * (long) sa + ((dst >> 16) & 0xFF) * (long) dfa) * scale >> 24) & 0xFF;
        int g = (int) ((((src >> 8) & 0xFF) * (long) sa + ((dst >> 8) & 0xFF) * (long) dfa) * scale >> 24) & 0xFF;
        int b = (int) (((src & 0xFF) * (long) sa + (dst & 0xFF) * (long) dfa) * scale >> 24) & 0xFF;
        return (ba << 24) | (r << 16) | (g << 8) | b;
    }

    /** Decodes ALPH? + VP8/VP8L starting at chunk position 'pos' (stops at the end of 'limit'). */
    private static Image decodeStill(byte[] d, int pos, int limit) throws IOException {
        int alphOff = -1, alphLen = 0;
        while (pos + 8 <= limit) {
            int len = le32(d, pos + 4);
            int body = pos + 8;
            if (len < 0 || body + len > limit) len = limit - body;
            if (tag(d, pos, "ALPH")) { alphOff = body; alphLen = len; }
            else if (tag(d, pos, "VP8 ")) {
                Vp8Decoder dec = Vp8Decoder.decode(d, body, len);
                Image im = new Image();
                im.width = dec.width; im.height = dec.height;
                im.argb = dec.toArgb(true);
                if (alphOff >= 0) {
                    byte[] a = decodeAlpha(d, alphOff, alphLen, im.width, im.height);
                    if (a != null) {
                        for (int i = 0; i < im.argb.length; i++) im.argb[i] = (im.argb[i] & 0x00FFFFFF) | ((a[i] & 0xFF) << 24);
                        im.hasAlpha = true;
                    }
                }
                return im;
            } else if (tag(d, pos, "VP8L")) {
                int[] wh = new int[2];
                Image im = new Image();
                im.argb = Vp8lDecoder.decode(d, body, len, wh);
                im.width = wh[0]; im.height = wh[1];
                im.hasAlpha = true;
                return im;
            }
            pos = body + len + (len & 1);
        }
        throw new IOException("no image data in WebP frame");
    }

    private static Image decodeFrame(byte[] d, int pos, int body, int len, int canvasW, int canvasH) throws IOException {
        int fx = le24(d, body) * 2, fy = le24(d, body + 3) * 2;
        int fw = le24(d, body + 6) + 1, fh = le24(d, body + 9) + 1;
        Image fr = decodeStill(d, body + 16, body + len);
        Image out = new Image();
        out.animated = true;
        out.hasAlpha = true;
        if (canvasW <= 0 || canvasH <= 0) { canvasW = fx + fr.width; canvasH = fy + fr.height; }
        out.width = canvasW; out.height = canvasH;
        out.argb = new int[canvasW * canvasH];
        for (int y = 0; y < fr.height && fy + y < canvasH; y++)
            for (int x = 0; x < fr.width && fx + x < canvasW; x++) out.argb[(fy + y) * canvasW + fx + x] = fr.argb[y * fr.width + x];
        return out;
    }

    // ------------------------------------------------------------------ alpha plane
    private static byte[] decodeAlpha(byte[] d, int off, int len, int w, int h) {
        if (len < 1) return null;
        int hdr = d[off] & 0xFF;
        int compression = hdr & 3, filter = (hdr >> 2) & 3;
        byte[] a = new byte[w * h];
        try {
            if (compression == 0) {
                if (len - 1 < w * h) return null;
                System.arraycopy(d, off + 1, a, 0, w * h);
            } else if (compression == 1) {
                int[] px = Vp8lDecoder.decodeHeaderless(d, off + 1, len - 1, w, h);
                for (int i = 0; i < a.length; i++) a[i] = (byte) (px[i] >> 8);
            } else return null;
        } catch (IOException e) {
            return null;
        }
        unfilter(a, w, h, filter);
        return a;
    }

    private static void unfilter(byte[] a, int w, int h, int filter) {
        if (filter == 0) return;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            if (y == 0 || filter == 1) {
                int pred = y == 0 ? 0 : a[row - w] & 0xFF;
                if (filter == 1 || y == 0) {
                    for (int x = 0; x < w; x++) { int v = (pred + (a[row + x] & 0xFF)) & 0xFF; a[row + x] = (byte) v; pred = v; }
                    continue;
                }
            }
            if (filter == 2) {
                for (int x = 0; x < w; x++) a[row + x] = (byte) ((a[row - w + x] & 0xFF) + (a[row + x] & 0xFF));
            } else {
                int top = a[row - w] & 0xFF, topLeft = top, left = top;
                for (int x = 0; x < w; x++) {
                    top = a[row - w + x] & 0xFF;
                    int p = left + top - topLeft;
                    p = p < 0 ? 0 : p > 255 ? 255 : p;
                    left = ((a[row + x] & 0xFF) + p) & 0xFF;
                    topLeft = top;
                    a[row + x] = (byte) left;
                }
            }
        }
    }
}
