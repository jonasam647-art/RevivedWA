package com.revivedwa.wa;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** In-memory ring-buffer log, mirrored to a pluggable sink (logcat on Android, stdout in tests). */
public final class Log {
    private Log() {}

    public interface Sink { void write(String level, String tag, String msg); }
    public interface Listener { void onLine(String line); }

    private static final int MAX_LINES = 1200;
    private static final List<String> LINES = new ArrayList<String>();
    private static volatile Sink sink = new Sink() {
        public void write(String level, String tag, String msg) { System.out.println(level + " " + tag + ": " + msg); }
    };
    private static volatile Listener listener;
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss.SSS");

    public static void setSink(Sink s) { sink = s; }
    public static void setListener(Listener l) { listener = l; }

    public static void i(String tag, String msg) { add("I", tag, msg); }
    public static void w(String tag, String msg) { add("W", tag, msg); }
    public static void e(String tag, String msg) { add("E", tag, msg); }
    public static void d(String tag, String msg) { add("D", tag, msg); }
    public static void e(String tag, String msg, Throwable t) {
        add("E", tag, msg + " -> " + t.getClass().getName() + ": " + t.getMessage());
        StackTraceElement[] st = t.getStackTrace();
        for (int i = 0; i < st.length && i < 4; i++) add("E", tag, "    at " + st[i]);
        Throwable c = t.getCause();
        int depth = 0;
        while (c != null && depth++ < 3) { add("E", tag, "  caused by " + c.getClass().getName() + ": " + c.getMessage()); c = c.getCause(); }
    }

    private static void add(String level, String tag, String msg) {
        String line;
        synchronized (FMT) { line = FMT.format(new Date()) + " " + level + " " + tag + ": " + msg; }
        synchronized (LINES) {
            LINES.add(line);
            while (LINES.size() > MAX_LINES) LINES.remove(0);
        }
        try { sink.write(level, tag, msg); } catch (Throwable ignored) { }
        Listener l = listener;
        if (l != null) { try { l.onLine(line); } catch (Throwable ignored) { } }
    }

    public static String dump() {
        StringBuilder sb = new StringBuilder();
        synchronized (LINES) { for (String s : LINES) sb.append(s).append('\n'); }
        return sb.toString();
    }

    public static void clear() { synchronized (LINES) { LINES.clear(); } }
}
