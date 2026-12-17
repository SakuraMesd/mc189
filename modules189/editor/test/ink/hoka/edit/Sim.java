package ink.hoka.edit;

/** Стройка в мире руками: кнопки и тики идут так же, как в игре 1.8.9 (ave.s): нажатие — вызов, в тот же тик ещё один, дальше каждый тик. */
final class Sim {
    private final EditorModule m;
    private final Build b;
    private final Fake f;
    private int bad;
    private double x, y, z, yaw, pitch;

    Sim(EditorModule m, Fake f) {
        this.m = m;
        this.f = f;
        b = m.build;
    }

    private void ok(boolean v, String what) {
        System.out.println((v ? "СИМ верно: " : "СИМ НЕВЕРНО: ") + what + " — " + show());
        if (!v) bad++;
        f.log.clear();
    }

    private String show() {
        StringBuilder s = new StringBuilder(f.log.size() + " бл.");
        for (int i = 0; i < Math.min(14, f.log.size()); i++) {
            int[] q = f.log.get(i);
            s.append(" (").append(q[0]).append(' ').append(q[1]).append(' ').append(q[2]).append(q[3] == 0 ? " пусто)" : ")");
        }
        return s.toString();
    }

    private void look() {
        double a = Math.toRadians(yaw), p = Math.toRadians(pitch);
        double[] l = m.ed.look;
        l[0] = x;
        l[1] = y;
        l[2] = z;
        l[3] = -Math.sin(a) * Math.cos(p);
        l[4] = -Math.sin(p);
        l[5] = Math.cos(a) * Math.cos(p);
        Fake.cam = new double[] {x, y - 1.62, z, yaw, pitch, 1.62};
    }

    private void at(double x, double y, double z, double yaw, double pitch) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.yaw = yaw;
        this.pitch = pitch;
        look();
    }

    /** Тик игры: сперва кнопки, потом модуль. */
    private void tick(boolean pressL, boolean pressR) {
        look();
        if (pressL) b.left();
        if (pressR) b.right();
        if (f.right) b.right(); // пауза игры не выставлена: обработчик забрали мы
        b.hold();
        b.tick(false);
        for (Editor.Sent s : m.ed.sent.values()) f.land.addAll(s.cells);
        m.ed.sent.clear();
    }

    private void click(boolean use, int ticks) {
        if (use) f.right = true;
        else f.left = true;
        tick(!use, use);
        for (int i = 1; i < ticks; i++) tick(false, false);
        f.left = f.right = false;
        tick(false, false);
    }

    private void caps(String... on) {
        for (String[] c : Build.CAPS) m.ed.set(c[0], false);
        for (String c : on) m.ed.set(c, true);
        b.use("");
        m.ed.sel = new Sel();
        f.log.clear();
    }

    /** Ровная площадка 60×60 на высоте 99 (верх — 100), над ней пусто. */
    private void floor() {
        for (int i = -30; i < 30; i++) for (int k = -30; k < 30; k++) for (int h = 99; h < 125; h++) f.land.put(i, h, k, h == 99 ? 16 : 0);
    }

    private int solid() {
        int n = 0;
        for (int i = -30; i < 30; i++) for (int k = -30; k < 30; k++) for (int h = 100; h < 125; h++) if (f.land.get(i, h, k) > 15) n++;
        return n;
    }

    private boolean flat(int h) {
        for (int[] q : f.log) if (q[1] != h) return false;
        return !f.log.isEmpty();
    }

    void run() {
        double[] cam = Fake.cam;
        m.ed.sym.on = false;
        // ---------- один щелчок — один блок
        for (String c : new String[] {"c.fast", "c.far"}) for (int t = 1; t <= 4; t++) {
            floor();
            caps("c.far", c);
            at(0.5, 108, 0.5, 0, 60);
            click(true, t);
            ok(f.log.size() == 1, c + ": щелчок на " + t + " тик. — один блок");
            click(false, t);
            ok(f.log.size() == 1, c + ": сломать за " + t + " тик. — один блок");
        }
        for (int t = 1; t <= 3; t++) {
            floor();
            caps("c.far", "c.dozer");
            at(0.5, 108, 0.5, 0, 60);
            click(false, t);
            ok(f.log.size() == 1, "бульдозер: щелчок на " + t + " тик. — один блок");
            for (int i = 0; i < 10; i++) tick(false, false);
        }
        // ---------- быстрая стройка: резко повёл — ряд без дыр и в один слой
        floor();
        caps("c.far", "c.fast");
        at(0.5, 108, 0.5, -50, 45);
        f.right = true;
        tick(false, true);
        for (int i = 0; i < 5; i++) {
            yaw += 20;
            tick(false, false);
        }
        f.right = false;
        tick(false, false);
        boolean holes = false;
        f.log.sort((p, q) -> p[0] - q[0]);
        for (int i = 1; i < f.log.size(); i++) {
            int[] p = f.log.get(i - 1), q = f.log.get(i);
            holes |= Math.abs(p[0] - q[0]) > 1 || Math.abs(p[2] - q[2]) > 1;
        }
        ok(flat(100) && !holes && f.log.size() > 10, "повёл по полу на 100° за 5 тиков — сплошная дуга в один слой");
        // ---------- пролетел вперёд с зажатой кнопкой, глядя вниз
        floor();
        caps("c.fast");
        at(0.5, 103.5, -10.5, 0, 89);
        f.right = true;
        tick(false, true);
        for (int i = 0; i < 15; i++) {
            z += 1.1;
            tick(false, false);
        }
        f.right = false;
        tick(false, false);
        ok(flat(100) && f.log.size() >= 16 && f.log.size() <= 18, "пролёт 16 блоков, взгляд под ноги — дорожка");
        // ---------- мост через пустоту: пятимся, глядя на край
        for (int i = -30; i < 30; i++) for (int k = -30; k < 30; k++) for (int h = 95; h < 125; h++) f.land.put(i, h, k, h == 99 && k >= 10 ? 16 : 0);
        f.log.clear();
        caps("c.fast");
        at(0.5, 101.2, 9.2, 0, 45);
        f.right = true;
        tick(false, true);
        for (int i = 0; i < 24; i++) {
            z -= 0.4;
            tick(false, false);
        }
        f.right = false;
        tick(false, false);
        f.log.remove(0); // первый — на саму площадку
        boolean gap = false;
        for (int i = 1; i < f.log.size(); i++) gap |= f.log.get(i)[2] != f.log.get(i - 1)[2] - 1;
        ok(flat(99) && !gap && f.log.size() >= 8, "пятимся над пустотой — мост без дыр");
        // ---------- столб: поднимаемся, глядя вниз
        floor();
        caps("c.fast");
        at(0.5, 103, 0.5, 0, 90);
        f.right = true;
        tick(false, true);
        for (int i = 0; i < 20; i++) {
            y += 0.375;
            tick(false, false);
        }
        f.right = false;
        tick(false, false);
        boolean one = true;
        for (int[] q : f.log) one &= q[0] == 0 && q[2] == 0;
        ok(one && f.log.size() >= 7 && f.log.size() <= 9, "взлетаем, глядя вниз — столб за нами");
        // ---------- в воздухе
        for (int i = -30; i < 30; i++) for (int k = -30; k < 30; k++) f.land.put(i, 99, k, 0);
        caps("c.fast", "c.angel");
        for (int i = -30; i < 30; i++) for (int k = -30; k < 30; k++) for (int h = 70; h < 130; h++) f.land.put(i, h, k, 0);
        f.log.clear();
        at(0.5, 100, 0.5, 0, 0);
        click(true, 2);
        ok(f.log.size() == 1, "в воздухе: щелчок — один блок");
        // ---------- замена: повёл — сменилось всё по пути, по разу
        floor();
        caps("c.far", "c.replace");
        at(0.5, 108, 0.5, -40, 45);
        f.right = true;
        tick(false, true);
        for (int i = 0; i < 4; i++) {
            yaw += 20;
            tick(false, false);
        }
        f.right = false;
        tick(false, false);
        java.util.Set<String> was = new java.util.HashSet<>();
        boolean twice = false;
        for (int[] q : f.log) twice |= !was.add(q[0] + " " + q[2]);
        ok(flat(99) && !twice && f.log.size() > 10, "замена ведением — каждый блок по разу");
        // ---------- копия и вставка: щелчок — один кусок
        for (String t : new String[] {"clone", "move", "stack", "smear"}) for (int hold : new int[] {1, 6}) {
            floor();
            f.land.put(0, 100, 5, 5 << 4);
            f.land.put(1, 100, 5, 5 << 4);
            caps("c.far");
            b.use(t);
            tick(false, false);
            at(0.5, 108, 5.5, 0, 90);
            click(false, hold);
            x = 1.5;
            click(true, hold);
            boolean sel = m.ed.sel.count == 2 && f.log.isEmpty();
            at(0.5, 108, 0.5, 0, 0);
            for (int i = 0; i < 3; i++) b.wheel(1);
            sel &= f.log.isEmpty();
            click(true, hold);
            int want = t.equals("stack") || t.equals("smear") ? 8 : t.equals("clone") ? 4 : 2;
            ok(sel && solid() == want, t + ", держали " + hold + " тик.: углы левой и правой, колесо, правая — стало блоков " + solid());
            if (t.equals("clone")) {
                click(true, hold);
                ok(solid() == 4, "вторая правая без колеса ничего не ставит");
                b.wheel(1);
                click(true, hold);
                ok(solid() == 6 && m.ed.place != null, "ещё колесо и правая — ещё одна копия");
                click(false, hold);
                ok(solid() == 6 && m.ed.place == null && m.ed.sel.isEmpty(), "левая — закончить, ничего не сломано");
            } else ok(m.ed.place == null && m.ed.sel.isEmpty(), "после правой всё отпущено");
        }
        floor();
        f.land.put(0, 100, 5, 5 << 4);
        caps("c.far");
        m.ed.sel = Sel.box(new int[] {0, 100, 5, 0, 100, 5});
        m.ed.copy(false);
        for (int hold : new int[] {1, 6}) {
            int n = solid();
            at(0.5, 108, 0.5, 90 + hold, 60);
            paste();
            boolean up = m.ed.place != null && b.tool.equals("clone");
            click(true, hold);
            ok(up && solid() == n + 1 && m.ed.place == null && b.tool.isEmpty(), "Ctrl+V и правая (" + hold + " тик.) — одна вставка, рука снова обычная");
        }
        paste();
        click(false, 6);
        ok(m.ed.place == null && f.log.isEmpty(), "Ctrl+V и левая — отмена, ничего не сломано");
        // ---------- вытянуть
        for (boolean use : new boolean[] {true, false}) {
            floor();
            for (int i = 0; i < 3; i++) f.land.put(i, 100, 5, 5 << 4);
            caps("c.far");
            b.use("extrude");
            at(0.5, 108, 5.5, 0, 90);
            click(use, 6);
            ok(solid() == (use ? 6 : 0), "вытянуть " + (use ? "правой — выросло" : "левой — срезало") + " ровно на слой");
        }
        // ---------- зажал и стоишь — как в игре: блок раз в 4 тика; ломать — раз в 5
        floor();
        caps("c.far");
        at(0.5, 108, 0.5, 0, 60);
        click(true, 13);
        ok(f.log.size() == 4, "держать на месте 13 тик. — как в игре, раз в 4 тика");
        click(false, 11);
        ok(f.log.size() == 3, "ломать 11 тик. — раз в 5 тиков");
        // ---------- бульдозер: разогнался и повёл
        floor();
        caps("c.far", "c.dozer");
        at(0.5, 108, 0.5, -40, 45);
        f.left = true;
        tick(true, false);
        for (int i = 0; i < 14; i++) tick(false, false);
        f.log.clear();
        for (int i = 0; i < 4; i++) {
            yaw += 20;
            tick(false, false);
        }
        f.left = false;
        tick(false, false);
        boolean away = false;
        for (int[] q : f.log) away |= Math.abs(q[0]) > 16 || Math.abs(q[2]) > 16;
        ok(f.log.size() > 10 && !away, "бульдозер ведением — полоса, вдали ничего не задето");
        // ---------- колесо за край хотбара
        caps();
        b.use("move");
        tick(false, false);
        at(0.5, 108, 5.5, 0, 90);
        click(false, 2);
        click(true, 2);
        f.slot = 3;
        tick(false, false);
        ok(b.tool.isEmpty(), "цифра хотбара — обычная рука");
        f.slot = 8;
        boolean in = b.wheel(-1) && b.tool.equals("move"), out = b.wheel(-1) && b.tool.isEmpty() && f.slot == 0;
        ok(in && out, "колесо за край — инструмент, ещё раз — хотбар");
        System.out.println(bad == 0 ? "СИМ: ВСЁ ОК" : "СИМ: неверно " + bad);
        Fake.cam = cam;
        caps();
    }

    private void paste() {
        look();
        b.paste();
        tick(false, false);
        f.log.clear();
    }
}
