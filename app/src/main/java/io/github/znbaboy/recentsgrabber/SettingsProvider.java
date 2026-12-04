package io.github.znbaboy.recentsgrabber;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

/**
 * The hooked launcher reads its settings here (popup actions, bottom buttons, pinned apps),
 * saves pins, and reports the module version it runs. The app announces changes on {@link #URI}
 * so the launcher applies them at once.
 */
public class SettingsProvider extends ContentProvider {

    static final String AUTHORITY = Hook.MODULE + ".settings";
    static final Uri URI = Uri.parse("content://" + AUTHORITY);
    static final String METHOD_HELLO = "hello";
    static final String METHOD_SETTINGS = "settings";
    static final String METHOD_ASI = "asi";
    /** Pins (extras non-null) or unpins (extras null) the "package:userId" in arg. */
    static final String METHOD_PIN = "pin";
    static final String KEY_PINNED = "pinned";

    /** Popup actions: all on by default. */
    static final String[] ACTIONS = {"act_copy", "act_select_all", "act_share", "act_search", "act_translate"};
    /** Bottom buttons and their defaults: [Select] [Clear all], like Pixel Launcher. */
    static final String[] BUTTONS = {BottomBar.BTN_SCREENSHOT, BottomBar.BTN_SELECT,
            BottomBar.BTN_PIN, BottomBar.BTN_CLEAR_ALL};
    static final boolean[] BUTTON_DEFAULTS = {false, true, false, true};
    /** Show Pin as a button on each card (top right) instead of in the bottom bar. */
    static final String PIN_ON_CARD = "pin_on_card";
    /** The order of the bottom buttons / popup actions: their keys, comma-separated. */
    static final String ORDER_BUTTONS = "order_buttons";
    static final String ORDER_ACTIONS = "order_actions";

    static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("recents", Context.MODE_PRIVATE);
    }

    /**
     * Keys in the saved order: unknown keys dropped, keys missing from it (say, added in a later
     * version) appended in their default order.
     */
    static java.util.List<String> order(String saved, String[] defaults) {
        java.util.List<String> known = java.util.Arrays.asList(defaults);
        java.util.List<String> out = new java.util.ArrayList<>();
        if (saved != null) {
            for (String k : saved.split(",")) {
                if (known.contains(k) && !out.contains(k)) out.add(k);
            }
        }
        for (String k : defaults) if (!out.contains(k)) out.add(k);
        return out;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (!callerAllowed()) return null;
        Context ctx = getContext();
        if (ctx == null) return null;
        SharedPreferences p = prefs(ctx);
        Bundle out = new Bundle();
        switch (method) {
            case METHOD_HELLO:
                p.edit().putString("launcher_version", arg).apply();
                return out;
            case METHOD_ASI:
                p.edit().putBoolean("asi", "1".equals(arg)).apply();
                return out;
            case METHOD_SETTINGS:
                for (String k : ACTIONS) out.putBoolean(k, p.getBoolean(k, true));
                for (int i = 0; i < BUTTONS.length; i++) {
                    out.putBoolean(BUTTONS[i], p.getBoolean(BUTTONS[i], BUTTON_DEFAULTS[i]));
                }
                out.putBoolean(PIN_ON_CARD, p.getBoolean(PIN_ON_CARD, false));
                out.putString(ORDER_BUTTONS, p.getString(ORDER_BUTTONS, null));
                out.putString(ORDER_ACTIONS, p.getString(ORDER_ACTIONS, null));
                out.putStringArrayList(KEY_PINNED,
                        new java.util.ArrayList<>(p.getStringSet(KEY_PINNED, java.util.Collections.emptySet())));
                return out;
            case METHOD_PIN:
                if (arg == null) return null;
                java.util.Set<String> pinned = new java.util.HashSet<>(
                        p.getStringSet(KEY_PINNED, java.util.Collections.emptySet()));
                if (extras != null) pinned.add(arg);
                else pinned.remove(arg);
                p.edit().putStringSet(KEY_PINNED, pinned).apply();
                return out;
            default:
                return null;
        }
    }

    /** Only the launcher (and this app) may talk to the provider. */
    private boolean callerAllowed() {
        Context ctx = getContext();
        if (ctx == null) return false;
        String[] pkgs = ctx.getPackageManager().getPackagesForUid(Binder.getCallingUid());
        if (pkgs == null) return false;
        for (String p : pkgs) {
            if (p.equals("com.android.launcher3") || p.equals(ctx.getPackageName())) return true;
        }
        return false;
    }

    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String s, String[] a) { return 0; }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
}
