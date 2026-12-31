package com.revivedwa.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import com.revivedwa.img.WebP;
import com.revivedwa.wa.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Stickers are WebP files, which Android 2.3 cannot open. We decode them ourselves (pure Java), keep a small PNG copy
 * of the picture in the cache so the work is only done once, and a few bitmaps in memory.
 */
public final class StickerUtil {
    private StickerUtil() {}

    public static final int MAX_PX = 256;
    public interface Callback { void onBitmap(String path, Bitmap b); }

    private static final Map<String, Bitmap> MEM = new LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        protected boolean removeEldestEntry(Map.Entry<String, Bitmap> e) { return size() > 8; }
    };
    private static final ExecutorService POOL = Executors.newSingleThreadExecutor();
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private static final Map<String, String> ERRORS = new java.util.HashMap<String, String>();

    /** Why the sticker at this path could not be decoded (short text), or null. */
    public static synchronized String error(String path) { return ERRORS.get(path); }

    private static String hex(byte[] b, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, b.length); i++) sb.append(String.format("%02x", b[i] & 0xFF));
        return sb.toString();
    }

    public static synchronized Bitmap cached(String path) { return MEM.get(path); }

    /** Decodes in the background and calls back on the UI thread (b == null if the file can't be read). */
    public static void load(final Context ctx, final String path, final Callback cb) {
        POOL.submit(new Runnable() {
            public void run() {
                final Bitmap b = loadBlocking(ctx, path);
                UI.post(new Runnable() { public void run() { cb.onBitmap(path, b); } });
            }
        });
    }

    public static Bitmap loadBlocking(Context ctx, String path) {
        Bitmap b = cached(path);
        if (b != null) return b;
        File f = new File(path);
        if (!f.isFile()) return null;
        File png = new File(ctx.getCacheDir(), "stk-" + Integer.toHexString((path + f.length() + f.lastModified()).hashCode()) + ".png");
        try {
            if (png.isFile()) b = BitmapFactory.decodeFile(png.getPath());
            if (b == null) {
                byte[] data = readAll(f);
                if (WebP.looksLikeWebP(data)) {
                    WebP.Image im = WebP.decode(data);
                    b = Bitmap.createBitmap(im.argb, im.width, im.height, Bitmap.Config.ARGB_8888);
                    if (Math.max(im.width, im.height) > MAX_PX) {
                        float s = (float) MAX_PX / Math.max(im.width, im.height);
                        Bitmap sb = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(im.width * s)), Math.max(1, Math.round(im.height * s)), true);
                        if (sb != b) { b.recycle(); b = sb; }
                    }
                } else {
                    b = BitmapFactory.decodeByteArray(data, 0, data.length);
                }
                if (b != null) {
                    try {
                        FileOutputStream o = new FileOutputStream(png);
                        try { b.compress(Bitmap.CompressFormat.PNG, 100, o); } finally { o.close(); }
                    } catch (IOException ignored) { }
                }
            }
        } catch (IOException e) {
            noteError(path, f, e.getMessage());
        } catch (RuntimeException e) {
            noteError(path, f, e.toString());
        } catch (OutOfMemoryError e) {
            synchronized (StickerUtil.class) { MEM.clear(); }
            noteError(path, f, "out of memory");
        }
        if (b != null) synchronized (StickerUtil.class) { MEM.put(path, b); }
        return b;
    }

    private static void noteError(String path, File f, String why) {
        String head = "";
        try {
            FileInputStream in = new FileInputStream(f);
            try { byte[] h = new byte[24]; int n = in.read(h); head = hex(h, Math.max(0, n)); } finally { in.close(); }
        } catch (IOException ignored) { }
        Log.w("sticker", "could not decode " + f.getName() + " (" + f.length() + " bytes, starts " + head + "): " + why);
        synchronized (StickerUtil.class) { ERRORS.put(path, why == null ? "unknown error" : why.length() > 90 ? why.substring(0, 90) : why); }
    }

    static byte[] readAll(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream((int) Math.min(f.length() + 16, 1 << 24));
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        } finally { in.close(); }
    }

    private static final Map<String, Boolean> ANIMATED = new java.util.HashMap<String, Boolean>();

    /** Is this WebP file an animation? (Only the first bytes are read.) */
    public static synchronized boolean isAnimated(String path) {
        Boolean b = ANIMATED.get(path);
        if (b != null) return b.booleanValue();
        boolean r = false;
        try {
            java.io.RandomAccessFile f = new java.io.RandomAccessFile(path, "r");
            try {
                byte[] h = new byte[32];
                int n = f.read(h);
                // "RIFF" size "WEBP" "VP8X" size flags...: bit 1 of the flags byte = animation
                r = n >= 21 && h[0] == 'R' && h[8] == 'W' && h[12] == 'V' && h[15] == 'X' && (h[20] & 2) != 0;
            } finally { f.close(); }
        } catch (java.io.IOException ignored) { }
        ANIMATED.put(path, Boolean.valueOf(r));
        return r;
    }

    private static final Map<String, android.graphics.drawable.AnimationDrawable> ANIMS =
            new LinkedHashMap<String, android.graphics.drawable.AnimationDrawable>(4, 0.75f, true) {
                protected boolean removeEldestEntry(Map.Entry<String, android.graphics.drawable.AnimationDrawable> e) { return size() > 1; }
            };

    public static synchronized android.graphics.drawable.AnimationDrawable cachedAnimation(String path) { return ANIMS.get(path); }

    /** Decodes all frames (scaled down) into something that can be played. Blocking: call from a background thread. */
    public static android.graphics.drawable.AnimationDrawable loadAnimation(Context ctx, String path) throws IOException {
        byte[] data = readAll(new File(path));
        final android.graphics.drawable.AnimationDrawable ad = new android.graphics.drawable.AnimationDrawable();
        final android.content.res.Resources res = ctx.getResources();
        ad.setOneShot(false);
        final int[] total = { 0 };
        WebP.decodeAnimation(data, new WebP.FrameSink() {
            public boolean frame(int[] argb, int w, int h, int ms) {
                Bitmap b = Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888);
                if (Math.max(w, h) > 160) {
                    float s = 160f / Math.max(w, h);
                    Bitmap sb = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(w * s)), Math.max(1, Math.round(h * s)), true);
                    if (sb != b) { b.recycle(); b = sb; }
                }
                Bitmap small = b.copy(Bitmap.Config.ARGB_4444, false);      // frames at 4 bits per channel
                if (small != null) { b.recycle(); b = small; }
                ad.addFrame(new android.graphics.drawable.BitmapDrawable(res, b), Math.max(30, ms));
                total[0] += Math.max(30, ms);
                return ad.getNumberOfFrames() < 30 && total[0] < 10000;
            }
        }, 200);
        synchronized (StickerUtil.class) { ANIMS.put(path, ad); }
        return ad;
    }

    /** "512x512 animated?" for a sticker file, or null if it isn't a WebP. */
    public static int[] probe(File f) {
        try {
            byte[] data = readAll(f);
            if (!WebP.looksLikeWebP(data)) return null;
            return WebP.size(data);
        } catch (IOException e) { return null; } catch (RuntimeException e) { return null; }
    }
}
