package mc189.launcher;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * Лаунчер Minecraft 1.8.9 + OptiFine одним jar-файлом — для macOS, Windows и Linux (нужна любая Java 8+, чтобы его открыть;
 * для игры Java он скачает сам). Настройки — те же, что у Launcher189.exe (launcher.json в папке MC189).
 * {@code java -jar MC189-Launcher.jar --prepare-only [--java 8|25] [--verify] [--no-optifine]} — без окна: всё скачать, показать команду,
 * с --verify ещё и прогнать классы игры через загрузчик модов.
 */
public final class Main {
    /** вход через прокси на главный сервер (docs/BRIDGE.md); 25590 — старый космос, остановлен */
    /** имя, а не IP игрового сервера: игра идёт через MineGuard (docs/WEB-HOST.md) */
    static final String DEFAULT_SERVER = "play.mc-ru.org:25565";

    /** launcher.json (поля как у Rust-лаунчера) */
    static final class Config {
        String nick = "";
        String server = DEFAULT_SERVER;
        int ram_mb = 2048;
        Integer java;
        String gc = "zgc";
        boolean jfr, renderer;
        /** автонастройка качества режима 26.3 под компьютер (docs/DUAL.md) */
        boolean auto = true;
        int vrd;
        /** ключ аккаунта (из пароля, см. Auth) и ник, для которого он посчитан */
        String key = "";
        String key_nick = "";
        /** выбранный режим (Modes) */
        String mode = "sao";
        /** запомненные входы: ник строчными → ключ (пароль на экране входа вводить не нужно) */
        java.util.Map<String, String> accounts = new java.util.TreeMap<String, String>();
    }

    static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    static File configFile() {
        return new File(new Install.Paths().root, "launcher.json");
    }

    static Config loadConfig() {
        Config c;
        try {
            c = GSON.fromJson(new String(Install.read(configFile()), Install.UTF8), Config.class);
        } catch (Exception e) {
            c = null;
        }
        if (c == null) c = new Config();
        if (c.server == null || c.server.trim().isEmpty() || c.server.equals("127.0.0.1:25565") || c.server.trim().startsWith("2.152.87.39:2559")) c.server = DEFAULT_SERVER;
        // на Mac старый LWJGL 2 надёжнее всего на Java 8; на Windows/Linux — 25
        // везде 25: режимы на 26.3 (docs/DUAL.md) идут только на ней; окно у 1.8.9 теперь своё (SDL), белого экрана Mac нет
        if (c.java == null) c.java = 25;
        if (c.gc == null) c.gc = "zgc";
        if (c.nick == null) c.nick = "";
        if (c.key == null) c.key = "";
        if (c.key_nick == null) c.key_nick = "";
        if (c.mode == null) c.mode = "sao";
        if (c.accounts == null) c.accounts = new java.util.TreeMap<String, String>();
        if (!c.key.isEmpty() && c.key_nick.equalsIgnoreCase(c.nick)) c.accounts.put(low(c.nick), c.key);
        return c;
    }

    static void saveConfig(Config c) {
        try {
            com.google.gson.JsonObject o = GSON.toJsonTree(c).getAsJsonObject();
            // наш адрес — пустым: сменится в новом выпуске — подхватят и старый лаунчер, и новый
            if (c.server != null && c.server.trim().equals(DEFAULT_SERVER)) o.addProperty("server", "");
            Install.write(configFile(), GSON.toJson(o).getBytes(Install.UTF8));
        } catch (IOException ignored) {
        }
    }

    static boolean validNick(String n) {
        return n.matches("[A-Za-z0-9_]{3,16}");
    }

    static Install.Opts opts(Config c, String nick) {
        Install.Opts o = new Install.Opts();
        o.nick = nick;
        o.server = c.server.trim();
        o.ramMb = c.ram_mb;
        o.gc = c.gc;
        o.jfr = c.jfr;
        o.renderer = c.renderer;
        o.auto = c.auto ? "1" : "0";
        o.vrd = c.vrd;
        return o;
    }

    public static void main(String[] args) throws Exception {
        List<String> av = java.util.Arrays.asList(args);
        // картинка окна без показа и без настоящих данных (сравнение оформления с Cadance):
        if (av.contains("--trouble-test")) System.exit(Trouble.test());
        // --shot <файл.png> [auth|register|home|trouble|profile|settings]
        if (av.contains("--shot") || av.contains("--preview")) {
            int i = Math.max(av.indexOf("--shot"), av.indexOf("--preview"));
            final String out = av.get(i + 1);
            final String which = av.size() > i + 2 ? av.get(i + 2) : "home";
            SwingUtilities.invokeAndWait(new Runnable() {
                public void run() {
                    Look.load();
                    Main m = new Main(true);
                    m.ui = new Ui(m, true);
                    try {
                        javax.imageio.ImageIO.write(m.ui.shot(which), "png", new File(out));
                    } catch (IOException e) {
                        e.printStackTrace();
                    }
                }
            });
            System.exit(0);
            return;
        }
        // обновлённый лаунчер уже скачан — запустить его (сам лаунчер остаётся запасным)
        if (!av.contains("--prepare-only") && SelfUpdate.delegate(args)) return;
        if (av.contains("--version")) {
            System.out.println("Cadance jar-лаунчер, выпуск " + SelfUpdate.ownSeq());
            return;
        }
        if (av.contains("--prepare-only")) {
            int jm = av.indexOf("--java") >= 0 ? Integer.parseInt(av.get(av.indexOf("--java") + 1)) : 25;
            final Install.Progress p = new Install.Progress();
            final int[] seen = {0};
            p.onChange = new Runnable() {
                public synchronized void run() {
                    synchronized (p.log) {
                        for (; seen[0] < p.log.size(); seen[0]++) System.out.println(p.log.get(seen[0]));
                    }
                }
            };
            Install.Paths paths = new Install.Paths();
            Install.Installed in;
            long t0 = System.nanoTime();
            try {
                in = Install.install(p, paths, jm);
            } catch (IOException e) {
                System.err.println("ОШИБКА: " + e.getMessage());
                System.exit(1);
                return;
            }
            if (av.contains("--no-optifine")) in.optifine = null; // проверка моделей своих блоков (печь без окна можно только без OptiFine)
            Config cfg = loadConfig();
            List<String> cmd = Install.command(paths, in, opts(cfg, validNick(cfg.nick) ? cfg.nick : "Player"));
            System.out.println("OptiFine: " + (in.optifine != null ? in.optifine : "нет"));
            System.out.println(cmd);
            System.out.println("[time] install " + (System.nanoTime() - t0) / 1000000 + " мс");
            // то, что окно делает фоном после запуска игры: полная sha1 файлов, принятых по штампу (docs/FAST-START.md З3)
            long t1 = System.nanoTime();
            int[] vl = Install.verifyLater(p);
            System.out.println("[time] фоновая проверка " + (System.nanoTime() - t1) / 1000000 + " мс: " + vl[0] + " файлов по штампу, испорчено " + vl[1]);
            if (av.contains("--verify")) {
                List<String> v = new ArrayList<String>(cmd);
                v.set(0, Install.findJava(in.java.getParentFile().getParentFile(), false).getPath());
                v.add("--mc189-verify");
                Process pr = new ProcessBuilder(v).directory(paths.game()).inheritIO().start();
                System.exit(pr.waitFor());
            }
            return;
        }
        if (av.contains("--play")) {
            System.exit(Play.run(av));
            return;
        }
        SwingUtilities.invokeLater(new Runnable() {
            public void run() {
                new Main().show();
            }
        });
    }

    // ---------- окно (оформление — Ui, как у основного лаунчера Cadance) ----------

    final Config cfg;
    final Install.Progress prog = new Install.Progress();
    volatile boolean busy;
    Ui ui;
    JFrame frame;
    /** сообщение самообновления (SelfUpdate пишет сюда) — окно показывает его в строке состояния */
    final JLabel updMsg = new JLabel() {
        public void setText(String s) {
            super.setText(s);
            if (Main.this.ui != null && s != null && !s.trim().isEmpty()) Main.this.ui.notice(s);
        }
    };

    Main() {
        this(false);
    }

    /** shot — для снимка окна: настройки-образец, настоящие файлы не читаются. */
    Main(boolean shot) {
        if (shot) {
            cfg = new Config();
            cfg.nick = "Player";
            cfg.ram_mb = 4096;
            cfg.java = 25;
            cfg.key = "0";
            cfg.key_nick = "Player";
        } else cfg = loadConfig();
    }

    void show() {
        Look.load();
        ui = new Ui(this, false);
        frame = new JFrame("Cadance");
        frame.setUndecorated(true);
        frame.setResizable(false);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        if (Look.logo != null) frame.setIconImage(Look.logo);
        frame.setContentPane(ui);
        frame.pack();
        // ступенчатые углы окна, как у Cadance (окно Tauri прозрачное за пределами рамки)
        try {
            GraphicsDevice gd = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
            if (gd.isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSPARENT))
                frame.setShape(Look.step(0, 0, Ui.W, Ui.H, 6));
        } catch (Throwable ignored) {
        }
        frame.setLocationRelativeTo(null);
        prog.onChange = new Runnable() {
            public void run() {
                SwingUtilities.invokeLater(new Runnable() { public void run() { ui.progress(); } });
            }
        };
        if (!logged()) ui.showAuth();
        ui.watchModes();
        frame.setVisible(true);
        SelfUpdate.checkLater(this); // обновление самого лаунчера — фоном
    }

    boolean logged() {
        return validNick(cfg.nick) && !cfg.key.isEmpty() && cfg.key_nick.equalsIgnoreCase(cfg.nick);
    }

    static String low(String nick) {
        return nick.toLowerCase(java.util.Locale.ROOT);
    }

    /** Пароль этого ника запомнен на этом компьютере. */
    boolean remembered(String nick) {
        return cfg.accounts.containsKey(low(nick));
    }

    void forget(String nick) {
        cfg.accounts.remove(low(nick));
        saveConfig(cfg);
    }

    /** Вход: пустой пароль — запомненный. Не в потоке окна: спрашивает базу. Ошибка — текст. */
    String login(String nick, char[] pass) {
        if (!validNick(nick)) return "Ник: от 3 до 16 латинских букв, цифр или _";
        String saved = cfg.accounts.get(low(nick)), key;
        boolean old = pass.length == 0 && saved != null;
        if (!old && pass.length < Auth.MIN_LEN) return pass.length == 0 ? "Введи пароль" : "Пароль: не короче " + Auth.MIN_LEN + " символов";
        try {
            key = old ? saved : Auth.key(nick, pass);
        } catch (Exception e) {
            return "Ошибка пароля: " + e;
        }
        String err = Accounts.ask("login", nick, key, null);
        if (old && "net".equals(err)) err = null; // вход запомнен, а базы не слышно — пароль проверит сервер игры
        if (err != null) {
            if (old && (err.equals("wrong") || err.equals("none"))) {
                forget(nick);
                if (err.equals("wrong")) return "Пароль этого аккаунта сменили — введи новый.";
            }
            return Accounts.text(err);
        }
        enter(nick, key);
        return null;
    }

    /** Регистрация: ник занимается сразу, в общей базе всех режимов. */
    String register(String nick, char[] pass) {
        if (!validNick(nick)) return "Ник: от 3 до 16 латинских букв, цифр или _";
        if (pass.length < Auth.NEW_LEN) return "Пароль: не короче " + Auth.NEW_LEN + " символов";
        String key;
        try {
            key = Auth.key(nick, pass);
        } catch (Exception e) {
            return "Ошибка пароля: " + e;
        }
        String err = Accounts.ask("register", nick, key, null);
        if (err != null) return Accounts.text(err);
        enter(nick, key);
        return null;
    }

    /** Сменить пароль своего аккаунта (профиль). */
    String change(char[] was, char[] pass) {
        if (pass.length < Auth.NEW_LEN) return "Новый пароль: не короче " + Auth.NEW_LEN + " символов";
        String key;
        try {
            key = Auth.key(cfg.nick, pass);
            String err = Accounts.ask("change", cfg.nick, Auth.key(cfg.nick, was), key);
            if (err != null) return err.equals("wrong") ? "Старый пароль неверный." : Accounts.text(err);
        } catch (Exception e) {
            return "Ошибка пароля: " + e;
        }
        enter(cfg.nick, key);
        return null;
    }

    private void enter(String nick, String key) {
        cfg.key = key;
        cfg.key_nick = nick;
        cfg.nick = nick;
        cfg.accounts.put(low(nick), key);
        Auth.write(new Install.Paths().game(), cfg.nick, cfg.key);
        saveConfig(cfg);
    }

    /** Выйти: ник и пароль остаются запомненными на экране входа; забыть — там же, «Забыть». */
    String logout() {
        if (busy) return "Идёт запуск игры — подожди";
        if (games == 0) prog.status = ""; // прошлые надписи — не про следующий аккаунт
        cfg.key = "";
        cfg.key_nick = "";
        Auth.write(new Install.Paths().game(), cfg.nick, "");
        saveConfig(cfg);
        return null;
    }

    static void open(File d) {
        d.mkdirs();
        try {
            if (Install.OS == Install.Os.MAC) new ProcessBuilder("open", d.getPath()).start();
            else if (Install.OS == Install.Os.WINDOWS) new ProcessBuilder("explorer", d.getPath()).start();
            else Desktop.getDesktop().open(d);
        } catch (Exception ignored) {
        }
    }

    static void browse(String url) {
        try {
            Desktop.getDesktop().browse(new URI(url));
        } catch (Exception e) {
            try {
                new ProcessBuilder(Install.OS == Install.Os.MAC ? "open" : "xdg-open", url).start();
            } catch (Exception ignored) {
            }
        }
    }

    /** «Играть»: нужен выполненный вход; дальше ход — в prog (строка состояния и журнал окна). */
    private int games;

    /** что случилось — карточка на главной (Trouble); null — всё хорошо */
    volatile Trouble trouble;

    void trouble(Trouble t) {
        trouble = t;
        if (t != null) {
            prog.log("Ошибка: " + t.title);
            prog.status = "";
        }
        SwingUtilities.invokeLater(new Runnable() { public void run() { ui.refresh(); } });
    }

    /** «Собрать отчёт»: zip в папке игры, показать его игроку — отправит сам. */
    void report() {
        final Install.Paths paths = new Install.Paths();
        new Thread(new Runnable() {
            public void run() {
                try {
                    File f = Trouble.report(paths, prog.log);
                    trouble = null;
                    prog.status("Отчёт готов — пришли файл " + f.getName());
                    Trouble.show(f);
                } catch (Exception e) {
                    trouble = null;
                    prog.status("Ошибка: отчёт не собрать — " + e.getMessage());
                }
                SwingUtilities.invokeLater(new Runnable() { public void run() { ui.refresh(); } });
            }
        }, "отчёт").start();
    }

    static final String STARTED = "Игра запущена — подключаемся к серверу", JOINED = "Вы подключены, приятной игры!";

    /** Строка состояния об игре: пока своих слов (ошибка, скачивание) в ней нет. */
    void gameStatus(String s) {
        String now = prog.status;
        if (!now.equals(STARTED) && !now.equals(JOINED)) return;
        if (s.isEmpty()) {
            prog.status = "";
            prog.onChange.run();
        } else prog.status(s);
    }

    /** Следить за журналом, пока игра жива: вошла — сказать (загрузчик пишет «[mc189] JOINED»). true — вошла. */
    private boolean follow(Process game, File log) throws InterruptedException {
        byte[] mark = "[mc189] JOINED".getBytes(Install.UTF8);
        long at = 0;
        while (true) {
            boolean alive = game.isAlive();
            try {
                java.io.RandomAccessFile r = new java.io.RandomAccessFile(log, "r");
                try {
                    long from = Math.max(0, at - mark.length);
                    byte[] b = new byte[(int) Math.min(4 << 20, Math.max(0, r.length() - from))];
                    r.seek(from);
                    r.readFully(b);
                    at = from + b.length;
                    if (new String(b, "ISO-8859-1").contains("[mc189] JOINED")) return true;
                } finally {
                    r.close();
                }
            } catch (IOException ignored) { /* журнал ещё не создан */
            }
            if (!alive) return false;
            Thread.sleep(500);
        }
    }

    /** Пока игра открыта, лаунчер не анимирует персонажа: весь процессор — игре (HeroView.paused). Закрылась — убрать надпись. */
    private void watch(final Process game, final File log) {
        synchronized (this) {
            games++;
            HeroView.paused = true;
        }
        Thread t = new Thread(new Runnable() {
            public void run() {
                boolean joined = false;
                long started = System.currentTimeMillis() - 2000; // у файлов на диске время грубее
                int code = 0;
                try {
                    joined = follow(game, log);
                    if (joined) gameStatus(JOINED);
                    code = game.waitFor();
                } catch (InterruptedException ignored) {
                }
                synchronized (Main.this) {
                    if (--games > 0) return;
                    HeroView.paused = false;
                }
                Trouble t = Trouble.game(new Install.Paths(), code, joined, started);
                gameStatus("");
                if (t != null) trouble(t);
                SwingUtilities.invokeLater(new Runnable() { public void run() { ui.heroResume(); } });
            }
        }, "ждёт игру");
        t.setDaemon(true);
        t.start();
    }

    /** «Проверить файлы» в настройках: сверить всё и скачать испорченное, игру не запускать. */
    void repair() {
        if (busy) return;
        busy = true;
        trouble = null;
        prog.status("Проверяю файлы игры…");
        ui.refresh();
        new Thread(new Runnable() {
            public void run() {
                try {
                    Install.Paths paths = new Install.Paths();
                    Install.distrust(paths);
                    prog.fetched.set(0);
                    Install.install(prog, paths, cfg.java);
                    int n = prog.fetched.get();
                    prog.status(n == 0 ? "Файлы проверены: всё в порядке" : "Файлы проверены: исправлено " + n);
                } catch (Exception e) {
                    prog.log(String.valueOf(e));
                    trouble(Trouble.error(e));
                }
                busy = false;
                SwingUtilities.invokeLater(new Runnable() { public void run() { ui.refresh(); } });
            }
        }, "проверка файлов").start();
    }

    void play() {
        if (busy) return;
        if (!logged()) {
            prog.status("Сначала войди в аккаунт");
            return;
        }
        Auth.write(new Install.Paths().game(), cfg.nick, cfg.key);
        saveConfig(cfg);
        busy = true;
        trouble = null;
        ui.refresh();
        new Thread(new Runnable() {
            public void run() {
                Install.Paths paths = new Install.Paths();
                Modes.Mode mode = ui.mode();
                long clicked = System.currentTimeMillis();
                try {
                    Install.Installed in = Install.install(prog, paths, cfg.java);
                    Install.Opts o = opts(cfg, cfg.nick);
                    if (mode != null && cfg.server.trim().equals(DEFAULT_SERVER)) { // свой адрес в launcher.json важнее
                        o.server = mode.server;
                        o.go = mode.go;
                    }
                    List<String> cmd = Install.command(paths, in, o);
                    File logf = new File(paths.root, "last-game.log");
                    paths.game().mkdirs();
                    // отметки времени запуска (docs/FAST-START.md З4): те же часы, что [boot]/[join] загрузчика и log4j
                    long now = System.currentTimeMillis();
                    // обрезать и писать на месте, а не заменять файл: на Windows его ещё держит прошлая игра (её вывод) —
                    // удалить нельзя, обрезать можно (как раньше redirectOutput)
                    FileOutputStream lo = new FileOutputStream(logf);
                    try {
                        lo.write(("[launch] " + clicked + " Играть нажато\n[launch] " + now + " запуск Java (проверка файлов " + (now - clicked) + " мс)\n").getBytes(Install.UTF8));
                    } finally {
                        lo.close();
                    }
                    prog.status(STARTED);
                    watch(Install.process(cmd, paths).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(logf)).start(), logf);
                    // полная проверка файлов, принятых по штампу, — пока игра грузится (docs/FAST-START.md З3)
                    if (Install.verifyLater(prog)[1] > 0) prog.status("Найдены повреждённые файлы — перезапусти игру, они скачаются заново");
                } catch (Exception e) {
                    prog.log(String.valueOf(e));
                    trouble(Trouble.error(e));
                }
                busy = false;
                SwingUtilities.invokeLater(new Runnable() { public void run() { ui.refresh(); } });
            }
        }, "install").start();
    }
}
