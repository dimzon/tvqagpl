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

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Хранилище кастомных меню («Menus & panels» tvQA): имя → {t: заголовок,
 * v: вертикальный (иначе горизонтальный), i: [спеки действий]}. Спеки — те же,
 * что у назначений (Action, APP:, MACRO:, TAP:, KEY:, HTTP:, INTENT:, ADB:, TCP:).
 * Открывается действием «MENU:<имя>»; D-pad ведёт список, OK запускает, BACK закрывает.
 */
public final class Menus {
    private static final String PREFS = "menus";
    private static final String PREFIX = "menu:";

    private Menus() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Меню по имени; null — нет. */
    public static JSONObject get(Context c, String name) {
        String raw = prefs(c).getString(PREFIX + name, null);
        if (raw == null) return null;
        try {
            return new JSONObject(raw);
        } catch (Exception e) {
            return null;
        }
    }

    /** Сохранить меню. */
    public static void put(Context c, String name, JSONObject menu) {
        prefs(c).edit().putString(PREFIX + name, menu.toString()).apply();
    }

    public static void delete(Context c, String name) {
        prefs(c).edit().remove(PREFIX + name).apply();
    }

    /** Все меню (имя → JSON). */
    public static Map<String, JSONObject> all(Context c) {
        Map<String, JSONObject> out = new LinkedHashMap<>();
        SharedPreferences p = prefs(c);
        for (Map.Entry<String, ?> e : p.getAll().entrySet()) {
            if (!e.getKey().startsWith(PREFIX)) continue;
            try {
                out.put(e.getKey().substring(PREFIX.length()), new JSONObject(String.valueOf(e.getValue())));
            } catch (Exception ignored) {
                // Битое меню пропускаем.
            }
        }
        return out;
    }

    /** Сборка JSON меню с проверкой предметов. */
    public static JSONObject build(String title, boolean vertical, JSONArray items) {
        JSONObject o = new JSONObject();
        try {
            o.put("t", title != null ? title : "");
            o.put("v", vertical ? 1 : 0);
            o.put("i", items != null ? items : new JSONArray());
        } catch (Exception ignored) {
        }
        return o;
    }
}
