package ink.hoka.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Файлы клиентских модулей: кэш по sha256, сборка из кусков, подпись. Без классов игры — проверяется отдельно.
 * Связь с сервером не шифруется, а модуль — это код: без подписи нашим ключом (Ed25519, тот же, что у обновлений) не берём ничего.
 */
public final class Store {
    private static final String KEY = "15579be6886c3dd438413a23baa1b2f1cd37402d30d7434b09a269b76372a8e6";
    public static final int MAX = 32 << 20;

    public record Entry(String id, String version, String sha, int size, String sig) {}

    private final Path cache;
    private final Map<String, Entry> wanted = new HashMap<>();
    private final Map<String, byte[]> parts = new HashMap<>();
    private final Map<String, Integer> got = new HashMap<>();

    public Store(Path cache) {
        this.cache = cache;
    }

    /** Запись правильного вида и подписана нами. */
    public static boolean trusted(Entry e) {
        if (!e.id.matches("[a-z0-9_-]{1,32}") || !e.version.matches("[0-9A-Za-z._+-]{1,32}") || !e.sha.matches("[0-9a-f]{64}")) return false;
        if (e.size <= 0 || e.size > MAX || !e.sig.matches("[0-9a-f]{128}")) return false;
        try {
            byte[] x509 = HexFormat.of().parseHex("302a300506032b6570032100" + KEY);
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(x509)));
            s.update(text(e.id, e.version, e.sha));
            return s.verify(HexFormat.of().parseHex(e.sig));
        } catch (Exception x) {
            return false;
        }
    }

    /** Что именно подписано (tools/module26.py пишет то же). */
    public static byte[] text(String id, String version, String sha) {
        return ("honoka-module26\n" + id + "\n" + version + "\n" + sha + "\n").getBytes(StandardCharsets.UTF_8);
    }

    /** Новый список (уже проверенный trusted): чего не хватает. */
    public List<Entry> missing(List<Entry> list) {
        wanted.clear();
        parts.clear();
        got.clear();
        for (Entry e : list) if (!cached(e)) wanted.put(e.sha, e);
        return List.copyOf(wanted.values());
    }

    public boolean complete() {
        return wanted.isEmpty();
    }

    /** Скачано, процентов. */
    public int percent() {
        long all = 0, have = 0;
        for (Entry e : wanted.values()) {
            all += e.size;
            have += got.getOrDefault(e.sha, 0);
        }
        return all == 0 ? 100 : (int) (have * 100 / all);
    }

    /** Кусок файла по порядку. true — файл собран и лёг в кэш. Чужое и лишнее — ошибка. */
    public boolean chunk(String sha, int off, byte[] data) throws IOException {
        Entry e = wanted.get(sha);
        if (e == null) return false;
        int have = got.getOrDefault(sha, 0);
        if (off != have || data.length == 0 || data.length > e.size - have) throw new IOException(e.id + ": кусок не по порядку");
        byte[] b = parts.computeIfAbsent(sha, k -> new byte[e.size]);
        System.arraycopy(data, 0, b, off, data.length);
        got.put(sha, have + data.length);
        if (have + data.length < e.size) return false;
        parts.remove(sha);
        wanted.remove(sha);
        if (!sha(b).equals(sha)) throw new IOException(e.id + ": файл пришёл повреждённым");
        Files.createDirectories(cache);
        Path tmp = cache.resolve(sha + ".part");
        Files.write(tmp, b);
        Files.move(tmp, file(e), StandardCopyOption.REPLACE_EXISTING);
        return true;
    }

    public Path file(Entry e) {
        return cache.resolve(e.sha + ".jar");
    }

    /** Есть на диске и цел. */
    public boolean cached(Entry e) {
        try {
            Path p = file(e);
            return Files.isRegularFile(p) && Files.size(p) == e.size && sha(Files.readAllBytes(p)).equals(e.sha);
        } catch (IOException x) {
            return false;
        }
    }

    /** Убрать файлы, которыми две недели не пользовались (открытые Windows удалить не даст — в другой раз). */
    public void clean(List<Entry> keep) {
        long old = System.currentTimeMillis() - 14L * 86400_000;
        try (Stream<Path> s = Files.list(cache)) {
            for (Path p : s.toList()) {
                String n = p.getFileName().toString();
                if (keep.stream().anyMatch(e -> n.startsWith(e.sha))) Files.setLastModifiedTime(p, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
                else if (Files.getLastModifiedTime(p).toMillis() < old) Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
        }
    }

    public static String sha(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
