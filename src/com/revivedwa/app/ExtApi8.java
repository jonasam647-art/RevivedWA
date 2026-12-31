package com.revivedwa.app;

import android.content.Context;
import java.io.File;

/** Only loaded on Android 2.2+ (Context.getExternalFilesDir is API 8). */
final class ExtApi8 {
    private ExtApi8() {}
    static File dir(Context c, String type) { return c.getExternalFilesDir(type); }
}
