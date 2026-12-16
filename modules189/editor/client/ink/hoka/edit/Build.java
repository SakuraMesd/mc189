package ink.hoka.edit;

import mc189.loader.HoBuild;
import mc189.loader.Kit;
import org.lwjgl.input.Mouse;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Стройка прямо в игре, без окна: дальняя рука, быстрая установка, бульдозер… и инструменты строителя (перенос, копия, ряд, размазать). */
final class Build {
    /** {ключ, название, что делает} */
    static final String[][] CAPS = {
            {"c.far", "Дальняя рука", "Ломать и ставить далеко: до предела, который выбран ниже"},
            {"c.replace", "Замена", "Правая кнопка меняет блок на тот, что в руке"},
            {"c.keep", "Замена с поворотом", "При замене ступеньки и брёвна остаются повёрнуты так же"},
            {"c.fast", "Быстрая стройка", "Держи правую кнопку и веди — блоки ложатся подряд, в одной плоскости"},
            {"c.angel", "Ставить в воздухе", "Блок встаёт перед тобой, даже если не на что опереться"},
            {"c.dozer", "Бульдозер", "Держи левую кнопку — блоки ломаются очень быстро"},
            {"c.tinker", "Крутить рукой", "Правой кнопкой пустой рукой: следующий вид блока; с Shift — поворот"},
            {"c.noclip", "Сквозь блоки", "В полёте проходить через стены"},
    };
    static final String[][] TOOLS = {
            {"", "Обычная рука", "Без инструмента"},
            {"move", "Двигать", "Выдели два угла левой, крути колесо — кусок едет, правая — поставить"},
            {"clone", "Копия", "То же, но прежнее остаётся на месте"},
            {"stack", "Ряд копий", "Колесо — сколько раз повторить в сторону взгляда"},
            {"smear", "Размазать", "Колесо — протянуть выделенное след в след"},
            {"extrude", "Вытянуть", "Левая — вытянуть грань, правая — вдавить, колесо — насколько"},
            {"erase", "Стереть", "Два угла левой, правая — удалить; средняя — удалить всё связанное"},
            {"sym", "Симметрия", "Левая — поставить середину, колесо — сдвинуть, правая — включить ось по взгляду, средняя — по кругу"},
    };
    private static final Set<Integer> USED = new HashSet<>(Arrays.asList(23, 25, 26, 54, 58, 61, 62, 64, 69, 71, 77, 84, 92, 93, 94, 96, 107, 116, 117, 118, 120, 122, 130, 131, 137, 138, 143, 145, 146, 149, 150, 151, 154, 158, 178, 183, 184, 185, 186, 187, 193, 194, 195, 196, 197));

    private final Kit kit;
    private final Editor ed;
    private final View view;
    private final Keys keys;
    String tool = "";
    private int[] a;
    private int[] dir;
    private int times;
    private Cells row;
    private int group;
    private int layer = Integer.MIN_VALUE, axis;
    private boolean right, left;
    private Tool.Hit hit;
    /** выключатель «сквозь блоки» включили мы */
    private boolean clip;
    private int ticks;
    boolean hooks;

    Build(Kit k, Editor e, View v, Keys ks) {
        kit = k;
        ed = e;
        view = v;
        keys = ks;
    }

    boolean on(String cap) {
        return ed.is(cap, false);
    }

    /** Разрешено ли строить прямо сейчас. */
    boolean may() {
        return hooks && ed.can && ed.game.ready() && (Boolean) ed.game.call("creative");
    }

    private double reach() {
        return on("c.far") ? ed.get("reach", 128) : 5;
    }

    /** Есть ли чему работать в мире: иначе не тратить кадр. */
    boolean busy() {
        if (!tool.isEmpty() || ed.sym.on || ed.place != null || ed.clip != null) return true;
        for (String[] c : CAPS) if (on(c[0])) return true;
        return false;
    }

    void use(String t) {
        reset();
        tool = t;
    }

    void reset() {
        a = null;
        row = null;
        times = 0;
        dir = null;
        ed.place = null;
    }

    // ---------- каждый кадр и тик ----------

    Tool.Hit aim() {
        double[] e = ed.look;
        System.arraycopy(e, 0, ed.eye, 0, 6);
        double r = tool.isEmpty() ? reach() : Math.max(64, reach());
        return hit = Editor.ray(ed.world(), e, new double[] {e[3], e[4], e[5]}, r, false);
    }

    private boolean near() {
        double[] e = ed.look;
        return hit != null && Math.sqrt(Math.pow(hit.p[0] - e[0], 2) + Math.pow(hit.p[1] - e[1], 2) + Math.pow(hit.p[2] - e[2], 2)) <= 4.5;
    }

    Cells ghost() {
        return may() ? row : null;
    }

    void lines(List<double[]> l) {
        if (!may()) return;
        aim();
        boolean far = on("c.far") || on("c.fast") || on("c.dozer") || on("c.replace");
        if (!tool.isEmpty() && !tool.equals("extrude") || far && hit != null && !near()) if (hit != null) Tool.cell(l, hit.x, hit.y, hit.z, 0x2EE6FF);
        if (tool.equals("extrude")) {
            Tool t = ed.find("extrude");
            t.hover(hit);
            t.lines(l);
        }
        if (a != null) {
            int[] b = hit == null ? a : new int[] {hit.x, hit.y, hit.z};
            int[] q = Selects.norm(a, b);
            Tool.boxLines(l, q[0] - 0.01, q[1] - 0.01, q[2] - 0.01, q[3] + 1.01, q[4] + 1.01, q[5] + 1.01, 0xFFD65A);
        }
    }

    void tick(boolean window) {
        boolean go = may();
        boolean want = ed.can && ed.game.ready() && (window ? ed.is("noclip", true) : go && on("c.noclip"));
        if (want && !HoBuild.active) {
            ed.game.call("noclip", true);
            clip = true;
        } else if (!want && clip) {
            ed.game.call("noclip", false);
            clip = false;
        }
        if (go && ++ticks % 10 == 0 && (ed.get("fly", 1) != 1 || ed.is("flew", false))) {
            ed.set("flew", ed.get("fly", 1) != 1);
            ed.game.call("flySpeed", (float) ed.get("fly", 1));
        }
        if (window || !go || kit.busy() || kit.current() != null) {
            left = right = false;
            return;
        }
        boolean l = Mouse.isButtonDown(0), r = Mouse.isButtonDown(1);
        if (!l) left = false;
        if (!r) right = false;
        if (tool.isEmpty() && left && on("c.dozer")) for (int i = 0; i < 3; i++) if (aim() != null) smash(group);
        if (tool.isEmpty() && right && on("c.fast") && aim() != null) put(true);
    }

    void off() {
        if (clip) ed.game.call("noclip", false);
        clip = false;
        if (ed.is("flew", false) && ed.game.ready()) ed.game.call("flySpeed", 1f);
    }

    // ---------- кнопки: true — забрали у игры ----------

    boolean left() {
        if (!may()) return false;
        aim();
        if (!tool.isEmpty()) {
            click();
            return true;
        }
        if (hit == null || ed.game.<Boolean>call("entity")) return false;
        if (!on("c.dozer") && !ed.sym.active() && near()) return false;
        if (!on("c.dozer") && !on("c.far") && !ed.sym.active()) return false;
        left = true;
        group = ed.group();
        smash(group);
        return true;
    }

    /** Держат левую: копать обычным способом нельзя, если блок ломаем мы. */
    boolean hold() {
        if (!may()) return false;
        if (!tool.isEmpty() || left) return true;
        return on("c.far") && hit != null && !near();
    }

    private void smash(int g) {
        int b = ed.world().get(hit.x, hit.y, hit.z);
        Cells c = new Cells();
        c.put(hit.x, hit.y, hit.z, 0);
        if (ed.commit(c, "Сломать", g)) ed.game.call("sound", b, true);
    }

    boolean right() {
        if (!may()) return false;
        aim();
        if (!tool.isEmpty()) {
            confirm();
            return true;
        }
        if (ed.game.<Boolean>call("entity")) return false;
        if (right && on("c.fast")) return true; // дальше ставит tick
        int[] it = ed.game.call("held");
        if (it == null) {
            if (!on("c.tinker") || hit == null) return false;
            tinker();
            return true;
        }
        if (ed.game.block(it[0], it[1]) < 0) return false;
        boolean mine = on("c.fast") || on("c.replace") || ed.sym.active();
        if (hit != null && near()) {
            if (!mine) return false;
            if (!on("c.replace") && !kit.shift() && USED.contains(ed.world().get(hit.x, hit.y, hit.z) >> 4)) return false;
        } else if (hit == null ? !on("c.angel") : !mine && !on("c.far")) return false;
        group = ed.group();
        right = true;
        layer = Integer.MIN_VALUE;
        put(false);
        return true;
    }

    /** Поставить блок из руки. more — продолжение ведения: только в той же плоскости. */
    private void put(boolean more) {
        int[] it = ed.game.call("held");
        if (it == null) return;
        int[] p;
        int side = 1;
        float[] f = {0.5f, 0, 0.5f};
        boolean swap = on("c.replace") && hit != null;
        double[] e = ed.look;
        if (hit == null) {
            p = new int[] {(int) Math.floor(e[0] + e[3] * 4), (int) Math.floor(e[1] + e[4] * 4), (int) Math.floor(e[2] + e[5] * 4)};
        } else {
            side = hit.side;
            p = swap ? new int[] {hit.x, hit.y, hit.z} : hit.next();
            for (int i = 0; i < 3; i++) f[i] = (float) Math.max(0, Math.min(1, hit.p[i] - (i == 0 ? hit.x : i == 1 ? hit.y : hit.z)));
            // по траве и снегу — вместо них
            int b = ed.world().get(hit.x, hit.y, hit.z);
            if (!swap && !Info.solid(b) && (b >> 4 == 31 || b >> 4 == 32 || b >> 4 == 78 || b >> 4 == 106)) p = new int[] {hit.x, hit.y, hit.z};
        }
        int ax = side >> 1 == 0 ? 1 : side >> 1 == 1 ? 2 : 0;
        if (!more) {
            axis = ax;
            layer = p[ax];
        } else if (p[axis] != layer) return;
        int was = ed.world().get(p[0], p[1], p[2]);
        if (!swap && Info.solid(was)) return;
        int b = ed.game.call("placed", it[0], it[1], p[0], p[1], p[2], side, f[0], f[1], f[2]);
        if (b < 0) return;
        if (swap && on("c.keep")) b = b & ~15 | was & 15;
        if (was == b || !swap && !clip && Info.solid(b) && inside(p)) return;
        Cells c = new Cells();
        c.put(p[0], p[1], p[2], b);
        // двери и кровати — из двух половин
        int id = b >> 4;
        if (!swap && (id == 64 || id == 71 || id >= 193 && id <= 197)) {
            int[] d = {1, 2, 3, 0};
            double yaw = Math.toDegrees(Math.atan2(-e[3], e[5]));
            c.put(p[0], p[1], p[2], id << 4 | d[(int) Math.floor(yaw * 4 / 360 + 0.5) & 3]);
            c.put(p[0], p[1] + 1, p[2], id << 4 | 8);
        } else if (!swap && id == 175) c.put(p[0], p[1] + 1, p[2], id << 4 | 8);
        if (ed.commit(c, swap ? "Заменить" : "Поставить", group)) ed.game.call("sound", b, false);
    }

    private boolean inside(int[] p) {
        double[] q = ed.game.player(1);
        return p[0] + 1 > q[0] - 0.3 && p[0] < q[0] + 0.3 && p[2] + 1 > q[2] - 0.3 && p[2] < q[2] + 0.3 && p[1] + 1 > q[1] + 0.01 && p[1] < q[1] + 1.8;
    }

    private void tinker() {
        int b = ed.world().get(hit.x, hit.y, hit.z), v = b;
        if (kit.shift()) v = Info.turn(Info.RIGHT, b);
        else for (int i = 0; i < 15; i++) {
            v = v & ~15 | v + 1 & 15;
            if (ed.game.<Boolean>call("known", v)) break;
        }
        Cells c = new Cells();
        c.put(hit.x, hit.y, hit.z, v);
        if (v != b && ed.commit(c, "Вид блока", ed.group())) ed.said = Info.name(v) + ", вид " + (v & 15);
    }

    /** Средняя кнопка. */
    boolean middle() {
        if (!may()) return false;
        aim();
        if (tool.equals("sym")) {
            ed.sym.turn = ed.sym.turn == 0 ? 4 : ed.sym.turn == 4 ? 2 : 0;
            return true;
        }
        if (!tool.isEmpty() && !tool.equals("extrude")) {
            if (hit == null) return true;
            Sel s = Ops.magic(ed.world(), hit.x, hit.y, hit.z, "solid", 200_000, true, 128);
            if (kit.shift()) s = ed.sel.with("add", s);
            reset();
            ed.sel = s;
            if (tool.equals("erase") && !kit.shift()) ed.erase();
            else ed.say("Выделено блоков: " + Editor.num(s.count), false);
            return true;
        }
        if (hit == null || near()) return false;
        int[] i = ed.game.item(ed.world().get(hit.x, hit.y, hit.z));
        if (i != null) ed.game.call("pick", i[0], i[1]);
        return true;
    }

    /** Колесо: true — забрали. */
    boolean wheel(int d) {
        if (!may()) return false;
        d = d > 0 ? 1 : -1;
        if (kit.ctrl()) {
            ed.set("fly", Math.max(0.2, Math.min(10, Math.round(ed.get("fly", 1) * (d > 0 ? 1.25 : 0.8) * 100) / 100.0)));
            ed.say("Скорость полёта " + Gui.show(ed.get("fly", 1)), false);
            ticks = 9;
            return true;
        }
        if (tool.isEmpty()) return false;
        if (tool.equals("extrude")) return ed.find("extrude").wheel(d);
        int[] v = facing();
        if (tool.equals("sym")) {
            ed.sym.cx += v[0] * d;
            ed.sym.cy += v[1] * d;
            ed.sym.cz += v[2] * d;
            return true;
        }
        if (ed.sel.isEmpty() || tool.equals("erase")) return false;
        if (tool.equals("move") || tool.equals("clone")) {
            if (ed.place == null) ed.lift(tool.equals("move"));
            if (ed.place != null) ed.place.shift(v[0] * d, v[1] * d, v[2] * d);
            return true;
        }
        if (dir == null) {
            dir = d > 0 ? v : new int[] {-v[0], -v[1], -v[2]};
            times = 1;
        } else {
            int k = dir[0] * v[0] + dir[1] * v[1] + dir[2] * v[2];
            if (k == 0) {
                dir = d > 0 ? v : new int[] {-v[0], -v[1], -v[2]};
                times = 1;
            } else times += k * d;
        }
        if (times <= 0) {
            dir = null;
            row = null;
            return true;
        }
        rebuild();
        return true;
    }

    private void rebuild() {
        int[] b = ed.sel.box();
        int[] s = tool.equals("stack") ? new int[] {b[3] - b[0] + 1, b[4] - b[1] + 1, b[5] - b[2] + 1} : new int[] {1, 1, 1};
        try {
            row = Ops.stack(ed.world(), ed.sel, dir[0] * s[0], dir[1] * s[1], dir[2] * s[2], times, false, false);
        } catch (Ops.TooBig e) {
            times--;
            ed.say(e.getMessage(), true);
        }
    }

    private int[] facing() {
        double[] e = ed.look;
        int i = Math.abs(e[4]) > 0.75 ? 1 : Math.abs(e[3]) > Math.abs(e[5]) ? 0 : 2;
        int[] r = new int[3];
        r[i] = e[3 + i] > 0 ? 1 : -1;
        return r;
    }

    private void click() {
        if (hit == null) return;
        if (tool.equals("sym")) {
            ed.sym.at(hit.x, hit.y, hit.z);
            if (!ed.sym.x && !ed.sym.y && !ed.sym.z && ed.sym.turn == 0) ed.sym.x = true;
            return;
        }
        if (tool.equals("extrude")) {
            extrude("out");
            return;
        }
        if (a == null) {
            reset();
            ed.sel = new Sel();
            a = new int[] {hit.x, hit.y, hit.z};
        } else {
            int[] q = Selects.norm(a, new int[] {hit.x, hit.y, hit.z});
            a = null;
            if (Sel.volume(q) > Sel.MAX) ed.say("Слишком большая область", true);
            else ed.sel = Sel.box(q);
        }
    }

    private void extrude(String way) {
        Tool t = ed.find("extrude");
        for (Opt o : t.opts) if (o.key.equals("way")) o.text = way;
        t.down(hit);
    }

    private void confirm() {
        switch (tool) {
            case "sym" -> {
                int[] v = facing();
                if (!ed.sym.on) ed.sym.on = true;
                else if (v[0] != 0) ed.sym.x = !ed.sym.x;
                else if (v[1] != 0) ed.sym.y = !ed.sym.y;
                else ed.sym.z = !ed.sym.z;
            }
            case "extrude" -> {
                if (hit != null) extrude("in");
            }
            case "erase" -> ed.erase();
            case "stack", "smear" -> {
                if (row == null) return;
                ed.commit(row, TOOLS[tool.equals("stack") ? 3 : 4][1]);
                row = null;
                dir = null;
                times = 0;
            }
            default -> {
                if (ed.place != null) ed.confirm(false);
                else if (!ed.sel.isEmpty() && hit != null) {
                    ed.lift(tool.equals("move"));
                    int[] p = hit.next();
                    ed.place.x = p[0];
                    ed.place.y = p[1];
                    ed.place.z = p[2];
                    ed.place.moved();
                }
            }
        }
    }

    // ---------- клавиши в игре ----------

    void key(String id) {
        if (!may()) return;
        switch (id) {
            case "cancel" -> {
                if (tool.equals("sym") && ed.sym.on) ed.sym.on = false;
                else if (a != null || row != null || ed.place != null) reset();
                else if (!ed.sel.isEmpty()) ed.sel = new Sel();
                else tool = "";
            }
            case "gdelete" -> {
                if (!ed.sel.isEmpty()) ed.erase();
            }
            case "gundo" -> {
                if (kit.ctrl()) ed.send(kit.shift() ? 3 : 2, (byte) 1);
            }
            case "gredo" -> {
                if (kit.ctrl()) ed.send(3, (byte) 1);
            }
            case "gcopy" -> {
                if (kit.ctrl() && !ed.sel.isEmpty()) ed.copy(false);
            }
            case "gpaste" -> {
                if (!kit.ctrl() || ed.clip == null || aim() == null) return;
                if (!tool.equals("move") && !tool.equals("clone")) use("clone");
                ed.paste(hit.next());
            }
            case "rotate" -> {
                if (ed.place != null) ed.place.turn(Info.RIGHT);
            }
            case "flip" -> {
                int[] v = facing();
                if (ed.place != null) ed.place.turn(v[1] != 0 ? Info.FLIP_Y : v[0] != 0 ? Info.FLIP_X : Info.FLIP_Z);
            }
            default -> { }
        }
    }

    // ---------- подписи на экране ----------

    void hud(int w, int h) throws Exception {
        if (!may()) return;
        List<String> l = new ArrayList<>();
        if (!tool.isEmpty()) {
            for (String[] t : TOOLS) if (t[0].equals(tool)) {
                l.add(t[1] + (times > 0 ? " × " + times : ""));
                l.add(state());
            }
        }
        StringBuilder s = new StringBuilder();
        for (String[] c : CAPS) if (on(c[0]) && !c[0].equals("c.keep")) s.append(s.length() == 0 ? "" : " · ").append(c[1]);
        if (ed.sym.active() && !tool.equals("sym")) s.append(s.length() == 0 ? "" : " · ").append("Симметрия");
        if (s.length() > 0) l.add(s.toString());
        boolean msg = System.currentTimeMillis() < ed.saidTill && !ed.said.isEmpty();
        if (l.isEmpty() && !msg) return;
        int sc = kit.scale(h);
        kit.begin(sc);
        try {
            double cx = w / 2.0 / sc, y = 6;
            for (int i = 0; i < l.size(); i++) {
                String t = l.get(i);
                int tw = kit.width(t);
                kit.rect(cx - tw / 2.0 - 4, y - 2, tw + 8, 12, 0x90101838);
                kit.text(t, cx - tw / 2.0, y, i == 0 && !tool.isEmpty() ? Gui.GOLD : i == l.size() - 1 && s.length() > 0 ? Gui.SOFT : Gui.W);
                y += 13;
            }
            if (msg) {
                int tw = kit.width(ed.said);
                y = (double) h / sc - 66;
                kit.rect(cx - tw / 2.0 - 4, y - 2, tw + 8, 12, 0x90101838);
                kit.text(ed.said, cx - tw / 2.0, y, ed.saidBad ? 0xFF8A8A : Gui.W);
            }
        } finally {
            kit.end();
        }
    }

    private String state() {
        String no = ". " + Keys.name(keys.code("cancel")) + " — сбросить";
        if (tool.equals("sym")) return "Левая — середина, колесо — сдвинуть, правая — ось, средняя — по кругу" + no;
        if (tool.equals("extrude")) return "Левая — вытянуть, правая — вдавить, колесо — насколько: " + ed.find("extrude").opts.get(1).i();
        if (a != null) return "Левая — второй угол" + no;
        if (ed.sel.isEmpty()) return "Левая — первый угол, средняя — всё связанное";
        if (tool.equals("erase")) return "Правая — удалить" + no;
        if (ed.place != null) return "Колесо — двигать, " + Keys.name(keys.code("rotate")) + " — повернуть, " + Keys.name(keys.code("flip")) + " — отразить, правая — поставить" + no;
        if (row != null) return "Правая — построить, колесо — больше или меньше" + no;
        return tool.equals("stack") || tool.equals("smear") ? "Колесо — в сторону взгляда" + no : "Колесо — двигать, правая — перенести сюда" + no;
    }
}
