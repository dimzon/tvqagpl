/* tvQaGPL — свободный ремаппер кнопок пульта для Android TV.
 * Copyright (C) 2026 Dmitry Alexandrov
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package io.github.dimzon.tvqagpl;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Настройки режима мыши: каждая строка — кнопка-цикл (тап или OK с пульта
 * перебирает значения), как и редактор назначений. Значения лежат в общих
 * настройках и читаются {@link MouseMode} на лету — службу перезапускать не нужно.
 */
public final class MouseSettingsActivity extends Activity {
    private SharedPreferences prefs;
    private final List<Runnable> refreshers = new ArrayList<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        int pad = (int) (getResources().getDisplayMetrics().density * 16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText(R.string.mouse_settings_title);
        title.setTextSize(18);
        root.addView(title, margin());

        addToggle(root, R.string.ms_arrow, MouseMode.PREF_ARROW, false);
        addToggle(root, R.string.ms_accel, MouseMode.PREF_ACCEL, true);
        addToggle(root, R.string.ms_swipe_double, MouseMode.PREF_SWIPE_DOUBLE, true);
        addToggle(root, R.string.ms_edge_swipe, MouseMode.PREF_EDGE, false);
        addToggle(root, R.string.ms_invert, MouseMode.PREF_INVERT, false);
        addToggle(root, R.string.ms_close_launch, MouseMode.PREF_CLOSE_LAUNCH, false);
        addToggle(root, R.string.ms_after_power, MouseMode.PREF_AFTER_POWER, false);
        addCycle(root, R.string.ms_speed, MouseMode.PREF_SPEED, 1, 10, 3, 1);
        addCycle(root, R.string.ms_step, MouseMode.PREF_STEP, 5, 80, 20, 5);
        addCycle(root, R.string.ms_edge_threshold, MouseMode.PREF_EDGE_THRESHOLD, 1, 20, 3, 1);
        addCycle(root, R.string.ms_swipe_ms, MouseMode.PREF_SWIPE_MS, 50, 200, 120, 10);
        addInput(root);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshAll();
    }

    private LinearLayout.LayoutParams margin() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int m = (int) (getResources().getDisplayMetrics().density * 8);
        lp.setMargins(0, m, 0, m);
        return lp;
    }

    /** Тумблер: вкл/выкл. */
    private void addToggle(LinearLayout root, int titleId, String key, boolean def) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setOnClickListener(v -> {
            prefs.edit().putBoolean(key, !prefs.getBoolean(key, def)).apply();
            refreshAll();
        });
        root.addView(b, margin());
        refreshers.add(() -> b.setText(getString(titleId, getString(prefs.getBoolean(key, def)
                ? R.string.mouse_on_word : R.string.mouse_off_word))));
    }

    /** Числовой параметр: перебор по кругу от min до max с шагом. */
    private void addCycle(LinearLayout root, int titleId, String key, int min, int max, int def, int step) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setOnClickListener(v -> {
            int cur = prefs.getInt(key, def);
            prefs.edit().putInt(key, cur + step > max ? min : cur + step).apply();
            refreshAll();
        });
        root.addView(b, margin());
        refreshers.add(() -> b.setText(getString(titleId, prefs.getInt(key, def))));
    }

    /** Канал касаний: авто / жесты спецвозможностей / shell. */
    private void addInput(LinearLayout root) {
        final String[] values = {"auto", "gestures", "shell", "adb"};
        final int[] names = {R.string.ms_input_auto, R.string.ms_input_gestures,
                R.string.ms_input_shell, R.string.ms_input_adb};
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setOnClickListener(v -> {
            prefs.edit().putString(MouseMode.PREF_INPUT, values[(inputIndex(values) + 1) % values.length]).apply();
            refreshAll();
        });
        root.addView(b, margin());
        refreshers.add(() -> b.setText(getString(R.string.ms_input, getString(names[inputIndex(values)]))));
    }

    private int inputIndex(String[] values) {
        String cur = MouseMode.inputMode(this);
        for (int k = 0; k < values.length; k++) {
            if (values[k].equals(cur)) return k;
        }
        return 0;
    }

    private void refreshAll() {
        for (Runnable r : refreshers) r.run();
    }
}
