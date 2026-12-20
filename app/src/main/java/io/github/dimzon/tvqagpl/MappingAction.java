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

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;

/**
 * Назначаемое действие: либо безликое {@link Action}, либо запуск конкретного
 * приложения (вид «APP:<package»). Сериализуется одной строкой-спекой.
 */
public final class MappingAction {
    public static final String APP_PREFIX = "APP:";

    /** Безликое действие; null для вида «приложение». */
    public final Action action;
    /** Пакет приложения для вида «приложение»; null для безликого. */
    public final String appPackage;

    private MappingAction(Action action, String appPackage) {
        this.action = action;
        this.appPackage = appPackage;
    }

    public static MappingAction of(Action action) {
        return new MappingAction(action, null);
    }

    public static MappingAction app(String packageName) {
        return new MappingAction(null, packageName);
    }

    /** Разбор спеки; неизвестные имена читаются как NONE. */
    public static MappingAction parse(String spec) {
        if (spec == null || spec.isEmpty()) return of(Action.NONE);
        if (spec.startsWith(APP_PREFIX)) return app(spec.substring(APP_PREFIX.length()));
        return of(Action.parse(spec));
    }

    /** Строка-спека для сохранения. */
    public String spec() {
        return action != null ? action.name() : APP_PREFIX + appPackage;
    }

    /** Человекочитаемое название (для редактора и лога). */
    public String title(android.content.Context c) {
        if (action != null) return action.title();
        return "Приложение: " + AppLauncher.labelOf(c, appPackage);
    }

    /** Выполняет действие силами службы спецвозможностей. */
    public void perform(AccessibilityService svc) {
        if (action != null) {
            action.apply(svc);
            return;
        }
        Intent launch = AppLauncher.launchIntentForPackage(svc, appPackage);
        if (launch != null) svc.startActivity(launch);
    }
}
