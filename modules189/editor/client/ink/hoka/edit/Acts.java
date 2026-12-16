package ink.hoka.edit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Операции над выделением: список для вкладки «Операции». Настройки рисует окно само (Opt). */
final class Acts {
    static final class Act {
        final String cat, name, about;
        final List<Opt> opts = new ArrayList<>();
        Function<Act, Cells> run;
        /** само всё делает, правку не возвращает */
        Runnable own;

        Act(String cat, String name, String about, Opt... o) {
            this.cat = cat;
            this.name = name;
            this.about = about;
            opts.addAll(Arrays.asList(o));
        }

        Opt o(String k) {
            for (Opt q : opts) if (q.key.equals(k)) return q;
            throw new IllegalStateException(k);
        }

        int i(String k) {
            return o(k).i();
        }

        double v(String k) {
            return o(k).v;
        }

        boolean on(String k) {
            return o(k).on;
        }
    }

    static final String[] CATS = {"Заполнить", "Изменить", "Земля", "Выделение"};
    final List<Act> list = new ArrayList<>();
    private final Editor ed;
    private final java.util.function.Supplier<List<Integer>> blocks;
    /** итог «Посчитать»: {блок, сколько} */
    List<int[]> counted = new ArrayList<>();

    Acts(Editor e, java.util.function.Supplier<List<Integer>> blocks) {
        ed = e;
        this.blocks = blocks;
        String f = CATS[0], c = CATS[1], g = CATS[2], s = CATS[3];
        add(new Act(f, "Заполнить", "Всё выделение — палитрой"), a -> Ops.fill(w(), s(), p(), seed()));
        add(new Act(f, "Оболочка", "Только наружный слой выделения", n("n", "Толщина", 1, 1, 16)), a -> Ops.shell(w(), s(), p(), a.i("n"), false, seed()));
        add(new Act(f, "Стены", "Наружный слой без пола и потолка", n("n", "Толщина", 1, 1, 16)), a -> Ops.shell(w(), s(), p(), a.i("n"), true, seed()));
        add(new Act(f, "Пол", "Нижний слой выделения", n("n", "Слоёв", 1, 1, 64)), a -> edge(false, a.i("n")));
        add(new Act(f, "Потолок", "Верхний слой выделения", n("n", "Слоёв", 1, 1, 64)), a -> edge(true, a.i("n")));
        add(new Act(f, "Шумом", "Пятнами: облака, руда, мох", Opt.choice("kind", "Узор", Noise.KINDS, Noise.NAMES, ""), n("scale", "Размер пятен", 8, 1, 80), n("oct", "Мелких деталей", 2, 1, 5), n("from", "Порог, %", 50, 0, 100), Opt.bool("solid", "Только вместо блоков", true, "Воздух не трогать")),
                a -> Ops.noise(w(), s(), p(), a.o("kind").text, a.v("scale"), a.i("oct"), a.v("from") / 100, a.on("solid"), seed()));
        add(new Act(f, "Полости", "Заполнить полости, в которые снаружи не попасть"), a -> Ops.caves(w(), s(), p(), seed()));
        add(new Act(f, "Щели", "Заделать ямки и дырочки соседними блоками", n("n", "Сколько соседей", 4, 2, 6)), a -> Ops.gaps(w(), s(), a.i("n")));
        add(new Act(f, "Ближайшим", "Пустое место займут ближайшие блоки", n("far", "Не дальше", 8, 1, 64)), a -> More.nearest(w(), s(), a.i("far")));
        add(new Act(f, "Поле цветов", "Квадрат из блоков: от первого цвета палитры к последнему и к тени", n("side", "Сторона", 24, 4, 64)), null).own = () -> {
            Act a = find("Поле цветов");
            int[] q = at();
            int x = Info.color(p().first()), y = Info.color(p().list.get(p().list.size() - 1).state);
            ed.place(new Place(More.field(blocks.get(), Math.max(0, x), Math.max(0, y), a.i("side")), q[0], q[1], q[2], "Поле цветов"));
        };

        add(new Act(c, "Заменить", "Одни блоки — на палитру", Opt.blocks("from", "Что менять", "Пусто — любые блоки, кроме воздуха"), Opt.bool("keep", "Сохранять поворот", true, "Ступеньки останутся повёрнуты так же")),
                a -> Ops.replace(w(), s(), a.o("from").blocks, p(), a.on("keep"), seed()));
        add(new Act(c, "По порядку", "Первый блок списка — на первый блок палитры, второй — на второй…", Opt.blocks("from", "Что менять", "Столько же блоков, сколько в палитре")), a -> {
            Map<Integer, Integer> m = new HashMap<>();
            List<Palette.One> x = a.o("from").blocks.list, y = p().list;
            for (int i = 0; i < Math.min(x.size(), y.size()); i++) for (int k = 0; k < 16; k++) if (x.get(i).state >> 4 != y.get(i).state >> 4) m.put(x.get(i).state & ~15 | k, y.get(i).state & ~15 | k);
            for (int i = 0; i < Math.min(x.size(), y.size()); i++) m.put(x.get(i).state, y.get(i).state);
            return Ops.swap(w(), s(), m);
        });
        add(new Act(c, "Выдолбить", "Оставить только стенки построек", n("n", "Толщина стенки", 1, 1, 16)), a -> Ops.hollow(w(), s(), a.i("n")));
        add(new Act(c, "Ряд копий", "Копии выделения вплотную или с шагом", n("x", "Сдвиг по x", 0, -200, 200), n("y", "Сдвиг по y", 0, -200, 200), n("z", "Сдвиг по z", 0, -200, 200), n("n", "Сколько раз", 3, 1, 100), Opt.bool("air", "С воздухом", false, "")), a -> {
            int[] b = s().box();
            int x = a.i("x"), y = a.i("y"), z = a.i("z");
            if (x == 0 && y == 0 && z == 0) x = b[3] - b[0] + 1;
            return Ops.stack(w(), s(), x, y, z, a.i("n"), a.on("air"), false);
        });
        add(new Act(c, "Тени", "Красит постройку: в углах и в тени темнее, на солнце светлее", n("ao", "Углы, %", 60, 0, 100), n("sh", "Тень, %", 50, 0, 100), n("dir", "Солнце: сторона", 45, 0, 360), n("up", "Солнце: высота", 45, 5, 90), n("jit", "Размытость, %", 30, 0, 100), Opt.bool("pal", "Только блоки палитры", false, "Иначе — любые подходящие по цвету")), a -> {
            List<Integer> l = new ArrayList<>();
            if (a.on("pal")) for (Palette.One o : p().list) l.add(o.state);
            else l = blocks.get();
            double d = Math.toRadians(a.v("dir")), u = Math.toRadians(a.v("up"));
            return Ops.shade(w(), s(), l, new double[] {-Math.sin(d) * Math.cos(u), Math.sin(u), Math.cos(d) * Math.cos(u)}, a.v("ao") / 100, a.v("sh") / 100, a.v("jit") / 100, seed());
        });
        add(new Act(c, "Удалить", "Выделение станет пустым"), a -> Ops.erase(w(), s()));
        add(new Act(c, "Посчитать", "Каких блоков сколько"), null).own = () -> {
            counted = Ops.count(w(), s());
            ed.say("Разных блоков: " + counted.size(), false);
        };

        add(new Act(g, "Как в природе", "Сверху трава, под ней земля, глубже камень", n("depth", "Слоёв земли", 3, 0, 20), Opt.bool("pal", "Из палитры", false, "Первый блок — верх, второй — под ним, третий — глубина")), a -> {
            int[] v = {2 << 4, 3 << 4, 1 << 4};
            if (a.on("pal")) for (int i = 0; i < 3 && i < p().list.size(); i++) v[i] = p().list.get(i).state;
            return Ops.natural(w(), s(), v[0], v[1], v[2], a.i("depth"));
        });
        add(new Act(g, "Покрыть верх", "Слой палитры на всём, что под небом или под потолком", n("n", "Слоёв", 1, 1, 16), Opt.bool("into", "Вместо верхних блоков", false, "Не поверх, а заменить")), a -> Ops.cover(w(), s(), p(), true, a.i("n"), a.on("into"), seed()));
        add(new Act(g, "Покрыть низ", "Слой палитры под всем", n("n", "Слоёв", 1, 1, 16), Opt.bool("into", "Вместо нижних блоков", false, "")), a -> Ops.cover(w(), s(), p(), false, a.i("n"), a.on("into"), seed()));
        add(new Act(g, "Сугробы", "Снег слоями: у стен толще, ступеньки становятся гладкими", n("base", "Толщина", 2, 0, 7)), a -> More.snow(w(), s(), a.i("base")));
        add(new Act(g, "Осушить", "Убрать воду и лаву"), a -> Ops.drain(w(), s()));
        add(new Act(g, "Уронить", "Всё, что висит, падает вниз", Opt.bool("loose", "Только песок и гравий", true, "Иначе падают любые блоки")), a -> More.gravity(w(), s(), a.on("loose")));

        own(s, "Шире", "Выделение растёт во все стороны", () -> sel(s().grown(find("Шире").i("n"))), n("n", "Блоков", 1, 1, 32));
        own(s, "Уже", "Выделение сжимается", () -> sel(s().grown(-find("Уже").i("n"))), n("n", "Блоков", 1, 1, 32));
        own(s, "Гладкий край", "Без зазубрин", () -> sel(More.smooth(s())));
        own(s, "Волнами", "Неровный, как от руки", () -> sel(More.distort(s(), find("Волнами").v("far"), find("Волнами").v("scale"), seed())), n("far", "Насколько", 2, 1, 16), n("scale", "Размер волн", 8, 2, 40));
        own(s, "В ящик", "Ящик вокруг выделенного", () -> sel(Sel.box(s().box())));
        own(s, "По маске", "Только то, что разрешают маски", () -> {
            if (!ed.mask.active()) ed.say("Сначала добавь маску (вкладка «Маски»)", true);
            else {
                Sel o = s();
                sel(o.filter((x, y, z) -> ed.mask.ok(w(), x, y, z, o, 5)));
            }
        });
        own(s, "По палитре", "Остальное из выделения убрать", () -> sel(s().filter((x, y, z) -> p().has(w().get(x, y, z), true))));
        own(s, "Убрать воздух", "Только блоки", () -> sel(s().filter((x, y, z) -> !Info.air(w().get(x, y, z)))));
        own(s, "Поверхность", "Наружный слой", () -> {
            Sel r = new Sel();
            for (int[] q : s().shell()) r.add(q[0], q[1], q[2]);
            sel(r);
        });
        own(s, "Сдвинуть", "Само выделение, блоки на месте", () -> {
            Act a = find("Сдвинуть");
            sel(s().shifted(a.i("x"), a.i("y"), a.i("z")));
        }, n("x", "По x", 0, -200, 200), n("y", "По y", 1, -200, 200), n("z", "По z", 0, -200, 200));
    }

    private static Opt n(String k, String name, double v, double min, double max) {
        return Opt.num(k, name, v, min, max, 1, "");
    }

    private Act add(Act a, Function<Act, Cells> r) {
        a.run = r;
        list.add(a);
        return a;
    }

    private void own(String cat, String name, String about, Runnable r, Opt... o) {
        add(new Act(cat, name, about, o), null).own = r;
    }

    Act find(String name) {
        for (Act a : list) if (a.name.equals(name)) return a;
        throw new IllegalStateException(name);
    }

    private World w() {
        return ed.world();
    }

    private Sel s() {
        return ed.sel;
    }

    private Palette p() {
        return ed.palette;
    }

    private long seed() {
        return ed.seed();
    }

    private void sel(Sel s) {
        ed.sel(s, "replace");
    }

    private Cells edge(boolean top, int n) {
        Sel o = s();
        return Ops.fill(w(), o.filter((x, y, z) -> !o.has(x, y + (top ? n : -n), z)), p(), seed());
    }

    /** Куда ставить новое: перед глазами или в углу выделения. */
    int[] at() {
        double[] e = ed.look;
        Tool.Hit h = Editor.ray(w(), e, new double[] {e[3], e[4], e[5]}, 200, false);
        if (h != null) return h.next();
        return new int[] {(int) Math.floor(e[0] + e[3] * 20), (int) Math.floor(e[1] + e[4] * 20), (int) Math.floor(e[2] + e[5] * 20)};
    }

    void run(Act a) {
        if (!a.name.equals("Поле цветов") && ed.none()) return;
        try {
            if (a.own != null) {
                a.own.run();
                return;
            }
            Cells c = a.run.apply(a);
            if (ed.mask.active()) {
                Cells r = new Cells();
                c.each((x, y, z, b) -> {
                    if (ed.mask.ok(w(), x, y, z, ed.sel, 5)) r.put(x, y, z, b);
                });
                c = r;
            }
            ed.commit(c, a.name);
        } catch (Ops.TooBig | IllegalArgumentException e) {
            ed.say(e.getMessage(), true);
        }
    }
}
