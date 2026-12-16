package ink.hoka.npc;

import mc189.loader.Rig;

import java.lang.reflect.Field;
import java.util.List;

/**
 * Сколько места модель занимает на самом деле: по всем точкам, за весь круг её обычной анимации. Рамка из файла (Rig.lo/hi) — модель в покое, а
 * анимация может её поставить стоймя или поднять. Порядок преобразований — как в Rig.render.
 */
final class Size {
    private static final int STEPS = 16;

    /** {x0, y0, z0, x1, y1, z1} в точках модели. */
    static double[] of(Rig r, String anim) {
        double[] box = {1e9, 1e9, 1e9, -1e9, -1e9, -1e9};
        try {
            Field f = Rig.Bone.class.getDeclaredField("tris");
            f.setAccessible(true);
            // какую анимацию показывает загрузчик: Mc189Npc.render
            Rig.Anim a = r.anim(anim.isEmpty() ? "idle" : anim);
            if (a == null) for (Rig.Anim q : r.anims) if (q.loop == 1) {
                a = q;
                break;
            }
            int n = a == null || a.len <= 0 ? 1 : STEPS;
            for (int i = 0; i < n; i++) {
                float[][] pose = r.pose(a, n == 1 ? 0 : a.len * i / n);
                double[][] m = new double[r.bones.size()][];
                for (int b = 0; b < m.length; b++) matrix(r, b, pose, m);
                for (int b = 0; b < m.length; b++) if (m[b].length > 0) for (Object tex : (List<?>) f.get(r.bones.get(b))) for (Object t : (List<?>) tex) grow(box, m[b], (float[]) t);
            }
        } catch (ReflectiveOperationException e) {
            box[3] = -1e9;
        }
        return box[3] >= box[0] ? box : new double[] {r.lo[0], r.lo[1], r.lo[2], r.hi[0], r.hi[1], r.hi[2]};
    }

    private static void grow(double[] box, double[] m, float[] v) {
        for (int k = 0; k < 15; k += 5)
            for (int i = 0; i < 3; i++) {
                double q = m[i * 4] * v[k] + m[i * 4 + 1] * v[k + 1] + m[i * 4 + 2] * v[k + 2] + m[i * 4 + 3];
                box[i] = Math.min(box[i], q);
                box[i + 3] = Math.max(box[i + 3], q);
            }
    }

    /** Матрица кости 3×4 вместе с родителями; пустая — кость спрятана (масштаб 0). */
    private static double[] matrix(Rig r, int i, float[][] pose, double[][] done) {
        if (done[i] != null) return done[i];
        done[i] = new double[0]; // круг в родителях — не зависнуть
        Rig.Bone b = r.bones.get(i);
        double[] m = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0};
        if (b.parent >= 0 && b.parent < r.bones.size() && (m = matrix(r, b.parent, pose, done)).length == 0) return m;
        float[] a = pose[i];
        if (a[6] == 0 && a[7] == 0 && a[8] == 0) return done[i];
        m = move(m, b.o[0] + a[3], b.o[1] + a[4], b.o[2] + a[5]);
        m = turn(m, 2, b.r[2] + a[2]);
        m = turn(m, 1, b.r[1] + a[1]);
        m = turn(m, 0, b.r[0] + a[0]);
        for (int k = 0; k < 3; k++) for (int c = 0; c < 3; c++) m[k * 4 + c] *= a[6 + c];
        return done[i] = move(m, -b.o[0], -b.o[1], -b.o[2]);
    }

    private static double[] move(double[] m, double x, double y, double z) {
        double[] q = m.clone();
        for (int k = 0; k < 3; k++) q[k * 4 + 3] += m[k * 4] * x + m[k * 4 + 1] * y + m[k * 4 + 2] * z;
        return q;
    }

    /** Поворот вокруг оси, как glRotatef. */
    private static double[] turn(double[] m, int axis, double deg) {
        if (deg == 0) return m;
        double c = Math.cos(Math.toRadians(deg)), s = Math.sin(Math.toRadians(deg));
        int u = (axis + 1) % 3, v = (axis + 2) % 3;
        double[] q = m.clone();
        for (int k = 0; k < 3; k++) {
            q[k * 4 + u] = m[k * 4 + u] * c + m[k * 4 + v] * s;
            q[k * 4 + v] = m[k * 4 + v] * c - m[k * 4 + u] * s;
        }
        return q;
    }

    private Size() {}
}
