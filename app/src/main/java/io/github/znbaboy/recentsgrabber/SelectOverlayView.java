package io.github.znbaboy.recentsgrabber;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.LinearInterpolator;
import android.view.animation.PathInterpolator;

/**
 * Transparent layer over a recents snapshot, in the style of Pixel Launcher's Select: a shimmer
 * while the card is read (Select button only), then the image dims around the words. Selecting
 * always starts with a long-press: a word (drag on to extend, then the handles), a picture or a
 * square region with draggable crop corners, or a QR code. Taps only clear.
 * Lives inside the snapshot view, so it scales and clips with the card.
 */
@SuppressLint("ViewConstructor")
public class SelectOverlayView extends View {

    public interface Listener {
        /** Text selection and its bounds (view coordinates); nulls when cleared or dragging. */
        void onSelectionChanged(String text, RectF bounds);

        /** Image region in view coordinates; null when cleared or while it's being adjusted. */
        void onImageSelectionChanged(RectF region);

        void onCodeSelected(String value, RectF bounds);

        /** A tap that hit nothing while nothing was selected. */
        void onEmptyTap();

        /** The selection was cleared (tap off it, Copy, ...); nothing is selected now. */
        void onCleared();
    }

    private static final int MODE_NONE = 0;
    private static final int MODE_PENDING = 1;
    private static final int MODE_DRAG = 2;
    private static final int MODE_HANDLE_START = 3;
    private static final int MODE_HANDLE_END = 4;
    private static final int MODE_IMG_CORNER = 5;
    private static final int MODE_IMG_MOVE = 6;
    private static final int MODE_CONSUMED = 7;

    private static final PathInterpolator EMPHASIZED =
            new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);

    private final float mDp;
    private final Matrix mBitmapToView;
    private final RectF mImageBounds = new RectF();
    private final Listener mListener;
    private final Handler mHandler = new Handler(Looper.getMainLooper());

    private String[] mTexts = new String[0];
    private int[] mLines = new int[0];
    /** Paragraphs: wrapped lines of one paragraph copy as one line. */
    private int[] mRows = new int[0];
    private RectF[] mBoxes = new RectF[0];
    private RectF[] mObjects = new RectF[0];
    private RectF[] mCodes = new RectF[0];
    private String[] mCodeValues = new String[0];
    /** ASI's smart selections (an address, a phone number...): word index pairs, inclusive. */
    private int[] mSmart = new int[0];
    private boolean mLoading = true;
    /** Select button: dim the card and light up all text. Long-press: only the selection. */
    private boolean mShowAll = true;

    private int mSelStart = -1;
    private int mSelEnd = -1;
    private int mAnchor = -1;
    private RectF mImg;
    private int mCorner;

    private int mMode = MODE_NONE;
    private float mDownX, mDownY, mLastX, mLastY;
    private final float mTouchSlop;

    private float mShimmer;
    private float mReveal;
    private ValueAnimator mShimmerAnim;

    private final Paint mScrim = new Paint();
    private final Paint mClear = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mWordFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mSelFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mHandle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mCodeStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mCropStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mCropCorner = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mShimmerPaint = new Paint();
    private final Matrix mShimmerMatrix = new Matrix();
    private LinearGradient mShimmerShader;
    private float mShimmerBand;
    private final RectF mTmp = new RectF();

    private final Runnable mLongPress = this::onLongPress;

    public SelectOverlayView(Context context, Matrix bitmapToView, int bitmapW, int bitmapH,
            Listener listener) {
        super(context);
        mDp = context.getResources().getDisplayMetrics().density;
        mBitmapToView = bitmapToView;
        mListener = listener;
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        mImageBounds.set(0, 0, bitmapW, bitmapH);
        if (mBitmapToView != null) mBitmapToView.mapRect(mImageBounds);

        boolean night = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        int accent = context.getColor(night
                ? android.R.color.system_accent1_200 : android.R.color.system_accent1_500);

        mClear.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        mWordFill.setColor(Color.WHITE);
        mSelFill.setColor(accent);
        mHandle.setColor(accent);
        mCodeStroke.setColor(accent);
        mCodeStroke.setStyle(Paint.Style.STROKE);
        mCodeStroke.setStrokeWidth(2.5f * mDp);
        mCropStroke.setColor(Color.WHITE);
        mCropStroke.setStyle(Paint.Style.STROKE);
        mCropStroke.setStrokeWidth(1.5f * mDp);
        mCropCorner.setColor(Color.WHITE);
        mCropCorner.setStyle(Paint.Style.STROKE);
        mCropCorner.setStrokeWidth(4 * mDp);
        mCropCorner.setStrokeCap(Paint.Cap.ROUND);

        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    /** Shimmer until the card is read (only when it wasn't read ahead of time). */
    public void showLoading() {
        if (mLoading && mShimmerAnim == null) startShimmer();
    }

    // ---- Results ---------------------------------------------------------------------------

    public void setResult(String[] texts, float[] boxes, int[] lines, int[] rows, float[] lineBoxes,
            float[] objects,
            float[] codes, String[] codeValues, int[] smart, boolean instant) {
        mSmart = smart != null ? smart : new int[0];
        mTexts = texts != null ? texts : new String[0];
        mLines = lines != null ? lines : new int[0];
        mRows = rows != null && rows.length == mLines.length ? rows : mLines;
        mBoxes = mapBoxes(boxes, 0);
        // Each word spans its whole line's height, like a text selection; a little air around it.
        RectF[] lineRects = mapBoxes(lineBoxes, 0);
        float padX = 3 * mDp, padY = 2 * mDp;
        for (int i = 0; i < mBoxes.length; i++) {
            RectF b = mBoxes[i];
            int line = i < mLines.length ? mLines[i] : -1;
            if (line >= 0 && line < lineRects.length) {
                b.top = Math.min(b.top, lineRects[line].top);
                b.bottom = Math.max(b.bottom, lineRects[line].bottom);
            }
            b.inset(-padX, -padY);
        }
        mObjects = mapBoxes(objects, 0);
        mCodes = mapBoxes(codes, 3 * mDp);
        mCodeValues = codeValues != null ? codeValues : new String[0];
        mLoading = false;
        stopShimmer();
        if (instant) {
            mReveal = 1f;
            invalidate();
            return;
        }
        ValueAnimator reveal = ValueAnimator.ofFloat(0f, 1f).setDuration(200);
        reveal.setInterpolator(EMPHASIZED);
        reveal.addUpdateListener(a -> {
            mReveal = (float) a.getAnimatedValue();
            invalidate();
        });
        reveal.start();
    }

    private RectF[] mapBoxes(float[] boxes, float pad) {
        if (boxes == null) return new RectF[0];
        RectF[] out = new RectF[boxes.length / 4];
        for (int i = 0; i < out.length; i++) {
            RectF r = new RectF(boxes[i * 4], boxes[i * 4 + 1], boxes[i * 4 + 2], boxes[i * 4 + 3]);
            if (mBitmapToView != null) mBitmapToView.mapRect(r);
            r.inset(-pad, -pad);
            out[i] = r;
        }
        return out;
    }

    public void setShowAll(boolean showAll) {
        mShowAll = showAll;
        invalidate();
    }

    public Matrix bitmapToView() {
        return mBitmapToView;
    }

    public boolean hasText() {
        return mTexts.length > 0;
    }

    public boolean hasCodes() {
        return mCodes.length > 0;
    }

    public void selectAll() {
        if (!hasText()) return;
        mImg = null;
        setSelection(0, mTexts.length - 1, false);
    }

    /** Clears both the text and the image selection. */
    public void clearSelection() {
        boolean hadText = mSelStart != -1, hadImg = mImg != null;
        mSelStart = mSelEnd = -1;
        mImg = null;
        invalidate();
        if (hadText) mListener.onSelectionChanged(null, null);
        if (hadImg) mListener.onImageSelectionChanged(null);
        mListener.onCleared();
    }

    // ---- Shimmer while reading -------------------------------------------------------------

    private void startShimmer() {
        mShimmerAnim = ValueAnimator.ofFloat(0f, 1f).setDuration(1100);
        mShimmerAnim.setRepeatCount(ValueAnimator.INFINITE);
        mShimmerAnim.setInterpolator(new LinearInterpolator());
        mShimmerAnim.addUpdateListener(a -> {
            mShimmer = (float) a.getAnimatedValue();
            invalidate();
        });
        mShimmerAnim.start();
    }

    private void stopShimmer() {
        if (mShimmerAnim != null) mShimmerAnim.cancel();
        mShimmerAnim = null;
    }

    private Runnable mOnHidden;

    /** Called once when this layer stops being visible (recents hidden, launcher left). */
    public void setOnHidden(Runnable onHidden) {
        mOnHidden = onHidden;
    }

    private void hidden() {
        Runnable r = mOnHidden;
        mOnHidden = null;
        if (r != null) post(r);
    }

    @Override
    public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        if (!isVisible) hidden();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE) hidden();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        stopShimmer();
        mHandler.removeCallbacks(mLongPress);
    }

    // ---- Drawing ---------------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (mLoading) {
            if (mShimmerAnim == null) return;
            float band = Math.max(w, h) * 0.6f;
            float x = -band + (w + 2 * band) * mShimmer;
            if (mShimmerShader == null || mShimmerBand != band) {
                // One gradient per size, slid across with its matrix while it animates.
                mShimmerBand = band;
                mShimmerShader = new LinearGradient(-band, 0, 0, h * 0.35f,
                        new int[]{0x00FFFFFF, 0x38FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP);
                mShimmerPaint.setShader(mShimmerShader);
            }
            mShimmerMatrix.setTranslate(x, 0);
            mShimmerShader.setLocalMatrix(mShimmerMatrix);
            canvas.drawRect(0, 0, w, h, mShimmerPaint);
            return;
        }
        float radius = 4 * mDp;

        if (mImg != null) {
            drawImageSelection(canvas, w, h);
            return;
        }

        if (mShowAll) drawAllText(canvas, w, h, radius);

        if (mSelStart == -1) return;
        // One rounded run per line of the selection.
        mSelFill.setAlpha(102);
        int i = mSelStart;
        while (i <= mSelEnd) {
            int line = mLines[i];
            mTmp.set(mBoxes[i]);
            int j = i + 1;
            while (j <= mSelEnd && mLines[j] == line) {
                mTmp.union(mBoxes[j]);
                j++;
            }
            canvas.drawRoundRect(mTmp, radius, radius, mSelFill);
            i = j;
        }
        drawHandle(canvas, mBoxes[mSelStart].left, mBoxes[mSelStart].bottom, true);
        drawHandle(canvas, mBoxes[mSelEnd].right, mBoxes[mSelEnd].bottom, false);
    }

    /** The Select-button look: the card dims around the words, QR codes get outlined. */
    private void drawAllText(Canvas canvas, int w, int h, float radius) {
        int save = canvas.saveLayer(0, 0, w, h, null);
        mScrim.setColor(Color.argb(Math.round(110 * mReveal), 0, 0, 0));
        canvas.drawRect(0, 0, w, h, mScrim);
        for (RectF r : mBoxes) canvas.drawRoundRect(r, radius, radius, mClear);
        for (RectF r : mCodes) canvas.drawRoundRect(r, radius, radius, mClear);
        canvas.restoreToCount(save);

        mWordFill.setAlpha(Math.round(36 * mReveal));
        for (RectF r : mBoxes) canvas.drawRoundRect(r, radius, radius, mWordFill);
        mCodeStroke.setAlpha(Math.round(255 * mReveal));
        for (RectF r : mCodes) canvas.drawRoundRect(r, 8 * mDp, 8 * mDp, mCodeStroke);

    }

    /** Darkens everything outside the region and draws Pixel-style crop corners. */
    private void drawImageSelection(Canvas canvas, int w, int h) {
        float r = 12 * mDp;
        int save = canvas.saveLayer(0, 0, w, h, null);
        mScrim.setColor(Color.argb(150, 0, 0, 0));
        canvas.drawRect(0, 0, w, h, mScrim);
        canvas.drawRoundRect(mImg, r, r, mClear);
        canvas.restoreToCount(save);
        canvas.drawRoundRect(mImg, r, r, mCropStroke);

        float len = Math.min(22 * mDp, Math.min(mImg.width(), mImg.height()) / 3f);
        float o = 2 * mDp;
        float l = mImg.left - o, t = mImg.top - o, rr = mImg.right + o, b = mImg.bottom + o;
        // Each corner: an L with a rounded elbow.
        drawCorner(canvas, l, t, len, 1, 1, r);
        drawCorner(canvas, rr, t, len, -1, 1, r);
        drawCorner(canvas, l, b, len, 1, -1, r);
        drawCorner(canvas, rr, b, len, -1, -1, r);
    }

    private void drawCorner(Canvas c, float x, float y, float len, int dx, int dy, float r) {
        android.graphics.Path p = new android.graphics.Path();
        p.moveTo(x, y + dy * (len + r));
        p.lineTo(x, y + dy * r);
        p.quadTo(x, y, x + dx * r, y);
        p.lineTo(x + dx * (len + r), y);
        c.drawPath(p, mCropCorner);
    }

    /** Material text-selection teardrop, pointing into the selection. */
    private void drawHandle(Canvas c, float x, float y, boolean start) {
        float r = 9 * mDp;
        float cx = start ? x - r : x + r;
        float cy = y + r;
        c.drawCircle(cx, cy, r, mHandle);
        if (start) c.drawRect(cx, y, x, cy, mHandle);
        else c.drawRect(x, y, cx, cy, mHandle);
    }

    // ---- Touch -----------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        float x = ev.getX(), y = ev.getY();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // Keep the recents pager from turning this into a scroll.
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                mDownX = mLastX = x;
                mDownY = mLastY = y;
                mMode = MODE_PENDING;
                if (mLoading) return true;
                if (mImg != null) {
                    int corner = cornerAt(x, y);
                    if (corner != -1) {
                        mCorner = corner;
                        mMode = MODE_IMG_CORNER;
                    } else if (mImg.contains(x, y)) {
                        mMode = MODE_IMG_MOVE;
                    }
                } else if (mSelStart != -1) {
                    if (nearHandle(x, y, true)) mMode = MODE_HANDLE_START;
                    else if (nearHandle(x, y, false)) mMode = MODE_HANDLE_END;
                }
                if (mMode == MODE_PENDING) {
                    mHandler.postDelayed(mLongPress, ViewConfiguration.getLongPressTimeout());
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (mLoading) return true;
                float mdx = x - mLastX, mdy = y - mLastY;
                mLastX = x;
                mLastY = y;
                if (mMode == MODE_PENDING
                        && Math.hypot(x - mDownX, y - mDownY) > mTouchSlop) {
                    // Selecting always starts with a long-press; a plain drag selects nothing.
                    mHandler.removeCallbacks(mLongPress);
                    mMode = MODE_CONSUMED;
                }
                switch (mMode) {
                    case MODE_DRAG: {
                        int w = nearestWord(x, y);
                        setSelection(Math.min(mAnchor, w), Math.max(mAnchor, w), true);
                        break;
                    }
                    case MODE_HANDLE_START: {
                        int w = nearestWord(x, y - 12 * mDp);
                        setSelection(Math.min(w, mSelEnd), Math.max(w, mSelEnd), true);
                        if (w > mSelEnd) mMode = MODE_HANDLE_END;
                        break;
                    }
                    case MODE_HANDLE_END: {
                        int w = nearestWord(x, y - 12 * mDp);
                        setSelection(Math.min(w, mSelStart), Math.max(w, mSelStart), true);
                        if (w < mSelStart) mMode = MODE_HANDLE_START;
                        break;
                    }
                    case MODE_IMG_CORNER:
                        resizeImage(x, y);
                        break;
                    case MODE_IMG_MOVE:
                        moveImage(mdx, mdy);
                        break;
                }
                return true;

            case MotionEvent.ACTION_UP:
                mHandler.removeCallbacks(mLongPress);
                if (mLoading) return true;
                if (mMode == MODE_PENDING) {
                    onTap(x, y);
                } else if (mMode == MODE_IMG_CORNER || mMode == MODE_IMG_MOVE) {
                    mListener.onImageSelectionChanged(new RectF(mImg));
                } else if (mSelStart != -1 && mMode != MODE_CONSUMED) {
                    notifySelection();
                }
                mMode = MODE_NONE;
                return true;

            case MotionEvent.ACTION_CANCEL:
                mHandler.removeCallbacks(mLongPress);
                mMode = MODE_NONE;
                return true;
        }
        return true;
    }

    /** Taps never select (that takes a long-press); they clear, or leave when nothing is selected. */
    private void onTap(float x, float y) {
        boolean hadSelection = mSelStart != -1 || mImg != null;
        clearSelection();
        if (!hadSelection) mListener.onEmptyTap();
    }

    private void onLongPress() {
        if (mMode != MODE_PENDING) return;
        mMode = MODE_CONSUMED;
        selectAt(mDownX, mDownY);
        // Same finger keeps dragging: extend from the long-pressed word.
        if (mSelStart != -1 && mAnchor != -1) mMode = MODE_DRAG;
    }

    /** Long-press behaviour: the word under (x, y), else the picture there, else a square. */
    public void selectAt(float mDownX, float mDownY) {
        if (mLoading) return;
        int w = wordAt(mDownX, mDownY);
        if (w != -1) {
            clearImage();
            mAnchor = w;
            // Like Pixel: a long-press on part of an address, a phone number... takes all of it.
            int start = w, end = w;
            for (int i = 0; i + 1 < mSmart.length; i += 2) {
                if (mSmart[i] <= w && w <= mSmart[i + 1]
                        && mSmart[i + 1] - mSmart[i] > end - start) {
                    start = mSmart[i];
                    end = mSmart[i + 1];
                }
            }
            setSelection(start, end, true);
            return;
        }
        int code = indexAt(mCodes, mDownX, mDownY, 4 * mDp);
        if (code != -1) {
            clearSelectionQuiet();
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            mListener.onCodeSelected(mCodeValues[code], new RectF(mCodes[code]));
            return;
        }
        // Off the text: the picture under the finger, or a square around it.
        RectF obj = smallestContaining(mObjects, mDownX, mDownY);
        if (obj == null) {
            float side = Math.min(getWidth(), getHeight()) * 0.45f;
            obj = new RectF(mDownX - side / 2, mDownY - side / 2,
                    mDownX + side / 2, mDownY + side / 2);
        }
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        selectImage(obj);
    }

    /** The finger that long-pressed keeps going: drag extends the word selection, as on Pixel. */
    public void extendTo(float x, float y, boolean up) {
        if (mLoading || mImg != null || mSelStart == -1 || mAnchor == -1) return;
        if (up) {
            mMode = MODE_NONE;
            notifySelection();
            return;
        }
        mMode = MODE_DRAG;
        int w = nearestWord(x, y);
        setSelection(Math.min(mAnchor, w), Math.max(mAnchor, w), true);
    }

    private void selectImage(RectF region) {
        clearSelectionQuiet();
        mImg = new RectF(region);
        clampImage();
        performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
        invalidate();
        mListener.onImageSelectionChanged(new RectF(mImg));
    }

    private void clearImage() {
        if (mImg == null) return;
        mImg = null;
        mListener.onImageSelectionChanged(null);
    }

    private void clearSelectionQuiet() {
        if (mSelStart != -1) {
            mSelStart = mSelEnd = -1;
            mListener.onSelectionChanged(null, null);
        }
        clearImage();
    }

    private RectF visibleImage() {
        RectF r = new RectF(mImageBounds);
        if (!r.intersect(0, 0, getWidth(), getHeight())) r.set(0, 0, getWidth(), getHeight());
        return r;
    }

    private void clampImage() {
        RectF b = visibleImage();
        float min = 48 * mDp;
        if (mImg.width() > b.width()) { mImg.left = b.left; mImg.right = b.right; }
        if (mImg.height() > b.height()) { mImg.top = b.top; mImg.bottom = b.bottom; }
        if (mImg.left < b.left) mImg.offset(b.left - mImg.left, 0);
        if (mImg.right > b.right) mImg.offset(b.right - mImg.right, 0);
        if (mImg.top < b.top) mImg.offset(0, b.top - mImg.top);
        if (mImg.bottom > b.bottom) mImg.offset(0, b.bottom - mImg.bottom);
        if (mImg.width() < min) mImg.right = Math.min(b.right, mImg.left + min);
        if (mImg.height() < min) mImg.bottom = Math.min(b.bottom, mImg.top + min);
    }

    /** Corners: 0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right. */
    private int cornerAt(float x, float y) {
        float reach = 28 * mDp;
        float[][] c = {{mImg.left, mImg.top}, {mImg.right, mImg.top},
                {mImg.left, mImg.bottom}, {mImg.right, mImg.bottom}};
        for (int i = 0; i < 4; i++) {
            if (Math.hypot(x - c[i][0], y - c[i][1]) < reach) return i;
        }
        return -1;
    }

    private void resizeImage(float x, float y) {
        RectF b = visibleImage();
        float min = 48 * mDp;
        x = Math.max(b.left, Math.min(b.right, x));
        y = Math.max(b.top, Math.min(b.bottom, y));
        if (mCorner == 0 || mCorner == 2) mImg.left = Math.min(x, mImg.right - min);
        else mImg.right = Math.max(x, mImg.left + min);
        if (mCorner == 0 || mCorner == 1) mImg.top = Math.min(y, mImg.bottom - min);
        else mImg.bottom = Math.max(y, mImg.top + min);
        mListener.onImageSelectionChanged(null);
        invalidate();
    }

    private void moveImage(float dx, float dy) {
        mImg.offset(dx, dy);
        clampImage();
        mListener.onImageSelectionChanged(null);
        invalidate();
    }

    private static RectF smallestContaining(RectF[] rects, float x, float y) {
        RectF best = null;
        for (RectF r : rects) {
            if (r.contains(x, y) && (best == null
                    || r.width() * r.height() < best.width() * best.height())) {
                best = r;
            }
        }
        return best;
    }

    private static int indexAt(RectF[] rects, float x, float y, float slop) {
        for (int i = 0; i < rects.length; i++) {
            RectF r = rects[i];
            if (x >= r.left - slop && x <= r.right + slop && y >= r.top - slop
                    && y <= r.bottom + slop) {
                return i;
            }
        }
        return -1;
    }

    private boolean nearHandle(float x, float y, boolean start) {
        RectF b = start ? mBoxes[mSelStart] : mBoxes[mSelEnd];
        float hx = start ? b.left - 9 * mDp : b.right + 9 * mDp;
        float hy = b.bottom + 9 * mDp;
        return Math.hypot(x - hx, y - hy) < 24 * mDp;
    }

    private int wordAt(float x, float y) {
        return indexAt(mBoxes, x, y, 6 * mDp);
    }

    private int nearestWord(float x, float y) {
        int best = 0;
        double bestD = Double.MAX_VALUE;
        for (int i = 0; i < mBoxes.length; i++) {
            RectF r = mBoxes[i];
            float dx = x < r.left ? r.left - x : (x > r.right ? x - r.right : 0);
            float dy = y < r.top ? r.top - y : (y > r.bottom ? y - r.bottom : 0);
            // Favor staying on the same line: vertical distance weighs more.
            double d = dx * dx + 4.0 * dy * dy;
            if (d < bestD) {
                bestD = d;
                best = i;
            }
        }
        return best;
    }

    private void setSelection(int start, int end, boolean fromTouch) {
        if (start == mSelStart && end == mSelEnd) return;
        mSelStart = start;
        mSelEnd = end;
        if (fromTouch) performHapticFeedback(HapticFeedbackConstants.TEXT_HANDLE_MOVE);
        invalidate();
        // While dragging, the toolbar waits for the finger to lift.
        boolean dragging = mMode == MODE_DRAG || mMode == MODE_HANDLE_START
                || mMode == MODE_HANDLE_END;
        if (!fromTouch || !dragging) notifySelection();
        else mListener.onSelectionChanged(null, null);
    }

    /** Chinese, Japanese and Thai are written without spaces between words. */
    private static boolean noSpaceBetween(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return false;
        return unspaced(a.codePointBefore(a.length())) && unspaced(b.codePointAt(0));
    }

    private static boolean unspaced(int cp) {
        Character.UnicodeScript sc = Character.UnicodeScript.of(cp);
        return sc == Character.UnicodeScript.HAN || sc == Character.UnicodeScript.HIRAGANA
                || sc == Character.UnicodeScript.KATAKANA || sc == Character.UnicodeScript.THAI
                || (cp >= 0x3000 && cp <= 0x303F) || (cp >= 0xFF00 && cp <= 0xFFEF);
    }

    private void notifySelection() {
        if (mSelStart == -1) return;
        StringBuilder sb = new StringBuilder();
        RectF bounds = new RectF(mBoxes[mSelStart]);
        for (int i = mSelStart; i <= mSelEnd; i++) {
            if (i > mSelStart) {
                if (mRows[i] != mRows[i - 1]) sb.append('\n');
                else if (!noSpaceBetween(mTexts[i - 1], mTexts[i])) sb.append(' ');
            }
            sb.append(mTexts[i]);
            bounds.union(mBoxes[i]);
        }
        mListener.onSelectionChanged(sb.toString(), bounds);
    }
}
