package io.github.znbaboy.recentsgrabber;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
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
 *   <li>The bottom bar gets [Screenshot] [Select] [Pin] [Clear all], each optional, in equal
 *       slots (the Clear all page at the end of the card list goes away). Pinned apps survive
 *       Clear all.</li>
 *   <li>Select (the button, or a long-press on a card) lets you pick text, images and QR codes on
 *       the card. The card is read the same way Pixel Launcher reads it: by Android System
 *       Intelligence, through the system's content suggestions service (see {@link Asi}).</li>
 * </ul>
 *
 * <p>Files: {@link BottomBar} builds the bottom buttons, {@link Pins} keeps pinned apps in recents
 * ({@link CardPin} puts Pin on the cards), {@link LongPress} detects long-presses on cards, {@link SelectSession} runs one Select
 * session (overlay, popup, actions), {@link SelectOverlayView} draws and handles the selection,
 * {@link Asi} talks to Android System Intelligence, {@link Settings} follows the app's settings
 * and {@link Ref} is a small reflection helper. All of these run inside the launcher's process;
 * the module's own app ({@link SettingsActivity}, {@link SettingsProvider}) only holds settings.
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
    private static final String TASK_VIEW = "com.android.quickstep.views.TaskView";
    private static final String ICON_CHIP = "com.android.quickstep.views.IconAppChipView";

    /** The overlay of the card the bottom bar last acted for: fallback when Select is tapped. */
    private static WeakReference<Object> sLastOverlay = new WeakReference<>(null);
    /** The module's own package context, for its strings and icons inside the launcher. */
    static Context sModuleCtx;
    private static Hook sModule;
    /** The launcher's class loader, handed to the next version on hot reload. */
    private static ClassLoader sLauncherCl;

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
            hookPins(recents, Ref.findClass(TASK_VIEW, cl), Ref.findClass(ICON_CHIP, cl));
            hookLeavingRecents(recents);
            hookTouches(recents);
        }
    }

    /** The bottom bar gets its Select and Clear all buttons when it's inflated. */
    private void hookActionsBar(Class<?> actionsView) throws NoSuchMethodException {
        hookAfter(actionsView.getDeclaredMethod("onFinishInflate"), a -> {
            try {
                BottomBar.install((ViewGroup) a[0]);
                reportVersion(((View) a[0]).getContext());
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
                BottomBar bar = BottomBar.get();
                if (bar != null) bar.updatePin();  // Pin / Unpin for this card.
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

    /** Pinned apps survive Clear all and swipes; their cards get a pin in the header. */
    private void hookPins(Class<?> recents, Class<?> taskView, Class<?> iconChip) {
        // A card the launcher thinks it can't remove stretches when swiped up and springs back,
        // and its menu has no Remove: pinned cards get exactly that.
        for (Method m : methods(recents, "canRemoveTaskView")) {
            hook(m).intercept(chain -> {
                Object view = chain.getArg(0);
                if (view instanceof View && Pins.taskViewPinned((View) view)) return false;
                return chain.proceed();
            });
        }
        if (taskView != null) {
            for (Method m : methods(recents, "dismissAllTasks")) {
                hook(m).intercept(chain -> {
                    try {
                        if (Pins.dismissAllExceptPinned((ViewGroup) chain.getThisObject(), taskView)) {
                            return null;
                        }
                    } catch (Throwable t) {
                        log("clear all with pins: " + t);
                    }
                    return chain.proceed();
                });
            }
        }
        if (iconChip != null) {
            for (Method m : methods(iconChip, "setText")) {
                if (m.getParameterCount() != 1) continue;
                hookAfter(m, a -> Pins.onChipText((View) a[0], (CharSequence) ((List<?>) a[1]).get(0)));
            }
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

    // ---- Hot reload: an updated module takes over the running launcher -------------------
    // LSPosed's autoHotReload swaps in a new module version without restarting the launcher.
    // The old version removes what it added; the new one hooks again and re-adds its buttons.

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
                BottomBar bar = BottomBar.get();
                ViewGroup av = bar != null ? bar.actionsView() : null;
                if (bar != null) bar.remove();
                Pins.clearMarks();
                CardPin.removeAll();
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
                    BottomBar.install(actionsView);
                } catch (Throwable t) {
                    log("re-add buttons: " + t);
                }
            });
        }
        log("hot reloaded to v" + VERSION);
    }

    /** Tells the app which version the launcher runs and whether ASI is there (its status). */
    static void reportVersion(Context ctx) {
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

    // ---- Starting Select ----------------------------------------------------------------

    /** The Select button: zooms into the current card and shows all its text (or ends Select). */
    static void onSelect(ViewGroup actionsView, Context moduleCtx) {
        SelectSession active = SelectSession.active();
        if (active != null) {
            active.end(true);
            return;
        }
        Object overlay = currentOverlay(actionsView);
        if (overlay != null) startSelect(actionsView.getContext(), moduleCtx, overlay, null, true);
    }

    /** The TaskOverlay of the card the bottom bar currently acts for, or null. */
    static Object currentOverlay(ViewGroup actionsView) {
        // The bar's callbacks belong to that card's overlay.
        Object callbacks = Ref.get(actionsView, "mCallbacks");
        if (callbacks != null) {
            try {
                return Ref.outer(callbacks);
            } catch (Throwable ignored) { }
        }
        return sLastOverlay.get();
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
