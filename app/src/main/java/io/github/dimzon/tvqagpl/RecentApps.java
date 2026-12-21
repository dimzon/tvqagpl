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

import java.util.ArrayList;
import java.util.List;

/**
 * Недавние приложения (как Recent apps tvQA): ordered list пакетов,
 * пополняется при смене переднего окна (если включена запись — действие
 * RECENTS назначено). Хранение: prefs "recent", JSON-массив пакетов.
 */
public final class RecentApps {
    private static final String PREFS = "recent";
    private static final String KEY = "packages";
    private static final int MAX = 12;

    private RecentApps() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Список пакетов (недавние первыми). */
    public static List<String> all(Context c) {
        List<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString(KEY, "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.optString(i));
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Добавить пакет в начало (без дубликатов), обрезать до MAX. */
    public static void push(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        List<String> list = all(c);
        list.remove(pkg);
        list.add(0, pkg);
        while (list.size() > MAX) list.remove(list.size() - 1);
        JSONArray a = new JSONArray();
        for (String p : list) a.put(p);
        prefs(c).edit().putString(KEY, a.toString()).apply();
    }

    /** Удалить пакет из списка. */
    public static void remove(Context c, String pkg) {
        List<String> list = all(c);
        list.remove(pkg);
        JSONArray a = new JSONArray();
        for (String p : list) a.put(p);
        prefs(c).edit().putString(KEY, a.toString()).apply();
    }

    /** Очистить список. */
    public static void clear(Context c) {
        prefs(c).edit().remove(KEY).apply();
    }
}
