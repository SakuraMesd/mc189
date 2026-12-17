package ink.hoka.edit;

import java.util.ArrayList;
import java.util.List;

/** Проверка ядра редактора без игры (docs/EDITOR.md §7). Мир — ровная земля: камень до 60, земля 61–63, трава 64, выше воздух. */
public final class EditTest {
    static int bad;

    static void ok(boolean v, String what) {
        if (v) return;
        bad++;
        System.out.println("НЕВЕРНО: " + what);
    }

    static final int STONE = 1 << 4, GRASS = 2 << 4, DIRT = 3 << 4, GLASS = 20 << 4, WATER = 9 << 4, TALL = 31 << 4 | 1;

    static final class Toy implements World {
        final Cells c = new Cells();

        @Override
        public int get(int x, int y, int z) {
            int v = c.get(x, y, z);
            return v >= 0 ? v : y > 64 ? 0 : y == 64 ? GRASS : y > 60 ? DIRT : STONE;
        }

        void apply(Cells e) {
            c.addAll(e);
        }

        void box(int x0, int y0, int z0, int x1, int y1, int z1, int b) {
            for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) c.put(x, y, z, b);
        }
    }

    static final class Ctx implements Tool.Ctx {
        Toy w = new Toy();
        Palette p = Palette.of(STONE);
        Mask m = new Mask();
        Sel s = new Sel();
        Cells last;
        Place place;
        Clip clip;
        String said = "";
        double[] eye = {0, 70, 0, 0, -1, 0};
        long seed = 5000;

        public World world() { return w; }
        public Palette palette() { return p; }
        public Mask mask() { return m; }
        public Sel sel() { return s; }
        public void sel(Sel q, String mode) { s = s.with(mode == null ? "replace" : mode, q); }
        public void commit(Cells c, String name) { last = c.copy(); w.apply(c); }
        public void place(Place q) { place = q; }
        public Clip clip() { return clip; }
        public long seed() { return seed++; }
        public double[] eye() { return eye; }
        public void say(String t, boolean b) { said = t; }
    }

    static Tool.Hit hit(int x, int y, int z, int side) {
        return new Tool.Hit(x, y, z, side, new double[] {x + 0.5, y + (side == 1 ? 1 : 0.5), z + 0.5});
    }

    static Tool tool(Ctx c, String id) {
        List<Tool> l = new ArrayList<>(Selects.all());
        l.addAll(Brush.all());
        l.addAll(Points.draw());
        l.addAll(Points.other());
        l.addAll(Makers.all());
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (Tool t : l) if (!ids.add(t.id)) throw new IllegalStateException("повтор " + t.id);
        for (Tool t : l) if (t.id.equals(id)) {
            t.ctx = c;
            return t;
        }
        throw new IllegalStateException(id);
    }

    static void set(Tool t, String k, Object v) {
        for (Opt q : t.opts) if (q.key.equals(k)) {
            if (v instanceof Boolean) q.on = (Boolean) v;
            else if (v instanceof Number) q.v = ((Number) v).doubleValue();
            else q.text = (String) v;
            q.changed.run();
            return;
        }
        throw new IllegalStateException(t.id + ": нет настройки " + k);
    }

    static void click(Tool t, Tool.Hit h) {
        t.hover(h);
        t.down(h);
        t.up();
    }

    static int height(World w, int x, int z) {
        int y = 200;
        while (!Info.solid(w.get(x, y, z))) y--;
        return y;
    }

    static int count(Cells c, int b) {
        int[] n = {0};
        c.each((x, y, z, s) -> {
            if (s == b) n[0]++;
        });
        return n[0];
    }

    public static void main(String[] a) throws Exception {
        Info.source(new Info.Source() {
            public int flags(int b) {
                int id = b >> 4;
                return id == 8 || id == 9 ? Info.LIQUID : id == 31 || id == 37 || id == 38 || id == 50 || id == 32 || id == 78 || id == 59 ? 0 : id == 20 ? Info.SOLID | Info.CUBE : id == 53 ? Info.SOLID : Info.SOLID | Info.CUBE | Info.FULL;
            }
            public int color(int b) { return b * 2654435 & 0xFFFFFF; }
            public String name(int b) { return String.valueOf(b); }
        });
        store();
        shapes();
        clips();
        ops();
        brushes();
        tools();
        masks();
        symmetry();
        long t0 = System.nanoTime();
        Ctx c = new Ctx();
        Tool s = tool(c, "smooth");
        set(s, "r", 12);
        for (int i = 0; i < 10; i++) click(s, hit(i * 5, 64, 0, 1));
        System.out.println("сгладить радиусом 12: " + (System.nanoTime() - t0) / 10_000_000 + " мс на мазок");
        System.out.println(bad == 0 ? "ВСЁ ОК" : "ОШИБОК " + bad);
        System.exit(bad == 0 ? 0 : 1);
    }

    static void store() {
        Cells c = new Cells();
        for (int[] p : new int[][] {{0, 0, 0}, {-1, -1, -1}, {15, -16, 31}, {-1000000, 15000, 999999}, {7, -15008, -7}}) {
            c.put(p[0], p[1], p[2], 33);
            ok(c.get(p[0], p[1], p[2]) == 33, "клетка " + p[0]);
        }
        ok(c.size() == 5 && c.get(1, 1, 1) == -1, "счёт клеток");
        int[] n = {0};
        c.each((x, y, z, b) -> {
            if (c.get(x, y, z) == 33) n[0]++;
        });
        ok(n[0] == 5, "обход с отрицательными координатами");
        c.put(0, 0, 0, -1);
        ok(c.size() == 4, "убрать клетку");

        Sel s = Sel.box(new int[] {-20, 5, -3, 17, 40, 22});
        ok(s.count == 38 * 36 * 26 && s.has(-20, 5, -3) && s.has(17, 40, 22) && !s.has(18, 40, 22) && !s.has(-21, 5, 0), "ящик " + s.count);
        int[] m = {0};
        s.each((x, y, z) -> m[0]++);
        ok(m[0] == s.count, "обход ящика");
        Sel q = Sel.box(new int[] {0, 0, 0, 9, 9, 9});
        ok(s.with("subtract", q).count == s.count - 10 * 5 * 10 && s.with("intersect", q).count == 500 && s.with("add", q).count == s.count + 500, "сложение выделений");
        ok(q.grown(1).count == 1000 + 600 && q.grown(-1).count == 512 && q.shell().size() == 1000 - 512, "шире и уже");
        ok(q.shifted(3, -4, 5).has(3, -4, 5) && q.shifted(3, -4, 5).count == 1000, "сдвиг");
    }

    static void shapes() {
        for (String k : Shape.KINDS) for (int n : new int[] {1, 2, 5, 10, 15}) {
            Sel s = Shape.make(k, n, n, n, 0, 6, 0.35, 0, 0, 0);
            ok(n < 5 || !s.isEmpty(), "фигура " + k + " " + n + " пустая");
            int[] b = s.box();
            if (b != null) ok(b[0] >= -(n / 2) && b[3] <= -(n / 2) + n - 1 && b[1] >= -(n / 2) && b[4] <= -(n / 2) + n - 1, "фигура " + k + " вышла за размер " + n);
            Sel h = Shape.make(k, 15, 15, 15, 1, 6, 0.35, 0, 0, 0);
            ok(h.count <= Shape.make(k, 15, 15, 15, 0, 6, 0.35, 0, 0, 0).count, "пустотелая " + k);
        }
        Sel c = Shape.make("sphere", 11, 11, 11, 0, 0, 0, 0, 0, 0);
        boolean even = true;
        boolean[] e = {true};
        c.each((x, y, z) -> e[0] &= c.has(-x, y, z) && c.has(z, y, x) && c.has(x, -y, z));
        ok(e[0] && even, "шар ровный");
        ok(Math.abs(c.count - 4 / 3.0 * Math.PI * 5.5 * 5.5 * 5.5) < 60, "объём шара " + c.count);
        ok(Shape.make("sphere", 11, 11, 11, 1, 0, 0, 0, 0, 0).count < c.count / 2 + 120, "пустой шар");
        Sel r = Shape.make("box", 9, 3, 5, 0, 0, 0, 90, 0, 0);
        int[] b = r.box();
        ok(r.count == 135 && b[3] - b[0] == 4 && b[5] - b[2] == 8, "ящик, повёрнутый на 90°: " + r.count);
    }

    static void clips() throws Exception {
        Toy w = new Toy();
        w.box(0, 65, 0, 3, 66, 1, STONE);
        w.c.put(0, 67, 0, GLASS);
        Clip c = Clip.of(w, Sel.box(new int[] {0, 65, 0, 3, 67, 1}), false);
        ok(c.w == 4 && c.h == 3 && c.l == 2 && c.count() == 17, "копия");
        Clip r = c.turned(Info.RIGHT);
        ok(r.w == 2 && r.l == 4 && r.get(1, 2, 0) == GLASS, "поворот куска");
        Clip four = r.turned(Info.RIGHT).turned(Info.RIGHT).turned(Info.RIGHT);
        ok(java.util.Arrays.equals(four.d, c.d), "четыре поворота — то же самое");
        ok(java.util.Arrays.equals(c.turned(Info.FLIP_X).turned(Info.FLIP_X).d, c.d) && c.turned(Info.FLIP_Y).get(0, 0, 0) == GLASS, "отражения");
        ok(java.util.Arrays.equals(c.posed(90, 0, 0, 1, 1, 1).d, r.d), "угол 90° — без потерь");
        Clip big = c.posed(0, 0, 0, 2, 2, 2);
        ok(big.w == 8 && big.h == 6 && big.count() == 17 * 8, "вдвое больше: " + big.count());
        Clip sl = c.posed(30, 0, 0, 1, 1, 1);
        ok(sl.count() > 8 && sl.count() < 26, "угол 30°: " + sl.count());
        Clip back = Clip.load(c.save(), "x");
        ok(back.w == 4 && back.get(0, 2, 0) == GLASS && back.get(1, 2, 0) == 0, "свой файл");
        c.set(3, 2, 1, 1000 << 4 | 5);
        Clip s = Clip.load(c.schematic(), "y", new Modern.Notes(new Modern(b -> null)));
        ok(s.w == 4 && s.h == 3 && s.l == 2 && s.get(0, 2, 0) == GLASS && s.get(3, 2, 1) == (1000 << 4 | 5), ".schematic туда и обратно");
        for (byte[] f : new byte[][] {{}, "мусор мусор".getBytes("UTF-8"), java.util.Arrays.copyOf(c.save(), 40)}) try {
            Clip.load(f, "");
            ok(false, "битый файл принят");
        } catch (java.io.IOException x) { /* верно */ }

        Place p = new Place(Clip.of(w, Sel.box(new int[] {0, 65, 0, 3, 66, 1}), false), 1, 66, 1, "перенос");
        p.from = Sel.box(new int[] {0, 65, 0, 3, 66, 1});
        Cells m = p.cells(w, new Mask(), null, 1);
        Toy w2 = new Toy();
        w2.c.addAll(w.c);
        w2.apply(m);
        ok(w2.get(0, 65, 0) == 0 && w2.get(-1, 66, 0) == STONE && w2.get(2, 67, 1) == STONE && w2.get(0, 66, 0) == STONE, "перенос с наложением");
    }

    static void ops() {
        Toy w = new Toy();
        Sel s = Sel.box(new int[] {0, 65, 0, 9, 74, 9});
        Palette st = Palette.of(STONE);
        Cells c = Ops.fill(w, s, st, 1);
        ok(c.size() == 1000, "заполнить");
        w.apply(c);
        ok(Ops.fill(w, s, st, 1).isEmpty(), "второй раз менять нечего");
        ok(Ops.hollow(w, s, 1).size() == 512, "выдолбить " + Ops.hollow(w, s, 1).size());
        ok(Ops.shell(new Toy(), s, st, 1, false, 1).size() == 488 && Ops.shell(new Toy(), s, st, 1, true, 1).size() == 360, "оболочка и стены");
        w.apply(Ops.hollow(w, s, 1));
        ok(Ops.caves(w, s, Palette.of(GLASS), 1).size() == 512, "закрытая пустота");
        w.c.put(5, 74, 5, 0);
        ok(Ops.caves(w, s, Palette.of(GLASS), 1).isEmpty(), "с дырой — не закрытая");
        ok(Ops.gaps(w, s, 4).size() >= 1, "щели");
        Toy g = new Toy();
        Sel q = Sel.box(new int[] {0, 50, 0, 9, 70, 9});
        g.box(0, 65, 0, 9, 70, 9, STONE);
        g.apply(Ops.natural(g, q, GRASS, DIRT, STONE, 3));
        ok(g.get(5, 70, 5) == GRASS && g.get(5, 69, 5) == DIRT && g.get(5, 67, 5) == DIRT && g.get(5, 66, 5) == STONE && g.get(5, 64, 5) == STONE, "как в природе");
        ok(Ops.cover(g, q, Palette.of(GLASS), true, 2, false, 1).size() == 200, "покрыть сверху");
        Cells k = Ops.stack(g, Sel.box(new int[] {0, 65, 0, 9, 70, 9}), 10, 0, 0, 3, false, false);
        ok(k.size() == 1800 && k.get(39, 70, 9) == GRASS, "ряд копий " + k.size());
        Cells mv = Ops.stack(g, Sel.box(new int[] {0, 65, 0, 9, 70, 9}), 1, 0, 0, 1, false, true);
        ok(mv.get(0, 65, 0) == 0 && mv.get(10, 65, 0) == STONE && mv.get(5, 67, 5) == -1, "сдвиг на один");
        ok(Ops.count(g, q).get(0)[1] > 0, "подсчёт");
        g.box(20, 65, 20, 20, 80, 20, 17 << 4);
        Sel tree = Ops.magic(g, 20, 70, 20, "block", 1000, false, 64);
        ok(tree.count == 16, "палочка по столбу " + tree.count);
        ok(Ops.face(g, 5, 70, 5, 1, "block", 1000, 64).count == 100, "грань крыши");
        ok(Ops.replace(g, q, Palette.of(DIRT), st, false, 1).size() == 300, "замена земли " + Ops.replace(g, q, Palette.of(DIRT), st, false, 1).size());
        Toy t = new Toy();
        t.c.put(0, 65, 0, 53 << 4 | 2);
        ok(Ops.replace(t, Sel.box(new int[] {0, 65, 0, 0, 65, 0}), Palette.of(53 << 4), Palette.of(67 << 4), true, 1).get(0, 65, 0) == (67 << 4 | 2), "замена хранит поворот");
        t.box(5, 60, 5, 8, 64, 8, WATER);
        ok(Ops.drain(t, Sel.box(new int[] {0, 55, 0, 10, 70, 10})).size() == 80, "осушить");
        Palette gr = Ops.gradient(0x000000, 0xFFFFFF, 8, java.util.Arrays.asList(STONE, GRASS, DIRT, GLASS, 17 << 4, 35 << 4));
        ok(gr.list.size() > 1, "переход цветов");
        ok(!Ops.shade(g, q, java.util.Arrays.asList(STONE, GRASS, DIRT, 35 << 4, 35 << 4 | 7, 173 << 4), new double[] {0.5, 0.7, 0.5}, 1, 1, 0, 1).isEmpty(), "тени");
    }

    static void brushes() {
        Ctx c = new Ctx();
        Tool t = tool(c, "draw");
        set(t, "r", 2);
        click(t, hit(0, 64, 0, 1));
        ok(c.w.get(0, 65, 0) == STONE && c.w.get(0, 67, 0) == STONE && c.w.get(0, 64, 0) == GRASS, "рисовать — только на пустое");
        c = new Ctx();
        t = tool(c, "draw");
        set(t, "r", 0);
        t.down(hit(0, 64, 0, 1));
        t.move(hit(20, 64, 7, 1));
        t.up();
        int n = 0;
        for (int x = 0; x <= 20; x++) for (int z = 0; z <= 7; z++) if (c.w.get(x, 65, z) == STONE) n++;
        ok(n >= 15, "линия мышью без больших дырок: " + n);

        for (String id : new String[] {"raise", "sculpt"}) {
            c = new Ctx();
            t = tool(c, id);
            set(t, "r", 8);
            t.down(hit(0, 64, 0, 1));
            for (int i = 0; i < 20; i++) ((Brush) t).tick();
            t.up();
            ok(height(c.w, 0, 0) > 66 && height(c.w, 20, 0) == 64, id + ": вырос до " + height(c.w, 0, 0));
            ok(c.w.get(0, height(c.w, 0, 0), 0) == GRASS || id.equals("sculpt"), id + ": сверху трава, а не " + c.w.get(0, height(c.w, 0, 0), 0));
        }
        c = new Ctx();
        c.w.c.put(0, 65, 0, TALL);
        t = tool(c, "raise");
        set(t, "r", 5);
        set(t, "k", 100);
        t.down(hit(0, 64, 0, 1));
        ((Brush) t).tick();
        t.up();
        int h = height(c.w, 0, 0);
        ok(h == 66 && c.w.get(0, 67, 0) == TALL && c.w.get(0, 65, 0) == DIRT, "трава едет с землёй: " + h + " " + c.w.get(0, 67, 0) + " " + c.w.get(0, 65, 0));
        set(t, "dir", "down");
        t.down(hit(0, 66, 0, 1));
        for (int i = 0; i < 4; i++) ((Brush) t).tick();
        t.up();
        ok(height(c.w, 0, 0) < 64 && c.w.get(0, height(c.w, 0, 0), 0) == GRASS && c.w.get(0, height(c.w, 0, 0) + 3, 0) == 0, "опустить: " + height(c.w, 0, 0));

        c = new Ctx();
        c.w.box(-3, 65, -3, 3, 70, 3, STONE);
        t = tool(c, "flat");
        set(t, "r", 8);
        set(t, "k", 100);
        set(t, "fall", "none");
        t.down(hit(6, 64, 0, 1));
        t.move(hit(0, 70, 0, 1));
        for (int i = 0; i < 5; i++) ((Brush) t).tick();
        t.up();
        ok(height(c.w, 0, 0) == 64, "выровнять: " + height(c.w, 0, 0));

        c = new Ctx();
        t = tool(c, "slope");
        set(t, "r", 6);
        set(t, "fall", "none");
        c.w.box(19, 65, -8, 30, 74, 8, STONE);
        click(t, hit(0, 64, 0, 1));
        click(t, hit(20, 74, 0, 1));
        t.down(hit(4, 64, 0, 1));
        for (int x = 4; x < 20; x += 2) t.move(hit(x, height(c.w, x, 0), 0, 1));
        t.up();
        ok(Math.abs(height(c.w, 10, 0) - 69) <= 1 && Math.abs(height(c.w, 5, 0) - 66) <= 1, "склон: " + height(c.w, 5, 0) + " " + height(c.w, 10, 0));

        c = new Ctx();
        c.w.box(0, 65, -30, 30, 72, 30, STONE);
        t = tool(c, "smooth");
        set(t, "r", 8);
        for (int i = 0; i < 4; i++) click(t, hit(0, 72, 0, 1));
        ok(c.w.get(0, 72, 0) == 0 && c.last != null, "сгладить угол");
        for (String id : new String[] {"weld", "melt", "rough", "distort", "shatter", "blend", "rock", "nature", "paint", "noisepaint"}) {
            c = new Ctx();
            c.p = Palette.of(GLASS, STONE);
            c.w.box(0, 65, -30, 30, 72, 30, STONE);
            t = tool(c, id);
            set(t, "r", 6);
            if (id.equals("blend")) click(t, hit(0, 64, 0, 1));
            else click(t, hit(0, id.equals("weld") ? 65 : 72, 0, 1));
            if (id.equals("weld")) click(t, hit(-1, 64, 0, 1));
            ok(c.last != null && !c.last.isEmpty(), id + " ничего не сделал");
        }
        c = new Ctx();
        t = tool(c, "script");
        set(t, "r", 4);
        set(t, "f", "y == 1 && r < 0.9 ? id(35,14) : 0");
        click(t, hit(0, 64, 0, 1));
        ok(c.w.get(0, 65, 0) == (35 << 4 | 14) && c.w.get(0, 66, 0) == 0, "кисть по формуле");
        set(t, "f", "y = = 1");
        c.last = null;
        click(t, hit(0, 64, 0, 1));
        ok(c.last == null && c.said.startsWith("Формула"), "плохая формула: " + c.said);

        c = new Ctx();
        c.p = Palette.of(STONE, DIRT, GLASS);
        t = tool(c, "gradient");
        set(t, "r", 30);
        set(t, "jit", 0);
        click(t, hit(0, 64, 0, 1));
        click(t, hit(30, 64, 0, 1));
        click(t, hit(15, 64, 0, 1));
        ok(c.w.get(2, 64, 0) == STONE && c.w.get(15, 64, 0) == DIRT && c.w.get(28, 64, 0) == GLASS, "переход вдоль линии");

        c = new Ctx();
        c.w.box(100, 65, 100, 100, 69, 100, 17 << 4);
        c.clip = Clip.of(c.w, Sel.box(new int[] {100, 65, 100, 100, 69, 100}), false);
        t = tool(c, "stamp");
        set(t, "r", 20);
        click(t, hit(0, 64, 0, 1));
        ok(count(c.last, 17 << 4) >= 10 && count(c.last, 17 << 4) % 5 == 0, "штамп: " + count(c.last, 17 << 4));
    }

    static void tools() {
        Ctx c = new Ctx();
        Tool t = tool(c, "box");
        t.down(hit(0, 64, 0, 1));
        t.move(hit(5, 64, 5, 1));
        t.up();
        ok(c.s.count == 36, "ящик мышью " + c.s.count);
        click(t, hit(0, 64, 0, 1));
        click(t, hit(9, 64, 9, 1));
        ok(c.s.count == 100, "ящик двумя кликами " + c.s.count);
        t.wheel(1);
        ok(c.s.count == 200, "колесо сдвигает грань " + c.s.count);

        t = tool(c, "path");
        set(t, "r", 1);
        click(t, hit(0, 64, 0, 1));
        click(t, hit(20, 64, 0, 1));
        click(t, hit(20, 64, 20, 1));
        ok(t.ghost().size() > 60 && t.enter() && c.w.get(0, 65, 0) == STONE && c.w.get(20, 65, 20) == STONE, "путь");
        for (String k : Curve.KINDS) for (String f : new String[] {"tube", "road", "wall"}) {
            set(t, "kind", k);
            set(t, "form", f);
            click(t, hit(0, 64, 40, 1));
            click(t, hit(20, 64, 40, 1));
            click(t, hit(20, 64, 60, 1));
            ok(t.ghost() != null && !t.ghost().isEmpty(), "путь " + k + " " + f);
            t.cancel();
        }
        c = new Ctx();
        t = tool(c, "hull");
        for (int[] p : new int[][] {{0, 0}, {10, 0}, {10, 10}, {0, 10}}) click(t, hit(p[0], 64, p[1], 1));
        ok(t.ghost().size() == 121 || t.ghost().isEmpty(), "плоское тело " + t.ghost().size());
        c.w.c.put(5, 74, 5, STONE);
        click(t, hit(5, 74, 5, 1));
        ok(t.ghost().size() > 300 && t.ghost().size() < 700, "пирамида по точкам " + t.ghost().size());

        t = tool(c, "shape");
        click(t, hit(50, 64, 50, 1));
        ok(c.place != null && c.place.box()[1] == 65, "фигура встаёт на землю");
        int n = c.place.cells(c.w, c.m, null, 1).size();
        set(t, "w", 21);
        ok(c.place.cells(c.w, c.m, null, 1).size() > n * 4, "размер меняет предпросмотр");
        t = tool(c, "text");
        click(t, hit(0, 64, 90, 1));
        ok(c.place.posed().count() > 100 && c.place.posed().h > 8 && c.place.posed().h < 22, "надпись " + c.place.posed().w + "×" + c.place.posed().h);

        c = new Ctx();
        c.w.box(0, 60, 0, 5, 64, 5, 0);
        c.p = Palette.of(WATER);
        t = tool(c, "flood");
        click(t, hit(2, 59, 2, 1));
        ok(c.last != null && c.last.size() == 36, "заливка до уровня клика: " + (c.last == null ? c.said : c.last.size()));
        click(t, hit(2, 60, 2, 1));
        c.w = new Toy();
        c.last = null;
        click(t, hit(0, 64, 0, 1));
        ok(c.last == null || c.last.size() <= 97 * 97, "по ровной земле не утекает дальше предела");

        c = new Ctx();
        c.w.box(0, 65, 0, 4, 69, 4, STONE);
        t = tool(c, "extrude");
        set(t, "n", 3);
        click(t, hit(2, 69, 2, 1));
        ok(c.w.get(0, 72, 0) == STONE && c.w.get(0, 73, 0) == 0 && c.last.size() == 75, "вытянуть крышу");
        set(t, "way", "in");
        click(t, hit(2, 72, 2, 1));
        ok(c.w.get(2, 69, 2) == STONE && c.w.get(2, 70, 2) == 0, "вдавить");

        c = new Ctx();
        Selects.Lasso l = (Selects.Lasso) tool(c, "lasso");
        l.ray = (x, y) -> hit((int) x, 64, (int) y, 1);
        l.begin();
        for (double[] p : new double[][] {{0, 0}, {20, 0}, {20, 20}, {0, 20}}) l.point(p[0], p[1]);
        l.up();
        ok(c.s.count > 80, "лассо " + c.s.count);
    }

    static void symmetry() {
        Sym s = new Sym();
        s.at(10, 70, 20);
        s.x = true;
        Cells c = new Cells();
        c.put(13, 71, 22, STONE);
        Cells r = s.apply(c);
        ok(r.size() == 2 && r.get(7, 71, 22) == STONE, "симметрия по x");
        s.cx++; // середина на краю блока
        ok(s.apply(c).get(8, 71, 22) == STONE, "симметрия по краю блока");
        s.cx--;
        s.z = true;
        ok(s.apply(c).size() == 4 && s.apply(c).get(7, 71, 18) == STONE, "две оси — четыре блока");
        s.x = s.z = false;
        s.turn = 4;
        r = s.apply(c); // смещение (3, 2) → (−2, 3) → (−3, −2) → (2, −3)
        ok(r.size() == 4 && r.get(8, 71, 23) == STONE && r.get(7, 71, 18) == STONE && r.get(12, 71, 17) == STONE, "по кругу");
        s.turn = 2;
        ok(s.apply(c).size() == 2 && s.apply(c).get(7, 71, 18) == STONE, "напротив");
        s.y = true;
        ok(s.apply(c).get(13, 69, 22) == STONE, "вверх ногами");
        s.on = false;
        ok(s.apply(c) == c, "выключена");

        // операции пореже
        Toy w = new Toy();
        w.c.put(0, 80, 0, 12 << 4);
        w.c.put(0, 82, 0, 12 << 4);
        Cells g = More.gravity(w, Sel.box(new int[] {0, 70, 0, 0, 90, 0}), true);
        ok(g.get(0, 65, 0) == 12 << 4 && g.get(0, 66, 0) == 12 << 4 && g.get(0, 80, 0) == 0, "песок упал на землю");
        ok(More.nearest(new Toy(), Sel.box(new int[] {0, 64, 0, 2, 68, 2}), 2).size() == 18, "ближайшим блоком на два слоя");
        ok(More.snow(new Toy(), Sel.box(new int[] {0, 60, 0, 9, 70, 9}), 2).size() == 100, "снег на ровном");
        Sel b = Sel.box(new int[] {0, 0, 0, 9, 9, 9});
        ok(More.smooth(b).count < 1000 && More.smooth(b).has(5, 5, 9), "край без зазубрин");
        ok(Math.abs(More.distort(b, 2, 6, 4).count - 1000) < 500, "волнистый край");
    }

    static void masks() {
        Toy w = new Toy();
        w.box(0, 65, 0, 10, 75, 10, STONE);
        Mask m = new Mask();
        ok(m.ok(w, 0, 0, 0, null, 1), "пустая маска всё разрешает");
        m.list.add(Mask.One.of("top"));
        m.list.add(Mask.One.of("solid"));
        ok(m.ok(w, 5, 75, 5, null, 1) && !m.ok(w, 5, 70, 5, null, 1) && !m.ok(w, 5, 76, 5, null, 1), "верх земли");
        m.list.get(0).not = true;
        ok(m.ok(w, 5, 70, 5, null, 1) && !m.ok(w, 5, 75, 5, null, 1), "наоборот");
        Mask g = new Mask();
        g.list.add(Mask.One.of("angle"));
        ok(g.ok(w, 5, 75, 5, null, 1) && !g.ok(w, 0, 70, 5, null, 1), "наклон: крыша да, стена нет");
        Mask f = new Mask();
        f.list.add(Mask.One.of("formula"));
        f.list.get(0).text = "wy > 70";
        ok(f.ok(w, 0, 71, 0, null, 1) && !f.ok(w, 0, 70, 0, null, 1), "маска-формула");
        ok(Mask.load(f.save()).list.get(0).text.equals("wy > 70"), "маска сохраняется");
        for (String k : Mask.KINDS) {
            Mask q = new Mask();
            q.list.add(Mask.One.of(k));
            q.ok(w, 5, 75, 5, new Sel(), 1);
        }
        double lo = 1, hi = 0;
        for (String k : Noise.KINDS) for (int i = 0; i < 3000; i++) {
            double v = Noise.at(k, 9, i * 0.7, i * 0.3, -i * 0.5, 6, 3);
            ok(v >= 0 && v <= 1, "шум " + k + " " + v);
            if (k.equals("smooth")) {
                lo = Math.min(lo, v);
                hi = Math.max(hi, v);
            }
        }
        ok(lo < 0.25 && hi > 0.75, "плавный шум от края до края: " + lo + " … " + hi);
    }
}
