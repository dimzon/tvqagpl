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
import android.util.Log;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/**
 * Действие «HTTP request»: метод (GET/POST/PUT/PATCH/DELETE), URL, заголовки
 * (по строке «Key: Value») и тело. Спека после «HTTP:» — четыре строки через \n:
 * метод, URL, заголовки, тело (недостающие пусты; всё после третьей строки — тело).
 * URL, заголовки и тело поддерживают {переменные}. Выполняется в фоне.
 */
final class HttpReq {
    static final String[] METHODS = {"GET", "POST", "PUT", "PATCH", "DELETE"};
    private static final int TIMEOUT_MS = 5000;

    final String method;
    final String url;
    final String headers;
    final String body;

    private HttpReq(String method, String url, String headers, String body) {
        this.method = method;
        this.url = url;
        this.headers = headers;
        this.body = body;
    }

    /**
     * null — битая (неизвестный метод или пустой URL). Формат как у самого HTTP:
     * метод, URL, заголовки («Key: Value», по строке), пустая строка, тело.
     * Без пустой строки тела нет.
     */
    static HttpReq parse(String spec) {
        if (spec == null) return null;
        String[] lines = spec.split("\n", -1);
        String method = lines.length > 0 ? lines[0].trim().toUpperCase(Locale.ROOT) : "";
        boolean known = false;
        for (String m : METHODS) {
            if (m.equals(method)) known = true;
        }
        String url = lines.length > 1 ? lines[1].trim() : "";
        if (!known || url.isEmpty()) return null;
        StringBuilder headers = new StringBuilder();
        StringBuilder body = new StringBuilder();
        boolean inBody = false;
        for (int i = 2; i < lines.length; i++) {
            if (inBody) {
                if (body.length() > 0) body.append('\n');
                body.append(lines[i]);
            } else if (lines[i].trim().isEmpty()) {
                inBody = true;
            } else {
                if (headers.length() > 0) headers.append('\n');
                headers.append(lines[i]);
            }
        }
        return new HttpReq(method, url, headers.toString(), body.toString());
    }

    /** Каноническая спека (без префикса «HTTP:»). */
    String spec() {
        return method + "\n" + url + "\n" + headers + "\n\n" + body;
    }

    /** Название для списков. */
    String title() {
        String host = url;
        int scheme = url.indexOf("://");
        if (scheme >= 0) host = url.substring(scheme + 3);
        int slash = host.indexOf('/');
        return "HTTP " + method + ": " + (slash >= 0 ? host.substring(0, slash) : host);
    }

    void run(Context c) {
        final String u = Vars.expand(c, url);
        final String h = Vars.expand(c, headers);
        final String b = Vars.expand(c, body);
        MappingAction.IO.execute(() -> send(method, u, h, b));
    }

    /** Выполнить HTTP-спеку синхронно и вернуть тело ответа (для Set variable). */
    static String fetchBody(String spec) {
        HttpReq r = parse(spec);
        if (r == null) return "";
        try {
            java.net.HttpURLConnection cn = (java.net.HttpURLConnection)
                    new java.net.URL(r.url).openConnection();
            cn.setRequestMethod(r.method);
            cn.setConnectTimeout(4000);
            cn.setReadTimeout(4000);
            for (String line : r.headers.split("\n")) {
                int colon = line.indexOf(':');
                if (colon > 0) cn.setRequestProperty(line.substring(0, colon).trim(),
                        line.substring(colon + 1).trim());
            }
            if (!r.body.isEmpty() && !"GET".equals(r.method)) {
                byte[] payload = r.body.getBytes("UTF-8");
                cn.setDoOutput(true);
                cn.setFixedLengthStreamingMode(payload.length);
                cn.getOutputStream().write(payload);
            }
            int code = cn.getResponseCode();
            java.io.InputStream ins = code >= 400 ? cn.getErrorStream() : cn.getInputStream();
            if (ins == null) return "";
            java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(ins, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            char[] cbuf = new char[2048];
            int n;
            while ((n = reader.read(cbuf)) > 0 && sb.length() < 65536) sb.append(cbuf, 0, n);
            reader.close();
            cn.disconnect();
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** Асинхронный HTTP: send() + лог. */
    static void send(String method, String url, String headers, String body) {
        try {
            HttpURLConnection cn = (HttpURLConnection) new URL(url).openConnection();
            cn.setRequestMethod(method);
            cn.setConnectTimeout(TIMEOUT_MS);
            cn.setReadTimeout(TIMEOUT_MS);
            for (String line : headers.split("\n")) {
                int colon = line.indexOf(':');
                if (colon > 0) cn.setRequestProperty(line.substring(0, colon).trim(),
                        line.substring(colon + 1).trim());
            }
            if (!body.isEmpty() && !"GET".equals(method)) {
                byte[] payload = body.getBytes("UTF-8");
                cn.setDoOutput(true);
                cn.setFixedLengthStreamingMode(payload.length);
                cn.getOutputStream().write(payload);
            }
            int code = cn.getResponseCode();
            InputStream ins = code >= 400 ? cn.getErrorStream() : cn.getInputStream();
            if (ins != null) ins.close();
            cn.disconnect();
            Log.d("tvQaGPL", "http " + method + " " + url + " -> " + code);
        } catch (Exception e) {
            Log.d("tvQaGPL", "http " + method + " failed: " + e);
        }
    }
}
