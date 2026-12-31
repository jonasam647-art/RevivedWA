package com.revivedwa.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;

/** Saves the error behind a crash and shows it the next time the app opens, so it can be reported. */
final class CrashReport {
    private CrashReport() {}

    private static File file(Context c) { return new File(c.getFilesDir(), "crash.txt"); }

    private static byte[] spare;

    static void install(final Context app) {
        spare = new byte[256 * 1024];   // freed on a crash, so an out-of-memory crash can still be written
        final Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            public void uncaughtException(Thread t, Throwable e) {
                spare = null;
                try {
                    StringWriter sw = new StringWriter();
                    e.printStackTrace(new PrintWriter(sw));
                    String text = "RevivedWA " + App.instance.versionName() + " on Android " + android.os.Build.VERSION.RELEASE
                            + " (API " + android.os.Build.VERSION.SDK_INT + "), thread " + t.getName() + "\n\n" + sw;
                    byte[] b = text.getBytes("UTF-8");
                    FileOutputStream o = new FileOutputStream(file(app));
                    o.write(b);
                    o.close();
                    try {
                        // newer Android blocks the SD card root; this folder always works
                        FileOutputStream x = new FileOutputStream(new File(app.getExternalFilesDir(null), "RevivedWA-crash.txt"));
                        x.write(b);
                        x.close();
                    } catch (Exception ignored) { }
                    try {
                        FileOutputStream s = new FileOutputStream(new File(android.os.Environment.getExternalStorageDirectory(), "RevivedWA-crash.txt"));
                        s.write(b);
                        s.close();
                    } catch (Exception ignored) { }
                } catch (Throwable ignored) { }
                if (old != null) old.uncaughtException(t, e);
            }
        });
    }

    static void showIfAny(final Activity a) {
        final File f = file(a);
        if (!f.exists() || a.isFinishing()) return;
        String text;
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            byte[] b = new byte[(int) Math.min(f.length(), 6000)];
            int n = 0;
            while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
            in.close();
            text = new String(b, 0, n, "UTF-8");
        } catch (Exception e) { f.delete(); return; }
        new AlertDialog.Builder(a).setTitle("RevivedWA closed unexpectedly")
                .setMessage(text + "\n\n(Also saved as RevivedWA-crash.txt on the SD card.)")
                .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { f.delete(); }
                }).show();
    }
}
