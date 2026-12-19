package honoka.loader26.mods.holo;

import honoka.loader26.kit.Kit;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/**
 * Ресурсы голограмм по SHA-256 (Assets 1.8.9, docs/HOLO.md §3): шрифты, картинки, видео. Кэш — &lt;игра&gt;/mc189/assets/&lt;sha&gt;.
 * Нет в кэше — качаем частями: honoka:assetc 1 GET (длина 64, sha, i32 смещение) → honoka:asset 2 PART (длина 64, sha,
 * i32 смещение, i32 всего, байты). Следующий кусок просим, когда принят предыдущий; застряло — повтор с паузой 5, 10, 20, 40 с,
 * после 6 повторов — недоступен до перезахода. Все вызовы — с главного потока.
 */
public final class Assets {
    private static final Map<String, byte[]> ready = new HashMap<>();
    private static final Map<String, ByteArrayOutputStream> loading = new HashMap<>();
    private static final Map<String, Long> moved = new HashMap<>();
    private static final Map<String, Integer> retries = new HashMap<>();
    private static final Map<String, Boolean> bad = new HashMap<>();
    static final long STALL = 5000;
    /** папка кэша (проверка без игры задаёт свою) */
    public static File dir;
    /** куда слать запрос (проверка без игры — своё); по умолчанию Kit.out → Channels.send загрузчика */
    public static java.util.function.BiConsumer<String, byte[]> out;

    static File dir() {
        if (dir == null) dir = new File(net.minecraft.client.Minecraft.getInstance().gameDirectory, "mc189/assets");
        return dir;
    }

    static boolean valid(String sha) {
        return sha != null && sha.matches("[0-9a-f]{64}");
    }

    /** Байты ресурса или null (качается / нет). Первый вызов запускает загрузку. */
    static byte[] get(String sha) {
        if (!valid(sha) || bad.containsKey(sha)) return null;
        byte[] d = ready.get(sha);
        if (d != null) return d;
        ByteArrayOutputStream acc = loading.get(sha);
        long now = System.currentTimeMillis();
        if (acc != null) {
            int n = retries.getOrDefault(sha, 0);
            if (now - moved.getOrDefault(sha, now) > STALL << Math.min(n, 4)) { // кусок потерялся — ещё раз с того же места
                if (n >= 6) {
                    loading.remove(sha);
                    bad.put(sha, true);
                    System.err.println("[assets] " + sha.substring(0, 8) + ": не загрузилась (" + acc.size() + " байт) — бросаю до перезахода");
                    return null;
                }
                moved.put(sha, now);
                retries.put(sha, n + 1);
                request(sha, acc.size());
            }
            return null;
        }
        try {
            File f = new File(dir(), sha);
            if (f.isFile()) {
                byte[] b = Files.readAllBytes(f.toPath());
                if (sha.equals(hex(b))) {
                    ready.put(sha, b);
                    return b;
                }
            }
        } catch (Exception ignored) {
        }
        loading.put(sha, new ByteArrayOutputStream());
        moved.put(sha, now);
        request(sha, 0);
        return null;
    }

    static void request(String sha, int offset) {
        byte[] b = ByteBuffer.allocate(70).put((byte) 1).put((byte) 64).put(sha.getBytes(StandardCharsets.US_ASCII)).putInt(offset).array();
        var o = out != null ? out : Kit.out;
        if (o == null) {
            loading.remove(sha);
            return;
        }
        o.accept("assetc", b);
    }

    /** Кусок с сервера (honoka:asset op 2). false — не наш (ждёт кто-то другой, например картинка меню). */
    public static boolean part(byte[] raw) {
        if (raw.length < 74 || raw[0] != 2 || raw[1] != 64) return false;
        String sha = new String(raw, 2, 64, StandardCharsets.US_ASCII);
        ByteArrayOutputStream acc = loading.get(sha);
        if (acc == null) return false;
        ByteBuffer b = ByteBuffer.wrap(raw, 66, 8);
        int off = b.getInt(), total = b.getInt();
        if (off != acc.size() || total < 0 || total > (96 << 20)) return true;
        acc.write(raw, 74, raw.length - 74);
        moved.put(sha, System.currentTimeMillis());
        retries.remove(sha);
        if (acc.size() < total) {
            request(sha, acc.size());
            return true;
        }
        loading.remove(sha);
        byte[] all = acc.toByteArray();
        if (!sha.equals(hex(all))) {
            bad.put(sha, true);
            System.err.println("[assets] " + sha.substring(0, 8) + ": хэш не сошёлся");
            return true;
        }
        ready.put(sha, all);
        try {
            dir().mkdirs();
            Files.write(new File(dir(), sha).toPath(), all);
        } catch (Exception e) {
            System.err.println("[assets] кэш: " + e);
        }
        return true;
    }

    /** Готовые байты без сети (проверка без игры, картинки из пакета панели). */
    public static String put(byte[] d) {
        String sha = hex(d);
        ready.put(sha, d);
        return sha;
    }

    /** Новое подключение: недокачанное и «недоступное» — заново (кэш на диске остаётся). */
    public static void reset() {
        loading.clear();
        moved.clear();
        retries.clear();
        bad.clear();
    }

    public static String hex(byte[] d) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(d));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Открыть папку в системе (Sys.openURL 1.8.9) — через SDL3 игры. */
    static void open(File dir) {
        try {
            Class.forName("org.lwjgl.sdl.SDLMisc").getMethod("SDL_OpenURL", CharSequence.class).invoke(null, dir.toURI().toString());
        } catch (Exception | Error e) {
            System.err.println("[holograms] папка: " + e);
        }
    }

    private Assets() {}
}
