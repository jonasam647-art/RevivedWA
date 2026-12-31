package com.revivedwa.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.content.Intent;
import com.revivedwa.wa.WaClient;

/** "Log out": removes this device from the account on WhatsApp's side, then forgets it here. */
final class Logout {
    private Logout() {}

    static void confirm(final Activity a) {
        new AlertDialog.Builder(a).setTitle("Log out?")
                .setMessage("This removes this phone from your WhatsApp linked devices and deletes the chats stored here.")
                .setPositiveButton("Log out", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { removeFromWhatsApp(a); }
                }).setNegativeButton("Cancel", null).show();
    }

    private static void removeFromWhatsApp(final Activity a) {
        final App app = App.instance;
        if (app.client == null || app.state != WaClient.STATE_ONLINE) {
            offerLocalLogout(a, "You are not online, so WhatsApp can't be told right now.");
            return;
        }
        final ProgressDialog busy = ProgressDialog.show(a, null, "Logging out...", true, false);
        app.client.logout(new WaClient.Callback<String>() {
            public void done(final String result, final String error) {
                app.ui.post(new Runnable() {
                    public void run() {
                        try { busy.dismiss(); } catch (RuntimeException ignored) { }
                        if (error == null) forgetThisPhone(a);
                        else if (!a.isFinishing()) offerLocalLogout(a, "WhatsApp could not be told: " + error);
                    }
                });
            }
        });
    }

    private static void offerLocalLogout(final Activity a, String why) {
        new AlertDialog.Builder(a).setTitle("Log out on this phone only?")
                .setMessage(why + "\n\nTry again when the status says Online, or log out here and then remove the device yourself in WhatsApp > Linked devices on your main phone.")
                .setPositiveButton("Log out here only", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { forgetThisPhone(a); }
                }).setNegativeButton("Cancel", null).show();
    }

    private static void forgetThisPhone(final Activity a) {
        new Thread(new Runnable() {
            public void run() {
                App.instance.unlink();
                App.instance.ensureStore();
                App.instance.ui.post(new Runnable() {
                    public void run() {
                        Intent i = new Intent(a, WelcomeActivity.class);
                        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
                        a.startActivity(i);
                        a.finish();
                    }
                });
            }
        }).start();
    }
}
