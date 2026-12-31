import com.revivedwa.crypto.*;
import com.revivedwa.signal.*;
import java.io.*;

public class SignalPeer {
    public static void main(String[] a) throws Exception {
        MemorySignalStore st = new MemorySignalStore();
        for (int i = 1; i <= 5; i++) {
            byte[] p = Curve25519.clamp(Hash.random(32));
            st.prekeys.put(i, new byte[][] { p, Curve25519.publicKey(p) });
        }
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        String line;
        String addr = "peer.0";
        while ((line = in.readLine()) != null) {
            String[] f = line.split(" ");
            try {
                if (f[0].equals("init")) {
                    byte[] sig = Curve25519.sign(st.idPriv, Hash.concat(new byte[] { 5 }, st.spkPub), Hash.random(64));
                    System.out.println("IDENT " + Hash.hex(st.idPub) + " " + st.regId + " " + st.spkId + " " + Hash.hex(st.spkPub) + " " + Hash.hex(sig) + " 3 " + Hash.hex(st.prekeys.get(3)[1]));
                } else if (f[0].equals("bundle")) {
                    PreKeyBundle b = new PreKeyBundle();
                    b.registrationId = Integer.parseInt(f[1]); b.identity = Hash.unhex(f[2]);
                    b.signedPreKeyId = Integer.parseInt(f[3]); b.signedPreKey = Hash.unhex(f[4]); b.signedPreKeySig = Hash.unhex(f[5]);
                    b.preKeyId = Integer.parseInt(f[6]); b.preKey = b.preKeyId >= 0 ? Hash.unhex(f[7]) : null;
                    new SessionCipher(st, addr).processBundle(b);
                    System.out.println("OK");
                } else if (f[0].equals("enc")) {
                    SessionCipher.Encrypted e = new SessionCipher(st, addr).encrypt(f.length > 1 ? Hash.unhex(f[1]) : new byte[0]);
                    System.out.println("ENC " + e.type + " " + Hash.hex(e.data));
                } else if (f[0].equals("dec")) {
                    SessionCipher c = new SessionCipher(st, addr);
                    byte[] p = f[1].equals("3") ? c.decryptPreKey(Hash.unhex(f[2])) : c.decrypt(Hash.unhex(f[2]));
                    System.out.println("DEC " + Hash.hex(p));
                }
            } catch (SignalException e) {
                System.out.println("ERR " + e.getMessage());
            }
            System.out.flush();
        }
    }
}
