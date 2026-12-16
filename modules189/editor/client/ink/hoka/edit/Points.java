package ink.hoka.edit;

import java.util.ArrayList;
import java.util.List;

/** Инструменты по точкам: путь, тело по вершинам, линейка, пометки. */
abstract class Points extends Tool {
    final List<int[]> pts = new ArrayList<>();
    private Cells ghost;
    private Hit seen;
    /** точка, которую тащат */
    private int held = -1;
    /** ставить точку перед блоком, а не в нём */
    Opt out;

    Points(String id, String name, String cat, int icon, int dmg, String about) {
        super(id, name, cat, icon, dmg, about);
    }

    static List<Tool> draw() {
        List<Tool> l = new ArrayList<>();
        l.add(new PathTool());
        l.add(new Hull());
        return l;
    }

    static List<Tool> other() {
        List<Tool> l = new ArrayList<>();
        l.add(new Ruler());
        l.add(new Notes());
        return l;
    }

    /** Что построится из точек; null — ничего. */
    Cells build() {
        return null;
    }

    void dirty() {
        ghost = null;
    }

    Opt live(Opt o) {
        o.changed = this::dirty;
        return opt(o);
    }

    private int[] cell(Hit h) {
        return out != null && out.on ? h.next() : new int[] {h.x, h.y, h.z};
    }

    @Override
    void down(Hit h) {
        if (h == null) return;
        int[] c = cell(h);
        for (int i = 0; i < pts.size(); i++) {
            int[] p = pts.get(i);
            if (p[0] == h.x && p[1] == h.y && p[2] == h.z || p[0] == c[0] && p[1] == c[1] && p[2] == c[2]) {
                held = i;
                return;
            }
        }
        pts.add(c);
        dirty();
    }

    @Override
    void move(Hit h) {
        if (held < 0 || h == null) return;
        pts.set(held, cell(h));
        dirty();
    }

    @Override
    void up() {
        held = -1;
    }

    @Override
    void hover(Hit h) {
        seen = h;
    }

    /** Убрать последнюю точку. */
    boolean pop() {
        if (pts.isEmpty()) return false;
        pts.remove(pts.size() - 1);
        dirty();
        return true;
    }

    @Override
    boolean cancel() {
        boolean was = !pts.isEmpty();
        pts.clear();
        dirty();
        return was;
    }

    @Override
    boolean enter() {
        Cells c = ghost();
        if (c == null || c.isEmpty()) return false;
        ctx.commit(c, name);
        pts.clear();
        dirty();
        return true;
    }

    @Override
    Cells ghost() {
        if (ghost == null && !pts.isEmpty()) try {
            ghost = build();
        } catch (Ops.TooBig e) {
            ctx.say(e.getMessage(), true);
            ghost = new Cells();
        }
        return pts.isEmpty() ? null : ghost;
    }

    @Override
    void lines(List<double[]> o) {
        for (int i = 0; i < pts.size(); i++) {
            int[] p = pts.get(i);
            cell(o, p[0], p[1], p[2], i == 0 ? 0x7BE08A : 0xFFD65A);
        }
        if (seen != null) {
            int[] c = cell(seen);
            cell(o, c[0], c[1], c[2], 0x2EE6FF);
        }
    }

    @Override
    String hint() {
        return pts.isEmpty() ? about : "Точек " + pts.size() + ". Enter — построить, Backspace — убрать последнюю, Esc — сбросить. Точку можно тащить";
    }

    int[] bounds() {
        int[] b = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (int[] p : pts) Cells.grow(b, p[0], p[1], p[2]);
        return b;
    }

    /** Путь: дорога, труба, канат, забор по кривой. */
    static final class PathTool extends Points {
        final Opt kind = live(Opt.choice("kind", "Линия", Curve.KINDS, Curve.NAMES, "Как соединять точки"));
        final Opt form = live(Opt.choice("form", "Что строить", new String[] {"tube", "road", "wall"}, new String[] {"труба", "дорога", "стена"}, "Дорога лежит плоско, стена стоит вверх"));
        final Opt r = live(Opt.num("r", "Толщина", 1, 0, 16, 0.5, "Радиус; у дороги — половина ширины"));
        final Opt end = live(Opt.num("end", "К концу, %", 100, 0, 400, 10, "Толщина в конце от начальной: сужение или расширение"));
        final Opt h = live(Opt.num("h", "Высота", 1, 1, 32, 1, "У дороги — глубина, у стены — высота")).when(() -> !is("tube"));
        final Opt slack = live(Opt.num("slack", "Провис, %", 30, 0, 200, 5, "Насколько висит верёвка")).when(this::rope);
        final Opt loop = live(Opt.bool("loop", "Замкнуть", false, "Последняя точка соединяется с первой"));
        final Opt ground = live(Opt.bool("ground", "Опоры до земли", false, "Заполнить под дорогой до земли")).when(() -> is("road"));
        final Opt grad = live(Opt.bool("grad", "Палитра вдоль пути", false, "Блоки меняются от начала к концу"));

        PathTool() {
            super("path", "Путь", Brush.DRAW, 66, 0, "Кликай по точкам — между ними проляжет линия");
            out = live(Opt.bool("out", "Над землёй", true, "Точка — перед блоком, а не в нём"));
        }

        private boolean is(String k) {
            return form.is(k);
        }

        private boolean rope() {
            return kind.is("rope");
        }

        @Override
        Cells build() {
            List<double[]> p = new ArrayList<>();
            for (int[] q : pts) p.add(new double[] {q[0] + 0.5, q[1] + 0.5, q[2] + 0.5});
            Cells c = new Cells();
            World w = ctx.world();
            Palette pal = ctx.palette();
            long seed = 11;
            for (double[] q : Curve.make(kind.text, p, loop.on, slack.v / 100)) {
                double rad = Math.max(0, r.v * (1 + (end.v / 100 - 1) * q[3])), lim = (rad + 0.5) * (rad + 0.5);
                int n = (int) Math.ceil(rad), x0 = (int) Math.floor(q[0]), y0 = (int) Math.floor(q[1]), z0 = (int) Math.floor(q[2]);
                int lo = is("tube") ? -n : is("road") ? 1 - h.i() : 0, hi = is("tube") ? n : is("road") ? 0 : h.i() - 1;
                for (int z = -n; z <= n; z++) for (int x = -n; x <= n; x++) {
                    double fx = x0 + x + 0.5 - q[0], fz = z0 + z + 0.5 - q[2], flat = fx * fx + fz * fz;
                    if (flat > lim) continue;
                    for (int y = lo; y <= hi; y++) {
                        double fy = is("tube") ? y0 + y + 0.5 - q[1] : 0;
                        if (flat + fy * fy > lim || !ctx.mask().ok(w, x0 + x, y0 + y, z0 + z, ctx.sel(), seed)) continue;
                        double u = Noise.rnd(seed, x0 + x, y0 + y, z0 + z);
                        Ops.put(c, w, x0 + x, y0 + y, z0 + z, grad.on ? pal.along(q[3], 0.6, u) : pal.pick(u));
                    }
                    if (ground.on && is("road")) for (int y = lo - 1; y > lo - 100 && !Info.solid(w.get(x0 + x, y0 + y, z0 + z)); y--) Ops.put(c, w, x0 + x, y0 + y, z0 + z, pal.at(seed, x0 + x, y0 + y, z0 + z));
                }
            }
            return c;
        }
    }

    /** Тело по вершинам: выпуклое тело, плоскость или каркас. */
    static final class Hull extends Points {
        final Opt form = live(Opt.choice("form", "Что", new String[] {"hull", "sheet", "frame"}, new String[] {"тело", "плоскость", "каркас"}, "Тело — всё между точками; плоскость — грани по порядку точек; каркас — только рёбра"));
        final Opt wall = live(Opt.num("wall", "Толщина", 1, 1, 8, 1, "У плоскости и каркаса")).when(this::thin);
        final Opt hollow = live(Opt.bool("hollow", "Пустое внутри", false, "Только оболочка тела")).when(() -> !thin());

        Hull() {
            super("hull", "По точкам", Brush.DRAW, 85, 0, "Ставь вершины — между ними вырастет тело");
            out = live(Opt.bool("out", "Над землёй", true, "Точка — перед блоком, а не в нём"));
        }

        private boolean thin() {
            return !form.is("hull");
        }

        @Override
        Cells build() {
            Sel s = new Sel();
            int n = pts.size();
            if (n == 1) s.add(pts.get(0)[0], pts.get(0)[1], pts.get(0)[2]);
            else if (form.is("frame") || n == 2) {
                for (int i = 0; i < n; i++) for (int j = i + 1; j < n; j++) for (int[] c : Curve.cells(pts.get(i), pts.get(j))) thick(s, c);
            } else if (form.is("sheet") || n == 3) {
                for (int i = 1; i + 1 < n; i++) tri(s, pts.get(0), pts.get(i), pts.get(i + 1));
            } else hull(s);
            if (form.is("hull") && hollow.on) {
                Sel q = new Sel();
                for (int[] c : s.shell()) q.add(c[0], c[1], c[2]);
                s = q;
            }
            Cells c = new Cells();
            World w = ctx.world();
            s.each((x, y, z) -> {
                if (ctx.mask().ok(w, x, y, z, ctx.sel(), 11)) Ops.put(c, w, x, y, z, ctx.palette().at(11, x, y, z));
            });
            return c;
        }

        private void thick(Sel s, int[] c) {
            int r = wall.i() / 2, q = wall.i() - 1 - r;
            for (int i = -r; i <= q; i++) for (int j = -r; j <= q; j++) for (int k = -r; k <= q; k++) s.add(c[0] + i, c[1] + j, c[2] + k);
        }

        private void tri(Sel s, int[] a, int[] b, int[] c) {
            for (int[] p : Curve.cells(b, c)) for (int[] q : Curve.cells(a, p)) thick(s, q);
            for (int[] p : Curve.cells(a, b)) for (int[] q : Curve.cells(c, p)) thick(s, q);
        }

        /** Выпуклая оболочка: плоскости, по одну сторону от которых лежат все точки. Точек мало — перебор троек. */
        private void hull(Sel s) {
            int n = Math.min(pts.size(), 48);
            List<double[]> f = new ArrayList<>();
            int[] b = bounds();
            for (int i = 0; i < n; i++) for (int j = i + 1; j < n; j++) for (int k = j + 1; k < n; k++) {
                int[] p = pts.get(i), q = pts.get(j), r = pts.get(k);
                double ux = q[0] - p[0], uy = q[1] - p[1], uz = q[2] - p[2], vx = r[0] - p[0], vy = r[1] - p[1], vz = r[2] - p[2];
                double x = uy * vz - uz * vy, y = uz * vx - ux * vz, z = ux * vy - uy * vx, l = Math.sqrt(x * x + y * y + z * z);
                if (l < 1e-9) continue;
                x /= l;
                y /= l;
                z /= l;
                double d = x * p[0] + y * p[1] + z * p[2], min = 0, max = 0;
                for (int t = 0; t < n; t++) {
                    double e = x * pts.get(t)[0] + y * pts.get(t)[1] + z * pts.get(t)[2] - d;
                    min = Math.min(min, e);
                    max = Math.max(max, e);
                }
                if (max < 1e-6) f.add(new double[] {x, y, z, d});
                if (min > -1e-6) f.add(new double[] {-x, -y, -z, -d});
            }
            if (f.isEmpty()) return;
            if (Sel.volume(b) > 8_000_000) throw new Ops.TooBig();
            for (int y = b[1]; y <= b[4]; y++) for (int z = b[2]; z <= b[5]; z++) for (int x = b[0]; x <= b[3]; x++) {
                boolean in = true;
                for (double[] q : f) if (q[0] * x + q[1] * y + q[2] * z - q[3] > 0.5) {
                    in = false;
                    break;
                }
                if (in) s.add(x, y, z);
            }
        }
    }

    /** Линейка: расстояния и размеры. */
    static final class Ruler extends Points {
        Ruler() {
            super("ruler", "Линейка", "Помощь", 287, 0, "Кликай по точкам — покажет расстояния и размеры");
        }

        @Override
        boolean enter() {
            return false;
        }

        @Override
        void lines(List<double[]> o) {
            super.lines(o);
            for (int i = 1; i < pts.size(); i++) {
                int[] a = pts.get(i - 1), b = pts.get(i);
                o.add(new double[] {a[0] + 0.5, a[1] + 0.5, a[2] + 0.5, b[0] + 0.5, b[1] + 0.5, b[2] + 0.5, 0xFFD65A});
            }
            if (pts.size() < 2) return;
            int[] b = bounds();
            boxLines(o, b[0], b[1], b[2], b[3] + 1, b[4] + 1, b[5] + 1, 0x5C7BE0);
        }

        @Override
        String hint() {
            if (pts.size() < 2) return about;
            int[] b = bounds();
            double all = 0;
            for (int i = 1; i < pts.size(); i++) all += Math.sqrt(Math.pow(pts.get(i)[0] - pts.get(i - 1)[0], 2) + Math.pow(pts.get(i)[1] - pts.get(i - 1)[1], 2) + Math.pow(pts.get(i)[2] - pts.get(i - 1)[2], 2));
            return String.format(java.util.Locale.ROOT, "Длина %.1f · размер %d × %d × %d блоков. Esc — сбросить", all, b[3] - b[0] + 1, b[4] - b[1] + 1, b[5] - b[2] + 1);
        }
    }

    /** Пометки: линии от руки поверх мира, видны только тебе. */
    static final class Notes extends Points {
        final List<List<double[]>> all = new ArrayList<>();
        private List<double[]> now;
        final Opt color = opt(Opt.choice("color", "Цвет", new String[] {"FF5A5A", "FFD65A", "7BE08A", "2EE6FF", "FFFFFF"}, new String[] {"красный", "жёлтый", "зелёный", "голубой", "белый"}, ""));

        Notes() {
            super("notes", "Пометки", "Помощь", 386, 0, "Рисуй мышью прямо по миру: план, стрелки, границы. Видишь только ты");
            opt(Opt.act("Стереть последнюю", "Одну линию", () -> {
                if (!all.isEmpty()) all.remove(all.size() - 1);
            }));
            opt(Opt.act("Стереть все", "Все пометки", all::clear));
        }

        @Override
        void down(Hit h) {
            if (h == null) return;
            now = new ArrayList<>();
            all.add(now);
            move(h);
        }

        @Override
        void move(Hit h) {
            if (now == null || h == null) return;
            int[] d = Sel.SIDES[h.side];
            double[] p = {h.p[0] + d[0] * 0.05, h.p[1] + d[1] * 0.05, h.p[2] + d[2] * 0.05, Integer.parseInt(color.text, 16)};
            if (now.isEmpty() || Curve.dist(now.get(now.size() - 1), p) > 0.2) now.add(p);
        }

        @Override
        void up() {
            now = null;
        }

        @Override
        boolean enter() {
            return false;
        }

        @Override
        boolean cancel() {
            return false;
        }

        @Override
        void lines(List<double[]> o) {}

        /** Пометки видны всегда, а не только с этим инструментом. */
        void draw(List<double[]> o) {
            for (List<double[]> l : all) for (int i = 1; i < l.size(); i++) {
                double[] a = l.get(i - 1), b = l.get(i);
                o.add(new double[] {a[0], a[1], a[2], b[0], b[1], b[2], b[3]});
            }
        }

        @Override
        String hint() {
            return about;
        }
    }
}
