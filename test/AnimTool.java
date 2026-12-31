import com.revivedwa.img.*;
import java.io.*;

/** AnimTool <in.webp> <out.rgba>: all composed frames, RGBA, back to back; prints "n frames, durations" */
public class AnimTool {
    public static void main(String[] a) throws Exception {
        byte[] b = WebpTool.read(a[0]);
        final OutputStream o = new BufferedOutputStream(new FileOutputStream(a[1]));
        final StringBuilder dur = new StringBuilder();
        WebP.decodeAnimation(b, new WebP.FrameSink() {
            public boolean frame(int[] px, int w, int h, int ms) {
                try { for (int p : px) { o.write(p >> 16); o.write(p >> 8); o.write(p); o.write(p >>> 24); } } catch (IOException e) { throw new RuntimeException(e); }
                dur.append(ms).append(' ');
                return true;
            }
        }, 1000);
        o.close();
        System.out.println(dur);
    }
}
