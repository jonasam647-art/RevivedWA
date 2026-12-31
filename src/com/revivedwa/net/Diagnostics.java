package com.revivedwa.net;

import com.revivedwa.wa.Config;
import com.revivedwa.wa.Handshake;
import com.revivedwa.wa.Log;
import java.net.InetAddress;
import java.net.Socket;

/** "Test connection": walks through each step and reports in plain language. */
public final class Diagnostics {
    private Diagnostics() {}

    public interface Out { void line(String s); }

    public static final class Result {
        public boolean ok;
        public int mode = -1;
        public String headline = "";
    }

    public static Result run(Config cfg, Out out) {
        Result r = new Result();
        out.line("Testing the connection to WhatsApp (web.whatsapp.com)...");

        // 1. DNS / internet
        try {
            InetAddress a = InetAddress.getByName(Config.HOST);
            out.line("[OK] Internet works: web.whatsapp.com is " + a.getHostAddress());
        } catch (Exception e) {
            if (!cfg.hasProxy()) {
                out.line("[X] Can't look up web.whatsapp.com - " + Explain.brief(e));
                out.line("    Check Wi-Fi/mobile data first; nothing else can work without it.");
                r.headline = "No internet (can't find web.whatsapp.com)";
                return r;
            }
            out.line("[..] This phone can't look up web.whatsapp.com itself - fine if the proxy does it.");
        }

        // 2. wolfius proxy port
        if (cfg.hasProxy()) {
            if (cfg.proxyPort() <= 0) {
                out.line("[X] The proxy address is not valid. Use host:port, for example 127.0.0.1:8080.");
                r.headline = "Proxy address is not valid";
                return r;
            }
            String hp = Explain.hostPort(cfg);
            try {
                Socket s = Connector.tcp(cfg.proxyHost(), cfg.proxyPort(), 4000);
                s.close();
                out.line("[OK] proxy reachable at " + hp);
            } catch (Exception e) {
                out.line("[X] Nothing answered at " + hp + " - " + Explain.brief(e));
                out.line("    Fix the proxy address in the box above (leave it empty to connect directly).");
                r.headline = "proxy not reachable at " + hp;
                return r;
            }
        } else {
            out.line("[..] No proxy address set: connecting directly.");
        }

        // 3. try each way of connecting
        String firstProblem = null;
        for (int mode : Connector.plan(cfg)) {
            out.line("Trying: " + Connector.modeName(mode) + " ...");
            Connector.Opened o = null;
            try {
                o = Connector.openMode(cfg, mode);
                out.line("   [OK] TLS and WebSocket connection made");
                o.ws.setTimeout(15000);
                Handshake.hello(o.ws);
                out.line("   [OK] WhatsApp answered the secure handshake");
                r.ok = true;
                r.mode = mode;
                r.headline = "All good - connected using: " + Connector.modeName(mode);
                out.line("[OK] " + r.headline);
                return r;
            } catch (Throwable t) {
                String why = Explain.brief(t);
                out.line("   [X] " + why);
                Log.w("diag", "mode " + mode + " failed: " + t);
                if (firstProblem == null) firstProblem = why;
                else if (t instanceof Handshake.HandshakeFailure) firstProblem = why;
            } finally {
                if (o != null) o.ws.close();
            }
        }
        r.headline = cfg.hasProxy() ? "Could not connect through the proxy address" : "TLS failed - could not make a secure connection to WhatsApp";
        if (firstProblem != null && firstProblem.startsWith("TLS failed")) {
            out.line("[X] TLS failed: the app can reach the internet, but the secure connection was refused.");
            out.line("    Check that the phone's date and time are correct and that the internet connection works, then test again.");
        } else {
            out.line("[X] None of the connection methods worked. See the lines above.");
        }
        return r;
    }
}
