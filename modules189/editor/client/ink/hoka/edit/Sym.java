package ink.hoka.edit;

import java.util.List;

/** Симметрия: всё, что строишь, повторяется с другой стороны оси. Середина — в половинках блока: 2·x + 1 — середина блока x, 2·x — его край. */
final class Sym {
    boolean on, x, y, z;
    /** повторить по кругу: 0 — нет, 2 — напротив, 4 — с четырёх сторон */
    int turn;
    int cx, cy, cz;
    int range = 100;

    boolean active() {
        return on && (x || y || z || turn > 0);
    }

    void at(int bx, int by, int bz) {
        cx = bx * 2 + 1;
        cy = by * 2 + 1;
        cz = bz * 2 + 1;
        on = true;
    }

    Cells apply(Cells c) {
        if (!active()) return c;
        Cells r = c.copy();
        if (turn > 0) {
            // поворот по часовой (сверху): (dx, dz) → (−dz, dx); чётность середин по x и z должна совпасть
            int qx = cx, qz = turn == 4 && (cx & 1) != (cz & 1) ? cz + 1 : cz;
            for (int i = 1; i < 4; i++) {
                if (turn == 2 && i != 2) continue;
                int n = i;
                c.each((a, b, d, s) -> {
                    if (far(a, d)) return;
                    int dx = 2 * a + 1 - qx, dz = 2 * d + 1 - qz;
                    for (int k = 0; k < n; k++) {
                        int t = dx;
                        dx = -dz;
                        dz = t;
                    }
                    add(r, (qx + dx - 1) / 2.0, b, (qz + dz - 1) / 2.0, Info.yaw(s, n));
                });
            }
        }
        if (x) flip(r, Info.FLIP_X);
        if (z) flip(r, Info.FLIP_Z);
        if (y) flip(r, Info.FLIP_Y);
        if (r.size() > Ops.MAX) throw new Ops.TooBig();
        return r;
    }

    private void flip(Cells r, int t) {
        r.copy().each((a, b, d, s) -> {
            if (far(a, d)) return;
            int v = Info.turn(t, s);
            if (t == Info.FLIP_X) add(r, cx - a - 1, b, d, v);
            else if (t == Info.FLIP_Z) add(r, a, b, cz - d - 1, v);
            else add(r, a, cy - b - 1, d, v);
        });
    }

    private boolean far(int a, int d) {
        return Math.abs(2 * a + 1 - cx) > range * 2 || Math.abs(2 * d + 1 - cz) > range * 2;
    }

    /** Нарисованное рукой важнее отражения. */
    private static void add(Cells r, double a, int b, double d, int s) {
        int i = (int) Math.floor(a), k = (int) Math.floor(d);
        if (r.get(i, b, k) < 0) r.put(i, b, k, s);
    }

    void lines(List<double[]> o) {
        if (!on) return;
        double a = cx / 2.0, b = cy / 2.0, c = cz / 2.0, n = 12;
        if (x) Tool.boxLines(o, a, b - n, c - n, a, b + n, c + n, 0xFF5A5A);
        if (z) Tool.boxLines(o, a - n, b - n, c, a + n, b + n, c, 0x5C9BFF);
        if (y) Tool.boxLines(o, a - n, b, c - n, a + n, b, c + n, 0x7BE08A);
        o.add(new double[] {a, b - n, c, a, b + n, c, 0xFFD65A});
        Tool.boxLines(o, a - 0.15, b - 0.15, c - 0.15, a + 0.15, b + 0.15, c + 0.15, 0xFFD65A);
    }
}
