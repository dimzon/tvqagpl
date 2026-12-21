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

/**
 * Срабатывание schedule-триггера и загрузка устройства:
 *   io.github.dimzon.tvqagpl.TRIG_<uid>  — исполнить спеку триггера
 *   io.github.dimzon.tvqagpl.BOOT        — поднять schedule-будильники.
 * Исполнение — через живую службу (launch из фона), иначе am start по component.
 */
public class TriggerReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent != null ? intent.getAction() : null;
        if (action == null) return;
        if ("io.github.dimzon.tvqagpl.BOOT".equals(action)
                || "android.intent.action.BOOT_COMPLETED".equals(action)) {
            Triggers.rescheduleAll(context);
            return;
        }
        if (!action.startsWith("io.github.dimzon.tvqagpl.TRIG_")) return;
        String uid = action.substring("io.github.dimzon.tvqagpl.TRIG_".length());
        for (Triggers.Entry e : Triggers.all(context)) {
            if (!e.uid.equals(uid) || !e.enabled) continue;
            android.accessibilityservice.AccessibilityService svc =
                    RemapService.peekInstance();
            if (svc != null) {
                MappingAction.parse(e.spec).perform(svc);
            } else if (e.spec.startsWith("APP:")) {
                Intent launch = AppLauncher.launchIntentForPackage(context,
                        e.spec.substring(4));
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(launch);
                }
            }
        }
    }
}
