package mc189.pilot;

import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Без слов — пилот на ноутбуке (окно). Со словами — управление с ПК (docs/PILOT.md):
 * pair адрес код | info | put launcher.jar | run [имя прогона] [--still 90] [--turn 60] [--opt renderDistance=4] [--jvm -Xmx3000M] | state | screen | stop
 */
public final class Main {
    static File pc() {
        return new File(System.getProperty("mc189.pilot.pair", System.getProperty("user.home") + "/.mc189-pilot"));
    }

    private static String host;
    private static byte[] key;

    private static void pairing() throws Exception {
        if (key != null) return;
        if (!pc().isFile()) throw new IOException("сначала: pair <адрес> <код>");
        String[] s = new String(Files.readAllBytes(pc().toPath()), "UTF-8").trim().split("\\s+");
        host = s[0];
        key = Link.key(s[1]);
    }

    /** Один запрос. body — что послать, to — куда сложить вложение ответа. */
    private static String[] ask(InputStream body, OutputStream to, String... q) throws Exception {
        pairing();
        Socket s = new Socket();
        try {
            int port = Integer.getInteger("mc189.pilot.port", Link.PORT);
            s.connect(new InetSocketAddress(host, port), 6000);
            s.setSoTimeout(60000);
            Link l = new Link(s, key, false);
            l.send(q, body);
            String[] r;
            try {
                r = l.head();
            } catch (EOFException e) {
                throw new IOException("пилот закрыл связь: скорее всего, код не подошёл");
            }
            if (!r[0].equals("ок")) throw new IOException("пилот: " + r[1]);
            if (to != null) l.body(to);
            return r;
        } finally {
            s.close();
        }
    }

    public static void main(String[] a) throws Exception {
        if (a.length == 0 || a[0].equals("--agent")) {
            File self = new File(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParentFile();
            Agent g = new Agent(a.length > 1 ? new File(a[1]) : new File(Agent.game(), "pilot"));
            if (a.length == 0) g.window(new File(self, "Cadance.jar"));
            try {
                g.serve(Integer.getInteger("mc189.pilot.port", Link.PORT));
            } catch (BindException e) {
                g.say("Порт занят: пилот, похоже, уже открыт. Закройте это окно.");
            }
            return;
        }
        try {
            client(a);
        } catch (IOException | SecurityException e) {
            System.out.println("ОШИБКА: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void client(String[] a) throws Exception {
        String c = a[0];
        if (c.equals("pair")) {
            Link.key(a[2]);
            Files.write(pc().toPath(), (a[1] + " " + a[2] + "\n").getBytes("UTF-8"));
            System.out.println(ask(null, null, "info")[1]);
        } else if (c.equals("info")) {
            System.out.println(ask(null, null, "info")[1]);
        } else if (c.equals("put")) {
            put(new File(a[1]));
        } else if (c.equals("state")) {
            String[] s = ask(null, null, "state");
            System.out.println("прогон: " + s[1] + ", " + s[2] + " с\n--- лаунчер\n" + s[3] + "\n--- игра\n" + s[4]);
        } else if (c.equals("stop")) {
            ask(null, null, "stop");
            System.out.println("остановлено");
        } else if (c.equals("screen")) {
            fetch(new File(a.length > 1 ? a[1] : "screen.png"), "screen");
        } else if (c.equals("run")) {
            run(a);
        } else throw new IOException("не знаю команду " + c);
    }

    private static void put(File f) throws Exception {
        String sha = Agent.sha(f);
        if (ask(null, null, "have")[1].equals(sha)) {
            System.out.println("эта сборка уже на ноутбуке");
            return;
        }
        InputStream in = new FileInputStream(f);
        try { ask(in, null, "put", sha); } finally { in.close(); }
        System.out.println("сборка отправлена, " + (f.length() >> 20) + " МБ");
    }

    private static boolean fetch(File to, String... q) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try {
            ask(null, o, q);
        } catch (IOException e) {
            if (String.valueOf(e.getMessage()).contains("нет файла")) return false;
            throw e;
        }
        Files.write(to.toPath(), o.toByteArray());
        System.out.println("→ " + to);
        return true;
    }

    /** Прогон до конца: показывать новые строки [pilot], затем забрать журналы и снимок в bench/<время>-<имя>. */
    private static void run(String[] a) throws Exception {
        String name = a.length > 1 && !a[1].startsWith("--") ? a[1] : "run";
        List<String> q = new ArrayList<String>(Collections.singletonList("run"));
        for (int i = name.equals("run") && (a.length < 2 || a[1].startsWith("--")) ? 1 : 2; i < a.length; i++) q.add(a[i]);
        ask(null, null, q.toArray(new String[0]));
        File dir = new File(System.getProperty("mc189.pilot.out", "bench"), new SimpleDateFormat("MMdd-HHmm").format(new Date()) + "-" + name.replaceAll("[^\\p{L}\\p{N}_.-]", "_"));
        dir.mkdirs();
        Files.write(new File(dir, "args.txt").toPath(), q.toString().getBytes("UTF-8"));
        Set<String> seen = new HashSet<String>();
        int lost = 0;
        boolean good;
        while (true) {
            Thread.sleep(5000);
            String[] s;
            try {
                s = ask(null, null, "state");
                lost = 0;
            } catch (IOException e) { // WiFi моргнул — прогон на ноутбуке идёт сам
                if (++lost > 24) throw e;
                continue;
            }
            for (String l : (s[3] + "\n" + s[4]).split("\r?\n"))
                if ((l.contains("[pilot]") || l.contains("[play]")) && seen.add(l)) System.out.println(s[2] + " с  " + l);
            if (!s[1].equals("идёт")) {
                System.out.println("прогон: " + s[1]);
                good = s[1].equals("конец 0");
                break;
            }
        }
        fetch(new File(dir, "last-game.log"), "get", "last-game.log");
        fetch(new File(dir, "launch.log"), "get", "launch.log");
        fetch(new File(dir, "shot.png"), "get", "shot");
        fetch(new File(dir, "crash.txt"), "get", "crash");
        if (!good) throw new IOException("прогон не удался, подробности в " + dir);
    }
}
