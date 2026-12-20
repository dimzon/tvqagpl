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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Редактор назначений: кнопка пульта и три вида нажатий (короткое/долгое/двойное),
 * каждому виду назначается действие или запуск приложения. Выбор — кнопки-циклы
 * (тап — шаг на одну позицию), детерминированные и с пульта, и по adb.
 * Здесь же — тумблер встроенного HTTP API-сервера (порт 7878).
 */
public final class MainActivity extends Activity {

    private static final String TAG = "tvQaGPL";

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
    /** Индексы выбора для видов нажатия: 0 — «—», далее Action, затем приложения. */
    private final int[] kindSel = new int[Mappings.Press.values().length];
    private List<MappingAction> catalog;

    private Button keyButton;
    private final Button[] kindButtons = new Button[Mappings.Press.values().length];
    private LinearLayout mappingsBox;
    private TextView status;
    private Button httpButton;
    private HttpApiServer httpServer;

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

        httpButton = new Button(this);
        httpButton.setAllCaps(false);
        httpButton.setOnClickListener(v -> toggleHttp());
        root.addView(httpButton, margin());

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

        String[] kindTitles = {
                getString(R.string.kind_click),
                getString(R.string.kind_long),
                getString(R.string.kind_double),
        };
        for (int i = 0; i < kindButtons.length; i++) {
            final int idx = i;
            kindButtons[i] = new Button(this);
            kindButtons[i].setAllCaps(false);
            kindButtons[i].setOnClickListener(v -> {
                kindSel[idx] = (kindSel[idx] + 1) % catalog().size();
                kindButtons[idx].setText(kindButtonText(idx, kindTitles[idx]));
            });
            root.addView(kindButtons[i], margin());
        }

        Button add = new Button(this);
        add.setText(R.string.add_mapping);
        add.setOnClickListener(v -> addMapping());
        root.addView(add, margin());

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyIntentEdits(intent);
        refresh();
    }

    /** Intent-API: add_key/add_press/add_action/add_app, remove_key. */
    private void applyIntentEdits(Intent in) {
        if (in == null) return;
        if (in.hasExtra("remove_key")) {
            int rk = in.getIntExtra("remove_key", 0);
            Mappings.removeAll(this, rk);
            Log.d(TAG, "intent edit: remove key=" + rk);
        }
        int addKey = in.getIntExtra("add_key", -1);
        if (addKey < 0) return;
        String press = in.getStringExtra("add_press");
        Mappings.Press p = Mappings.Press.CLICK;
        if ("long".equals(press)) p = Mappings.Press.LONG;
        else if ("double".equals(press)) p = Mappings.Press.DOUBLE;
        String action = in.getStringExtra("add_action");
        String app = in.getStringExtra("add_app");
        if (action != null) {
            Mappings.put(this, addKey, p, MappingAction.parse(action));
            Log.d(TAG, "intent edit: add key=" + addKey + " press=" + p + " action=" + action);
        } else if (app != null) {
            Mappings.put(this, addKey, p, MappingAction.app(app));
            Log.d(TAG, "intent edit: add key=" + addKey + " press=" + p + " app=" + app);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onDestroy() {
        if (httpServer != null) httpServer.stop();
        super.onDestroy();
    }

    private LinearLayout.LayoutParams margin() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int m = (int) (getResources().getDisplayMetrics().density * 8);
        lp.setMargins(0, m, 0, m);
        return lp;
    }

    /** Каталог вариантов назначения: «—», все Action, все launchable-приложения. */
    private List<MappingAction> catalog() {
        if (catalog != null) return catalog;
        List<MappingAction> out = new ArrayList<>();
        out.add(MappingAction.of(Action.NONE));
        for (Action a : Action.values()) out.add(MappingAction.of(a));
        for (android.content.pm.ResolveInfo ri : AppLauncher.launchable(this)) {
            out.add(MappingAction.app(ri.activityInfo.packageName));
        }
        catalog = out;
        return out;
    }

    private String keyButtonText() {
        return getString(R.string.editor_key_from) + " " + keyLabel(SOURCE_KEYCODES[keyIndex]);
    }

    private String kindButtonText(int kindIdx, String kindTitle) {
        int sel = kindSel[kindIdx];
        return kindTitle + " " + (sel == 0 ? "—" : catalog().get(sel).title(this));
    }

    private void refreshEditor() {
        keyButton.setText(keyButtonText());
        String[] kindTitles = {
                getString(R.string.kind_click),
                getString(R.string.kind_long),
                getString(R.string.kind_double),
        };
        for (int i = 0; i < kindButtons.length; i++) {
            kindButtons[i].setText(kindButtonText(i, kindTitles[i]));
        }
    }

    private void refreshHttpButton() {
        boolean on = httpServer != null && httpServer.isRunning();
        httpButton.setText(getString(on ? R.string.http_on : R.string.http_off) + " (7878)");
    }

    private void toggleHttp() {
        if (httpServer == null) httpServer = new HttpApiServer(this);
        try {
            if (httpServer.isRunning()) {
                httpServer.stop();
            } else {
                httpServer.start(HttpApiServer.DEFAULT_PORT);
            }
        } catch (Exception e) {
            Log.d(TAG, "http toggle failed: " + e.getMessage());
        }
        refreshHttpButton();
    }

    private void refresh() {
        refreshEditor();
        refreshHttpButton();
        status.setText(RemapService.isRunning()
                ? R.string.service_status_on
                : R.string.service_status_off);

        mappingsBox.removeAllViews();
        TreeMap<Integer, Mappings.Presses> all = Mappings.all(this);
        if (all.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setGravity(Gravity.CENTER);
            empty.setText("—");
            mappingsBox.addView(empty, margin());
            return;
        }
        for (Map.Entry<Integer, Mappings.Presses> e : all.entrySet()) {
            TextView row = new TextView(this);
            row.setTextSize(15);
            row.setPadding(0, (int) (getResources().getDisplayMetrics().density * 8), 0, 0);
            row.setText(pressesSummary(e.getKey(), e.getValue()));
            row.setOnClickListener(v -> {
                Mappings.removeAll(this, e.getKey());
                refresh();
            });
            mappingsBox.addView(row, margin());
        }
    }

    private String pressesSummary(int keyCode, Mappings.Presses ps) {
        StringBuilder sb = new StringBuilder(keyLabel(keyCode));
        if (ps.click != null) sb.append("\n  короткое → ").append(ps.click.title(this));
        if (ps.longPress != null) sb.append("\n  долгое → ").append(ps.longPress.title(this));
        if (ps.doublePress != null) sb.append("\n  двойное → ").append(ps.doublePress.title(this));
        return sb.toString();
    }

    /** ДОБАВИТЬ: каждый выбранный вид нажатия пишет своё назначение. */
    private void addMapping() {
        int key = SOURCE_KEYCODES[keyIndex];
        boolean any = false;
        if (kindSel[0] > 0) {
            Mappings.put(this, key, Mappings.Press.CLICK, catalog().get(kindSel[0]));
            any = true;
        }
        if (kindSel[1] > 0) {
            Mappings.put(this, key, Mappings.Press.LONG, catalog().get(kindSel[1]));
            any = true;
        }
        if (kindSel[2] > 0) {
            Mappings.put(this, key, Mappings.Press.DOUBLE, catalog().get(kindSel[2]));
            any = true;
        }
        if (any) {
            keyIndex = 0;
            java.util.Arrays.fill(kindSel, 0);
            refresh();
        }
    }

    private static String keyLabel(int keyCode) {
        String s = KeyEvent.keyCodeToString(keyCode);
        return s.startsWith("KEYCODE_") ? s.substring("KEYCODE_".length()) + " (" + keyCode + ")" : s;
    }
}
