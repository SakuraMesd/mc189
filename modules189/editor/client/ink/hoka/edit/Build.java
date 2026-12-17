package ink.hoka.edit;

import mc189.loader.HoBuild;
import mc189.loader.Kit;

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
            {"c.replace", "Замена", "Правая кнопка меняет блок на тот, что в руке; держи и веди — меняет всё по пути"},
            {"c.keep", "Замена с поворотом", "При замене ступеньки и брёвна остаются повёрнуты так же"},
            {"c.fast", "Быстрая стройка", "Держи правую и веди — блок на каждую грань по пути; лети с зажатой — ряд тянется за тобой"},
            {"c.angel", "Ставить в воздухе", "Блок встаёт перед тобой, даже если не на что опереться"},
            {"c.dozer", "Бульдозер", "Держи левую кнопку — ломает всё быстрее, потом всё, по чему ведёшь"},
            {"c.tinker", "Крутить рукой", "Правой кнопкой пустой рукой: следующий вид блока; с Shift — поворот"},
            {"c.noclip", "Сквозь блоки", "В полёте проходить через стены"},
    };
    static final String[][] TOOLS = {
            {"", "Обычная рука", "Без инструмента"},
            {"move", "Двигать", "Левая — первый угол, правая — второй; колесо — везти, правая — поставить, левая — отмена"},
            {"clone", "Копия", "То же, но прежнее остаётся: поставил — крути дальше и ставь ещё"},
            {"stack", "Ряд копий", "Два угла, потом колесо — сколько раз повторить в сторону взгляда; можно в две и три стороны"},
            {"smear", "Размазать", "Два угла, потом колесо — протянуть выделенное след в след"},
            {"extrude", "Вытянуть", "Правая — вырастить грань, левая — срезать, колесо — насколько"},
            {"erase", "Стереть", "Два угла и Delete; правая без угла — удалить всё связанное"},
            {"sym", "Симметрия", "Левая — поставить середину, колесо — сдвинуть, правая — включить ось по взгляду, средняя — по кругу"},
    };
    private static final Set<Integer> USED = new HashSet<>(Arrays.asList(23, 25, 26, 54, 58, 61, 62, 64, 69, 71, 77, 84, 92, 93, 94, 96, 107, 116, 117, 118, 120, 122, 130, 131, 137, 138, 143, 145, 146, 149, 150, 151, 154, 158, 178, 183, 184, 185, 186, 187, 193, 194, 195, 196, 197));

    private final Kit kit;
    private final Editor ed;
    private final View view;
    private final Keys keys;
    String tool = "";
    /** последний инструмент: к нему возвращает колесо за край хотбара */
    private String past = "";
    /** вставка из буфера: поставил или отменил — вернуться к инструменту back */
    private boolean once;
    private String back = "";
    /** копия уже стоит: правая не повторит, пока её не сдвинули */
    private boolean done;
    /** углы выделения: левая — первый, правая — второй */
    private int[] a, b;
    /** сколько раз повторить по осям (ряд копий) или куда протянуть (размазать) */
    private int[] count;
    private Cells row;
    private int group;
    /** кнопку забрали мы: игра зовёт обработчик и второй раз за то же нажатие, и каждый тик, пока держат */
    private boolean right, left;
    /** этим нажатием ломаем; этим — ставим */
    private boolean dig, lay;
    /** тиков до следующего блока; разгон бульдозера 0…10 */
    private int digWait, layWait, warm;
    private int slot = -1;
    private final Stroke stroke = new Stroke(), broom = new Stroke();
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
        once = false;
        tool = t;
        if (!t.isEmpty()) past = t;
        if (t.equals("extrude")) ed.find(t).opts.get(1).num(1);
        slot = -1;
    }

    /** Бросить начатое; выделение остаётся. */
    void reset() {
        a = b = null;
        row = null;
        count = null;
        done = false;
        ed.place = null;
        if (once) {
            once = false;
            tool = back;
        }
    }

    /** Закончить: и начатое, и выделение. */
    private void end() {
        boolean p = once;
        reset();
        if (!p) ed.sel = new Sel();
    }

    /** Есть что отменить: кусок на весу, ряд, углы. */
    private boolean pending() {
        return ed.place != null || row != null || a != null;
    }

    /** Выделение могло прийти из окна: продолжить с его углов. */
    private void corners() {
        int[] q = ed.sel.solid;
        if (a != null || q == null) return;
        a = new int[] {q[0], q[1], q[2]};
        b = new int[] {q[3], q[4], q[5]};
    }

    private void box() {
        if (a == null || b == null) {
            ed.sel = new Sel();
            return;
        }
        int[] q = Selects.norm(a, b);
        if (Sel.volume(q) > Sel.MAX) {
            b = null;
            ed.say("Слишком большая область", true);
        } else ed.sel = Sel.box(q);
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
        if (a != null && b == null) {
            int[] q = Selects.norm(a, hit == null ? a : new int[] {hit.x, hit.y, hit.z});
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
        boolean l = go && ed.game.<Boolean>call("pressed", false), r = go && ed.game.<Boolean>call("pressed", true);
        stroke.tick();
        if (!l) {
            left = dig = false;
            warm = Math.max(0, warm - 1);
        }
        if (!r) right = lay = false;
        if (window || !go || kit.busy() || kit.current() != null) {
            dig = lay = false; // left и right — пока кнопку не отпустят
            return;
        }
        int now = ed.game.<Integer>call("current");
        if (!tool.isEmpty() && slot >= 0 && now != slot && ed.place == null && row == null) {
            if (a != null) ed.sel = new Sel(); // выделяли рукой — убрать вместе с инструментом
            use("");
        }
        slot = now;
        if (!tool.isEmpty()) return;
        // вёл обычной рукой вблизи и увёл вдаль — дальше ломаем мы
        if (l && !left && on("c.far") && aim() != null && !near() && !ed.game.<Boolean>call("entity")) {
            left = dig = true;
            group = ed.group();
            digWait = 0;
            broom.press();
        }
        if (dig) {
            boolean dozer = on("c.dozer");
            if (dozer) warm = Math.min(10, warm + 1);
            if (--digWait <= 0) {
                digWait = dozer ? 5 - warm / 2 : 5;
                if (!dozer || warm < 10) broom.press(); // ещё не разогнались: только под прицелом
                smash();
            }
        }
        if (lay) {
            if (on("c.replace") || on("c.fast")) put(false);
            else if (--layWait <= 0) {
                layWait = Stroke.FRESH - 1;
                put(true);
            }
        }
    }

    void off() {
        if (clip) ed.game.call("noclip", false);
        clip = false;
        if (ed.is("flew", false) && ed.game.ready()) ed.game.call("flySpeed", 1f);
    }

    // ---------- кнопки: true — забрали у игры ----------

    boolean left() {
        if (!may()) return false;
        left = false;
        aim();
        if (!tool.isEmpty()) {
            left = true;
            click();
            return true;
        }
        if (hit == null || ed.game.<Boolean>call("entity")) return false;
        if (!on("c.dozer") && !ed.sym.active() && (near() || !on("c.far"))) return false;
        left = dig = true;
        group = ed.group();
        digWait = on("c.dozer") ? 6 - warm / 2 : 6; // с нынешним тиком
        broom.press();
        smash();
        return true;
    }

    /** Держат левую: копать обычным способом нельзя, если нажатие забрали мы. */
    boolean hold() {
        if (!may()) return false;
        if (!tool.isEmpty() || left) return true;
        return on("c.far") && hit != null && !near();
    }

    private void smash() {
        World w = ed.world(); // лучи — по миру до этого тика: иначе пробурили бы вглубь
        Cells c = new Cells();
        int[] first = {-1};
        Stroke.Act act = h -> {
            if (first[0] < 0) first[0] = w.get(h.x, h.y, h.z);
            c.put(h.x, h.y, h.z, 0);
            return new int[] {h.x, h.y, h.z};
        };
        // полосой — только вблизи: сквозь пробитую дыру не снести то, что далеко за ней; вдали — ровно под прицелом
        if (!broom.go(w, ed.look, Math.min(16, reach()), 0, false, act) && reach() > 16) new Stroke().go(w, ed.look, reach(), 0, false, act);
        if (!c.isEmpty() && ed.commit(c, "Сломать", group)) {
            ed.game.call("sound", first[0], true);
            ed.game.call("swing");
        }
    }

    boolean right() {
        if (!may()) return false;
        if (right) return true; // то же нажатие: дальше — tick
        aim();
        if (!tool.isEmpty()) {
            right = true;
            confirm();
            return true;
        }
        if (ed.game.<Boolean>call("entity")) return false;
        int[] it = ed.game.call("held");
        if (it == null) {
            if (!on("c.tinker") || hit == null) return false;
            right = true;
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
        right = lay = true;
        layWait = Stroke.FRESH;
        stroke.press();
        put(true);
        return true;
    }

    /** Поставить или заменить всё от прошлого взгляда до нынешнего; one — только под прицелом. */
    private void put(boolean one) {
        int[] it = ed.game.call("held");
        if (it == null || ed.game.block(it[0], it[1]) < 0) return;
        boolean swap = on("c.replace");
        if (one) stroke.press();
        Cells c = new Cells();
        World w = c.over(ed.world());
        // по пустому месту и «Замена» ставит, если можно ставить в воздухе
        stroke.go(w, ed.look, reach(), on("c.angel") ? Math.min(5, reach()) : 0, !swap, h -> {
            int v = w.get(h.x, h.y, h.z);
            return lay(h, swap && !Info.air(v) && !Info.liquid(v), one, it, c, w);
        });
        if (c.isEmpty()) return;
        int[] s = {0};
        c.each((x, y, z, v) -> s[0] = v);
        if (ed.commit(c, swap ? "Заменить" : "Поставить", group)) {
            ed.game.call("sound", s[0], false);
            ed.game.call("swing");
        }
    }

    /** Блок из руки на эту грань: куда лёг; null — нельзя. */
    private int[] lay(Tool.Hit h, boolean swap, boolean one, int[] it, Cells c, World w) {
        int old = w.get(h.x, h.y, h.z);
        // ведём мимо сундука или двери — не облеплять
        if (!swap && !one && !kit.shift() && USED.contains(old >> 4)) return null;
        int[] p = swap ? new int[] {h.x, h.y, h.z} : h.next();
        // по траве и снегу — вместо них
        if (!swap && !Info.solid(old) && (old >> 4 == 31 || old >> 4 == 32 || old >> 4 == 78 || old >> 4 == 106)) p = new int[] {h.x, h.y, h.z};
        float[] f = new float[3];
        for (int i = 0; i < 3; i++) f[i] = (float) Math.max(0, Math.min(1, h.p[i] - (i == 0 ? h.x : i == 1 ? h.y : h.z)));
        int was = w.get(p[0], p[1], p[2]);
        if (!swap && Info.solid(was)) return null;
        int b = ed.game.call("placed", it[0], it[1], p[0], p[1], p[2], h.side, f[0], f[1], f[2]);
        if (b < 0) return null;
        if (swap && on("c.keep")) b = b & ~15 | was & 15;
        if (was == b || !swap && !clip && Info.solid(b) && inside(p)) return null;
        c.put(p[0], p[1], p[2], b);
        // двери и высокие растения — из двух половин
        int id = b >> 4;
        if (!swap && (id == 64 || id == 71 || id >= 193 && id <= 197)) {
            double[] e = ed.look;
            int[] d = {1, 2, 3, 0};
            double yaw = Math.toDegrees(Math.atan2(-e[3], e[5]));
            c.put(p[0], p[1], p[2], id << 4 | d[(int) Math.floor(yaw * 4 / 360 + 0.5) & 3]);
            c.put(p[0], p[1] + 1, p[2], id << 4 | 8);
        } else if (!swap && id == 175) c.put(p[0], p[1] + 1, p[2], id << 4 | 8);
        return p;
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
        if (tool.equals("extrude")) return true;
        if (!tool.isEmpty()) {
            if (ed.place != null) {
                if (hit != null) sit(ed.place, hit);
                else {
                    double[] e = ed.game.player(1);
                    sit(ed.place, new Tool.Hit((int) Math.floor(e[0]), (int) Math.floor(e[1]) - 1, (int) Math.floor(e[2]), 1, null));
                }
                done = false;
                return true;
            }
            if (hit == null) return true;
            if (row != null) {
                reach(hit);
                return true;
            }
            corners();
            if (kit.ctrl()) {
                Sel s = Ops.magic(ed.world(), hit.x, hit.y, hit.z, "solid", 200_000, true, 128);
                ed.sel = ed.sel.with("add", s);
                a = b = null;
                ed.say("Выделено блоков: " + Editor.num(ed.sel.count), false);
                return true;
            }
            int[] p = {hit.x, hit.y, hit.z};
            if (a == null) a = p;
            else if (b == null) b = p;
            else {
                int[] q = Selects.norm(a, b);
                Cells.grow(q, p[0], p[1], p[2]);
                a = new int[] {q[0], q[1], q[2]};
                b = new int[] {q[3], q[4], q[5]};
            }
            box();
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
        if (tool.isEmpty()) {
            // за край хотбара — к инструменту, который брали последним
            int at = ed.game.<Integer>call("current");
            if (past.isEmpty() || at != (d < 0 ? 8 : 0)) return false;
            use(past);
            return true;
        }
        if (tool.equals("extrude")) return ed.find("extrude").wheel(d);
        int[] v = facing();
        if (tool.equals("sym")) {
            ed.sym.cx += v[0] * d;
            ed.sym.cy += v[1] * d;
            ed.sym.cz += v[2] * d;
            return true;
        }
        if (ed.place == null && row == null && (ed.sel.isEmpty() || tool.equals("erase"))) {
            // возить нечего — обратно к хотбару
            reset();
            tool = "";
            slot = d < 0 ? 0 : 8;
            ed.game.call("select", slot);
            return true;
        }
        if (kit.shift() && ed.place == null && row == null) {
            corners();
            if (a == null || b == null) return true;
            // дальнюю сторону выделения — вперёд или назад
            for (int i = 0; i < 3; i++) if (v[i] != 0) {
                boolean first = v[i] > 0 == a[i] > b[i];
                int[] far = first ? a : b, near = first ? b : a;
                if (a[i] != b[i] || d > 0) far[i] += v[i] * d;
                else {
                    far[i] += v[i] * d;
                    near[i] += v[i] * d;
                }
            }
            box();
            return true;
        }
        if (tool.equals("move") || tool.equals("clone")) {
            if (ed.place == null) ed.lift(tool.equals("move"));
            if (ed.place != null) ed.place.shift(v[0] * d, v[1] * d, v[2] * d);
            done = false;
            return true;
        }
        int[] n = count == null ? new int[3] : count.clone();
        for (int i = 0; i < 3; i++) n[i] += v[i] * d;
        rebuild(n);
        return true;
    }

    private void rebuild(int[] n) {
        try {
            row = Ops.array(ed.world(), ed.sel, n, tool.equals("smear"));
            count = n;
        } catch (Ops.TooBig e) {
            ed.say(e.getMessage(), true);
        }
    }

    /** Ряд копий или след — до этого блока. */
    private void reach(Tool.Hit h) {
        int[] q = ed.sel.box(), t = tool.equals("smear") ? h.next() : new int[] {h.x, h.y, h.z}, n = new int[3];
        for (int i = 0; i < 3; i++) {
            int size = tool.equals("smear") ? 1 : q[i + 3] - q[i] + 1;
            n[i] = t[i] < q[i] ? -((q[i] - t[i] + size - 1) / size) : t[i] > q[i + 3] ? (t[i] - q[i + 3] + size - 1) / size : 0;
        }
        rebuild(n);
    }

    /** Посадить кусок на грань: вплотную к ней, по бокам — серединой к блоку. */
    static void sit(Place p, Tool.Hit h) {
        int[] q = p.box(), d = Sel.SIDES[h.side], at = {h.x, h.y, h.z}, m = new int[3];
        for (int i = 0; i < 3; i++) m[i] = d[i] > 0 ? at[i] + 1 - q[i] : d[i] < 0 ? at[i] - 1 - q[i + 3] : at[i] - Math.floorDiv(q[i] + q[i + 3], 2);
        p.shift(m[0], m[1], m[2]);
    }

    private int[] facing() {
        double[] e = ed.look;
        int i = Stroke.axis(e[3], e[4], e[5]);
        int[] r = new int[3];
        r[i] = e[3 + i] > 0 ? 1 : -1;
        return r;
    }

    private void click() {
        if (ed.place != null || row != null) { // на весу — отменить
            end();
            return;
        }
        if (hit == null) return;
        if (tool.equals("sym")) {
            ed.sym.at(hit.x, hit.y, hit.z);
            if (!ed.sym.x && !ed.sym.y && !ed.sym.z && ed.sym.turn == 0) ed.sym.x = true;
            return;
        }
        if (tool.equals("extrude")) {
            extrude("in");
            return;
        }
        corners();
        a = new int[] {hit.x, hit.y, hit.z};
        box();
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
                if (hit != null) extrude("out");
            }
            default -> {
                if (ed.place != null) {
                    if (done) return;
                    boolean copy = tool.equals("clone") && !once;
                    if (!ed.confirm(copy)) return;
                    if (copy) done = true;
                    else end();
                } else if (row != null) {
                    if (ed.put(row, tool.equals("stack") ? "Ряд копий" : "Размазать")) end();
                } else if (hit != null) {
                    corners();
                    if (a != null) {
                        b = new int[] {hit.x, hit.y, hit.z};
                        box();
                    } else if (tool.equals("erase")) {
                        Sel s = Ops.magic(ed.world(), hit.x, hit.y, hit.z, "solid", 20_000, true, 128);
                        ed.put(Ops.erase(ed.world(), s), "Удалить");
                    }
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
                else if (pending()) end();
                else if (!ed.sel.isEmpty()) ed.sel = new Sel();
                else tool = "";
            }
            case "hand" -> {
                if (tool.isEmpty()) use(past.isEmpty() ? "move" : past);
                else use("");
            }
            case "gdelete" -> {
                if (ed.sel.isEmpty() || ed.place != null && tool.equals("clone")) return;
                ed.erase();
                end();
            }
            case "gundo" -> {
                if (!kit.ctrl()) return;
                if (kit.shift()) ed.send(3, (byte) 1);
                else if (ed.place != null && !done || row != null) end(); // на весу — сперва бросить его
                else ed.send(2, (byte) 1);
            }
            case "gredo" -> {
                if (kit.ctrl()) ed.send(3, (byte) 1);
            }
            case "gcopy" -> {
                if (kit.ctrl()) ed.copy(false);
            }
            case "gcut" -> {
                if (!kit.ctrl() || ed.sel.isEmpty()) return;
                ed.cut();
                end();
            }
            case "gpaste" -> {
                if (kit.ctrl()) paste();
            }
            case "rotate", "flip" -> {
                if (ed.place == null && !ed.sel.isEmpty() && (tool.equals("move") || tool.equals("clone"))) ed.lift(tool.equals("move"));
                if (ed.place == null) return;
                int[] v = facing();
                ed.place.turn(id.equals("rotate") ? Info.RIGHT : v[1] != 0 ? Info.FLIP_Y : v[0] != 0 ? Info.FLIP_X : Info.FLIP_Z);
                done = false;
            }
            default -> { }
        }
    }

    /** Кусок из буфера — на весу под прицелом: одна правая ставит, одна левая отменяет. */
    void paste() {
        if (ed.clip == null) {
            ed.say("Буфер пуст: выдели и нажми Ctrl+C", true);
            return;
        }
        String t = once ? back : tool;
        reset();
        Tool.Hit h = aim();
        double[] e = ed.look;
        ed.paste(h != null ? h.next() : new int[] {(int) Math.floor(e[0] + e[3] * 6), (int) Math.floor(e[1] + e[4] * 6), (int) Math.floor(e[2] + e[5] * 6)});
        if (h != null) sit(ed.place, h);
        back = t;
        once = true;
        tool = "clone";
        slot = -1;
    }

    // ---------- подписи на экране ----------

    void hud(int w, int h) throws Exception {
        if (!may()) return;
        List<String> l = new ArrayList<>();
        if (!tool.isEmpty()) {
            for (String[] t : TOOLS) if (t[0].equals(tool)) {
                l.add((once ? "Вставка" : t[1]) + size());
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

    private String size() {
        if (ed.place != null) {
            int[] q = ed.place.box();
            return "  " + (q[3] - q[0] + 1) + " × " + (q[4] - q[1] + 1) + " × " + (q[5] - q[2] + 1);
        }
        if (count != null) return "  +" + Math.abs(count[0]) + " +" + Math.abs(count[1]) + " +" + Math.abs(count[2]);
        int[] q = ed.sel.solid;
        if (ed.sel.isEmpty()) return "";
        return q == null ? "  блоков: " + Editor.num(ed.sel.count) : "  " + (q[3] - q[0] + 1) + " × " + (q[4] - q[1] + 1) + " × " + (q[5] - q[2] + 1);
    }

    private String state() {
        String turn = Keys.name(keys.code("rotate")) + " — повернуть, " + Keys.name(keys.code("flip")) + " — отразить";
        if (tool.equals("sym")) return "Левая — середина, колесо — сдвинуть, правая — ось, средняя — по кругу, " + Keys.name(keys.code("cancel")) + " — выключить";
        if (tool.equals("extrude")) return "Правая — вырастить, левая — срезать, колесо — насколько: " + ed.find("extrude").opts.get(1).i();
        if (done) return "Стоит. Колесо — везти ещё одну, левая — закончить";
        if (ed.place != null) return "Колесо — везти, средняя — сюда, " + turn + ", правая — поставить, левая — отмена";
        if (row != null) return "Колесо — больше или меньше, средняя — досюда, правая — построить, левая — отмена";
        if (a != null && b == null) return "Правая — второй угол";
        String del = Keys.name(keys.code("gdelete")) + " — удалить";
        if (ed.sel.isEmpty()) return "Левая — первый угол, Ctrl и средняя — всё связанное" + (tool.equals("erase") ? ", правая — удалить связанное" : "");
        if (tool.equals("erase")) return del + ", средняя — расширить";
        return "Колесо — " + (tool.equals("stack") || tool.equals("smear") ? "повторять в сторону взгляда" : "везти") + ", Shift и колесо — размер, средняя — расширить, " + del;
    }
}
