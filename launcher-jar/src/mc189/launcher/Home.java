package mc189.launcher;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Порядок в папке лаунчера (docs/LAUNCHER-FILES.md). Своё у игрока — в game/, всё остальное — в system/ и только из списка:
 * лишнее удаляется перед каждым запуском. То же делает Cadance.exe (launcher/src/home.rs).
 */
final class Home {
    /** Прежние места (до выпуска 30) → новые. Последнее слово: false — если новое уже есть, старое не удалять (данные игрока). */
    private static final Object[][] MOVES = {
            {"game-26.3/mods", "system/mods", true}, {"game-26.3", "game/26.3", false},
            {"assets", "system/assets", true}, {"libraries", "system/libraries", true}, {"versions", "system/versions", true},
            {"runtime", "system/runtime", true}, {"modern", "system/modern", true}, {"optifine", "system/optifine", true},
            {"upd", "system/upd", true}, {"onewindow.txt", "system/onewindow.txt", true}, {"verified-v1.txt", "system/verified-v1.txt", true}};

    private static File done;
    private static boolean legacy;

    /** Переехать (раз за запуск): переименованием, без копирования. true — не вышло (открыта игра), в этот раз всё по-старому. */
    static synchronized boolean legacy(File root) {
        if (root.equals(done)) return legacy;
        done = root;
        legacy = !move(root);
        return legacy;
    }

    static boolean move(File root) {
        List<File[]> moved = new ArrayList<File[]>();
        List<File> stale = new ArrayList<File>();
        for (Object[] m : MOVES) {
            File a = new File(root, (String) m[0]), b = new File(root, (String) m[1]);
            if (!a.exists()) continue;
            if (b.exists()) { // старый лаунчер запускали уже после переезда — его копия не нужна
                if ((Boolean) m[2]) stale.add(a);
                continue;
            }
            b.getParentFile().mkdirs();
            boolean ok = false;
            for (int i = 0; i < 4 && !(ok = a.renameTo(b)); i++) {
                try {
                    Thread.sleep(150); // антивирус мог держать файл
                } catch (InterruptedException e) {
                    break;
                }
            }
            if (!ok) {
                System.err.println("[файлы] не переместить " + a + " — открыта игра? Пока по-старому");
                for (int i = moved.size() - 1; i >= 0; i--) moved.get(i)[1].renameTo(moved.get(i)[0]);
                return false;
            }
            moved.add(new File[] {a, b});
        }
        for (File f : stale) delete(f);
        return true;
    }

    /** Удалить файл или папку; по ссылкам не ходить — удалить саму ссылку. */
    static boolean delete(File f) {
        Path p = f.toPath();
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) return false;
        try {
            Files.walkFileTree(p, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) throws IOException {
                    if (!a.isOther()) return FileVisitResult.CONTINUE;
                    Files.delete(d); // точка соединения Windows
                    return FileVisitResult.SKIP_SUBTREE;
                }

                @Override
                public FileVisitResult visitFile(Path x, BasicFileAttributes a) throws IOException {
                    Files.delete(x);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path x, IOException e) {
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path d, IOException e) throws IOException {
                    Files.delete(d);
                    return FileVisitResult.CONTINUE;
                }
            });
            return true;
        } catch (IOException e) {
            return false; // занят — в следующий раз
        }
    }

    // ---------- уборка ----------

    /** Файлы, которые лаунчер скачал или сверил в этом запуске (Install.Job) и распаковал (natives). */
    static final Set<String> KNOWN = Collections.synchronizedSet(new HashSet<String>());

    static String key(File f) {
        return f.getAbsolutePath();
    }

    /** То, что игра могла бы выполнить. */
    static boolean code(String name) {
        return name.toLowerCase(Locale.ROOT).matches(".*[.](jar|class|dll|exe|bat|cmd|com|scr|vbs|js|ps1|sh|so|dylib|jnilib|agent|disabled)");
    }

    /** Снимки собственных проверок лаунчера: они писались прямо в папку игры. */
    static boolean junk(String name) {
        return name.matches("(ui|gun|planet|pose|nav|ship|zone|drill|items|font|creative|holo|dual|arena|paint|render)-[A-Za-z0-9._-]*[.]png");
    }

    private final List<String> removed = new ArrayList<String>();
    private final File root;

    private Home(File root) {
        this.root = root;
    }

    private void drop(File f) {
        if (delete(f)) removed.add(f.getPath().substring(root.getPath().length() + 1).replace('\\', '/'));
    }

    private static File[] list(File d) {
        File[] l = d.listFiles();
        return l == null ? new File[0] : l;
    }

    /** В папке — только эти имена. */
    private void only(File dir, String... names) {
        List<String> ok = Arrays.asList(names);
        for (File f : list(dir)) if (!ok.contains(f.getName())) drop(f);
    }

    /** В папке (и глубже) — только известные файлы; пустые папки тоже убрать. */
    private void known(File dir) {
        for (File f : list(dir)) {
            if (f.isDirectory()) {
                known(f);
                f.delete(); // удалится только пустая
            } else if (!KNOWN.contains(key(f))) drop(f);
        }
    }

    /** Код в папке игрока: ему там делать нечего. skip — папка, куда не заходим. */
    private void noCode(File dir, Set<String> skip) {
        for (File f : list(dir)) {
            if (f.isDirectory()) {
                if (!skip.contains(key(f)) && !Files.isSymbolicLink(f.toPath())) noCode(f, skip);
            } else if (code(f.getName())) drop(f);
        }
    }

    /**
     * Перед запуском игры. complete — всё скачано и список полный (иначе system/ не трогать: нужное сочли бы лишним).
     * Возвращает, что удалено.
     */
    static List<String> clean(Install.Paths p, boolean complete, String java) {
        Home h = new Home(p.root);
        if (!p.legacy && complete) {
            File s = p.sys();
            h.only(s, "assets", "libraries", "versions", "runtime", "modern", "optifine", "mods", "upd", "onewindow.txt", "verified-v1.txt");
            for (String n : new String[] {"mc189-loader.jar", "lwjgl2-onewindow.jar", "lwjgl2-onewindow.jar.src", "onewindow-lw3.jar"}) KNOWN.add(key(new File(p.libs(), "mc189/" + n)));
            h.known(p.libs());
            h.only(new File(s, "versions"), Install.VERSION, OneWindow.V21);
            for (String v : new String[] {Install.VERSION, OneWindow.V21}) KNOWN.add(key(new File(s, "versions/" + v + "/" + v + ".json")));
            h.known(new File(s, "versions"));
            KNOWN.add(key(new File(p.mods26(), "honoka-dual.jar")));
            KNOWN.add(key(new File(p.mods26(), ".cadance-mods.txt")));
            h.known(p.mods26());
            h.only(p.assets(), "indexes", "objects", "log_configs", "skins");
            for (String d : new String[] {"indexes", "objects", "log_configs"}) h.known(new File(p.assets(), d));
            h.only(new File(s, "modern"), Install.MODERN);
            h.noCode(new File(s, "modern"), Collections.<String>emptySet()); // папка стоит в classpath раньше самой игры
            for (File f : list(p.optifineDir())) if (!f.getName().matches("OptiFine[A-Za-z0-9._-]*[.]jar")) h.drop(f);
            h.only(new File(s, "runtime"), java); // вторая Java (запасная) — 100+ МБ, вернётся, если её выбрать
        }
        for (File f : list(p.root)) if (f.isFile() && code(f.getName())) h.drop(f);
        File was = new File(p.root, "game-1.21.11"); // режим на этой версии был один день, 12 дек
        if (was.isDirectory() && list(new File(was, "screenshots")).length == 0) h.drop(was);
        File g = p.game(), g26 = p.game26();
        h.drop(new File(g, "mods")); // загрузчик 1.8.9 модов игрока не запускает
        if (!p.legacy) h.drop(new File(g26, "mods"));
        h.drop(new File(g, "local/crash_assistant")); // мод, которого в сборке больше нет
        for (File f : list(g)) if (f.isFile() && junk(f.getName())) h.drop(f);
        Set<String> skip = new HashSet<String>();
        skip.add(key(new File(g26, ".fabric"))); // вложенные моды, которые распаковывает сам Fabric
        if (p.legacy) skip.add(key(new File(g26, "mods")));
        for (File d : new File[] {g, g26}) for (String n : new String[] {"resourcepacks", "shaderpacks", "saves"}) skip.add(key(new File(d, n)));
        h.noCode(g, skip);
        if (p.legacy) h.noCode(g26, skip);
        long old = System.currentTimeMillis() - 14L * 86400000;
        for (File d : new File[] {new File(g, "logs"), new File(g26, "logs"), new File(g, "crash-reports"), new File(g26, "crash-reports")})
            for (File f : list(d)) if (f.isFile() && f.lastModified() < old) h.drop(f);
        return h.removed;
    }
}
