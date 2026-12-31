package com.revivedwa.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.HashMap;
import java.util.Map;

/** Colours, icons and the little widgets shared by every screen (one flat green look, dark or light). */
public final class Ui {
    private Ui() {}

    public static boolean dark = true;

    public static void init(Context c) {
        dark = c.getSharedPreferences("gwa", Context.MODE_PRIVATE).getBoolean("dark", true);
        if (android.os.Build.VERSION.SDK_INT >= 23 && c instanceof android.app.Activity) {
            final android.app.Activity act = (android.app.Activity) c;
            act.getWindow().getDecorView().post(new Runnable() { public void run() { if (!act.isFinishing()) askPermissions(act); } });
        }
    }

    private static boolean asked;

    @android.annotation.TargetApi(23)
    private static void askPermissions(android.app.Activity a) {
        if (asked) return;
        String[] all = { android.Manifest.permission.WRITE_EXTERNAL_STORAGE, android.Manifest.permission.RECORD_AUDIO };
        for (String p : all) if (a.checkSelfPermission(p) != 0) { asked = true; a.requestPermissions(all, 1); return; }
    }

    public static void setDark(Context c, boolean v) {
        dark = v;
        c.getSharedPreferences("gwa", Context.MODE_PRIVATE).edit().putBoolean("dark", v).commit();
    }

    // ------------------------------------------------------------------ colours
    private static Bitmap wall;
    private static boolean wallDark;

    /** The chat background: fills the view, keeps its shape and crops what does not fit. */
    public static Drawable wallpaper(Context c) {
        if (wall == null || wallDark != dark) {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            o.inScaled = false;
            wall = android.graphics.BitmapFactory.decodeResource(c.getResources(),
                    c.getResources().getIdentifier(dark ? "wall_dark" : "wall_light", "drawable", c.getPackageName()), o);
            wallDark = dark;
        }
        final Bitmap b = wall;
        final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        return new Drawable() {
            public void draw(android.graphics.Canvas cv) {
                android.graphics.Rect r = getBounds();
                float scale = Math.max((float) r.width() / b.getWidth(), (float) r.height() / b.getHeight());
                float w = b.getWidth() * scale, h = b.getHeight() * scale, x = r.left + (r.width() - w) / 2;
                cv.save();
                cv.clipRect(r);
                cv.drawBitmap(b, null, new RectF(x, r.top, x + w, r.top + h), p);
                cv.restore();
            }
            public void setAlpha(int a) { }
            public void setColorFilter(android.graphics.ColorFilter f) { }
            public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
        };
    }

    public static boolean merged(Context c) {
        return c.getSharedPreferences("chats", 0).getBoolean("merge", true);
    }

    public static int bg() { return dark ? 0xFF111B21 : 0xFFFFFFFF; }
    public static int bar() { return dark ? 0xFF1F2C34 : 0xFF075E54; }
    public static int accent() { return dark ? 0xFF00A884 : 0xFF25A33A; }
    public static int text() { return dark ? 0xFFECECEC : 0xFF222222; }
    public static int sub() { return dark ? 0xFF95A5A6 : 0xFF777777; }
    public static int divider() { return dark ? 0xFF222E35 : 0xFFE6E6E6; }
    public static int bubbleIn() { return dark ? 0xFF263338 : 0xFFFFFFFF; }
    public static int bubbleOut() { return dark ? 0xFF1F4D3D : 0xFFE1FFC7; }
    public static int bubbleText() { return text(); }
    public static int bubbleMeta() { return dark ? 0xFF9DB0A8 : 0xFF7A8A75; }
    public static int inputBg() { return dark ? 0xFF1C282D : 0xFFFFFFFF; }
    public static int panel() { return dark ? 0xFF1F2C34 : 0xFFEDEDED; }
    public static int red() { return 0xFFF82322; }

    public static int dp(Context c, float v) { return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f); }

    // ------------------------------------------------------------------ drawables
    private static final Map<String, Bitmap> ICONS = new HashMap<String, Bitmap>();

    public static Bitmap bitmap(Context c, String name) {
        Bitmap b = ICONS.get(name);
        if (b == null) {
            int id = c.getResources().getIdentifier(name, "drawable", c.getPackageName());
            if (id == 0) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inScaled = false;
            b = BitmapFactory.decodeResource(c.getResources(), id, o);
            ICONS.put(name, b);
        }
        return b;
    }

    /** A white icon, drawn at sizeDp, optionally tinted. */
    public static ImageView icon(Context c, String name, float sizeDp, int tint) {
        ImageView v = new ImageView(c);
        v.setImageBitmap(bitmap(c, name));
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        v.setAdjustViewBounds(true);
        if (tint != 0) v.setColorFilter(tint, PorterDuff.Mode.SRC_IN);
        int s = dp(c, sizeDp);
        v.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        return v;
    }

    public static GradientDrawable rounded(int color, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusPx);
        return g;
    }

    public static GradientDrawable circle(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    /** Round picture: crops the bitmap to a circle of the given size. */
    public static Bitmap circular(Bitmap src, int sizePx) {
        Bitmap out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        cv.drawCircle(sizePx / 2f, sizePx / 2f, sizePx / 2f, p);
        p.setXfermode(new android.graphics.PorterDuffXfermode(PorterDuff.Mode.SRC_IN));
        int w = src.getWidth(), h = src.getHeight(), s = Math.min(w, h);
        android.graphics.Rect from = new android.graphics.Rect((w - s) / 2, (h - s) / 2, (w - s) / 2 + s, (h - s) / 2 + s);
        cv.drawBitmap(src, from, new android.graphics.Rect(0, 0, sizePx, sizePx), p);
        return out;
    }

    // ------------------------------------------------------------------ bars
    /** Top bar: optional back arrow, title (and a second small line), views on the right. */
    public static LinearLayout topBar(final Activity a, String title, boolean back, View... right) {
        LinearLayout bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(bar());
        bar.setPadding(dp(a, 8), 0, dp(a, 8), 0);
        if (back) {
            ImageView b = icon(a, "ic_back", 26, 0);
            b.setPadding(dp(a, 4), dp(a, 4), dp(a, 10), dp(a, 4));
            b.setLayoutParams(new LinearLayout.LayoutParams(dp(a, 40), dp(a, 40)));
            b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { a.finish(); } });
            bar.addView(b);
        }
        TextView t = new TextView(a);
        t.setText(title);
        t.setTextSize(19);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(Color.WHITE);
        t.setSingleLine(true);
        t.setTag("title");
        t.setPadding(back ? dp(a, 4) : dp(a, 8), 0, 0, 0);
        bar.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        for (View v : right) bar.addView(v);
        bar.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, dp(a, 56)));
        return bar;
    }

    /** The bottom bar of the main screens: 0 Chats, 1 Groups, 2 New chat, 3 Settings. */
    public static LinearLayout tabBar(final Activity a, int selected) {
        LinearLayout bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(bar());
        String[] labels = { "CHATS", "GROUPS", "NEW CHAT", "SETTINGS" };
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            if (i == 2 || (i == 1 && merged(a))) continue;
            LinearLayout t = new LinearLayout(a);
            t.setOrientation(LinearLayout.VERTICAL);
            TextView l = new TextView(a);
            l.setText(labels[i]);
            l.setTextSize(12);
            l.setTypeface(Typeface.DEFAULT_BOLD);
            l.setSingleLine(true);
            l.setTextColor(i == selected ? Color.WHITE : 0x99FFFFFF);
            l.setGravity(Gravity.CENTER);
            t.addView(l, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, dp(a, 41)));
            View line = new View(a);
            line.setBackgroundColor(i == selected ? Color.WHITE : 0);
            t.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, dp(a, 3)));
            t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { goTab(a, idx); } });
            bar.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        return bar;
    }

    public static void goTab(Activity a, int tab) {
        if (tab == 3) {
            if (a instanceof SettingsHomeActivity) return;
            a.startActivity(new Intent(a, SettingsHomeActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            if (!(a instanceof ChatsActivity)) a.finish();
            return;
        }
        if (a instanceof ChatsActivity) { ((ChatsActivity) a).selectTab(tab); return; }
        if (a instanceof ConversationActivity && ((ConversationActivity) a).paneTab(tab)) return;
        Intent i = new Intent(a, ChatsActivity.class);
        i.putExtra("tab", tab);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        a.startActivity(i);
        a.finish();
    }

    /** Standard screen: bar on top, content fills the middle, tab bar below (optional). */
    public static LinearLayout screen(Activity a) {
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg());
        return root;
    }

    /** A big flat green button. */
    public static TextView button(Context c, String label, int color) {
        TextView b = new TextView(c);
        b.setText(label.toUpperCase());
        b.setTextSize(16);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setPadding(0, dp(c, 11), 0, dp(c, 11));
        b.setBackgroundDrawable(rounded(color, dp(c, 3)));
        return b;
    }

    /** An on/off switch (Android 2.3 has none). */
    public static final class Toggle extends View {
        private boolean on;
        private Runnable changed;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        public Toggle(Context c, boolean on) {
            super(c);
            this.on = on;
            setLayoutParams(new LinearLayout.LayoutParams(dp(c, 56), dp(c, 30)));
            setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { Toggle.this.on = !Toggle.this.on; invalidate(); if (changed != null) changed.run(); }
            });
        }

        public boolean isOn() { return on; }
        public void setOnChanged(Runnable r) { changed = r; }

        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            p.setColor(on ? accent() : 0xFF6E8A6F);
            c.drawRoundRect(new RectF(0, 0, w, h), h / 2f, h / 2f, p);
            p.setColor(Color.WHITE);
            float r = h / 2f - dp(getContext(), 3);
            float cx = on ? w - h / 2f : h / 2f;
            c.drawCircle(cx, h / 2f, r, p);
        }
    }

    /** One row of a settings list: icon, label, chevron. */
    public static LinearLayout settingsRow(Context c, String iconName, String label, boolean chevron) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(c, 16), dp(c, 15), dp(c, 16), dp(c, 15));
        if (iconName != null) {
            ImageView ic = icon(c, iconName, 24, sub());
            ic.setLayoutParams(new LinearLayout.LayoutParams(dp(c, 24), dp(c, 24)));
            row.addView(ic);
        }
        TextView t = new TextView(c);
        t.setText(label);
        t.setTextSize(17);
        t.setTextColor(text());
        t.setPadding(dp(c, 24), 0, 0, 0);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (chevron) row.addView(icon(c, "ic_next", 16, divider()));
        return row;
    }

    public static View line(Context c) {
        View v = new View(c);
        v.setBackgroundColor(divider());
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, 1));
        return v;
    }

    /** A chat bubble background with a small tail on one side. */
    public static Drawable bubble(Context c, final int color, final boolean tailRight) {
        final float r = dp(c, 6), tail = dp(c, 7);
        return new Drawable() {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            public void draw(Canvas cv) {
                android.graphics.Rect b = getBounds();
                float left0 = b.left + (tailRight ? 0 : tail), right0 = b.right - (tailRight ? tail : 0);
                p.setColor(0x30000000);
                cv.drawRoundRect(new RectF(left0, b.top + 2, right0, b.bottom), r, r, p);
                p.setColor(color);
                float left = b.left + (tailRight ? 0 : tail), right = b.right - (tailRight ? tail : 0);
                cv.drawRoundRect(new RectF(left, b.top, right, b.bottom - 2), r, r, p);
                android.graphics.Path path = new android.graphics.Path();
                float y = b.bottom - r;
                if (tailRight) { path.moveTo(right - 2, y - tail); path.lineTo(b.right, b.bottom - 1); path.lineTo(right - r / 2, b.bottom - 1); }
                else { path.moveTo(left + 2, y - tail); path.lineTo(b.left, b.bottom - 1); path.lineTo(left + r / 2, b.bottom - 1); }
                path.close();
                cv.drawPath(path, p);
            }
            public boolean getPadding(android.graphics.Rect out) { out.set(tailRight ? 0 : (int) tail, 0, tailRight ? (int) tail : 0, 0); return true; }
            public void setAlpha(int a) { p.setAlpha(a); }
            public void setColorFilter(android.graphics.ColorFilter f) { p.setColorFilter(f); }
            public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        };
    }

    /** One or two small check marks (sent / delivered, read). */
    public static Drawable ticks(Context c, int count, int color) {
        int w = dp(c, count == 1 ? 14 : 20), h = dp(c, 11);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(c, 1.6f));
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        for (int i = 0; i < count; i++) {
            float x = i * dp(c, 6);
            android.graphics.Path path = new android.graphics.Path();
            path.moveTo(x + dp(c, 1.5f), h * 0.55f);
            path.lineTo(x + dp(c, 5), h - dp(c, 1.5f));
            path.lineTo(x + dp(c, 12), dp(c, 1.5f));
            cv.drawPath(path, p);
        }
        BitmapDrawable d = new BitmapDrawable(c.getResources(), b);
        d.setBounds(0, 0, w, h);
        return d;
    }

    /** A green seek bar (the stock one is orange/blue). */
    public static void styleSeek(android.widget.SeekBar sb) {
        Context c = sb.getContext();
        GradientDrawable track = rounded(dark ? 0x55FFFFFF : 0x44000000, dp(c, 2));
        track.setSize(0, dp(c, 4));
        GradientDrawable prog = rounded(accent(), dp(c, 2));
        prog.setSize(0, dp(c, 4));
        android.graphics.drawable.ClipDrawable clip = new android.graphics.drawable.ClipDrawable(prog, Gravity.LEFT, android.graphics.drawable.ClipDrawable.HORIZONTAL);
        android.graphics.drawable.LayerDrawable ld = new android.graphics.drawable.LayerDrawable(new Drawable[] { track, clip });
        ld.setId(0, android.R.id.background);
        ld.setId(1, android.R.id.progress);
        sb.setProgressDrawable(ld);
        GradientDrawable thumb = circle(accent());
        thumb.setSize(dp(c, 18), dp(c, 18));
        sb.setThumb(thumb);
        sb.setThumbOffset(dp(c, 9));
        sb.setPadding(dp(c, 12), 0, dp(c, 12), 0);
    }

    /** A green button for dialogs and bars. */
    public static TextView smallButton(Context c, String label) {
        TextView b = new TextView(c);
        b.setText(label);
        b.setTextSize(16);
        b.setTextColor(Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(c, 8), dp(c, 10), dp(c, 8), dp(c, 10));
        b.setBackgroundDrawable(rounded(accent(), dp(c, 8)));
        return b;
    }

    public static Typeface bold() { return Typeface.DEFAULT_BOLD; }

    /** Gives plain screens built with stock widgets the theme's text colours. */
    public static void restyle(View v) {
        if (v instanceof android.widget.Button || v instanceof android.widget.EditText) return;
        if (v instanceof TextView) ((TextView) v).setTextColor(text());
        if (v instanceof ViewGroup) { ViewGroup g = (ViewGroup) v; for (int i = 0; i < g.getChildCount(); i++) restyle(g.getChildAt(i)); }
    }

    /** Three vertical dots drawn by hand (Android 2.3 has no glyph for the vertical ellipsis). */
    public static View dotsButton(Context c) {
        View v = new View(c) {
            protected void onDraw(Canvas cv) {
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setColor(Color.WHITE);
                float cx = getWidth() / 2f, cy = getHeight() / 2f, r = dp(getContext(), 2.5f), gap = dp(getContext(), 7);
                cv.drawCircle(cx, cy - gap, r, p);
                cv.drawCircle(cx, cy, r, p);
                cv.drawCircle(cx, cy + gap, r, p);
            }
        };
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, 40), dp(c, 44)));
        return v;
    }

    public static int linkColor() { return dark ? 0xFF6EB5FF : 0xFF0B57D0; }

    /** Makes web addresses in a message blue and tappable (opens the browser). A long press still reaches longTarget. */
    public static void linkify(final TextView tv, final View longTarget) {
        tv.setOnTouchListener(null);
        CharSequence cs = tv.getText();
        String str = cs.toString();
        if (str.indexOf('.') < 0 && str.indexOf(':') < 0) return;
        android.text.SpannableString ss = new android.text.SpannableString(cs);
        if (!android.text.util.Linkify.addLinks(ss, android.text.util.Linkify.WEB_URLS)) return;
        tv.setText(ss);
        tv.setLinkTextColor(linkColor());
        tv.setOnTouchListener(new View.OnTouchListener() {
            android.text.style.URLSpan down; float dx, dy; boolean longDone; Runnable lp;
            public boolean onTouch(final View v, android.view.MotionEvent e) {
                TextView t = (TextView) v;
                int a = e.getAction();
                if (a == android.view.MotionEvent.ACTION_DOWN) {
                    down = spanAt(t, e);
                    if (down == null) return false;
                    dx = e.getX(); dy = e.getY(); longDone = false;
                    lp = new Runnable() { public void run() { longDone = true; if (longTarget != null) longTarget.performLongClick(); } };
                    t.postDelayed(lp, android.view.ViewConfiguration.getLongPressTimeout());
                    return true;
                }
                if (down == null) return false;
                if (a == android.view.MotionEvent.ACTION_MOVE) {
                    int slop = android.view.ViewConfiguration.get(t.getContext()).getScaledTouchSlop();
                    if (Math.abs(e.getX() - dx) > slop || Math.abs(e.getY() - dy) > slop) { t.removeCallbacks(lp); down = null; }
                    return true;
                }
                if (a == android.view.MotionEvent.ACTION_UP) {
                    t.removeCallbacks(lp);
                    android.text.style.URLSpan hit = spanAt(t, e);
                    android.text.style.URLSpan d = down; down = null;
                    if (!longDone && hit == d && d != null) openUrl(t.getContext(), d.getURL());
                    return true;
                }
                t.removeCallbacks(lp); down = null;      // cancel
                return true;
            }
        });
    }

    private static android.text.style.URLSpan spanAt(TextView t, android.view.MotionEvent e) {
        android.text.Layout l = t.getLayout();
        if (l == null || !(t.getText() instanceof android.text.Spanned)) return null;
        int x = (int) e.getX() - t.getTotalPaddingLeft() + t.getScrollX();
        int y = (int) e.getY() - t.getTotalPaddingTop() + t.getScrollY();
        if (y < 0 || y > l.getHeight()) return null;
        int line = l.getLineForVertical(y);
        if (x < l.getLineLeft(line) || x > l.getLineRight(line)) return null;
        int off = l.getOffsetForHorizontal(line, x);
        android.text.style.URLSpan[] ls = ((android.text.Spanned) t.getText()).getSpans(off, off, android.text.style.URLSpan.class);
        return ls.length > 0 ? ls[0] : null;
    }

    public static void openUrl(Context c, String url) {
        try {
            if (url.indexOf("://") < 0) url = "http://" + url;
            Intent i = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url));
            if (!(c instanceof android.app.Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Exception ex) {
            android.widget.Toast.makeText(c, "No browser found to open this link.", android.widget.Toast.LENGTH_LONG).show();
        }
    }
}
