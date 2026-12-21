# tvQaGPL

Свободный (GPL-3.0) аналог класса «быстрые действия и переназначение кнопок пульта»
для Android TV / ТВ-боксов: open-source ремаппер, написанный с нуля на чистой Java
(framework Views, без AndroidX и без зависимостей).

## Clean-room правило (важно)

Проект пишется **с нуля**: ни одна строка, ресурс, строковый литерал или иконка
проприетарных приложений-ремапперов не копируются. От существующих продуктов берутся
только *идеи функциональности* (что не охраняется авторским правом) и *факты протоколов*
(эндпоинты, форматы) для совместимости. Любой транскрипт декомпила в этот репозиторий
запрещён — это превратило бы GPL-проект в производное произведение чужого кода.

## Что уже умеет (слайсы 1–16, проверено на живом боксе Android 9)

- **Перехват кнопок пульта** через AccessibilityService (`flagRequestFilterKeyEvents`).
- **Три вида нажатия** на кнопку: короткое, долгое (500 мс), двойное (окно 300 мс) —
  тайминги настраиваются через `/api/settings`.
- **Действия**: глобальные (BACK/HOME/RECENTS/шторки), медиа, громкость — без
  дополнительных разрешений; **запуск приложения** (APP:<package>) и «Настройки устройства»;
  **часы на экране** (CLOCK) — полноэкранный оверлей с крупным временем,
  любая кнопка закрывает без побочных действий; интеграции **ADB** (su sh),
  **TCP** (host:port + payload) и **INTENT** (action/package/data/string-extras).
- **Панель быстрых действий**: TYPE_ACCESSIBILITY_OVERLAY поверх всего экрана,
  тайлы launchable-приложений, leanback-навигация и ОК ведутся самой службой
  (не зависят от touch mode и клавиатурных карт прошивки).
- **Медиа-блок панели**: активная медиа-сессия (титул/исполнитель + транспорт
  ⏮ ▶ ⏭ ■) через `MediaSessionManager`; доступ — по включённому
  NotificationListener (`MediaListenerService`); без активной сессии блок скрыт.
  HTTP: `/api/media-info`.
- **Getevent-ремаппинг UNKNOWN-кнопок** (root): чтение сырых evdev-событий
  `/dev/input/event0` через `su cat` (бинарный `struct input_event`, авто-выбор
  раскладки 16/24 байта; toolbox `getevent` не годится — буферизуется в pipe).
  Сканкод, который клавиатурная карта не превращает в полезную кнопку, можно
  назначить: HTTP `/api/getevent/set?code=<сканкод>&press=&action=|app=` —
  назначение живёт в общем хранилище под синтет-кодом 2000+сканкод и проходит
  ту же машину нажатий. Внимание: сырые события уже уходят в систему, поэтому
  годятся только «пустые» для прошивки сканкоды.
- **HTTP API 7878**: /api/app-info, /api/keycodes, /api/mappings,
  /api/mapping/set?keycode=&press=&action=|app=, /api/test-action?spec=,
  /api/settings?long_ms=&double_ms=, /api/macros, /api/macro/set|delete,
  /api/getevent, /api/getevent/set|delete, /api/media-info;
  legacy: /keyevent?keycode=, /swipe, /task?screenState=, /text?text=
  (su input text; только ASCII — ограничение самого input), /screenshot
  (PNG экрана в теле ответа), /api/ime-info, /api/ime/set?current=1|0.
  Инжект клавиш/свайпов — через su input. Автостарт при подключении службы,
  если включался тумблером (один экземпляр на процесс, SO_REUSEADDR + ретраи bind).
- **IME-мост** — метод ввода без клавиатуры (`ImeBridgeService`): текст и клавиши
  доставляются в сфокусированное приложение через InputConnection, как канал
  ввода текста в tvQA (там это GamepadService).
  - `/text?text=…` — полный юникод (кириллица, ё, ї/ґ, символы; `su input text`
    умеет только ASCII и остался фолбэком). Нет поля ввода в фокусе — честный
    `409 no_focus` (кнопка в фокусе даёт фиктивное соединение с `inputType 0`,
    коммит туда ушёл бы в никуда).
  - **Root-бокс**: `/text` сам делает мост текущим методом ввода (`ime set`),
    вводит и через 3 с после последней заявки возвращает прежний метод; список
    включённых методов не меняется. Первый запрос серии — ~300 мс, остальные
    в окне удержания — 30–50 мс.
  - **Без root**: мост выбирается в системе (кнопка «Клавиатура для ввода текста»
    в приложении → экран методов ввода) либо одной командой adb:
    `ime enable io.github.dimzon.tvqagpl/.ImeBridgeService &&
     ime set io.github.dimzon.tvqagpl/.ImeBridgeService`.
  - `/keyevent?keycode=N`: глобальные/медиа/громкость — службой, иначе su; без root
    клавиша уходит через мост (`InputConnection.sendKeyEvent` — работает и когда в
    фокусе кнопка, а не поле: проверено навигацией на лаунчере). `via=ime` — только
    канал моста. Системные клавиши (HOME/POWER/SLEEP) через мост не доходят — им
    нужна служба или su.
  - `/api/ime-info` — текущий метод, состояние моста, наличие root;
    `/api/ime/set?current=1|0` — выбрать мост / вернуть прежний (root).
- **Запуск активити из службы** на PIE+ (targetSdk 28+ блокирует startActivity
  из фона молча): при наличии su — `am start` (канал tvQA), иначе — startActivity
  (на Android 10+ службам спецвозможностей разрешено).
- **Intent-API**: am start c add_key/add_press/add_action/add_app/remove_key.
- **Макросы**: именованные последовательности шагов (действие / запуск приложения /
  пауза в мс); вид действия «MACRO:<имя>»; создание через HTTP `/api/macro/set`.
- **Сон-таймер**: AlarmManager RTC_WAKEUP, гасит экран клавишей SLEEP через su;
  варианты в приложении (1/5/15/30/60 мин).
- **Режим мыши (курсор)** — оверлей поверх всего экрана: D-pad двигает курсор
  (удержание — с разгоном, диагональные кнопки — шаг по диагонали), OK/ENTER и
  геймпадные A/Button 1 — клик, удержание OK — долгий клик, Back закрывает.
  Действия: `MOUSE` (переключить), `MOUSE_ON`, `MOUSE_OFF`, `MOUSE_PICK` (снять
  координаты: OK сохраняет точку и закрывает — для «тапа по координатам»).
  - Двойной клик D-pad — свайп от курсора; 2/4/6/8 (и Page Up/Down) — прокрутка;
    курсор, упирающийся в край экрана, продолжает движение свайпом с отступом-порогом.
  - Настройки (кнопка «Настройки курсора…» или HTTP): вид (круг/стрелка), скорость,
    разгон, шаг прокрутки, длительность свайпа, инверсия направления, «закрывать
    кнопкой запуска» (тогда Back уходит в систему), «курсор после диалога питания»
    (действие `POWER_DIALOG` открывает системное меню питания).
  - Канал касаний: `auto` — жесты `AccessibilityService.dispatchGesture`
    (`canPerformGestures`, root не нужен; при отказе и наличии root — `su input`),
    `gestures` / `shell` — принудительно. Публичный API не даёт продолжить жест
    (`continueStroke` скрыт), поэтому перетаскивание, hover и «колесо» останутся
    инжектору-демону; каждое новое `dispatchGesture` отменяет предыдущий жест.
  - HTTP: `/mouse?state=1|0|toggle&x=&y=&dx=&dy&click=1|long&swipe=up|down|left|right`
    (движение открывает режим; ответ — состояние и настройки), `/touch?x=&y=[&long=1]`
    — тап по координатам без режима, `/api/mouse-info`, `/api/mouse-settings`
    (input, arrow, speed 1..10, step 5..80, edge_threshold 1..20, swipe_ms 50..200,
    accel, invert, swipe_double, edge_swipe, close_launch, after_power).
- **Свои действия по спекам** (все виды кодируются в общий формат назначений и
  макросов; payload-части — URLEncoder):
  - `TAP:[заголовок|]x,y[,long]` — тап (долгий) по координатам экрана, как
    «Tap screen» tvQA. Канал — тот же, что у курсора (жесты / su input).
  - `KEY:[host[:port]|]код[,click|long|double|down|up][,N][,alt|ctrl|shift|meta|meta=M]`
    — «Input event»: клавиша с видом нажатия, повторами и модификаторами.
    Каналы: служба (глобальные/медиа/громкость) → `su input keyevent`
    (только click) → IME-мост (раздельные DOWN/UP, удержание, модификаторы —
    доходят до приложений, но мимо фильтра самой службы, как у tvQA).
    `host[:port]|` — отправка на удалённое устройство с tvQA/tvQaGPL по его
    легаси-HTTP (`/keyevent`).
  - `HTTP:метод\nURL\nзаголовки\n\nтело` — «HTTP request»: GET/POST/PUT/PATCH/DELETE,
    заголовки по строке до пустой строки, дальше тело; URL/заголовки/тело понимают
    `{переменные}`; выполняется в фоне. Plain http:// в LAN разрешён в манифесте.
  - Макросы принимают шаги `{"spec": "…"}` любого вида (вместе с `sleep` и
    `action`/`app`): `/api/macro/set?name=&steps=[{"spec":"HTTP:…"},…]`.
- **Переменные `{имя}`** (по модели «Macros: Variables & Logic» tvQA) —
  подстановка одним проходом в текст ADB/TCP/KEY/HTTP-действий: локальные
  переменные выполнения макроса → глобальные (`/api/var/set|delete`, живут
  в настройках) → встроенные. Встроенные: `{active_package}`,
  `{active_activity}`, `{previous_package}` (служба следит за сменой окон),
  `{playback_state}`, `{media_playing_package}`, `{time.hour|minute|hhmm}`,
  `{date.day_of_week}` (1=Пн…7=Вс), `{date.iso}`, `{screen.state}`,
  `{wifi.connected}`, `{network.ip}`, `{volume.*}`/`{volume.max.*}`,
  `{volume.muted}`, `{brightness}`, `{display.refresh_rate|orientation}`,
  `{device.model}`, `{android.sdk}`, `{locale}`, `{overlay.*}`, `{lock.active}`,
  `{recorder.active}`, `{tvqa.*}`, `{adb.connected}` (`root` → `{adb.backend}`),
  `{sleep_timer.active|remaining}`, `{app.installed:<pkg>}`,
  `{setting.global|system|secure:<ключ>}`, `{random:<min>-<max>}`.
  Инспектор со живыми значениями: `/api/vars`.
  - `/keyevent` расширен видами нажатия: `action=0|1` (DOWN/UP), `long=1`,
    `repeat=N`, `meta=M` — через машину «Input event» (400 на мусор).
- **Ограничители назначений (Constraints)** — как в tvQA, на каждый (кнопка, вид
  нажатия) теперь список записей `{spec, enabled, constraints}`: «приложение на
  переднем/заднем плане» (`app=`, `app_state=fg|bg`) и «состояние воспроизведения
  в приложении» (`play_pkg=`, `play_state=playing|paused|stopped`); запись можно
  выключить (`enabled=0`). Срабатывает первая включённая запись с выполненными
  ограничителями; ни одна не подошла — кнопка уходит в систему. Переднее
  приложение служба узнаёт из TYPE_WINDOW_STATE_CHANGED (имена activity в своём
  пакете — окна IME не считаются) и сеет при подключении из `dumpsys activity`
  (root). Передний пакет и playback-состояние — те же источники, что у
  `{active_package}`/`{playback_state}`.
  HTTP: `/api/mapping/add?keycode=&press=&[index=][action=|app=][&app=&app_state=]
  [&play_pkg=&play_state=][&enabled=]` — добавить/править запись (без index —
  в конец; с index — заменить, неупомянутые поля сохраняются);
  `/api/mapping/delete?keycode=&press=&[index=]`; `/api/mapping/set?index=…` —
  та же правка записи; `/api/mappings` показывает все записи с ограничителями.
  Установленная панель владеет пультом (как в tvQA): D-pad/OK ведут тайлы, BACK
  закрывает, прочие кнопки уходят в систему.
- **Кастомные меню** («Menus & panels» tvQA) — действие `MENU:<имя>` открывает
  оверлей-список: вертикальный или горизонтальный (`vertical=0|1`), с заголовком
  по желанию; пункты — любые спеки назначений (Action, APP:, MACRO:, TAP:, KEY:,
  HTTP:, INTENT:, ADB:, TCP:). D-pad ведёт, OK запускает и закрывает, BACK
  закрывает, посторонняя кнопка закрывает меню и уходит в систему; фокус
  подсвечен цветом. Пустые меню не открываются, неизвестное имя — тост.
  HTTP: `/api/menus`, `/api/menu/set?name=&title=&vertical=&items=["SPEC",…]`,
  `/api/menu/delete?name=`.
- **Legacy-эндпоинты**: `/toast?text=` — тост на экране бокса; `/intent?a=&p=&d=
  &e={json-extras}` — интент (VIEW/…, пакет, data, string-extras), запуск через
  живую службу; `/adb?cmd=` — shell от root (su), stdout text/plain — полный
  shell, только для диагностики; `/touch?x=&y=[&long=1][&x2=&y2=&dur=]` — тап
  или свайп по координатам (жесты/su — канал курсора).
- **HTTP-сервер, REST-режим и веб-пульт**: те же маршруты отвечают на
  GET/POST/PUT/DELETE (тело POST/PUT — JSON-объект, доливающий параметры,
  строка запроса старше) — как REST 3.10 у tvQA. Порт API настраивается
  (`/api/server?port=1024..65535`, слушатели перезапускаются на ходу, кнопка в
  приложении показывает фактический порт). Рядом поднят **легаси-порт 8080**
  (тот же роутер, `legacy=0|1` выключает, `legacy_port=` меняет) — совместимость
  со старыми интеграциями tvQA. `GET /` отдаёт веб-пульт: HTML-страница с
  D-pad/OK/Back/Home, транспортом и громкостью; свайпы вверх/вниз по touch-событиям.
  Аутентификации нет — включать только в доверенной сети.
- **Именованные действия** («Custom actions» tvQA) — реестр `имя → спека
  любого вида`; в назначениях/макросах/меню ссылаются как `ACT:<имя>`,
  разрешаются в момент исполнения (правка реестра мгновенно меняет все
  использования; ссылка на саму себя отвергается). HTTP: `/api/actions`,
  `/api/action/set?name=&spec=`, `/api/action/delete?name=`,
  `/api/action/test?name=`.
  `/api/test-mapping?keycode=&press=` — исполнить сохранённое назначение с
  учётом ограничителей (как REST `/api/test-mapping` у tvQA). Задержки в
  последовательностях — шаги `sleep` макросов.

## Заметки по живым боксам

- NotificationListener включается надёжно через
  `cmd notification allow_listener <pkg>/<svc>`; запись в
  `enabled_notification_listeners` через `settings put` на Android 9 не всегда
  приводит к бинду слушателя.
- Тест сырых кнопок — только `sendevent /dev/input/eventN` (устройство смотреть в
  `/proc/bus/input/devices`); `input keyevent` проходит мимо InputFilter и службу
  не увидит.
- IMMS пересобирает список методов ввода только на установку/удаление пакета:
  если обновление APK впервые добавляет IME, он не появится в `ime list`, пока
  приложение не переустановят (или бокс не перезагрузится). `ime set` работает и
  для метода, не включённого в список, и список не трогает — на этом построено
  авто-переключение.
- Возврат прежнего метода ввода после `/text` снова показывает экранную клавиатуру
  системы, если в фокусе поле ввода: это нормальное состояние поля, не побочный дефект.

## Сборка

Тулчейн: Android SDK (`local.properties` → `sdk.dir`), Gradle wrapper 9.8.2,
AGP 9.4.0, системный JDK 17+. Чистая Java, minSdk 24, targetSdk 35, compileSdk 35.

```bash
./gradlew :app:assembleDebug
```

## Лицензия

GPL-3.0 (см. LICENSE). Каждый исходник несёт заголовок GPL-3.
