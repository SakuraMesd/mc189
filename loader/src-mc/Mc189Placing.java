import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

/**
 * Справочник установки блоков для сервера (docs/PLACING.md): настоящий код предметов игры (onItemUse) ставит каждый предмет в игрушечном
 * мире из нескольких клеток — так сервер знает поворот, опору и замену точно как клиент и ставит то же, что игрок уже увидел.
 * Запуск: --mc189-verify с -Dmc189.placing=папка (VerifyModule); пишет states.txt, placing.txt и placing_test.txt для server/src.
 */
public final class Mc189Placing {
    static Map<Long, alz> cells = new HashMap<Long, alz>();
    static Toy world;
    static wn player;
    static aug body;

    static long key(cj p) {
        return ((long) (p.n() + 64)) << 40 | ((long) p.o()) << 20 | (p.p() + 64);
    }

    /** Мир из таблицы: блоки — в cells, света и соседних чанков нет, из существ — только игрок. */
    static final class Toy extends bdb {
        Toy(bcy h) {
            super(h, new adp(0L, adp.a.b, false, false, adr.b), 0, oj.b, new nt());
        }

        public alz p(cj p) {
            alz s = cells == null ? null : cells.get(key(p));
            return s == null ? afi.a.Q() : s;
        }

        public boolean a(cj p, alz s, int f) {
            if (p(p) == s) return false;
            cells.put(key(p), s);
            return true;
        }

        public boolean b(cj p, alz s) { return a(p, s, 3); }
        public boolean e(cj p) { return true; }
        public boolean a(cj p, int r) { return true; }
        public boolean a(cj p, int r, boolean b) { return true; }
        public boolean a(cj p, cj q) { return true; }
        public boolean d(cj p) { return p(p).c().t() == arm.a; }
        public boolean d(cj p, boolean b) { return p(p).c().v(); }
        public int k(cj p) { return 15; }
        public int l(cj p) { return 15; }
        public int c(cj p, boolean b) { return 15; }
        public boolean i(cj p) { return true; }
        public akw s(cj p) { return null; }
        public boolean a(aug b, pk e) { return e == player || body == null || !b.b(body); }
        public boolean b(aug b) { return a(b, (pk) null); }
        public void a(double x, double y, double z, String n, float v, float p) {}
        public void a(double x, double y, double z, String n, float v, float p, boolean far) {}
    }

    static int id(alz s) {
        return afh.d.b(s);
    }

    static alz state(int v) {
        return (alz) afh.d.a(v);
    }

    static final cj AT = new cj(0, 64, 0);

    static void look(float yaw, float pitch, double x, double y, double z) {
        player.s = x;
        player.t = y;
        player.u = z;
        player.y = player.aK = player.aI = yaw;
        player.z = pitch;
    }

    static zx stack(int item, int dmg) {
        return new zx(zw.b(item), 64, dmg);
    }

    /** Что изменилось: «x,y,z=id:meta …» от клетки клика; «-» — не поставилось. */
    static String use(zx it, int face, float hy) {
        Map<Long, alz> was = new HashMap<Long, alz>(cells);
        try {
            it.a(player, world, AT, cq.a(face), 0.5f, hy, 0.5f);
        } catch (Throwable t) {
            return "-"; // окно (табличка) и прочее, чего без игры нет
        }
        StringBuilder s = new StringBuilder();
        for (int y = 61; y <= 68; y++)
            for (int x = -3; x <= 3; x++)
                for (int z = -3; z <= 3; z++) {
                    long q = key(new cj(x, y, z));
                    int a = was.get(q) == null ? 0 : id(was.get(q)), b = cells.get(q) == null ? 0 : id(cells.get(q));
                    if (a != b) s.append(s.length() > 0 ? " " : "").append(x).append(',').append(y - 64).append(',').append(z).append('=').append(b >> 4).append(':').append(b & 15);
                }
        return s.length() == 0 ? "-" : s.toString();
    }

    /** Обычный случай: клик по clicked, под новым местом — below, вокруг пусто, игрок далеко. */
    static String plain(int item, int dmg, int face, float hy, float yaw, int clicked, int below) {
        cells.clear();
        cells.put(key(AT), state(clicked));
        cj b = AT.a(cq.a(face)).b();
        if (!b.equals(AT) && below != 0) cells.put(key(b), state(below));
        body = null;
        look(yaw, 0, 0.5, 64, 20.5);
        return use(stack(item, dmg), face, hy);
    }

    static final int STONE = 1 << 4, GLASS = 20 << 4, GRASS = 2 << 4;
    static final String[] SIDE = {"0,-1,0=", "0,1,0=", "0,0,-1=", "0,0,1=", "-1,0,0=", "1,0,0="};

    static PrintWriter file(File d, String n) throws Exception {
        return new PrintWriter(new OutputStreamWriter(new FileOutputStream(new File(d, n)), "UTF-8")) {
            public void println(String s) {
                print(s);
                print('\n');
            }
        };
    }

    public static String run(String dir) throws Exception {
        File d = new File(dir);
        d.mkdirs();
        Field nf = bdb.class.getDeclaredField("a");
        nf.setAccessible(true);
        world = new Toy((bcy) nf.get(Mc189GunReal.world));
        player = Mc189GunReal.self;
        adm wasWorld = player.o;
        player.o = world;
        try {
            List<Integer> all = new ArrayList<Integer>();
            for (int v = 16; v < 65536; v++) if (state(v) != null && id(state(v)) == v) all.add(v);
            states(d, all);
            List<int[]> items = items(d);
            int n = cases(d, all, items);
            return "состояний " + all.size() + ", предметов " + items.size() + ", случаев " + n;
        } finally {
            player.o = wasWorld;
            cells.clear();
        }
    }

    /** id и маски вариантов: известен; потом — по опоре, как ответил код игры (буквы — в заголовке файла). */
    static void states(File d, List<Integer> all) throws Exception {
        PrintWriter o = file(d, "states.txt");
        o.println("# Снято с загрузчика (Mc189Placing, docs/PLACING.md), руками не править. id, потом маски вариантов (биты 0..15, hex):");
        o.println("# известен клиенту | клик ставит в него | место можно занять | держит на боку: кнопку, люк, лозу | держит сверху: рельс, плиту, факел, калитку, снег, цветок, сухой куст, редстоун, торт, гриб");
        Map<Integer, int[]> m = new TreeMap<Integer, int[]>();
        int[][] side = {{77, 0}, {96, 0}, {106, 0}}, top = {{66, 0}, {72, 0}, {50, 0}, {107, 0}, {78, 0}, {37, 0}, {32, 0}, {331, 0}, {354, 0}, {39, 0}};
        for (int v : all) {
            int[] r = m.get(v >> 4);
            if (r == null) m.put(v >> 4, r = new int[3 + side.length + top.length]);
            int bit = 1 << (v & 15), k = 0;
            r[k++] |= bit;
            cells.clear();
            cells.put(key(AT), state(v));
            if (state(v).c().a(world, AT)) r[k] |= bit; // Block.isReplaceable: клик по нему ставит прямо в него
            k++;
            if (state(v).c().t().j()) r[k] |= bit; // Material.isReplaceable: в эту клетку можно поставить рядом
            k++;
            for (int[] i : side) {
                if (plain(i[0], i[1], 2, 0.25f, 5, v, STONE).startsWith(SIDE[2])) r[k] |= bit;
                k++;
            }
            for (int[] i : top) { // опора снизу; сбоку — стекло: факел на нём не держится
                if (!plain(i[0], i[1], 2, 0.25f, 5, GLASS, v).equals("-")) r[k] |= bit;
                k++;
            }
        }
        for (Map.Entry<Integer, int[]> e : m.entrySet()) {
            StringBuilder s = new StringBuilder().append(e.getKey());
            for (int x : e.getValue()) s.append(' ').append(Integer.toHexString(x));
            o.println(s.toString());
        }
        o.close();
    }

    /**
     * Предметы, которые ставят блок: «предмет:вариант блок таблица»; таблица — варианты блока по грани (6), половине клика (2) и
     * повороту (32 по 11,25°). Рамка столкновения блока — в какой клетке нельзя стоять.
     */
    static List<int[]> items(File d) throws Exception {
        PrintWriter o = file(d, "placing.txt");
        o.println("# Снято с загрузчика (Mc189Placing, docs/PLACING.md), руками не править.");
        o.println("# T номер: варианты по грани × половине клика × 32 поворотам, «число*вариант», x — не ставится");
        o.println("# I предмет:вариант блок таблица | A блок вариант=чем стал от клика | B блок рамка (x0 y0 z0 x1 y1 z1), в которой не может стоять игрок");
        Map<String, Integer> tables = new LinkedHashMap<String, Integer>();
        List<int[]> items = new ArrayList<int[]>();
        List<String> lines = new ArrayList<String>();
        for (Object[] a : Mc189Kit.list()) {
            int item = (Integer) a[0], dmg = (Integer) a[1], block = 0, below = STONE;
            if (item == 259 || item == 385) continue; // огонь — не блок из руки
            boolean any = false;
            for (int b : new int[] {STONE, GRASS, 12 << 4, 60 << 4}) { // камень, трава, песок, грядка
                below = b;
                for (int f = 0; f < 6 && !any; f++) any = !plain(item, dmg, f, 0.25f, 5, b, b).equals("-");
                if (any) break;
            }
            if (!any) continue;
            StringBuilder t = new StringBuilder();
            String prev = null;
            int n = 0;
            boolean one = true;
            for (int f = 0; f < 6; f++)
                for (float hy : new float[] {0.25f, 0.75f})
                    for (int y = 0; y < 32; y++) {
                        String r = plain(item, dmg, f, hy, y * 11.25f + 5.6f, below, below);
                        String v = "x";
                        if (r.startsWith(SIDE[f]) && r.indexOf(' ') < 0) {
                            String[] q = r.substring(SIDE[f].length()).split(":");
                            block = Integer.parseInt(q[0]);
                            v = q[1];
                        } else if (!r.equals("-")) one = false; // дверь и прочее из двух клеток — сервер умеет сам
                        if (v.equals(prev)) n++;
                        else {
                            if (prev != null) t.append(n).append('*').append(prev).append(' ');
                            prev = v;
                            n = 1;
                        }
                    }
            t.append(n).append('*').append(prev);
            items.add(new int[] {item, dmg});
            if (!one || block == 0) continue;
            Integer k = tables.get(t.toString());
            if (k == null) {
                tables.put(t.toString(), k = tables.size());
                o.println("T " + k + " " + t);
            }
            lines.add("I " + item + ":" + dmg + " " + block + " " + k);
        }
        for (String l : lines) o.println(l);
        // клик пустой рукой: блок забирает клик себе (дверь, рычаг, верстак…) — рядом ничего не ставится; «id:вариант=стал»
        for (int b = 1; b < 4096; b++) {
            StringBuilder t = new StringBuilder();
            for (int k = 0; k < 16; k++) {
                alz q = state(b << 4 | k);
                if (q == null || id(q) != (b << 4 | k)) continue;
                cells.clear();
                cells.put(key(AT), q);
                cells.put(key(AT.b()), state(STONE));
                look(0, 0, 0.5, 64, 20.5);
                boolean took;
                try {
                    took = q.c().a(world, AT, q, player, cq.b, 0.5f, 0.5f, 0.5f);
                } catch (Throwable e) { // открывает окно игры
                    took = true;
                }
                alz now = cells.get(key(AT));
                if (took) t.append(' ').append(k).append('=').append(now == null ? 0 : id(now) >> 4).append(':').append(now == null ? 0 : id(now) & 15);
            }
            if (t.length() > 0) o.println("A " + b + t);
        }
        for (int b = 1; b < 4096; b++) {
            afh x = afh.c(b);
            if (x == null || x == afi.a) continue;
            cells.clear();
            aug q = null;
            try {
                q = x.a(world, AT, x.Q());
            } catch (Throwable ignored) { // рамка зависит от настоящего мира
                continue;
            }
            if (q != null) o.println("B " + b + " " + (float) q.a + " " + (float) (q.b - 64) + " " + (float) q.c + " " + (float) q.d + " " + (float) (q.e - 64) + " " + (float) q.f);
        }
        o.close();
        return items;
    }

    /** Случайные места: клетки 3×3×3 вокруг клика, игрок рядом, — и что вышло у игры. По ним проверяется сервер (placing.rs). */
    static int cases(File d, List<Integer> all, List<int[]> items) throws Exception {
        PrintWriter o = file(d, "placing_test.txt");
        o.println("# предмет:вариант грань половина поворот наклон | игрок x y z от клетки клика | клетки x,y,z=id:meta | что изменилось");
        int[] common = {16, 2 << 4, 3 << 4, 12 << 4, 20 << 4, 5 << 4, 18 << 4, 31 << 4 | 1, 78 << 4, 78 << 4 | 3, 44 << 4, 44 << 4 | 8, 126 << 4 | 2, 85 << 4, 53 << 4, 53 << 4 | 4, 9 << 4, 106 << 4 | 1,
            89 << 4, 139 << 4, 101 << 4, 60 << 4, 50 << 4 | 5, 96 << 4, 220 << 4, 220 << 4 | 1, 221 << 4, 182 << 4, 171 << 4, 46 << 4};
        Random r = new Random(189);
        int n = 0, done = 0;
        while (n < 4000) {
            int[] it = items.get(r.nextInt(items.size()));
            if (it[0] >= 198 && r.nextInt(4) > 0) continue; // обычных предметов меньше, а правил у них больше
            cells.clear();
            StringBuilder s = new StringBuilder();
            for (int y = -1; y <= 2; y++)
                for (int x = -1; x <= 1; x++)
                    for (int z = -1; z <= 1; z++) {
                        boolean click = x == 0 && y == 0 && z == 0;
                        if (!click && r.nextInt(10) < 6) continue;
                        int v = r.nextInt(6) == 0 ? all.get(r.nextInt(all.size())) : common[r.nextInt(common.length)];
                        cells.put(key(new cj(x, 64 + y, z)), state(v));
                        s.append(s.length() > 0 ? " " : "").append(x).append(',').append(y).append(',').append(z).append('=').append(v >> 4).append(':').append(v & 15);
                    }
            int f = r.nextInt(6), yaw = r.nextInt(360);
            float hy = r.nextBoolean() ? 0.25f : 0.75f, pitch = r.nextInt(181) - 90;
            boolean near = r.nextInt(5) == 0;
            double px = near ? (r.nextInt(25) - 8) / 8.0 : 6.5, pz = near ? (r.nextInt(25) - 8) / 8.0 : 0.5, py = near ? (r.nextInt(33) - 16) / 8.0 : 0;
            look(yaw, pitch, px, 64 + py, pz);
            body = new aug(px - 0.3, 64 + py, pz - 0.3, px + 0.3, 64 + py + 1.8, pz + 0.3);
            String res = use(stack(it[0], it[1]), f, hy);
            if (res.equals("-") && r.nextInt(3) > 0) continue; // отказов много — оставить треть
            if (!res.equals("-")) done++;
            o.println(it[0] + ":" + it[1] + " " + f + " " + hy + " " + yaw + " " + pitch + "|" + px + " " + py + " " + pz + "|" + s + "|" + res);
            n++;
        }
        o.close();
        body = null;
        return done > 0 ? n : 0;
    }

    private Mc189Placing() {}
}
