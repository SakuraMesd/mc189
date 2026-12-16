package mc189.launcher;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.basic.BasicPasswordFieldUI;
import javax.swing.plaf.basic.BasicScrollBarUI;
import javax.swing.plaf.basic.BasicTextAreaUI;
import javax.swing.plaf.basic.BasicTextFieldUI;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static mc189.launcher.Look.*;

/**
 * Окно jar-лаунчера — повтор основного лаунчера Cadance (launcher-tauri/ui: index.html, style.css, app.js) на Swing:
 * окно 1180×664 без системной рамки (своя шапка с кнопками «свернуть»/«закрыть», перетаскивание за шапку), экран входа
 * и регистрации, слева навигация (Главная / Профиль / Настройки), в центре страницы, справа список серверов.
 * Раскладка — абсолютными координатами, снятыми с вёрстки Cadance (getBoundingClientRect в Chrome при окне 1180×664).
 */
final class Ui extends JComponent {
    static final int W = 1180, H = 664;

    enum Screen { AUTH, REGISTER, MAIN }

    final Main m;
    final boolean shot;
    final File game; // папка игры (скин, плащ); null — режим снимка
    Screen screen = Screen.MAIN;
    String page = "home";

    // поля ввода (настоящие Swing-поля, оформлены как input в Cadance)
    final TF aNick = new TF(), rNick = new TF();
    /** старый пароль — в смене пароля (та же форма, что регистрация) */
    final PF rOld = new PF();
    final PF aPass = new PF(), rPass = new PF(), rRepeat = new PF();
    final JTextArea log = new JTextArea();
    final JScrollPane logPane = new JScrollPane(log);

    // 3D-персонаж (HeroView): на главной — в рамке сцены (обрезается её краем), «Играть» и строка состояния — слоем поверх
    final HeroView homeHero = new HeroView(true), profHero = new HeroView(false);
    final JComponent homeBox = new JComponent() {
        public boolean contains(int x, int y) { return false; }
    };
    final JComponent overlay = new JComponent() {
        public boolean contains(int x, int y) { return false; }

        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            hints(g);
            g.translate(-getX(), -getY());
            paintHomeOverlay(g);
            g.dispose();
        }
    };
    final long t0 = System.nanoTime();
    double shotT = -1;
    long lastTick = System.nanoTime();

    // состояние экрана
    String aMsg = "", rMsg = "", profMsg = "", notice = "";
    /** форма регистрации сейчас — смена пароля (из профиля) */
    boolean changing;
    /** ждём ответа базы аккаунтов */
    boolean asking;
    boolean profOk;
    /** настройки: страница «Дополнительно» */
    boolean advanced;
    /** режимы справа и выбранный (Modes) */
    volatile java.util.List<Modes.Mode> modes = Modes.builtin();
    String skinName, capeName;
    boolean slim;
    int ram;
    /** что подобрала автонастройка (OneWindow.autoLevel) */
    String autoLevel;

    Ui(Main m, boolean shot) {
        this.m = m;
        this.shot = shot;
        this.game = shot ? null : new Install.Paths().game();
        setLayout(null);
        setOpaque(true);
        setFocusable(false);
        setPreferredSize(new Dimension(W, H));
        setSize(W, H);
        ram = Math.max(1024, Math.min(8192, m.cfg.ram_mb));

        for (JTextField f : new JTextField[] {aNick, aPass, rNick, rOld, rPass, rRepeat}) add(f);
        aNick.setBounds(426, 312, 328, 42);
        aPass.setBounds(426, 390, 328, 42);
        ((javax.swing.text.AbstractDocument) aNick.getDocument()).setDocumentFilter(new MaxLen(16));
        ((javax.swing.text.AbstractDocument) rNick.getDocument()).setDocumentFilter(new MaxLen(16));
        for (JTextField f : new JTextField[] {rNick, rOld, rPass, rRepeat}) f.setBorder(new EmptyBorder(7, 14, 7, 14));
        ActionListener login = new ActionListener() { public void actionPerformed(ActionEvent e) { doLogin(); } };
        aNick.addActionListener(login);
        aPass.addActionListener(login);
        aNick.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { nickTyped(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { nickTyped(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) {}
        });
        ActionListener reg = new ActionListener() { public void actionPerformed(ActionEvent e) { doRegister(); } };
        for (JTextField f : new JTextField[] {rNick, rOld, rPass, rRepeat}) {
            f.addActionListener(reg);
            f.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                public void insertUpdate(javax.swing.event.DocumentEvent e) { regInput(); }
                public void removeUpdate(javax.swing.event.DocumentEvent e) { regInput(); }
                public void changedUpdate(javax.swing.event.DocumentEvent e) {}
            });
        }

        // журнал (pre#log в настройках)
        log.setUI(new BasicTextAreaUI());
        log.setEditable(false);
        log.setLineWrap(true);
        log.setWrapStyleWord(false);
        log.setOpaque(false);
        log.setFont(f(12));
        log.setForeground(MUTED);
        log.setSelectionColor(SEL);
        log.setSelectedTextColor(Color.WHITE);
        log.setBorder(null);
        logPane.setOpaque(false);
        logPane.getViewport().setOpaque(false);
        logPane.setBorder(null);
        logPane.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        logPane.getVerticalScrollBar().setUI(new ThinBar());
        logPane.getVerticalScrollBar().setPreferredSize(new Dimension(8, 8));
        logPane.getVerticalScrollBar().setOpaque(false);
        logPane.getVerticalScrollBar().setUnitIncrement(13);
        add(logPane);

        buildItems();
        MouseAdapter ma = new Mouse();
        addMouseListener(ma);
        addMouseMotionListener(ma);
        add(overlay);
        overlay.setBounds(111, 61, 744, 590);
        add(homeBox);
        homeBox.setLayout(null);
        homeBox.setBounds(111, 61, 744, 590);
        homeBox.add(homeHero);
        // HeroView(home) — это видимая часть холста hero3d.js: верх холста на 5% высоты сцены, низ обрезан краем сцены
        homeHero.setBounds(0, HERO_Y - 61, 744, 651 - HERO_Y);
        add(profHero);
        profHero.setBounds(181, 182, 208, 377);
        if (!shot) new Timer(16, new ActionListener() { public void actionPerformed(ActionEvent e) { tick(); } }).start();
        reloadSkin();
        refresh();
    }

    // ---------------------------------------------------------------- состояние

    boolean logged() {
        return m.logged();
    }

    /** Игра закрыта: персонаж снова живой. */
    void heroResume() {
        homeHero.resume();
        profHero.resume();
    }

    /** Экран входа (app.js showAuth). */
    void showAuth() {
        screen = Screen.AUTH;
        aNick.setText(m.cfg.nick);
        aPass.setText("");
        aMsg = "";
        refresh();
        if (!shot)
            SwingUtilities.invokeLater(new Runnable() {
                public void run() { (m.cfg.nick.isEmpty() ? aNick : aPass).requestFocusInWindow(); }
            });
    }

    void showRegistration(boolean on) {
        if (asking) return;
        boolean back = !on && changing;
        changing = false;
        form(on, back);
    }

    /** Профиль → «Сменить пароль»: та же форма, вместо ника — старый пароль. */
    void showChange() {
        changing = true;
        form(true, false);
    }

    private void form(boolean on, boolean toProfile) {
        screen = on ? Screen.REGISTER : toProfile ? Screen.MAIN : Screen.AUTH;
        for (JTextField f : new JTextField[] {rNick, rOld, rPass, rRepeat}) f.setText("");
        if (on && !changing) rNick.setText(aNick.getText().trim()); // уже набрал ник на экране входа
        rMsg = "";
        refresh();
        if (!shot && !toProfile) (on ? changing ? rOld : rNick.getText().isEmpty() ? rNick : rPass : aNick).requestFocusInWindow();
    }

    /** Ник на экране входа меняется: пароль этого ника запомнен — сказать об этом. */
    void nickTyped() {
        aPass.hint = m.remembered(aNick.getText().trim()) ? "Пароль запомнен" : "";
        if (!asking) aMsg = "";
        if (screen == Screen.AUTH) refresh();
    }

    void forget() {
        m.forget(aNick.getText().trim());
        nickTyped();
        aPass.requestFocusInWindow();
    }

    interface Ask {
        /** не в потоке окна; null — получилось, иначе что сказать */
        String run();
    }

    /** Спросить базу, не подвешивая окно; done — снова в окне. */
    void ask(final Ask q, final Runnable done) {
        if (asking) return;
        asking = true;
        final boolean reg = screen == Screen.REGISTER;
        refresh();
        Thread t = new Thread("аккаунт") {
            @Override
            public void run() {
                String r;
                try {
                    r = q.run();
                } catch (Throwable e) {
                    r = "Ошибка: " + e;
                }
                final String err = r;
                SwingUtilities.invokeLater(new Runnable() {
                    public void run() {
                        asking = false;
                        if (err == null) {
                            done.run();
                            return;
                        }
                        if (reg) rMsg = err;
                        else {
                            nickTyped(); // запомненный пароль мог оказаться старым
                            aMsg = err;
                        }
                        refresh();
                    }
                });
            }
        };
        t.setDaemon(true);
        t.start();
    }

    void page(String p) {
        page = p;
        advanced = false;
        refresh();
    }

    void doLogin() {
        if (asking) return;
        final char[] pw = aPass.getPassword();
        final String nick = aNick.getText().trim();
        aMsg = "";
        ask(new Ask() {
            public String run() {
                try {
                    return m.login(nick, pw);
                } finally {
                    java.util.Arrays.fill(pw, '\0');
                }
            }
        }, new Runnable() { public void run() { entered(); } });
    }

    void entered() {
        aPass.setText("");
        for (JTextField f : new JTextField[] {rNick, rOld, rPass, rRepeat}) f.setText("");
        profMsg = "";
        reloadSkin();
        page = "home";
        screen = Screen.MAIN;
        refresh();
    }

    void doLogout() {
        String err = m.logout();
        if (err != null) {
            profOk = false;
            profMsg = err;
            refresh();
            return;
        }
        showAuth();
    }

    /** Форма регистрации и смены пароля. */
    void doRegister() {
        if (asking) return;
        final String nick = rNick.getText().trim();
        final char[] was = rOld.getPassword(), pw = rPass.getPassword();
        if ((changing ? was.length == 0 : nick.isEmpty()) || pw.length == 0 || rRepeat.getPassword().length == 0) rMsg = "Заполни все поля.";
        else if (!java.util.Arrays.equals(pw, rRepeat.getPassword())) {
            rMsg = "Пароли не совпадают.";
            rRepeat.requestFocusInWindow();
        } else {
            rMsg = "";
            final boolean ch = changing;
            ask(new Ask() {
                public String run() {
                    return ch ? m.change(was, pw) : m.register(nick, pw);
                }
            }, new Runnable() {
                public void run() {
                    if (!ch) {
                        entered();
                        return;
                    }
                    showRegistration(false);
                    profOk = true;
                    profMsg = "Пароль изменён.";
                    refresh();
                }
            });
            return;
        }
        refresh();
    }

    void regInput() {
        if (!rMsg.isEmpty()) {
            rMsg = "";
            refresh();
        }
    }

    void reloadSkin() {
        BufferedImage s = game == null ? null : Skin.image(game, false), c = game == null ? null : Skin.image(game, true);
        skinName = s == null ? null : s.getWidth() + "×" + s.getHeight();
        capeName = c == null ? null : c.getWidth() + "×" + c.getHeight();
        slim = game != null && Skin.slim(game);
        for (HeroView h : new HeroView[] {homeHero, profHero}) {
            h.setSkin(s, slim);
            h.setCape(c);
        }
    }

    void pickSkin(boolean cape) {
        Frame owner = (Frame) SwingUtilities.getWindowAncestor(this);
        FileDialog fd = new FileDialog(owner, cape ? "Плащ (PNG 64×32)" : "Скин (PNG 64×64)", FileDialog.LOAD);
        fd.setFilenameFilter(new java.io.FilenameFilter() {
            public boolean accept(File d, String n) { return n.toLowerCase().endsWith(".png"); }
        });
        fd.setVisible(true);
        if (fd.getFile() == null) return;
        try {
            Skin.set(game, new File(fd.getDirectory(), fd.getFile()), cape);
            profOk = true;
            profMsg = "Готово — увидишь в игре после входа на сервер";
        } catch (Exception ex) {
            profOk = false;
            profMsg = String.valueOf(ex.getMessage());
        }
        reloadSkin();
        refresh();
    }

    void clearSkin(boolean cape) {
        Skin.clear(game, cape);
        reloadSkin();
        refresh();
    }

    void setRam(int v) {
        v = Math.max(1024, Math.min(8192, v));
        if (v == ram) return;
        ram = v;
        m.cfg.ram_mb = v;
        Main.saveConfig(m.cfg);
        refresh();
    }

    void setJava(int j) {
        if (m.cfg.java != null && m.cfg.java == j) return;
        m.cfg.java = j;
        Main.saveConfig(m.cfg);
        refresh();
    }

    void setGc(String gc) {
        if (gc.equals(m.cfg.gc)) return;
        m.cfg.gc = gc;
        Main.saveConfig(m.cfg);
        refresh();
    }

    /** Включили заново — подбор с чистого листа: забыть и ступень, и «выбрано игроком». */
    void setAuto(boolean on) {
        m.cfg.auto = on;
        Main.saveConfig(m.cfg);
        if (on && !shot) OneWindow.autoReset(new Install.Paths());
        refresh();
    }

    boolean java8() {
        return m.cfg.java != null && m.cfg.java == 8;
    }

    /** Сообщение самообновления: показывается в строке состояния, пока там пусто. */
    void notice(String s) {
        notice = s == null ? "" : s;
        refresh();
    }

    String statusText() {
        String s = m.prog.status;
        return s == null || s.isEmpty() ? notice : s;
    }

    /** Новый ход установки (Install.Progress) — строка состояния и журнал. */
    void progress() {
        StringBuilder s = new StringBuilder();
        synchronized (m.prog.log) {
            List<String> l = m.prog.log;
            for (int i = Math.max(0, l.size() - 40); i < l.size(); i++) s.append(i > Math.max(0, l.size() - 40) ? "\n" : "").append(l.get(i));
        }
        if (!s.toString().equals(log.getText())) {
            log.setText(s.toString());
            log.setCaretPosition(log.getDocument().getLength());
        }
        refresh();
    }

    // ---------------------------------------------------------------- кнопки и прочее, на что можно нажать

    final class Item {
        final String id;
        double x, y, w, h;
        boolean vis, enabled = true, hover, down;
        float a, b; // анимации (наведение, нажатие)
        Runnable click;
        Cursor cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR);

        Item(String id) {
            this.id = id;
        }

        void set(double x, double y, double w, double h, boolean vis) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.vis = vis;
        }

        boolean in(double px, double py) {
            return vis && px >= x && py >= y && px < x + w && py < y + h;
        }
    }

    final List<Item> items = new ArrayList<Item>();
    final Map<String, Item> byId = new HashMap<String, Item>();
    Item hovered, pressed;

    Item item(String id, Runnable click) {
        Item it = new Item(id);
        it.click = click;
        items.add(it);
        byId.put(id, it);
        return it;
    }

    Item it(String id) {
        return byId.get(id);
    }

    void buildItems() {
        item("w_min", new Runnable() { public void run() { Frame f = (Frame) SwingUtilities.getWindowAncestor(Ui.this); if (f != null) f.setExtendedState(f.getExtendedState() | Frame.ICONIFIED); } }).cursor = Cursor.getDefaultCursor();
        item("w_close", new Runnable() { public void run() { System.exit(0); } }).cursor = Cursor.getDefaultCursor();
        for (final String p : new String[] {"home", "profile", "settings"}) item("nav_" + p, new Runnable() { public void run() { page(p); } });
        item("play", new Runnable() { public void run() { play(); } });
        for (int i = 0; i < Modes.MAX; i++) {
            final int n = i;
            item("srv" + i, new Runnable() {
                public void run() {
                    if (n >= modes.size()) return;
                    m.cfg.mode = modes.get(n).id;
                    Main.saveConfig(m.cfg);
                    page("home");
                }
            });
        }
        item("t_fix", new Runnable() {
            public void run() {
                Trouble t = m.trouble;
                if (t == null) return;
                m.trouble = null;
                if (t.action.equals("settings")) page("settings");
                else m.repair();
            }
        });
        item("t_report", new Runnable() { public void run() { m.report(); } });
        item("t_close", new Runnable() { public void run() { m.trouble = null; refresh(); } });
        item("adv", new Runnable() { public void run() { advanced = !advanced; refresh(); } });
        item("repair", new Runnable() { public void run() { page("home"); m.repair(); } });
        item("logout", new Runnable() { public void run() { doLogout(); } });
        item("skin_pick", new Runnable() { public void run() { pickSkin(false); } });
        item("skin_clear", new Runnable() { public void run() { clearSkin(false); } });
        item("cape_pick", new Runnable() { public void run() { pickSkin(true); } });
        item("cape_clear", new Runnable() { public void run() { clearSkin(true); } });
        item("slim", new Runnable() { public void run() { slim = !slim; Skin.setSlim(game, slim); reloadSkin(); refresh(); } });
        item("ram", null);
        item("java25", new Runnable() { public void run() { setJava(25); } });
        item("java8", new Runnable() { public void run() { setJava(8); } });
        item("zgc", new Runnable() { public void run() { setGc("zgc"); } });
        item("g1", new Runnable() { public void run() { setGc("g1"); } });
        item("auto", new Runnable() { public void run() { setAuto(!m.cfg.auto); } });
        item("folder", new Runnable() { public void run() { if (game != null) Main.open(game); } });
        item("a_forget", new Runnable() { public void run() { forget(); } });
        item("passwd", new Runnable() { public void run() { showChange(); } });
        item("a_go", new Runnable() { public void run() { doLogin(); } });
        item("a_register", new Runnable() { public void run() { showRegistration(true); } });
        item("r_go", new Runnable() { public void run() { doRegister(); } });
        item("r_back", new Runnable() { public void run() { showRegistration(false); } });
    }

    void play() {
        if (m.busy) return;
        if (!logged()) {
            showAuth();
            return;
        }
        m.play();
    }

    // ---------------------------------------------------------------- раскладка

    static final int HERO_X = 195, HERO_Y = 90, HERO_W = 575, HERO_H = 767;
    static final double AUTH_BASE = 462.2, REG_BASE = 444.2;

    double authY() {
        return 75 + (568 - authH()) / 2;
    }

    double authH() {
        return AUTH_BASE + (aMsg.isEmpty() ? 0 : msgH(aMsg, 328) + 14);
    }

    double regY() {
        return 75 + (568 - regH()) / 2;
    }

    double regH() {
        return REG_BASE + (rMsg.isEmpty() ? 0 : msgH(rMsg, 356) + 10);
    }

    static double msgH(String s, double w) {
        return Math.max(16, wrap(f(13), s, w).size() * 13 * 1.0898);
    }

    /** Профиль: у карточки «Внешний вид» строка «Тонкие руки» появляется, только когда выбран свой скин. */
    double appearH() {
        return 168 + (skinName != null ? 30 : 0);
    }

    /** Пересчитать, что где видно, после любого изменения состояния. */
    void refresh() {
        boolean main = screen == Screen.MAIN, auth = screen == Screen.AUTH, reg = screen == Screen.REGISTER;
        boolean busy = m.busy;
        it("w_min").set(1081, 15, 40, 34, true);
        it("w_close").set(1127, 15, 40, 34, true);
        String[] pages = {"home", "profile", "settings"};
        for (int i = 0; i < 3; i++) it("nav_" + pages[i]).set(13, 73 + 110 * i, 90, 96, main);
        Item play = it("play");
        play.set(283, 539.4, 400, 85.6, main && page.equals("home"));
        play.enabled = !busy;
        Trouble t = m.trouble;
        boolean tr = t != null && main && page.equals("home"), fix = tr && !t.action.equals("-");
        it("t_fix").set(227, 478, 250, 38, fix);
        it("t_report").set(fix ? 489 : 358, 478, 250, 38, tr);
        it("t_close").set(735, 366, 24, 24, tr);
        for (int i = 0; i < Modes.MAX; i++) it("srv" + i).set(873, 126 + 172 * i, 286, 160, main && i < modes.size());

        boolean prof = main && page.equals("profile");
        it("logout").set(421, 252, 174.7, 29, prof);
        it("passwd").set(604, 252, 148, 29, prof);
        double p1 = 354, p2 = 413 + (skinName != null ? 30 : 0);
        layoutActions("skin", p1, skinName != null, prof);
        layoutActions("cape", p2, capeName != null, prof);
        it("slim").set(421, 413, 348, 30, prof && skinName != null);
        for (String id : new String[] {"logout", "skin_pick", "skin_clear", "cape_pick", "cape_clear", "slim"}) it(id).enabled = !busy || id.equals("logout");

        boolean set = main && page.equals("settings");
        if (set && !shot) autoLevel = OneWindow.autoLevel(new Install.Paths());
        boolean j8 = java8(), plain = set && !advanced, adv = set && advanced;
        it("ram").set(197, 216, 572, 24, plain);
        it("ram").cursor = busy ? Cursor.getDefaultCursor() : Cursor.getPredefinedCursor(Cursor.HAND_CURSOR);
        it("auto").set(181, 284, 604, 54, plain && !j8);
        double by = j8 ? 284 : 350;
        it("folder").set(181, by, 296, 46, plain);
        it("repair").set(489, by, 296, 46, plain);
        it("adv").set(181, adv ? 352 : by + 60, width(f(15), adv ? "Назад" : "Дополнительно"), 20, set);
        double jw = j8 ? 572 : 264;
        it("java25").set(197, 216, jw, 49, adv);
        it("java8").set(197, 273, jw, 49, adv);
        it("zgc").set(505, 216, 264, 49, adv && !j8);
        it("g1").set(505, 273, 264, 49, adv && !j8);
        for (String id : new String[] {"ram", "java25", "java8", "zgc", "g1", "auto", "repair"}) it(id).enabled = !busy;

        double ay = authY(), ad = aMsg.isEmpty() ? 0 : msgH(aMsg, 328) + 14;
        it("a_go").set(440, ay + 318 + ad, 300, 64.2, auth);
        it("a_forget").set(754 - width(f(14), "Забыть"), ay + 239, width(f(14), "Забыть"), 18, auth && !aPass.hint.isEmpty() && !asking);
        it("a_register").set(563.7, ay + 414.2 + ad, 183.3, 19, auth);
        double ry = regY(), rd = rMsg.isEmpty() ? 0 : msgH(rMsg, 356) + 10;
        it("r_go").set(440, ry + 309 + rd, 300, 64.2, reg);
        it("r_back").set(changing ? 564 : 647.7, ry + 396.2 + rd, 52.7, 19, reg);
        for (String id : new String[] {"a_go", "r_go", "a_register", "r_back"}) it(id).enabled = !asking;

        // поля ввода
        aNick.setVisible(auth);
        aPass.setVisible(auth);
        aNick.setBounds(426, (int) Math.round(ay + 184), 328, 42);
        aPass.setBounds(426, (int) Math.round(ay + 262), 328, 42);
        rNick.setVisible(reg && !changing);
        rOld.setVisible(reg && changing);
        JTextField[] rf = {changing ? rOld : rNick, rPass, rRepeat};
        for (int i = 0; i < 3; i++) {
            rf[i].setVisible(reg);
            rf[i].setBounds(412, (int) Math.round(ry + 123 + 69 * i), 356, 38);
        }
        for (JTextField f : new JTextField[] {aNick, aPass, rNick, rOld, rPass, rRepeat}) f.setEnabled(!asking);
        boolean home = main && page.equals("home");
        homeBox.setVisible(home);
        overlay.setVisible(home);
        profHero.setVisible(prof);
        boolean showLog = adv && !log.getText().isEmpty();
        logPane.setVisible(showLog);
        if (showLog) {
            logPane.setBounds(181, 388, 604, 206);
        }
        if (hovered != null && !hovered.vis) hovered = null;
        updateCursor();
        repaint();
    }

    void layoutActions(String id, double top, boolean own, boolean vis) {
        double pickW = 90.7, clearW = 72;
        double y = top + 15.5;
        if (own) {
            it(id + "_clear").set(769 - clearW, y, clearW, 29, vis);
            it(id + "_pick").set(769 - clearW - 6 - pickW, y, pickW, 29, vis);
        } else {
            it(id + "_clear").set(0, 0, 0, 0, false);
            it(id + "_pick").set(769 - pickW, y, pickW, 29, vis);
        }
    }

    // ---------------------------------------------------------------- мышь, анимации

    Point dragFrom;

    final class Mouse extends MouseAdapter {
        public void mouseMoved(MouseEvent e) {
            hover(e.getX(), e.getY());
        }

        public void mouseExited(MouseEvent e) {
            if (pressed == null) hover(-1, -1);
        }

        public void mousePressed(MouseEvent e) {
            if (!SwingUtilities.isLeftMouseButton(e)) return;
            hover(e.getX(), e.getY());
            KeyboardFocusManager.getCurrentKeyboardFocusManager().clearGlobalFocusOwner();
            if (hovered != null && hovered.enabled) {
                pressed = hovered;
                pressed.down = true;
                if (pressed.id.equals("ram")) ramAt(e.getX());
                repaint();
            } else if (e.getY() < 59 && hovered == null) {
                Window w = SwingUtilities.getWindowAncestor(Ui.this);
                if (w != null) dragFrom = new Point(e.getXOnScreen() - w.getX(), e.getYOnScreen() - w.getY());
            }
        }

        public void mouseDragged(MouseEvent e) {
            if (dragFrom != null) {
                Window w = SwingUtilities.getWindowAncestor(Ui.this);
                if (w != null) w.setLocation(e.getXOnScreen() - dragFrom.x, e.getYOnScreen() - dragFrom.y);
                return;
            }
            if (pressed != null && pressed.id.equals("ram")) ramAt(e.getX());
            else hover(e.getX(), e.getY());
        }

        public void mouseReleased(MouseEvent e) {
            dragFrom = null;
            Item p = pressed;
            pressed = null;
            if (p != null) {
                p.down = false;
                if (p.in(e.getX(), e.getY()) && p.enabled && p.click != null) p.click.run();
            }
            hover(e.getX(), e.getY());
            repaint();
        }
    }

    void ramAt(int x) {
        double p = (x - 197 - 8) / (572.0 - 16);
        p = Math.max(0, Math.min(1, p));
        setRam(1024 + (int) Math.round(p * 14) * 512);
    }

    void hover(double x, double y) {
        Item h = null;
        for (int i = items.size() - 1; i >= 0; i--)
            if (items.get(i).in(x, y)) {
                h = items.get(i);
                break;
            }
        if (h != hovered) {
            if (hovered != null) hovered.hover = false;
            hovered = h;
            if (h != null) h.hover = true;
            updateCursor();
            repaint();
        }
    }

    void updateCursor() {
        setCursor(hovered != null && hovered.enabled ? hovered.cursor : Cursor.getDefaultCursor());
    }

    double now() {
        return shotT >= 0 ? shotT : (System.nanoTime() - t0) / 1e9;
    }

    /** Кадр: плавные переходы (как transition в style.css) и анимация 3D-модели. */
    void tick() {
        long n = System.nanoTime();
        double dt = Math.min(0.1, (n - lastTick) / 1e9);
        lastTick = n;
        boolean anim = false;
        for (Item it : items) {
            float ta, tb, dur;
            if (it.id.startsWith("nav_")) {
                ta = it.id.equals("nav_" + page) ? 1f : it.hover ? 0.42f : 0f;
                tb = 0;
                dur = 0.15f;
            } else if (it.id.equals("play") || it.id.equals("a_go") || it.id.equals("r_go")) {
                boolean on = it.enabled;
                ta = !on ? 0 : it.down ? 0.375f : it.hover ? 1f : 0f;
                tb = on && it.hover ? 1 : 0;
                dur = it.down ? 0.08f : 0.22f;
            } else if (it.id.startsWith("srv")) {
                ta = it.hover ? 1 : 0;
                tb = 0;
                dur = 0.15f;
            } else continue;
            float na = approach(it.a, ta, (float) (dt / dur)), nb = approach(it.b, tb, (float) (dt / (it.id.equals("play") || it.id.endsWith("_go") ? 0.22 : dur)));
            if (na != it.a || nb != it.b) {
                anim = true;
                it.a = na;
                it.b = nb;
            }
        }
        Window w = SwingUtilities.getWindowAncestor(this);
        boolean shown = w != null && w.isShowing() && (!(w instanceof Frame) || (((Frame) w).getExtendedState() & Frame.ICONIFIED) == 0);
        if (!shown) return;
        if (anim) repaint();
    }

    static float approach(float v, float t, float step) {
        if (v < t) return Math.min(t, v + step);
        if (v > t) return Math.max(t, v - step);
        return v;
    }

    // ---------------------------------------------------------------- рисование

    @Override
    public void paint(Graphics g0) {
        super.paint(g0);
        // рамка окна поверх всего (#app::after): кольцо между внешним и внутренним ступенчатым контуром
        Graphics2D g = (Graphics2D) g0.create();
        Area ring = new Area(step(0, 0, W, H, 6));
        ring.subtract(new Area(step(5, 5, W - 10, H - 10, 6)));
        g.setPaint(linear(145, 0, 0, W, H, new float[] {0f, .56f, 1f}, new Color[] {hex(0x427de0), hex(0x263f92), hex(0x4f87e4)}));
        g.fill(ring);
        g.dispose();
    }

    @Override
    protected void paintComponent(Graphics g0) {
        Graphics2D g = (Graphics2D) g0.create();
        hints(g);
        g.setColor(NAVY);
        g.fillRect(0, 0, W, H);
        // фон на всё окно (.bg), со ступенчатыми углами
        Shape clip = g.getClip();
        g.clip(step(5, 5, W - 10, H - 10, 6));
        cover(g, bg, 5, 5, W - 10, H - 10, .5, .5);
        g.setClip(clip);
        paintTop(g);
        if (screen == Screen.MAIN) {
            paintNav(g);
            paintStage(g);
            g.setColor(VEIL);
            g.fill(new Rectangle2D.Double(109, 653, 748, 6));
            paintServers(g);
        } else {
            paintAuthBg(g);
            if (screen == Screen.AUTH) paintAuth(g);
            else paintRegister(g);
        }
        g.dispose();
    }

    void paintTop(Graphics2D g) {
        g.setColor(VEIL);
        g.fillRect(5, 5, 1170, 54);
        image(g, logo, 25, 6, 52, 52);
        text(g, "Cadance", b(30), EDGE_DIM, 89, 18.5);
        text(g, "Cadance", b(30), Color.WHITE, 87, 16.5);
        for (String id : new String[] {"w_min", "w_close"}) {
            Item it = it(id);
            if (it.hover) {
                g.setColor(id.equals("w_close") ? hex(0xd63a48) : hex(0x1a3896));
                g.fill(new Rectangle2D.Double(it.x, it.y, it.w, it.h));
            }
            image(g, id.equals("w_close") ? wClose : wMin, it.x + 12, it.y + 9, 16, 16);
        }
    }

    void paintNav(Graphics2D g) {
        g.setColor(VEIL);
        g.fillRect(5, 59, 104, 600);
        String[] ids = {"home", "profile", "settings"}, names = {"Главная", "Профиль", "Настройки"};
        BufferedImage[] ics = {icHome, icProfile, icSettings};
        for (int i = 0; i < 3; i++) {
            Item it = it("nav_" + ids[i]);
            float a = shot ? (page.equals(ids[i]) ? 1 : 0) : it.a;
            if (a > 0) {
                Composite c = g.getComposite();
                g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, Math.min(1, a)));
                image(g, navOn, it.x, it.y - 2, it.w, it.h);
                g.setComposite(c);
            }
            image(g, ics[i], 36, it.y + 12, 44, 44);
            boolean on = page.equals(ids[i]) || it.hover;
            center(g, names[i], f(15), on ? Color.WHITE : hex(0xc4d2f0), 13, 90, it.y + 64);
        }
    }

    void paintStage(Graphics2D g) {
        g.setColor(hex(0x366bcb));
        g.fillRect(109, 59, 748, 2);
        g.fillRect(109, 651, 748, 2);
        g.fillRect(109, 61, 2, 590);
        g.fillRect(855, 61, 2, 590);
        Shape clip = g.getClip();
        g.clipRect(111, 61, 744, 590);
        if (page.equals("home")) paintHome(g);
        else {
            g.setColor(new Color(0, 0, 0, 107)); // rgba(0,0,0,.42)
            g.fillRect(111, 61, 744, 590);
            nine(g, panel, 52, 26, 147, 89, 672, 534);
            if (page.equals("profile")) paintProfile(g);
            else paintSettings(g);
        }
        g.setClip(clip);
    }

    // ---- главная ----

    void paintHome(Graphics2D g) {
        // модель — компонент homeHero, кнопка и строка состояния — overlay (поверх модели)
    }

    void paintHomeOverlay(Graphics2D g) {
        String st = statusText();
        Trouble t = m.trouble;
        if (t != null) {
            box(g, 203, 358, 560, 172, 4, 3, hex(0xb07a3a), rgba(0x060e32, .96));
            center(g, t.title, b(19), WARN, 203, 560, 376);
            double y = 406;
            for (String l : wrap(f(14), t.text, 500)) {
                center(g, l, f(14), TEXT, 203, 560, y);
                y += 20;
            }
            for (String id : new String[] {"t_fix", "t_report"}) {
                Item i = it(id);
                if (!i.vis) continue;
                box(g, i.x, i.y, i.w, i.h, 4, 2, i.hover ? ACCENT : hex(0x4575cc), i.hover ? hex(0x1d4089) : hex(0x152b66));
                center(g, id.equals("t_report") ? "Собрать отчёт" : t.action.equals("settings") ? "Открыть настройки" : "Проверить файлы", f(15), Color.WHITE, i.x, i.w, i.y + 10);
            }
            Item c = it("t_close");
            g.setColor(c.hover ? Color.WHITE : hex(0x96ace2));
            for (int k = 0; k < 6; k++) {
                g.fill(new Rectangle2D.Double(c.x + 6 + k * 2, c.y + 6 + k * 2, 2, 2));
                g.fill(new Rectangle2D.Double(c.x + 16 - k * 2, c.y + 6 + k * 2, 2, 2));
            }
        } else if (!st.isEmpty()) {
            boolean warn = st.startsWith("Ошибка");
            box(g, 203, 491, 560, 36, 4, 3, EDGE_DIM, rgba(0x060e32, .92));
            Install.Progress p = m.prog;
            double frac = m.busy && p.total > 0 ? Math.min(1, (double) p.done / p.total) : 0;
            if (frac > 0) {
                g.setColor(SEL);
                g.fill(new Rectangle2D.Double(208, 496, Math.max(0, frac * 560 - 10), 26));
            }
            String sh = ellipsis(f(15), st, 536);
            center(g, sh, f(15), warn ? WARN : TEXT, 203, 560, 509 - 7.5);
        }
        paintPlayButton(g, it("play"), m.busy, true);
    }

    final Map<String, BufferedImage> playCache = new HashMap<String, BufferedImage>();

    /** Кнопка-картинка play.png: при наведении увеличивается (scale 1.08 / 1.06) и светлеет; надпись — пиксельными буквами. */
    void paintPlayButton(Graphics2D g0, Item it, boolean busy, boolean big) {
        Graphics2D g = (Graphics2D) g0.create();
        double grow = big ? 0.08 : 0.06;
        double sc = busy ? 1 : 1 + grow * it.a;
        double cx = it.x + it.w / 2, cy = it.y + it.h / 2;
        g.translate(cx, cy);
        g.scale(sc, sc);
        g.translate(-cx, -cy);
        double ds = scaleOf(g);
        int pw = (int) Math.round(it.w * ds), ph = (int) Math.round(it.h * ds);
        BufferedImage base = scaled(play, pw, ph);
        if (busy) base = cachedFilter("busy", base, 0.9, 0.45);
        drawDevice(g, base, it.x, it.y, ds);
        if (!busy && it.b > 0) {
            g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, Math.min(1, it.b)));
            drawDevice(g, cachedFilter("bright", base, 1.06, 1), it.x, it.y, ds);
            g.setComposite(AlphaComposite.SrcOver);
        }
        Color shadow = rgba(0x081442, .25);
        if (it.id.equals("play")) {
            if (busy) center(g, "Подготовка…", f(30), INK, it.x, it.w, it.y + (it.h - 2.16 - 30) / 2);
            else mcWord(g, "ИГРАТЬ", 5, INK, shadow, it.x + 97.5, it.y + 23.3);
        } else if (asking) center(g, "Проверяем…", f(22), INK, it.x, it.w, it.y + (it.h - 2.16 - 22) / 2);
        else if (it.id.equals("r_go") && changing) mcWord(g, "СОХРАНИТЬ", 3, INK, shadow, it.x + 57, it.y + 20.5);
        else if (it.id.equals("a_go")) mcWord(g, "ВОЙТИ", 4, INK, shadow, it.x + 82, it.y + 17.2);
        else mcWord(g, "ЗАРЕГИСТРИРОВАТЬСЯ", 2, INK, shadow, it.x + 25, it.y + 24.1);
        g.dispose();
    }

    BufferedImage cachedFilter(String kind, BufferedImage src, double br, double sat) {
        String k = kind + System.identityHashCode(src);
        BufferedImage c = playCache.get(k);
        if (c == null) {
            c = filter(src, br, sat);
            if (playCache.size() > 20) playCache.clear();
            playCache.put(k, c);
        }
        return c;
    }

    /** Картинка размером в пиксели экрана — рисуется без пересчёта (1:1 на HiDPI). */
    static void drawDevice(Graphics2D g, BufferedImage img, double x, double y, double s) {
        java.awt.geom.AffineTransform t = g.getTransform();
        g.translate(x, y);
        g.scale(1 / s, 1 / s);
        g.drawImage(img, 0, 0, null);
        g.setTransform(t);
    }

    // ---- профиль ----

    void paintProfile(Graphics2D g) {
        boolean busy = m.busy;
        text(g, "Профиль", b(30), Color.WHITE, 181, 120);
        // витрина: рамка-градиент, заливка — радиальный свет поверх вертикального градиента, подставка, модель
        box(g, 181, 170, 208, 423, 4, 3, linear(155, 181, 170, 208, 423, new float[] {0, .58f, 1}, new Color[] {hex(0x81c7ff), hex(0x2e50ba), hex(0x4276dc)}), new Color(0, 0, 0, 0));
        Shape clip = g.getClip();
        Shape inner = step(184, 173, 202, 417, 4);
        g.clip(inner);
        g.setPaint(linear(180, 184, 173, 202, 417, new float[] {0, 1}, new Color[] {hex(0x101f5c), hex(0x080f34)}));
        g.fill(inner);
        g.setPaint(radial(184, 173, 202, 417, .5, .34, new float[] {0, .66f}, new Color[] {hex(0x2555b2), rgba(0x2555b2, 0)}));
        g.fill(inner);
        g.setClip(clip);
        Path2D.Double ped = new Path2D.Double();
        double px = 197, py = 543, pw = 176, ph = 32;
        ped.moveTo(px + 18, py);
        ped.lineTo(px + pw - 18, py);
        ped.lineTo(px + pw, py + 20);
        ped.lineTo(px + pw, py + ph);
        ped.lineTo(px, py + ph);
        ped.lineTo(px, py + 20);
        ped.closePath();
        float e = 0.0001f;
        g.setPaint(new LinearGradientPaint(0, (float) py, 0, (float) (py + ph), new float[] {0, 2 / 32f, 2 / 32f + e, 24 / 32f, 24 / 32f + e, 1},
                new Color[] {hex(0x4a87e2), hex(0x4a87e2), hex(0x1a3984), hex(0x111e50), hex(0x284b9c), hex(0x284b9c)}));
        Object aa = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.fill(ped);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, aa);

        // аккаунт
        card(g, 405, 170, 380, 126);
        text(g, "Аккаунт", b(19), ACCENT, 421, 186);
        text(g, "Ник", f(16), MUTED, 421, 222);
        text(g, ellipsis(b(21), m.cfg.nick, 300), b(21), Color.WHITE, 463, 217);
        sm(g, it("logout"), "Выйти из аккаунта", hex(0x435b9c), hex(0x132352), hex(0x263a75));
        sm(g, it("passwd"), "Сменить пароль", hex(0x435b9c), hex(0x132352), hex(0x263a75));

        // внешний вид
        double ah = appearH();
        card(g, 405, 308, 380, ah);
        text(g, "Внешний вид", b(19), ACCENT, 421, 324);
        double p1 = 354, p2 = 413 + (skinName != null ? 30 : 0);
        pitem(g, p1, "Скин", skinName, "Стандартный", "skin");
        if (skinName != null) {
            Item sl = it("slim");
            checkbox(g, 425, 413 + 5, slim);
            text(g, "Тонкие руки", f(14), hex(0xc9d9fb), 449, 413 + 11.5 - 7);
        }
        pitem(g, p2, "Плащ", capeName, "Не выбран", "cape");
        if (!profMsg.isEmpty()) {
            double y = 308 + ah + 12;
            for (String line : wrap(f(13), profMsg, 372)) {
                text(g, line, f(13), profOk ? OK : WARN, 409, y);
                y += 13 * 1.0898;
            }
        }
    }

    void pitem(Graphics2D g, double top, String name, String own, String none, String id) {
        g.setColor(hex(0x2c4488));
        g.fill(new Rectangle2D.Double(421, top, 348, 1));
        text(g, name, f(16), TEXT, 421, top + 12);
        String v = own != null ? own : none;
        text(g, ellipsis(f(14), v, 249), f(14), own != null ? OK : MUTED, 421, top + 33);
        sm(g, it(id + "_pick"), "Выбрать…", EDGE_DIM, hex(0x142c78), hex(0x1e42aa));
        if (it(id + "_clear").vis) sm(g, it(id + "_clear"), "Убрать", EDGE_DIM, hex(0x142c78), hex(0x1e42aa));
    }

    void card(Graphics2D g, double x, double y, double w, double h) {
        box(g, x, y, w, h, 4, 2, hex(0x304fa6), hex(0x101f52));
    }

    /** Маленькая кнопка .sm (ступенька 2, рамка 2), текст 14 px. */
    void sm(Graphics2D g, Item it, String label, Color e, Color f, Color fh) {
        if (!it.vis) return;
        box(g, it.x, it.y, it.w, it.h, 2, 2, e, it.hover && it.enabled ? fh : f);
        text(g, label, f(14), TEXT, it.x + 8, it.y + 7);
    }

    /** Флажок как в Chrome (13×13, accent-color #3a80ff). */
    static void checkbox(Graphics2D g0, double x, double y, boolean on) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        RoundRectangle2D r = new RoundRectangle2D.Double(x + .5, y + .5, 12, 12, 4, 4);
        if (on) {
            g.setColor(EDGE);
            g.fill(r);
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            Path2D.Double p = new Path2D.Double();
            p.moveTo(x + 3.2, y + 6.8);
            p.lineTo(x + 5.6, y + 9.2);
            p.lineTo(x + 10, y + 4);
            g.draw(p);
        } else {
            g.setColor(Color.WHITE);
            g.fill(r);
            g.setColor(hex(0x767676));
            g.draw(r);
        }
        g.dispose();
    }

    /** Переключатель (radio) как в Chrome с accent-color. */
    static void radio(Graphics2D g0, double x, double y, boolean on) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        if (on) {
            g.setColor(EDGE);
            g.fill(new Ellipse2D.Double(x, y, 13, 13));
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(1.4f));
            g.draw(new Ellipse2D.Double(x + 2.2, y + 2.2, 8.6, 8.6));
        } else {
            g.setColor(Color.WHITE);
            g.fill(new Ellipse2D.Double(x, y, 13, 13));
            g.setColor(hex(0x767676));
            g.setStroke(new BasicStroke(1f));
            g.draw(new Ellipse2D.Double(x + .5, y + .5, 12, 12));
        }
        g.dispose();
    }

    // ---- настройки ----

    void paintSettings(Graphics2D g) {
        boolean busy = m.busy, j8 = java8();
        text(g, advanced ? "Дополнительно" : "Настройки", b(30), Color.WHITE, 181, 120);
        Item ad = it("adv");
        if (advanced) {
            double jw = j8 ? 604 : 296;
            card(g, 181, 170, jw, 167);
            text(g, "Java", b(19), ACCENT, 197, 186);
            choice(g, it("java25"), "Java 25", "Быстрее", !j8);
            choice(g, it("java8"), "Java 8", "Запасная, без режима 26.3", j8);
            if (!j8) {
                card(g, 489, 170, 296, 167);
                text(g, "Сборщик", b(19), ACCENT, 505, 186);
                boolean g1 = "g1".equals(m.cfg.gc);
                choice(g, it("zgc"), "ZGC", "Ровнее", !g1);
                choice(g, it("g1"), "G1", "Выше средний FPS", g1);
            }
            link(g, ad, "Назад", ad.x, ad.y, f(15));
            return;
        }
        card(g, 181, 170, 604, 102);
        text(g, "Память", b(19), ACCENT, 197, 186);
        String rv = ram + " МБ";
        text(g, rv, b(19), Color.WHITE, 769 - width(b(19), rv), 186);
        double p = (ram - 1024) / 7168.0;
        Color c1 = hex(0x72ccff), c2 = hex(0x253f80), th = hex(0xd3f3ff), ts = hex(0x68b7ef);
        if (busy) { // :disabled → filter: saturate(.5)
            c1 = sat(c1, .5); c2 = sat(c2, .5); th = sat(th, .5); ts = sat(ts, .5);
        }
        g.setColor(c2);
        g.fill(new Rectangle2D.Double(197, 224, 572, 8));
        g.setColor(c1);
        g.fill(new Rectangle2D.Double(197, 224, 572 * p, 8));
        double tx = Math.round(197 + p * (572 - 16));
        g.setColor(th);
        g.fill(new Rectangle2D.Double(tx, 220, 16, 16));
        g.setColor(ts);
        g.fill(new Rectangle2D.Double(tx, 233, 16, 3));
        text(g, "1 ГБ", f(13), MUTED, 197, 243);
        text(g, "8 ГБ", f(13), MUTED, 769 - width(f(13), "8 ГБ"), 243);

        Item au = it("auto");
        if (au.vis) {
            box(g, au.x, au.y, au.w, au.h, 4, 2, au.hover && au.enabled ? hex(0x547fd7) : hex(0x304fa6), hex(0x101f52));
            checkbox(g, 197, au.y + 20, m.cfg.auto);
            text(g, "Автонастройка качества", b(16), TEXT, 220, au.y + 9);
            String lv = shot ? "Обычное" : autoLevel;
            text(g, !m.cfg.auto ? "Выключена: качество задаёшь ты в настройках игры" : lv == null ? "Игра сама подберёт качество под этот компьютер" : "Подбирает качество под этот компьютер. Сейчас: " + lv,
                    f(13), hex(0xb7c9f3), 220, au.y + 29);
        }
        Item fo = it("folder"), rp = it("repair");
        for (Item b : new Item[] {fo, rp}) {
            boolean h = b.hover && b.enabled;
            box(g, b.x, b.y, b.w, b.h, 4, 2, h ? ACCENT : hex(0x4575cc), h ? hex(0x1d4089) : hex(0x152b66));
        }
        Path2D.Double ic = new Path2D.Double();
        double ix = fo.x + 85, iy = fo.y + (fo.h - 16) / 2;
        ic.moveTo(ix, iy);
        ic.lineTo(ix + 8, iy);
        ic.lineTo(ix + 8, iy + 4);
        ic.lineTo(ix + 18, iy + 4);
        ic.lineTo(ix + 18, iy + 6);
        ic.lineTo(ix + 20, iy + 6);
        ic.lineTo(ix + 20, iy + 16);
        ic.lineTo(ix, iy + 16);
        ic.closePath();
        Shape clip = g.getClip();
        g.clip(ic);
        g.setColor(hex(0x5fb3f3));
        g.fill(ic);
        g.setColor(hex(0x88d9ff));
        g.fill(new Rectangle2D.Double(ix, iy, 20, 6));
        g.setClip(clip);
        text(g, "Папка игры", f(16), hex(0xe2efff), fo.x + 115, fo.y + (fo.h - 17) / 2);
        center(g, "Проверить файлы", f(16), rp.enabled ? hex(0xe2efff) : MUTED, rp.x, rp.w, rp.y + (rp.h - 17) / 2);
        link(g, ad, "Дополнительно", ad.x, ad.y, f(15));
        text(g, "Игра не запускается или что-то сломалось — нажми «Проверить файлы».", f(13), MUTED, 181, ad.y + 34);
    }

    static Color sat(Color c, double s) {
        BufferedImage one = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        one.setRGB(0, 0, c.getRGB());
        return new Color(filter(one, 1, s).getRGB(0, 0), true);
    }

    void choice(Graphics2D g, Item it, String strong, String small, boolean on) {
        g.setColor(on ? hex(0x183474) : hex(0x0c1742));
        g.fill(new Rectangle2D.Double(it.x, it.y, it.w, it.h));
        g.setColor(on ? hex(0x6faaff) : it.hover && it.enabled ? hex(0x547fd7) : hex(0x2c4488));
        g.draw(new Rectangle2D.Double(it.x + .5, it.y + .5, it.w - 1, it.h - 1));
        radio(g, it.x + 11, it.y + 18, on);
        text(g, strong, b(16), TEXT, it.x + 34, it.y + 8);
        text(g, small, f(13), hex(0xb7c9f3), it.x + 34, it.y + 27);
    }

    // ---- сервера ----

    void paintServers(Graphics2D g) {
        g.setColor(VEIL);
        g.fillRect(857, 59, 318, 600);
        text(g, "Режимы", b(30), Color.WHITE, 873, 78);
        double s = scaleOf(g);
        Modes.Mode on = mode();
        java.util.List<Modes.Mode> l = modes;
        for (int i = 0; i < Math.min(Modes.MAX, l.size()); i++) {
            Modes.Mode md = l.get(i);
            Item it = it("srv" + i);
            BufferedImage c = serverCard(md, md == on, 286, 160, s);
            if (!shot && it.a > 0) c = filter(c, 1 + 0.14 * it.a, 1);
            drawDevice(g, c, it.x, it.y, s);
        }
    }

    /** Режим, в который ведёт «Играть». */
    Modes.Mode mode() {
        return Modes.pick(modes, m.cfg.mode);
    }

    /** Раз в 30 с — свежие имена и онлайн; пока окно свёрнуто или идёт игра — не спрашивать. */
    void watchModes() {
        Thread t = new Thread("режимы") {
            @Override
            public void run() {
                modes = Modes.start();
                while (true) {
                    if (!HeroView.paused) {
                        java.util.List<Modes.Mode> l = Modes.ask();
                        modes = l != null ? l : Modes.offline(new java.util.ArrayList<Modes.Mode>(modes));
                        SwingUtilities.invokeLater(new Runnable() { public void run() { refresh(); } });
                    }
                    try {
                        Thread.sleep(30000);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        };
        t.setDaemon(true);
        t.start();
    }

    final Map<String, BufferedImage> cards = new HashMap<String, BufferedImage>();

    /** Карточка сервера (рамка-градиент, картинка, затемнение снизу, подпись) — картинкой, чтобы наведение светлило её целиком. */
    BufferedImage serverCard(Modes.Mode md, boolean on, int w, int h, double s) {
        String k = md.id + "|" + md.name + "|" + md.desc + "|" + md.image + "|" + md.online + (on ? "+" : "") + "@" + s;
        BufferedImage c = cards.get(k);
        if (c != null) return c;
        if (cards.size() > 40) cards.clear(); // онлайн меняется — старые картинки не копить
        c = new BufferedImage((int) Math.round(w * s), (int) Math.round(h * s), BufferedImage.TYPE_INT_ARGB_PRE);
        Graphics2D g = c.createGraphics();
        g.scale(s, s);
        hints(g);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON); // фон прозрачный: без субпикселей
        int fs = 4;
        Color light = on ? hex(0xddfaff) : hex(0x649ded), dark = on ? hex(0x54baff) : hex(0x3453a0);
        g.setPaint(linear(150, 0, 0, w, h, new float[] {0, .58f, 1}, new Color[] {light, dark, light}));
        g.fill(step(0, 0, w, h, 5));
        Shape in = step(fs, fs, w - 2 * fs, h - 2 * fs, 5);
        g.clip(in);
        BufferedImage img = md.image.equals("nebula") ? srvNebula : md.image.equals("outpost") ? srvOutpost : srvOdyssey;
        if (img != null) cover(g, on ? img : dim(img), fs, fs, w - 2 * fs, h - 2 * fs, .5, .42);
        g.setPaint(new LinearGradientPaint(0, fs, 0, h - fs, new float[] {0, .2f, 1}, new Color[] {rgba(0x070d2c, .06), rgba(0x070d2c, .06), rgba(0x070d2c, .96)}));
        g.fill(in);
        Font nf = b(20);
        for (int z = 19; z > 13 && width(nf, md.name) > w - 30; z--) nf = b(z); // длинное имя — мельче, а не обрезать
        text(g, md.name, nf, NAVY, 17, 92);
        text(g, md.name, nf, Color.WHITE, 15, 90);
        text(g, ellipsis(f(13), md.desc, w - 30), f(13), hex(0xc9d9fb), 15, 115);
        // онлайн: зелёная точка — отвечает; серая — не слышно
        boolean up = md.online >= 0;
        g.setColor(up ? hex(0x58d86a) : hex(0x6f7fae));
        g.fill(new Rectangle2D.Double(15, 137, 8, 8));
        text(g, up ? "В игре: " + md.online : "Нет данных", f(13), up ? hex(0xbff3c8) : MUTED, 29, 134);
        String st = on ? "Выбрано" : "Выбрать";
        text(g, st, f(13), on ? hex(0x9ce7ff) : hex(0xbed6ff), w - 15 - width(f(13), st), 134);
        g.dispose();
        cards.put(k, c);
        return c;
    }

    BufferedImage dimmed;
    final Map<BufferedImage, BufferedImage> dims = new HashMap<BufferedImage, BufferedImage>();

    /** .server-upcoming img { filter: saturate(.62) brightness(.77) } — на уменьшенной копии. */
    BufferedImage dim(BufferedImage img) {
        BufferedImage d = dims.get(img);
        if (d == null) {
            BufferedImage small = scaled(img, img.getWidth() / 2, img.getHeight() / 2);
            d = filter(small, .77, .62);
            dims.put(img, d);
        }
        return d;
    }

    static Shape stateIcon(double x, double y, boolean check) {
        int[] p = check ? new int[] {0, 6, 3, 6, 3, 9, 6, 9, 6, 6, 9, 6, 9, 3, 12, 3, 12, 0, 14, 0, 14, 6, 12, 6, 12, 9, 9, 9, 9, 12, 6, 12, 6, 14, 3, 14, 3, 11, 0, 11}
                : new int[] {3, 1, 6, 1, 6, 4, 9, 4, 9, 6, 12, 6, 12, 8, 9, 8, 9, 10, 6, 10, 6, 13, 3, 13};
        Path2D.Double s = new Path2D.Double();
        for (int i = 0; i < p.length; i += 2) {
            if (i == 0) s.moveTo(x + p[i], y + p[i + 1]);
            else s.lineTo(x + p[i], y + p[i + 1]);
        }
        s.closePath();
        return s;
    }

    // ---- вход и регистрация ----

    void paintAuthBg(Graphics2D g) {
        g.setPaint(radial(5, 59, 1170, 600, .5, .43, new float[] {0, 1}, new Color[] {rgba(0x0c2373, .12), rgba(0x040922, .66)}));
        g.fill(new Rectangle2D.Double(5, 59, 1170, 600));
    }

    final Map<String, BufferedImage> shadows = new HashMap<String, BufferedImage>();

    /** Панель формы входа с тенью drop-shadow(0 14px 28px rgba(2,5,23,.6)). */
    void authPanel(Graphics2D g, int x, int y, int w, int h) {
        double s = scaleOf(g);
        String k = w + "x" + h + "@" + s;
        BufferedImage sh = shadows.get(k);
        int pad = (int) Math.ceil(60 * s);
        if (sh == null) {
            BufferedImage p = new BufferedImage((int) Math.round(w * s), (int) Math.round(h * s), BufferedImage.TYPE_INT_ARGB_PRE);
            Graphics2D q = p.createGraphics();
            q.scale(s, s);
            nine(q, panel, 52, 26, 0, 0, w, h);
            q.dispose();
            sh = Look.shadow(p, 28 * s, rgba(0x020517, .6), pad);
            shadows.put(k, sh);
        }
        java.awt.geom.AffineTransform t = g.getTransform();
        g.translate(x - pad / s, y + 14 - pad / s);
        g.scale(1 / s, 1 / s);
        g.drawImage(sh, 0, 0, null);
        g.setTransform(t);
        nine(g, panel, 52, 26, x, y, w, h);
    }

    /** Логотип с голубым свечением drop-shadow(0 0 14px rgba(58,128,255,.6)). */
    void glowLogo(Graphics2D g, double x, double y, int size) {
        double s = scaleOf(g);
        String k = "logo" + size + "@" + s;
        BufferedImage sh = shadows.get(k);
        int pad = (int) Math.ceil(30 * s);
        if (sh == null && logo != null) {
            sh = Look.shadow(scaled(logo, (int) Math.round(size * s), (int) Math.round(size * s)), 14 * s, rgba(0x3a80ff, .6), pad);
            shadows.put(k, sh);
        }
        if (sh != null) drawDevice(g, sh, x - pad / s, y - pad / s, s);
        image(g, logo, x, y, size, size);
    }

    void paintAuth(Graphics2D g) {
        double y = authY(), h = authH();
        int by = (int) Math.round(y);
        authPanel(g, 384, by, 412, (int) Math.round(h));
        glowLogo(g, 557, by + 35, 66);
        center(g, "Вход в Cadance", f(29), Color.WHITE, 426, 328, by + 113);
        text(g, "Ник", f(15), hex(0xc9d9fb), 426, by + 162);
        text(g, "Пароль", f(15), hex(0xc9d9fb), 426, by + 240);
        if (it("a_forget").vis) link(g, it("a_forget"), "Забыть", it("a_forget").x, by + 240);
        focusRing(g);
        double d = 0;
        if (!aMsg.isEmpty()) {
            double ty = by + 318;
            for (String line : wrap(f(13), aMsg, 328)) {
                center(g, line, f(13), WARN, 426, 328, ty + (13 * 1.0898 - 13) / 2);
                ty += 13 * 1.0898;
            }
            d = msgH(aMsg, 328) + 14;
        }
        paintPlayButton(g, it("a_go"), asking, false);
        g.setColor(rgba(0x8adeff, .24));
        g.fill(new Rectangle2D.Double(426, Math.round(by + 398.2 + d), 328, 1));
        text(g, "Нет аккаунта?", f(14), hex(0xc9d9fb), 433, by + 416.2 + d);
        link(g, it("a_register"), "Зарегистрироваться!", 566.7, by + 416.2 + d);
    }

    void link(Graphics2D g, Item it, String s, double x, double top) {
        link(g, it, s, x, top, f(14));
    }

    void link(Graphics2D g, Item it, String s, double x, double top, Font font) {
        Color c = it.hover ? Color.WHITE : ACCENT;
        text(g, s, font, c, x, top);
        g.setColor(c);
        g.fill(new Rectangle2D.Double(x, Math.round(top + font.getSize() * ASC + 2), width(font, s), 1));
    }

    void paintRegister(Graphics2D g) {
        double y = regY(), h = regH();
        int by = (int) Math.round(y);
        authPanel(g, 370, by, 440, (int) Math.round(h));
        glowLogo(g, 413, by + 35, 52);
        text(g, changing ? "Сменить пароль" : "Создать аккаунт", f(29), Color.WHITE, 477, by + 46);
        String[] ls = changing ? new String[] {"Старый пароль", "Новый пароль", "Повтори новый пароль"} : new String[] {"Ник", "Пароль", "Повтори пароль"};
        for (int i = 0; i < 3; i++) text(g, ls[i], f(15), hex(0xc9d9fb), 412, by + 102 + 69 * i);
        focusRing(g);
        double d = 0;
        if (!rMsg.isEmpty()) {
            double ty = by + 309;
            for (String line : wrap(f(13), rMsg, 356)) {
                text(g, line, f(13), WARN, 412, ty + (13 * 1.0898 - 13) / 2);
                ty += 13 * 1.0898;
            }
            d = msgH(rMsg, 356) + 10;
        }
        paintPlayButton(g, it("r_go"), asking, false);
        g.setColor(rgba(0x8adeff, .24));
        g.fill(new Rectangle2D.Double(412, Math.round(by + 385.2 + d), 356, 1));
        if (changing) {
            link(g, it("r_back"), "Назад", it("r_back").x + (52.7 - width(f(14), "Назад")) / 2, by + 398.2 + d);
            return;
        }
        text(g, "Уже есть аккаунт?", f(14), hex(0xc9d9fb), 479.7, by + 398.2 + d);
        link(g, it("r_back"), "Войти", 650.7, by + 398.2 + d);
    }

    /** Подсветка поля с фокусом: box-shadow 0 0 0 2px rgba(58,128,255,.22) — снаружи рамки. */
    void focusRing(Graphics2D g) {
        for (Component c : getComponents()) {
            if (!(c instanceof Field) || !c.isVisible() || !((Field) c).focused()) continue;
            Rectangle r = c.getBounds();
            Area a = new Area(new Rectangle(r.x - 2, r.y - 2, r.width + 4, r.height + 4));
            a.subtract(new Area(r));
            g.setColor(rgba(0x3a80ff, .22));
            g.fill(a);
        }
    }

    // ---------------------------------------------------------------- поля ввода

    interface Field {
        boolean focused();
    }

    static boolean forcedFocus; // снимок экрана входа: поле ника «в фокусе», как у Cadance при открытии

    static void style(final JTextField f) {
        f.setOpaque(false);
        f.setFont(Look.f(18));
        f.setForeground(TEXT);
        f.setCaretColor(TEXT);
        f.setSelectionColor(new Color(0x2f64d6));
        f.setSelectedTextColor(Color.WHITE);
        f.setBorder(new EmptyBorder(9, 14, 9, 14));
        f.addFocusListener(new FocusAdapter() {
            public void focusGained(FocusEvent e) { if (f.getParent() != null) f.getParent().repaint(); }
            public void focusLost(FocusEvent e) { if (f.getParent() != null) f.getParent().repaint(); }
        });
    }

    static void paintField(JTextField f, Graphics g0, boolean foc) {
        Graphics2D g = (Graphics2D) g0.create();
        int w = f.getWidth(), h = f.getHeight();
        g.setColor(rgba(0x040a24, .86));
        g.fillRect(0, 0, w, h);
        g.setColor(foc ? ACCENT : EDGE_DIM);
        g.fillRect(0, 0, w, 2);
        g.fillRect(0, h - 2, w, 2);
        g.fillRect(0, 0, 2, h);
        g.fillRect(w - 2, 0, 2, h);
        g.dispose();
    }

    static void paintForcedCaret(JTextField f, Graphics g, String shown) {
        if (!forcedFocus || f.isFocusOwner()) return;
        Insets in = f.getInsets();
        int x = in.left + (int) Math.round(width(f.getFont(), shown));
        g.setColor(TEXT);
        g.fillRect(x, 8, 1, f.getHeight() - 16);
    }

    static final class TF extends JTextField implements Field {
        TF() {
            setUI(new BasicTextFieldUI());
            style(this);
        }

        public boolean focused() {
            return isFocusOwner() || forcedFocus && getClientProperty("first") != null;
        }

        protected void paintComponent(Graphics g) {
            paintField(this, g, focused());
            super.paintComponent(g);
            if (getClientProperty("first") != null) paintForcedCaret(this, g, getText());
        }
    }

    static final class PF extends JPasswordField implements Field {
        PF() {
            setUI(new BasicPasswordFieldUI());
            style(this);
            setEchoChar('•');
        }

        /** бледная подсказка в пустом поле */
        String hint = "";

        public boolean focused() {
            return isFocusOwner();
        }

        protected void paintComponent(Graphics g) {
            paintField(this, g, focused());
            super.paintComponent(g);
            if (!hint.isEmpty() && getDocument().getLength() == 0) Look.text((Graphics2D) g, hint, Look.f(16), MUTED, getInsets().left + 2, (getHeight() - 17) / 2.0);
        }
    }

    /** maxlength у поля ника. */
    static final class MaxLen extends javax.swing.text.DocumentFilter {
        final int max;

        MaxLen(int max) {
            this.max = max;
        }

        public void insertString(FilterBypass fb, int off, String s, javax.swing.text.AttributeSet a) throws javax.swing.text.BadLocationException {
            replace(fb, off, 0, s, a);
        }

        public void replace(FilterBypass fb, int off, int len, String s, javax.swing.text.AttributeSet a) throws javax.swing.text.BadLocationException {
            if (s == null) s = "";
            int room = max - (fb.getDocument().getLength() - len);
            if (s.length() > room) s = s.substring(0, Math.max(0, room));
            super.replace(fb, off, len, s, a);
        }
    }

    /** Тонкая полоса прокрутки в цвет рамок (::-webkit-scrollbar). */
    static final class ThinBar extends BasicScrollBarUI {
        protected JButton createDecreaseButton(int o) { return zero(); }

        protected JButton createIncreaseButton(int o) { return zero(); }

        static JButton zero() {
            JButton b = new JButton();
            b.setPreferredSize(new Dimension(0, 0));
            b.setMinimumSize(new Dimension(0, 0));
            b.setMaximumSize(new Dimension(0, 0));
            return b;
        }

        protected void paintTrack(Graphics g, JComponent c, Rectangle r) {}

        protected void paintThumb(Graphics g, JComponent c, Rectangle r) {
            if (r.isEmpty()) return;
            g.setColor(isThumbRollover() ? EDGE : EDGE_DIM);
            g.fillRect(r.x, r.y, r.width, r.height);
        }
    }

    // ---------------------------------------------------------------- снимок окна без показа (--shot)

    /** Нарисовать окно в картинку: страница auth | register | home | profile | settings (и русские названия). */
    BufferedImage shot(String which) {
        shotT = 7.8;
        String p = which.toLowerCase();
        if (p.equals("вход") || p.equals("auth") || p.equals("login")) {
            aNick.putClientProperty("first", Boolean.TRUE);
            forcedFocus = true;
            m.cfg.nick = ""; // как у Cadance без сохранённого аккаунта
            showAuth();
        } else if (p.equals("регистрация") || p.equals("register")) {
            showAuth();
            showRegistration(true);
        } else if (p.equals("remembered")) { // вход с запомненным паролем
            m.cfg.nick = "Takuyamov";
            m.cfg.accounts.put("takuyamov", "0");
            showAuth();
        } else if (p.equals("change")) {
            showChange();
        } else if (p.equals("advanced")) {
            screen = Screen.MAIN;
            page = "settings";
            advanced = true;
            refresh();
        } else {
            screen = Screen.MAIN;
            if (p.startsWith("trouble")) m.trouble = Trouble.find("run", p.equals("trouble2") ? "[nvoglv" : "java heap space");
            page = p.equals("профиль") || p.equals("profile") ? "profile" : p.equals("настройки") || p.equals("settings") ? "settings" : "home";
            refresh();
        }
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(0x202020));
        g.fillRect(0, 0, W, H);
        g.setClip(step(0, 0, W, H, 6));
        layoutAll(this);
        paint(g);
        g.dispose();
        return img;
    }

    static void layoutAll(Container c) {
        c.doLayout();
        for (Component k : c.getComponents()) if (k instanceof Container) layoutAll((Container) k);
    }
}
