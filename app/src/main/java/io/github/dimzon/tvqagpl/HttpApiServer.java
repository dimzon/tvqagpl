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

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.SystemClock;
import android.view.KeyEvent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Встроенный HTTP API-сервер (порт по умолчанию 7878): минимальный HTTP/1.1
 * на ServerSocket, поток на соединение. Эндпоинты:
 *   GET /api/app-info                      — инфо о приложении и назначениях
 *   GET /keyevent?keycode=N[&via=ime]      — инжект клавиши (su input keyevent; без root — IME-мост)
 *   GET /swipe?x=&y=&x2=&y2=&dur=          — инжект свайпа (su input swipe)
 *   GET /task?screenState=0|1|2            — экран выкл/вкл/переключить (su)
 *   GET /text?text=…                       — ввод в сфокусированное поле: IME-мост
 *                                            (юникод; на root-боксах переключает метод
 *                                            ввода на лету), без него su input text (ASCII)
 *   GET /api/ime-info                       — состояние IME-моста
 *   GET /api/ime/set?current=1|0            — сделать мост текущим методом ввода / вернуть прежний (su)
 *   GET /screenshot                         — PNG экрана (su screencap)
 *   GET /mouse?state=1|0|toggle&x=&y=&dx=&dy&click=1|long&swipe=up|down|left|right
 *                                            — режим курсора (мышь): открыть/закрыть,
 *                                            позиция, клик, свайп от курсора
 *   GET /touch?x=&y=[&long=1]                — тап по координатам (без режима мыши)
 *   GET /api/menus                           — кастомные меню (имя → {t,v,i})
 *   GET /api/menu/set?name=&title=&vertical=&items=[спеки] — сохранить меню
 *   GET /api/menu/delete?name=               — удалить меню
 *   GET /toast?text=                         — тост на экране бокса
 *   GET /intent?a=&p=&d=&e={json-extras}     — запуск интента (action/package/data/extras)
 *   GET /adb?cmd=<urlencoded>                — shell-команда (root su!), stdout в ответе
 *   GET /touch?x=&y=[&long=1][&x2=&y2=&dur=] — тап или свайп по координатам
 *   GET /api/mouse-info                      — состояние курсора и настройки режима
 *   GET /api/mouse-settings?параметр=значение — настройки режима (ключи — как в mouse-info)
 * Ответы text/plain или application/json; ошибки — {"error":"..."}.
 * Аутентификации нет: включать только в доверенной сети (как legacy у tvQA).
 */
public final class HttpApiServer {

    public static final int DEFAULT_PORT = 7878;
    /** Легаси-порт tvQA (совместимость со старыми интеграциями). */
    public static final int DEFAULT_LEGACY_PORT = 8080;

    private final Context context;
    private ServerSocket serverSocket;
    private ServerSocket legacySocket;
    private ExecutorService pool;

    /** Сохранённый порт API (переживает перезапуск службы). */
    public static int port(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getInt("http_port", DEFAULT_PORT);
    }

    /** Легаси-порт: значение и включённость. */
    public static int legacyPort(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getInt("http_legacy_port", DEFAULT_LEGACY_PORT);
    }

    public static boolean legacyOn(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getBoolean("http_legacy", true);
    }

    /** Единственный экземпляр на процесс: сервис и MainActivity не спорят за порт. */
    public static synchronized HttpApiServer shared(Context c) {
        if (shared == null) shared = new HttpApiServer(c.getApplicationContext());
        return shared;
    }

    private static HttpApiServer shared;

    public HttpApiServer(Context context) {
        this.context = context.getApplicationContext();
    }

    /** Слушает порт; бросает IOException, если порт так и не освободился. */
    public void start(int port) throws java.io.IOException {
        if (serverSocket != null && !serverSocket.isClosed()) return;
        java.io.IOException last = null;
        // Ретраи: при обновлении APK старый процесс держит порт ещё мгновение.
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                ServerSocket ss = new ServerSocket();
                // REUSEADDR — перезапуск поверх TIME_WAIT/гонки ребайнда службы.
                ss.setReuseAddress(true);
                ss.bind(new java.net.InetSocketAddress(port), 64);
                serverSocket = ss;
                break;
            } catch (java.io.IOException e) {
                last = e;
                try {
                    Thread.sleep(700);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new java.io.IOException("interrupted", ie);
                }
            }
        }
        if (serverSocket == null || serverSocket.isClosed()) throw last;
        pool = Executors.newCachedThreadPool();
        acceptOn(serverSocket, "tvQaGPL-HttpApi");
        // Легаси-порт tvQA: тот же роутер на соседнем порту.
        stopLegacy();
        if (legacyOn(context)) {
            try {
                ServerSocket ls = new ServerSocket();
                ls.setReuseAddress(true);
                ls.bind(new java.net.InetSocketAddress(legacyPort(context)), 64);
                legacySocket = ls;
                acceptOn(ls, "tvQaGPL-HttpLegacy");
            } catch (Exception ignored) {
                // Легаси-порт занят — основной продолжает работать.
            }
        }
    }

    private void acceptOn(ServerSocket ss, String name) {
        Thread acceptor = new Thread(() -> {
            while (ss != null && !ss.isClosed()) {
                try {
                    Socket s = ss.accept();
                    pool.execute(() -> serve(s));
                } catch (Exception e) {
                    if (ss.isClosed()) break;
                }
            }
        }, name);
        acceptor.setDaemon(true);
        acceptor.start();
    }

    private void stopLegacy() {
        try {
            if (legacySocket != null) legacySocket.close();
        } catch (Exception ignored) {
        }
        legacySocket = null;
    }

    public void stop() {
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (Exception ignored) {
        }
        serverSocket = null;
        stopLegacy();
        if (pool != null) pool.shutdownNow();
    }

    public boolean isRunning() {
        return serverSocket != null && !serverSocket.isClosed();
    }

    private void serve(Socket socket) {
        try {
            socket.setSoTimeout(5000);
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String requestLine = in.readLine();
            if (requestLine == null) return;
            String method = requestLine.substring(0, requestLine.indexOf(' '));
            // GET/POST/PUT/DELETE равнозначны (REST 3.10 у tvQA); прочие — 405.
            if (!method.equals("GET") && !method.equals("POST")
                    && !method.equals("PUT") && !method.equals("DELETE")) {
                respond(socket, new Response(405, "application/json", "{\"error\":\"method_not_allowed\"}"));
                return;
            }
            // Строку запроса и заголовки дочитываем до пустой строки.
            Map<String, String> headers = new LinkedHashMap<>();
            String line;
            int contentLength = 0;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String k = line.substring(0, colon).trim().toLowerCase();
                    headers.put(k, line.substring(colon + 1).trim());
                    if (k.equals("content-length")) {
                        try {
                            contentLength = Integer.parseInt(line.substring(colon + 1).trim());
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
            int q = requestLine.indexOf('?');
            String path = requestLine.substring(requestLine.indexOf(' ') + 1,
                    q < 0 ? requestLine.lastIndexOf(' ') : q);
            Map<String, String> query = new LinkedHashMap<>();
            if (q >= 0) {
                for (String pair : requestLine.substring(q + 1, requestLine.lastIndexOf(' ')).split("&")) {
                    int eq = pair.indexOf('=');
                    if (eq < 0) query.put(pair, "");
                    else query.put(URLDecoder.decode(pair.substring(0, eq), "UTF-8"),
                            URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
                }
            }
            // Тело POST/PUT: JSON-объект доливает параметры (строка запроса старше).
            String rawBody = null;
            if (contentLength > 0 && (method.equals("POST") || method.equals("PUT"))) {
                char[] body = new char[Math.min(contentLength, 1048576)];
                int read = 0;
                while (read < body.length) {
                    int n = in.read(body, read, body.length - read);
                    if (n < 0) break;
                    read += n;
                }
                rawBody = new String(body, 0, read);
                try {
                    org.json.JSONObject o = new org.json.JSONObject(rawBody);
                    for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) {
                        String k = it.next();
                        if (!query.containsKey(k)) query.put(k, String.valueOf(o.opt(k)));
                    }
                } catch (Exception ignored) {
                    // Не JSON — тело игнорируем (кроме /api/backup, см. route).
                }
            }
            if (path.equals("/api/backup") && rawBody != null) {
                query.put("__body", rawBody);
            }
            Response r = path.equals("/") ? webRemote() : route(path, query);
            respond(socket, r);
        } catch (Exception e) {
            try {
                respond(socket, new Response(500, "application/json", "{\"error\":\"internal\"}"));
            } catch (Exception ignored) {
            }
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** Веб-пульт: страница с кнопками пульта (та же сеть, без аутентификации). */
    private Response webRemote() {
        String html = "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>tvQaGPL</title><style>"
                + "body{background:#14101f;color:#eee;font-family:sans-serif;text-align:center}"
                + "button{width:96px;height:52px;margin:4px;font-size:20px;"
                + "background:#3a3550;color:#eee;border:0;border-radius:8px}"
                + "h3{margin:8px}"
                + "</style></head><body><h3>tvQaGPL — пульт</h3><div id=\"g\"></div><script>"
                + "function k(c){fetch('/keyevent?keycode='+c)}"
                + "function s(x,y,x2,y2){fetch('/touch?x='+x+'&y='+y+'&x2='+x2+'&y2='+y2+'&dur=120')}"
                + "var up=document.createElement('button');up.textContent='↑';"
                + "up.ontouchstart=function(){s(960,600,960,900)};up.onclick=function(){k(19)};"
                + "var dn=document.createElement('button');dn.textContent='↓';"
                + "dn.ontouchstart=function(){s(960,900,960,600)};dn.onclick=function(){k(20)};"
                + "var lf=document.createElement('button');lf.textContent='←';lf.onclick=function(){k(21)};"
                + "var rt=document.createElement('button');rt.textContent='→';rt.onclick=function(){k(22)};"
                + "var ok=document.createElement('button');ok.textContent='OK';ok.onclick=function(){k(23)};"
                + "var bk=document.createElement('button');bk.textContent='Back';bk.onclick=function(){k(4)};"
                + "var hm=document.createElement('button');hm.textContent='Home';hm.onclick=function(){k(3)};"
                + "var pp=document.createElement('button');pp.textContent='▶';pp.onclick=function(){k(126)};"
                + "var st=document.createElement('button');st.textContent='■';st.onclick=function(){k(86)};"
                + "var vu=document.createElement('button');vu.textContent='Vol+';vu.onclick=function(){k(24)};"
                + "var vd=document.createElement('button');vd.textContent='Vol−';vd.onclick=function(){k(25)};"
                + "var rows=[[bk,hm,pp],[lf,ok,rt],[vu,vd,st],[up,dn]];"
                + "rows.forEach(function(r){var d=document.createElement('div');"
                + "r.forEach(function(b){d.appendChild(b)});document.getElementById('g').appendChild(d)};"
                + "</script></body></html>";
        return new Response(200, "text/html", html);
    }

    private Response route(String path, Map<String, String> q) {
        switch (path) {
            case "/api/app-info":
                return appInfo();
            case "/api/keycodes":
                return keycodes();
            case "/api/mappings":
                return mappingsJson();
            case "/api/mapping/set":
                return mappingSet(q, false);
            case "/api/mapping/add":
                return mappingSet(q, true);
            case "/api/mapping/delete":
                return mappingDelete(q);
            case "/api/test-action":
                return testAction(q);
            case "/api/actions":
                return actionsJson();
            case "/api/action/set":
                return actionSet(q);
            case "/api/action/delete":
                return actionDelete(q);
            case "/api/action/test":
                return actionTest(q);
            case "/api/test-mapping":
                return testMapping(q);
            case "/api/ignore":
                return ignoreSet(q);
            case "/api/display":
                return displayJson();
            case "/api/backup":
                return q.containsKey("restore") ? backupRestore(q) : backupDump();
            case "/api/lock/set":
                return lockSet(q);
            case "/api/sysinfo-layout":
                return sysInfoLayout(q);
            case "/api/sysinfo-prefs":
                return sysInfoPrefs(q);
            case "/api/icon/set":
                return iconSet(q);
            case "/api/mouse/scroll": {
                try {
                    float dx = Float.parseFloat(q.getOrDefault("dx", "0"));
                    float dy = Float.parseFloat(q.getOrDefault("dy", "0"));
                    float x = Float.parseFloat(q.getOrDefault("x", "960"));
                    float y = Float.parseFloat(q.getOrDefault("y", "540"));
                    boolean ok = MouseInjector.scroll(context, dx, dy, x, y);
                    return new Response(200, "text/plain", ok ? "ok" : "daemon_down");
                } catch (NumberFormatException e) {
                    return err(400, "bad_number");
                }
            }
            case "/api/mouse/hover": {
                try {
                    float x = Float.parseFloat(q.getOrDefault("x", "960"));
                    float y = Float.parseFloat(q.getOrDefault("y", "540"));
                    boolean ok = MouseInjector.hover(context, x, y);
                    return new Response(200, "text/plain", ok ? "ok" : "daemon_down");
                } catch (NumberFormatException e) {
                    return err(400, "bad_number");
                }
            }
            case "/api/mouse/joy": {
                try {
                    float ax = Float.parseFloat(q.getOrDefault("x", "0"));
                    float ay = Float.parseFloat(q.getOrDefault("y", "0"));
                    float rx = Float.parseFloat(q.getOrDefault("rx", "0"));
                    float rz = Float.parseFloat(q.getOrDefault("rz", "0"));
                    boolean ok = MouseInjector.joy(context, ax, ay, rx, rz);
                    return new Response(200, "text/plain", ok ? "ok" : "daemon_down");
                } catch (NumberFormatException e) {
                    return err(400, "bad_number");
                }
            }
            case "/api/mouse/injector":
                if (on(q, "on")) MouseInjector.start(context);
                else MouseInjector.stop();
                return new Response(200, "text/plain",
                        "injector " + (MouseInjector.alive() ? "up" : "down"));
            case "/api/icon/clear":
                return iconClear(q);
            case "/api/icon/list":
                return new Response(200, "application/json",
                        ActionIcons.list(context).toString());
            case "/api/clock-prefs":
                return clockPrefs(q);
            case "/api/dock-prefs":
                return dockPrefs(q);
            case "/api/dock-hidden":
                return dockHidden(q);
            case "/api/dock-order":
                return dockOrder(q);
            case "/api/clock-fahrenheit":
                return clockFahrenheit(q);
            case "/api/netflix-pair":
                return netflixPair(q);
            case "/api/sleep-action":
                return sleepAction(q);
            case "/api/sleep-sound":
                context.getSharedPreferences("sleep_timer", Context.MODE_PRIVATE)
                        .edit().putBoolean("sleep_sound", on(q, "on")).apply();
                return new Response(200, "text/plain",
                        "ok sound=" + (on(q, "on") ? "on" : "off"));
            case "/api/volume-fix":
                return volumeFix(q);
            case "/api/triggers":
                return triggersJson();
            case "/api/multi/set":
                return multiSet(q);
            case "/api/recent":
                return recentJson();
            case "/api/recent/clear":
                RecentApps.clear(context);
                return new Response(200, "text/plain", "ok");
            case "/api/multi/delete":
                return multiDelete(q);
            case "/api/multi":
                return multiJson();
            case "/api/trig/set":
                return trigSet(q);
            case "/api/trig/delete":
                return trigDelete(q);
            case "/api/lock-info":
                return lockInfo();
            case "/api/clock":
                return clockCity(q);
            case "/api/vars":
                return varsJson();
            case "/api/var/set":
                return varSet(q);
            case "/api/var/delete":
                return varDelete(q);
            case "/api/var/dyn":
                return varDyn(q);
            case "/api/settings":
                return settings(q);
            case "/api/server":
                return serverSettings(q);
            case "/api/macros":
                return macrosList();
            case "/api/macro/set":
                return macroSet(q);
            case "/api/macro/delete":
                return macroDelete(q);
            case "/api/getevent":
                return geteventList();
            case "/api/getevent/set":
                return geteventSet(q);
            case "/api/getevent/delete":
                return geteventDelete(q);
            case "/api/media-info":
                return mediaInfo();
            case "/keyevent":
                return keyevent(q);
            case "/swipe":
                return tvqaSwipe(q);
            case "/task":
                return task(q);
            case "/text":
                return text(q);
            case "/api/ime-info":
                return imeInfo();
            case "/api/ime/set":
                return imeSet(q);
            case "/screenshot":
                return screenshot();
            case "/mouse":
                return mouse(q);
            case "/touch":
                return touch(q);
            case "/api/mouse-info":
                return mouseInfo();
            case "/api/menus":
                return menusJson();
            case "/api/menu/set":
                return menuSet(q);
            case "/api/menu/delete":
                return menuDelete(q);
            case "/toast":
                return toast(q);
            case "/intent":
                return intent(q);
            case "/adb":
                return adb(q);
            case "/api/mouse-settings":
                return mouseSettings(q);
            default:
                return new Response(404, "application/json", "{\"error\":\"not_found\"}");
        }
    }

    private Response appInfo() {
        JSONObject o = new JSONObject();
        try {
            o.put("app", "tvQaGPL");
            o.put("package", context.getPackageName());
            o.put("version", BuildVersion.get(context));
            o.put("service_running", RemapService.isRunning());
            o.put("http_port", DEFAULT_PORT);
            o.put("mappings", Mappings.all(context).size());
            o.put("long_ms", Mappings.longMs(context));
            o.put("double_ms", Mappings.doubleMs(context));
        } catch (Exception ignored) {
        }
        return new Response(200, "application/json", o.toString());
    }

    private Response keycodes() {
        JSONArray arr = new JSONArray();
        for (int code : KeyCatalog.SOURCE_KEYCODES) {
            JSONObject o = new JSONObject();
            try {
                o.put("keycode", code);
                o.put("name", KeyCatalog.label(code));
            } catch (Exception ignored) {
            }
            arr.put(o);
        }
        return new Response(200, "application/json", arr.toString());
    }

    private Response mappingsJson() {
        JSONArray arr = new JSONArray();
        try {
            for (Map.Entry<Integer, Mappings.Presses> e : Mappings.all(context).entrySet()) {
                JSONObject o = new JSONObject();
                o.put("keycode", e.getKey());
                o.put("name", KeyCatalog.label(e.getKey()));
                JSONObject ps = new JSONObject();
                for (Map.Entry<String, Mappings.Press> kind : KINDS.entrySet()) {
                    java.util.List<Mappings.Entry> list =
                            Mappings.entries(context, e.getKey(), kind.getValue());
                    if (list.isEmpty()) continue;
                    JSONArray items = new JSONArray();
                    try {
                        for (Mappings.Entry en : list) {
                            JSONObject it = en.json();
                            it.put("title", MappingAction.parse(en.spec).title(context));
                            if (en.label != null && !en.label.isEmpty()) {
                                it.put("label", en.label);
                            }
                            items.put(it);
                        }
                        ps.put(kind.getKey(), items);
                    } catch (Exception ignored) {
                    }
                }
                o.put("presses", ps);
                arr.put(o);
            }
        } catch (Exception ignored) {
        }
        return new Response(200, "application/json", arr.toString());
    }

    /** HTTP-редактирование: /api/mapping/set?keycode=&press=click|long|double&action=|app=|spec= ; press=none удаляет. */
    private Response mappingSet(Map<String, String> q) {
        return mappingSet(q, false);
    }

    /**
     * /api/mapping/set — заменяет все записи вида нажатия одной без ограничителей;
     * /api/mapping/add — добавляет запись (index= заменяет существующую) с
     * ограничителями: app= (пакет), app_state=fg|bg, play_pkg=, play_state=
     * (playing|paused|stopped), enabled=0|1.
     */
    private Response mappingSet(Map<String, String> q, boolean add) {
        String keyStr = q.get("keycode");
        int keycode;
        try {
            keycode = Integer.parseInt(keyStr == null ? "" : keyStr.trim());
        } catch (NumberFormatException e) {
            return err(400, "bad_keycode");
        }
        String pressStr = q.getOrDefault("press", "click");
        if ("none".equals(pressStr)) {
            Mappings.removeAll(context, keycode);
            return new Response(200, "text/plain", "removed");
        }
        Mappings.Press press = "long".equals(pressStr) ? Mappings.Press.LONG
                : "double".equals(pressStr) ? Mappings.Press.DOUBLE : Mappings.Press.CLICK;
        String spec = q.get("action") != null ? q.get("action")
                : q.get("app") != null ? MappingAction.APP_PREFIX + q.get("app")
                : q.get("spec");
        // set/add с index= правит одну запись (можно только ограничители или Enabled).
        if (add || q.containsKey("index")) {
            // В add спеку можно не давать — правим только ограничители/Enabled.
            Mappings.Entry e;
            Integer index = null;
            String idxStr = q.get("index");
            if (idxStr != null) {
                try {
                    index = Integer.parseInt(idxStr.trim());
                } catch (NumberFormatException ex) {
                    return err(400, "bad_index");
                }
                java.util.List<Mappings.Entry> list = Mappings.entries(context, keycode, press);
                if (index < 0 || index >= list.size()) return err(400, "bad_index");
                Mappings.Entry old = list.get(index);
                e = newEntry(old.spec, q);
                if (e == null) return err(400, "bad_constraint");
                e.enabled = on(q, "enabled") || (q.get("enabled") == null && old.enabled);
                if (q.containsKey("label")) e.label = q.get("label");
                else e.label = old.label;
                // Неупомянутые поля ограничителей сохраняются (правка только
                // play_state не должна терять пакет и наоборот).
                if (q.get("app") == null) {
                    e.appPkg = old.appPkg;
                    e.appFg = old.appFg;
                }
                if (q.get("play_pkg") == null) {
                    e.playPkg = old.playPkg;
                    if (q.get("play_state") == null) e.playState = old.playState;
                }
            } else {
                e = newEntry(spec, q);
                if (e == null) return err(400, "missing_spec");
            }
            int at = Mappings.putEntry(context, keycode, press, e, index);
            return new Response(200, "text/plain", "index=" + at);
        }
        if (spec == null || spec.isEmpty()) {
            return err(400, "missing_spec");
        }
        Mappings.put(context, keycode, press, MappingAction.parse(spec));
        // Label tvQA: метка записи (для /api/mappings).
        if (q.containsKey("label")) {
            java.util.List<Mappings.Entry> l = Mappings.entries(context, keycode, press);
            String lb = q.get("label");
            for (Mappings.Entry en : l) en.label = lb != null ? lb : "";
            Mappings.save(context, keycode, press, l);
        }
        return new Response(200, "text/plain", "ok");
    }

    /** Запись из параметров ограничителей; null — спека пуста или параметры битые. */
    private Mappings.Entry newEntry(String spec, Map<String, String> q) {
        if (spec == null || spec.isEmpty()) return null;
        Mappings.Entry e = new Mappings.Entry(spec);
        e.enabled = !q.containsKey("enabled") || on(q, "enabled");
        String app = q.get("app");
        if (app != null && !app.isEmpty()) {
            e.appPkg = app;
            String state = q.getOrDefault("app_state", "fg");
            if (!"fg".equals(state) && !"bg".equals(state)) return null;
            e.appFg = "fg".equals(state);
        }
        String play = q.get("play_pkg");
        if (play != null && !play.isEmpty()) {
            e.playPkg = play;
            if (q.get("play_state") == null) e.playState = "playing";
        }
        String ps = q.get("play_state");
        if (ps != null) {
            if (!"playing".equals(ps) && !"paused".equals(ps) && !"stopped".equals(ps)) return null;
            e.playState = ps;
        }
        return e;
    }

    /** /api/mapping/delete?keycode=&press=&index= — запись по индексу или все. */
    private Response mappingDelete(Map<String, String> q) {
        int keycode;
        try {
            keycode = Integer.parseInt(q.getOrDefault("keycode", "").trim());
        } catch (NumberFormatException e) {
            return err(400, "bad_keycode");
        }
        String pressStr = q.getOrDefault("press", "click");
        Mappings.Press press = "long".equals(pressStr) ? Mappings.Press.LONG
                : "double".equals(pressStr) ? Mappings.Press.DOUBLE : Mappings.Press.CLICK;
        Integer index = null;
        String idxStr = q.get("index");
        if (idxStr != null) {
            try {
                index = Integer.parseInt(idxStr.trim());
            } catch (NumberFormatException e) {
                return err(400, "bad_index");
            }
        }
        Mappings.removeEntry(context, keycode, press, index);
        return new Response(200, "text/plain", "ok");
    }

    /**
     * Совместимость с tvQA: имена секций (таблицы Room оригинала) → наши
     * префиксы спек. Именованные действия всех «создаваемых» видов живут
     * в нашем реестре ACT:, макросы — MACRO:, приложения — APP:.
     */
    private static final Map<String, String> TVQA_SECTIONS = new java.util.HashMap<>();

    static {
        TVQA_SECTIONS.put("macros", MappingAction.MACRO_PREFIX);
        TVQA_SECTIONS.put("app", MappingAction.APP_PREFIX);
        TVQA_SECTIONS.put("system_app", MappingAction.APP_PREFIX);
        for (String section : new String[]{"intents", "tap_screen", "adb_commands",
                "requests", "input_events", "tcp_commands", "tcp", "http_requests",
                "http", "shortcuts", "delays", "bt_device_actions", "web_widgets"}) {
            TVQA_SECTIONS.put(section, MappingAction.ACT_PREFIX);
        }
    }

    /** Спека tvQA (ActionModel JSON {a:секция,b:uid} или «секция:uid») → наша спека. */
    private static String tvqaToSpec(String tvqa) {
        if (tvqa == null || tvqa.isEmpty()) return null;
        String section, uid;
        if (tvqa.startsWith("{")) {
            try {
                org.json.JSONObject o = new org.json.JSONObject(tvqa);
                section = o.optString("a", null);
                uid = o.optString("b", null);
                if (section == null || section.isEmpty()) return null;
            } catch (Exception e) {
                return null;
            }
        } else {
            int colon = tvqa.indexOf(':');
            if (colon <= 0) return null;
            section = tvqa.substring(0, colon);
            uid = tvqa.substring(colon + 1);
        }
        String prefix = TVQA_SECTIONS.get(section);
        if (prefix != null) return prefix + uid;
        // Специальные секции tvQA без наших аналогов-реестров.
        if ("accessibility".equals(section)) {
            return "go_to_sleep".equals(uid) ? "GO_TO_SLEEP" : null;
        }
        if ("media".equals(section)) {
            return "MEDIA_" + uid.toUpperCase(java.util.Locale.ROOT);
        }
        return "shutdown".equals(section) ? "REBOOT" : null;
    }

    /** Исполнение действия по спеке (для тестов и интеграций). */
    private Response testAction(Map<String, String> q) {
        String spec = q.get("spec") != null ? q.get("spec")
                : q.get("app") != null ? MappingAction.APP_PREFIX + q.get("app")
                : q.get("section") != null && q.get("uid") != null
                ? tvqaToSpec(q.get("section") + ":" + q.get("uid"))
                : q.get("tvqa") != null ? tvqaToSpec(q.get("tvqa")) : null;
        // Тело POST в стиле tvQA: одиночный ключ-секция со значением uid
        // ({"macros":"test"}); строка запроса старше.
        if (spec == null) {
            for (Map.Entry<String, String> e : q.entrySet()) {
                String prefix = TVQA_SECTIONS.get(e.getKey());
                if (prefix != null) {
                    spec = prefix + e.getValue();
                    break;
                }
            }
        }
        if (spec == null || spec.isEmpty()) {
            return new Response(400, "application/json", "{\"error\":\"missing_spec\"}");
        }
        MappingAction a = MappingAction.parse(spec);
        if (!a.hasEffect()) {
            return err(400, "unknown_section");
        }
        if (RemapService.isRunning()) {
            a.perform(RemapService.peekInstance());
            return new Response(200, "text/plain", "ok");
        }
        if (a.appPackage != null) {
            Intent i = AppLauncher.launchIntentForPackage(context, a.appPackage);
            if (i != null) {
                if (!Shell.launchIntent(context, i)) context.startActivity(i);
                return new Response(200, "text/plain", "ok");
            }
        }
        return new Response(503, "application/json", "{\"error\":\"service_not_running\"}");
    }

    /** Хранилища, входящие в бэкап. */
    private static final String[] BACKUP_STORES = {"settings", "mappings", "macros",
            "custom_actions", "menus", "lock", "sleep_timer", "vars_globals"};

    /** /api/backup — дамп всех хранилищ (JSON с типами значений). */
    private Response backupDump() {
        JSONObject root = new JSONObject();
        try {
            JSONObject stores = new JSONObject();
            for (String store : BACKUP_STORES) {
                JSONObject so = new JSONObject();
                for (Map.Entry<String, ?> e : context.getSharedPreferences(store,
                        Context.MODE_PRIVATE).getAll().entrySet()) {
                    Object v = e.getValue();
                    JSONObject jv = new JSONObject();
                    if (v instanceof Integer) jv.put("t", "i");
                    else if (v instanceof Long) jv.put("t", "l");
                    else if (v instanceof Boolean) jv.put("t", "b");
                    else jv.put("t", "s");
                    jv.put("v", String.valueOf(v));
                    so.put(e.getKey(), jv);
                }
                stores.put(store, so);
            }
            root.put("app", "tvQaGPL");
            root.put("version", context.getPackageManager().getPackageInfo(
                    context.getPackageName(), 0).versionName);
            root.put("stores", stores);
        } catch (Exception e) {
            return err(500, "dump_failed");
        }
        return new Response(200, "application/json", root.toString());
    }

    /**
     * POST /api/backup?restore=1 с телом-дампом от /api/backup — очистить
     * хранилища и записать значения с сохранением типов.
     */
    private Response backupRestore(Map<String, String> q) {
        String body = q.get("__body");
        if (body == null || body.isEmpty()) return err(400, "missing_body");
        try {
            JSONObject root = new JSONObject(body);
            JSONObject stores = root.getJSONObject("stores");
            for (String store : BACKUP_STORES) {
                if (!stores.has(store)) continue;
                SharedPreferences sp = context.getSharedPreferences(store, Context.MODE_PRIVATE);
                sp.edit().clear().apply();
                JSONObject so = stores.getJSONObject(store);
                SharedPreferences.Editor ed = sp.edit();
                for (java.util.Iterator<String> it = so.keys(); it.hasNext(); ) {
                    String key = it.next();
                    JSONObject jv = so.getJSONObject(key);
                    String t = jv.optString("t", "s");
                    String v = jv.optString("v", "");
                    switch (t) {
                        case "i":
                            ed.putInt(key, Integer.parseInt(v));
                            break;
                        case "l":
                            ed.putLong(key, Long.parseLong(v));
                            break;
                        case "b":
                            ed.putBoolean(key, Boolean.parseBoolean(v));
                            break;
                        default:
                            ed.putString(key, v);
                    }
                }
                ed.apply();
            }
        } catch (Exception e) {
            return err(400, "bad_backup");
        }
        return new Response(200, "text/plain", "ok");
    }

    /** /api/display — режимы дисплея, активный режим и замер FPS по контенту. */
    private Response displayJson() {
        JSONObject o = new JSONObject();
        String dump = Shell.suOut("dumpsys display");
        try {
            java.util.regex.Matcher modes = java.util.regex.Pattern
                    .compile("\\{id=(\\d+), width=(\\d+), height=(\\d+), fps=([0-9.]+)\\}")
                    .matcher(dump != null ? dump : "");
            java.util.LinkedHashMap<Integer, org.json.JSONObject> byId = new java.util.LinkedHashMap<>();
            java.util.regex.Matcher active = java.util.regex.Pattern
                    .compile("mActiveModeId=(\\d+)").matcher(dump != null ? dump : "");
            int activeId = active.find() ? Integer.parseInt(active.group(1)) : -1;
            while (modes.find()) {
                JSONObject m = new JSONObject();
                int id = Integer.parseInt(modes.group(1));
                m.put("id", id);
                m.put("w", Integer.parseInt(modes.group(2)));
                m.put("h", Integer.parseInt(modes.group(3)));
                double fps = Double.parseDouble(modes.group(4));
                m.put("fps", Math.round(fps));
                m.put("active", id == activeId);
                byId.put(id, m);
            }
            org.json.JSONArray arr = new org.json.JSONArray();
            for (JSONObject m : byId.values()) arr.put(m);
            o.put("modes", arr);
            int fps = Afr.measureFps();
            o.put("content_fps", fps);
            o.put("content_mode", fps > 0 ? Afr.modeForFps(fps) : "");
        } catch (Exception e) {
            try {
                o.put("error", String.valueOf(e));
            } catch (Exception ignored) {
            }
        }
        return new Response(200, "application/json", o.toString());
    }

    /** /api/recent — недавние приложения (пакеты в порядке убывания свежести). */
    private Response recentJson() {
        JSONArray arr = new JSONArray();
        for (String pkg : RecentApps.all(context)) arr.put(pkg);
        return new Response(200, "application/json", arr.toString());
    }

    /** /api/multi — combo/sequence записи. */
    private Response multiJson() {
        JSONArray arr = new JSONArray();
        for (MultiPress.Entry e : MultiPress.all(context)) {
            JSONObject o = e.json();
            try {
                o.put("uid", e.uid);
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        return new Response(200, "application/json", arr.toString());
    }

    /** /api/multi/set?uid=&type=combo|seq&keys=82,86&win=800&spec=&enabled= */
    private Response multiSet(Map<String, String> q) {
        String uid = q.get("uid");
        if (uid == null || !uid.matches("[A-Za-z0-9_-]{1,64}")) return err(400, "bad_uid");
        String type = q.getOrDefault("type", "combo");
        if (!"combo".equals(type) && !"seq".equals(type) && !"sequence".equals(type)) return err(400, "bad_type");
        if ("seq".equals(type)) type = "sequence";
        String keys = q.get("keys");
        if (keys == null || keys.isEmpty()) return err(400, "missing_keys");
        int[] ks = MultiPress.Entry.parseKeys(keys);
        if (ks.length < 2) return err(400, "need_2_keys");
        String spec = q.get("spec");
        if (spec == null || spec.isEmpty()) return err(400, "missing_spec");
        long win = 800;
        if (q.containsKey("win")) {
            try {
                win = Long.parseLong(q.get("win").trim());
            } catch (NumberFormatException e) {
                return err(400, "bad_number");
            }
            if (win < 200 || win > 10000) return err(400, "out_of_range");
        }
        MultiPress.Entry e = new MultiPress.Entry();
        e.uid = uid;
        e.type = type;
        e.keys = ks;
        e.win = win;
        e.spec = spec;
        e.enabled = !q.containsKey("enabled") || on(q, "enabled");
        if (q.containsKey("title")) e.title = q.get("title");
        MultiPress.put(context, e);
        return new Response(200, "text/plain", "ok");
    }

    /** /api/multi/delete?uid= */
    private Response multiDelete(Map<String, String> q) {
        String uid = q.get("uid");
        if (uid == null || uid.isEmpty()) return err(400, "bad_uid");
        MultiPress.delete(context, uid);
        return new Response(200, "text/plain", "ok");
    }

    /** /api/triggers — все триггеры. */
    private Response triggersJson() {
        JSONArray arr = new JSONArray();
        try {
            for (Triggers.Entry e : Triggers.all(context)) {
                JSONObject o = e.json();
                o.put("uid", e.uid);
                arr.put(o);
            }
        } catch (Exception ignored) {
        }
        return new Response(200, "application/json", arr.toString());
    }

    /**
     * /api/trig/set?uid=<имя>&type=app_fg|app_bg|schedule&pkg=&min=&spec=&enabled=
     * Пример: type=app_fg&pkg=ru.kinopoisk.tv&spec=OPEN_SETTINGS.
     */
    private Response trigSet(Map<String, String> q) {
        String uid = q.get("uid");
        if (uid == null || !uid.matches("[A-Za-z0-9_-]{1,64}")) return err(400, "bad_uid");
        String type = q.getOrDefault("type", "app_fg");
        if (!"app_fg".equals(type) && !"app_bg".equals(type) && !"schedule".equals(type)) {
            return err(400, "bad_type");
        }
        Triggers.Entry e = new Triggers.Entry();
        e.uid = uid;
        e.type = type;
        e.spec = q.get("spec");
        if (e.spec == null || e.spec.isEmpty()) return err(400, "missing_spec");
        e.enabled = !q.containsKey("enabled") || on(q, "enabled");
        if (q.containsKey("pkg")) e.pkg = q.get("pkg");
        if (q.containsKey("min")) {
            try {
                e.min = Long.parseLong(q.get("min").trim());
            } catch (NumberFormatException ex) {
                return err(400, "bad_number");
            }
        }
        Triggers.put(context, e);
        // Пересборка будильников schedule-триггеров.
        Triggers.cancelAllAlarms(context);
        Triggers.rescheduleAll(context);
        return new Response(200, "text/plain", "ok");
    }

    /** /api/trig/delete?uid= — удалить триггер. */
    private Response trigDelete(Map<String, String> q) {
        String uid = q.get("uid");
        if (uid == null || uid.isEmpty()) return err(400, "bad_uid");
        Triggers.delete(context, uid);
        Triggers.rescheduleAll(context);
        return new Response(200, "text/plain", "ok");
    }

    /** /api/volume-fix?ms=250 — Volume buttons fix (0 = выкл). */
    private Response volumeFix(Map<String, String> q) {
        long ms = 0;
        if (q.containsKey("ms")) {
            try {
                ms = Long.parseLong(q.get("ms").trim());
            } catch (NumberFormatException e) {
                return err(400, "bad_number");
            }
            if (ms < 0 || ms > 5000) return err(400, "out_of_range");
        }
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .edit().putLong("volume_fix_ms", ms).apply();
        return new Response(200, "text/plain", "ok " + ms + "ms");
    }

    /** /api/sleep-action?type=sleep|power|power_off|tv_power — действие сон-таймера. */
    private Response sleepAction(Map<String, String> q) {
        String type = q.get("type");
        if (type != null && !type.isEmpty()) {
            if (!"sleep".equals(type) && !"power".equals(type)
                    && !"power_off".equals(type) && !"tv_power".equals(type)) {
                return err(400, "bad_type");
            }
            context.getSharedPreferences("sleep_timer", Context.MODE_PRIVATE)
                    .edit().putString("sleep_action", type).apply();
        }
        String cur = context.getSharedPreferences("sleep_timer",
                Context.MODE_PRIVATE).getString("sleep_action", "sleep");
        return new Response(200, "text/plain", cur);
    }

    /** /api/clock-prefs?gravity=&font= — позиция и шрифт часов. */
    private Response clockPrefs(Map<String, String> q) {
        SharedPreferences p = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = p.edit();
        if (q.containsKey("gravity")) {
            String g = q.get("gravity");
            if (!"center".equals(g) && !"top".equals(g) && !"bottom".equals(g)) {
                return err(400, "bad_gravity");
            }
            ed.putString("clock_gravity", g);
        }
        if (q.containsKey("font")) {
            try {
                int f = Integer.parseInt(q.get("font").trim());
                if (f < 20 || f > 300) return err(400, "out_of_range");
                ed.putInt("clock_font", f);
            } catch (NumberFormatException e) {
                return err(400, "bad_number");
            }
        }
        ed.apply();
        JSONObject o = new JSONObject();
        try {
            o.put("gravity", p.getString("clock_gravity", "center"));
            o.put("font", p.getInt("clock_font", 120));
        } catch (Exception ignored) {
        }
        return new Response(200, "application/json", o.toString());
    }

    /** /api/dock-order?order=<пакет,пакет,…> — сортировка приложений дока. */
    private Response dockOrder(Map<String, String> q) {
        String order = q.get("order");
        if (order == null) return err(400, "missing_order");
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .edit().putString("dock_order", order).apply();
        return new Response(200, "text/plain", "ok");
    }

    /** /api/dock-hidden?apps=<пакет,пакет> — скрытые приложения дока. */
    private Response dockHidden(Map<String, String> q) {
        String apps = q.get("apps");
        if (apps == null) return err(400, "missing_apps");
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .edit().putString("dock_hidden", apps).apply();
        return new Response(200, "text/plain", "ok");
    }

    /** /api/clock-fahrenheit?on=1|0 — температура в Фаренгейтах. */
    private Response clockFahrenheit(Map<String, String> q) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .edit().putBoolean("clock_fahrenheit", on(q, "on")).apply();
        return new Response(200, "text/plain", "ok f=" + (on(q, "on") ? "F" : "C"));
    }

    /** /api/dock-prefs?dark=&transparent= — тема дока. */
    private Response dockPrefs(Map<String, String> q) {
        SharedPreferences p = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = p.edit();
        if (q.containsKey("dark")) ed.putBoolean("dock_dark", on(q, "dark"));
        if (q.containsKey("transparent")) ed.putBoolean("dock_transparent", on(q, "transparent"));
        ed.apply();
        return new Response(200, "application/json",
                "{\"dark\":" + p.getBoolean("dock_dark", false)
                + ",\"transparent\":" + p.getBoolean("dock_transparent", true) + "}");
    }

    /** /api/netflix-pair?scancode=&keycode= — пара scancode+keycode для кнопки Netflix. */
    private Response netflixPair(Map<String, String> q) {
        int scancode, keycode;
        try {
            scancode = Integer.parseInt(q.getOrDefault("scancode", "").trim());
            keycode = Integer.parseInt(q.getOrDefault("keycode", "").trim());
        } catch (NumberFormatException e) {
            return err(400, "bad_pair");
        }
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .edit().putString("netflix_pair", scancode + ":" + keycode).apply();
        return new Response(200, "text/plain", "ok");
    }

    /** /api/sysinfo-layout?layout=vertical|horizontal|compact — стиль System Info. */
    private Response sysInfoLayout(Map<String, String> q) {
        String layout = q.get("layout");
        if (layout != null && !layout.isEmpty()) {
            if (!"vertical".equals(layout) && !"horizontal".equals(layout)
                    && !"compact".equals(layout)) {
                return err(400, "bad_layout");
            }
            context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                    .edit().putString("sysinfo_layout", layout).apply();
        }
        String cur = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getString("sysinfo_layout", "vertical");
        return new Response(200, "text/plain", cur);
    }

    /** /api/sysinfo-prefs?format=&bg=&fg=&pos= — формат/цвета/позиция System Info. */
    private Response sysInfoPrefs(Map<String, String> q) {
        SharedPreferences p = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = p.edit();
        if (q.containsKey("format")) ed.putString("sysinfo_format", q.get("format"));
        if (q.containsKey("bg")) {
            try {
                ed.putInt("sysinfo_bg", (int) Long.parseLong(q.get("bg"), 16));
            } catch (NumberFormatException e) {
                return err(400, "bad_color");
            }
        }
        if (q.containsKey("fg")) {
            try {
                ed.putInt("sysinfo_fg", (int) Long.parseLong(q.get("fg"), 16));
            } catch (NumberFormatException e) {
                return err(400, "bad_color");
            }
        }
        if (q.containsKey("pos")) {
            String pos = q.get("pos");
            if (!pos.matches("(top|bottom)_(start|end)")) return err(400, "bad_pos");
            ed.putString("sysinfo_pos", pos);
        }
        ed.apply();
        return new Response(200, "text/plain", "ok");
    }

    /** /api/icon/set?slot=&name= — файловая иконка действия (icons/&lt;name&gt;.png). */
    private Response iconSet(Map<String, String> q) {
        String slot = q.get("slot");
        String name = q.get("name");
        if (slot == null || slot.isEmpty()) return err(400, "missing_slot");
        if (name == null || !ActionIcons.set(context, slot, name)) {
            return err(400, "bad_name_or_missing_file");
        }
        return new Response(200, "text/plain", "ok");
    }

    /** /api/icon/clear?slot= — убрать иконку слота. */
    private Response iconClear(Map<String, String> q) {
        String slot = q.get("slot");
        if (slot == null || slot.isEmpty()) return err(400, "missing_slot");
        ActionIcons.clear(context, slot);
        return new Response(200, "text/plain", "ok");
    }

    /** /api/ignore?apps=<пакет,пакет> — полное отключение ремаппинга в приложениях. */
    private Response ignoreSet(Map<String, String> q) {
        String apps = q.get("apps");
        if (apps == null) return err(400, "missing_apps");
        for (String pkg : apps.split(",")) {
            if (!pkg.trim().isEmpty() && !pkg.trim().matches("[A-Za-z0-9_.]+")) {
                return err(400, "bad_apps");
            }
        }
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .edit().putString("ignore_apps", apps).apply();
        return new Response(200, "text/plain", "ok");
    }

    /** /api/lock/set?pin=&apps=a,b&timeout_min= — лок приложений (pin пустой — выкл). */
    private Response lockSet(Map<String, String> q) {
        SharedPreferences p = context.getSharedPreferences("lock", Context.MODE_PRIVATE);
        String pin = q.get("pin");
        // Пустой pin — отключить лок.
        if (pin != null && !pin.isEmpty() && !pin.matches("[0-9]{1,8}")) return err(400, "bad_pin");
        String apps = q.get("apps");
        if (apps != null) {
            for (String pkg : apps.split(",")) {
                if (!pkg.trim().isEmpty() && !pkg.trim().matches("[A-Za-z0-9_.]+")) {
                    return err(400, "bad_apps");
                }
            }
        }
        long timeout = 1;
        if (q.containsKey("timeout_min")) {
            try {
                timeout = Long.parseLong(q.get("timeout_min").trim());
            } catch (NumberFormatException e) {
                return err(400, "bad_number");
            }
            if (timeout < 0 || timeout > 1440) return err(400, "out_of_range");
        }
        SharedPreferences.Editor e = p.edit();
        if (pin != null) e.putString("pin", pin);
        if (apps != null) e.putString("apps", apps);
        e.putLong("timeout_min", timeout).apply();
        // Лок выключен (или приложение убрано из списка) — оверлей долой сразу.
        if (pin != null && pin.isEmpty()) RemapService.dismissLock();
        return lockInfo();
    }

    /** /api/lock-info — состояние лока приложений. */
    private Response lockInfo() {
        SharedPreferences p = context.getSharedPreferences("lock", Context.MODE_PRIVATE);
        JSONObject o = new JSONObject();
        try {
            String pin = p.getString("pin", "");
            o.put("enabled", !pin.isEmpty());
            o.put("pin_len", pin.length());
            o.put("apps", p.getString("apps", ""));
            o.put("timeout_min", p.getLong("timeout_min", 1));
            o.put("active", RemapService.lockActive());
        } catch (Exception ignored) {
        }
        return new Response(200, "application/json", o.toString());
    }

    /** /api/clock?city= — город wttr.in для часов (пусто — без погоды). */
    private Response clockCity(Map<String, String> q) {
        SharedPreferences p = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        String city = q.get("city");
        p.edit().putString("clock_city", city != null ? city : "").apply();
        if (RemapService.peek() != null) {
            RemapService.refreshClockWeather();
        }
        JSONObject o = new JSONObject();
        try {
            o.put("city", city != null ? city : "");
            o.put("temp", RemapService.cachedWeather());
        } catch (Exception ignored) {
        }
        return new Response(200, "application/json", o.toString());
    }

    /** /api/actions — реестр именованных действий (имя → спека). */
    private Response actionsJson() {
        JSONObject o = new JSONObject();
        for (Map.Entry<String, String> e : CustomActions.all(context).entrySet()) {
            try {
                o.put(e.getKey(), e.getValue());
            } catch (Exception ignored) {
            }
        }
        return new Response(200, "application/json", o.toString());
    }

    /**
     * /api/action/set?name=&spec= — сохранить именованное действие; спека любого
     * вида, кроме ссылки на саму себя.
     */
    private Response actionSet(Map<String, String> q) {
        String name = q.get("name");
        if (name == null || !name.matches("[A-Za-z0-9_-]{1,64}")) return err(400, "bad_name");
        String spec = q.get("spec");
        if (spec == null || spec.isEmpty()) return err(400, "missing_spec");
        MappingAction self = MappingAction.parse(spec);
        if (self.actName != null && self.actName.equals(name)) {
            return err(400, "self_reference");
        }
        CustomActions.put(context, name, spec);
        return new Response(200, "text/plain", "ok");
    }

    /** /api/action/delete?name= — удалить именованное действие. */
    private Response actionDelete(Map<String, String> q) {
        String name = q.get("name");
        if (name == null || name.isEmpty()) return err(400, "bad_name");
        CustomActions.delete(context, name);
        return new Response(200, "text/plain", "ok");
    }

    /** /api/action/test?name= — исполнить именованное действие. */
    private Response actionTest(Map<String, String> q) {
        String name = q.get("name");
        if (name == null || name.isEmpty()) return err(400, "bad_name");
        String spec = CustomActions.get(context, name);
        if (spec == null) return err(404, "no_action");
        return testAction(new java.util.HashMap<>(
                java.util.Collections.singletonMap("spec", spec)));
    }

    /** /api/test-mapping?keycode=&press= — исполнить сохранённое назначение
     *  (с ограничителями по текущему состоянию). */
    private Response testMapping(Map<String, String> q) {
        int keycode;
        try {
            keycode = Integer.parseInt(q.getOrDefault("keycode", "").trim());
        } catch (NumberFormatException e) {
            return err(400, "bad_keycode");
        }
        String pressStr = q.getOrDefault("press", "click");
        Mappings.Press press = "long".equals(pressStr) ? Mappings.Press.LONG
                : "double".equals(pressStr) ? Mappings.Press.DOUBLE : Mappings.Press.CLICK;
        MappingAction a = Mappings.resolve(context, keycode, press);
        if (a == null) return err(404, "no_mapping");
        if (RemapService.isRunning()) {
            a.perform(RemapService.peekInstance());
        } else if (a.appPackage != null) {
            Intent i = AppLauncher.launchIntentForPackage(context, a.appPackage);
            if (i == null) return err(404, "no_mapping");
            if (!Shell.launchIntent(context, i)) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(i);
            }
        } else {
            return err(503, "service_not_running");
        }
        return new Response(200, "text/plain", "ok " + a.spec());
    }

    /** /api/server — порт API и легаси-порт; меняет и перезапускает слушатели. */
    private Response serverSettings(Map<String, String> q) {
        SharedPreferences p = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        int cur = p.getInt("http_port", DEFAULT_PORT);
        int curLegacy = p.getInt("http_legacy_port", DEFAULT_LEGACY_PORT);
        boolean curLegacyOn = p.getBoolean("http_legacy", true);
        Integer port = null, legacy = null;
        try {
            if (q.containsKey("port")) port = Integer.parseInt(q.get("port").trim());
            if (q.containsKey("legacy_port")) legacy = Integer.parseInt(q.get("legacy_port").trim());
        } catch (NumberFormatException e) {
            return err(400, "bad_number");
        }
        if (port != null && (port < 1024 || port > 65535)) return err(400, "out_of_range");
        if (legacy != null && (legacy < 1024 || legacy > 65535)) return err(400, "out_of_range");
        boolean legacyOn = q.containsKey("legacy") ? on(q, "legacy") : curLegacyOn;
        int newPort = port != null ? port : cur;
        int newLegacy = legacy != null ? legacy : curLegacy;
        if (legacyOn && newPort == newLegacy) return err(400, "same_port");
        p.edit().putInt("http_port", newPort)
                .putInt("http_legacy_port", newLegacy)
                .putBoolean("http_legacy", legacyOn).apply();
        // Перезапуск слушателей с новыми портами (поток пула — безопасно).
        stop();
        try {
            start(newPort);
        } catch (Exception e) {
            return err(503, "restart_failed");
        }
        return new Response(200, "text/plain", "ok port=" + newPort
                + " legacy=" + (legacyOn ? newLegacy : "off"));
    }

    /** Настройки таймингов нажатий: long_ms / double_ms. */
    private Response settings(Map<String, String> q) {
        long longMs = Mappings.longMs(context);
        long doubleMs = Mappings.doubleMs(context);
        try {
            if (q.containsKey("long_ms")) longMs = Long.parseLong(q.get("long_ms"));
            if (q.containsKey("double_ms")) doubleMs = Long.parseLong(q.get("double_ms"));
        } catch (NumberFormatException e) {
            return new Response(400, "application/json", "{\"error\":\"bad_number\"}");
        }
        if (longMs < 100 || doubleMs < 50 || longMs > 5000 || doubleMs > 2000) {
            return new Response(400, "application/json", "{\"error\":\"out_of_range\"}");
        }
        Mappings.setTimings(context, longMs, doubleMs);
        JSONObject o = new JSONObject();
        try {
            o.put("long_ms", longMs);
            o.put("double_ms", doubleMs);
        } catch (Exception ignored) {
        }
        return new Response(200, "application/json", o.toString());
    }

    /** Список макросов: имя → шаги (JSON-строка как сохранена). */
    private Response macrosList() {
        JSONObject o = new JSONObject();
        for (Map.Entry<String, String> e : Macros.all(context).entrySet()) {
            try {
                o.put(e.getKey(), e.getValue());
            } catch (Exception ignored) {
            }
        }
        return new Response(200, "application/json", o.toString());
    }

    /** /api/macro/set?name=N&steps=<URL-encoded JSON array> */
    private Response macroSet(Map<String, String> q) {
        String name = q.get("name");
        String steps = q.get("steps");
        if (name == null || name.isEmpty() || steps == null || steps.isEmpty()) {
            return new Response(400, "application/json", "{\"error\":\"missing_name_or_steps\"}");
        }
        try {
            new JSONArray(steps);
        } catch (Exception e) {
            return new Response(400, "application/json", "{\"error\":\"bad_steps_json\"}");
        }
        Macros.set(context, name, steps);
        return new Response(200, "text/plain", "ok");
    }

    private Response macroDelete(Map<String, String> q) {
        String name = q.get("name");
        if (name == null || name.isEmpty()) {
            return new Response(400, "application/json", "{\"error\":\"missing_name\"}");
        }
        Macros.delete(context, name);
        return new Response(200, "text/plain", "ok");
    }

    /** Список getevent-назначений (в Mappings под кодами 2000+) и статус читателя. */
    private Response geteventList() {
        JSONObject o = new JSONObject();
        try {
            o.put("device", "/dev/input/event0");
            RemapService svc = RemapService.peekInstance() instanceof RemapService
                    ? (RemapService) RemapService.peekInstance() : null;
            o.put("reader_running", svc != null && svc.isGeteventRunning());
            JSONArray arr = new JSONArray();
            for (Map.Entry<Integer, Mappings.Presses> e : Mappings.all(context).entrySet()) {
                int code = e.getKey();
                if (code < RemapService.GETEVENT_BASE) continue;
                JSONObject b = new JSONObject();
                b.put("linux_code", code - RemapService.GETEVENT_BASE);
                b.put("synthetic_keycode", code);
                JSONObject ps = new JSONObject();
                Mappings.Presses p = e.getValue();
                if (p.click != null) ps.put("click", p.click.spec());
                if (p.longPress != null) ps.put("long", p.longPress.spec());
                if (p.doublePress != null) ps.put("double", p.doublePress.spec());
                b.put("presses", ps);
                arr.put(b);
            }
            o.put("bindings", arr);
        } catch (Exception ignored) {
        }
        return new Response(200, "application/json", o.toString());
    }

    /**
     * /api/getevent/set?code=96&press=click&action=OPEN_SETTINGS|app=...|spec=...
     * Назначение пишется в общий Mappings под синтет-кодом 2000+code;
     * запускает getevent-читатель, если ещё не работает.
     */
    private Response geteventSet(Map<String, String> q) {
        String codeStr = q.get("code");
        int linuxCode;
        try {
            linuxCode = Integer.parseInt(codeStr == null ? "" : codeStr.trim());
        } catch (NumberFormatException e) {
            return new Response(400, "application/json", "{\"error\":\"bad_code\"}");
        }
        String pressStr = q.getOrDefault("press", "click");
        Mappings.Press press = "long".equals(pressStr) ? Mappings.Press.LONG
                : "double".equals(pressStr) ? Mappings.Press.DOUBLE : Mappings.Press.CLICK;
        String spec = q.get("action") != null ? q.get("action")
                : q.get("app") != null ? MappingAction.APP_PREFIX + q.get("app")
                : q.get("spec");
        if (spec == null || spec.isEmpty()) {
            return new Response(400, "application/json", "{\"error\":\"missing_spec\"}");
        }
        MappingAction a = MappingAction.parse(spec);
        if (!a.hasEffect()) {
            return new Response(400, "application/json", "{\"error\":\"bad_spec\"}");
        }
        Mappings.put(context, RemapService.GETEVENT_BASE + linuxCode, press, a);
        RemapService svc = RemapService.peekInstance() instanceof RemapService
                ? (RemapService) RemapService.peekInstance() : null;
        if (svc != null) svc.startGeteventIfNeeded();
        return new Response(200, "text/plain", "ok");
    }

    /** /api/getevent/delete?code=96 — снять все виды нажатий этого сканкода. */
    private Response geteventDelete(Map<String, String> q) {
        String codeStr = q.get("code");
        int linuxCode;
        try {
            linuxCode = Integer.parseInt(codeStr == null ? "" : codeStr.trim());
        } catch (NumberFormatException e) {
            return new Response(400, "application/json", "{\"error\":\"bad_code\"}");
        }
        Mappings.removeAll(context, RemapService.GETEVENT_BASE + linuxCode);
        return new Response(200, "text/plain", "ok");
    }

    /** Активные медиа-сессии (доступ через NotificationListener). */
    private Response mediaInfo() {
        JSONArray arr = new JSONArray();
        try {
            android.media.session.MediaSessionManager msm =
                    (android.media.session.MediaSessionManager) context
                            .getSystemService(Context.MEDIA_SESSION_SERVICE);
            android.content.ComponentName cn = new android.content.ComponentName(
                    context, MediaListenerService.class);
            for (android.media.session.MediaController mc : msm.getActiveSessions(cn)) {
                JSONObject o = new JSONObject();
                o.put("package", mc.getPackageName());
                android.media.MediaMetadata md = mc.getMetadata();
                if (md != null) {
                    o.put("title", md.getString(android.media.MediaMetadata.METADATA_KEY_TITLE));
                    o.put("artist", md.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST));
                }
                android.media.session.PlaybackState ps = mc.getPlaybackState();
                o.put("playing", ps != null && ps.getState() == android.media.session.PlaybackState.STATE_PLAYING);
                arr.put(o);
            }
        } catch (SecurityException | IllegalStateException e) {
            JSONObject o = new JSONObject();
            try {
                o.put("error", "listener_not_enabled");
            } catch (Exception ignored) {
            }
            arr.put(o);
        } catch (Exception ignored) {
        }
        return new Response(200, "application/json", arr.toString());
    }

    /**
     * /keyevent?keycode=N[&via=ime] — клавиша: глобальные/медиа/громкость — службой,
     * иначе su input keyevent; без root — IME-мост (работает только при фокусе
     * в поле ввода). via=ime — только мост, без инжекта в систему.
     */
    private Response keyevent(Map<String, String> q) {
        String codeStr = q.get("keycode");
        int keycode;
        try {
            keycode = Integer.parseInt(codeStr == null ? "" : codeStr.trim());
        } catch (NumberFormatException e) {
            return err(400, "bad_keycode");
        }
        boolean forceIme = "ime".equals(q.get("via"));
        // Вид нажатия (action / long / repeat / meta) — через машину действия «Input event».
        if (!forceIme && RemapService.isRunning() && (q.containsKey("action") || q.containsKey("long")
                || q.containsKey("repeat") || q.containsKey("meta"))) {
            KeyEvents k = KeyEvents.parse(keyeventSpec(q, keycode));
            if (k == null) return err(400, "bad_keyevent");
            return k.run(RemapService.peekInstance()) ? new Response(200, "text/plain", "ok")
                    : err(503, "inject_failed");
        }
        if (!forceIme && RemapService.isRunning() && RemapService.performKeycode(context, keycode)) {
            return new Response(200, "text/plain", "ok");
        }
        if (!forceIme) {
            Response r = shellInject("input keyevent " + keycode, "keyevent");
            if (r.status == 503 && ImeBridgeService.sendKey(keycode) == ImeBridgeService.Outcome.SENT) {
                return new Response(200, "text/plain", "ok");
            }
            return r;
        }
        switch (ImeBridgeService.sendKey(keycode)) {
            case SENT:
                return new Response(200, "text/plain", "ok");
            case NO_FOCUS:
                return err(409, "no_focus");
            default:
                return err(503, "ime_not_enabled");
        }
    }

    /** Спека Input event из параметров легаси /keyevent: action=0 DOWN | 1 UP, long, repeat, meta. */
    private static String keyeventSpec(Map<String, String> q, int keycode) {
        StringBuilder sb = new StringBuilder(String.valueOf(keycode));
        if (on(q, "long")) {
            sb.append(",long");
        } else if (q.containsKey("action")) {
            String a = q.get("action").trim();
            if (!"0".equals(a) && !"1".equals(a)) return null;
            sb.append("0".equals(a) ? ",down" : ",up");
        }
        if (q.containsKey("repeat")) sb.append(',').append(q.get("repeat").trim());
        if (q.containsKey("meta")) sb.append(",meta=").append(q.get("meta").trim());
        return sb.toString();
    }

    /** /api/vars — встроенные переменные с живыми значениями и глобальные переменные. */
    private Response varsJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("builtins", new JSONObject(Vars.builtins(context)));
            o.put("globals", new JSONObject(Vars.globals(context)));
        } catch (Exception ignored) {
        }
        return new Response(200, "application/json", o.toString());
    }

    /** /api/var/set?name=&value= — глобальная переменная (имя: буквы, цифры, _). */
    private Response varSet(Map<String, String> q) {
        String name = q.get("name");
        if (name == null || !name.matches("[A-Za-z0-9_]+")) return err(400, "bad_name");
        String value = q.get("value");
        Vars.setGlobal(context, name, value != null ? value : "");
        return varsJson();
    }

    /** /api/var/dyn?name=&source=adb|http&param= — динамический источник глобальной. */
    private Response varDyn(Map<String, String> q) {
        String name = q.get("name");
        if (name == null || !name.matches("[A-Za-z0-9_]+")) return err(400, "bad_name");
        String source = q.get("source");
        String param = q.get("param");
        if (source != null && !source.isEmpty() && param != null && !param.isEmpty()) {
            Vars.setDynSource(context, name, source, param);
            return new Response(200, "application/json",
                    "{\"name\":\"" + name + "\",\"source\":\"" + source
                    + "\",\"param\":\"" + param + "\"}");
        }
        // Без source — удалить динамический источник (переменная становится статической).
        context.getApplicationContext()
                .getSharedPreferences("vars_globals", Context.MODE_PRIVATE)
                .edit().remove("dyn:" + name).apply();
        return new Response(200, "text/plain", "ok");
    }

    /** /api/var/delete?name= — удалить глобальную переменную. */
    private Response varDelete(Map<String, String> q) {
        String name = q.get("name");
        if (name == null || name.isEmpty()) return err(400, "bad_name");
        Vars.deleteGlobal(context, name);
        return varsJson();
    }

    private Response task(Map<String, String> q) {
        String s = q.get("screenState");
        int screenState;
        try {
            screenState = Integer.parseInt(s == null ? "" : s.trim());
        } catch (NumberFormatException e) {
            return new Response(400, "application/json", "{\"error\":\"bad_screenState\"}");
        }
        String key;
        if (screenState == 0) {
            key = String.valueOf(KeyEvent.KEYCODE_SLEEP);
        } else if (screenState == 1) {
            key = String.valueOf(KeyEvent.KEYCODE_WAKEUP);
        } else if (screenState == 2) {
            // tvQA: 2 = toggle (в 3.7 a1(), в 3.10 toggle, см. issue #2).
            android.os.PowerManager pm = (android.os.PowerManager)
                    context.getSystemService(Context.POWER_SERVICE);
            boolean awake = pm != null && pm.isInteractive();
            key = String.valueOf(awake ? KeyEvent.KEYCODE_SLEEP
                    : KeyEvent.KEYCODE_WAKEUP);
        } else {
            return new Response(400, "application/json", "{\"error\":\"bad_screenState\"}");
        }
        return shellInject("input keyevent " + key, "task");
    }

    private String swipeCommand(Map<String, String> q) {
        return "input swipe " + num(q, "x") + " " + num(q, "y") + " " + num(q, "x2")
                + " " + num(q, "y2") + " " + num(q, "dur");
    }

    /**
     * /swipe — совместимость с инжектором tvQA (issue #1).
     * Если задан source=8194 (SOURCE_MOUSE) или action ∈ {7,8,11,12} —
     * инжектим MotionEvent через InjectorDaemon (HOVER_MOVE, BUTTON_PRESS/
     * RELEASE, ACTION_SCROLL), а не «input swipe x y 0 0 0».
     * Иначе — классический тач/swipe: требуем x2/y2/dur, при их отсутствии
     * возвращаем 400, чтобы чужие параметры не вызывали свайп в угол.
     */
    private Response tvqaSwipe(Map<String, String> q) {
        int source = parseIntOr(q.get("source"), 0);
        int action = parseIntOr(q.get("action"), -1);
        boolean mouse = source == 8194 || action == 7 || action == 8
                || action == 11 || action == 12;
        if (mouse) {
            float x = parseFloatOr(q.get("x"), 0f);
            float y = parseFloatOr(q.get("y"), 0f);
            float ax = parseFloatOr(q.get("ax"), 0f);
            float ay = parseFloatOr(q.get("ay"), 0f);
            int button = parseIntOr(q.get("button"), 0);
            String cmd = "TVQA " + action + " " + x + " " + y + " "
                    + ax + " " + ay + " " + button + " " + source;
            final String c = cmd;
            MouseInjector.start(context);
            if (!MouseInjector.alive()) {
                return new Response(503, "text/plain", "injector_down");
            }
            boolean sent = MouseInjector.send(c);
            return new Response(sent ? 200 : 503, "text/plain",
                    sent ? "ok" : "injector_down");
        }
        // Тач-режим: без x2/y2/dur не инжектим (иначе свайп в (0,0) + клик).
        if (q.get("x2") == null || q.get("y2") == null || q.get("dur") == null) {
            return err(400, "missing_x2_y2_dur");
        }
        return shellInject(swipeCommand(q), "swipe");
    }

    private static int parseIntOr(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static float parseFloatOr(String s, float def) {
        try {
            return Float.parseFloat(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    /**
     * /text?text=… — ввод в сфокусированное поле. IME-мост (полный юникод; на
     * root-боксах при необходимости сам становится текущим методом ввода и
     * возвращается обратно), без него — su input text (только ASCII).
     * 409 no_focus — мост активен, но поле ввода не в фокусе.
     */
    private Response text(Map<String, String> q) {
        String t = q.get("text");
        if (t == null || t.isEmpty()) {
            return err(400, "missing_text");
        }
        switch (ImeBridgeService.typeText(context, t)) {
            case SENT:
                return new Response(200, "text/plain", "ok");
            case NO_FOCUS:
                return err(409, "no_focus");
            default:
                break;
        }
        if (Shell.isAscii(t) && Shell.inputText(t)) {
            return new Response(200, "text/plain", "ok");
        }
        return new Response(503, "application/json",
                "{\"error\":\"ime_not_enabled\",\"detail\":\""
                        + (Shell.isAscii(t) ? "no_root" : "unicode_needs_ime") + "\"}");
    }

    /** Состояние IME-моста: id, текущий метод ввода, можно ли переключать (root). */
    private Response imeInfo() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", ImeBridgeService.id(context));
            o.put("current", ImeBridgeService.currentId(context));
            o.put("is_current", ImeBridgeService.isCurrent(context));
            o.put("enabled", ImeBridgeService.isEnabled(context));
            o.put("bound", ImeBridgeService.instance != null);
            o.put("root", Shell.available(context));
        } catch (Exception ignored) {
        }
        return new Response(200, "application/json", o.toString());
    }

    /** /api/ime/set?current=1 — мост становится текущим методом ввода; 0 — вернуть прежний. */
    private Response imeSet(Map<String, String> q) {
        boolean on = "1".equals(q.getOrDefault("current", ""));
        if (!"0".equals(q.getOrDefault("current", "")) && !on) {
            return err(400, "bad_current");
        }
        if (!Shell.available(context)) {
            return err(503, "no_root");
        }
        return (on ? ImeBridgeService.select(context) : ImeBridgeService.release(context))
                ? new Response(200, "text/plain", "ok")
                : err(500, "ime_switch_failed");
    }

    /**
     * /mouse — режим курсора: state=1|0|toggle (без параметра — переключить);
     * x,y — абсолютная позиция, dx,dy — сдвиг в px (курсор включается сам);
     * click=1 — тап, click=long — долгий клик; swipe=up|down|left|right — свайп от курсора.
     */
    private Response mouse(Map<String, String> q) {
        if (RemapService.peek() == null) return err(503, "service_not_running");
        String state = q.get("state");
        if (state != null) {
            if ("toggle".equals(state)) RemapService.mouseSet(null, false);
            else if ("0".equals(state) || "1".equals(state)) RemapService.mouseSet("1".equals(state), false);
            else return err(400, "bad_state");
        }
        String swipe = q.get("swipe");
        if (swipe != null) {
            int fx = "left".equals(swipe) ? -1 : "right".equals(swipe) ? 1 : 0;
            int fy = "up".equals(swipe) ? -1 : "down".equals(swipe) ? 1 : 0;
            if (fx == 0 && fy == 0) return err(400, "bad_swipe");
            RemapService.mouseSwipe(fx, fy);
        }
        String click = q.get("click");
        Float x = fnum(q, "x"), y = fnum(q, "y"), dx = fnum(q, "dx"), dy = fnum(q, "dy");
        if (click != null) {
            if (!"1".equals(click) && !"long".equals(click)) return err(400, "bad_click");
            RemapService.mouseClick("long".equals(click), x, y);
        } else if (x != null || y != null || dx != null || dy != null) {
            RemapService.mouseMove(x, y, dx, dy);
        }
        return mouseInfo();
    }

    /** /touch?x=&y=[&long=1] — тап (long — долгий клик) по координатам, без режима мыши. */
    private Response touch(Map<String, String> q) {
        Float x = fnum(q, "x"), y = fnum(q, "y");
        if (x == null || y == null || x < 0 || y < 0) return err(400, "bad_coordinates");
        if (RemapService.peek() == null) return err(503, "service_not_running");
        Float x2 = fnum(q, "x2"), y2 = fnum(q, "y2");
        if (x2 != null && y2 != null) {
            int dur = 120;
            try {
                if (q.get("dur") != null) dur = Integer.parseInt(q.get("dur").trim());
            } catch (NumberFormatException e) {
                return err(400, "bad_number");
            }
            RemapService.touchSwipe(x, y, x2, y2, dur);
            return new Response(200, "text/plain", "ok");
        }
        RemapService.touch(x, y, "1".equals(q.get("long")));
        return new Response(200, "text/plain", "ok");
    }

    private Response mouseInfo() {
        RemapService svc = RemapService.peek();
        return new Response(200, "application/json",
                (svc != null ? svc.mouseInfo() : MouseMode.settingsJson(context)).toString());
    }

    /** /api/mouse-settings — чтение и запись настроек режима мыши (ключи — как в /api/mouse-info). */
    private Response mouseSettings(Map<String, String> q) {
        SharedPreferences p = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        String input = q.get("input");
        if (input != null) {
            if (!"auto".equals(input) && !"gestures".equals(input)
                    && !"shell".equals(input) && !"adb".equals(input)) {
                return err(400, "bad_input");
            }
            p.edit().putString(MouseMode.PREF_INPUT, input).apply();
        }
        try {
            if (q.containsKey("arrow")) p.edit().putBoolean(MouseMode.PREF_ARROW, on(q, "arrow")).apply();
            if (q.containsKey("accel")) p.edit().putBoolean(MouseMode.PREF_ACCEL, on(q, "accel")).apply();
            if (q.containsKey("invert")) p.edit().putBoolean(MouseMode.PREF_INVERT, on(q, "invert")).apply();
            if (q.containsKey("swipe_double")) {
                p.edit().putBoolean(MouseMode.PREF_SWIPE_DOUBLE, on(q, "swipe_double")).apply();
            }
            if (q.containsKey("edge_swipe")) p.edit().putBoolean(MouseMode.PREF_EDGE, on(q, "edge_swipe")).apply();
            if (q.containsKey("close_launch")) {
                p.edit().putBoolean(MouseMode.PREF_CLOSE_LAUNCH, on(q, "close_launch")).apply();
            }
            if (q.containsKey("after_power")) {
                p.edit().putBoolean(MouseMode.PREF_AFTER_POWER, on(q, "after_power")).apply();
            }
            if (q.containsKey("speed")) p.edit().putInt(MouseMode.PREF_SPEED, range(q, "speed", 1, 10)).apply();
            if (q.containsKey("step")) p.edit().putInt(MouseMode.PREF_STEP, range(q, "step", 5, 80)).apply();
            if (q.containsKey("edge_threshold")) {
                p.edit().putInt(MouseMode.PREF_EDGE_THRESHOLD, range(q, "edge_threshold", 1, 20)).apply();
            }
            if (q.containsKey("swipe_ms")) {
                p.edit().putInt(MouseMode.PREF_SWIPE_MS, range(q, "swipe_ms", 50, 200)).apply();
            }
        } catch (NumberFormatException e) {
            return err(400, "bad_number");
        }
        return mouseInfo();
    }

    private static final Map<String, Mappings.Press> KINDS = new java.util.HashMap<>();

    static {
        KINDS.put("click", Mappings.Press.CLICK);
        KINDS.put("long", Mappings.Press.LONG);
        KINDS.put("double", Mappings.Press.DOUBLE);
    }

    /** /api/menus — все кастомные меню. */
    private Response menusJson() {
        JSONObject o = new JSONObject();
        for (Map.Entry<String, org.json.JSONObject> e : Menus.all(context).entrySet()) {
            try {
                o.put(e.getKey(), e.getValue());
            } catch (Exception ignored) {
            }
        }
        return new Response(200, "application/json", o.toString());
    }

    /**
     * /api/menu/set?name=&title=&vertical=0|1&items=["SPEC",…] — сохранить меню.
     * Без items правятся только заголовок/ориентация.
     */
    private Response menuSet(Map<String, String> q) {
        String name = q.get("name");
        if (name == null || !name.matches("[A-Za-z0-9_-]{1,64}")) return err(400, "bad_name");
        org.json.JSONObject menu = Menus.get(context, name);
        if (menu == null) menu = Menus.build("", true, null);
        try {
            if (q.containsKey("title")) menu.put("t", q.get("title"));
            if (q.containsKey("vertical")) menu.put("v", on(q, "vertical") ? 1 : 0);
            if (q.containsKey("items")) {
                menu.put("i", new org.json.JSONArray(q.get("items")));
            }
        } catch (Exception e) {
            return err(400, "bad_items");
        }
        Menus.put(context, name, menu);
        return new Response(200, "text/plain", "ok");
    }

    /** /api/menu/delete?name= — удалить меню. */
    private Response menuDelete(Map<String, String> q) {
        String name = q.get("name");
        if (name == null || name.isEmpty()) return err(400, "bad_name");
        Menus.delete(context, name);
        return new Response(200, "text/plain", "ok");
    }

    /** /toast?text= — тост на главном потоке. */
    private Response toast(Map<String, String> q) {
        String text = q.get("text");
        if (text == null || text.isEmpty()) return err(400, "missing_text");
        RemapService.callMainToast(text);
        return new Response(200, "text/plain", "ok");
    }

    /** /intent?a=&p=&d=&e={json} — интент; исполнение — как у действия INTENT:. */
    private Response intent(Map<String, String> q) {
        String action = q.get("a");
        if (action == null || action.isEmpty()) return err(400, "missing_action");
        JSONObject extras = null;
        if (q.containsKey("e")) {
            try {
                extras = new JSONObject(q.get("e"));
            } catch (Exception e) {
                return err(400, "bad_extras");
            }
        }
        JSONObject spec = new JSONObject();
        try {
            spec.put("a", action);
            if (q.containsKey("p")) spec.put("p", q.get("p"));
            if (q.containsKey("d")) spec.put("d", q.get("d"));
            if (extras != null) spec.put("e", extras);
        } catch (Exception ignored) {
        }
        Intent i = MappingAction.launchIntentForSpec(spec);
        if (i == null) return err(400, "bad_intent");
        if (RemapService.isRunning()) {
            RemapService.launchIntent(i);
            return new Response(200, "text/plain", "ok");
        }
        if (!Shell.launchIntent(context, i)) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                context.startActivity(i);
            } catch (Exception e) {
                return err(503, "launch_failed");
            }
        }
        return new Response(200, "text/plain", "ok");
    }

    /** /adb?cmd= — shell от root (su); stdout в ответе. Осторожно: это полный shell. */
    private Response adb(Map<String, String> q) {
        String cmd = q.get("cmd");
        if (cmd == null || cmd.isEmpty()) return err(400, "missing_cmd");
        String out = Shell.suOut(cmd);
        if (out == null) return err(503, "shell_failed");
        return new Response(200, "text/plain", out);
    }

    private static boolean on(Map<String, String> q, String k) {
        return "1".equals(q.get(k)) || "true".equals(q.get(k));
    }

    /** Число из диапазона; иначе NumberFormatException. */
    private static int range(Map<String, String> q, String k, int min, int max) {
        int v = Integer.parseInt(q.get(k).trim());
        if (v < min || v > max) throw new NumberFormatException(k);
        return v;
    }

    /** Число с плавающей точкой; отсутствующее или битое — null. */
    private static Float fnum(Map<String, String> q, String k) {
        String v = q.get(k);
        if (v == null || v.isEmpty()) return null;
        try {
            return Float.parseFloat(v);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Response err(int status, String code) {
        return new Response(status, "application/json",
                "{\"error\":\"" + code + "\",\"origin\":\"tvqagpl\"}");
    }

    /** /screenshot — PNG текущего экрана в теле ответа (su screencap). */
    private Response screenshot() {
        byte[] png = Shell.screencap();
        if (png == null) {
            return new Response(503, "application/json", "{\"error\":\"no_root\"}");
        }
        return Response.binary(200, "image/png", png);
    }

    private static String num(Map<String, String> q, String k) {
        String v = q.get(k);
        return v == null || v.isEmpty() ? "0" : v;
    }

    /** Инжект командой оболочки: требуется root-adb/su на боксе. */
    private Response shellInject(String command, String what) {
        if (Shell.su(command)) return new Response(200, "text/plain", "ok");
        return new Response(503, "application/json",
                "{\"error\":\"no_root\",\"detail\":\"" + what + "\"}");
    }

    private void respond(Socket socket, Response r) throws Exception {
        byte[] bytes = r.bytes != null ? r.bytes
                : (r.body == null ? "" : r.body).getBytes(StandardCharsets.UTF_8);
        OutputStream out = socket.getOutputStream();
        String charsetSuffix = r.bytes != null ? "" : "; charset=utf-8";
        String head = "HTTP/1.1 " + r.status + " " + reason(r.status) + "\r\n"
                + "Content-Type: " + r.contentType + charsetSuffix + "\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "X-App: tvQaGPL\r\n"
                + "Server: tvQaGPL\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.flush();
    }

    private static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 400: return "Bad Request";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 409: return "Conflict";
            case 503: return "Service Unavailable";
            default: return "Internal Server Error";
        }
    }

    /** Ответ HTTP: статус, тип и тело (текст или байты). */
    private static final class Response {
        final int status;
        final String contentType;
        final String body;
        final byte[] bytes;

        static Response binary(int status, String contentType, byte[] bytes) {
            return new Response(status, contentType, null, bytes);
        }

        Response(int status, String contentType, String body) {
            this(status, contentType, body, null);
        }

        private Response(int status, String contentType, String body, byte[] bytes) {
            this.status = status;
            this.contentType = contentType;
            this.body = body;
            this.bytes = bytes;
        }
    }

    /** Хелпер версии (BuildConfig отключён). */
    private static final class BuildVersion {
        static String get(Context c) {
            try {
                return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            } catch (Exception e) {
                return "?";
            }
        }
    }
}
