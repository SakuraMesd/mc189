package mc189.loader;

/** Кватернионы double[4] = (x, y, z, w) и поворот векторов — для кораблей (как JOML у оригинала полёта). */
final class Quat {
    static double[] id() {
        return new double[] {0, 0, 0, 1};
    }

    /** a ⊗ b (Гамильтон): сначала поворот b, потом a. */
    static double[] mul(double[] a, double[] b) {
        return new double[] {
                a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
                a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
                a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
                a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2]};
    }

    /** Поворот вокруг оси корабля (0 — X, 1 — Y, 2 — Z) на угол в градусах, справа: q ⊗ R (как rotateX/Y/Z у JOML). */
    static double[] rot(double[] q, int axis, double deg) {
        double h = Math.toRadians(deg) * 0.5, s = Math.sin(h);
        double[] r = {0, 0, 0, Math.cos(h)};
        r[axis] = s;
        return mul(q, r);
    }

    static double[] norm(double[] q) {
        double l = Math.sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
        if (!(l > 1e-12)) return id();
        return new double[] {q[0] / l, q[1] / l, q[2] / l, q[3] / l};
    }

    static double[] conj(double[] q) {
        return new double[] {-q[0], -q[1], -q[2], q[3]};
    }

    /** q·v·q⁻¹ */
    static double[] rotate(double[] q, double vx, double vy, double vz) {
        double ux = q[0], uy = q[1], uz = q[2], w = q[3];
        // t = 2 (u × v)
        double tx = 2 * (uy * vz - uz * vy), ty = 2 * (uz * vx - ux * vz), tz = 2 * (ux * vy - uy * vx);
        return new double[] {
                vx + w * tx + (uy * tz - uz * ty),
                vy + w * ty + (uz * tx - ux * tz),
                vz + w * tz + (ux * ty - uy * tx)};
    }

    static double[] slerp(double[] a, double[] b, double t) {
        double dot = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3];
        double s = 1;
        if (dot < 0) {
            dot = -dot;
            s = -1;
        }
        double k0, k1;
        if (dot > 0.9995) { // почти одинаковые — линейно
            k0 = 1 - t;
            k1 = t * s;
        } else {
            double th = Math.acos(dot), sn = Math.sin(th);
            k0 = Math.sin((1 - t) * th) / sn;
            k1 = Math.sin(t * th) / sn * s;
        }
        return norm(new double[] {a[0] * k0 + b[0] * k1, a[1] * k0 + b[1] * k1, a[2] * k0 + b[2] * k1, a[3] * k0 + b[3] * k1});
    }

    /** Матрица OpenGL (по столбцам) из поворота q; сдвиг нулевой. */
    static void matrix(double[] q, java.nio.FloatBuffer out) {
        double x = q[0], y = q[1], z = q[2], w = q[3];
        double xx = x * x, yy = y * y, zz = z * z, xy = x * y, xz = x * z, yz = y * z, wx = w * x, wy = w * y, wz = w * z;
        out.clear();
        out.put((float) (1 - 2 * (yy + zz))).put((float) (2 * (xy + wz))).put((float) (2 * (xz - wy))).put(0);
        out.put((float) (2 * (xy - wz))).put((float) (1 - 2 * (xx + zz))).put((float) (2 * (yz + wx))).put(0);
        out.put((float) (2 * (xz + wy))).put((float) (2 * (yz - wx))).put((float) (1 - 2 * (xx + yy))).put(0);
        out.put(0).put(0).put(0).put(1);
        out.flip();
    }

    private Quat() {}
}
