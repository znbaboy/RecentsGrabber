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
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.CollapsingToolbarLayout;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.materialswitch.MaterialSwitch;

/**
 * The module's settings, in the style of Android's own Settings app (Material 3).
 *
 * <p>Main page: status (module, Android System Intelligence, Google Translate) and links to two
 * sub-pages with switches that can be dragged into order: which buttons recents shows (and where
 * Pin goes), and which actions the Select popup offers. The launcher picks up each change at once (see {@link Settings}).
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
            reorderable(list, BUTTONS, SettingsProvider.BUTTONS, SettingsProvider.BUTTON_DEFAULTS,
                    SettingsProvider.ORDER_BUTTONS);
            list.addView(header(R.string.pin_place));
            group(list, toggle(list, R.string.pin_on_card, R.string.pin_on_card_summary,
                    SettingsProvider.PIN_ON_CARD, false));
        } else if (PAGE_ACTIONS.equals(page)) {
            showBack(collapsing, R.string.popup_actions);
            boolean[] allOn = new boolean[ACTIONS.length];
            java.util.Arrays.fill(allOn, true);
            reorderable(list, ACTIONS, SettingsProvider.ACTIONS, allOn, SettingsProvider.ORDER_ACTIONS);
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
        summary(mButtonsRow, enabled(BUTTONS, SettingsProvider.BUTTONS,
                SettingsProvider.BUTTON_DEFAULTS, SettingsProvider.ORDER_BUTTONS));
        boolean[] allOn = new boolean[ACTIONS.length];
        java.util.Arrays.fill(allOn, true);
        summary(mActionsRow, enabled(ACTIONS, SettingsProvider.ACTIONS, allOn,
                SettingsProvider.ORDER_ACTIONS));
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

    /** "Select, Clear all": the labels of the switches that are on, in their saved order. */
    private String enabled(int[][] labels, String[] keys, boolean[] defaults, String orderKey) {
        SharedPreferences p = SettingsProvider.prefs(this);
        java.util.List<String> keyList = java.util.Arrays.asList(keys);
        StringBuilder sb = new StringBuilder();
        for (String key : SettingsProvider.order(p.getString(orderKey, null), keys)) {
            int i = keyList.indexOf(key);
            if (!p.getBoolean(key, defaults[i])) continue;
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

    /** A row with a switch for a boolean setting; tapping anywhere on it flips the switch. */
    private View toggle(ViewGroup list, int title, int summary, String key, boolean def) {
        View row = row(list, title, summary);
        bindSwitch(row, key, def);
        return row;
    }

    private void bindSwitch(View row, String key, boolean def) {
        SharedPreferences p = SettingsProvider.prefs(this);
        MaterialSwitch sw = row.findViewById(R.id.toggle);
        sw.setVisibility(View.VISIBLE);
        sw.setOnCheckedChangeListener(null);
        sw.setChecked(p.getBoolean(key, def));
        sw.setOnCheckedChangeListener((b, on) -> {
            p.edit().putBoolean(key, on).apply();
            changed();
        });
        row.setOnClickListener(v -> sw.toggle());
    }

    /** The launcher listens for this and applies the change right away. */
    private void changed() {
        getContentResolver().notifyChange(SettingsProvider.URI, null);
    }

    /**
     * Switch rows that can be dragged into a new order by their handle (or a long-press). The
     * order is saved as soon as a row is dropped.
     */
    private void reorderable(LinearLayout list, int[][] labels, String[] keys, boolean[] defaults,
            String orderKey) {
        SharedPreferences p = SettingsProvider.prefs(this);
        java.util.List<String> keyList = java.util.Arrays.asList(keys);
        java.util.List<String> order = new java.util.ArrayList<>(
                SettingsProvider.order(p.getString(orderKey, null), keys));
        float dp = getResources().getDisplayMetrics().density;

        RecyclerView rv = new RecyclerView(this);
        rv.setLayoutManager(new LinearLayoutManager(this));
        rv.setNestedScrollingEnabled(false);
        rv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        rv.addItemDecoration(new RecyclerView.ItemDecoration() {
            @Override
            public void getItemOffsets(@NonNull android.graphics.Rect out, @NonNull View view,
                    @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
                out.top = parent.getChildAdapterPosition(view) > 0 ? Math.round(2 * dp) : 0;
            }
        });
        ItemTouchHelper[] helper = new ItemTouchHelper[1];
        RecyclerView.Adapter<RecyclerView.ViewHolder> adapter = new RecyclerView.Adapter<>() {
            @NonNull
            @Override
            public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
                View row = LayoutInflater.from(parent.getContext())
                        .inflate(R.layout.item_setting, parent, false);
                row.setTag(row.getBackground());  // The ripple, kept for tile().
                return new RecyclerView.ViewHolder(row) { };
            }

            @android.annotation.SuppressLint("ClickableViewAccessibility")
            @Override
            public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
                View row = holder.itemView;
                String key = order.get(position);
                int i = keyList.indexOf(key);
                ((TextView) row.findViewById(R.id.title)).setText(labels[i][0]);
                ((TextView) row.findViewById(R.id.summary)).setText(labels[i][1]);
                bindSwitch(row, key, defaults[i]);
                View handle = row.findViewById(R.id.handle);
                handle.setVisibility(View.VISIBLE);
                handle.setOnTouchListener((v, e) -> {
                    if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                        helper[0].startDrag(holder);
                    }
                    return false;
                });
                tile(row, position, order.size());
            }

            @Override
            public int getItemCount() {
                return order.size();
            }
        };
        helper[0] = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(
                ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
            @Override
            public boolean onMove(@NonNull RecyclerView r, @NonNull RecyclerView.ViewHolder from,
                    @NonNull RecyclerView.ViewHolder to) {
                int a = from.getBindingAdapterPosition(), b = to.getBindingAdapterPosition();
                java.util.Collections.swap(order, a, b);
                adapter.notifyItemMoved(a, b);
                return true;
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder holder, int direction) { }

            @android.annotation.SuppressLint("NotifyDataSetChanged")
            @Override
            public void clearView(@NonNull RecyclerView r, @NonNull RecyclerView.ViewHolder holder) {
                super.clearView(r, holder);
                // Dropped: save the order, and round the corners for the rows' new places.
                p.edit().putString(orderKey, String.join(",", order)).apply();
                changed();
                adapter.notifyDataSetChanged();
            }
        });
        helper[0].attachToRecyclerView(rv);
        rv.setAdapter(adapter);
        list.addView(rv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView hint = new TextView(this);
        hint.setText(R.string.reorder_hint);
        hint.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall);
        hint.setTextColor(MaterialColors.getColor(hint, com.google.android.material.R.attr.colorOnSurfaceVariant));
        hint.setPadding(Math.round(20 * dp), Math.round(10 * dp), Math.round(20 * dp), 0);
        list.addView(hint);
    }

    /**
     * Rows as one group, like Android 16's Settings: separate rounded tiles with a small gap,
     * large corners on the outside of the group and small ones between rows.
     */
    private void group(LinearLayout list, View... rows) {
        float dp = getResources().getDisplayMetrics().density;
        for (int i = 0; i < rows.length; i++) {
            View row = rows[i];
            row.setTag(row.getBackground());
            tile(row, i, rows.length);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.topMargin = Math.round(2 * dp);
            list.addView(row, lp);
        }
    }

    /** A row's rounded tile for its place in a group (the row's ripple kept on top). */
    private void tile(View row, int index, int count) {
        float dp = getResources().getDisplayMetrics().density;
        float outer = 24 * dp, inner = 4 * dp;
        float top = index == 0 ? outer : inner;
        float bottom = index == count - 1 ? outer : inner;
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(MaterialColors.getColor(row, com.google.android.material.R.attr.colorSurfaceContainer));
        bg.setCornerRadii(new float[]{top, top, top, top, bottom, bottom, bottom, bottom});
        Drawable ripple = (Drawable) row.getTag();
        row.setBackground(ripple != null ? new LayerDrawable(new Drawable[]{bg, ripple}) : bg);
        row.setClipToOutline(true);
    }
}
