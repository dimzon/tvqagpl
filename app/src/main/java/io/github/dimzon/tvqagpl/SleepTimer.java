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

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/** Сон-таймер: AlarmManager RTC_WAKEUP → AlarmReceiver гасит экран (su input SLEEP). */
public final class SleepTimer {
    public static final String ACTION_FIRE_SLEEP = "io.github.dimzon.tvqagpl.FIRE_SLEEP";
    private static final String PREFS = "sleep_timer";
    private static final String KEY_AT = "fire_at_ms";

    private SleepTimer() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static AlarmManager alarm(Context c) {
        return (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
    }

    private static PendingIntent pi(Context c) {
        Intent i = new Intent(c, AlarmReceiver.class).setAction(ACTION_FIRE_SLEEP);
        return PendingIntent.getBroadcast(c, 1, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Ставит таймер на minutes минут (0 — отменяет). */
    public static void set(Context c, int minutes) {
        if (minutes <= 0) {
            cancel(c);
            return;
        }
        long at = System.currentTimeMillis() + minutes * 60_000L;
        prefs(c).edit().putLong(KEY_AT, at).apply();
        alarm(c).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c));
    }

    public static void cancel(Context c) {
        prefs(c).edit().remove(KEY_AT).apply();
        alarm(c).cancel(pi(c));
    }

    /** Epoch-мс срабатывания; 0 — таймер не поставлен. */
    public static long fireAt(Context c) {
        return prefs(c).getLong(KEY_AT, 0);
    }
}
