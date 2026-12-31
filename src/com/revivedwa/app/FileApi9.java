package com.revivedwa.app;

import java.io.File;

/** Only loaded on Android 2.3+ (File.setReadable/setExecutable need API 9). */
final class FileApi9 {
    private FileApi9() {}
    static void openUp(File d) { d.setReadable(true, false); d.setExecutable(true, false); }
}
