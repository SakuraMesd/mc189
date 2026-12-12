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
 * Режимы на настоящей 1.21.11 в том же окне (docs/DUAL.md, docs/ONE-WINDOW.md): 1.8.9 и 1.21.11 в одном процессе.
 * Окно (jar LWJGL 2 с нашими Display/Mouse/Keyboard) и сама 1.21.11 — внутри загрузчика (mc189/dual/lw2.jar, lw3.jar),
 * так что приходят с обновлением клиента. Тот же порядок установки — в launcher/src/install.rs (Cadance).
 */
final class OneWindow {
    static final String V21 = "1.21.11";

    /** Ставить ли: нужна Java 21+; на Mac пока только по желанию (-Dmc189.dual=1), там не проверено. */
    static boolean wanted(int javaMajor) {
        if (javaMajor < 21) return false;
        String f = System.getProperty("mc189.dual", System.getenv("CADANCE_DUAL"));
        if ("0".equals(f)) return false;
        return Install.OS != Install.Os.MAC || "1".equals(f);
    }

    static File lw2(Install.Paths paths) { return new File(paths.libs(), "mc189/lwjgl2-onewindow.jar"); }

    static File lw3(Install.Paths paths) { return new File(paths.libs(), "mc189/onewindow-lw3.jar"); }

    static File conf(Install.Paths paths) { return new File(paths.root, "onewindow.txt"); }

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
        byte[] own = fromLoader(paths, "mc189/dual/lw2.jar"), lw3 = fromLoader(paths, "mc189/dual/lw3.jar");
        File mark = new File(lw2(paths).getPath() + ".src");
        String want = Install.sha1(own) + " " + src.length();
        boolean fresh = lw2(paths).isFile() && mark.isFile() && want.equals(new String(Install.read(mark), Install.UTF8));
        if (!fresh) {
            File tmp = new File(paths.root, "onewindow-own.jar");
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
        dual.add("lw3=" + l3);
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
        options(paths, g21);
        String[] args = {"--version", V21, "--gameDir", g21.getPath(), "--assetsDir", paths.assets().getPath(), "--assetIndex", id,
                "--accessToken", "0", "--versionType", "release"};
        for (String s : args) dual.add("arg=" + s);
        in.classpath.set(at, lw2(paths)); // только когда всё на месте: иначе обычный LWJGL 2
        in.dual = dual;
    }

    /**
     * Первый запуск 1.21.11: без приветственных экранов (доступность, предупреждение о сети), язык и чувствительность —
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

    /** Память и окно для двух игр в одном процессе. */
    static void flags(List<String> a, Install.Paths paths, Install.Opts o) {
        int max = Math.max(o.ramMb, 3072); // 1.21.11 тяжелее 1.8.9: меньше 3 ГБ на двоих не хватит
        a.add("-Xmx" + max + "M");
        a.add("-Xms512M");
        a.add("-Dmc189.dual.conf=" + conf(paths).getPath());
        if (!"g1".equals(o.gc)) {
            // ZGC держится около заданной памяти и лишь при нужде растёт до потолка; свободное через 30 с отдаёт системе
            a.add("-XX:SoftMaxHeapSize=" + Math.min(o.ramMb, max) + "M");
            a.add("-XX:ZUncommitDelay=30");
        }
        if (Install.OS == Install.Os.MAC) {
            a.add("-XstartOnFirstThread"); // GLFW на Mac живёт только в главном потоке
            a.add("-Djava.awt.headless=true"); // а AWT в нём же с ней не ужился бы
        }
    }

    private OneWindow() {}
}
