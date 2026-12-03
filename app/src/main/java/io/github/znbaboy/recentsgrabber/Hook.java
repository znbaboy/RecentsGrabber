package io.github.znbaboy.recentsgrabber;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import io.github.libxposed.api.XposedModule;

/**
 * LSPosed module entry point (modern libxposed API 102), loaded into the LineageOS launcher
 * (Launcher3 / Trebuchet).
 *
 * <p>What it does to recents:
 * <ul>
 *   <li>The bottom bar becomes [Select] [Clear all], like Pixel Launcher (Screenshot stays in the
 *       card's long-press menu, and the Clear all page at the end of the card list goes away).</li>
 *   <li>Select (the button, or a long-press on a card) lets you pick text, images and QR codes on
 *       the card. The card is read the same way Pixel Launcher reads it: by Android System
 *       Intelligence, through the system's content suggestions service (see {@link Asi}).</li>
 * </ul>
 *
 * <p>Files: {@link LongPress} detects long-presses on cards, {@link SelectSession} runs one Select
 * session (overlay, popup, actions), {@link SelectOverlayView} draws and handles the selection,
 * {@link Asi} talks to Android System Intelligence and {@link Ref} is a small reflection helper.
 * Everything here runs inside the launcher's process; the module's own app only holds settings.
 */
public class Hook extends XposedModule {

    private static final String TAG = "RecentsGrabber";
    static final String MODULE = "io.github.znbaboy.recentsgrabber";
    static final String VERSION = BuildConfig.VERSION_NAME;

    // Launcher classes the module hooks into.
    private static final String ACTIONS_VIEW = "com.android.quickstep.views.OverviewActionsView";
    private static final String TASK_OVERLAY = "com.android.quickstep.TaskOverlayFactory$TaskOverlay";
    private static final String RECENTS_VIEW = "com.android.quickstep.views.RecentsView";
    private static final String LAUNCHER_RECENTS_VIEW = "com.android.quickstep.views.LauncherRecentsView";
    private static final String CLEAR_ALL_BUTTON = "com.android.quickstep.views.ClearAllButton";

    /** The overlay of the card the bottom bar last acted for: fallback when Select is tapped. */
    private static WeakReference<Object> sLastOverlay = new WeakReference<>(null);
    /** The module's own package context, for its strings and icons inside the launcher. */
    static Context sModuleCtx;
    private static Hook sModule;

    /** Logs through LSPosed (shown in its log screen), or logcat before the module is loaded. */
    static void log(String msg) {
        Hook m = sModule;
        if (m != null) m.log(Log.INFO, TAG, msg);
        else Log.i(TAG, msg);
    }

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        sModule = this;
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!param.isFirstPackage()) return;
        ClassLoader cl = param.getClassLoader();
        sLauncherCl = cl;
        Class<?> actionsView = Ref.findClass(ACTIONS_VIEW, cl);
        if (actionsView == null) return;  // Not a Quickstep launcher: nothing to do.
        try {
            install(cl, actionsView);
            log("v" + VERSION + " hooked " + param.getPackageName());
        } catch (Throwable t) {
            log("hooking failed: " + t);
        }
    }

    // ---- Hooks ------------------------------------------------------------------------------

    /** Runs the original, then {@code after}; errors in {@code after} never reach the launcher. */
    private void hookAfter(Method m, Consumer<Object[]> after) {
        hook(m).intercept(chain -> {
            Object result = chain.proceed();
            try {
                after.accept(new Object[]{chain.getThisObject(), chain.getArgs()});
            } catch (Throwable t) {
                log(m.getName() + ": " + t);
            }
            return result;
        });
    }

    /** Same as {@link #hookAfter}, for every overload of a method. */
    private void hookAllAfter(Class<?> cls, String name, Consumer<Object[]> after) {
        for (Method m : cls.getDeclaredMethods()) {
            if (m.getName().equals(name)) hookAfter(m, after);
        }
    }

    /** Every method of {@code cls} with one of the given names. */
    private static List<Method> methods(Class<?> cls, String... names) {
        List<String> wanted = Arrays.asList(names);
        List<Method> out = new ArrayList<>();
        for (Method m : cls.getDeclaredMethods()) {
            if (wanted.contains(m.getName())) out.add(m);
        }
        return out;
    }

    private void install(ClassLoader cl, Class<?> actionsView) throws Exception {
        hookActionsBar(actionsView);
        Class<?> overlay = Ref.findClass(TASK_OVERLAY, cl);
        if (overlay != null) hookTaskOverlay(overlay);
        Class<?> launcherRecents = Ref.findClass(LAUNCHER_RECENTS_VIEW, cl);
        if (launcherRecents != null) hookLauncherStates(launcherRecents);
        Class<?> recents = Ref.findClass(RECENTS_VIEW, cl);
        if (recents != null) {
            hookListClearAll(recents, Ref.findClass(CLEAR_ALL_BUTTON, cl));
            hookLeavingRecents(recents);
            hookTouches(recents);
        }
    }

    /** The bottom bar gets its Select and Clear all buttons when it's inflated. */
    private void hookActionsBar(Class<?> actionsView) throws NoSuchMethodException {
        hookAfter(actionsView.getDeclaredMethod("onFinishInflate"), a -> {
            try {
                addSelectButton((ViewGroup) a[0]);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    private void hookTaskOverlay(Class<?> overlay) {
        // initOverlay hands the bottom bar to a card's overlay once the card has a picture.
        hookAllAfter(overlay, "initOverlay", a -> {
            List<?> args = (List<?>) a[1];
            if (args.size() > 1 && args.get(1) != null) {
                sLastOverlay = new WeakReference<>(a[0]);
                refreshSettings(a[0]);
            }
        });
        // Leaving the zoomed-in (modal) state (back, outside tap, launching) ends Select.
        for (Method m : methods(overlay, "resetModalVisuals")) {
            hook(m).intercept(chain -> {
                SelectSession s = SelectSession.active();
                if (s != null && s.isFor(chain.getThisObject())) s.end(false);
                return chain.proceed();
            });
        }
    }

    /** Any launcher state change that takes recents off screen ends Select. */
    private void hookLauncherStates(Class<?> launcherRecents) {
        for (Method m : methods(launcherRecents,
                "onStateTransitionStart", "onStateTransitionComplete", "reset")) {
            hook(m).intercept(chain -> {
                SelectSession s = SelectSession.active();
                if (s != null) {
                    boolean leaving = true;
                    if (!chain.getArgs().isEmpty()) {
                        try {
                            leaving = !Ref.getBool(chain.getArg(0), "isRecentsViewVisible");
                        } catch (Throwable ignored) { }
                    }
                    if (leaving) s.end(false);
                }
                return chain.proceed();
            });
        }
    }

    /** Clear all lives in the bottom bar, so the one at the end of the card list goes away. */
    private void hookListClearAll(Class<?> recents, Class<?> clearAllButton) {
        for (Method m : methods(recents, "setDisallowScrollToClearAll")) {
            if (m.getParameterCount() != 1) continue;
            // Recents re-enables scrolling to that page whenever it opens: keep it off.
            hook(m).intercept(chain -> chain.proceed(new Object[]{true}));
        }
        if (clearAllButton == null) return;
        for (Method m : methods(clearAllButton, "draw")) {
            if (m.getParameterCount() == 1) hook(m).intercept(chain -> null);  // Never drawn.
        }
    }

    /** Leaving recents (home, opening an app, a new swipe up) clears the selection. */
    private void hookLeavingRecents(Class<?> recents) {
        for (Method m : methods(recents, "reset", "onGestureAnimationStart", "setOverlayEnabled")) {
            boolean overlayToggle = m.getName().equals("setOverlayEnabled");
            hook(m).intercept(chain -> {
                // A new visit to recents: cards may show something else now.
                if (!overlayToggle) Asi.newVisit();
                SelectSession s = SelectSession.active();
                if (s != null && (!overlayToggle || Boolean.FALSE.equals(chain.getArg(0)))) {
                    s.end(false);
                }
                return chain.proceed();
            });
        }
    }

    /** Touches on recents go to the long-press detector and the running Select session first. */
    private void hookTouches(Class<?> recents) throws NoSuchMethodException {
        // RecentsView doesn't override dispatchTouchEvent, so hook ViewGroup's and filter.
        hook(ViewGroup.class.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class))
                .intercept(chain -> {
                    Object self = chain.getThisObject();
                    if (recents.isInstance(self)) {
                        MotionEvent ev = (MotionEvent) chain.getArg(0);
                        try {
                            if (LongPress.onTouch((ViewGroup) self, ev)) return true;
                            SelectSession s = SelectSession.active();
                            if (s != null && s.onRecentsTouch(ev)) return true;
                        } catch (Throwable t) {
                            log("touch hook: " + t);
                        }
                    }
                    return chain.proceed();
                });
    }

    /** Picks up popup-setting changes made in the app while recents was away. */
    private static void refreshSettings(Object overlay) {
        try {
            Object c = Ref.get(overlay, "mTaskContainer");
            SelectSession.refreshSettings(((View) Ref.call(c, "getSnapshotView")).getContext());
        } catch (Throwable ignored) { }
    }

    // ---- Bottom bar -------------------------------------------------------------------------

    /**
     * Turns the bottom bar into [Select] [Clear all]: hides Screenshot and adds two buttons styled
     * like it. Also hooks up hiding the Clear all page at the end of the card list.
     */
    private static void addSelectButton(ViewGroup actionsView) throws Exception {
        Context ctx = actionsView.getContext();
        String pkg = ctx.getApplicationContext().getPackageName();

        // The row of buttons, by id, else by field name.
        LinearLayout bar = null;
        int barId = actionsView.getResources().getIdentifier("action_buttons", "id", pkg);
        if (barId != 0) bar = actionsView.findViewById(barId);
        if (bar == null) {
            bar = (LinearLayout) Ref.get(actionsView, "mActionButtons");
        }
        if (bar == null) return;

        int shotId = actionsView.getResources().getIdentifier("action_screenshot", "id", pkg);
        View shot = shotId != 0 ? actionsView.findViewById(shotId) : null;

        Context moduleCtx = ctx.createPackageContext(MODULE, Context.CONTEXT_IGNORE_SECURITY);
        sModuleCtx = moduleCtx;

        Button button = styledButton(ctx, shot, moduleCtx.getString(R.string.action_select),
                moduleCtx.getDrawable(R.drawable.ic_select));
        button.setEnabled(bar.isEnabled());

        // Pixel Launcher spreads its two actions wider than AOSP's 16dp.
        int spacing = Math.round(36 * actionsView.getResources().getDisplayMetrics().density);

        // Row becomes [Select] [Clear all]; Screenshot stays in the long-press task menu.
        int index = shot != null ? bar.indexOfChild(shot) : 0;
        if (shot != null) shot.setVisibility(View.GONE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bar.addView(button, index, lp);

        Button clearAll = styledButton(ctx, shot, moduleCtx.getString(R.string.clear_all),
                moduleCtx.getDrawable(R.drawable.ic_clear_all));
        clearAll.setEnabled(bar.isEnabled());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMarginStart(spacing);
        bar.addView(clearAll, index + 1, clp);
        clearAll.setOnClickListener(v -> onClearAll(actionsView, pkg));

        button.setOnClickListener(v -> onSelect(actionsView, moduleCtx));
        // Each time recents shows: fresh settings, list Clear all hidden. Hidden: Select ends.
        View.OnAttachStateChangeListener attach = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {
                SelectSession.refreshSettings(ctx);
                View rv = findRecentsView(actionsView);
                if (rv != null) hideListClearAll(rv, pkg);
            }
            @Override public void onViewDetachedFromWindow(View v) {
                SelectSession s = SelectSession.active();
                if (s != null) s.end(false);
            }
        };
        actionsView.addOnAttachStateChangeListener(attach);

        View recentsView = findRecentsView(actionsView);
        if (recentsView != null) hideListClearAll(recentsView, pkg);
        sActionsView = new WeakReference<>(actionsView);
        sAttach = attach;
        sAdded.add(new WeakReference<>(button));
        sAdded.add(new WeakReference<>(clearAll));
        sHiddenShot = shot != null ? new WeakReference<>(shot) : null;
        reportVersion(ctx);
        log("v" + VERSION + " buttons added");
    }

    // ---- Hot reload: an updated module takes over the running launcher -------------------
    // LSPosed's autoHotReload swaps in a new module version without restarting the launcher.
    // The old version removes what it added; the new one hooks again and re-adds its buttons.

    private static WeakReference<ViewGroup> sActionsView;
    private static View.OnAttachStateChangeListener sAttach;
    private static final List<WeakReference<View>> sAdded = new ArrayList<>();
    private static WeakReference<View> sHiddenShot;
    private static ClassLoader sLauncherCl;

    /** Old code: undo everything this generation put into the launcher, hand over to the new one. */
    @Override
    public boolean onHotReloading(HotReloadingParam param) {
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        Object[] state = new Object[2];
        Runnable retire = () -> {
            try {
                SelectSession s = SelectSession.active();
                if (s != null) s.end(true);
                LongPress.reset();
                for (WeakReference<View> r : sAdded) {
                    View v = r.get();
                    if (v != null && v.getParent() instanceof ViewGroup) {
                        ((ViewGroup) v.getParent()).removeView(v);
                    }
                }
                sAdded.clear();
                View shot = sHiddenShot != null ? sHiddenShot.get() : null;
                if (shot != null) shot.setVisibility(View.VISIBLE);
                ViewGroup av = sActionsView != null ? sActionsView.get() : null;
                if (av != null && sAttach != null) av.removeOnAttachStateChangeListener(sAttach);
                state[0] = sLauncherCl;
                state[1] = av;
            } catch (Throwable t) {
                log("retire: " + t);
            } finally {
                done.countDown();
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) retire.run();
        else {
            new Handler(Looper.getMainLooper()).post(retire);
            try {
                done.await(2, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ignored) { }
        }
        Asi.shutdown();
        param.setSavedInstanceState(state);
        sActionsView = null;
        sAttach = null;
        sLastOverlay = new WeakReference<>(null);
        sModuleCtx = null;
        sModule = null;
        return true;
    }

    /** New code: replace the old hooks and put the buttons back with this version's code. */
    @Override
    public void onHotReloaded(HotReloadedParam param) {
        sModule = this;
        for (io.github.libxposed.api.XposedInterface.HookHandle h : param.getOldHookHandles()) h.unhook();
        Object st = param.getSavedInstanceState();
        if (!(st instanceof Object[])) return;
        ClassLoader cl = (ClassLoader) ((Object[]) st)[0];
        ViewGroup actionsView = (ViewGroup) ((Object[]) st)[1];
        if (cl == null) return;
        sLauncherCl = cl;
        try {
            Class<?> av = Ref.findClass(ACTIONS_VIEW, cl);
            if (av != null) install(cl, av);
        } catch (Throwable t) {
            log("reinstall: " + t);
        }
        if (actionsView != null) {
            new Handler(Looper.getMainLooper()).post(() -> {
                try {
                    addSelectButton(actionsView);
                } catch (Throwable t) {
                    log("re-add buttons: " + t);
                }
            });
        }
        log("hot reloaded to v" + VERSION);
    }

    /** Tells the app which version the launcher runs and whether ASI is there (its status). */
    private static void reportVersion(Context ctx) {
        Context app = ctx.getApplicationContext();
        new Thread(() -> {  // Off the main thread: the app's process may have to start.
            try {
                android.content.ContentResolver cr = app.getContentResolver();
                cr.call(SettingsProvider.URI, SettingsProvider.METHOD_HELLO, VERSION, null);
                cr.call(SettingsProvider.URI, SettingsProvider.METHOD_ASI,
                        Asi.available(app) ? "1" : "0", null);
            } catch (Throwable ignored) { }
        }, TAG + "-hello").start();
    }

    /** A button in the launcher's OverviewActionButton style, matched to Screenshot. */
    private static Button styledButton(Context ctx, View shot, CharSequence text, Drawable icon) {
        // The themed context applies the launcher's button style, tint included.
        Button b = new Button(ctx);
        b.setText(text);
        b.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null);
        if (shot instanceof TextView) {
            TextView ref = (TextView) shot;
            b.setTypeface(ref.getTypeface());
            b.setTextColor(ref.getTextColors());
            if (ref.getCompoundDrawableTintList() != null) {
                b.setCompoundDrawableTintList(ref.getCompoundDrawableTintList());
            }
            b.setCompoundDrawablePadding(ref.getCompoundDrawablePadding());
        }
        return b;
    }

    /** Runs recents' own Clear all, so its dismiss animation and logic are used as-is. */
    private static void onClearAll(ViewGroup actionsView, String pkg) {
        SelectSession s = SelectSession.active();
        if (s != null) s.end(true);
        View recents = findRecentsView(actionsView);
        if (recents == null) return;
        // Recents' own Clear all (animation and all): its hidden button still holds the action;
        // a click from code runs it even though taps on that button are blocked.
        int id = recents.getResources().getIdentifier("clear_all", "id", pkg);
        View button = id != 0 ? recents.findViewById(id) : null;
        if (button != null && button.performClick()) return;
        try {
            Ref.call(recents, "dismissAllTasks", recents);
        } catch (Throwable t) {
            log("clear all failed: " + t);
        }
    }

    /** Clear all lives in the bottom bar now: the one at the end of the card list goes away. */
    private static void hideListClearAll(View recents, String pkg) {
        try {
            int id = recents.getResources().getIdentifier("clear_all", "id", pkg);
            View button = id != 0 ? recents.findViewById(id) : null;
            if (button != null) {
                button.setOnTouchListener((v, e) -> true);  // Taps do nothing.
                button.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                button.invalidate();
            }
            // The list ends at the last card instead of scrolling on to that button.
            Ref.call(recents, "setDisallowScrollToClearAll", true);
        } catch (Throwable t) {
            log("hide list clear all: " + t);
        }
    }

    /** RecentsView, from the launcher activity that hosts the bar (its "overview panel"). */
    private static View findRecentsView(View actionsView) {
        Context c = actionsView.getContext();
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

    // ---- Starting Select ----------------------------------------------------------------

    /** The Select button: zooms into the current card and shows all its text (or ends Select). */
    private static void onSelect(ViewGroup actionsView, Context moduleCtx) {
        Context ctx = actionsView.getContext();
        SelectSession active = SelectSession.active();
        if (active != null) {
            active.end(true);
            return;
        }

        // The bar's callbacks belong to the overlay of the card it currently acts for.
        Object overlay = null;
        Object callbacks = Ref.get(actionsView, "mCallbacks");
        if (callbacks != null) {
            try {
                overlay = Ref.outer(callbacks);
            } catch (Throwable ignored) { }
        }
        if (overlay == null) overlay = sLastOverlay.get();
        if (overlay == null) return;

        startSelect(ctx, moduleCtx, overlay, null, true);
    }

    /**
     * Starts Select on a card.
     *
     * @param overlay the card's TaskOverlay
     * @param press   long-press point in snapshot-view pixels to select once read, or null
     * @param modal   true for the Select button (card zooms in), false to select in place
     */
    static void startSelect(Context ctx, Context moduleCtx, Object overlay,
            android.graphics.PointF press, boolean modal) {
        // Locked profiles and FLAG_SECURE apps get a placeholder; mirror the Screenshot button.
        try {
            if (!(Boolean) Ref.call(overlay, "isRealSnapshot")) {
                log("startSelect: not a real snapshot");
                Ref.call(overlay, "showBlockedByPolicyMessage");
                return;
            }
        } catch (Throwable t) {
            log("isRealSnapshot: " + t);
        }

        Bitmap thumb = (Bitmap) Ref.call(overlay, "getThumbnail");
        if (thumb == null) return;

        final Object taskOverlay = overlay;
        Runnable start = () -> {
            try {
                // After the live tile becomes a screenshot the card has a fresh picture: use it.
                Bitmap now = null;
                try {
                    now = (Bitmap) Ref.call(taskOverlay, "getThumbnail");
                } catch (Throwable ignored) { }
                SelectSession.start(ctx, moduleCtx, taskOverlay, now != null ? now : thumb, press, modal);
            } catch (Throwable t) {
                log("Select failed: " + t);
                toast(ctx, moduleCtx.getString(R.string.grab_failed));
            }
        };
        try {
            // Same as Screenshot: swap the live tile for its snapshot first.
            Ref.call(taskOverlay, "endLiveTileMode", start);
        } catch (Throwable t) {
            log("endLiveTileMode: " + t);
            start.run();
        }
    }

    // ---- Files ----------------------------------------------------------------------------

    /**
     * Saves a PNG under the launcher's cache (one file per folder, older ones deleted) and returns
     * a URI from the launcher's own overview FileProvider, which other apps can be granted.
     */
    static Uri persistTo(Context app, Bitmap bmp, String subDir) {
        try {
            File dir = new File(app.getCacheDir(), subDir);
            if (!dir.isDirectory() && !dir.mkdirs()) return null;
            File[] old = dir.listFiles();
            if (old != null) for (File f : old) f.delete();

            Bitmap soft = bmp.getConfig() == Bitmap.Config.HARDWARE
                    ? bmp.copy(Bitmap.Config.ARGB_8888, false) : bmp;
            File file = new File(dir, "recents_" + System.currentTimeMillis() + ".png");
            try (FileOutputStream out = new FileOutputStream(file)) {
                soft.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
            String authority = app.getPackageName() + ".overview.fileprovider";
            if (app.getPackageManager().resolveContentProvider(authority, 0) == null) {
                Log.e(TAG, "No provider " + authority);
                return null;
            }
            return new Uri.Builder().scheme("content").authority(authority)
                    .appendPath("shared_images").appendPath(subDir)
                    .appendPath(file.getName()).build();
        } catch (Throwable t) {
            log("saving snapshot failed: " + t);
            return null;
        }
    }

    /** Adds a PNG to Pictures/Screenshots, like Pixel's Save. */
    static Uri saveToGallery(Context app, Bitmap bmp) throws Exception {
        android.content.ContentValues v = new android.content.ContentValues();
        v.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,
                "Select_" + System.currentTimeMillis() + ".png");
        v.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png");
        v.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH,
                android.os.Environment.DIRECTORY_PICTURES + "/Screenshots");
        v.put(android.provider.MediaStore.Images.Media.IS_PENDING, 1);
        android.content.ContentResolver cr = app.getContentResolver();
        Uri uri = cr.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        if (uri == null) return null;
        try (java.io.OutputStream out = cr.openOutputStream(uri)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        v.clear();
        v.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0);
        cr.update(uri, v, null, null);
        return uri;
    }

    private static void toast(Context ctx, String msg) {
        Toast.makeText(ctx.getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
    }
}
