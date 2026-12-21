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
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.Locale;

/**
 * АФР для боксов без нативного переключения («One-click AFR» tvQA):
 * UI-автоматизация настроек дисплея — открываем com.android.tv.settings
 * → Экран → Разрешение экрана → Режим экрана и нажимаем строку режима
 * (амлогик-формат «1080p-24hz», «720p-60hz», …). Тексты экрана зависят от
 * прошивки; на X3/Android 9 (droidlogic settings) совпадают дословно.
 * Требует canRetrieveWindowContent у службы.
 */
public final class Afr {
    private Afr() {
    }

    /** Запустить автоматизацию в фоновом потоке. */
    public static void run(AccessibilityService svc, String mode) {
        new Thread(() -> {
            try {
                // Настройки могли остаться открытыми на любом подпункте —
                // сначала выходим на корень лаунчера.
                back(svc, 3);
                sleep(400);
                Shell.su("am start -n com.android.tv.settings/.display.DisplayActivity");
                sleep(1800);
                if (!clickText(svc, "Разрешение экрана", 8000)) return;
                sleep(900);
                if (!clickText(svc, "Режим экрана", 8000)) return;
                sleep(900);
                if (!clickMode(svc, mode, 8000)) return;
                sleep(1200); // перезапуск surfaceflinger применяет режим
            } finally {
                back(svc, 3);
            }
        }, "tvQaGPL-Afr").start();
    }

    /**
     * Замер FPS по контенту: медиана интервалов_PRESENT кадров из
     * `dumpsys SurfaceFlinger --latency` за выборку. Возвращает 24/25/30/50/60
     * или 0, если кадров нет.
     */
    public static int measureFps() {
        String out = Shell.suOut("dumpsys SurfaceFlinger --latency");
        if (out == null || out.isEmpty()) return 0;
        java.util.ArrayList<Long> gaps = new java.util.ArrayList<>();
        long prev = -1;
        for (String line : out.split("\n")) {
            String[] col = line.trim().split("\\s+");
            if (col.length < 2) continue;
            try {
                long ready = Long.parseLong(col[1]); // готовность кадра, нс
                if (ready <= 0) continue;
                if (prev > 0 && ready - prev > 0 && ready - prev < 500_000_000L) {
                    gaps.add(ready - prev);
                }
                prev = ready;
            } catch (NumberFormatException ignored) {
                // Первая строка — служебная.
            }
        }
        if (gaps.isEmpty()) return 0;
        java.util.Collections.sort(gaps);
        long medianNs = gaps.get(gaps.size() / 2);
        double fps = 1_000_000_000.0 / medianNs;
        int[] known = {24, 25, 30, 50, 60};
        int best = 60;
        double bestDiff = 1e9;
        for (int k : known) {
            double d = Math.abs(fps - k);
            if (d < bestDiff) {
                bestDiff = d;
                best = k;
            }
        }
        return best;
    }

    /** Строка режима экрана под замеренный FPS (амлогик-формат X3). */
    public static String modeForFps(int fps) {
        switch (fps) {
            case 24:
                return "1080p-24hz";
            case 25:
                return "1080p-50hz";
            case 30:
                return "1080p-60hz"; // 30fps -> 60 Гц (2:2)
            case 50:
                return "1080p-50hz";
            default:
                return "1080p-60hz";
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void back(AccessibilityService svc, int times) {
        for (int i = 0; i < times; i++) {
            svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            sleep(600);
        }
    }

    /** Найти кликабельного предка узла с текстом и нажать. */
    private static boolean clickNode(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = node;
        for (int depth = 0; cur != null && depth < 6; depth++) {
            if (cur.isClickable() && cur.isEnabled()) return cur.performAction(
                    AccessibilityNodeInfo.ACTION_CLICK);
            cur = cur.getParent();
        }
        return false;
    }

    /** Кликнуть узел, чей текст содержит строку (без учёта регистра/пробелов). */
    private static boolean clickText(AccessibilityService svc, String text, long timeoutMs) {
        return clickMatching(svc, n -> {
            CharSequence t = n.getText();
            return t != null && t.toString().trim().toLowerCase(Locale.ROOT)
                    .contains(text.toLowerCase(Locale.ROOT));
        }, timeoutMs);
    }

    /** Кликнуть строку режима: текст после трима начинается с mode. */
    private static boolean clickMode(AccessibilityService svc, String mode, long timeoutMs) {
        String m = mode.trim().toLowerCase(Locale.ROOT);
        return clickMatching(svc, n -> {
            CharSequence t = n.getText();
            return t != null && t.toString().trim().toLowerCase(Locale.ROOT).startsWith(m);
        }, timeoutMs);
    }

    private interface Match {
        boolean hit(AccessibilityNodeInfo n);
    }

    /** Опрашивать корень окна, пока не найдётся подходящий кликабельный узел. */
    private static boolean clickMatching(AccessibilityService svc, Match match, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            if (root != null && walk(root, match)) return true;
            sleep(250);
        }
        return false;
    }

    private static boolean walk(AccessibilityNodeInfo node, Match match) {
        if (match.hit(node)) {
            if (clickNode(node)) return true;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            if (walk(child, match)) return true;
        }
        return false;
    }
}
