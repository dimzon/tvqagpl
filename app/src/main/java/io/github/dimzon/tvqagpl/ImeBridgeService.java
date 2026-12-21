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

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * IME-мост: метод ввода без клавиатуры. Текст и клавиши доставляются
 * в сфокусированное приложение через InputConnection (commitText/sendKeyEvent) —
 * полный юникод; su input text умеет только ASCII.
 *
 * Мост работает, пока он текущий метод ввода. На root-боксах ввод переключает
 * метод ввода на себя на лету и возвращает прежний через HOLD_MS после последней
 * заявки; без root его выбирает пользователь (кнопка в MainActivity или
 * системные настройки методов ввода).
 */
public final class ImeBridgeService extends InputMethodService {

    /** Результат попытки ввода через мост. */
    public enum Outcome {
        /** Доставлено в сфокусированное приложение. */
        SENT,
        /** Мост не привязан и переключиться на него нельзя (нет root). */
        NO_IME,
        /** Мост привязан, но сфокусированного поля ввода нет. */
        NO_FOCUS
    }

    /** Живой экземпляр (мост — текущий метод ввода); null — не активен. */
    public static volatile ImeBridgeService instance;

    /** Сколько ждать подъёма InputConnection после ime set. */
    private static final long BIND_WAIT_MS = 1500;
    /** Держим мост текущим после последнего авто-ввода, затем возвращаем прежний. */
    private static final long HOLD_MS = 3000;
    private static final String TAG = "tvQaGPL";

    private static final String PREFS = "settings";
    private static final String KEY_PREVIOUS = "ime_previous";
    /** ime — обёртка над cmd input_method; PATH задаём явно (su может не наследовать его от приложения). */
    private static final String IME = "PATH=/system/bin:$PATH /system/bin/ime";

    private static final Object LOCK = new Object();
    private static final ScheduledExecutorService RESTORE =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "tvQaGPL-ImeRestore");
                t.setDaemon(true);
                return t;
            });
    private static ScheduledFuture<?> restoreTask;
    /** Прежний метод ввода для авто-возврата; null — мост выбран вручную, возвращать нечего. */
    private static String restoreTo;
    /** Старый экземпляр доживает после возврата — заявки через него не принимаем. */
    private static boolean released;
    private static String id;

    private final Handler main = new Handler(Looper.getMainLooper());
    /** Главный поток: заявки, ждущие подъёма InputConnection после переключения. */
    private final ArrayList<Ticket> pending = new ArrayList<>();
    /** Есть InputConnection: даже для кнопки в фокусе (фиктивное соединение — клавиши доходят до окна). */
    private boolean connected;
    /** В фокусе настоящий редактор (поле ввода): только тогда коммит текста имеет смысл. */
    private boolean editor;
    private boolean everStarted;
    private long bornAt;

    // ------------------------------------------------------------------ статика

    /** Идентификатор метода ввода (как в default_input_method / ime set). */
    public static String id(Context c) {
        String v = id;
        if (v == null) {
            v = new ComponentName(c.getApplicationContext(), ImeBridgeService.class)
                    .flattenToShortString();
            id = v;
        }
        return v;
    }

    /** Текущий метод ввода системы; null — не задан. */
    public static String currentId(Context c) {
        return Settings.Secure.getString(c.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
    }

    public static boolean isCurrent(Context c) {
        return id(c).equals(currentId(c));
    }

    /** Включён ли мост в списке методов ввода (enabled_input_methods). */
    public static boolean isEnabled(Context c) {
        String list = Settings.Secure.getString(c.getContentResolver(),
                Settings.Secure.ENABLED_INPUT_METHODS);
        if (list == null) return false;
        String mine = id(c);
        for (String item : list.split(";")) {
            int hash = item.indexOf('#');
            if (mine.equals(hash < 0 ? item : item.substring(0, hash))) return true;
        }
        return false;
    }

    /** Ввод текста в сфокусированное поле (синхронно, в потоке вызывающего). */
    public static Outcome typeText(Context c, String text) {
        if (text == null || text.isEmpty()) return Outcome.NO_FOCUS;
        synchronized (LOCK) {
            if (alive() == null && !ensureBridge(c)) return Outcome.NO_IME;
            ImeBridgeService svc = alive();
            if (svc == null) return Outcome.NO_IME;
            Outcome r = svc.run(ic -> ic.commitText(text, 1), true);
            if (restoreTo != null) scheduleRestore();
            return r;
        }
    }

    /** Нажатие клавиши в сфокусированное приложение — канал без root; только при активном мосте. */
    public static Outcome sendKey(int keycode) {
        synchronized (LOCK) {
            ImeBridgeService svc = alive();
            if (svc == null) return Outcome.NO_IME;
            return svc.run(ic -> {
                ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keycode));
                ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keycode));
                return true;
            }, false);
        }
    }

    /**
     * Событие клавиши в сфокусированное приложение: action (ACTION_DOWN/UP), повторы
     * и модификаторы. Как {@link #typeText}: при необходимости мост сам становится
     * текущим (нужен root) и держится HOLD_MS после последней заявки.
     */
    public static Outcome sendKeyEvent(Context c, int action, int keycode, int meta, int repeat) {
        synchronized (LOCK) {
            if (alive() == null && !ensureBridge(c)) return Outcome.NO_IME;
            ImeBridgeService svc = alive();
            if (svc == null) return Outcome.NO_IME;
            Outcome r = svc.run(ic -> ic.sendKeyEvent(new KeyEvent(0, SystemClock.uptimeMillis(),
                    action, keycode, repeat, meta)), false);
            if (restoreTo != null) scheduleRestore();
            return r;
        }
    }

    /** Сделать мост текущим методом ввода надолго (нужен root); прежний запоминается. */
    public static boolean select(Context c) {
        synchronized (LOCK) {
            if (restoreTask != null) restoreTask.cancel(false);
            String prev = currentId(c);
            if (!Shell.available(c) || !imeSet(id(c))) return false;
            if (prev != null && !prev.equals(id(c))) {
                c.getApplicationContext().getSharedPreferences(PREFS, MODE_PRIVATE)
                        .edit().putString(KEY_PREVIOUS, prev).apply();
            }
            released = false;
            restoreTo = null;
            return true;
        }
    }

    /** Вернуть прежний метод ввода после select (нужен root); если мост и так не текущий — ничего не делает. */
    public static boolean release(Context c) {
        synchronized (LOCK) {
            if (restoreTask != null) restoreTask.cancel(false);
            restoreTo = null;
            SharedPreferences prefs = c.getApplicationContext()
                    .getSharedPreferences(PREFS, MODE_PRIVATE);
            String prev = prefs.getString(KEY_PREVIOUS, null);
            prefs.edit().remove(KEY_PREVIOUS).apply();
            if (!isCurrent(c)) return true;
            if (prev == null || prev.isEmpty() || prev.equals(id(c))) prev = fallbackId(c);
            if (prev == null) return false;
            released = true;
            return imeSet(prev);
        }
    }

    /** Первый включённый метод ввода, не наш. */
    private static String fallbackId(Context c) {
        String list = Settings.Secure.getString(c.getContentResolver(),
                Settings.Secure.ENABLED_INPUT_METHODS);
        if (list == null) return null;
        String mine = id(c);
        for (String item : list.split(";")) {
            int hash = item.indexOf('#');
            String candidate = hash < 0 ? item : item.substring(0, hash);
            if (!candidate.isEmpty() && !candidate.equals(mine)) return candidate;
        }
        return null;
    }

    /** Нужен root: ime set на мост и ждать привязки сервиса. */
    private static boolean ensureBridge(Context c) {
        if (!Shell.available(c)) return false;
        String prev = currentId(c);
        released = true;
        if (!imeSet(id(c))) return false;
        long deadline = SystemClock.uptimeMillis() + BIND_WAIT_MS;
        while (alive() == null && SystemClock.uptimeMillis() < deadline) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        if (alive() == null) {
            if (prev != null && !prev.equals(id(c))) imeSet(prev);
            return false;
        }
        restoreTo = prev == null || prev.equals(id(c)) ? null : prev;
        return true;
    }

    private static void scheduleRestore() {
        if (restoreTask != null) restoreTask.cancel(false);
        restoreTask = RESTORE.schedule(() -> {
            synchronized (LOCK) {
                if (restoreTo == null || alive() == null) return;
                String to = restoreTo;
                restoreTo = null;
                released = true;
                Shell.su(IME + " set " + to);
            }
        }, HOLD_MS, TimeUnit.MILLISECONDS);
    }

    /** ime set <id> через su (команда возвращает ненулевой код на неизвестный id). */
    private static boolean imeSet(String methodId) {
        return Shell.su(IME + " set " + methodId);
    }

    private static ImeBridgeService alive() {
        ImeBridgeService svc = instance;
        return svc == null || released ? null : svc;
    }

    // ------------------------------------------------------------------ экземпляр

    /** Нет своего окна: мост невидим и не трогает раскладку приложения. */
    @Override
    public boolean onEvaluateInputViewShown() {
        return false;
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        bornAt = SystemClock.uptimeMillis();
        released = false;
        instance = this;
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public void onStartInput(EditorInfo attribute, boolean restarting) {
        super.onStartInput(attribute, restarting);
        everStarted = true;
        connected = getCurrentInputConnection() != null;
        // Не-редактор в фокусе (кнопка лаунчера) тоже получает соединение, но с inputType 0:
        // коммит текста туда уходит в никуда (фиктивный Editable) и возвращает true.
        editor = connected && attribute.inputType != 0;
        Log.v(TAG, "IME onStartInput editor=" + editor + " inputType=" + attribute.inputType
                + " restarting=" + restarting);
        if (pending.isEmpty()) return;
        ArrayList<Ticket> waiters = new ArrayList<>(pending);
        pending.clear();
        for (Ticket t : waiters) t.finish(usable(t) && t.op.run(getCurrentInputConnection()));
    }

    @Override
    public void onFinishInput() {
        connected = false;
        editor = false;
        if (!pending.isEmpty()) {
            for (Ticket t : pending) t.finish(false);
            pending.clear();
        }
        super.onFinishInput();
    }

    /** Выполнить заявку в главном потоке и дождаться результата. */
    private Outcome run(Op op, boolean needEditor) {
        Ticket t = new Ticket(op, needEditor);
        main.post(() -> execute(t));
        boolean done = t.await(BIND_WAIT_MS + 300);
        return done && t.ok ? Outcome.SENT : Outcome.NO_FOCUS;
    }

    /** Заявке хватает соединения, а тексту нужен ещё и настоящий редактор в фокусе. */
    private boolean usable(Ticket t) {
        return connected && (!t.needEditor || editor);
    }

    /** Главный поток. */
    private void execute(Ticket t) {
        if (!usable(t)) {
            // Сразу после ime set InputConnection поднимается не мгновенно — ждём onStartInput.
            if (!everStarted && SystemClock.uptimeMillis() - bornAt < BIND_WAIT_MS) {
                pending.add(t);
                return;
            }
            t.finish(false);
            return;
        }
        t.finish(t.op.run(getCurrentInputConnection()));
    }

    private interface Op {
        boolean run(InputConnection ic);
    }

    private static final class Ticket {
        final Op op;
        final boolean needEditor;
        final CountDownLatch done = new CountDownLatch(1);
        volatile boolean ok;

        Ticket(Op op, boolean needEditor) {
            this.op = op;
            this.needEditor = needEditor;
        }

        void finish(boolean result) {
            ok = result;
            done.countDown();
        }

        boolean await(long ms) {
            try {
                return done.await(ms, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }
}
