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
 * Триггеры (аналог trigger_actions tvQA): действие запускается событием.
 * Типы:
 *   app_fg   — переднее приложение совпало с pkg (можно перечислить через запятую)
 *   app_bg   — приложение ушло с переднего плана
 *   schedule — каждые N минут (AlarmManager, поддерживается BOOT_COMPLETED)
 * Спека действия — та же, что у назначений (APP:/MACRO:/KEY:/HTTP:/…).
 * Хранение: prefs "triggers", ключ "trig:<uid>" → JSON
 * {"type":"app_fg","pkg":"a,b","spec":"…","enabled":1,"title":"…"}
 * schedule: {"type":"schedule","min":N,"spec":"…"}.
 */
public final class Triggers {
    private static final String PREFS = "triggers";
    private static final String PREFIX = "trig:";

    private Triggers() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static final class Entry {
        public String uid;
        public String type;     // app_fg | app_bg | schedule
        public String pkg = ""; // для app_fg/app_bg: список через запятую
        public long min = 0;    // для schedule: период в минутах
        public String spec;
        public boolean enabled = true;
        public String title = "";

        JSONObject json() {
            JSONObject o = new JSONObject();
            try {
                o.put("type", type);
                o.put("pkg", pkg);
                o.put("min", min);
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
            e.type = o.optString("type", "app_fg");
            e.pkg = o.optString("pkg", "");
            e.min = o.optLong("min", 0);
            e.spec = o.optString("spec", "");
            e.enabled = o.optInt("en", 1) != 0;
            e.title = o.optString("title", "");
            return e;
        }
    }

    /** Список всех триггеров. */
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

    /** Пересобрать AlarmManager-будильники всех schedule-триггеров. */
    public static void rescheduleAll(Context c) {
        android.app.AlarmManager am = (android.app.AlarmManager)
                c.getSystemService(Context.ALARM_SERVICE);
        for (Entry e : all(c)) {
            if (!"schedule".equals(e.type) || !e.enabled || e.min <= 0) continue;
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(
                    c, (PREFIX + e.uid).hashCode(),
                    new android.content.Intent(c, TriggerReceiver.class)
                            .setAction("io.github.dimzon.tvqagpl.TRIG_" + e.uid),
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT
                            | android.app.PendingIntent.FLAG_IMMUTABLE);
            long first = System.currentTimeMillis() + e.min * 60_000L;
            am.setInexactRepeating(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    android.os.SystemClock.elapsedRealtime() + e.min * 60_000L,
                    e.min * 60_000L, pi);
        }
    }

    /** Погасить все schedule-будильники (при удалении/выключении триггера). */
    public static void cancelAllAlarms(Context c) {
        android.app.AlarmManager am = (android.app.AlarmManager)
                c.getSystemService(Context.ALARM_SERVICE);
        for (Entry e : all(c)) {
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(
                    c, (PREFIX + e.uid).hashCode(),
                    new android.content.Intent(c, TriggerReceiver.class)
                            .setAction("io.github.dimzon.tvqagpl.TRIG_" + e.uid),
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT
                            | android.app.PendingIntent.FLAG_IMMUTABLE);
            am.cancel(pi);
        }
    }
}
