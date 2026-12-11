package mc189.loader;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Method;
import java.nio.FloatBuffer;

/**
 * Камера раскраски «Хамелеона» и луч с экрана (docs/CHAMELEON-MODE.md §2). Игровая часть — Mc189Cam (src-mc): вид со
 * стороны, свои повороты частей тела; здесь — снятые матрицы OpenGL и счёт: какой пиксель скина своего игрока под
 * точкой экрана, куда в мир смотрит точка экрана.
 */
public final class Cam {
    /** открыта раскраска: камера вокруг своего игрока (yaw/pitch — куда смотрит камера, dist — сколько хочется блоков) */
    public static volatile boolean paint;
    public static float yaw, pitch;
    public static double dist = 1.2;
    /** части тела своего игрока после отрисовки: голова, тело, правая и левая рука, правая и левая нога —
     *  {смещение x, y, z; точка поворота x, y, z; углы x, y, z} (ModelRenderer) */
    public static final float[][] parts = new float[6][9];
    public static volatile boolean haveParts, sneak;
    static boolean haveBody, haveWorld;
    static double[] bodyMv, bodyP, worldMv, worldP;
    /** углы кубов частей в их собственных координатах (ModelPlayer, пиксели, y вниз) */
    static final int[][] CORNER = {{-4, -8, -4}, {-4, 0, -2}, {-3, -2, -2}, {-1, -2, -2}, {-2, 0, -2}, {-2, 0, -2}};
    static final FloatBuffer FB = BufferUtils.createFloatBuffer(16);

    static double[] get(int what) {
        FB.clear();
        GL11.glGetFloat(what, FB);
        double[] m = new double[16];
        for (int i = 0; i < 16; i++) m[i] = FB.get(i);
        return m;
    }

    /** Матрицы своего игрока (из Scale.pre — в RenderPlayer.preRenderCallback, рост уже учтён). */
    static void body() {
        bodyMv = get(GL11.GL_MODELVIEW_MATRIX);
        bodyP = get(GL11.GL_PROJECTION_MATRIX);
        haveBody = true;
    }

    /** Матрицы мира (Ships.render — конец отрисовки сущностей: камера, начало — у ног наблюдателя). */
    static void world() {
        if (!paint) return;
        worldMv = get(GL11.GL_MODELVIEW_MATRIX);
        worldP = get(GL11.GL_PROJECTION_MATRIX);
        haveWorld = true;
    }

    // ---------- матрицы 4×4 по столбцам, как в OpenGL ----------

    static double[] mul(double[] a, double[] b) {
        double[] r = new double[16];
        for (int c = 0; c < 4; c++)
            for (int l = 0; l < 4; l++)
                for (int k = 0; k < 4; k++) r[c * 4 + l] += a[k * 4 + l] * b[c * 4 + k];
        return r;
    }

    static double[] move(double x, double y, double z) {
        return new double[] {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, x, y, z, 1};
    }

    static double[] scale(double s) {
        return new double[] {s, 0, 0, 0, 0, s, 0, 0, 0, 0, s, 0, 0, 0, 0, 1};
    }

    /** Поворот на a радиан вокруг оси 0 — x, 1 — y, 2 — z. */
    static double[] turn(double a, int axis) {
        double c = Math.cos(a), s = Math.sin(a);
        switch (axis) {
            case 0: return new double[] {1, 0, 0, 0, 0, c, s, 0, 0, -s, c, 0, 0, 0, 0, 1};
            case 1: return new double[] {c, 0, -s, 0, 0, 1, 0, 0, s, 0, c, 0, 0, 0, 0, 1};
            default: return new double[] {c, s, 0, 0, -s, c, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
        }
    }

    /** Обратная к матрице без перспективы (последняя строка 0 0 0 1); null — вырожденная. */
    static double[] inverse(double[] m) {
        double a = m[0], b = m[4], c = m[8], d = m[1], e = m[5], f = m[9], g = m[2], h = m[6], i = m[10];
        double det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g);
        if (Math.abs(det) < 1e-18) return null;
        double[] r = new double[16];
        r[0] = (e * i - f * h) / det;
        r[4] = (c * h - b * i) / det;
        r[8] = (b * f - c * e) / det;
        r[1] = (f * g - d * i) / det;
        r[5] = (a * i - c * g) / det;
        r[9] = (c * d - a * f) / det;
        r[2] = (d * h - e * g) / det;
        r[6] = (b * g - a * h) / det;
        r[10] = (a * e - b * d) / det;
        r[12] = -(r[0] * m[12] + r[4] * m[13] + r[8] * m[14]);
        r[13] = -(r[1] * m[12] + r[5] * m[13] + r[9] * m[14]);
        r[14] = -(r[2] * m[12] + r[6] * m[13] + r[10] * m[14]);
        r[15] = 1;
        return r;
    }

    /** m · (x, y, z, w). */
    static double[] apply(double[] m, double x, double y, double z, double w) {
        return new double[] {m[0] * x + m[4] * y + m[8] * z + m[12] * w, m[1] * x + m[5] * y + m[9] * z + m[13] * w, m[2] * x + m[6] * y + m[10] * z + m[14] * w};
    }

    /** Луч из глаза камеры через точку экрана (пиксели от левого верхнего угла). */
    static double[] eyeRay(double[] p, double sx, double sy, int w, int h) {
        double nx = 2 * (sx + 0.5) / w - 1, ny = 1 - 2 * (sy + 0.5) / h;
        return new double[] {(nx + p[8]) / p[0], (ny + p[9]) / p[5], -1};
    }

    // ---------- луч в своего игрока ----------

    /** Матрица части тела: пиксели части → глаз камеры (как RendererLivingEntity + ModelRenderer). */
    static double[] partMatrix(float[] q) {
        double[] m = mul(bodyMv, scale(0.9375));
        m = mul(m, move(0, -1.5078125 + (sneak ? 0.2 : 0), 0));
        m = mul(m, move(q[0] + q[3] / 16.0, q[1] + q[4] / 16.0, q[2] + q[5] / 16.0));
        m = mul(m, turn(q[8], 2));
        m = mul(m, turn(q[7], 1));
        m = mul(m, turn(q[6], 0));
        return mul(m, scale(1 / 16.0));
    }

    /** Пиксель развёртки своего игрока под точкой экрана; −1 — мимо. */
    static int pickBody(double sx, double sy, int w, int h) {
        if (!haveBody || !haveParts) return -1;
        double[] dir = eyeRay(bodyP, sx, sy, w, h);
        double[] best = {Double.MAX_VALUE};
        int hit = -1;
        for (int i = Pose.local() == Pose.CURL ? 1 : 0; i < 6; i++) { // у калачика головы не видно
            double[] inv = inverse(partMatrix(parts[i]));
            if (inv == null) continue;
            double[] o = apply(inv, 0, 0, 0, 1), d = apply(inv, dir[0], dir[1], dir[2], 0);
            // в координаты куба развёртки: x слева направо, y снизу вверх, z от спины к лицу
            int[] b = Paint.BOX[i], c = CORNER[i];
            int px = Paint.boxPixel(b, new double[] {o[0] - c[0], c[1] + b[3] - o[1], c[2] + b[4] - o[2]}, new double[] {d[0], -d[1], -d[2]}, best);
            if (px >= 0) hit = px;
        }
        return hit;
    }

    // ---------- луч в мир ----------

    static Method mUnshade, mBegin, mEnd;

    static Class<?> game() throws Exception {
        return Class.forName("Mc189Cam", true, Items.cl());
    }

    /**
     * Цвет точки мира без света: из цвета на экране убрать тень грани блока и освещение — покрашенный этим цветом
     * игрок, стоя рядом, выглядит так же (свет на него ляжет заново).
     */
    static int unshade(int rgb, double sx, double sy, int w, int h) {
        if (!haveWorld) return rgb;
        try {
            double[] inv = inverse(worldMv), dir = eyeRay(worldP, sx, sy, w, h);
            if (inv == null) return rgb;
            double[] o = apply(inv, 0, 0, 0, 1), d = apply(inv, dir[0], dir[1], dir[2], 0);
            if (mUnshade == null) mUnshade = game().getMethod("unshade", int.class, double[].class, double[].class);
            return (Integer) mUnshade.invoke(null, rgb, o, d);
        } catch (Throwable t) {
            System.err.println("[cam] пипетка: " + t);
            return rgb;
        }
    }

    /** Раскраску открыли: вид со стороны, лицом к камере. */
    static void begin() {
        haveBody = haveParts = haveWorld = false;
        pitch = 12;
        dist = Math.max(0.7, 3.2 * Scale.localScale);
        try {
            if (mBegin == null) mBegin = game().getMethod("begin");
            mBegin.invoke(null);
        } catch (Throwable t) {
            System.err.println("[cam] " + t);
        }
        paint = true;
    }

    static void end() {
        if (!paint) return;
        paint = false;
        try {
            if (mEnd == null) mEnd = game().getMethod("end");
            mEnd.invoke(null);
        } catch (Throwable t) {
            System.err.println("[cam] " + t);
        }
    }

    private Cam() {}
}
