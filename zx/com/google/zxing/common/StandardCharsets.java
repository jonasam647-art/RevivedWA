package com.google.zxing.common;

import java.nio.charset.Charset;

/** Android 2.3 lacks java.nio.charset.StandardCharsets (API 19). */
public final class StandardCharsets {
    private StandardCharsets() {}
    public static final Charset ISO_8859_1 = Charset.forName("ISO-8859-1");
    public static final Charset UTF_8 = Charset.forName("UTF-8");
    public static final Charset UTF_16 = Charset.forName("UTF-16");
    public static final Charset UTF_16BE = Charset.forName("UTF-16BE");
    public static final Charset US_ASCII = Charset.forName("US-ASCII");
}
