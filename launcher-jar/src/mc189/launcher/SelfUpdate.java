package mc189.launcher;

import javax.swing.SwingUtilities;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Обновление самого jar-лаунчера (docs/CLIENT-UPDATES.md): новый jar приходит в том же подписанном выпуске, что и
 * клиент (файл «launcher_jar»), и ложится в &lt;данные&gt;/launcher/launcher-&lt;выпуск&gt;.jar (свой файл на выпуск: запущенный
 * jar на Windows не заменить), номер — в launcher.seq, когда файл уже на месте. Запущенный игроком jar —
 * «запасной»: если скачанный новее его самого, он запускает скачанный и закрывается. Скачанный не стартовал (вышел
 * с ошибкой за 6 с) — помечается плохим, работает запасной. Подпись ed25519 проверяет Java 15+; на старой Java
 * лаунчер просто не обновляется сам.
 */
final class SelfUpdate {
    static final String CHILD = "--from-stub";

    /** Номер выпуска этого jar (записан при publish_client.py; собранный вручную — 0). */
    static long ownSeq() {
        try (InputStream in = SelfUpdate.class.getResourceAsStream("/launcher_seq.txt")) {
            if (in == null) return 0;
            byte[] b = new byte[32];
            int n = in.read(b);
            return Long.parseLong(new String(b, 0, Math.max(0, n), "UTF-8").trim());
        } catch (Exception e) {
            return 0;
        }
    }

    static File dir() {
        return new File(new Install.Paths().root, "launcher");
    }

    static long installedSeq() {
        try {
            return Long.parseLong(new String(Install.read(new File(dir(), "launcher.seq")), "UTF-8").trim());
        } catch (Exception e) {
            return 0;
        }
    }

    static File ownJar() {
        try {
            return new File(SelfUpdate.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (Exception e) {
            return null;
        }
    }

    /** Запустить скачанный лаунчер, если он новее; true — запущен, этот выходит. */
    static boolean delegate(String[] args) {
        List<String> av = java.util.Arrays.asList(args);
        if (av.contains(CHILD) || "0".equals(System.getenv("CADANCE_UPD"))) return false;
        long seq = installedSeq(), own = ownSeq();
        File jar = new File(dir(), "launcher-" + seq + ".jar");
        // собранный вручную (выпуск 0) — это проверка новой версии: работает сам
        if (own == 0 || seq <= own || !jar.isFile() || new File(dir(), "bad-" + seq).exists()) return false;
        // битый файл не запускать: javaw на Windows показал бы окно ошибки и ждал нажатия
        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(jar)) {
            if (z.getEntry("mc189/launcher/Main.class") == null) throw new java.io.IOException("нет Main.class");
        } catch (Exception e) {
            try {
                Install.write(new File(dir(), "bad-" + seq), ("не jar лаунчера: " + e).getBytes("UTF-8"));
            } catch (Exception ignored) {
            }
            System.err.println("[launcher] скачанный лаунчер (выпуск " + seq + ") испорчен — работаю сам");
            return false;
        }
        File self = ownJar();
        if (self != null && self.getAbsoluteFile().equals(jar.getAbsoluteFile())) return false;
        try {
            String java = new File(System.getProperty("java.home"), "bin/" + (Install.OS == Install.Os.WINDOWS ? "javaw.exe" : "java")).getPath();
            if (!new File(java).isFile()) java = new File(System.getProperty("java.home"), "bin/java").getPath();
            List<String> cmd = new ArrayList<String>();
            cmd.add(java);
            cmd.add("-jar");
            cmd.add(jar.getPath());
            cmd.add(CHILD);
            for (String a : args) cmd.add(a);
            Process p = new ProcessBuilder(cmd).inheritIO().start();
            long end = System.currentTimeMillis() + 6000;
            while (System.currentTimeMillis() < end) {
                try {
                    int code = p.exitValue();
                    if (code != 0) {
                        Install.write(new File(dir(), "bad-" + seq), ("вышел с кодом " + code).getBytes("UTF-8"));
                        System.err.println("[launcher] скачанный лаунчер (выпуск " + seq + ") не запустился — работаю сам");
                        return false;
                    }
                    return true; // закрыли сразу — тоже его дело
                } catch (IllegalThreadStateException running) {
                    Thread.sleep(200);
                }
            }
            return true;
        } catch (Exception e) {
            System.err.println("[launcher] не запустить скачанный лаунчер: " + e);
            return false;
        }
    }

    /** Фоном: в выпуске новый лаунчер — скачать (проверив подпись и sha256) к следующему запуску. */
    static void checkLater(final Main m) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                String msg = check();
                if (msg != null) {
                    final String s = msg;
                    SwingUtilities.invokeLater(new Runnable() {
                        public void run() {
                            m.updMsg.setText(s);
                        }
                    });
                }
            }
        }, "self-update");
        t.setDaemon(true);
        t.start();
    }

    /** Текст для окна или null (ничего нового). */
    static String check() {
        long own = ownSeq();
        try {
            if (Update.base() == null) return null;
            File root = new Install.Paths().sys();
            Update.Manifest man = Update.fetch(root);
            if (man.entry("launcher_jar") == null || man.seq <= Math.max(own, installedSeq())) return null;
            byte[] b = Update.file(root, man, "launcher_jar");
            if (b == null) return null;
            File d = dir();
            d.mkdirs();
            Install.write(new File(d, "launcher-" + man.seq + ".jar"), b);
            Install.write(new File(d, "launcher.seq"), String.valueOf(man.seq).getBytes("UTF-8"));
            // старые выпуски — удалить, какие можно (запущенный сейчас на Windows не удалится — уйдёт в следующий раз)
            File[] old = d.listFiles();
            if (old != null)
                for (File f : old)
                    if (f.getName().matches("launcher-[0-9]+[.]jar") && !f.getName().equals("launcher-" + man.seq + ".jar")) f.delete();
            return "Лаунчер обновлён до выпуска " + man.seq + " (со след. запуска)";
        } catch (Throwable e) {
            System.err.println("[launcher] самообновление: " + e);
            return null;
        }
    }

    private SelfUpdate() {}
}
