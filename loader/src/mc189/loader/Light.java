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

    static final MethodHandle ADD, GET_BLOCK, LIGHT_VALUE;

    static {
        MethodHandle h = null, gb = null, lv = null;
        try {
            ClassLoader cl = Launch.classLoader;
            Class<?> wr = Class.forName("bfd", false, cl), state = Class.forName("alz", false, cl), block = Class.forName("afh", false, cl);
            MethodHandles.Lookup lk = MethodHandles.publicLookup();
            h = lk.findVirtual(wr, "a", MethodType.methodType(void.class, int[].class)).asType(MethodType.methodType(void.class, Object.class, int[].class));
            gb = lk.findVirtual(state, "c", MethodType.methodType(block)).asType(MethodType.methodType(Object.class, Object.class));
            lv = lk.findVirtual(block, "r", MethodType.methodType(int.class)).asType(MethodType.methodType(int.class, Object.class));
        } catch (Throwable t) {
            System.err.println("[light] " + t);
        }
        ADD = h;
        GET_BLOCK = gb;
        LIGHT_VALUE = lv;
    }

    static final ThreadLocal<int[]> scratch = new ThreadLocal<int[]>() {
        protected int[] initialValue() { return new int[28]; }
    };

    /** Множители цвета грани с нормалью n при направлении на солнце l. */
    static float[] shade(double nx, double ny, double nz, double[] l) {
        float lam = (float) Math.max(0, nx * l[0] + ny * l[1] + nz * l[2]);
        return new float[] {AMB_R + SUN_R * lam, AMB_G + SUN_G * lam, AMB_B + SUN_B * lam};
    }

    public static void addQuad(Object wr, int[] d, Object state) throws Throwable {
        // 28 = 4 вершины × 7 (обычный формат блоков; у шейдеров — свой, не трогаем); светящиеся блоки (солнце, уран) — как есть
        if (!Space.active || d.length != 28 || (int) LIGHT_VALUE.invokeExact(GET_BLOCK.invokeExact(state)) > 0) {
            ADD.invokeExact(wr, d);
            return;
        }
        int[] q = scratch.get();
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
        float[] s = shade(nx / len, ny / len, nz / len, sunDir);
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
