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
import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;

/**
 * «Button emulation» tvQA — назначение-эмуляция вместо обычного действия.
 * Спеки (EMU:…):
 *   EMU:<keycode>,hold           — DOWN при нажатии, UP при отпускании
 *                                  (канал IME-моста; авто-включение как у /text)
 *   EMU:<keycode>,repeat,<мс>    — пары DOWN+UP каждые N мс, пока держим
 *   EMU:tcp,hold,<uid>           — payload TCP-действия из ACT-реестра при нажатии
 *   EMU:tcp,repeat,<мс>,<uid>    — payload каждые N мс, пока держим
 *   EMU:http,hold,<uid>          — HTTP-запрос действия из ACT-реестра
 *   EMU:http,repeat,<мс>,<uid>   — запрос каждые N мс, пока держим
 *   EMU:audio,up|down            — громкость STREAM_MUSIC, шаг за тик (300 мс)
 * start() возвращает Runnable-стоппер для машины нажатий.
 */
final class Emu {
    private static final long AUDIO_TICK_MS = 300;

    private Emu() {
    }

    /** Начать эмуляцию; возвращает стоппер (машина вызывает при отпускании). */
    static Runnable start(AccessibilityService svc, String spec) {
        Handler h = new Handler(Looper.getMainLooper());
        String[] p = spec.split(",", 4);
        String head = p.length > 0 ? p[0].trim() : "";
        String mode = p.length > 1 ? p[1].trim() : "";

        // 1) Клавиша: keycode,hold | keycode,repeat,<мс>
        if (head.matches("\\d+")) {
            final int keycode = Integer.parseInt(head);
            if ("hold".equals(mode)) {
                ImeBridgeService.sendKeyEvent(svc, KeyEvent.ACTION_DOWN, keycode, 0, 0);
                return () -> ImeBridgeService.sendKeyEvent(svc, KeyEvent.ACTION_UP,
                        keycode, 0, 0);
            }
            final long period = parseLong(mode, 400);
            Runnable[] tick = new Runnable[1];
            tick[0] = () -> {
                Shell.su("input keyevent " + keycode);
                h.postDelayed(tick[0], period);
            };
            tick[0].run();
            return () -> h.removeCallbacks(tick[0]);
        }

        // 2) TCP: tcp,hold,<uid> | tcp,repeat,<мс>,<uid> — payload из ACT-реестра
        if ("tcp".equals(head)) {
            String uid = p.length > 2 ? p[2].trim() : "";
            if ("repeat".equals(mode)) {
                uid = p.length > 3 ? p[3].trim() : uid;
            }
            final String[] tp = tcpPayload(svc, uid);
            if (tp == null) return () -> {
            };
            if ("hold".equals(mode)) {
                MappingAction.sendTcp(tp[0], tp[1]);
                return () -> {
                };
            }
            final long period = parseLong(mode, 1000);
            Runnable[] tick = new Runnable[1];
            tick[0] = () -> {
                MappingAction.sendTcp(tp[0], tp[1]);
                h.postDelayed(tick[0], period);
            };
            tick[0].run();
            return () -> h.removeCallbacks(tick[0]);
        }

        // 3) HTTP: http,hold,<uid> | http,repeat,<мс>,<uid>
        if ("http".equals(head)) {
            String uid = p.length > 2 ? p[2].trim() : "";
            if ("repeat".equals(mode)) {
                uid = p.length > 3 ? p[3].trim() : uid;
            }
            final HttpReq rr = httpReq(svc, uid);
            if ("hold".equals(mode)) {
                if (rr != null) rr.run(svc);
                return () -> {
                };
            }
            final long period = parseLong(mode, 1000);
            Runnable[] tick = new Runnable[1];
            tick[0] = () -> {
                if (rr != null) rr.run(svc);
                h.postDelayed(tick[0], period);
            };
            tick[0].run();
            return () -> h.removeCallbacks(tick[0]);
        }

        // 4) Громкость: audio,up | audio,down
        if ("audio".equals(head)) {
            boolean up = !"down".equals(mode);
            android.util.Log.d("tvQaGPL", "emu audio up=" + up);
            AudioManager am = (AudioManager) svc.getSystemService(Context.AUDIO_SERVICE);
            int stream = AudioManager.STREAM_MUSIC;
            Runnable[] tick = new Runnable[1];
            tick[0] = () -> am.adjustStreamVolume(stream,
                    up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, 0);
            tick[0].run();
            return () -> h.removeCallbacks(tick[0]);
        }

        return () -> {
        };
    }

    /** Быстрое нажатие для /api/test-action: 150 мс эмуляции и стоп. */
    static void press(AccessibilityService svc, String spec) {
        android.util.Log.d("tvQaGPL", "emu press spec=" + spec);
        Runnable stop = start(svc, spec);
        new Handler(Looper.getMainLooper()).postDelayed(stop, 150);
    }

    /** {host, payload} TCP-действия из ACT-реестра; null — нет/не TCP. */
    private static String[] tcpPayload(AccessibilityService svc, String uid) {
        String inner = CustomActions.get(svc, uid);
        if (inner == null || !inner.startsWith(MappingAction.TCP_PREFIX)) return null;
        String spec = io.github.dimzon.tvqagpl.MappingAction.tcpSpecOf(inner);
        int nl = spec.indexOf('\n');
        if (nl <= 0) return null;
        return new String[]{spec.substring(0, nl), spec.substring(nl + 1)};
    }

    /** HttpReq HTTP-действия из ACT-реестра; null — нет/не HTTP. */
    private static HttpReq httpReq(AccessibilityService svc, String uid) {
        String inner = CustomActions.get(svc, uid);
        if (inner == null || !inner.startsWith(MappingAction.HTTP_PREFIX)) return null;
        return HttpReq.parse(inner.substring(MappingAction.HTTP_PREFIX.length()));
    }

    private static long parseLong(String s, long def) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
