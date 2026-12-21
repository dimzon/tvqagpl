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

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Макросы: именованные последовательности действий с паузами.
 * Шаг (JSON): {"action":"<Action name>"} | {"app":"<package>"} | {"sleep":мс}.
 * Хранение: prefs "macros", ключ macro:<имя> → JSON-массив шагов.
 * Формат спеки действия «MACRO:<имя>» — см. MappingAction.parse.
 */
public final class Macros {
    private static final String PREFS = "macros";
    private static final String PREFIX = "macro:";
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());

    private Macros() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Сохраняет макрос (steps — JSON-массив шагов). */
    public static void set(Context c, String name, String stepsJson) {
        prefs(c).edit().putString(PREFIX + name, stepsJson).apply();
    }

    /** Удаляет макрос. */
    public static void delete(Context c, String name) {
        prefs(c).edit().remove(PREFIX + name).apply();
    }

    public static boolean exists(Context c, String name) {
        return prefs(c).contains(PREFIX + name);
    }

    /** Все имена макросов. */
    public static Map<String, String> all(Context c) {
        Map<String, ?> all = prefs(c).getAll();
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            if (e.getKey().startsWith(PREFIX) && e.getValue() instanceof String)
                out.put(e.getKey().substring(PREFIX.length()), (String) e.getValue());
        }
        return out;
    }

    /**
     * Выполняет макрос по имени: шаги — action/app/sleep; межшаговая пауза 300 мс.
     * Вызывать с главного потока (шаги идут через handler.postDelayed).
     */
    public static void run(AccessibilityService svc, String name) {
        Context c = svc;
        String stepsJson = prefs(c).getString(PREFIX + name, null);
        if (stepsJson == null) return;
        try {
            JSONArray steps = new JSONArray(stepsJson);
            runStep(c, svc, steps, 0);
        } catch (Exception ignored) {
            // Битый JSON макроса — молча прекращаем.
        }
    }

    private static void runStep(Context c, AccessibilityService svc, JSONArray steps, int i) {
        if (i >= steps.length()) return;
        try {
            JSONObject step = steps.getJSONObject(i);
            if (step.has("sleep")) {
                long ms = step.optLong("sleep", 0);
                if (ms > 0) HANDLER.postDelayed(() -> runStep(c, svc, steps, i + 1), ms);
                else runStep(c, svc, steps, i + 1);
                return;
            }
            if (step.has("spec")) {
                // Любое действие по спеке (KEY:, TAP:, HTTP:, INTENT:, ADB: …).
                MappingAction.parse(step.getString("spec")).perform(svc);
            } else if (step.has("action")) {
                Action.parse(step.getString("action")).apply(svc);
            } else if (step.has("app")) {
                Intent li = AppLauncher.launchIntentForPackage(c, step.getString("app"));
                if (li != null) RemapService.launch(svc, li);
            }
        } catch (Exception ignored) {
            // Битый шаг — пропускаем.
        }
        HANDLER.postDelayed(() -> runStep(c, svc, steps, i + 1), 300);
    }
}
