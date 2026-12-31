package com.revivedwa.net;

import com.revivedwa.app.App;
import com.revivedwa.wa.Log;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import android.content.res.Resources;

/**
 * Certificate checking for the TLS connections. A server certificate is accepted when the phone's own
 * certificate store validates it, OR when it chains to one of the root certificates bundled in res/raw
 * (old Android versions lack newer roots). Nothing is ever accepted without a valid chain.
 *
 * Bundled roots are the files res/raw/root_ca_01.crt, root_ca_02.crt, ... (DER or PEM, numbered without gaps).
 * See docs/ROOT-CERTS.md for which ones are included and how to export more.
 */
public final class Trust {
    private Trust() {}

    private static final String TAG = "trust";
    private static TrustManager[] cached;
    private static boolean loaded;

    /** Trust managers for SSLContext.init, or null to use the platform defaults (when no roots are bundled). */
    public static synchronized TrustManager[] managers() {
        if (!loaded) {
            cached = build();
            loaded = true;
        }
        return cached;
    }

    private static TrustManager[] build() {
        try {
            App app = App.instance;
            if (app == null) return null;
            Resources res = app.getResources();
            String pkg = app.getPackageName();
            List<X509Certificate> roots = new ArrayList<X509Certificate>();
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            for (int i = 1; i < 100; i++) {
                String name = "root_ca_" + (i < 10 ? "0" : "") + i;
                int id = res.getIdentifier(name, "raw", pkg);
                if (id == 0) break;
                InputStream in = null;
                try {
                    in = res.openRawResource(id);
                    roots.add((X509Certificate) cf.generateCertificate(in));
                } catch (Exception e) {
                    Log.w(TAG, "could not read bundled root " + name + ": " + e);
                } finally {
                    if (in != null) try { in.close(); } catch (IOException ignored) { }
                }
            }
            TrustManager[] tm = forRoots(roots);
            if (tm != null) Log.i(TAG, roots.size() + " bundled root certificate(s) available as a fallback");
            return tm;
        } catch (Exception e) {
            Log.w(TAG, "bundled roots not available, using only the phone's certificate store: " + e);
            return null;
        }
    }

    /** The phone's own trust manager plus one that trusts exactly the given roots; null when there are no roots. */
    public static TrustManager[] forRoots(List<X509Certificate> roots) throws GeneralSecurityException, IOException {
        if (roots == null || roots.size() == 0) return null;
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        for (int i = 0; i < roots.size(); i++) ks.setCertificateEntry("root" + i, roots.get(i));
        X509TrustManager system = pick(null);
        X509TrustManager bundled = pick(ks);
        return new TrustManager[] { new Either(system, bundled) };
    }

    private static X509TrustManager pick(KeyStore ks) throws GeneralSecurityException {
        TrustManagerFactory f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        f.init(ks);
        TrustManager[] tms = f.getTrustManagers();
        for (int i = 0; i < tms.length; i++) if (tms[i] instanceof X509TrustManager) return (X509TrustManager) tms[i];
        throw new GeneralSecurityException("no X509 trust manager available");
    }

    private static String brief(Throwable t) {
        String m = t.getMessage();
        return m == null || m.length() == 0 ? t.getClass().getSimpleName() : m;
    }

    /** Accepts a chain when the system store OR the bundled roots validate it; otherwise throws with both reasons. */
    public static final class Either implements X509TrustManager {
        private final X509TrustManager system, bundled;

        public Either(X509TrustManager system, X509TrustManager bundled) {
            this.system = system;
            this.bundled = bundled;
        }

        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            system.checkClientTrusted(chain, authType);
        }

        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                system.checkServerTrusted(chain, authType);
                return;
            } catch (CertificateException e1) {
                try {
                    bundled.checkServerTrusted(chain, authType);
                    Log.i(TAG, "certificate accepted through the bundled roots (phone's store said: " + brief(e1) + ")");
                    return;
                } catch (CertificateException e2) {
                    CertificateException ce = new CertificateException("certificate not trusted - phone's store: "
                            + brief(e1) + "; bundled roots: " + brief(e2));
                    ce.initCause(e2);
                    throw ce;
                }
            }
        }

        public X509Certificate[] getAcceptedIssuers() {
            X509Certificate[] a = system.getAcceptedIssuers(), b = bundled.getAcceptedIssuers();
            X509Certificate[] r = new X509Certificate[a.length + b.length];
            System.arraycopy(a, 0, r, 0, a.length);
            System.arraycopy(b, 0, r, a.length, b.length);
            return r;
        }
    }

    // ---- host name check (a valid chain alone does not prove the certificate belongs to this server) ----

    /** Throws unless the certificate the server presented is valid for host. */
    public static void verifyHost(SSLSession session, String host) throws IOException {
        Certificate[] chain;
        try {
            chain = session.getPeerCertificates();
        } catch (SSLPeerUnverifiedException e) {
            IOException io = new IOException("the server presented no certificate");
            io.initCause(e);
            throw io;
        }
        if (chain == null || chain.length == 0 || !(chain[0] instanceof X509Certificate))
            throw new IOException("the server presented no usable certificate");
        X509Certificate leaf = (X509Certificate) chain[0];
        if (!certMatchesHost(leaf, host))
            throw new IOException("certificate is not valid for " + host + " (it is for " + namesOf(leaf) + ")");
    }

    public static boolean certMatchesHost(X509Certificate cert, String host) {
        if (host == null) return false;
        String h = host.toLowerCase();
        boolean ip = looksLikeIp(h);
        boolean sawDns = false;
        try {
            Collection<List<?>> sans = cert.getSubjectAlternativeNames();
            if (sans != null) {
                for (List<?> san : sans) {
                    if (san.size() < 2 || !(san.get(0) instanceof Integer) || !(san.get(1) instanceof String)) continue;
                    int type = ((Integer) san.get(0)).intValue();
                    String value = ((String) san.get(1)).toLowerCase();
                    if (type == 2) {
                        sawDns = true;
                        if (!ip && nameMatches(h, value)) return true;
                    } else if (type == 7 && ip && value.equals(h)) {
                        return true;
                    }
                }
            }
        } catch (CertificateException ignored) {
            return false;
        }
        if (sawDns || ip) return false;
        String cn = commonName(cert.getSubjectX500Principal().getName());   // only when there are no DNS names at all
        return cn != null && nameMatches(h, cn.toLowerCase());
    }

    private static boolean nameMatches(String host, String pattern) {
        if (pattern.length() == 0) return false;
        if (pattern.startsWith("*.")) {
            int dot = host.indexOf('.');
            if (dot <= 0) return false;                       // the * stands for exactly one non-empty label
            String rest = pattern.substring(1);               // ".example.com"
            return rest.indexOf('.', 1) > 0 && host.substring(dot).equals(rest);
        }
        return host.equals(pattern);
    }

    private static boolean looksLikeIp(String h) {
        if (h.indexOf(':') >= 0) return true;
        if (h.length() == 0) return false;
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            if ((c < '0' || c > '9') && c != '.') return false;
        }
        return true;
    }

    /** The CN of an RFC 2253 distinguished name, or null. */
    private static String commonName(String dn) {
        StringBuilder cur = new StringBuilder();
        boolean esc = false;
        List<String> parts = new ArrayList<String>();
        for (int i = 0; i < dn.length(); i++) {
            char c = dn.charAt(i);
            if (esc) { cur.append(c); esc = false; }
            else if (c == '\\') esc = true;
            else if (c == ',' || c == '+') { parts.add(cur.toString()); cur.setLength(0); }
            else cur.append(c);
        }
        parts.add(cur.toString());
        for (int i = 0; i < parts.size(); i++) {
            String p = parts.get(i).trim();
            if (p.length() > 3 && p.substring(0, 3).equalsIgnoreCase("CN=")) return p.substring(3);
        }
        return null;
    }

    private static String namesOf(X509Certificate cert) {
        StringBuilder sb = new StringBuilder();
        try {
            Collection<List<?>> sans = cert.getSubjectAlternativeNames();
            if (sans != null) {
                for (List<?> san : sans) {
                    if (san.size() >= 2 && san.get(0) instanceof Integer && ((Integer) san.get(0)).intValue() == 2) {
                        if (sb.length() > 0) sb.append(", ");
                        sb.append(san.get(1));
                        if (sb.length() > 80) { sb.append(", ..."); break; }
                    }
                }
            }
        } catch (CertificateException ignored) { }
        if (sb.length() == 0) {
            String cn = commonName(cert.getSubjectX500Principal().getName());
            sb.append(cn == null ? "unknown" : cn);
        }
        return sb.toString();
    }
}
