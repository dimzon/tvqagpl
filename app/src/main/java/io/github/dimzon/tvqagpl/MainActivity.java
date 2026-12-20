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
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.Map;
import java.util.TreeMap;

/**
 * Редактор назначений «кнопка пульта → действие»: статус службы, переход в системные
 * настройки спецвозможностей, список назначений (тап по строке — удалить) и добавление.
 * Интерфейс собран программно из framework-виджетов, без XML-лейаутов и зависимостей.
 */
public final class MainActivity extends Activity {

    /** Кнопки, которые имеет смысл перехватывать на пульте ТВ-бокса. */
    private static final int[] SOURCE_KEYCODES = {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_APP_SWITCH, KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN,
            KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_PROG_GREEN,
            KeyEvent.KEYCODE_PROG_YELLOW, KeyEvent.KEYCODE_PROG_BLUE,
            KeyEvent.KEYCODE_CAPTIONS, KeyEvent.KEYCODE_GUIDE,
    };

    private Spinner fromKey;
    private Spinner toAction;
    private LinearLayout mappingsBox;
    private TextView status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        int pad = (int) (getResources().getDisplayMetrics().density * 16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        status = new TextView(this);
        status.setTextSize(18);
        root.addView(status);

        Button accessibility = new Button(this);
        accessibility.setText(R.string.open_accessibility_settings);
        accessibility.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        root.addView(accessibility);

        TextView mappingsTitle = new TextView(this);
        mappingsTitle.setText(R.string.mappings_title);
        mappingsTitle.setTextSize(16);
        root.addView(mappingsTitle, margin());

        mappingsBox = new LinearLayout(this);
        mappingsBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(mappingsBox, margin());

        TextView hint = new TextView(this);
        hint.setText(R.string.remove_mapping);
        root.addView(hint, margin());

        LinearLayout editor = new LinearLayout(this);
        editor.setOrientation(LinearLayout.HORIZONTAL);
        fromKey = new Spinner(this);
        toAction = new Spinner(this);
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        editor.addView(fromKey, half);
        editor.addView(toAction, half);
        root.addView(editor, margin());

        ArrayAdapter<String> keyAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, keyLabels());
        keyAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        fromKey.setAdapter(keyAdapter);

        ArrayAdapter<String> actionAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, Action.titles());
        actionAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        toAction.setAdapter(actionAdapter);

        Button add = new Button(this);
        add.setText(R.string.add_mapping);
        add.setOnClickListener(v -> addMapping());
        root.addView(add, margin());

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private LinearLayout.LayoutParams margin() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int m = (int) (getResources().getDisplayMetrics().density * 8);
        lp.setMargins(0, m, 0, m);
        return lp;
    }

    private void refresh() {
        status.setText(RemapService.isRunning()
                ? R.string.service_status_on
                : R.string.service_status_off);

        mappingsBox.removeAllViews();
        TreeMap<Integer, Action> all = Mappings.all(this);
        if (all.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setGravity(Gravity.CENTER);
            empty.setText("—");
            mappingsBox.addView(empty, margin());
            return;
        }
        for (Map.Entry<Integer, Action> e : all.entrySet()) {
            TextView row = new TextView(this);
            row.setTextSize(16);
            row.setPadding(0, (int) (getResources().getDisplayMetrics().density * 8), 0, 0);
            String label = keyLabel(e.getKey());
            row.setText(label + "  →  " + e.getValue().title());
            row.setOnClickListener(v -> {
                Mappings.remove(this, e.getKey());
                refresh();
            });
            mappingsBox.addView(row, margin());
        }
    }

    private void addMapping() {
        int keyCode = SOURCE_KEYCODES[Math.max(0, fromKey.getSelectedItemPosition())];
        Action action = Action.parse(Action.names()[Math.max(0, toAction.getSelectedItemPosition())]);
        Mappings.put(this, keyCode, action);
        refresh();
    }

    private static String keyLabel(int keyCode) {
        String s = KeyEvent.keyCodeToString(keyCode);
        return s.startsWith("KEYCODE_") ? s.substring("KEYCODE_".length()) + " (" + keyCode + ")" : s;
    }

    private static String[] keyLabels() {
        String[] out = new String[SOURCE_KEYCODES.length];
        for (int i = 0; i < SOURCE_KEYCODES.length; i++) out[i] = keyLabel(SOURCE_KEYCODES[i]);
        return out;
    }
}
