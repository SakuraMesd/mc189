package ink.hoka.edit;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import mc189.loader.Kit;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Правая сторона окна: палитра, цвет, маски, операции, постройки, история, вид, клавиши. */
final class Tabs {
    private static final String[] NAMES = {"Блоки", "Цвет", "Маски", "Правка", "Буфер", "Шаги", "Вид", "Кнопки"};
    private static final String[] TIPS = {"Палитра и все блоки", "Блоки по цвету и плавные переходы", "Где правка разрешена", "Действия над выделением", "Скопированное и библиотека построек", "История правок", "Камера, симметрия, точки обзора", "Горячие клавиши"};

    private final EditWindow win;
    private final Kit kit;
    private final Editor ed;
    private final Gui g;
    final Acts acts;
    int tab;
    private final double[] scroll = new double[8];
    private double max;
    private String find = "", name = "", findFile = "";
    /** блоки: {состояние}; имена рядом */
    private List<int[]> blocks;
    private List<String> names;
    private List<Integer> cubes;
    private Palette.One picked;
    private Acts.Act act;
    private Opt red = Opt.num("r", "Красный", 120, 0, 255, 1, ""), green = Opt.num("g", "Зелёный", 160, 0, 255, 1, ""), blue = Opt.num("b", "Синий", 220, 0, 255, 1, ""), steps = Opt.num("n", "Шагов перехода", 8, 2, 24, 1, "");
    private List<Integer> close = new ArrayList<>();
    private int closeTo = -1;
    private boolean server;
    private File[] local = {}, loads = {};
    private long localAt;
    /** ждём клавишу для этого действия */
    Keys.Key waiting;

    Tabs(EditWindow w) {
        win = w;
        kit = w.kit;
        ed = w.ed;
        g = w.g;
        acts = new Acts(ed, this::cubes);
    }

    void roll(int d) {
        scroll[tab] = Math.max(0, Math.min(max, scroll[tab] - d * 24));
    }

    private void blocks() {
        if (blocks != null) return;
        List<int[]> l = new ArrayList<>();
        names = new ArrayList<>();
        Set<Integer> was = new HashSet<>();
        for (Kit.Item i : kit.items()) {
            int b = ed.game.block(i.id, i.damage);
            if (b < 0 || !was.add(b)) continue;
            l.add(new int[] {b});
            names.add(i.name.toLowerCase(Locale.ROOT) + " " + (b >> 4));
        }
        l.add(0, new int[] {9 << 4});
        names.add(0, "вода");
        l.add(1, new int[] {11 << 4});
        names.add(1, "лава");
        l.add(2, new int[] {0});
        names.add(2, "воздух пустота");
        blocks = l;
    }

    /** Полные кубы с известным цветом. */
    List<Integer> cubes() {
        if (cubes == null) {
            blocks();
            List<Integer> l = new ArrayList<>();
            for (int b : EditWindow.states(blocks)) if (Info.full(b) && Info.color(b) >= 0) l.add(b);
            cubes = l;
        }
        return cubes;
    }

    boolean key(int code) {
        if (waiting == null) return false;
        if (code != 1) win.keys.set(waiting, code);
        waiting = null;
        return true;
    }

    private double x, w;

    void draw() throws Exception {
        double px = win.uw - EditWindow.RW - 4, y0 = 20, ph = win.uh - 36;
        kit.box(px, y0, EditWindow.RW + 4, ph, 0.95);
        g.area(px, y0, EditWindow.RW + 4, ph).press = () -> { };
        x = px + 5;
        w = EditWindow.RW - 8;
        double bw = w / 4;
        for (int i = 0; i < NAMES.length; i++) {
            int n = i;
            double bx = x + (i % 4) * bw, by = y0 + 4 + i / 4 * 15;
            g.btn(NAMES[i], bx, by, bw - 1, 13, tab == i ? Kit.PRIMARY : Kit.NORMAL, () -> tab = n);
            if (g.over(bx, by, bw, 13)) g.tip = TIPS[i];
        }
        double y = y0 + 37;
        if (tab < 2) y = palette(y);
        double top = y, hh = y0 + ph - y - 4;
        g.clip(px, top, EditWindow.RW + 4, hh);
        double yy = top - scroll[tab];
        yy = switch (tab) {
            case 0 -> all(yy);
            case 1 -> color(yy);
            case 2 -> masks(yy);
            case 3 -> operations(yy);
            case 4 -> clip(yy);
            case 5 -> history(yy);
            case 6 -> look(yy);
            default -> keys(yy);
        };
        max = Math.max(0, yy + scroll[tab] - top - hh + 4);
        scroll[tab] = Math.max(0, Math.min(max, scroll[tab]));
        g.noClip();
        g.bar(win.uw - 4, top, hh, scroll[tab], max);
    }

    // ---------- палитра ----------

    private double palette(double y) throws Exception {
        List<Palette.One> l = ed.palette.list;
        if (!l.contains(picked)) picked = l.isEmpty() ? null : l.get(0);
        kit.text("Палитра", x, y, Gui.SOFT);
        g.btn("сброс", x + w - 46, y - 2, 46, 11, Kit.NORMAL, l::clear);
        y += 11;
        double a = x;
        double all = 0;
        for (Palette.One o : l) all += o.weight;
        for (int i = 0; i < l.size() && i < 24; i++) {
            Palette.One o = l.get(i);
            if (a + 20 > x + w + 1) {
                a = x;
                y += 21;
            }
            boolean over = g.over(a, y, 19, 19);
            kit.well(a, y, 19, 19, over || o == picked);
            win.icon(o.state, a + 1.5, y + 1.5);
            if (l.size() > 1) kit.rect(a + 1, y + 17, 17 * o.weight / all, 1.5, 0xFFFFD65A);
            if (over) g.tip = Info.name(o.state) + (l.size() > 1 ? " — " + Math.round(o.weight / all * 100) + "%. Колесо — чаще или реже" : "") + ". Правая кнопка — убрать";
            Gui.Area q = g.area(a, y, 19, 19);
            q.press = () -> picked = o;
            q.alt = () -> l.remove(o);
            q.wheel = d -> o.weight = Math.max(0.1, Math.min(50, Math.round((o.weight + (o.weight + d > 1 || d > 0 && o.weight >= 1 ? d : d * 0.1)) * 10) / 10.0));
            a += 20;
        }
        y += l.isEmpty() ? 2 : 22;
        g.flush();
        if (l.isEmpty()) {
            kit.text("Пусто: выбери блок ниже", x, y, Gui.DIM);
            y += 12;
        } else if (picked != null) {
            kit.text(kit.fit(Info.name(picked.state), (int) w - 92), x, y + 2, Gui.W);
            g.btn("поворот", x + w - 90, y, 52, 11, Kit.NORMAL, () -> picked.state = Info.turn(Info.RIGHT, picked.state));
            if (g.over(x + w - 90, y, 52, 11)) g.tip = "Повернуть блок: ступеньки, брёвна, лестницы";
            g.btn("вид " + (picked.state & 15), x + w - 37, y, 37, 11, Kit.NORMAL, () -> variant(1));
            g.areas.get(g.areas.size() - 1).alt = () -> variant(-1);
            if (g.over(x + w - 35, y, 35, 11)) g.tip = "Следующий вид блока: цвет, половинка сверху, открытая дверь…";
            y += 14;
        }
        kit.rect(x, y, w, 1, 0xFF33489A);
        return y + 4;
    }

    private void variant(int d) {
        for (int i = 0; i < 16; i++) {
            picked.state = picked.state & ~15 | picked.state + d & 15;
            if (ed.game.<Boolean>call("known", picked.state)) return;
        }
    }

    private void choose(int b) {
        if (kit.shift()) {
            Palette.One o = new Palette.One(b, 1);
            ed.palette.list.add(o);
            picked = o;
        } else ed.palette = Palette.of(b);
    }

    private double cell(int b, int i, double y) throws Exception {
        int per = (int) (w / 18);
        double a = x + i % per * 18, q = y + i / per * 18;
        if (g.over(a, q, 18, 18)) {
            kit.rect(a, q, 18, 18, 0x602E7BFF);
            g.tip = Info.name(b) + ". Клик — взять, Shift+клик или правая кнопка — добавить к палитре";
        }
        if (g.visible(q, 18)) win.icon(b, a + 1, q + 1);
        Gui.Area r = g.area(a, q, 18, 18);
        r.press = () -> choose(b);
        r.alt = () -> ed.palette.list.add(new Palette.One(b, 1));
        return q + 18;
    }

    private double all(double y) throws Exception {
        blocks();
        g.field("find", find, "Найти блок…", x, y, w, 40, s -> find = s);
        y += 17;
        String f = find.toLowerCase(Locale.ROOT).trim();
        int n = 0;
        double end = y;
        for (int i = 0; i < blocks.size(); i++) if (f.isEmpty() || names.get(i).contains(f)) end = cell(blocks.get(i)[0], n++, y);
        if (n == 0) kit.text("Ничего не нашлось", x, y + 2, Gui.DIM);
        return end;
    }

    private double color(double y) throws Exception {
        int rgb = red.i() << 16 | green.i() << 8 | blue.i();
        kit.rect(x, y, 26, 42, 0xFF000000 | rgb);
        Opt[] c = {red, green, blue};
        for (int i = 0; i < 3; i++) {
            Opt o = c[i];
            kit.well(x + 30, y + i * 15, w - 56, 9, g.over(x + 30, y + i * 15, w - 30, 12));
            kit.rect(x + 31, y + i * 15 + 1, (w - 58) * o.v / 255, 7, i == 0 ? 0xFFE05050 : i == 1 ? 0xFF50C060 : 0xFF5080F0);
            kit.text(String.valueOf(o.i()), x + w - 22, y + i * 15, Gui.W);
            Gui.Area a = g.area(x + 30, y + i * 15, w - 56, 12);
            a.pull = (px, py) -> o.num((px - x - 31) / (w - 58) * 255);
            a.wheel = d -> o.num(o.v + d * 5);
        }
        y += 46;
        g.btn("цвет блока палитры", x, y, w, 13, picked == null ? Kit.OFF : Kit.NORMAL, () -> {
            int q = Info.color(picked.state);
            if (q < 0) return;
            red.num(q >> 16);
            green.num(q >> 8 & 255);
            blue.num(q & 255);
        });
        y += 18;
        kit.text("Ближе всего по цвету", x, y, Gui.SOFT);
        y += 11;
        if (closeTo != rgb) {
            closeTo = rgb;
            close = new ArrayList<>(More.close(rgb, cubes(), 24));
        }
        for (int i = 0; i < close.size(); i++) cell(close.get(i), i, y);
        y += 18 * Math.ceil(close.size() / Math.floor(w / 18)) + 6;
        kit.text("Переход между крайними", x, y, Gui.SOFT);
        y += 11;
        g.num("steps", steps, x, y, w);
        y += 22;
        g.btn("Собрать переход в палитру", x, y, w, 14, ed.palette.list.size() < 2 ? Kit.OFF : Kit.PRIMARY, () -> {
            List<Palette.One> l = ed.palette.list;
            int a = Info.color(l.get(0).state), b = Info.color(l.get(l.size() - 1).state);
            if (a < 0 || b < 0) ed.say("У этих блоков нет цвета", true);
            else ed.palette = Ops.gradient(a, b, steps.i(), cubes());
        });
        y += 18;
        kit.text("Порядок важен: переход, шум", x, y, Gui.DIM);
        y += 11;
        g.btn("Наоборот", x, y, w / 2 - 1, 13, Kit.NORMAL, () -> java.util.Collections.reverse(ed.palette.list));
        g.btn("Поровну", x + w / 2, y, w / 2, 13, Kit.NORMAL, () -> ed.palette.list.forEach(o -> o.weight = 1));
        y += 20;
        kit.text("Мои палитры", x, y, Gui.SOFT);
        JsonArray l = ed.list("palettes");
        g.btn("запомнить", x + w - 70, y - 2, 70, 11, ed.palette.isEmpty() ? Kit.OFF : Kit.NORMAL, () -> l.add(ed.palette.save()));
        y += 12;
        for (int i = 0; i < l.size(); i++) {
            int n = i;
            Palette p = Palette.load(l.get(i));
            boolean over = g.over(x, y, w, 18);
            kit.well(x, y, w, 18, over);
            for (int k = 0; k < p.list.size() && k < 8; k++) if (g.visible(y, 18)) win.icon(p.list.get(k).state, x + 1 + k * 18, y + 1);
            if (over) g.tip = "Клик — взять эту палитру, правая кнопка — забыть";
            Gui.Area a = g.area(x, y, w, 18);
            a.press = () -> ed.palette = p;
            a.alt = () -> Editor.cut(l, n);
            y += 20;
        }
        return y;
    }

    // ---------- маски ----------

    private double masks(double y) throws Exception {
        g.toggle("Маски работают", x, y, w, ed.mask.on, () -> ed.mask.on = !ed.mask.on);
        y += 15;
        kit.text("Правит, где верно всё:", x, y, Gui.DIM);
        y += 13;
        for (int i = 0; i < ed.mask.list.size(); i++) {
            Mask.One o = ed.mask.list.get(i);
            int k = java.util.Arrays.asList(Mask.KINDS).indexOf(o.kind);
            kit.rect(x - 2, y - 2, w + 4, 1, 0xFF33489A);
            kit.text(kit.fit((o.not ? "не " : "") + Mask.NAMES[k], (int) w - 52), x, y + 2, Gui.W);
            if (g.over(x, y, w - 50, 12)) g.tip = Mask.ABOUT[k];
            g.btn("не", x + w - 48, y, 24, 11, o.not ? Kit.PRIMARY : Kit.NORMAL, () -> o.not = !o.not);
            if (g.over(x + w - 48, y, 24, 11)) g.tip = "Наоборот: там, где это неверно";
            g.btn("убрать", x + w - 23, y, 23, 11, Kit.DANGER, () -> ed.mask.list.remove(o));
            y += 15;
            String id = "mask" + i;
            switch (o.kind) {
                case "blocks", "above", "below" -> y = win.blocks(o.blocks, x, y, w) + 2;
                case "near" -> {
                    y = one(id + "a", "Не дальше", o, true, 1, 8, 1, y);
                    y = win.blocks(o.blocks, x, y, w) + 2;
                }
                case "angle" -> {
                    y = one(id + "a", "От, °", o, true, 0, 180, 5, y);
                    y = one(id + "b", "До, °", o, false, 0, 180, 5, y);
                }
                case "height" -> {
                    y = line(id + "a", "От", o, true, y);
                    y = line(id + "b", "До", o, false, y);
                }
                case "noise" -> {
                    y = one(id + "a", "Порог", o, true, 0, 1, 0.05, y);
                    y = one(id + "b", "Размер пятен", o, false, 1, 80, 1, y);
                }
                case "chance" -> y = one(id + "a", "Вероятность, %", o, true, 1, 100, 1, y);
                case "formula" -> {
                    g.field(id, o.text, "y > 70", x, y, w, 200, s -> o.text = s);
                    if (g.over(x, y, w, 14)) g.tip = Formula.HELP;
                    y += 17;
                    String bad = Formula.of(o.text) == null ? "Не понимаю формулу" : "";
                    if (!bad.isEmpty()) {
                        kit.text(bad, x, y, 0xFF8A8A);
                        y += 11;
                    }
                }
                default -> { }
            }
            y += 4;
        }
        kit.text("Добавить условие", x, y, Gui.SOFT);
        y += 11;
        for (int i = 0; i < Mask.KINDS.length; i++) {
            int n = i;
            double bx = x + i % 2 * (w / 2), by = y + i / 2 * 14;
            g.btn(Mask.NAMES[i], bx, by, w / 2 - 1, 13, Kit.NORMAL, () -> ed.mask.list.add(Mask.One.of(Mask.KINDS[n])));
            if (g.over(bx, by, w / 2, 13)) g.tip = Mask.ABOUT[i];
        }
        return y + 14 * ((Mask.KINDS.length + 1) / 2) + 4;
    }

    private double one(String key, String name, Mask.One o, boolean a, double min, double max, double step, double y) throws Exception {
        Opt q = Opt.num(key, name, a ? o.a : o.b, min, max, step, "");
        q.changed = () -> {
            if (a) o.a = q.v;
            else o.b = q.v;
        };
        g.num(key, q, x, y, w);
        return y + 21;
    }

    private double line(String key, String name, Mask.One o, boolean a, double y) throws Exception {
        kit.text(name, x, y + 3, Gui.SOFT);
        g.field(key, Gui.show(a ? o.a : o.b), "", x + 30, y, w - 30, 8, s -> {
            try {
                double v = Double.parseDouble(s);
                if (a) o.a = v;
                else o.b = v;
            } catch (NumberFormatException e) { /* ещё пишут */ }
        });
        return y + 17;
    }

    // ---------- операции ----------

    private double operations(double y) throws Exception {
        for (String c : Acts.CATS) {
            kit.text(c, x, y, Gui.DIM);
            y += 11;
            int i = 0;
            for (Acts.Act a : acts.list) {
                if (!a.cat.equals(c)) continue;
                double bx = x + i % 2 * (w / 2);
                g.btn(kit.fit(a.name, (int) w / 2 - 6), bx, y, w / 2 - 1, 13, act == a ? Kit.PRIMARY : Kit.NORMAL, () -> {
                    if (a.opts.isEmpty()) acts.run(a);
                    act = act == a ? null : a;
                });
                if (g.over(bx, y, w / 2, 13)) g.tip = a.name + " — " + a.about;
                if (++i % 2 == 0) y += 14;
            }
            if (i % 2 == 1) y += 14;
            if (act != null && act.cat.equals(c) && !act.opts.isEmpty()) {
                y += 3;
                kit.rect(x - 2, y - 2, w + 4, 1, 0xFFFFD65A);
                kit.text(act.name, x, y + 1, Gui.GOLD);
                y += 13;
                y = win.opts("act", act.opts, x, y, w);
                g.btn("Сделать", x, y, w, 15, Kit.PRIMARY, () -> acts.run(act));
                y += 18;
                kit.rect(x - 2, y - 1, w + 4, 1, 0xFFFFD65A);
            }
            if (act != null && act.name.equals("Посчитать") && act.cat.equals(c)) {
                y += 3;
                for (int[] q : acts.counted) {
                    if (g.visible(y, 18)) win.icon(q[0], x, y);
                    kit.text(kit.fit(Info.name(q[0]), (int) w - 66), x + 20, y + 4, Gui.W);
                    String n = Editor.num(q[1]);
                    kit.text(n, x + w - kit.width(n), y + 4, Gui.GOLD);
                    y += 18;
                }
            }
            y += 5;
        }
        return y;
    }

    // ---------- буфер и библиотека ----------

    private double clip(double y) throws Exception {
        Clip c = ed.clip;
        Place p = ed.place;
        if (p != null) {
            kit.text("Ставим: " + kit.fit(p.name, (int) w - 50), x, y, Gui.GOLD);
            y += 12;
            double q = w / 4;
            g.btn("90°", x, y, q - 1, 13, Kit.NORMAL, () -> p.turn(Info.RIGHT));
            g.btn("отр. x", x + q, y, q - 1, 13, Kit.NORMAL, () -> p.turn(Info.FLIP_X));
            g.btn("отр. y", x + q * 2, y, q - 1, 13, Kit.NORMAL, () -> p.turn(Info.FLIP_Y));
            g.btn("отр. z", x + q * 3, y, q, 13, Kit.NORMAL, () -> p.turn(Info.FLIP_Z));
            y += 17;
            y = set("Поворот, °", p.yaw, -180, 180, 5, v -> p.yaw = v, p, y);
            y = set("Наклон, °", p.pitch, -180, 180, 5, v -> p.pitch = v, p, y);
            y = set("Крен, °", p.roll, -180, 180, 5, v -> p.roll = v, p, y);
            y = set("Размер", p.sx, 0.1, 8, 0.1, v -> p.sx = p.sy = p.sz = v, p, y);
            g.toggle("Ставить и воздух", x, y, w, p.air, () -> {
                p.air = !p.air;
                p.moved();
            });
            y += 14;
            g.toggle("Только на пустое", x, y, w, p.onlyAir, () -> {
                p.onlyAir = !p.onlyAir;
                p.moved();
            });
            y += 14;
            g.toggle("Продолжить до земли", x, y, w, p.ground, () -> {
                p.ground = !p.ground;
                p.moved();
            });
            y += 16;
            int[] b = p.box();
            kit.text(kit.fit((b[3] - b[0] + 1) + "×" + (b[4] - b[1] + 1) + "×" + (b[5] - b[2] + 1) + " у " + p.x + " " + p.y + " " + p.z, (int) w), x, y, Gui.DIM);
            y += 12;
            g.btn("Поставить", x, y, w / 2 - 1, 15, Kit.PRIMARY, () -> ed.confirm(false));
            g.btn("Убрать", x + w / 2, y, w / 2, 15, Kit.DANGER, () -> ed.place = null);
            y += 18;
            g.btn("Взять таким в буфер", x, y, w, 13, Kit.NORMAL, () -> ed.take(p.posed(), p.name));
            y += 20;
        }
        kit.text("В буфере", x, y, Gui.SOFT);
        y += 11;
        kit.text(c == null ? "пусто: выдели и Ctrl+C" : kit.fit((c.name.isEmpty() ? "" : c.name + " · ") + c.w + " × " + c.h + " × " + c.l, (int) w), x, y, c == null ? Gui.DIM : Gui.W);
        y += 13;
        if (c != null) {
            g.field("save", name, "Имя постройки", x, y, w, 40, s -> name = s);
            y += 17;
            g.btn("себе", x, y, w / 3 - 1, 13, Kit.NORMAL, () -> {
                ed.saveLocal(name, false);
                localAt = 0;
            });
            if (g.over(x, y, w / 3, 13)) g.tip = "Сохранить на этом компьютере";
            g.btn("на сервер", x + w / 3, y, w / 3 - 1, 13, ed.schem ? Kit.NORMAL : Kit.OFF, () -> ed.saveServer(name));
            if (g.over(x + w / 3, y, w / 3, 13)) g.tip = "Сохранить на сервер: увидят все строители";
            g.btn(".schematic", x + w * 2 / 3, y, w / 3, 13, Kit.NORMAL, () -> {
                ed.saveLocal(name, true);
                localAt = 0;
            });
            if (g.over(x + w * 2 / 3, y, w / 3, 13)) g.tip = "Файл для других программ (WorldEdit, MCEdit)";
            y += 18;
        }
        if (c != null && c.notes != null) y = swaps(c.notes, y);
        kit.text("Библиотека", x, y, Gui.SOFT);
        y += 11;
        g.btn("на сервере", x, y, w / 2 - 1, 13, server ? Kit.PRIMARY : Kit.NORMAL, () -> {
            server = true;
            ed.send(4);
        });
        g.btn("на компьютере", x + w / 2, y, w / 2, 13, server ? Kit.NORMAL : Kit.PRIMARY, () -> server = false);
        y += 16;
        g.field("files", findFile, "Найти…", x, y, w, 40, s -> findFile = s);
        y += 17;
        if (server) {
            for (Object[] f : ed.files) y = file((String) f[0], (Long) f[1], y, () -> ed.named(5, (String) f[0]), ed.schem ? () -> ed.named(7, (String) f[0]) : null);
            if (ed.files.isEmpty()) kit.text("Пока пусто", x, y, Gui.DIM);
            return y + 12;
        }
        if (System.currentTimeMillis() > localAt) {
            local = files(ed.folder("buildings"));
            loads = files(ed.downloads());
            localAt = System.currentTimeMillis() + 2000;
        }
        for (File f : local) y = file(f.getName(), f.length(), y, () -> ed.loadLocal(f), () -> {
            if (f.delete()) ed.say("«" + f.getName() + "» удалена", false);
            localAt = 0;
        });
        if (loads.length > 0) {
            kit.text("Из «Загрузок»", x, y + 2, Gui.SOFT);
            y += 13;
            for (File f : loads) y = file(f.getName(), f.length(), y, () -> ed.loadLocal(f), null);
        }
        g.btn("Открыть папку", x, y + 2, w, 13, Kit.NORMAL, () -> open(ed.folder("buildings")));
        if (g.over(x, y + 2, w, 13)) g.tip = "Сюда или в «Загрузки»: .schem, .litematic, .schematic, .nbt, .bp";
        return y + 18;
    }

    private static File[] files(File d) {
        File[] l = d.listFiles((q, n) -> Schem.fits(n));
        if (l == null) return new File[0];
        java.util.Arrays.sort(l, java.util.Comparator.comparingLong(File::lastModified).reversed());
        return l;
    }

    /** Чем заменены блоки, которых у нас нет. Клик — поставить вместо выбранный блок. */
    private double swaps(Modern.Notes n, double y) throws Exception {
        java.util.List<Modern.Notes.One> l = n.list();
        if (l.isEmpty()) return y;
        kit.text("Заменены", x, y, Gui.SOFT);
        kit.text("клик — своим блоком", x + w - kit.width("клик — своим блоком"), y, Gui.DIM);
        y += 11;
        for (Modern.Notes.One o : l) {
            boolean over = g.over(x, y, w, 17);
            kit.well(x, y, w, 17, over);
            if (g.visible(y, 17)) win.icon(Math.max(0, o.b), x + 1, y);
            String k = Editor.num(o.n);
            kit.text(kit.fit(Modern.title(o.name), (int) w - 40 - kit.width(k)), x + 20, y + 5, o.how == Modern.GUESS ? Gui.GOLD : Gui.W);
            kit.text(k, x + w - 16 - kit.width(k), y + 5, Gui.DIM);
            boolean mine = o.how == Modern.SAME;
            if (over) g.tip = (o.how == Modern.GUESS ? "Незнакомый блок. " : "") + Modern.title(o.name) + ". Стоит: " + (o.b <= 0 ? "ничего" : Info.name(o.b));
            g.area(x, y, w - 14, 17).press = () -> ed.swap(o.name, ed.palette.first());
            g.btn(mine ? "<" : "×", x + w - 13, y + 3, 11, 11, mine ? Kit.NORMAL : Kit.DANGER, () -> ed.swap(o.name, mine ? null : -1));
            if (g.over(x + w - 13, y + 3, 11, 11)) g.tip = mine ? "Вернуть, как было" : "Ничего не ставить";
            y += 19;
        }
        return y + 5;
    }

    static void open(File f) {
        try {
            java.awt.Desktop.getDesktop().open(f);
        } catch (Exception | Error e) {
            org.lwjgl.Sys.openURL(f.toURI().toString());
        }
    }

    private String sure = "";

    private double file(String f, long size, double y, Runnable load, Runnable del) throws Exception {
        if (!f.toLowerCase(Locale.ROOT).contains(findFile.toLowerCase(Locale.ROOT).trim())) return y;
        boolean over = g.over(x, y, w, 13);
        kit.well(x, y, w, 13, over);
        kit.text(kit.fit(f, (int) w - 62), x + 4, y + 3, Gui.W);
        String s = size < 1024 ? size + " б" : size < 1 << 20 ? size / 1024 + " КБ" : size / (1 << 20) + " МБ";
        kit.text(s, x + w - 16 - kit.width(s), y + 3, Gui.DIM);
        if (over) g.tip = "Клик — взять в буфер";
        g.area(x, y, w - 14, 13).press = load;
        if (del != null) {
            g.btn(sure.equals(f) ? "?" : "×", x + w - 12, y + 1, 11, 11, Kit.DANGER, () -> {
                if (sure.equals(f)) {
                    sure = "";
                    del.run();
                } else sure = f;
            });
            if (g.over(x + w - 12, y, 12, 13)) g.tip = sure.equals(f) ? "Нажми ещё раз — удалится" : "Удалить";
        }
        return y + 15;
    }

    private double set(String n, double v, double min, double max, double step, java.util.function.DoubleConsumer to, Place p, double y) throws Exception {
        Opt q = Opt.num(n, n, v, min, max, step, "");
        q.changed = () -> {
            to.accept(q.v);
            p.dirty();
        };
        g.num("place." + n, q, x, y, w);
        return y + 21;
    }

    // ---------- история ----------

    private double history(double y) throws Exception {
        kit.text("Клик — вернуться сюда", x, y, Gui.DIM);
        y += 13;
        for (int i = ed.redo.size() - 1; i >= 0; i--) y = step(ed.redo.get(i), y, true, i);
        kit.rect(x, y, w, 11, 0xFF2E5BD8);
        kit.text("сейчас", x + 4, y + 2, Gui.W);
        y += 13;
        for (int i = 0; i < ed.undo.size(); i++) y = step(ed.undo.get(i), y, false, i);
        if (ed.undo.isEmpty() && ed.redo.isEmpty()) kit.text("Ещё ничего не менял", x, y, Gui.DIM);
        return y + 12;
    }

    private double step(Object[] s, double y, boolean redo, int i) throws Exception {
        boolean over = g.over(x, y, w, 12);
        if (over) kit.rect(x, y, w, 12, 0x402E7BFF);
        kit.text(kit.fit((String) s[0], (int) w - 50), x + 4, y + 2, redo ? Gui.DIM : Gui.W);
        String n = Editor.num((Long) s[1]);
        kit.text(n, x + w - 4 - kit.width(n), y + 2, Gui.DIM);
        g.area(x, y, w, 12).press = () -> ed.send(redo ? 3 : 2, (byte) (i + 1));
        return y + 12;
    }

    // ---------- вид ----------

    private double look(double y) throws Exception {
        y = num("speed", "Скорость полёта", 1, 0.1, 20, 0.1, y);
        y = num("glide", "Инерция, %", 30, 0, 95, 5, y);
        y = num("sense", "Чувствительность мыши", 1, 0.2, 3, 0.1, y);
        y = num("far", "Рука достаёт, блоков", 256, 16, 512, 16, y);
        y = flag("flat", "Лететь не по взгляду", false, "Вперёд — всегда вдоль земли", y);
        y = flag("noclip", "Сквозь блоки", true, "Летать через стены, пока открыт редактор", y);
        y = num("bright", "Свет в темноте, %", 0, 0, 100, 5, y);
        y = flag("showSel", "Показывать выделение", true, "", y);
        y = flag("showNotes", "Показывать пометки", true, "", y);
        y += 4;
        Sym s = ed.sym;
        kit.text("Симметрия", x, y, Gui.SOFT);
        y += 11;
        g.toggle("Повторять зеркально", x, y, w, s.on, () -> {
            s.on = !s.on;
            if (s.on && s.cx == 0 && s.cz == 0) {
                int[] a = acts.at();
                s.at(a[0], a[1], a[2]);
                s.x = true;
            }
        });
        y += 15;
        if (s.on) {
            double q = w / 5;
            g.btn("x", x, y, q - 1, 13, s.x ? Kit.PRIMARY : Kit.NORMAL, () -> s.x = !s.x);
            g.btn("y", x + q, y, q - 1, 13, s.y ? Kit.PRIMARY : Kit.NORMAL, () -> s.y = !s.y);
            g.btn("z", x + q * 2, y, q - 1, 13, s.z ? Kit.PRIMARY : Kit.NORMAL, () -> s.z = !s.z);
            g.btn("по кругу" + (s.turn == 0 ? "" : " " + s.turn), x + q * 3, y, q * 2, 13, s.turn > 0 ? Kit.PRIMARY : Kit.NORMAL, () -> s.turn = s.turn == 0 ? 4 : s.turn == 4 ? 2 : 0);
            if (g.over(x + q * 3, y, q * 2, 13)) g.tip = "Повторить, поворачивая вокруг середины: с четырёх сторон или напротив";
            y += 16;
            g.btn("Середина — в выделенном", x, y, w, 13, ed.sel.isEmpty() ? Kit.OFF : Kit.NORMAL, () -> {
                int[] b = ed.sel.box();
                s.cx = b[0] + b[3] + 1;
                s.cy = b[1] + b[4] + 1;
                s.cz = b[2] + b[5] + 1;
            });
            y += 16;
            g.btn("Середина — перед глазами", x, y, w, 13, Kit.NORMAL, () -> {
                int[] a = acts.at();
                s.at(a[0], a[1], a[2]);
            });
            y += 16;
            kit.text("Сдвинуть на полблока", x, y + 2, Gui.DIM);
            String[] n = {"x", "z"};
            for (int i = 0; i < 2; i++) {
                int k = i;
                g.btn(n[i] + "−", x + w - 64 + i * 33, y, 15, 12, Kit.NORMAL, () -> half(k, -1));
                g.btn(n[i] + "+", x + w - 48 + i * 33, y, 15, 12, Kit.NORMAL, () -> half(k, 1));
            }
            y += 18;
        }
        kit.text("Точки обзора", x, y, Gui.SOFT);
        JsonArray l = ed.list("views");
        g.btn("запомнить", x + w - 70, y - 2, 70, 11, Kit.NORMAL, () -> {
            double[] p = ed.game.player(1);
            JsonObject o = new JsonObject();
            o.addProperty("name", "Точка " + (l.size() + 1));
            for (int i = 0; i < 5; i++) o.addProperty("p" + i, Math.round(p[i] * 100) / 100.0);
            l.add(o);
        });
        y += 12;
        for (int i = 0; i < l.size(); i++) {
            int n = i;
            JsonObject o = l.get(i).getAsJsonObject();
            g.field("view" + i, o.get("name").getAsString(), "", x, y, w - 60, 30, t -> o.addProperty("name", t));
            g.btn("туда", x + w - 58, y, 34, 14, Kit.NORMAL, () -> {
                double[] v = new double[5];
                for (int k = 0; k < 5; k++) v[k] = o.get("p" + k).getAsDouble();
                ed.teleport(v);
            });
            g.btn("×", x + w - 22, y, 22, 14, Kit.DANGER, () -> Editor.cut(l, n));
            y += 17;
        }
        return y;
    }

    private void half(int i, int d) {
        if (i == 0) ed.sym.cx += d;
        else ed.sym.cz += d;
    }

    private double num(String key, String n, double def, double min, double max, double step, double y) throws Exception {
        Opt o = Opt.num(key, n, ed.get(key, def), min, max, step, "");
        o.changed = () -> ed.set(key, o.v);
        g.num("v." + key, o, x, y, w);
        return y + 21;
    }

    private double flag(String key, String n, boolean def, String tip, double y) throws Exception {
        boolean on = ed.is(key, def);
        g.toggle(n, x, y, w, on, () -> ed.set(key, !on));
        if (g.over(x, y, w, 12) && !tip.isEmpty()) g.tip = tip;
        return y + 14;
    }

    private double keys(double y) throws Exception {
        kit.text("Клик, потом новая клавиша", x, y, Gui.DIM);
        y += 13;
        String was = "-";
        for (Keys.Key k : Keys.ALL) {
            if (!k.where.equals(was)) {
                was = k.where;
                kit.text(was.isEmpty() ? "Везде" : was, x, y + 2, Gui.SOFT);
                y += 13;
            }
            kit.text(kit.fit(k.name, (int) w - 78), x, y + 3, Gui.W);
            g.btn(waiting == k ? "…" : Keys.name(win.keys.code(k.id)), x + w - 74, y, 74, 13, waiting == k ? Kit.PRIMARY : Kit.NORMAL, () -> waiting = k);
            g.areas.get(g.areas.size() - 1).alt = () -> ed.extra.remove("key." + k.id);
            if (g.over(x + w - 74, y, 74, 13)) g.tip = "Правая кнопка — как было";
            y += 14;
        }
        y += 4;
        for (String s : new String[] {"Ctrl+Z — отменить", "Ctrl+Y — вернуть", "Ctrl+C, X, V — буфер", "Ctrl+D — копия рядом", "Ctrl+M — двигать", "Ctrl+A — ящик вокруг", "Правая — смотреть", "Колесо — скорость", "Alt+правая — облёт точки", "Средняя — взять блок, сдвиг", "1…9 — хотбар в палитру", "Стрелки, PgUp/Dn — двигать"}) {
            kit.text(kit.fit(s, (int) w), x, y, Gui.DIM);
            y += 10;
        }
        return y;
    }
}
