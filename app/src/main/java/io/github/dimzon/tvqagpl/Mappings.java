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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Хранилище назначений «код кнопки → действие» в SharedPreferences.
 * На один вид нажатия — список записей с ограничителями (Constraints из tvQA):
 * приложение на переднем/заднем плане, состояние воспроизведения в приложении;
 * запись можно выключить (Enabled). При срабатывании берётся первая включённая
 * запись, чьи ограничители выполнены. Прежний формат (голая спека строкой)
 * читается как одна запись без ограничителей.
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

    /** Запись назначения: спека, Enabled и ограничители. */
    public static final class Entry {
        public final String spec;
        public boolean enabled = true;
        public String appPkg;        // приложение-ограничитель; null — нет
        public boolean appFg = true; // true — на переднем плане, false — на заднем
        public String playPkg;       // пакет воспроизведения; null — нет
        public String playState = "playing";
        /** Человекочитаемая метка записи (Label tvQA); "" — нет. */
        public String label = "";

        Entry(String spec) {
            this.spec = spec;
        }

        JSONObject json() {
            JSONObject e = new JSONObject();
            try {
                e.put("s", spec);
                e.put("en", enabled ? 1 : 0);
                if (label != null && !label.isEmpty()) e.put("lb", label);
                if (appPkg != null || playPkg != null) {
                    JSONObject c = new JSONObject();
                    if (appPkg != null) {
                        c.put("p", appPkg);
                        c.put("fg", appFg ? 1 : 0);
                    }
                    if (playPkg != null) {
                        c.put("pp", playPkg);
                        c.put("ps", playState);
                    }
                    e.put("c", c);
                }
            } catch (Exception ignored) {
            }
            return e;
        }

        static Entry fromJson(JSONObject o) {
            Entry e = new Entry(o.optString("s"));
            e.enabled = o.optInt("en", 1) != 0;
            e.label = o.optString("lb", "");
            JSONObject c = o.optJSONObject("c");
            if (c != null) {
                e.appPkg = c.optString("p", null);
                e.appFg = c.optInt("fg", 1) != 0;
                e.playPkg = c.optString("pp", null);
                e.playState = c.optString("ps", "playing");
            }
            return e;
        }

        /** Ограничители выполнены сейчас. */
        boolean matches(Context c) {
            if (appPkg != null) {
                boolean inFg = appPkg.equals(RemapService.fgPackage());
                if (appFg != inFg) return false;
            }
            if (playPkg != null && !playState.equals(Vars.playbackStateFor(c, playPkg))) {
                return false;
            }
            return true;
        }
    }

    /** Разбор сохранённого значения: список записей или старая голая спека. */
    private static List<Entry> entriesFrom(String raw) {
        List<Entry> out = new ArrayList<>();
        if (raw == null) return out;
        if (raw.startsWith("[")) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    out.add(Entry.fromJson(arr.getJSONObject(i)));
                }
            } catch (Exception ignored) {
                // Битый список — пусто.
            }
            return out;
        }
        out.add(new Entry(raw)); // старый формат
        return out;
    }

    /** Список записей вида нажатия (в порядке добавления). */
    public static List<Entry> entries(Context c, int keyCode, Press press) {
        return entriesFrom(prefs(c).getString(key(keyCode, press), null));
    }

    static void save(Context c, int keyCode, Press press, List<Entry> list) {
        if (list.isEmpty()) {
            prefs(c).edit().remove(key(keyCode, press)).apply();
            return;
        }
        JSONArray arr = new JSONArray();
        for (Entry e : list) arr.put(e.json());
        prefs(c).edit().putString(key(keyCode, press), arr.toString()).apply();
    }

    /**
     * Действие в данный момент: первая включённая запись с выполненными
     * ограничителями; null — нажатие уходит в систему.
     */
    public static MappingAction resolve(Context c, int keyCode, Press press) {
        for (Entry e : entries(c, keyCode, press)) {
            if (e.enabled && e.matches(c)) return MappingAction.parse(e.spec);
        }
        return null;
    }

    /** Живые назначения кнопки по всем видам нажатия (null — уходит в систему). */
    public static Presses resolvePresses(Context c, int keyCode) {
        Presses ps = new Presses();
        ps.click = resolve(c, keyCode, Press.CLICK);
        ps.longPress = resolve(c, keyCode, Press.LONG);
        ps.doublePress = resolve(c, keyCode, Press.DOUBLE);
        return ps;
    }

    /** Есть ли хоть одна запись по кнопке (даже выключенная или несоответная). */
    public static boolean hasAny(Context c, int keyCode) {
        SharedPreferences p = prefs(c);
        return p.contains(key(keyCode, Press.CLICK))
                || p.contains(key(keyCode, Press.LONG))
                || p.contains(key(keyCode, Press.DOUBLE));
    }

    /** Есть ли хоть какое-то назначение на кнопку. */
    public static boolean any(Context c, int keyCode) {
        SharedPreferences p = prefs(c);
        return p.contains(key(keyCode, Press.CLICK))
                || p.contains(key(keyCode, Press.LONG))
                || p.contains(key(keyCode, Press.DOUBLE));
    }

    /** Сохраняет назначение одним списком без ограничителей (редактор и Intent-API). */
    public static void put(Context c, int keyCode, Press press, MappingAction action) {
        List<Entry> list = new ArrayList<>();
        list.add(new Entry(action.spec()));
        save(c, keyCode, press, list);
    }

    /** Label первой записи вида нажатия ("" — нет метки). */
    public static String labelOf(Context c, int keyCode, Press press) {
        List<Entry> list = entries(c, keyCode, press);
        return list.isEmpty() ? "" : list.get(0).label;
    }

    /** Проставить label первой записи вида нажатия (false — назначений нет). */
    public static boolean setLabel(Context c, int keyCode, Press press, String label) {
        List<Entry> list = entries(c, keyCode, press);
        if (list.isEmpty()) return false;
        list.get(0).label = label == null ? "" : label;
        save(c, keyCode, press, list);
        return true;
    }

    /** Заменяет запись по индексу или добавляет новую; возвращает индекс записи. */
    public static int putEntry(Context c, int keyCode, Press press, Entry entry, Integer index) {
        List<Entry> list = entries(c, keyCode, press);
        int at;
        if (index != null && index >= 0 && index < list.size()) {
            at = index;
            list.set(at, entry);
        } else {
            at = list.size();
            list.add(entry);
        }
        save(c, keyCode, press, list);
        return at;
    }

    /** Удаляет запись по индексу; без индекса — все записи вида нажатия. */
    public static void removeEntry(Context c, int keyCode, Press press, Integer index) {
        if (index == null) {
            prefs(c).edit().remove(key(keyCode, press)).apply();
            return;
        }
        List<Entry> list = entries(c, keyCode, press);
        if (index >= 0 && index < list.size()) {
            list.remove(index.intValue());
            save(c, keyCode, press, list);
        }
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
            // Для списка и редактора — первая запись вида нажатия.
            List<Entry> list = entriesFrom(String.valueOf(e.getValue()));
            ps.set(press, list.isEmpty() ? null : MappingAction.parse(list.get(0).spec));
            ps.setLabel(press, list.isEmpty() ? "" : list.get(0).label);
        }
        return out;
    }

    /** Назначения одной кнопки по видам нажатия (null — не задано). */
    public static final class Presses {
        public MappingAction click;
        public MappingAction longPress;
        public MappingAction doublePress;
        /** Label первой записи каждого вида (для списка в UI). */
        public String labelClick = "";
        public String labelLong = "";
        public String labelDouble = "";

        public void set(Press press, MappingAction a) {
            if (press == Press.CLICK) click = a;
            else if (press == Press.LONG) longPress = a;
            else doublePress = a;
        }

        public void setLabel(Press press, String label) {
            if (label == null) label = "";
            if (press == Press.CLICK) labelClick = label;
            else if (press == Press.LONG) labelLong = label;
            else labelDouble = label;
        }
    }
}
