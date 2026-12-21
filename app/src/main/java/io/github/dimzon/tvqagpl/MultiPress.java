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

/**
 * Combo/Sequence триггеры нажатий (Trigger type tvQA):
 *   combo    — все keycodes списка удерживаются одновременно (окно с первого DOWN)
 *   sequence — keycodes нажаты по порядку, каждый в пределах окна от предыдущего
 * Спека действия — та же, что у назначений. Хранение: prefs "multipress",
 * ключ "mp:<uid>" → JSON {"type","keys":[…],"win":мс,"spec","en","title"}.
 */
public final class MultiPress {
    private static final String PREFS = "multipress";
    private static final String PREFIX = "mp:";

    private MultiPress() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static final class Entry {
        public String uid;
        public String type;    // combo | sequence
        public int[] keys;
        public long win = 800; // окно, мс
        public String spec;
        public boolean enabled = true;
        public String title = "";

        JSONObject json() {
            JSONObject o = new JSONObject();
            try {
                JSONArray a = new JSONArray();
                for (int k : keys) a.put(k);
                o.put("type", type);
                o.put("keys", a);
                o.put("win", win);
                o.put("spec", spec);
                o.put("en", enabled ? 1 : 0);
                o.put("title", title);
            } catch (Exception ignored) {
            }
            return o;
        }

        static Entry fromJson(String uid, JSONObject o) {
            Entry e = new Entry();
            e.uid = uid;
            e.type = o.optString("type", "combo");
            JSONArray a = o.optJSONArray("keys");
            List<Integer> ks = new ArrayList<>();
            if (a != null) {
                for (int i = 0; i < a.length(); i++) ks.add(a.optInt(i));
            }
            e.keys = new int[ks.size()];
            for (int i = 0; i < ks.size(); i++) e.keys[i] = ks.get(i);
            e.win = o.optLong("win", 800);
            e.spec = o.optString("spec", "");
            e.enabled = o.optInt("en", 1) != 0;
            e.title = o.optString("title", "");
            return e;
        }

        /** Keycodes строки "24,25" → массив; невалидные части пропускаются. */
        static int[] parseKeys(String csv) {
            List<Integer> ks = new ArrayList<>();
            for (String part : csv.split(",")) {
                try {
                    ks.add(Integer.parseInt(part.trim()));
                } catch (NumberFormatException ignored) {
                }
            }
            int[] out = new int[ks.size()];
            for (int i = 0; i < ks.size(); i++) out[i] = ks.get(i);
            return out;
        }
    }

    /** Список всех записей. */
    public static List<Entry> all(Context c) {
        List<Entry> out = new ArrayList<>();
        SharedPreferences p = prefs(c);
        for (java.util.Map.Entry<String, ?> e : p.getAll().entrySet()) {
            if (!e.getKey().startsWith(PREFIX)) continue;
            try {
                out.add(Entry.fromJson(
                        e.getKey().substring(PREFIX.length()),
                        new org.json.JSONObject(String.valueOf(e.getValue()))));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    public static void put(Context c, Entry e) {
        prefs(c).edit().putString(PREFIX + e.uid, e.json().toString()).apply();
    }

    public static void delete(Context c, String uid) {
        prefs(c).edit().remove(PREFIX + uid).apply();
    }
}
