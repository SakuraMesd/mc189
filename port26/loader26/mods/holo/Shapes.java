package honoka.loader26.mods.holo;

/** Контуры фигур: точки по кругу в рамке 0…w × 0…h; есть точка, откуда видны все (Render.fan), — заливка веером от неё. */
final class Shapes {
    static final String[] ALL = {"rect", "ellipse", "triangle", "diamond", "hexagon", "star", "heart", "arrow", "bubble"};
    static final String[] NAMES = {"Прямоугольник", "Круг", "Треугольник", "Ромб", "Шестиугольник", "Звезда", "Сердце", "Стрелка", "Облачко"};

    static String title(String s) {
        for (int i = 0; i < ALL.length; i++) if (ALL[i].equals(s)) return NAMES[i];
        return "Фигура";
    }

    static double[][] points(String shape, double w, double h, double radius) {
        double cx = w / 2, cy = h / 2;
        switch (shape) {
            case "ellipse": {
                int n = 64;
                double[][] p = new double[n][];
                for (int i = 0; i < n; i++) {
                    double a = Math.PI * 2 * i / n;
                    p[i] = new double[] {cx + Math.cos(a) * cx, cy + Math.sin(a) * cy};
                }
                return p;
            }
            case "triangle": return norm(w, h, 0.5, 0, 1, 1, 0, 1);
            case "diamond": return norm(w, h, 0.5, 0, 1, 0.5, 0.5, 1, 0, 0.5);
            case "hexagon": return norm(w, h, 0.25, 0, 0.75, 0, 1, 0.5, 0.75, 1, 0.25, 1, 0, 0.5);
            case "star": {
                double[][] p = new double[10][];
                for (int i = 0; i < 10; i++) {
                    double a = -Math.PI / 2 + Math.PI * i / 5, r = i % 2 == 0 ? 1 : 0.42;
                    p[i] = new double[] {cx + Math.cos(a) * r * cx, cy + Math.sin(a) * r * cy};
                }
                return p;
            }
            case "heart": {
                int n = 48;
                double[][] p = new double[n][];
                for (int i = 0; i < n; i++) {
                    double t = Math.PI * 2 * i / n, s = Math.sin(t);
                    double hx = 16 * s * s * s, hy = 13 * Math.cos(t) - 5 * Math.cos(2 * t) - 2 * Math.cos(3 * t) - Math.cos(4 * t);
                    p[i] = new double[] {cx + hx / 32 * w, (12 - hy) / 29 * h};
                }
                return p;
            }
            case "arrow": return norm(w, h, 0, 0.3, 0.6, 0.3, 0.6, 0, 1, 0.5, 0.6, 1, 0.6, 0.7, 0, 0.7);
            case "bubble": {
                double b = h * 0.8, r = Math.min(Math.max(radius, Math.min(w, b) * 0.18), Math.min(w, b) / 2);
                double[][] q = round(w, b, r);
                // хвостик — в нижней стороне, между нижними углами
                int at = q.length * 3 / 4;
                double[][] p = new double[q.length + 3][];
                System.arraycopy(q, 0, p, 0, at);
                p[at] = new double[] {w * 0.42, b};
                p[at + 1] = new double[] {w * 0.22, h};
                p[at + 2] = new double[] {w * 0.25, b};
                System.arraycopy(q, at, p, at + 3, q.length - at);
                return p;
            }
            default: return round(w, h, Math.min(radius, Math.min(w, h) / 2));
        }
    }

    private static double[][] norm(double w, double h, double... v) {
        double[][] p = new double[v.length / 2][];
        for (int i = 0; i < p.length; i++) p[i] = new double[] {v[2 * i] * w, v[2 * i + 1] * h};
        return p;
    }

    /** Скруглённый прямоугольник: по кругу с верхнего левого угла через верхний правый; углы — поровну точек. */
    static double[][] round(double w, double h, double r) {
        int n = r < 0.5 ? 1 : 9;
        double[][] p = new double[n * 4][];
        double[][] c = {{r, r}, {w - r, r}, {w - r, h - r}, {r, h - r}};
        for (int k = 0; k < 4; k++)
            for (int i = 0; i < n; i++) {
                double a = Math.PI + Math.PI / 2 * k + (n == 1 ? Math.PI / 4 : Math.PI / 2 * i / (n - 1));
                p[k * n + i] = n == 1 ? new double[] {k == 1 || k == 2 ? w : 0, k >= 2 ? h : 0} : new double[] {c[k][0] + Math.cos(a) * r, c[k][1] + Math.sin(a) * r};
            }
        return p;
    }

    /** Контур, сдвинутый наружу на d (внутрь — d < 0): вдоль средних нормалей. */
    static double[][] grow(double[][] p, double d) {
        int n = p.length;
        double area = 0;
        for (int i = 0; i < n; i++) area += p[i][0] * p[(i + 1) % n][1] - p[(i + 1) % n][0] * p[i][1];
        double side = area > 0 ? 1 : -1;
        double[][] r = new double[n][];
        for (int i = 0; i < n; i++) {
            double[] a = p[(i + n - 1) % n], b = p[i], c = p[(i + 1) % n];
            double x1 = b[0] - a[0], y1 = b[1] - a[1], x2 = c[0] - b[0], y2 = c[1] - b[1];
            double l1 = Math.max(1e-9, Math.hypot(x1, y1)), l2 = Math.max(1e-9, Math.hypot(x2, y2));
            double nx = (y1 / l1 + y2 / l2) * side, ny = -(x1 / l1 + x2 / l2) * side, l = Math.max(1e-9, Math.hypot(nx, ny));
            // острый угол: до края дальше, но не бесконечно
            double k = Math.min(3, 2 / l);
            r[i] = new double[] {b[0] + nx / l * d * k, b[1] + ny / l * d * k};
        }
        return r;
    }

    private Shapes() {}
}
