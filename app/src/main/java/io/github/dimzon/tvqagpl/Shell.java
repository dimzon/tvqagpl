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
import android.content.Intent;

import java.io.InputStream;

/** Оболочечные команды с привилегиями root (root-adb/su боксы). */
public final class Shell {
    private Shell() {
    }

    /** Результат первой проверки su (null — ещё не проверяли). */
    private static volatile Boolean suOk;

    /** Есть ли рабочий su (проверка один раз, результат кэшируется). */
    public static boolean available(Context c) {
        Boolean ok = suOk;
        if (ok == null) {
            ok = su("true");
            suOk = ok;
        }
        return ok;
    }

    /** su -c команда; true — нулевой код возврата. */
    public static boolean su(String command) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", command});
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    /** su -c без ожидания завершения (для долгих процессов вроде screenrecord). */
    public static boolean suBg(String command) {
        try {
            Runtime.getRuntime().exec(new String[]{"su", "-c", command});
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** su -c команда с захватом stdout; null — не удалось. */
    public static String suOut(String command) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", command});
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            java.io.InputStream in = p.getInputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            p.waitFor();
            return new String(out.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    /** am start по интенту: работает из фона на root-боксах (канал tvQA). */
    public static boolean launchIntent(Context c, Intent intent) {
        if (!available(c)) return false;
        StringBuilder cmd = new StringBuilder("am start");
        if (intent.getComponent() != null) {
            cmd.append(" -n ").append(intent.getComponent().flattenToString());
        } else {
            cmd.append(" -a ").append(intent.getAction());
            if (intent.getData() != null) cmd.append(" -d ").append(intent.getData());
        }
        // Строковые extras (наши точки входа передают spec/macro).
        android.os.Bundle ex = intent.getExtras();
        if (ex != null) {
            for (String key : ex.keySet()) {
                Object v = ex.get(key);
                if (v instanceof String) {
                    cmd.append(" --es ").append(key).append(" \"")
                            .append(v.toString().replace("\"", "\\\"")).append('"');
                }
            }
        }
        return su(cmd.toString());
    }

    /** screencap -p в stdout (PNG); null — нет root или пусто. */
    public static byte[] screencap() {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", "screencap -p"});
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            InputStream in = p.getInputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            p.waitFor();
            return p.exitValue() == 0 && bos.size() > 0 ? bos.toByteArray() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Ввод текста в сфокусированное поле: su input text. Пробелы — %s
     * (input text их не принимает), кавычки экранируются для su -c.
     */
    public static boolean inputText(String text) {
        if (text == null || text.isEmpty()) return false;
        String safe = text.replace("'", "'\\''").replace(" ", "%s");
        return su("input text '" + safe + "'");
    }

    /** Только ли ASCII в строке (input text не умеет юникод). */
    public static boolean isAscii(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 127) return false;
        }
        return true;
    }
}
