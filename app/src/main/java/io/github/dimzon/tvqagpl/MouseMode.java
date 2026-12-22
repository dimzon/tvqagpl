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

import android.accessibilityservice.GestureDescription;
import android.accessibilityservice.GestureDescription.StrokeDescription;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Режим мыши («курсор»): прозрачный оверлей с курсором поверх всего экрана.
 * D-pad двигает курсор (с разгоном при удержании), OK — клик, удержание OK —
 * долгий клик, двойной клик по D-pad — свайп, Ch+/− — скролл, 2/4/6/8 — свайпы
 * от курсора, движение за край экрана — прокрутка. Перетаскивание (палец
 * держится, пока OK зажат) недоступно: продолжение штриха жеста — скрытый API. BACK закрывает режим (настройка close_launch: закрывает кнопка
 * запуска, а BACK уходит в систему).
 *
 * Касания инжектятся dispatchGesture службы спецвозможностей (без root);
 * канал shell — su input tap/swipe (настройка mouse_input: auto|gestures|shell;
 * в auto shell подменяет отказ службы в жесте).
 */
public final class MouseMode {
    private static final String TAG = "tvQaGPL";
    private static final String PREFS = "settings";

    static final String PREF_INPUT = "mouse_input";                   // auto | gestures | shell | adb
    static final String PREF_ARROW = "mouse_arrow";                   // false: круг, true: стрелка
    static final String PREF_SPEED = "mouse_speed";                   // макс. шаг за тик, % высоты (1..10)
    static final String PREF_ACCEL = "mouse_accel";                   // разгон при удержании
    static final String PREF_STEP = "mouse_scroll_step";              // шаг свайпа/скролла, % экрана (5..80)
    static final String PREF_INVERT = "mouse_invert";                 // инверсия свайпов/скролла
    static final String PREF_SWIPE_DOUBLE = "mouse_swipe_double";     // двойной клик D-pad = свайп
    static final String PREF_EDGE = "mouse_edge_swipe";               // прокрутка от края экрана
    static final String PREF_EDGE_THRESHOLD = "mouse_edge_threshold"; // отступ свайпа от края, % (1..20)
    static final String PREF_SWIPE_MS = "mouse_swipe_ms";             // длительность свайпа, мс (50..200)
    static final String PREF_CLOSE_LAUNCH = "mouse_close_launch";     // закрывает кнопка запуска, BACK — в систему
    static final String PREF_AFTER_POWER = "mouse_after_power";       // курсор после действия «Диалог питания»
    static final String PREF_PICK_X = "mouse_pick_x";                 // снятые координаты (действие MOUSE_PICK)
    static final String PREF_PICK_Y = "mouse_pick_y";

    /** Тик движения при удержании кнопки. */
    private static final int TICK_MS = 25;
    /** Разгон от стартового шага до максимального. */
    private static final int ACCEL_MS = 1000;
    /** Доля максимального шага в начале разгона и без разгона. */
    private static final float START_K = 0.12f, PLAIN_K = 0.35f;
    /** Минимум между прокрутками от края экрана. */
    private static final int EDGE_MS = 450;
    /** Длительность тапа (должен захватить пару кадров). */
    private static final int TAP_MS = 50;

    /** Биты удерживаемых направлений D-pad. */
    private static final int UP = 1, DOWN = 2, LEFT = 4, RIGHT = 8;

    /** Канал shell работает медленно — команды уходят в отдельный поток. */
    private static final ExecutorService SHELL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvQaGPL-MouseShell");
        t.setDaemon(true);
        return t;
    });

    private final RemapService svc;
    private final Handler handler;

    /** Оверлей-курсор; null — режим выключен. */
    private volatile CursorView view;
    private int w, h;
    /** Позиция курсора, px (читается HTTP-потоками). */
    private volatile int x, y;
    /** Кнопка, чьё назначение открыло режим; −1 — открыто не кнопкой. */
    private int launchKey = -1;
    /** Режим снятия координат: OK сохраняет точку и закрывает курсор. */
    private boolean pick;

    private int held;
    private boolean ticking;
    private long heldSince;
    private long lastEdgeSwipe;
    /** Момент UP каждого направления — для двойного клика. */
    private final long[] dirUpAt = new long[4];

    private boolean okDown;
    /** OK удержан дольше долгого порога — долгий клик уже отправлен. */
    private boolean longPressed;

    /** Режим перетаскивания: долгий OK захватил (grabX, grabY), OK отпускает. */
    private boolean dragging;
    private int grabX, grabY;
    /** Есть ли input draganddrop (проверяется один раз). */
    private static volatile Boolean hasDrag;

    private long highlightUntil;
    private final Runnable refresh = this::invalidate;

    private final Runnable moveTick = new Runnable() {
        @Override
        public void run() {
            step();
        }
    };
    private final Runnable longFire = this::longClick;

    MouseMode(RemapService svc) {
        this.svc = svc;
        handler = svc.handler;
        measure();
        x = w / 2;
        y = h / 2;
    }

    // ------------------------------------------------------------------ настройки

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean flag(Context c, String key, boolean def) {
        return prefs(c).getBoolean(key, def);
    }

    static int num(Context c, String key, int def) {
        return prefs(c).getInt(key, def);
    }

    /** Канал инжекта касаний. */
    /** Канал инжекта касаний (auto/gestures/shell/adb). */
    public static String inputMode(Context c) {
        String mode = prefs(c).getString(PREF_INPUT, "auto");
        return "shell".equals(mode) || "gestures".equals(mode) || "adb".equals(mode)
                ? mode : "auto";
    }

    /**
     * Исполнить инжект-команду shell выбранным каналом: adb (adblib, без root)
     * или su. Су-канал в режиме adb не используется.
     */
    private boolean inj(String cmd) {
        if ("adb".equals(inputMode(svc))) {
            // 12 с: при первом подключении adbd показывает диалог разрешения
            // ключа — его подтверждает человек на экране бокса.
            return AdbClient.exec(svc, cmd, 12000) != null;
        }
        return Shell.su(cmd);
    }

    /** Текущие настройки режима мыши (для /api/mouse-info). */
    public static JSONObject settingsJson(Context c) {
        JSONObject o = new JSONObject();
        try {
            o.put("input", inputMode(c));
            o.put("arrow", flag(c, PREF_ARROW, false));
            o.put("speed", num(c, PREF_SPEED, 3));
            o.put("accel", flag(c, PREF_ACCEL, true));
            o.put("step", num(c, PREF_STEP, 20));
            o.put("invert", flag(c, PREF_INVERT, false));
            o.put("swipe_double", flag(c, PREF_SWIPE_DOUBLE, true));
            o.put("edge_swipe", flag(c, PREF_EDGE, false));
            o.put("edge_threshold", num(c, PREF_EDGE_THRESHOLD, 3));
            o.put("swipe_ms", num(c, PREF_SWIPE_MS, 120));
            o.put("close_launch", flag(c, PREF_CLOSE_LAUNCH, false));
            o.put("after_power", flag(c, PREF_AFTER_POWER, false));
        } catch (Exception ignored) {
        }
        return o;
    }

    private boolean arrow() {
        return flag(svc, PREF_ARROW, false);
    }

    private boolean invert() {
        return flag(svc, PREF_INVERT, false);
    }

    private boolean closeOnLaunch() {
        return flag(svc, PREF_CLOSE_LAUNCH, false);
    }

    /** Максимальный шаг за тик, px. */
    private float maxStep() {
        return h * num(svc, PREF_SPEED, 3) / 100f;
    }

    /** Длина свайпа/скролла по вертикали, px. */
    private float stepPx(boolean vertical) {
        return (vertical ? h : w) * num(svc, PREF_STEP, 20) / 100f;
    }

    private int swipeMs() {
        return num(svc, PREF_SWIPE_MS, 120);
    }

    // ------------------------------------------------------------------ включение

    /** Режим включён. */
    public boolean isOn() {
        return view != null;
    }

    /** Координаты курсора, px (главный поток). */
    public int x() {
        return x;
    }

    public int y() {
        return y;
    }

    /** Состояние для HTTP (читается не главным потоком). */
    public JSONObject info() {
        JSONObject o = settingsJson(svc);
        try {
            o.put("on", view != null);
            o.put("x", x);
            o.put("y", y);
            o.put("w", w);
            o.put("h", h);
            o.put("pick", pick);
            o.put("root", Shell.available(svc));
            o.put("pick_x", prefs(svc).contains(PREF_PICK_X) ? num(svc, PREF_PICK_X, 0) : JSONObject.NULL);
            o.put("pick_y", prefs(svc).contains(PREF_PICK_Y) ? num(svc, PREF_PICK_Y, 0) : JSONObject.NULL);
        } catch (Exception ignored) {
        }
        return o;
    }

    /** Открыть режим; pick — снятие координат (OK сохраняет точку и закрывает). */
    public void open(boolean pick) {
        svc.hidePanel();
        if (view == null) addOverlay();
        this.pick |= pick;
        launchKey = svc.firingKey;
        held = 0;
        okDown = false;
        longPressed = false;
        Log.d(TAG, "mouse open pick=" + this.pick + " launchKey=" + launchKey);
    }

    public void close() {
        if (view == null) return;
        stopHold();
        handler.removeCallbacks(longFire);
        dragging = false;
        okDown = false;
        pick = false;
        launchKey = -1;
        WindowManager wm = svc.getSystemService(WindowManager.class);
        try {
            wm.removeView(view);
        } catch (Exception ignored) {
            // Оверлей могла снять система — удалять нечего.
        }
        view = null;
        Log.d(TAG, "mouse close");
    }

    public void toggle(boolean pick) {
        if (isOn()) close(); else open(pick);
    }

    private void addOverlay() {
        measure();
        x = Math.max(0, Math.min(w - 1, x));
        y = Math.max(0, Math.min(h - 1, y));
        view = new CursorView(svc);
        WindowManager wm = svc.getSystemService(WindowManager.class);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.CENTER;
        wm.addView(view, lp);
    }

    /** Полный размер экрана (курсор ходит и под системными полосами). */
    private void measure() {
        WindowManager wm = svc.getSystemService(WindowManager.class);
        if (Build.VERSION.SDK_INT >= 30) {
            Rect b = wm.getMaximumWindowMetrics().getBounds();
            w = b.width();
            h = b.height();
            return;
        }
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        w = dm.widthPixels;
        h = dm.heightPixels;
    }

    private void invalidate() {
        CursorView v = view;
        if (v != null) v.invalidate();
    }

    /** Короткая подсветка курсора после касания. */
    private void highlight() {
        highlightUntil = SystemClock.uptimeMillis() + 160;
        invalidate();
        handler.removeCallbacks(refresh);
        handler.postDelayed(refresh, 170);
    }

    // ------------------------------------------------------------------ клавиши

    /** Клавиша в режиме мыши; true — поглощена. Только главный поток. */
    public boolean onKey(KeyEvent e) {
        if (view == null) return false;
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean repeat = e.getRepeatCount() > 0;
        int code = e.getKeyCode();

        // Кнопка запуска: по умолчанию только поглощается, с настройкой close_launch —
        // закрывает режим (повторы удерживаемой кнопки не в счёт).
        if (code == launchKey && !cursorKey(code)) {
            if (down && !repeat && closeOnLaunch()) close();
            return true;
        }
        if (code == KeyEvent.KEYCODE_BACK) {
            if (closeOnLaunch()) return false; // BACK — в систему
            if (down) close();
            return true;
        }

        // Диагональные кнопки D-pad — шаг сразу в обе стороны.
        int diag = code == KeyEvent.KEYCODE_DPAD_UP_LEFT ? UP | LEFT
                : code == KeyEvent.KEYCODE_DPAD_DOWN_LEFT ? DOWN | LEFT
                : code == KeyEvent.KEYCODE_DPAD_DOWN_RIGHT ? DOWN | RIGHT
                : code == KeyEvent.KEYCODE_DPAD_UP_RIGHT ? UP | RIGHT : 0;
        if (diag != 0) {
            if (down && !repeat) moveBy(dirX(diag) * firstStep(), dirY(diag) * firstStep());
            return true;
        }

        int fx = 0, fy = 0;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                onDir(UP, down, repeat);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                onDir(DOWN, down, repeat);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                onDir(LEFT, down, repeat);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                onDir(RIGHT, down, repeat);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A: // геймпад: A и Button 1 — клик
            case KeyEvent.KEYCODE_BUTTON_1:
                onOk(down, repeat);
                return true;
            case KeyEvent.KEYCODE_PAGE_UP:
                fy = 1; // скролл вверх: палец вниз
                break;
            case KeyEvent.KEYCODE_PAGE_DOWN:
                fy = -1;
                break;
            case KeyEvent.KEYCODE_8:
                fy = -1;
                break;
            case KeyEvent.KEYCODE_2:
                fy = 1;
                break;
            case KeyEvent.KEYCODE_4:
                fx = -1;
                break;
            case KeyEvent.KEYCODE_6:
                fx = 1;
                break;
            default:
                return false; // прочие кнопки — как обычно (назначения, система)
        }
        if (down && !repeat && !okDown) {
            highlight();
            swipeFromCursor(fx, fy);
        }
        return true;
    }

    private static boolean cursorKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_BUTTON_1:
            case KeyEvent.KEYCODE_BACK:
                return true;
            default:
                return false;
        }
    }

    private static int dirX(int dir) {
        return (dir & LEFT) != 0 ? -1 : (dir & RIGHT) != 0 ? 1 : 0;
    }

    private static int dirY(int dir) {
        return (dir & UP) != 0 ? -1 : (dir & DOWN) != 0 ? 1 : 0;
    }

    /** Направление D-pad. */
    private void onDir(int bit, boolean down, boolean repeat) {
        int i = Integer.numberOfTrailingZeros(bit);
        int dx = dirX(bit);
        int dy = dirY(bit);
        long now = SystemClock.uptimeMillis();
        if (!down) {
            held &= ~bit;
            updateHold();
            if (!repeat) dirUpAt[i] = now;
            return;
        }
        if (repeat) return; // движение при удержании — своим тикером
        boolean second = now - dirUpAt[i] < Mappings.doubleMs(svc);
        dirUpAt[i] = 0;
        if (held == 0) heldSince = now;
        held |= bit;
        updateHold();
        // Двойной клик по направлению — свайп (без задержки на окно двойного).
        if (second && flag(svc, PREF_SWIPE_DOUBLE, true)) {
            highlight();
            swipeFromCursor(dx, dy);
            return;
        }
        moveBy(dx * firstStep(), dy * firstStep());
    }

    /** Стартовый шаг одного нажатия (разгон начинается с него). */
    private float firstStep() {
        float max = maxStep();
        return max * (flag(svc, PREF_ACCEL, true) ? START_K : PLAIN_K);
    }

    /** Держать тикер, пока зажато хоть одно направление. */
    private void updateHold() {
        if (held == 0) {
            handler.removeCallbacks(moveTick);
            ticking = false;
        } else if (!ticking) {
            ticking = true;
            handler.postDelayed(moveTick, TICK_MS);
        }
    }

    private void stopHold() {
        held = 0;
        handler.removeCallbacks(moveTick);
        ticking = false;
    }

    /** Тик удержания: шаг с разгоном. */
    private void step() {
        if (held == 0) {
            ticking = false;
            return;
        }
        int dx = dirX(held);
        int dy = dirY(held);
        float max = maxStep();
        float k;
        if (flag(svc, PREF_ACCEL, true)) {
            k = START_K + (1 - START_K) * Math.min(1f,
                    (SystemClock.uptimeMillis() - heldSince) / (float) ACCEL_MS);
        } else {
            k = PLAIN_K;
        }
        moveBy(dx * max * k, dy * max * k);
        handler.postDelayed(moveTick, TICK_MS);
    }

    /** OK: клик на отпускании; удержание дольше долгого порога — долгий клик/захват. */
    private void onOk(boolean down, boolean repeat) {
        if (down) {
            if (repeat || okDown) return;
            okDown = true;
            longPressed = false;
            highlight();
            handler.postDelayed(longFire, Mappings.longMs(svc));
            return;
        }
        if (!okDown) return; // DOWN ушёл ещё до включения режима
        okDown = false;
        handler.removeCallbacks(longFire);
        if (longPressed) return; // долгий клик уже ушёл
        if (dragging) {
            // Отпустить: один draganddrop от точки захвата до текущего курсора.
            dragging = false;
            final int gx = grabX, gy = grabY, tx = x, ty = y;
            SHELL.execute(() -> inj("input draganddrop " + gx + " " + gy
                    + " " + tx + " " + ty + " 300"));
            highlight();
            return;
        }
        if (pick) {
            prefs(svc).edit().putInt(PREF_PICK_X, x).putInt(PREF_PICK_Y, y).apply();
            Toast.makeText(svc, svc.getString(R.string.mouse_probe_coords, x, (int) y), Toast.LENGTH_LONG).show();
            Log.d(TAG, "mouse pick " + x + "," + y);
            close();
            return;
        }
        tap(x, y, false);
    }

    // ------------------------------------------------------------------ движение

    /** Абсолютная позиция (px). */
    public void moveTo(float nx, float ny) {
        stopHold();
        moveBy(nx - x, ny - y);
    }

    /** Сдвиг (px). */
    public void moveBy(float dx, float dy) {
        x = Math.max(0, Math.min(w - 1, Math.round(x + dx)));
        y = Math.max(0, Math.min(h - 1, Math.round(y + dy)));
        // Курсор упёрся в край по направлению удержания — прокрутка от края.
        int pushX = dx > 0 ? (x >= w - 1 ? 1 : 0) : dx < 0 ? (x <= 0 ? -1 : 0) : 0;
        int pushY = dy > 0 ? (y >= h - 1 ? 1 : 0) : dy < 0 ? (y <= 0 ? -1 : 0) : 0;
        long now = SystemClock.uptimeMillis();
        if ((pushX != 0 || pushY != 0) && flag(svc, PREF_EDGE, false)
                && now - lastEdgeSwipe > EDGE_MS) {
            lastEdgeSwipe = now;
            edgeScroll(pushX, pushY);
        }
        invalidate();
    }

    /** Скролл на длину шага в направлении «дальше по нажатию»: Ch+ — вверх (палец вниз). */
    public void scrollPage(boolean up) {
        swipeFromCursor(0, up ? 1 : -1);
    }

    /** Свайп от курсора: палец в направлении (fx, fy). */
    public void swipeDir(int fx, int fy) {
        swipeFromCursor(fx, fy);
    }

    private void swipeFromCursor(int fx, int fy) {
        if (invert()) {
            fx = -fx;
            fy = -fy;
        }
        float len = stepPx(fy != 0);
        highlight();
        swipe(x, y, x + fx * len, y + fy * len);
    }

    /**
     * Прокрутка от края экрана: курсор упёрся в край по направлению (dx, dy) —
     * содержимое уезжает в эту же сторону, свайп начинается с отступом от края.
     */
    private void edgeScroll(int dx, int dy) {
        int fx = -dx, fy = -dy;
        if (invert()) {
            fx = -fx;
            fy = -fy;
        }
        float thr = num(svc, PREF_EDGE_THRESHOLD, 3) / 100f;
        float sx = dx > 0 ? w * (1 - thr) : dx < 0 ? w * thr : x;
        float sy = dy > 0 ? h * (1 - thr) : dy < 0 ? h * thr : y;
        float len = stepPx(fy != 0);
        swipe(sx, sy, sx + fx * len, sy + fy * len);
    }

    // ------------------------------------------------------------------ касания

    /** Тап (longClick — долгий клик) в точке. */
    public void tap(float tx, float ty, boolean longClick) {
        highlight();
        if (shellOnly()) {
            shellTap(tx, ty, longClick);
            return;
        }
        Path p = new Path();
        p.moveTo(tx, ty);
        long dur = longClick ? ViewConfiguration.getLongPressTimeout() + 200 : TAP_MS;
        if (!gesture(new GestureDescription.Builder()
                .addStroke(new StrokeDescription(p, 0, dur)).build())
                && Shell.available(svc)) {
            shellTap(tx, ty, longClick);
        }
    }

    /** Свайп (жест пальцем) от курсора — длительность из настроек. */
    public void swipe(float x1, float y1, float x2, float y2) {
        swipeAt(x1, y1, x2, y2, swipeMs());
    }

    /** Свайп по координатам с явной длительностью (для /touch c x2/y2). */
    public void swipeAt(float x1, float y1, float x2, float y2, int ms) {
        if (shellOnly()) {
            shellSwipe(x1, y1, x2, y2);
            return;
        }
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        if (!gesture(new GestureDescription.Builder()
                .addStroke(new StrokeDescription(p, 0, ms)).build())
                && Shell.available(svc)) {
            shellSwipe(x1, y1, x2, y2);
        }
    }

    /** true — инжект только через su input. */
    private boolean shellOnly() {
        String mode = inputMode(svc);
        return ("shell".equals(mode) && Shell.available(svc))
                || ("adb".equals(mode) && AdbClient.portOpen());
    }

    private boolean gesture(GestureDescription g) {
        try {
            boolean ok = svc.dispatchGesture(g, null, handler);
            if (!ok) Log.d(TAG, "dispatchGesture refused");
            return ok;
        } catch (Exception e) {
            Log.d(TAG, "dispatchGesture failed: " + e);
            return false;
        }
    }

    private void shellTap(float tx, float ty, boolean longClick) {
        String at = Math.round(tx) + " " + Math.round(ty);
        String cmd = longClick ? "input swipe " + at + " " + at + " 700" : "input tap " + at;
        SHELL.execute(() -> inj(cmd));
    }

    private void shellSwipe(float x1, float y1, float x2, float y2) {
        String cmd = "input swipe " + Math.round(x1) + " " + Math.round(y1) + " "
                + Math.round(x2) + " " + Math.round(y2) + " " + swipeMs();
        SHELL.execute(() -> inj(cmd));
    }

    /** OK удержан дольше долгого порога. */
    private void longClick() {
        if (!okDown) return;
        longPressed = true;
        if (pick) return; // в режиме снятия координат долгий OK ничего не нажимает
        // Shell-канал умеет draganddrop — долгий OK захватывает, OK отпускает
        // одним перетаскиванием (непрерывный drag без инжектора невозможен).
        if (inputHasDrag()) {
            dragging = true;
            grabX = x;
            grabY = y;
            highlight();
            Toast.makeText(svc, R.string.mouse_grab_hint,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        tap(x, y, true);
    }

    /** Поддерживает ли input перетаскивание (проверка один раз). */
    private boolean inputHasDrag() {
        Boolean v = hasDrag;
        if (v == null) {
            String help = "adb".equals(inputMode(svc))
                    ? AdbClient.exec(svc, "input 2>&1", 5000)
                    : Shell.suOut("input 2>&1");
            v = help != null && help.contains("draganddrop");
            hasDrag = v;
        }
        return v;
    }

    // ------------------------------------------------------------------ оверлей

    /** Прозрачный слой: рисует только курсор в позиции (x, y). */
    private final class CursorView extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrow = new Path();
        private final float r;

        CursorView(Context c) {
            super(c);
            float dp = getResources().getDisplayMetrics().density;
            r = 11 * dp;
            fill.setColor(0xA3FFFFFF);
            line.setColor(0x96101010);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(1.5f * dp);
            ring.setColor(0xCCFFFFFF);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(2 * dp);
            // Стрелка-указатель остриём в точке клика.
            float s = 17 * dp;
            arrow.moveTo(0, 0);
            arrow.lineTo(0, s);
            arrow.lineTo(0.21f * s, 0.79f * s);
            arrow.lineTo(0.37f * s, 1.15f * s);
            arrow.lineTo(0.51f * s, 1.09f * s);
            arrow.lineTo(0.35f * s, 0.74f * s);
            arrow.lineTo(0.65f * s, 0.74f * s);
            arrow.close();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int save = canvas.save();
            canvas.translate(x, y);
            if (arrow()) {
                canvas.drawPath(arrow, fill);
                canvas.drawPath(arrow, line);
            } else {
                canvas.drawCircle(0, 0, r, fill);
                canvas.drawCircle(0, 0, r, line);
            }
            // Кольцо — подсветка после клика.
            if (SystemClock.uptimeMillis() < highlightUntil) {
                canvas.drawCircle(0, 0, r * 1.8f, ring);
            }
            canvas.restoreToCount(save);
        }
    }
}
