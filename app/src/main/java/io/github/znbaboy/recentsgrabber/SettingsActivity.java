package io.github.znbaboy.recentsgrabber;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.appbar.CollapsingToolbarLayout;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.materialswitch.MaterialSwitch;

/**
 * The module's settings, in the style of Android's own Settings app (Material 3).
 *
 * <p>Main page: status (module, Android System Intelligence, Google Translate) and links to two
 * sub-pages with switches: which buttons recents shows, and which actions the Select popup
 * offers. The launcher picks up each change at once (see {@link Settings}).
 */
public class SettingsActivity extends AppCompatActivity {

    private static final String EXTRA_PAGE = "page";
    private static final String PAGE_BUTTONS = "buttons";
    private static final String PAGE_ACTIONS = "actions";
    private static final String TRANSLATE = "com.google.android.apps.translate";
    private static final String ASI = "com.google.android.as";

    // Recents buttons: label, description; keys and defaults in SettingsProvider.
    private static final int[][] BUTTONS = {
            {R.string.screenshot, R.string.screenshot_summary},
            {R.string.action_select, R.string.select_summary},
            {R.string.pin, R.string.pin_summary},
            {R.string.clear_all, R.string.clear_all_summary}};
    // Popup actions: label, description; keys in SettingsProvider, all on by default.
    private static final int[][] ACTIONS = {
            {R.string.copy, R.string.copy_summary},
            {R.string.select_all, R.string.select_all_summary},
            {R.string.share, R.string.share_summary},
            {R.string.search, R.string.search_summary},
            {R.string.translate, R.string.translate_summary}};

    // Main page rows refreshed in onResume.
    private View mModuleRow, mAsiRow, mTranslateRow, mButtonsRow, mActionsRow;

    @Override
    protected void onCreate(Bundle state) {
        EdgeToEdge.enable(this);
        super.onCreate(state);
        setContentView(R.layout.activity_settings);
        LinearLayout list = findViewById(R.id.list);
        // Room for the gesture bar under the last group.
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.scroll), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, 0, bars.right, bars.bottom);
            return insets;
        });

        String page = getIntent().getStringExtra(EXTRA_PAGE);
        CollapsingToolbarLayout collapsing = findViewById(R.id.collapsing);
        if (PAGE_BUTTONS.equals(page)) {
            showBack(collapsing, R.string.bottom_buttons);
            group(list, toggles(list, BUTTONS, SettingsProvider.BUTTONS, SettingsProvider.BUTTON_DEFAULTS));
        } else if (PAGE_ACTIONS.equals(page)) {
            showBack(collapsing, R.string.popup_actions);
            boolean[] allOn = new boolean[ACTIONS.length];
            java.util.Arrays.fill(allOn, true);
            group(list, toggles(list, ACTIONS, SettingsProvider.ACTIONS, allOn));
        } else {
            collapsing.setTitle(getString(R.string.module_name));
            buildMain(list);
        }
    }

    private void buildMain(LinearLayout list) {
        list.addView(header(R.string.status));
        mModuleRow = row(list, R.string.status_module, 0);
        mAsiRow = row(list, R.string.status_asi, 0);
        mTranslateRow = row(list, R.string.status_translate, 0);
        group(list, mModuleRow, mAsiRow, mTranslateRow);

        list.addView(header(R.string.settings));
        mButtonsRow = link(list, R.string.bottom_buttons, PAGE_BUTTONS);
        mActionsRow = link(list, R.string.popup_actions, PAGE_ACTIONS);
        group(list, mButtonsRow, mActionsRow);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mModuleRow == null) return;  // A sub-page.
        SharedPreferences p = SettingsProvider.prefs(this);

        // Module and ASI: reported by the launcher when its bottom bar is created.
        String running = p.getString("launcher_version", null);
        boolean current = Hook.VERSION.equals(running);
        if (running == null) summary(mModuleRow, getString(R.string.status_none));
        else if (current) summary(mModuleRow, getString(R.string.status_running, running));
        else summary(mModuleRow, getString(R.string.status_old, running, Hook.VERSION));
        statusIcon(mModuleRow, current);
        // ASI: installed, and named as the system's content suggestions service. Only the
        // launcher may ask whether that service is actually on; once it has, its answer counts.
        int asi;
        if (!installed(ASI)) asi = R.string.asi_not_installed;
        else if (!isSuggestionsService(ASI)) asi = R.string.asi_not_service;
        else if (running != null && !p.getBoolean("asi", false)) asi = R.string.asi_missing;
        else asi = R.string.asi_ok;
        summary(mAsiRow, getString(asi));
        statusIcon(mAsiRow, asi == R.string.asi_ok);
        // Not installed: tap to get it (the other cases are system setup, nothing to open).
        boolean getAsi = asi == R.string.asi_not_installed;
        mAsiRow.setOnClickListener(getAsi ? v -> openStore(ASI) : null);
        mAsiRow.setClickable(getAsi);

        // Google Translate: needed for the Translate action. Tap to get it when missing.
        boolean translate = installed(TRANSLATE);
        summary(mTranslateRow, getString(translate ? R.string.translate_ok : R.string.translate_missing));
        statusIcon(mTranslateRow, translate);
        mTranslateRow.setOnClickListener(translate ? null : v -> openStore(TRANSLATE));
        mTranslateRow.setClickable(!translate);

        // Sub-page links list what's on.
        summary(mButtonsRow, enabled(BUTTONS, SettingsProvider.BUTTONS, SettingsProvider.BUTTON_DEFAULTS));
        boolean[] allOn = new boolean[ACTIONS.length];
        java.util.Arrays.fill(allOn, true);
        summary(mActionsRow, enabled(ACTIONS, SettingsProvider.ACTIONS, allOn));
    }

    // ---- Helpers ------------------------------------------------------------------------------

    /** Sub-page: its title and a back arrow. */
    private void showBack(CollapsingToolbarLayout collapsing, int title) {
        collapsing.setTitle(getString(title));
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationContentDescription(R.string.back);
        toolbar.setNavigationOnClickListener(v -> finish());
    }

    /** "Select, Clear all": the labels of the switches that are on. */
    private String enabled(int[][] labels, String[] keys, boolean[] defaults) {
        SharedPreferences p = SettingsProvider.prefs(this);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < keys.length; i++) {
            if (!p.getBoolean(keys[i], defaults[i])) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(getString(labels[i][0]));
        }
        return sb.length() > 0 ? sb.toString() : getString(R.string.none_on);
    }

    private boolean installed(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Whether the system's content suggestions service (config) belongs to this package. */
    private static boolean isSuggestionsService(String pkg) {
        try {
            android.content.res.Resources sys = android.content.res.Resources.getSystem();
            @android.annotation.SuppressLint("DiscouragedApi")
            int id = sys.getIdentifier("config_defaultContentSuggestionsService", "string", "android");
            if (id == 0) return false;
            String service = sys.getString(id);
            return service.startsWith(pkg + "/");
        } catch (Exception e) {
            return false;
        }
    }

    /** The app's store page (Play Store, or whatever handles market links), else the web. */
    private void openStore(String pkg) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg)));
        } catch (Exception e) {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=" + pkg)));
        }
    }

    private static void summary(View row, CharSequence text) {
        ((TextView) row.findViewById(R.id.summary)).setText(text);
    }

    /** ✓ in the accent colour or ⚠ in the error colour. */
    private void statusIcon(View row, boolean ok) {
        ImageView icon = row.findViewById(R.id.icon);
        icon.setVisibility(View.VISIBLE);
        icon.setImageResource(ok ? R.drawable.ic_status_ok : R.drawable.ic_status_warn);
        icon.setImageTintList(ColorStateList.valueOf(MaterialColors.getColor(icon,
                ok ? androidx.appcompat.R.attr.colorPrimary : androidx.appcompat.R.attr.colorError)));
    }

    // ---- Building blocks ------------------------------------------------------------------

    /** A section title above a group. */
    private TextView header(int text) {
        float dp = getResources().getDisplayMetrics().density;
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge);
        t.setTextColor(MaterialColors.getColor(t, androidx.appcompat.R.attr.colorPrimary));
        t.setPadding(Math.round(20 * dp), Math.round(24 * dp), 0, Math.round(10 * dp));
        return t;
    }

    /** A row with a title and description. */
    private View row(ViewGroup list, int title, int summary) {
        View row = LayoutInflater.from(this).inflate(R.layout.item_setting, list, false);
        ((TextView) row.findViewById(R.id.title)).setText(title);
        if (summary != 0) ((TextView) row.findViewById(R.id.summary)).setText(summary);
        return row;
    }

    /** A row that opens a sub-page. */
    private View link(ViewGroup list, int title, String page) {
        View row = row(list, title, 0);
        row.findViewById(R.id.chevron).setVisibility(View.VISIBLE);
        row.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)
                .putExtra(EXTRA_PAGE, page)));
        return row;
    }

    /** Rows with switches; tapping anywhere on a row flips its switch. */
    private View[] toggles(ViewGroup list, int[][] labels, String[] keys, boolean[] defaults) {
        SharedPreferences p = SettingsProvider.prefs(this);
        View[] rows = new View[keys.length];
        for (int i = 0; i < keys.length; i++) {
            String key = keys[i];
            View row = row(list, labels[i][0], labels[i][1]);
            MaterialSwitch sw = row.findViewById(R.id.toggle);
            sw.setVisibility(View.VISIBLE);
            sw.setChecked(p.getBoolean(key, defaults[i]));
            sw.setOnCheckedChangeListener((b, on) -> {
                p.edit().putBoolean(key, on).apply();
                // The launcher listens for this and applies the change right away.
                getContentResolver().notifyChange(SettingsProvider.URI, null);
            });
            row.setOnClickListener(v -> sw.toggle());
            rows[i] = row;
        }
        return rows;
    }

    /**
     * Rows as one group, like Android 16's Settings: separate rounded tiles with a small gap,
     * large corners on the outside of the group and small ones between rows.
     */
    private void group(LinearLayout list, View... rows) {
        float dp = getResources().getDisplayMetrics().density;
        float outer = 24 * dp, inner = 4 * dp;
        int color = MaterialColors.getColor(list, com.google.android.material.R.attr.colorSurfaceContainer);
        for (int i = 0; i < rows.length; i++) {
            float top = i == 0 ? outer : inner;
            float bottom = i == rows.length - 1 ? outer : inner;
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(color);
            bg.setCornerRadii(new float[]{top, top, top, top, bottom, bottom, bottom, bottom});
            View row = rows[i];
            // The tile behind, the row's own ripple on top (clipped to the tile's shape).
            row.setBackground(new LayerDrawable(new Drawable[]{bg, row.getBackground()}));
            row.setClipToOutline(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.topMargin = Math.round(2 * dp);
            list.addView(row, lp);
        }
    }
}
