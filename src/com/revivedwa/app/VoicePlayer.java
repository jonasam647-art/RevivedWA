package com.revivedwa.app;

import android.content.Context;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import java.io.FileInputStream;
import java.io.RandomAccessFile;
import com.revivedwa.audio.OpusAudio;
import com.revivedwa.wa.Log;
import java.io.File;
import java.io.IOException;

/** One-at-a-time audio playback. Opus voice notes are decoded to a WAV first (Android 2.3 can't play Opus). */
final class VoicePlayer {
    private VoicePlayer() {}

    private static String currentId;
    private static String status = "";
    private static MediaPlayer player;
    private static Thread decoding;
    private static AudioTrack track;
    private static volatile boolean trackStop;
    private static int trackRate = 16000;
    private static long trackTotalSamples;
    private static volatile long trackBase;          // sample where the AudioTrack started from (after a seek)
    private static volatile int trackHeadAtBase;     // head position right after the last seek
    private static volatile long seekReq = -1;
    private static int pendingStartMs;

    static String currentId() { return currentId; }
    static String status() { return status; }

    static int positionMs() {
        try {
            if (track != null) return (int) ((trackBase + (long) (track.getPlaybackHeadPosition() - trackHeadAtBase)) * 1000L / trackRate);
            return player != null ? player.getCurrentPosition() : 0;
        } catch (RuntimeException e) { return 0; }
    }

    static int durationMs() {
        try {
            if (track != null) return (int) (trackTotalSamples * 1000L / trackRate);
            return player != null ? player.getDuration() : 0;
        } catch (RuntimeException e) { return 0; }
    }

    /** Jumps to a position (ms) in the note that is playing. */
    static void seekTo(int ms) {
        try {
            if (track != null) { seekReq = Math.max(0, (long) ms * trackRate / 1000L); return; }
            if (player != null) player.seekTo(Math.max(0, ms));
        } catch (RuntimeException e) { Log.w("voice", "seek failed: " + e); }
    }

    static boolean isPlaying(String id) { return id != null && id.equals(currentId); }

    static void stop() {
        trackStop = true;
        if (track != null) {
            try { track.stop(); } catch (RuntimeException ignored) { }
            try { track.release(); } catch (RuntimeException ignored) { }
            track = null;
        }
        if (player != null) {
            try { player.stop(); } catch (RuntimeException ignored) { }
            player.release();
            player = null;
        }
        currentId = null;
        status = "";
        App.instance.notifyData();
    }

    private static boolean isOpus(String mime, String path) {
        String m = mime == null ? "" : mime.toLowerCase();
        return m.indexOf("opus") >= 0 || m.indexOf("ogg") >= 0 || path.toLowerCase().endsWith(".ogg") || path.toLowerCase().endsWith(".opus");
    }

    /** Starts playing (or stops if this item is already playing). Call on the UI thread. */
    static void toggle(final Context ctx, final String id, final String path, final String mime) { toggle(ctx, id, path, mime, 0); }

    /** @param startMs where to begin (0 = the start) */
    static void toggle(final Context ctx, final String id, final String path, final String mime, final int startMs) {
        if (id.equals(currentId)) { stop(); return; }
        stop();
        pendingStartMs = startMs;
        currentId = id;
        status = "Preparing...";
        App.instance.notifyData();
        decoding = new Thread(new Runnable() {
            public void run() {
                String playPath = path;
                try {
                    if (isOpus(mime, path)) {
                        File dir = new File(ctx.getCacheDir(), "voice");
                        dir.mkdirs();
                        File wav = new File(dir, id.replaceAll("[^A-Za-z0-9_-]", "_") + ".wav");
                        if (!wav.exists() || wav.length() < 100) {
                            long t0 = System.currentTimeMillis();
                            File tmp = new File(wav.getPath() + ".tmp");
                            long ms = OpusAudio.decodeToWav(new File(path), tmp, 16000, null);
                            tmp.renameTo(wav);
                            Log.i("voice", "decoded " + ms + " ms of audio in " + (System.currentTimeMillis() - t0) + " ms");
                        }
                        playPath = wav.getPath();
                    }
                } catch (IOException e) {
                    Log.e("voice", "decode failed", e);
                    final String why = e.getMessage();
                    App.instance.ui.post(new Runnable() { public void run() { fail(id, "Can't play this recording: " + why); } });
                    return;
                } catch (RuntimeException e) {
                    Log.e("voice", "decode crashed", e);
                    final String why = e.toString();
                    App.instance.ui.post(new Runnable() { public void run() { fail(id, "Can't play this recording: " + why); } });
                    return;
                }
                final String fp = playPath;
                App.instance.ui.post(new Runnable() { public void run() { startPlayback(id, fp); } });
            }
        }, "voice-decode");
        decoding.start();
    }

    private static void fail(String id, String message) {
        if (id.equals(currentId)) { currentId = null; status = message; }
        App.instance.notifyData();
        android.widget.Toast.makeText(App.instance, message, android.widget.Toast.LENGTH_LONG).show();
    }

    private static void startPlayback(final String id, final String path) {
        if (!id.equals(currentId)) return; // stopped while decoding
        File f = new File(path);
        Log.i("voice", "playing " + path + " (" + f.length() + " bytes)");
        FileInputStream fis = null;
        try {
            MediaPlayer p = new MediaPlayer();
            // The media server process can't open our private files by path; give it an open descriptor instead.
            fis = new FileInputStream(f);
            p.setDataSource(fis.getFD());
            p.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                public void onCompletion(MediaPlayer mp) { if (id.equals(currentId)) stop(); }
            });
            p.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                public boolean onError(MediaPlayer mp, int what, int extra) { fail(id, "Playback error (" + what + "/" + extra + ")"); stop(); return true; }
            });
            p.prepare();
            player = p;
            if (pendingStartMs > 0) { try { p.seekTo(pendingStartMs); } catch (RuntimeException ignored) { } pendingStartMs = 0; }
            p.start();
            status = "Playing";
            App.instance.notifyData();
        } catch (Exception e) {
            Log.e("voice", "MediaPlayer failed", e);
            if (path.endsWith(".wav") && playWithAudioTrack(id, f)) return;
            fail(id, "Can't play this recording: " + e.getMessage());
        } finally {
            if (fis != null) try { fis.close(); } catch (IOException ignored) { }
        }
    }

    /** Fallback: stream the decoded 16-bit mono PCM straight into an AudioTrack. */
    private static boolean playWithAudioTrack(final String id, final File wav) {
        try {
            final RandomAccessFile raf = new RandomAccessFile(wav, "r");
            byte[] h = new byte[44];
            raf.readFully(h);
            trackRate = (h[24] & 0xFF) | ((h[25] & 0xFF) << 8) | ((h[26] & 0xFF) << 16);
            if (trackRate < 4000 || trackRate > 48000) trackRate = 16000;
            trackTotalSamples = (wav.length() - 44) / 2;
            int min = AudioTrack.getMinBufferSize(trackRate, android.media.AudioFormat.CHANNEL_OUT_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT);
            final AudioTrack t = new AudioTrack(AudioManager.STREAM_MUSIC, trackRate, android.media.AudioFormat.CHANNEL_OUT_MONO,
                    android.media.AudioFormat.ENCODING_PCM_16BIT, Math.max(min * 2, trackRate), AudioTrack.MODE_STREAM);
            if (t.getState() != AudioTrack.STATE_INITIALIZED) { t.release(); raf.close(); return false; }
            track = t;
            trackStop = false;
            trackBase = 0;
            trackHeadAtBase = 0;
            seekReq = -1;
            if (pendingStartMs > 0) { long s = (long) pendingStartMs * trackRate / 1000L; raf.seek(44 + s * 2); trackBase = s; pendingStartMs = 0; }
            status = "Playing";
            App.instance.notifyData();
            t.play();
            new Thread(new Runnable() {
                public void run() {
                    try {
                        byte[] buf = new byte[8192];
                        int n;
                        while (!trackStop) {
                            long sk = seekReq;
                            if (sk >= 0) {
                                seekReq = -1;
                                sk = Math.min(sk, trackTotalSamples);
                                t.pause(); t.flush();
                                raf.seek(44 + sk * 2);
                                trackBase = sk;
                                trackHeadAtBase = t.getPlaybackHeadPosition();
                                t.play();
                            }
                            n = raf.read(buf);
                            if (n <= 0) break;
                            t.write(buf, 0, n);
                        }
                        // let the tail finish playing
                        long end = System.currentTimeMillis() + 3000;
                        while (!trackStop && trackBase + (t.getPlaybackHeadPosition() - trackHeadAtBase) < trackTotalSamples && System.currentTimeMillis() < end) Thread.sleep(50);
                    } catch (Exception e) {
                        Log.e("voice", "AudioTrack playback failed", e);
                    } finally {
                        try { raf.close(); } catch (IOException ignored) { }
                        if (!trackStop) App.instance.ui.post(new Runnable() { public void run() { if (id.equals(currentId)) stop(); } });
                    }
                }
            }, "voice-track").start();
            Log.i("voice", "playing through AudioTrack at " + trackRate + " Hz");
            return true;
        } catch (Exception e) {
            Log.e("voice", "AudioTrack fallback failed", e);
            return false;
        }
    }
}
