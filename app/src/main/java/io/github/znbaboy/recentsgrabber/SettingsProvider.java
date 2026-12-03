package io.github.znbaboy.recentsgrabber;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

/** The hooked launcher reads the popup settings here and reports the module version it runs. */
public class SettingsProvider extends ContentProvider {

    static final String AUTHORITY = Hook.MODULE + ".settings";
    static final Uri URI = Uri.parse("content://" + AUTHORITY);
    static final String METHOD_HELLO = "hello";
    static final String METHOD_SETTINGS = "settings";
    static final String METHOD_ASI = "asi";
    static final String[] KEYS = {"act_copy", "act_select_all", "act_share", "act_search", "act_translate"};

    static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("recents", Context.MODE_PRIVATE);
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
                for (String k : KEYS) out.putBoolean(k, p.getBoolean(k, true));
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
