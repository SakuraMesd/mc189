package honoka.loader26.mods.stands;

import java.util.Arrays;

/**
 * Фигурка стойки картинкой: те же суставы и порядок поворотов, что у модели игры (ModelArmorStand: Z, потом Y, потом X), тело —
 * манекен, чтобы позу было видно и на маленьком значке. Для каждой точки помнит часть тела — по ней берут мышью.
 */
final class Figure {
    static final int HEAD = 0, BODY = 1, LARM = 2, RARM = 3, LLEG = 4, RLEG = 5;
    /** сустав x, y, z и коробка x, y, z, ширина, высота, глубина — в точках модели (y вниз, лицо к −z) */
    private static final double[][] PARTS = {
        {0, 0, 0, -4, -8, -4, 8, 8, 8}, {0, 0, 0, -4, 0, -2, 8, 12, 4}, {5, 2, 0, -1, -2, -2, 4, 12, 4},
        {-5, 2, 0, -3, -2, -2, 4, 12, 4}, {1.9, 12, 0, -2, 0, -2, 4, 12, 4}, {-1.9, 12, 0, -2, 0, -2, 4, 12, 4}};
    private static final int[] COLORS = {0xE9C9A4, 0x4E7BE8, 0xD9B48C, 0xD9B48C, 0x35509E, 0x35509E};

    final int w, h;
    final int[] argb;
    /** часть тела в точке, −1 — пусто */
    final byte[] part;

    private Figure(int w, int h) {
        this.w = w;
        this.h = h;
        argb = new int[w * h];
        part = new byte[w * h];
    }

    static double[][] copy(double[][] p) {
        double[][] r = new double[6][];
        for (int i = 0; i < 6; i++) r[i] = p[i].clone();
        return r;
    }

    private static void turn(double[] v, double[] deg) {
        double a = Math.toRadians(deg[0]), b = Math.toRadians(deg[1]), c = Math.toRadians(deg[2]);
        double y = v[1] * Math.cos(a) - v[2] * Math.sin(a), z = v[1] * Math.sin(a) + v[2] * Math.cos(a), x = v[0];
        double x2 = x * Math.cos(b) + z * Math.sin(b), z2 = -x * Math.sin(b) + z * Math.cos(b);
        v[0] = x2 * Math.cos(c) - y * Math.sin(c);
        v[1] = x2 * Math.sin(c) + y * Math.cos(c);
        v[2] = z2;
    }

    /** view — поворот взгляда вокруг фигурки, градусы; hot — подсвеченная часть (−1 — нет); colors — свои цвета частей или null. */
    static Figure draw(double[][] pose, double view, int w, int h, int hot, int[] colors) {
        int s = 2, W = w * s, H = h * s;
        double[] deep = new double[W * H];
        int[] px = new int[W * H];
        byte[] who = new byte[W * H];
        Arrays.fill(deep, 1e9);
        Arrays.fill(who, (byte) -1);
        double k = Math.min(W / 38.0, H / 46.0), va = Math.toRadians(view), tilt = Math.toRadians(12);
        for (int p = 0; p < 6; p++) {
            double[] q = PARTS[p];
            double[][] c = new double[8][];
            for (int i = 0; i < 8; i++) {
                double[] v = {q[3] + ((i & 1) != 0 ? q[6] : 0), q[4] + ((i & 2) != 0 ? q[7] : 0), q[5] + ((i & 4) != 0 ? q[8] : 0)};
                turn(v, pose[p]);
                // модель смотрит на −z, экран — ей в лицо: x зеркально (правая рука слева)
                double x = v[0] + q[0], y = v[1] + q[1] - 8, z = v[2] + q[2];
                double x2 = x * Math.cos(va) - z * Math.sin(va), z2 = x * Math.sin(va) + z * Math.cos(va);
                double y3 = y * Math.cos(tilt) + z2 * Math.sin(tilt) * -1, z3 = y * Math.sin(tilt) + z2 * Math.cos(tilt);
                c[i] = new double[] {W / 2.0 + x2 * k, H / 2.0 + y3 * k, z3};
            }
            int base = colors == null ? COLORS[p] : colors[p];
            int[][] f = {{0, 1, 3, 2}, {5, 4, 6, 7}, {4, 0, 2, 6}, {1, 5, 7, 3}, {4, 5, 1, 0}, {2, 3, 7, 6}};
            double[] light = {1, 0.62, 0.8, 0.8, 1.12, 0.5};
            for (int i = 0; i < 6; i++) {
                int col = shade(base, light[i]);
                if (p == hot) col = mix(col, 0xFFE680, 0.45);
                tri(c[f[i][0]], c[f[i][1]], c[f[i][2]], col, p, W, H, px, deep, who);
                tri(c[f[i][0]], c[f[i][2]], c[f[i][3]], col, p, W, H, px, deep, who);
                if (p == HEAD && i == 0) face(c, W, H, px, deep, who);
            }
        }
        Figure r = new Figure(w, h);
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int a = 0, rr = 0, g = 0, b = 0;
                for (int j = 0; j < s * s; j++) {
                    int v = px[(y * s + j / s) * W + x * s + j % s];
                    if (v == 0) continue;
                    a++;
                    rr += v >> 16 & 255;
                    g += v >> 8 & 255;
                    b += v & 255;
                }
                r.argb[y * w + x] = a == 0 ? 0 : a * 255 / (s * s) << 24 | rr / a << 16 | g / a << 8 | b / a;
                r.part[y * w + x] = who[y * s * W + x * s];
            }
        return r;
    }

    /** Глаза: два тёмных квадрата на лице — видно, куда смотрит. */
    private static void face(double[][] c, int W, int H, int[] px, double[] deep, byte[] who) {
        for (double u : new double[] {0.18, 0.62}) {
            double[][] e = new double[4][];
            double[][] uv = {{u, 0.45}, {u + 0.2, 0.45}, {u + 0.2, 0.62}, {u, 0.62}};
            for (int i = 0; i < 4; i++) {
                e[i] = new double[3];
                for (int j = 0; j < 3; j++) e[i][j] = c[0][j] + (c[1][j] - c[0][j]) * uv[i][0] + (c[2][j] - c[0][j]) * uv[i][1];
                e[i][2] -= 0.05;
            }
            tri(e[0], e[1], e[2], 0x2A2F45, HEAD, W, H, px, deep, who);
            tri(e[0], e[2], e[3], 0x2A2F45, HEAD, W, H, px, deep, who);
        }
    }

    private static void tri(double[] a, double[] b, double[] c, int col, int p, int W, int H, int[] px, double[] deep, byte[] who) {
        double d = (b[0] - a[0]) * (c[1] - a[1]) - (c[0] - a[0]) * (b[1] - a[1]);
        if (Math.abs(d) < 1e-9) return;
        int x0 = (int) Math.max(0, Math.floor(Math.min(a[0], Math.min(b[0], c[0])))), x1 = (int) Math.min(W - 1, Math.ceil(Math.max(a[0], Math.max(b[0], c[0]))));
        int y0 = (int) Math.max(0, Math.floor(Math.min(a[1], Math.min(b[1], c[1])))), y1 = (int) Math.min(H - 1, Math.ceil(Math.max(a[1], Math.max(b[1], c[1]))));
        for (int y = y0; y <= y1; y++)
            for (int x = x0; x <= x1; x++) {
                double u = ((x + 0.5 - a[0]) * (c[1] - a[1]) - (c[0] - a[0]) * (y + 0.5 - a[1])) / d;
                double v = ((b[0] - a[0]) * (y + 0.5 - a[1]) - (x + 0.5 - a[0]) * (b[1] - a[1])) / d;
                if (u < -1e-6 || v < -1e-6 || u + v > 1 + 1e-6) continue;
                double z = a[2] + (b[2] - a[2]) * u + (c[2] - a[2]) * v;
                int i = y * W + x;
                if (z >= deep[i]) continue;
                deep[i] = z;
                px[i] = 0xFF000000 | col;
                who[i] = (byte) p;
            }
    }

    static int shade(int c, double k) {
        int r = 0;
        for (int s = 0; s < 24; s += 8) r |= (int) Math.min(255, (c >> s & 255) * k) << s;
        return r;
    }

    static int mix(int a, int b, double t) {
        int r = 0;
        for (int s = 0; s < 24; s += 8) r |= (int) Math.round((a >> s & 255) * (1 - t) + (b >> s & 255) * t) << s;
        return r;
    }
}
