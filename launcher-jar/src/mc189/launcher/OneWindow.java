package mc189.launcher;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Прототип «одно окно»: 1.8.9 и настоящая 1.21.11 в одном процессе (dual/, docs/ONE-WINDOW.md). */
final class OneWindow {
    static final String V21 = "1.21.11";

    /** Первый запуск: взять уже скачанное обычным Cadance (файлы игры, Java, OptiFine, настройки), вход — свой. */
    static void seed(Install.Progress p, Install.Paths paths) {
        File mark = new File(paths.root, "seeded.txt");
        File old = new File(paths.root.getParentFile(), Install.OS == Install.Os.LINUX ? ".mc189" : "MC189");
        if (mark.isFile()) return;
        try {
            if (old.isDirectory()) {
                p.status("Первый запуск: беру уже скачанные файлы Cadance");
                for (String d : new String[] {"assets", "libraries", "versions", "modern", "optifine", "runtime/java-runtime-epsilon"}) copy(new File(old, d), new File(paths.root, d));
                for (String f : new String[] {"options.txt", "optionsof.txt"}) copy(new File(old, "game/" + f), new File(paths.game(), f));
            }
        } catch (IOException e) {
            p.log("Скопировать не вышло (" + e.getMessage() + ") — скачаю заново");
        }
        try {
            Install.write(mark, "ok".getBytes(Install.UTF8));
        } catch (IOException ignored) {
        }
    }

    private static void copy(final File from, final File to) throws IOException {
        if (!from.exists()) return;
        final Path a = from.toPath(), b = to.toPath();
        Files.walkFileTree(a, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes at) throws IOException {
                Path t = b.resolve(a.relativize(f).toString());
                if (f.equals(a)) t = b;
                Files.createDirectories(t.getParent());
                if (!Files.exists(t)) Files.copy(f, t, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static File lw2(Install.Paths paths) { return new File(paths.libs(), "mc189/lwjgl2-onewindow.jar"); }

    static File lw3(Install.Paths paths) { return new File(paths.libs(), "mc189/onewindow-lw3.jar"); }

    static File conf(Install.Paths paths) { return new File(paths.root, "onewindow.txt"); }

    private static byte[] res(String n) throws IOException {
        InputStream in = OneWindow.class.getResourceAsStream(n);
        if (in == null) throw new IOException("в лаунчере нет " + n + " (собирай dual/build.ps1)");
        try { return Install.readAll(in); } finally { in.close(); }
    }

    static void install(Install.Progress p, Install.Paths paths, Install.Installed in) throws IOException {
        // LWJGL 2: окно, мышь и клавиатура — наши (через GLFW), остальное как было
        File src = null;
        for (int i = 0; i < in.classpath.size(); i++) {
            File f = in.classpath.get(i);
            if (f.getName().matches("lwjgl-2\\..*\\.jar")) {
                src = f;
                in.classpath.set(i, lw2(paths));
            }
        }
        if (src == null) throw new IOException("в описании 1.8.9 нет LWJGL 2");
        byte[] own = res("/onewindow-lw2.jar");
        File tmp = new File(paths.root, "onewindow-own.jar");
        Install.write(tmp, own);
        lw2(paths).getParentFile().mkdirs();
        ZipOutputStream out = new ZipOutputStream(new java.io.BufferedOutputStream(new java.io.FileOutputStream(lw2(paths))));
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
        Install.write(lw3(paths), res("/onewindow-lw3.jar"));

        // настоящая 1.21.11 от Mojang
        p.status("Minecraft " + V21 + ": описание версии");
        File dir = new File(paths.root, "versions/" + V21), vj = new File(dir, V21 + ".json");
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
        dual.add("lw3=" + lw3(paths));
        dual.add("lw3=" + new File(paths.libs(), Install.LOADER_LIBS[0][0])); // asm
        for (JsonElement le : v.getAsJsonArray("libraries")) {
            JsonObject lib = le.getAsJsonObject();
            if (!Install.rulesAllow(lib)) continue;
            JsonObject art = Install.obj(Install.obj(lib, "downloads"), "artifact");
            if (art == null) continue;
            String path = Install.str(art, "path");
            if (Install.OS == Install.Os.WINDOWS && (path.endsWith("-arm64.jar") || path.endsWith("-x86.jar"))) continue;
            File f = new File(paths.libs(), path);
            jobs.add(new Install.Job(art, f));
            dual.add((path.startsWith("org/lwjgl/") ? "lw3=" : "game=") + f);
        }
        dual.add("game=" + jar);
        Install.downloadAll(p, "Minecraft " + V21, jobs);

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
        File g21 = new File(paths.root, "game-1.21.11");
        g21.mkdirs();
        String[] args = {"--version", V21, "--gameDir", g21.getPath(), "--assetsDir", paths.assets().getPath(), "--assetIndex", id,
                "--accessToken", "0", "--versionType", "release"};
        for (String s : args) dual.add("arg=" + s);
        in.dual = dual;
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

    static void flags(List<String> a, Install.Paths paths, Install.Opts o) {
        a.add("-Dmc189.dual.conf=" + conf(paths).getPath());
        if (!"g1".equals(o.gc)) {
            // ZGC держится около 2 ГБ и лишь при нужде растёт до потолка; свободное через 30 с возвращает системе
            a.add("-XX:SoftMaxHeapSize=" + Math.min(2048, o.ramMb) + "M");
            a.add("-XX:ZUncommitDelay=30");
        }
        if (Install.OS == Install.Os.MAC) {
            a.add("-XstartOnFirstThread"); // GLFW на Mac живёт только в главном потоке
            a.add("-Djava.awt.headless=true"); // а AWT в нём же с ней не ужился бы
        }
    }

    private OneWindow() {}
}
