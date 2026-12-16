package ink.hoka.edit;

import java.util.ArrayList;
import java.util.List;

/** Линия через точки: прямая, гладкая (Катмулл — Ром), Безье, провисшая верёвка. Ответ — частые точки {x, y, z, доля пути}. */
final class Curve {
    static final String[] KINDS = {"smooth", "line", "bezier", "rope"}, NAMES = {"гладкая", "прямая", "Безье", "верёвка"};

    static List<double[]> make(String kind, List<double[]> p, boolean loop, double slack) {
        List<double[]> r = new ArrayList<>();
        if (p.isEmpty()) return r;
        if (p.size() == 1) {
            r.add(new double[] {p.get(0)[0], p.get(0)[1], p.get(0)[2], 0});
            return r;
        }
        List<double[]> q = new ArrayList<>(p);
        if (loop && p.size() > 2) q.add(p.get(0));
        boolean ring = loop && p.size() > 2;
        int n = q.size();
        if (kind.equals("bezier")) {
            double len = length(q);
            int steps = (int) Math.min(20000, Math.ceil(len * 2) + 2);
            for (int i = 0; i <= steps; i++) {
                double t = i / (double) steps;
                double[][] a = new double[n][];
                for (int j = 0; j < n; j++) a[j] = q.get(j).clone();
                for (int k = n - 1; k > 0; k--) for (int j = 0; j < k; j++) for (int c = 0; c < 3; c++) a[j][c] += (a[j + 1][c] - a[j][c]) * t;
                r.add(new double[] {a[0][0], a[0][1], a[0][2], t});
            }
            return share(r);
        }
        for (int i = 0; i + 1 < n; i++) {
            double[] b = q.get(i), c = q.get(i + 1);
            double[] a = i > 0 ? q.get(i - 1) : ring ? q.get(n - 2) : mirror(b, c), d = i + 2 < n ? q.get(i + 2) : ring ? q.get(1) : mirror(c, b);
            double len = dist(b, c);
            int steps = (int) Math.min(5000, Math.max(1, Math.ceil(len * 2)));
            for (int s = i == 0 ? 0 : 1; s <= steps; s++) {
                double t = s / (double) steps;
                double[] v = new double[4];
                for (int k = 0; k < 3; k++) v[k] = kind.equals("smooth")
                        ? 0.5 * (2 * b[k] + (c[k] - a[k]) * t + (2 * a[k] - 5 * b[k] + 4 * c[k] - d[k]) * t * t + (3 * b[k] - a[k] - 3 * c[k] + d[k]) * t * t * t)
                        : b[k] + (c[k] - b[k]) * t;
                if (kind.equals("rope")) v[1] -= slack * len / 4 * (1 - Math.pow(2 * t - 1, 2)); // провис — почти цепная линия
                r.add(v);
            }
        }
        return share(r);
    }

    private static double[] mirror(double[] a, double[] b) {
        return new double[] {2 * a[0] - b[0], 2 * a[1] - b[1], 2 * a[2] - b[2]};
    }

    static double dist(double[] a, double[] b) {
        double x = a[0] - b[0], y = a[1] - b[1], z = a[2] - b[2];
        return Math.sqrt(x * x + y * y + z * z);
    }

    static double length(List<double[]> p) {
        double s = 0;
        for (int i = 1; i < p.size(); i++) s += dist(p.get(i - 1), p.get(i));
        return s;
    }

    private static List<double[]> share(List<double[]> r) {
        double all = length(r), s = 0;
        for (int i = 0; i < r.size(); i++) {
            if (i > 0) s += dist(r.get(i - 1), r.get(i));
            r.get(i)[3] = all == 0 ? 0 : s / all;
        }
        return r;
    }

    /** Клетки прямой между блоками — без дырок. */
    static List<int[]> cells(int[] a, int[] b) {
        List<int[]> r = new ArrayList<>();
        int n = Math.max(Math.abs(b[0] - a[0]), Math.max(Math.abs(b[1] - a[1]), Math.abs(b[2] - a[2])));
        for (int i = 0; i <= n; i++) {
            double t = n == 0 ? 0 : i / (double) n;
            r.add(new int[] {(int) Math.round(a[0] + (b[0] - a[0]) * t), (int) Math.round(a[1] + (b[1] - a[1]) * t), (int) Math.round(a[2] + (b[2] - a[2]) * t)});
        }
        return r;
    }

    private Curve() {}
}
