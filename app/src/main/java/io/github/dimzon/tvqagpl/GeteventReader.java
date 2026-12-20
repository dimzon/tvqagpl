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

import java.io.IOException;
import java.io.InputStream;

/**
 * Читает сырые evdev-события устройства через su cat (бинарный поток
 * struct input_event). getevent не годится: toolbox-вывод буферизуется
 * в pipe и доходит пачками по килобайты.
 * Фрейм: timeval + type:u16 + code:u16 + value:s32; на 32-битных ABI timeval
 * 8 байт (фрейм 16), на 64-битных 16 байт (фрейм 24) — раскладка выбирается
 * по первым байтам потока. EV_KEY (type 1): value 1 = нажатие, 0 = отпуск.
 * Внимание: сырые события уже ушли в систему — getevent-назначения годятся
 * только для сканкодов, которые клавиатурная карта бокса не превращает
 * в полезную Android-кнопку (твQA называет их UNKNOWN).
 */
public final class GeteventReader {
    public interface Listener {
        void onEvdevKey(int linuxCode, boolean down);
    }

    private static final int FRAME16 = 16;
    private static final int FRAME24 = 24;
    /** EV_MAX — тип события не бывает больше. */
    private static final int EV_TYPE_MAX = 0x1f;

    private final String device;
    private final Listener listener;
    private Process process;
    private Thread thread;

    public GeteventReader(String device, Listener listener) {
        this.device = device;
        this.listener = listener;
    }

    public void start() {
        if (thread != null) return;
        thread = new Thread(() -> {
            try {
                process = Runtime.getRuntime().exec(
                        new String[]{"su", "-c", "cat " + device});
                InputStream in = process.getInputStream();
                java.io.ByteArrayOutputStream acc = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[1024];
                int consumed = 0;
                int frame = 0;
                int n;
                while (!Thread.currentThread().isInterrupted() && (n = in.read(buf)) > 0) {
                    acc.write(buf, 0, n);
                    byte[] all = acc.toByteArray();
                    if (frame == 0) {
                        frame = detectFrame(all);
                        if (frame == 0) continue; // мало данных для выбора раскладки
                    }
                    while (all.length - consumed >= frame) {
                        emit(all, consumed, frame);
                        consumed += frame;
                    }
                }
            } catch (Exception ignored) {
                // Процесс убит stop() — это нормальное завершение.
            }
        }, "tvQaGPL-Evdev");
        thread.start();
    }

    /**
     * Выбор размера фрейма по первым событиям: поле type (LE u16) обязано
     * лежать в диапазоне EV_* у каждого фрейма. 0 — данных пока мало/неясно.
     */
    private static int detectFrame(byte[] all) {
        if (all.length < 2 * FRAME16) return 0;
        if (plausible(all, FRAME16)) return FRAME16;
        if (all.length >= 2 * FRAME24 && plausible(all, FRAME24)) return FRAME24;
        return 0;
    }

    /** true — type у всех полных фреймов этой раскладки выглядит как EV_*. */
    private static boolean plausible(byte[] all, int frame) {
        int count = all.length / frame;
        if (count == 0) return false;
        for (int i = 0; i < count; i++) {
            int type = u16(all, i * frame + frame - 8);
            if (type < 0 || type > EV_TYPE_MAX) return false;
        }
        return true;
    }

    /** Разбор одного фрейма: EV_KEY уходит в слушателя. */
    private void emit(byte[] all, int off, int frame) {
        int type = u16(all, off + frame - 8);
        if (type != 1) return;
        int code = u16(all, off + frame - 6);
        int value = s32(all, off + frame - 4);
        listener.onEvdevKey(code, value != 0);
    }

    private static int u16(byte[] b, int off) {
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8);
    }

    private static int s32(byte[] b, int off) {
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8)
                | ((b[off + 2] & 0xff) << 16) | ((b[off + 3] & 0xff) << 24);
    }

    public void stop() {
        if (thread != null) thread.interrupt();
        if (process != null) process.destroy();
        thread = null;
        process = null;
    }

    public boolean isRunning() {
        return thread != null;
    }
}
