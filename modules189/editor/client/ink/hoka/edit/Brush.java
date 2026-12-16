package ink.hoka.edit;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Кисти: рисование, рельеф, покраска. Ведут мышью — мазки складываются в одну правку и уходят в мир, когда кнопку отпустили. */
final class Brush extends Tool {
    static final String DRAW = "Рисование", LAND = "Рельеф", PAINT = "Покраска";
    private static final int T = 4;

    private final Opt radius, shape;
    private final Map<String, Opt> o = new HashMap<>();
    private Cells stroke;
    private Hit last, seen;
    private long seed;
    /** рельеф столбцами: (x, z) → {исходная высота, нынешняя} */
    private final Map<Long, double[]> cols = new HashMap<>();
    private double level;
    /** точки склона и перехода цветов */
    private int[] a, b;
    private int[] stamped;

    private Brush(String id, String name, String cat, int icon, int dmg, double r, double max, String about) {
        super(id, name, cat, icon, dmg, about);
        radius = opt(Opt.num("r", "Радиус", r, 0, max, 1, "Колесо над миром — больше и меньше"));
        shape = cat.equals(LAND) && column(id) ? null : opt(Opt.choice("shape", "Форма", new String[] {"sphere", "box", "cylinder", "octa"}, new String[] {"шар", "куб", "цилиндр", "ромб"}, "Форма кисти"));
    }

    private static boolean column(String id) {
        return id.equals("raise") || id.equals("flat") || id.equals("slope") || id.equals("nature");
    }

    private Brush with(Opt q) {
        o.put(q.key, opt(q));
        return this;
    }

    private double n(String k) {
        return o.get(k).v;
    }

    private boolean on(String k) {
        return o.get(k).on;
    }

    private String s(String k) {
        return o.get(k).text;
    }

    private static Opt strength(double v) {
        return Opt.num("k", "Сила", v, 5, 100, 5, "Насколько сильно за один проход");
    }

    private static Opt fall() {
        return Opt.choice("fall", "Край", new String[] {"smooth", "line", "ball", "none"}, new String[] {"мягкий", "прямой", "круглый", "резкий"}, "Как сила убывает к краю кисти");
    }

    static List<Tool> all() {
        List<Tool> l = new ArrayList<>();
        l.add(new Brush("draw", "Рисовать", DRAW, 280, 0, 2, 48, "Веди мышью — за ней остаются блоки палитры")
                .with(Opt.choice("over", "Куда", new String[] {"air", "all", "solid"}, new String[] {"на пустое", "везде", "вместо блоков"}, "Что можно занять"))
                .with(Opt.bool("out", "Снаружи", true, "Середина кисти — перед блоком, а не в нём"))
                .with(Opt.bool("plane", "В плоскости", false, "Держаться плоскости первого касания: ровные стены и полы")));
        l.add(new Brush("erase", "Стирать", DRAW, 325, 0, 2, 48, "Веди мышью — блоки исчезают")
                .with(Opt.bool("only", "Только блоки палитры", false, "Остальное не трогать")));
        l.add(new Brush("sculpt", "Лепить", DRAW, 337, 0, 6, 32, "Как глина: наращивает поверхность, с «вглубь» — снимает")
                .with(strength(50)).with(fall()).with(Opt.bool("in", "Вглубь", false, "Снимать, а не наращивать"))
                .with(Opt.bool("pal", "Блоки из палитры", false, "Иначе — такие же, как вокруг")));
        l.add(new Brush("rock", "Скала", DRAW, 1, 5, 6, 32, "Клик — камень неровной формы, каждый раз другой")
                .with(Opt.num("rough", "Неровность", 40, 0, 100, 5, "Насколько бугристый")).with(Opt.num("size", "Размер бугров", 5, 1, 20, 1, ""))
                .with(Opt.num("meld", "Срастаться", 30, 0, 100, 5, "Насколько плавно переходит в землю")));
        l.add(new Brush("script", "По формуле", DRAW, 386, 0, 6, 32, "Своя кисть: формула решает, что поставить в каждую клетку")
                .with(Opt.text("f", "Формула", "r < 0.6 + noise(5)*0.6", Formula.HELP)));

        l.add(new Brush("raise", "Поднять и опустить", LAND, 2, 0, 10, 48, "Веди мышью — земля растёт холмом или опускается")
                .with(Opt.choice("dir", "Куда", new String[] {"up", "down"}, new String[] {"вверх", "вниз"}, "С Ctrl — наоборот")).with(strength(40)).with(fall())
                .with(Opt.num("noise", "Неровность", 0, 0, 100, 5, "Добавить случайных бугров")).with(Opt.num("cap", "Не выше", 0, 0, 200, 1, "Предел высоты над началом; 0 — без предела")));
        l.add(new Brush("flat", "Выровнять", LAND, 3, 0, 8, 48, "Ровняет землю под высоту, где начал вести")
                .with(Opt.choice("side", "Что делать", new String[] {"both", "cut", "fill"}, new String[] {"и то и то", "срезать", "засыпать"}, "")).with(strength(60)).with(fall())
                .with(Opt.bool("lock", "Своя высота", false, "Не там, где начал, а вот такая")).with(Opt.num("y", "Высота", 64, -15000, 15000, 1, "")));
        l.get(l.size() - 1).opts.get(5).when(((Brush) l.get(l.size() - 1)).lockOn());
        l.add(new Brush("slope", "Склон", LAND, 53, 0, 8, 48, "Два клика — начало и конец склона; дальше веди мышью между ними").with(fall()).with(strength(100)));
        l.add(new Brush("smooth", "Сгладить", LAND, 80, 0, 7, 32, "Убирает ступеньки и бугры, уступы становятся плавными")
                .with(Opt.num("core", "Размах", 2, 1, 4, 1, "Сколько блоков вокруг учитывать")).with(Opt.num("bias", "Больше или меньше", 0, -100, 100, 10, "Вправо — земля прирастает, влево — тает")).with(fall()));
        l.add(new Brush("weld", "Срастить", LAND, 82, 0, 6, 32, "Заполняет щели и углы между блоками").with(Opt.num("core", "Размах", 2, 1, 4, 1, "")).with(strength(50)).with(fall()));
        l.add(new Brush("melt", "Растопить", LAND, 79, 0, 6, 32, "Съедает острые углы и торчащие блоки").with(Opt.num("core", "Размах", 2, 1, 4, 1, "")).with(strength(50)).with(fall()));
        l.add(new Brush("rough", "Шероховатость", LAND, 13, 0, 7, 32, "Случайно добавляет и убирает блоки на поверхности")
                .with(Opt.num("add", "Добавлять, %", 15, 0, 100, 5, "")).with(Opt.num("cut", "Убирать, %", 15, 0, 100, 5, "")).with(fall()));
        l.add(new Brush("distort", "Исказить", LAND, 381, 0, 8, 32, "Сдвигает блоки волнами — прямое становится кривым")
                .with(Opt.num("far", "Насколько", 3, 1, 12, 0.5, "Сдвиг в блоках")).with(Opt.num("scale", "Размер волн", 8, 2, 40, 1, "")).with(fall()));
        l.add(new Brush("shatter", "Расколоть", LAND, 4, 0, 8, 32, "Режет камень трещинами")
                .with(Opt.num("scale", "Размер осколков", 6, 2, 30, 1, "")).with(Opt.num("width", "Ширина трещин", 1, 0.5, 5, 0.5, ""))
                .with(Opt.bool("pal", "Залить палитрой", false, "Не пустота, а блоки палитры")));
        l.add(new Brush("nature", "Живая земля", LAND, 31, 1, 8, 48, "Превращает поверхность: луг, пустыня, снег, поле…")
                .with(Opt.choice("kind", "Во что", new String[] {"meadow", "forest", "desert", "snow", "stone", "field", "sea", "mud"}, new String[] {"луг", "лес", "пустыня", "снег", "камень", "поле", "дно", "грязь"}, ""))
                .with(Opt.num("plants", "Растения, %", 25, 0, 100, 5, "Сколько травы, цветов, кустов")));

        l.add(new Brush("paint", "Красить", PAINT, 351, 1, 4, 48, "Меняет блоки на палитру, форма остаётся")
                .with(Opt.bool("skin", "Только поверхность", true, "Внутренние блоки не трогать")).with(Opt.bool("keep", "Сохранять поворот", true, "Ступеньки и двери смотрят туда же"))
                .with(Opt.num("k", "Плотность, %", 100, 5, 100, 5, "Меньше — вкраплениями")).with(fall()));
        l.get(l.size() - 1).opts.get(5).text = "none";
        l.add(new Brush("noisepaint", "Красить шумом", PAINT, 351, 4, 8, 48, "Раскладывает палитру пятнами: первый блок — низкий шум, последний — высокий")
                .with(Opt.choice("noise", "Узор", Noise.KINDS, Noise.NAMES, "")).with(Opt.num("scale", "Размер пятен", 8, 1, 60, 1, "")).with(Opt.num("jit", "Размытость", 30, 0, 200, 10, "Насколько рваная граница"))
                .with(Opt.bool("skin", "Только поверхность", true, "")));
        l.add(new Brush("gradient", "Переход", PAINT, 351, 14, 8, 48, "Два клика — от какой точки к какой идёт палитра; дальше крась")
                .with(Opt.choice("way", "Как", new String[] {"line", "up", "ball"}, new String[] {"по линии", "по высоте", "кругами"}, "По линии — от первой точки ко второй; кругами — от первой наружу"))
                .with(Opt.num("jit", "Размытость", 60, 0, 300, 10, "")).with(Opt.bool("skin", "Только поверхность", true, "")));
        l.add(new Brush("blend", "Смешать", PAINT, 351, 7, 6, 32, "Перемешивает соседние блоки: резкая граница становится рваной")
                .with(Opt.num("far", "Откуда брать", 3, 1, 10, 1, "Не дальше стольких блоков")).with(Opt.num("k", "Сила, %", 40, 5, 100, 5, "")).with(fall()));
        l.add(new Brush("stamp", "Штамп", PAINT, 6, 0, 10, 60, "Ставит скопированную постройку снова и снова: лес, камни, дома")
                .with(Opt.num("gap", "Не ближе", 6, 1, 60, 1, "Между соседними")).with(Opt.bool("turn", "Случайный поворот", true, "")).with(Opt.bool("flip", "Случайное отражение", true, ""))
                .with(Opt.num("dy", "Выше или ниже", 0, -20, 20, 1, "")).with(Opt.bool("ground", "До земли", true, "Низ постройки продолжить вниз, чтобы не висела")));
        return l;
    }

    private java.util.function.BooleanSupplier lockOn() {
        return () -> on("lock");
    }

    /** Две первые точки ставят кликом, потом красят. */
    private boolean points() {
        return id.equals("slope") || id.equals("gradient") && !s("way").equals("up") || id.equals("gradient") && s("way").equals("up");
    }

    // ---------- мышь ----------

    @Override
    void down(Hit h) {
        if (h == null) return;
        if (points() && b == null) {
            if (a == null) a = new int[] {h.x, h.y, h.z};
            else if (h.x != a[0] || h.y != a[1] || h.z != a[2]) b = new int[] {h.x, h.y, h.z};
            return;
        }
        stroke = new Cells();
        cols.clear();
        stamped = null;
        seed = ctx.seed();
        level = h.y;
        last = h;
        dab(h);
    }

    @Override
    void move(Hit h) {
        seen = h;
        if (stroke == null || h == null) return;
        if (id.equals("draw") && on("plane")) h = plane(h);
        if (h == null || id.equals("rock")) return;
        // мышь прыгнула — пройти весь путь, чтобы мазок был без дырок
        double d = Curve.dist(last.p, h.p), step = Math.max(1, radius.v / (column(id) || cat.equals(LAND) ? 2 : 3));
        if (d < step && !id.equals("draw") && !id.equals("erase") || h.x == last.x && h.y == last.y && h.z == last.z && !hold()) return;
        int n = (int) Math.min(24, Math.ceil(d / step));
        for (int i = 1; i <= n; i++) {
            double t = i / (double) n;
            double[] p = {last.p[0] + (h.p[0] - last.p[0]) * t, last.p[1] + (h.p[1] - last.p[1]) * t, last.p[2] + (h.p[2] - last.p[2]) * t};
            dab(i == n ? h : new Hit((int) Math.round(last.x + (h.x - last.x) * t), (int) Math.round(last.y + (h.y - last.y) * t), (int) Math.round(last.z + (h.z - last.z) * t), h.side, p));
        }
        last = h;
    }

    private boolean hold() {
        return false;
    }

    /** Рельеф растёт и пока мышь стоит: зовётся с тиком игры. */
    void tick() {
        if (stroke != null && last != null && (id.equals("raise") || id.equals("sculpt") || id.equals("flat") || id.equals("smooth"))) dab(last);
    }

    private Hit plane(Hit h) {
        int ax = last.side >> 1; // 0 — y, 1 — z, 2 — x
        double[] e = ctx.eye();
        int i = ax == 0 ? 1 : ax == 1 ? 2 : 0;
        double at = (i == 0 ? last.x : i == 1 ? last.y : last.z) + 0.5;
        if (Math.abs(e[3 + i]) < 1e-4) return null;
        double t = (at - e[i]) / e[3 + i];
        if (t < 0 || t > 400) return null;
        double[] p = {e[0] + e[3] * t, e[1] + e[4] * t, e[2] + e[5] * t};
        return new Hit((int) Math.floor(p[0]), (int) Math.floor(p[1]), (int) Math.floor(p[2]), last.side, p);
    }

    @Override
    void hover(Hit h) {
        seen = h;
    }

    @Override
    void up() {
        Cells c = stroke;
        stroke = null;
        if (c != null && !c.isEmpty()) ctx.commit(c, name);
    }

    @Override
    boolean cancel() {
        boolean was = stroke != null || a != null;
        stroke = null;
        a = b = null;
        return was;
    }

    @Override
    boolean wheel(int d) {
        radius.num(radius.v + d * (radius.v >= 16 ? 2 : 1));
        return true;
    }

    @Override
    Cells ghost() {
        return stroke;
    }

    @Override
    String hint() {
        if (points() && b == null) return a == null ? "Клик — первая точка" : "Клик — вторая точка, Esc — сначала";
        return about + (points() ? ". Esc — новые точки" : "");
    }

    @Override
    void lines(List<double[]> out) {
        if (a != null) cell(out, a[0], a[1], a[2], 0xFFD65A);
        if (b != null) {
            cell(out, b[0], b[1], b[2], 0xFFD65A);
            out.add(new double[] {a[0] + 0.5, a[1] + 0.5, a[2] + 0.5, b[0] + 0.5, b[1] + 0.5, b[2] + 0.5, 0xFFD65A});
        }
        Hit h = seen;
        if (h == null) return;
        double cx = h.x + 0.5, cy = h.y + 0.5, cz = h.z + 0.5, r = radius.v + 0.5;
        if (id.equals("draw") && on("out")) {
            int[] d = Sel.SIDES[h.side];
            cx += d[0];
            cy += d[1];
            cz += d[2];
        }
        if (shape != null && shape.is("box")) {
            boxLines(out, cx - r, cy - r, cz - r, cx + r, cy + r, cz + r, 0x2EE6FF);
            return;
        }
        int n = Math.max(16, Math.min(64, (int) (r * 6)));
        for (int k = 0; k < (shape == null ? 1 : 3); k++) for (int i = 0; i < n; i++) {
            double p = 2 * Math.PI * i / n, q = 2 * Math.PI * (i + 1) / n;
            double a0 = Math.cos(p) * r, b0 = Math.sin(p) * r, a1 = Math.cos(q) * r, b1 = Math.sin(q) * r;
            out.add(k == 0 ? new double[] {cx + a0, cy, cz + b0, cx + a1, cy, cz + b1, 0x2EE6FF} : k == 1 ? new double[] {cx + a0, cy + b0, cz, cx + a1, cy + b1, cz, 0x2EE6FF} : new double[] {cx, cy + a0, cz + b0, cx, cy + a1, cz + b1, 0x2EE6FF});
        }
    }

    // ---------- мазок ----------

    private interface Dot {
        /** d — 0 в середине, 1 на краю */
        void at(int x, int y, int z, double d);
    }

    private void each(int cx, int cy, int cz, Dot f) {
        int r = radius.i();
        double k = r + 0.35;
        for (int y = -r; y <= r; y++) for (int z = -r; z <= r; z++) for (int x = -r; x <= r; x++) {
            double d = Shape.in(shape == null ? "sphere" : shape.text, x / k, y / k, z / k, 4, 0);
            if (d <= 1) f.at(cx + x, cy + y, cz + z, d);
        }
    }

    private double edge(double d) {
        String f = o.containsKey("fall") ? s("fall") : "none";
        switch (f) {
            case "smooth": return d >= 1 ? 0 : 1 - d * d * (3 - 2 * d);
            case "line": return Math.max(0, 1 - d);
            case "ball": return Math.sqrt(Math.max(0, 1 - d * d));
            default: return 1;
        }
    }

    private boolean free(World w, int x, int y, int z) {
        return ctx.mask().ok(w, x, y, z, ctx.sel(), 7);
    }

    private void put(int x, int y, int z, int v) {
        Ops.put(stroke, ctx.world(), x, y, z, v);
    }

    private void dab(Hit h) {
        try {
            World w = stroke.over(ctx.world());
            if (column(id)) land(w, h);
            else if (id.equals("smooth") || id.equals("weld") || id.equals("melt") || id.equals("sculpt") || id.equals("distort") || id.equals("blend")) body(w, h);
            else if (id.equals("stamp")) stamp(h);
            else plain(w, h);
        } catch (Ops.TooBig e) {
            ctx.say("Мазок слишком большой: " + e.getMessage(), true);
            up();
        }
    }

    /** Кисти, которым хватает самой клетки. */
    private void plain(World w, Hit h) {
        int[] c = id.equals("draw") && on("out") ? h.next() : new int[] {h.x, h.y, h.z};
        Palette p = ctx.palette();
        switch (id) {
            case "draw" -> each(c[0], c[1], c[2], (x, y, z, d) -> {
                int v = ctx.world().get(x, y, z);
                boolean air = Info.air(v) || Info.liquid(v);
                if ((s("over").equals("air") && !air || s("over").equals("solid") && air) || !free(ctx.world(), x, y, z)) return;
                put(x, y, z, p.at(seed, x, y, z));
            });
            case "erase" -> each(c[0], c[1], c[2], (x, y, z, d) -> {
                int v = w.get(x, y, z);
                if (Info.air(v) || on("only") && !p.has(v, true) || !free(w, x, y, z)) return;
                put(x, y, z, 0);
            });
            case "rock" -> {
                double r = radius.v + 0.5, rough = n("rough") / 100, meld = n("meld") / 100;
                int q = (int) Math.ceil(r * 1.6);
                long s = seed + h.x * 31L + h.z * 17L;
                for (int y = -q; y <= q; y++) for (int z = -q; z <= q; z++) for (int x = -q; x <= q; x++) {
                    double d = Math.sqrt(x * x + y * y * 1.3 + z * z) / r;
                    if (d > 1.6) continue;
                    d += (Noise.at("smooth", s, h.x + x, h.y + y, h.z + z, n("size"), 2) - 0.5) * rough * 2;
                    if (d > 1 && meld > 0 && d < 1.5) { // у земли камень расползается
                        int near = 0;
                        for (int i = 1; i <= 3; i++) if (Info.solid(ctx.world().get(h.x + x, h.y + y - i, h.z + z))) near++;
                        d -= meld * near / 6.0;
                    }
                    if (d > 1 || Info.solid(ctx.world().get(h.x + x, h.y + y, h.z + z)) || !free(ctx.world(), h.x + x, h.y + y, h.z + z)) continue;
                    put(h.x + x, h.y + y, h.z + z, p.at(seed, h.x + x, h.y + y, h.z + z));
                }
            }
            case "script" -> {
                Formula f = Formula.of(s("f"));
                if (f == null) {
                    ctx.say("Формула: " + Formula.why(s("f")), true);
                    stroke = null;
                    return;
                }
                Formula.Ctx q = new Formula.Ctx();
                q.w = ctx.world();
                q.seed = seed;
                int r = radius.i();
                each(h.x, h.y, h.z, (x, y, z, d) -> {
                    q.x = x - h.x;
                    q.y = y - h.y;
                    q.z = z - h.z;
                    q.wx = x;
                    q.wy = y;
                    q.wz = z;
                    q.r = r == 0 ? 0 : Math.sqrt(q.x * q.x + q.y * q.y + q.z * q.z) / r;
                    double v = f.get(q);
                    if (!(v > 0) || !free(ctx.world(), x, y, z)) return;
                    put(x, y, z, v >= 65536 ? (int) v - 65536 & 65535 : v > 1 ? Math.min(4094, (int) v) << 4 : p.at(seed, x, y, z));
                });
            }
            case "rough" -> {
                List<int[]> out = new ArrayList<>();
                each(h.x, h.y, h.z, (x, y, z, d) -> {
                    boolean solid = Info.solid(w.get(x, y, z));
                    if (!free(w, x, y, z)) return;
                    int open = 0;
                    for (int[] q : Sel.SIDES) if (Info.solid(w.get(x + q[0], y + q[1], z + q[2])) != solid) open++;
                    if (open == 0) return;
                    double k = edge(d) * open / 3.0 / 100;
                    double u = Noise.rnd(seed + stroke.size(), x, y, z);
                    if (solid && u < n("cut") * k) out.add(new int[] {x, y, z, 0});
                    else if (!solid && u < n("add") * k) out.add(new int[] {x, y, z, Ops.common(w, x, y, z, 1, p.first())});
                });
                for (int[] q : out) put(q[0], q[1], q[2], q[3]);
            }
            case "shatter" -> each(h.x, h.y, h.z, (x, y, z, d) -> {
                if (!Info.solid(ctx.world().get(x, y, z)) || !free(ctx.world(), x, y, z)) return;
                double[] q = Noise.cells(seed / 1000, x / n("scale"), y / n("scale"), z / n("scale"), 1);
                if ((q[1] - q[0]) * n("scale") < n("width")) put(x, y, z, on("pal") ? p.at(seed, x, y, z) : 0);
            });
            case "paint", "noisepaint", "gradient" -> each(h.x, h.y, h.z, (x, y, z, d) -> {
                int v = ctx.world().get(x, y, z);
                if (Info.air(v) || Info.liquid(v) || on("skin") && !Mask.open(ctx.world(), x, y, z) || !free(ctx.world(), x, y, z)) return;
                int q;
                if (id.equals("paint")) {
                    if (Noise.rnd(seed + 3, x, y, z) * 100 >= n("k") * edge(d)) return;
                    q = p.at(seed, x, y, z);
                    if (on("keep") && (q & 15) == 0) q |= turned(v, q);
                } else if (id.equals("noisepaint")) {
                    q = p.along(Noise.at(s("noise"), seed / 1000, x, y, z, n("scale"), 2), n("jit") / 100, Noise.rnd(seed, x, y, z));
                } else q = p.along(way(x, y, z), n("jit") / 100, Noise.rnd(seed, x, y, z));
                put(x, y, z, q);
            });
            default -> { }
        }
    }

    /** Вид прежнего блока, если новый такой же породы (ступенька на ступеньку), иначе 0. */
    private static int turned(int was, int now) {
        boolean a = Info.turn(Info.RIGHT, was) != was, b = Info.turn(Info.RIGHT, now) != now || Info.turn(Info.RIGHT, now | 1) != (now | 1);
        return a && b && Info.full(was) == Info.full(now) ? was & 15 : 0;
    }

    private double way(int x, int y, int z) {
        double[] v = {b[0] - a[0], b[1] - a[1], b[2] - a[2]}, p = {x - a[0], y - a[1], z - a[2]};
        double len = v[0] * v[0] + v[1] * v[1] + v[2] * v[2];
        if (s("way").equals("up")) return v[1] == 0 ? 0 : p[1] / v[1];
        if (s("way").equals("ball")) return Math.sqrt((p[0] * p[0] + p[1] * p[1] + p[2] * p[2]) / len);
        return (p[0] * v[0] + p[1] * v[1] + p[2] * v[2]) / len;
    }

    // ---------- объёмные: смотрят на соседей ----------

    /** Кусок мира в массиве: соседей читают сотни раз. */
    private static final class Grab implements World {
        final int x0, y0, z0, n;
        final char[] d;
        final boolean[] solid;

        Grab(World w, int cx, int cy, int cz, int r) {
            x0 = cx - r;
            y0 = cy - r;
            z0 = cz - r;
            n = r * 2 + 1;
            d = new char[n * n * n];
            solid = new boolean[d.length];
            for (int y = 0; y < n; y++) for (int z = 0; z < n; z++) for (int x = 0; x < n; x++) {
                int i = (y * n + z) * n + x;
                d[i] = (char) w.get(x0 + x, y0 + y, z0 + z);
                solid[i] = Info.solid(d[i]);
            }
        }

        int i(int x, int y, int z) {
            x -= x0;
            y -= y0;
            z -= z0;
            return x < 0 || y < 0 || z < 0 || x >= n || y >= n || z >= n ? -1 : (y * n + z) * n + x;
        }

        @Override
        public int get(int x, int y, int z) {
            int i = i(x, y, z);
            return i < 0 ? 0 : d[i];
        }

        /** Доля твёрдого вокруг, ближние важнее. */
        double share(int x, int y, int z, int r) {
            double s = 0, all = 0;
            for (int j = -r; j <= r; j++) for (int k = -r; k <= r; k++) for (int i = -r; i <= r; i++) {
                double e = Math.exp(-(i * i + j * j + k * k) / (double) (r * r));
                int q = i(x + i, y + j, z + k);
                all += e;
                if (q >= 0 && solid[q]) s += e;
            }
            return s / all;
        }
    }

    private void body(World w, Hit h) {
        int core = o.containsKey("core") ? (int) n("core") : 2;
        int far = id.equals("distort") ? (int) Math.ceil(n("far")) + 1 : id.equals("blend") ? (int) n("far") + 1 : core + 1;
        Grab g = new Grab(w, h.x, h.y, h.z, radius.i() + far);
        Palette p = ctx.palette();
        List<int[]> out = new ArrayList<>();
        each(h.x, h.y, h.z, (x, y, z, d) -> {
            int v = g.get(x, y, z);
            boolean solid = Info.solid(v);
            double e = edge(d);
            if (id.equals("distort")) {
                double f = n("far") * e, sc = n("scale");
                int n = g.get((int) Math.floor(x + 0.5 + Noise.smooth(seed, x / sc, y / sc, z / sc) * f * 1.6), (int) Math.floor(y + 0.5 + Noise.smooth(seed + 9, x / sc, y / sc, z / sc) * f * 1.6), (int) Math.floor(z + 0.5 + Noise.smooth(seed + 18, x / sc, y / sc, z / sc) * f * 1.6));
                if (n != v && free(g, x, y, z)) out.add(new int[] {x, y, z, n});
                return;
            }
            if (id.equals("blend")) {
                if (!Info.full(v) || !Mask.open(g, x, y, z) || Noise.rnd(seed + stroke.size(), x, y, z) * 100 >= n("k") * e || !free(g, x, y, z)) return;
                int f = (int) n("far");
                long s = Noise.hash(seed + stroke.size() + 1, x, y, z);
                for (int i = 0; i < 12; i++, s = s * 6364136223846793005L + 1442695040888963407L) {
                    int ax = x + (int) Math.floorMod(s >>> 20, 2L * f + 1) - f, ay = y + (int) Math.floorMod(s >>> 33, 2L * f + 1) - f, az = z + (int) Math.floorMod(s >>> 45, 2L * f + 1) - f, n = g.get(ax, ay, az);
                    if (!Info.full(n) || !Mask.open(g, ax, ay, az)) continue;
                    if (n != v) out.add(new int[] {x, y, z, n});
                    return;
                }
                return;
            }
            double need = 0.5, share = g.share(x, y, z, core);
            switch (id) {
                case "smooth" -> {
                    need -= n("bias") / 100 * 0.2;
                    if (e < 0.15) return;
                }
                case "weld" -> {
                    if (solid) return;
                    need = 0.5 - 0.16 * n("k") / 100 * e;
                }
                case "melt" -> {
                    if (!solid) return;
                    need = 0.5 + 0.16 * n("k") / 100 * e;
                }
                default -> { // лепка: порог плывёт — поверхность наползает
                    double q = 0.45 * n("k") / 100 * e;
                    if (on("in") ? !solid : solid) return;
                    need = on("in") ? 0.5 + q : 0.5 - q;
                }
            }
            if (share > need == solid || !free(g, x, y, z)) return;
            if (solid) out.add(new int[] {x, y, z, around(g, x, y, z)});
            else if (Info.air(v) || Info.liquid(v) || !Info.solid(v)) out.add(new int[] {x, y, z, o.containsKey("pal") && on("pal") ? p.at(seed, x, y, z) : Ops.common(g, x, y, z, core, p.first())});
        });
        for (int[] q : out) put(q[0], q[1], q[2], q[3]);
    }

    /** Убрали блок: рядом вода — пусть будет вода. */
    private static int around(World g, int x, int y, int z) {
        for (int k = 1; k < 6; k++) {
            int v = g.get(x + Sel.SIDES[k][0], y + Sel.SIDES[k][1], z + Sel.SIDES[k][2]);
            if (Info.liquid(v)) return v;
        }
        return 0;
    }

    // ---------- рельеф столбцами ----------

    /** Верх земли в столбце рядом с высотой y; MIN_VALUE — нет. */
    static int surface(World w, int x, int y, int z, int range) {
        if (Info.ground(w.get(x, y, z))) {
            for (int i = y; i <= y + range; i++) if (!Info.ground(w.get(x, i + 1, z))) return i;
            return Integer.MIN_VALUE;
        }
        for (int i = y; i >= y - range; i--) if (Info.ground(w.get(x, i, z))) return i;
        return Integer.MIN_VALUE;
    }

    /** Столбец стал высотой h1 вместо h0: верхние слои и растения едут вместе с поверхностью. */
    private void column(World w, int x, int z, int h0, int h1) {
        int d = h1 - h0, top = Math.max(h0, h1) + 3, low = Math.min(h0, h1) - T;
        int deep = w.get(x, h0 - T, z);
        if (!Info.ground(deep)) deep = w.get(x, h0, z);
        int over = w.get(x, h0 + 1, z);
        for (int y = low; y <= top; y++) {
            int v;
            if (y > h1) {
                int k = y - h1;
                v = k <= 2 ? plant(w, x, h0 + k, z) : 0; // трава и цветы едут вместе с землёй
                if (v == 0) v = y > h0 ? y <= h0 + 2 && plant(w, x, y, z) != 0 ? 0 : w.get(x, y, z) : Info.liquid(over) ? over : 0;
            } else if (y > h1 - T) v = w.get(x, y - d, z);
            else v = y > h0 - T ? deep : w.get(x, y, z);
            put(x, y, z, v);
        }
    }

    private static int plant(World w, int x, int y, int z) {
        int b = w.get(x, y, z);
        return Info.solid(b) || Info.liquid(b) ? 0 : b;
    }

    private void land(World over, Hit h) {
        World w = ctx.world();
        int r = radius.i();
        if (id.equals("flat") && on("lock")) level = n("y");
        for (int dz = -r; dz <= r; dz++) for (int dx = -r; dx <= r; dx++) {
            double d = Math.sqrt(dx * dx + dz * dz) / (r + 0.35);
            if (d > 1) continue;
            int x = h.x + dx, z = h.z + dz;
            long k = (long) x << 32 | z & 0xFFFFFFFFL;
            double[] c = cols.get(k);
            if (c == null) {
                int s = surface(w, x, h.y, z, Math.max(8, r + 4));
                if (s == Integer.MIN_VALUE || !free(w, x, s, z)) continue;
                cols.put(k, c = new double[] {s, s});
            }
            if (id.equals("nature")) {
                if (c[1] != -1e9) nature(w, x, (int) c[0], z);
                c[1] = -1e9; // по разу на столбец
                continue;
            }
            double e = edge(d), want = c[1], was = c[1];
            switch (id) {
                case "raise" -> {
                    double v = e * n("k") / 100;
                    if (n("noise") > 0) v *= 1 + (Noise.at("smooth", seed / 1000, x, 0, z, 6, 2) - 0.5) * n("noise") / 25;
                    want = c[1] + (s("dir").equals("down") ? -v : v);
                    if (n("cap") > 0) want = Math.max(level - n("cap"), Math.min(level + n("cap"), want));
                }
                case "flat" -> {
                    if (s("side").equals("cut") && c[1] <= level || s("side").equals("fill") && c[1] >= level) continue;
                    want = c[1] + (level - c[1]) * Math.min(1, e * n("k") / 100);
                    if (Math.abs(want - level) < 0.3) want = level;
                }
                default -> {
                    double vx = b[0] - a[0], vz = b[2] - a[2], len = vx * vx + vz * vz;
                    double t = len == 0 ? 0 : Math.max(0, Math.min(1, ((x - a[0]) * vx + (z - a[2]) * vz) / len));
                    want = c[1] + (a[1] + (b[1] - a[1]) * t - c[1]) * Math.min(1, e * n("k") / 100 * 2);
                }
            }
            c[1] = want;
            if (Math.round(want) != Math.round(was)) column(w, x, z, (int) c[0], (int) Math.round(want));
        }
    }

    private void nature(World w, int x, int y, int z) {
        double u = Noise.rnd(seed, x, 0, z), p = n("plants") / 100;
        int over = w.get(x, y + 1, z), top, under, plant = 0;
        long s = Noise.hash(seed + 1, x, 0, z) >>> 8;
        boolean grow = Noise.rnd(seed + 2, x, 0, z) < p;
        switch (s("kind")) {
            case "forest" -> {
                top = u < 0.7 ? 3 << 4 | 2 : u < 0.85 ? 2 << 4 : 3 << 4 | 1;
                under = 3 << 4;
                plant = new int[] {31 << 4 | 2, 31 << 4 | 2, 31 << 4 | 1, 39 << 4, 40 << 4}[(int) (s % 5)];
            }
            case "desert" -> {
                top = 12 << 4;
                under = 24 << 4;
                plant = s % 6 == 0 ? 81 << 4 : 32 << 4;
                grow &= s % 3 == 0;
            }
            case "snow" -> {
                top = u < 0.9 ? 2 << 4 : 80 << 4;
                under = 3 << 4;
                plant = 78 << 4;
                grow = true;
            }
            case "stone" -> {
                top = u < 0.6 ? 1 << 4 : u < 0.8 ? 1 << 4 | 5 : u < 0.93 ? 4 << 4 : 13 << 4;
                under = 1 << 4;
                grow = false;
            }
            case "field" -> {
                top = 60 << 4 | 7;
                under = 3 << 4;
                plant = 59 << 4 | (int) (s % 3) + 5;
                grow |= p > 0;
            }
            case "sea" -> {
                top = u < 0.6 ? 12 << 4 : u < 0.85 ? 13 << 4 : 82 << 4;
                under = 12 << 4;
                grow = false;
            }
            case "mud" -> {
                top = u < 0.5 ? 3 << 4 | 1 : u < 0.8 ? 3 << 4 : 13 << 4;
                under = 3 << 4;
                plant = 32 << 4;
                grow &= s % 4 == 0;
            }
            default -> {
                top = 2 << 4;
                under = 3 << 4;
                plant = s % 9 < 6 ? 31 << 4 | 1 : s % 9 == 6 ? 37 << 4 : 38 << 4 | (int) (s / 9 % 9);
            }
        }
        put(x, y, z, top);
        for (int i = 1; i < T; i++) if (Info.ground(w.get(x, y - i, z))) put(x, y - i, z, under);
        if (Info.liquid(over) || Info.solid(over)) return;
        put(x, y + 1, z, grow ? plant : 0);
        if (over >> 4 == 175) put(x, y + 2, z, 0); // верх двойного растения остался бы висеть
    }

    // ---------- штамп ----------

    private void stamp(Hit h) {
        Clip c = ctx.clip();
        if (c == null) {
            ctx.say("Сначала скопируй постройку: выдели и нажми Ctrl+C", true);
            stroke = null;
            return;
        }
        double gap = n("gap");
        if (stamped != null && Math.hypot(h.x - stamped[0], h.z - stamped[1]) < gap) return;
        int r = radius.i(), tries = r == 0 ? 1 : Math.max(1, (int) (Math.PI * r * r / (gap * gap) / 2));
        List<int[]> done = new ArrayList<>();
        for (int i = 0; i < tries * 4 && done.size() < tries; i++) {
            double q = Noise.rnd(seed, h.x + i, h.y, h.z) * 2 * Math.PI, far = Math.sqrt(Noise.rnd(seed + 1, h.x + i, h.y, h.z)) * r;
            int x = h.x + (int) Math.round(Math.cos(q) * far), z = h.z + (int) Math.round(Math.sin(q) * far);
            if (done.stream().anyMatch(v -> Math.hypot(v[0] - x, v[1] - z) < gap)) continue;
            int y = surface(ctx.world(), x, h.y, z, r + 8);
            if (y == Integer.MIN_VALUE || !free(ctx.world(), x, y, z)) continue;
            long s = Noise.hash(seed + 2, x, y, z) >>> 4;
            Clip k = c;
            if (on("turn")) for (int t = 0; t < s % 4; t++) k = k.turned(Info.RIGHT);
            if (on("flip") && (s >> 3) % 2 == 0) k = k.turned(Info.FLIP_X);
            Place p = new Place(k, x, y + 1 + (int) n("dy"), z, name);
            p.ground = on("ground");
            stroke.addAll(p.cells(ctx.world(), ctx.mask(), ctx.sel(), seed));
            done.add(new int[] {x, z});
        }
        stamped = new int[] {h.x, h.z};
    }
}
