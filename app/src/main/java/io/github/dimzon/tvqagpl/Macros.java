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
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Макросы: именованные последовательности действий с паузами.
 * Шаг (JSON): {"action":"<Action name>"} | {"app":"<package>"} | {"sleep":мс}.
 * Хранение: prefs "macros", ключ macro:<имя> → JSON-массив шагов.
 * Формат спеки действия «MACRO:<имя>» — см. MappingAction.parse.
 */
public final class Macros {
    private static final String PREFS = "macros";
    private static final String PREFIX = "macro:";
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());

    private Macros() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Сохраняет макрос (steps — JSON-массив шагов). */
    public static void set(Context c, String name, String stepsJson) {
        prefs(c).edit().putString(PREFIX + name, stepsJson).apply();
    }

    /** Удаляет макрос. */
    public static void delete(Context c, String name) {
        prefs(c).edit().remove(PREFIX + name).apply();
    }

    public static boolean exists(Context c, String name) {
        return prefs(c).contains(PREFIX + name);
    }

    /** Все имена макросов. */
    public static Map<String, String> all(Context c) {
        Map<String, ?> all = prefs(c).getAll();
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            if (e.getKey().startsWith(PREFIX) && e.getValue() instanceof String)
                out.put(e.getKey().substring(PREFIX.length()), (String) e.getValue());
        }
        return out;
    }

    /**
     * Выполняет макрос по имени: шаги — action/app/sleep; межшаговая пауза 300 мс.
     * Вызывать с главного потока (шаги идут через handler.postDelayed).
     */
    public static void run(AccessibilityService svc, String name) {
        Context c = svc;
        String stepsJson = prefs(c).getString(PREFIX + name, null);
        if (stepsJson == null) return;
        try {
            JSONArray steps = new JSONArray(stepsJson);
            Vars.localClear();
            runStep(c, svc, new JSONArray(), steps, 0);
        } catch (Exception ignored) {
            // Битый JSON макроса — молча прекращаем.
        }
    }

    /**
     * Шаги макроса: sleep / spec / action / app, set (переменные) и
     * if (условие с then/else-массивами). Дальнейшие шаги всегда уходят
     * через HANDLER.postDelayed — шаги не блокируют главный поток.
     */
    private static void runStep(Context c, AccessibilityService svc,
            JSONArray locals, JSONArray steps, int i) {
        if (i >= steps.length()) {
            // Конец ветки — вернуться в родительский массив, если он есть.
            if (!parents.isEmpty()) {
                JSONArray[] frame = parents.pop();
                int[] idx = indexes.pop();
                runStep(c, svc, frame[0], frame[1], idx[0]);
            }
            return;
        }
        try {
            JSONObject step = steps.getJSONObject(i);
            if (step.has("sleep")) {
                long ms = step.optLong("sleep", 0);
                if (ms > 0) {
                    HANDLER.postDelayed(() -> runStep(c, svc, locals, steps, i + 1), ms);
                } else {
                    runStep(c, svc, locals, steps, i + 1);
                }
                return;
            }
            if (step.has("set")) {
                doSet(c, svc, locals, steps, i);
                return;
            }
            if (step.has("if")) {
                doIf(c, svc, locals, steps, i);
                return;
            }
            execAction(c, svc, step);
        } catch (Exception ignored) {
            // Битый шаг — пропускаем.
        }
        HANDLER.postDelayed(() -> runStep(c, svc, locals, steps, i + 1), 300);
    }

    /** Стек вложенности для If/Else: [массив ветки, индекс возврата]. */
    private static final java.util.Deque<JSONArray[]> parents = new java.util.ArrayDeque<>();
    private static final java.util.Deque<int[]> indexes = new java.util.ArrayDeque<>();

    /** Исполнить шаг-действие (spec/action/app). */
    private static void execAction(Context c, AccessibilityService svc, JSONObject step) {
        try {
            if (step.has("spec")) {
                MappingAction.parse(step.getString("spec")).perform(svc);
            } else if (step.has("action")) {
                Action.parse(step.getString("action")).apply(svc);
            } else if (step.has("app")) {
                Intent li = AppLauncher.launchIntentForPackage(c, step.getString("app"));
                if (li != null) RemapService.launch(svc, li);
            }
        } catch (Exception ignored) {
            // Битый шаг — пропускаем.
        }
    }

    /** Set variable: {"set":"имя","value|cmd|key|token|expr|url…"} — источники tvQA. */
    private static void doSet(Context c, AccessibilityService svc,
            JSONArray locals, JSONArray steps, int i) {
        try {
            JSONObject step = steps.getJSONObject(i);
            String name = step.getString("set").replaceAll("[^A-Za-z0-9_]", "");
            String value;
            if (step.has("cmd")) {
                String out = Shell.suOut(Vars.expand(c, step.getString("cmd")));
                value = out == null ? "" : out.trim();
            } else if (step.has("key")) {
                value = nvl(Vars.builtin(c, "setting." + step.getString("key")));
            } else if (step.has("token")) {
                value = nvl(Vars.builtin(c, Vars.expand(c, step.getString("token"))));
            } else if (step.has("expr")) {
                value = evalExpr(c, Vars.expand(c, step.getString("expr")));
            } else if (step.has("http")) {
                // HTTP сетевой: на main кидает NetworkOnMainThreadException —
                // выполняем в IO; значение записывается по завершении запроса,
                // следующий шаг планируется из колбэка.
                final String httpSpec = Vars.expand(c, step.getString("http"));
                final String varName = name;
                final String scope = step.optString("scope", "local");
                MappingAction.IO.execute(() -> {
                    String v = HttpReq.fetchBody(httpSpec);
                    if ("global".equals(scope)) {
                        Vars.setGlobal(c, varName, v);
                    } else {
                        Vars.localPut(varName, v);
                    }
                    HANDLER.postDelayed(() -> runStep(c, svc, locals, steps, i + 1), 50);
                });
                return;
            } else {
                value = Vars.expand(c, step.optString("value", ""));
            }
            // scope: global | local (по умолчанию local)
            if ("global".equals(step.optString("scope", "local"))) {
                Vars.setGlobal(c, name, value);
            } else {
                Vars.localPut(name, value);
            }
        } catch (Exception ignored) {
        }
        HANDLER.postDelayed(() -> runStep(c, svc, locals, steps, i + 1), 300);
    }

    /** If: {"if":{"l":…,"op":…,"r":…},"then":[…],"else":[…]} — l/r с {переменными}. */
    private static void doIf(Context c, AccessibilityService svc,
            JSONArray locals, JSONArray steps, int i) {
        try {
            JSONObject step = steps.getJSONObject(i);
            JSONObject cond = step.getJSONObject("if");
            String l = Vars.expand(c, cond.optString("l", ""));
            String r = Vars.expand(c, cond.optString("r", ""));
            String op = cond.optString("op", "equals");
            boolean met = evalCond(c, cond);
            JSONArray branch = step.getJSONArray(met ? "then" : "else");
            // Запоминаем, куда вернуться после ветки, и уходим в неё.
            parents.push(new JSONArray[]{locals, steps});
            indexes.push(new int[]{i + 1});
            runStep(c, svc, branch, branch, 0);
            return;
        } catch (Exception ignored) {
        }
        HANDLER.postDelayed(() -> runStep(c, svc, locals, steps, i + 1), 300);
    }

    /**
     * Рекурсивная оценка условия: {l,op,r} или {and:[…]} / {or:[…]}.
     * Вложенные массивы and/or создают скобки — как tvQA.
     */
    private static boolean evalCond(Context c, org.json.JSONObject cond) {
        String l = Vars.expand(c, cond.optString("l", ""));
        String r = Vars.expand(c, cond.optString("r", ""));
        String op = cond.optString("op", "equals");
        boolean met = compare(l, op, r);
        org.json.JSONArray andArr = cond.optJSONArray("and");
        if (andArr != null) {
            for (int j = 0; j < andArr.length() && met; j++) {
                org.json.JSONObject ac = andArr.optJSONObject(j);
                if (ac != null && !evalCond(c, ac)) met = false;
            }
        }
        org.json.JSONArray orArr = cond.optJSONArray("or");
        if (!met && orArr != null) {
            for (int j = 0; j < orArr.length(); j++) {
                org.json.JSONObject oc = orArr.optJSONObject(j);
                if (oc != null && evalCond(c, oc)) {
                    met = true;
                    break;
                }
            }
        }
        return met;
    }

    /** Операторы условий tvQA (подмножество): equals/contains/starts/ends/regex/ч funeral. */
    private static boolean compare(String l, String op, String r) {
        switch (op) {
            case "equals": return l.equals(r);
            case "not_equals": return !l.equals(r);
            case "contains": return l.contains(r);
            case "not_contains": return !l.contains(r);
            case "starts": return l.startsWith(r);
            case "ends": return l.endsWith(r);
            case "gt": return num(l) > num(r);
            case "ge": return num(l) >= num(r);
            case "lt": return num(l) < num(r);
            case "le": return num(l) <= num(r);
            case "empty": return l.isEmpty();
            case "not_empty": return !l.isEmpty();
            default:
                try {
                    return l.matches(r);
                } catch (Exception e) {
                    return false;
                }
        }
    }

    private static double num(String s) {
        try {
            return Double.parseDouble(s.trim());
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }

    /**
     * Мини-арифметика для {"expr": …}: числа, + - * / % и скобки
     * ({переменные} к этому моменту уже подставлены). Без внешних библиотек.
     */
    private static String evalExpr(Context c, String expr) {
        try {
            double v = new ExprParser(expr).parse();
            if (v == Math.rint(v) && Math.abs(v) < 1e15) {
                return String.valueOf((long) v);
            }
            return String.valueOf(v);
        } catch (Exception e) {
            return expr;
        }
    }

    /** Рекурсивный спуск: sum -> mul -> atom (число или скобки). */
    private static final class ExprParser {
        private final String e;
        private int pos;

        ExprParser(String e) {
            this.e = e;
        }

        double parse() {
            double v = sum();
            skip();
            return v;
        }

        private int ch() {
            return pos < e.length() ? e.charAt(pos) : -1;
        }

        private void skip() {
            while (ch() == ' ') pos++;
        }

        private double sum() {
            double v = mul();
            while (true) {
                skip();
                if (ch() == '+') {
                    pos++;
                    v += mul();
                } else if (ch() == '-') {
                    pos++;
                    v -= mul();
                } else {
                    break;
                }
            }
            return v;
        }

        private double mul() {
            double v = atom();
            while (true) {
                skip();
                if (ch() == '*') {
                    pos++;
                    v *= atom();
                } else if (ch() == '/') {
                    pos++;
                    v /= atom();
                } else if (ch() == '%') {
                    pos++;
                    v %= atom();
                } else {
                    break;
                }
            }
            return v;
        }

        private double atom() {
            skip();
            if (ch() == '-') { pos++; return -atom(); }
            if (ch() == '(') {
                pos++;
                double v = sum();
                skip();
                if (ch() == ')') pos++;
                return v;
            }
            int st = pos;
            if (Character.isLetter(ch())) {
                int es = pos;
                while (Character.isLetterOrDigit(ch()) || ch() == '_') pos++;
                String fn = e.substring(es, pos).toUpperCase(java.util.Locale.ROOT);
                skip();
                if (ch() != '(') throw new NumberFormatException("expected ( after " + fn);
                pos++;
                double arg = sum();
                skip();
                if (ch() == ',') {
                    pos++;
                    double arg2 = sum();
                    skip();
                    return applyFn2(fn, arg, arg2);
                }
                if (ch() == ')') pos++;
                return applyFn1(fn, arg);
            }
            int st2 = pos;
            while (Character.isDigit(ch()) || ch() == '.') pos++;
            return Double.parseDouble(e.substring(st2, pos));
        }

        private double applyFn1(String fn, double v) {
            switch (fn) {
                case "ABS": return Math.abs(v);
                case "SQRT": return Math.sqrt(v);
                case "ROUND": return Math.round(v);
                case "FLOOR": return Math.floor(v);
                case "CEILING": case "CEIL": return Math.ceil(v);
                default: throw new NumberFormatException("unknown fn " + fn);
            }
        }

        private double applyFn2(String fn, double a, double b) {
            switch (fn) {
                case "MIN": return Math.min(a, b);
                case "MAX": return Math.max(a, b);
                case "POW": return Math.pow(a, b);
                case "ROUND": return Math.round(a * Math.pow(10, (int) b)) / Math.pow(10, (int) b);
                default: throw new NumberFormatException("unknown fn2 " + fn);
            }
        }
    }

    /** Тело HTTP-ответа (GET/POST без заголовков) для Set variable. */
    private static String httpBody(String url, String method, String body) {
        try {
            java.net.HttpURLConnection cn = (java.net.HttpURLConnection)
                    new java.net.URL(url).openConnection();
            cn.setRequestMethod(method.toUpperCase(java.util.Locale.ROOT));
            cn.setConnectTimeout(4000);
            cn.setReadTimeout(4000);
            if (!body.isEmpty() && !"GET".equals(method.toUpperCase(java.util.Locale.ROOT))) {
                byte[] payload = body.getBytes("UTF-8");
                cn.setDoOutput(true);
                cn.setFixedLengthStreamingMode(payload.length);
                cn.getOutputStream().write(payload);
            }
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(
                            cn.getResponseCode() >= 400 ? cn.getErrorStream()
                                    : cn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[2048];
            int n;
            while ((n = r.read(buf)) > 0 && sb.length() < 65536) sb.append(buf, 0, n);
            r.close();
            cn.disconnect();
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
