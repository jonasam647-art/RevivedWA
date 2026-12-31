package com.revivedwa.app;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.provider.MediaStore;
import com.revivedwa.wa.MediaSniff;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Prepares a picked or recorded video for sending. This phone can't convert videos, so only MP4/3GP files are accepted as they are. */
final class VideoUtil {
    private VideoUtil() {}

    static final long MAX_BYTES = 60L * 1024 * 1024;

    static final class Prepared {
        File file;
        String mime;
        int seconds, width, height;
        byte[] thumb;
        /** Codec details for the log. */
        String details = "";
        /** Why the other person may not be able to play this, or null if it looks fine. */
        String problem;
    }

    private static String pathOf(Context c, Uri uri) {
        if ("file".equals(uri.getScheme())) return uri.getPath();
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(uri, new String[] { MediaStore.MediaColumns.DATA }, null, null, null);
            if (cur != null && cur.moveToFirst()) {
                String p = cur.getString(0);
                if (p != null && new File(p).isFile()) return p;
            }
        } catch (RuntimeException ignored) {
        } finally { if (cur != null) cur.close(); }
        return null;
    }

    static Prepared prepare(Context c, Uri uri, File tmpDir) throws IOException {
        File f;
        String p = pathOf(c, uri);
        if (p != null) {
            f = new File(p);
        } else {
            tmpDir.mkdirs();
            f = new File(tmpDir, "video-" + System.currentTimeMillis() + ".mp4");
            InputStream in = c.getContentResolver().openInputStream(uri);
            if (in == null) throw new IOException("can't open the video");
            OutputStream o = new FileOutputStream(f);
            try {
                byte[] buf = new byte[32768];
                long total = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    o.write(buf, 0, n);
                    total += n;
                    if (total > MAX_BYTES) { f.delete(); throw new IOException("that video is too big (the limit here is 60 MB)"); }
                }
            } finally { in.close(); o.close(); }
        }
        if (f.length() > MAX_BYTES) throw new IOException("that video is too big (" + (f.length() / 1048576) + " MB; the limit here is 60 MB)");
        String mime = MediaSniff.videoMime(f);
        if (mime == null) throw new IOException("only MP4 or 3GP videos can be sent - this phone can't convert other formats");
        Prepared r = new Prepared();
        r.file = f;
        r.mime = mime;
        try {
            com.revivedwa.wa.Mp4Info info = com.revivedwa.wa.Mp4Info.parse(f);
            r.details = info.describe();
            r.problem = info.compatibilityProblem();
            com.revivedwa.wa.Log.i("video", "file check: " + r.details + (r.problem != null ? " | PROBLEM: " + r.problem : ""));
            if ((info.videoCodec.equals("avc1") || info.videoCodec.equals("avc3")) && (info.audioCodec.length() == 0 || info.audioCodec.equals("mp4a"))) r.mime = "video/mp4";
            if (info.width > 0 && info.height > 0) { r.width = info.width; r.height = info.height; }
            if (info.durationMs > 0) r.seconds = (int) Math.max(1, (info.durationMs + 500) / 1000);
        } catch (IOException e) {
            com.revivedwa.wa.Log.w("video", "could not inspect the file: " + e);
            r.problem = "its format could not be checked";
        }
        if (android.os.Build.VERSION.SDK_INT >= 10) {
            try {
                int[] d = VideoApi10.details(f.getPath());   // seconds, width, height (0 when unknown)
                if (d[0] > 0 && r.seconds <= 0) r.seconds = d[0];
                if (d[1] > 0 && d[2] > 0 && r.width <= 0) { r.width = d[1]; r.height = d[2]; }
            } catch (RuntimeException e) {
                com.revivedwa.wa.Log.w("video", "could not read video details: " + e);
            }
        }
        Bitmap th = null;
        try { if (android.os.Build.VERSION.SDK_INT >= 8) th = VideoApi8.thumbnail(f.getPath()); }
        catch (RuntimeException ignored) { }
        catch (OutOfMemoryError ignored) { }
        if (th != null) {
            if (r.width <= 0 || r.height <= 0) {
                r.width = 640;
                r.height = Math.max(1, 640 * th.getHeight() / th.getWidth());
            }
            float s = Math.min(1f, 100f / Math.max(th.getWidth(), th.getHeight()));
            Bitmap small = Bitmap.createScaledBitmap(th, Math.max(1, Math.round(th.getWidth() * s)), Math.max(1, Math.round(th.getHeight() * s)), true);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            small.compress(Bitmap.CompressFormat.JPEG, 60, bo);
            r.thumb = bo.toByteArray();
            if (small != th) small.recycle();
            th.recycle();
        } else if (r.width <= 0) {
            r.width = 640;
            r.height = 480;
        }
        if (r.seconds <= 0) r.seconds = 1;
        return r;
    }
}
