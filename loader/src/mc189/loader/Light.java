package mc189.loader;

import net.minecraft.launchwrapper.Launch;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Свет в космосе: вместо ровного игрового затенения граней (верх 1, бока 0.8/0.6, низ 0.5 — «светлая комната»)
 * грань освещает солнце: обращённая к нему — светлая и тёплая, теневая — почти чёрная, с холодным отсветом.
 * Вшито в BlockModelRenderer вместо WorldRenderer.addVertexData: цвет вершин грани подменяется до записи в буфер
 * (затенение AO и окраска травы/листвы потом домножаются как обычно). На Земле ничего не меняется.
 */
public final class Light {
    /** отсвет в тени (звёзды, туманности) и цвет солнца */
    // 4 дек: было 0.10/0.11/0.16 — теневые грани уходили в чёрное (трава, бедрок); юзер попросил светлее
    static final float AMB_R = 0.34f, AMB_G = 0.36f, AMB_B = 0.44f;
    static final float SUN_R = 1.00f, SUN_G = 0.95f, SUN_B = 0.86f;

    /** направление на солнце от камеры (обновляет Space каждый кадр); грани чанков берут его при сборке */
    static volatile double[] sunDir = {0, 0.17, 0.98};

    static final MethodHandle ADD, GET_BLOCK, LIGHT_VALUE, COMBINED, POS_NEW, POS_X, POS_Y, POS_Z;
    /** цвет света ламп (тёплый) */
    static final float LAMP_R = 1.00f, LAMP_G = 0.88f, LAMP_B = 0.70f;

    static {
        MethodHandle h = null, gb = null, lv = null, cl2 = null, pn = null, px = null, py = null, pz = null;
        try {
            ClassLoader cl = Launch.classLoader;
            Class<?> wr = Class.forName("bfd", false, cl), state = Class.forName("alz", false, cl), block = Class.forName("afh", false, cl);
            MethodHandles.Lookup lk = MethodHandles.publicLookup();
            h = lk.findVirtual(wr, "a", MethodType.methodType(void.class, int[].class)).asType(MethodType.methodType(void.class, Object.class, int[].class));
            gb = lk.findVirtual(state, "c", MethodType.methodType(block)).asType(MethodType.methodType(Object.class, Object.class));
            lv = lk.findVirtual(block, "r", MethodType.methodType(int.class)).asType(MethodType.methodType(int.class, Object.class));
            Class<?> access = Class.forName("adq", false, cl), pos = Class.forName("cj", false, cl);
            cl2 = lk.findVirtual(access, "b", MethodType.methodType(int.class, pos, int.class)).asType(MethodType.methodType(int.class, Object.class, Object.class, int.class));
            pn = lk.findConstructor(pos, MethodType.methodType(void.class, int.class, int.class, int.class)).asType(MethodType.methodType(Object.class, int.class, int.class, int.class));
            px = lk.findVirtual(pos, "n", MethodType.methodType(int.class)).asType(MethodType.methodType(int.class, Object.class));
            py = lk.findVirtual(pos, "o", MethodType.methodType(int.class)).asType(MethodType.methodType(int.class, Object.class));
            pz = lk.findVirtual(pos, "p", MethodType.methodType(int.class)).asType(MethodType.methodType(int.class, Object.class));
        } catch (Throwable t) {
            System.err.println("[light] " + t);
        }
        ADD = h;
        GET_BLOCK = gb;
        LIGHT_VALUE = lv;
        COMBINED = cl2;
        POS_NEW = pn;
        POS_X = px;
        POS_Y = py;
        POS_Z = pz;
    }

    /** Своё на каждый поток сборки чанков: копия вершин, множители, свет ламп по 6 сторонам текущего блока. */
    static final class Scratch {
        final int[] q = new int[28];
        final float[] s = new float[3];
        Object world;
        int px, py, pz;
        final float[] lamp = new float[6];
        int have; // биты сторон, для которых свет ламп уже взят
    }

    static final ThreadLocal<Scratch> scratch = new ThreadLocal<Scratch>() {
        protected Scratch initialValue() { return new Scratch(); }
    };

    /** Множители цвета грани с нормалью n при направлении на солнце l. */
    static float[] shade(double nx, double ny, double nz, double[] l) {
        return shade(nx, ny, nz, l, new float[3]);
    }

    static float[] shade(double nx, double ny, double nz, double[] l, float[] out) {
        float lam = (float) Math.max(0, nx * l[0] + ny * l[1] + nz * l[2]);
        out[0] = AMB_R + SUN_R * lam;
        out[1] = AMB_G + SUN_G * lam;
        out[2] = AMB_B + SUN_B * lam;
        return out;
    }

    /** Сторона (0..5: −y +y −z +z −x +x) по преобладающей оси нормали. */
    static int dir(double nx, double ny, double nz) {
        double ax = Math.abs(nx), ay = Math.abs(ny), az = Math.abs(nz);
        if (ay >= ax && ay >= az) return ny > 0 ? 1 : 0;
        if (ax >= az) return nx > 0 ? 5 : 4;
        return nz > 0 ? 3 : 2;
    }

    /** lamp(), но не больше одного запроса света на сторону блока: у моделей сотни граней на один блок. */
    static float lampCached(Scratch sc, Object world, Object pos, double nx, double ny, double nz) {
        if (world == null || pos == null) return 0f;
        // по координатам, не по объекту: сборка чанка гоняет один изменяемый BlockPos по всем блокам
        int x, y, z;
        try {
            x = (int) POS_X.invokeExact(pos);
            y = (int) POS_Y.invokeExact(pos);
            z = (int) POS_Z.invokeExact(pos);
        } catch (Throwable t) {
            return 0f;
        }
        if (sc.world != world || sc.px != x || sc.py != y || sc.pz != z) {
            sc.world = world;
            sc.px = x;
            sc.py = y;
            sc.pz = z;
            sc.have = 0;
        }
        int d = dir(nx, ny, nz);
        if ((sc.have & 1 << d) == 0) {
            sc.lamp[d] = lamp(world, pos, nx, ny, nz);
            sc.have |= 1 << d;
        }
        return sc.lamp[d];
    }

    /** Свет ламп у грани (0..1): блочный свет клетки, куда смотрит грань (для внутренних граней моделей — своя). */
    static float lamp(Object world, Object pos, double nx, double ny, double nz) {
        if (world == null || pos == null || COMBINED == null) return 0f;
        try {
            double ax = Math.abs(nx), ay = Math.abs(ny), az = Math.abs(nz);
            int dx = 0, dy = 0, dz = 0;
            if (ay >= ax && ay >= az) dy = ny > 0 ? 1 : -1;
            else if (ax >= az) dx = nx > 0 ? 1 : -1;
            else dz = nz > 0 ? 1 : -1;
            Object p = POS_NEW.invokeExact((int) POS_X.invokeExact(pos) + dx, (int) POS_Y.invokeExact(pos) + dy, (int) POS_Z.invokeExact(pos) + dz);
            int c = (int) COMBINED.invokeExact(world, p, 0);
            int bl = (c >> 4) & 15;
            if (bl == 0) return 0f;
            float f = bl / 15f;
            return f * f * (3 - 2 * f); // мягкий спад к краю света
        } catch (Throwable t) {
            return 0f;
        }
    }

    /** Старый вызов (без мира) — на случай чужих вставок. */
    public static void addQuad(Object wr, int[] d, Object state) throws Throwable {
        addQuad(wr, d, state, null, null);
    }

    public static void addQuad(Object wr, int[] d, Object state, Object world, Object pos) throws Throwable {
        // 28 = 4 вершины × 7 (обычный формат блоков; у шейдеров — свой, не трогаем); светящиеся блоки (солнце, уран) — как есть
        if (!Space.active || d.length != 28 || (int) LIGHT_VALUE.invokeExact(GET_BLOCK.invokeExact(state)) > 0) {
            ADD.invokeExact(wr, d);
            return;
        }
        shadeQuad(wr, d, world, pos);
    }

    /** Без OptiFine: игра передаёт сам блок (Block), а не состояние. */
    public static void addQuadBlock(Object wr, int[] d, Object block, Object world, Object pos) throws Throwable {
        if (!Space.active || d.length != 28 || (int) LIGHT_VALUE.invokeExact(block) > 0) {
            ADD.invokeExact(wr, d);
            return;
        }
        shadeQuad(wr, d, world, pos);
    }

    static void shadeQuad(Object wr, int[] d, Object world, Object pos) throws Throwable {
        Scratch sc = scratch.get();
        int[] q = sc.q;
        System.arraycopy(d, 0, q, 0, 28);
        float x0 = Float.intBitsToFloat(d[0]), y0 = Float.intBitsToFloat(d[1]), z0 = Float.intBitsToFloat(d[2]);
        float ax = Float.intBitsToFloat(d[7]) - x0, ay = Float.intBitsToFloat(d[8]) - y0, az = Float.intBitsToFloat(d[9]) - z0;
        float bx = Float.intBitsToFloat(d[14]) - x0, by = Float.intBitsToFloat(d[15]) - y0, bz = Float.intBitsToFloat(d[16]) - z0;
        double nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx; // наружу (обход граней игры)
        double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1e-9) {
            ADD.invokeExact(wr, d);
            return;
        }
        float[] s = shade(nx / len, ny / len, nz / len, sunDir, sc.s);
        // лампы рядом: грань не темнее их тёплого света (солнце и лампа — что ярче)
        float lp = lampCached(sc, world, pos, nx, ny, nz);
        if (lp > 0) {
            s[0] = Math.max(s[0], lp * LAMP_R);
            s[1] = Math.max(s[1], lp * LAMP_G);
            s[2] = Math.max(s[2], lp * LAMP_B);
        }
        for (int v = 0; v < 4; v++) {
            int c = d[v * 7 + 3]; // ABGR; запечённое затенение игры заменяем своим, белый цвет грани сохраняем
            int a = c >>> 24;
            int r = Math.min(255, (int) (s[0] * 255)), g = Math.min(255, (int) (s[1] * 255)), b = Math.min(255, (int) (s[2] * 255));
            q[v * 7 + 3] = a << 24 | b << 16 | g << 8 | r;
        }
        ADD.invokeExact(wr, q);
    }

    private Light() {}
}
