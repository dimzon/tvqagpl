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

import java.io.OutputStreamWriter;

/**
 * Хост-часть инжектор-демона: su-сессия app_process с InjectorDaemon.main.
 * Команды пишутся в stdin su-процесса; обрыв/смерть → перезапуск при следующей
 * команде. Нужен для wheel/hover/джойстик-осей, недоступных публичному API.
 */
final class MouseInjector {
    private static Process proc;
    private static OutputStreamWriter out;

    private MouseInjector() {
    }

    /** Живой ли su-поток демона. */
    static synchronized boolean alive() {
        try {
            return proc != null && proc.isAlive();
        } catch (Exception e) {
            return false;
        }
    }

    static synchronized void start(Context c) {
        if (alive()) return;
        try {
            String apk = c.getApplicationInfo().sourceDir;
            proc = Runtime.getRuntime().exec(new String[]{"su", "-c",
                    "CLASSPATH=" + apk + " /system/bin/app_process /system "
                            + "io.github.dimzon.tvqagpl.InjectorDaemon"});
            out = new OutputStreamWriter(proc.getOutputStream(), "UTF-8");
            // Первый запуск app_process ждёт dex2oat/vdex (~1.5с) —
            // ждём.ready() до 3с, иначе первая команда теряется.
            for (int i = 0; i < 30 && proc.isAlive(); i++) {
                try {
                    out.write("");
                    out.flush();
                    Thread.sleep(100);
                    if (i >= 2) break;
                } catch (Exception e) {
                    break;
                }
            }
        } catch (Exception e) {
            stop();
        }
    }

    static synchronized void stop() {
        try {
            if (out != null) {
                out.write("EXIT\n");
                out.flush();
            }
        } catch (Exception ignored) {
        }
        try {
            if (proc != null) proc.destroy();
        } catch (Exception ignored) {
        }
        proc = null;
        out = null;
    }

    /** Отправить команду демону; false — демон не поднят. */
    static synchronized boolean send(String cmd) {
        if (!alive()) return false;
        try {
            out.write(cmd + "\n");
            out.flush();
            return true;
        } catch (Exception e) {
            stop();
            return false;
        }
    }

    /** Колесо: dy>0 — вниз. Автостарт демона при необходимости. */
    static boolean scroll(Context c, float dx, float dy, float x, float y) {
        start(c);
        return send("SCROLL " + dx + " " + dy + " " + x + " " + y);
    }

    /** Наведение курсором-мышью. */
    static boolean hover(Context c, float x, float y) {
        start(c);
        return send("HOVER " + x + " " + y);
    }

    /** Джойстик: оси X/Y (стик) и Z/RZ (правый стик/триггеры). */
    static boolean joy(Context c, float ax, float ay, float rx, float rz) {
        start(c);
        return send("JOY " + ax + " " + ay + " " + rx + " " + rz);
    }
}
