package io.github.znbaboy.recentsgrabber;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.DynamicDrawableSpan;
import android.text.style.ImageSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Pinned apps stay in recents: Clear all leaves them, and a swiped-up card springs back.
 * Pinned per app and user, kept by the app (see SettingsProvider) so pins survive restarts.
 * A pinned card shows a pin before its name in the card header.
 */
final class Pins {

    /** "package:userId" of every pinned app. Updated on the main thread. */
    private static volatile Set<String> sPinned = Collections.emptySet();
    /** Card header chips and their plain (unpinned) titles, to redraw them on change. */
    private static final Map<View, CharSequence> sChips = new WeakHashMap<>();

    private Pins() { }

    /** Takes the pinned list from the settings the app sent. */
    static void load(Bundle settings) {
        ArrayList<String> list = settings.getStringArrayList(SettingsProvider.KEY_PINNED);
        if (list == null) return;
        Set<String> pinned = new HashSet<>(list);
        if (pinned.equals(sPinned)) return;
        sPinned = pinned;
        refreshChips();
    }

    private static String key(Object task) {
        Object key = Ref.get(task, "key");
        String pkg = (String) Ref.call(key, "getPackageName");
        return pkg + ':' + Ref.getInt(key, "userId");
    }

    static boolean isPinned(Object task) {
        try {
            return sPinned.contains(key(task));
        } catch (Throwable t) {
            return false;
        }
    }

    /** Pins or unpins the task's app, and tells the app to remember it. Main thread. */
    static void toggle(Context ctx, Object task) {
        String key;
        try {
            key = key(task);
        } catch (Throwable t) {
            Hook.log("pin: " + t);
            return;
        }
        Set<String> pinned = new HashSet<>(sPinned);
        boolean pin = !pinned.remove(key);
        if (pin) pinned.add(key);
        sPinned = pinned;
        refreshChips();
        Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                app.getContentResolver().call(SettingsProvider.URI, SettingsProvider.METHOD_PIN,
                        key, pin ? new Bundle() : null);
            } catch (Throwable t) {
                Hook.log("saving pin: " + t);
            }
        }, "RecentsGrabber-pin").start();
    }

    // ---- Clear all keeps pinned apps ----------------------------------------------------------

    /**
     * Called instead of recents' Clear all when an app is pinned: every other card is swiped away
     * with recents' own dismiss animation, and recents stays open on the pinned ones.
     *
     * @return true when handled here (something is pinned), false to run the normal Clear all
     */
    static boolean dismissAllExceptPinned(ViewGroup recents, Class<?> taskViewClass) {
        if (sPinned.isEmpty()) return false;
        List<View> dismiss = new ArrayList<>();
        boolean anyPinned = false;
        for (int i = 0; i < recents.getChildCount(); i++) {
            View child = recents.getChildAt(i);
            if (!taskViewClass.isInstance(child)) continue;
            if (taskViewPinned(child)) anyPinned = true;
            else dismiss.add(child);
        }
        if (!anyPinned) return false;
        for (View taskView : dismiss) {
            try {
                Ref.call(recents, "dismissTaskView", taskView, true);
            } catch (Throwable t) {
                Hook.log("dismiss: " + t);
            }
        }
        return true;
    }

    /** Whether any task on this card is pinned. */
    static boolean taskViewPinned(View taskView) {
        try {
            for (Object c : (List<?>) Ref.call(taskView, "getTaskContainers")) {
                if (isPinned(Ref.call(c, "getTask"))) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    // ---- Pin mark in the card header ----------------------------------------------------------

    /** IconAppChipView.setText ran: remember the plain title, add the pin if pinned. */
    static void onChipText(View chip, CharSequence text) {
        if (text instanceof Spanned && ((Spanned) text).getSpans(0, text.length(), PinSpan.class).length > 0) {
            return;  // Our own call from below.
        }
        sChips.put(chip, text);
        decorate(chip);
        CardPin.update(chip);
    }

    /** Every card header chip seen so far (still alive). */
    static java.util.List<View> chips() {
        return new ArrayList<>(sChips.keySet());
    }

    static void refreshChips() {
        for (View chip : new ArrayList<>(sChips.keySet())) decorate(chip);
    }

    private static void decorate(View chip) {
        CharSequence plain = sChips.get(chip);
        if (plain == null) return;
        TextView title;
        try {
            title = (TextView) Ref.get(chip, "appTitle");
        } catch (Throwable t) {
            return;
        }
        if (title == null) return;
        Object task = chipTask(chip);
        // With the pin button on the card, the card shows it; no mark by the name.
        boolean pinned = task != null && isPinned(task) && !CardPin.enabled();
        if (!pinned || Hook.sModuleCtx == null) {
            if (title.getText() != plain) title.setText(plain);
            return;
        }
        Drawable pin = Hook.sModuleCtx.getDrawable(R.drawable.ic_pinned);
        if (pin == null) return;
        pin = pin.mutate();
        pin.setTint(title.getCurrentTextColor());
        int size = Math.round(title.getTextSize());
        pin.setBounds(0, 0, size, size);
        SpannableStringBuilder sb = new SpannableStringBuilder("￼");
        sb.setSpan(new PinSpan(pin), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.append(' ').append(plain);
        title.setText(sb);
    }

    /** Takes the pin marks off every card header (hot reload). */
    static void clearMarks() {
        for (Map.Entry<View, CharSequence> e : new ArrayList<>(sChips.entrySet())) {
            try {
                TextView title = (TextView) Ref.get(e.getKey(), "appTitle");
                if (title != null) title.setText(e.getValue());
            } catch (Throwable ignored) { }
        }
        sChips.clear();
    }

    /** The Task whose header this chip is. */
    static Object chipTask(View chip) {
        for (android.view.ViewParent p = chip.getParent(); p instanceof View; p = p.getParent()) {
            try {
                for (Object c : (List<?>) Ref.call(p, "getTaskContainers")) {
                    if (Ref.call(c, "getIconView") == chip) return Ref.call(c, "getTask");
                }
                return null;
            } catch (Throwable notATaskView) {
                // Keep climbing.
            }
        }
        return null;
    }

    /** The pin glyph, as its own span type so our text is recognised. */
    private static final class PinSpan extends ImageSpan {
        PinSpan(Drawable d) {
            super(d, DynamicDrawableSpan.ALIGN_CENTER);
        }
    }
}
