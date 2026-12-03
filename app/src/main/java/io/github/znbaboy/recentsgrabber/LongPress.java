package io.github.znbaboy.recentsgrabber;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;

import java.util.List;

/**
 * Pixel's shortcut into Select: holding a finger still on a recents card enters Select and picks
 * the word or picture under it, without tapping the Select button first. As on Pixel, the card is
 * sent to Android System Intelligence halfway through the hold, so the answer is usually in by
 * the time the long-press fires. Fed every touch that reaches RecentsView while no Select session
 * is running.
 */
final class LongPress {

    private static final Handler sHandler = new Handler(Looper.getMainLooper());

    // The press being timed: recents, the card's TaskContainer and snapshot view, where the
    // finger went down (screen pixels) and the same point in snapshot-view pixels.
    private static ViewGroup sRecents;
    private static Object sContainer;
    private static View sSnapshot;
    private static float sDownX, sDownY;
    private static PointF sLocal;
    /** After firing, the rest of that gesture is kept from RecentsView. */
    private static boolean sSwallowing;

    private static final Runnable sFire = LongPress::fire;
    private static final Runnable sAsk = LongPress::ask;

    private LongPress() { }

    /** @return true when the event belongs to a fired long-press and must not reach recents. */
    static boolean onTouch(ViewGroup recents, MotionEvent ev) {
        if (sSwallowing && ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            // A new finger: whatever happened to the last gesture, start clean.
            sSwallowing = false;
        }
        if (sSwallowing) {
            int a = ev.getActionMasked();
            SelectSession session = SelectSession.active();
            if (session != null && a != MotionEvent.ACTION_DOWN) session.continueLongPress(ev);
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) sSwallowing = false;
            // While Select runs, the session still needs to see touches on the card.
            return a != MotionEvent.ACTION_DOWN;
        }
        if (SelectSession.active() != null) return false;

        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                cancel();
                if (Hook.sModuleCtx == null || isBusy(recents)) return false;
                Object container = containerAt(recents, ev.getRawX(), ev.getRawY());
                if (container == null) return false;
                sRecents = recents;
                sContainer = container;
                sDownX = ev.getRawX();
                sDownY = ev.getRawY();
                int timeout = ViewConfiguration.getLongPressTimeout();
                sHandler.postDelayed(sAsk, timeout / 2);
                sHandler.postDelayed(sFire, timeout);
                return false;
            case MotionEvent.ACTION_MOVE:
                if (sContainer != null) {
                    float slop = ViewConfiguration.get(recents.getContext()).getScaledTouchSlop();
                    if (Math.hypot(ev.getRawX() - sDownX, ev.getRawY() - sDownY) > slop) cancel();
                }
                return false;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                cancel();
                return false;
        }
        return false;
    }

    /** Forgets any press in progress (hot reload). */
    static void reset() {
        cancel();
        sSwallowing = false;
        sRecents = null;
    }

    /** Stops timing the current press. */
    private static void cancel() {
        sHandler.removeCallbacks(sAsk);
        sHandler.removeCallbacks(sFire);
        sContainer = null;
        sSnapshot = null;
    }

    /** The hold is long enough: take the gesture away from recents and start Select in place. */
    private static void fire() {
        ViewGroup recents = sRecents;
        Object container = sContainer;
        PointF local = sLocal;
        cancel();
        if (recents == null || container == null || local == null) return;

        // Stop recents from treating this finger as a tap or a swipe.
        long now = SystemClock.uptimeMillis();
        MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0, 0, 0);
        recents.dispatchTouchEvent(cancel);
        cancel.recycle();
        sSwallowing = true;

        recents.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        Object overlay = Ref.call(container, "getOverlay");
        Hook.startSelect(recents.getContext(), Hook.sModuleCtx, overlay, local, false);
    }

    /**
     * Halfway through the hold: turn a live card into its snapshot, then ask ASI about the area
     * around the finger (Pixel's timing).
     */
    private static void ask() {
        Object container = sContainer;
        View snap = sSnapshot;
        PointF local = sLocal;
        if (container == null || snap == null || local == null) return;
        try {
            Object overlay = Ref.call(container, "getOverlay");
            if (!(Boolean) Ref.call(overlay, "isRealSnapshot")) return;
            Runnable request = () -> {
                try {
                    Bitmap thumb = (Bitmap) Ref.call(container, "getThumbnail");
                    if (thumb == null) return;
                    Matrix m = SelectSession.thumbMatrix(container, snap, thumb);
                    Asi.request(snap.getContext(), container, thumb.getWidth(), thumb.getHeight(),
                            SelectSession.focusRect(snap.getContext(), m, local), null);
                } catch (Throwable t) {
                    Hook.log("long-press ask: " + t);
                }
            };
            try {
                // A live card shows the app itself; ASI needs it as a still snapshot.
                Ref.call(overlay, "endLiveTileMode", request);
            } catch (Throwable t) {
                request.run();
            }
        } catch (Throwable t) {
            Hook.log("long-press ask: " + t);
        }
    }

    /** No long-press while picking a split-screen partner or while a card is zoomed in. */
    private static boolean isBusy(ViewGroup recents) {
        try {
            if ((Boolean) Ref.call(recents, "isSplitSelectionActive")) return true;
        } catch (Throwable ignored) { }
        try {
            if ((Boolean) Ref.call(recents, "isModal")) return true;
        } catch (Throwable ignored) { }
        return false;
    }

    /** The task container whose snapshot is under the given screen point, if any. */
    private static Object containerAt(ViewGroup recents, float rawX, float rawY) {
        for (int i = 0; i < recents.getChildCount(); i++) {
            View child = recents.getChildAt(i);
            if (!child.isShown() || child.getAlpha() < 1f) continue;
            List<?> containers;
            try {
                containers = (List<?>) Ref.call(child, "getTaskContainers");
            } catch (Throwable notATask) {
                continue;
            }
            for (Object c : containers) {
                View snap;
                try {
                    snap = (View) Ref.call(c, "getSnapshotView");
                } catch (Throwable t) {
                    continue;
                }
                if (snap == null || !snap.isShown() || snap.getWidth() == 0) continue;
                float[] pts = {0, 0, snap.getWidth(), snap.getHeight()};
                SelectSession.mapToScreen(snap, pts);
                if (rawX >= pts[0] && rawX <= pts[2] && rawY >= pts[1] && rawY <= pts[3]) {
                    // Same point in the snapshot's own pixels, where the overlay will sit.
                    float fx = (rawX - pts[0]) / (pts[2] - pts[0]);
                    float fy = (rawY - pts[1]) / (pts[3] - pts[1]);
                    sSnapshot = snap;
                    sLocal = new PointF(fx * snap.getWidth(), fy * snap.getHeight());
                    return c;
                }
            }
        }
        return null;
    }
}
