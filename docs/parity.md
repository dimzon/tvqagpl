<!-- tvQaGPL — перечень паритета с tvQuickActions 3.10 (GPL-3.0).
     Статусы: ✅ реализовано и проверено живьём на боксе .24 (Android 9);
     🟡 реализовано частично; ❌ не реализовано (причина).
     Ссылки: «док» — страница tvdevinfo.com (копия в analysis/tvqa/docs на
     рабочей машине, вне git); «декомпил» — классы из jadx-разборки tvQA 3.10
     (analysis/tvquickactions, вне git). Код — файлы app/src/main/java/
     io/github/dimzon/tvqagpl/. Обновляется вручную при каждом слайсе. -->

# Паритет с tvQuickActions 3.10 — ревью

Дата ревью: 2026-12-22. Источники: 49 страниц официальной документации,
jadx-декомпил (w5.a = ActionModel, KeyAccessibilityService, server/*,
features/*, data/db: actions, trigger_actions, menu, adb_commands, intents,
requests, shortcuts, tap_screen, bt_device_actions, input_devices,
input_events, web_widgets).

## 1. Перехват кнопок и машина нажатий

| Фича tvQA | Статус | Наш код / ссылка |
|---|---|---|
| Перехват кнопок (AccessibilityService) | ✅ | RemapService.onKeyEvent; док quick-start |
| Короткое / долгое (500 мс) / двойное (300 мс) | ✅ | RemapService.handleMappedKey; док settings__general |
| Настраиваемые тайминги | ✅ | Mappings.setTimings, `/api/settings` |
| Constraints: приложение на переднем/заднем плане | ✅ | Mappings.Entry.matches, RemapService.onAccessibilityEvent; док mappings |
| Constraints: состояние воспроизведения в приложении | ✅ | Vars.playbackStateFor |
| Constraints: пульт (по устройству ввода) | ❌ | KeyEvent.getDeviceId доступен, не реализовано |
| Constraints: HDMI-состояние | ❌ | нет стенда с HDMI-входами |
| Enabled (выключатель записи) | ✅ | Mappings.Entry.enabled, `/api/mapping/set?index=&enabled=` |
| Label / Icon у записи | ❌ | заголовок берётся из действия; поле не заведено |
| Trigger type: Combo (одновременно несколько кнопок) | ❌ | код: grep combo → 0 |
| Trigger type: Sequence (последовательно) | ❌ | не реализовано |
| Back button: remap одиночного нажатия | ❌ | осознанно: BACK не перехватываем (док settings__general) |
| Ремап кнопки Netflix / пары keycode+scancode | 🟡 | getevent-ремап покрывает UNKNOWN-кнопки (GeteventReader, RemapService.onEvdevKey); «в паре» — нет |
| Volume buttons fix | ✅ | /api/volume-fix?ms=250 (подавление дублей volume-кнопок в машине нажатий) |

## 2. Действия (Action / KeyCode / Features)

| Фича tvQA | Статус | Наш код / ссылка |
|---|---|---|
| Back / Home / Recents / Notifications | ✅ | Action.java GLOBAL_* |
| Power dialog | ✅ | Action.POWER_DIALOG + настройка «курсор после диалога» |
| Open settings | ✅ | Action.OPEN_SETTINGS |
| Go to sleep | ✅ | Action.GO_TO_SLEEP (KEYCODE_SLEEP 223) |
| Take a screenshot | ✅ | SCREENSHOT → screencap в /sdcard + HTTP `/screenshot` |
| Reboot / Power off / Recovery | ✅/❌ | REBOOT проверен; SHUTDOWN код есть, живьём не испытан; RECOVERY не испытан |
| Toggle Wi-Fi / Bluetooth | ✅ | WIFI_TOGGLE/BT_TOGGLE через `svc` (проверено: Wi-Fi 1→0→1, BT ON→OFF→ON на .24) |
| Change screen orientation / Screensaver | ❌ | N/A для ТВ-бокса (док actions__action) |
| Assistant (voice/keyboard) | ❌ | ACTION_VOICE_ASSIST не заведён |
| Media buttons (play/pause/next/prev/stop/ff/rew) | ✅ | Action MEDIA_PLAY/PAUSE/STOP/FF/REW + PLAY_PAUSE/NEXT/PREV |
| Swipes (standalone действия) | ✅ | SWIPE_UP/DOWN/LEFT/RIGHT (полноэкранный `input swipe`) + HTTP `/swipe` |
| Keycode-эмуляция (произвольный код, leankey/ADB) | ✅ | KeyEvents, `/keyevent` (action/long/repeat/meta); adb-фолбэк |
| Cursor (toggle/open/close/координаты) | ✅ | MouseMode, MOUSE/MOUSE_ON/MOUSE_OFF/MOUSE_PICK; док actions__features |
| Bluetooth manager | ❌ | BT-адаптер включён, но нет спаренных устройств для проверки; код (BtAction через BluetoothProfile proxy + reflection connect/disconnect) написан, но закоммичен не будет без живого теста |
| Sleep timer (диалог с пульта, countdown, звук, тип действия, стоп-по-медиа, свои значения) | 🟡 | SleepTimer: пресеты 1/5/15/30/60 мин + AlarmManager + SLEEP; диалога/звука/типов действия/триггера «медиа остановилось» нет; док settings__timer |
| Record video (диалог, индикатор, разрешение) | 🟡 | REC_START/REC_STOP (root screenrecord, 180 с — лимит боксов); диалога/разрешения нет |
| Dock with applications | ✅ | DOCK — полоса снизу с launcher-иконками; dark/transparent/скрытые/сортировка (prefs + /api/dock-order + /api/dock-hidden); долгое ОК — контекст-меню overlay (Force stop/Uninstall/App info/Скрыть из дока), MENU — режим сортировки LEFT/RIGHT с сохранением dock_order |
| Dialpad | ❌ | не реализовано |
| Clock/weather widget | 🟡 | часы + wttr.in по городу (`/api/clock?city=`); нет позиций/шрифта/бёрнин-защиты/Fahrenheit/Apple/Google |
| [ADB] Clean all apps cache | ✅ | Action.CLEAN_CACHE (`pm trim-caches`) |
| Toggle system info overlay | ✅ | SYSINFO (RAM/uptime/app/IP); layout-режимы tvQA (3 стиля, форматные строки) — нет |
| AFR One-click / display modes | 🟡 | AFR:<режим> (UI-автоматизация настроек дисплея, как tvQA) + AFR_AUTO (замер FPS по SurfaceFlinger --latency) + `/api/display`; варианты BugTracker/TIVO нет; авто-переключение по переднему приложению нет |
| Recent apps screen / Stop all / Force stop / Restart | 🟡 | RECENTS_LIST (оверлей-список), STOP_ALL (su force-stop), FORCE_STOP, RESTART_APP; RecentApps.java хранит список; Prev app = {previous_package} |
| Gamepad service (cursor/game режимы) | ❌ | не реализовано (док gamepad_service) |
| Night mode (+ On/Off, black screen) | ✅ | NIGHT_MODE, BLACK_SCREEN |
| Volume buttons fix | ❌ | не реализовано |
| Toggle remapping (включить/выключить/переключить) | ✅ | MAPPING_ON/OFF/TOGGLE, {tvqa.mapping_enabled} |
| Ignore remapping in chosen apps | ✅ | `/api/ignore?apps=`, {tvqa.ignoring} |
| Enable/disable tvQA service | ❌ | не реализовано |
| Restart ADB service | ❌ | наш adblib переподключается сам; действия нет |
| Close any menu | ✅ | CLOSE_MENUS закрывает все наши оверлеи (кроме лока) |

## 3. Свои действия (Custom actions, Features → intents/taps/adb/…)

| Фича tvQA | Статус | Наш код / ссылка |
|---|---|---|
| Intent (action/package/data/extras) | ✅ | INTENT:{a,p,d,e}; док custom__intent |
| Intent: компонент (Package+Class) и non-exported | ✅ | поле `n`, setClassName; am start от root/shell; док howto__non_exported_activity |
| Intent: Templates (готовые шаблоны) | ❌ | нет (в документации — просто примеры) |
| Tap screen | ✅ | TAP:x,y[,long]; координаты — MOUSE_PICK |
| ADB command | ✅ | ADB:<команда> (su) |
| HTTP Request (GET/POST/PUT/PATCH/DELETE, заголовки, тело) | ✅ | HttpReq; доп. методы 3.5.0 покрыты |
| TCP command | ✅ | TCP:host:port\npayload |
| Input event (click/long/double/down/up, повторы, модификаторы, на удалённое устройство) | ✅ | KeyEvents, KEY:…; док custom__input_event |
| Bluetooth audio device action | ❌ | BT-адаптер ON (40:AA:56:32:FC:9D Model-X3), но спаренных устройств нет (bond list пуст). Код написан (BtAction.java, A2DP+HEADSET profile proxy), не закоммичен без живого теста. Нужно: BT-колонка в режиме pairing |
| Web Widget Overlay (URL; ZIP/локальные файлы — нет) | 🟡 | WW:<url> (WebView, JS, cleartext); ZIP/локальные файлы нет |
| Shortcuts (лейблы приложений) | ❌ | ShortcutManager API 25+, нет проверяемых приложений |
| Delays | ✅ | шаг {"sleep":мс} макроса |
| Именованные действия (реестр) | ✅ | CustomActions + ACT:<имя>; tvQA-секции совместимо (см. §6) |

## 4. Макросы и переменные

| Фича tvQA | Статус | Наш код / ссылка |
|---|---|---|
| Макросы (последовательность действий) | ✅ | Macros.java, /api/macro/set|delete|list |
| Подстановка {имя} в тексте действий | ✅ | Vars.expand (один проход, локальные → глобальные → встроенные) |
| Встроенные переменные | 🟡 | Vars.builtins: ~55 токенов (active/media/time/date/screen/wifi/ip/volume/brightness/display/device/locale/overlay/tvqa/adb/sleep/sys/weather/app.installed/setting.*/random); нет playback_state:<pkg> по имени параметра в инспекторе, hdmi.*, fps.current |
| Set variable (static/root cmd/setting/builtin/арифметика/HTTP с заголовками) | ✅ | Macros.doSet + ExprParser (функции MIN/MAX/ABS/SQRT/ROUND/FLOOR/CEIL/POW, унарный минус); scope local/global |
| If / Else (одиночные + AND + OR) | ✅ | Macros.doIf; 12 операторов, массив `and` (все true), массив `or` (любое true); скобки — через вложенность условий |
| Глобальные переменные (менеджер, переживают ребут) | ✅ | /api/var/set|delete (хранение + инспектор /api/vars) |
| Локальные переменные макроса | 🟡 | Vars.LOCAL есть, задание локальных из макро-шагов не заведено (нет Set variable) |
| Динамические глобальные (ADB/HTTP-источник) | ❌ | не реализовано |
| Арифметика (+ - * / % скобки, MIN/MAX/ABS/SQRT/ROUND/FLOOR/CEIL/POW, унарный минус) | ✅ | Macros.ExprParser (рекурсивный спуск) |

## 5. Оверлеи, панели, меню

| Фича tvQA | Статус | Наш код / ссылка |
|---|---|---|
| Панель tvQA (сетка приложений + медиа) | ✅ | RemapService.showPanel + медиа-блок |
| Меню: горизонтальные/вертикальные | ✅ | Menus.java, showMenu; /api/menu* |
| Меню: dock / leanback-style / google-style / centered | ❌ | не реализовано |
| Меню: заголовок (show title) | ✅ | поле t |
| Меню: часы в меню | ❌ | нет |
| Меню → канал на домашнем экране | ❌ | нет TV Provider |
| Иконки меню/действий (icon pack/файл) | ❌ | у нас текстовые пункты |
| Свои цвета (меню/таймер) | ❌ | фиксированные цвета |
| Media panel 2 (keycode-метод) | ❌ | один вариант (MediaSessionManager) |
| Медиа-кнопки векторные | ✅ | media_*.xml из tools/icons/gen_icons.py |

## 6. Скриптинг и интеграции

| Фича tvQA | Статус | Наш код / ссылка |
|---|---|---|
| HTTP-сервер: REST GET/POST/PUT/DELETE | ✅ | HttpApiServer.serve (тело POST/PUT — JSON-доливка) |
| REST test-action `{<секция>: uid}` (POST) | ✅ | testAction + TVQA_SECTIONS (таблица соответствия в README) |
| ActionModel `{a,b,…}` совместимость | ✅ | tvqaToSpec |
| Своё имя/порт сервера | ✅ | /api/server?port= (легаси 8080 — tvQA-совместимый) |
| Веб-пульт | ✅ | GET / (HTML: D-pad/OK/Back/Home/media/volume) |
| Внешняя точка входа без HTTP | ✅ | RunActivity + RunReceiver (RUN, extras spec/macro/action/app/intents) — аналог FromChannelActivity |
| Интенты в non-exported activity | ✅ | INTENT {p,n} + Shell.launchIntent (--es) |
| ADB-клиент без root (adblib) | ✅ | AdbClient (CNXN/AUTH RSA, shell:) |
| Отправка Input event на удалённое устройство | ✅ | KEY:host|… (легаси-HTTP /keyevent цели) |
| Backup/Restore | ✅ | /api/backup (GET дамп с типами; POST ?restore=1 восстанавливает 8 хранилищ; проверен раундтрип) |
| Триггеры (app fg/bg, расписание, BOOT) | ✅ | Triggers.java + checkAppTriggers (один прогон на смену приложения) + TriggerReceiver (AlarmManager setInexactRepeating, BOOT_COMPLETED); logcat/BT-триггеры нет |

## 7. Каналы, шорткаты, прочее

| Фича tvQA | Статус | Наш код / ссылка |
|---|---|---|
| Каналы лаунчера с иконками | ❌ N/A стенд | на .24 TvProvider отсутствует (content://android.tv не найден при leanback-фиче) и лаунчер без Leanback каналов; код TvInputService+Channel insert без живого провайдера не проверить — не коммичен (как BT) |
| App shortcut / shortcuts | ❌ | ShortcutManager API 25+, нет проверяемых приложений |
| Getevent-ремап UNKNOWN-кнопок | ✅ | GeteventReader + синтет-коды 2000+сканкод |
| Запуск non-exported activity | ✅ | см. §6 |
| IME-мост (текст/клавиши без root) | ✅ | ImeBridgeService (аналог GamepadService-канала tvQA) |
| Часы/погода | 🟡 | wttr.in; нет Apple/Google/позиции/шрифта |
| Сон-таймер | 🟡 | см. §2 |

## 8. Настройки (settings__*)

| Фича tvQA | Статус | Наш код / ссылка |
|---|---|---|
| Тайминги нажатий | ✅ | /api/settings |
| Use ADB for mouse / buttons / actions (backend) | ✅ | mouse_input=auto|gestures|shell|adb; AdbClient |
| ADB speed up (персистентное соединение) | ✅ | AdbClient: одно TCP-соединение переиспользуется (создаётся при первом exec, переподключение при обрыве) |
| ADB killing apps / recent apps | ❌ | нет экрана недавних |
| ADB port / restore / delay / fix permissions / check connection | 🟡 | порт настраивается; {adb.connected}/{adb.backend}; остальное — N/A для adblib-клиента |
| Ignore apps | ✅ | /api/ignore |
| Lock apps (PIN + timeout) | ✅ | /api/lock/set, lockInfo; «Usage access» не нужен (служба следит за окнами сама) |
| Mouse mode: скорость/разгон/шаг/длительность/инверсия/двойной-DPAD/край/стрелка/закрытие кнопкой/после диалога питания | ✅ | /api/mouse-settings + MouseSettingsActivity |
| Mouse mode: Scroll mode (wheel), Swipe in loop, joystick fix, оси X/Y и Z/RZ | ❌ | нужен инжектор-демон |
| Sleep timer: тип действия (sleep/power/power_off/tv_power) | ✅ | /api/sleep-action + AlarmReceiver |
| System info: 3 layout-режима, позиция, цвета, формат | ❌ | один фиксированный стиль |
| Clock: позиция/шрифт/бёрнин/движение/Fahrenheit/источники | ❌ | wttr.in + город |
| Recent apps: dialog/wallpaper/не убивать/скрывать | ❌ | нет своего экрана недавних |
| Dock: dark/прозрачность/анимация/скрытые приложения | ❌ | нет дока |
| Custom colors | ❌ | нет |
| Toasts: настройки показа | ❌ | системные тосты без опций |
| Screen recorder resolution | ❌ | дефолтное разрешение |
| Language | ❌ | строки русские (сознательно, проект русскоязычный) |
| Backup/Restore | ✅ | /api/backup (GET дамп с типами; POST ?restore=1 восстанавливает 8 хранилищ; проверен раундтрип) |

## 9a. Проверка P2.2 (аутентификация сетевого API): что в оригинале

Пересмотрено по декомпилу tvQA 3.10 (пользователь подсказал — «в
оригинале были какие-то сервера»): **слушающий сервер у tvQA ЕСТЬ**.

- A1.t.s(Integer): TCP-сервер A3.f, порт по умолчанию **19010**
  (num != null ? num : 19010; дефолт также в A3.b).
- Протокол (A3.f.b + A3.e + A3.c): текстовые строки по строкам сокета:
  "0"+packageName — запуск приложения; "1"/"2"+query-строка
  (action=…&button=…&device=…&scroll=…&source=…&x=…&y=…) — инжект
  MotionEvent (дистанционная мышь). Аутентификации НЕТ.
- Включается автоматически при виртуальном курсоре/тач-режиме
  (p081q/a.java:1906, флаг & 4098) — т.е. у оригинала открытый
  управляющий порт в LAN без пароля — штатный режим.

Вывод (исправлено): наш HTTP API (7878 + legacy 8080) — паритетный
аналог подхода оригинала «открытый порт LAN без auth»; P2.2 как
«отклонение от оригинала» снято. Опциональный токен — возможное
УЛУЧШЕНИЕ сверх оригинала, не требование паритета. Отдельный
остаток: TCP-протокол мыши tvQA (19010) мы не повторяем — наш
HTTP /mouse/* покрывает то же управление.


## 9. Сводка осознанных отклонений (порядок «что осталось»)

1. Движок макросов: Set variable (6 источников), If/Else (+AND/OR), локальные
   переменные, арифметика, динамические глобальные. Самая крупная оставшаяся
   подсистема (док macros_variables_logic, 500 строк спецификации).
2. Dock, Dialpad — оверлеи быстрого запуска/набора.
3. Экран недавних приложений (+stop all/restart/force stop/wallpaper).
4. Триггеры (app/logcat/расписание/BT) + Combo/Sequence триггеры нажатий.
5. Gamepad service, AFR-панель режимов, auto-AFR по переднему приложению.
6. Backup/Restore (одна команда: дамп всех prefs → JSON).
7. Button emulation тип назначения (Hold/Repeat keycode, TCP/HTTP/AudioManager).
8. Каналы лаунчера + иконки, свои цвета, локализация, опции тостов/таймера/часов.
9. Мышь: wheel-скролл, swipe-in-loop, joystick fix, оси; hover (инжектор-демон).
10. Bluetooth-действия и шорткаты — только при наличии железа/приложений.

## 10. Классы tvQA (декомпил) → аналоги tvQaGPL

| Класс tvQA | Назначение | Аналог у нас |
|---|---|---|
| KeyAccessibilityService | служба: перехват, панель, курсор, АФР, часы | RemapService (+MouseMode) |
| AdbLibService | персистентный ADB-демон | AdbClient (соединение на команду); персистентное — не реализовано |
| NotificationListenerService | медиа-сессии | MediaListenerService |
| RecentAppsActivity / RecentAppsService | экран/сервис недавних | нет |
| GamepadService | gamepad/cursor-режимы | нет |
| OrientationService | фикс ориентации | нет |
| FromChannelActivity | внешний запуск действия (каналы/скрипты) | RunActivity + RunReceiver |
| LockActivity | ввод PIN лока | lockView-оверлей RemapService |
| MenuLeanbackActivity | leanback-тип меню | нет (вертикаль/горизонталь есть) |
| NetflixActivity | помощник ремапа кнопки Netflix | нет (getevent покрывает UNKNOWN) |
| BluetoothActivity | BT-менеджер | нет |
| VideoRecordActivity | диалог записи | нет (REC_START/STOP без диалога) |
| SetTimeActivity | диалог сон-таймера | нет (HTTP/кнопка приложения) |
| WallpaperChooserActivity | фон недавних | нет |
| ShowToastActivity | показ тоста | HTTP /toast |
| AlarmReceiver | сон по таймеру | AlarmReceiver |
| FullVersionActivity / NotLicensedActivity / UpdatedActivity | лицензирование/обновления | N/A (GPL, без лицензий) |
| features/{intents,tapscreen,adbcommands,requests,inputevent,btdeviceaction,shortcuts,webwidget} | реестры сущностей | единый ACT-реестр (CustomActions) + родные виды спек |
| server/Server + wrappers | app_process-демон инжекта/дисплея | нет (su/adblib-каналы; setDisplayPowerMode не используется) |

## 11. Что проверено живьём (бокс .24, Android 9, root)

Полный список живых проверок по слайсам — в README («Что уже умеет»), каждый
пункт имеет след в logcat/скриншотах прошлых сессий. Ключевые смоки после
каждого слайса выполнялись и на release-сборке (R8).
