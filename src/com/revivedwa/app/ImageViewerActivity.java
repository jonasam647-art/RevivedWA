package com.revivedwa.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Environment;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Shows one picture full screen: pinch to zoom, drag to pan, double-tap to reset. */
public class ImageViewerActivity extends Activity {
    private ImageView view;
    private Bitmap bmp;
    private final Matrix matrix = new Matrix();
    private float minScale = 1f;
    private PinchDetector scaleDetector;
    private GestureDetector tapDetector;
    private float lastX, lastY;
    private boolean panning;
    private String path;

    public void onCreate(Bundle b) {
        super.onCreate(b);
        path = getIntent().getStringExtra("path");
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        view = new ImageView(this);
        view.setScaleType(ImageView.ScaleType.MATRIX);
        root.addView(view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.FILL_PARENT));
        Ui.init(this);
        root.addView(Ui.topBar(this, "Picture", true), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, Ui.dp(this, 56), Gravity.TOP));
        TextView save = Ui.smallButton(this, "Save to gallery");
        save.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { save(); } });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = Ui.dp(this, 18);
        save.setPadding(Ui.dp(this, 22), Ui.dp(this, 10), Ui.dp(this, 22), Ui.dp(this, 10));
        root.addView(save, lp);
        setContentView(root);

        if (path == null || (bmp = ImageUtil.decodeFile(path, 2048)) == null) {
            Toast.makeText(this, "Can't open this picture.", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        view.setImageBitmap(bmp);
        scaleDetector = new PinchDetector(new PinchDetector.Listener() {
            public void onScale(float f, float fx, float fy) {
                float cur = currentScale();
                float target = Math.max(minScale, Math.min(cur * f, minScale * 8f));
                f = target / cur;
                matrix.postScale(f, f, fx, fy);
                clamp();
                view.setImageMatrix(matrix);
            }
        });
        tapDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            public boolean onDoubleTap(MotionEvent e) { fit(); return true; }
        });
        view.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent e) {
                tapDetector.onTouchEvent(e);
                scaleDetector.onTouchEvent(e);
                if (scaleDetector.isInProgress()) { panning = false; return true; }
                switch (e.getAction() & MotionEvent.ACTION_MASK) {
                    case MotionEvent.ACTION_DOWN: lastX = e.getX(); lastY = e.getY(); panning = true; break;
                    case MotionEvent.ACTION_MOVE:
                        if (panning && e.getPointerCount() == 1) {
                            matrix.postTranslate(e.getX() - lastX, e.getY() - lastY);
                            lastX = e.getX(); lastY = e.getY();
                            clamp();
                            view.setImageMatrix(matrix);
                        }
                        break;
                    case MotionEvent.ACTION_POINTER_UP:
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        panning = false; break;
                    default: break;
                }
                return true;
            }
        });
        view.post(new Runnable() { public void run() { fit(); } });
    }

    private float currentScale() {
        float[] v = new float[9];
        matrix.getValues(v);
        return v[Matrix.MSCALE_X];
    }

    private void fit() {
        if (bmp == null || view.getWidth() == 0) return;
        float s = Math.min((float) view.getWidth() / bmp.getWidth(), (float) view.getHeight() / bmp.getHeight());
        minScale = s;
        matrix.reset();
        matrix.postScale(s, s);
        matrix.postTranslate((view.getWidth() - bmp.getWidth() * s) / 2f, (view.getHeight() - bmp.getHeight() * s) / 2f);
        view.setImageMatrix(matrix);
    }

    private void clamp() {
        RectF r = new RectF(0, 0, bmp.getWidth(), bmp.getHeight());
        matrix.mapRect(r);
        float dx = 0, dy = 0;
        float vw = view.getWidth(), vh = view.getHeight();
        if (r.width() <= vw) dx = (vw - r.width()) / 2f - r.left;
        else if (r.left > 0) dx = -r.left;
        else if (r.right < vw) dx = vw - r.right;
        if (r.height() <= vh) dy = (vh - r.height()) / 2f - r.top;
        else if (r.top > 0) dy = -r.top;
        else if (r.bottom < vh) dy = vh - r.bottom;
        matrix.postTranslate(dx, dy);
    }

    private void save() {
        try {
            File dir = new File(Environment.getExternalStorageDirectory(), "Pictures/RevivedWA");
            dir.mkdirs();
            File out = new File(dir, "IMG-" + System.currentTimeMillis() + ".jpg");
            InputStream in = new FileInputStream(path);
            OutputStream o = new FileOutputStream(out);
            try {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            } finally { in.close(); o.close(); }
            android.media.MediaScannerConnection.scanFile(this, new String[] { out.getPath() }, null, null);
            Toast.makeText(this, "Saved to " + out.getPath(), Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Could not save: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    protected void onDestroy() {
        super.onDestroy();
        if (bmp != null) { view.setImageBitmap(null); bmp.recycle(); }
    }
}
