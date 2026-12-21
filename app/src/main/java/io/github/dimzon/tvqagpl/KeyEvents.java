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
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Действие «Input event»: клавиша с видом нажатия (click / long / double / down / up),
 * числом повторов и модификаторами Alt/Ctrl/Shift/Meta. Каналы инжекта по порядку:
 * служба (глобальные, медиа, громкость) → su input keyevent → IME-мост. Раздельные
 * ACTION_DOWN/UP, удержание и модификаторы умеет только мост. С адресом цели
 * ([host[:port]|]…) событие уходит на удалённое устройство с tvQA/tvQaGPL по HTTP.
 */
final class KeyEvents {
    /** Пауза между повторами и половинами двойного нажатия. */
    private static final int REPEAT_MS = 120, DOUBLE_MS = 80;
    /** Порт легаси-HTTP tvQA по умолчанию. */
    private static final int REMOTE_PORT = 8080;

    /** Удалённое устройство host[:port]; null — этот бокс. */
    final String remote;
    final int keycode;
    /** click | long | double | down | up. */
    final String mode;
    /** Число повторов (1 — одно нажатие). */
    final int repeat;
    final int meta;

    private KeyEvents(String remote, int keycode, String mode, int repeat, int meta) {
        this.remote = remote;
        this.keycode = keycode;
        this.mode = mode;
        this.repeat = repeat;
        this.meta = meta;
    }

    /**
     * Спека после «KEY:»: [host[:port]|]keycode[,click|long|double|down|up][,N][,alt][,ctrl][,shift][,meta][,meta=M]
     * (N — повторы). null — битая.
     */
    static KeyEvents parse(String spec) {
        if (spec == null) return null;
        String remote = null;
        String s = spec.trim();
        int bar = s.indexOf('|');
        if (bar >= 0) {
            remote = s.substring(0, bar).trim();
            if (remote.isEmpty()) return null;
            s = s.substring(bar + 1).trim();
        }
        int keycode = -1, repeat = 1, meta = 0;
        String mode = "click";
        for (String part : s.split(",")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            if (keycode < 0) {
                keycode = parseInt(p);
                if (keycode < 0 || keycode > KeyEvent.getMaxKeyCode()) return null;
            } else if (isMode(p)) {
                mode = p;
            } else if (p.startsWith("meta=")) {
                int m = parseInt(p.substring(5));
                if (m < 0) return null;
                meta |= m;
            } else if (Character.isDigit(p.charAt(0))) {
                repeat = parseInt(p);
                if (repeat < 1 || repeat > 100) return null;
            } else if ("alt".equals(p)) {
                meta |= KeyEvent.META_ALT_ON;
            } else if ("ctrl".equals(p)) {
                meta |= KeyEvent.META_CTRL_ON;
            } else if ("shift".equals(p)) {
                meta |= KeyEvent.META_SHIFT_ON;
            } else if ("meta".equals(p)) {
                meta |= KeyEvent.META_META_ON;
            } else {
                return null;
            }
        }
        return keycode < 0 ? null : new KeyEvents(remote, keycode, mode, repeat, meta);
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static boolean isMode(String p) {
        return "click".equals(p) || "long".equals(p) || "double".equals(p)
                || "down".equals(p) || "up".equals(p);
    }

    /** Каноническая спека (без префикса «KEY:»). */
    String spec() {
        StringBuilder sb = new StringBuilder();
        if (remote != null) sb.append(remote).append('|');
        sb.append(keycode);
        if (!"click".equals(mode)) sb.append(',').append(mode);
        if (repeat > 1) sb.append(',').append(repeat);
        int named = meta & (KeyEvent.META_ALT_ON | KeyEvent.META_CTRL_ON
                | KeyEvent.META_SHIFT_ON | KeyEvent.META_META_ON);
        if ((named & KeyEvent.META_ALT_ON) != 0) sb.append(",alt");
        if ((named & KeyEvent.META_CTRL_ON) != 0) sb.append(",ctrl");
        if ((named & KeyEvent.META_SHIFT_ON) != 0) sb.append(",shift");
        if ((named & KeyEvent.META_META_ON) != 0) sb.append(",meta");
        if ((meta & ~named) != 0) sb.append(",meta=").append(meta & ~named);
        return sb.toString();
    }

    /** Название для списков. */
    String title() {
        String what = "long".equals(mode) ? "долгое" : "double".equals(mode) ? "двойное" : mode;
        return "Клавиша: " + KeyCatalog.label(keycode) + ("click".equals(mode) ? "" : " (" + what + ")")
                + (repeat > 1 ? " ×" + repeat : "") + (remote != null ? " → " + remote : "");
    }

    /**
     * Исполнить. Удалённое событие и вызов с главного потока уходят в фон (сеть и
     * паузы не должны его держать); с прочего потока — сразу и синхронно:
     * true — все попытки инжекта прошли.
     */
    boolean run(AccessibilityService svc) {
        if (remote != null) {
            final String target = Vars.expand(svc, remote);
            MappingAction.IO.execute(() -> sendRemote(target));
            return true;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            MappingAction.IO.execute(() -> inject(svc));
            return true;
        }
        return inject(svc);
    }

    private boolean inject(AccessibilityService c) {
        boolean ok = true;
        for (int n = 0; n < repeat; n++) {
            switch (mode) {
                case "long":
                    ok &= longPress(c);
                    break;
                case "double":
                    ok &= press(c);
                    SystemClock.sleep(DOUBLE_MS);
                    ok &= press(c);
                    break;
                case "down":
                    ok &= event(c, KeyEvent.ACTION_DOWN);
                    break;
                case "up":
                    ok &= event(c, KeyEvent.ACTION_UP);
                    break;
                default:
                    ok &= press(c);
            }
            if (n + 1 < repeat) SystemClock.sleep(REPEAT_MS);
        }
        return ok;
    }

    /** Одно нажатие (DOWN+UP). */
    private boolean press(AccessibilityService c) {
        if (meta == 0) {
            if (RemapService.performKeycode(c, keycode)) return true;
            if (Shell.available(c) && Shell.su("input keyevent " + keycode)) return true;
            return AdbClient.exec(c, "input keyevent " + keycode, 5000) != null;
        }
        return event(c, KeyEvent.ACTION_DOWN) & event(c, KeyEvent.ACTION_UP);
    }

    /** Отдельное событие клавиши — только канал IME-моста (без root мост должен быть выбран вручную). */
    private boolean event(AccessibilityService c, int action) {
        return ImeBridgeService.sendKeyEvent(c, action, keycode, meta, 0)
                == ImeBridgeService.Outcome.SENT;
    }

    /**
     * Долгое нажатие: настоящий DOWN…UP с выдержкой (срабатывают и onKeyLongPress,
     * и долгий клик View). Без моста — su input keyevent --longpress.
     */
    private boolean longPress(AccessibilityService c) {
        if (event(c, KeyEvent.ACTION_DOWN)) {
            SystemClock.sleep(Mappings.longMs(c));
            return event(c, KeyEvent.ACTION_UP);
        }
        return meta == 0 && (Shell.su("input keyevent --longpress " + keycode)
                || AdbClient.exec(c, "input keyevent --longpress " + keycode, 5000) != null);
    }

    /** Легаси-HTTP удалённого бокса: /keyevent с параметрами вида нажатия. */
    private void sendRemote(String target) {
        int colon = target.lastIndexOf(':');
        String base = "http://" + target + (colon < 0 ? ":" + REMOTE_PORT : "")
                + "/keyevent?keycode=" + keycode;
        String metaPart = meta != 0 ? "&meta=" + meta : "";
        try {
            switch (mode) {
                case "long":
                    get(base + "&long=1" + metaPart);
                    return;
                case "double":
                    get(base + metaPart);
                    SystemClock.sleep(DOUBLE_MS);
                    get(base + metaPart);
                    return;
                case "down":
                    get(base + "&action=0" + metaPart);
                    return;
                case "up":
                    get(base + "&action=1" + metaPart);
                    return;
                default:
                    get(base + (repeat > 1 ? "&repeat=" + repeat : "") + metaPart);
            }
        } catch (Exception ignored) {
            // Удалённое устройство недоступно — событие не доставлено.
        }
    }

    private static void get(String url) throws Exception {
        HttpURLConnection cn = (HttpURLConnection) new URL(url).openConnection();
        cn.setConnectTimeout(3000);
        cn.setReadTimeout(3000);
        try {
            InputStream in = cn.getInputStream();
            if (in != null) in.close();
        } finally {
            cn.disconnect();
        }
    }
}
