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
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.media.AudioManager;
import android.media.session.MediaSessionManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Display;
import android.view.WindowManager;

import java.net.NetworkInterface;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Подстановка {имя} в тексте действий (ADB, HTTP, TCP, KEY): локальные переменные
 * текущего выполнения макроса → глобальные (хранятся постоянно) → встроенные.
 * Один проход, без рекурсии; неизвестное имя остаётся как написано.
 */
public final class Vars {
    private static final String PREFS = "vars_globals";

    /** Локальные переменные текущего выполнения макроса (шаги идут последовательно, один поток). */
    private static final Map<String, String> LOCAL = new HashMap<>();
    /** Кэш последних значений HTTP-динамических глобальных (см. resolve). */
    private static final java.util.concurrent.ConcurrentHashMap<String, String>
            DYN_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<String, Long>
            DYN_REFRESH_AT = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long DYN_REFRESH_MS = 5000;

    /** Встроенные переменные без параметров — для инспектора {@link #builtins}. */
    private static final String[] TOKENS = {
            "active_package", "active_activity", "previous_package",
            "playback_state", "media_playing_package",
            "time.hour", "time.minute", "time.hhmm", "date.day_of_week", "date.iso",
            "screen.state", "wifi.ssid", "wifi.connected", "network.ip", "bt.connected",
            "volume.music", "volume.max.music", "volume.system", "volume.max.system",
            "volume.ring", "volume.max.ring", "volume.notification", "volume.max.notification",
            "volume.alarm", "volume.max.alarm", "volume.voice_call", "volume.max.voice_call",
            "volume.muted", "brightness", "display.refresh_rate", "display.orientation",
            "device.model", "android.sdk", "locale",
            "overlay.cursor", "overlay.clock", "overlay.menu_open", "overlay.night_mode",
            "overlay.screen_off", "overlay.dock_open", "overlay.dialpad_open", "overlay.web_widget",
            "lock.active", "recorder.active",
            "tvqa.mapping_enabled", "tvqa.macros_enabled", "tvqa.service_running", "tvqa.ignoring",
            "adb.connected", "adb.backend", "sleep_timer.active", "sleep_timer.remaining",
            "sys.ram_percent", "sys.ram_used_mb", "sys.ram_total_mb", "sys.cpu_load",
            "weather.temp",
    };

    private Vars() {
    }

    /** Подставить {имя}: локальные → глобальные → встроенные; неизвестное остаётся как есть. */
    public static String expand(Context c, String text) {
        if (text == null || text.indexOf('{') < 0) return text;
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (true) {
            int open = text.indexOf('{', i);
            int close = open < 0 ? -1 : text.indexOf('}', open + 1);
            if (close < 0) {
                out.append(text, i, text.length());
                break;
            }
            String v = resolve(c, text.substring(open + 1, close));
            out.append(text, i, open).append(v != null ? v : text.substring(open, close + 1));
            i = close + 1;
        }
        return out.toString();
    }

    static String resolve(Context c, String name) {
        String v = LOCAL.get(name);
        if (v != null) return v;
        v = c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(name, null);
        if (v != null) return v;
        // Динамическая глобальная: источник вычисляет значение на лету.
        String dyn = c.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("dyn:" + name, null);
        if (dyn != null) {
            // HTTP-источник нельзя дергать с main (NetworkOnMainThread):
            // отдаём кэш последнего значения, обновление — раз в DYN_REFRESH_MS в IO.
            try {
                String type = new org.json.JSONObject(dyn).optString("source", "");
                if ("http".equals(type)) {
                    String cached = DYN_CACHE.get(name);
                    long now = System.currentTimeMillis();
                    Long last = DYN_REFRESH_AT.get(name);
                    if (last == null || now - last > DYN_REFRESH_MS) {
                        final String spec = dyn;
                        final String fname = name;
                        DYN_REFRESH_AT.put(name, now);
                        MappingAction.IO.execute(() -> {
                            String fresh = computeDyn(c, spec);
                            if (fresh != null) DYN_CACHE.put(fname, fresh);
                        });
                    }
                    if (cached != null) return cached;
                } else {
                    // ADB и прочее — локальный процесс, безопасно синхронно.
                    String result = computeDyn(c, dyn);
                    if (result != null) return result;
                }
            } catch (Exception ignored) {
            }
        }
        return builtin(c, name);
    }

    public static Map<String, String> globals(Context c) {
        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<String, ?> e : c.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE).getAll().entrySet()) {
            out.put(e.getKey(), String.valueOf(e.getValue()));
        }
        return out;
    }

    public static void setGlobal(Context c, String name, String value) {
        c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(name, value).apply();
    }

    public static void deleteGlobal(Context c, String name) {
        c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(name).apply();
    }

    static void localPut(String name, String value) {
        LOCAL.put(name, value);
    }

    static void localClear() {
        LOCAL.clear();
    }

    /** Инспектор встроенных переменных с живыми значениями. */
    public static Map<String, String> builtins(Context c) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String t : TOKENS) {
            try {
                out.put(t, nvl(builtin(c, t)));
            } catch (Exception e) {
                android.util.Log.d("tvQaGPL", "var " + t + " failed: " + e);
                out.put(t, "");
            }
        }
        return out;
    }

    /** Встроенная переменная (токен с параметром через «:»); null — неизвестный токен. */
    static String builtin(Context c, String t) {
        // volume.<stream> и volume.max.<stream> — без параметра через «:», поэтому разбираются заранее.
        if (t.startsWith("volume.") && !"volume.muted".equals(t)) {
            String rest = t.substring(7);
            boolean max = rest.startsWith("max.");
            int s = stream(max ? rest.substring(4) : rest);
            if (s < 0) return null;
            return String.valueOf(max ? audio(c).getStreamMaxVolume(s) : audio(c).getStreamVolume(s));
        }
        int colon = t.indexOf(':');
        String arg = colon >= 0 ? t.substring(colon + 1) : null;
        switch (colon >= 0 ? t.substring(0, colon) : t) {
            case "active_package":
                return RemapService.fgPackage();
            case "active_activity":
                return RemapService.fgActivity();
            case "previous_package":
                return RemapService.prevPackage();
            case "playback_state": {
                String[] m = media(c);
                if (arg == null) return m[0];
                for (String[] one : mediaAll(c)) {
                    if (arg.equals(one[1])) return one[0];
                }
                return "stopped";
            }
            case "media_playing_package":
                return media(c)[1];
            case "time.hour":
                return String.valueOf(Calendar.getInstance().get(Calendar.HOUR_OF_DAY));
            case "time.minute":
                return String.valueOf(Calendar.getInstance().get(Calendar.MINUTE));
            case "time.hhmm": {
                Calendar cal = Calendar.getInstance();
                return String.format(Locale.ROOT, "%02d%02d",
                        cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
            }
            case "date.day_of_week":
                // Calendar: 1 = воскресенье; по доке 1 = понедельник … 7 = воскресенье.
                int day = Calendar.getInstance().get(Calendar.DAY_OF_WEEK) - 1;
                return String.valueOf(day == 0 ? 7 : day);
            case "date.iso": {
                Calendar cal = Calendar.getInstance();
                return String.format(Locale.ROOT, "%04d-%02d-%02d", cal.get(Calendar.YEAR),
                        cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
            }
            case "screen.state":
                return power(c).isInteractive() ? "on" : "off";
            case "wifi.ssid":
                return "";
            case "wifi.connected":
                try {
                    NetworkInfo n = connectivity(c).getActiveNetworkInfo();
                    return String.valueOf(n != null && n.isConnected()
                            && n.getType() == ConnectivityManager.TYPE_WIFI);
                } catch (Exception e) {
                    return ""; // нет разрешения ACCESS_NETWORK_STATE
                }
            case "network.ip":
                try {
                    for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                        if (ni.isLoopback() || !ni.isUp()) continue;
                        for (java.net.InetAddress a : Collections.list(ni.getInetAddresses())) {
                            if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) {
                                return a.getHostAddress();
                            }
                        }
                    }
                } catch (Exception ignored) {
                    // Нет сетевых интерфейсов — пустой адрес.
                }
                return "";
            case "bt.connected":
                return ""; // без разрешения BLUETOOTH состояние не узнать
            case "volume.muted":
                return String.valueOf(audio(c).isStreamMute(AudioManager.STREAM_MUSIC));
            case "brightness":
                return Settings.System.getString(c.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS);
            case "display.refresh_rate": {
                Display d = ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay();
                double r = Math.round(d.getRefreshRate() * 100d) / 100d;
                return r == Math.rint(r) ? String.valueOf((long) r)
                        : String.format(Locale.ROOT, "%.2f", r).replaceAll("0+$", "");
            }
            case "display.orientation":
                return c.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT
                        ? "portrait" : "landscape";
            case "device.model":
                return Build.MODEL;
            case "android.sdk":
                return String.valueOf(Build.VERSION.SDK_INT);
            case "locale":
                return Locale.getDefault().toLanguageTag();
            case "overlay.cursor":
                return RemapService.cursorOn() ? "on" : "off";
            case "overlay.clock":
                return RemapService.clockOn() ? "on" : "off";
            case "overlay.menu_open":
                return String.valueOf(RemapService.panelOn());
            case "overlay.night_mode":
                return RemapService.nightOn() ? "on" : "off";
            case "overlay.screen_off":
            case "overlay.web_widget":
                return "off";
            case "overlay.dock_open":
            case "overlay.dialpad_open":
            case "lock.active":
                return String.valueOf(RemapService.lockActive());
            case "overlay.black":
                return String.valueOf(RemapService.blackOn());
            case "recorder.active":
                return String.valueOf(!nvl(Shell.suOut("pgrep screenrecord")).isEmpty());
            case "tvqa.ignoring":
                return "false";
            case "tvqa.mapping_enabled":
                return String.valueOf(RemapService.mappingEnabled());
            case "tvqa.macros_enabled":
                return "true";
            case "tvqa.service_running":
                return String.valueOf(RemapService.isRunning());
            case "adb.connected":
                return String.valueOf(Shell.available(c));
            case "adb.backend":
                if (Shell.available(c)) return "root";
                return AdbClient.portOpen() ? "adblib" : "";
            case "sleep_timer.active": {
                long left = SleepTimer.fireAt(c) - System.currentTimeMillis();
                return String.valueOf(left > 0);
            }
            case "sleep_timer.remaining":
                return String.valueOf(Math.max(0, SleepTimer.fireAt(c) - System.currentTimeMillis()));
            case "sys.ram_percent": {
                long[] m = memInfo();
                if (m[1] == 0) return "";
                return String.valueOf((m[1] - m[0]) * 100 / m[1]);
            }
            case "sys.ram_used_mb": {
                long[] m = memInfo();
                return String.valueOf((m[1] - m[0]) / 1024);
            }
            case "sys.ram_total_mb":
                return String.valueOf(memInfo()[1] / 1024);
            case "sys.cpu_load":
                return String.valueOf(cpuLoad());
            case "weather.temp":
                return RemapService.cachedWeather();
            case "app.locked":
                if (arg == null) return null;
                return String.valueOf(RemapService.appLocked(c, arg));
            case "app.installed":
                if (arg == null) return null;
                try {
                    c.getPackageManager().getPackageInfo(arg, 0);
                    return "true";
                } catch (PackageManager.NameNotFoundException e) {
                    return "false";
                }
            case "setting":
                if (arg == null) return null;
                try {
                    String v;
                    if (arg.startsWith("global:")) {
                        v = Settings.Global.getString(c.getContentResolver(), arg.substring(7));
                    } else if (arg.startsWith("system:")) {
                        v = Settings.System.getString(c.getContentResolver(), arg.substring(7));
                    } else if (arg.startsWith("secure:")) {
                        v = Settings.Secure.getString(c.getContentResolver(), arg.substring(7));
                    } else {
                        return null;
                    }
                    return nvl(v);
                } catch (Exception e) {
                    return ""; // настройка не читается без разрешения
                }
            case "random": {
                if (arg == null) return null;
                String[] mm = arg.split("-", 2);
                try {
                    int lo = Integer.parseInt(mm[0].trim());
                    int hi = mm.length > 1 ? Integer.parseInt(mm[1].trim()) : lo;
                    return String.valueOf(hi <= lo ? lo : lo + new java.util.Random().nextInt(hi - lo + 1));
                } catch (NumberFormatException e) {
                    return null;
                }
            }
            default:
                return null;
        }
    }

    /** {общее состояние, пакет играющей сессии}. */
    private static String[] media(Context c) {
        String state = "stopped", playing = "";
        for (String[] one : mediaAll(c)) {
            if ("playing".equals(one[0])) return one;
            if (state.equals("stopped") && "paused".equals(one[0])) {
                state = "paused";
                playing = one[1];
            }
        }
        return new String[]{state, playing};
    }

    /** Состояния активных медиа-сессий: {playing|paused|stopped, пакет}. Нужен включённый слушатель уведомлений. */
    private static java.util.List<String[]> mediaAll(Context c) {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        try {
            MediaSessionManager msm = (MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE);
            for (android.media.session.MediaController mc : msm.getActiveSessions(
                    new android.content.ComponentName(c, MediaListenerService.class))) {
                android.media.session.PlaybackState st = mc.getPlaybackState();
                int s = st == null ? android.media.session.PlaybackState.STATE_NONE : st.getState();
                String name = s == android.media.session.PlaybackState.STATE_PLAYING ? "playing"
                        : s == android.media.session.PlaybackState.STATE_PAUSED
                        || s == android.media.session.PlaybackState.STATE_BUFFERING ? "paused" : "stopped";
                out.add(new String[]{name, nvl(mc.getPackageName())});
            }
        } catch (Exception ignored) {
            // Слушатель уведомлений не включён — сессии недоступны.
        }
        return out;
    }

    /** /proc/meminfo: {доступно КБ, всего КБ}; сбой — {0,0}. */
    private static long[] memInfo() {
        try {
            java.util.Scanner sc = new java.util.Scanner(new java.io.File("/proc/meminfo"));
            long total = 0, avail = 0;
            while (sc.hasNextLine()) {
                String line = sc.nextLine();
                if (line.startsWith("MemTotal:")) {
                    total = Long.parseLong(line.replaceAll("[^0-9]", ""));
                } else if (line.startsWith("MemAvailable:")) {
                    avail = Long.parseLong(line.replaceAll("[^0-9]", ""));
                    break;
                }
            }
            sc.close();
            return new long[]{avail, total};
        } catch (Exception e) {
            return new long[]{0, 0};
        }
    }

    /** Загрузка CPU, %: разница /proc/stat между двумя замерами через 200 мс. */
    private static long cpuLoad() {
        try {
            long[] a = statCpu();
            SystemClock.sleep(200);
            long[] b = statCpu();
            long busy = (b[0] - a[0]) - (b[1] - a[1]);
            long total = b[0] - a[0];
            return total <= 0 ? 0 : Math.min(100, busy * 100 / total);
        } catch (Exception e) {
            return 0;
        }
    }

    /** /proc/stat первая строка cpu: {все поля суммой, idle}. */
    private static long[] statCpu() throws Exception {
        java.io.BufferedReader r = new java.io.BufferedReader(
                new java.io.FileReader("/proc/stat"));
        String line = r.readLine();
        r.close();
        long total = 0;
        String[] parts = line.trim().split("\\s+");
        long idle = 0;
        for (int i = 1; i < parts.length; i++) {
            long n = Long.parseLong(parts[i]);
            total += n;
            if (i == 4) idle = n;
        }
        return new long[]{total, idle};
    }

    /** Состояние воспроизведения пакета: playing / paused / stopped. */
    public static String playbackStateFor(Context c, String pkg) {
        for (String[] one : mediaAll(c)) {
            if (one[1].equals(pkg)) return one[0];
        }
        return "stopped";
    }

    private static int stream(String name) {
        switch (name) {
            case "music":
                return AudioManager.STREAM_MUSIC;
            case "system":
                return AudioManager.STREAM_SYSTEM;
            case "ring":
                return AudioManager.STREAM_RING;
            case "notification":
                return AudioManager.STREAM_NOTIFICATION;
            case "alarm":
                return AudioManager.STREAM_ALARM;
            case "voice_call":
                return AudioManager.STREAM_VOICE_CALL;
            default:
                return -1;
        }
    }

    private static AudioManager audio(Context c) {
        return (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
    }

    private static ConnectivityManager connectivity(Context c) {
        return (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    private static android.os.PowerManager power(Context c) {
        return (android.os.PowerManager) c.getSystemService(Context.POWER_SERVICE);
    }

    /**
     * Динамическая глобальная: {"source":"adb","param":"cmd"} или
     * {"source":"http","param":"url"} — вычислить значение на лету.
     */
    private static String computeDyn(Context c, String dynSpec) {
        try {
            org.json.JSONObject o = new org.json.JSONObject(dynSpec);
            String type = o.optString("source", "");
            String param = expand(c, o.optString("param", ""));
            if ("adb".equals(type)) {
                String out = Shell.suOut(param);
                return out != null ? out.trim() : "";
            }
            if ("http".equals(type)) {
                java.net.HttpURLConnection cn = (java.net.HttpURLConnection)
                        new java.net.URL(param).openConnection();
                cn.setConnectTimeout(3000);
                cn.setReadTimeout(3000);
                java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.InputStreamReader(cn.getInputStream(), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                char[] buf = new char[1024];
                int n;
                while ((n = r.read(buf)) > 0 && sb.length() < 4096) sb.append(buf, 0, n);
                r.close();
                cn.disconnect();
                return sb.toString().trim();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Задать динамический источник для глобальной. */
    public static void setDynSource(Context c, String name, String type, String param) {
        c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString("dyn:" + name,
                "{\"source\":\"" + type + "\",\"param\":\""
                + param.replace("\"", "\\\"") + "\"}").apply();
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }
}
