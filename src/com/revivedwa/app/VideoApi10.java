package com.revivedwa.app;

import android.media.MediaMetadataRetriever;

/** Only loaded on Android 2.3.3+ (MediaMetadataRetriever is API 10). */
final class VideoApi10 {
    private VideoApi10() {}
    static int[] details(String path) {
        int[] r = new int[3];
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(path);
            String d = mmr.extractMetadata(9); // duration
            if (d != null) r[0] = (int) Math.max(1, (Long.parseLong(d) + 500) / 1000);
            String w = mmr.extractMetadata(18), h = mmr.extractMetadata(19);
            if (w != null && h != null) { r[1] = Integer.parseInt(w); r[2] = Integer.parseInt(h); }
        } finally {
            try { mmr.release(); } catch (RuntimeException ignored) { }
        }
        return r;
    }
}
