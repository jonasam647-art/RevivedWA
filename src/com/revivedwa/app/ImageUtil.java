package com.revivedwa.app;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;
import android.provider.MediaStore;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Image helpers that stay inside the small memory budget of a Gingerbread phone. */
final class ImageUtil {
    private ImageUtil() {}

    static final int SEND_MAX_DIM = 1280;
    static final int THUMB_MAX_DIM = 100;

    static final class Prepared {
        int width, height;
        byte[] thumb;
    }

    private static int orientationFor(Context c, Uri uri) {
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(uri, new String[] { MediaStore.Images.ImageColumns.ORIENTATION, MediaStore.MediaColumns.DATA }, null, null, null);
            if (cur != null && cur.moveToFirst()) {
                int o = cur.isNull(0) ? 0 : cur.getInt(0);
                if (o != 0) return o;
                String path = cur.getString(1);
                if (path != null) return exifDegrees(path);
            }
        } catch (RuntimeException ignored) {
        } finally { if (cur != null) cur.close(); }
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) return exifDegrees(uri.getPath());
        return 0;
    }

    private static int exifDegrees(String path) {
        try {
            android.media.ExifInterface ex = new android.media.ExifInterface(path);
            int o = ex.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL);
            if (o == android.media.ExifInterface.ORIENTATION_ROTATE_90) return 90;
            if (o == android.media.ExifInterface.ORIENTATION_ROTATE_180) return 180;
            if (o == android.media.ExifInterface.ORIENTATION_ROTATE_270) return 270;
        } catch (IOException ignored) { }
        return 0;
    }

    private static byte[] jpeg(Bitmap b, int quality) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, quality, o);
        return o.toByteArray();
    }

    /** Reads the picked image, scales it down, fixes its rotation and writes a JPEG to out. */
    static Prepared prepare(Context c, Uri uri, File out) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        InputStream in = c.getContentResolver().openInputStream(uri);
        if (in == null) throw new IOException("can't open the picture");
        try { BitmapFactory.decodeStream(in, null, o); } finally { in.close(); }
        if (o.outWidth <= 0 || o.outHeight <= 0) throw new IOException("that file isn't a picture I can read");
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= SEND_MAX_DIM) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        Bitmap bmp = null;
        for (int attempt = 0; attempt < 3 && bmp == null; attempt++) {
            in = c.getContentResolver().openInputStream(uri);
            try {
                bmp = BitmapFactory.decodeStream(in, null, o2);
            } catch (OutOfMemoryError e) {
                o2.inSampleSize *= 2;
                bmp = null;
            } finally { if (in != null) in.close(); }
        }
        if (bmp == null) throw new IOException("not enough memory to read that picture");
        int deg = orientationFor(c, uri);
        int w = bmp.getWidth(), h = bmp.getHeight();
        float scale = Math.min(1f, (float) SEND_MAX_DIM / Math.max(w, h));
        if (scale < 1f || deg != 0) {
            Matrix m = new Matrix();
            if (scale < 1f) m.postScale(scale, scale);
            if (deg != 0) m.postRotate(deg);
            Bitmap nb = Bitmap.createBitmap(bmp, 0, 0, w, h, m, true);
            if (nb != bmp) { bmp.recycle(); bmp = nb; }
        }
        Prepared p = new Prepared();
        p.width = bmp.getWidth();
        p.height = bmp.getHeight();
        FileOutputStream fo = new FileOutputStream(out);
        try { bmp.compress(Bitmap.CompressFormat.JPEG, 80, fo); } finally { fo.close(); }
        float ts = Math.min(1f, (float) THUMB_MAX_DIM / Math.max(p.width, p.height));
        Bitmap th = Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(p.width * ts)), Math.max(1, Math.round(p.height * ts)), true);
        p.thumb = jpeg(th, 60);
        if (th != bmp) th.recycle();
        bmp.recycle();
        return p;
    }

    /** Decodes a file so that its longest side is at most maxDim pixels. */
    static Bitmap decodeFile(String path, int maxDim) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        if (o.outWidth <= 0) return null;
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= maxDim) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        if (maxDim <= 512) { o2.inPreferredConfig = Bitmap.Config.RGB_565; o2.inDither = true; }   // previews: half the memory
        for (int i = 0; i < 3; i++) {
            try { return BitmapFactory.decodeFile(path, o2); }
            catch (OutOfMemoryError e) { o2.inSampleSize *= 2; o2.inPreferredConfig = Bitmap.Config.RGB_565; }
        }
        return null;
    }

    static Bitmap decodeBytes(byte[] b) {
        if (b == null || b.length == 0) return null;
        try { return BitmapFactory.decodeByteArray(b, 0, b.length); } catch (OutOfMemoryError e) { return null; }
    }
}
