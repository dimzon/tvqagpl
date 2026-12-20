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
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Служба спецвозможностей: перехватывает кнопки пульта (flagRequestFilterKeyEvents)
 * и выполняет назначенные действия. Назначенное кнопкой событие поглощается
 * (return true), неназначенное проходит в систему как есть.
 */
public final class RemapService extends AccessibilityService {

    private static volatile RemapService instance;

    @Override
    protected void onServiceConnected() {
        instance = this;
        Log.d("tvQaGPL", "connected");
    }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }

    /** Живет ли служба (для статусной строки в приложении). */
    public static boolean isRunning() {
        return instance != null;
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        Action action = Mappings.get(this, event.getKeyCode());
        if (action == null) return false;
        action.apply(this);
        return true;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // События окон не нужны: работа только по кнопкам.
    }

    @Override
    public void onInterrupt() {
        // Прерываний фидбэка нет: фидбэк не используется.
    }
}
