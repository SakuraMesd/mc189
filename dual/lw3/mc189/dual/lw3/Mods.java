package mc189.dual.lw3;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Моды Fabric режима с панели сервера (docs/MODS26.md): список — по HTTPS с нашего хоста, файлы — с Modrinth или с него же, кэш по sha256.
 * Список в виде строк: «honoka-mods 1», затем «sha256 размер адрес имя.jar». Адрес списка вшит сюда, а не приходит от игрового сервера:
 * игровая связь не шифруется, а мод — это код на компьютере игрока. Связи нет — последний известный набор; не было и его — моды лаунчера.
 */
final class Mods {
    record Mod(String sha, long size, String url, String file) {}

    /** Набор: ключ — по содержимому; files — null у набора лаунчера (его папку берём как есть). */
    record Set(String key, List<Mod> files) {}

    /** сайт (docs/WEB-HOST.md), за ним прежний адрес — запасной на время переезда */
    private static final String[] URLS = System.getProperty("mc189.dual.modlist", "https://mc-ru.org/modes/paper.txt https://node.hoka.ink:8444/cadance/modes/paper.txt").trim().split("\\s+");
    /** своя проверка на этом же компьютере (-Dmc189.dual.modlist=http://127.0.0.1…) */
    private static final boolean LOCAL = URLS[0].startsWith("http://127.0.0.1:");
    private static final List<String> HOSTS = List.of("cdn.modrinth.com", "mc-ru.org", "node.hoka.ink");
    private static final long MAX = 200L << 20;

    /** моды лаунчера (system/mods): оттуда же наш honoka-dual.jar */
    private final Path base;
    /** game/26.3/honoka/mods: файлы — под именем sha256 без расширения (лаунчер убирает из папки игры чужие .jar), sets/ — собранные наборы */
    private final Path dir;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).followRedirects(HttpClient.Redirect.NEVER).build();

    Mods(Path base, Path home) {
        this.base = base;
        this.dir = home.resolve("honoka").resolve("mods");
    }

    // ---------- список ----------

    static List<Mod> parse(String text) throws IOException {
        String[] l = text.split("\n");
        if (!l[0].trim().equals("honoka-mods 1")) throw new IOException("список модов непонятного вида");
        TreeMap<String, Mod> out = new TreeMap<>();
        for (int i = 1; i < l.length; i++) {
            if (l[i].isBlank()) continue;
            String[] w = l[i].trim().split(" ", 4);
            if (w.length != 4 || !w[0].matches("[0-9a-f]{64}") || !w[1].matches("\\d{1,9}") || !name(w[3])) throw new IOException("список модов: строка " + (i + 1));
            URI u = URI.create(w[2]);
            if (!LOCAL && !("https".equals(u.getScheme()) && HOSTS.contains(u.getHost()))) throw new IOException("список модов: чужой адрес " + u.getHost());
            long size = Long.parseLong(w[1]);
            if (size == 0 || size > MAX) throw new IOException("список модов: размер " + w[3]);
            out.put(w[3], new Mod(w[0], size, w[2], w[3]));
        }
        if (out.isEmpty() || out.size() > 500) throw new IOException("список модов: файлов " + out.size());
        return new ArrayList<>(out.values());
    }

    /** Имя файла: одно, без путей и без того, что Windows не даст создать; наш мод подменить нельзя. */
    static boolean name(String n) {
        return n.endsWith(".jar") && n.length() <= 120 && !n.startsWith(".") && !n.matches(".*[\\\\/:*?\"<>|\\p{Cntrl}].*") && !n.equalsIgnoreCase("honoka-dual.jar");
    }

    private Set set(List<Mod> l) throws IOException {
        StringBuilder b = new StringBuilder(own());
        for (Mod m : l) b.append('\n').append(m.sha).append(' ').append(m.file);
        return new Set(sha(b.toString().getBytes(StandardCharsets.UTF_8)).substring(0, 16), l);
    }

    private String own;

    private String own() throws IOException {
        if (own == null) own = sha(Files.readAllBytes(base.resolve("honoka-dual.jar")));
        return own;
    }

    /** Что должно стоять сейчас. Никогда не бросает: без связи — прошлый набор, иначе моды лаунчера. */
    Set want() {
        for (String url : URLS) try {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(6)).header("User-Agent", "cadance-launcher").build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (r.statusCode() != 200) throw new IOException("ответ " + r.statusCode());
            if (r.body().length() > 1 << 20) throw new IOException("слишком длинный");
            Set s = set(parse(r.body()));
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("last.txt"), r.body());
            return s;
        } catch (Exception e) {
            System.out.println("[моды] " + url + ": список не пришёл (" + e + ")");
        }
        System.out.println("[моды] беру прежний набор");
        return saved("last.txt");
    }

    private Set saved(String n) {
        try {
            return set(parse(Files.readString(dir.resolve(n))));
        } catch (Exception e) {
            return new Set("launcher", null);
        }
    }

    /** Набор, с которым 26.3 точно запускалась. */
    Set good() {
        return saved("good.txt");
    }

    /** С этим набором игра дошла до меню. */
    void proven(Set s) {
        if (s.files == null) return;
        StringBuilder b = new StringBuilder("honoka-mods 1\n");
        for (Mod m : s.files) b.append(m.sha).append(' ').append(m.size).append(' ').append(m.url).append(' ').append(m.file).append('\n');
        try {
            if (!Files.isRegularFile(dir.resolve("good.txt")) || !Files.readString(dir.resolve("good.txt")).contentEquals(b)) Files.writeString(dir.resolve("good.txt"), b);
        } catch (IOException e) { /* в другой раз */ }
    }

    // ---------- файлы ----------

    /** Скачать недостающее и собрать папку для Fabric. say — что показать игроку. */
    Path install(Set s, Consumer<String> say) throws Exception {
        if (s.files == null) return base;
        Files.createDirectories(dir.resolve("sets"));
        List<Mod> need = new ArrayList<>();
        for (Mod m : s.files) if (!have(m)) need.add(m);
        if (!need.isEmpty()) {
            long all = need.stream().mapToLong(Mod::size).sum();
            System.out.println("[моды] качаю " + need.size() + " из " + s.files.size() + ", " + (all >> 10) + " КБ");
            AtomicLong got = new AtomicLong();
            say.accept("Ставим моды режима");
            ExecutorService ex = Executors.newFixedThreadPool(4, r -> {
                Thread t = new Thread(r, "моды режима");
                t.setDaemon(true);
                return t;
            });
            try {
                List<Future<?>> jobs = new ArrayList<>();
                for (Mod m : need) jobs.add(ex.submit(() -> {
                    load(m, n -> say.accept("Ставим моды режима: " + Math.min(99, got.addAndGet(n) * 100 / all) + "%"));
                    return null;
                }));
                for (Future<?> f : jobs) f.get();
            } catch (java.util.concurrent.ExecutionException e) {
                throw new IOException("моды режима не скачались: " + e.getCause().getMessage(), e.getCause());
            } finally {
                ex.shutdownNow();
            }
        }
        Path out = dir.resolve("sets").resolve(s.key);
        Files.createDirectories(out);
        List<String> names = new ArrayList<>(List.of("honoka-dual.jar"));
        place(base.resolve("honoka-dual.jar"), out.resolve("honoka-dual.jar"));
        for (Mod m : s.files) {
            place(blob(m), out.resolve(m.file));
            names.add(m.file);
        }
        try (Stream<Path> l = Files.list(out)) { // в папке — ровно набор: подложенный туда мод Fabric тоже бы запустил
            for (Path p : l.toList()) if (!names.contains(p.getFileName().toString())) Files.delete(p);
        }
        return out;
    }

    private Path blob(Mod m) {
        return dir.resolve(m.sha);
    }

    /** Есть и цел; нет — взять у лаунчера, если у него тот же файл. */
    private boolean have(Mod m) throws IOException {
        Path b = blob(m);
        if (Files.isRegularFile(b) && Files.size(b) == m.size && sha(b).equals(m.sha)) return true;
        Path own = base.resolve(m.file);
        if (!Files.isRegularFile(own) || Files.size(own) != m.size || !sha(own).equals(m.sha)) return false;
        Files.copy(own, b, StandardCopyOption.REPLACE_EXISTING);
        return true;
    }

    private void load(Mod m, Consumer<Long> step) throws Exception {
        Path tmp = dir.resolve(m.sha + ".part");
        for (int i = 1; ; i++) {
            long had = 0;
            try {
                HttpResponse<InputStream> r = http.send(HttpRequest.newBuilder(URI.create(m.url)).timeout(Duration.ofSeconds(20)).header("User-Agent", "cadance-launcher").build(), HttpResponse.BodyHandlers.ofInputStream());
                try (InputStream in = r.body(); var out = Files.newOutputStream(tmp)) {
                    if (r.statusCode() != 200) throw new IOException("ответ " + r.statusCode());
                    byte[] b = new byte[64 << 10];
                    for (int n; (n = in.read(b)) > 0; ) {
                        out.write(b, 0, n);
                        had += n;
                        step.accept((long) n);
                        if (had > m.size) throw new IOException("файл больше, чем обещано");
                    }
                }
                if (!sha(tmp).equals(m.sha)) throw new IOException("файл пришёл повреждённым");
                Files.move(tmp, blob(m), StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (IOException e) {
                step.accept(-had);
                Files.deleteIfExists(tmp);
                if (i == 3) throw new IOException(m.file + ": " + e.getMessage());
                Thread.sleep(700L * i);
            }
        }
    }

    /** Жёсткая ссылка (мгновенно и без второго места на диске), не вышло — копия. Стоит такой же — не трогать: файл может быть открыт. */
    private static void place(Path from, Path to) throws IOException {
        if (Files.isRegularFile(to) && Files.size(to) == Files.size(from) && sha(to).equals(sha(from))) return;
        Files.deleteIfExists(to);
        try {
            Files.createLink(to, from);
        } catch (IOException | UnsupportedOperationException e) {
            Files.copy(from, to);
        }
    }

    /** Файлы, которых нет ни в одном из этих наборов, не нужны. Открытые Windows удалить не даст — в другой раз. */
    void clean(Set... keep) {
        try (Stream<Path> l = Files.list(dir)) {
            for (Path p : l.toList()) {
                String n = p.getFileName().toString();
                if (!n.matches("[0-9a-f]{64}(\\.part)?")) continue;
                boolean use = false;
                for (Set s : keep) use |= s.files != null && s.files.stream().anyMatch(m -> m.sha.equals(n));
                if (!use) try {
                    Files.deleteIfExists(p);
                } catch (IOException e) { /* занят */ }
            }
        } catch (IOException e) { /* папки ещё нет */ }
        try (Stream<Path> l = Files.list(dir.resolve("sets"))) {
            for (Path d : l.toList()) {
                boolean use = false;
                for (Set s : keep) use |= s.key.equals(d.getFileName().toString());
                if (use) continue;
                try (Stream<Path> f = Files.list(d)) {
                    for (Path p : f.toList()) Files.deleteIfExists(p);
                }
                Files.deleteIfExists(d);
            }
        } catch (IOException e) { /* прошлый набор ещё открыт */ }
    }

    static String sha(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha(Path p) throws IOException {
        return sha(Files.readAllBytes(p));
    }
}
