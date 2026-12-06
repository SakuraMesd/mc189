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
    public static final int DOWN = 0, UP = 1, NORTH = 2, SOUTH = 3, WEST = 4, EAST = 5, ALL = 6, COUNT = 7;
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
        for (int q = 0; q < quads; q++) {
            int g = group(src, q * QI);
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
        for (int q = 0; q < quads; q++) System.arraycopy(src, q * QI, dst, (at[grp[q]]++) * QI, QI);
        ib.position(0);
        ib.put(dst, 0, n);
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

    private static float f(int[] v, int o, int vert, int axis) {
        return Float.intBitsToFloat(v[o + vert * VI + axis]);
    }

    /**
     * Видна ли группа g при камере (cx, cy, cz) в координатах секции (камера − угол секции). Запас eps — на случай
     * погрешности float у плоскостей, далёких от угла.
     */
    public static boolean visible(int g, float[] planes, double cx, double cy, double cz) {
        if (g >= 6) return true;
        final double eps = 1.0E-3;
        double c = g < 2 ? cy : g < 4 ? cz : cx;
        return (g & 1) == 1 ? c > planes[g] - eps : c < planes[g] + eps;
    }

    /** То же, что visible, но плоскости — 6 чисел с base в общем массиве (RenderRegion.Layer). */
    public static boolean visibleAt(int g, float[] planes, int base, double cx, double cy, double cz) {
        if (g >= 6) return true;
        final double eps = 1.0E-3;
        double c = g < 2 ? cy : g < 4 ? cz : cx;
        return (g & 1) == 1 ? c > planes[base + g] - eps : c < planes[base + g] + eps;
    }

    private FaceGroups() {}
}
