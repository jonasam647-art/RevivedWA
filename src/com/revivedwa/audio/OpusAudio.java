package com.revivedwa.audio;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import org.concentus.OpusApplication;
import org.concentus.OpusDecoder;
import org.concentus.OpusEncoder;
import org.concentus.OpusException;
import org.concentus.OpusSignal;

/** Voice-note codec glue: Ogg Opus file <-> 16-bit mono PCM, using the pure-Java Concentus Opus implementation. */
public final class OpusAudio {
    private OpusAudio() {}

    public static byte[] readAll(File f) throws IOException {
        InputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream((int) Math.max(1024, f.length()));
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toByteArray();
        } finally { in.close(); }
    }

    public interface Progress { void onProgress(int done, int total); }

    /** Decodes an Ogg Opus file to a mono 16-bit WAV at the given rate (8000/12000/16000/24000/48000). @return duration in ms */
    public static long decodeToWav(File ogg, File wav, int rate, Progress progress) throws IOException {
        OggOpus.Stream s = OggOpus.read(readAll(ogg));
        if (s.channels < 1 || s.channels > 2) throw new IOException("unsupported channel count " + s.channels);
        OpusDecoder dec;
        try { dec = new OpusDecoder(rate, s.channels); } catch (OpusException e) { throw new IOException("opus decoder: " + e.getMessage()); }
        int maxFrame = rate * 120 / 1000; // up to 120 ms per packet
        short[] pcm = new short[maxFrame * s.channels];
        int skip = (int) ((long) s.preSkip * rate / 48000);
        ByteArrayOutputStream pcmBytes = new ByteArrayOutputStream(s.packets.size() * rate / 50 * 2 + 1024);
        int total = s.packets.size();
        for (int i = 0; i < total; i++) {
            byte[] p = s.packets.get(i);
            int n;
            try { n = dec.decode(p, 0, p.length, pcm, 0, maxFrame, false); }
            catch (OpusException e) { n = 0; }
            for (int k = 0; k < n; k++) {
                if (skip > 0) { skip--; continue; }
                int v = pcm[k * s.channels];
                if (s.channels == 2) v = (v + pcm[k * 2 + 1]) / 2;
                pcmBytes.write(v & 0xFF);
                pcmBytes.write((v >> 8) & 0xFF);
            }
            if (progress != null && (i & 31) == 0) progress.onProgress(i, total);
        }
        byte[] data = pcmBytes.toByteArray();
        OutputStream o = new FileOutputStream(wav);
        try {
            byte[] h = new byte[44];
            putStr(h, 0, "RIFF"); put32(h, 4, 36 + data.length); putStr(h, 8, "WAVE"); putStr(h, 12, "fmt ");
            put32(h, 16, 16); put16(h, 20, 1); put16(h, 22, 1); put32(h, 24, rate); put32(h, 28, rate * 2); put16(h, 32, 2); put16(h, 34, 16);
            putStr(h, 36, "data"); put32(h, 40, data.length);
            o.write(h);
            o.write(data);
        } finally { o.close(); }
        return data.length / 2L * 1000L / rate;
    }

    private static void putStr(byte[] b, int o, String s) { for (int i = 0; i < s.length(); i++) b[o + i] = (byte) s.charAt(i); }
    private static void put16(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); }
    private static void put32(byte[] b, int o, int v) { put16(b, o, v); put16(b, o + 2, v >> 16); }

    /** Streaming voice encoder: feed PCM as it is recorded, get an Ogg Opus file. */
    public static final class VoiceEncoder {
        private final OpusEncoder enc;
        private final OggOpus.Writer ogg;
        private final OutputStream out;
        private final int rate;
        private final int frame;
        private final short[] buf;
        private int fill;
        private long samples;
        private final byte[] packet = new byte[1275];
        private final java.util.List<Integer> peaks = new java.util.ArrayList<Integer>();
        private int peak;
        private int peakCount;
        private final int peakWindow;

        public VoiceEncoder(File outFile, int rate) throws IOException {
            this.rate = rate;
            this.frame = rate / 50; // 20 ms
            this.buf = new short[frame];
            this.peakWindow = rate / 10; // one waveform sample per 100 ms
            try {
                enc = new OpusEncoder(rate, 1, OpusApplication.OPUS_APPLICATION_VOIP);
                enc.setBitrate(Integer.getInteger("gwa.opus.bitrate", 16000).intValue());
                enc.setComplexity(Integer.getInteger("gwa.opus.complexity", 1).intValue());
                enc.setUseVBR(true);
                enc.setSignalType(OpusSignal.OPUS_SIGNAL_VOICE);
            } catch (OpusException e) { throw new IOException("opus encoder: " + e.getMessage()); }
            out = new FileOutputStream(outFile);
            ogg = new OggOpus.Writer(out, 1, rate, 312);
        }

        public void write(short[] pcm, int len) throws IOException {
            for (int i = 0; i < len; i++) {
                int a = Math.abs(pcm[i]);
                if (a > peak) peak = a;
                if (++peakCount >= peakWindow) { peaks.add(Integer.valueOf(peak)); peak = 0; peakCount = 0; }
                buf[fill++] = pcm[i];
                if (fill == frame) { encodeFrame(); fill = 0; }
            }
        }

        private void encodeFrame() throws IOException {
            try {
                int n = enc.encode(buf, 0, frame, packet, 0, packet.length);
                byte[] p = new byte[n];
                System.arraycopy(packet, 0, p, 0, n);
                ogg.packet(p, frame * 48000 / rate);
                samples += frame;
            } catch (OpusException e) { throw new IOException("opus encode: " + e.getMessage()); }
        }

        /** Gives up: closes the file without writing anything more (used when a recording is cancelled). */
        public void abort() {
            try { out.close(); } catch (IOException ignored) { }
        }

        /** Flushes and closes the file. @return duration in milliseconds */
        public long finish() throws IOException {
            try {
                long real = samples + fill;
                if (fill > 0) { java.util.Arrays.fill(buf, fill, frame, (short) 0); encodeFrame(); }
                // trim the zero padding: granule counts real samples + pre-skip
                long padded = samples; // frames * frame
                long extra = (real - padded) * 48000L / rate; // negative or zero
                ogg.finish(extra);
                return real * 1000L / rate;
            } finally { out.close(); }
        }

        /** 64 bars, 0..100, like WhatsApp's waveform. */
        public byte[] waveform() {
            if (peak > 0) { peaks.add(Integer.valueOf(peak)); peak = 0; }
            byte[] w = new byte[64];
            if (peaks.isEmpty()) return w;
            int max = 1;
            for (Integer p : peaks) max = Math.max(max, p.intValue());
            for (int i = 0; i < 64; i++) {
                int a = i * peaks.size() / 64, b = Math.max(a + 1, (i + 1) * peaks.size() / 64);
                int m = 0;
                for (int k = a; k < b && k < peaks.size(); k++) m = Math.max(m, peaks.get(k).intValue());
                w[i] = (byte) Math.min(100, m * 100 / max);
            }
            return w;
        }
    }
}
