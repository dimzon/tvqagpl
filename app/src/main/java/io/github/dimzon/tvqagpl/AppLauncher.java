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

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.util.ArrayList;
import java.util.List;

/** Список запускаемых приложений бокса (leanback-лаунчеры) и их интенты запуска. */
public final class AppLauncher {
    private AppLauncher() {
    }

    /** Все сторонние и системные приложения с leanback/main-лаунчером, кроме нас самих. */
    public static List<ResolveInfo> launchable(Context c) {
        Intent main = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        PackageManager pm = c.getPackageManager();
        List<ResolveInfo> all = pm.queryIntentActivities(main, 0);
        List<ResolveInfo> out = new ArrayList<>();
        if (all == null) return out;
        for (ResolveInfo ri : all) {
            if (ri.activityInfo == null) continue;
            if (c.getPackageName().equals(ri.activityInfo.packageName)) continue;
            out.add(ri);
        }
        return out;
    }

    public static CharSequence label(Context c, ResolveInfo ri) {
        CharSequence label = ri.loadLabel(c.getPackageManager());
        return label == null ? ri.activityInfo.packageName : label;
    }

    /** Лейбл приложения по пакету; если пакет не найден — сам пакет. */
    public static CharSequence labelOf(Context c, String packageName) {
        Intent main = new Intent(Intent.ACTION_MAIN).setPackage(packageName)
                .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        PackageManager pm = c.getPackageManager();
        List<ResolveInfo> ri = pm.queryIntentActivities(main, 0);
        if (ri != null && !ri.isEmpty()) return label(c, ri.get(0));
        return packageName;
    }

    /** Интент запуска по пакету (LEANBACK- или обычный лаунчер); null — запускать нечем. */
    public static Intent launchIntentForPackage(Context c, String packageName) {
        PackageManager pm = c.getPackageManager();
        Intent leanback = new Intent(Intent.ACTION_MAIN).setPackage(packageName)
                .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        List<ResolveInfo> ri = pm.queryIntentActivities(leanback, 0);
        if (ri == null || ri.isEmpty()) {
            Intent regular = new Intent(Intent.ACTION_MAIN).setPackage(packageName)
                    .addCategory(Intent.CATEGORY_LAUNCHER);
            ri = pm.queryIntentActivities(regular, 0);
        }
        if (ri == null || ri.isEmpty()) return null;
        return new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(ri.get(0).activityInfo.packageName, ri.get(0).activityInfo.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    /** Интент запуска конкретного приложения (NEW_TASK — стартуем из службы). */
    public static Intent launchIntent(ResolveInfo ri) {
        return new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
}
