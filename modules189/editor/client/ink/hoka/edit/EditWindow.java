package ink.hoka.edit;

import mc189.loader.Kit;
import mc189.loader.Window;
import org.lwjgl.input.Mouse;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Окно редактора: слева инструменты, справа вкладки, посередине мир. Правая кнопка — осмотреться, WASD — лететь. */
final class EditWindow implements Window {
    static final int LW = 148, RW = 176;

    final Kit kit;
    final Editor ed;
    final View view;
    final Gui g;
    final Keys keys;
    final Tabs tabs;
    private int w, h, mx, my;
    int uw, uh;
    boolean hidden;
    /** когда открыли: клавиша, которой открыли, ещё может прийти и сюда */
    long since;
    private double lScroll, lMax;
    private Tool.Hit hit;

    private static final int NONE = 0, TOOL = 1, HANDLE = 2, LOOK = 3, PAN = 4, ORBIT = 5, GUI = 6, PLACE = 7, LASSO = 8;
    private int held, startX, startY, moved;
    private View.Handle pulled;
    private double pullFrom;
    private int pullAt;
    private double[] pivot;
    private double vx, vy, vz;

    EditWindow(Kit k, Editor e, View v, Keys ks) {
        kit = k;
        ed = e;
        view = v;
        keys = ks;
        g = new Gui(k);
        tabs = new Tabs(this);
        ((Selects.Lasso) ed.find("lasso")).ray = (x, y) -> view.pick(x, y, far());
    }

    double far() {
        return ed.get("far", 256);
    }

    @Override
    public void size(int a, int b) {
        w = a;
        h = b;
        g.sc = kit.scale(b);
        g.windowH = b;
        uw = a / g.sc;
        uh = b / g.sc;
    }

    @Override
    public boolean dims() {
        return false;
    }

    @Override
    public String id() {
        return "editor";
    }

    private boolean panel(double x, double y) {
        return !hidden && (y < 20 || y > uh - 16 || x < LW + 4 || x > uw - RW - 4);
    }

    private boolean free() {
        return held == NONE && !panel(g.mx, g.my);
    }

    // ---------- кадр ----------

    @Override
    public void draw(int x, int y, float pt) {
        camera();
        if (held != LOOK && held != ORBIT && held != PAN) {
            mx = x;
            my = y;
        }
        g.mx = (double) mx / g.sc;
        g.my = (double) my / g.sc;
        if (held != LOOK && held != ORBIT && held != PAN) {
            boolean out = panel(g.mx, g.my) && held == NONE;
            if (!out) view.point(mx, my);
            hit = out ? null : view.pick(mx, my, far());
            view.hot = held == HANDLE ? view.hot : out ? -1 : view.handle(mx, my);
            if (held == NONE) ed.tool.hover(hit);
        }
        try {
            kit.begin(g.sc);
            g.begin();
            if (!hidden) {
                left();
                tabs.draw();
                top();
            }
            lasso();
            bottom();
            g.noClip();
        } catch (Exception e) {
            kit.log("окно: " + e);
        } finally {
            kit.end();
        }
    }

    private void lasso() {
        if (!(ed.tool instanceof Selects.Lasso)) return;
        List<double[]> p = ((Selects.Lasso) ed.tool).path;
        for (int i = 0; i < p.size(); i++) kit.rect(p.get(i)[0] / g.sc - 1, p.get(i)[1] / g.sc - 1, 2, 2, 0xFFFFD65A);
    }

    private void top() throws Exception {
        kit.box(0, 0, uw, 18, 0.95);
        double[] x = {4};
        item(x, "Отменить", ed.undo.isEmpty(), "Ctrl+Z" + (ed.undo.isEmpty() ? "" : ": " + ed.undo.get(0)[0]), () -> ed.send(2, (byte) 1));
        item(x, "Вернуть", ed.redo.isEmpty(), "Ctrl+Y" + (ed.redo.isEmpty() ? "" : ": " + ed.redo.get(0)[0]), () -> ed.send(3, (byte) 1));
        x[0] += 6;
        boolean none = ed.sel.isEmpty();
        item(x, "Копия", none, "Ctrl+C — запомнить выделенное; Ctrl+Shift+C — вместе с воздухом", () -> ed.copy(false));
        item(x, "Вырезать", none, "Ctrl+X", ed::cut);
        item(x, "Вставить", ed.clip == null, "Ctrl+V — поставить из буфера", () -> ed.paste(tabs.acts.at()));
        item(x, "Двигать", none, "Ctrl+M — перенести выделенное", () -> ed.lift(true));
        item(x, "Удалить", none, "Delete", ed::erase);
        x[0] += 6;
        if (!none) {
            int[] b = ed.sel.box();
            String s = Editor.num(ed.sel.count) + " бл. · " + (b[3] - b[0] + 1) + "×" + (b[4] - b[1] + 1) + "×" + (b[5] - b[2] + 1);
            if (x[0] + kit.width(s) < uw - 34) kit.text(s, x[0], 5, Gui.SOFT);
        }
        g.btn("×", uw - 18, 2, 14, 14, Kit.DANGER, () -> kit.close(this));
    }

    private void item(double[] x, String t, boolean off, String tip, Runnable r) throws Exception {
        double bw = kit.width(t) + 10;
        g.btn(t, x[0], 2, bw, 14, off ? Kit.OFF : Kit.NORMAL, r);
        if (g.over(x[0], 2, bw, 14)) g.tip = tip;
        x[0] += bw + 2;
    }

    private void left() throws Exception {
        double y0 = 20, ph = uh - 36;
        kit.box(0, y0, LW + 4, ph, 0.95);
        g.area(0, y0, LW + 4, ph).press = () -> { };
        double y = y0 + 4;
        Set<String> cats = new LinkedHashSet<>();
        for (Tool t : ed.tools) cats.add(t.cat);
        for (String c : cats) {
            kit.text(c, 5, y, Gui.DIM);
            y += 10;
            double x = 4;
            for (Tool t : ed.tools) {
                if (!t.cat.equals(c)) continue;
                if (x + 20 > LW + 2) {
                    x = 4;
                    y += 20;
                }
                boolean on = t == ed.tool, over = g.over(x, y, 19, 19);
                kit.well(x, y, 19, 19, on || over);
                if (on) kit.rect(x + 1, y + 1, 17, 17, 0xFF2E5BD8);
                g.icon(t.icon, t.iconDamage, x + 1.5, y + 1.5);
                if (over) g.tip = t.name + " — " + t.about;
                Gui.Area a = g.area(x, y, 19, 19);
                a.press = () -> {
                    ed.use(t);
                    lScroll = 0;
                };
                x += 20.5;
            }
            y += 22;
        }
        g.flush();
        kit.rect(4, y, LW - 4, 1, 0xFF33489A);
        y += 4;
        kit.text(kit.fit(ed.tool.name, LW - 66), 5, y, Gui.GOLD);
        presets(LW - 62, y - 1);
        y += 13;
        double top = y, hh = y0 + ph - y - 3;
        g.clip(2, top, LW, hh);
        double yy = top - lScroll;
        if (ed.tool.cat.equals(Selects.CAT)) {
            g.choice("", 5, yy, LW - 10, ed.mode, new String[] {"replace", "add", "subtract", "intersect"}, new String[] {"новое", "+", "−", "∩"}, m -> ed.mode = m);
            if (g.over(5, yy, LW - 10, 13)) g.tip = "Заменить выделение, добавить (Shift), убрать (Ctrl), только общее";
            yy += 17;
        }
        yy = opts(ed.tool.id, ed.tool.opts, 5, yy, LW - 10);
        lMax = Math.max(0, yy + lScroll - top - hh + 4);
        lScroll = Math.max(0, Math.min(lMax, lScroll));
        g.noClip();
        g.bar(LW, top, hh, lScroll, lMax);
    }

    /** Наборы настроек инструмента: клик — включить, правая кнопка — убрать, «+» — запомнить нынешний. */
    private void presets(double x, double y) throws Exception {
        com.google.gson.JsonArray l = ed.list("preset." + ed.tool.id);
        for (int i = 0; i <= l.size() && i < 4; i++) {
            int n = i;
            boolean add = i == l.size();
            g.btn(add ? "+" : String.valueOf(i + 1), x + i * 15, y, 14, 12, Kit.NORMAL, () -> {
                if (add) {
                    com.google.gson.JsonObject o = new com.google.gson.JsonObject();
                    for (Opt p : ed.tool.opts) p.save(o);
                    l.add(o);
                    ed.say("Набор " + l.size() + " запомнен", false);
                } else for (Opt p : ed.tool.opts) {
                    p.load(l.get(n).getAsJsonObject());
                    p.changed.run();
                }
            });
            if (!add) g.areas.get(g.areas.size() - 1).alt = () -> Editor.cut(l, n);
            if (g.over(x + i * 15, y, 14, 12)) g.tip = add ? "Запомнить эти настройки набором" : "Набор настроек " + (i + 1) + "; правая кнопка — забыть";
        }
    }

    /** Настройки списком; ответ — где кончились. */
    double opts(String id, List<Opt> l, double x, double y, double w) throws Exception {
        for (Opt o : l) {
            if (!o.when.getAsBoolean()) continue;
            switch (o.type) {
                case Opt.NUM -> {
                    g.num(id + "." + o.key, o, x, y, w);
                    y += 21;
                }
                case Opt.BOOL -> {
                    g.toggle(o.name, x, y, w, o.on, o::flip);
                    if (g.over(x, y, w, 12) && !o.tip.isEmpty()) g.tip = o.tip;
                    y += 15;
                }
                case Opt.CHOICE -> {
                    int all = 0;
                    for (String n : o.names) all += kit.width(n) + 8;
                    kit.text(kit.fit(o.name, (int) w), x, y, Gui.SOFT);
                    if (all <= w) g.choice("", x, y + 10, w, o.text, o.keys, o.names, o::text);
                    else {
                        int at = java.util.Arrays.asList(o.keys).indexOf(o.text);
                        g.btn("‹", x, y + 10, 12, 13, Kit.NORMAL, () -> o.text(o.keys[(at + o.keys.length - 1) % o.keys.length]));
                        g.btn(kit.fit(o.names[at], (int) w - 30), x + 13, y + 10, w - 26, 13, Kit.PRIMARY, () -> o.text(o.keys[(at + 1) % o.keys.length]));
                        g.btn("›", x + w - 12, y + 10, 12, 13, Kit.NORMAL, () -> o.text(o.keys[(at + 1) % o.keys.length]));
                        g.area(x, y, w, 23).wheel = d -> o.text(o.keys[Math.floorMod(at - d, o.keys.length)]);
                    }
                    if (g.over(x, y, w, 23) && !o.tip.isEmpty()) g.tip = o.tip;
                    y += 26;
                }
                case Opt.TEXT -> {
                    kit.text(kit.fit(o.name, (int) w), x, y, Gui.SOFT);
                    g.field(id + "." + o.key, o.text, "", x, y + 10, w, 200, o::text);
                    if (g.over(x, y, w, 24)) g.tip = o.tip;
                    y += 27;
                }
                case Opt.BLOCKS -> {
                    kit.text(kit.fit(o.name, (int) w), x, y, Gui.SOFT);
                    if (g.over(x, y, w, 10)) g.tip = o.tip;
                    y = blocks(o.blocks, x, y + 10, w) + 3;
                }
                default -> {
                    g.btn(o.name, x, y, w, 13, Kit.NORMAL, o.act);
                    if (g.over(x, y, w, 13)) g.tip = o.tip;
                    y += 16;
                }
            }
        }
        return y;
    }

    /** Список блоков: «+» — добавить блоки палитры, правая кнопка — убрать. */
    double blocks(Palette p, double x, double y, double w) throws Exception {
        double a = x;
        for (int i = 0; i <= p.list.size(); i++) {
            if (a + 18 > x + w) {
                a = x;
                y += 19;
            }
            boolean over = g.over(a, y, 18, 18);
            kit.well(a, y, 18, 18, over);
            Gui.Area q = g.area(a, y, 18, 18);
            if (i == p.list.size()) {
                kit.text("+", a + 6, y + 5, Gui.W);
                if (over) g.tip = "Добавить блоки из палитры";
                q.press = () -> {
                    for (Palette.One o : ed.palette.list) if (!p.has(o.state, false)) p.list.add(new Palette.One(o.state, 1));
                };
            } else {
                Palette.One o = p.list.get(i);
                icon(o.state, a + 1, y + 1);
                if (over) g.tip = Info.name(o.state) + ". Правая кнопка — убрать";
                q.alt = q.press = () -> p.list.remove(o);
            }
            a += 19;
        }
        return y + 19;
    }

    /** Значок блока; у воды и огня — похожий предмет. */
    /** Каким предметом нарисовать блок, у которого своего предмета нет; 0 — предмет есть. */
    private static int thing(int id) {
        return switch (id) {
            case 0 -> 166;
            case 8, 9 -> 326;
            case 10, 11 -> 327;
            case 26 -> 355;
            case 34, 36 -> 33;
            case 51 -> 385;
            case 55 -> 331;
            case 59 -> 296;
            case 62 -> 61;
            case 63, 68 -> 323;
            case 64 -> 324;
            case 71 -> 330;
            case 74 -> 73;
            case 75 -> 76;
            case 83 -> 338;
            case 90, 119 -> 120;
            case 92 -> 354;
            case 93, 94 -> 356;
            case 104 -> 361;
            case 105 -> 362;
            case 115 -> 372;
            case 117 -> 379;
            case 118 -> 380;
            case 124 -> 123;
            case 127 -> 351;
            case 132 -> 287;
            case 140 -> 390;
            case 141 -> 391;
            case 142 -> 392;
            case 144 -> 397;
            case 149, 150 -> 404;
            case 176, 177 -> 425;
            case 193, 194, 195, 196, 197 -> id + 234;
            default -> 0;
        };
    }

    void icon(int b, double x, double y) throws Exception {
        int id = b >> 4, it = thing(id);
        int[] i = it != 0 ? new int[] {it, 0} : ed.game.item(b);
        if (i != null) g.icon(i[0], i[1], x, y);
        else kit.text(String.valueOf(id), x + 1, y + 4, Gui.SOFT);
    }

    private void bottom() throws Exception {
        String t = g.tip;
        int c = Gui.SOFT;
        if (t.isEmpty() && System.currentTimeMillis() < ed.saidTill) {
            t = ed.said;
            c = ed.saidBad ? 0xFF8A8A : Gui.W;
        }
        if (!ed.can) {
            t = ed.known ? "Нет прав строить: попроси право edit" : "Сервер не ответил: здесь редактор не работает";
            c = 0xFF8A8A;
        }
        if (t.isEmpty()) t = ed.place != null ? "Enter — поставить, Shift+Enter — поставить и оставить, Esc — убрать · тащи стрелки · R — повернуть, F — отразить" : ed.tool.hint();
        if (hidden && t.equals(ed.tool.hint())) return;
        kit.box(0, uh - 15, uw, 15, 0.95);
        kit.text(kit.fit(t, uw - 110), 5, uh - 11, c);
        if (hit != null) {
            String s = hit.x + " " + hit.y + " " + hit.z;
            kit.text(s, uw - kit.width(s) - 5, uh - 11, Gui.DIM);
        }
        if (!ed.sent.isEmpty()) kit.rect(0, uh - 16, uw * (System.currentTimeMillis() / 8 % 100) / 100.0, 1, 0xFFFFD65A);
    }

    // ---------- камера ----------

    private void grab(int mode) {
        held = mode;
        moved = 0;
        if (live()) {
            Mouse.setGrabbed(true);
            Mouse.getDX();
            Mouse.getDY();
        }
    }

    private void drop() {
        held = NONE;
        if (live() && Mouse.isGrabbed()) {
            Mouse.setGrabbed(false);
            Mouse.setCursorPosition(mx, h - 1 - my);
        }
    }

    private boolean live() {
        return org.lwjgl.opengl.Display.isCreated() && Mouse.isCreated();
    }

    private void camera() {
        if (held != LOOK && held != PAN && held != ORBIT || !live()) return;
        int dx = Mouse.getDX(), dy = Mouse.getDY();
        if (dx == 0 && dy == 0) return;
        moved += Math.abs(dx) + Math.abs(dy);
        double[] p = ed.game.player(1);
        double k = ed.get("sense", 1) * 0.15;
        if (held == LOOK) {
            ed.game.call("look", (float) (p[3] + dx * k), (float) Math.max(-90, Math.min(90, p[4] - dy * k)));
            return;
        }
        double[] e = ed.look;
        if (held == PAN) {
            double far = pivot == null ? 20 : Math.max(3, dist(pivot, e)), s = far / h * 1.4;
            double yaw = Math.toRadians(p[3]), pitch = Math.toRadians(p[4]);
            double rx = -Math.cos(yaw), rz = -Math.sin(yaw), ux = -Math.sin(yaw) * Math.sin(pitch), uy = Math.cos(pitch), uz = Math.cos(yaw) * Math.sin(pitch);
            ed.game.call("move", p[0] - (rx * dx + ux * dy) * s, p[1] - uy * dy * s, p[2] - (rz * dx + uz * dy) * s);
            return;
        }
        // облёт: глаз остаётся на том же расстоянии от точки, взгляд — поворачивается вместе с ним
        double yaw = p[3] + dx * k, pitch = Math.max(-89, Math.min(89, p[4] - dy * k));
        double[] a = turn(new double[] {pivot[0] - p[0], pivot[1] - p[1] - p[5], pivot[2] - p[2]}, p[3], p[4], yaw, pitch);
        ed.game.call("look", (float) yaw, (float) pitch);
        ed.game.call("move", pivot[0] - a[0], pivot[1] - a[1] - p[5], pivot[2] - a[2]);
    }

    private static double dist(double[] a, double[] b) {
        return Math.sqrt(Math.pow(a[0] - b[0], 2) + Math.pow(a[1] - b[1], 2) + Math.pow(a[2] - b[2], 2));
    }

    /** Вектор v, неподвижный относительно взгляда (yaw0, pitch0), — каким станет при взгляде (yaw1, pitch1). */
    static double[] turn(double[] v, double yaw0, double pitch0, double yaw1, double pitch1) {
        double[][] a = axes(yaw0, pitch0), b = axes(yaw1, pitch1);
        double[] r = new double[3];
        for (int i = 0; i < 3; i++) {
            double k = v[0] * a[i][0] + v[1] * a[i][1] + v[2] * a[i][2];
            for (int j = 0; j < 3; j++) r[j] += b[i][j] * k;
        }
        return r;
    }

    /** Вперёд, вправо, вверх. */
    private static double[][] axes(double yaw, double pitch) {
        double y = Math.toRadians(yaw), p = Math.toRadians(pitch), sy = Math.sin(y), cy = Math.cos(y), sp = Math.sin(p), cp = Math.cos(p);
        return new double[][] {{-sy * cp, -sp, cy * cp}, {-cy, 0, -sy}, {-sy * sp, cp, cy * sp}};
    }

    /** 20 раз в секунду, пока окно открыто. */
    void tick() {
        if (ed.tool instanceof Brush && held == TOOL) ((Brush) ed.tool).tick();
        if (!live()) return;
        double f = 0, r = 0, u = 0;
        if (g.focus.isEmpty() && !kit.ctrl()) {
            f = (keys.down("fwd") ? 1 : 0) - (keys.down("back") ? 1 : 0);
            r = (keys.down("right") ? 1 : 0) - (keys.down("left") ? 1 : 0);
            u = (keys.down("up") ? 1 : 0) - (keys.down("down") || held == LOOK && kit.shift() ? 1 : 0);
        }
        double[] p = ed.game.player(1);
        double[][] a = axes(p[3], ed.is("flat", false) ? 0 : p[4]);
        double s = ed.get("speed", 1) * 0.6, m = ed.get("glide", 30) / 100 * 0.95;
        vx = vx * m + (a[0][0] * f + a[1][0] * r) * s * (1 - m);
        vy = vy * m + (a[0][1] * f + u) * s * (1 - m);
        vz = vz * m + (a[0][2] * f + a[1][2] * r) * s * (1 - m);
        if (Math.abs(vx) + Math.abs(vy) + Math.abs(vz) < 0.002) vx = vy = vz = 0;
        ed.game.call("fly", vx, vy, vz);
    }

    // ---------- мышь ----------

    @Override
    public void click(int x, int y, int btn) {
        if (held != NONE) return;
        mx = startX = x;
        my = startY = y;
        g.mx = (double) x / g.sc;
        g.my = (double) y / g.sc;
        if (tabs.waiting != null) return;
        if (g.press(btn == 1)) {
            if (btn == 0 && g.drag != null) held = GUI;
            return;
        }
        if (panel(g.mx, g.my)) return;
        g.blur();
        view.point(x, y);
        hit = view.pick(x, y, far());
        if (btn == 1) {
            if (alt() && hit != null) {
                pivot = hit.p;
                grab(ORBIT);
            } else grab(LOOK);
            return;
        }
        if (btn == 2) {
            pivot = hit == null ? null : hit.p;
            grab(PAN);
            return;
        }
        if (btn != 0) return;
        int i = view.handle(x, y);
        if (i >= 0) {
            pulled = view.handles.get(i);
            pullFrom = view.along(pulled, x, y);
            pullAt = 0;
            view.hot = i;
            held = HANDLE;
            return;
        }
        if (ed.place != null) {
            held = PLACE;
            follow();
            return;
        }
        if (ed.tool instanceof Selects.Lasso) {
            ((Selects.Lasso) ed.tool).begin();
            ((Selects.Lasso) ed.tool).point(x, y);
            held = LASSO;
            return;
        }
        ed.tool.down(hit);
        held = TOOL;
    }

    private boolean alt() {
        return live() && (org.lwjgl.input.Keyboard.isKeyDown(56) || org.lwjgl.input.Keyboard.isKeyDown(184));
    }

    /** Кусок едет за мышью по миру; мимо мира — в двадцати блоках от глаз. */
    private void follow() {
        int[] p;
        if (hit != null) p = hit.next();
        else {
            double[] e = ed.eye;
            p = new int[] {(int) Math.floor(e[0] + e[3] * 20), (int) Math.floor(e[1] + e[4] * 20), (int) Math.floor(e[2] + e[5] * 20)};
        }
        Place q = ed.place;
        if (q.x != p[0] || q.y != p[1] || q.z != p[2]) {
            q.x = p[0];
            q.y = p[1];
            q.z = p[2];
            q.moved();
        }
    }

    @Override
    public void drag(int x, int y) {
        if (held == LOOK || held == ORBIT || held == PAN) return;
        mx = x;
        my = y;
        g.mx = (double) x / g.sc;
        g.my = (double) y / g.sc;
        if (held == GUI) {
            if (g.drag != null) g.drag.to(g.mx, g.my);
            return;
        }
        if (held == HANDLE) {
            int n = (int) Math.round(view.along(pulled, x, y) - pullFrom);
            if (n != pullAt && Math.abs(n) < 2000) {
                pulled.pull.accept(n - pullAt);
                pullAt = n;
            }
            return;
        }
        if (held == LASSO) {
            ((Selects.Lasso) ed.tool).point(x, y);
            return;
        }
        if (held != TOOL && held != PLACE) return;
        view.point(x, y);
        hit = view.pick(x, y, far());
        if (held == PLACE) follow();
        else ed.tool.move(hit);
    }

    @Override
    public void release(int x, int y) {
        int was = held;
        if (was == LOOK || was == ORBIT || was == PAN) {
            drop();
            if (was == PAN && moved < 5 && hit != null) {
                int b = ed.world().get(hit.x, hit.y, hit.z);
                if (kit.shift()) ed.palette.list.add(new Palette.One(b, 1));
                else ed.palette = Palette.of(b);
                ed.say("В палитре: " + Info.name(b), false);
            }
            return;
        }
        held = NONE;
        g.drag = null;
        if (was == TOOL || was == LASSO) ed.tool.up();
    }

    @Override
    public void wheel(int x, int y, int d) {
        d = d > 0 ? 1 : -1;
        if (held == LOOK) {
            ed.set("speed", Math.max(0.1, Math.min(20, Math.round(ed.get("speed", 1) * (d > 0 ? 1.25 : 0.8) * 100) / 100.0)));
            ed.say("Скорость " + Gui.show(ed.get("speed", 1)), false);
            return;
        }
        g.mx = (double) x / g.sc;
        g.my = (double) y / g.sc;
        if (g.roll(d)) return;
        if (!hidden && g.mx < LW + 4) lScroll = Math.max(0, Math.min(lMax, lScroll - d * 24));
        else if (!hidden && g.mx > uw - RW - 4) tabs.roll(d);
        else if (ed.place != null) {
            // колесо — дальше или ближе по тому направлению, куда смотришь
            int[] v = facing();
            ed.place.shift(v[0] * d, v[1] * d, v[2] * d);
        } else ed.tool.wheel(d);
    }

    /** Главная сторона взгляда. */
    int[] facing() {
        double[] e = ed.look;
        int i = Math.abs(e[4]) > 0.75 ? 1 : Math.abs(e[3]) > Math.abs(e[5]) ? 0 : 2;
        int[] r = new int[3];
        r[i] = e[3 + i] > 0 ? 1 : -1;
        return r;
    }

    // ---------- клавиши ----------

    @Override
    public void key(char c, int code) {
        if (tabs.key(code)) return;
        if (g.key(c, code)) return;
        if (kit.ctrl()) {
            switch (code) {
                case 44 -> ed.send(kit.shift() ? 3 : 2, (byte) 1);
                case 21 -> ed.send(3, (byte) 1);
                case 46 -> ed.copy(kit.shift());
                case 45 -> ed.cut();
                case 47 -> ed.paste(hit == null ? tabs.acts.at() : hit.next());
                case 32 -> ed.lift(false);
                case 50 -> ed.lift(true);
                case 30 -> {
                    if (!ed.sel.isEmpty()) ed.sel(Sel.box(ed.sel.box()), "replace");
                }
                default -> { }
            }
            return;
        }
        if (code == 1) {
            if (ed.place != null) ed.place = null;
            else if (ed.tool.cancel()) ed.say("Сброшено", false);
            else if (!ed.sel.isEmpty() && ed.tool.cat.equals(Selects.CAT)) ed.sel = new Sel();
            else kit.close(this);
            return;
        }
        if (keys.is("open", code)) {
            if (System.currentTimeMillis() - since > 300) kit.close(this);
        }
        else if (keys.is("ok", code) || code == 156) {
            if (ed.place != null) ed.confirm(kit.shift());
            else ed.tool.enter();
        } else if (code == 14 && ed.tool instanceof Points) ((Points) ed.tool).pop();
        else if (keys.is("del", code)) ed.erase();
        else if (keys.is("hide", code)) hidden = !hidden;
        else if (keys.is("swap", code)) ed.use(ed.last);
        else if (keys.is("rotate", code) && ed.place != null) ed.place.turn(Info.RIGHT);
        else if (keys.is("flip", code) && ed.place != null) ed.place.turn(Math.abs(ed.look[4]) > 0.75 ? Info.FLIP_Y : facing()[0] != 0 ? Info.FLIP_X : Info.FLIP_Z);
        else if (keys.is("fill", code)) tabs.acts.run(tabs.acts.find("Заполнить"));
        else if (keys.is("replace", code)) quickReplace();
        else if (keys.is("jump", code) && hit != null) {
            double[] p = ed.game.player(1);
            ed.teleport(new double[] {hit.p[0] - ed.look[3] * 8, hit.p[1] - ed.look[4] * 8 - (p[5]) + 0.5, hit.p[2] - ed.look[5] * 8, p[3], p[4]});
        } else if (keys.is("focus", code) && !ed.sel.isEmpty()) {
            int[] b = ed.sel.box();
            double r = Math.max(8, 1.2 * Math.sqrt(Math.pow(b[3] - b[0], 2) + Math.pow(b[4] - b[1], 2) + Math.pow(b[5] - b[2], 2)));
            double[] p = ed.game.player(1), e = ed.look;
            ed.teleport(new double[] {(b[0] + b[3]) / 2.0 - e[3] * r, (b[1] + b[4]) / 2.0 - e[4] * r - p[5], (b[2] + b[5]) / 2.0 - e[5] * r, p[3], p[4]});
        } else if (code >= 2 && code <= 10) hotbar(code - 2, kit.shift());
        else nudge(code);
    }

    /** Цифра — блок из хотбара в палитру. */
    private void hotbar(int i, boolean add) {
        int[] b = ed.game.call("hotbar");
        int s = b[i * 3] < 0 ? -1 : ed.game.block(b[i * 3], b[i * 3 + 1]);
        if (s < 0) {
            ed.say("В этой ячейке не блок", false);
            return;
        }
        if (add) ed.palette.list.add(new Palette.One(s, 1));
        else ed.palette = Palette.of(s);
        ed.say("В палитре: " + Info.name(s), false);
    }

    private void quickReplace() {
        if (hit == null || ed.none()) return;
        int b = ed.world().get(hit.x, hit.y, hit.z);
        ed.commit(Ops.replace(ed.world(), ed.sel, Palette.of(b & ~15), ed.palette, true, ed.seed()), "Заменить: " + Info.name(b));
    }

    private void nudge(int code) {
        int[] v = null;
        double[] e = ed.look;
        int fx = Math.abs(e[3]) > Math.abs(e[5]) ? e[3] > 0 ? 1 : -1 : 0, fz = fx == 0 ? e[5] > 0 ? 1 : -1 : 0;
        if (code == 200) v = new int[] {fx, 0, fz};
        else if (code == 208) v = new int[] {-fx, 0, -fz};
        else if (code == 203) v = new int[] {fz, 0, -fx};
        else if (code == 205) v = new int[] {-fz, 0, fx};
        else if (code == 201) v = new int[] {0, 1, 0};
        else if (code == 209) v = new int[] {0, -1, 0};
        if (v == null) return;
        int k = kit.shift() ? 5 : 1;
        if (ed.place != null) ed.place.shift(v[0] * k, v[1] * k, v[2] * k);
        else if (!ed.sel.isEmpty()) ed.sel = ed.sel.shifted(v[0] * k, v[1] * k, v[2] * k);
    }

    @Override
    public void close() {
        if (held == TOOL) ed.tool.up();
        drop();
        g.blur();
        g.drag = null;
        vx = vy = vz = 0;
        ed.save();
    }

    /** Чтобы список блоков для цветов был один на всех. */
    static List<Integer> states(List<int[]> l) {
        List<Integer> r = new ArrayList<>();
        for (int[] q : l) r.add(q[0]);
        return r;
    }
}
