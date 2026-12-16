package mc189.launcher;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilenameFilter;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Понятные ошибки и отчёт (docs/LAUNCHER-ERRORS.md): по общей таблице troubles.txt. То же в Cadance.exe — trouble.rs. */
final class Trouble {
    final String title, text;
    /** repair | settings | - (только отчёт) */
    final String action;

    Trouble(String title, String text, String action) {
        this.title = title;
        this.text = text;
        this.action = action;
    }

    static Trouble find(String kind, String s) {
        String l = s.toLowerCase(java.util.Locale.ROOT);
        for (String r : table().split("\n")) {
            String[] c = r.split("\t");
            if (r.startsWith("#") || c.length != 5 || !c[0].equals(kind)) continue;
            for (String n : c[4].split(" ;; ")) if (l.contains(n)) return new Trouble(c[2], c[3], c[1]);
        }
        return null;
    }

    private static String table;

    private static synchronized String table() {
        if (table == null) {
            table = "";
            try {
                InputStream in = Trouble.class.getResourceAsStream("/troubles.txt");
                if (in != null) {
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    byte[] b = new byte[8192];
                    for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
                    in.close();
                    table = new String(o.toByteArray(), Install.UTF8).replace("\r", "");
                }
            } catch (IOException ignored) {
            }
        }
        return table;
    }

    /** Не скачалось или не запустилось. */
    static Trouble error(Throwable e) {
        Trouble t = find("err", e.getClass().getSimpleName() + ": " + e.getMessage());
        return t != null ? t : new Trouble("Не получилось подготовить игру", "Нажми «Проверить файлы». Если не помогло — собери отчёт и пришли его нам.", "repair");
    }

    /** Игра закрылась: null — сама или игроком, иначе что это было. */
    static Trouble game(Install.Paths p, int code, boolean joined, long started) {
        String log = tail(new File(p.root, "last-game.log"), 200000);
        List<File> dumps = new ArrayList<File>();
        for (File f : dumps(p)) if (f.lastModified() >= started) dumps.add(f);
        boolean crashed = !dumps.isEmpty() || log.contains("Game crashed!") || log.contains("A fatal error has been detected by the Java");
        if (!crashed && (joined || code == 0)) return null;
        Trouble t = null;
        for (File f : dumps) if (t == null) t = find("run", head(f, 12000)); // в журнале бывают чужие безобидные ошибки
        if (dumps.isEmpty()) t = find("run", log.substring(Math.max(0, log.length() - 12000)));
        return t != null ? t : new Trouble(joined ? "Игра закрылась с ошибкой" : "Игра не запустилась", "Запусти ещё раз. Если повторится — собери отчёт и пришли его нам.", "-");
    }

    private static List<File> dumps(Install.Paths p) {
        List<File> r = new ArrayList<File>();
        for (File d : new File[] {p.game(), p.game26()}) {
            r.addAll(newest(new File(d, "crash-reports"), "", ".txt"));
            r.addAll(newest(d, "hs_err", ""));
        }
        return r;
    }

    private static List<File> newest(File dir, final String from, final String to) {
        File[] l = dir.listFiles(new FilenameFilter() { public boolean accept(File d, String n) { return n.startsWith(from) && n.endsWith(to); } });
        if (l == null) return new ArrayList<File>();
        Arrays.sort(l, new Comparator<File>() { public int compare(File a, File b) { return Long.valueOf(b.lastModified()).compareTo(a.lastModified()); } });
        return Arrays.asList(l).subList(0, Math.min(3, l.length));
    }

    static String tail(File f, int n) {
        return part(f, n, true);
    }

    private static String head(File f, int n) {
        return part(f, n, false);
    }

    private static String part(File f, int n, boolean end) {
        try {
            RandomAccessFile r = new RandomAccessFile(f, "r");
            try {
                byte[] b = new byte[(int) Math.min(n, r.length())];
                if (end) r.seek(r.length() - b.length);
                r.readFully(b);
                return new String(b, Install.UTF8);
            } finally {
                r.close();
            }
        } catch (IOException e) {
            return "";
        }
    }

    /** Собрать отчёт: журналы, отчёты о сбоях, настройки. Ключей входа и имени папки пользователя в нём нет. */
    static File report(Install.Paths p, List<String> launcherLog) throws IOException {
        File dir = new File(p.game(), "reports");
        dir.mkdirs();
        Map<String, String> parts = new LinkedHashMap<String, String>(), hide = new LinkedHashMap<String, String>();
        StringBuilder sys = new StringBuilder("Cadance.jar\n");
        for (String k : new String[] {"os.name", "os.version", "os.arch", "java.version", "java.vendor"}) sys.append(k).append(": ").append(System.getProperty(k)).append('\n');
        try {
            Object os = java.lang.management.ManagementFactory.getOperatingSystemMXBean();
            Class<?> c = Class.forName("com.sun.management.OperatingSystemMXBean");
            sys.append("память: всего ").append((Long) c.getMethod("getTotalPhysicalMemorySize").invoke(os) >> 20).append(" МБ, свободно ").append((Long) c.getMethod("getFreePhysicalMemorySize").invoke(os) >> 20).append(" МБ\n");
        } catch (Throwable ignored) {
        }
        sys.append("потоков процессора: ").append(Runtime.getRuntime().availableProcessors()).append('\n');
        parts.put("system.txt", sys.toString());
        StringBuilder ll = new StringBuilder();
        synchronized (launcherLog) {
            for (String s : launcherLog) ll.append(s).append('\n');
        }
        parts.put("launcher.log", ll.toString());
        try {
            JsonObject o = new JsonParser().parse(new String(Install.read(new File(p.root, "launcher.json")), Install.UTF8)).getAsJsonObject();
            JsonElement key = o.remove("key"), acc = o.remove("accounts");
            o.remove("key_nick");
            if (key != null && key.isJsonPrimitive() && key.getAsString().length() >= 6) hide.put(key.getAsString(), "***");
            if (acc != null && acc.isJsonObject()) for (Map.Entry<String, JsonElement> e : acc.getAsJsonObject().entrySet())
                if (e.getValue().isJsonPrimitive() && e.getValue().getAsString().length() >= 6) hide.put(e.getValue().getAsString(), "***");
            parts.put("launcher.json", o.toString());
        } catch (Exception ignored) { // настроек ещё нет
        }
        String home = System.getProperty("user.home");
        if (home != null && home.length() > 3) for (String h : new String[] {home.replace("\\", "/"), home.replace("\\", "\\\\"), home}) hide.put(h, "~");
        Map<String, File> files = new LinkedHashMap<String, File>();
        files.put("last-game.log", new File(p.root, "last-game.log"));
        files.put("options.txt", new File(p.game(), "options.txt"));
        files.put("latest.log", new File(p.game(), "logs/latest.log"));
        files.put("26.3-latest.log", new File(p.game26(), "logs/latest.log"));
        for (File f : dumps(p)) files.put("crash/" + f.getName(), f);
        for (Map.Entry<String, File> e : files.entrySet()) if (e.getValue().isFile()) parts.put(e.getKey(), tail(e.getValue(), 4 << 20));
        File out = new File(dir, "cadance-report-" + System.currentTimeMillis() / 1000 + ".zip");
        ZipOutputStream z = new ZipOutputStream(new FileOutputStream(out), Install.UTF8);
        try {
            for (Map.Entry<String, String> e : parts.entrySet()) {
                String t = e.getValue();
                for (Map.Entry<String, String> h : hide.entrySet()) t = t.replace(h.getKey(), h.getValue());
                z.putNextEntry(new ZipEntry(e.getKey()));
                z.write(t.getBytes(Install.UTF8));
                z.closeEntry();
            }
        } finally {
            z.close();
        }
        return out;
    }

    /** Показать файл в папке. */
    static void show(File f) {
        try {
            if (Install.OS == Install.Os.WINDOWS) new ProcessBuilder("explorer", "/select," + f.getPath()).start();
            else if (Install.OS == Install.Os.MAC) new ProcessBuilder("open", "-R", f.getPath()).start();
            else Main.open(f.getParentFile());
        } catch (IOException e) {
            Main.open(f.getParentFile());
        }
    }

    /** Проверка без окна: --trouble-test (пишет во временную папку). */
    static int test() throws Exception {
        String[][] w = {{"err", "There is not enough space on the disk", "Нет места на диске"}, {"err", "UnknownHostException: piston-meta.mojang.com", "Нет интернета или сайт Mojang недоступен"},
                {"err", "SSLHandshakeException: PKIX path building failed", "Не проверить сайт загрузки"}, {"err", "Cannot run program \"java\"", "Не запустилась Java"},
                {"run", "java.lang.OutOfMemoryError: Java heap space", "Игре не хватило памяти"}, {"run", "# C  [nvoglv64.dll+0x7a1]", "Сбой драйвера видеокарты"}};
        int bad = 0;
        for (String[] x : w) {
            Trouble t = find(x[0], x[1]);
            boolean ok = t != null && t.title.equals(x[2]);
            if (!ok) bad++;
            System.out.println((ok ? "верно: " : "НЕВЕРНО: ") + x[1] + " → " + (t == null ? "нет" : t.title));
        }
        Install.Paths p = new Install.Paths();
        List<String> l = new ArrayList<String>(Arrays.asList("строка"));
        File r = report(p, l);
        System.out.println("отчёт: " + r.getPath() + " " + r.length());
        return bad;
    }
}
