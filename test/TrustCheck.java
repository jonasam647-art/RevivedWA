import com.revivedwa.net.Trust;
import java.io.*;
import java.net.*;
import java.security.KeyStore;
import java.security.cert.*;
import java.util.*;
import javax.net.ssl.*;

/** Checks the certificate logic (Trust.java) on real TLS handshakes. Run test/trust_fixtures.sh first. */
public class TrustCheck {
    static int ok, bad;
    static void check(String what, boolean cond) { if (cond) { ok++; System.out.println("ok   " + what); } else { bad++; System.out.println("FAIL " + what); } }
    static X509Certificate pem(String f) throws Exception {
        InputStream in = new FileInputStream("/tmp/trustfx/" + f);
        try { return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in); } finally { in.close(); }
    }
    static KeyStore ks(String f) throws Exception {
        KeyStore k = KeyStore.getInstance("JKS");
        InputStream in = new FileInputStream("/tmp/trustfx/" + f);
        try { k.load(in, "changeit".toCharArray()); } finally { in.close(); }
        return k;
    }
    static X509TrustManager x509(TrustManager[] t) { return (X509TrustManager) t[0]; }

    /** A one-shot TLS server presenting the given keystore; returns the port. */
    static int serve(final String jks) throws Exception {
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks(jks), "changeit".toCharArray());
        SSLContext sc = SSLContext.getInstance("TLS");
        sc.init(kmf.getKeyManagers(), null, null);
        final SSLServerSocket ss = (SSLServerSocket) sc.getServerSocketFactory().createServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(new Runnable() { public void run() {
            try { Socket s = ss.accept(); s.setSoTimeout(3000); try { ((SSLSocket) s).startHandshake(); s.getInputStream().read(); } catch (Exception ignored) { } s.close(); ss.close(); } catch (Exception ignored) { }
        } });
        t.setDaemon(true);
        t.start();
        return ss.getLocalPort();
    }

    /** Same steps as Connector.tls(): handshake with the given trust managers, then the host name check. */
    static String connect(String jks, TrustManager[] tm, String host) {
        try {
            int port = serve(jks);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tm, null);
            Socket raw = new Socket("127.0.0.1", port);
            SSLSocket c = (SSLSocket) ctx.getSocketFactory().createSocket(raw, host, port, true);
            c.setSoTimeout(5000);
            c.startHandshake();
            Trust.verifyHost(c.getSession(), host);
            c.close();
            return null;
        } catch (Exception e) {
            Throwable t = e; StringBuilder sb = new StringBuilder();
            while (t != null) { sb.append(t.getClass().getSimpleName()).append(": ").append(t.getMessage()).append(" | "); t = t.getCause(); }
            return sb.toString();
        }
    }

    public static void main(String[] a) throws Exception {
        List<X509Certificate> roots = new ArrayList<X509Certificate>();
        roots.add(pem("ca1.pem"));
        TrustManager[] tm = Trust.forRoots(roots);
        check("no bundled roots -> platform defaults (null)", Trust.forRoots(new ArrayList<X509Certificate>()) == null);

        // chain validation (system store = the JVM's, which does not know our test CAs)
        X509Certificate good = pem("good.leaf.pem"), untrusted = pem("untrusted.leaf.pem");
        try { x509(tm).checkServerTrusted(new X509Certificate[] { good }, "RSA"); check("leaf signed by a bundled root is accepted although the system store does not know it", true); }
        catch (CertificateException e) { check("leaf signed by a bundled root is accepted: " + e, false); }
        try { x509(tm).checkServerTrusted(new X509Certificate[] { untrusted }, "RSA"); check("leaf from an unknown CA is rejected", false); }
        catch (CertificateException e) { check("leaf from an unknown CA is rejected, with both reasons: " + e.getMessage(), e.getMessage().indexOf("phone's store") >= 0 && e.getMessage().indexOf("bundled roots") >= 0); }
        try { x509(tm).checkServerTrusted(new X509Certificate[] { pem("ca1.pem") }, "RSA"); check("CA certificate itself as a server chain is accepted only because it is a bundled root", true); } catch (CertificateException e) { check("bundled root as chain: " + e, true); }
        try { x509(tm).checkServerTrusted(new X509Certificate[0], "RSA"); check("empty chain is rejected", false); } catch (Exception e) { check("empty chain is rejected", true); }

        // host names
        X509Certificate cn = pem("cnonly.leaf.pem"), cnx = pem("cnonlymismatch.leaf.pem"), wrong = pem("wrongname.leaf.pem");
        check("*.whatsapp.com matches web.whatsapp.com", Trust.certMatchesHost(good, "web.whatsapp.com"));
        check("whatsapp.com (second DNS name) matches", Trust.certMatchesHost(good, "whatsapp.com"));
        check("*.whatsapp.com does not match a.b.whatsapp.com", !Trust.certMatchesHost(good, "a.b.whatsapp.com"));
        check("*.whatsapp.com does not match whatsapp.net", !Trust.certMatchesHost(good, "web.whatsapp.net"));
        check("host name case does not matter", Trust.certMatchesHost(good, "WEB.WhatsApp.com"));
        check("a different certificate is not valid for web.whatsapp.com", !Trust.certMatchesHost(wrong, "web.whatsapp.com"));
        check("certificate with only a CN is checked by CN", Trust.certMatchesHost(cn, "web.whatsapp.com") && !Trust.certMatchesHost(cnx, "web.whatsapp.com"));
        check("an IP address never matches a DNS name", !Trust.certMatchesHost(good, "127.0.0.1"));

        // real handshakes through a local TLS server
        String r;
        r = connect("good.jks", tm, "web.whatsapp.com");
        check("handshake + host check succeed for a proper certificate" + (r == null ? "" : ": " + r), r == null);
        r = connect("wrongname.jks", tm, "web.whatsapp.com");
        check("valid chain but wrong host name is rejected: " + r, r != null && r.indexOf("not valid for web.whatsapp.com") >= 0);
        r = connect("untrusted.jks", tm, "web.whatsapp.com");
        check("chain from an unknown CA is rejected during the handshake: " + r, r != null && r.indexOf("bundled roots") >= 0);
        r = connect("good.jks", tm, "mmg.whatsapp.net");
        check("good certificate for the wrong domain is rejected: " + r, r != null && r.indexOf("not valid for mmg.whatsapp.net") >= 0);
        r = connect("good.jks", null, "web.whatsapp.com");
        check("without bundled roots the platform default rejects the unknown CA: " + r, r != null);

        System.out.println(bad == 0 ? "ALL " + ok + " OK" : bad + " FAILURES");
        System.exit(bad == 0 ? 0 : 1);
    }
}
