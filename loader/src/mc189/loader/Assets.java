package mc189.loader;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Ресурсы с сервера по SHA-256 (docs/HOLO.md §3): шрифты, картинки, видео голограмм. Кэш — &lt;игра&gt;/mc189/assets/&lt;sha&gt;.
 * Нет в кэше — качаем частями: C→S MC189|AssetC 1 GET sha, i32 смещение; S→C MC189|Asset 2 PART sha, i32 смещение,
 * i32 всего, байты. Следующий кусок просим, когда принят предыдущий.
 */
public final class Assets {
    static final Charset UTF8 = Charset.forName("UTF-8");
    /** готовые: sha → байты */
    static final Map<String, byte[]> ready = new ConcurrentHashMap<String, byte[]>();
    /** качаются: sha → принятое */
    static final Map<String, ByteArrayOutputStream> loading = new ConcurrentHashMap<String, ByteArrayOutputStream>();
    static final Map<String, Boolean> bad = new ConcurrentHashMap<String, Boolean>();
    /** каталог кэша (без игры — задаёт проверка) */
    public static volatile File dir;

    static File dir() {
        if (dir == null) dir = new File(net.minecraft.launchwrapper.Launch.minecraftHome, "mc189/assets");
        return dir;
    }

    static boolean validSha(String s) {
        return s != null && s.length() == 64 && s.matches("[0-9a-f]+");
    }

    /** Байты ресурса или null (качается / нет). Первый вызов запускает загрузку. */
    public static byte[] get(String sha) {
        if (!validSha(sha) || bad.containsKey(sha)) return null;
        byte[] d = ready.get(sha);
        if (d != null) return d;
        if (loading.containsKey(sha)) return null;
        File f = new File(dir(), sha);
        try {
            if (f.isFile()) {
                d = Files.readAllBytes(f.toPath());
                if (sha.equals(hex(d))) {
                    ready.put(sha, d);
                    return d;
                }
            }
        } catch (Throwable ignored) {
        }
        loading.put(sha, new ByteArrayOutputStream());
        request(sha, 0);
        return null;
    }

    static void request(String sha, int offset) {
        try {
            Object h = Tall.session == null ? null : Tall.session.get();
            if (h == null) {
                loading.remove(sha);
                return;
            }
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            o.write(1);
            byte[] s = sha.getBytes(UTF8);
            o.write(s.length);
            o.write(s);
            o.write(offset >>> 24);
            o.write(offset >>> 16);
            o.write(offset >>> 8);
            o.write(offset);
            Tall.sendBytes(h, "MC189|AssetC", o.toByteArray());
        } catch (Throwable t) {
            loading.remove(sha);
            System.err.println("[assets] запрос: " + t);
        }
    }

    static String hex(byte[] d) throws Exception {
        byte[] h = MessageDigest.getInstance("SHA-256").digest(d);
        StringBuilder s = new StringBuilder(64);
        for (byte b : h) s.append(String.format("%02x", b & 255));
        return s.toString();
    }

    static int i32(byte[] d, int p) {
        return (d[p] & 255) << 24 | (d[p + 1] & 255) << 16 | (d[p + 2] & 255) << 8 | (d[p + 3] & 255);
    }

    /** MC189|Asset от сервера. */
    static void onPayload(byte[] d) {
        try {
            if (d[0] != 2) return;
            int n = d[1] & 0x7F; // строка sha — 64 байта, длина помещается в один байт varint
            String sha = new String(d, 2, n, UTF8);
            int p = 2 + n, off = i32(d, p), total = i32(d, p + 4);
            p += 8;
            ByteArrayOutputStream acc = loading.get(sha);
            if (acc == null || acc.size() != off || total < 0 || total > (96 << 20)) return;
            acc.write(d, p, d.length - p);
            if (acc.size() < total) {
                request(sha, acc.size());
                return;
            }
            loading.remove(sha);
            byte[] all = acc.toByteArray();
            if (!sha.equals(hex(all))) {
                bad.put(sha, true);
                System.err.println("[assets] " + sha.substring(0, 8) + ": хэш не сошёлся");
                return;
            }
            ready.put(sha, all);
            try {
                File dir = dir();
                dir.mkdirs();
                File tmp = new File(dir, sha + ".tmp");
                Files.write(tmp.toPath(), all);
                Files.move(tmp.toPath(), new File(dir, sha).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (Throwable t) {
                System.err.println("[assets] кэш: " + t);
            }
            System.out.println("[assets] " + sha.substring(0, 8) + ": " + all.length / 1024 + " КБ");
        } catch (Throwable t) {
            System.err.println("[assets] кусок: " + t);
        }
    }

    /** Новое подключение: незаконченные загрузки — заново. */
    static void reset() {
        loading.clear();
    }

    private Assets() {}
}
