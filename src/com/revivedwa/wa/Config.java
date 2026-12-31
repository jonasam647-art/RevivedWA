package com.revivedwa.wa;

/** Connection settings shared by the app, the diagnostics and the protocol client. */
public class Config {
    public static final String HOST = "web.whatsapp.com";
    public static final int PORT = 443;
    public static final String PATH = "/ws/chat";
    public static final String ORIGIN = "https://web.whatsapp.com";

    /** WhatsApp Web client version sent to the server (from whatsmeow, Dec 2026). */
    public static final int[] DEFAULT_VERSION = { 2, 3000, 1054751086 };

    /** Empty = transparent (wolfius upgrades TLS behind the scenes). Otherwise "host:port". */
    public String proxy = "";
    /** Preferred connection mode, or -1 for auto. */
    public int preferredMode = -1;
    public int[] version = DEFAULT_VERSION.clone();
    /** Show a permanent (never changing) notification while connected. Off by default: nothing is shown. */
    public boolean showServiceNotice = false;

    public String proxyHost() {
        String p = proxy == null ? "" : proxy.trim();
        if (p.length() == 0) return null;
        int c = p.lastIndexOf(':');
        return c < 0 ? p : p.substring(0, c);
    }

    public int proxyPort() {
        String p = proxy == null ? "" : proxy.trim();
        int c = p.lastIndexOf(':');
        if (c < 0) return 8080;
        try { return Integer.parseInt(p.substring(c + 1).trim()); } catch (NumberFormatException e) { return -1; }
    }

    public boolean hasProxy() { return proxyHost() != null; }

    public String versionString() { return version[0] + "." + version[1] + "." + version[2]; }
}
