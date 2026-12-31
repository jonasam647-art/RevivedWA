package com.revivedwa.app;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import java.lang.reflect.Method;

/** Notification helper: Gingerbread needs setLatestEventInfo, which newer SDK jars no longer expose, so call it reflectively. */
final class Notifs {
    private Notifs() {}

    static void setInfo(Notification n, Context c, String title, String text, PendingIntent pi) {
        try {
            Method m = Notification.class.getMethod("setLatestEventInfo", Context.class, CharSequence.class, CharSequence.class, PendingIntent.class);
            m.invoke(n, c, title, text, pi);
        } catch (Exception e) {
            com.revivedwa.wa.Log.e("notif", "could not set notification text", e);
        }
    }
}
