# HTTP-инжектор tvQuickActions 3.10 на порту 15000 (локальный сервер)

Документация составлена по декомпилу `tvQuickActions 3.10`
(`analysis/tvquickactions/jadx-out`, `dev.vodik7.tvquickactions`).
Это **внутренний локальный сервер инжекта**, а не внешний API: все
вызовы идут с самого устройства на `http://localhost:15000/…`.

## Общая архитектура

- **Запуск**: `dev.vodik7.tvquickactions.server.Server.main(String[])`
  (запускается как `app_process` от shell с правами `INJECT_EVENTS`).
  Первой строкой делает `new ServerSocket(15000).close()` — проверка,
  что порт свободен; если занят → `System.exit(255)` и лог
  «Port 15000 is already in use by another server or process».
- Регистрирует `IRotationWatcher` через reflection (`IWindowManager`)
  для отслеживания поворота экрана.
- **Транспорт**: HTTP GET, без аутентификации, только loopback.
  Клиентская обёртка — `J0.t.l(String url)` → `Y2.o` →
  `p077p0.d.u(url, "GET", "", "")` → нативный `nativeActions(0, …)`.
  Сам HTTP-сервер и инжект реализованы в нативном коде (`p077p0.d`:
  `nativeRequest`, `nativeDispatch`, `nativeActions`, `nativeControl`),
  поэтому роуты не видны как Java-строки; ниже — полный перечень по
  всем вызывающим местам.
- **Остановка**: `/exit?adb=false` либо `p077p0.d.A()`
  (`nativeControl(4)`) при завершении службы.

---

## Эндпоинты

### `/swipe` — курсор, свайпы, скролл, джойстик (мышь)

Главный эндпоинт мыши. Варианты вызовов (все GET):

| Вызывающий код | Параметры |
|---|---|
| `AdbLibService.java:988` | `?action={i6}&x={f5}&y={f6}&x2={f7}&y2={f8}&id={i7}&dur={i8}` |
| `CursorLayout.java:615` / `GamepadService.java:920` | `?id={i10}&x={f5}&y={f6}&x2={f7}&y2={f8}&exp={i9}&dur={i11}&scroll={f9}` |
| `CursorLayout.java:1049` | `?x={f5}&y={f6}&ax=0.0&ay=0.0&action={i6}&id=0` |
| `GamepadService.java:5592` | `?x={f5}&y={f6}&ax={f7}&ay={f8}&action={i6}&id={i7}` |
| `GamepadService.java:2668` | `?cam=1&action=0&id={i6}&x={f5}&y={f6}&x2={f7}&y2={f8}&ax={f5}&ay={f6}` |

**Параметры `/swipe`:**

| Параметр | Тип | Смысл |
|---|---|---|
| `action` | int | действие MotionEvent (DOWN/MOVE/UP; 0 = DOWN в cam-вызове) |
| `id` | int | идентификатор pointer / потока жеста |
| `x`, `y` | float | координаты начала (или текущая позиция курсора) |
| `x2`, `y2` | float | координаты конца свайпа (для интерполяции движения) |
| `ax`, `ay` | float | смещение/ускорение (оси стика/курсора) |
| `dur` | int | длительность свайпа (мс) |
| `exp` | int | экспонента / кривая ускорения |
| `scroll` | float | значение колеса (AXIS_VSCROLL / HSCROLL) |
| `cam` | int | 1 = режим камеры (поворот по осям ax/ay) |

**Итог: мышь на 15000 поддерживается полностью** —_move/свайп, тап,
колесо `scroll`, абсолютные и относительные оси `ax/ay`, режим камеры,
геймпад-стик. Именно через `/swipe` работает виртуальный курсор tvQA
(`CursorLayout`) и удалённая мышь ADB-бэкенда (`AdbLibService`).

### `/touch` — одиночный тап

`GamepadService.java:6304`: `?x={f9}&y={f10}`

| Параметр | Тип | Смысл |
|---|---|---|
| `x`, `y` | float | точка касания/клика |

### `/keyevent` — инжект KeyEvent

`com/bumptech/glide/c.java:228` (obfuscated caller):
`?keycode={i6}{s5.ordinal()}&action=`.
В декомпиле `s5.ordinal()` (ACTION_DOWN/UP) склеен сразу после
`keycode`, а `&action=` висит в конце без значения — похоже на
артефакт декомпиляции Kotlin-строки; по смыслу это
`keyevent?keycode=<code>&action=<0|1>`. Вызов обёрнут в
`O2.i` (HTTP-запрос уровня tvQA, метод/тело из `Y2.m`).

| Параметр | Тип | Смысл |
|---|---|---|
| `keycode` | int | Android KeyEvent keycode |
| `action` | int | ACTION_DOWN=0 / ACTION_UP=1 (порядок см. выше) |

### `/gamepad` — кнопки геймпада

Вызовы: `C3/C0086v.java:101`, `CursorLayout.java:1483,1501`,
`GamepadService.java:2758,2785`:
`?action={action}&keycode={keyCode}&meta={meta}&source=769&long={long}&delay=50`

| Параметр | Тип | Смысл |
|---|---|---|
| `action` | int | DOWN/UP кнопки |
| `keycode` | int | код кнопки |
| `meta` | int | meta-состояние (модификаторы) |
| `source` | int | `769` = `SOURCE_GAMEPAD` |
| `long` | int | флаг/длительность долгого нажатия |
| `delay` | int | задержка (в вызове `50` мс) |

### `/native` — нативный uinput / файл

`C3/C0080s.java:78`, `C3/C0084u.java:94`:
`?injectUinput={L3.j.Z(int[])}&path={Uri.encode(String)}`

| Параметр | Тип | Смысл |
|---|---|---|
| `injectUinput` | bool/int (`Z`) | инжектить ли через uinput |
| `path` | URL-encoded строка | путь к файлу/устройству |

### `/task` — служебные команды сервера

| Вызов | Эндпоинт | Смысл |
|---|---|---|
| `C3/C0065k.java:447,806,1117`, `GamepadService.java:4749`, `CursorLayout.java:401` | `/task?sendBinder=1000` и `?sendBinder=5000` | передача IBinder (интервал/таймаут 1000/5000 мс) |
| `AdbLibService.java:472` | `/task?screenState={i6}` | уведомление о состоянии экрана |
| `util/j3.java:87`, `util/q3.java:1740,1785` | `/task?monitorOverlay=0\|1` | вкл/выкл мониторинга оверлея |
| `GamepadService.java:5969` | `/task?stopAllEvents=0` | остановка всех инжектируемых событий |
| `A3/f.java:94` | `/task?tcpClientOff={hostAddress}` | уведомление при отключении TCP-клиента (на хосте, к которому подключён клиент) |

### `/dream` — режим screensaver (Dream)

`dev/vodik7/tvquickactions/util/U2.java:43`:
`new URL("http://localhost:15000/dream").openConnection()` — запуск/проверка Dream-режима. Параметров нет.

### `/exit` — остановка сервера

`C3/W.java:70`: `/exit?adb=false`

| Параметр | Тип | Смысл |
|---|---|---|
| `adb` | bool | `false` — не трогать ADB при выходе |

---

## Сводная таблица эндпоинтов

| Эндпоинт | Назначение | Мышь? |
|---|---|---|
| `/swipe` | курсор, свайпы, колесо `scroll`, оси `ax/ay`, камера `cam` | **✅ да (основной)** |
| `/touch` | тап по координатам | ✅ да |
| `/keyevent` | инжект клавиш | — |
| `/gamepad` | кнопки геймпада (`source=769`) | — |
| `/native` | uinput / файл | — |
| `/task` | binder/screenState/monitorOverlay/stopAllEvents/tcpClientOff | — |
| `/dream` | screensaver | — |
| `/exit` | завершение инжектора | — |

## Отличие от TCP-сервера на 19010

Это **два разных сервера**:

- **15000** — локальный HTTP-инжектор (`Server.main` + нативный
  `p077p0.d`), общается только с самим tvQA (`localhost`),
  инжектит MotionEvent/KeyEvent в систему.
- **19010** — TCP-сервер внешнего управления (`A3.f`, `A1.t.s`),
  принимает текстовые строки: `0`+packageName (запуск приложения),
  `1`/`2`+query (`action/button/device/scroll/source/x/y/ax/ay/type/dur/id/exp/cam/meta`)
  — дистанционная мышь, и разбор KeyEvent (`A3.d`).
  Аутентификации нет ни там, ни там.

## Что это значит для tvQaGPL

Мы реализовали **идейный аналог 15000** — `InjectorDaemon` +
`MouseInjector` (app_process от su, stdin-команды SCROLL/HOVER/JOY →
`InputManager.injectInputEvent` через reflection) + /api/mouse/*.
Отличия: у нас нет `/touch`, `/keyevent`, `/gamepad`, `/native`,
`/task`, `/dream`, `/exit` в формате localhost HTTP; протокол 19010
мы не повторяем.
