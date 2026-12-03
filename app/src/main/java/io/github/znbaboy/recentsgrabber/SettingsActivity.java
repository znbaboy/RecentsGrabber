package io.github.znbaboy.recentsgrabber;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** Module status and which actions the recents Select popup shows. */
public class SettingsActivity extends Activity {

    private TextView mStatus;
    private TextView mAsi;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        float dp = getResources().getDisplayMetrics().density;
        int pad = Math.round(20 * dp);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(pad, pad, pad, pad);

        mStatus = text(16);
        mAsi = text(14);
        list.addView(mStatus);
        list.addView(mAsi);

        TextView header = text(14);
        header.setText(R.string.popup_actions);
        header.setTextColor(getColor(android.R.color.system_accent1_400));
        header.setPadding(0, Math.round(24 * dp), 0, Math.round(8 * dp));
        list.addView(header);

        SharedPreferences p = SettingsProvider.prefs(this);
        int[] labels = {R.string.copy, R.string.select_all, R.string.share, R.string.search, R.string.translate};
        for (int i = 0; i < labels.length; i++) {
            String key = SettingsProvider.KEYS[i];
            Switch sw = new Switch(this);
            sw.setText(labels[i]);
            sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            sw.setMinHeight(Math.round(56 * dp));
            sw.setGravity(Gravity.CENTER_VERTICAL);
            sw.setChecked(p.getBoolean(key, true));
            sw.setOnCheckedChangeListener((b, on) -> p.edit().putBoolean(key, on).apply());
            list.addView(sw);
            if (key.equals("act_translate")) {
                TextView hint = text(13);
                hint.setText(R.string.translate_hint);
                hint.setAlpha(0.7f);
                list.addView(hint);
            }
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(list);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        SharedPreferences p = SettingsProvider.prefs(this);
        String running = p.getString("launcher_version", null);
        if (running == null) mStatus.setText(R.string.status_none);
        else if (running.equals(Hook.VERSION)) mStatus.setText(getString(R.string.status_running, running));
        else mStatus.setText(getString(R.string.status_old, running, Hook.VERSION));
        mAsi.setText(p.getBoolean("asi", false) ? R.string.asi_ok : R.string.asi_missing);
        mAsi.setVisibility(running == null ? TextView.GONE : TextView.VISIBLE);
    }

    private TextView text(int sp) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setPadding(0, 0, 0, Math.round(6 * getResources().getDisplayMetrics().density));
        return t;
    }
}
