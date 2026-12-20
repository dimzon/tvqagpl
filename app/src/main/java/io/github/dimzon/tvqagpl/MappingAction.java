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
 * {a:action, p:package, d:data, e:{key:value}} — payload-виды кодируются
 * URLEncoder, чтобы не конфликтовать с разделителем спеки.
 */
public final class MappingAction {
    public static final String APP_PREFIX = "APP:";
    public static final String MACRO_PREFIX = "MACRO:";
    public static final String ADB_PREFIX = "ADB:";
    public static final String TCP_PREFIX = "TCP:";
    public static final String INTENT_PREFIX = "INTENT:";

    /** Сеть (TCP/долгий ADB) — только с фонового потока. */
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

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

    private MappingAction(Action action, String appPackage, String macroName,
            String adbCommand, String tcpTarget, String tcpPayload, JSONObject intentSpec) {
        this.action = action;
        this.appPackage = appPackage;
        this.macroName = macroName;
        this.adbCommand = adbCommand;
        this.tcpTarget = tcpTarget;
        this.tcpPayload = tcpPayload;
        this.intentSpec = intentSpec;
    }

    public static MappingAction of(Action action) {
        return new MappingAction(action, null, null, null, null, null, null);
    }

    public static MappingAction app(String packageName) {
        return new MappingAction(null, packageName, null, null, null, null, null);
    }

    public static MappingAction macro(String name) {
        return new MappingAction(null, null, name, null, null, null, null);
    }

    public static MappingAction adb(String command) {
        return new MappingAction(null, null, null, command, null, null, null);
    }

    public static MappingAction tcp(String target, String payload) {
        return new MappingAction(null, null, null, null, target, payload, null);
    }

    public static MappingAction intent(JSONObject spec) {
        return new MappingAction(null, null, null, null, null, null, spec);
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
        return of(Action.parse(spec));
    }

    /** Строка-спека для сохранения. */
    public String spec() {
        if (appPackage != null) return APP_PREFIX + appPackage;
        if (macroName != null) return MACRO_PREFIX + macroName;
        if (adbCommand != null) return ADB_PREFIX + enc(adbCommand);
        if (tcpTarget != null) return TCP_PREFIX + enc(tcpTarget + "\n" + tcpPayload);
        if (intentSpec != null) return INTENT_PREFIX + enc(intentSpec.toString());
        return action.name();
    }

    /** Человекочитаемое название (для редактора и лога). */
    public String title(android.content.Context c) {
        if (action != null) return action.title();
        if (macroName != null) return "Макрос: " + macroName;
        if (adbCommand != null) return "ADB: " + adbCommand;
        if (tcpTarget != null) return "TCP: " + tcpTarget;
        if (intentSpec != null) return "Intent: " + intentSpec.optString("a", "?");
        return "Приложение: " + AppLauncher.labelOf(c, appPackage);
    }

    /** Содержательное ли это действие (для валидации API). */
    public boolean hasEffect() {
        return action != null && action != Action.NONE
                || appPackage != null || macroName != null
                || adbCommand != null || tcpTarget != null || intentSpec != null;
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
        if (adbCommand != null) {
            Shell.su(adbCommand);
            return;
        }
        if (tcpTarget != null) {
            final String target = tcpTarget;
            final String payload = tcpPayload;
            IO.execute(() -> sendTcp(target, payload));
            return;
        }
        if (intentSpec != null) {
            RemapService.launch(svc, intentFromSpec(intentSpec));
            return;
        }
        Intent launch = AppLauncher.launchIntentForPackage(svc, appPackage);
        if (launch != null) RemapService.launch(svc, launch);
    }

    /** TCP-команда: сырые байты payload в сокет (строка → UTF-8). */
    private static void sendTcp(String target, String payload) {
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

    /** Intent по JSON-спеке {a,p,d,e}. */
    private static Intent intentFromSpec(JSONObject o) {
        Intent i = new Intent(o.optString("a", null));
        String p = o.optString("p", null);
        if (p != null && !p.isEmpty()) i.setPackage(p);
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
