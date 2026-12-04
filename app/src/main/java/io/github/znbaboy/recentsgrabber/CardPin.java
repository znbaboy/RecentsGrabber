package io.github.znbaboy.recentsgrabber;

import android.content.res.Configuration;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageButton;

import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Pin on the card: when the app puts Pin there instead of in the bottom bar, every recents card
 * gets a round pin button in its top-right corner, level with the app chip in its top-left.
 * It's filled while the app is pinned.
 */
final class CardPin {

    /** Each card header chip and the pin button added next to it. */
    private static final Map<View, ImageButton> sButtons = new WeakHashMap<>();

    private CardPin() { }

    /** Pin is on, and lives on the cards. */
    static boolean enabled() {
        return Settings.on(BottomBar.BTN_PIN, false)
                && Settings.on(SettingsProvider.PIN_ON_CARD, false);
    }

    /** A card's header chip was (re)bound to a task: give its card the right pin button. */
    static void update(View chip) {
        ImageButton button = sButtons.get(chip);
        if (!enabled()) {
            if (button != null) button.setVisibility(View.GONE);
            return;
        }
        if (button == null) {
            if (!(chip.getParent() instanceof FrameLayout)) return;  // The card (TaskView).
            button = create(chip, (FrameLayout) chip.getParent());
            if (button == null) return;
            sButtons.put(chip, button);
        }
        button.setVisibility(View.VISIBLE);
        Object task = Pins.chipTask(chip);
        boolean pinned = task != null && Pins.isPinned(task);
        Drawable icon = Hook.sModuleCtx.getDrawable(pinned ? R.drawable.ic_pinned : R.drawable.ic_pin);
        if (icon != null) {
            icon.setTint(chip.getContext().getColor(night(chip) ? android.R.color.system_neutral1_50
                    : android.R.color.system_neutral1_900));
        }
        button.setImageDrawable(icon);
        button.setContentDescription(Hook.sModuleCtx.getString(pinned ? R.string.unpin : R.string.pin));
    }

    /** Settings or pins changed: every card follows. Main thread. */
    static void refreshAll() {
        for (View chip : Pins.chips()) update(chip);
    }

    /** Takes every pin button off the cards (hot reload). Main thread. */
    static void removeAll() {
        for (ImageButton b : new ArrayList<>(sButtons.values())) {
            Object listener = b.getTag();
            ViewGroup card = b.getParent() instanceof ViewGroup ? (ViewGroup) b.getParent() : null;
            if (card != null) {
                if (listener instanceof ViewTreeObserver.OnPreDrawListener) {
                    card.getViewTreeObserver().removeOnPreDrawListener(
                            (ViewTreeObserver.OnPreDrawListener) listener);
                }
                card.removeView(b);
            }
        }
        sButtons.clear();
    }

    private static ImageButton create(View chip, FrameLayout card) {
        if (Hook.sModuleCtx == null) return null;
        ImageButton b = new ImageButton(card.getContext());
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(card.getContext().getColor(night(chip) ? android.R.color.system_neutral1_800
                : android.R.color.system_neutral1_10));
        b.setBackground(circle);
        b.setScaleType(ImageButton.ScaleType.CENTER);
        b.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        b.setElevation(chip.getElevation());
        b.setOnClickListener(v -> {
            Object task = Pins.chipTask(chip);
            if (task == null) return;
            Pins.toggle(v.getContext(), task);
            refreshAll();
            BottomBar bar = BottomBar.get();
            if (bar != null) bar.updatePin();
        });
        card.addView(b, new FrameLayout.LayoutParams(0, 0, Gravity.TOP | Gravity.END));
        // Same size and inset as the chip's collapsed pill, mirrored to the right.
        chip.addOnLayoutChangeListener((v, l, t, r, bottom, ol, ot, or, ob) ->
                chip.post(() -> place(chip, b)));  // Not during the layout pass itself.
        place(chip, b);
        // The chip fades and moves with recents' animations; the pin does the same.
        ViewTreeObserver.OnPreDrawListener follow = () -> {
            b.setAlpha(chip.getAlpha());
            b.setTranslationY(chip.getTranslationY());
            b.setTranslationX(-chip.getTranslationX());
            return true;
        };
        card.getViewTreeObserver().addOnPreDrawListener(follow);
        b.setTag(follow);
        return b;
    }

    /** Sizes and places the pin from the chip's collapsed pill (its outline). */
    private static void place(View chip, ImageButton b) {
        Rect pill = new Rect();
        try {
            Outline outline = new Outline();
            chip.getOutlineProvider().getOutline(chip, outline);
            if (!outline.getRect(pill)) pill.setEmpty();
        } catch (Throwable ignored) { }
        float dp = chip.getResources().getDisplayMetrics().density;
        int size = pill.height() > 0 ? pill.height() : Math.round(40 * dp);
        int top = chip.getTop() + Math.max(0, pill.top);
        int side = chip.getLeft() + Math.max(0, pill.left);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) b.getLayoutParams();
        if (lp.width == size && lp.height == size && lp.topMargin == top && lp.getMarginEnd() == side) {
            return;
        }
        lp.width = size;
        lp.height = size;
        lp.topMargin = top;
        lp.setMarginEnd(side);
        b.setLayoutParams(lp);
    }

    private static boolean night(View v) {
        return (v.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }
}
