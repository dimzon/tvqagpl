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
import android.content.Intent;
import android.net.Uri;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.Iterator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Назначаемое действие: безликое {@link Action}, запуск приложения
 * («APP:<package>»), макрос («MACRO:<имя>») или интеграция:
 * «ADB:<команда>» (su sh), «TCP:<host:port>\n<payload>», «INTENT:<json>»
 * {a:action, p:package, d:data, e:{key:value}}, «TAP:[заголовок|]x,y[,long]» — тап
 * по экрану, «KEY:[host[:port]|]код[,вид][,повторы][,alt|ctrl|shift|meta]» —
 * input event, «HTTP:» + строки {метод, URL, заголовки, тело} — исходящий запрос.
 * Payload-виды кодируются URLEncoder, чтобы не конфликтовать с разделителем спеки;
 * в тексте ADB/TCP/KEY/HTTP подставляются {переменные} ({@link Vars}).
 */
public final class MappingAction {
    public static final String APP_PREFIX = "APP:";
    public static final String MACRO_PREFIX = "MACRO:";
    public static final String MENU_PREFIX = "MENU:";
    /** Именованное действие из реестра CustomActions («ACT:<имя>»). */
    public static final String ACT_PREFIX = "ACT:";
    /** Веб-виджет («WW:<url>»). */
    public static final String WEB_WIDGET_PREFIX = "WW:";
    /** АФР («AFR:<режим экрана>», например AFR:1080p-24hz). */
    public static final String AFR_PREFIX = "AFR:";
    /** Эмуляция кнопки. */
    public static final String EMU_PREFIX = "EMU:";
    public static final String ADB_PREFIX = "ADB:";
    public static final String TCP_PREFIX = "TCP:";
    public static final String INTENT_PREFIX = "INTENT:";
    public static final String TAP_PREFIX = "TAP:";
    public static final String KEY_PREFIX = "KEY:";
    public static final String HTTP_PREFIX = "HTTP:";

    /** Сеть, HTTP, инжект с паузами — только с фонового потока. */
    static final ExecutorService IO = Executors.newSingleThreadExecutor();

    /** Безликое действие; null для остальных видов. */
    public final Action action;
    /** Пакет приложения; null для прочих. */
    public final String appPackage;
    /** Имя макроса; null для прочих. */
    public final String macroName;
    /** Команда оболочки для вида ADB; null для прочих. */
    public final String adbCommand;
    /** host:port для вида TCP; null для прочих. */
    public final String tcpTarget;
    /** Полезная нагрузка TCP (без завершающего \n); null для прочих. */
    public final String tcpPayload;
    /** JSON-описание интента для вида INTENT; null для прочих. */
    public final JSONObject intentSpec;
    /** Тап по экрану: {x, y, долгий (0/1)}; null для прочих видов. */
    public final int[] tap;
    /** Заголовок тапа для списков; null — стандартный. */
    public final String tapTitle;
    /** Input event; null для прочих видов. */
    public final KeyEvents key;
    /** HTTP-запрос; null для прочих видов. */
    public final HttpReq http;
    /** Имя кастомного меню; null для прочих видов. */
    public final String menuName;
    /** Имя именованного действия из реестра; null для прочих видов. */
    public final String actName;
    /** Режим экрана для АФР; null для прочих видов. */
    public final String afrMode;
    /** Спека эмуляции кнопки; null для прочих видов. */
    public final String emuSpec;
    /** URL веб-виджета; null для прочих видов. */
    public final String webUrl;

    private MappingAction(Action action, String appPackage, String macroName,
            String adbCommand, String tcpTarget, String tcpPayload, JSONObject intentSpec,
            int[] tap, String tapTitle, KeyEvents key, HttpReq http, String menuName,
            String actName, String webUrl, String afrMode, String emuSpec) {
        this.action = action;
        this.appPackage = appPackage;
        this.macroName = macroName;
        this.adbCommand = adbCommand;
        this.tcpTarget = tcpTarget;
        this.tcpPayload = tcpPayload;
        this.intentSpec = intentSpec;
        this.tap = tap;
        this.tapTitle = tapTitle;
        this.key = key;
        this.http = http;
        this.menuName = menuName;
        this.actName = actName;
        this.webUrl = webUrl;
        this.afrMode = afrMode;
        this.emuSpec = emuSpec;
    }

    /** Виды без дополнительного разбора. */
    private static MappingAction plain(Action action, String appPackage, String macroName,
            String adbCommand, String tcpTarget, String tcpPayload, JSONObject intentSpec) {
        return new MappingAction(action, appPackage, macroName, adbCommand, tcpTarget, tcpPayload,
                intentSpec, null, null, null, null, null, null, null, null, null);
    }

    /** Кастомное меню. */
    public static MappingAction menu(String name) {
        return name == null || name.isEmpty() ? of(Action.NONE)
                : new MappingAction(null, null, null, null, null, null, null, null, null, null, null, name, null, null, null, null);
    }

    /** Именованное действие из реестра CustomActions. */
    public static MappingAction act(String name) {
        return name == null || name.isEmpty() ? of(Action.NONE)
                : new MappingAction(null, null, null, null, null, null, null, null, null, null, null, null, name, null, null, null);
    }

    /** Веб-виджет: оверлей WebView с URL. */
    public static MappingAction webWidget(String url) {
        return url == null || url.isEmpty() ? of(Action.NONE)
                : new MappingAction(null, null, null, null, null, null, null, null, null, null, null, null, null, url, null, null);
    }

    /** АФР: переключить режим экрана через UI настроек (см. Afr). */
    public static MappingAction afr(String mode) {
        return mode == null || mode.isEmpty() ? of(Action.NONE)
                : new MappingAction(null, null, null, null, null, null, null, null, null, null, null, null, null, null, mode, null);
    }

    /** Эмуляция кнопки (см. Emu). */
    public static MappingAction emu(String spec) {
        return spec == null || spec.isEmpty() ? of(Action.NONE)
                : new MappingAction(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, spec);
    }

    public static MappingAction tap(String title, int x, int y, boolean longClick) {
        return new MappingAction(null, null, null, null, null, null, null,
                new int[]{x, y, longClick ? 1 : 0}, title == null || title.isEmpty() ? null : title,
                null, null, null, null, null, null, null);
    }

    public static MappingAction key(KeyEvents k) {
        return k == null ? of(Action.NONE)
                : new MappingAction(null, null, null, null, null, null, null,
                null, null, k, null, null, null, null, null, null);
    }

    public static MappingAction http(HttpReq r) {
        return r == null ? of(Action.NONE)
                : new MappingAction(null, null, null, null, null, null, null,
                null, null, null, r, null, null, null, null, null);
    }

    public static MappingAction of(Action action) {
        return plain(action, null, null, null, null, null, null);
    }

    public static MappingAction app(String packageName) {
        return plain(null, packageName, null, null, null, null, null);
    }

    public static MappingAction macro(String name) {
        return plain(null, null, name, null, null, null, null);
    }

    public static MappingAction adb(String command) {
        return plain(null, null, null, command, null, null, null);
    }

    public static MappingAction tcp(String target, String payload) {
        return plain(null, null, null, null, target, payload, null);
    }

    public static MappingAction intent(JSONObject spec) {
        return plain(null, null, null, null, null, null, spec);
    }

        private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static String dec(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    /** Разбор спеки; неизвестные имена читаются как NONE. */
    public static MappingAction parse(String spec) {
        if (spec == null || spec.isEmpty()) return of(Action.NONE);
        if (spec.startsWith(APP_PREFIX)) return app(spec.substring(APP_PREFIX.length()));
        if (spec.startsWith(MACRO_PREFIX)) return macro(spec.substring(MACRO_PREFIX.length()));
        if (spec.startsWith(ACT_PREFIX)) return act(dec(spec.substring(ACT_PREFIX.length())));
        if (spec.startsWith(AFR_PREFIX)) return afr(dec(spec.substring(AFR_PREFIX.length())));
        if (spec.startsWith(EMU_PREFIX)) return emu(dec(spec.substring(EMU_PREFIX.length())));
        if (spec.startsWith(WEB_WIDGET_PREFIX)) {
            return webWidget(dec(spec.substring(WEB_WIDGET_PREFIX.length())));
        }
        if (spec.startsWith(MENU_PREFIX)) return menu(dec(spec.substring(MENU_PREFIX.length())));
        if (spec.startsWith(ADB_PREFIX)) return adb(dec(spec.substring(ADB_PREFIX.length())));
        if (spec.startsWith(TCP_PREFIX)) {
            String[] parts = dec(spec.substring(TCP_PREFIX.length())).split("\n", 2);
            return tcp(parts[0], parts.length > 1 ? parts[1] : "");
        }
        if (spec.startsWith(INTENT_PREFIX)) {
            try {
                return intent(new JSONObject(dec(spec.substring(INTENT_PREFIX.length()))));
            } catch (Exception e) {
                return of(Action.NONE);
            }
        }
        if (spec.startsWith(TAP_PREFIX)) {
            return parseTap(dec(spec.substring(TAP_PREFIX.length())));
        }
        if (spec.startsWith(KEY_PREFIX)) return key(KeyEvents.parse(dec(spec.substring(KEY_PREFIX.length()))));
        if (spec.startsWith(HTTP_PREFIX)) return http(HttpReq.parse(dec(spec.substring(HTTP_PREFIX.length()))));
        return of(Action.parse(spec));
    }

    /** Тап: «[заголовок|]x,y[,long]». */
    private static MappingAction parseTap(String payload) {
        String title = null;
        int bar = payload.indexOf('|');
        if (bar >= 0) {
            title = payload.substring(0, bar).trim();
            payload = payload.substring(bar + 1);
        }
        String[] p = payload.trim().split(",");
        if (p.length < 2) return of(Action.NONE);
        try {
            int x = Integer.parseInt(p[0].trim());
            int y = Integer.parseInt(p[1].trim());
            boolean longClick = p.length > 2 && ("long".equals(p[2].trim()) || "1".equals(p[2].trim()));
            return tap(title, x, y, longClick);
        } catch (NumberFormatException e) {
            return of(Action.NONE);
        }
    }

    /** Строка-спека для сохранения. */
    public String spec() {
        if (appPackage != null) return APP_PREFIX + appPackage;
        if (macroName != null) return MACRO_PREFIX + macroName;
        if (menuName != null) return MENU_PREFIX + enc(menuName);
        if (actName != null) return ACT_PREFIX + enc(actName);
        if (webUrl != null) return WEB_WIDGET_PREFIX + enc(webUrl);
        if (afrMode != null) return AFR_PREFIX + enc(afrMode);
        if (emuSpec != null) return EMU_PREFIX + enc(emuSpec);
        if (adbCommand != null) return ADB_PREFIX + enc(adbCommand);
        if (tcpTarget != null) return TCP_PREFIX + enc(tcpTarget + "\n" + tcpPayload);
        if (intentSpec != null) return INTENT_PREFIX + enc(intentSpec.toString());
        if (tap != null) {
            return TAP_PREFIX + enc((tapTitle != null ? tapTitle + "|" : "") + tap[0] + "," + tap[1]
                    + (tap[2] != 0 ? ",long" : ""));
        }
        if (key != null) return KEY_PREFIX + enc(key.spec());
        if (http != null) return HTTP_PREFIX + enc(http.spec());
        return action.name();
    }

    /** Человекочитаемое название (для редактора и лога). */
    public String title(android.content.Context c) {
        if (action != null) return action.title();
        if (macroName != null) return "Макрос: " + macroName;
        if (actName != null) {
            String inner = CustomActions.get(c, actName);
            return "Действие: " + actName
                    + (inner != null ? " (" + parse(inner).title(c) + ")" : "");
        }
        if (webUrl != null) return "Веб-виджет: " + webUrl;
        if (afrMode != null) return "АФР: " + afrMode;
        if (emuSpec != null) return "Эмуляция: " + emuSpec;
        if (menuName != null) return "Меню: " + menuName;
        if (adbCommand != null) return "ADB: " + adbCommand;
        if (tcpTarget != null) return "TCP: " + tcpTarget;
        if (intentSpec != null) return "Intent: " + intentSpec.optString("a", "?");
        if (tap != null) {
            return tapTitle != null ? tapTitle
                    : "Тап: " + tap[0] + ", " + tap[1] + (tap[2] != 0 ? " (долгий)" : "");
        }
        if (key != null) return key.title();
        if (http != null) return http.title();
        return "Приложение: " + AppLauncher.labelOf(c, appPackage);
    }

    /** Содержательное ли это действие (для валидации API). */
    public boolean hasEffect() {
        return action != null && action != Action.NONE
                || appPackage != null || macroName != null
                || adbCommand != null || tcpTarget != null || intentSpec != null
                || tap != null || key != null || http != null || menuName != null
                || actName != null || webUrl != null || afrMode != null || emuSpec != null;
    }

    /** Выполняет действие силами службы спецвозможностей. */
    public void perform(AccessibilityService svc) {
        if (action != null) {
            action.apply(svc);
            return;
        }
        if (macroName != null) {
            Macros.run(svc, macroName);
            return;
        }
        if (menuName != null) {
            if (svc instanceof RemapService) ((RemapService) svc).showMenu(menuName);
            return;
        }
        if (actName != null) {
            String inner = CustomActions.get(svc, actName);
            // Ссылку на саму себя не раскрываем — защита от зацикливания.
            if (inner != null && !inner.equals(ACT_PREFIX + enc(actName))) {
                parse(inner).perform(svc);
            }
            return;
        }
        if (webUrl != null) {
            if (svc instanceof RemapService) ((RemapService) svc).showWebWidget(webUrl);
            return;
        }
        if (afrMode != null) {
            Afr.run(svc, afrMode);
            return;
        }
        if (emuSpec != null) {
            Emu.press(svc, emuSpec);
            return;
        }
        if (adbCommand != null) {
            Shell.su(Vars.expand(svc, adbCommand));
            return;
        }
        if (tcpTarget != null) {
            final String target = Vars.expand(svc, tcpTarget);
            final String payload = Vars.expand(svc, tcpPayload);
            IO.execute(() -> sendTcp(target, payload));
            return;
        }
        if (intentSpec != null) {
            RemapService.launch(svc, intentFromSpec(intentSpec));
            return;
        }
        if (tap != null) {
            RemapService.touch(tap[0], tap[1], tap[2] != 0);
            return;
        }
        if (key != null) {
            key.run(svc);
            return;
        }
        if (http != null) {
            http.run(svc);
            return;
        }
        Intent launch = AppLauncher.launchIntentForPackage(svc, appPackage);
        if (launch != null) RemapService.launch(svc, launch);
    }

    /** Intent по JSON-спеке {a,p,d,e,n} — общий для действия INTENT: и /intent. */
    public static Intent launchIntentForSpec(JSONObject o) {
        if (o == null) return null;
        boolean hasAction = o.optString("a", null) != null;
        boolean hasComponent = o.optString("p", null) != null && o.optString("n", null) != null;
        if (!hasAction && !hasComponent) return null;
        return intentFromSpec(o);
    }

    /** Раскрыть TCP-спеку (после TCP:) в «host:port
payload». */
    static String tcpSpecOf(String fullSpec) {
        String spec = dec(fullSpec.substring(TCP_PREFIX.length()));
        String[] parts = spec.split("\\n", 2);
        return parts[0] + (parts.length > 1 ? "\\n" + parts[1] : "\\n");
    }

    /** Раскрыть HTTP-спеку (после HTTP:). */
    static String httpSpecOf(String fullSpec) {
        return dec(fullSpec.substring(HTTP_PREFIX.length()));
    }

    /** TCP-команда: сырые байты payload в сокет (строка → UTF-8). */
    static void sendTcp(String target, String payload) {
        int colon = target.lastIndexOf(':');
        if (colon <= 0) return;
        try {
            Socket s = new Socket(target.substring(0, colon),
                    Integer.parseInt(target.substring(colon + 1)));
            s.setSoTimeout(3000);
            OutputStream out = s.getOutputStream();
            out.write(payload.getBytes("UTF-8"));
            out.flush();
            s.close();
        } catch (Exception ignored) {
            // Сетевая интеграция может быть недоступна — действие просто не сработало.
        }
    }

    /**
     * Intent по JSON-спеке {a,p,d,e,n}: a — action, p — пакет, d — data,
     * n — класс (компонент: открывает и non-exported activity, am start идёт
     * от root/shell), e — строковые extras {ключ:значение}. Достаточно «p»+«n»
     * без action (запуск конкретного activity).
     */
    private static Intent intentFromSpec(JSONObject o) {
        String action = o.optString("a", null);
        Intent i = new Intent(action);
        String p = o.optString("p", null);
        if (p != null && !p.isEmpty()) i.setPackage(p);
        String n = o.optString("n", null);
        if (n != null && !n.isEmpty() && p != null && !p.isEmpty()) {
            i.setClassName(p, n.startsWith(".") ? p + n : n);
        }
        String d = o.optString("d", null);
        if (d != null && !d.isEmpty()) i.setData(Uri.parse(d));
        JSONObject e = o.optJSONObject("e");
        if (e != null) {
            for (Iterator<String> it = e.keys(); it.hasNext(); ) {
                String key = it.next();
                i.putExtra(key, String.valueOf(e.opt(key)));
            }
        }
        return i;
    }
}
