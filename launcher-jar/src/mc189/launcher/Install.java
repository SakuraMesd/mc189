package mc189.launcher;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Установка и запуск (то же, что launcher/src/install.rs, но на Java и для любой ОС): Java от Mojang, Minecraft 1.8.9,
 * библиотеки и natives под эту ОС, ресурсы, OptiFine игрока, наш загрузчик модов (вшит в этот jar).
 */
public final class Install {
    static final String VERSION = "1.8.9";
    static final String MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    static final String JAVA_ALL = "https://launchermeta.mojang.com/v1/products/java-runtime/2ec0cc96c44e5a76b9c8b7c39df7210883d12871/all.json";
    static final String MAVEN = "https://repo1.maven.org/maven2/";
    static final String[][] LOADER_LIBS = {
            {"org/ow2/asm/asm/9.8/asm-9.8.jar", "dc19ecb3f7889b7860697215cae99c0f9b6f6b4b"},
            {"org/ow2/asm/asm-tree/9.8/asm-tree-9.8.jar", "018419ca5b77a2f81097c741e7872e6ab8d2f40d"}};
    static final String LOADER_MAIN = "mc189.loader.Main";
    static final Charset UTF8 = Charset.forName("UTF-8");

    // ---------- ОС ----------

    enum Os { WINDOWS, MAC, LINUX }

    static final Os OS;
    static {
        String n = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        OS = n.contains("win") ? Os.WINDOWS : n.contains("mac") || n.contains("darwin") ? Os.MAC : Os.LINUX;
    }
    static final boolean ARM = System.getProperty("os.arch", "").contains("aarch64") || System.getProperty("os.arch", "").contains("arm");

    /** имя ОС в правилах библиотек Mojang */
    static String mojangOs() {
        return OS == Os.WINDOWS ? "windows" : OS == Os.MAC ? "osx" : "linux";
    }

    /** платформа в манифесте Java Mojang */
    static String javaPlatform() {
        if (OS == Os.WINDOWS) return "windows-x64";
        // Mac — всегда x64 (на Apple Silicon через Rosetta): у LWJGL 2 (1.8.9) под Mac есть только x64
        if (OS == Os.MAC) return "mac-os";
        return "linux";
    }

    // ---------- прогресс ----------

    /** Что видит окно лаунчера. */
    static final class Progress {
        volatile String status = "";
        /** ход загрузки: байты (в КБ) или файлы */
        volatile int done, total;
        /** сколько файлов скачано за эту установку (починка: сколько исправлено) */
        final AtomicInteger fetched = new AtomicInteger();
        final List<String> log = Collections.synchronizedList(new ArrayList<String>());
        Runnable onChange = new Runnable() { public void run() {} };

        void status(String s) { log.add(s); status = s; done = 0; total = 0; onChange.run(); }
        void log(String s) { log.add(s); onChange.run(); }
    }

    // ---------- пути ----------

    static final class Paths {
        final File root;
        /** переезд в system/ пока не вышел (открыта игра) — всё на прежних местах (Home) */
        final boolean legacy;

        Paths() {
            String home = System.getProperty("user.home");
            if (OS == Os.WINDOWS) {
                String la = System.getenv("LOCALAPPDATA");
                root = new File(la != null ? la : home, "MC189"); // тот же каталог, что у Launcher189.exe
            } else if (OS == Os.MAC) {
                root = new File(home, "Library/Application Support/MC189");
            } else {
                root = new File(home, ".mc189");
            }
            legacy = Home.legacy(root);
        }
        /** личное игрока: настройки, снимки, паки, скин */
        File game() { return new File(root, "game"); }
        /** то же для 26.3 */
        File game26() { return legacy ? new File(root, "game-" + OneWindow.V21) : new File(game(), OneWindow.V21); }
        /** всё, чем управляет лаунчер (docs/LAUNCHER-FILES.md) */
        File sys() { return legacy ? root : new File(root, "system"); }
        File mods26() { return legacy ? new File(game26(), "mods") : new File(sys(), "mods"); }
        File libs() { return new File(sys(), "libraries"); }
        File assets() { return new File(sys(), "assets"); }
        File versionDir() { return new File(sys(), "versions/" + VERSION); }
        File natives() { return new File(versionDir(), "natives"); }
        File javaDir(String c) { return new File(sys(), "runtime/" + c); }
        File loaderJar() { return new File(libs(), "mc189/mc189-loader.jar"); }
        File optifineDir() { return new File(sys(), "optifine"); }
    }

    // ---------- сеть и файлы ----------

    static byte[] get(String url) throws IOException {
        IOException last = null;
        for (int i = 0; i < 3; i++) {
            try {
                // вторая попытка — тот же файл на другом адресе Mojang: у части игроков один из них не открывается
                String u = i == 1 ? url.replace("https://launchermeta.mojang.com/", "https://piston-meta.mojang.com/") : url;
                HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(60000);
                c.setRequestProperty("User-Agent", "mc189-launcher");
                if (c.getResponseCode() != 200) throw new IOException(url + ": HTTP " + c.getResponseCode());
                InputStream in = c.getInputStream();
                try {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] b = new byte[65536];
                    for (int n; (n = in.read(b)) > 0; ) {
                        bo.write(b, 0, n);
                        NET.addAndGet(n);
                    }
                    return bo.toByteArray();
                } finally {
                    in.close();
                }
            } catch (IOException e) {
                last = e;
            }
        }
        throw last;
    }

    /** Всего принято по сети, байт — для скорости загрузки. */
    static final AtomicLong NET = new AtomicLong();

    /** «312 из 590 МБ · 8,4 МБ/с · ещё 35 с»; bps 0 — скорость ещё не ясна. */
    static String speed(long got, long all, double bps) {
        java.util.Locale ru = new java.util.Locale("ru");
        StringBuilder s = new StringBuilder(String.format(ru, all < 10 << 20 ? "%.1f из %.1f МБ" : "%.0f из %.0f МБ", got / 1048576.0, all / 1048576.0));
        if (bps < 1024) return s.toString();
        s.append(bps >= 1048576 ? String.format(ru, " · %.1f МБ/с", bps / 1048576) : String.format(ru, " · %.0f КБ/с", bps / 1024));
        long left = Math.round(Math.max(0, all - got) / bps);
        if (left < 2) return s.toString();
        s.append(" · ещё ").append(left < 60 ? left + " с" : left < 3600 ? (left + 30) / 60 + " мин" : left / 3600 + " ч " + left % 3600 / 60 + " мин");
        return s.toString();
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[65536];
        for (int n; (n = in.read(b)) > 0; ) bo.write(b, 0, n);
        return bo.toByteArray();
    }

    static JsonObject json(byte[] b) {
        return new JsonParser().parse(new String(b, UTF8)).getAsJsonObject();
    }

    static JsonObject getJson(String url) throws IOException {
        return json(get(url));
    }

    static String sha1(byte[] data) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(data);
            StringBuilder s = new StringBuilder();
            for (byte x : d) s.append(String.format("%02x", x & 0xFF));
            return s.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static byte[] read(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try { return readAll(in); } finally { in.close(); }
    }

    static final AtomicInteger TMP = new AtomicInteger();
    /** своё у каждого процесса: два лаунчера сразу не пишут в один временный файл */
    static final String TMP_ID = Long.toString(new java.util.Random().nextLong() & Long.MAX_VALUE, 36);

    /** Запись через временный файл (своё имя у каждой записи — потоки и процессы не мешают друг другу). */
    static void write(File f, byte[] b) throws IOException {
        f.getParentFile().mkdirs();
        File tmp = new File(f.getPath() + "." + TMP_ID + "-" + TMP.incrementAndGet() + ".part");
        FileOutputStream o = new FileOutputStream(tmp);
        try { o.write(b); } finally { o.close(); }
        if (f.exists() && !f.delete() && f.exists()) { tmp.delete(); throw new IOException("не заменить " + f); }
        if (!tmp.renameTo(f)) {
            tmp.delete();
            // тот же файл уже положил другой поток — годится, если он такой же
            if (!(f.isFile() && f.length() == b.length)) throw new IOException("не переименовать " + tmp);
        }
    }

    static String str(JsonObject o, String k) throws IOException {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull()) throw new IOException("нет поля " + k);
        return e.getAsString();
    }

    static String optStr(JsonObject o, String k) {
        JsonElement e = o == null ? null : o.get(k);
        return e == null || e.isJsonNull() ? null : e.getAsString();
    }

    static long optLong(JsonObject o, String k) {
        JsonElement e = o == null ? null : o.get(k);
        return e == null || e.isJsonNull() ? -1 : e.getAsLong();
    }

    static JsonObject obj(JsonObject o, String k) {
        JsonElement e = o == null ? null : o.get(k);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    static final class Job {
        final String url, sha1;
        final File path;
        final long size;
        boolean exec;
        /**
         * Можно доверять штампу (только данные — ресурсы и их индекс). Код (client.jar, библиотеки, Java) проверяется
         * полной sha1 при каждом запуске: подменённый jar не должен запуститься ни разу (загрузчик классов подписи не
         * проверяет — docs/FAST-START.md З2/З3).
         */
        boolean stamp;

        Job(String url, File path, String sha1, long size) {
            this.url = url;
            this.path = path;
            this.sha1 = sha1;
            this.size = size;
            Home.KNOWN.add(Home.key(path)); // остальное в system/ — лишнее
        }

        Job(JsonObject d, File path) throws IOException { this(str(d, "url"), path, optStr(d, "sha1"), optLong(d, "size")); }

        boolean ok() {
            if (!path.isFile()) return false;
            if (size >= 0 && path.length() != size) return false;
            // большие наборы (ресурсы) сверяем по размеру, jar-ы — по sha1
            if (sha1 != null && (size < 0 || size > 64 * 1024)) {
                if (stamp) return Stamps.sha1Ok(path, sha1);
                try { return sha1(read(path)).equals(sha1); } catch (IOException e) { return false; }
            }
            return true;
        }

        void fetch() throws IOException {
            String last = "";
            for (int i = 0; i < 3; i++) {
                byte[] b = get(url);
                if (sha1 != null && !sha1(b).equals(sha1)) { last = "sha1 не совпал"; continue; }
                write(path, b);
                if (exec) path.setExecutable(true, false);
                if (sha1 != null && stamp) Stamps.ok(path, sha1); // sha1 только что сверена по скачанным байтам
                return;
            }
            throw new IOException(url + ": " + last);
        }
    }

    // ---------- штамп проверенных файлов (docs/FAST-START.md З3) ----------

    /**
     * Файл ресурсов, прошедший полную sha1, записывается в штамп (размер, время изменения, ожидаемая sha1, когда
     * проверен). Пока размер и время те же, а sha1 у Mojang не менялась, при запуске файл не читается; полная проверка —
     * фоном после запуска игры ({@link #verifyLater}) или сразу, если установка упала: испорченный выпадает из штампа и
     * скачивается заново. Старше суток (или «из будущего» — часы уходили вперёд) — проверка сразу. Тот же файл и формат,
     * что у Launcher189.exe (launcher/src/install.rs); пишут его несколько процессов — при записи свежий файл с диска
     * сливается со своими изменениями (свои записи и удаления поверх, чужие удаления не воскрешаем).
     */
    static final class Stamps {
        static final String FILE = "verified-v1.txt";
        static final long MAX_AGE = 24 * 3600;
        /** «когда проверен» позже текущего времени больше чем на это — штамп не годится */
        static final long FUTURE_SLACK = 300;
        static File root;
        /** ключ — путь от корня через «/»: {размер, время изменения мс, когда проверен} и sha1 */
        static final Map<String, long[]> nums = new HashMap<String, long[]>();
        static final Map<String, String> sums = new HashMap<String, String>();
        static final List<String[]> later = new ArrayList<String[]>();
        /** изменённые и удалённые этим процессом с последней записи */
        static final Set<String> touched = new HashSet<String>(), removed = new HashSet<String>();

        static long now() { return System.currentTimeMillis() / 1000; }

        /** Проверка в момент at ещё годится сейчас: не старше суток и не из будущего. */
        static boolean fresh(long at, long now) {
            return at <= now + FUTURE_SLACK && now - at < MAX_AGE;
        }

        static String key(File f) {
            if (root == null) return null;
            String r = root.getAbsolutePath(), p = f.getAbsolutePath();
            if (!p.startsWith(r + File.separator)) return null;
            return p.substring(r.length() + 1).replace('\\', '/');
        }

        static void parse(File f, Map<String, long[]> n, Map<String, String> s) {
            if (!f.isFile()) return;
            try {
                for (String l : new String(read(f), UTF8).split("\n")) {
                    String[] x = l.split("\t", 5);
                    if (x.length != 5) continue;
                    try {
                        n.put(x[4], new long[] {Long.parseLong(x[0]), Long.parseLong(x[1]), Long.parseLong(x[3])});
                        s.put(x[4], x[2]);
                    } catch (NumberFormatException ignored) {}
                }
            } catch (IOException ignored) {}
        }

        static synchronized void load(File r) {
            root = r;
            nums.clear(); sums.clear(); later.clear(); touched.clear(); removed.clear();
            parse(new File(r, FILE), nums, sums);
        }

        static synchronized void save() {
            if (root == null || (touched.isEmpty() && removed.isEmpty())) return;
            File f = new File(root, FILE);
            Map<String, long[]> n = new HashMap<String, long[]>();
            Map<String, String> s = new HashMap<String, String>();
            parse(f, n, s);
            for (String k : touched) {
                long[] v = nums.get(k);
                if (v != null) { n.put(k, v.clone()); s.put(k, sums.get(k)); }
            }
            for (String k : removed) { n.remove(k); s.remove(k); }
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, long[]> e : n.entrySet()) {
                long[] v = e.getValue();
                sb.append(v[0]).append('\t').append(v[1]).append('\t').append(s.get(e.getKey())).append('\t').append(v[2]).append('\t').append(e.getKey()).append('\n');
            }
            try {
                write(f, sb.toString().getBytes(UTF8));
                touched.clear(); removed.clear();
                nums.clear(); nums.putAll(n); sums.clear(); sums.putAll(s);
            } catch (IOException ignored) {}
        }

        static synchronized void ok(File f, String sha1) {
            String k = key(f);
            if (k == null || !f.isFile()) return;
            nums.put(k, new long[] {f.length(), f.lastModified(), now()});
            sums.put(k, sha1);
            touched.add(k); removed.remove(k);
        }

        static synchronized void drop(String k) {
            nums.remove(k); sums.remove(k);
            removed.add(k); touched.remove(k);
        }

        /** Верна ли sha1: по штампу (тогда — в список фоновой проверки) или полной проверкой. */
        static boolean sha1Ok(File f, String sha1) {
            synchronized (Stamps.class) {
                String k = key(f);
                long[] n = k == null ? null : nums.get(k);
                if (n != null && n[0] == f.length() && n[1] == f.lastModified() && sha1.equals(sums.get(k)) && fresh(n[2], now())) {
                    later.add(new String[] {f.getPath(), sha1});
                    return true;
                }
            }
            boolean ok;
            try { ok = sha1(read(f)).equals(sha1); } catch (IOException e) { ok = false; }
            if (ok) ok(f, sha1);
            return ok;
        }
    }

    /** Полная проверка файлов, принятых по штампу: испорченные — из штампа вон. Возвращает их; проверено — в n[0]. */
    static List<File> recheck(int[] n) {
        List<String[]> list;
        synchronized (Stamps.class) {
            list = new ArrayList<String[]>(Stamps.later);
            Stamps.later.clear();
        }
        n[0] = list.size();
        List<File> bad = new ArrayList<File>();
        for (String[] e : list) {
            File f = new File(e[0]);
            boolean ok;
            try { ok = sha1(read(f)).equals(e[1]); } catch (IOException x) { ok = false; }
            synchronized (Stamps.class) {
                String k = Stamps.key(f);
                if (k == null) continue;
                if (ok) {
                    long[] v = Stamps.nums.get(k);
                    if (v != null) { v[2] = Stamps.now(); Stamps.touched.add(k); } // проверено заново — срок штампа с этого раза
                } else {
                    Stamps.drop(k);
                    bad.add(f);
                }
            }
        }
        Stamps.save();
        return bad;
    }

    /** Полная проверка файлов, принятых при запуске по штампу (фоном, после запуска игры): {проверено, испорчено}. */
    static int[] verifyLater(Progress p) {
        int[] n = new int[1];
        List<File> bad = recheck(n);
        for (File f : bad) p.log("Файл повреждён: " + f + " — при следующем запуске скачается заново. Перезапусти игру.");
        return new int[] {n[0], bad.size()};
    }

    /** Качает список файлов в 16 потоков (уже скачанные пропускает). */
    static void downloadAll(final Progress p, final String what, List<Job> all) throws IOException {
        // в индексе ресурсов один и тот же файл встречается под разными именами — качаем его один раз
        final List<Job> jobs = new ArrayList<Job>();
        Set<String> seen = new HashSet<String>();
        for (Job j : all) if (seen.add(j.path.getAbsolutePath()) && !j.ok()) jobs.add(j);
        if (jobs.isEmpty()) return;
        p.log(what + ": скачиваю " + jobs.size() + " файлов");
        long sum = 0;
        for (Job j : jobs) sum += Math.max(0, j.size);
        final long bytes = sum, net0 = NET.get();
        final boolean big = bytes > 3 << 20; // мелочь — по числу файлов
        p.total = big ? (int) (bytes >> 10) : jobs.size();
        p.done = 0;
        p.status = what + (big ? "…" : ": 0/" + jobs.size());
        final AtomicInteger done = new AtomicInteger();
        final AtomicBoolean end = new AtomicBoolean();
        if (big) {
            Thread t = new Thread("скорость загрузки") {
                @Override
                public void run() {
                    java.util.ArrayDeque<long[]> w = new java.util.ArrayDeque<long[]>(); // последние 6 с: время, байты
                    while (!end.get()) {
                        long got = Math.min(bytes, NET.get() - net0), now = System.nanoTime();
                        w.add(new long[] {now, got});
                        while (w.size() > 2 && now - w.peek()[0] > 6_000_000_000L) w.poll();
                        double dt = (now - w.peek()[0]) / 1e9;
                        p.done = (int) (got >> 10);
                        p.status = what + ": " + speed(got, bytes, dt < 0.9 ? 0 : (got - w.peek()[1]) / dt);
                        p.onChange.run();
                        try {
                            Thread.sleep(400);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }
            };
            t.setDaemon(true);
            t.start();
        }
        final AtomicReference<IOException> err = new AtomicReference<IOException>();
        ExecutorService ex = Executors.newFixedThreadPool(16);
        for (final Job j : jobs) {
            ex.execute(new Runnable() {
                public void run() {
                    if (err.get() != null) return;
                    try {
                        j.fetch();
                        int n = done.incrementAndGet();
                        p.fetched.incrementAndGet();
                        if (big) return;
                        p.done = n;
                        p.status = what + ": " + n + "/" + jobs.size();
                        p.onChange.run();
                    } catch (IOException e) {
                        err.compareAndSet(null, e);
                    }
                }
            });
        }
        ex.shutdown();
        try { ex.awaitTermination(1, TimeUnit.DAYS); } catch (InterruptedException e) { throw new IOException(e); } finally { end.set(true); }
        if (err.get() != null) throw err.get();
    }

    // ---------- Java ----------

    /** Компонент Java у Mojang: 25 → java-runtime-epsilon, 8 → jre-legacy. */
    static String javaComponent(int major) {
        return major == 8 ? "jre-legacy" : "java-runtime-epsilon";
    }

    /** Найти bin/java(w) в распакованной Java (на Mac — внутри jre.bundle/Contents/Home). */
    static File findJava(File dir, boolean gui) {
        String name = OS == Os.WINDOWS ? (gui ? "javaw.exe" : "java.exe") : "java";
        File[] cands = {new File(dir, "bin/" + name), new File(dir, "jre.bundle/Contents/Home/bin/" + name)};
        for (File f : cands) if (f.isFile()) return f;
        return null;
    }

    static File installJava(Progress p, Paths paths, int major) throws IOException {
        String comp = javaComponent(major);
        File dir = paths.javaDir(comp);
        File marker = new File(dir, ".ok");
        File java = findJava(dir, true);
        if (java != null && marker.isFile()) return java;
        String what = "Java " + major;
        p.status(what + ": получаю список файлов");
        JsonObject all = getJson(JAVA_ALL);
        JsonObject plat = obj(all, javaPlatform());
        JsonArray arr = plat == null || !plat.has(comp) ? null : plat.getAsJsonArray(comp);
        if (arr == null || arr.size() == 0) throw new IOException("у Mojang нет " + comp + " для " + javaPlatform());
        JsonObject man = getJson(str(obj(arr.get(0).getAsJsonObject(), "manifest"), "url"));
        List<Job> jobs = new ArrayList<Job>();
        List<String[]> links = new ArrayList<String[]>();
        for (Map.Entry<String, JsonElement> e : obj(man, "files").entrySet()) {
            JsonObject f = e.getValue().getAsJsonObject();
            File dest = new File(dir, e.getKey());
            String type = optStr(f, "type");
            if ("directory".equals(type)) {
                dest.mkdirs();
            } else if ("file".equals(type)) {
                Job j = new Job(obj(obj(f, "downloads"), "raw"), dest);
                j.exec = f.has("executable") && f.get("executable").getAsBoolean();
                jobs.add(j);
            } else if ("link".equals(type)) {
                links.add(new String[] {e.getKey(), optStr(f, "target")});
            }
        }
        downloadAll(p, what, jobs);
        // символьные ссылки в Java для Mac/Linux (например, legal/…): просто копии
        for (String[] l : links) {
            File dest = new File(dir, l[0]);
            File target = new File(dest.getParentFile(), l[1]);
            if (!dest.exists() && target.isFile()) write(dest, read(target));
        }
        java = findJava(dir, true);
        if (java == null) throw new IOException("после скачивания нет java в " + dir);
        write(marker, "ok".getBytes(UTF8));
        return java;
    }

    // ---------- Minecraft ----------

    static boolean rulesAllow(JsonObject lib) {
        if (!lib.has("rules")) return true;
        boolean allow = false;
        for (JsonElement re : lib.getAsJsonArray("rules")) {
            JsonObject r = re.getAsJsonObject();
            String os = optStr(obj(r, "os"), "name");
            if (os == null || os.equals(mojangOs())) allow = "allow".equals(optStr(r, "action"));
        }
        return allow;
    }

    static final class Installed {
        File java;
        int javaMajor;
        String logArg;
        File logConfig;
        List<File> classpath = new ArrayList<File>();
        File clientJar;
        /** режимы на 1.21.11 (docs/DUAL.md): библиотеки и аргументы для окна; пусто — без них */
        List<String> dual = new ArrayList<String>();
        JsonObject version;
        File optifine;
        /** папка с текстурами блоков новой версии (в classpath) */
        File modern;
    }

    /** Свежая версия, из которой взяты новые блоки (loader/tools/make_modern_blocks.py): из её client.jar берём только
     *  текстуры блоков и кладём папкой в classpath. Сами файлы Mojang мы не раздаём. То же в launcher/src/install.rs. */
    static final String MODERN = "26.3",
            MODERN_URL = "https://piston-data.mojang.com/v1/objects/e877b6a07acd633fb3bb475002175cec036e7b87/client.jar",
            MODERN_SHA1 = "e877b6a07acd633fb3bb475002175cec036e7b87";
    static final String OFFHAND_SHA1 = "ba2df812c2d12e0219c489c4cd9a5e1f0760f5bd";
    static final String[][] OFFHAND_ASSETS = {
        {"assets/minecraft/textures/gui/sprites/hud/hotbar_offhand_left.png", "assets/minecraft/textures/gui/mc189_offhand_hud.png"},
        {"assets/minecraft/textures/gui/sprites/container/slot/shield.png", "assets/minecraft/textures/gui/mc189_offhand_slot.png"}
    };

    /** Карта «текстура 1.8.9 = текстура 26.3» (launcher/assets/retexture.txt, кладётся в jar сборкой). */
    static String retexture() throws IOException {
        if (Update.retexture != null) return Update.retexture; // свежая с хоста (Update.java)
        InputStream in = Install.class.getResourceAsStream("/retexture.txt");
        if (in == null) return "";
        try {
            return new String(readAll(in), "UTF-8");
        } finally {
            in.close();
        }
    }

    /** FNV-1a от карты — тот же, что в Rust-лаунчере: смена карты → .done не совпадёт → текстуры распакуются заново. */
    static String retextureHash(String map) throws IOException {
        int h = 0x811c9dc5;
        for (byte b : map.getBytes("UTF-8")) h = (h ^ (b & 0xff)) * 0x01000193;
        return String.format("%08x", h);
    }

    /** Звуки блоков 26.3 (loader/tools/make_modern_sounds.py, launcher/assets/modern_sounds.txt в jar): «sha1 размер путь». */
    static void installModernSounds(Progress p, File dir) throws IOException {
        String list = Update.modernSounds; // свежий с хоста (Update.java) или вшитый
        if (list == null) {
            InputStream in = Install.class.getResourceAsStream("/modern_sounds.txt");
            if (in == null) return;
            try {
                list = new String(readAll(in), "UTF-8");
            } finally {
                in.close();
            }
        }
        File mark = new File(dir, ".sounds");
        String want = retextureHash(list); // тот же FNV-1a, что fnv() в Rust-лаунчере
        if (mark.isFile() && want.equals(new String(read(mark), "UTF-8"))) return;
        File base = new File(dir, "assets/mc189s/sounds");
        List<Job> jobs = new ArrayList<Job>();
        for (String line : list.split("\n")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] f = line.split(" ", 3);
            if (f.length < 3 || f[0].length() != 40 || f[2].contains("..") || f[2].contains("\\") || f[2].startsWith("/")) continue;
            jobs.add(new Job("https://resources.download.minecraft.net/" + f[0].substring(0, 2) + "/" + f[0], new File(base, f[2] + ".ogg"), f[0], Long.parseLong(f[1])));
        }
        downloadAll(p, "Звуки блоков 26.3", jobs);
        write(mark, want.getBytes("UTF-8"));
        p.log("Звуки блоков 26.3: " + jobs.size() + " файлов");
    }

    static void sounds(Progress p, File dir) {
        try { // звуки — не повод не запустить игру
            installModernSounds(p, dir);
        } catch (IOException e) {
            p.log("Звуки блоков 26.3 не скачаны (" + e.getMessage() + ") — у новых блоков будут обычные звуки");
        }
    }

    static File installModern(Progress p, Paths paths) throws IOException {
        File dir = new File(new File(paths.sys(), "modern"), MODERN), mark = new File(dir, ".done");
        String map = retexture(), want = MODERN_SHA1 + "+" + retextureHash(map) + "+items1+chest1";
        if (mark.isFile() && want.equals(new String(read(mark), "UTF-8"))) {
            try { // значки второй руки — не повод не запустить игру
                installOffhandAssets(p, paths, dir);
            } catch (IOException e) {
                p.log("Значки второй руки не установлены (" + e.getMessage() + ") — игра запустится без них");
            }
            sounds(p, dir);
            return dir;
        }
        File jar = new File(new File(paths.sys(), "modern"), MODERN + "-client.jar");
        List<Job> one = new ArrayList<Job>();
        one.add(new Job(MODERN_URL, jar, MODERN_SHA1, -1));
        int was = p.fetched.get();
        downloadAll(p, "Блоки " + MODERN, one);
        p.fetched.set(was); // не починка: из этого файла только достают картинки
        p.status("Блоки " + MODERN + ": текстуры");
        int n = 0;
        ZipFile z = new ZipFile(jar);
        try {
            for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                if (!(name.startsWith("assets/minecraft/textures/block/") || name.startsWith("assets/minecraft/textures/item/") || name.startsWith("assets/minecraft/textures/entity/chest/")) || name.contains("..") || !(name.endsWith(".png") || name.endsWith(".mcmeta"))) continue;
                InputStream in = z.getInputStream(e);
                write(new File(dir, name), readAll(in));
                in.close();
                n++;
            }
        } finally {
            z.close();
        }
        // Старые имена (1.8.9) → новые картинки: игра берёт textures/blocks/<старое>.png из classpath раньше client.jar.
        File blocks = new File(dir, "assets/minecraft/textures/blocks"), nw = new File(dir, "assets/minecraft/textures/block");
        int r = 0;
        for (String line : map.split("\n")) {
            line = line.trim();
            int eq = line.indexOf('=');
            if (line.isEmpty() || line.startsWith("#") || eq < 0) continue;
            String o = line.substring(0, eq), nn = line.substring(eq + 1);
            if (o.contains("/") || o.contains("\\") || o.contains("..") || nn.contains("/") || nn.contains("\\") || nn.contains("..")) continue;
            File src = new File(nw, nn + ".png");
            if (!src.isFile()) continue;
            write(new File(blocks, o + ".png"), read(src));
            File meta = new File(nw, nn + ".png.mcmeta");
            // .mcmeta — только с анимацией: у старой текстуры других разделов не было
            if (meta.isFile() && new String(read(meta), "UTF-8").contains("\"animation\"")) write(new File(blocks, o + ".png.mcmeta"), read(meta));
            r++;
        }
        write(mark, want.getBytes("UTF-8"));
        jar.delete();
        p.log("Блоки " + MODERN + ": " + n + " текстур, " + r + " заменяют старые");
        try { // значки второй руки — не повод не запустить игру
                installOffhandAssets(p, paths, dir);
            } catch (IOException e) {
                p.log("Значки второй руки не установлены (" + e.getMessage() + ") — игра запустится без них");
            }
        sounds(p, dir);
        return dir;
    }

    static void installOffhandAssets(Progress p, Paths paths, File dir) throws IOException {
        File mark = new File(dir, ".offhand-1.21.11");
        boolean installed = mark.isFile() && OFFHAND_SHA1.equals(new String(read(mark), "UTF-8"));
        for (String[] asset : OFFHAND_ASSETS) installed &= new File(dir, asset[1]).isFile();
        if (installed) return;
        File jar = new File(new File(paths.sys(), "modern"), "1.21.11-client.jar");
        List<Job> one = new ArrayList<Job>();
        one.add(new Job("https://piston-data.mojang.com/v1/objects/" + OFFHAND_SHA1 + "/client.jar", jar, OFFHAND_SHA1, -1));
        int was = p.fetched.get();
        downloadAll(p, "Ресурсы 1.21.11", one);
        p.fetched.set(was); // не починка: из этого файла только достают картинки
        ZipFile z = new ZipFile(jar);
        try {
            for (String[] asset : OFFHAND_ASSETS) {
                ZipEntry entry = z.getEntry(asset[0]);
                if (entry == null) throw new IOException("Нет ресурса 1.21.11: " + asset[0]);
                InputStream in = z.getInputStream(entry);
                try { write(new File(dir, asset[1]), readAll(in)); }
                finally { in.close(); }
            }
        } finally { z.close(); }
        write(mark, OFFHAND_SHA1.getBytes("UTF-8"));
        jar.delete();
    }

    static Installed install(Progress p, Paths paths, int javaMajor) throws IOException {
        Stamps.load(paths.sys());
        Home.KNOWN.clear();
        try {
            try {
                return installInner(p, paths, javaMajor);
            } catch (Exception e) {
                // упало (например, не разобрать индекс ресурсов) — возможно, из-за файла, принятого по штампу: проверить
                // такие файлы полностью сейчас (фоновая проверка после запуска игры не наступит) и, если нашлись
                // испорченные, повторить уже с полной проверкой — они скачаются заново
                List<File> bad = recheck(new int[1]);
                if (bad.isEmpty()) throw e instanceof IOException ? (IOException) e : new IOException(e.toString(), e);
                p.log("Файлы, принятые по штампу, испорчены (" + bad.size() + ") — проверяю и скачиваю заново");
                try {
                    return installInner(p, paths, javaMajor);
                } catch (RuntimeException r) {
                    throw new IOException(r.toString(), r);
                }
            }
        } finally {
            Stamps.save();
        }
    }

    static Installed installInner(Progress p, Paths paths, int javaMajor) throws IOException {
        Installed in = new Installed();
        in.javaMajor = javaMajor;
        Update.check(p, paths.sys()); // свежие загрузчик и списки с хоста (docs/CLIENT-UPDATES.md)
        in.java = installJava(p, paths, javaMajor);

        p.status("Minecraft 1.8.9: описание версии");
        File vjson = new File(paths.versionDir(), VERSION + ".json");
        JsonObject version;
        try {
            version = json(read(vjson));
        } catch (Exception e) {
            String url = null;
            for (JsonElement v : getJson(MANIFEST).getAsJsonArray("versions")) {
                if (VERSION.equals(optStr(v.getAsJsonObject(), "id"))) url = optStr(v.getAsJsonObject(), "url");
            }
            if (url == null) throw new IOException("в манифесте Mojang нет 1.8.9");
            byte[] b = get(url);
            write(vjson, b);
            version = json(b);
        }
        in.version = version;

        in.clientJar = new File(paths.versionDir(), VERSION + ".jar");
        List<Job> jobs = new ArrayList<Job>();
        jobs.add(new Job(obj(obj(version, "downloads"), "client"), in.clientJar));
        List<File> natives = new ArrayList<File>();
        for (JsonElement le : version.getAsJsonArray("libraries")) {
            JsonObject lib = le.getAsJsonObject();
            if (!rulesAllow(lib)) continue;
            JsonObject dl = obj(lib, "downloads");
            JsonObject a = obj(dl, "artifact");
            if (a != null) {
                File f = new File(paths.libs(), str(a, "path"));
                in.classpath.add(f);
                jobs.add(new Job(a, f));
            }
            String key = optStr(obj(lib, "natives"), mojangOs());
            if (key != null) {
                JsonObject c = obj(obj(dl, "classifiers"), key.replace("${arch}", "64"));
                if (c != null) {
                    File f = new File(paths.libs(), str(c, "path"));
                    natives.add(f);
                    jobs.add(new Job(c, f));
                }
            }
        }
        for (String[] l : LOADER_LIBS) jobs.add(new Job(MAVEN + l[0], new File(paths.libs(), l[0]), l[1], -1));
        // Log4Shell: конфиг логов от Mojang, в нём подстановки ${...} в сообщениях выключены
        JsonObject lc = obj(obj(version, "logging"), "client");
        JsonObject lf = obj(lc, "file");
        if (lc == null || lf == null) throw new IOException("в описании версии нет конфига логов — без него игра уязвима к Log4Shell");
        in.logConfig = new File(paths.assets(), "log_configs/" + str(lf, "id"));
        in.logArg = str(lc, "argument");
        jobs.add(new Job(lf, in.logConfig));
        downloadAll(p, "Библиотеки", jobs);

        p.status("Распаковка natives");
        paths.natives().mkdirs();
        for (File n : natives) extractNatives(n, paths.natives());

        p.status("Ресурсы: индекс");
        JsonObject ai = obj(version, "assetIndex");
        File idx = new File(paths.assets(), "indexes/" + str(ai, "id") + ".json");
        Job ij = new Job(str(ai, "url"), idx, optStr(ai, "sha1"), -1);
        ij.stamp = true;
        if (!ij.ok()) ij.fetch();
        jobs = new ArrayList<Job>();
        for (Map.Entry<String, JsonElement> e : obj(json(read(idx)), "objects").entrySet()) {
            JsonObject o = e.getValue().getAsJsonObject();
            String h = str(o, "hash");
            Job j = new Job("https://resources.download.minecraft.net/" + h.substring(0, 2) + "/" + h,
                    new File(paths.assets(), "objects/" + h.substring(0, 2) + "/" + h), h, optLong(o, "size"));
            j.stamp = true; // ресурсы — данные, не код: им можно доверять по штампу
            jobs.add(j);
        }
        downloadAll(p, "Ресурсы", jobs);

        // загрузчик модов: вшитая копия, если изменилась
        byte[] lj = Update.loader; // свежий с хоста (Update.java) или вшитый
        if (lj == null) {
            InputStream ls = Install.class.getResourceAsStream("/mc189-loader.jar");
            if (ls == null) throw new IOException("в лаунчере нет mc189-loader.jar (собирай build-launcher-jar)");
            lj = readAll(ls);
            ls.close();
        }
        File lf2 = paths.loaderJar();
        if (!lf2.isFile() || !Arrays.equals(read(lf2), lj)) write(lf2, lj);

        in.optifine = findOptifine(p, paths, in.java, in.clientJar);
        try { // без текстур новых блоков игра всё равно запустится (будут фиолетовые клетки)
            in.modern = installModern(p, paths);
        } catch (IOException e) {
            p.log("Текстуры новых блоков не скачались: " + e.getMessage());
        }
        if (OneWindow.wanted(javaMajor)) {
            try { // без 1.21.11 игра всё равно запустится, только режимы на ней будут недоступны
                OneWindow.install(p, paths, in);
            } catch (IOException e) {
                in.dual.clear();
                p.log("Режимы на 1.21.11 недоступны: " + e.getMessage());
            }
        }
        p.status("Проверка файлов");
        boolean all = in.modern != null && (!in.dual.isEmpty() || !OneWindow.wanted(javaMajor)) && OneWindow.modsOk;
        List<String> gone = Home.clean(paths, all, javaComponent(javaMajor));
        if (!gone.isEmpty()) p.log("Удалено лишних файлов: " + gone.size() + " — " + gone.subList(0, Math.min(12, gone.size())) + (gone.size() > 12 ? "…" : ""));
        paths.game().mkdirs();
        p.status("Готово");
        return in;
    }

    static void extractNatives(File jar, File dest) throws IOException {
        ZipFile z = new ZipFile(jar);
        try {
            for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                String n = e.getName();
                if (n.startsWith("META-INF") || e.isDirectory() || n.contains("..")) continue;
                File out = new File(dest, n);
                Home.KNOWN.add(Home.key(out));
                InputStream in = z.getInputStream(e);
                byte[] b;
                try { b = readAll(in); } finally { in.close(); }
                if (!out.isFile() || out.length() != b.length || !Arrays.equals(read(out), b)) write(out, b); // подменённый — вернуть
            }
        } finally {
            z.close();
        }
    }

    // ---------- OptiFine ----------

    static boolean isOptifine(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        return n.startsWith("optifine") && n.contains("1.8.9") && n.endsWith(".jar") && !n.contains("ready");
    }

    /** Имя вшитого OptiFine (разрешение автора получено юзером 9 дек 2026); в git его нет — кладёт build-launcher-jar. */
    static final String OPTIFINE = "OptiFine_1.8.9_HD_U_M5.jar";

    /** OptiFine игрока (папка optifine или «Загрузки»), иначе вшитый в лаунчер — тот же порядок, что в install.rs. */
    static File findOptifine(Progress p, Paths paths, File java, File clientJar) throws IOException {
        File dir = paths.optifineDir();
        dir.mkdirs();
        File ready = new File(dir, "OptiFine-1.8.9-ready.jar");
        if (ready.isFile()) return ready;
        File src = null;
        File[] own = dir.listFiles();
        if (own != null) for (File f : own) if (isOptifine(f)) src = f;
        if (src == null) {
            File[] dl = new File(System.getProperty("user.home"), "Downloads").listFiles();
            if (dl != null) for (File f : dl) if (isOptifine(f)) src = f;
            if (src != null) {
                File to = new File(dir, src.getName());
                write(to, read(src));
                p.log("OptiFine взят из Загрузок: " + src);
                src = to;
            }
        }
        if (src == null) {
            InputStream in = Install.class.getResourceAsStream("/optifine.jar");
            if (in != null) {
                try {
                    src = new File(dir, OPTIFINE);
                    write(src, readAll(in));
                } finally {
                    in.close();
                }
                p.log("OptiFine: вшитый в лаунчер");
            }
        }
        if (src == null) {
            p.log("OptiFine не найден — запуск без него. Нажмите «Скачать OptiFine», скачайте файл и снова «Играть».");
            return null;
        }
        // новые сборки OptiFine хранят правки как .xdelta — их собирает штатный Patcher
        boolean xdelta = false;
        ZipFile z = new ZipFile(src);
        try {
            for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) if (en.nextElement().getName().endsWith(".xdelta")) { xdelta = true; break; }
        } finally {
            z.close();
        }
        if (xdelta) {
            p.status("OptiFine: сборка под 1.8.9");
            File jc = findJava(java.getParentFile().getParentFile(), false);
            try {
                Process pr = new ProcessBuilder(jc.getPath(), "-cp", src.getPath(), "optifine.Patcher", clientJar.getPath(), src.getPath(), ready.getPath())
                        .redirectErrorStream(true).start();
                readAll(pr.getInputStream());
                if (pr.waitFor() == 0 && ready.isFile()) return ready;
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            p.log("OptiFine Patcher не сработал — пробую jar как есть");
        }
        write(ready, read(src));
        return ready;
    }

    // ---------- запуск ----------

    static String offlineUuid(String name) {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(("OfflinePlayer:" + name).getBytes(UTF8));
            d[6] = (byte) ((d[6] & 0x0f) | 0x30);
            d[8] = (byte) ((d[8] & 0x3f) | 0x80);
            StringBuilder s = new StringBuilder();
            for (byte x : d) s.append(String.format("%02x", x & 0xFF));
            return s.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * «Проверить файлы»: забыть всё, чему верили на слово (штампы, отметки «установлено»), — установка сверит каждый файл и
     * скачает испорченные. Настройки и снимки игрока не трогает.
     */
    static void distrust(Paths paths) {
        List<File> marks = new ArrayList<File>();
        marks.add(new File(paths.sys(), Stamps.FILE));
        for (String d : new String[] {"runtime", "modern"}) {
            File[] l = new File(paths.sys(), d).listFiles();
            if (l != null) for (File f : l) {
                marks.add(new File(f, ".ok"));
                marks.add(new File(f, ".done"));
            }
        }
        marks.add(new File(paths.optifineDir(), "OptiFine-1.8.9-ready.jar"));
        marks.add(new File(paths.libs(), "mc189/lwjgl2-onewindow.jar.src"));
        for (File f : marks) f.delete();
    }

    /** Запуск игры: без чужих переменных, через которые в Java подсовывают свой код (-javaagent). */
    static ProcessBuilder process(List<String> cmd, Paths paths) {
        ProcessBuilder b = new ProcessBuilder(cmd).directory(paths.game());
        for (String k : new String[] {"JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "CLASSPATH"}) b.environment().remove(k);
        return b;
    }

    static final class Opts {
        String nick, server, gc = "zgc", go = "";
        int ramMb = 2048, vrd;
        boolean jfr, renderer;
        /** -Dmc189.auto: 0 — выключена, 1 — включена, 60:150 — со своими порогами (dual/lw3 Auto) */
        String auto = "0";
    }

    /**
     * Путь загрузчика для -javaagent: модули с сервера смогут править методы на ходу (docs/CLIENT-MODULES.md). Не открылся бы файл или
     * не было бы в нём Premain-Class — Java не запустила бы игру, поэтому: только загрузчик, который это умеет, и только путь от папки
     * игры (в полном бывают русские буквы и «=» — с ними Java файл не находит). Иначе null: игра работает без правок.
     */
    static String agent(File game, File jar) {
        try {
            String rel = game.getAbsoluteFile().toPath().normalize().relativize(jar.getAbsoluteFile().toPath().normalize()).toString().replace('\\', '/');
            if (rel.startsWith("../../../../") || !rel.matches("[ -~&&[^=]]+")) return null;
            java.util.jar.JarFile j = new java.util.jar.JarFile(jar, false);
            try {
                return j.getManifest() != null && "mc189.loader.Agent".equals(j.getManifest().getMainAttributes().getValue("Premain-Class")) ? rel : null;
            } finally {
                j.close();
            }
        } catch (Exception e) {
            return null;
        }
    }

    static List<String> command(Paths paths, Installed in, Opts o) {
        String host = o.server, port = "25565";
        int c = o.server.lastIndexOf(':');
        if (c > 0) {
            try { Integer.parseInt(o.server.substring(c + 1)); host = o.server.substring(0, c); port = o.server.substring(c + 1); } catch (NumberFormatException ignored) {}
        }
        List<File> cp = new ArrayList<File>();
        cp.add(paths.loaderJar());
        if (in.modern != null) cp.add(in.modern);
        for (String[] l : LOADER_LIBS) cp.add(new File(paths.libs(), l[0]));
        if (in.optifine != null) cp.add(in.optifine);
        cp.addAll(in.classpath);
        cp.add(in.clientJar);
        StringBuilder cps = new StringBuilder();
        for (File f : cp) cps.append(cps.length() > 0 ? File.pathSeparator : "").append(f.getPath());

        List<String> a = new ArrayList<String>();
        a.add(in.java.getPath());
        // вся память сразу: Java не тратит время на расширение кучи во время игры. Без -XX:+AlwaysPreTouch: он трогал
        // каждую страницу кучи до старта — +1,1 с к каждому запуску (docs/FAST-START.md З1)
        if (in.dual.isEmpty()) {
            a.add("-Xmx" + o.ramMb + "M");
            a.add("-Xms" + o.ramMb + "M");
        } else {
            OneWindow.flags(a, paths, o); // две игры в одном процессе: память по мере надобности
        }
        if (in.javaMajor >= 25) {
            if (!in.dual.isEmpty()) { /* сборщик уже выбран: OneWindow.flags */ } else if ("g1".equals(o.gc)) { a.add("-XX:+UseG1GC"); a.add("-XX:MaxGCPauseMillis=10"); } else a.add("-XX:+UseZGC");
            a.add("-XX:+UseCompactObjectHeaders");
            if (o.jfr) {
                File dir = new File(paths.game(), "bench");
                dir.mkdirs();
                a.add("-XX:StartFlightRecording=settings=profile,maxsize=300m,dumponexit=true,filename=" + new File(dir, "rec-" + System.currentTimeMillis() / 1000 + ".jfr"));
            }
            // старые LWJGL 2 / Netty / OptiFine лезут во внутренности JDK
            for (String m : new String[] {"java.base/java.lang", "java.base/java.lang.reflect", "java.base/java.nio", "java.base/sun.nio.ch", "java.base/java.util", "java.base/java.io", "java.base/java.net", "java.base/jdk.internal.misc", "java.desktop/sun.awt"}) {
                a.add("--add-opens");
                a.add(m + "=ALL-UNNAMED");
            }
            String agent = agent(paths.game(), paths.loaderJar());
            if (agent != null) a.add("-javaagent:" + agent);
            a.add("--enable-native-access=ALL-UNNAMED");
            a.add("--sun-misc-unsafe-memory-access=allow");
        } else {
            a.add("-XX:+UseG1GC");
        }
        if (OS == Os.MAC) a.add("-Xdock:name=Minecraft 1.8.9");
        a.add(in.logArg.replace("${path}", in.logConfig.getPath()));
        a.add("-Dlog4j2.formatMsgNoLookups=true");
        a.add("-Dfile.encoding=UTF-8");
        a.add("-Dmc189.vrd=" + o.vrd);
        if (!o.go.isEmpty()) a.add("-Dmc189.go=" + o.go); // режим, выбранный в лаунчере: из лобби — сразу в него (loader Dual.go)
        if (o.renderer) a.add("-Dmc189.renderer=1");
        if (in.javaMajor >= 25) { a.add("-Dstdout.encoding=UTF-8"); a.add("-Dstderr.encoding=UTF-8"); }
        a.add("-Djava.library.path=" + paths.natives().getPath());
        a.add("-cp");
        a.add(cps.toString());
        a.add(LOADER_MAIN);
        String uuid = offlineUuid(o.nick);
        if (!in.dual.isEmpty()) OneWindow.writeConf(paths, in, o.nick, uuid);
        String tmpl = optStr(in.version, "minecraftArguments");
        for (String t : (tmpl == null ? "" : tmpl).trim().split("\\s+")) {
            if (t.isEmpty()) continue;
            if (t.equals("${auth_player_name}")) t = o.nick;
            else if (t.equals("${version_name}")) t = VERSION + "-mc189";
            else if (t.equals("${game_directory}")) t = paths.game().getPath();
            else if (t.equals("${assets_root}")) t = paths.assets().getPath();
            else if (t.equals("${assets_index_name}")) t = optStr(obj(in.version, "assetIndex"), "id");
            else if (t.equals("${auth_uuid}")) t = uuid;
            else if (t.equals("${auth_access_token}")) t = "0";
            else if (t.equals("${user_properties}")) t = "{}";
            else if (t.equals("${user_type}")) t = "legacy";
            a.add(t);
        }
        // сразу на наш сервер
        a.add("--server"); a.add(host);
        a.add("--port"); a.add(port);
        // в окне, не на весь экран: полноэкранный режим LWJGL 2 на Windows 10/11 часто даёт чёрный экран
        a.add("--width"); a.add("1280");
        a.add("--height"); a.add("720");
        windowed(paths.game());
        if (in.optifine != null) { a.add("--tweakClass"); a.add("optifine.OptiFineTweaker"); }
        return a;
    }

    /** options.txt: fullscreen:false перед каждым запуском (F11 в игре по-прежнему работает). */
    static void windowed(File game) {
        File f = new File(game, "options.txt");
        if (!f.isFile()) return;
        try {
            String t = new String(java.nio.file.Files.readAllBytes(f.toPath()), "UTF-8");
            String n = t.replaceAll("(?m)^fullscreen:true", "fullscreen:false");
            if (!n.equals(t)) java.nio.file.Files.write(f.toPath(), n.getBytes("UTF-8"));
        } catch (Exception e) {
            System.err.println("options.txt: " + e);
        }
    }

    private Install() {}
}
