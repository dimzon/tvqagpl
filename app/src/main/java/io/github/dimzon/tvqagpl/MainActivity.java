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
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Map;
import java.util.TreeMap;

/**
 * Редактор назначений «кнопка пульта → действие»: статус службы, переход в системные
 * настройки спецвозможностей, список назначений (тап по строке — удалить) и добавление.
 * Кнопка/действие выбираются кнопками-циклами (тап — шаг на одну позицию) — без попапов,
 * чтобы управление было одинаково надёжным с пульта и по adb. Интерфейс собран
 * программно из framework-виджетов, без XML-лейаутов и зависимостей.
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

    private int keyIndex;
    private int actionIndex;
    private Button keyButton;
    private Button actionButton;
    private LinearLayout mappingsBox;
    private TextView status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        applyIntentEdits(getIntent());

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

        keyButton = new Button(this);
        keyButton.setAllCaps(false);
        keyButton.setOnClickListener(v -> {
            keyIndex = (keyIndex + 1) % SOURCE_KEYCODES.length;
            keyButton.setText(keyButtonText());
        });
        root.addView(keyButton, margin());

        actionButton = new Button(this);
        actionButton.setAllCaps(false);
        actionButton.setOnClickListener(v -> {
            actionIndex = (actionIndex + 1) % Action.values().length;
            actionButton.setText(actionButtonText());
        });
        root.addView(actionButton, margin());

        Button add = new Button(this);
        add.setText(R.string.add_mapping);
        add.setOnClickListener(v -> addMapping());
        root.addView(add, margin());

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);

        refreshEditor();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyIntentEdits(intent);
        refresh();
    }

    /**
     * Intent-API редактирования назначений (для adb и будущих интеграций):
     * add_key (int) + add_action (String = имя Action), remove_key (int).
     */
    private void applyIntentEdits(Intent in) {
        if (in == null) return;
        if (in.hasExtra("remove_key")) {
            int rk = in.getIntExtra("remove_key", 0);
            Mappings.remove(this, rk);
            Log.d("tvQaGPL", "intent edit: remove key=" + rk);
        }
        int addKey = in.getIntExtra("add_key", -1);
        String addAction = in.getStringExtra("add_action");
        if (addKey >= 0 && addAction != null) {
            Mappings.put(this, addKey, Action.parse(addAction));
            Log.d("tvQaGPL", "intent edit: add key=" + addKey + " action=" + addAction);
        }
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

    private String keyButtonText() {
        return getString(R.string.editor_key_from) + " " + keyLabel(SOURCE_KEYCODES[keyIndex]);
    }

    private String actionButtonText() {
        return getString(R.string.editor_action_to) + " " + Action.values()[actionIndex].title();
    }

    private void refreshEditor() {
        keyButton.setText(keyButtonText());
        actionButton.setText(actionButtonText());
    }

    private void refresh() {
        refreshEditor();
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
            row.setText(keyLabel(e.getKey()) + "  →  " + e.getValue().title());
            row.setOnClickListener(v -> {
                Mappings.remove(this, e.getKey());
                refresh();
            });
            mappingsBox.addView(row, margin());
        }
    }

    private void addMapping() {
        Mappings.put(this, SOURCE_KEYCODES[keyIndex], Action.values()[actionIndex]);
        keyIndex = 0;
        actionIndex = 0;
        refresh();
    }

    private static String keyLabel(int keyCode) {
        String s = KeyEvent.keyCodeToString(keyCode);
        return s.startsWith("KEYCODE_") ? s.substring("KEYCODE_".length()) + " (" + keyCode + ")" : s;
    }
}
