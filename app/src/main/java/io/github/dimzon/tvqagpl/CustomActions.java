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

import java.util.Map;
import java.util.TreeMap;

/**
 * Реестр именованных действий («Custom actions» tvQA): имя → спека любого вида
 * (Action, APP:, MACRO:, MENU:, TAP:, KEY:, HTTP:, INTENT:, ADB:, TCP:). В
 * назначениях/макросах/меню ссылаются как «ACT:<имя>» — действие разрешается
 * в момент исполнения, правка реестра мгновенно меняет все использования.
 */
public final class CustomActions {
    private static final String PREFS = "custom_actions";
    private static final String PREFIX = "act:";

    private CustomActions() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Спека действия по имени; null — нет. */
    public static String get(Context c, String name) {
        return prefs(c).getString(PREFIX + name, null);
    }

    public static void put(Context c, String name, String spec) {
        prefs(c).edit().putString(PREFIX + name, spec).apply();
    }

    public static void delete(Context c, String name) {
        prefs(c).edit().remove(PREFIX + name).apply();
    }

    /** Все действия (имя → спека), по алфавиту. */
    public static Map<String, String> all(Context c) {
        TreeMap<String, String> out = new TreeMap<>();
        SharedPreferences p = prefs(c);
        for (Map.Entry<String, ?> e : p.getAll().entrySet()) {
            if (e.getKey().startsWith(PREFIX)) out.put(e.getKey().substring(PREFIX.length()),
                    String.valueOf(e.getValue()));
        }
        return out;
    }
}
