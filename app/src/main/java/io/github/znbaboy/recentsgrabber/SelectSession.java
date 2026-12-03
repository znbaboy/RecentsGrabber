package io.github.znbaboy.recentsgrabber;

import android.app.SearchManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.Toast;

/**
 * One Select session on a recents card. From the Select button it puts recents into its modal
 * state (the card zooms in, as on Pixel); from a long-press it selects in place. Shows the
 * selection overlay and its floating toolbar over what Android System Intelligence read, and
 * ends when the selection is cleared, recents closes, or the modal state ends.
 */
final class SelectSession implements SelectOverlayView.Listener {

    private static final String TAG = "RecentsGrabber";

    /** The one running session, if any. */
    private static SelectSession sActive;

    static SelectSession active() {
        return sActive;
    }

    private final Context mCtx;           // Launcher context.
    private final Context mModuleCtx;     // Module context, for its strings.
    private final Object mTaskOverlay;    // The card's TaskOverlay.
    private final Object mTaskContainer;  // The card's TaskContainer.
    private final Object mRecentsView;
    private final int mTaskId;
    private final Bitmap mThumb;          // The card's picture.
    private final Matrix mMatrix;         // Card-picture pixels to snapshot-view pixels.
    private final boolean mModal;         // Select button (zoomed in) rather than long-press.
    private final Handler mMain = new Handler(Looper.getMainLooper());

    private SelectOverlayView mOverlay;
    private PopupWindow mToolbar;
    /** Long-press point to select once the reading is in; null after use. */
    private android.graphics.PointF mPress;
    // What is selected: text, an image region or a QR code (at most one at a time).
    private String mSelection;
    private RectF mRegion;
    private String mCode;
    private boolean mEnded;

    // Image actions.
    private static final int IMG_COPY = 0;
    private static final int IMG_SHARE = 1;
    private static final int IMG_SAVE = 2;
    private static final int IMG_SEARCH = 3;

    // Outside-tap tracking, fed from RecentsView.dispatchTouchEvent.
    private float mOutsideDownX, mOutsideDownY;
    private boolean mOutsideDown;

    private SelectSession(Context ctx, Context moduleCtx, Object taskOverlay, Object taskContainer,
            Object recentsView, int taskId, Bitmap thumb, Matrix matrix, boolean modal,
            android.graphics.PointF press) {
        mCtx = ctx;
        mModuleCtx = moduleCtx;
        mTaskOverlay = taskOverlay;
        mTaskContainer = taskContainer;
        mRecentsView = recentsView;
        mTaskId = taskId;
        mThumb = thumb;
        mMatrix = matrix;
        mModal = modal;
        mPress = press;
    }

    /**
     * Starts Select on a card. Call after live-tile mode has ended (the card shows a snapshot).
     *
     * @param press a long-press point in snapshot-view pixels to select once read, or null
     * @param modal zoom the card in (the Select button) or select in place (long-press)
     */
    static void start(Context ctx, Context moduleCtx, Object taskOverlay, Bitmap thumb,
            android.graphics.PointF press, boolean modal) {
        if (sActive != null) sActive.end(true);
        Object taskContainer = Ref.get(taskOverlay, "mTaskContainer");
        Object taskView = Ref.call(taskContainer, "getTaskView");
        Object recentsView = Ref.call(taskView, "getRecentsView");
        ViewGroup snapshot = (ViewGroup) Ref.call(taskContainer, "getSnapshotView");
        if (recentsView == null || snapshot == null) return;

        if (!Asi.available(ctx)) {
            Toast.makeText(ctx.getApplicationContext(), moduleCtx.getString(R.string.asi_missing),
                    Toast.LENGTH_LONG).show();
            return;
        }
        Matrix matrix = thumbMatrix(taskContainer, snapshot, thumb);

        Object task = Ref.call(taskContainer, "getTask");
        int taskId = Ref.getInt(Ref.get(task, "key"), "id");

        SelectSession s = new SelectSession(ctx, moduleCtx, taskOverlay, taskContainer, recentsView,
                taskId, thumb, matrix, modal, press);
        sActive = s;
        // The overlay sits inside the snapshot view, so it moves, scales and clips with the card.
        s.mOverlay = new SelectOverlayView(ctx, matrix, thumb.getWidth(), thumb.getHeight(), s);
        snapshot.addView(s.mOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        s.mOverlay.setShowAll(modal);
        // Recents hidden or launcher left by any route: drop the selection.
        s.mOverlay.setOnHidden(() -> s.end(false));
        if (modal) Ref.call(recentsView, "setModalStateEnabled", taskId, true);
        s.read();
    }

    /** Card-picture pixels to snapshot-view pixels. */
    static Matrix thumbMatrix(Object taskContainer, View snapshot, Bitmap thumb) {
        Matrix matrix = null;
        try {
            Object pos = Ref.call(taskContainer, "getThumbnailPosition");
            if (pos != null) matrix = new Matrix((Matrix) Ref.call(pos, "getMatrix"));
        } catch (Throwable ignored) { }
        if (matrix == null && snapshot.getWidth() > 0) {
            float s = snapshot.getWidth() / (float) thumb.getWidth();
            matrix = new Matrix();
            matrix.setScale(s, s);
        }
        return matrix;
    }

    /**
     * Pixel's long-press request area: a 40dp square around the finger, in card-picture pixels
     * (ASI grows it to cover the text around it).
     */
    static RectF focusRect(Context ctx, Matrix bitmapToView, android.graphics.PointF press) {
        float[] p = {press.x, press.y};
        Matrix inv = new Matrix();
        if (bitmapToView != null && bitmapToView.invert(inv)) inv.mapPoints(p);
        float half = 20 * ctx.getResources().getDisplayMetrics().density;
        return new RectF(p[0] - half, p[1] - half, p[0] + half, p[1] + half);
    }

    boolean isFor(Object taskOverlay) {
        return mTaskOverlay == taskOverlay;
    }

    // ---- Reading ---------------------------------------------------------------------------

    private void read() {
        // A long-press asked halfway through the hold, so the answer is usually in already.
        Asi.Entry ready = Asi.ready(mTaskId, mModal);
        if (ready != null) {
            apply(ready, true);
            return;
        }
        if (mModal) mOverlay.showLoading();
        RectF focus = !mModal && mPress != null ? focusRect(mCtx, mMatrix, mPress) : null;
        Asi.request(mCtx, mTaskContainer, mThumb.getWidth(), mThumb.getHeight(), focus,
                e -> apply(e, false));
    }

    private void apply(Asi.Entry e, boolean instant) {
        if (mEnded) return;
        Bundle r = scaled(e.result, e.width, e.height);
        if (r == null) {
            mOverlay.setResult(null, null, null, null, null, null, null, null, null, instant);
        } else {
            mOverlay.setResult(r.getStringArray(Asi.KEY_TEXTS),
                    r.getFloatArray(Asi.KEY_BOXES),
                    r.getIntArray(Asi.KEY_LINES),
                    r.getIntArray(Asi.KEY_ROWS),
                    r.getFloatArray(Asi.KEY_LINE_BOXES),
                    r.getFloatArray(Asi.KEY_OBJECTS),
                    r.getFloatArray(Asi.KEY_CODES),
                    r.getStringArray(Asi.KEY_CODE_VALUES),
                    r.getIntArray(Asi.KEY_SMART), instant);
        }
        if (mPress != null) {
            // Opened by a long-press on the card: select what was under the finger.
            android.graphics.PointF p = mPress;
            mPress = null;
            if (mOverlay.getWidth() > 0) mOverlay.selectAt(p.x, p.y);
            else mOverlay.post(() -> mOverlay.selectAt(p.x, p.y));
        } else if (!mOverlay.hasText() && !mOverlay.hasCodes()) {
            // Images can still be selected (long-press), so only say so and stay.
            Toast.makeText(mCtx.getApplicationContext(), mModuleCtx.getString(R.string.no_text),
                    Toast.LENGTH_SHORT).show();
        }
    }

    /** The reading's boxes in this card's current picture pixels (it may be a different size). */
    private Bundle scaled(Bundle r, int w, int h) {
        if (r == null || w <= 0 || h <= 0) return r;
        float sx = mThumb.getWidth() / (float) w, sy = mThumb.getHeight() / (float) h;
        if (Math.abs(sx - 1f) < 0.001f && Math.abs(sy - 1f) < 0.001f) return r;
        Bundle out = new Bundle(r);
        for (String key : new String[]{Asi.KEY_BOXES, Asi.KEY_LINE_BOXES,
                Asi.KEY_OBJECTS, Asi.KEY_CODES}) {
            float[] a = r.getFloatArray(key);
            if (a == null) continue;
            float[] b = new float[a.length];
            for (int i = 0; i < a.length; i++) b[i] = a[i] * (i % 2 == 0 ? sx : sy);
            out.putFloatArray(key, b);
        }
        return out;
    }

    // ---- Selection toolbar -----------------------------------------------------------------

    @Override
    public void onSelectionChanged(String text, RectF bounds) {
        mSelection = text;
        if (text == null) {
            if (mRegion == null && mCode == null) dismissToolbar();
            return;
        }
        syncSettings(mCtx);
        mRegion = null;
        mCode = null;
        java.util.List<Object[]> actions = new java.util.ArrayList<>();
        if (on("act_copy")) actions.add(new Object[]{R.string.copy, (Runnable) this::copy});
        if (on("act_select_all")) actions.add(new Object[]{R.string.select_all, (Runnable) () -> mOverlay.selectAll()});
        if (on("act_share")) actions.add(new Object[]{R.string.share, (Runnable) this::share});
        if (on("act_search")) actions.add(new Object[]{R.string.search, (Runnable) this::search});
        if (on("act_translate") && translateIntent(text) != null) {
            actions.add(new Object[]{R.string.translate, (Runnable) this::translate});
        }
        if (actions.isEmpty()) return;
        showToolbar(bounds, actions);
    }

    @Override
    public void onCleared() {
        // Long-press (in place): once nothing is selected the card goes back to normal at once,
        // so taps and swipes reach recents again.
        if (!mModal) mMain.post(() -> end(false));
        else dismissToolbar();
    }

    @Override
    public void onEmptyTap() {
        // In place (long-press), tapping off the selection simply leaves Select, as on Pixel.
        if (!mModal) end(false);
    }

    @Override
    public void onImageSelectionChanged(RectF region) {
        mRegion = region;
        if (region == null) {
            dismissToolbar();
            return;
        }
        syncSettings(mCtx);
        mSelection = null;
        mCode = null;
        java.util.List<Object[]> actions = new java.util.ArrayList<>();
        if (on("act_copy")) actions.add(new Object[]{R.string.copy, (Runnable) () -> imageAction(IMG_COPY)});
        if (on("act_share")) actions.add(new Object[]{R.string.share, (Runnable) () -> imageAction(IMG_SHARE)});
        actions.add(new Object[]{R.string.save, (Runnable) () -> imageAction(IMG_SAVE)});
        if (on("act_search")) actions.add(new Object[]{R.string.search, (Runnable) () -> imageAction(IMG_SEARCH)});
        showToolbar(region, actions);
    }

    @Override
    public void onCodeSelected(String value, RectF bounds) {
        syncSettings(mCtx);
        mSelection = null;
        mRegion = null;
        mCode = value;
        java.util.List<Object[]> actions = new java.util.ArrayList<>();
        Intent open = codeIntent(value);
        if (open != null) actions.add(new Object[]{R.string.open, (Runnable) () -> startAndExit(open)});
        if (on("act_copy")) actions.add(new Object[]{R.string.copy, (Runnable) () -> copyText(value)});
        if (on("act_share")) actions.add(new Object[]{R.string.share, (Runnable) () -> shareText(value)});
        if (actions.isEmpty()) return;
        showToolbar(bounds, actions);
    }

    private Intent codeIntent(String value) {
        Uri uri = Uri.parse(value.trim());
        if (uri.getScheme() == null) return null;
        Intent i = new Intent(Intent.ACTION_VIEW, uri);
        return i.resolveActivity(mCtx.getPackageManager()) != null ? i : null;
    }

    private void showToolbar(RectF boundsInView, java.util.List<Object[]> actions) {
        dismissToolbar();
        if (mOverlay.getWindowToken() == null) return;

        float dp = mCtx.getResources().getDisplayMetrics().density;
        boolean night = (mCtx.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        int bg = mCtx.getColor(night ? android.R.color.system_neutral1_800
                : android.R.color.system_neutral1_10);
        int fg = mCtx.getColor(night ? android.R.color.system_neutral1_50
                : android.R.color.system_neutral1_900);

        LinearLayout bar = new LinearLayout(mCtx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(bg);
        shape.setCornerRadius(24 * dp);
        bar.setBackground(shape);
        bar.setElevation(6 * dp);
        bar.setPadding(Math.round(6 * dp), 0, Math.round(6 * dp), 0);
        for (Object[] a : actions) addAction(bar, (Integer) a[0], fg, dp, (Runnable) a[1]);

        bar.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int w = bar.getMeasuredWidth(), h = bar.getMeasuredHeight();

        float[] pts = {boundsInView.left, boundsInView.top, boundsInView.right, boundsInView.bottom};
        mapToScreen(mOverlay, pts);
        int screenW = mCtx.getResources().getDisplayMetrics().widthPixels;
        int screenH = mCtx.getResources().getDisplayMetrics().heightPixels;
        int margin = Math.round(12 * dp);
        int x = Math.round((pts[0] + pts[2]) / 2f - w / 2f);
        x = Math.max(margin, Math.min(x, screenW - w - margin));
        // Above the selection, else below it, else inside its top edge.
        int y = Math.round(pts[1] - h - margin);
        if (y < margin * 4) y = Math.round(pts[3] + 28 * dp);
        if (y + h > screenH - margin * 4) y = Math.round(pts[1] + margin);

        mToolbar = new PopupWindow(bar, w, h, false);
        mToolbar.setElevation(6 * dp);
        mToolbar.setClippingEnabled(true);
        mToolbar.showAtLocation(mOverlay, Gravity.NO_GRAVITY, x, y);
    }

    private void addAction(LinearLayout bar, int label, int color, float dp, Runnable action) {
        TextView tv = new TextView(mCtx);
        tv.setText(mModuleCtx.getString(label));
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tv.setTypeface(android.graphics.Typeface.create("sans-serif-medium",
                android.graphics.Typeface.NORMAL));
        tv.setGravity(Gravity.CENTER);
        int ph = Math.round(12 * dp);
        tv.setPadding(ph, 0, ph, 0);
        tv.setMinHeight(Math.round(48 * dp));
        TypedValue ripple = new TypedValue();
        mCtx.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless,
                ripple, true);
        if (ripple.resourceId != 0) tv.setBackgroundResource(ripple.resourceId);
        tv.setOnClickListener(v -> action.run());
        bar.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Math.round(48 * dp)));
    }

    private void dismissToolbar() {
        if (mToolbar != null) mToolbar.dismiss();
        mToolbar = null;
    }

    private void copy() {
        if (mSelection != null) copyText(mSelection);
    }

    private void copyText(String text) {
        ClipboardManager cm = mCtx.getSystemService(ClipboardManager.class);
        cm.setPrimaryClip(ClipData.newPlainText("text", text));
        mOverlay.clearSelection();
        dismissToolbar();
        if (!mModal) end(false);
    }

    private void share() {
        if (mSelection != null) shareText(mSelection);
    }

    private void shareText(String text) {
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text);
        startAndExit(Intent.createChooser(send, null));
    }

    /** Crops the selected region from the snapshot, then copies, shares, saves or searches it. */
    private void imageAction(int action) {
        if (mRegion == null) return;
        Matrix toBitmap = new Matrix();
        Matrix m = mOverlay.bitmapToView();
        if (m != null) m.invert(toBitmap);
        RectF r = new RectF(mRegion);
        toBitmap.mapRect(r);
        Context app = mCtx.getApplicationContext();
        dismissToolbar();
        new Thread(() -> {
            Uri uri = null;
            Bitmap crop = null;
            try {
                Bitmap soft = mThumb.getConfig() == Bitmap.Config.HARDWARE
                        ? mThumb.copy(Bitmap.Config.ARGB_8888, false) : mThumb;
                int left = Math.max(0, Math.round(r.left));
                int top = Math.max(0, Math.round(r.top));
                int right = Math.min(soft.getWidth(), Math.round(r.right));
                int bottom = Math.min(soft.getHeight(), Math.round(r.bottom));
                if (right - left > 1 && bottom - top > 1) {
                    crop = Bitmap.createBitmap(soft, left, top, right - left, bottom - top);
                    if (action == IMG_SAVE) {
                        uri = Hook.saveToGallery(app, crop);
                    } else {
                        uri = Hook.persistTo(app, crop, action == IMG_COPY ? "select_clip" : "select_img");
                    }
                }
            } catch (Throwable t) {
                Hook.log("image action failed: " + t);
            }
            Uri out = uri;
            mMain.post(() -> {
                if (out == null) {
                    Toast.makeText(app, mModuleCtx.getString(R.string.grab_failed), Toast.LENGTH_SHORT).show();
                    return;
                }
                switch (action) {
                    case IMG_COPY: {
                        ClipboardManager cm = mCtx.getSystemService(ClipboardManager.class);
                        cm.setPrimaryClip(ClipData.newUri(mCtx.getContentResolver(), "image", out));
                        mOverlay.clearSelection();
                        if (!mModal) end(false);
                        break;
                    }
                    case IMG_SAVE:
                        Toast.makeText(app, mModuleCtx.getString(R.string.saved), Toast.LENGTH_SHORT).show();
                        mOverlay.clearSelection();
                        if (!mModal) end(false);
                        break;
                    case IMG_SHARE:
                        startAndExit(Intent.createChooser(imageSend(out), null));
                        break;
                    case IMG_SEARCH:
                        searchImage(out);
                        break;
                }
            });
        }, TAG).start();
    }

    private static Intent imageSend(Uri uri) {
        Intent send = new Intent(Intent.ACTION_SEND).setType("image/png")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newRawUri(null, uri));
        return send;
    }

    /** Google Lens when it's there (as on Pixel), else any app that takes an image. */
    private void searchImage(Uri uri) {
        Intent lens = imageSend(uri).setClassName("com.google.android.googlequicksearchbox",
                "com.google.android.apps.search.lens.LensShareEntryPointActivity");
        if (lens.resolveActivity(mCtx.getPackageManager()) != null) startAndExit(lens);
        else startAndExit(Intent.createChooser(imageSend(uri), null));
    }

    private void search() {
        if (mSelection == null) return;
        Intent web = new Intent(Intent.ACTION_WEB_SEARCH)
                .putExtra(SearchManager.QUERY, mSelection);
        if (web.resolveActivity(mCtx.getPackageManager()) == null) {
            web = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://duckduckgo.com/?q=" + Uri.encode(mSelection)));
        }
        startAndExit(web);
    }

    private void translate() {
        Intent i = mSelection != null ? translateIntent(mSelection) : null;
        if (i != null) startAndExit(i);
    }

    /** Google Translate's text popup, as Pixel's Translate opens; null without the app. */
    private Intent translateIntent(String text) {
        Intent i = new Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
                .setPackage("com.google.android.apps.translate")
                .putExtra(Intent.EXTRA_PROCESS_TEXT, text)
                .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true);
        return i.resolveActivity(mCtx.getPackageManager()) != null ? i : null;
    }

    // ---- Settings (from the module app, via its provider) ---------------------------------

    private static volatile Bundle sSettings;

    /** Whether a setting is on; everything defaults to on until the app says otherwise. */
    static boolean on(String key) {
        Bundle b = sSettings;
        return b == null || b.getBoolean(key, true);
    }

    /** Reads the app's settings now (main thread, quick IPC); keeps the last ones on failure. */
    static void syncSettings(Context ctx) {
        try {
            Bundle b = ctx.getApplicationContext().getContentResolver()
                    .call(SettingsProvider.URI, SettingsProvider.METHOD_SETTINGS, null, null);
            if (b != null) sSettings = b;
        } catch (Throwable t) {
            Hook.log("settings: " + t);
        }
    }

    private static volatile long sSettingsAt;

    /** Re-reads the app's settings, at most every couple of seconds. */
    static void refreshSettings(Context ctx) {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - sSettingsAt < 2000) return;
        sSettingsAt = now;
        Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                Bundle b = app.getContentResolver().call(
                        SettingsProvider.URI, SettingsProvider.METHOD_SETTINGS, null, null);
                if (b != null) sSettings = b;
            } catch (Throwable ignored) { }
        }, TAG + "-settings").start();
    }

    /** Opens another app for an action, then leaves Select (and recents goes with it). */
    private void startAndExit(Intent intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            mCtx.startActivity(intent);
        } catch (Throwable t) {
            Hook.log("action failed: " + t);
        }
        end(true);
    }

    // ---- Outside taps & lifecycle ----------------------------------------------------------

    /**
     * Called for every touch reaching RecentsView while this session runs. Touches on the card go
     * to the overlay; any other touch is swallowed (no paging, no launching the faded neighbours),
     * and a tap outside the card leaves Select, as on Pixel.
     *
     * @return true when the event was consumed here.
     */
    boolean onRecentsTouch(MotionEvent ev) {
        if (mOverlay == null || !mOverlay.isAttachedToWindow() || !mOverlay.isShown()) {
            // A layer that's gone or hidden must never hold recents hostage.
            end(false);
            return false;
        }
        float[] pts = {0, 0, mOverlay.getWidth(), mOverlay.getHeight()};
        mapToScreen(mOverlay, pts);
        boolean inside = ev.getRawX() >= pts[0] && ev.getRawX() <= pts[2]
                && ev.getRawY() >= pts[1] && ev.getRawY() <= pts[3];
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!mModal && !inside) {
                    // In place: touching anywhere else drops the selection and works as usual.
                    end(false);
                    return false;
                }
                mOutsideDown = !inside;
                mOutsideDownX = ev.getRawX();
                mOutsideDownY = ev.getRawY();
                return mOutsideDown;
            case MotionEvent.ACTION_UP:
                if (mOutsideDown) {
                    mOutsideDown = false;
                    float slop = 24 * mCtx.getResources().getDisplayMetrics().density;
                    if (Math.hypot(ev.getRawX() - mOutsideDownX, ev.getRawY() - mOutsideDownY) < slop) {
                        if (!mModal) {
                            end(false);
                        } else if (mSelection != null || mRegion != null || mCode != null) {
                            mOverlay.clearSelection();
                            mCode = null;
                            dismissToolbar();
                        } else {
                            end(true);
                        }
                    }
                    return true;
                }
                return false;
            default:
                return mOutsideDown;
        }
    }

    /** Continues the long-press gesture on the overlay (screen coordinates in). */
    void continueLongPress(MotionEvent ev) {
        if (mOverlay == null || mOverlay.getWidth() == 0) return;
        float[] pts = {0, 0, mOverlay.getWidth(), mOverlay.getHeight()};
        mapToScreen(mOverlay, pts);
        float x = (ev.getRawX() - pts[0]) / (pts[2] - pts[0]) * mOverlay.getWidth();
        float y = (ev.getRawY() - pts[1]) / (pts[3] - pts[1]) * mOverlay.getHeight();
        int a = ev.getActionMasked();
        if (a == MotionEvent.ACTION_MOVE) mOverlay.extendTo(x, y, false);
        else if (a == MotionEvent.ACTION_UP) mOverlay.extendTo(x, y, true);
    }

    /** Ends the session; exitModal also returns recents to its normal state. */
    void end(boolean exitModal) {
        if (mEnded) return;
        mEnded = true;
        if (sActive == this) sActive = null;
        dismissToolbar();
        if (mOverlay != null) {
            ViewParent p = mOverlay.getParent();
            if (p instanceof ViewGroup) ((ViewGroup) p).removeView(mOverlay);
        }
        if (exitModal && mModal) exitModal();
    }

    private void exitModal() {
        try {
            Ref.call(mRecentsView, "setModalStateEnabled", -1, true);
        } catch (Throwable t) {
            Hook.log("exit modal failed: " + t);
        }
        if (!mEnded) end(false);
    }

    /** Maps view-local points to screen pixels, through every ancestor's scale/translation. */
    static void mapToScreen(View view, float[] pts) {
        View v = view;
        while (true) {
            if (!v.getMatrix().isIdentity()) v.getMatrix().mapPoints(pts);
            for (int i = 0; i < pts.length; i += 2) {
                pts[i] += v.getLeft();
                pts[i + 1] += v.getTop();
            }
            ViewParent p = v.getParent();
            if (!(p instanceof View)) break;
            View pv = (View) p;
            for (int i = 0; i < pts.length; i += 2) {
                pts[i] -= pv.getScrollX();
                pts[i + 1] -= pv.getScrollY();
            }
            v = pv;
        }
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        for (int i = 0; i < pts.length; i += 2) {
            pts[i] += loc[0] - v.getLeft();
            pts[i + 1] += loc[1] - v.getTop();
        }
    }
}
