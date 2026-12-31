package com.revivedwa.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import com.revivedwa.wa.Log;
import com.revivedwa.wa.WaClient;
import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Profile pictures of contacts and groups: kept as small files, shown as circles. They are fetched in the background,
 * one at a time, and refreshed now and then. When there is none (or we may not see it) the default silhouette is used.
 */
public final class Avatars {
    private Avatars() {}

    private static final long REFRESH_HAVE_MS = 6L * 3600 * 1000;
    private static final long REFRESH_NONE_MS = 12L * 3600 * 1000;

    private static final Map<String, Bitmap> MEM = new LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        protected boolean removeEldestEntry(Map.Entry<String, Bitmap> e) { return size() > 60; }
    };
    private static final Set<String> INFLIGHT = new HashSet<String>();
    private static final Map<String, Long> LAST_TRY = new HashMap<String, Long>();
    private static final java.util.concurrent.ExecutorService QUEUE = java.util.concurrent.Executors.newSingleThreadExecutor();

    private static SharedPreferences prefs(Context c) { return c.getApplicationContext().getSharedPreferences("avatars", Context.MODE_PRIVATE); }

    private static File fileFor(Context c, String jid) {
        File d = new File(c.getApplicationContext().getFilesDir(), "avatars");
        d.mkdirs();
        return new File(d, Integer.toHexString(jid.hashCode()) + ".jpg");
    }

    /** The default silhouette, as a circle. */
    public static Bitmap placeholder(Context c, int sizePx) {
        String key = "default@" + sizePx;
        synchronized (Avatars.class) {
            Bitmap b = MEM.get(key);
            if (b == null) { b = Ui.circular(Ui.bitmap(c, "avatar_default"), sizePx); MEM.put(key, b); }
            return b;
        }
    }

    /** The picture to show now (the placeholder if we have none yet). May start a background download. */
    public static Bitmap get(Context c, String jid, int sizePx) {
        String key = jid + "@" + sizePx;
        synchronized (Avatars.class) {
            Bitmap b = MEM.get(key);
            if (b != null) return b;
        }
        File f = fileFor(c, jid);
        Bitmap out = null;
        if (f.isFile()) {
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inScaled = false;
                Bitmap raw = BitmapFactory.decodeFile(f.getPath(), o);
                if (raw != null) out = Ui.circular(raw, sizePx);
            } catch (RuntimeException e) { Log.w("avatar", "bad picture file for " + jid); }
            catch (OutOfMemoryError e) { Log.w("avatar", "out of memory"); }
        }
        if (out != null) synchronized (Avatars.class) { MEM.put(key, out); }
        maybeRefresh(c, jid);
        return out != null ? out : placeholder(c, sizePx);
    }

    private static void maybeRefresh(final Context c, final String jid) {
        final App app = App.instance;
        if (app == null || app.client == null || app.state != WaClient.STATE_ONLINE) return;
        SharedPreferences p = prefs(c);
        String meta = p.getString(jid, null);   // "id|checkedAt|result"
        long checked = 0;
        String id = null, result = "";
        if (meta != null) {
            String[] parts = meta.split("\\|", -1);
            if (parts.length >= 3) { id = parts[0]; try { checked = Long.parseLong(parts[1]); } catch (NumberFormatException ignored) { } result = parts[2]; }
        }
        long now = System.currentTimeMillis();
        long maxAge = "ok".equals(result) ? REFRESH_HAVE_MS : REFRESH_NONE_MS;
        if (now - checked < maxAge) return;
        synchronized (Avatars.class) {
            Long t = LAST_TRY.get(jid);
            if (t != null && now - t < 5 * 60 * 1000L) return;      // a failed attempt: wait a bit
            if (!INFLIGHT.add(jid)) return;
            LAST_TRY.put(jid, Long.valueOf(now));
        }
        final String existing = "ok".equals(result) && fileFor(c, jid).isFile() ? id : null;
        QUEUE.submit(new Runnable() {
            public void run() {
                final WaClient client = app.client;
                if (client == null) { done(jid); return; }
                final File out = fileFor(c, jid);
                client.fetchProfilePicture(jid, existing, out, new WaClient.Callback<String>() {
                    public void done(String result, String error) {
                        long t = System.currentTimeMillis();
                        SharedPreferences.Editor e = prefs(c).edit();
                        if (result != null && result.startsWith("ok:")) {
                            e.putString(jid, result.substring(3) + "|" + t + "|ok");
                            synchronized (Avatars.class) { java.util.Iterator<String> it = MEM.keySet().iterator(); while (it.hasNext()) if (it.next().startsWith(jid + "@")) it.remove(); }
                            Log.i("avatar", "got the picture of " + jid);
                        } else if (result != null) {
                            e.putString(jid, "|" + t + "|" + result);
                            if ("none".equals(result)) out.delete();
                            Log.d("avatar", "no picture for " + jid + " (" + result + ")");
                        } else {
                            Log.w("avatar", "could not get the picture of " + jid + ": " + error);
                        }
                        e.commit();
                        Avatars.done(jid);
                        if (result != null && result.startsWith("ok:")) app.notifyData();
                        try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                    }
                });
            }
        });
    }

    private static void done(String jid) { synchronized (Avatars.class) { INFLIGHT.remove(jid); } }
}
