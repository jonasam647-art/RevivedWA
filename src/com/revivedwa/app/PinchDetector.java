package com.revivedwa.app;

import android.view.MotionEvent;

/** Two-finger pinch detection that works on Android 2.1 (ScaleGestureDetector needs API 8). */
final class PinchDetector {
    interface Listener { void onScale(float factor, float focusX, float focusY); }
    private final Listener l;
    private boolean active;
    private float last;

    PinchDetector(Listener l) { this.l = l; }
    boolean isInProgress() { return active; }

    private static float dist(MotionEvent e) {
        float dx = e.getX(0) - e.getX(1), dy = e.getY(0) - e.getY(1);
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    void onTouchEvent(MotionEvent e) {
        int a = e.getAction() & MotionEvent.ACTION_MASK;
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL || a == MotionEvent.ACTION_POINTER_UP || e.getPointerCount() < 2) { active = false; return; }
        float d = dist(e);
        if (d < 10f) return;
        if (!active || a == MotionEvent.ACTION_POINTER_DOWN) { active = true; last = d; return; }
        if (a == MotionEvent.ACTION_MOVE && last > 0) {
            l.onScale(d / last, (e.getX(0) + e.getX(1)) / 2f, (e.getY(0) + e.getY(1)) / 2f);
            last = d;
        }
    }
}
