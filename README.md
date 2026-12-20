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

## Что уже умеет (слайсы 1–6, проверено на живом боксе Android 9)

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
  (PNG экрана в теле ответа). Инжект — через su input.
  Автостарт при подключении службы, если включался тумблером (один экземпляр
  на процесс, SO_REUSEADDR + ретраи bind).
- **Запуск активити из службы** на PIE+ (targetSdk 28+ блокирует startActivity
  из фона молча): при наличии su — `am start` (канал tvQA), иначе — startActivity
  (на Android 10+ службам спецвозможностей разрешено).
- **Intent-API**: am start c add_key/add_press/add_action/add_app/remove_key.
- **Макросы**: именованные последовательности шагов (действие / запуск приложения /
  пауза в мс); вид действия «MACRO:<имя>»; создание через HTTP `/api/macro/set`.
- **Сон-таймер**: AlarmManager RTC_WAKEUP, гасит экран клавишей SLEEP через su;
  варианты в приложении (1/5/15/30/60 мин).

## Заметки по живым боксам

- NotificationListener включается надёжно через
  `cmd notification allow_listener <pkg>/<svc>`; запись в
  `enabled_notification_listeners` через `settings put` на Android 9 не всегда
  приводит к бинду слушателя.
- Тест сырых кнопок — только `sendevent /dev/input/eventN` (устройство смотреть в
  `/proc/bus/input/devices`); `input keyevent` проходит мимо InputFilter и службу
  не увидит.

## Сборка

Тулчейн: Android SDK (`local.properties` → `sdk.dir`), Gradle wrapper 9.8.2,
AGP 9.4.0, системный JDK 17+. Чистая Java, minSdk 24, targetSdk 35, compileSdk 35.

```bash
./gradlew :app:assembleDebug
```

## Лицензия

GPL-3.0 (см. LICENSE). Каждый исходник несёт заголовок GPL-3.
