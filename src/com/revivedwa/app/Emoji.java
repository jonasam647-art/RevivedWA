package com.revivedwa.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ReplacementSpan;
import android.widget.TextView;
import com.revivedwa.wa.EmojiIndex;
import com.revivedwa.wa.Log;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Emoji for a phone whose system font has none: artwork comes from sprite sheets in assets/emoji
 * (Noto Emoji, Apache 2.0), and emoji in text are replaced on screen by little images.
 */
public final class Emoji {
    private Emoji() {}

    static final int CELL = 40, COLS = 16, PER = 256;
    private static EmojiIndex index;
    private static Context appCtx;
    private static boolean failed;

    private static final Map<Integer, Bitmap> SHEETS = new LinkedHashMap<Integer, Bitmap>(8, 0.75f, true) {
        protected boolean removeEldestEntry(Map.Entry<Integer, Bitmap> e) { return size() > 5; }
    };
    private static final Paint PAINT = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);

    public static synchronized EmojiIndex index(Context c) {
        if (index == null && !failed) {
            appCtx = c.getApplicationContext();
            InputStream in = null;
            try {
                in = appCtx.getAssets().open("emoji/emoji.idx");
                index = EmojiIndex.load(in);
            } catch (IOException e) {
                failed = true;
                Log.e("emoji", "emoji index unavailable", e);
            } finally { if (in != null) try { in.close(); } catch (IOException ignored) { } }
        }
        return index;
    }

    private static final java.util.Set<Integer> EVER_LOADED = new java.util.HashSet<Integer>();
    private static volatile long lastRedraw;
    private static final java.util.Set<Integer> LOADING = new java.util.HashSet<Integer>();
    private static final java.util.concurrent.ExecutorService LOADER = java.util.concurrent.Executors.newSingleThreadExecutor();
    private static volatile Runnable onLoaded;
    private static final android.os.Handler UI = new android.os.Handler(android.os.Looper.getMainLooper());

    /** The screen that wants to be redrawn when another emoji sheet arrives. */
    public static void setOnLoaded(Runnable r) { onLoaded = r; }

    /** Returns the sheet if it is in memory; otherwise starts loading it in the background and returns null (nothing is drawn yet). */
    private static Bitmap sheet(final int n) {
        synchronized (Emoji.class) {
            Bitmap b = SHEETS.get(Integer.valueOf(n));
            if (b != null) return b;
            if (!LOADING.add(Integer.valueOf(n))) return null;
        }
        LOADER.submit(new Runnable() {
            public void run() {
                Bitmap loaded = loadSheet(n);
                synchronized (Emoji.class) { LOADING.remove(Integer.valueOf(n)); }
                // Tell the screen to redraw - but never in an endless loop if the sheets in use don't all fit in memory.
                long now = android.os.SystemClock.uptimeMillis();
                boolean firstTime;
                synchronized (Emoji.class) { firstTime = EVER_LOADED.add(Integer.valueOf(n)); }
                if (loaded != null && (firstTime || now - lastRedraw > 4000)) {
                    lastRedraw = now;
                    final Runnable r = onLoaded;
                    if (r != null) UI.post(r);
                }
            }
        });
        return null;
    }

    private static synchronized Bitmap loadSheet(int n) {
        Bitmap b = SHEETS.get(Integer.valueOf(n));
        if (b != null) return b;
        InputStream in = null;
        try {
            in = appCtx.getAssets().open("emoji/emoji_" + n + ".png");
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inScaled = false;
            o.inDither = true;
            o.inPreferredConfig = Bitmap.Config.ARGB_4444;
            b = BitmapFactory.decodeStream(in, null, o);
            if (b != null) SHEETS.put(Integer.valueOf(n), b);
        } catch (IOException e) {
            Log.e("emoji", "missing emoji sheet " + n, e);
        } catch (OutOfMemoryError e) {
            SHEETS.clear();
            Log.e("emoji", "out of memory loading emoji sheet " + n);
        } finally { if (in != null) try { in.close(); } catch (IOException ignored) { } }
        return b;
    }

    private static Bitmap tabStrip;

    /** The little category icons (smileys, animals, ...) come from their own tiny picture so they never depend on the big sheets. */
    public static void drawTab(Context ctx, Canvas c, int tab, Rect dst) {
        synchronized (Emoji.class) {
            if (tabStrip == null) {
                InputStream in = null;
                try {
                    in = ctx.getApplicationContext().getAssets().open("emoji/tabs.png");
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inScaled = false;
                    tabStrip = BitmapFactory.decodeStream(in, null, o);
                } catch (IOException e) {
                    Log.e("emoji", "missing emoji tab icons", e);
                } finally { if (in != null) try { in.close(); } catch (IOException ignored) { } }
            }
            if (tabStrip == null) return;
            c.drawBitmap(tabStrip, new Rect(tab * CELL, 0, tab * CELL + CELL, CELL), dst, PAINT);
        }
    }

    /** Draws one emoji image into dst. */
    public static void draw(Canvas c, int cell, Rect dst) {
        Bitmap b = sheet(cell / PER);
        if (b == null) return;
        int k = cell % PER;
        int sx = (k % COLS) * CELL, sy = (k / COLS) * CELL;
        c.drawBitmap(b, new Rect(sx, sy, sx + CELL, sy + CELL), dst, PAINT);
    }

    /** The picture that replaces an emoji's characters in a TextView or EditText. */
    static final class EmojiSpan extends ReplacementSpan {
        private final int cell;
        private final float scale;
        EmojiSpan(int cell, float scale) { this.cell = cell; this.scale = scale; }

        private int size(Paint p) { return Math.round(p.getTextSize() * 1.2f * scale); }

        public int getSize(Paint p, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            int s = size(p);
            if (fm != null) {
                int asc = -Math.round(s * 0.85f), desc = Math.round(s * 0.15f);
                if (asc < fm.ascent) { fm.ascent = asc; fm.top = Math.min(fm.top, asc); }
                if (desc > fm.descent) { fm.descent = desc; fm.bottom = Math.max(fm.bottom, desc); }
            }
            return s;
        }

        public void draw(Canvas c, CharSequence text, int start, int end, float x, int top, int y, int bottom, Paint p) {
            int s = size(p);
            int t = y - Math.round(s * 0.85f);
            draw(c, cell, new Rect(Math.round(x), t, Math.round(x) + s, t + s));
        }

        private static void draw(Canvas c, int cell, Rect r) { Emoji.draw(c, cell, r); }
    }

    /** text with every emoji replaced by its picture; emoji-only messages of up to 3 emoji are drawn larger. */
    public static CharSequence render(Context ctx, CharSequence text) {
        EmojiIndex x = index(ctx);
        if (x == null || text == null || text.length() == 0) return text;
        List<EmojiIndex.Match> ms = x.scan(text);
        if (ms.isEmpty()) return text;
        int only = x.emojiOnlyCount(text);
        float scale = only > 0 && only <= 3 ? 2.2f : 1f;
        SpannableStringBuilder sb = new SpannableStringBuilder(text);
        for (EmojiIndex.Match m : ms) sb.setSpan(new EmojiSpan(m.cell, scale), m.start, m.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sb;
    }

    /** Keeps the pictures in an EditText in step with what is typed. */
    public static void watch(final android.widget.EditText edit) {
        edit.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable e) {
                EmojiIndex x = index(edit.getContext());
                if (x == null) return;
                EmojiSpan[] old = e.getSpans(0, e.length(), EmojiSpan.class);
                for (EmojiSpan o : old) e.removeSpan(o);
                for (EmojiIndex.Match m : x.scan(e)) e.setSpan(new EmojiSpan(m.cell, 1f), m.start, m.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        });
    }

    /** The picture number of a single emoji, or -1. */
    static int cellOf(Context ctx, String emoji) {
        CharSequence r = render(ctx, emoji);
        if (!(r instanceof android.text.Spanned)) return -1;
        EmojiSpan[] spans = ((android.text.Spanned) r).getSpans(0, r.length(), EmojiSpan.class);
        return spans.length == 0 ? -1 : spans[0].cell;
    }

    public static void setText(TextView tv, CharSequence text) { tv.setText(render(tv.getContext(), text)); }
}
