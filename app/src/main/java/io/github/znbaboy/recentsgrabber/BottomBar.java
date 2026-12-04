package io.github.znbaboy.recentsgrabber;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The recents bottom bar: Screenshot, Select, Pin and Clear all, each optional and in the order
 * chosen in the app. Every button sits in an equal-width slot across the bar, so the spacing is
 * the same whichever buttons are shown. While Select is open (the card zoomed in) the buttons give way to
 * a round close (X) button, like Pixel Launcher.
 */
final class BottomBar {

    // Settings keys (stored by the app, see SettingsProvider) for the four buttons.
    static final String BTN_SCREENSHOT = "btn_screenshot";
    static final String BTN_SELECT = "btn_select";
    static final String BTN_PIN = "btn_pin";
    static final String BTN_CLEAR_ALL = "btn_clear_all";

    /** Marks the slot containers this module adds around each button. */
    private static final String SLOT_TAG = "RecentsGrabber.slot";

    private static BottomBar sInstance;

    private final ViewGroup mActionsView;   // OverviewActionsView
    private final LinearLayout mRow;        // Its row of buttons.
    private final String mPkg;              // Launcher package, for its resource ids.
    private final View mShot;               // The launcher's own Screenshot button, or null.
    private final int mShotIndex;
    private final int mRowWidth;
    private final Button mSelect, mPin, mClearAll;
    private final ImageButton mClose;
    private final List<View> mSlots = new ArrayList<>();
    /** Each button's slot, by its settings key, for ordering. */
    private final java.util.Map<String, View> mSlotByKey = new java.util.HashMap<>();
    /** Row index where the first slot goes. */
    private final int mFirstSlot;
    private final View.OnAttachStateChangeListener mAttach;

    static BottomBar get() {
        return sInstance;
    }

    /** Builds the bar on a freshly inflated OverviewActionsView. Main thread. */
    static void install(ViewGroup actionsView) throws Exception {
        if (sInstance != null) sInstance.remove();
        Context ctx = actionsView.getContext();
        String pkg = ctx.getApplicationContext().getPackageName();
        LinearLayout row = null;
        int rowId = actionsView.getResources().getIdentifier("action_buttons", "id", pkg);
        if (rowId != 0) row = actionsView.findViewById(rowId);
        if (row == null) row = (LinearLayout) Ref.get(actionsView, "mActionButtons");
        if (row == null) return;
        Context moduleCtx = ctx.createPackageContext(Hook.MODULE, Context.CONTEXT_IGNORE_SECURITY);
        Hook.sModuleCtx = moduleCtx;
        sInstance = new BottomBar(actionsView, row, pkg, moduleCtx);
        Hook.log("v" + Hook.VERSION + " buttons added");
    }

    private BottomBar(ViewGroup actionsView, LinearLayout row, String pkg, Context moduleCtx) {
        mActionsView = actionsView;
        mRow = row;
        mPkg = pkg;
        Context ctx = actionsView.getContext();
        int shotId = actionsView.getResources().getIdentifier("action_screenshot", "id", pkg);
        mShot = shotId != 0 ? actionsView.findViewById(shotId) : null;
        mShotIndex = mShot != null ? row.indexOfChild(mShot) : 0;

        mSelect = styledButton(ctx, moduleCtx.getString(R.string.action_select),
                moduleCtx.getDrawable(R.drawable.ic_select));
        mSelect.setOnClickListener(v -> Hook.onSelect(actionsView, moduleCtx));
        mPin = styledButton(ctx, moduleCtx.getString(R.string.pin),
                moduleCtx.getDrawable(R.drawable.ic_pin));
        mPin.setOnClickListener(v -> {
            Object task = currentTask();
            if (task != null) Pins.toggle(ctx, task);
            updatePin();
        });
        mClearAll = styledButton(ctx, moduleCtx.getString(R.string.clear_all),
                moduleCtx.getDrawable(R.drawable.ic_clear_all));
        mClearAll.setOnClickListener(v -> clearAll());

        // The row spans the bar; every button gets an equal slot in it (fixed spacing).
        mRowWidth = row.getLayoutParams().width;
        row.getLayoutParams().width = ViewGroup.LayoutParams.MATCH_PARENT;
        mFirstSlot = mShotIndex;
        int at = mShotIndex;
        if (mShot != null) {
            row.removeView(mShot);
            row.addView(slot(mShot, BTN_SCREENSHOT), at++);
        }
        row.addView(slot(mSelect, BTN_SELECT), at++);
        row.addView(slot(mPin, BTN_PIN), at++);
        row.addView(slot(mClearAll, BTN_CLEAR_ALL), at);

        mClose = closeButton(ctx, moduleCtx);
        actionsView.addView(mClose);

        // Each time recents shows: no Clear all at the end of the list. Hidden: Select ends.
        mAttach = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {
                hideListClearAll();
            }
            @Override public void onViewDetachedFromWindow(View v) {
                SelectSession s = SelectSession.active();
                if (s != null) s.end(false);
            }
        };
        actionsView.addOnAttachStateChangeListener(mAttach);
        hideListClearAll();
        apply();
        Settings.start(ctx);  // Applies the app's settings, now and whenever they change.
    }

    /** Wraps a button in an equal-width slot that centres it. */
    private View slot(View button, String key) {
        FrameLayout slot = new FrameLayout(button.getContext());
        slot.setTag(SLOT_TAG);
        slot.addView(button, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        slot.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        if (button instanceof TextView) {
            ((TextView) button).setMaxLines(1);
            ((TextView) button).setEllipsize(TextUtils.TruncateAt.END);
        }
        mSlots.add(slot);
        mSlotByKey.put(key, slot);
        return slot;
    }

    /** Shows the buttons the app's settings ask for. Main thread. */
    void apply() {
        // In the order chosen in the app.
        int at = mFirstSlot;
        for (String key : Settings.order(SettingsProvider.ORDER_BUTTONS, SettingsProvider.BUTTONS)) {
            View slot = mSlotByKey.get(key);
            if (slot == null || slot.getParent() != mRow) continue;
            if (mRow.indexOfChild(slot) != at) {
                mRow.removeView(slot);
                mRow.addView(slot, at);
            }
            at++;
        }
        setShown(mShot, Settings.on(BTN_SCREENSHOT, false));
        setShown(mSelect, Settings.on(BTN_SELECT, true));
        // Pin can live on the cards instead (CardPin).
        setShown(mPin, Settings.on(BTN_PIN, false) && !Settings.on(SettingsProvider.PIN_ON_CARD, false));
        setShown(mClearAll, Settings.on(BTN_CLEAR_ALL, true));
        updatePin();
    }

    private static void setShown(View button, boolean shown) {
        if (button == null || !(button.getParent() instanceof View)) return;
        View slot = (View) button.getParent();
        slot.setVisibility(shown ? View.VISIBLE : View.GONE);
        button.setVisibility(View.VISIBLE);  // The launcher may hide Screenshot itself.
    }

    /** Pin / Unpin, for the card the bar currently acts for. */
    void updatePin() {
        Object task = currentTask();
        boolean pinned = task != null && Pins.isPinned(task);
        Context m = Hook.sModuleCtx;
        if (m == null) return;
        mPin.setText(m.getString(pinned ? R.string.unpin : R.string.pin));
        mPin.setCompoundDrawablesRelativeWithIntrinsicBounds(
                m.getDrawable(pinned ? R.drawable.ic_pinned : R.drawable.ic_pin), null, null, null);
    }

    /** The Task of the card the bar acts for. */
    private Object currentTask() {
        try {
            Object overlay = Hook.currentOverlay(mActionsView);
            if (overlay == null) return null;
            return Ref.call(Ref.get(overlay, "mTaskContainer"), "getTask");
        } catch (Throwable t) {
            return null;
        }
    }

    /** Select is open (zoomed in): the buttons give way to the close button, and back. */
    void showClose(boolean show) {
        if (show) {
            // Centred on the row, which the launcher places with its own bottom margin.
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mClose.getLayoutParams();
            int rowBottom = mRow.getLayoutParams() instanceof ViewGroup.MarginLayoutParams
                    ? ((ViewGroup.MarginLayoutParams) mRow.getLayoutParams()).bottomMargin : 0;
            lp.bottomMargin = rowBottom + Math.max(0, (mRow.getHeight() - lp.height) / 2);
            mClose.setLayoutParams(lp);
        }
        mRow.setVisibility(show ? View.INVISIBLE : View.VISIBLE);
        mClose.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    /** Pixel's close button: a 52dp circle with an X, centred where the buttons were. */
    private ImageButton closeButton(Context ctx, Context moduleCtx) {
        float dp = ctx.getResources().getDisplayMetrics().density;
        boolean night = (ctx.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(ctx.getColor(night ? android.R.color.system_neutral1_800
                : android.R.color.system_neutral1_10));
        ImageButton close = new ImageButton(ctx);
        close.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33808080), circle, null));
        Drawable x = moduleCtx.getDrawable(R.drawable.ic_close);
        if (x != null) x.setTint(ctx.getColor(night ? android.R.color.system_neutral1_50
                : android.R.color.system_neutral1_900));
        close.setImageDrawable(x);
        close.setContentDescription(moduleCtx.getString(R.string.close));
        int size = Math.round(52 * dp);
        close.setLayoutParams(new FrameLayout.LayoutParams(size, size,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        close.setVisibility(View.GONE);
        close.setOnClickListener(v -> {
            SelectSession s = SelectSession.active();
            if (s != null) s.end(true);
        });
        return close;
    }

    /** A button in the launcher's own style, copied from its Screenshot button. */
    private Button styledButton(Context ctx, CharSequence text, Drawable icon) {
        // The launcher's themed context gives the button its OverviewActionButton look.
        Button b = new Button(ctx);
        b.setText(text);
        b.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null);
        if (mShot instanceof TextView) {
            TextView ref = (TextView) mShot;
            b.setTypeface(ref.getTypeface());
            b.setTextColor(ref.getTextColors());
            if (ref.getCompoundDrawableTintList() != null) {
                b.setCompoundDrawableTintList(ref.getCompoundDrawableTintList());
            }
            b.setCompoundDrawablePadding(ref.getCompoundDrawablePadding());
        }
        return b;
    }

    // ---- Clear all --------------------------------------------------------------------------

    /** Runs recents' own Clear all (its animation and logic; pinned apps are kept, see Pins). */
    private void clearAll() {
        SelectSession s = SelectSession.active();
        if (s != null) s.end(true);
        View recents = recentsView();
        if (recents == null) return;
        // The hidden end-of-list button still holds the action; a click from code runs it even
        // though taps on it are blocked.
        int id = recents.getResources().getIdentifier("clear_all", "id", mPkg);
        View button = id != 0 ? recents.findViewById(id) : null;
        if (button != null && button.performClick()) return;
        try {
            Ref.call(recents, "dismissAllTasks", recents);
        } catch (Throwable t) {
            Hook.log("clear all failed: " + t);
        }
    }

    /** Clear all lives in the bottom bar: the one at the end of the card list goes away. */
    private void hideListClearAll() {
        View recents = recentsView();
        if (recents == null) return;
        try {
            int id = recents.getResources().getIdentifier("clear_all", "id", mPkg);
            View button = id != 0 ? recents.findViewById(id) : null;
            if (button != null) {
                button.setOnTouchListener((v, e) -> true);  // Taps do nothing.
                button.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                button.invalidate();
            }
            // The list ends at the last card instead of scrolling on to that button.
            Ref.call(recents, "setDisallowScrollToClearAll", true);
        } catch (Throwable t) {
            Hook.log("hide list clear all: " + t);
        }
    }

    /** RecentsView, from the launcher activity that hosts the bar (its "overview panel"). */
    View recentsView() {
        Context c = mActionsView.getContext();
        while (c != null) {
            try {
                Object panel = Ref.call(c, "getOverviewPanel");
                if (panel instanceof View) return (View) panel;
            } catch (Throwable ignored) { }
            c = c instanceof android.content.ContextWrapper
                    ? ((android.content.ContextWrapper) c).getBaseContext() : null;
        }
        return null;
    }

    // ---- Hot reload ----------------------------------------------------------------------

    /** Puts the launcher's bar back the way it was. Main thread. */
    void remove() {
        if (sInstance == this) sInstance = null;
        Settings.stop(mActionsView.getContext());
        mActionsView.removeOnAttachStateChangeListener(mAttach);
        for (View slot : mSlots) mRow.removeView(slot);
        if (mShot != null) {
            if (mShot.getParent() instanceof ViewGroup) ((ViewGroup) mShot.getParent()).removeView(mShot);
            mRow.addView(mShot, Math.min(mShotIndex, mRow.getChildCount()));
            mShot.setVisibility(View.VISIBLE);
        }
        mRow.getLayoutParams().width = mRowWidth;
        mRow.setVisibility(View.VISIBLE);
        mActionsView.removeView(mClose);
        mRow.requestLayout();
    }

    ViewGroup actionsView() {
        return mActionsView;
    }
}
