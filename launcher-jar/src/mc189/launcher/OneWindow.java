package mc189.launcher;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Режимы на настоящей 26.3 в том же окне (docs/DUAL.md): 1.8.9 и 26.3 (Fabric) в одном процессе.
 * Окно (jar LWJGL 2 с нашими Display/Mouse/Keyboard на SDL), его часть на LWJGL 3 и наш мод для Fabric — внутри
 * загрузчика (mc189/dual/lw2.jar, lw3.jar, honoka-dual.jar), так что приходят с обновлением клиента.
 * Тот же порядок установки — в launcher/src/dual.rs (Cadance).
 */
final class OneWindow {
    static final String V21 = "26.3";
    /** Fabric для 26.3 (meta.fabricmc.net v2/versions/loader/26.3/0.20.1/profile/json): путь в maven.fabricmc.net и sha1 */
    static final String[][] FABRIC = {
            {"org/ow2/asm/asm/9.10.1/asm-9.10.1.jar", "ada2141c0cc52ee8f5c48cd5fa4ce0e794f22236"},
            {"org/ow2/asm/asm-analysis/9.10.1/asm-analysis-9.10.1.jar", "8d49f14d51f632cb1d87c88d1ceaf50db0d8af1b"},
            {"org/ow2/asm/asm-commons/9.10.1/asm-commons-9.10.1.jar", "4229e4c55fd8e01c23f9fe9884075cc628aacc50"},
            {"org/ow2/asm/asm-tree/9.10.1/asm-tree-9.10.1.jar", "e244332a17564c1d1572449399a842de35881be2"},
            {"org/ow2/asm/asm-util/9.10.1/asm-util-9.10.1.jar", "7bb9d450e8d4cbf9f9e04096c44bbfe7fba80b15"},
            {"net/fabricmc/sponge-mixin/0.17.5+mixin.0.8.7/sponge-mixin-0.17.5+mixin.0.8.7.jar", "0cef8519a91129d0c21fa03bb9378f0e8ca810e5"},
            {"net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar", "7c7f9831e9f27b303d5d08decb5f4258a9f03296"}};

    /** Ставить ли: нужна Java 21+ (лаунчер ставит 25); -Dmc189.dual=0 или CADANCE_DUAL=0 — без режимов. На Mac не проверено в игре. */
    static boolean wanted(int javaMajor) {
        if (javaMajor < 21) return false;
        String f = System.getProperty("mc189.dual", System.getenv("CADANCE_DUAL"));
        if ("0".equals(f)) return false;
        return true;
    }

    static File lw2(Install.Paths paths) { return new File(paths.libs(), "mc189/lwjgl2-onewindow.jar"); }

    static File lw3(Install.Paths paths) { return new File(paths.libs(), "mc189/onewindow-lw3.jar"); }

    static File conf(Install.Paths paths) { return new File(paths.sys(), "onewindow.txt"); }

    /** Файл из jar загрузчика (уже записан установкой). */
    private static byte[] fromLoader(Install.Paths paths, String n) throws IOException {
        ZipFile z = new ZipFile(paths.loaderJar());
        try {
            ZipEntry e = z.getEntry(n);
            if (e == null) throw new IOException("в загрузчике нет " + n + " (старый загрузчик)");
            InputStream in = z.getInputStream(e);
            try { return Install.readAll(in); } finally { in.close(); }
        } finally {
            z.close();
        }
    }

    /** моды 26.3 поставлены все (или в загрузчике их нет) */
    static boolean modsOk = true;

    static void install(Install.Progress p, Install.Paths paths, Install.Installed in) throws IOException {
        // LWJGL 2: окно, мышь и клавиатура — наши (через GLFW), остальное как было
        File src = null;
        int at = -1;
        for (int i = 0; i < in.classpath.size(); i++) {
            File f = in.classpath.get(i);
            if (f.getName().matches("lwjgl-2\\..*\\.jar")) {
                src = f;
                at = i;
            }
        }
        if (src == null) throw new IOException("в описании 1.8.9 нет LWJGL 2");
        byte[] own = fromLoader(paths, "mc189/dual/lw2.jar"), lw3 = fromLoader(paths, "mc189/dual/lw3.jar"), mod = fromLoader(paths, "mc189/dual/honoka-dual.jar");
        File mark = new File(lw2(paths).getPath() + ".src");
        String want = Install.sha1(own) + " " + src.length();
        boolean fresh = lw2(paths).isFile() && mark.isFile() && want.equals(new String(Install.read(mark), Install.UTF8));
        if (!fresh) {
            File tmp = new File(paths.sys(), "onewindow-own.jar");
            Install.write(tmp, own);
            lw2(paths).getParentFile().mkdirs();
            File part = new File(lw2(paths).getPath() + ".part");
            ZipOutputStream out = new ZipOutputStream(new java.io.BufferedOutputStream(new java.io.FileOutputStream(part)));
            ZipFile a = new ZipFile(src), b = new ZipFile(tmp);
            try {
                add(a, out, true);
                add(b, out, false);
            } finally {
                a.close();
                b.close();
                out.close();
            }
            tmp.delete();
            lw2(paths).delete();
            if (!part.renameTo(lw2(paths))) throw new IOException("не записать " + lw2(paths));
            Install.write(mark, want.getBytes(Install.UTF8));
        }
        File l3 = lw3(paths);
        if (!l3.isFile() || !java.util.Arrays.equals(Install.read(l3), lw3)) Install.write(l3, lw3);

        // настоящая 1.21.11 от Mojang
        p.status("Minecraft " + V21 + ": описание версии");
        File dir = new File(paths.sys(), "versions/" + V21), vj = new File(dir, V21 + ".json");
        JsonObject v;
        try {
            v = Install.json(Install.read(vj));
        } catch (Exception e) {
            String url = null;
            for (JsonElement x : Install.getJson(Install.MANIFEST).getAsJsonArray("versions"))
                if (V21.equals(Install.optStr(x.getAsJsonObject(), "id"))) url = Install.optStr(x.getAsJsonObject(), "url");
            if (url == null) throw new IOException("в манифесте Mojang нет " + V21);
            byte[] raw = Install.get(url);
            Install.write(vj, raw);
            v = Install.json(raw);
        }
        List<Install.Job> jobs = new ArrayList<Install.Job>();
        File jar = new File(dir, V21 + ".jar");
        jobs.add(new Install.Job(Install.obj(Install.obj(v, "downloads"), "client"), jar));
        List<String> dual = new ArrayList<String>();
        dual.add("lw3=" + l3);
        for (JsonElement le : v.getAsJsonArray("libraries")) {
            JsonObject lib = le.getAsJsonObject();
            if (!Install.rulesAllow(lib)) continue;
            JsonObject art = Install.obj(Install.obj(lib, "downloads"), "artifact");
            if (art == null) continue;
            String path = Install.str(art, "path");
            if (Install.OS == Install.Os.WINDOWS && (path.endsWith("-arm64.jar") || path.endsWith("-x86.jar"))) continue;
            if (Install.OS == Install.Os.MAC && path.endsWith("-natives-macos-arm64.jar")) continue; // Java на Mac — x64 (Rosetta)
            File f = new File(paths.libs(), path);
            jobs.add(new Install.Job(art, f));
            dual.add((path.startsWith("org/lwjgl/") ? "lw3=" : "game=") + f);
        }
        dual.add("game=" + jar);
        for (String[] f : FABRIC) { // Fabric: свой загрузчик классов; его jar — и в списке игры (Knot ищет себя там)
            File fj = new File(paths.libs(), f[0]);
            jobs.add(new Install.Job("https://maven.fabricmc.net/" + f[0], fj, f[1], -1));
            dual.add("fab=" + fj);
            dual.add("game=" + fj);
        }
        Install.downloadAll(p, "Minecraft " + V21 + " и Fabric", jobs);

        p.status("Ресурсы " + V21 + ": индекс");
        JsonObject ai = Install.obj(v, "assetIndex");
        String id = Install.str(ai, "id");
        File idx = new File(paths.assets(), "indexes/" + id + ".json");
        Install.Job ij = new Install.Job(Install.str(ai, "url"), idx, Install.optStr(ai, "sha1"), -1);
        ij.stamp = true;
        if (!ij.ok()) ij.fetch();
        jobs = new ArrayList<Install.Job>();
        for (Map.Entry<String, JsonElement> e : Install.obj(Install.json(Install.read(idx)), "objects").entrySet()) {
            JsonObject o = e.getValue().getAsJsonObject();
            String h = Install.str(o, "hash");
            Install.Job j = new Install.Job("https://resources.download.minecraft.net/" + h.substring(0, 2) + "/" + h,
                    new File(paths.assets(), "objects/" + h.substring(0, 2) + "/" + h), h, Install.optLong(o, "size"));
            j.stamp = true;
            jobs.add(j);
        }
        Install.downloadAll(p, "Ресурсы " + V21, jobs);
        File g21 = paths.game26();
        g21.mkdirs();
        paths.mods26().mkdirs();
        File mj = new File(paths.mods26(), "honoka-dual.jar");
        modsOk = true;
        if (!mj.isFile() || !java.util.Arrays.equals(Install.read(mj), mod)) Install.write(mj, mod);
        try { // ядро модов Fabric (tools/dual_mods.py): не скачались — без них (неполный набор Fabric не запустил бы)
            coreMods(p, paths, g21);
        } catch (IOException e) {
            modsOk = false; // список неполный: чужое от своего не отличить
            p.log("Моды Fabric для " + V21 + " не скачались: " + e.getMessage() + " — режим без них");
        }
        options(paths, g21);
        try {
            packConfig(paths, g21);
        } catch (IOException e) {
            p.log("Настройки модов для " + V21 + ": " + e.getMessage());
        }
        String[] args = {"--version", V21, "--gameDir", g21.getPath(), "--assetsDir", paths.assets().getPath(), "--assetIndex", id,
                "--accessToken", "0", "--versionType", "release"};
        for (String s : args) dual.add("arg=" + s);
        dual.add("mods=" + paths.mods26().getPath()); // не game/mods: там их сверяет со списком Home.clean
        in.classpath.set(at, lw2(paths)); // только когда всё на месте: иначе обычный LWJGL 2
        in.dual = dual;
    }

    /**
     * Свои моды в game-26.3/mods: список из загрузчика (mc189/dual/mods.json), качаем с Modrinth; что прежде ставили мы,
     * а в списке больше нет, — убрать (список своих — .cadance-mods.txt). Моды игрока не трогаем.
     */
    static void coreMods(Install.Progress p, Install.Paths paths, File g21) throws IOException {
        File dir = paths.mods26(), mark = new File(dir, ".cadance-mods.txt");
        List<String> old = new ArrayList<String>();
        if (mark.isFile()) for (String s : new String(Install.read(mark), Install.UTF8).split("\n")) if (!s.trim().isEmpty()) old.add(s.trim());
        JsonObject list;
        try {
            list = Install.json(fromLoader(paths, "mc189/dual/mods.json"));
        } catch (IOException e) {
            list = new JsonObject();
        }
        // указание авторов модов — игроку рядом с игрой (в самой игре — Mod Menu)
        String credits = Install.optStr(list, "credits");
        if (credits != null) Install.write(new File(g21, "МОДЫ-АВТОРЫ.txt"), credits.getBytes(Install.UTF8));
        List<String> want = new ArrayList<String>();
        List<Install.Job> jobs = new ArrayList<Install.Job>();
        if (list.has("mods")) for (JsonElement el : list.getAsJsonArray("mods")) {
            JsonObject m = el.getAsJsonObject();
            String file = Install.str(m, "file");
            if (file.contains("/") || file.contains("\\") || file.startsWith(".")) throw new IOException("mods.json: странное имя " + file);
            want.add(file);
            jobs.add(new Install.Job(Install.str(m, "url"), new File(dir, file), Install.optStr(m, "sha1"), Install.optLong(m, "size")));
        }
        for (String n : old) if (!want.contains(n)) new File(dir, n).delete();
        StringBuilder s = new StringBuilder();
        for (String n : want) s.append(n).append('\n');
        Install.write(mark, s.toString().getBytes(Install.UTF8));
        try {
            Install.downloadAll(p, "Моды Fabric для " + V21, jobs);
        } catch (IOException e) {
            for (String n : want) new File(dir, n).delete();
            mark.delete();
            throw e;
        }
    }

    /** Ключи options.txt, которые остаются нашими поверх настроек сборки (окно общее — только OpenGL; язык, приветствия). */
    static final java.util.List<String> OWN_KEYS = java.util.Arrays.asList("lang", "onboardAccessibility", "joinedFirstServer", "skipMultiplayerWarning",
            "tutorialStep", "preferredGraphicsBackend", "mouseSensitivity", "fov");

    /**
     * Настройки сборки модов (mc189/dual/config.zip, tools/dual_pack.py): config/** — в game-26.3/config, options.txt —
     * поверх своего (кроме OWN_KEYS). Один раз на каждую новую сборку (метка .cadance-config — sha1 архива).
     */
    static void packConfig(Install.Paths paths, File g21) throws IOException {
        byte[] zip;
        try {
            zip = fromLoader(paths, "mc189/dual/config.zip");
        } catch (IOException e) {
            return;
        }
        File mark = new File(g21, ".cadance-config");
        String sum = Install.sha1(zip);
        if (mark.isFile() && sum.equals(new String(Install.read(mark), Install.UTF8).trim())) return;
        String packOpts = null;
        java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zip));
        try {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                String n = e.getName().replace('\\', '/');
                if (e.isDirectory() || n.contains("..") || n.startsWith("/")) continue;
                byte[] b = Install.readAll(z);
                if (n.equals("options.txt")) packOpts = new String(b, Install.UTF8);
                else if (n.startsWith("config/")) Install.write(new File(g21, n), b);
            }
        } finally {
            z.close();
        }
        if (packOpts != null) {
            File of = new File(g21, "options.txt");
            String own = of.isFile() ? new String(Install.read(of), Install.UTF8) : "";
            StringBuilder s = new StringBuilder();
            boolean api = false;
            for (String l : packOpts.split("\r?\n")) if (!OWN_KEYS.contains(l.split(":", 2)[0])) s.append(l).append('\n');
            for (String l : own.split("\r?\n")) {
                String k = l.split(":", 2)[0];
                if (OWN_KEYS.contains(k)) {
                    s.append(l).append('\n');
                    api |= k.equals("preferredGraphicsBackend");
                }
            }
            if (!api) s.append("preferredGraphicsBackend:\"opengl\"\n");
            Install.write(of, s.toString().getBytes(Install.UTF8));
        }
        Install.write(mark, sum.getBytes(Install.UTF8));
    }

    /**
     * Первый запуск 26.3: без приветственных экранов (доступность, предупреждение о сети), язык и чувствительность —
     * как в 1.8.9 (docs/DUAL.md, быстрый вход).
     */
    static void options(Install.Paths paths, File g21) throws IOException {
        File f = new File(g21, "options.txt");
        if (f.isFile()) return;
        String lang = "ru_ru", sens = null, fov = null;
        File old = new File(paths.game(), "options.txt");
        if (old.isFile()) {
            for (String l : new String(Install.read(old), Install.UTF8).split("\r?\n")) {
                if (l.startsWith("lang:")) lang = l.substring(5).trim().toLowerCase();
                else if (l.startsWith("mouseSensitivity:")) sens = l.substring(17).trim();
                else if (l.startsWith("fov:")) fov = l.substring(4).trim();
            }
        }
        StringBuilder s = new StringBuilder();
        s.append("lang:").append(lang).append('\n');
        s.append("onboardAccessibility:false\njoinedFirstServer:true\nskipMultiplayerWarning:true\ntutorialStep:none\n");
        s.append("realmsNotifications:false\nnarrator:0\nrenderDistance:8\nsimulationDistance:6\n");
        s.append("preferredGraphicsBackend:\"opengl\"\n"); // окно общее, с OpenGL: Vulkan в нём не поднять
        if (sens != null) s.append("mouseSensitivity:").append(sens).append('\n');
        if (fov != null) s.append("fov:").append(fov).append('\n');
        Install.write(f, s.toString().getBytes(Install.UTF8));
    }

    private static void add(ZipFile z, ZipOutputStream out, boolean base) throws IOException {
        for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
            ZipEntry e = en.nextElement();
            String n = e.getName();
            if (e.isDirectory() || n.startsWith("META-INF/")) continue; // у LWJGL 2 «запечатанный» jar — свои классы в нём иначе нельзя
            if (base && n.matches("org/lwjgl/(opengl/Display|input/Mouse|input/Keyboard)(\\$.*)?\\.class")) continue;
            out.putNextEntry(new ZipEntry(n));
            InputStream in = z.getInputStream(e);
            try { out.write(Install.readAll(in)); } finally { in.close(); }
            out.closeEntry();
        }
    }

    static void writeConf(Install.Paths paths, Install.Installed in, String nick, String uuid) {
        StringBuilder s = new StringBuilder();
        for (String l : in.dual) s.append(l).append('\n');
        s.append("arg=--username\narg=").append(nick).append("\narg=--uuid\narg=").append(uuid).append('\n');
        try {
            Install.write(conf(paths), s.toString().getBytes(Install.UTF8));
        } catch (IOException e) {
            throw new RuntimeException("не записать " + conf(paths), e);
        }
    }

    /** Где игра помнит ступень автонастройки (dual/lw3 Auto). */
    static File autoFile(Install.Paths paths) { return new File(paths.game26(), ".cadance-auto"); }

    static final String[] AUTO_NAMES = {"Минимум", "Низкое", "Среднее", "Обычное", "Высокое", "Максимум"};

    /** Подбор с чистого листа: игра забудет и ступень, и настройки, которые считала выбранными игроком. */
    static void autoReset(Install.Paths paths) {
        if (!autoFile(paths).getParentFile().isDirectory()) return; // 26.3 ещё не ставили — и так с начала
        try {
            Install.write(autoFile(paths), "fresh=1\n".getBytes(Install.UTF8));
        } catch (IOException e) {
            System.err.println("автонастройка: " + e);
        }
    }

    /** Подобранное качество словом, null — ещё не подбиралось. */
    static String autoLevel(Install.Paths paths) {
        try {
            for (String l : new String(Install.read(autoFile(paths)), Install.UTF8).split("\r?\n"))
                if (l.startsWith("level=")) return AUTO_NAMES[Integer.parseInt(l.substring(6).trim())];
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Память ПК, МБ (0 — не узнать). */
    static long physicalMb() {
        try {
            Object os = java.lang.management.ManagementFactory.getOperatingSystemMXBean();
            return ((com.sun.management.OperatingSystemMXBean) os).getTotalPhysicalMemorySize() >> 20;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Потолок памяти двух игр: выбор игрока, но не меньше половины памяти ПК (от 3 до 8 ГБ). */
    static int heapMb(int chosen, long physical) {
        long half = physical <= 0 ? 4096 : Math.max(3072, Math.min(8000, physical / 2));
        return (int) Math.max(chosen, half);
    }

    /** На 4 ядрах (8 потоках) и меньше ZGC отнимает их у игры — там G1, как у обычных лаунчеров. */
    static boolean g1(String chosen, int threads) {
        return "g1".equals(chosen) || threads <= 8;
    }

    /**
     * Память, сборщик и окно для двух игр в одном процессе (замеры — docs/DUAL.md «Скорость в игре»). Мягкий предел
     * (SoftMaxHeapSize) не ставить: оказавшись ниже живых данных двух игр, он заставляет ZGC собирать без остановки.
     */
    static void flags(List<String> a, Install.Paths paths, Install.Opts o) {
        a.add("-Xmx" + heapMb(o.ramMb, physicalMb()) + "M");
        a.add("-Xms1536M");
        a.add("-Dmc189.dual.conf=" + conf(paths).getPath());
        a.add("-Dmc189.auto=" + o.auto); // 26.3 (dual/lw3 Auto) и 1.8.9 (loader Quality: без флага — включена)
        if (g1(o.gc, Runtime.getRuntime().availableProcessors())) {
            a.add("-XX:+UseG1GC");
        } else {
            a.add("-XX:+UseZGC");
            a.add("-XX:-ZUncommit");
        }
        if (Install.OS == Install.Os.MAC) {
            a.add("-XstartOnFirstThread"); // окна (SDL) на Mac живут только в главном потоке
            a.add("-Djava.awt.headless=true"); // а AWT в нём же с ней не ужился бы
        }
    }

    private OneWindow() {}
}
