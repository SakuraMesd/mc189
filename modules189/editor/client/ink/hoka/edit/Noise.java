package ink.hoka.edit;

/** Шумы 0…1, одинаковые для одного зерна: плавный, ячейки, трещины, белый. Свои — на хэше координат. */
final class Noise {
    static final String[] KINDS = {"smooth", "cells", "cracks", "blobs", "white"}, NAMES = {"плавный", "ячейки", "трещины", "пятна", "белый"};

    static long hash(long seed, int x, int y, int z) {
        long h = seed * 0x9E3779B97F4A7C15L + x * 0xC2B2AE3D27D4EB4FL + y * 0x165667B19E3779F9L + z * 0x27D4EB2F165667C5L;
        h = (h ^ h >>> 30) * 0xBF58476D1CE4E5B9L;
        h = (h ^ h >>> 27) * 0x94D049BB133111EBL;
        return h ^ h >>> 31;
    }

    /** Случайное 0…1 в клетке. */
    static double rnd(long seed, int x, int y, int z) {
        return (hash(seed, x, y, z) >>> 11) * 0x1.0p-53;
    }

    private static double ease(double t) {
        return t * t * t * (t * (t * 6 - 15) + 10);
    }

    private static double mix(double a, double b, double t) {
        return a + (b - a) * t;
    }

    /** Наклон в узле сетки · смещение (градиентный шум). */
    private static double grad(long s, int x, int y, int z, double dx, double dy, double dz) {
        int h = (int) (hash(s, x, y, z) & 15);
        double u = h < 8 ? dx : dy, v = h < 4 ? dy : h == 12 || h == 14 ? dx : dz;
        return ((h & 1) == 0 ? u : -u) + ((h & 2) == 0 ? v : -v);
    }

    /** Плавный: −1…1. */
    static double smooth(long s, double x, double y, double z) {
        int ix = (int) Math.floor(x), iy = (int) Math.floor(y), iz = (int) Math.floor(z);
        double dx = x - ix, dy = y - iy, dz = z - iz, u = ease(dx), v = ease(dy), w = ease(dz);
        double[] c = new double[8];
        for (int i = 0; i < 8; i++) c[i] = grad(s, ix + (i & 1), iy + (i >> 1 & 1), iz + (i >> 2), dx - (i & 1), dy - (i >> 1 & 1), dz - (i >> 2));
        return mix(mix(mix(c[0], c[1], u), mix(c[2], c[3], u), v), mix(mix(c[4], c[5], u), mix(c[6], c[7], u), v), w);
    }

    /** Две ближайшие точки ячеек: {расстояние до ближайшей, до второй, её хэш}. */
    static double[] cells(long s, double x, double y, double z, double jitter) {
        int ix = (int) Math.floor(x), iy = (int) Math.floor(y), iz = (int) Math.floor(z);
        double a = 1e9, b = 1e9, id = 0;
        for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) for (int k = -1; k <= 1; k++) {
            int cx = ix + i, cy = iy + j, cz = iz + k;
            double px = cx + 0.5 + (rnd(s, cx, cy, cz) - 0.5) * jitter - x, py = cy + 0.5 + (rnd(s + 1, cx, cy, cz) - 0.5) * jitter - y, pz = cz + 0.5 + (rnd(s + 2, cx, cy, cz) - 0.5) * jitter - z;
            double d = Math.sqrt(px * px + py * py + pz * pz);
            if (d < a) {
                b = a;
                a = d;
                id = rnd(s + 3, cx, cy, cz);
            } else if (d < b) b = d;
        }
        return new double[] {a, b, id};
    }

    /** Шум вида kind в точке, 0…1; scale — размер пятна в блоках. */
    static double at(String kind, long seed, double x, double y, double z, double scale, int octaves) {
        scale = Math.max(0.5, scale);
        switch (kind) {
            case "white":
                return rnd(seed, (int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
            case "cells":
                return cells(seed, x / scale, y / scale, z / scale, 1)[2];
            case "cracks": {
                double[] c = cells(seed, x / scale, y / scale, z / scale, 1);
                return Math.min(1, (c[1] - c[0]) * 1.6);
            }
            case "blobs":
                return Math.max(0, 1 - cells(seed, x / scale, y / scale, z / scale, 1)[0] * 1.15);
            default: {
                double v = 0, amp = 1, sum = 0, f = 1 / scale;
                for (int i = 0; i < Math.max(1, octaves); i++) {
                    v += smooth(seed + i * 101L, x * f, y * f, z * f) * amp;
                    sum += amp;
                    amp *= 0.5;
                    f *= 2;
                }
                return Math.max(0, Math.min(1, v / sum * 0.75 + 0.5));
            }
        }
    }

    private Noise() {}
}
