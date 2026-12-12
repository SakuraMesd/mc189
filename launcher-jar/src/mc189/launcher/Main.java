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
    static final String DEFAULT_SERVER = "2.152.87.39:25591";

    /** launcher.json (поля как у Rust-лаунчера) */
    static final class Config {
        String nick = "";
        String server = DEFAULT_SERVER;
        int ram_mb = 2048;
        Integer java;
        String gc = "zgc";
        boolean jfr, renderer;
        int vrd;
        /** ключ аккаунта (из пароля, см. Auth) и ник, для которого он посчитан */
        String key = "";
        String key_nick = "";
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
        if (c.server == null || c.server.trim().isEmpty() || c.server.equals("127.0.0.1:25565") || c.server.trim().equals("2.152.87.39:25590")) c.server = DEFAULT_SERVER;
        // на Mac старый LWJGL 2 надёжнее всего на Java 8; на Windows/Linux — 25
        // везде 25: режимы на 26.3 (docs/DUAL.md) идут только на ней; окно у 1.8.9 теперь своё (SDL), белого экрана Mac нет
        if (c.java == null) c.java = 25;
        if (c.gc == null) c.gc = "zgc";
        if (c.nick == null) c.nick = "";
        if (c.key == null) c.key = "";
        if (c.key_nick == null) c.key_nick = "";
        return c;
    }

    static void saveConfig(Config c) {
        try {
            Install.write(configFile(), GSON.toJson(c).getBytes(Install.UTF8));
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
        o.vrd = c.vrd;
        return o;
    }

    public static void main(String[] args) throws Exception {
        List<String> av = java.util.Arrays.asList(args);
        // картинка окна без показа (проверка оформления): --preview <файл.png>
        if (av.contains("--preview")) {
            final String out = av.get(av.indexOf("--preview") + 1);
            SwingUtilities.invokeAndWait(new Runnable() {
                public void run() {
                    Main m = new Main();
                    m.show(false);
                    m.updMsg.setText("Лаунчер обновлён до выпуска 4 (со след. запуска)");
                    m.prog.status("Проверка файлов игры…");
                    m.showProgress();
                    m.bar.setVisible(true);
                    m.bar.setValue(62);
                    Container c = m.frame.getContentPane();
                    c.setSize(980, 600);
                    layoutAll(c);
                    java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(980, 600, java.awt.image.BufferedImage.TYPE_INT_RGB);
                    Graphics2D g = img.createGraphics();
                    c.paint(g);
                    g.dispose();
                    try {
                        javax.imageio.ImageIO.write(img, "png", new File(out));
                    } catch (IOException e) {
                        e.printStackTrace();
                    }
                    m.frame.dispose();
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
        SwingUtilities.invokeLater(new Runnable() {
            public void run() {
                new Main().show();
            }
        });
    }

    // ---------- окно ----------

    final Config cfg = loadConfig();
    final Install.Progress prog = new Install.Progress();
    JFrame frame;
    JTextField nick, server;
    JPasswordField pass;
    JSpinner ram;
    JRadioButton j25, j8, zgc, g1;
    JCheckBox jfr, renderer;
    JComboBox<String> vrd;
    JButton play;
    JLabel status, hint;
    JProgressBar bar;
    JTextArea log;
    volatile boolean busy;

    static final int[] VRD = {8, 12, 16, 24, 32, 0};

    JDialog settingsDlg, skinDlg, logDlg;
    JLabel updMsg;

    void show() {
        show(true);
    }

    /** Окно в стиле Cadance (Look): слева панель входа с кнопкой «Играть», справа снизу — настройки, скин, журнал. */
    void show(boolean visible) {
        Look.load();
        frame = new JFrame("Cadance — Minecraft 1.8.9");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        if (Look.logo != null) frame.setIconImage(Look.logo);
        Look.Backdrop root = new Look.Backdrop(new GridBagLayout());

        // ---------- поля (часть — в окне «Настройки») ----------
        nick = Look.field(new JTextField(cfg.nick, 16));
        pass = Look.field(new JPasswordField(16));
        server = Look.field(new JTextField(cfg.server, 16));
        ram = new JSpinner(new SpinnerNumberModel(Math.max(1024, Math.min(16384, cfg.ram_mb)), 1024, 16384, 512));
        j25 = new JRadioButton("25 (быстрее)", cfg.java != 8);
        j8 = new JRadioButton("8 (запасная" + (Install.OS == Install.Os.MAC ? ", лучше для Mac)" : ")"), cfg.java == 8);
        group(j25, j8);
        zgc = new JRadioButton("ZGC (ровнее)", !"g1".equals(cfg.gc));
        g1 = new JRadioButton("G1 (выше средний)", "g1".equals(cfg.gc));
        group(zgc, g1);
        jfr = new JCheckBox("писать JFR в папку bench", cfg.jfr);
        vrd = new JComboBox<String>();
        for (int v : VRD) vrd.addItem(v == 0 ? "как по горизонтали" : v + " чанков");
        for (int i = 0; i < VRD.length; i++) if (VRD[i] == cfg.vrd) vrd.setSelectedIndex(i);
        renderer = new JCheckBox("свой (эксперимент; с OptiFine выключится)", cfg.renderer);

        // ---------- панель входа ----------
        Look.Sheet sheet = new Look.Sheet(new GridBagLayout());
        GridBagConstraints g = new GridBagConstraints();
        g.gridx = 0;
        g.fill = GridBagConstraints.HORIZONTAL;
        g.anchor = GridBagConstraints.WEST;
        g.insets = new Insets(2, 0, 2, 0);
        g.weightx = 1;
        JLabel head = Look.label("Вход", 26, Color.WHITE);
        head.setFont(Look.b(26));
        sheet.add(head, g);
        g.insets = new Insets(10, 0, 2, 0);
        sheet.add(Look.label("Ник", 13, Look.MUTED), g);
        g.insets = new Insets(2, 0, 2, 0);
        sheet.add(nick, g);
        g.insets = new Insets(8, 0, 2, 0);
        sheet.add(Look.label("Пароль", 13, Look.MUTED), g);
        g.insets = new Insets(2, 0, 2, 0);
        sheet.add(pass, g);
        hint = Look.label(" ", 12, Look.WARN);
        g.insets = new Insets(6, 0, 6, 0);
        sheet.add(hint, g);
        play = new Look.PlayButton();
        play.setPreferredSize(new Dimension(340, 74));
        g.insets = new Insets(4, 0, 8, 0);
        g.fill = GridBagConstraints.NONE;
        g.anchor = GridBagConstraints.CENTER;
        sheet.add(play, g);
        g.fill = GridBagConstraints.HORIZONTAL;
        status = Look.label(" ", 12, Look.TEXT);
        g.insets = new Insets(2, 0, 4, 0);
        sheet.add(status, g);
        final Look.Bar lb = new Look.Bar();
        lb.setVisible(false);
        sheet.add(lb, g);
        updMsg = Look.label(" ", 11, Look.MUTED);
        sheet.add(updMsg, g);
        bar = new JProgressBar(0, 100) {
            public void setValue(int v) { super.setValue(v); lb.set(v); }
            public void setVisible(boolean v) { lb.setVisible(v); }
        };
        log = new JTextArea(18, 70);
        log.setEditable(false);
        log.setFont(Look.f(11));
        log.setBackground(Look.NAVY);
        log.setForeground(Look.MUTED);

        GridBagConstraints r = new GridBagConstraints();
        r.gridx = 0;
        r.gridy = 0;
        r.anchor = GridBagConstraints.NORTHWEST;
        r.insets = new Insets(100, 36, 20, 20);
        r.weightx = 1;
        r.weighty = 1;
        // строки статуса не растягивают панель (иначе раскладка сожмёт кнопку до минимума)
        for (JComponent c : new JComponent[] {hint, status, updMsg, lb, nick, pass}) {
            Dimension d = c.getPreferredSize();
            c.setPreferredSize(new Dimension(340, d.height));
            c.setMinimumSize(new Dimension(340, d.height));
        }
        play.setMinimumSize(play.getPreferredSize());
        sheet.setPreferredSize(new Dimension(390, sheet.getPreferredSize().height));
        root.add(sheet, r);

        // ---------- кнопки внизу справа ----------
        JPanel bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        bottom.setOpaque(false);
        final Install.Paths paths = new Install.Paths();
        bottom.add(Look.small("Настройки", new Runnable() { public void run() { settingsDlg.pack(); settingsDlg.setVisible(true); } }));
        bottom.add(Look.small("Скин", new Runnable() { public void run() { skinDlg.pack(); skinDlg.setVisible(true); } }));
        bottom.add(Look.small("Журнал", new Runnable() { public void run() { logDlg.setVisible(true); } }));
        bottom.add(Look.small("Папка игры", new Runnable() { public void run() { open(paths.game()); } }));
        r.gridy = 1;
        r.weighty = 0;
        r.anchor = GridBagConstraints.SOUTHEAST;
        r.insets = new Insets(0, 20, 18, 20);
        root.add(bottom, r);

        // ---------- окно «Настройки» ----------
        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints f = new GridBagConstraints();
        f.insets = new Insets(4, 4, 4, 4);
        f.anchor = GridBagConstraints.WEST;
        row(form, f, 0, "Сервер", server);
        row(form, f, 1, "Память, МБ", ram);
        row(form, f, 2, "Java", flow(j25, j8));
        row(form, f, 3, "Сборщик", flow(zgc, g1));
        row(form, f, 4, "Профиль", jfr);
        row(form, f, 5, "Вертикаль", vrd);
        row(form, f, 6, "Рендерер", renderer);
        JPanel of = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        of.add(Look.small("Папка OptiFine", new Runnable() { public void run() { open(paths.optifineDir()); } }));
        // официальная страница нужной версии; файл ляжет в «Загрузки», лаунчер найдёт его сам
        of.add(Look.small("Скачать OptiFine", new Runnable() { public void run() { browse("https://optifine.net/adloadx?f=OptiFine_1.8.9_HD_U_M5.jar"); } }));
        of.add(Look.small("Замеры", new Runnable() { public void run() { open(new File(paths.game(), "bench")); } }));
        row(form, f, 7, "", of);
        settingsDlg = dialog("Настройки", form);

        // ---------- окно «Скин» ----------
        File gameDir = paths.game();
        JPanel sk = new JPanel(new GridBagLayout());
        GridBagConstraints k = new GridBagConstraints();
        k.insets = new Insets(4, 4, 4, 4);
        k.anchor = GridBagConstraints.WEST;
        JLabel skinMsg = new JLabel(" ");
        JCheckBox slim = new JCheckBox("тонкие руки (как у Алекс)");
        row(sk, k, 0, "Скин", Skin.row(frame, gameDir, false, skinMsg, slim));
        row(sk, k, 1, "", slim);
        row(sk, k, 2, "Плащ", Skin.row(frame, gameDir, true, skinMsg, null));
        row(sk, k, 3, "", skinMsg);
        skinDlg = dialog("Скин и плащ", sk);

        // ---------- окно «Журнал» ----------
        JScrollPane ls = new JScrollPane(log);
        ls.setBorder(BorderFactory.createLineBorder(Look.EDGE_DIM, 2));
        logDlg = dialog("Журнал", ls);

        java.awt.event.ActionListener upd = new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent e) { refresh(); }
        };
        j25.addActionListener(upd);
        j8.addActionListener(upd);
        javax.swing.event.DocumentListener docs = new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { refresh(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { refresh(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { refresh(); }
        };
        nick.getDocument().addDocumentListener(docs);
        pass.getDocument().addDocumentListener(docs);
        play.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent e) { play(); }
        });
        prog.onChange = new Runnable() {
            public void run() {
                SwingUtilities.invokeLater(new Runnable() { public void run() { showProgress(); } });
            }
        };
        frame.setContentPane(root);
        frame.setSize(980, 600);
        frame.setMinimumSize(new Dimension(820, 540));
        frame.setLocationRelativeTo(null);
        refresh();
        if (visible) {
            frame.setVisible(true);
            SelfUpdate.checkLater(this); // обновление самого лаунчера — фоном
        }
    }

    /** Тёмное окно-лист (настройки, скин, журнал). */
    JDialog dialog(String title, JComponent body) {
        JDialog d = new JDialog(frame, title, false);
        Look.Sheet sh = new Look.Sheet(new BorderLayout(0, 10));
        JLabel h = Look.label(title, 22, Color.WHITE);
        h.setFont(Look.b(22));
        sh.add(h, BorderLayout.NORTH);
        sh.add(body, BorderLayout.CENTER);
        Look.darken(sh);
        JPanel back = new JPanel(new BorderLayout());
        back.setBackground(Look.SHEET);
        back.setBorder(new EmptyBorder(8, 8, 8, 8));
        back.add(sh);
        d.setContentPane(back);
        d.pack();
        d.setLocationRelativeTo(frame);
        return d;
    }

    static void layoutAll(Container c) {
        c.doLayout();
        for (Component k : c.getComponents()) if (k instanceof Container) layoutAll((Container) k);
    }

    static void group(AbstractButton... bs) {
        ButtonGroup g = new ButtonGroup();
        for (AbstractButton b : bs) g.add(b);
    }

    static JPanel flow(JComponent... cs) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        for (JComponent c : cs) p.add(c);
        return p;
    }

    static void row(JPanel f, GridBagConstraints g, int y, String label, JComponent c) {
        g.gridx = 0;
        g.gridy = y;
        JLabel l = new JLabel(label);
        l.setForeground(Look.MUTED);
        f.add(l, g);
        g.gridx = 1;
        f.add(c, g);
    }

    static JButton button(String text, final Runnable r) {
        JButton b = new JButton(text);
        b.setFont(b.getFont().deriveFont(11f));
        b.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent e) { r.run(); }
        });
        return b;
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

    boolean hasKey() {
        return !cfg.key.isEmpty() && cfg.key_nick.equalsIgnoreCase(nick.getText().trim());
    }

    void refresh() {
        boolean nickOk = validNick(nick.getText().trim());
        int pl = pass.getPassword().length;
        boolean passOk = pl == 0 ? hasKey() : pl >= Auth.MIN_LEN;
        boolean ok = nickOk && passOk;
        pass.setToolTipText(hasKey() ? "Пароль сохранён — вводить не нужно" : "Введи пароль (новый ник — придумай, первый вход его запомнит)");
        boolean j = j25.isSelected();
        zgc.setEnabled(!busy && j);
        g1.setEnabled(!busy && j);
        jfr.setEnabled(!busy && j);
        for (JComponent c : new JComponent[] {nick, pass, server, ram, j25, j8, vrd, renderer}) c.setEnabled(!busy);
        play.setEnabled(!busy && ok);
        play.setText(busy ? "Подготовка…" : "ИГРАТЬ");
        hint.setText(!nickOk ? "Ник: 3–16 символов, латиница, цифры, _"
                : !passOk ? "Пароль: не короче " + Auth.MIN_LEN + " символов (первый вход с новым ником его запомнит)"
                : hasKey() && pl == 0 ? "Пароль сохранён" : " ");
        hint.setForeground(ok ? Look.OK : Look.WARN);
    }

    void showProgress() {
        status.setText(prog.status);
        bar.setVisible(prog.total > 0);
        if (prog.total > 0) bar.setValue(prog.done * 100 / prog.total);
        StringBuilder s = new StringBuilder();
        synchronized (prog.log) {
            for (int i = Math.max(0, prog.log.size() - 40); i < prog.log.size(); i++) s.append(prog.log.get(i)).append('\n');
        }
        log.setText(s.toString());
        log.setCaretPosition(log.getDocument().getLength());
    }

    void play() {
        cfg.nick = nick.getText().trim();
        cfg.server = server.getText().trim();
        cfg.ram_mb = (Integer) ram.getValue();
        cfg.java = j8.isSelected() ? 8 : 25;
        cfg.gc = g1.isSelected() ? "g1" : "zgc";
        cfg.jfr = jfr.isSelected();
        cfg.renderer = renderer.isSelected();
        cfg.vrd = VRD[vrd.getSelectedIndex()];
        char[] pw = pass.getPassword();
        if (pw.length > 0) {
            try {
                cfg.key = Auth.key(cfg.nick, pw);
                cfg.key_nick = cfg.nick;
            } catch (Exception e) {
                prog.status("Ошибка пароля: " + e);
                return;
            }
            java.util.Arrays.fill(pw, '\0');
            pass.setText("");
        }
        Auth.write(new Install.Paths().game(), cfg.nick, cfg.key);
        saveConfig(cfg);
        busy = true;
        refresh();
        new Thread(new Runnable() {
            public void run() {
                Install.Paths paths = new Install.Paths();
                long clicked = System.currentTimeMillis();
                try {
                    Install.Installed in = Install.install(prog, paths, cfg.java);
                    List<String> cmd = Install.command(paths, in, opts(cfg, cfg.nick));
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
                    new ProcessBuilder(cmd).directory(paths.game()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(logf)).start();
                    prog.status("Игра запущена — подключаемся к серверу");
                    // полная проверка файлов, принятых по штампу, — пока игра грузится (docs/FAST-START.md З3)
                    if (Install.verifyLater(prog)[1] > 0) prog.status("Найдены повреждённые файлы — перезапусти игру, они скачаются заново");
                } catch (Exception e) {
                    prog.status("Ошибка: " + e.getMessage());
                }
                busy = false;
                SwingUtilities.invokeLater(new Runnable() { public void run() { refresh(); } });
            }
        }, "install").start();
    }
}
