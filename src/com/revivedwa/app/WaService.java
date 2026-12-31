package com.revivedwa.app;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import com.revivedwa.wa.Log;
import com.revivedwa.wa.WaClient;

/** Keeps the WhatsApp connection alive while the user wants it (foreground, with a visible notification). */
public class WaService extends Service {
    public IBinder onBind(Intent i) { return null; }

    public int onStartCommand(Intent intent, int flags, int startId) {
        final App app = App.instance;
        if (intent != null && "stop".equals(intent.getAction())) {
            app.stopClient();
            app.setWantConnected(false);
            app.setState(WaClient.STATE_IDLE, "Disconnected.");
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!app.wantConnected() && intent == null) { stopSelf(); return START_NOT_STICKY; }
        app.setWantConnected(true);
        if (app.config.showServiceNotice) startForeground(1, buildNotification("Running in the background"));
        if (!app.isClientRunning()) {
            new Thread(new Runnable() {
                public void run() {
                    app.ensureStore();
                    app.ui.post(new Runnable() {
                        public void run() { if (!app.isClientRunning() && app.store != null && app.store.isPaired()) app.startClient(); }
                    });
                }
            }).start();
        }
        return START_STICKY;
    }

    public void onDestroy() {
        super.onDestroy();
        Log.i("service", "service destroyed");
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotification(String text) {
        Intent i = new Intent(this, ChatsActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification(this.getResources().getIdentifier("icon", "drawable", this.getPackageName()), "RevivedWA", System.currentTimeMillis());
        Notifs.setInfo(n, this, "RevivedWA", text, pi);
        n.flags |= Notification.FLAG_ONGOING_EVENT;
        return n;
    }
}
