package com.revivedwa.img;

import java.io.IOException;

/** Decoder for the lossless WebP format (VP8L), written from the WebP lossless bitstream specification. Pure Java 6. */
public final class Vp8lDecoder {
    private Vp8lDecoder() {}

    private static final int NUM_LITERAL = 256, NUM_LENGTH = 24, NUM_DIST = 40, MAX_CACHE_BITS = 11;
    private static final int[] CODE_LENGTH_ORDER = { 17, 18, 0, 1, 2, 3, 4, 5, 16, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15 };
    private static final int[] CODE_TO_PLANE = {
        0x18, 0x07, 0x17, 0x19, 0x28, 0x06, 0x27, 0x29, 0x16, 0x1a, 0x26, 0x2a,
        0x38, 0x05, 0x37, 0x39, 0x15, 0x1b, 0x36, 0x3a, 0x25, 0x2b, 0x48, 0x04,
        0x47, 0x49, 0x14, 0x1c, 0x35, 0x3b, 0x46, 0x4a, 0x24, 0x2c, 0x58, 0x45,
        0x4b, 0x34, 0x3c, 0x03, 0x57, 0x59, 0x13, 0x1d, 0x56, 0x5a, 0x23, 0x2d,
        0x44, 0x4c, 0x55, 0x5b, 0x33, 0x3d, 0x68, 0x02, 0x67, 0x69, 0x12, 0x1e,
        0x66, 0x6a, 0x22, 0x2e, 0x54, 0x5c, 0x43, 0x4d, 0x65, 0x6b, 0x32, 0x3e,
        0x78, 0x01, 0x77, 0x79, 0x53, 0x5d, 0x11, 0x1f, 0x64, 0x6c, 0x42, 0x4e,
        0x76, 0x7a, 0x21, 0x2f, 0x75, 0x7b, 0x31, 0x3f, 0x63, 0x6d, 0x52, 0x5e,
        0x00, 0x74, 0x7c, 0x41, 0x4f, 0x10, 0x20, 0x62, 0x6e, 0x30, 0x73, 0x7d,
        0x51, 0x5f, 0x40, 0x72, 0x7e, 0x61, 0x6f, 0x50, 0x71, 0x7f, 0x60, 0x70 };

    // ------------------------------------------------------------------ bit reader (LSB first)
    private static final class Bits {
        final byte[] b;
        int pos;           // next byte
        long acc;
        int nbits;
        final int end;
        boolean eos;

        Bits(byte[] b, int off, int len) { this.b = b; pos = off; end = off + len; }

        int read(int n) {
            if (n == 0) return 0;
            while (nbits < n) {
                int x;
                if (pos < end) x = b[pos++] & 0xFF; else { x = 0; eos = true; }
                acc |= ((long) x) << nbits;
                nbits += 8;
            }
            int v = (int) (acc & ((1L << n) - 1));
            acc >>>= n;
            nbits -= n;
            return v;
        }
    }

    // ------------------------------------------------------------------ canonical Huffman code
    private static final class Huff {
        int[] count = new int[16];     // codes of each length
        int[] symbol;                  // symbols ordered by (length, value)
        int single = -1;               // only one symbol: zero-bit code
        int maxLen;

        static Huff build(int[] lengths, int n) throws IOException {
            Huff h = new Huff();
            int used = 0, last = -1;
            for (int i = 0; i < n; i++) if (lengths[i] > 0) { used++; last = i; h.count[lengths[i]]++; }
            if (used == 0) throw new IOException("empty Huffman code");
            if (used == 1) { h.single = last; return h; }
            int left = 1;
            for (int len = 1; len < 16; len++) {
                left <<= 1;
                left -= h.count[len];
                if (left < 0) throw new IOException("over-subscribed Huffman code");
                if (h.count[len] > 0) h.maxLen = len;
            }
            if (left != 0) throw new IOException("incomplete Huffman code");
            int[] offs = new int[16];
            for (int len = 1; len < 15; len++) offs[len + 1] = offs[len] + h.count[len];
            h.symbol = new int[used];
            for (int i = 0; i < n; i++) if (lengths[i] > 0) h.symbol[offs[lengths[i]]++] = i;
            return h;
        }

        int read(Bits br) throws IOException {
            if (single >= 0) return single;
            int code = 0, first = 0, index = 0;
            for (int len = 1; len <= maxLen; len++) {
                code |= br.read(1);
                int c = count[len];
                if (code - c < first) return symbol[index + (code - first)];
                index += c;
                first += c;
                first <<= 1;
                code <<= 1;
            }
            throw new IOException("bad Huffman code in lossless image");
        }
    }

    private static final class Group { Huff green, red, blue, alpha, dist; }

    private static final class Transform {
        int type, bits, xsize, ysize;
        int[] data;
    }

    // ------------------------------------------------------------------ public API
    /** Decodes a complete VP8L chunk payload (with the 5 byte header). @return {width, height, argb...} via out param */
    public static int[] decode(byte[] d, int off, int len, int[] wh) throws IOException {
        if (len < 5 || (d[off] & 0xFF) != 0x2f) throw new IOException("bad VP8L signature");
        int b1 = d[off + 1] & 0xFF, b2 = d[off + 2] & 0xFF, b3 = d[off + 3] & 0xFF, b4 = d[off + 4] & 0xFF;
        int bitsv = b1 | (b2 << 8) | (b3 << 16) | (b4 << 24);
        int w = (bitsv & 0x3fff) + 1, h = ((bitsv >> 14) & 0x3fff) + 1;
        int version = (bitsv >>> 29) & 7;
        if (version != 0) throw new IOException("unknown VP8L version");
        wh[0] = w; wh[1] = h;
        Bits br = new Bits(d, off + 5, len - 5);
        return decodeImage(br, w, h);
    }

    /** Decodes the headerless lossless stream used inside an ALPH chunk; returns the ARGB pixels (alpha is in green). */
    public static int[] decodeHeaderless(byte[] d, int off, int len, int w, int h) throws IOException {
        return decodeImage(new Bits(d, off, len), w, h);
    }

    public static int[] info(byte[] d, int off, int len) throws IOException {
        if (len < 5 || (d[off] & 0xFF) != 0x2f) throw new IOException("bad VP8L signature");
        int bitsv = (d[off + 1] & 0xFF) | ((d[off + 2] & 0xFF) << 8) | ((d[off + 3] & 0xFF) << 16) | ((d[off + 4] & 0xFF) << 24);
        return new int[] { (bitsv & 0x3fff) + 1, ((bitsv >> 14) & 0x3fff) + 1, (bitsv >> 28) & 1 };
    }

    // ------------------------------------------------------------------ image decoding
    private static int subSample(int size, int bits) { return (size + (1 << bits) - 1) >> bits; }

    private static int[] decodeImage(Bits br, int w, int h) throws IOException {
        // transforms
        java.util.List<Transform> transforms = new java.util.ArrayList<Transform>();
        int xsize = w;
        int seen = 0;
        while (br.read(1) != 0) {
            Transform t = new Transform();
            t.type = br.read(2);
            if ((seen & (1 << t.type)) != 0) throw new IOException("transform used twice");
            seen |= 1 << t.type;
            t.xsize = xsize; t.ysize = h;
            if (t.type == 0 || t.type == 1) {
                t.bits = br.read(3) + 2;
                t.data = decodeSub(br, subSample(xsize, t.bits), subSample(h, t.bits));
            } else if (t.type == 3) {
                int num = br.read(8) + 1;
                t.bits = num > 16 ? 0 : num > 4 ? 1 : num > 2 ? 2 : 3;
                int[] pal = decodeSub(br, num, 1);
                int size = 1 << (8 >> t.bits);
                int[] full = new int[Math.max(size, 256)];
                int prev = 0;
                for (int i = 0; i < num; i++) {
                    int p = pal[i];
                    int r = (((prev >> 16) & 0xFF) + ((p >> 16) & 0xFF)) & 0xFF;
                    int g = (((prev >> 8) & 0xFF) + ((p >> 8) & 0xFF)) & 0xFF;
                    int bl = ((prev & 0xFF) + (p & 0xFF)) & 0xFF;
                    int a = (((prev >>> 24) & 0xFF) + ((p >>> 24) & 0xFF)) & 0xFF;
                    prev = (a << 24) | (r << 16) | (g << 8) | bl;
                    full[i] = prev;
                }
                t.data = full;
                xsize = subSample(xsize, t.bits);
            }
            transforms.add(t);
        }
        int[] pixels = decodeEntropy(br, xsize, h, true);
        // inverse transforms, last read first
        int curW = xsize;
        for (int i = transforms.size() - 1; i >= 0; i--) {
            Transform t = transforms.get(i);
            switch (t.type) {
                case 0: inversePredictor(t, pixels, t.xsize, t.ysize); break;
                case 1: inverseColor(t, pixels, t.xsize, t.ysize); break;
                case 2: inverseSubtractGreen(pixels); break;
                default: pixels = inverseIndexing(t, pixels, curW, t.xsize, t.ysize); curW = t.xsize; break;
            }
        }
        return pixels;
    }

    private static int[] decodeSub(Bits br, int w, int h) throws IOException { return decodeEntropy(br, w, h, false); }

    private static int[] decodeEntropy(Bits br, int w, int h, boolean level0) throws IOException {
        int cacheBits = 0;
        if (br.read(1) != 0) {
            cacheBits = br.read(4);
            if (cacheBits < 1 || cacheBits > MAX_CACHE_BITS) throw new IOException("bad colour cache size");
        }
        int metaBits = 0;
        int[] meta = null;
        int numGroups = 1;
        if (level0 && br.read(1) != 0) {
            metaBits = br.read(3) + 2;
            meta = decodeSub(br, subSample(w, metaBits), subSample(h, metaBits));
            for (int i = 0; i < meta.length; i++) {
                int g = (meta[i] >> 8) & 0xFFFF;
                if (g + 1 > numGroups) numGroups = g + 1;
            }
        }
        int cacheSize = cacheBits > 0 ? 1 << cacheBits : 0;
        Group[] groups = new Group[numGroups];
        int[] lengths = new int[NUM_LITERAL + NUM_LENGTH + (1 << MAX_CACHE_BITS)];
        for (int gI = 0; gI < numGroups; gI++) {
            Group g = new Group();
            g.green = readCode(br, NUM_LITERAL + NUM_LENGTH + cacheSize, lengths);
            g.red = readCode(br, 256, lengths);
            g.blue = readCode(br, 256, lengths);
            g.alpha = readCode(br, 256, lengths);
            g.dist = readCode(br, NUM_DIST, lengths);
            groups[gI] = g;
        }
        if (br.eos) throw new IOException("truncated lossless image header");

        int[] px = new int[w * h];
        int[] cache = cacheBits > 0 ? new int[cacheSize] : null;
        int shift = 32 - cacheBits;
        int total = w * h;
        int pos = 0, cached = 0;
        int metaW = meta == null ? 0 : subSample(w, metaBits);
        Group g = groups[0];
        while (pos < total) {
            if (meta != null) {
                int x = pos % w, y = pos / w;
                g = groups[(meta[(y >> metaBits) * metaW + (x >> metaBits)] >> 8) & 0xFFFF];
            }
            int code = g.green.read(br);
            if (code < NUM_LITERAL) {
                int red = g.red.read(br);
                int blue = g.blue.read(br);
                int alpha = g.alpha.read(br);
                px[pos++] = (alpha << 24) | (red << 16) | (code << 8) | blue;
            } else if (code < NUM_LITERAL + NUM_LENGTH) {
                int length = prefixValue(br, code - NUM_LITERAL);
                int distSym = g.dist.read(br);
                int distCode = prefixValue(br, distSym);
                int dist = planeToDistance(w, distCode);
                if (dist > pos || pos + length > total) throw new IOException("bad backward reference");
                for (int i = 0; i < length; i++) { px[pos] = px[pos - dist]; pos++; }
            } else {
                if (cache == null) throw new IOException("colour cache used but not enabled");
                // bring the cache up to date
                while (cached < pos) { int p = px[cached++]; cache[(int) (((p * 0x1e35a7bdL) & 0xFFFFFFFFL) >>> shift)] = p; }
                int key = code - (NUM_LITERAL + NUM_LENGTH);
                if (key >= cacheSize) throw new IOException("bad colour cache index");
                px[pos++] = cache[key];
            }
            if (br.eos && br.nbits <= 0) throw new IOException("truncated lossless image");
        }
        return px;
    }

    private static int prefixValue(Bits br, int prefix) {
        if (prefix < 4) return prefix + 1;
        int extra = (prefix - 2) >> 1;
        int offset = (2 + (prefix & 1)) << extra;
        return offset + br.read(extra) + 1;
    }

    private static int planeToDistance(int xsize, int planeCode) {
        if (planeCode > 120) return planeCode - 120;
        int dc = CODE_TO_PLANE[planeCode - 1];
        int yoff = dc >> 4, xoff = 8 - (dc & 0xf);
        int dist = yoff * xsize + xoff;
        return dist >= 1 ? dist : 1;
    }

    private static Huff readCode(Bits br, int alphabet, int[] lengths) throws IOException {
        java.util.Arrays.fill(lengths, 0, alphabet, 0);
        if (br.read(1) != 0) {
            int num = br.read(1) + 1;
            int first = br.read(br.read(1) == 0 ? 1 : 8);
            if (first >= alphabet) throw new IOException("bad simple code symbol");
            lengths[first] = 1;
            if (num == 2) {
                int second = br.read(8);
                if (second >= alphabet) throw new IOException("bad simple code symbol");
                lengths[second] = 1;
            }
        } else {
            int[] cl = new int[19];
            int n = br.read(4) + 4;
            for (int i = 0; i < n; i++) cl[CODE_LENGTH_ORDER[i]] = br.read(3);
            Huff lenCode = Huff.build(cl, 19);
            int maxSymbol;
            if (br.read(1) != 0) {
                int nb = 2 + 2 * br.read(3);
                maxSymbol = 2 + br.read(nb);
                if (maxSymbol > alphabet) throw new IOException("bad max symbol");
            } else maxSymbol = alphabet;
            int symbol = 0, prev = 8;
            while (symbol < alphabet) {
                if (maxSymbol-- == 0) break;
                int c = lenCode.read(br);
                if (c < 16) {
                    lengths[symbol++] = c;
                    if (c != 0) prev = c;
                } else {
                    int slot = c - 16;
                    int extra = slot == 0 ? 2 : slot == 1 ? 3 : 7;
                    int base = slot == 2 ? 11 : 3;
                    int rep = br.read(extra) + base;
                    if (symbol + rep > alphabet) throw new IOException("bad code length repeat");
                    int val = c == 16 ? prev : 0;
                    while (rep-- > 0) lengths[symbol++] = val;
                }
            }
        }
        if (br.eos) throw new IOException("truncated Huffman code");
        return Huff.build(lengths, alphabet);
    }

    // ------------------------------------------------------------------ inverse transforms
    private static void inverseSubtractGreen(int[] px) {
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            int g = (p >> 8) & 0xFF;
            int r = (((p >> 16) & 0xFF) + g) & 0xFF;
            int b = ((p & 0xFF) + g) & 0xFF;
            px[i] = (p & 0xFF00FF00) | (r << 16) | b;
        }
    }

    private static int delta(int t, int c) { return ((byte) t * (byte) c) >> 5; }

    private static void inverseColor(Transform t, int[] px, int w, int h) {
        int bw = subSample(w, t.bits);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int m = t.data[(y >> t.bits) * bw + (x >> t.bits)];
                int g2r = m & 0xFF, g2b = (m >> 8) & 0xFF, r2b = (m >> 16) & 0xFF;
                int p = px[y * w + x];
                int g = (p >> 8) & 0xFF;
                int r = (p >> 16) & 0xFF, b = p & 0xFF;
                r = (r + delta(g2r, g)) & 0xFF;
                b = (b + delta(g2b, g)) & 0xFF;
                b = (b + delta(r2b, r)) & 0xFF;
                px[y * w + x] = (p & 0xFF00FF00) | (r << 16) | b;
            }
        }
    }

    private static int[] inverseIndexing(Transform t, int[] px, int packedW, int w, int h) {
        int[] out = new int[w * h];
        int bitsPerPixel = 8 >> t.bits;
        int[] pal = t.data;
        if (t.bits == 0) {
            for (int i = 0; i < out.length; i++) out[i] = pal[(px[i] >> 8) & 0xFF];
            return out;
        }
        int count = 1 << t.bits, mask = (1 << bitsPerPixel) - 1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int packed = (px[y * packedW + (x >> t.bits)] >> 8) & 0xFF;
                int idx = (packed >> ((x & (count - 1)) * bitsPerPixel)) & mask;
                out[y * w + x] = pal[idx];
            }
        }
        return out;
    }

    private static int avg2(int a, int b) {
        int r = 0;
        for (int s = 0; s < 32; s += 8) r |= ((((a >>> s) & 0xFF) + ((b >>> s) & 0xFF)) >> 1) << s;
        return r;
    }

    private static int clamp(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }

    private static int select(int l, int t, int tl) {
        int pl = 0, pt = 0;
        for (int s = 0; s < 32; s += 8) {
            int a = (l >>> s) & 0xFF, b = (t >>> s) & 0xFF, c = (tl >>> s) & 0xFF;
            int p = a + b - c;
            pl += Math.abs(p - a);
            pt += Math.abs(p - b);
        }
        return pl < pt ? l : t;
    }

    private static int clampAddSubFull(int a, int b, int c) {
        int r = 0;
        for (int s = 0; s < 32; s += 8) r |= clamp(((a >>> s) & 0xFF) + ((b >>> s) & 0xFF) - ((c >>> s) & 0xFF)) << s;
        return r;
    }

    private static int clampAddSubHalf(int a, int b) {
        int r = 0;
        for (int s = 0; s < 32; s += 8) {
            int x = (a >>> s) & 0xFF, y = (b >>> s) & 0xFF;
            r |= clamp(x + (x - y) / 2) << s;
        }
        return r;
    }

    private static int addPixels(int a, int b) {
        int r = 0;
        for (int s = 0; s < 32; s += 8) r |= ((((a >>> s) & 0xFF) + ((b >>> s) & 0xFF)) & 0xFF) << s;
        return r;
    }

    private static int predict(int mode, int[] px, int i, int w) {
        int L = px[i - 1], T = px[i - w], TL = px[i - w - 1], TR = px[i - w + 1];
        switch (mode) {
            case 0: return 0xFF000000;
            case 1: return L;
            case 2: return T;
            case 3: return TR;
            case 4: return TL;
            case 5: return avg2(avg2(L, TR), T);
            case 6: return avg2(L, TL);
            case 7: return avg2(L, T);
            case 8: return avg2(TL, T);
            case 9: return avg2(T, TR);
            case 10: return avg2(avg2(L, TL), avg2(T, TR));
            case 11: return select(L, T, TL);
            case 12: return clampAddSubFull(L, T, TL);
            case 13: return clampAddSubHalf(avg2(L, T), TL);
            default: return 0xFF000000;   // 14, 15: treated as black
        }
    }

    private static void inversePredictor(Transform t, int[] px, int w, int h) {
        int bw = subSample(w, t.bits);
        px[0] = addPixels(px[0], 0xFF000000);
        for (int x = 1; x < w; x++) px[x] = addPixels(px[x], px[x - 1]);
        for (int y = 1; y < h; y++) {
            int row = y * w;
            px[row] = addPixels(px[row], px[row - w]);
            for (int x = 1; x < w; x++) {
                int mode = (t.data[(y >> t.bits) * bw + (x >> t.bits)] >> 8) & 0xF;
                px[row + x] = addPixels(px[row + x], predict(mode, px, row + x, w));
            }
        }
    }
}
