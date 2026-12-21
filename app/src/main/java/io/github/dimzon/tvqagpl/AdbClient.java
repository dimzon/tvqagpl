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

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

/**
 * Клиент ADB (adblib, как «Use ADB speed up» у tvQA): протокол ADB до adbd на
 * localhost:5555 — CNXN/AUTH (RSA-ключ, при первом подключении на экране бокса
 * появляется диалог разрешения), сервис «shell:» для инжекта. Работает без root
 * на боксах с включённым сетевым ADB; на root-боксах су-канал проще.
 * Ключ пара генерируется один раз и хранится в настройках (priv PKCS#8, pub X.509).
 */
public final class AdbClient {
    private static final int CNXN = 0x434e584e;
    private static final int AUTH = 0x41555448;
    private static final int OPEN = 0x4e45504f;
    private static final int OKAY = 0x59414b4f;
    private static final int CLSE = 0x45534c43;
    private static final int WRTE = 0x45545257;

    private static final String PREFS = "settings";
    private static final String KEY_PRIV = "adb_priv";
    private static final String KEY_PUB = "adb_pub";
    private static final String HOST = "127.0.0.1";
    private static final int PORT = 5555;

    private AdbClient() {
    }

    /** Персистентное соединение (создаётся лениво, переиспользуется). */
    private static Socket sharedSocket;
    private static OutputStream sharedOut;
    private static InputStream sharedIn;
    private static boolean authorized;
    private static byte[] cachedPriv;
    private static byte[] cachedPub;

    /**
     * Одна shell-команда через персистентное ADB-соединение; stdout в ответе,
     * null — не подключилось. Соединение создаётся при первом вызове и
     * переиспользуется; при обрыве — переподключение на следующем вызове.
     */
    public static synchronized String exec(Context c, String command, long timeoutMs) {
        try {
            if (cachedPriv == null) {
                cachedPriv = keyBytes(c, KEY_PRIV);
                cachedPub = keyBytes(c, KEY_PUB);
            }
            if (sharedSocket == null || sharedSocket.isClosed() || !authorized) {
                closeShared();
                sharedSocket = new Socket();
                sharedSocket.connect(new InetSocketAddress(HOST, PORT), 2000);
                sharedSocket.setSoTimeout(2000);
                sharedOut = sharedSocket.getOutputStream();
                sharedIn = sharedSocket.getInputStream();
                if (!handshake(sharedOut, sharedIn, cachedPriv, cachedPub, timeoutMs)) {
                    closeShared();
                    return null;
                }
                authorized = true;
            }
            ByteArrayOutputStream result = runService(sharedOut, sharedIn,
                    "shell:" + command, timeoutMs);
            return result.toString("UTF-8");
        } catch (Exception e) {
            closeShared();
            return null;
        }
    }

    /** Закрыть персистентное соединение (переподключение на следующем exec). */
    private static void closeShared() {
        try {
            if (sharedSocket != null) sharedSocket.close();
        } catch (Exception ignored) {
        }
        sharedSocket = null;
        sharedOut = null;
        sharedIn = null;
        authorized = false;
    }

    /** Есть ли adbd на localhost:5555 (быстрая попытка без затрат). */
    public static boolean portOpen() {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(HOST, PORT), 500);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ сервис

    /** Выполнить сервис «shell:…»: OPEN → WRTE-поток → CLSE. */
    private static ByteArrayOutputStream runService(OutputStream out, InputStream in,
            String service, long timeoutMs) throws Exception {
        byte[] name = service.getBytes("UTF-8");
        send(out, OPEN, 1, 0, name);
        long deadline = System.currentTimeMillis() + timeoutMs;
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        int local = 1, remote = -1;
        while (System.currentTimeMillis() < deadline) {
            Msg m = Msg.read(in);
            if (m == null) break;
            if (m.cmd == OKAY) {
                remote = m.arg0;
            } else if (m.cmd == WRTE && m.arg1 == local) {
                body.write(m.data, 0, m.data.length);
                send(out, OKAY, local, remote, null);
            } else if (m.cmd == CLSE && (m.arg1 == local || m.arg0 == remote)) {
                break;
            }
        }
        return body;
    }

    // ------------------------------------------------------------------ рукопожатие

    /** CNXN + AUTH (подпись RSA; при незнакомом ключе — pubkey и диалог на экране). */
    private static boolean handshake(OutputStream out, InputStream in,
            byte[] priv, byte[] pub, long timeoutMs) throws Exception {
        send(out, CNXN, 0x01000000, 4096, "host::tvqagpl".getBytes("UTF-8"));
        long deadline = System.currentTimeMillis() + timeoutMs;
        boolean sigSha256 = true, sigSent = false, pubSent = false;
        while (System.currentTimeMillis() < deadline) {
            Msg m = Msg.read(in);
            if (m == null) return false;
            if (m.cmd == CNXN) return true;
            if (m.cmd != AUTH || m.arg0 != 1) return false; // ждали токен
            byte[] token = m.data;
            if (!sigSent) {
                send(out, AUTH, 2, 0, sign(priv, token, sigSha256));
                sigSent = true;
            } else if (!pubSent) {
                // Ключ незнаком: шлём открытый ключ (на экране диалог «Разрешить»),
                // вторую подпись делаем другим алгоритмом на новый токен.
                send(out, AUTH, 3, 0, pubBlob(pub));
                pubSent = true;
                sigSha256 = false;
            } else {
                send(out, AUTH, 2, 0, sign(priv, token, sigSha256));
            }
        }
        return false;
    }

    /** Открытый ключ в формате adb: base64(X.509 DER) + « tvqagpl@tv\0». */
    private static byte[] pubBlob(byte[] pubDer) {
        return (Base64.getEncoder().encodeToString(pubDer) + " tvqagpl@tv\u0000")
                .getBytes();
    }

    /** Подпись токена: RSA над SHA-256 или SHA-1 хешем (adbd принимает обе). */
    private static byte[] sign(byte[] privDer, byte[] token, boolean sha256) throws Exception {
        PrivateKey key = KeyFactory.getInstance("RSA")
                .generatePrivate(new PKCS8EncodedKeySpec(privDer));
        Signature sig = Signature.getInstance(sha256 ? "SHA256withRSA" : "SHA1withRSA");
        sig.initSign(key);
        sig.update(token);
        return sig.sign();
    }

    // ------------------------------------------------------------------ ключи

    /** Байты ключа из настроек; генерирует пару при первом вызове. */
    private static synchronized byte[] keyBytes(Context c, String which) throws Exception {
        android.content.SharedPreferences p =
                c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String v = p.getString(which, null);
        if (v != null) return Base64.getDecoder().decode(v);
        KeyPairGenerator kg = KeyPairGenerator.getInstance("RSA");
        kg.initialize(2048, new SecureRandom());
        KeyPair pair = kg.generateKeyPair();
        p.edit()
                .putString(KEY_PRIV, Base64.getEncoder().encodeToString(
                        pair.getPrivate().getEncoded()))
                .putString(KEY_PUB, Base64.getEncoder().encodeToString(
                        pair.getPublic().getEncoded()))
                .apply();
        return which.equals(KEY_PRIV)
                ? pair.getPrivate().getEncoded()
                : pair.getPublic().getEncoded();
    }

    // ------------------------------------------------------------------ провод

    /** Сообщение ADB: 24-байтовый заголовок LE + данные. */
    private static final class Msg {
        int cmd, arg0, arg1;
        byte[] data;

        static Msg read(InputStream in) throws Exception {
            byte[] h = new byte[24];
            int off = 0;
            while (off < h.length) {
                int n = in.read(h, off, h.length - off);
                if (n < 0) return null;
                off += n;
            }
            ByteBuffer b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
            Msg m = new Msg();
            m.cmd = b.getInt();
            m.arg0 = b.getInt();
            m.arg1 = b.getInt();
            int len = b.getInt();
            int crc = b.getInt();
            if (len < 0 || len > 1024 * 1024) return null;
            m.data = new byte[len];
            off = 0;
            while (off < len) {
                int n = in.read(m.data, off, len - off);
                if (n < 0) return null;
                off += n;
            }
            if (crc32(m.data) != crc) return null;
            return m;
        }
    }

    private static void send(OutputStream out, int cmd, int arg0, int arg1, byte[] data)
            throws Exception {
        if (data == null) data = new byte[0];
        ByteBuffer b = ByteBuffer.allocate(24 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(cmd).putInt(arg0).putInt(arg1).putInt(data.length)
                .putInt((int) crc32(data)).putInt(cmd ^ 0xFFFFFFFF);
        b.put(data);
        out.write(b.array());
        out.flush();
    }

    private static long crc32(byte[] data) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(data);
        return crc.getValue();
    }
}
