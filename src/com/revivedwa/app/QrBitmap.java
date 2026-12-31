package com.revivedwa.app;

import android.graphics.Bitmap;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.util.HashMap;
import java.util.Map;

final class QrBitmap {
    private QrBitmap() {}

    /** Black-on-white QR with a 4-module quiet zone, scaled by a whole number of pixels per module. */
    static Bitmap make(String text, int maxPx) throws Exception {
        Map<EncodeHintType, Object> hints = new HashMap<EncodeHintType, Object>();
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.L);
        hints.put(EncodeHintType.MARGIN, Integer.valueOf(0));
        BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints);
        int w = m.getWidth(), h = m.getHeight();
        int quiet = 4;
        int scale = Math.max(2, maxPx / (w + 2 * quiet));
        int size = (w + 2 * quiet) * scale;
        int[] px = new int[size * size];
        java.util.Arrays.fill(px, 0xFFFFFFFF);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (!m.get(x, y)) continue;
                int ox = (x + quiet) * scale, oy = (y + quiet) * scale;
                for (int dy = 0; dy < scale; dy++) {
                    int row = (oy + dy) * size + ox;
                    for (int dx = 0; dx < scale; dx++) px[row + dx] = 0xFF000000;
                }
            }
        }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888);
    }
}
