package com.revivedwa.wa;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/** Recognises the video containers WhatsApp accepts (MP4/MOV/3GP) from the first bytes of a file. */
public final class MediaSniff {
    private MediaSniff() {}

    /** @return "video/mp4", "video/3gpp", "video/quicktime", or null if it is not a supported video container */
    public static String videoMime(File f) {
        byte[] h = new byte[16];
        try {
            InputStream in = new FileInputStream(f);
            try {
                int n = 0, r;
                while (n < h.length && (r = in.read(h, n, h.length - n)) > 0) n += r;
                if (n < 12) return null;
            } finally { in.close(); }
        } catch (IOException e) { return null; }
        if (h[4] != 'f' || h[5] != 't' || h[6] != 'y' || h[7] != 'p') return null;
        String brand = new String(h, 8, 4);
        if (brand.startsWith("3g")) return "video/3gpp";
        if (brand.equals("qt  ")) return "video/quicktime";
        return "video/mp4";
    }
}
