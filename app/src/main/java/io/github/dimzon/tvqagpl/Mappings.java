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

/** Хранилище назначений «код кнопки → действие» в SharedPreferences. */
public final class Mappings {
    private static final String PREFS = "mappings";
    private static final String PREFIX = "key:";

    private Mappings() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Действие, назначенное кнопке; null — назначения нет. */
    public static Action get(Context c, int keyCode) {
        String name = prefs(c).getString(PREFIX + keyCode, null);
        return name == null ? null : Action.parse(name);
    }

    /** Сохраняет назначение (перезаписывает существующее). */
    public static void put(Context c, int keyCode, Action action) {
        prefs(c).edit().putString(PREFIX + keyCode, action.name()).apply();
    }

    /** Снимает назначение кнопки. */
    public static void remove(Context c, int keyCode) {
        prefs(c).edit().remove(PREFIX + keyCode).apply();
    }

    /** Все назначения, отсортированные по коду кнопки. */
    public static TreeMap<Integer, Action> all(Context c) {
        TreeMap<Integer, Action> out = new TreeMap<>();
        for (Map.Entry<String, ?> e : prefs(c).getAll().entrySet()) {
            if (!e.getKey().startsWith(PREFIX)) continue;
            try {
                out.put(Integer.parseInt(e.getKey().substring(PREFIX.length())), Action.parse(String.valueOf(e.getValue())));
            } catch (NumberFormatException ignored) {
                // Чужая/битая запись — пропускаем, не валим приложение.
            }
        }
        return out;
    }
}
