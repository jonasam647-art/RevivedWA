import com.revivedwa.crypto.Hash;
import com.revivedwa.wa.*;

public class ProtoTool {
    static Media base(String kind) {
        Media m = new Media();
        m.kind = kind; m.url = "https://mmg.whatsapp.net/x"; m.directPath = "/v/t62/abc"; m.key = Hash.random(32);
        m.sha = Hash.random(32); m.encSha = Hash.random(32); m.length = 12345; m.keyTimestamp = 1700000000L;
        return m;
    }
    static String hx(byte[] b) { return b == null ? "-" : Hash.hex(b); }
    public static void main(String[] a) throws Exception {
        if (a[0].equals("revoke")) { System.out.println(Hash.hex(Messages.revoke("1203@g.us", "TARGET1"))); return; }
        if (a[0].equals("reply")) { System.out.println(Hash.hex(Messages.reply("my answer", "ABC123", "15551234567@s.whatsapp.net", "the original"))); return; }
        if (a[0].equals("enc")) {
            Media m = base(a[1]);
            if (a[1].equals("sticker")) { m.mime = "image/webp"; m.width = 512; m.height = 512; m.animated = true; System.out.println(Hash.hex(Messages.sticker(m))); }
            else if (a[1].equals("document")) { m.mime = "application/pdf"; m.fileName = "r\u00e9sum\u00e9 \u062a\u0642\u0631\u064a\u0631.pdf"; m.pageCount = 3; m.caption = "hello doc"; System.out.println(Hash.hex(Messages.document(m))); }
            System.out.println(Hash.hex(m.key) + " " + Hash.hex(m.sha) + " " + Hash.hex(m.encSha));
        } else {
            Messages.Decoded d = Messages.decode(Hash.unhex(a[1]));
            Media m = d.media;
            System.out.println("reply=" + d.replyId + "|" + d.replyParticipant + "|" + d.replyPreview + " kind=" + d.kind + " text=" + d.text + (m == null ? "" : " mime=" + m.mime + " url=" + m.url + " dp=" + m.directPath + " len=" + m.length + " w=" + m.width + " h=" + m.height
                    + " name=" + m.fileName + " pages=" + m.pageCount + " cap=" + m.caption + " anim=" + m.animated + " key=" + hx(m.key) + " sha=" + hx(m.sha) + " enc=" + hx(m.encSha)));
        }
    }
}
