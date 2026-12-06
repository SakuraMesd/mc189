/*
 * Своё (MC189, этап R2): раскладка четырёхугольников секции по сторонам нормали — для пропуска отвёрнутых от камеры
 * групп при отрисовке (по мотивам ModelQuadFacing / «block face culling» Sodium/Celeritas, но на данных формата BLOCK).
 *
 * This file is part of the mc189-render module and is licensed under the GNU Lesser General Public License,
 * version 3 (see LICENSE-LGPL-3.0.txt in this directory).
 */
package mc189.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

/**
 * Группы: 0 −Y, 1 +Y, 2 −Z, 3 +Z, 4 −X, 5 +X (порядок EnumFacing игры), 6 — «все» (наклонные, вырожденные).
 * Квад попадает в группу стороны, только если все 4 вершины лежат ровно в одной плоскости оси (координата совпадает
 * побитно) — тогда плоскость известна точно и отбрасывание «камера по ту сторону плоскости» совпадает с отбрасыванием
 * задних граней GL (лицевая — против часовой, как в игре). Внутри группы порядок квадов прежний (устойчивая раскладка).
 */
public final class FaceGroups {
    /**
     * -Dmc189.bb.octgroups=1: наклонные квады (модели Blockbench) — не в «все», а в 8 групп по октанту нормали
     * (знаки nx, ny, nz): группы 6..13, «все» — 14. Без флага — прежние 7 групп, раскладка байт в байт прежняя.
     */
    public static final boolean OCT = "1".equals(System.getProperty("mc189.bb.octgroups"));
    public static final int DOWN = 0, UP = 1, NORTH = 2, SOUTH = 3, WEST = 4, EAST = 5, OCT0 = 6;
    public static final int ALL = OCT ? 14 : 6, COUNT = ALL + 1;
    /**
     * -Dmc189.bb.lod=1: дальняя упрощённая сетка моделей Blockbench. Квад секции — обычный (0), «мелочь» модели
     * (LOD_DETAIL, только вблизи) или «только вдали» (LOD_FAR). Внутри каждой группы порядок: мелочь, обычные, только вдали —
     * вблизи рисуется [начало, LOD_FAR_AT), вдали [LOD_COMMON_AT, конец): оба куска сплошные. Без флага — всё как раньше.
     */
    public static final boolean LOD = "1".equals(System.getProperty("mc189.bb.lod"));
    public static final byte LOD_DETAIL = 1, LOD_FAR = 2;
    /** с LOD в начале групп ещё: [LOD_COMMON_AT + g] — начало обычных в группе g, [LOD_FAR_AT + g] — начало «только вдали», [LOD_ANY] ≠ 0 — есть куски моделей */
    public static final int LOD_COMMON_AT = COUNT + 1, LOD_FAR_AT = LOD_COMMON_AT + COUNT, LOD_ANY = LOD_FAR_AT + COUNT;
    /** дальше скольких блоков (от камеры до рамки секции) секция рисуется дальней сеткой: -Dmc189.bb.lod.dist, по умолчанию 32 */
    public static final double LOD_DIST = lodDist();
    /** чисел на секцию: начал групп (COUNT + 1; с LOD ещё 2·COUNT + 1) и плоскостей (6 сторон; с OCT ещё по 3 на октант) */
    public static final int STRIDE = LOD ? LOD_ANY + 1 : COUNT + 1, PLANES = OCT ? 6 + 8 * 3 : 6;

    private static double lodDist() {
        try {
            return Double.parseDouble(System.getProperty("mc189.bb.lod.dist", "32"));
        } catch (NumberFormatException e) {
            return 32;
        }
    }
    /** ints на вершину и квад формата BLOCK (28 байт) */
    static final int VI = 7, QI = 28;

    private static final ThreadLocal<int[][]> SCRATCH = new ThreadLocal<int[][]>() {
        protected int[][] initialValue() {
            return new int[2][0];
        }
    };

    /**
     * Разложить квады буфера (позиция → позиция + vertices·28, порядок байт — родной) по группам, на месте.
     * offsets[0..7] — начало каждой группы и конец (в квадах); planes[g] для g&lt;6 — крайняя плоскость группы в
     * координатах секции: для «+» сторон — наименьшая, для «−» — наибольшая (группа не видна, если камера за ней).
     */
    public static void sort(ByteBuffer data, int vertices, int[] offsets, float[] planes) {
        sort(data, vertices, offsets, planes, null);
    }

    /**
     * То же; cls (с -Dmc189.bb.lod=1, иначе null) — класс каждого квада (0, LOD_DETAIL, LOD_FAR): внутри группы мелочь,
     * обычные, только вдали; в offsets (длиной STRIDE) — ещё начала обычных и «только вдали» по группам и LOD_ANY.
     */
    public static void sort(ByteBuffer data, int vertices, int[] offsets, float[] planes, byte[] cls) {
        int quads = vertices / 4;
        int n = quads * QI;
        int[][] sc = SCRATCH.get();
        if (sc[0].length < n) {
            sc[0] = new int[n + n / 4];
            sc[1] = new int[n + n / 4];
        }
        int[] src = sc[0], dst = sc[1];
        ByteBuffer d = data.duplicate().order(ByteOrder.nativeOrder());
        IntBuffer ib = d.asIntBuffer();
        ib.get(src, 0, n);
        int[] cnt = new int[COUNT];
        byte[] grp = new byte[quads];
        for (int g = 0; g < 6; g++) planes[g] = (g & 1) == 1 ? Float.POSITIVE_INFINITY : Float.NEGATIVE_INFINITY;
        if (OCT) {
            // октант o: бит оси = 1 — нормаль по оси ≥ 0 (крайняя — наименьшая координата), 0 — ≤ 0 (наибольшая);
            // ось, по которой ни у одного квада группы нормаль не отлична от нуля, остаётся ±∞ (проверка проходит всегда)
            for (int o = 0; o < 8; o++)
                for (int a = 0; a < 3; a++)
                    planes[6 + o * 3 + a] = (o >> a & 1) == 1 ? Float.POSITIVE_INFINITY : Float.NEGATIVE_INFINITY;
        }
        for (int q = 0; q < quads; q++) {
            int g = group(src, q * QI);
            if (OCT && g == ALL) {
                int oc = octant(src, q * QI);
                if (oc >= 0) {
                    int o = oc & 7, mask = oc >> 3, b = 6 + o * 3;
                    g = OCT0 + o;
                    for (int a = 0; a < 3; a++) {
                        if ((mask >> a & 1) == 0) continue;
                        boolean pos = (o >> a & 1) == 1;
                        for (int k = 0; k < 4; k++) {
                            float p = Float.intBitsToFloat(src[q * QI + k * VI + a]);
                            planes[b + a] = pos ? Math.min(planes[b + a], p) : Math.max(planes[b + a], p);
                        }
                    }
                }
            }
            grp[q] = (byte) g;
            cnt[g]++;
            if (g < 6) {
                float p = Float.intBitsToFloat(src[q * QI + axisOf(g)]);
                if ((g & 1) == 1) planes[g] = Math.min(planes[g], p);
                else planes[g] = Math.max(planes[g], p);
            }
        }
        offsets[0] = 0;
        for (int g = 0; g < COUNT; g++) offsets[g + 1] = offsets[g] + cnt[g];
        int[] at = new int[COUNT];
        System.arraycopy(offsets, 0, at, 0, COUNT);
        if (LOD && offsets.length >= STRIDE) {
            // по классам внутри групп: мелочь (ранг 0), обычные (1), только вдали (2)
            int[] c3 = new int[COUNT * 3];
            if (cls != null) for (int q = 0; q < quads; q++) c3[grp[q] * 3 + rank(cls[q])]++;
            int[] at3 = new int[COUNT * 3];
            for (int g = 0; g < COUNT; g++) {
                if (cls == null) c3[g * 3 + 1] = cnt[g];
                at3[g * 3] = offsets[g];
                at3[g * 3 + 1] = offsets[g] + c3[g * 3];
                at3[g * 3 + 2] = at3[g * 3 + 1] + c3[g * 3 + 1];
                offsets[LOD_COMMON_AT + g] = at3[g * 3 + 1];
                offsets[LOD_FAR_AT + g] = at3[g * 3 + 2];
            }
            boolean any = false;
            if (cls != null) for (int q = 0; q < quads && !any; q++) any = cls[q] != 0;
            offsets[LOD_ANY] = any ? 1 : 0;
            if (cls != null) {
                for (int q = 0; q < quads; q++) System.arraycopy(src, q * QI, dst, (at3[grp[q] * 3 + rank(cls[q])]++) * QI, QI);
                ib.position(0);
                ib.put(dst, 0, n);
                return;
            }
        }
        for (int q = 0; q < quads; q++) System.arraycopy(src, q * QI, dst, (at[grp[q]]++) * QI, QI);
        ib.position(0);
        ib.put(dst, 0, n);
    }

    /** порядок класса внутри группы: мелочь 0, обычные 1, только вдали 2 */
    private static int rank(byte c) {
        return c == LOD_DETAIL ? 0 : c == LOD_FAR ? 2 : 1;
    }

    /** -Dmc189.bb.lod=1: секция дальше LOD_DIST — расстояние от камеры (координаты секции) до рамки 16³. */
    public static boolean lodFar(double cx, double cy, double cz) {
        double dx = cx < 0 ? -cx : cx > 16 ? cx - 16 : 0;
        double dy = cy < 0 ? -cy : cy > 16 ? cy - 16 : 0;
        double dz = cz < 0 ? -cz : cz > 16 ? cz - 16 : 0;
        return dx * dx + dy * dy + dz * dz > LOD_DIST * LOD_DIST;
    }

    /** смещение (в int) координаты оси группы внутри вершины: Y=1, Z=2, X=0 */
    static int axisOf(int g) {
        return g < 2 ? 1 : g < 4 ? 2 : 0;
    }

    /** Группа квада по 4 вершинам, начиная с int-смещения o. */
    static int group(int[] v, int o) {
        for (int axis = 0; axis < 3; axis++) {
            int c = v[o + axis];
            if (v[o + VI + axis] != c || v[o + 2 * VI + axis] != c || v[o + 3 * VI + axis] != c) continue;
            // все вершины в плоскости оси: сторона — по знаку нормали (диагонали (v2−v0)×(v3−v1), против часовой)
            int a = (axis + 1) % 3, b = (axis + 2) % 3;
            float da1 = f(v, o, 2, a) - f(v, o, 0, a), db1 = f(v, o, 2, b) - f(v, o, 0, b);
            float da2 = f(v, o, 3, a) - f(v, o, 1, a), db2 = f(v, o, 3, b) - f(v, o, 1, b);
            float nrm = da1 * db2 - db1 * da2;
            if (nrm == 0F || Float.isNaN(nrm)) return ALL;
            boolean pos = nrm > 0F;
            switch (axis) {
                case 0: return pos ? EAST : WEST;
                case 1: return pos ? UP : DOWN;
                default: return pos ? SOUTH : NORTH;
            }
        }
        return ALL;
    }

    /**
     * Октант нормали наклонного квада: o | mask &lt;&lt; 3 (o — биты знаков «+» по осям x, y, z; mask — оси, где нормаль
     * не нулевая), или −1 — не в октант (знаки расходятся, вырожденный, NaN). Берутся нормали всех четырёх угловых
     * треугольников (v_k, v_k+1, v_k+2) — так верно при любом делении квада на треугольники и для неплоского квада:
     * если у каждого треугольника знак n_i нулевой или равен знаку октанта, а камера по каждой такой оси за крайней
     * вершиной группы (s_i·(c_i − ext_i) ≤ 0), то n·(c − v) ≤ 0 — треугольник повёрнут к камере задом.
     */
    static int octant(int[] v, int o) {
        int pos = 0, neg = 0;
        for (int k = 0; k < 4; k++) {
            int k1 = (k + 1) & 3, k2 = (k + 2) & 3;
            double ax = d(v, o, k1, 0) - d(v, o, k, 0), ay = d(v, o, k1, 1) - d(v, o, k, 1), az = d(v, o, k1, 2) - d(v, o, k, 2);
            double bx = d(v, o, k2, 0) - d(v, o, k, 0), by = d(v, o, k2, 1) - d(v, o, k, 1), bz = d(v, o, k2, 2) - d(v, o, k, 2);
            double nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
            if (Double.isNaN(nx) || Double.isNaN(ny) || Double.isNaN(nz)) return -1;
            if (nx > 0) pos |= 1; else if (nx < 0) neg |= 1;
            if (ny > 0) pos |= 2; else if (ny < 0) neg |= 2;
            if (nz > 0) pos |= 4; else if (nz < 0) neg |= 4;
        }
        if ((pos & neg) != 0 || (pos | neg) == 0) return -1;
        return pos | (pos | neg) << 3;
    }

    private static double d(int[] v, int o, int vert, int axis) {
        return Float.intBitsToFloat(v[o + vert * VI + axis]);
    }

    private static float f(int[] v, int o, int vert, int axis) {
        return Float.intBitsToFloat(v[o + vert * VI + axis]);
    }

    /**
     * Видна ли группа g при камере (cx, cy, cz) в координатах секции (камера − угол секции). Запас eps — на случай
     * погрешности float у плоскостей, далёких от угла.
     */
    public static boolean visible(int g, float[] planes, double cx, double cy, double cz) {
        return visibleAt(g, planes, 0, cx, cy, cz);
    }

    /** То же, что visible, но плоскости — PLANES чисел с base в общем массиве (RenderRegion.Layer). */
    public static boolean visibleAt(int g, float[] planes, int base, double cx, double cy, double cz) {
        if (g >= 6) return g >= ALL || octVisible(g - OCT0, planes, base + 6 + (g - OCT0) * 3, cx, cy, cz);
        final double eps = 1.0E-3;
        double c = g < 2 ? cy : g < 4 ? cz : cx;
        return (g & 1) == 1 ? c > planes[base + g] - eps : c < planes[base + g] + eps;
    }

    /** Октантная группа не видна, только если камера по всем трём осям за крайними вершинами (±∞ — ось не проверяется). */
    private static boolean octVisible(int o, float[] planes, int b, double cx, double cy, double cz) {
        final double eps = 1.0E-3;
        if ((o & 1) != 0 ? cx > planes[b] - eps : cx < planes[b] + eps) return true;
        if ((o & 2) != 0 ? cy > planes[b + 1] - eps : cy < planes[b + 1] + eps) return true;
        return (o & 4) != 0 ? cz > planes[b + 2] - eps : cz < planes[b + 2] + eps;
    }

    private FaceGroups() {}
}
