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

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * Точка входа внешних скриптов без HTTP — аналог FromChannelActivity tvQA
 * (activity, потому что неявные broadcast на Android 8+ не доходят до
 * манифест-ресиверов). Глухая Theme.NoDisplay: прочитала extras, исполнила
 * действие, закрылась.
 *
 * am start -n io.github.dimzon.tvqagpl/.RunActivity [--es spec "…"]
 *   [--es macro <имя>] [--es action <Action>] [--es app <пакет>]
 *   [--es intents <имя в ACT-реестре>]  (tvQA-стиль «секция: uid»)
 */
public final class RunActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent in = getIntent();
        Bundle b = in != null ? in.getExtras() : null;
        String spec = null;
        if (b != null) {
            if (b.containsKey("spec")) {
                spec = b.getString("spec");
            } else if (b.containsKey("macro")) {
                spec = MappingAction.MACRO_PREFIX + b.getString("macro");
            } else if (b.containsKey("action")) {
                spec = b.getString("action");
            } else if (b.containsKey("app")) {
                spec = MappingAction.APP_PREFIX + b.getString("app");
            } else if (b.containsKey("intents")) {
                spec = MappingAction.ACT_PREFIX + b.getString("intents");
            }
        }
        if (spec != null && !spec.isEmpty()) {
            MappingAction a = MappingAction.parse(spec);
            if (a.hasEffect()) {
                android.accessibilityservice.AccessibilityService svc =
                        RemapService.peekInstance();
                if (svc != null) {
                    a.perform(svc);
                } else if (a.appPackage != null) {
                    Intent launch = AppLauncher.launchIntentForPackage(this, a.appPackage);
                    if (launch != null) {
                        if (!Shell.launchIntent(this, launch)) {
                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(launch);
                        }
                    }
                }
            }
        }
        finish();
    }
}
