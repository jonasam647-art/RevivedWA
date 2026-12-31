import com.revivedwa.crypto.*;
import java.io.*;
import java.util.*;

public class TestCrypto {
    static int fails = 0, passes = 0;
    static void check(boolean ok, String what) { if (ok) passes++; else { fails++; System.out.println("FAIL " + what); } }
    public static void main(String[] a) throws Exception {
        BufferedReader r = new BufferedReader(new FileReader("vectors.txt"));
        String line;
        long t0 = System.currentTimeMillis();
        while ((line = r.readLine()) != null) {
            String[] f = line.split(" ", -1);
            if (f[0].equals("x25519")) {
                byte[] s = Curve25519.x25519(Hash.unhex(f[1]), Hash.unhex(f[2]));
                check(Hash.hex(s).equals(f[3]), "x25519 shared");
                check(Hash.hex(Curve25519.publicKey(Hash.unhex(f[1]))).equals(f[4]), "x25519 pub");
            } else if (f[0].equals("gcm")) {
                AesGcm g = new AesGcm(Hash.unhex(f[1]));
                byte[] iv = Hash.unhex(f[2]), pt = Hash.unhex(f[3]), ad = Hash.unhex(f[4]);
                byte[] ct = g.seal(iv, pt, ad);
                check(Hash.hex(ct).equals(f[5]), "gcm seal len " + pt.length);
                byte[] back = g.open(iv, Hash.unhex(f[5]), ad);
                check(back != null && Hash.hex(back).equals(f[3]), "gcm open len " + pt.length);
                byte[] bad = Hash.unhex(f[5]); bad[0] ^= 1;
                check(g.open(iv, bad, ad) == null, "gcm tamper detected");
            } else if (f[0].equals("hkdf")) {
                byte[] okm = Hash.hkdf(Hash.unhex(f[1]), Hash.unhex(f[2]), 64);
                check(Hash.hex(okm).equals(f[3]), "hkdf");
            } else if (f[0].equals("xeddsa")) {
                byte[] priv = Hash.unhex(f[1]), pub = Hash.unhex(f[2]), msg = Hash.unhex(f[3]), rnd = Hash.unhex(f[4]), sig = Hash.unhex(f[5]);
                byte[] mine = Curve25519.sign(priv, msg, rnd);
                check(Hash.hex(mine).equals(f[5]), "xeddsa sign identical to reference");
                check(Curve25519.verify(pub, msg, sig), "xeddsa verify reference sig");
                byte[] bad = sig.clone(); bad[5] ^= 4;
                check(!Curve25519.verify(pub, msg, bad), "xeddsa rejects tampered sig");
                byte[] msg2 = Arrays.copyOf(msg, msg.length + 1);
                check(!Curve25519.verify(pub, msg2, sig), "xeddsa rejects other msg");
            }
        }
        System.out.println("passes=" + passes + " fails=" + fails + " ms=" + (System.currentTimeMillis() - t0));
        System.exit(fails == 0 ? 0 : 1);
    }
}
