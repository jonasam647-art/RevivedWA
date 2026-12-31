import com.revivedwa.img.*;
import java.io.*;

/** WebpTool vp8 <in.webp> <out.rgba> <fancy 0|1> : decode the VP8 chunk of a lossy WebP and write RGBA */
public class WebpTool {
    static byte[] read(String p) throws IOException { DataInputStream d = new DataInputStream(new FileInputStream(p)); byte[] b = new byte[(int) new File(p).length()]; d.readFully(b); d.close(); return b; }
    public static void main(String[] a) throws Exception {
        byte[] b = read(a[1]);
        int pos = 12;
        while (pos + 8 <= b.length) {
            String id = new String(b, pos, 4, "US-ASCII");
            int len = (b[pos + 4] & 0xFF) | ((b[pos + 5] & 0xFF) << 8) | ((b[pos + 6] & 0xFF) << 16) | ((b[pos + 7] & 0xFF) << 24);
            if (id.equals("VP8 ")) {
                long t = System.currentTimeMillis();
                Vp8Decoder d = Vp8Decoder.decode(b, pos + 8, len);
                int[] px = d.toArgb(a[3].equals("1"));
                System.err.println("decoded " + d.width + "x" + d.height + " in " + (System.currentTimeMillis() - t) + " ms");
                OutputStream o = new BufferedOutputStream(new FileOutputStream(a[2]));
                for (int p : px) { o.write(p >> 16); o.write(p >> 8); o.write(p); o.write(p >>> 24); }
                o.close();
                return;
            }
            pos += 8 + len + (len & 1);
        }
        throw new IOException("no VP8 chunk");
    }
}
