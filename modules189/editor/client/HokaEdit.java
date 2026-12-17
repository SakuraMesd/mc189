import mc189.loader.HoBuild;
import mc189.loader.Tall;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;

import java.util.HashMap;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.function.IntUnaryOperator;
import java.util.function.LongToIntFunction;

/**
 * Игровая часть редактора построек (docs/EDITOR.md): классы игры без пакета, поэтому и этот без пакета; грузится поверх игрового загрузчика,
 * поэтому наружу — только типы Java. Блок — номер << 4 | вид (afh.d — реестр состояний). Место пакуется в long: высота — мировая.
 * Имена 1.8.9: ave Minecraft (h игрок, f мир, c PlayerController, t настройки, ae() рисовальщик блоков), afh блок, alz состояние, cj место,
 * cq сторона, bfd WorldRenderer, bms.a вид вершин блока, pk сущность (s t u место, v w x скорость, y z поворот), wl способности.
 */
public final class HokaEdit {
    static long pack(int x, int y, int z) {
        return (long) (x & 0xFFFFFF) << 40 | (long) (z & 0xFFFFFF) << 16 | y & 0xFFFF;
    }

    static int px(long p) {
        return (int) (p >> 40);
    }

    static int pz(long p) {
        return (int) (p << 24 >> 40);
    }

    static int py(long p) {
        return (short) p;
    }

    private static int wy() {
        return Tall.worldY(0);
    }

    private static alz state(int b) {
        alz s = b <= 0 ? null : (alz) afh.d.a(b);
        return s == null ? afi.a.Q() : s;
    }

    private static int id(alz s) {
        return afh.d.b(s);
    }

    public static boolean known(int b) {
        return b > 0 && b < 65535 && afh.d.a(b) != null;
    }

    /** Имя и свойства блока в игре: «minecraft:oak_stairs[facing=east,half=bottom,shape=straight]»; null — нет такого. */
    public static IntFunction<String> states() {
        return b -> {
            alz s = b <= 15 || b > 65535 ? null : (alz) afh.d.a(b);
            return s == null || id(s) != b ? null : s.toString();
        };
    }

    // ---------- мир ----------

    public static LongToIntFunction world() {
        return p -> {
            bdb w = ave.A().f;
            if (w == null) return 0;
            int v = id(w.p(new cj(px(p), py(p) - wy(), pz(p))));
            return v < 0 ? 0 : v;
        };
    }

    public static boolean ready() {
        ave mc = ave.A();
        return mc != null && mc.h != null && mc.f != null;
    }

    public static boolean creative() {
        return ready() && ave.A().h.bA.d;
    }

    public static void say(String command) {
        ave.A().h.e(command);
    }

    /** Нарисовать у себя сразу, не дожидаясь сервера: l — место, l + 1 — блок. */
    public static void put(long[] l) {
        bdb w = ave.A().f;
        if (w == null) return;
        for (int i = 0; i + 1 < l.length; i += 2) w.b(new cj(px(l[i]), py(l[i]) - wy(), pz(l[i])), state((int) l[i + 1]));
    }

    /** Звук установки или поломки блока. */
    public static void sound(int b, boolean broke) {
        afh.b s = state(b).c().H;
        if (s != null) ave.A().h.a(broke ? s.a() : s.b(), (s.d() + 1) / 2, s.e() * 0.8f);
    }

    // ---------- что известно о блоке ----------

    public static IntUnaryOperator flags() {
        return b -> {
            alz s = (alz) afh.d.a(b);
            if (s == null) return 0;
            afh k = s.c();
            arm m = k.t();
            int f = 0;
            if (m.d()) return 4;
            if (m.c()) f |= 2;
            if (k.d()) f |= 8;
            if (k.c() && k.d()) f |= 1;
            return f;
        };
    }

    private static final Map<Object, Integer> SPRITES = new HashMap<>();
    private static int[] atlas;
    private static int atlasW;

    /** Точки картинки блока. У неподвижных картинок игра их не хранит — берём с атласа видеокарты (один раз весь). */
    private static int[] pixels(bmi t) {
        if (t.k() > 0) return t.a(0)[0];
        if (atlas == null) {
            int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            GL11.glPushClientAttrib(GL11.GL_ALL_CLIENT_ATTRIB_BITS);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, sheet != null ? sheet.b() : ave.A().T().b());
            atlasW = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
            int h = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
            java.nio.IntBuffer b = org.lwjgl.BufferUtils.createIntBuffer(atlasW * h);
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, b);
            GL11.glPopClientAttrib();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
            atlas = new int[atlasW * h];
            b.get(atlas);
        }
        int w = t.c(), h = t.d();
        int[] r = new int[w * h];
        for (int y = 0; y < h; y++) System.arraycopy(atlas, (t.b() + y) * atlasW + t.a(), r, y * w, w);
        return r;
    }

    public static IntUnaryOperator color() {
        return b -> {
            try {
                alz s = (alz) afh.d.a(b);
                if (s == null) return -1;
                bmi t = drawer().a().a(s);
                if (t == null) return -1;
                Integer c = SPRITES.get(t);
                if (c == null) {
                    long r = 0, g = 0, l = 0, n = 0;
                    for (int q : pixels(t)) {
                        int a = q >>> 24;
                        if (a < 40) continue;
                        r += (q >> 16 & 255) * a;
                        g += (q >> 8 & 255) * a;
                        l += (q & 255) * a;
                        n += a;
                    }
                    SPRITES.put(t, c = n == 0 ? -1 : (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (l / n));
                }
                int tint = s.c().h(s);
                if (c < 0 || tint == 0xFFFFFF || tint < 0) return c;
                return (c >> 16 & 255) * (tint >> 16 & 255) / 255 << 16 | (c >> 8 & 255) * (tint >> 8 & 255) / 255 << 8 | (c & 255) * (tint & 255) / 255;
            } catch (RuntimeException e) {
                return -1;
            }
        };
    }

    public static IntFunction<String> names() {
        return b -> {
            int[] i = item(b);
            String n;
            try {
                n = i == null ? state(b).c().f() : new zx(zw.b(i[0]), 1, i[1]).q();
            } catch (RuntimeException e) {
                n = String.valueOf(b >> 4);
            }
            return n;
        };
    }

    /** Предмет, которым рисуют значок этого блока: {номер, вид}; null — такого нет. */
    public static int[] item(int b) {
        alz s = state(b);
        afh k = s.c();
        zw it = zw.a(k);
        if (it == null) return null;
        int d = 0;
        try {
            d = k.a(s);
        } catch (RuntimeException e) { /* без вида */ }
        if (!it.k()) d = 0;
        return new int[] {zw.b(it), d};
    }

    /** Блок, который ставит предмет; −1 — не блок. */
    public static int block(int item, int damage) {
        zw it = zw.b(item);
        if (!(it instanceof yo)) return -1;
        try {
            int v = id(((yo) it).d().a(it.a(damage)));
            return v <= 15 ? -1 : v;
        } catch (RuntimeException e) { // поршень: вид решается только при установке
            int v = id(((yo) it).d().Q());
            return v <= 15 ? -1 : v;
        }
    }

    // ---------- игрок ----------

    /** {x, y (мировая, ноги), z, поворот, наклон, рост глаз} между тиками. */
    public static double[] player(float pt) {
        bew p = ave.A().h;
        return new double[] {p.p + (p.s - p.p) * pt, p.q + (p.t - p.q) * pt + wy(), p.r + (p.u - p.r) * pt, p.A + (p.y - p.A) * pt, p.B + (p.z - p.B) * pt, p.aS()};
    }

    /** Переставить себя (облёт, сдвиг камеры); y — мировая, ноги. */
    public static void move(double x, double y, double z) {
        bew p = ave.A().h;
        p.b(x, y - wy(), z);
        p.v = p.w = p.x = 0;
    }

    public static void look(float yaw, float pitch) {
        bew p = ave.A().h;
        p.y = p.A = yaw;
        p.z = p.B = Math.max(-90, Math.min(90, pitch));
    }

    /** Полететь с такой скоростью (блоков за тик); зовётся каждый тик. */
    public static void fly(double vx, double vy, double vz) {
        bew p = ave.A().h;
        if (!p.bA.c) return;
        if (!p.bA.b) {
            p.bA.b = true;
            p.t();
        }
        p.v = vx;
        p.w = vy;
        p.x = vz;
    }

    public static void flySpeed(float k) {
        ave.A().h.bA.a(0.05f * k);
    }

    /** Сквозь блоки: тем же выключателем, что /hobuild, но у себя. */
    public static void noclip(boolean on) {
        HoBuild.active = on;
    }

    private static float gamma = -1;

    /** Ярче темноты: k 0…1; −1 — как было. */
    public static void bright(float k) {
        avh o = ave.A().t;
        if (k < 0) {
            if (gamma >= 0) o.aJ = gamma;
            gamma = -1;
            return;
        }
        if (gamma < 0) gamma = o.aJ;
        o.aJ = Math.max(gamma, k * 10);
    }

    /** Вещь с пометками сервера (меню, компас): не трогать, у себя мы её не повторим. */
    private static boolean own(zx s) {
        return s != null && s.n();
    }

    /** Под прицелом игры — существо. */
    public static boolean entity() {
        auh s = ave.A().s;
        return s != null && s.d != null;
    }

    public static boolean screen() {
        return ave.A().m != null;
    }

    /** В руке: {номер, вид}; null — пусто. */
    public static int[] held() {
        zx s = ave.A().h.bi.h();
        return s == null ? null : new int[] {zw.b(s.b()), s.i()};
    }

    /** 9 ячеек хотбара: номер, вид, сколько, по порядку; пусто — −1. */
    public static int[] hotbar() {
        int[] r = new int[27];
        for (int i = 0; i < 9; i++) {
            zx s = ave.A().h.bi.a[i];
            r[i * 3] = s == null ? -1 : zw.b(s.b());
            r[i * 3 + 1] = s == null ? 0 : s.i();
            r[i * 3 + 2] = s == null ? 0 : s.b;
        }
        return r;
    }

    /** Положить в ячейку хотбара (творческий): id < 0 — убрать. */
    public static void slot(int i, int id, int damage, int count) {
        ave mc = ave.A();
        if (own(mc.h.bi.a[i])) return;
        zw it = id < 0 ? null : zw.b(id);
        zx s = it == null ? null : new zx(it, Math.max(1, count), damage);
        mc.h.bi.a[i] = s;
        mc.c.a(s, 36 + i);
    }

    public static int current() {
        return ave.A().h.bi.c;
    }

    public static void select(int i) {
        ave.A().h.bi.c = i;
    }

    /** Держат ли кнопку «ломать» или «использовать» — по игре, а не по мыши: щелчок в окне сюда не попадает. */
    public static boolean pressed(boolean use) {
        avh o = ave.A().t;
        return (use ? o.ag : o.ai).d();
    }

    /** Взмахнуть рукой. */
    public static void swing() {
        ave.A().h.bw();
    }

    /** Взять этот блок в руку: есть в хотбаре — выбрать, иначе положить. */
    public static void pick(int id, int damage) {
        wm inv = ave.A().h.bi;
        for (int i = 0; i < 9; i++) if (inv.a[i] != null && zw.b(inv.a[i].b()) == id && inv.a[i].i() == damage) {
            inv.c = i;
            return;
        }
        if (inv.a[inv.c] != null) for (int i = 0; i < 9; i++) if (inv.a[i] == null || own(inv.a[inv.c]) && !own(inv.a[i])) {
            inv.c = i;
            break;
        }
        slot(inv.c, id, damage, 1);
    }

    /** Каким боком встанет предмет из руки: как решает сама игра. y — мировая; side — грань, по которой кликнули. */
    public static int placed(int item, int damage, int x, int y, int z, int side, float hx, float hy, float hz) {
        zw it = zw.b(item);
        ave mc = ave.A();
        if (!(it instanceof yo)) return -1;
        afh k = ((yo) it).d();
        try {
            int v = id(k.a(mc.f, new cj(x, y - wy(), z), cq.a(side), hx, hy, hz, it.a(damage), mc.h));
            return v <= 15 ? -1 : v;
        } catch (RuntimeException e) {
            return block(item, damage);
        }
    }

    // ---------- рисование блоков ----------

    /** Мир из чужих блоков: полный свет, без сундуков и табличек. */
    private static final class Over implements adq {
        final LongToIntFunction w;
        /** места рисунка — от его угла: у вершин точность float, далеко от нуля блоки задрожали бы */
        final int x, y, z;

        Over(LongToIntFunction w, int x, int y, int z) {
            this.w = w;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        private int at(cj p) {
            return w.applyAsInt(pack(p.n() + x, p.o() + y, p.p() + z));
        }

        public akw s(cj p) { return null; }
        public int b(cj p, int l) { return 0xF000F0; }
        public alz p(cj p) { return state(at(p)); }
        public boolean d(cj p) { return at(p) <= 15; }
        public ady b(cj p) { return ave.A() != null && ave.A().f != null ? ave.A().f.b(new cj(p.n() + x, 64, p.p() + z)) : ady.q; }
        public boolean W() { return false; }
        public int a(cj p, cq s) { return 0; }
        public adr G() { return adr.b; }
    }

    private static bfd buffer;
    private static boolean told;

    /**
     * Собрать рисунок блоков (список OpenGL list; 0 — завести): cells — x, y, z, блок подряд; w — что вокруг (соседи прячут грани); ox oy oz —
     * начало координат рисунка. Ответ — номер списка.
     */
    public static int mesh(int list, int[] cells, int n, LongToIntFunction w, int ox, int oy, int oz) {
        if (buffer == null) buffer = new bfd(0x80000);
        bgd r = drawer();
        Over over = new Over(w, ox, oy, oz);
        bfd b = buffer;
        b.a(7, bms.a);
        for (int i = 0; i + 3 < n; i += 4) {
            alz s = state(cells[i + 3]);
            if (s.c().b() == -1) continue;
            try {
                cj p = new cj(cells[i] - ox, cells[i + 1] - oy, cells[i + 2] - oz);
                if (s.c().b() == 2) s = afi.f.Q(); // сундук игра рисует отдельно — здесь просто доски
                r.a(s, p, over, b);
            } catch (Throwable t) { // один блок без рисунка не мешает остальным
                if (!told) t.printStackTrace();
                told = true;
            }
        }
        if (list == 0) list = GL11.glGenLists(1);
        b.e();
        GL11.glNewList(list, GL11.GL_COMPILE);
        new bfe().a(b);
        GL11.glEndList();
        return list;
    }

    public static void atlas() {
        if (ave.A() != null && ave.A().P() != null) ave.A().P().a(bmh.g);
    }

    /** Кэш игры о состоянии OpenGL: после нашего рисования он мог соврать. */
    public static void bound() {
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
    }

    // ---------- проверка без игры (modules189/editor/test) ----------

    private static bgd drawer;
    private static bmh sheet;

    public static void test(Object renderItem) throws Exception {
        bou m = ((bjh) renderItem).a().a();
        // настройки игры без клавиатуры не создать — хватит пустых
        Class<?> u = Class.forName("sun.misc.Unsafe");
        java.lang.reflect.Field f = u.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        java.lang.reflect.Method make = u.getMethod("allocateInstance", Class.class);
        ave mc = (ave) make.invoke(f.get(null), ave.class);
        java.lang.reflect.Field self = null;
        for (java.lang.reflect.Field q : ave.class.getDeclaredFields()) {
            q.setAccessible(true);
            if (q.getType() == bmh.class) q.set(mc, m.b());
            if (q.getType() == ave.class) self = q;
        }
        Object was = self.get(null);
        self.set(null, mc); // вода берёт картинки у самой игры
        drawer = new bgd(m.c(), (avh) make.invoke(f.get(null), avh.class));
        self.set(null, was);
        sheet = m.b();
    }

    public static void testAtlas() {
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, sheet.b());
    }

    private static bgd drawer() {
        return drawer != null ? drawer : ave.A().ae();
    }

    private HokaEdit() {}
}
