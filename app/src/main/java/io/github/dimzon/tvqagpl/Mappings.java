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
 * Хранилище назначений «код кнопки → действие» в SharedPreferences.
 * На одну кнопку до трёх действий по виду нажатия: короткое, долгое, двойное.
 * Спека действия — имя Action или «APP:<package>» (см. MappingAction).
 */
public final class Mappings {
    private static final String PREFS = "mappings";
    private static final String PREFIX = "key:";

    /** Вид нажатия. */
    public enum Press { CLICK, LONG, DOUBLE }

    private Mappings() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String key(int keyCode, Press press) {
        String kind;
        switch (press) {
            case LONG: kind = "long"; break;
            case DOUBLE: kind = "double"; break;
            default: kind = "click"; break;
        }
        return PREFIX + keyCode + ":" + kind;
    }

    /** Действие, назначенное кнопке на этот вид нажатия; null — не назначено. */
    public static MappingAction get(Context c, int keyCode, Press press) {
        String spec = prefs(c).getString(key(keyCode, press), null);
        return spec == null ? null : MappingAction.parse(spec);
    }

    /** Есть ли хоть какое-то назначение на кнопку. */
    public static boolean any(Context c, int keyCode) {
        SharedPreferences p = prefs(c);
        return p.contains(key(keyCode, Press.CLICK))
                || p.contains(key(keyCode, Press.LONG))
                || p.contains(key(keyCode, Press.DOUBLE));
    }

    /** Сохраняет назначение на вид нажатия (перезаписывает существующее). */
    public static void put(Context c, int keyCode, Press press, MappingAction action) {
        prefs(c).edit().putString(key(keyCode, press), action.spec()).apply();
    }

    /** Снимает один вид нажатия. */
    public static void remove(Context c, int keyCode, Press press) {
        prefs(c).edit().remove(key(keyCode, press)).apply();
    }

    /** Снимает все виды нажатий кнопки. */
    public static void removeAll(Context c, int keyCode) {
        prefs(c).edit()
                .remove(key(keyCode, Press.CLICK))
                .remove(key(keyCode, Press.LONG))
                .remove(key(keyCode, Press.DOUBLE))
                .apply();
    }

    /** Порог «долгого» нажатия, мс (настраивается через /api/settings). */
    public static long longMs(Context c) {
        return prefs(c).getLong("timing_long_ms", 500);
    }

    /** Окно «двойного» нажатия, мс (настраивается через /api/settings). */
    public static long doubleMs(Context c) {
        return prefs(c).getLong("timing_double_ms", 300);
    }

    public static void setTimings(Context c, long longMs, long doubleMs) {
        prefs(c).edit().putLong("timing_long_ms", longMs).putLong("timing_double_ms", doubleMs).apply();
    }

    /** Все кнопки с назначениями, отсортированные по коду. */
    public static TreeMap<Integer, Presses> all(Context c) {
        TreeMap<Integer, Presses> out = new TreeMap<>();
        SharedPreferences p = prefs(c);
        for (Map.Entry<String, ?> e : p.getAll().entrySet()) {
            String k = e.getKey();
            // Формат "key:<код>:<вид>"; битые/чужие записи пропускаем.
            if (!k.startsWith(PREFIX) || k.length() <= PREFIX.length()) continue;
            int colon = k.lastIndexOf(':');
            if (colon <= PREFIX.length()) continue;
            int keyCode;
            Press press;
            try {
                keyCode = Integer.parseInt(k.substring(PREFIX.length(), colon));
                String kind = k.substring(colon + 1);
                press = "long".equals(kind) ? Press.LONG
                        : "double".equals(kind) ? Press.DOUBLE : Press.CLICK;
            } catch (NumberFormatException ignored) {
                continue;
            }
            Presses ps = out.get(keyCode);
            if (ps == null) {
                ps = new Presses();
                out.put(keyCode, ps);
            }
            ps.set(press, MappingAction.parse(String.valueOf(e.getValue())));
        }
        return out;
    }

    /** Назначения одной кнопки по видам нажатия (null — не задано). */
    public static final class Presses {
        public MappingAction click;
        public MappingAction longPress;
        public MappingAction doublePress;

        public void set(Press press, MappingAction a) {
            if (press == Press.CLICK) click = a;
            else if (press == Press.LONG) longPress = a;
            else doublePress = a;
        }
    }
}
