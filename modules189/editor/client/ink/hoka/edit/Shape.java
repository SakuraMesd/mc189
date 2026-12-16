package ink.hoka.edit;

/** Тела в своих координатах: x, y, z от −1 до 1 по каждой стороне. Отсюда и фигуры, и форма кисти. */
final class Shape {
    static final String[] KINDS = {"sphere", "box", "cylinder", "cone", "pyramid", "capsule", "octa", "dodeca", "icosa", "torus", "tube", "prism", "spiral", "dome"};
    static final String[] NAMES = {"шар", "ящик", "цилиндр", "конус", "пирамида", "капсула", "октаэдр", "додекаэдр", "икосаэдр", "кольцо", "труба", "многоугольник", "спираль", "купол"};

    private static final double G = (1 + Math.sqrt(5)) / 2;
    /** нормали граней: у додекаэдра — вершины икосаэдра, и наоборот */
    private static final double[][] DODECA = norm(new double[][] {{0, 1, G}, {0, 1, -G}, {1, G, 0}, {-1, G, 0}, {G, 0, 1}, {G, 0, -1}});
    private static final double[][] ICOSA = norm(new double[][] {{1, 1, 1}, {1, 1, -1}, {1, -1, 1}, {-1, 1, 1}, {0, 1 / G, G}, {0, 1 / G, -G}, {1 / G, G, 0}, {-1 / G, G, 0}, {G, 0, 1 / G}, {G, 0, -1 / G}});

    private static double[][] norm(double[][] a) {
        for (double[] v : a) {
            double l = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
            for (int i = 0; i < 3; i++) v[i] /= l;
        }
        return a;
    }

    private static double faces(double[][] n, double x, double y, double z) {
        double m = 0;
        for (double[] v : n) m = Math.max(m, Math.abs(v[0] * x + v[1] * y + v[2] * z));
        return m;
    }

    /** «Насколько внутри»: ≤ 1 — внутри. k — сторон у многоугольника, витков у спирали; t — толщина у кольца, трубы и спирали (0…1). */
    static double in(String kind, double x, double y, double z, int k, double t) {
        double h = Math.sqrt(x * x + z * z);
        switch (kind) {
            case "box":
                return Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z)));
            case "cylinder":
                return Math.max(h, Math.abs(y));
            case "cone":
                return Math.max(Math.abs(y), h + (y + 1) / 2 + 1e-9);
            case "pyramid":
                return Math.max(Math.abs(y), Math.max(Math.abs(x), Math.abs(z)) + (y + 1) / 2 + 1e-9);
            case "capsule": {
                double q = Math.max(0, Math.abs(y) - 0.5) * 2;
                return Math.sqrt(h * h + q * q);
            }
            case "octa":
                return Math.abs(x) + Math.abs(y) + Math.abs(z);
            case "dodeca":
                return faces(DODECA, x, y, z) / 0.8507;
            case "icosa":
                return faces(ICOSA, x, y, z) / 0.8507;
            case "torus": {
                double r = Math.max(0.05, t) / 2, q = h - (1 - r);
                return Math.sqrt(q * q + y * y * r * r) / r;
            }
            case "tube":
                return Math.max(Math.abs(y), Math.max(h, (1 - Math.max(0.05, t)) / Math.max(1e-6, h)));
            case "prism": {
                double a = Math.atan2(z, x), s = Math.PI / Math.max(3, k), q = ((a % (2 * s)) + 2 * s) % (2 * s) - s;
                return Math.max(Math.abs(y), h * Math.cos(q) / Math.cos(s));
            }
            case "spiral": {
                double a = (Math.atan2(z, x) / (2 * Math.PI) + 1) % 1, n = Math.max(1, k), arm = h * n - a, d = Math.abs(arm - Math.round(arm));
                return Math.max(Math.abs(y), Math.max(h, d / Math.max(0.05, Math.min(0.5, t * 0.5))));
            }
            case "dome":
                return Math.max(Math.sqrt(h * h + (y + 1) * (y + 1) / 4), y < -1 ? 2 : 0);
            default:
                return Math.sqrt(h * h + y * y);
        }
    }

    /** Поворот на углы (градусы): рыскание, наклон, крен — матрица 3×3 по строкам. */
    static double[] turn(double yaw, double pitch, double roll) {
        double a = Math.toRadians(yaw), b = Math.toRadians(pitch), c = Math.toRadians(roll);
        double ca = Math.cos(a), sa = Math.sin(a), cb = Math.cos(b), sb = Math.sin(b), cc = Math.cos(c), sc = Math.sin(c);
        // Y(a) · X(b) · Z(c)
        return new double[] {ca * cc + sa * sb * sc, -ca * sc + sa * sb * cc, sa * cb, cb * sc, cb * cc, -sb, -sa * cc + ca * sb * sc, sa * sc + ca * sb * cc, ca * cb};
    }

    static double[] mul(double[] m, double x, double y, double z) {
        return new double[] {m[0] * x + m[1] * y + m[2] * z, m[3] * x + m[4] * y + m[5] * z, m[6] * x + m[7] * y + m[8] * z};
    }

    /** Обратный поворот: у поворота обратная матрица — перевёрнутая. */
    static double[] back(double[] m, double x, double y, double z) {
        return new double[] {m[0] * x + m[3] * y + m[6] * z, m[1] * x + m[4] * y + m[7] * z, m[2] * x + m[5] * y + m[8] * z};
    }

    /**
     * Тело из клеток вокруг нуля: размеры w × h × l в блоках, wall — толщина стенки (0 — сплошное). Центр клетки — её середина; у чётного
     * размера центр между клетками, поэтому тело всегда ровное.
     */
    static Sel make(String kind, int w, int h, int l, int wall, int k, double t, double yaw, double pitch, double roll) {
        Sel s = new Sel();
        double[] m = yaw == 0 && pitch == 0 && roll == 0 ? null : turn(yaw, pitch, roll);
        int r = m == null ? 0 : (int) Math.ceil(Math.sqrt((double) w * w + (double) h * h + (double) l * l) / 2) + 1;
        int x0 = m == null ? -(w / 2) : -r, x1 = m == null ? x0 + w - 1 : r, y0 = m == null ? -(h / 2) : -r, y1 = m == null ? y0 + h - 1 : r, z0 = m == null ? -(l / 2) : -r, z1 = m == null ? z0 + l - 1 : r;
        double ox = w % 2 == 0 ? 0.5 : 0, oy = h % 2 == 0 ? 0.5 : 0, oz = l % 2 == 0 ? 0.5 : 0;
        for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
            double px = x + ox, py = y + oy, pz = z + oz;
            if (m != null) {
                double[] q = back(m, px, py, pz);
                px = q[0];
                py = q[1];
                pz = q[2];
            }
            if (in(kind, px * 2 / w, py * 2 / h, pz * 2 / l, k, t) > 1) continue;
            if (wall > 0 && w > wall * 2 && h > wall * 2 && l > wall * 2 && in(kind, px * 2 / (w - wall * 2), py * 2 / (h - wall * 2), pz * 2 / (l - wall * 2), k, t) <= 1) continue;
            s.add(x, y, z);
        }
        return s;
    }

    private Shape() {}
}
