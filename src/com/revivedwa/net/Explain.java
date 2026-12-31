package com.revivedwa.net;

import com.revivedwa.wa.Config;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import javax.net.ssl.SSLException;

/** Turns low-level exceptions into plain-language sentences. */
public final class Explain {
    private Explain() {}

    public static String brief(Throwable t) {
        String m = String.valueOf(t.getMessage());
        String lower = m.toLowerCase();
        if (t instanceof UnknownHostException) return "can't look up the address (no internet or DNS problem)";
        if (t instanceof ConnectException) {
            if (lower.contains("refused")) return "nothing is listening there (connection refused)";
            if (lower.contains("unreachable")) return "network unreachable";
            return "couldn't connect: " + m;
        }
        if (t instanceof NoRouteToHostException) return "no route to that address";
        if (t instanceof SocketTimeoutException) return "timed out waiting for an answer";
        if (t instanceof SSLException) {
            if (lower.contains("handshake") || lower.contains("alert") || lower.contains("protocol") || lower.contains("reset") || lower.contains("closed"))
                return "TLS failed (the server rejected the old TLS version)";
            return "TLS failed: " + m;
        }
        if (t instanceof WsClient.HandshakeException) {
            int s = ((WsClient.HandshakeException) t).status;
            if (s == 101) return "WebSocket check failed: " + m;
            if (s == 400 || s == 403 || s == 405 || s == 426) return "connected, but the server refused the WebSocket (HTTP " + s + ")";
            return "got an unexpected web answer: " + m.split("\n")[0];
        }
        if (lower.contains("connection closed") || lower.contains("proxy closed") || lower.contains("end of stream") || lower.contains("eof"))
            return "the other side hung up straight away";
        if (lower.contains("reset by peer")) return "connection was reset by the other side";
        return t.getClass().getSimpleName() + ": " + m;
    }

    public static String hostPort(Config c) { return c.proxyHost() + ":" + c.proxyPort(); }
}
