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

import android.view.InputDevice;
import android.view.MotionEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * Инжектор-демон мыши (tvQA «input daemon»): запускается как app_process от
 * shell/root, читает команды из stdin и инжектит MotionEvent напрямую через
 * InputManager. Публичный API не даёт wheel/hover/джойстик-оси — поэтому
 * демон. Команды (по строке):
 *   SCROLL dx dy x y     — колесо (ACTION_SCROLL, AXIS_HSCROLL/VSCROLL)
 *   HOVER x y            — наведение (ACTION_HOVER_MOVE)
 *   JOY x y rx rz        — джойстик (ACTION_MOVE, оси X/Y/Z/RZ)
 *   EXIT                 — завершение
 * Запуск из приложения: su -c "CLASSPATH=<apk> app_process /system
 * io.github.dimzon.tvqagpl.InjectorDaemon". Работает пока жив su-сессия;
 * EXIT или обрыв stdin убивает процесс.
 */
public final class InjectorDaemon {
    private InjectorDaemon() {
    }

    public static void main(String[] args) {
        try {
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(System.in, "UTF-8"), 256);
            String line;
            while ((line = in.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                if ("EXIT".equals(line)) break;
                try {
                    handle(line.split(" "));
                } catch (Throwable t) {
                    System.out.println("ERR " + t);
                    System.out.flush();
                }
            }
        } catch (Throwable t) {
            System.out.println("FATAL " + t);
            System.out.flush();
        }
    }

    private static void handle(String[] p) throws Exception {
        switch (p[0]) {
            case "SCROLL": {
                // SCROLL dx dy x y — dx/dy в «щелчках», x/y — позиция курсора (пиксели)
                float dx = Float.parseFloat(p[1]);
                float dy = Float.parseFloat(p[2]);
                float x = Float.parseFloat(p[3]);
                float y = Float.parseFloat(p[4]);
                long now = System.currentTimeMillis();
                MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[1];
                MotionEvent.PointerProperties pp = new MotionEvent.PointerProperties();
                pp.id = 0;
                pp.toolType = MotionEvent.TOOL_TYPE_MOUSE;
                props[0] = pp;
                MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];
                MotionEvent.PointerCoords pc = new MotionEvent.PointerCoords();
                pc.x = x;
                pc.y = y;
                pc.setAxisValue(MotionEvent.AXIS_HSCROLL, dx);
                pc.setAxisValue(MotionEvent.AXIS_VSCROLL, dy);
                coords[0] = pc;
                MotionEvent down = MotionEvent.obtain(now, now,
                        MotionEvent.ACTION_SCROLL, 1, props, coords, 0, 0, 1f, 1f,
                        0, 0, InputDevice.SOURCE_CLASS_POINTER, 0);
                inject(down);
                down.recycle();
                break;
            }
            case "HOVER": {
                float x = Float.parseFloat(p[1]);
                float y = Float.parseFloat(p[2]);
                long now = System.currentTimeMillis();
                MotionEvent ev = MotionEvent.obtain(now, now,
                        MotionEvent.ACTION_HOVER_MOVE, x, y, 0);
                ev.setSource(InputDevice.SOURCE_MOUSE);
                inject(ev);
                ev.recycle();
                break;
            }
            case "JOY": {
                // JOY x y rx rz — оси стика (нормированные -1..1)
                float ax = Float.parseFloat(p[1]);
                float ay = Float.parseFloat(p[2]);
                float rx = p.length > 3 ? Float.parseFloat(p[3]) : 0f;
                float rz = p.length > 4 ? Float.parseFloat(p[4]) : 0f;
                long now = System.currentTimeMillis();
                MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[1];
                MotionEvent.PointerProperties pp = new MotionEvent.PointerProperties();
                pp.id = 0;
                pp.toolType = MotionEvent.TOOL_TYPE_UNKNOWN;
                props[0] = pp;
                MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];
                MotionEvent.PointerCoords pc = new MotionEvent.PointerCoords();
                pc.setAxisValue(MotionEvent.AXIS_X, ax);
                pc.setAxisValue(MotionEvent.AXIS_Y, ay);
                pc.setAxisValue(MotionEvent.AXIS_Z, rx);
                pc.setAxisValue(MotionEvent.AXIS_RZ, rz);
                coords[0] = pc;
                MotionEvent ev = MotionEvent.obtain(now, now,
                        MotionEvent.ACTION_MOVE, 1, props, coords, 0, 0, 1f, 1f,
                        0, 0, InputDevice.SOURCE_JOYSTICK, 0);
                inject(ev);
                ev.recycle();
                break;
            }
            default:
                System.out.println("ERR unknown " + p[0]);
                System.out.flush();
        }
    }

    /** InputManager.injectInputEvent через reflection (скрытый API). */
    private static void inject(MotionEvent ev) throws Exception {
        Object im = Class.forName("android.hardware.input.InputManager")
                .getMethod("getInstance").invoke(null);
        Object result = Class.forName("android.hardware.input.InputManager")
                .getMethod("injectInputEvent", android.view.InputEvent.class, int.class)
                .invoke(im, ev, 0); // 0 = INJECT_INPUT_EVENT_MODE_ASYNC
        System.out.println("OK " + result);
        System.out.flush();
    }
}
