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
import android.os.Bundle;

/**
 * Точка входа для внешних скриптов без HTTP (аналог ACTION_FROM_CHANNEL tvQA):
 * am broadcast -a io.github.dimzon.tvqagpl.RUN --es spec "OPEN_SETTINGS"
 *   [--es macro <имя>] [--es action <имя Action>] [--es app <пакет>]
 * Исполняется через живую службу (глобальные/медиа/ launch из фона).
 */
public class RunReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Bundle b = intent.getExtras();
        if (b == null) return;
        String spec = null;
        if (b.containsKey("spec")) {
            spec = b.getString("spec");
        } else if (b.containsKey("macro")) {
            spec = MappingAction.MACRO_PREFIX + b.getString("macro");
        } else if (b.containsKey("action")) {
            spec = b.getString("action");
        } else if (b.containsKey("app")) {
            spec = MappingAction.APP_PREFIX + b.getString("app");
        } else if (b.containsKey("intents")) {
            // tvQA-стиль: секция + uid → наш ACT-реестр.
            spec = MappingAction.ACT_PREFIX + b.getString("intents");
        }
        if (spec == null || spec.isEmpty()) return;
        MappingAction a = MappingAction.parse(spec);
        if (!a.hasEffect()) return;
        android.accessibilityservice.AccessibilityService svc = RemapService.peekInstance();
        if (svc != null) {
            a.perform(svc);
            return;
        }
        if (a.appPackage != null) {
            Intent launch = AppLauncher.launchIntentForPackage(context, a.appPackage);
            if (launch != null) {
                if (!Shell.launchIntent(context, launch)) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(launch);
                }
            }
        }
    }
}
