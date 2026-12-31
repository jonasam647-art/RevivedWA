package com.revivedwa.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import com.revivedwa.wa.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Plays a video with the phone's own decoder. Gingerbread phones only handle some H.264 videos, so saving/opening elsewhere is offered. */
public class VideoPlayerActivity extends Activity implements SurfaceHolder.Callback {
    private String path, mime;
    private SurfaceView surface;
    private MediaPlayer mp;
    private SeekBar seek;
    private TextView time, message;
    private ImageView playBtn;
    private boolean prepared, surfaceReady, userSeeking;
    private int screenW, screenH;
    private final Runnable ticker = new Runnable() {
        public void run() {
            if (mp != null && prepared) {
                try {
                    int dur = mp.getDuration(), pos = mp.getCurrentPosition();
                    if (dur > 0 && pos >= dur) { pos = dur; if (mp.isPlaying()) mp.pause(); }
                    if (!userSeeking) seek.setProgress(pos);
                    time.setText(mmss(pos) + " / " + mmss(dur));
                    playBtn.setImageBitmap(mp.isPlaying() ? pauseBitmap() : Ui.bitmap(VideoPlayerActivity.this, "ic_play"));
                } catch (RuntimeException ignored) { }
            }
            App.instance.ui.postDelayed(this, 300);
        }
    };

    private android.graphics.Bitmap pauseBmp;

    private android.graphics.Bitmap pauseBitmap() {
        if (pauseBmp == null) {
            pauseBmp = android.graphics.Bitmap.createBitmap(48, 48, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(pauseBmp);
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setColor(Color.WHITE);
            c.drawRect(new android.graphics.RectF(10, 8, 20, 40), p);
            c.drawRect(new android.graphics.RectF(28, 8, 38, 40), p);
        }
        return pauseBmp;
    }

    private static String mmss(int ms) { return (ms / 60000) + ":" + String.format("%02d", (ms / 1000) % 60); }

    public void onCreate(Bundle b) {
        super.onCreate(b);
        path = getIntent().getStringExtra("path");
        mime = getIntent().getStringExtra("mime");
        if (mime == null) mime = "video/mp4";
        DisplayMetrics dm = new DisplayMetrics();
        getWindowManager().getDefaultDisplay().getMetrics(dm);
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;
        float d = dm.density;
        int pad = (int) (6 * d);

        Ui.init(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        surface = new SurfaceView(this);
        surface.getHolder().setType(SurfaceHolder.SURFACE_TYPE_PUSH_BUFFERS); // required by Gingerbread's MediaPlayer
        surface.getHolder().addCallback(this);
        root.addView(surface, new FrameLayout.LayoutParams(screenW, screenH * 2 / 3, Gravity.CENTER));

        root.addView(Ui.topBar(this, "Video", true), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, Ui.dp(this, 56), Gravity.TOP));

        message = new TextView(this);
        message.setTextColor(Color.rgb(255, 200, 150));
        message.setTextSize(15);
        message.setGravity(Gravity.CENTER);
        message.setPadding(pad * 3, pad * 3, pad * 3, pad * 3);
        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        mlp.topMargin = Ui.dp(this, 56);
        root.addView(message, mlp);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(Ui.bar());
        bar.setPadding(pad * 2, pad * 2, pad * 2, pad * 2);
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        playBtn = new ImageView(this);
        playBtn.setBackgroundDrawable(Ui.circle(Ui.accent()));
        playBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pp = Ui.dp(this, 10);
        playBtn.setPadding(pp, pp, pp, pp);
        playBtn.setImageBitmap(Ui.bitmap(this, "ic_play"));
        playBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { togglePlay(); } });
        seek = new SeekBar(this);
        Ui.styleSeek(seek);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) { }
            public void onStartTrackingTouch(SeekBar s) { userSeeking = true; }
            public void onStopTrackingTouch(SeekBar s) {
                userSeeking = false;
                if (mp != null && prepared) { try { mp.seekTo(s.getProgress()); } catch (RuntimeException ignored) { } }
            }
        });
        row1.addView(playBtn, new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44)));
        row1.addView(seek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        time = new TextView(this);
        time.setTextColor(Color.WHITE);
        time.setTextSize(13);
        time.setPadding(pad, 0, 0, 0);
        row1.addView(time);
        bar.addView(row1);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, pad * 2, 0, 0);
        TextView save = Ui.smallButton(this, "Save to gallery");
        save.setBackgroundDrawable(Ui.rounded(0xFF2A3942, Ui.dp(this, 8)));
        save.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { save(); } });
        TextView other = Ui.smallButton(this, "Open in other app");
        other.setBackgroundDrawable(Ui.rounded(0xFF2A3942, Ui.dp(this, 8)));
        other.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { openElsewhere(); } });
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        l1.rightMargin = pad;
        row2.addView(save, l1);
        row2.addView(other, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bar.addView(row2);
        root.addView(bar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        setContentView(root);
        if (path == null || !new File(path).exists()) { message.setText("The video file is missing."); }
    }

    protected void onResume() { super.onResume(); App.instance.ui.postDelayed(ticker, 300); }

    protected void onPause() {
        super.onPause();
        App.instance.ui.removeCallbacks(ticker);
        if (mp != null && prepared) { try { if (mp.isPlaying()) mp.pause(); } catch (RuntimeException ignored) { } }
    }

    protected void onDestroy() {
        super.onDestroy();
        releasePlayer();
    }

    private void releasePlayer() {
        if (mp != null) {
            try { mp.release(); } catch (RuntimeException ignored) { }
            mp = null;
        }
        prepared = false;
    }

    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        if (mp == null && path != null && new File(path).exists()) startPlayer(holder);
        else if (mp != null) mp.setDisplay(holder);
    }

    public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) { }

    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        if (mp != null) { try { mp.setDisplay(null); } catch (RuntimeException ignored) { } }
    }

    private void startPlayer(SurfaceHolder holder) {
        FileInputStream fis = null;
        try {
            mp = new MediaPlayer();
            mp.setDisplay(holder);
            fis = new FileInputStream(path);
            mp.setDataSource(fis.getFD()); // a file descriptor, because the media server can't open our private files by path
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                public void onPrepared(MediaPlayer p) {
                    prepared = true;
                    seek.setMax(p.getDuration());
                    message.setText("");
                    Log.i("video", "prepared, duration " + p.getDuration() + " ms");
                    p.start();
                }
            });
            mp.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                public void onVideoSizeChanged(MediaPlayer p, int w, int h) { fit(w, h); }
            });
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                public void onCompletion(MediaPlayer p) { playBtn.setImageBitmap(Ui.bitmap(VideoPlayerActivity.this, "ic_play")); }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                public boolean onError(MediaPlayer p, int what, int extra) {
                    Log.e("video", "playback error " + what + "/" + extra);
                    message.setText("This phone can't play this video (error " + what + "/" + extra + "). Its video format is probably too new for Android 2.3.\n\nUse \"Save to gallery\" or \"Open in other app\" below.");
                    prepared = false;
                    return true;
                }
            });
            message.setText("Loading...");
            mp.prepareAsync();
        } catch (Exception e) {
            Log.e("video", "could not start the player", e);
            message.setText("This phone can't play this video: " + e.getMessage() + "\n\nUse \"Save to gallery\" or \"Open in other app\" below.");
        } finally {
            if (fis != null) { try { fis.close(); } catch (IOException ignored) { } }
        }
    }

    private void fit(int vw, int vh) {
        if (vw <= 0 || vh <= 0) return;
        float s = Math.min((float) screenW / vw, (screenH * 0.75f) / vh);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.round(vw * s), Math.round(vh * s), Gravity.CENTER);
        surface.setLayoutParams(lp);
    }

    private void togglePlay() {
        if (mp == null || !prepared) return;
        try {
            if (mp.isPlaying()) mp.pause();
            else {
                if (mp.getCurrentPosition() >= mp.getDuration() - 200) mp.seekTo(0);
                mp.start();
            }
        } catch (RuntimeException e) { Log.e("video", "toggle failed", e); }
    }

    private File copyToSd() throws IOException {
        File dir = new File(Environment.getExternalStorageDirectory(), "Movies/RevivedWA");
        dir.mkdirs();
        String ext = path.lastIndexOf('.') > 0 ? path.substring(path.lastIndexOf('.')) : ".mp4";
        File out = new File(dir, "VID-" + System.currentTimeMillis() + ext);
        InputStream in = new FileInputStream(path);
        OutputStream o = new FileOutputStream(out);
        try {
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        } finally { in.close(); o.close(); }
        return out;
    }

    private void save() {
        try {
            File out = copyToSd();
            android.media.MediaScannerConnection.scanFile(this, new String[] { out.getPath() }, null, null);
            Toast.makeText(this, "Saved to " + out.getPath(), Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Could not save: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void openElsewhere() {
        try {
            File f = new File(path);
            String ext = Environment.getExternalStorageDirectory().getPath();
            if (!f.getPath().startsWith(ext)) f = copyToSd();
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.fromFile(f), mime);
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "No other app could open it: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }
}
