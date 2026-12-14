package mc189.launcher;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Прогон замера без окна лаунчера (docs/PILOT.md): {@code --play [--stop-file файл] [--settle 20] [--still 90] [--turn 60]
 * [--minutes 15] [--wait 4] [--preload 0|1] [--opt renderDistance=4]… [--jvm -Xmx3000M]… [--auto 1 | 60:150]}. Ник и вход — те, что в лаунчере. --opt меняет
 * options.txt 26.3 только на этот прогон: потом файл возвращается.
 */
final class Play {
    static int run(List<String> av) throws Exception {
        String stop = null;
        int minutes = 15;
        StringBuilder conf = new StringBuilder("mode=paper");
        String auto = "0"; // замеры сравнимы только при неизменном качестве
        Map<String, String> opts = new LinkedHashMap<String, String>();
        List<String> jvm = new ArrayList<String>();
        for (int i = av.indexOf("--play") + 1; i < av.size(); i += 2) {
            String k = av.get(i);
            if (i + 1 >= av.size()) return fail("нет значения у " + k);
            String v = av.get(i + 1);
            if (k.equals("--stop-file")) stop = v;
            else if (k.equals("--minutes")) minutes = Integer.parseInt(v);
            else if (k.equals("--wait") || k.equals("--settle") || k.equals("--still") || k.equals("--turn")) conf.append(',').append(k.substring(2)).append('=').append(Integer.parseInt(v));
            else if (k.equals("--opt") && v.matches("[A-Za-z0-9_.]+=[^\r\n]*")) opts.put(v.split("=", 2)[0], v.split("=", 2)[1]);
            else if (k.equals("--auto") && v.matches("[01]|\\d+:\\d+")) auto = v;
            else if (k.equals("--preload") && v.matches("[01]")) jvm.add("-Dmc189.dual.preload=" + v);
            else if (k.equals("--jvm") && v.startsWith("-X")) jvm.add(v);
            else return fail("не понимаю " + k + " " + v);
        }
        Main.Config cfg = Main.loadConfig();
        if (!Main.validNick(cfg.nick) || cfg.key.isEmpty() || !cfg.key_nick.equalsIgnoreCase(cfg.nick)) return fail("в лаунчере ещё не вошли в аккаунт");
        final Install.Progress p = new Install.Progress();
        final int[] seen = {0};
        p.onChange = new Runnable() {
            public synchronized void run() {
                synchronized (p.log) {
                    for (; seen[0] < p.log.size(); seen[0]++) say(p.log.get(seen[0]));
                }
            }
        };
        Install.Paths paths = new Install.Paths();
        Install.Installed in;
        try {
            in = Install.install(p, paths, cfg.java);
        } catch (IOException e) {
            return fail(e.getMessage());
        }
        if (in.dual.isEmpty()) return fail("режим 26.3 не установлен");
        Auth.write(paths.game(), cfg.nick, cfg.key);
        Install.Opts o = Main.opts(cfg, cfg.nick);
        o.auto = auto;
        List<String> cmd = flags(Install.command(paths, in, o), jvm, conf.toString());
        File of = new File(paths.root, "game-" + OneWindow.V21 + "/options.txt"), keep = new File(of.getPath() + ".pilot");
        if (keep.isFile()) restore(of, keep); // прошлый прогон оборвался
        if (!opts.isEmpty()) {
            byte[] was = Install.read(of);
            Install.write(keep, was);
            Install.write(of, patch(new String(was, Install.UTF8), opts).getBytes(Install.UTF8));
        }
        File log = new File(paths.root, "last-game.log");
        new FileOutputStream(log).close();
        Process g = new ProcessBuilder(cmd).directory(paths.game()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log)).start();
        say("игра запущена: " + conf + " " + opts + " " + jvm);
        int r;
        try {
            r = watch(g, log, stop == null ? null : new File(stop), minutes);
        } finally {
            if (g.isAlive()) g.destroyForcibly().waitFor();
            if (keep.isFile()) restore(of, keep);
        }
        return r;
    }

    /** Ждать конца: игра закрылась, написала «[pilot] конец» (даём 20 с закрыться), попросили остановить, вышло время. */
    private static int watch(Process g, File log, File stop, int minutes) throws Exception {
        long end = System.currentTimeMillis() + minutes * 60000L, last = 0;
        while (true) {
            Thread.sleep(500);
            boolean done = done(log);
            if (!g.isAlive()) {
                if (done) return failed(log) ? 1 : 0;
                return fail("игра закрылась раньше времени, код " + g.exitValue());
            }
            if (done && last == 0) last = System.currentTimeMillis();
            if (last != 0 && System.currentTimeMillis() - last > 20000) return failed(log) ? 1 : 0;
            if (stop != null && stop.isFile()) return fail("остановлено");
            if (System.currentTimeMillis() > end) return fail("прогон не уложился в " + minutes + " мин");
        }
    }

    private static boolean done(File log) throws IOException {
        return text(log).contains("[pilot] конец");
    }

    private static boolean failed(File log) throws IOException {
        return text(log).contains("[pilot] ОШИБКА");
    }

    /** Конец журнала: он растёт, а строки пилота — последние. */
    private static String text(File log) throws IOException {
        java.io.RandomAccessFile r = new java.io.RandomAccessFile(log, "r");
        try {
            r.seek(Math.max(0, r.length() - 65536));
            byte[] b = new byte[(int) (r.length() - r.getFilePointer())];
            r.readFully(b);
            return new String(b, Install.UTF8);
        } finally {
            r.close();
        }
    }

    /** Свои флаги Java и сам прогон — перед -cp; другой сборщик мусора заменяет прежний (два сразу Java не принимает). */
    static List<String> flags(List<String> cmd, List<String> jvm, String conf) {
        List<String> r = new ArrayList<String>(cmd);
        for (String f : jvm) if (f.matches("-XX:\\+Use(G1|Z|Parallel|Serial|Shenandoah)GC")) for (java.util.Iterator<String> i = r.iterator(); i.hasNext(); )
            if (i.next().matches("-XX:(\\+Use(G1|Z|Parallel|Serial|Shenandoah)GC|-ZUncommit|MaxGCPauseMillis=.*)")) i.remove();
        int at = r.indexOf("-cp");
        r.addAll(at, jvm);
        r.add(at, "-Dmc189.pilot=" + conf);
        return r;
    }

    static String patch(String text, Map<String, String> opts) {
        StringBuilder s = new StringBuilder();
        for (String l : text.split("\r?\n")) if (!l.isEmpty() && !opts.containsKey(l.split(":", 2)[0])) s.append(l).append('\n');
        for (Map.Entry<String, String> e : opts.entrySet()) s.append(e.getKey()).append(':').append(e.getValue()).append('\n');
        return s.toString();
    }

    private static void restore(File of, File keep) throws IOException {
        Install.write(of, Install.read(keep));
        keep.delete();
    }

    private static void say(String s) {
        System.out.println("[play] " + s);
        System.out.flush();
    }

    private static int fail(String s) {
        say("ОШИБКА: " + s);
        return 1;
    }

    private Play() {}
}
