import com.revivedwa.audio.*;
import java.io.*;
public class AudioTool {
    public static void main(String[] a) throws Exception {
        if (a[0].equals("enc")) {
            byte[] w = OpusAudio.readAll(new File(a[1]));
            short[] pcm = new short[(w.length - 44) / 2];
            for (int i = 0; i < pcm.length; i++) pcm[i] = (short) ((w[44 + 2 * i] & 0xFF) | (w[45 + 2 * i] << 8));
            long t0 = System.currentTimeMillis();
            OpusAudio.VoiceEncoder e = new OpusAudio.VoiceEncoder(new File(a[2]), 16000);
            for (int i = 0; i < pcm.length; i += 320) e.write(java.util.Arrays.copyOfRange(pcm, i, Math.min(pcm.length, i + 320)), Math.min(320, pcm.length - i));
            long ms = e.finish();
            System.out.println("encoded " + ms + " ms of audio in " + (System.currentTimeMillis() - t0) + " ms; waveform[0..8]=" + java.util.Arrays.toString(java.util.Arrays.copyOf(e.waveform(), 8)));
        } else {
            long t0 = System.currentTimeMillis();
            long ms = OpusAudio.decodeToWav(new File(a[1]), new File(a[2]), 16000, null);
            System.out.println("decoded " + ms + " ms of audio in " + (System.currentTimeMillis() - t0) + " ms");
        }
    }
}
