package ink.hoka.edit;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * Ведение зажатой кнопкой. Взгляд за тик перескакивает через блоки, поэтому луч проводится по всему пути от прошлого взгляда к нынешнему:
 * каждая грань по дороге — ровно один раз. На только что поставленные блоки не ставим, иначе ряд рос бы в лицо. Летишь с зажатой кнопкой —
 * ряд продолжается от последнего блока туда, куда летишь.
 */
final class Stroke {
    interface Act {
        /** Сделать дело на этой грани: место нового блока или null — не вышло. */
        int[] at(Tool.Hit h);
    }

    /** столько тиков (с нынешним) свежий блок — не опора: пауза игры между блоками при зажатой кнопке — 4 */
    static final int FRESH = 5;
    /** столько тиков без нового блока — и ряд за полётом забыт */
    private static final int LINE = 10;

    private final Map<Long, Integer> fresh = new HashMap<>();
    private double[] was;
    private int[] last;
    /** откуда смотрели, когда встал последний блок */
    private double[] from;
    private int line;

    private static long key(int x, int y, int z) {
        return (long) (x & 0xFFFFFF) << 40 | (long) (z & 0xFFFFFF) << 16 | y & 0xFFFF;
    }

    /** Кнопку нажали заново: с чистого листа, первый блок — ровно под прицелом. */
    void press() {
        fresh.clear();
        was = null;
        last = null;
    }

    void tick() {
        for (Iterator<Map.Entry<Long, Integer>> i = fresh.entrySet().iterator(); i.hasNext(); ) {
            Map.Entry<Long, Integer> e = i.next();
            if (e.getValue() <= 1) i.remove();
            else e.setValue(e.getValue() - 1);
        }
        if (last != null && --line < 0) last = null;
    }

    /**
     * Провести от прошлого взгляда к этому (now — глаз и направление). far — докуда достаёт рука; air — на каком расстоянии ставить, если впереди
     * пусто (0 — не ставить); build — ставим (а не меняем и не ломаем). Ответ — сделано ли хоть что-то.
     */
    boolean go(World w, double[] now, double far, double air, boolean build, Act act) {
        double[] p = was == null || dist(was, now) > 24 ? now : was;
        was = now.clone();
        Set<String> tried = new HashSet<>();
        boolean any = false;
        int n = steps(w, p, now, far, air);
        for (int i = 0; i <= n; i++) {
            double k = n == 0 ? 1 : (double) i / n;
            double[] e = new double[6];
            for (int j = 0; j < 6; j++) e[j] = p[j] + (now[j] - p[j]) * k;
            Tool.Hit h = hit(w, e, far, air);
            if (h == null || !tried.add(h.x + " " + h.y + " " + h.z + " " + h.side)) continue;
            if (build && fresh.containsKey(key(h.x, h.y, h.z))) continue;
            int[] q = act.at(h);
            if (q == null) continue;
            any = true;
            if (build) mark(q, now.clone());
        }
        return any || build && follow(now, act);
    }

    private static double dist(double[] a, double[] b) {
        return Math.sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2]));
    }

    private static Tool.Hit hit(World w, double[] e, double far, double air) {
        double[] v = {e[3], e[4], e[5]};
        Tool.Hit h = Editor.ray(w, e, v, far, false);
        return h != null || air <= 0 ? h : inAir(w, e, air);
    }

    /** Место в пустоте перед глазами — как клик по грани, повёрнутой к нам. */
    static Tool.Hit inAir(World w, double[] e, double air) {
        double l = Math.sqrt(e[3] * e[3] + e[4] * e[4] + e[5] * e[5]);
        double[] p = {e[0] + e[3] / l * air, e[1] + e[4] / l * air, e[2] + e[5] / l * air};
        int x = (int) Math.floor(p[0]), y = (int) Math.floor(p[1]), z = (int) Math.floor(p[2]);
        if (Info.solid(w.get(x, y, z))) return null;
        int a = axis(e[3], e[4], e[5]), side = side(a, e[3 + a] < 0);
        int[] d = Sel.SIDES[side];
        return new Tool.Hit(x - d[0], y - d[1], z - d[2], side, p);
    }

    /** Чем дальше и резче повели, тем чаще лучи: не меньше трёх на блок. */
    private static int steps(World w, double[] p, double[] now, double far, double air) {
        if (p == now) return 0;
        double d = 5;
        for (double[] e : new double[][] {p, now}) {
            Tool.Hit h = hit(w, e, far, air);
            if (h != null) d = Math.max(d, dist(h.p, e));
        }
        double turn = Math.sqrt(Math.pow(p[3] - now[3], 2) + Math.pow(p[4] - now[4], 2) + Math.pow(p[5] - now[5], 2));
        return (int) Math.min(256, Math.ceil((turn * d + dist(p, now)) * 3));
    }

    static int axis(double x, double y, double z) {
        return Math.abs(y) > Math.abs(x) && Math.abs(y) > Math.abs(z) ? 1 : Math.abs(x) > Math.abs(z) ? 0 : 2;
    }

    /** Номер грани: 0 низ, 1 верх, 2 и 3 — по z, 4 и 5 — по x. */
    static int side(int axis, boolean plus) {
        return (axis == 1 ? 0 : axis == 2 ? 2 : 4) + (plus ? 1 : 0);
    }

    private void mark(int[] q, double[] eye) {
        fresh.put(key(q[0], q[1], q[2]), FRESH);
        last = q;
        from = eye;
        line = LINE;
    }

    /** Ряд вслед за полётом: пролетели больше полублока вдоль оси — блок в ту же сторону, если он на виду. */
    private boolean follow(double[] now, Act act) {
        boolean any = false;
        for (int i = 0; i < 8 && last != null; i++) {
            double[] d = {now[0] - from[0], now[1] - from[1], now[2] - from[2]};
            int a = axis(d[0], d[1], d[2]);
            if (Math.abs(d[a]) <= 0.5 || dist(now, from) >= 8) break;
            int side = side(a, d[a] > 0);
            int[] s = Sel.SIDES[side];
            double[] c = {last[0] + 0.5 + s[0], last[1] + 0.5 + s[1], last[2] + 0.5 + s[2]};
            if (!seen(now, d, c)) break;
            Tool.Hit h = new Tool.Hit(last[0], last[1], last[2], side, new double[] {c[0] - s[0] * 0.5, c[1] - s[1] * 0.5, c[2] - s[2] * 0.5});
            double[] was = from.clone();
            int[] q = act.at(h);
            if (q == null) break;
            was[a] += s[a];
            mark(q, was);
            any = true;
        }
        return any;
    }

    /** Середина блока c лежит в плоскости «взгляд — полёт»: увёл взгляд в сторону — ряд не тянется. */
    private static boolean seen(double[] e, double[] d, double[] c) {
        double[] n = {d[1] * e[5] - d[2] * e[4], d[2] * e[3] - d[0] * e[5], d[0] * e[4] - d[1] * e[3]};
        double l = Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]), q = Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]) / l;
        if (q < 0.14) { // летим почти туда, куда смотрим, или пятимся: плоскости нет — блок должен быть у самого луча
            double t = (c[0] - e[0]) * e[3] + (c[1] - e[1]) * e[4] + (c[2] - e[2]) * e[5];
            return t > 0 && Math.abs(e[0] + e[3] * t - c[0]) <= 0.75 && Math.abs(e[1] + e[4] * t - c[1]) <= 0.75 && Math.abs(e[2] + e[5] * t - c[2]) <= 0.75;
        }
        double off = n[0] * (c[0] - e[0]) + n[1] * (c[1] - e[1]) + n[2] * (c[2] - e[2]);
        return Math.abs(off) <= 0.5 * (Math.abs(n[0]) + Math.abs(n[1]) + Math.abs(n[2]));
    }
}
