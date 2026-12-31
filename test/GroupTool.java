import com.revivedwa.crypto.Hash;
import com.revivedwa.signal.GroupCipher;

/** enc <n>: prints our SKDM then n ciphertexts.   dec <skdmhex> <cthex>...: processes the key, prints decrypted texts (or ERR:reason) in the order given. */
public class GroupTool {
    public static void main(String[] a) throws Exception {
        MemorySignalStore st = new MemorySignalStore();
        if (a[0].equals("enc")) {
            System.out.println(Hash.hex(GroupCipher.distributionMessage(st, "g|me")));
            int n = Integer.parseInt(a[1]);
            for (int i = 0; i < n; i++) System.out.println(Hash.hex(GroupCipher.encrypt(st, "g|me", ("java message " + i).getBytes("UTF-8"))));
        } else {
            GroupCipher.processDistribution(st, "g|them", Hash.unhex(a[1]));
            for (int i = 2; i < a.length; i++) {
                try { System.out.println(new String(GroupCipher.decrypt(st, "g|them", Hash.unhex(a[i])), "UTF-8")); }
                catch (Exception e) { System.out.println("ERR:" + e.getMessage()); }
            }
        }
    }
}
