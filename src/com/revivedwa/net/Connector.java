package com.revivedwa.net;

import com.revivedwa.wa.Config;
import com.revivedwa.wa.Log;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

/**
 * Opens a WebSocket to WhatsApp, trying the different ways wolfius might be set up:
 * transparently (plain connection, wolfius upgrades TLS behind the scenes) or through
 * a proxy address (HTTP CONNECT, TLS straight to the proxy, SOCKS5, or plain text).
 */
public final class Connector {
    private Connector() {}

    private static final String TAG = "net";

    public static final int MODE_DIRECT = 0;
    public static final int MODE_HTTP_CONNECT = 1;
    public static final int MODE_PROXY_TLS = 2;
    public static final int MODE_SOCKS5 = 3;
    public static final int MODE_PROXY_PLAIN = 4;

    public static String modeName(int m) {
        switch (m) {
            case MODE_DIRECT: return "direct";
            case MODE_HTTP_CONNECT: return "through proxy (HTTP CONNECT)";
            case MODE_PROXY_TLS: return "TLS to proxy address";
            case MODE_SOCKS5: return "through proxy (SOCKS5)";
            case MODE_PROXY_PLAIN: return "plain text to proxy address";
            default: return "unknown";
        }
    }

    public static final class Opened {
        public final WsClient ws;
        public final int mode;
        Opened(WsClient ws, int mode) { this.ws = ws; this.mode = mode; }
    }

    public static final class Failure extends IOException {
        public final List<String> attempts;
        public final Throwable last;
        Failure(String m, List<String> attempts, Throwable last) { super(m); this.attempts = attempts; this.last = last; }
    }

    /** Order in which modes are tried for the given settings. */
    public static int[] plan(Config cfg) {
        List<Integer> l = new ArrayList<Integer>();
        if (cfg.hasProxy()) {
            if (cfg.preferredMode > 0) l.add(Integer.valueOf(cfg.preferredMode));
            int[] all = { MODE_HTTP_CONNECT, MODE_PROXY_TLS, MODE_SOCKS5, MODE_PROXY_PLAIN, MODE_DIRECT };
            for (int m : all) if (!l.contains(Integer.valueOf(m))) l.add(Integer.valueOf(m));
        } else {
            l.add(Integer.valueOf(MODE_DIRECT));
        }
        int[] out = new int[l.size()];
        for (int i = 0; i < out.length; i++) out[i] = l.get(i).intValue();
        return out;
    }

    public static Opened open(Config cfg) throws Failure {
        List<String> attempts = new ArrayList<String>();
        Throwable last = null;
        for (int mode : plan(cfg)) {
            try {
                Opened o = openMode(cfg, mode);
                Log.i(TAG, "connected using mode: " + modeName(mode));
                return o;
            } catch (Throwable t) {
                last = t;
                String why = Explain.brief(t);
                attempts.add(modeName(mode) + ": " + why);
                Log.w(TAG, "mode '" + modeName(mode) + "' failed: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
        }
        throw new Failure("could not connect", attempts, last);
    }

    public static Opened openMode(Config cfg, int mode) throws IOException {
        Socket sock = null;
        try {
            String hostHdr = Config.HOST;
            switch (mode) {
                case MODE_DIRECT:
                    sock = tcp(Config.HOST, Config.PORT, 12000);
                    sock = tls(sock, Config.HOST, Config.PORT);
                    break;
                case MODE_HTTP_CONNECT:
                    needProxy(cfg);
                    sock = tcp(cfg.proxyHost(), cfg.proxyPort(), 8000);
                    httpConnect(sock, Config.HOST, Config.PORT);
                    sock = tls(sock, Config.HOST, Config.PORT);
                    break;
                case MODE_PROXY_TLS:
                    needProxy(cfg);
                    sock = tcp(cfg.proxyHost(), cfg.proxyPort(), 8000);
                    sock = tls(sock, Config.HOST, Config.PORT);
                    break;
                case MODE_SOCKS5:
                    needProxy(cfg);
                    sock = tcp(cfg.proxyHost(), cfg.proxyPort(), 8000);
                    socks5(sock, Config.HOST, Config.PORT);
                    sock = tls(sock, Config.HOST, Config.PORT);
                    break;
                case MODE_PROXY_PLAIN:
                    needProxy(cfg);
                    sock = tcp(cfg.proxyHost(), cfg.proxyPort(), 8000);
                    break;
                default: throw new IOException("unknown mode " + mode);
            }
            sock.setSoTimeout(15000);
            WsClient ws = new WsClient(sock);
            ws.handshake(hostHdr, Config.PATH, Config.ORIGIN);
            return new Opened(ws, mode);
        } catch (IOException e) {
            if (sock != null) try { sock.close(); } catch (IOException ignored) { }
            throw e;
        } catch (RuntimeException e) {
            if (sock != null) try { sock.close(); } catch (IOException ignored) { }
            throw e;
        }
    }

    /**
     * A TLS socket to any HTTPS host (media servers) using the same way of reaching wolfius that works for the chat connection.
     */
    public static Socket openSocket(Config cfg, String host, int port) throws IOException {
        List<Integer> modes = new ArrayList<Integer>();
        for (int m : plan(cfg)) if (m != MODE_PROXY_PLAIN) modes.add(Integer.valueOf(m));
        IOException last = null;
        for (int i = 0; i < modes.size(); i++) {
            int mode = modes.get(i).intValue();
            Socket sock = null;
            try {
                switch (mode) {
                    case MODE_DIRECT:
                        sock = tcp(host, port, 12000);
                        return tls(sock, host, port);
                    case MODE_HTTP_CONNECT:
                        needProxy(cfg);
                        sock = tcp(cfg.proxyHost(), cfg.proxyPort(), 8000);
                        httpConnect(sock, host, port);
                        return tls(sock, host, port);
                    case MODE_PROXY_TLS:
                        needProxy(cfg);
                        sock = tcp(cfg.proxyHost(), cfg.proxyPort(), 8000);
                        return tls(sock, host, port);
                    case MODE_SOCKS5:
                        needProxy(cfg);
                        sock = tcp(cfg.proxyHost(), cfg.proxyPort(), 8000);
                        socks5(sock, host, port);
                        return tls(sock, host, port);
                    default: break;
                }
            } catch (IOException e) {
                last = e;
                Log.w(TAG, "media connection to " + host + " via '" + modeName(mode) + "' failed: " + Explain.brief(e));
                if (sock != null) try { sock.close(); } catch (IOException ignored) { }
            }
        }
        throw last != null ? last : new IOException("no way to connect to " + host);
    }

    private static void needProxy(Config cfg) throws IOException {
        if (!cfg.hasProxy()) throw new IOException("no proxy address set");
        if (cfg.proxyPort() <= 0) throw new IOException("proxy address needs a port, like 127.0.0.1:8080");
    }

    public static Socket tcp(String host, int port, int timeoutMs) throws IOException {
        Socket s = new Socket();
        try {
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress(host, port), timeoutMs);
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) { }
            throw e;
        }
        return s;
    }

    /** A TLS connection over an open socket. The certificate chain and host name are always checked (see Trust). */
    public static SSLSocket tls(Socket under, String sniHost, int port) throws IOException {
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, Trust.managers(), null);
            SSLSocket ss = (SSLSocket) ctx.getSocketFactory().createSocket(under, sniHost, port, true);
            try {
                Method m = ss.getClass().getMethod("setHostname", String.class);
                m.invoke(ss, sniHost);
            } catch (Throwable ignored) { /* SNI via createSocket host is enough on most builds */ }
            ss.setSoTimeout(15000);
            try {
                ss.startHandshake();
                Trust.verifyHost(ss.getSession(), sniHost);
            } catch (IOException e) {
                try { ss.close(); } catch (IOException ignored) { }
                throw e;
            }
            Log.d(TAG, "TLS handshake done: " + ss.getSession().getProtocol() + " " + ss.getSession().getCipherSuite());
            return ss;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            IOException io = new IOException("TLS setup failed: " + e);
            io.initCause(e);
            throw io;
        }
    }

    private static String readHeaderBlock(InputStream in) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int state = 0;
        while (state < 4) {
            int c = in.read();
            if (c < 0) throw new EOFException("proxy closed the connection");
            head.write(c);
            if (head.size() > 8192) throw new IOException("proxy response too large");
            if ((c == '\r' && (state == 0 || state == 2)) || (c == '\n' && (state == 1 || state == 3))) state++;
            else state = (c == '\r') ? 1 : 0;
        }
        return new String(head.toByteArray(), "ISO-8859-1");
    }

    private static void httpConnect(Socket s, String host, int port) throws IOException {
        String target = host + ":" + port;
        s.setSoTimeout(8000);
        OutputStream out = s.getOutputStream();
        out.write(("CONNECT " + target + " HTTP/1.1\r\nHost: " + target + "\r\nProxy-Connection: keep-alive\r\n\r\n").getBytes("US-ASCII"));
        out.flush();
        String resp = readHeaderBlock(s.getInputStream());
        String first = resp.split("\r\n")[0];
        String[] sp = first.split(" ");
        if (sp.length < 2 || !sp[1].equals("200")) throw new IOException("proxy refused CONNECT: " + first);
    }

    private static void socks5(Socket s, String host0, int port) throws IOException {
        s.setSoTimeout(8000);
        OutputStream out = s.getOutputStream();
        InputStream in = s.getInputStream();
        out.write(new byte[] { 5, 1, 0 });
        out.flush();
        int v = in.read(), m = in.read();
        if (v != 5 || m != 0) throw new IOException("not a SOCKS5 proxy (reply " + v + "," + m + ")");
        byte[] host = host0.getBytes("US-ASCII");
        byte[] req = new byte[7 + host.length];
        req[0] = 5; req[1] = 1; req[2] = 0; req[3] = 3; req[4] = (byte) host.length;
        System.arraycopy(host, 0, req, 5, host.length);
        req[5 + host.length] = (byte) (port >> 8);
        req[6 + host.length] = (byte) port;
        out.write(req);
        out.flush();
        int[] h = new int[4];
        for (int i = 0; i < 4; i++) { h[i] = in.read(); if (h[i] < 0) throw new EOFException("SOCKS5 proxy closed"); }
        if (h[1] != 0) throw new IOException("SOCKS5 proxy refused (code " + h[1] + ")");
        int skip = h[3] == 1 ? 4 : h[3] == 4 ? 16 : (in.read());
        for (int i = 0; i < skip + 2; i++) if (in.read() < 0) throw new EOFException("SOCKS5 proxy closed");
    }
}
