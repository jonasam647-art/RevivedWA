import com.revivedwa.crypto.*;
import java.io.*;
public class MediaTool {
    public static void main(String[] a) throws Exception {
        if (a[0].equals("enc")) {
            MediaCrypto.Encrypted e = MediaCrypto.encrypt(new File(a[1]), new File(a[2]), MediaCrypto.INFO_IMAGE);
            System.out.println(Hash.hex(e.mediaKey) + " " + Hash.hex(e.plainSha) + " " + Hash.hex(e.encSha) + " " + e.plainLength + " " + e.uploadLength);
        } else if (a[0].equals("sidecar")) {
            System.out.println(Hash.hex(MediaCrypto.sidecar(new File(a[1]), Hash.unhex(a[2]), MediaCrypto.INFO_VIDEO)));
        } else if (a[0].equals("mp4")) {
            com.revivedwa.wa.Mp4Info i = com.revivedwa.wa.Mp4Info.parse(new File(a[1]));
            System.out.println(i.describe() + " | problem=" + i.compatibilityProblem());
        } else {
            byte[] sha = MediaCrypto.decrypt(new File(a[1]), new File(a[2]), Hash.unhex(a[3]), a.length > 4 ? Hash.unhex(a[4]) : null, MediaCrypto.INFO_IMAGE);
            System.out.println(Hash.hex(sha));
        }
    }
}
