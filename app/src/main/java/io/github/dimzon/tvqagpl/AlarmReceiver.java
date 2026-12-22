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

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Срабатывание сон-таймера: гасим экран клавишей SLEEP через su. */
public final class AlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !SleepTimer.ACTION_FIRE_SLEEP.equals(intent.getAction())) return;
        // Звук перед сном
        if (context.getSharedPreferences("sleep_timer", Context.MODE_PRIVATE)
                .getBoolean("sleep_sound", false)) {
            android.media.ToneGenerator tg = null;
            try {
                tg = new android.media.ToneGenerator(
                        android.media.AudioManager.STREAM_SYSTEM, 80);
                tg.startTone(android.media.ToneGenerator.TONE_PROP_BEEP2, 500);
            } catch (Exception ignored) {
            } finally {
                if (tg != null) tg.release();
            }
            try { Thread.sleep(600); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        String action = context.getSharedPreferences("sleep_timer",
                Context.MODE_PRIVATE).getString("sleep_action", "sleep");
        switch (action) {
            case "power":
                Shell.su("input keyevent 26"); // KEYCODE_POWER
                break;
            case "power_off":
                Shell.su("reboot -p");
                break;
            case "tv_power":
                Shell.su("input keyevent 178"); // KEYCODE_TV_POWER
                break;
            default:
                if (!Shell.su("input keyevent 223")) { // KEYCODE_SLEEP
                    context.getSharedPreferences("sleep_timer",
                            Context.MODE_PRIVATE).edit()
                            .putBoolean("last_fire_failed", true).apply();
                }
                break;
        }
    }
}
