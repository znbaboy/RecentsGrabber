package io.github.znbaboy.recentsgrabber;

import android.content.Context;
import android.database.ContentObserver;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

/**
 * The app's settings, as seen from inside the launcher. Fetched from {@link SettingsProvider}
 * when the bottom bar is built, and again each time the app reports a change, so a switch
 * flipped in the app applies at once, without restarting the launcher.
 */
final class Settings {

    private static final Handler sMain = new Handler(Looper.getMainLooper());
    private static volatile Bundle sValues;
    private static ContentObserver sObserver;

    private Settings() { }

    /** Whether a setting is on, with its default until the app's settings have arrived. */
    static boolean on(String key, boolean def) {
        Bundle b = sValues;
        return b == null ? def : b.getBoolean(key, def);
    }

    /** The saved order of a list of keys (see {@link SettingsProvider#order}). */
    static java.util.List<String> order(String key, String[] defaults) {
        Bundle b = sValues;
        return SettingsProvider.order(b == null ? null : b.getString(key), defaults);
    }

    /** Fetches the settings and follows the app's changes from now on. Main thread. */
    static void start(Context ctx) {
        Context app = ctx.getApplicationContext();
        if (sObserver == null) {
            sObserver = new ContentObserver(sMain) {
                @Override
                public void onChange(boolean selfChange) {
                    fetch(app);
                }
            };
            try {
                app.getContentResolver().registerContentObserver(SettingsProvider.URI, true, sObserver);
            } catch (Throwable t) {
                Hook.log("settings observer: " + t);
            }
        }
        fetch(app);
    }

    /** Stops following changes (hot reload). Main thread. */
    static void stop(Context ctx) {
        if (sObserver == null) return;
        try {
            ctx.getApplicationContext().getContentResolver().unregisterContentObserver(sObserver);
        } catch (Throwable ignored) { }
        sObserver = null;
    }

    /** Asks the app for its settings (off the main thread: its process may have to start). */
    private static void fetch(Context app) {
        new Thread(() -> {
            try {
                Bundle b = app.getContentResolver().call(
                        SettingsProvider.URI, SettingsProvider.METHOD_SETTINGS, null, null);
                if (b != null) sMain.post(() -> apply(b));
            } catch (Throwable t) {
                Hook.log("settings: " + t);
            }
        }, "RecentsGrabber-settings").start();
    }

    /** New settings in: pins and the bottom bar follow. Main thread. */
    private static void apply(Bundle b) {
        sValues = b;
        Pins.load(b);
        BottomBar bar = BottomBar.get();
        if (bar != null) bar.apply();
        Pins.refreshChips();  // Pin mark by the name, or not (pin on the card).
        CardPin.refreshAll();
    }
}
