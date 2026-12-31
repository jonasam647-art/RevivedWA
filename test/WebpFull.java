import com.revivedwa.img.*;
import java.io.*;

/** WebpFull <in.webp> <out.rgba> : decode any WebP (first frame) and write RGBA bytes; prints "WxH animated alpha" */
public class WebpFull {
    public static void main(String[] a) throws Exception {
        byte[] b = WebpTool.read(a[0]);
        long t = System.currentTimeMillis();
        WebP.Image im = WebP.decode(b);
        System.err.println(im.width + "x" + im.height + " animated=" + im.animated + " " + (System.currentTimeMillis() - t) + " ms");
        OutputStream o = new BufferedOutputStream(new FileOutputStream(a[1]));
        for (int p : im.argb) { o.write(p >> 16); o.write(p >> 8); o.write(p); o.write(p >>> 24); }
        o.close();
    }
}
