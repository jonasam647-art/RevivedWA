import com.revivedwa.audio.OpusAudio;
import java.io.*;

public class EncBench {
    public static void main(String[] a) throws Exception {
        int rate = 16000, secs = 20;
        short[] pcm = new short[rate * secs];
        java.util.Random r = new java.util.Random(1);
        for (int i = 0; i < pcm.length; i++) {
            double t = i / (double) rate;
            double env = 0.5 + 0.5 * Math.sin(t * 3);
            pcm[i] = (short) (env * (6000 * Math.sin(2 * Math.PI * (180 + 60 * Math.sin(t * 2)) * t) + 3000 * Math.sin(2 * Math.PI * 1200 * t) + 800 * r.nextGaussian()));
        }
        OpusAudio.VoiceEncoder e = new OpusAudio.VoiceEncoder(new File("/tmp/bench.ogg"), rate);
        long t0 = System.nanoTime();
        for (int i = 0; i < pcm.length; i += 1280) e.write(java.util.Arrays.copyOfRange(pcm, i, Math.min(pcm.length, i + 1280)), Math.min(1280, pcm.length - i));
        e.finish();
        double ms = (System.nanoTime() - t0) / 1e6;
        System.out.println("complexity=" + System.getProperty("gwa.opus.complexity") + " bitrate=" + System.getProperty("gwa.opus.bitrate") + ": " + (long) ms + " ms for " + secs + " s audio  (x" + String.format("%.1f", secs * 1000 / ms) + " realtime), file " + new File("/tmp/bench.ogg").length() + " bytes");
    }
}
