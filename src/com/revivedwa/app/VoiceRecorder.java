package com.revivedwa.app;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import com.revivedwa.audio.OpusAudio;
import com.revivedwa.wa.Log;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Records the microphone and encodes it to an Ogg Opus voice note while recording, so sending is instant.
 * A reader thread only reads the microphone; a second thread does the (slower) Opus encoding.
 */
final class VoiceRecorder {
    static final int MAX_SECONDS = 300;

    static final class Result {
        File file;
        int seconds;
        byte[] waveform;
    }

    private static final short[] END = new short[0];

    private final File out;
    private AudioRecord rec;
    private OpusAudio.VoiceEncoder enc;
    private Thread reader, encoder;
    private final LinkedBlockingQueue<short[]> queue = new LinkedBlockingQueue<short[]>();
    private volatile boolean stopping;
    private volatile boolean cancelled;
    private volatile IOException failure;
    private long startedAt;
    private int rate;
    private long samplesRead;

    private VoiceRecorder(File out) { this.out = out; }

    static VoiceRecorder start(File out) throws IOException {
        VoiceRecorder v = new VoiceRecorder(out);
        v.open();
        return v;
    }

    private void open() throws IOException {
        int[] rates = { 16000, 8000 };
        for (int i = 0; i < rates.length && rec == null; i++) {
            int min = AudioRecord.getMinBufferSize(rates[i], AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) continue;
            try {
                AudioRecord r = new AudioRecord(MediaRecorder.AudioSource.MIC, rates[i], AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, Math.max(min * 4, rates[i] / 2));
                if (r.getState() == AudioRecord.STATE_INITIALIZED) { rec = r; rate = rates[i]; }
                else r.release();
            } catch (RuntimeException e) {
                Log.w("voice", "AudioRecord at " + rates[i] + " Hz failed: " + e);
            }
        }
        if (rec == null) throw new IOException("can't use the microphone (is another app using it?)");
        enc = new OpusAudio.VoiceEncoder(out, rate);
        Log.i("voice", "recording at " + rate + " Hz");
        try {
            rec.startRecording();
        } catch (IllegalStateException e) {
            rec.release();
            throw new IOException("the microphone could not start");
        }
        startedAt = System.currentTimeMillis();
        reader = new Thread(new Runnable() { public void run() { readLoop(); } }, "voice-read");
        encoder = new Thread(new Runnable() { public void run() { encodeLoop(); } }, "voice-encode");
        reader.start();
        encoder.start();
    }

    private void readLoop() {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO); } catch (RuntimeException ignored) { }
        short[] buf = new short[rate / 50 * 4]; // 80 ms
        try {
            while (!stopping) {
                int n = rec.read(buf, 0, buf.length);
                if (n < 0) { failure = new IOException("microphone read error " + n); break; }
                if (n == 0) continue;
                short[] copy = new short[n];
                System.arraycopy(buf, 0, copy, 0, n);
                queue.offer(copy);
                samplesRead += n;
                if (samplesRead >= (long) rate * MAX_SECONDS) break;
            }
        } finally {
            queue.offer(END);
        }
    }

    private void encodeLoop() {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO); } catch (RuntimeException ignored) { }
        try {
            while (!cancelled) {
                short[] b = queue.take();
                if (b == END) break;
                enc.write(b, b.length);
            }
        } catch (InterruptedException e) {
            // cancelled
        } catch (IOException e) {
            failure = e;
        } catch (Throwable e) {
            Log.e("voice", "encoder thread crashed", e);
            failure = new IOException("the voice encoder failed: " + e);
        }
    }

    long elapsedMs() { return System.currentTimeMillis() - startedAt; }

    boolean reachedLimit() { return samplesRead >= (long) rate * MAX_SECONDS; }

    /** Stops recording and finishes the file (may take a moment while the encoder catches up). Returns null if too short. */
    Result stop() throws IOException {
        long t0 = System.currentTimeMillis();
        stopping = true;
        try {
            reader.join(3000);
            encoder.join(60000);
        } catch (InterruptedException ignored) { }
        long t1 = System.currentTimeMillis();
        try { rec.stop(); } catch (RuntimeException ignored) { }
        rec.release();
        long ms = enc.finish();
        Log.i("voice", "stop: waited " + (t1 - t0) + " ms for the encoder to catch up, finished the file in " + (System.currentTimeMillis() - t1) + " ms (" + queue.size() + " blocks left)");
        if (failure != null) throw failure;
        if (ms < 700) { out.delete(); return null; }
        Result r = new Result();
        r.file = out;
        r.seconds = (int) Math.max(1, (ms + 500) / 1000);
        r.waveform = enc.waveform();
        return r;
    }

    /** Throws the recording away. Safe to call from any thread; waits for the worker threads so nothing touches the file afterwards. */
    void cancel() {
        cancelled = true;
        stopping = true;
        try { reader.join(2000); } catch (InterruptedException ignored) { }
        encoder.interrupt();
        try { encoder.join(5000); } catch (InterruptedException ignored) { }
        try { rec.stop(); } catch (Throwable ignored) { }
        try { rec.release(); } catch (Throwable ignored) { }
        try { enc.abort(); } catch (Throwable ignored) { }
        out.delete();
    }
}
