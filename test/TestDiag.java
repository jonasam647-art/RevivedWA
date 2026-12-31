import com.revivedwa.wa.*;
import com.revivedwa.net.*;
public class TestDiag {
    public static void main(String[] a) throws Exception {
        Config c = new Config();
        c.proxy = a.length > 0 ? a[0] : "127.0.0.1:18081";
        Diagnostics.Result r = Diagnostics.run(c, new Diagnostics.Out() { public void line(String s) { System.out.println(s); } });
        System.out.println("RESULT ok=" + r.ok + " mode=" + r.mode + " :: " + r.headline);
    }
}
