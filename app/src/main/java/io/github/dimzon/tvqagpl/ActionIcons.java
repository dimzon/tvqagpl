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
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;

import org.json.JSONObject;

import java.io.File;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Иконки действий (tvQA «icon pack/file»): слот → PNG-файл из
 * getExternalFilesDir("icons"). Слот — произвольная строка-ключ действия
 * (спека пункта меню, «KEY:126» и т.п.). Хранится в prefs «icon_map»
 * как JSON {slot: fileName}. Файлы кладутся на карту:
 * /sdcard/Android/data/io.github.dimzon.tvqagpl/files/icons/&lt;имя&gt;.png.
 */
final class ActionIcons {
    /** Иконки декодируются в квадрат ~96px (tile/кнопка меню) — не больше. */
    private static final int MAX_PX = 96;
    private static final Map<String, Drawable> CACHE = new ConcurrentHashMap<>();

    private ActionIcons() {
    }

    private static android.content.SharedPreferences prefs(Context c) {
        return c.getApplicationContext()
                .getSharedPreferences("icon_map", Context.MODE_PRIVATE);
    }

    /** Каталог иконок; создаётся при первом обращении. */
    private static File dir(Context c) {
        File d = new File(c.getExternalFilesDir(null), "icons");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** Иконка слота или null. Кэшируется по имени файла. */
    static Drawable get(Context c, String slot) {
        try {
            String name = prefs(c).getString(slot, null);
            if (name == null || name.isEmpty()) return null;
            Drawable cached = CACHE.get(name);
            if (cached != null) return cached;
            File f = new File(dir(c), name);
            if (!f.isFile()) return null;
            // Downsample: читаем границы, затем в ~MAX_PX (иначе большой PNG
            // развернётся в память целиком).
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int sample = 1;
            while (o.outWidth / sample > MAX_PX * 2 || o.outHeight / sample > MAX_PX * 2) {
                sample *= 2;
            }
            android.graphics.BitmapFactory.Options o2 = new android.graphics.BitmapFactory.Options();
            o2.inSampleSize = sample;
            Bitmap bm = android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
            if (bm == null) return null;
            Drawable d = new BitmapDrawable(c.getResources(), bm);
            CACHE.put(name, d);
            return d;
        } catch (Exception e) {
            return null;
        }
    }

    /** Назначить слоту файл (имя без пути; false — файла нет). */
    static boolean set(Context c, String slot, String name) {
        if (slot == null || slot.isEmpty() || name == null || name.isEmpty()
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || name.contains("..")) {
            return false;
        }
        if (!new File(dir(c), name).isFile()) return false;
        prefs(c).edit().putString(slot, name).apply();
        CACHE.remove(name);
        return true;
    }

    /** Имя файла слота (null — нет). */
    static String nameOf(Context c, String slot) {
        return prefs(c).getString(slot, null);
    }

    /** Убрать назначение слота (кэш по имени файла сбрасывать нельзя —
     *  тот же файл может used другим слотом; сброс только при set). */
    static void clear(Context c, String slot) {
        prefs(c).edit().remove(slot).apply();
    }

    /** {slot: fileName} для /api/icon/list. */
    static JSONObject list(Context c) {
        JSONObject out = new JSONObject();
        for (Map.Entry<String, ?> e : prefs(c).getAll().entrySet()) {
            try {
                out.put(e.getKey(), String.valueOf(e.getValue()));
            } catch (Exception ignored) {
            }
        }
        return out;
    }
}
