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


    private int keyIndex;
    /** Индексы выбора для видов нажатия: 0 — «—», далее Action, затем приложения. */
    private final int[] kindSel = new int[Mappings.Press.values().length];
    private List<MappingAction> catalog;

    private Button keyButton;
    private final Button[] kindButtons = new Button[Mappings.Press.values().length];
    private LinearLayout mappingsBox;
    private TextView status;
    private Button httpButton;
    private Button imeButton;
    private Button mouseButton;
    private Button mouseSettingsButton;
    private TextView cursorProbeText;
    private Button sleepButton;
    private int sleepIndex;
    private static final int[] SLEEP_MINUTES = {0, 1, 5, 15, 30, 60};

    /** Служба и сервер поднимаются асинхронно — статусы обновляются раз в секунду. */
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable uiTick = new Runnable() {
        @Override
        public void run() {
            refreshStatus();
            ui.postDelayed(this, 1000);
        }
    };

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

        // Поле для живой проверки IME-моста (/text с юникодом) по adb.
        android.widget.EditText imeProbe = new android.widget.EditText(this);
        imeProbe.setHint(R.string.ime_probe_hint);
        imeProbe.setFocusableInTouchMode(true);
        imeProbe.requestFocus();
        root.addView(imeProbe, margin());

        Button accessibility = new Button(this);
        accessibility.setText(R.string.open_accessibility_settings);
        accessibility.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        root.addView(accessibility);

        httpButton = new Button(this);
        httpButton.setAllCaps(false);
        httpButton.setOnClickListener(v -> toggleHttp());
        root.addView(httpButton, margin());

        imeButton = new Button(this);
        imeButton.setAllCaps(false);
        imeButton.setOnClickListener(v -> toggleIme());
        root.addView(imeButton, margin());

        mouseButton = new Button(this);
        mouseButton.setAllCaps(false);
        mouseButton.setOnClickListener(v -> {
            if (RemapService.isRunning()) RemapService.mouseSet(null, false);
            else android.widget.Toast.makeText(this, R.string.service_status_off,
                    android.widget.Toast.LENGTH_SHORT).show();
            refreshStatus();
        });
        root.addView(mouseButton, margin());

        mouseSettingsButton = new Button(this);
        mouseSettingsButton.setAllCaps(false);
        mouseSettingsButton.setText(R.string.mouse_settings);
        mouseSettingsButton.setOnClickListener(v -> startActivity(new Intent(this, MouseSettingsActivity.class)));
        root.addView(mouseSettingsButton, margin());

        // Поле проверки курсора: тап по шкале переставляет ползунок, удержание OK ведёт его.
        cursorProbeText = new TextView(this);
        cursorProbeText.setTooltipText(getString(R.string.mouse_probe_tip));
        root.addView(cursorProbeText);
        android.widget.SeekBar cursorProbe = new android.widget.SeekBar(this);
        cursorProbe.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(android.widget.SeekBar bar, int progress, boolean fromUser) {
                cursorProbeText.setText(getString(R.string.mouse_probe, progress));
            }

            @Override
            public void onStartTrackingTouch(android.widget.SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(android.widget.SeekBar bar) {
            }
        });
        root.addView(cursorProbe, margin());

        sleepButton = new Button(this);
        sleepButton.setAllCaps(false);
        sleepButton.setOnClickListener(v -> {
            sleepIndex = (sleepIndex + 1) % SLEEP_MINUTES.length;
            SleepTimer.set(this, SLEEP_MINUTES[sleepIndex]);
            sleepButton.setText(sleepButtonText());
        });
        root.addView(sleepButton, margin());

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
            keyIndex = (keyIndex + 1) % KeyCatalog.SOURCE_KEYCODES.length;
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

        Button labelButton = new Button(this);
        labelButton.setAllCaps(false);
        labelButton.setText(R.string.editor_label_button);
        labelButton.setOnClickListener(v -> editLabelDialog());
        root.addView(labelButton, margin());

        Button iconButton = new Button(this);
        iconButton.setAllCaps(false);
        iconButton.setText(R.string.editor_icon_button);
        iconButton.setOnClickListener(v -> editIconDialog());
        root.addView(iconButton, margin());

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

    /** Диалог правки Label первого назначения выбранной кнопки (IME). */
    private void editLabelDialog() {
        int key = KeyCatalog.SOURCE_KEYCODES[keyIndex];
        Mappings.Press press = kindSel[0] > 0 ? Mappings.Press.CLICK
                : kindSel[1] > 0 ? Mappings.Press.LONG
                : kindSel[2] > 0 ? Mappings.Press.DOUBLE
                : Mappings.Press.CLICK;
        if (Mappings.entries(this, key, press).isEmpty()) {
            android.widget.Toast.makeText(this, R.string.editor_need_mapping,
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        final android.widget.EditText input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setText(Mappings.labelOf(this, key, press));
        input.setSelection(input.getText().length());
        new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.editor_label_title, keyLabel(key)))
                .setView(input)
                .setPositiveButton(R.string.common_ok, (d, w) -> {
                    Mappings.setLabel(this, key, press,
                            input.getText().toString().trim());
                    refresh();
                })
                .setNegativeButton(R.string.common_cancel, null)
                .show();
    }

    /** Диалог правки Icon первого назначения (имя PNG из icons/; пусто — убрать). */
    private void editIconDialog() {
        int key = KeyCatalog.SOURCE_KEYCODES[keyIndex];
        Mappings.Press press = kindSel[0] > 0 ? Mappings.Press.CLICK
                : kindSel[1] > 0 ? Mappings.Press.LONG
                : kindSel[2] > 0 ? Mappings.Press.DOUBLE
                : Mappings.Press.CLICK;
        java.util.List<Mappings.Entry> list = Mappings.entries(this, key, press);
        if (list.isEmpty()) {
            android.widget.Toast.makeText(this,
                    "Сначала назначьте действие на кнопку",
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        final String slot = list.get(0).spec;
        final android.widget.EditText input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setHint(R.string.editor_icon_hint);
        String cur = ActionIcons.nameOf(this, slot);
        input.setText(cur == null ? "" : cur);
        input.setSelection(input.getText().length());
        new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.editor_icon_title, keyLabel(key)))
                .setView(input)
                .setPositiveButton(R.string.common_ok, (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) ActionIcons.clear(this, slot);
                    else ActionIcons.set(this, slot, name);
                })
                .setNegativeButton(R.string.common_cancel, null)
                .show();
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
        ui.post(uiTick);
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(uiTick);
        super.onPause();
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
        return getString(R.string.editor_key_from) + " " + keyLabel(KeyCatalog.SOURCE_KEYCODES[keyIndex]);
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

    private String sleepButtonText() {
        int min = SLEEP_MINUTES[sleepIndex];
        return getString(R.string.sleep_timer) + ": " + (min == 0 ? "выкл" : min + " мин");
    }

    private void refreshHttpButton() {
        boolean on = HttpApiServer.shared(this).isRunning();
        httpButton.setText(getString(on ? R.string.http_on : R.string.http_off)
                + " (" + HttpApiServer.port(this) + ")");
    }

    private void toggleHttp() {
        HttpApiServer server = HttpApiServer.shared(this);
        try {
            if (server.isRunning()) {
                server.stop();
                getSharedPreferences("settings", MODE_PRIVATE).edit()
                        .putBoolean("http_enabled", false).apply();
            } else {
                server.start(HttpApiServer.port(this));
                getSharedPreferences("settings", MODE_PRIVATE).edit()
                        .putBoolean("http_enabled", true).apply();
            }
        } catch (Exception e) {
            Log.d(TAG, "http toggle failed: " + e.getMessage());
        }
        refreshHttpButton();
    }

    /** Курсор сейчас на экране (статус кнопки). */
    private boolean mouseOn;

    private void refreshMouseButton() {
        mouseButton.setText(getString(R.string.mouse_toggle,
                getString(mouseOn ? R.string.mouse_on : R.string.mouse_off)));
    }

    private void refreshImeButton() {
        int state = ImeBridgeService.isCurrent(this) ? R.string.ime_state_current
                : ImeBridgeService.isEnabled(this) ? R.string.ime_state_enabled
                : R.string.ime_state_off;
        imeButton.setText(getString(R.string.ime_bridge, getString(state)));
    }

    /**
     * С root мост выбирается методом ввода напрямую (туда-обратно), без root —
     * открываем системные настройки методов ввода.
     */
    private void toggleIme() {
        if (Shell.available(this)) {
            if (ImeBridgeService.isCurrent(this)) ImeBridgeService.release(this);
            else ImeBridgeService.select(this);
        } else {
            // Экран методов ввода есть не во всех ТВ-прошивках — тогда общие настройки.
            Intent ime = new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS);
            startActivity(ime.resolveActivity(getPackageManager()) != null ? ime
                    : new Intent(Settings.ACTION_SETTINGS));
        }
        refreshImeButton();
    }

    /** Статусы без перестройки списка назначений. */
    private void refreshStatus() {
        refreshHttpButton();
        refreshImeButton();
        try {
            mouseOn = RemapService.peek() != null
                    && RemapService.peek().mouseInfo().getBoolean("on");
        } catch (Exception e) {
            mouseOn = false;
        }
        refreshMouseButton();
        status.setText(RemapService.isRunning()
                ? R.string.service_status_on
                : R.string.service_status_off);
    }

    private void refresh() {
        refreshEditor();
        refreshStatus();
        sleepButton.setText(sleepButtonText());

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
        if (ps.click != null) {
            sb.append("\n  короткое → ");
            if (!ps.labelClick.isEmpty()) sb.append('[').append(ps.labelClick).append("] ");
            sb.append(ps.click.title(this));
        }
        if (ps.longPress != null) {
            sb.append("\n  долгое → ");
            if (!ps.labelLong.isEmpty()) sb.append('[').append(ps.labelLong).append("] ");
            sb.append(ps.longPress.title(this));
        }
        if (ps.doublePress != null) {
            sb.append("\n  двойное → ");
            if (!ps.labelDouble.isEmpty()) sb.append('[').append(ps.labelDouble).append("] ");
            sb.append(ps.doublePress.title(this));
        }
        return sb.toString();
    }

    /** ДОБАВИТЬ: каждый выбранный вид нажатия пишет своё назначение. */
    private void addMapping() {
        int key = KeyCatalog.SOURCE_KEYCODES[keyIndex];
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
