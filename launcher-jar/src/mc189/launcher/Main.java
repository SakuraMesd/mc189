package mc189.launcher;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.io.File;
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
    static final String DEFAULT_SERVER = "2.152.87.39:25590";

    /** launcher.json (поля как у Rust-лаунчера) */
    static final class Config {
        String nick = "";
        String server = DEFAULT_SERVER;
        int ram_mb = 2048;
        Integer java;
        String gc = "zgc";
        boolean jfr;
        int vrd;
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
        if (c.server == null || c.server.trim().isEmpty() || c.server.equals("127.0.0.1:25565")) c.server = DEFAULT_SERVER;
        // на Mac старый LWJGL 2 надёжнее всего на Java 8; на Windows/Linux — 25
        if (c.java == null) c.java = Install.OS == Install.Os.MAC ? 8 : 25;
        if (c.gc == null) c.gc = "zgc";
        if (c.nick == null) c.nick = "";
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
        o.vrd = c.vrd;
        return o;
    }

    public static void main(String[] args) throws Exception {
        List<String> av = java.util.Arrays.asList(args);
        if (av.contains("--prepare-only")) {
            int jm = av.indexOf("--java") >= 0 ? Integer.parseInt(av.get(av.indexOf("--java") + 1)) : (Install.OS == Install.Os.MAC ? 8 : 25);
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
    JSpinner ram;
    JRadioButton j25, j8, zgc, g1;
    JCheckBox jfr;
    JComboBox<String> vrd;
    JButton play;
    JLabel status, hint;
    JProgressBar bar;
    JTextArea log;
    volatile boolean busy;

    static final int[] VRD = {8, 12, 16, 24, 32, 0};

    void show() {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
        }
        frame = new JFrame("Minecraft 1.8.9");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBorder(new EmptyBorder(14, 16, 12, 16));

        JPanel head = new JPanel(new GridLayout(2, 1));
        JLabel t = new JLabel("Minecraft 1.8.9", SwingConstants.CENTER);
        t.setFont(t.getFont().deriveFont(Font.BOLD, 26f));
        JLabel sub = new JLabel("OptiFine · свой загрузчик модов · сервер на Rust", SwingConstants.CENTER);
        sub.setForeground(Color.GRAY);
        head.add(t);
        head.add(sub);
        root.add(head, BorderLayout.NORTH);

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(3, 3, 3, 3);
        g.anchor = GridBagConstraints.WEST;
        nick = new JTextField(cfg.nick, 18);
        server = new JTextField(cfg.server, 18);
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
        row(form, g, 0, "Ник", nick);
        row(form, g, 1, "Сервер", server);
        row(form, g, 2, "Память, МБ", ram);
        row(form, g, 3, "Java", flow(j25, j8));
        row(form, g, 4, "Сборщик", flow(zgc, g1));
        row(form, g, 5, "Профиль", jfr);
        row(form, g, 6, "Вертикаль", vrd);
        File gameDir = new Install.Paths().game();
        JLabel skinMsg = new JLabel(" ");
        skinMsg.setFont(skinMsg.getFont().deriveFont(11f));
        JCheckBox slim = new JCheckBox("тонкие руки (как у Алекс)");
        row(form, g, 7, "Скин", Skin.row(frame, gameDir, false, skinMsg, slim));
        row(form, g, 8, "", slim);
        row(form, g, 9, "Плащ", Skin.row(frame, gameDir, true, skinMsg, null));
        row(form, g, 10, "", skinMsg);

        JPanel mid = new JPanel(new BorderLayout(0, 8));
        mid.add(form, BorderLayout.NORTH);
        JPanel playBox = new JPanel(new BorderLayout(0, 4));
        play = new JButton("ИГРАТЬ");
        play.setFont(play.getFont().deriveFont(Font.BOLD, 20f));
        play.setPreferredSize(new Dimension(220, 46));
        JPanel pc = new JPanel(new FlowLayout(FlowLayout.CENTER));
        pc.add(play);
        playBox.add(pc, BorderLayout.NORTH);
        hint = new JLabel(" ", SwingConstants.CENTER);
        hint.setForeground(new Color(200, 60, 60));
        playBox.add(hint, BorderLayout.CENTER);
        status = new JLabel(" ");
        bar = new JProgressBar(0, 100);
        bar.setStringPainted(true);
        bar.setVisible(false);
        JPanel st = new JPanel(new BorderLayout(0, 4));
        st.add(status, BorderLayout.NORTH);
        st.add(bar, BorderLayout.SOUTH);
        playBox.add(st, BorderLayout.SOUTH);
        mid.add(playBox, BorderLayout.CENTER);
        log = new JTextArea(6, 40);
        log.setEditable(false);
        log.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        mid.add(new JScrollPane(log), BorderLayout.SOUTH);
        root.add(mid, BorderLayout.CENTER);

        JPanel bottom = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        final Install.Paths paths = new Install.Paths();
        bottom.add(button("Папка OptiFine", new Runnable() { public void run() { open(paths.optifineDir()); } }));
        // официальная страница нужной версии; файл ляжет в «Загрузки», лаунчер найдёт его сам
        bottom.add(button("Скачать OptiFine", new Runnable() { public void run() { browse("https://optifine.net/adloadx?f=OptiFine_1.8.9_HD_U_M5.jar"); } }));
        bottom.add(button("Замеры", new Runnable() { public void run() { open(new File(paths.game(), "bench")); } }));
        bottom.add(button("Папка игры", new Runnable() { public void run() { open(paths.game()); } }));
        root.add(bottom, BorderLayout.SOUTH);

        java.awt.event.ActionListener upd = new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent e) { refresh(); }
        };
        j25.addActionListener(upd);
        j8.addActionListener(upd);
        nick.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { refresh(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { refresh(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { refresh(); }
        });
        play.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent e) { play(); }
        });
        prog.onChange = new Runnable() {
            public void run() {
                SwingUtilities.invokeLater(new Runnable() { public void run() { showProgress(); } });
            }
        };
        frame.setContentPane(root);
        frame.pack();
        frame.setMinimumSize(new Dimension(480, frame.getHeight()));
        frame.setLocationRelativeTo(null);
        refresh();
        frame.setVisible(true);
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
        f.add(new JLabel(label), g);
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

    void refresh() {
        boolean ok = validNick(nick.getText().trim());
        boolean j = j25.isSelected();
        zgc.setEnabled(!busy && j);
        g1.setEnabled(!busy && j);
        jfr.setEnabled(!busy && j);
        for (JComponent c : new JComponent[] {nick, server, ram, j25, j8, vrd}) c.setEnabled(!busy);
        play.setEnabled(!busy && ok);
        play.setText(busy ? "Подготовка…" : "ИГРАТЬ");
        hint.setText(ok ? " " : "Ник: 3–16 символов, латиница, цифры, _");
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
        cfg.vrd = VRD[vrd.getSelectedIndex()];
        saveConfig(cfg);
        busy = true;
        refresh();
        new Thread(new Runnable() {
            public void run() {
                Install.Paths paths = new Install.Paths();
                try {
                    Install.Installed in = Install.install(prog, paths, cfg.java);
                    List<String> cmd = Install.command(paths, in, opts(cfg, cfg.nick));
                    File logf = new File(paths.root, "last-game.log");
                    paths.game().mkdirs();
                    new ProcessBuilder(cmd).directory(paths.game()).redirectErrorStream(true).redirectOutput(logf).start();
                    prog.status("Игра запущена — подключаемся к серверу");
                } catch (Exception e) {
                    prog.status("Ошибка: " + e.getMessage());
                }
                busy = false;
                SwingUtilities.invokeLater(new Runnable() { public void run() { refresh(); } });
            }
        }, "install").start();
    }
}
