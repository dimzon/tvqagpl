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
import android.content.Intent;
import android.media.AudioManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;

/** Каталог действий, в которые превращается перехваченное нажатие кнопки пульта. */
public enum Action {
    NONE("Ничего (поглотить кнопку)"),
    GLOBAL_BACK("Назад"),
    GLOBAL_HOME("Домой"),
    GLOBAL_RECENTS("Недавние приложения"),
    GLOBAL_NOTIFICATIONS("Шторка уведомлений"),
    GLOBAL_QUICK_SETTINGS("Быстрые настройки"),
    MEDIA_PLAY_PAUSE("Медиа: play/pause"),
    MEDIA_NEXT("Медиа: следующий трек"),
    MEDIA_PREV("Медиа: предыдущий трек"),
    VOLUME_UP("Громкость: выше"),
    VOLUME_DOWN("Громкость: ниже"),
    PANEL("Панель действий"),
    CLOCK("Часы на экране"),
    MOUSE("Курсор (мышь): переключить"),
    MOUSE_ON("Курсор (мышь): включить"),
    MOUSE_OFF("Курсор (мышь): выключить"),
    MOUSE_PICK("Курсор: снять координаты"),
    POWER_DIALOG("Диалог питания: показать"),
    GO_TO_SLEEP("Сон (экран гаснет сейчас)"),
    SLEEP_TIMER_MENU("Сон-таймер: выбор минут (диалог)"),
    REC_START("Запись экрана: начать"),
    REC_STOP("Запись экрана: остановить"),
    CLEAN_CACHE("Очистить кэш всех приложений (ADB)"),
    SCREENSHOT("Скриншот в /sdcard"),
    ASSISTANT("Ассистент (голосовой)"),
    CLOSE_MENUS("Закрыть все наши оверлеи"),
    WIFI_TOGGLE("Wi-Fi: вкл/выкл"),
    BT_TOGGLE("Bluetooth: вкл/выкл"),
    MEDIA_PLAY("Медиа: играть"),
    MEDIA_PAUSE("Медиа: пауза"),
    MEDIA_STOP("Медиа: стоп"),
    MEDIA_FF("Медиа: вперёд (FF)"),
    MEDIA_REW("Медиа: назад (REW)"),
    SWIPE_UP("Свайп по экрану: вверх"),
    SWIPE_DOWN("Свайп по экрану: вниз"),
    SWIPE_LEFT("Свайп по экрану: влево"),
    SWIPE_RIGHT("Свайп по экрану: вправо"),
    MAPPING_ON("Ремаппинг: включить"),
    MAPPING_OFF("Ремаппинг: выключить"),
    MAPPING_TOGGLE("Ремаппинг: переключить"),
    BLACK_SCREEN("Чёрный экран (без сна)"),
    DOCK("Док приложений: показать/скрыть"),
    AFR("АФР: режим экрана (AFR:<режим>)"),
    AFR_AUTO("АФР: авто по замеру FPS"),
    RECENTS_LIST("Недавние приложения: свой экран"),
    STOP_ALL("Остановить все недавние приложения"),
    FORCE_STOP("Убить переднее приложение"),
    RESTART_APP("Перезапустить переднее приложение"),
    NIGHT_MODE("Фильтр экрана (ночной режим)"),
    SYSINFO("Системная информация: оверлей"),
    REBOOT("Перезагрузка устройства"),
    SHUTDOWN("Выключение устройства"),
    RECOVERY("Перезагрузка в Recovery"),
    OPEN_SETTINGS("Настройки устройства");

    private final String title;

    Action(String title) {
        this.title = title;
    }

    /** Человекочитаемое название для редактора назначений. */
    public String title() {
        return title;
    }

    /** Выполняет действие силами службы спецвозможностей (дополнительных разрешений не нужно). */
    public void apply(AccessibilityService svc) {
        AudioManager am = (AudioManager) svc.getSystemService(Context.AUDIO_SERVICE);
        switch (this) {
            case GLOBAL_BACK:
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                break;
            case GLOBAL_HOME:
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
                break;
            case GLOBAL_RECENTS:
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS);
                break;
            case GLOBAL_NOTIFICATIONS:
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS);
                break;
            case GLOBAL_QUICK_SETTINGS:
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS);
                break;
            case MEDIA_PLAY_PAUSE:
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
                break;
            case MEDIA_NEXT:
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT);
                break;
            case MEDIA_PREV:
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS);
                break;
            case VOLUME_UP:
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0);
                break;
            case VOLUME_DOWN:
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0);
                break;
            case PANEL:
                if (svc instanceof RemapService) ((RemapService) svc).togglePanel();
                break;
            case CLOCK:
                if (svc instanceof RemapService) ((RemapService) svc).toggleClock();
                break;
            case MOUSE:
                if (svc instanceof RemapService) ((RemapService) svc).toggleMouse(false);
                break;
            case MOUSE_ON:
                if (svc instanceof RemapService) ((RemapService) svc).setMouse(true, false);
                break;
            case MOUSE_OFF:
                if (svc instanceof RemapService) ((RemapService) svc).setMouse(false, false);
                break;
            case MOUSE_PICK:
                if (svc instanceof RemapService) ((RemapService) svc).toggleMouse(true);
                break;
            case POWER_DIALOG:
                if (svc instanceof RemapService) ((RemapService) svc).powerDialog();
                else svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG);
                break;
            case GO_TO_SLEEP:
                Shell.su("input keyevent 223"); // KEYCODE_SLEEP
                break;
            case SLEEP_TIMER_MENU:
                if (svc instanceof RemapService) ((RemapService) svc).sleepTimerMenu();
                break;
            case REC_START:
                Shell.suBg("screenrecord --time-limit 180 /sdcard/tvqagpl_rec.mp4");
                break;
            case REC_STOP:
                Shell.suBg("pkill -INT -f screenrecord");
                break;
            case CLEAN_CACHE:
                Shell.su("pm trim-caches 999999999999");
                break;
            case SCREENSHOT:
                Shell.suBg("screencap /sdcard/tvqagpl_shot_"
                        + System.currentTimeMillis() + ".png");
                break;
            case ASSISTANT:
                RemapService.launch(svc, new Intent("android.intent.action.VOICE_ASSIST"));
                break;
            case CLOSE_MENUS:
                if (svc instanceof RemapService) ((RemapService) svc).closeOverlays();
                break;
            case RECENTS_LIST:
                if (svc instanceof RemapService) ((RemapService) svc).toggleRecent();
                break;
            case STOP_ALL:
                for (String pkg : RecentApps.all(svc)) {
                    if (!pkg.equals(RemapService.fgPackage())) Shell.suBg("am force-stop " + pkg);
                }
                break;
            case FORCE_STOP: {
                String fg = RemapService.fgPackage();
                if (fg != null && !fg.isEmpty()) Shell.suBg("am force-stop " + fg);
                break;
            }
            case RESTART_APP: {
                String fg = RemapService.fgPackage();
                if (fg != null && !fg.isEmpty()) {
                    Intent li = AppLauncher.launchIntentForPackage(svc, fg);
                    if (li != null) {
                        Shell.suBg("am force-stop " + fg);
                        SystemClock.sleep(300);
                        RemapService.launch(svc, li);
                    }
                }
                break;
            }
            case WIFI_TOGGLE:
                Shell.suBg("sh -c 'if [ \"$(settings get global wifi_on)\" = 1 ]; "
                        + "then svc wifi disable; else svc wifi enable; fi'");
                break;
            case BT_TOGGLE:
                Shell.suBg("sh -c 'if [ \"$(settings get global bluetooth_on)\" = 1 ]; "
                        + "then svc bluetooth disable; else svc bluetooth enable; fi'");
                break;
            case MEDIA_PLAY:
                am.dispatchMediaKeyEvent(new KeyEvent(SystemClock.uptimeMillis(),
                        SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN,
                        KeyEvent.KEYCODE_MEDIA_PLAY, 0));
                am.dispatchMediaKeyEvent(new KeyEvent(SystemClock.uptimeMillis(),
                        SystemClock.uptimeMillis(), KeyEvent.ACTION_UP,
                        KeyEvent.KEYCODE_MEDIA_PLAY, 0));
                break;
            case MEDIA_PAUSE:
                am.dispatchMediaKeyEvent(new KeyEvent(SystemClock.uptimeMillis(),
                        SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN,
                        KeyEvent.KEYCODE_MEDIA_PAUSE, 0));
                am.dispatchMediaKeyEvent(new KeyEvent(SystemClock.uptimeMillis(),
                        SystemClock.uptimeMillis(), KeyEvent.ACTION_UP,
                        KeyEvent.KEYCODE_MEDIA_PAUSE, 0));
                break;
            case MEDIA_STOP:
                am.dispatchMediaKeyEvent(new KeyEvent(SystemClock.uptimeMillis(),
                        SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN,
                        KeyEvent.KEYCODE_MEDIA_STOP, 0));
                am.dispatchMediaKeyEvent(new KeyEvent(SystemClock.uptimeMillis(),
                        SystemClock.uptimeMillis(), KeyEvent.ACTION_UP,
                        KeyEvent.KEYCODE_MEDIA_STOP, 0));
                break;
            case MEDIA_FF:
                am.dispatchMediaKeyEvent(new KeyEvent(SystemClock.uptimeMillis(),
                        SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN,
                        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0));
                am.dispatchMediaKeyEvent(new KeyEvent(SystemClock.uptimeMillis(),
                        SystemClock.uptimeMillis(), KeyEvent.ACTION_UP,
                        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 0));
                break;
            case MEDIA_REW:
                am.dispatchMediaKeyEvent(new KeyEvent(SystemClock.uptimeMillis(),
                        SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN,
                        KeyEvent.KEYCODE_MEDIA_REWIND, 0));
                am.dispatchMediaKeyEvent(new KeyEvent(SystemClock.uptimeMillis(),
                        SystemClock.uptimeMillis(), KeyEvent.ACTION_UP,
                        KeyEvent.KEYCODE_MEDIA_REWIND, 0));
                break;
            case SWIPE_UP:
            case SWIPE_DOWN:
            case SWIPE_LEFT:
            case SWIPE_RIGHT: {
                android.util.DisplayMetrics dm = svc.getResources().getDisplayMetrics();
                int w = dm.widthPixels, h = dm.heightPixels;
                int cx = w / 2, cy = h / 2, amp = h / 4;
                int x1 = cx, y1 = cy, x2 = cx, y2 = cy;
                if (this == SWIPE_UP) y1 = cy + amp;
                if (this == SWIPE_UP) y2 = cy - amp;
                if (this == SWIPE_DOWN) y1 = cy - amp;
                if (this == SWIPE_DOWN) y2 = cy + amp;
                if (this == SWIPE_LEFT) x1 = w - amp;
                if (this == SWIPE_LEFT) x2 = amp;
                if (this == SWIPE_RIGHT) x1 = amp;
                if (this == SWIPE_RIGHT) x2 = w - amp;
                Shell.su("input swipe " + x1 + " " + y1 + " " + x2 + " " + y2 + " 300");
                break;
            }
            case MAPPING_ON:
            case MAPPING_OFF:
            case MAPPING_TOGGLE:
                RemapService.setMappingEnabled(svc,
                        this == Action.MAPPING_ON ? Boolean.TRUE
                                : this == Action.MAPPING_OFF ? Boolean.FALSE : null);
                break;
            case BLACK_SCREEN:
                if (svc instanceof RemapService) ((RemapService) svc).toggleBlack();
                break;
            case DOCK:
                if (svc instanceof RemapService) ((RemapService) svc).toggleDock();
                break;
            case AFR:
                // Режим приходит спекой AFR:<режим> (MappingAction); голое имя
                // действия из старых сохранений — не делаем ничего.
                break;
            case AFR_AUTO:
                // One-click AFR: меряем FPS контента и включаем ближайший режим;
                // 30fps -> 60 Гц (2:2), 25 -> 50 Гц.
                new Thread(() -> {
                    int fps = Afr.measureFps();
                    if (fps > 0) Afr.run(svc, Afr.modeForFps(fps));
                }, "tvQaGPL-AfrAuto").start();
                break;
            case NIGHT_MODE:
                if (svc instanceof RemapService) ((RemapService) svc).toggleNight();
                break;
            case SYSINFO:
                if (svc instanceof RemapService) ((RemapService) svc).toggleSysInfo();
                break;
            case REBOOT:
                Shell.su("reboot");
                break;
            case SHUTDOWN:
                Shell.su("reboot -p");
                break;
            case RECOVERY:
                Shell.su("reboot recovery");
                break;
            case OPEN_SETTINGS:
                RemapService.launch(svc, new Intent(Settings.ACTION_SETTINGS));
                break;
            case NONE:
                break;
        }
    }

    private static void dispatchMediaKey(AudioManager am, int keyCode) {
        long now = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
    }

    /** Название действия по сохранённому имени; неизвестное имя читается как NONE. */
    public static Action parse(String name) {
        if (name == null) return NONE;
        try {
            return valueOf(name);
        } catch (IllegalArgumentException e) {
            return NONE;
        }
    }

    /** Все названия действий (для Spinner редактора). */
    public static String[] names() {
        Action[] values = values();
        String[] names = new String[values.length];
        for (int i = 0; i < values.length; i++) names[i] = values[i].name();
        return names;
    }

    /** Все человекочитаемые названия (для Spinner редактора). */
    public static String[] titles() {
        Action[] values = values();
        String[] titles = new String[values.length];
        for (int i = 0; i < values.length; i++) titles[i] = values[i].title;
        return titles;
    }
}
