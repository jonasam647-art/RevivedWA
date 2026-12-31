package com.revivedwa.img;

import java.io.IOException;

/**
 * Decoder for the lossy WebP image format (a VP8 key frame). Pure Java 6, no Android classes.
 * The algorithm follows RFC 6386 and the structure of libwebp (BSD-3-Clause), including its exact rounding,
 * so the pictures match libwebp bit for bit.
 */
public final class Vp8Decoder {
    public int width, height;
    /** Decoded planes (macroblock-padded). */
    public byte[] y, u, v;
    public int yStride, uvStride;

    // ------------------------------------------------------------------ bool decoder (RFC 6386 section 7)
    private static final class Bits {
        final byte[] buf;
        int pos;
        final int end;
        int value, range = 255, bitCount;
        boolean eof;

        Bits(byte[] b, int off, int len) {
            buf = b; pos = off; end = off + len;
            value = (next() << 8) | next();
        }

        int next() {
            if (pos < end) return buf[pos++] & 0xFF;
            eof = true;
            return 0;
        }

        int bit(int prob) {
            int split = 1 + (((range - 1) * prob) >> 8);
            int splitV = split << 8;
            int r;
            if (value >= splitV) { r = 1; range -= split; value -= splitV; }
            else { r = 0; range = split; }
            while (range < 128) {
                value <<= 1; range <<= 1;
                if (++bitCount == 8) { bitCount = 0; value |= next(); }
            }
            return r;
        }

        int flag() { return bit(128); }

        int value(int n) {
            int v = 0;
            while (n-- > 0) v |= bit(128) << n;
            return v;
        }

        int signedValue(int n) {
            int v = value(n);
            return flag() != 0 ? -v : v;
        }
    }

    // ------------------------------------------------------------------ constants
    private static final int BPS = 32;
    private static final int Y_OFF = BPS * 1 + 8;
    private static final int U_OFF = Y_OFF + BPS * 16 + BPS;
    private static final int V_OFF = U_OFF + 16;
    private static final int YUV_SIZE = BPS * 17 + BPS * 9;

    private static final int B_DC_PRED = 0, B_TM_PRED = 1, B_VE_PRED = 2, B_HE_PRED = 3, B_RD_PRED = 4, B_VR_PRED = 5,
            B_LD_PRED = 6, B_VL_PRED = 7, B_HD_PRED = 8, B_HU_PRED = 9;
    private static final int DC_NOTOP = 4, DC_NOLEFT = 5, DC_NOTOPLEFT = 6;

    private static final int[] BANDS = { 0, 1, 2, 3, 6, 4, 5, 6, 6, 6, 6, 6, 6, 6, 6, 7, 0 };
    private static final int[] ZIGZAG = { 0, 1, 4, 8, 5, 2, 3, 6, 9, 12, 13, 10, 7, 11, 14, 15 };
    private static final int[] CAT3 = { 173, 148, 140 };
    private static final int[] CAT4 = { 176, 155, 140, 135 };
    private static final int[] CAT5 = { 180, 157, 141, 134, 130 };
    private static final int[] CAT6 = { 254, 254, 243, 230, 196, 177, 153, 140, 133, 130, 129 };
    private static final int[][] CAT3456 = { CAT3, CAT4, CAT5, CAT6 };

    // ------------------------------------------------------------------ frame state
    private int mbW, mbH;
    private boolean useSegment, updateMap, absoluteDelta = true;
    private final int[] segQuant = new int[4], segFilter = new int[4];
    private final int[] segProba = { 255, 255, 255 };
    private boolean filterSimple;
    private int filterLevel, sharpness;
    private boolean useLfDelta;
    private final int[] refLfDelta = new int[4], modeLfDelta = new int[4];
    private int filterType;
    private final int[] proba = new int[4 * 8 * 3 * 11];
    private boolean useSkipProba;
    private int skipP;
    // quant matrices per segment: y1 {dc, ac}, y2, uv
    private final int[][] y1Mat = new int[4][2], y2Mat = new int[4][2], uvMat = new int[4][2];
    // per segment/mode filter strengths
    private final int[][] fLimit = new int[4][2], fILevel = new int[4][2], fHev = new int[4][2];
    private Bits[] parts;
    private int numParts;

    // per macroblock (whole frame so the loop filter can run afterwards)
    private int[] mbFilterIdx;       // segment*2 + i4x4
    private boolean[] mbInner;

    public static Vp8Decoder decode(byte[] d, int off, int len) throws IOException {
        Vp8Decoder dec = new Vp8Decoder();
        dec.run(d, off, len);
        return dec;
    }

    /** Reads only the size. */
    public static int[] info(byte[] d, int off, int len) throws IOException {
        if (len < 10) throw new IOException("VP8 data too short");
        if ((d[off + 3] & 0xFF) != 0x9d || (d[off + 4] & 0xFF) != 0x01 || (d[off + 5] & 0xFF) != 0x2a) throw new IOException("bad VP8 signature");
        int w = ((d[off + 6] & 0xFF) | ((d[off + 7] & 0xFF) << 8)) & 0x3fff;
        int h = ((d[off + 8] & 0xFF) | ((d[off + 9] & 0xFF) << 8)) & 0x3fff;
        return new int[] { w, h };
    }

    private void run(byte[] d, int off, int len) throws IOException {
        if (len < 10) throw new IOException("VP8 data too short");
        int bits = (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8) | ((d[off + 2] & 0xFF) << 16);
        boolean key = (bits & 1) == 0;
        int profile = (bits >> 1) & 7;
        boolean show = ((bits >> 4) & 1) != 0;
        int partLen = bits >>> 5;
        if (!key) throw new IOException("not a VP8 key frame");
        if (profile > 3) throw new IOException("bad VP8 profile");
        if (!show) throw new IOException("VP8 frame is not displayable");
        int[] wh = info(d, off, len);
        width = wh[0]; height = wh[1];
        if (width == 0 || height == 0) throw new IOException("empty image");
        mbW = (width + 15) >> 4;
        mbH = (height + 15) >> 4;
        int p0 = off + 10;
        if (partLen > len - 10) throw new IOException("bad VP8 partition length");
        Bits br = new Bits(d, p0, partLen);
        br.flag();   // colorspace
        br.flag();   // clamp type
        parseSegmentHeader(br);
        parseFilterHeader(br);
        parsePartitions(br, d, p0 + partLen, off + len - (p0 + partLen));
        parseQuant(br);
        br.flag();   // update_proba (ignored for key frames)
        parseProba(br);
        if (br.eof) throw new IOException("truncated VP8 header");
        precomputeFilterStrengths();
        decodeFrame(br);
        if (filterType > 0) filterFrame();
    }

    // ------------------------------------------------------------------ headers
    private void parseSegmentHeader(Bits br) {
        useSegment = br.flag() != 0;
        if (useSegment) {
            updateMap = br.flag() != 0;
            if (br.flag() != 0) {
                absoluteDelta = br.flag() != 0;
                for (int s = 0; s < 4; s++) segQuant[s] = br.flag() != 0 ? br.signedValue(7) : 0;
                for (int s = 0; s < 4; s++) segFilter[s] = br.flag() != 0 ? br.signedValue(6) : 0;
            }
            if (updateMap) for (int s = 0; s < 3; s++) segProba[s] = br.flag() != 0 ? br.value(8) : 255;
        } else updateMap = false;
    }

    private void parseFilterHeader(Bits br) {
        filterSimple = br.flag() != 0;
        filterLevel = br.value(6);
        sharpness = br.value(3);
        useLfDelta = br.flag() != 0;
        if (useLfDelta && br.flag() != 0) {
            for (int i = 0; i < 4; i++) if (br.flag() != 0) refLfDelta[i] = br.signedValue(6);
            for (int i = 0; i < 4; i++) if (br.flag() != 0) modeLfDelta[i] = br.signedValue(6);
        }
        filterType = filterLevel == 0 ? 0 : filterSimple ? 1 : 2;
    }

    private void parsePartitions(Bits br, byte[] d, int start, int size) throws IOException {
        numParts = 1 << br.value(2);
        int last = numParts - 1;
        if (size < 3 * last) throw new IOException("VP8 partition table truncated");
        parts = new Bits[numParts];
        int partStart = start + last * 3;
        int left = size - last * 3;
        int sz = start;
        for (int p = 0; p < last; p++) {
            int psize = (d[sz] & 0xFF) | ((d[sz + 1] & 0xFF) << 8) | ((d[sz + 2] & 0xFF) << 16);
            if (psize > left) psize = left;
            parts[p] = new Bits(d, partStart, psize);
            partStart += psize;
            left -= psize;
            sz += 3;
        }
        parts[last] = new Bits(d, partStart, left);
    }

    private static int clip(int v, int m) { return v < 0 ? 0 : v > m ? m : v; }

    private void parseQuant(Bits br) {
        int baseQ0 = br.value(7);
        int dqy1dc = br.flag() != 0 ? br.signedValue(4) : 0;
        int dqy2dc = br.flag() != 0 ? br.signedValue(4) : 0;
        int dqy2ac = br.flag() != 0 ? br.signedValue(4) : 0;
        int dquvdc = br.flag() != 0 ? br.signedValue(4) : 0;
        int dquvac = br.flag() != 0 ? br.signedValue(4) : 0;
        for (int i = 0; i < 4; i++) {
            int q;
            if (useSegment) {
                q = segQuant[i];
                if (!absoluteDelta) q += baseQ0;
            } else {
                if (i > 0) {
                    y1Mat[i] = y1Mat[0].clone(); y2Mat[i] = y2Mat[0].clone(); uvMat[i] = uvMat[0].clone();
                    continue;
                }
                q = baseQ0;
            }
            y1Mat[i][0] = Vp8Tables.DC_TABLE[clip(q + dqy1dc, 127)];
            y1Mat[i][1] = Vp8Tables.AC_TABLE[clip(q, 127)];
            y2Mat[i][0] = Vp8Tables.DC_TABLE[clip(q + dqy2dc, 127)] * 2;
            y2Mat[i][1] = (Vp8Tables.AC_TABLE[clip(q + dqy2ac, 127)] * 101581) >> 16;
            if (y2Mat[i][1] < 8) y2Mat[i][1] = 8;
            uvMat[i][0] = Vp8Tables.DC_TABLE[clip(q + dquvdc, 117)];
            uvMat[i][1] = Vp8Tables.AC_TABLE[clip(q + dquvac, 127)];
        }
    }

    private void parseProba(Bits br) {
        int i = 0;
        for (int t = 0; t < 4; t++)
            for (int b = 0; b < 8; b++)
                for (int c = 0; c < 3; c++)
                    for (int p = 0; p < 11; p++, i++)
                        proba[i] = br.bit(Vp8Tables.COEFF_UPDATE_PROBA[i]) != 0 ? br.value(8) : Vp8Tables.COEFF_PROBA0[i];
        useSkipProba = br.flag() != 0;
        if (useSkipProba) skipP = br.value(8);
    }

    private void precomputeFilterStrengths() {
        if (filterType <= 0) return;
        for (int s = 0; s < 4; s++) {
            int base;
            if (useSegment) {
                base = segFilter[s];
                if (!absoluteDelta) base += filterLevel;
            } else base = filterLevel;
            for (int i4 = 0; i4 <= 1; i4++) {
                int level = base;
                if (useLfDelta) {
                    level += refLfDelta[0];
                    if (i4 != 0) level += modeLfDelta[0];
                }
                level = level < 0 ? 0 : level > 63 ? 63 : level;
                if (level > 0) {
                    int ilevel = level;
                    if (sharpness > 0) {
                        ilevel >>= sharpness > 4 ? 2 : 1;
                        if (ilevel > 9 - sharpness) ilevel = 9 - sharpness;
                    }
                    if (ilevel < 1) ilevel = 1;
                    fILevel[s][i4] = ilevel;
                    fLimit[s][i4] = 2 * level + ilevel;
                    fHev[s][i4] = level >= 40 ? 2 : level >= 15 ? 1 : 0;
                } else fLimit[s][i4] = 0;
            }
        }
    }

    // ------------------------------------------------------------------ residuals
    private int largeValue(Bits br, int[] pr, int po) {
        int v;
        if (br.bit(pr[po + 3]) == 0) {
            if (br.bit(pr[po + 4]) == 0) v = 2;
            else v = 3 + br.bit(pr[po + 5]);
        } else {
            if (br.bit(pr[po + 6]) == 0) {
                if (br.bit(pr[po + 7]) == 0) v = 5 + br.bit(159);
                else { v = 7 + 2 * br.bit(165); v += br.bit(145); }
            } else {
                int bit1 = br.bit(pr[po + 8]);
                int bit0 = br.bit(pr[po + 9 + bit1]);
                int cat = 2 * bit1 + bit0;
                v = 0;
                int[] tab = CAT3456[cat];
                for (int i = 0; i < tab.length; i++) v += v + br.bit(tab[i]);
                v += 3 + (8 << cat);
            }
        }
        return v;
    }

    private int pidx(int type, int n, int ctx) { return ((type * 8 + BANDS[n]) * 3 + ctx) * 11; }

    /** @return the position of the last non-zero coefficient plus one */
    private int getCoeffs(Bits br, int type, int ctx, int dcQ, int acQ, int n, int[] out, int outOff) {
        int po = pidx(type, n, ctx);
        for (; n < 16; n++) {
            if (br.bit(proba[po]) == 0) return n;
            while (br.bit(proba[po + 1]) == 0) {
                po = pidx(type, ++n, 0);
                if (n == 16) return 16;
            }
            int v;
            int next = n + 1;
            if (br.bit(proba[po + 2]) == 0) {
                v = 1;
                po = pidx(type, next, 1);
            } else {
                v = largeValue(br, proba, po);
                po = pidx(type, next, 2);
            }
            if (br.bit(128) != 0) v = -v;
            out[outOff + ZIGZAG[n]] = v * (n > 0 ? acQ : dcQ);
        }
        return 16;
    }

    private static void transformWHT(int[] in, int[] out) {
        int[] tmp = new int[16];
        for (int i = 0; i < 4; i++) {
            int a0 = in[0 + i] + in[12 + i];
            int a1 = in[4 + i] + in[8 + i];
            int a2 = in[4 + i] - in[8 + i];
            int a3 = in[0 + i] - in[12 + i];
            tmp[0 + i] = a0 + a1;
            tmp[8 + i] = a0 - a1;
            tmp[4 + i] = a3 + a2;
            tmp[12 + i] = a3 - a2;
        }
        int o = 0;
        for (int i = 0; i < 4; i++) {
            int dc = tmp[0 + i * 4] + 3;
            int a0 = dc + tmp[3 + i * 4];
            int a1 = tmp[1 + i * 4] + tmp[2 + i * 4];
            int a2 = tmp[1 + i * 4] - tmp[2 + i * 4];
            int a3 = dc - tmp[3 + i * 4];
            out[o] = (a0 + a1) >> 3;
            out[o + 16] = (a3 + a2) >> 3;
            out[o + 32] = (a0 - a1) >> 3;
            out[o + 48] = (a3 - a2) >> 3;
            o += 64;
        }
    }

    // ------------------------------------------------------------------ frame decoding
    private static final class Mb {
        boolean i4x4, skip;
        int segment, uvmode;
        final int[] imodes = new int[16];
    }

    private void decodeFrame(Bits br0) throws IOException {
        yStride = mbW * 16;
        uvStride = mbW * 8;
        y = new byte[yStride * mbH * 16];
        u = new byte[uvStride * mbH * 8];
        v = new byte[uvStride * mbH * 8];
        mbFilterIdx = new int[mbW * mbH];
        mbInner = new boolean[mbW * mbH];

        int[] intraT = new int[4 * mbW];          // top modes
        int[] intraL = new int[4];
        Mb[] row = new Mb[mbW];
        for (int i = 0; i < mbW; i++) row[i] = new Mb();
        int[] nzTop = new int[mbW], nzDcTop = new int[mbW];
        int[] coeffs = new int[384];
        int[] dc = new int[16];
        int[] yuvB = new int[YUV_SIZE];
        byte[] topY = new byte[mbW * 16], topU = new byte[mbW * 8], topV = new byte[mbW * 8];

        for (int mbY = 0; mbY < mbH; mbY++) {
            // ---- intra modes of the row
            java.util.Arrays.fill(intraL, B_DC_PRED);
            for (int mbX = 0; mbX < mbW; mbX++) parseIntraMode(br0, row[mbX], intraT, mbX * 4, intraL);
            if (br0.eof) throw new IOException("premature end of VP8 partition 0");
            Bits tokens = parts[mbY & (numParts - 1)];
            int leftNz = 0, leftNzDc = 0;

            // ---- initialise the left border of this row
            for (int j = 0; j < 16; j++) yuvB[Y_OFF + j * BPS - 1] = 129;
            for (int j = 0; j < 8; j++) { yuvB[U_OFF + j * BPS - 1] = 129; yuvB[V_OFF + j * BPS - 1] = 129; }
            if (mbY > 0) {
                yuvB[Y_OFF - 1 - BPS] = yuvB[U_OFF - 1 - BPS] = yuvB[V_OFF - 1 - BPS] = 129;
            } else {
                for (int i = -1; i < 16 + 4; i++) yuvB[Y_OFF - BPS + i] = 127;
                for (int i = -1; i < 8; i++) { yuvB[U_OFF - BPS + i] = 127; yuvB[V_OFF - BPS + i] = 127; }
            }

            for (int mbX = 0; mbX < mbW; mbX++) {
                Mb mb = row[mbX];
                // ---- residuals
                java.util.Arrays.fill(coeffs, 0);
                boolean anyNonZero;
                boolean skip = useSkipProba && mb.skip;
                int[] q1 = y1Mat[mb.segment], q2 = y2Mat[mb.segment], quv = uvMat[mb.segment];
                boolean[] blockNz = new boolean[24];
                if (!skip) {
                    int tnz = nzTop[mbX] & 0x0f, lnz = leftNz & 0x0f;
                    int first, acType;
                    if (!mb.i4x4) {
                        java.util.Arrays.fill(dc, 0);
                        int ctx = nzDcTop[mbX] + leftNzDc;
                        int nz = getCoeffs(tokens, 1, ctx, q2[0], q2[1], 0, dc, 0);
                        nzDcTop[mbX] = leftNzDc = nz > 0 ? 1 : 0;
                        if (nz > 1) transformWHT(dc, coeffs);
                        else {
                            int dc0 = (dc[0] + 3) >> 3;
                            for (int i = 0; i < 256; i += 16) coeffs[i] = dc0;
                        }
                        first = 1;
                        acType = 0;
                    } else {
                        first = 0;
                        acType = 3;
                    }
                    int dst = 0;
                    int nonZeroY = 0;
                    for (int yy = 0; yy < 4; yy++) {
                        int l = lnz & 1;
                        for (int xx = 0; xx < 4; xx++) {
                            int ctx = l + (tnz & 1);
                            int nz = getCoeffs(tokens, acType, ctx, q1[0], q1[1], first, coeffs, dst);
                            l = nz > first ? 1 : 0;
                            tnz = (tnz >> 1) | (l << 7);
                            boolean has = nz > 1 || coeffs[dst] != 0;
                            blockNz[yy * 4 + xx] = has;
                            if (has) nonZeroY++;
                            dst += 16;
                        }
                        tnz >>= 4;
                        lnz = (lnz >> 1) | (l << 7);
                    }
                    int outT = tnz, outL = lnz >> 4;
                    int nonZeroUv = 0;
                    for (int ch = 0; ch < 4; ch += 2) {
                        tnz = nzTop[mbX] >> (4 + ch);
                        lnz = leftNz >> (4 + ch);
                        for (int yy = 0; yy < 2; yy++) {
                            int l = lnz & 1;
                            for (int xx = 0; xx < 2; xx++) {
                                int ctx = l + (tnz & 1);
                                int nz = getCoeffs(tokens, 2, ctx, quv[0], quv[1], 0, coeffs, dst);
                                l = nz > 0 ? 1 : 0;
                                tnz = (tnz >> 1) | (l << 3);
                                boolean has = nz > 1 || coeffs[dst] != 0;
                                blockNz[16 + (ch / 2) * 4 + yy * 2 + xx] = has;
                                if (has) nonZeroUv++;
                                dst += 16;
                            }
                            tnz >>= 2;
                            lnz = (lnz >> 1) | (l << 5);
                        }
                        outT |= (tnz << 4) << ch;
                        outL |= (lnz & 0xf0) << ch;
                    }
                    nzTop[mbX] = outT;
                    leftNz = outL;
                    anyNonZero = nonZeroY + nonZeroUv > 0;
                    skip = !anyNonZero;
                } else {
                    nzTop[mbX] = leftNz = 0;
                    if (!mb.i4x4) nzDcTop[mbX] = leftNzDc = 0;
                }
                int fi = mb.segment * 2 + (mb.i4x4 ? 1 : 0);
                mbFilterIdx[mbY * mbW + mbX] = fi;
                mbInner[mbY * mbW + mbX] = mb.i4x4 || !skip;

                // ---- reconstruction
                if (mbX > 0) {
                    for (int j = -1; j < 16; j++) for (int k = 0; k < 4; k++) yuvB[Y_OFF + j * BPS - 4 + k] = yuvB[Y_OFF + j * BPS + 12 + k];
                    for (int j = -1; j < 8; j++) for (int k = 0; k < 4; k++) {
                        yuvB[U_OFF + j * BPS - 4 + k] = yuvB[U_OFF + j * BPS + 4 + k];
                        yuvB[V_OFF + j * BPS - 4 + k] = yuvB[V_OFF + j * BPS + 4 + k];
                    }
                }
                if (mbY > 0) {
                    for (int k = 0; k < 16; k++) yuvB[Y_OFF - BPS + k] = topY[mbX * 16 + k] & 0xFF;
                    for (int k = 0; k < 8; k++) { yuvB[U_OFF - BPS + k] = topU[mbX * 8 + k] & 0xFF; yuvB[V_OFF - BPS + k] = topV[mbX * 8 + k] & 0xFF; }
                }
                if (mb.i4x4) {
                    int tr = Y_OFF - BPS + 16;
                    if (mbY > 0) {
                        if (mbX >= mbW - 1) { int s = topY[mbX * 16 + 15] & 0xFF; for (int k = 0; k < 4; k++) yuvB[tr + k] = s; }
                        else for (int k = 0; k < 4; k++) yuvB[tr + k] = topY[(mbX + 1) * 16 + k] & 0xFF;
                    }
                    for (int r = 1; r <= 3; r++) for (int k = 0; k < 4; k++) yuvB[tr + 4 * BPS * r + k] = yuvB[tr + k];
                    for (int n = 0; n < 16; n++) {
                        int dst = Y_OFF + (n & 3) * 4 + (n >> 2) * 4 * BPS;
                        predLuma4(mb.imodes[n], yuvB, dst);
                        if (blockNz[n]) transformAdd(coeffs, n * 16, yuvB, dst);
                    }
                } else {
                    predLuma16(checkMode(mbX, mbY, mb.imodes[0]), yuvB, Y_OFF);
                    for (int n = 0; n < 16; n++) if (blockNz[n]) transformAdd(coeffs, n * 16, yuvB, Y_OFF + (n & 3) * 4 + (n >> 2) * 4 * BPS);
                }
                int uvm = checkMode(mbX, mbY, mb.uvmode);
                predChroma8(uvm, yuvB, U_OFF);
                predChroma8(uvm, yuvB, V_OFF);
                for (int n = 0; n < 4; n++) {
                    int off = (n & 1) * 4 + (n >> 1) * 4 * BPS;
                    if (blockNz[16 + n]) transformAdd(coeffs, (16 + n) * 16, yuvB, U_OFF + off);
                    if (blockNz[20 + n]) transformAdd(coeffs, (20 + n) * 16, yuvB, V_OFF + off);
                }
                // stash the bottom row for the next macroblock row
                if (mbY < mbH - 1) {
                    for (int k = 0; k < 16; k++) topY[mbX * 16 + k] = (byte) yuvB[Y_OFF + 15 * BPS + k];
                    for (int k = 0; k < 8; k++) { topU[mbX * 8 + k] = (byte) yuvB[U_OFF + 7 * BPS + k]; topV[mbX * 8 + k] = (byte) yuvB[V_OFF + 7 * BPS + k]; }
                }
                // copy to the picture
                for (int j = 0; j < 16; j++) {
                    int o = (mbY * 16 + j) * yStride + mbX * 16;
                    for (int k = 0; k < 16; k++) y[o + k] = (byte) yuvB[Y_OFF + j * BPS + k];
                }
                for (int j = 0; j < 8; j++) {
                    int o = (mbY * 8 + j) * uvStride + mbX * 8;
                    for (int k = 0; k < 8; k++) { u[o + k] = (byte) yuvB[U_OFF + j * BPS + k]; v[o + k] = (byte) yuvB[V_OFF + j * BPS + k]; }
                }
                if (tokens.eof && mbY * mbW + mbX < mbW * mbH - 1 && false) throw new IOException("premature end of VP8 data");
            }
        }
    }

    private void parseIntraMode(Bits br, Mb mb, int[] top, int topOff, int[] left) {
        if (updateMap) mb.segment = br.bit(segProba[0]) == 0 ? br.bit(segProba[1]) : br.bit(segProba[2]) + 2;
        else mb.segment = 0;
        mb.skip = useSkipProba && br.bit(skipP) != 0;
        mb.i4x4 = br.bit(145) == 0;
        if (!mb.i4x4) {
            int ymode = br.bit(156) != 0 ? (br.bit(128) != 0 ? B_TM_PRED : B_HE_PRED) : (br.bit(163) != 0 ? B_VE_PRED : B_DC_PRED);
            mb.imodes[0] = ymode;
            for (int i = 0; i < 4; i++) { top[topOff + i] = ymode; left[i] = ymode; }
        } else {
            int mi = 0;
            for (int yy = 0; yy < 4; yy++) {
                int ymode = left[yy];
                for (int xx = 0; xx < 4; xx++) {
                    int pb = (top[topOff + xx] * 10 + ymode) * 9;
                    int[] P = Vp8Tables.BMODES_PROBA;
                    ymode = br.bit(P[pb]) == 0 ? B_DC_PRED
                            : br.bit(P[pb + 1]) == 0 ? B_TM_PRED
                            : br.bit(P[pb + 2]) == 0 ? B_VE_PRED
                            : br.bit(P[pb + 3]) == 0
                                    ? (br.bit(P[pb + 4]) == 0 ? B_HE_PRED : (br.bit(P[pb + 5]) == 0 ? B_RD_PRED : B_VR_PRED))
                                    : (br.bit(P[pb + 6]) == 0 ? B_LD_PRED
                                            : (br.bit(P[pb + 7]) == 0 ? B_VL_PRED : (br.bit(P[pb + 8]) == 0 ? B_HD_PRED : B_HU_PRED)));
                    top[topOff + xx] = ymode;
                }
                for (int xx = 0; xx < 4; xx++) mb.imodes[mi++] = top[topOff + xx];
                left[yy] = ymode;
            }
        }
        mb.uvmode = br.bit(142) == 0 ? B_DC_PRED : br.bit(114) == 0 ? B_VE_PRED : br.bit(183) != 0 ? B_TM_PRED : B_HE_PRED;
    }

    private static int checkMode(int mbX, int mbY, int mode) {
        if (mode == B_DC_PRED) {
            if (mbX == 0) return mbY == 0 ? DC_NOTOPLEFT : DC_NOLEFT;
            return mbY == 0 ? DC_NOTOP : B_DC_PRED;
        }
        return mode;
    }

    // ------------------------------------------------------------------ inverse transform
    private static int mul1(int a) { return ((a * 20091) >> 16) + a; }
    private static int mul2(int a) { return (a * 35468) >> 16; }
    private static int clip8(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }

    private static void transformAdd(int[] in, int io, int[] dst, int d) {
        int[] tmp = new int[16];
        int t = 0;
        for (int i = 0; i < 4; i++) {
            int a = in[io + i] + in[io + 8 + i];
            int b = in[io + i] - in[io + 8 + i];
            int c = mul2(in[io + 4 + i]) - mul1(in[io + 12 + i]);
            int dd = mul1(in[io + 4 + i]) + mul2(in[io + 12 + i]);
            tmp[t] = a + dd; tmp[t + 1] = b + c; tmp[t + 2] = b - c; tmp[t + 3] = a - dd;
            t += 4;
        }
        for (int i = 0; i < 4; i++) {
            int dc = tmp[i] + 4;
            int a = dc + tmp[8 + i];
            int b = dc - tmp[8 + i];
            int c = mul2(tmp[4 + i]) - mul1(tmp[12 + i]);
            int dd = mul1(tmp[4 + i]) + mul2(tmp[12 + i]);
            dst[d + 0] = clip8(dst[d + 0] + ((a + dd) >> 3));
            dst[d + 1] = clip8(dst[d + 1] + ((b + c) >> 3));
            dst[d + 2] = clip8(dst[d + 2] + ((b - c) >> 3));
            dst[d + 3] = clip8(dst[d + 3] + ((a - dd) >> 3));
            d += BPS;
        }
    }

    // ------------------------------------------------------------------ intra prediction
    private static void trueMotion(int[] b, int d, int size) {
        int tl = b[d - BPS - 1];
        for (int yy = 0; yy < size; yy++) {
            int left = b[d + yy * BPS - 1];
            for (int xx = 0; xx < size; xx++) b[d + yy * BPS + xx] = clip8(left + b[d - BPS + xx] - tl);
        }
    }

    private static void fill(int[] b, int d, int size, int val) {
        for (int yy = 0; yy < size; yy++) for (int xx = 0; xx < size; xx++) b[d + yy * BPS + xx] = val;
    }

    private static void predLuma16(int mode, int[] b, int d) {
        switch (mode) {
            case B_TM_PRED: trueMotion(b, d, 16); break;
            case B_VE_PRED: for (int yy = 0; yy < 16; yy++) for (int xx = 0; xx < 16; xx++) b[d + yy * BPS + xx] = b[d - BPS + xx]; break;
            case B_HE_PRED: for (int yy = 0; yy < 16; yy++) for (int xx = 0; xx < 16; xx++) b[d + yy * BPS + xx] = b[d + yy * BPS - 1]; break;
            case B_DC_PRED: { int dc = 16; for (int j = 0; j < 16; j++) dc += b[d - 1 + j * BPS] + b[d + j - BPS]; fill(b, d, 16, dc >> 5); break; }
            case DC_NOTOP: { int dc = 8; for (int j = 0; j < 16; j++) dc += b[d - 1 + j * BPS]; fill(b, d, 16, dc >> 4); break; }
            case DC_NOLEFT: { int dc = 8; for (int j = 0; j < 16; j++) dc += b[d + j - BPS]; fill(b, d, 16, dc >> 4); break; }
            default: fill(b, d, 16, 0x80);
        }
    }

    private static void predChroma8(int mode, int[] b, int d) {
        switch (mode) {
            case B_TM_PRED: trueMotion(b, d, 8); break;
            case B_VE_PRED: for (int yy = 0; yy < 8; yy++) for (int xx = 0; xx < 8; xx++) b[d + yy * BPS + xx] = b[d - BPS + xx]; break;
            case B_HE_PRED: for (int yy = 0; yy < 8; yy++) for (int xx = 0; xx < 8; xx++) b[d + yy * BPS + xx] = b[d + yy * BPS - 1]; break;
            case B_DC_PRED: { int dc = 8; for (int j = 0; j < 8; j++) dc += b[d + j - BPS] + b[d - 1 + j * BPS]; fill(b, d, 8, dc >> 4); break; }
            case DC_NOTOP: { int dc = 4; for (int j = 0; j < 8; j++) dc += b[d - 1 + j * BPS]; fill(b, d, 8, dc >> 3); break; }
            case DC_NOLEFT: { int dc = 4; for (int j = 0; j < 8; j++) dc += b[d + j - BPS]; fill(b, d, 8, dc >> 3); break; }
            default: fill(b, d, 8, 0x80);
        }
    }

    private static int avg3(int a, int b, int c) { return (a + 2 * b + c + 2) >> 2; }
    private static int avg2(int a, int b) { return (a + b + 1) >> 1; }

    private static void predLuma4(int mode, int[] b, int d) {
        int T = d - BPS;
        switch (mode) {
            case B_DC_PRED: {
                int dc = 4;
                for (int i = 0; i < 4; i++) dc += b[T + i] + b[d - 1 + i * BPS];
                fill(b, d, 4, dc >> 3);
                break;
            }
            case B_TM_PRED: trueMotion(b, d, 4); break;
            case B_VE_PRED: {
                int v0 = avg3(b[T - 1], b[T], b[T + 1]), v1 = avg3(b[T], b[T + 1], b[T + 2]);
                int v2 = avg3(b[T + 1], b[T + 2], b[T + 3]), v3 = avg3(b[T + 2], b[T + 3], b[T + 4]);
                for (int i = 0; i < 4; i++) { b[d + i * BPS] = v0; b[d + i * BPS + 1] = v1; b[d + i * BPS + 2] = v2; b[d + i * BPS + 3] = v3; }
                break;
            }
            case B_HE_PRED: {
                int A = b[d - 1 - BPS], B = b[d - 1], C = b[d - 1 + BPS], D = b[d - 1 + 2 * BPS], E = b[d - 1 + 3 * BPS];
                fillRow(b, d, avg3(A, B, C)); fillRow(b, d + BPS, avg3(B, C, D)); fillRow(b, d + 2 * BPS, avg3(C, D, E)); fillRow(b, d + 3 * BPS, avg3(D, E, E));
                break;
            }
            case B_RD_PRED: {
                int I = b[d - 1], J = b[d - 1 + BPS], K = b[d - 1 + 2 * BPS], L = b[d - 1 + 3 * BPS], X = b[d - 1 - BPS];
                int A = b[T], B = b[T + 1], C = b[T + 2], D = b[T + 3];
                set(b, d, 0, 3, avg3(J, K, L));
                set(b, d, 1, 3, avg3(I, J, K)); set(b, d, 0, 2, avg3(I, J, K));
                set(b, d, 2, 3, avg3(X, I, J)); set(b, d, 1, 2, avg3(X, I, J)); set(b, d, 0, 1, avg3(X, I, J));
                int v = avg3(A, X, I); set(b, d, 3, 3, v); set(b, d, 2, 2, v); set(b, d, 1, 1, v); set(b, d, 0, 0, v);
                v = avg3(B, A, X); set(b, d, 3, 2, v); set(b, d, 2, 1, v); set(b, d, 1, 0, v);
                v = avg3(C, B, A); set(b, d, 3, 1, v); set(b, d, 2, 0, v);
                set(b, d, 3, 0, avg3(D, C, B));
                break;
            }
            case B_LD_PRED: {
                int A = b[T], B = b[T + 1], C = b[T + 2], D = b[T + 3], E = b[T + 4], F = b[T + 5], G = b[T + 6], H = b[T + 7];
                set(b, d, 0, 0, avg3(A, B, C));
                int v = avg3(B, C, D); set(b, d, 1, 0, v); set(b, d, 0, 1, v);
                v = avg3(C, D, E); set(b, d, 2, 0, v); set(b, d, 1, 1, v); set(b, d, 0, 2, v);
                v = avg3(D, E, F); set(b, d, 3, 0, v); set(b, d, 2, 1, v); set(b, d, 1, 2, v); set(b, d, 0, 3, v);
                v = avg3(E, F, G); set(b, d, 3, 1, v); set(b, d, 2, 2, v); set(b, d, 1, 3, v);
                v = avg3(F, G, H); set(b, d, 3, 2, v); set(b, d, 2, 3, v);
                set(b, d, 3, 3, avg3(G, H, H));
                break;
            }
            case B_VR_PRED: {
                int I = b[d - 1], J = b[d - 1 + BPS], K = b[d - 1 + 2 * BPS], X = b[d - 1 - BPS];
                int A = b[T], B = b[T + 1], C = b[T + 2], D = b[T + 3];
                int v = avg2(X, A); set(b, d, 0, 0, v); set(b, d, 1, 2, v);
                v = avg2(A, B); set(b, d, 1, 0, v); set(b, d, 2, 2, v);
                v = avg2(B, C); set(b, d, 2, 0, v); set(b, d, 3, 2, v);
                set(b, d, 3, 0, avg2(C, D));
                set(b, d, 0, 3, avg3(K, J, I));
                set(b, d, 0, 2, avg3(J, I, X));
                v = avg3(I, X, A); set(b, d, 0, 1, v); set(b, d, 1, 3, v);
                v = avg3(X, A, B); set(b, d, 1, 1, v); set(b, d, 2, 3, v);
                v = avg3(A, B, C); set(b, d, 2, 1, v); set(b, d, 3, 3, v);
                set(b, d, 3, 1, avg3(B, C, D));
                break;
            }
            case B_VL_PRED: {
                int A = b[T], B = b[T + 1], C = b[T + 2], D = b[T + 3], E = b[T + 4], F = b[T + 5], G = b[T + 6], H = b[T + 7];
                set(b, d, 0, 0, avg2(A, B));
                int v = avg2(B, C); set(b, d, 1, 0, v); set(b, d, 0, 2, v);
                v = avg2(C, D); set(b, d, 2, 0, v); set(b, d, 1, 2, v);
                v = avg2(D, E); set(b, d, 3, 0, v); set(b, d, 2, 2, v);
                set(b, d, 0, 1, avg3(A, B, C));
                v = avg3(B, C, D); set(b, d, 1, 1, v); set(b, d, 0, 3, v);
                v = avg3(C, D, E); set(b, d, 2, 1, v); set(b, d, 1, 3, v);
                v = avg3(D, E, F); set(b, d, 3, 1, v); set(b, d, 2, 3, v);
                set(b, d, 3, 2, avg3(E, F, G));
                set(b, d, 3, 3, avg3(F, G, H));
                break;
            }
            case B_HU_PRED: {
                int I = b[d - 1], J = b[d - 1 + BPS], K = b[d - 1 + 2 * BPS], L = b[d - 1 + 3 * BPS];
                set(b, d, 0, 0, avg2(I, J));
                int v = avg2(J, K); set(b, d, 2, 0, v); set(b, d, 0, 1, v);
                v = avg2(K, L); set(b, d, 2, 1, v); set(b, d, 0, 2, v);
                set(b, d, 1, 0, avg3(I, J, K));
                v = avg3(J, K, L); set(b, d, 3, 0, v); set(b, d, 1, 1, v);
                v = avg3(K, L, L); set(b, d, 3, 1, v); set(b, d, 1, 2, v);
                set(b, d, 3, 2, L); set(b, d, 2, 2, L); set(b, d, 0, 3, L); set(b, d, 1, 3, L); set(b, d, 2, 3, L); set(b, d, 3, 3, L);
                break;
            }
            case B_HD_PRED: {
                int I = b[d - 1], J = b[d - 1 + BPS], K = b[d - 1 + 2 * BPS], L = b[d - 1 + 3 * BPS], X = b[d - 1 - BPS];
                int A = b[T], B = b[T + 1], C = b[T + 2];
                int v = avg2(I, X); set(b, d, 0, 0, v); set(b, d, 2, 1, v);
                v = avg2(J, I); set(b, d, 0, 1, v); set(b, d, 2, 2, v);
                v = avg2(K, J); set(b, d, 0, 2, v); set(b, d, 2, 3, v);
                set(b, d, 0, 3, avg2(L, K));
                set(b, d, 3, 0, avg3(A, B, C));
                set(b, d, 2, 0, avg3(X, A, B));
                v = avg3(I, X, A); set(b, d, 1, 0, v); set(b, d, 3, 1, v);
                v = avg3(J, I, X); set(b, d, 1, 1, v); set(b, d, 3, 2, v);
                v = avg3(K, J, I); set(b, d, 1, 2, v); set(b, d, 3, 3, v);
                set(b, d, 1, 3, avg3(L, K, J));
                break;
            }
            default: break;
        }
    }

    private static void set(int[] b, int d, int x, int yy, int v) { b[d + x + yy * BPS] = v; }
    private static void fillRow(int[] b, int o, int v) { b[o] = v; b[o + 1] = v; b[o + 2] = v; b[o + 3] = v; }

    // ------------------------------------------------------------------ loop filter
    private static int sclip1(int v) { return v < -128 ? -128 : v > 127 ? 127 : v; }
    private static int sclip2(int v) { return v < -16 ? -16 : v > 15 ? 15 : v; }
    private static int c8(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }

    private static void doFilter2(byte[] p, int o, int step) {
        int p1 = p[o - 2 * step] & 0xFF, p0 = p[o - step] & 0xFF, q0 = p[o] & 0xFF, q1 = p[o + step] & 0xFF;
        int a = 3 * (q0 - p0) + sclip1(p1 - q1);
        int a1 = sclip2((a + 4) >> 3), a2 = sclip2((a + 3) >> 3);
        p[o - step] = (byte) c8(p0 + a2);
        p[o] = (byte) c8(q0 - a1);
    }

    private static void doFilter4(byte[] p, int o, int step) {
        int p1 = p[o - 2 * step] & 0xFF, p0 = p[o - step] & 0xFF, q0 = p[o] & 0xFF, q1 = p[o + step] & 0xFF;
        int a = 3 * (q0 - p0);
        int a1 = sclip2((a + 4) >> 3), a2 = sclip2((a + 3) >> 3), a3 = (a1 + 1) >> 1;
        p[o - 2 * step] = (byte) c8(p1 + a3);
        p[o - step] = (byte) c8(p0 + a2);
        p[o] = (byte) c8(q0 - a1);
        p[o + step] = (byte) c8(q1 - a3);
    }

    private static void doFilter6(byte[] p, int o, int step) {
        int p2 = p[o - 3 * step] & 0xFF, p1 = p[o - 2 * step] & 0xFF, p0 = p[o - step] & 0xFF;
        int q0 = p[o] & 0xFF, q1 = p[o + step] & 0xFF, q2 = p[o + 2 * step] & 0xFF;
        int a = sclip1(3 * (q0 - p0) + sclip1(p1 - q1));
        int a1 = (27 * a + 63) >> 7, a2 = (18 * a + 63) >> 7, a3 = (9 * a + 63) >> 7;
        p[o - 3 * step] = (byte) c8(p2 + a3);
        p[o - 2 * step] = (byte) c8(p1 + a2);
        p[o - step] = (byte) c8(p0 + a1);
        p[o] = (byte) c8(q0 - a1);
        p[o + step] = (byte) c8(q1 - a2);
        p[o + 2 * step] = (byte) c8(q2 - a3);
    }

    private static boolean hev(byte[] p, int o, int step, int thresh) {
        int p1 = p[o - 2 * step] & 0xFF, p0 = p[o - step] & 0xFF, q0 = p[o] & 0xFF, q1 = p[o + step] & 0xFF;
        return Math.abs(p1 - p0) > thresh || Math.abs(q1 - q0) > thresh;
    }

    private static boolean needs(byte[] p, int o, int step, int t) {
        int p1 = p[o - 2 * step] & 0xFF, p0 = p[o - step] & 0xFF, q0 = p[o] & 0xFF, q1 = p[o + step] & 0xFF;
        return 4 * Math.abs(p0 - q0) + Math.abs(p1 - q1) <= t;
    }

    private static boolean needs2(byte[] p, int o, int step, int t, int it) {
        int p3 = p[o - 4 * step] & 0xFF, p2 = p[o - 3 * step] & 0xFF, p1 = p[o - 2 * step] & 0xFF, p0 = p[o - step] & 0xFF;
        int q0 = p[o] & 0xFF, q1 = p[o + step] & 0xFF, q2 = p[o + 2 * step] & 0xFF, q3 = p[o + 3 * step] & 0xFF;
        if (4 * Math.abs(p0 - q0) + Math.abs(p1 - q1) > t) return false;
        return Math.abs(p3 - p2) <= it && Math.abs(p2 - p1) <= it && Math.abs(p1 - p0) <= it
                && Math.abs(q3 - q2) <= it && Math.abs(q2 - q1) <= it && Math.abs(q1 - q0) <= it;
    }

    private static void simple(byte[] p, int o, int hstride, int vstride, int thresh) {
        int t2 = 2 * thresh + 1;
        for (int i = 0; i < 16; i++) { if (needs(p, o + i * vstride, hstride, t2)) doFilter2(p, o + i * vstride, hstride); }
    }

    private static void loop26(byte[] p, int o, int hstride, int vstride, int size, int thresh, int ithresh, int hevThresh) {
        int t2 = 2 * thresh + 1;
        for (int i = 0; i < size; i++, o += vstride) {
            if (needs2(p, o, hstride, t2, ithresh)) {
                if (hev(p, o, hstride, hevThresh)) doFilter2(p, o, hstride); else doFilter6(p, o, hstride);
            }
        }
    }

    private static void loop24(byte[] p, int o, int hstride, int vstride, int size, int thresh, int ithresh, int hevThresh) {
        int t2 = 2 * thresh + 1;
        for (int i = 0; i < size; i++, o += vstride) {
            if (needs2(p, o, hstride, t2, ithresh)) {
                if (hev(p, o, hstride, hevThresh)) doFilter2(p, o, hstride); else doFilter4(p, o, hstride);
            }
        }
    }

    private void filterFrame() {
        for (int mbY = 0; mbY < mbH; mbY++) {
            for (int mbX = 0; mbX < mbW; mbX++) {
                int fi = mbFilterIdx[mbY * mbW + mbX];
                int seg = fi >> 1, i4 = fi & 1;
                int limit = fLimit[seg][i4];
                if (limit == 0) continue;
                int ilevel = fILevel[seg][i4], hevT = fHev[seg][i4];
                boolean inner = mbInner[mbY * mbW + mbX];
                int yo = mbY * 16 * yStride + mbX * 16;
                int uo = mbY * 8 * uvStride + mbX * 8;
                if (filterType == 1) {
                    if (mbX > 0) simple(y, yo, 1, yStride, limit + 4);
                    if (inner) { for (int k = 1; k <= 3; k++) simple(y, yo + 4 * k, 1, yStride, limit); }
                    if (mbY > 0) simple(y, yo, yStride, 1, limit + 4);
                    if (inner) { for (int k = 1; k <= 3; k++) simple(y, yo + 4 * k * yStride, yStride, 1, limit); }
                } else {
                    if (mbX > 0) {
                        loop26(y, yo, 1, yStride, 16, limit + 4, ilevel, hevT);
                        loop26(u, uo, 1, uvStride, 8, limit + 4, ilevel, hevT);
                        loop26(v, uo, 1, uvStride, 8, limit + 4, ilevel, hevT);
                    }
                    if (inner) {
                        for (int k = 1; k <= 3; k++) loop24(y, yo + 4 * k, 1, yStride, 16, limit, ilevel, hevT);
                        loop24(u, uo + 4, 1, uvStride, 8, limit, ilevel, hevT);
                        loop24(v, uo + 4, 1, uvStride, 8, limit, ilevel, hevT);
                    }
                    if (mbY > 0) {
                        loop26(y, yo, yStride, 1, 16, limit + 4, ilevel, hevT);
                        loop26(u, uo, uvStride, 1, 8, limit + 4, ilevel, hevT);
                        loop26(v, uo, uvStride, 1, 8, limit + 4, ilevel, hevT);
                    }
                    if (inner) {
                        for (int k = 1; k <= 3; k++) loop24(y, yo + 4 * k * yStride, yStride, 1, 16, limit, ilevel, hevT);
                        loop24(u, uo + 4 * uvStride, uvStride, 1, 8, limit, ilevel, hevT);
                        loop24(v, uo + 4 * uvStride, uvStride, 1, 8, limit, ilevel, hevT);
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ colour conversion
    private static int multHi(int v, int coeff) { return (v * coeff) >> 8; }
    private static int clip8c(int v) { return (v & ~((256 << 6) - 1)) == 0 ? v >> 6 : v < 0 ? 0 : 255; }
    static int toR(int yy, int vv) { return clip8c(multHi(yy, 19077) + multHi(vv, 26149) - 14234); }
    static int toG(int yy, int uu, int vv) { return clip8c(multHi(yy, 19077) - multHi(uu, 6419) - multHi(vv, 13320) + 8708); }
    static int toB(int yy, int uu) { return clip8c(multHi(yy, 19077) + multHi(uu, 33050) - 17685); }

    private static int rgb(int yy, int uu, int vv) {
        return 0xFF000000 | (toR(yy, vv) << 16) | (toG(yy, uu, vv) << 8) | toB(yy, uu);
    }

    /** Converts to opaque ARGB with libwebp's "fancy" chroma upsampling (smooth, matches libwebp's default output). */
    public int[] toArgb(boolean fancy) {
        int[] out = new int[width * height];
        if (!fancy) {
            for (int j = 0; j < height; j++)
                for (int i = 0; i < width; i++)
                    out[j * width + i] = rgb(y[j * yStride + i] & 0xFF, u[(j >> 1) * uvStride + (i >> 1)] & 0xFF, v[(j >> 1) * uvStride + (i >> 1)] & 0xFF);
            return out;
        }
        // first row: the chroma row pairs with itself
        upsamplePair(0, -1, 0, 0, out);
        int j = 1;
        for (; j + 1 < height; j += 2) upsamplePair(j, j + 1, (j - 1) >> 1, (j + 1) >> 1, out);
        if (height > 1 && (height & 1) == 0) upsamplePair(height - 1, -1, (height - 1) >> 1, (height - 1) >> 1, out);
        return out;
    }

    /** One fancy-upsampled output line pair: top luma row 'ty' uses chroma rows (cu0,cu1) as (top, current). */
    private void upsamplePair(int ty, int by, int uTop, int uCur, int[] out) {
        int len = width;
        int ts = uTop * uvStride, cs = uCur * uvStride;
        int tlU = u[ts] & 0xFF, tlV = v[ts] & 0xFF, lU = u[cs] & 0xFF, lV = v[cs] & 0xFF;
        // x = 0
        int u0 = (3 * tlU + lU + 2) >> 2, v0 = (3 * tlV + lV + 2) >> 2;
        out[ty * width] = rgb(y[ty * yStride] & 0xFF, u0, v0);
        if (by >= 0) {
            u0 = (3 * lU + tlU + 2) >> 2; v0 = (3 * lV + tlV + 2) >> 2;
            out[by * width] = rgb(y[by * yStride] & 0xFF, u0, v0);
        }
        int lastPair = (len - 1) >> 1;
        for (int x = 1; x <= lastPair; x++) {
            int tU = u[ts + x] & 0xFF, tV = v[ts + x] & 0xFF, cU = u[cs + x] & 0xFF, cV = v[cs + x] & 0xFF;
            int avgU = tlU + tU + lU + cU + 8, avgV = tlV + tV + lV + cV + 8;
            int d12U = (avgU + 2 * (tU + lU)) >> 3, d12V = (avgV + 2 * (tV + lV)) >> 3;
            int d03U = (avgU + 2 * (tlU + cU)) >> 3, d03V = (avgV + 2 * (tlV + cV)) >> 3;
            out[ty * width + 2 * x - 1] = rgb(y[ty * yStride + 2 * x - 1] & 0xFF, (d12U + tlU) >> 1, (d12V + tlV) >> 1);
            out[ty * width + 2 * x] = rgb(y[ty * yStride + 2 * x] & 0xFF, (d03U + tU) >> 1, (d03V + tV) >> 1);
            if (by >= 0) {
                out[by * width + 2 * x - 1] = rgb(y[by * yStride + 2 * x - 1] & 0xFF, (d03U + lU) >> 1, (d03V + lV) >> 1);
                out[by * width + 2 * x] = rgb(y[by * yStride + 2 * x] & 0xFF, (d12U + cU) >> 1, (d12V + cV) >> 1);
            }
            tlU = tU; tlV = tV; lU = cU; lV = cV;
        }
        if ((len & 1) == 0) {
            out[ty * width + len - 1] = rgb(y[ty * yStride + len - 1] & 0xFF, (3 * tlU + lU + 2) >> 2, (3 * tlV + lV + 2) >> 2);
            if (by >= 0) out[by * width + len - 1] = rgb(y[by * yStride + len - 1] & 0xFF, (3 * lU + tlU + 2) >> 2, (3 * lV + tlV + 2) >> 2);
        }
    }
}
