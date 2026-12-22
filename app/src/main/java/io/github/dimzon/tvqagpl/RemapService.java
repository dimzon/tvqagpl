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
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Служба спецвозможностей: перехватывает кнопки пульта (flagRequestFilterKeyEvents)
 * и выполняет назначенные действия. Назначенное кнопкой событие поглощается
 * (return true), неназначенное проходит в систему как есть.
 */
public final class RemapService extends AccessibilityService {

    private static final String TAG = "tvQaGPL";

    private static volatile RemapService instance;

    /** Корневой view панели быстрых действий; null — панель закрыта. */
    private View panelView;

    /** Тайлы панели (последний — «закрыть»); фокус ведём сами по индексу. */
    private final List<android.view.View> panelButtons = new ArrayList<>();
    private int panelFocus;

    /** Синтетические коды getevent-назначений: 2000 + linux-сканкод. */
    public static final int GETEVENT_BASE = 2000;

    /** Читатель сырых evdev-кнопок (su getevent); null — не запущен. */
    private GeteventReader geReader;

    /** Корневой view оверлея часов; null — закрыты. */
    private View clockView;
    /** Тиковый колбэк обновления времени. */
    private Runnable clockTicker;
    private int tickCount;

    /** Машина нажатий: по коду кнопки — текущее состояние и таймеры. */
    final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<Integer, PressState> presses = new HashMap<>();

    /** Режим мыши (оверлей-курсор); null — до подключения службы. */
    private MouseMode mouse;
    /** Кнопка, для которой машина нажатий исполняет назначение (−1 — вне машины). */
    int firingKey = -1;

    /** Состояние машины нажатий одной кнопки. */
    private static final class PressState {
        Runnable emuStop;
        Mappings.Presses actions;
        boolean downSeen;           // DOWN проходил через машину (без него UP — не нажатие)
        boolean longFired;          // долгое уже выполнилось при удержании
        boolean clickPending;       // короткое отложено в ожидании двойного
        boolean doubleArmed;        // прошло короткое, ждём второе для двойного
        boolean doubleFired;        // двойное уже выполнилось
        Runnable timer;             // активный таймер (долгое/короткое-после-окна)
    }

    @Override
    protected void onServiceConnected() {
        instance = this;
        mouse = new MouseMode(this);
        Log.d("tvQaGPL", "connected");
        startGeteventIfNeeded();
        seedForeground();
        handler.post(sleepCountdownTick);
        Triggers.rescheduleAll(this);
        // HTTP API поднимаем, если пользователь включал его кнопкой.
        if (getSharedPreferences("settings", MODE_PRIVATE).getBoolean("http_enabled", false)) {
            try {
                HttpApiServer.shared(this).start(HttpApiServer.port(this));
            } catch (Exception e) {
                Log.d(TAG, "http autostart failed: " + e.getMessage());
            }
        }
    }

    @Override
    public void onDestroy() {
        stopGetevent();
        if (mouse != null) mouse.close();
        hidePanel();
        hideClock();
        if (sleepCountdownView != null) {
            try {
                getSystemService(WindowManager.class)
                        .removeView(sleepCountdownView);
            } catch (Exception ignored) {
            }
            sleepCountdownView = null;
        }
        handler.removeCallbacksAndMessages(null);
        presses.clear();
        instance = null;
        super.onDestroy();
    }

    /** Запускает getevent-читатель, если есть getevent-назначения (коды 2000+). */
    public void startGeteventIfNeeded() {
        if (geReader != null) return;
        for (int code : Mappings.all(this).keySet()) {
            if (code < GETEVENT_BASE) continue;
            geReader = new GeteventReader("/dev/input/event0", (linuxCode, down) ->
                    handler.post(() -> onEvdevKey(linuxCode, down)));
            geReader.start();
            Log.d(TAG, "getevent reader started");
            return;
        }
    }

    public void stopGetevent() {
        if (geReader != null) {
            geReader.stop();
            geReader = null;
            Log.d(TAG, "getevent reader stopped");
        }
    }

    public boolean isGeteventRunning() {
        return geReader != null && geReader.isRunning();
    }

    /**
     * Сырая evdev-кнопка (SU-канал): событие уже ушло в систему, здесь оно
     * питает ту же машину нажатий под синтетическим кодом 2000+сканкод.
     */
    private void onEvdevKey(int linuxCode, boolean down) {
        int synthetic = GETEVENT_BASE + linuxCode;
        long now = SystemClock.uptimeMillis();
        KeyEvent ke = new KeyEvent(now, now,
                down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, synthetic, 0);
        handleMappedKey(synthetic, ke);
    }

    /** Живет ли служба (для статусной строки в приложении). */
    public static boolean isRunning() {
        return instance != null;
    }

    /**
     * Запуск активити из службы: на PIE+ (targetSdk 28+) startActivity из фона
     * блокируется без исключений, поэтому при наличии su выполняем am start
     * (канал tvQA); иначе — startActivity (на 10+ спецвозможностям разрешено).
     */
    public static void launch(AccessibilityService svc, Intent intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Shell.launchIntent(svc, intent)) return;
        svc.startActivity(intent);
    }

    /** Текущий экземпляр службы для исполнения действий (null — не запущена). */
    public static AccessibilityService peekInstance() {
        return instance;
    }

    /** Живой RemapService или null. */
    public static RemapService peek() {
        return instance;
    }

    // ------------------------------------------------------------------ режим мыши

    /** Выполнить на главном потоке и дождаться (поток HTTP ждёт результата). */
    @SuppressWarnings("unchecked")
    private static <T> T callMain(java.util.concurrent.Callable<T> op, T fallback) {
        RemapService s = instance;
        if (s == null) return fallback;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                return op.call();
            } catch (Exception e) {
                return fallback;
            }
        }
        final Object[] out = new Object[1];
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        s.handler.post(() -> {
            try {
                out[0] = op.call();
            } catch (Exception ignored) {
                // Ошибка на главном потоке — вызывающий получает fallback.
            } finally {
                done.countDown();
            }
        });
        try {
            done.await(1000, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return out[0] != null ? (T) out[0] : fallback;
    }

    /** Открыть (true), закрыть (false) или переключить (null) курсор. */
    public static void mouseSet(Boolean on, boolean pick) {
        callMain(() -> {
            RemapService s = instance;
            if (on == null) s.mouse.toggle(pick);
            else if (on) s.mouse.open(pick);
            else s.mouse.close();
            return true;
        }, false);
    }

    /** Движение курсора: абсолютные координаты (x, y) или сдвиг (dx, dy) в px. */
    public static void mouseMove(Float x, Float y, Float dx, Float dy) {
        callMain(() -> {
            RemapService s = instance;
            if (!s.mouse.isOn()) s.mouse.open(false);
            if (x != null || y != null) {
                s.mouse.moveTo(x != null ? x : s.mouse.x(), y != null ? y : s.mouse.y());
            }
            if (dx != null || dy != null) s.mouse.moveBy(dx != null ? dx : 0, dy != null ? dy : 0);
            return true;
        }, false);
    }

    /** Клик курсором: longClick — долгий; при координатах курсор сначала переносится. */
    public static void mouseClick(boolean longClick, Float x, Float y) {
        if (x != null || y != null) mouseMove(x, y, null, null);
        callMain(() -> {
            RemapService s = instance;
            s.mouse.tap(s.mouse.x(), s.mouse.y(), longClick);
            return true;
        }, false);
    }

    /** Снимок состояния курсора и настроек режима (любой поток). */
    public org.json.JSONObject mouseInfo() {
        return mouse != null ? mouse.info() : MouseMode.settingsJson(this);
    }

    /** Тап по координатам без режима мыши. */
    public static void touch(float x, float y, boolean longClick) {
        callMain(() -> {
            instance.mouse.tap(x, y, longClick);
            return true;
        }, false);
    }

    /** Жест пальцем от курсора (fx, fy — направление, −1/0/1). */
    public static void mouseSwipe(int fx, int fy) {
        callMain(() -> {
            RemapService s = instance;
            if (!s.mouse.isOn()) s.mouse.open(false);
            s.mouse.swipeDir(fx, fy);
            return true;
        }, false);
    }

    /**
     * Исполнение Android-кода клавиши без инжекта: медиа и громкость — через
     * AudioManager, глобальные действия — через performGlobalAction.
     * false — для этого кода у нас нет беспривилегированного исполнения.
     */
    public static boolean performKeycode(Context c, int code) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        switch (code) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                return dispatchMedia(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                return dispatchMedia(am, KeyEvent.KEYCODE_MEDIA_PLAY);
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                return dispatchMedia(am, KeyEvent.KEYCODE_MEDIA_PAUSE);
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                return dispatchMedia(am, KeyEvent.KEYCODE_MEDIA_NEXT);
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                return dispatchMedia(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS);
            case KeyEvent.KEYCODE_MEDIA_STOP:
                return dispatchMedia(am, KeyEvent.KEYCODE_MEDIA_STOP);
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                return dispatchMedia(am, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD);
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                return dispatchMedia(am, KeyEvent.KEYCODE_MEDIA_REWIND);
            case KeyEvent.KEYCODE_VOLUME_UP:
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0);
                return true;
            case KeyEvent.KEYCODE_VOLUME_DOWN:
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0);
                return true;
            case KeyEvent.KEYCODE_VOLUME_MUTE:
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0);
                return true;
            default:
                return globalAction(code);
        }
    }

    private static boolean dispatchMedia(AudioManager am, int code) {
        long now = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0));
        return true;
    }

    /** Часть кодов клавиш исполняется глобальными действиями службы. */
    private static boolean globalAction(int code) {
        AccessibilityService svc = instance;
        if (svc == null) return false;
        Integer action;
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
                action = AccessibilityService.GLOBAL_ACTION_BACK;
                break;
            case KeyEvent.KEYCODE_HOME:
                action = AccessibilityService.GLOBAL_ACTION_HOME;
                break;
            case KeyEvent.KEYCODE_APP_SWITCH:
                action = AccessibilityService.GLOBAL_ACTION_RECENTS;
                break;
            case 186: /* KEYCODE_NOTIFICATIONS */
                action = AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS;
                break;
            default:
                return false;
        }
        return svc.performGlobalAction(action);
    }

    // ------------------------------------------------------------------ лок приложений

    private static final String LOCK_PREFS = "lock";
    private LinearLayout lockView;
    private TextView lockDots;
    private String lockEntry = "";
    /** Приложение, разблокированное последним, и до какого времени пускает. */
    private String lockFg = "";
    private long lockUntil;

    private static android.content.SharedPreferences lockPrefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(LOCK_PREFS, Context.MODE_PRIVATE);
    }

    private String lastTrigFg = null;
    private long lastVolumeAt;
    /** Volume buttons fix: поглотить повторные volume-кнопки в окне (мс). */
    private long volumeFixMs() {
        return getSharedPreferences("settings", MODE_PRIVATE)
                .getLong("volume_fix_ms", 0);
    }

    /** Триггеры app_fg/app_bg: один прогон на фактическую смену приложения. */
    private void checkAppTriggers() {
        if (fgPackage.equals(lastTrigFg)) return;
        String prev = lastTrigFg == null ? prevPackage : lastTrigFg;
        lastTrigFg = fgPackage;
        for (Triggers.Entry e : Triggers.all(this)) {
            if (!e.enabled) continue;
            boolean hit;
            if ("app_fg".equals(e.type)) {
                hit = matchPkg(e.pkg, fgPackage);
            } else if ("app_bg".equals(e.type)) {
                hit = matchPkg(e.pkg, prev) && !matchPkg(e.pkg, fgPackage);
            } else {
                continue;
            }
            if (hit) {
                try {
                    MappingAction.parse(e.spec).perform(this);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static boolean matchPkg(String list, String pkg) {
        if (list == null || pkg == null || pkg.isEmpty()) return false;
        for (String one : list.split(",")) {
            if (one.trim().equals(pkg)) return true;
        }
        return false;
    }

    // -------------------------------------------------- combo/sequence

    /** Зажатые сейчас коды (Android keycodes). */
    private final java.util.Set<Integer> heldKeys = new java.util.HashSet<>();
    /** Журнал нажатий: {keycode, elapsedRealtime}; последние 32. */
    private final java.util.ArrayDeque<long[]> pressLog = new java.util.ArrayDeque<>();
    /** Сработавшие combo (пока все кнопки не отпустят — не повторяем). */
    private final java.util.Set<String> firedCombos = new java.util.HashSet<>();

    /**
     * Combo/Sequence на каждом DOWN/UP (до машины). true — сработало,
     * событие поглотить (но отдельные назначения при этом не блокируются —
     * combo/sequence добавочные триггеры, как Trigger type в tvQA).
     */
    private boolean checkMultiPress(KeyEvent event) {
        int code = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            heldKeys.add(code);
            long now = SystemClock.elapsedRealtime();
            pressLog.addLast(new long[]{code, now});
            while (pressLog.size() > 32) pressLog.removeFirst();
            // combo: все ключи зажаты и не были отмечены сработавшими
            for (MultiPress.Entry e : MultiPress.all(this)) {
                if (!e.enabled || !"combo".equals(e.type) || e.keys.length < 2) continue;
                boolean all = true;
                for (int k : e.keys) {
                    if (!heldKeys.contains(k)) {
                        all = false;
                        break;
                    }
                }
                String mark = "c" + e.uid;
                if (all && firedCombos.add(mark)) {
                    fireMulti(e.spec);
                    return true;
                }
            }
            // sequence: последние N нажатий совпали по порядку и в окне
            for (MultiPress.Entry e : MultiPress.all(this)) {
                if (!e.enabled || !"sequence".equals(e.type) || e.keys.length < 2) continue;
                if (matchSequence(e.keys, e.win, now)) {
                    // очистить журнал, чтобы одна последовательность не
                    // засчиталась дважды на последующих нажатиях
                    for (int k : e.keys) {
                        while (!pressLog.isEmpty() && pressLog.peekFirst()[0] == k) {
                            pressLog.removeFirst();
                        }
                    }
                    fireMulti(e.spec);
                    return true;
                }
            }
            return false;
        }
        // UP: снять с зажатых и со «сработавших» combo
        heldKeys.remove(code);
        firedCombos.removeIf(mark -> !heldKeysContainsAll(mark));
        return false;
    }

    private boolean heldKeysContainsAll(String comboMark) {
        for (MultiPress.Entry e : MultiPress.all(this)) {
            if (("c" + e.uid).equals(comboMark)) {
                for (int k : e.keys) {
                    if (!heldKeys.contains(k)) return false;
                }
                return true;
            }
        }
        return false;
    }

    /** Последние keys.length нажатий совпали с порядком и в пределах окна. */
    private boolean matchSequence(int[] keys, long winMs, long now) {
        if (pressLog.size() < keys.length) return false;
        java.util.Iterator<long[]> it = pressLog.descendingIterator();
        for (int i = keys.length - 1; i >= 0; i--) {
            if (!it.hasNext()) return false;
            long[] rec = it.next();
            if (rec[0] != keys[i]) return false;
            if (now - rec[1] > winMs) return false;
        }
        return true;
    }

    private void fireMulti(String spec) {
        try {
            MappingAction.parse(spec).perform(this);
        } catch (Exception ignored) {
        }
    }

    /** Проверить переднее приложение: заблокировано и не разблокировано недавно? */
    private void checkLock() {
        // Ушли с заблокированного приложения (оно умерло) — лок больше не нужен.
        if (lockView != null && !isLockedFg()) {
            hideLock(0);
            return;
        }
        if (lockView != null || lockPrefs(this).getString("pin", "").isEmpty()) return;
        String pin = lockPrefs(this).getString("pin", "");
        String apps = lockPrefs(this).getString("apps", "");
        if (pin.isEmpty() || apps.isEmpty() || fgPackage.isEmpty()) return;
        boolean locked = false;
        for (String pkg : apps.split(",")) {
            if (pkg.trim().equals(fgPackage)) {
                locked = true;
                break;
            }
        }
        if (!locked) return;
        if (fgPackage.equals(lockFg) && SystemClock.elapsedRealtime() < lockUntil) return;
        showLock();
    }

    /** Переднее приложение входит в список лока. */
    private boolean isLockedFg() {
        String apps = lockPrefs(this).getString("apps", "");
        if (apps.isEmpty() || fgPackage.isEmpty()) return false;
        for (String pkg : apps.split(",")) {
            if (pkg.trim().equals(fgPackage)) return true;
        }
        return false;
    }

    /** Оверлей ввода PIN: гасит экран приложения, пульт ведёт ввод (главный поток). */
    private void showLock() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(this::showLock);
            return;
        }
        WindowManager wm = getSystemService(WindowManager.class);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(android.view.Gravity.CENTER);
        root.setBackgroundColor(0xEE100C1A);
        TextView hint = new TextView(this);
        hint.setText(getString(R.string.lock_hint));
        hint.setTextSize(18);
        hint.setTextColor(0xFFEDE9F7);
        hint.setGravity(android.view.Gravity.CENTER);
        root.addView(hint, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        lockDots = new TextView(this);
        lockDots.setText("");
        lockDots.setTextSize(48);
        lockDots.setTextColor(0xFF4FC3F7);
        lockDots.setGravity(android.view.Gravity.CENTER);
        root.addView(lockDots, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        wm.addView(root, lp);
        lockView = root;
        lockEntry = "";
        Log.d(TAG, "lock shown for " + fgPackage);
    }

    private void hideLock(long unlockForMs) {
        if (lockView == null) return;
        WindowManager wm = getSystemService(WindowManager.class);
        try {
            wm.removeView(lockView);
        } catch (Exception ignored) {
        }
        lockView = null;
        lockFg = fgPackage;
        lockUntil = SystemClock.elapsedRealtime() + unlockForMs;
        Log.d(TAG, "unlocked " + fgPackage);
    }

    // -------------------------------------------------- игнор/выключатель ремапа

    private static android.view.View blackView;

    /** Чёрный экран (без сна): показать/скрыть (любой поток). */
    public void toggleBlack() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(this::toggleBlack);
            return;
        }
        WindowManager wm = getSystemService(WindowManager.class);
        if (blackView != null) {
            try {
                wm.removeView(blackView);
            } catch (Exception ignored) {
            }
            blackView = null;
            return;
        }
        android.view.View v = new android.view.View(this);
        v.setBackgroundColor(0xFF000000);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        wm.addView(v, lp);
        blackView = v;
    }

    static boolean blackOn() {
        RemapService s = instance;
        return s != null && s.blackView != null;
    }

    /** Ремаппинг включён? (выключатель живёт в настройках, читается на лету). */
    static boolean mappingEnabled() {
        RemapService s = instance;
        return s == null || s.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getBoolean("mapping_enabled", true);
    }

    /** Включить/выключить/переключить ремаппинг (любой поток). */
    static void setMappingEnabled(AccessibilityService svc, Boolean on) {
        boolean cur = mappingEnabled();
        boolean next = on != null ? on : !cur;
        svc.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .edit().putBoolean("mapping_enabled", next).apply();
    }

    /** Переднее приложение в игнор-листе (ремаппинг целиком отключён)? */
    static boolean fgIgnored() {
        RemapService s = instance;
        if (s == null) return false;
        String list = s.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getString("ignore_apps", "");
        if (list.isEmpty() || s.fgPackage.isEmpty()) return false;
        for (String pkg : list.split(",")) {
            if (pkg.trim().equals(s.fgPackage)) return true;
        }
        return false;
    }

    /** Клавиша при открытом локе; true — поглощена. */
    private boolean lockKey(KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return true;
        int code = event.getKeyCode();
        // Цифры: 0-9 (7..16) и numpad 0-9 (144..153).
        int digit = -1;
        if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) {
            digit = code - KeyEvent.KEYCODE_0;
        } else if (code >= KeyEvent.KEYCODE_NUMPAD_0 && code <= KeyEvent.KEYCODE_NUMPAD_9) {
            digit = code - KeyEvent.KEYCODE_NUMPAD_0;
        }
        String pin = lockPrefs(this).getString("pin", "");
        long timeoutMin = lockPrefs(this).getLong("timeout_min", 1);
        if (digit >= 0) {
            lockEntry += String.valueOf(digit);
            if (lockEntry.length() > pin.length()) lockEntry = lockEntry.substring(1);
            StringBuilder dots = new StringBuilder();
            for (int i = 0; i < lockEntry.length(); i++) dots.append('•');
            lockDots.setText(dots);
            return true;
        }
        if (code == KeyEvent.KEYCODE_BACK) {
            lockEntry = "";
            lockDots.setText("");
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
            if (lockEntry.equals(pin)) {
                hideLock(timeoutMin * 60_000L);
            } else {
                lockEntry = "";
                lockDots.setText("✗");
                handler.postDelayed(() -> {
                    if (lockDots != null) lockDots.setText("");
                }, 700);
            }
            return true;
        }
        return true; // при локе всё остальное глотаем
    }

    /** Закрыть все наши оверлеи (кроме лока) — действие CLOSE_MENUS. Любой поток. */
    public void closeOverlays() {
        handler.post(() -> {
            if (panelView != null) hidePanel();
            if (dockView != null) hideDock();
            if (clockView != null) hideClock();
            if (menuView != null) hideMenu();
            if (listMenuView != null) hideListMenu();
            if (widgetView != null) hideWebWidget();
            if (sysInfoView != null) toggleSysInfo();
            if (nightView != null) toggleNight();
            if (blackView != null) toggleBlack();
            if (mouse != null && mouse.isOn()) mouse.close();
            if (recentView != null) hideRecent();
        });
    }

    static boolean lockActive() {
        RemapService s = instance;
        return s != null && s.lockView != null;
    }

    /** Лок выключен через API — снять оверлей немедленно (не ждать смены окна). */
    static void dismissLock() {
        RemapService s = instance;
        if (s == null) return;
        s.handler.post(() -> {
            if (s.lockView != null) {
                WindowManager wm = s.getSystemService(WindowManager.class);
                try {
                    wm.removeView(s.lockView);
                } catch (Exception ignored) {
                }
                s.lockView = null;
            }
        });
    }

    /** Приложение в списке лока (для {app.locked:<pkg>}). */
    static boolean appLocked(Context c, String pkg) {
        String apps = lockPrefs(c).getString("apps", "");
        for (String one : apps.split(",")) {
            if (one.trim().equals(pkg)) return true;
        }
        return false;
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();

        // Чёрный экран: любая кнопка выключает.
        if (blackView != null) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) toggleBlack();
            return true;
        }

        // Лок приложений: пульт целиком уходит во ввод PIN.
        if (lockView != null && lockKey(event)) return true;

        // Веб-виджет: BACK закрывает, прочие кнопки уходят в систему.
        if (widgetView != null) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_BACK) {
                hideWebWidget();
            }
            return true;
        }

        // Часы открыты: любая кнопка закрывает (экранное время без управления).
        if (clockView != null) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) hideClock();
            return true;
        }

        // Недавние приложения: D-pad ведёт, OK запускает, BACK закрывает.
        if (recentView != null) {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return true;
            if (code == KeyEvent.KEYCODE_BACK) {
                hideRecent();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) {
                moveRecentFocus(-1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                moveRecentFocus(1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                activateRecent();
                return true;
            }
            return true;
        }

        // Списковый overlay-меню (сон-таймер, dock context): D-pad/OK/BACK.
        if (listMenuView != null) {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return true;
            if (code == KeyEvent.KEYCODE_BACK) {
                hideListMenu();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_UP) {
                moveListMenuFocus(-1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                moveListMenuFocus(1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                int i = listMenuFocus;
                Runnable r = i >= 0 && i < listMenuRunnables.size()
                        ? listMenuRunnables.get(i) : null;
                hideListMenu();
                if (r != null) r.run();
                return true;
            }
            return true;
        }

        // Док приложений: D-pad ведёт, OK запускает, BACK закрывает,
        // long-press MENU — режим сортировки (LEFT/RIGHT переставляют тайл).
        if (dockView != null) {
            // ОК отпущен раньше 600 мс → запуск приложения; позже — меню уже открыто.
            if (event.getAction() == KeyEvent.ACTION_UP
                    && (code == KeyEvent.KEYCODE_DPAD_CENTER
                    || code == KeyEvent.KEYCODE_ENTER)) {
                if (dockOkLong != null) handler.removeCallbacks(dockOkLong);
                if (!dockOkLongFired && !dockMoving) {
                    int i = dockFocus;
                    Intent li = i >= 0 && i < dockIntents.size() ? dockIntents.get(i) : null;
                    hideDock();
                    if (li != null) launch(this, li);
                }
                return true;
            }
            if (event.getAction() != KeyEvent.ACTION_DOWN) return true;
            if (dockMoving) {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_UP) {
                    moveDockTile(-1);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    moveDockTile(1);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                        || code == KeyEvent.KEYCODE_BACK) {
                    dockMoving = false;
                    Toast.makeText(this, R.string.dock_position_saved, Toast.LENGTH_SHORT).show();
                    return true;
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_BACK) {
                hideDock();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_UP) {
                moveDockFocus(-1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                moveDockFocus(1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                // Короткое ОК (до 600 мс) — запуск на UP; долгое — контекст-меню.
                dockOkLongFired = false;
                if (dockOkLong != null) handler.removeCallbacks(dockOkLong);
                dockOkLong = () -> {
                    dockOkLongFired = true;
                    if (dockFocus >= 0 && dockFocus < dockRis.size()) {
                        showDockContextMenu(dockRis.get(dockFocus));
                    }
                };
                handler.postDelayed(dockOkLong, 600);
                return true;
            }
            if (code == KeyEvent.KEYCODE_MENU) {
                // Сортировка: LEFT/RIGHT переставляют тайлы
                dockMoving = true;
                Toast.makeText(this, R.string.dock_sort_hint, Toast.LENGTH_SHORT).show();
                return true;
            }
            return true;
        }

        // Режим мыши: курсор ведёт D-pad, OK и скролл; прочее идёт дальше.
        if (mouse != null && mouse.onKey(event)) return true;

        // Панель открыта: навигацию и ОК ведём сами (не зависим от фокуса окна и kl бокса).
        if (panelView != null) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                switch (code) {
                    case KeyEvent.KEYCODE_BACK:
                        hidePanel();
                        return true;
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                        movePanelFocus(1);
                        return true;
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                        movePanelFocus(-1);
                        return true;
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                        movePanelFocus(4);
                        return true;
                    case KeyEvent.KEYCODE_DPAD_UP:
                        movePanelFocus(-4);
                        return true;
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_SPACE:
                        activatePanelTile();
                        return true;
                    default:
                        break;
                }
            }
            return false;
        }

        // Combo/Sequence триггеры нажатий (до машины; добавочные — как tvQA).
        if (checkMultiPress(event)) return true;

        // Фильтр экрана: BACK и кнопка ночного режима снимают, прочие проходят.
        if (nightView != null && event.getAction() == KeyEvent.ACTION_DOWN) {
            if (code == KeyEvent.KEYCODE_BACK || code == 177 /* KEYCODE_NIGHT_MODE */) {
                toggleNight();
                return true;
            }
        }

        // Кастомное меню: список действий, D-pad/OK, BACK закрывает.
        if (menuView != null) {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return true;
            switch (code) {
                case KeyEvent.KEYCODE_BACK:
                    hideMenu();
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    moveMenuFocus(-1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    moveMenuFocus(1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    activateMenuItem();
                    return true;
                default:
                    hideMenu(); // посторонняя кнопка закрывает меню и уходит в систему
                    return false;
            }
        }

        // Игнор-лист приложений или выключенный ремаппинг: кнопки проходят в систему.
        if (fgIgnored() || !mappingEnabled()) return false;

        // Машина нажатий: короткое / долгое / двойное по назначениям кнопки.
        if (handleMappedKey(code, event)) return true;
        return false;
    }

    // -------------------------------------------------- ночной фильтр и sysinfo

    private android.view.View nightView;

    /** Ночной фильтр: показать/скрыть затемнение (любой поток). */
    public void toggleNight() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(this::toggleNight);
            return;
        }
        WindowManager wm = getSystemService(WindowManager.class);
        if (nightView != null) {
            try {
                wm.removeView(nightView);
            } catch (Exception ignored) {
            }
            nightView = null;
            return;
        }
        android.view.View v = new android.view.View(this);
        v.setBackgroundColor(0x66000000); // затемнение ~40%
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        wm.addView(v, lp);
        nightView = v;
    }

    static boolean nightOn() {
        RemapService s = instance;
        return s != null && s.nightView != null;
    }

        /** Countdown-оверлей сон-таймера: «Сон через M:SS» (пока таймер активен). */
    private TextView sleepCountdownView;
    private int sleepCountdownShift;
    private final Runnable sleepCountdownTick = new Runnable() {
        @Override
        public void run() {
            long at = SleepTimer.fireAt(RemapService.this);
            boolean active = at > System.currentTimeMillis();
            WindowManager wm = getSystemService(WindowManager.class);
            if (active && sleepCountdownView == null) {
                TextView tv = new TextView(RemapService.this);
                tv.setTextSize(18);
                tv.setTextColor(0xFFFFD27F);
                tv.setBackgroundColor(0x99000000);
                int p = dp(8);
                tv.setPadding(p, p, p, p);
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.BOTTOM | Gravity.END;
                sleepCountdownShift++;
                lp.y = dp(10) + dp(sleepCountdownShift % 5); // бёрнин: сдвиг старта
                try {
                    wm.addView(tv, lp);
                    sleepCountdownView = tv;
                } catch (Exception ignored) {
                }
            } else if (!active && sleepCountdownView != null) {
                try {
                    wm.removeView(sleepCountdownView);
                } catch (Exception ignored) {
                }
                sleepCountdownView = null;
            }
            if (sleepCountdownView != null) {
                long left = Math.max(0, at - System.currentTimeMillis()) / 1000;
                sleepCountdownView.setText(getString(R.string.sleep_countdown,
                        left / 60, (int) (left % 60)));
            }
            handler.postDelayed(this, 1000);
        }
    };

    private LinearLayout sysInfoView;
    private TextView sysInfoText;
    private int sysInfoTickCount;

    private final Runnable sysInfoTick = new Runnable() {
        @Override
        public void run() {
            if (sysInfoView == null) return;
            sysInfoText.setText(sysInfoLine());
            // Бёрнин-защита: сдвиг на 1dp каждые 60 с (как у часов).
            sysInfoTickCount++;
            if (sysInfoTickCount % 60 == 0) {
                int shift = (sysInfoTickCount / 60) % 5 - 2;
                sysInfoView.setTranslationY(shift * getResources().getDisplayMetrics().density);
            }
            handler.postDelayed(this, 1000);
        }
    };

    /** Оверлей системной информации: RAM, uptime, приложение, IP (любой поток). */
    public void toggleSysInfo() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(this::toggleSysInfo);
            return;
        }
        WindowManager wm = getSystemService(WindowManager.class);
        if (sysInfoView != null) {
            try {
                wm.removeView(sysInfoView);
            } catch (Exception ignored) {
            }
            sysInfoView = null;
            handler.removeCallbacks(sysInfoTick);
            return;
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xB014101F);
        int p = dp(10);
        root.setPadding(p, p, p, p);
        sysInfoText = new TextView(this);
        sysInfoText.setTextSize(12);
        int siBg = getSharedPreferences("settings", MODE_PRIVATE)
                .getInt("sysinfo_bg", 0xB014101F);
        int siFg = getSharedPreferences("settings", MODE_PRIVATE)
                .getInt("sysinfo_fg", 0xFFEEEEEE);
        sysInfoText.setTextColor(siFg);
        root.setBackgroundColor(siBg);
        root.addView(sysInfoText);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        String sipos = getSharedPreferences("settings", MODE_PRIVATE)
                .getString("sysinfo_pos", "top_start");
        switch (sipos) {
            case "top_end": lp.gravity = Gravity.TOP | Gravity.END; break;
            case "bottom_start": lp.gravity = Gravity.BOTTOM | Gravity.START; break;
            case "bottom_end": lp.gravity = Gravity.BOTTOM | Gravity.END; break;
            default: lp.gravity = Gravity.TOP | Gravity.START; break;
        }
        wm.addView(root, lp);
        sysInfoView = root;
        handler.post(sysInfoTick);
    }

    boolean sysInfoOn() {
        return sysInfoView != null;
    }

    /** Строка статистики для оверлея. */
    private String sysInfoLine() {
        String fmt = getSharedPreferences("settings", MODE_PRIVATE)
                .getString("sysinfo_format", null);
        String layout = getSharedPreferences("settings", MODE_PRIVATE)
                .getString("sysinfo_layout", "vertical");
        String app = fgPackage.isEmpty() ? "—" : fgPackage;
        long avail = 0, total = 0;
        java.util.Scanner sc = null;
        try {
            sc = new java.util.Scanner(new java.io.File("/proc/meminfo"));
            while (sc.hasNextLine()) {
                String line = sc.nextLine();
                if (line.startsWith("MemTotal:")) {
                    total = Long.parseLong(line.replaceAll("[^0-9]", ""));
                } else if (line.startsWith("MemAvailable:")) {
                    avail = Long.parseLong(line.replaceAll("[^0-9]", ""));
                    break;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (sc != null) sc.close();
        }
        long usedPct = total == 0 ? 0 : (total - avail) * 100 / total;
        long up = SystemClock.elapsedRealtime() / 1000;
        String ip = Vars.builtin(this, "network.ip");
        // Форматная строка из prefs: {ram_pct} {ram_total} {ram_used} {app} {ip} {uptime_h} {uptime_m}
        if (fmt != null && !fmt.isEmpty()) {
            return fmt.replace("{ram_pct}", String.valueOf(usedPct))
                    .replace("{ram_total}", String.valueOf(total / 1024))
                    .replace("{ram_used}", String.valueOf((total - avail) / 1024))
                    .replace("{app}", app)
                    .replace("{ip}", ip == null || ip.isEmpty() ? "—" : ip)
                    .replace("{uptime_h}", String.valueOf(up / 3600))
                    .replace("{uptime_m}", String.format("%02d", up / 60 % 60));
        }
        String ipStr = ip == null || ip.isEmpty() ? "—" : ip;
        if ("compact".equals(layout)) {
            return "RAM " + usedPct + "% | " + app + " | " + ipStr;
        }
        if ("horizontal".equals(layout)) {
            return "RAM " + usedPct + "%  " + app + "  " + ipStr
                    + "  up " + (up / 3600) + "h";
        }
        return "RAM " + usedPct + "% (" + (total - avail) / 1024 + "/" + total / 1024 + " МБ)"
                + "  uptime " + (up / 3600) + ":" + String.format("%02d", up / 60 % 60)
                + "\nApp: " + app
                + "\nIP: " + ipStr;
    }

    // ------------------------------------------------------ недавние приложения

    private android.view.ViewGroup recentView;
    private final ArrayList<Button> recentButtons = new ArrayList<>();
    private final ArrayList<String> recentPkgs = new ArrayList<>();
    private int recentFocus;

    /** Оверлей недавних приложений: вертикальный список (любой поток). */
    public void toggleRecent() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(this::toggleRecent);
            return;
        }
        if (recentView != null) {
            hideRecent();
            return;
        }
        java.util.List<String> pkgs = RecentApps.all(this);
        if (pkgs.isEmpty()) {
            android.widget.Toast.makeText(this, R.string.recent_empty,
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        hidePanel();
        if (mouse != null) mouse.close();
        hideRecent();
        int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xEE14101F);
        root.setPadding(pad, pad, pad, pad);
        TextView title = new TextView(this);
        title.setText(R.string.recent_title);
        title.setTextSize(16);
        root.addView(title, margin());
        recentButtons.clear();
        recentPkgs.clear();
        recentFocus = 0;
        for (String pkg : pkgs) {
            Intent li = AppLauncher.launchIntentForPackage(this, pkg);
            if (li == null) continue;
            Button b = new Button(this);
            b.setAllCaps(false);
            b.setText(AppLauncher.labelOf(this, pkg));
            final Intent launch = li;
            b.setOnClickListener(v -> {
                hideRecent();
                RemapService.launch(this, launch);
            });
            root.addView(b, margin());
            recentButtons.add(b);
            recentPkgs.add(pkg);
        }
        if (recentButtons.isEmpty()) return;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.CENTER;
        ScrollView sc = new ScrollView(this);
        sc.addView(root);
        getSystemService(WindowManager.class).addView(sc, lp);
        recentView = sc;
        applyRecentFocus();
    }

    void hideRecent() {
        if (recentView == null) return;
        try {
            getSystemService(WindowManager.class).removeView(recentView);
        } catch (Exception ignored) {
        }
        recentView = null;
        recentButtons.clear();
        recentPkgs.clear();
    }

    private void moveRecentFocus(int delta) {
        if (recentButtons.isEmpty()) return;
        recentFocus = Math.max(0, Math.min(recentButtons.size() - 1, recentFocus + delta));
        applyRecentFocus();
    }

    private void applyRecentFocus() {
        for (int i = 0; i < recentButtons.size(); i++) {
            recentButtons.get(i).setTextColor(
                    i == recentFocus ? 0xFF4FC3F7 : 0xFFEDE9F7);
        }
    }

    private void activateRecent() {
        int i = recentFocus;
        Intent li = i >= 0 && i < recentPkgs.size()
                ? AppLauncher.launchIntentForPackage(this, recentPkgs.get(i)) : null;
        hideRecent();
        if (li != null) RemapService.launch(this, li);
    }

    // ------------------------------------------------------------ док приложений

    private LinearLayout dockView;
    private final ArrayList<Button> dockButtons = new ArrayList<>();
    private final ArrayList<Intent> dockIntents = new ArrayList<>();
    private int dockFocus;
    /** Long-press режим: LEFT/RIGHT переставляют тайл, OK подтверждает. */
    private boolean dockMoving;
    private int dockMoveFrom;
    /** ResolveInfo тайлов (для контекст-меню долгого ОК). */
    private final ArrayList<android.content.pm.ResolveInfo> dockRis = new ArrayList<>();
    private Runnable dockOkLong;
    private boolean dockOkLongFired;

    /** Горизонтальная полоса приложений снизу экрана (любой поток). */
    public void toggleDock() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(this::toggleDock);
            return;
        }
        if (dockView != null) {
            hideDock();
            return;
        }
        java.util.List<android.content.pm.ResolveInfo> apps = AppLauncher.launchable(this);
        // Скрытые приложения (dock_hidden = CSV пакетов) убираем из дока.
        String hiddenStr = getSharedPreferences("settings", MODE_PRIVATE)
                .getString("dock_hidden", "");
        if (!hiddenStr.isEmpty()) {
            java.util.Set<String> hiddenSet = new java.util.HashSet<>();
            for (String h : hiddenStr.split(",")) {
                if (!h.trim().isEmpty()) hiddenSet.add(h.trim());
            }
            java.util.List<android.content.pm.ResolveInfo> vis = new java.util.ArrayList<>();
            for (android.content.pm.ResolveInfo ri : apps) {
                if (!hiddenSet.contains(ri.activityInfo.packageName)) vis.add(ri);
            }
            apps = vis;
        }
        // Сортировка по dock_order (CSV пакетов в желаемом порядке; не указанные — в конце).
        String orderStr = getSharedPreferences("settings", MODE_PRIVATE)
                .getString("dock_order", "");
        if (!orderStr.isEmpty()) {
            java.util.List<String> orderList = new java.util.ArrayList<>();
            for (String pkg : orderStr.split(",")) {
                if (!pkg.trim().isEmpty()) orderList.add(pkg.trim());
            }
            java.util.Comparator<android.content.pm.ResolveInfo> cmp = (a, b) -> {
                int ia = orderList.indexOf(a.activityInfo.packageName);
                int ib = orderList.indexOf(b.activityInfo.packageName);
                if (ia >= 0 && ib >= 0) return Integer.compare(ia, ib);
                if (ia >= 0) return -1;
                if (ib >= 0) return 1;
                return AppLauncher.label(this, a).toString().compareTo(AppLauncher.label(this, b).toString());
            };
            java.util.Collections.sort(apps, cmp);
        }
        if (apps.isEmpty()) return;
        int pad = dp(8);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        boolean dockDark = getSharedPreferences("settings", MODE_PRIVATE)
                .getBoolean("dock_dark", false);
        boolean dockTransparent = getSharedPreferences("settings", MODE_PRIVATE)
                .getBoolean("dock_transparent", true);
        root.setBackgroundColor(dockDark
                ? (dockTransparent ? 0xAA0A0A0A : 0xEE0A0A0A)
                : (dockTransparent ? 0x8814101F : 0xEE14101F));
        root.setPadding(pad, pad, pad, pad);
        dockButtons.clear();
        dockIntents.clear();
        dockRis.clear();
        dockFocus = 0;
        int count = Math.min(apps.size(), 8);
        for (int i = 0; i < count; i++) {
            final android.content.pm.ResolveInfo ri = apps.get(i);
            Button tile = new Button(this);
            tile.setAllCaps(false);
            tile.setText(AppLauncher.label(this, ri));
            try {
                android.graphics.drawable.Drawable di =
                        getPackageManager().getActivityIcon(new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name));
                di.setBounds(0, 0, dp(24), dp(24));
                tile.setCompoundDrawables(di, null, null, null);
            } catch (Exception ignored) {
            }
            final Intent li = AppLauncher.launchIntent(ri);
            tile.setOnClickListener(v -> {
                hideDock();
                RemapService.launch(this, li);
            });
            tile.setOnLongClickListener(v -> {
                showDockContextMenu(ri);
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            int m = dp(6);
            lp.setMargins(m, m, m, m);
            root.addView(tile, lp);
            dockButtons.add(tile);
            dockIntents.add(li);
            dockRis.add(ri);
        }
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.BOTTOM;
        int openShift = getSharedPreferences("settings", MODE_PRIVATE)
                .getInt("overlay_open_count", 0);
        getSharedPreferences("settings", MODE_PRIVATE).edit()
                .putInt("overlay_open_count", openShift + 1).apply();
        lp.x = dp(openShift % 5 - 2);
        getSystemService(WindowManager.class).addView(root, lp);
        dockView = root;
        applyDockFocus();
    }

    /** Контекстное меню дока (overlay): Force stop / Uninstall / App info / Скрыть. */
    private void showDockContextMenu(android.content.pm.ResolveInfo ri) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(() -> showDockContextMenu(ri));
            return;
        }
        final String pkg = ri.activityInfo.packageName;
        String label = AppLauncher.label(this, ri).toString();
        String[] options = {getString(R.string.dock_ctx_force_stop),
                getString(R.string.dock_ctx_uninstall), getString(R.string.dock_ctx_app_info),
                getString(R.string.dock_ctx_hide)};
        java.util.ArrayList<Runnable> actions = new java.util.ArrayList<>();
        actions.add(() -> Shell.suBg("am force-stop " + pkg));
        actions.add(() -> Shell.suBg("pm uninstall " + pkg));
        actions.add(() -> Shell.suBg(
                "am start -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:" + pkg));
        actions.add(() -> {
            android.content.SharedPreferences sp =
                    getSharedPreferences("settings", MODE_PRIVATE);
            String cur = sp.getString("dock_hidden", "");
            java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<>();
            for (String h : cur.split(",")) {
                if (!h.trim().isEmpty()) set.add(h.trim());
            }
            set.add(pkg);
            StringBuilder sb = new StringBuilder();
            for (String h : set) {
                if (sb.length() > 0) sb.append(',');
                sb.append(h);
            }
            sp.edit().putString("dock_hidden", sb.toString()).apply();
            Toast.makeText(this, R.string.dock_hidden_toast, Toast.LENGTH_SHORT).show();
            hideDock();
        });
        showListMenu(label, options, actions);
    }

    void hideDock() {
        if (dockView == null) return;
        try {
            getSystemService(WindowManager.class).removeView(dockView);
        } catch (Exception ignored) {
        }
        dockView = null;
        dockButtons.clear();
        dockIntents.clear();
        dockRis.clear();
        dockMoving = false;
        if (dockOkLong != null) {
            handler.removeCallbacks(dockOkLong);
            dockOkLong = null;
        }
    }

    private void moveDockFocus(int delta) {
        if (dockButtons.isEmpty()) return;
        dockFocus = Math.max(0, Math.min(dockButtons.size() - 1, dockFocus + delta));
        applyDockFocus();
    }

    /** Переставить тайл в доке (режим сортировки). */
    private void moveDockTile(int delta) {
        if (dockButtons.isEmpty()) return;
        int target = dockFocus + delta;
        if (target < 0 || target >= dockButtons.size()) return;
        // Swap в UI + intents + ris (синхронно)
        Button moved = dockButtons.remove(dockFocus);
        dockButtons.add(target, moved);
        Intent movedLi = dockIntents.remove(dockFocus);
        dockIntents.add(target, movedLi);
        android.content.pm.ResolveInfo movedRi = dockRis.remove(dockFocus);
        dockRis.add(target, movedRi);
        dockFocus = target;
        // Перестроить root
        if (dockView != null) {
            LinearLayout ll = (LinearLayout) dockView;
            ll.removeAllViews();
            for (Button btn : dockButtons) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                int m = dp(6);
                lp.setMargins(m, m, m, m);
                ll.addView(btn, lp);
            }
            applyDockFocus();
        }
        // Сохранить порядок в dock_order pref (пакеты из dockRis)
        StringBuilder order = new StringBuilder();
        for (android.content.pm.ResolveInfo r : dockRis) {
            if (order.length() > 0) order.append(',');
            order.append(r.activityInfo.packageName);
        }
        getSharedPreferences("settings", MODE_PRIVATE)
                .edit().putString("dock_order", order.toString()).apply();
    }

    private void applyDockFocus() {
        for (int i = 0; i < dockButtons.size(); i++) {
            dockButtons.get(i).setTextColor(
                    i == dockFocus ? 0xFF4FC3F7 : 0xFFEDE9F7);
        }
    }

    // ------------------------------------------------------------ веб-виджет

    private LinearLayout widgetView;
    private android.webkit.WebView widgetWeb;

    /** Оверлей-виджет с web-страницей (URL); BACK закрывает (любой поток). */
    public void showWebWidget(String url) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(() -> showWebWidget(url));
            return;
        }
        hideWebWidget();
        try {
            LinearLayout root = new LinearLayout(this);
            android.webkit.WebView web = new android.webkit.WebView(this);
            web.getSettings().setJavaScriptEnabled(true);
            web.setBackgroundColor(0xFF14101F);
            root.addView(web, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            getSystemService(WindowManager.class).addView(root, lp);
            widgetView = root;
            widgetWeb = web;
            web.loadUrl(url);
            Log.d(TAG, "web widget shown");
        } catch (Exception e) {
            Log.d(TAG, "web widget failed: " + e);
        }
    }

    void hideWebWidget() {
        if (widgetView == null) return;
        try {
            getSystemService(WindowManager.class).removeView(widgetView);
        } catch (Exception ignored) {
        }
        if (widgetWeb != null) {
            widgetWeb.loadUrl("about:blank");
            widgetWeb.destroy();
            widgetWeb = null;
        }
        widgetView = null;
        Log.d(TAG, "web widget hidden");
    }

    boolean widgetOn() {
        return widgetView != null;
    }

    // ------------------------------------------------------------ погода в часах

    /** Сеть для погоды — отдельный поток, колбэк на главный. */
    private static final java.util.concurrent.ExecutorService NET =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "tvQaGPL-Net");
                t.setDaemon(true);
                return t;
            });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** Последняя температура из wttr.in («+3°C») для {weather.temp} и часов. */
    private static volatile String cachedWeather = "";

    static String cachedWeather() {
        return cachedWeather;
    }

    /** Перечитать погоду для открытых часов (после /api/clock?city=). */
    public static void refreshClockWeather() {
        RemapService s = instance;
        if (s == null) return;
        String city = s.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
                .getString("clock_city", "");
        fetchWeather(city, null);
    }

    /** Скачать температуру города; результат в cachedWeather и колбэк (главный поток). */
    static void fetchWeather(String city, java.util.function.Consumer<String> onDone) {
        if (city == null || city.isEmpty()) {
            cachedWeather = "";
            if (onDone != null) MAIN.post(() -> onDone.accept(""));
            return;
        }
        NET.execute(() -> {
            String t = "";
            try {
                java.net.HttpURLConnection cn = (java.net.HttpURLConnection) new java.net.URL(
                        "https://wttr.in/" + java.net.URLEncoder.encode(city, "UTF-8")
                                + "?format=%t&m").openConnection();
                cn.setConnectTimeout(4000);
                cn.setReadTimeout(4000);
                java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.InputStreamReader(cn.getInputStream(), "UTF-8"));
                t = r.readLine();
                r.close();
                cn.disconnect();
            } catch (Exception ignored) {
                // Нет сети — погода пустая.
            }
            cachedWeather = t == null ? "" : t;
            if (onDone != null) {
                final String out = cachedWeather;
                MAIN.post(() -> onDone.accept(out));
            }
        });
    }

    // ------------------------------------------------------------------ меню

    private LinearLayout menuView;
    private final ArrayList<Button> menuButtons = new ArrayList<>();
    private final ArrayList<MappingAction> menuItems = new ArrayList<>();
    private int menuFocus;

    /** Открыть кастомное меню по имени (любой поток). */
    public void showMenu(String name) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(() -> showMenu(name));
            return;
        }
        org.json.JSONObject menu = Menus.get(this, name);
        if (menu == null) {
            android.widget.Toast.makeText(this, getString(R.string.menu_not_found, name),
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        hidePanel();
        if (mouse != null) mouse.close();
        hideMenu();
        int pad = dp(20);
        boolean vertical = menu.optInt("v", 1) == 1;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        root.setBackgroundColor(0xEE14101F);
        root.setPadding(pad, pad, pad, pad);

        String title = menu.optString("t", "");
        if (!title.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText(title);
            tv.setTextSize(20);
            root.addView(tv, margin());
        }
        org.json.JSONArray items = menu.optJSONArray("i");
        menuButtons.clear();
        menuItems.clear();
        menuFocus = 0;
        if (items != null) {
            for (int i = 0; i < items.length(); i++) {
                MappingAction a = MappingAction.parse(items.optString(i, ""));
                if (!a.hasEffect()) continue;
                Button b = new Button(this);
                b.setAllCaps(false);
                b.setText(a.title(this));
                android.graphics.drawable.Drawable ic =
                        ActionIcons.get(this, items.optString(i, ""));
                if (ic != null) {
                    ic.setBounds(0, 0, dp(28), dp(28));
                    b.setCompoundDrawables(null, ic, null, null);
                }
                b.setOnClickListener(v -> activateMenuItem());
                // Вертикаль: кнопки во всю ширину; горизонталь: равные доли строки.
                LinearLayout.LayoutParams lp = vertical
                        ? new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT)
                        : new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                int m = dp(6);
                lp.setMargins(m, m, m, m);
                root.addView(b, lp);
                menuButtons.add(b);
                menuItems.add(a);
            }
        }
        if (menuButtons.isEmpty()) return; // пустое меню не открываем
        WindowManager wm = getSystemService(WindowManager.class);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.CENTER;
        int menuShift = getSharedPreferences("settings", MODE_PRIVATE)
                .getInt("overlay_open_count", 0);
        lp.y = dp(menuShift % 5 - 2);
        wm.addView(root, lp);
        menuView = root;
        applyMenuFocus();
    }

    void hideMenu() {
        if (menuView == null) return;
        WindowManager wm = getSystemService(WindowManager.class);
        try {
            wm.removeView(menuView);
        } catch (Exception ignored) {
            // Меню могло быть снято системой.
        }
        menuView = null;
        menuButtons.clear();
        menuItems.clear();
    }

    private void moveMenuFocus(int delta) {
        if (menuButtons.isEmpty()) return;
        menuFocus = Math.max(0, Math.min(menuButtons.size() - 1, menuFocus + delta));
        applyMenuFocus();
    }

    private void applyMenuFocus() {
        for (int i = 0; i < menuButtons.size(); i++) {
            menuButtons.get(i).setSelected(i == menuFocus);
            // setSelected без селектора на теме не видно — подсвечиваем цветом текста.
            menuButtons.get(i).setTextColor(i == menuFocus ? 0xFF4FC3F7 : 0xFFEEEEEE);
        }
    }

    /** Запустить подсвеченный пункт и закрыть меню. */
    private void activateMenuItem() {
        int i = menuFocus;
        // Пункт берём ДО hideMenu: скрытие очищает список пунктов.
        MappingAction a = i >= 0 && i < menuItems.size() ? menuItems.get(i) : null;
        hideMenu();
        if (a != null) fire(-1, a);
    }

    /** Тост из внешнего потока (HTTP /toast). */
    public static void callMainToast(String text) {
        callMain(() -> {
            android.widget.Toast.makeText(instance, text,
                    android.widget.Toast.LENGTH_SHORT).show();
            return true;
        }, false);
    }

    /** Запуск интента из внешнего потока: через живую службу (обход фон-ограничений). */
    public static boolean launchIntent(Intent i) {
        RemapService s = instance;
        if (s == null) return false;
        launch(s, i);
        return true;
    }

    /** Свайп по координатам без режима мыши (для /touch c x2/y2). */
    public static void touchSwipe(float x1, float y1, float x2, float y2, int ms) {
        callMain(() -> {
            RemapService s = instance;
            if (s.mouse != null) {
                s.mouse.swipeAt(x1, y1, x2, y2, Math.max(50, Math.min(1000, ms)));
            } else {
                Shell.su("input swipe " + (int) x1 + " " + (int) y1 + " " + (int) x2
                        + " " + (int) y2 + " " + Math.max(50, Math.min(1000, ms)));
            }
            return true;
        }, false);
    }

    /** Машина нажатий; true — кнопка имеет назначения и событие поглощено. */
    private boolean handleMappedKey(int code, KeyEvent event) {
        PressState st = presses.get(code);
        // Живые назначения: выключенные записи и записи с невыполненными
        // ограничителями не считаются — кнопка тогда проходит в систему.
        // Volume buttons fix: подавляем дубли volume-кнопок в пределах окна.
        if (volumeFixMs() > 0 && (code == KeyEvent.KEYCODE_VOLUME_UP
                || code == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastVolumeAt < volumeFixMs()) {
                lastVolumeAt = now;
                return true;
            }
            lastVolumeAt = now;
        }

        Mappings.Presses acts = Mappings.resolvePresses(this, code);
        if (acts.click == null && acts.longPress == null && acts.doublePress == null) {
            // Действующих назначений нет. Если машина успела увидеть DOWN,
            // UP поглощаем, чтобы не отдать системе обрывок нажатия.
            if (st != null) resetPress(code, st);
            return false;
        }
        if (st == null) {
            st = new PressState();
            presses.put(code, st);
        }
        st.actions = acts;

        // Эмуляция кнопки (EMU:): DOWN запускает, UP останавливает.
        Mappings.Press emuKind = emuKindFor(acts);
        if (emuKind != null) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                st.downSeen = true;
                st.emuStop = Emu.start(this, emuSpec(code, emuKind));
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_UP && st.emuStop != null) {
                Runnable stop = st.emuStop;
                st.emuStop = null;
                stop.run();
                resetPress(code, st);
                return true;
            }
            return true; // репиты/прочее при живой эмуляции глотаем
        }

        switch (event.getAction()) {
            case KeyEvent.ACTION_DOWN:
                if (event.getRepeatCount() > 0) {
                    // Авторепит ключа: при удержании «долгого» повторяем долгое,
                    // для чисто короткого репит выполняет короткое.
                    if (st.longFired) fire(code, resolve(code, Mappings.Press.LONG));
                    else if (acts.longPress == null && !st.clickPending) {
                        fire(code, resolve(code, Mappings.Press.CLICK));
                    }
                    return true;
                }
                st.downSeen = true;
                onMappedDown(code, st);
                return true;
            case KeyEvent.ACTION_UP:
                // UP без виденного машиной DOWN (кнопку съел оверлей) — не нажатие.
                if (st.timer == null && !st.longFired && !st.clickPending && !st.doubleArmed
                        && !st.downSeen) {
                    resetPress(code, st);
                    return true;
                }
                onMappedUp(code, st);
                return true;
            default:
                return true;
        }
    }

    /** DOWN назначенной кнопки: планирование долгого/двойного. */
    private void onMappedDown(int code, PressState st) {
        Mappings.Presses acts = st.actions;
        if (st.doubleArmed && acts.doublePress != null) {
            // Второе нажатие в окне двойного: отложенное короткое отменяем,
            // двойное выполним на UP этой кнопки.
            cancelTimer(st);
            st.clickPending = false;
            return;
        }
        st.longFired = false;
        if (acts.longPress != null) {
            Runnable longFire = () -> {
                st.longFired = true;
                fire(code, resolve(code, Mappings.Press.LONG));
            };
            st.timer = longFire;
            handler.postDelayed(longFire, Mappings.longMs(this));
        } else if (acts.click != null && acts.doublePress != null) {
            st.clickPending = true;
        }
    }

    /** UP назначенной кнопки: короткое/двойное по собранному состоянию. */
    private void onMappedUp(int code, PressState st) {
        Mappings.Presses acts = st.actions;
        if (st.longFired || st.doubleFired) {
            resetPress(code, st);
            return;
        }
        cancelTimer(st);
        if (st.doubleArmed) {
            // Второе короткое завершилось: выполняем двойное.
            st.doubleArmed = false;
            fire(code, resolve(code, Mappings.Press.DOUBLE));
            resetPress(code, st);
            return;
        }
        if (st.clickPending) {
            // Короткое отложено в ожидании двойного: ждём окно.
            Runnable clickFire = () -> {
                if (st.clickPending) fire(code, resolve(code, Mappings.Press.CLICK));
                resetPress(code, st);
            };
            st.timer = clickFire;
            handler.postDelayed(clickFire, Mappings.doubleMs(this));
            return;
        }
        if (acts.doublePress != null && acts.click != null) {
            // Первое короткое из возможного двойного: откладываем на окно.
            st.clickPending = true;
            st.doubleArmed = true;
            Runnable clickFire = () -> {
                if (st.clickPending) fire(code, resolve(code, Mappings.Press.CLICK));
                resetPress(code, st);
            };
            st.timer = clickFire;
            handler.postDelayed(clickFire, Mappings.doubleMs(this));
            return;
        }
        fire(code, resolve(code, Mappings.Press.CLICK));
        resetPress(code, st);
    }

    /** Эму-назначение на виде нажатия; null — нет. */
    private Mappings.Press emuKindFor(Mappings.Presses acts) {
        if (acts.click != null && acts.click.emuSpec != null) return Mappings.Press.CLICK;
        if (acts.longPress != null && acts.longPress.emuSpec != null) return Mappings.Press.LONG;
        if (acts.doublePress != null && acts.doublePress.emuSpec != null) return Mappings.Press.DOUBLE;
        return null;
    }

    private String emuSpec(int code, Mappings.Press press) {
        MappingAction a = Mappings.resolve(this, code, press);
        return a != null ? a.emuSpec : null;
    }

    /** Действие в момент срабатывания (ограничители могли измениться). */
    private MappingAction resolve(int code, Mappings.Press press) {
        return Mappings.resolve(this, code, press);
    }

    /** Исполнить назначение кнопки (курсор запоминает, какая кнопка его открыла). */
    private void fire(int code, MappingAction a) {
        if (a == null) return;
        firingKey = code;
        try {
            a.perform(this);
        } finally {
            firingKey = -1;
        }
    }

    private void cancelTimer(PressState st) {
        if (st.timer != null) {
            handler.removeCallbacks(st.timer);
            st.timer = null;
        }
    }

    private void resetPress(int code, PressState st) {
        cancelTimer(st);
        presses.remove(code);
    }

    /** Переднее окно (последнее TYPE_WINDOW_STATE_CHANGED): для {active_*} и профилей по приложению. */
    private static volatile String fgPackage = "", fgActivity = "", prevPackage = "";

    static String fgPackage() {
        return fgPackage;
    }

    static String fgActivity() {
        return fgActivity;
    }

    static String prevPackage() {
        return prevPackage;
    }

    /** Включён ли оверлей — для переменных {overlay.*}. */
    static boolean cursorOn() {
        RemapService s = instance;
        return s != null && s.mouse != null && s.mouse.isOn();
    }

    static boolean clockOn() {
        RemapService s = instance;
        return s != null && s.clockView != null;
    }

    static boolean panelOn() {
        RemapService s = instance;
        return s != null && s.panelView != null;
    }

    /**
     * Посев переднего приложения при подключении: пока не было смены окон,
     * события не приходят, а ограничителям назначений нужна текущая активность.
     * На root — из dumpsys activity; иначе пусто до первого события.
     */
    private void seedForeground() {
        handler.post(() -> {
            try {
                if (!fgPackage.isEmpty()) return;
                String out = Shell.suOut("dumpsys activity activities | grep mResumedActivity");
                if (out == null) return;
                // ...ActivityRecord{8d5b0e2 u0 пакет/класс t123}
                int u0 = out.indexOf(" u0 ");
                if (u0 < 0) return;
                int start = u0 + 4;
                int end = start;
                while (end < out.length() && out.charAt(end) != ' '
                        && out.charAt(end) != '}') end++;
                int slash = out.indexOf('/', start);
                if (slash < 0 || slash >= end) return;
                prevPackage = fgPackage;
                fgPackage = out.substring(start, slash);
                fgActivity = out.substring(slash + 1, end);
            } catch (Exception e) {
                Log.d(TAG, "seedForeground: " + e);
            }
        });
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Кнопки приходят через onKeyEvent — здесь только смена переднего окна.
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pk = event.getPackageName();
        CharSequence cls = event.getClassName();
        if (pk == null || cls == null) return;
        if (!fgPackage.isEmpty()) RecentApps.push(this, fgPackage);
        handler.post(() -> {
            checkLock();
            checkAppTriggers();
        });
        String p = pk.toString();
        // Окна IME и системные всплушки шлют то же событие; приложение узнаём по
        // имени activity в его же пакете (dxidev…/dxidev….HomeActivity).
        if (!cls.toString().startsWith(p)) return;
        if (!p.equals(fgPackage)) {
            prevPackage = fgPackage;
            fgPackage = p;
        }
        fgActivity = cls.toString();
    }

    @Override
    public void onInterrupt() {
        // Прерываний фидбэка нет: фидбэк не используется.
    }

    /** Открывает панель, если закрыта; закрывает, если открыта (главный поток). */
    public void togglePanel() {
        handler.post(() -> {
            if (panelView == null) showPanel(); else hidePanel();
        });
    }

    /**
     * Режим мыши: показать/скрыть (из действия). Любой поток: на главном кнопка
     * запуска берётся из {@link #firingKey}, с прочего действие приходит через главный поток.
     */
    public void toggleMouse(boolean pick) {
        mouseSet(null, pick);
    }

    public void setMouse(boolean on, boolean pick) {
        mouseSet(on, pick);
    }

    /** Диалог питания системным действием; по настройке следом открывается курсор. Любой поток. */
    public void powerDialog() {
        performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
        if (MouseMode.flag(this, MouseMode.PREF_AFTER_POWER, false)) mouseSet(true, false);
    }

    /** Диалог сон-таймера: выбор минут с пульта (overlay-меню, D-pad). */
    public void sleepTimerMenu() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(this::sleepTimerMenu);
            return;
        }
        final int[] mins = {0, 1, 5, 15, 30, 60};
        String[] items = new String[mins.length];
        long at = getSharedPreferences("sleep_timer", MODE_PRIVATE)
                .getLong("fire_at_ms", 0);
        for (int i = 0; i < mins.length; i++) {
            if (i == 0) {
                items[i] = at > System.currentTimeMillis()
                        ? getString(R.string.sleep_timer_cancel_active)
                        : getString(R.string.sleep_timer_off);
            } else {
                items[i] = getString(R.string.sleep_timer_in, mins[i]);
            }
        }
        java.util.ArrayList<Runnable> actions = new java.util.ArrayList<>();
        for (final int m : mins) {
            actions.add(() -> {
                SleepTimer.set(this, m);
                Toast.makeText(this, m <= 0 ? getString(R.string.sleep_timer_cancelled)
                        : getString(R.string.sleep_timer_in_toast, m), Toast.LENGTH_SHORT).show();
            });
        }
        showListMenu(getString(R.string.sleep_timer_menu_title), items, actions);
    }

    // ---------------------------------------------------- списковый overlay-меню
    private LinearLayout listMenuView;
    private final ArrayList<Button> listMenuButtons = new ArrayList<>();
    private final ArrayList<Runnable> listMenuRunnables = new ArrayList<>();
    private int listMenuFocus;

    /** Небольшой список-оверлей с D-pad навигацией (замена AlertDialog из сервиса). */
    private void showListMenu(String title, String[] items, java.util.ArrayList<Runnable> actions) {
        hidePanel();
        if (mouse != null) mouse.close();
        hideListMenu();
        int pad = dp(20);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xEE14101F);
        root.setPadding(pad, pad, pad, pad);
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(20);
        root.addView(tv, margin());
        listMenuButtons.clear();
        listMenuRunnables.clear();
        listMenuFocus = 0;
        for (int i = 0; i < items.length; i++) {
            Button b = new Button(this);
            b.setAllCaps(false);
            b.setText(items[i]);
            final Runnable r = actions.get(i);
            b.setOnClickListener(v -> {
                hideListMenu();
                r.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            int m = dp(6);
            lp.setMargins(m, m, m, m);
            root.addView(b, lp);
            listMenuButtons.add(b);
            listMenuRunnables.add(r);
        }
        WindowManager wm = getSystemService(WindowManager.class);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.CENTER;
        wm.addView(root, lp);
        listMenuView = root;
        applyListMenuFocus();
    }

    void hideListMenu() {
        if (listMenuView == null) return;
        try {
            getSystemService(WindowManager.class).removeView(listMenuView);
        } catch (Exception ignored) {
        }
        listMenuView = null;
        listMenuButtons.clear();
        listMenuRunnables.clear();
    }

    private void moveListMenuFocus(int delta) {
        if (listMenuButtons.isEmpty()) return;
        listMenuFocus = Math.max(0, Math.min(listMenuButtons.size() - 1, listMenuFocus + delta));
        applyListMenuFocus();
    }

    private void applyListMenuFocus() {
        for (int i = 0; i < listMenuButtons.size(); i++) {
            listMenuButtons.get(i).setEnabled(i == listMenuFocus);
            listMenuButtons.get(i).setTextColor(i == listMenuFocus
                    ? 0xFF7FC7FF : 0xFFEDE9F7);
        }
    }

    /** Часы: показать/скрыть (главный поток — WindowManager требует Looper). */
    public void toggleClock() {
        handler.post(() -> {
            if (clockView == null) showClock(); else hideClock();
        });
    }

    /**
     * Оверлей часов: полноэкранный TYPE_ACCESSIBILITY_OVERLAY, крупное время
     * по центру, тик раз в секунду. Любая кнопка закрывает (см. onKeyEvent).
     */
    private void showClock() {
        if (clockView != null) return;
        TextView time = new TextView(this);
        time.setTextSize(getSharedPreferences("settings", MODE_PRIVATE)
                .getInt("clock_font", 120));
        time.setTextColor(0xFFEDE9F7);
        time.setGravity(android.view.Gravity.CENTER);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xE6100C1A);
        root.setGravity(android.view.Gravity.CENTER);
        root.addView(time);

        WindowManager wm = getSystemService(WindowManager.class);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        // Позиция часов: clock_gravity = bottom | center | top (default center)
        String grav = getSharedPreferences("settings", MODE_PRIVATE)
                .getString("clock_gravity", "center");
        switch (grav) {
            case "bottom": lp.gravity = Gravity.BOTTOM; break;
            case "top": lp.gravity = Gravity.TOP; break;
            default: lp.gravity = Gravity.CENTER; break;
        }
        wm.addView(root, lp);
        clockView = root;

        // Погода (wttr.in) под временем, если задан город.
        final String city = getSharedPreferences("settings", MODE_PRIVATE)
                .getString("clock_city", "");
        final TextView[] weatherBox = new TextView[1];
        if (!city.isEmpty()) {
            weatherBox[0] = new TextView(this);
            weatherBox[0].setTextSize(28);
            weatherBox[0].setTextColor(0xFFC9C4DE);
            weatherBox[0].setGravity(android.view.Gravity.CENTER);
            root.addView(weatherBox[0]);
            fetchWeather(city, null);
        }

        java.text.DateFormat df =
                new java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault());
        clockTicker = () -> {
            time.setText(df.format(new java.util.Date()));
            if (weatherBox[0] != null) {
                String t = cachedWeather;
                if (getSharedPreferences("settings", MODE_PRIVATE)
                        .getBoolean("clock_fahrenheit", false) && t.startsWith("+")) {
                    try {
                        double c = Double.parseDouble(t.substring(1).replace("°C", ""));
                        weatherBox[0].setText(String.format("%.0f°F", c * 9.0 / 5.0 + 32.0));
                    } catch (Exception e) {
                        weatherBox[0].setText(t);
                    }
                } else {
                    weatherBox[0].setText(t);
                }
            }
            // Бёрнин-защита: сдвиг на 1dp каждые 60 с.
            tickCount++;
            if (tickCount % 60 == 0) {
                int shift = (tickCount / 60) % 5 - 2;
                root.setTranslationX(shift * getResources().getDisplayMetrics().density);
            }
            handler.postDelayed(clockTicker, 1000);
        };
        clockTicker.run();
        Log.d(TAG, "clock shown");
    }

    private void hideClock() {
        if (clockView == null) return;
        if (clockTicker != null) handler.removeCallbacks(clockTicker);
        clockTicker = null;
        WindowManager wm = getSystemService(WindowManager.class);
        try {
            wm.removeView(clockView);
        } catch (Exception ignored) {
        }
        clockView = null;
        Log.d(TAG, "clock hidden");
    }

    /**
     * Панель быстрых действий: полноэкранный TYPE_ACCESSIBILITY_OVERLAY
     * (спецвозможностям разрешён без SYSTEM_ALERT_WINDOW). Сетка тайлов —
     * launchable-приложения бокса. Навигацию и ОК ведём сами в onKeyEvent
     * (фокус-индекс + setSelected) — не зависим от фокуса окна и kl бокса.
     */
    private void showPanel() {
        if (panelView != null) return;
        if (mouse != null) mouse.close();
        int pad = dp(20);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xEE14101F);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText(R.string.panel_title);
        title.setTextSize(24);
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText(R.string.panel_hint);
        hint.setTextSize(13);
        root.addView(hint, margin());

        addMediaSection(root);

        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(4);
        panelButtons.clear();
        panelFocus = 0;
        List<android.content.pm.ResolveInfo> apps = AppLauncher.launchable(this);
        int count = Math.min(apps.size(), 12);
        for (int i = 0; i < count; i++) {
            final android.content.pm.ResolveInfo ri = apps.get(i);
            Button tile = new Button(this);
            tile.setText(AppLauncher.label(this, ri));
            tile.setAllCaps(false);
            try {
                android.graphics.drawable.Drawable ai =
                        getPackageManager().getActivityIcon(new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name));
                ai.setBounds(0, 0, dp(28), dp(28));
                tile.setCompoundDrawables(null, ai, null, null);
            } catch (Exception ignored) {
            }
            tile.setOnClickListener(v -> {
                hidePanel();
                launch(this, AppLauncher.launchIntent(ri));
            });
            GridLayout.LayoutParams glp = new GridLayout.LayoutParams();
            glp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            glp.width = 0;
            int m = dp(6);
            glp.setMargins(m, m, m, m);
            grid.addView(tile, glp);
            panelButtons.add(tile);
        }
        root.addView(grid, margin());

        android.widget.ImageButton close = new android.widget.ImageButton(this);
        close.setImageResource(getResources().getIdentifier(
                "panel_close", "drawable", getPackageName()));
        close.setContentDescription("Закрыть панель");
        close.setOnClickListener(v -> hidePanel());
        root.addView(close, margin());
        panelButtons.add(close);

        WindowManager wm = getSystemService(WindowManager.class);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.CENTER;
        int panelShift = getSharedPreferences("settings", MODE_PRIVATE)
                .getInt("overlay_open_count", 0);
        lp.y = dp(panelShift % 5 - 2);
        wm.addView(root, lp);
        panelView = root;
        applyPanelFocus();
        Log.d(TAG, "panel shown, tiles=" + panelButtons.size());
    }

    void hidePanel() {
        if (panelView == null) return;
        WindowManager wm = getSystemService(WindowManager.class);
        try {
            wm.removeView(panelView);
        } catch (Exception ignored) {
            // Панель могла быть снята системой — удалять нечего.
        }
        panelView = null;
        panelButtons.clear();
        Log.d(TAG, "panel hidden");
    }

    /**
     * Медиа-блок панели: активная медиа-сессия (титул/исполнитель + транспорт).
     * Доступ к сессиям — через MediaSessionManager; нужен включённый
     * NotificationListener (MediaListenerService). Без доступа блок не рисуем.
     */
    private void addMediaSection(LinearLayout root) {
        List<MediaController> sessions;
        try {
            MediaSessionManager msm =
                    (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            sessions = msm.getActiveSessions(
                    new ComponentName(this, MediaListenerService.class));
        } catch (SecurityException | IllegalStateException e) {
            sessions = null; // слушатель не включён
        }
        if (sessions == null || sessions.isEmpty()) return;
        MediaController mc = sessions.get(0);

        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);

        MediaMetadata md = mc.getMetadata();
        TextView now = new TextView(this);
        String title = md != null ? md.getString(MediaMetadata.METADATA_KEY_TITLE) : null;
        String artist = md != null ? md.getString(MediaMetadata.METADATA_KEY_ARTIST) : null;
        now.setText((title != null ? title : getString(R.string.panel_now_playing))
                + (artist != null ? " — " + artist : ""));
        now.setTextSize(15);
        block.addView(now, margin());

        GridLayout row = new GridLayout(this);
        row.setColumnCount(4);
        MediaController.TransportControls tc = mc.getTransportControls();
        boolean playing = mc.getPlaybackState() != null
                && mc.getPlaybackState().getState() == PlaybackState.STATE_PLAYING;
        addPanelButton(row, "Назад", "media_prev", v -> tc.skipToPrevious());
        addPanelButton(row, playing ? "Пауза" : "Играть", playing ? "media_pause" : "media_play",
                v -> {
                    if (playing) tc.pause(); else tc.play();
                });
        addPanelButton(row, "Вперёд", "media_next", v -> tc.skipToNext());
        addPanelButton(row, "Стоп", "media_stop", v -> tc.stop());
        block.addView(row, margin());
        root.addView(block);
    }

    /** Транспортная кнопка медиа-блока: иконка-глиф (вектор), в списке фокуса панели. */
    private void addPanelButton(GridLayout row, String label, String glyph,
            android.view.View.OnClickListener onClick) {
        android.widget.ImageButton b = new android.widget.ImageButton(this);
        b.setImageResource(getResources().getIdentifier(glyph, "drawable", getPackageName()));
        b.setContentDescription(label);
        b.setOnClickListener(v -> {
            onClick.onClick(v);
            hidePanel();
        });
        GridLayout.LayoutParams glp = new GridLayout.LayoutParams();
        glp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        glp.width = 0;
        int m = dp(6);
        glp.setMargins(m, m, m, m);
        row.addView(b, glp);
        panelButtons.add(b);
    }

    /** Подсветка текущего тайла панели. */
    private void applyPanelFocus() {
        for (int i = 0; i < panelButtons.size(); i++) {
            panelButtons.get(i).setSelected(i == panelFocus);
        }
    }

    /** Сдвиг фокуса панели с клампом по краям. */
    private void movePanelFocus(int delta) {
        panelFocus = Math.max(0, Math.min(panelButtons.size() - 1, panelFocus + delta));
        applyPanelFocus();
    }

    /** Активация тайла под фокусом (последний в списке — «закрыть»). */
    private void activatePanelTile() {
        if (panelFocus < 0 || panelFocus >= panelButtons.size()) return;
        panelButtons.get(panelFocus).performClick();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private LinearLayout.LayoutParams margin() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int m = dp(8);
        lp.setMargins(0, m, 0, m);
        return lp;
    }
}
