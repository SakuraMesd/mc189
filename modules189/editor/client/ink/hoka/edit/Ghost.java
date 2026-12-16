package ink.hoka.edit;

import org.lwjgl.opengl.GL11;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Рисунок ещё не поставленных блоков: по кубу 16³ на список OpenGL; сменился куб — перерисовать только его, не дольше нескольких мс за кадр. */
final class Ghost {
    private final Game game;
    private Cells cells;
    private final Map<Long, int[]> lists = new HashMap<>();
    private final ArrayDeque<Long> queue = new ArrayDeque<>();
    private final Set<Long> queued = new HashSet<>();

    Ghost(Game g) {
        game = g;
    }

    /** Показывать это (null — ничего). Тот же набор с прошлого кадра — обновить только сменившиеся кубы. */
    void show(Cells c) {
        if (c != cells) {
            Set<Long> gone = new HashSet<>(lists.keySet());
            cells = c;
            queue.clear();
            queued.clear();
            if (c != null) {
                gone.removeAll(c.cubes.keySet());
                add(c.cubes.keySet());
                c.dirty.clear();
            }
            drop(gone);
        } else if (c != null && !c.dirty.isEmpty()) {
            add(c.dirty);
            c.dirty.clear();
        }
    }

    private void add(Collection<Long> l) {
        for (long k : l) if (queued.add(k)) queue.add(k);
    }

    private void drop(Collection<Long> l) {
        for (long k : new ArrayList<>(l)) {
            int[] q = lists.remove(k);
            if (q != null) for (int i : q) if (i != 0) GL11.glDeleteLists(i, 1);
        }
    }

    void free() {
        cells = null;
        queue.clear();
        queued.clear();
        drop(lists.keySet());
    }

    /** Собрать, сколько успеется за ms. Список собирается вне текущей матрицы — состояние OpenGL вызывающий уже сохранил. */
    void build(World w, double ms) {
        if (cells == null) return;
        long end = System.nanoTime() + (long) (ms * 1e6);
        World over = cells.over(w);
        while (!queue.isEmpty() && System.nanoTime() < end) {
            long k = queue.poll();
            queued.remove(k);
            char[] c = cells.cubes.get(k);
            int[] old = lists.computeIfAbsent(k, q -> new int[2]);
            int x = Cells.kx(k) << 4, y = Cells.ky(k) << 4, z = Cells.kz(k) << 4, n = 0, gone = 0;
            int[] l = new int[4096 * 4];
            if (c != null) for (int i = 0; i < 4096; i++) {
                if (c[i] == Cells.NONE) continue;
                int a = x + (i & 15), b = y + (i >> 8), d = z + (i >> 4 & 15);
                if (Info.air(c[i])) {
                    gone++;
                    continue;
                }
                // внутренние блоки не видно
                if (Info.full(over.get(a + 1, b, d)) && Info.full(over.get(a - 1, b, d)) && Info.full(over.get(a, b + 1, d)) && Info.full(over.get(a, b - 1, d)) && Info.full(over.get(a, b, d + 1)) && Info.full(over.get(a, b, d - 1))) continue;
                l[n++] = a;
                l[n++] = b;
                l[n++] = d;
                l[n++] = c[i];
            }
            if (n > 0) old[0] = game.mesh(old[0], l, n, over, x, y, z);
            else if (old[0] != 0) {
                GL11.glDeleteLists(old[0], 1);
                old[0] = 0;
            }
            if (gone > 0) old[1] = holes(old[1], c);
            else if (old[1] != 0) {
                GL11.glDeleteLists(old[1], 1);
                old[1] = 0;
            }
        }
    }

    /** Что исчезнет: красные грани снаружи. */
    private static int holes(int list, char[] c) {
        if (list == 0) list = GL11.glGenLists(1);
        GL11.glNewList(list, GL11.GL_COMPILE);
        GL11.glBegin(GL11.GL_QUADS);
        for (int i = 0; i < 4096; i++) {
            if (!air(c, i)) continue;
            int x = i & 15, y = i >> 8, z = i >> 4 & 15;
            for (int s = 0; s < 6; s++) {
                int[] d = Sel.SIDES[s];
                int a = x + d[0], b = y + d[1], e = z + d[2];
                if ((a | b | e) >= 0 && a < 16 && b < 16 && e < 16 && air(c, b << 8 | e << 4 | a)) continue;
                face(x, y, z, s, 0.004);
            }
        }
        GL11.glEnd();
        GL11.glEndList();
        return list;
    }

    private static boolean air(char[] c, int i) {
        return c[i] != Cells.NONE && c[i] >> 4 == 0;
    }

    /** Грань клетки, чуть наружу на e; порядок точек не важен — обратные стороны не отсекаем. */
    static void face(double x, double y, double z, int side, double e) {
        double x0 = x - e, y0 = y - e, z0 = z - e, x1 = x + 1 + e, y1 = y + 1 + e, z1 = z + 1 + e;
        double[][] q = switch (side) {
            case 0 -> new double[][] {{x0, y0, z0}, {x1, y0, z0}, {x1, y0, z1}, {x0, y0, z1}};
            case 1 -> new double[][] {{x0, y1, z0}, {x1, y1, z0}, {x1, y1, z1}, {x0, y1, z1}};
            case 2 -> new double[][] {{x0, y0, z0}, {x1, y0, z0}, {x1, y1, z0}, {x0, y1, z0}};
            case 3 -> new double[][] {{x0, y0, z1}, {x1, y0, z1}, {x1, y1, z1}, {x0, y1, z1}};
            case 4 -> new double[][] {{x0, y0, z0}, {x0, y0, z1}, {x0, y1, z1}, {x0, y1, z0}};
            default -> new double[][] {{x1, y0, z0}, {x1, y0, z1}, {x1, y1, z1}, {x1, y1, z0}};
        };
        for (double[] p : q) GL11.glVertex3d(p[0], p[1], p[2]);
    }

    boolean isEmpty() {
        return lists.isEmpty();
    }

    /** part 0 — блоки, 1 — что исчезнет. cam — камера в координатах набора. */
    void draw(int part, double[] cam) {
        for (Map.Entry<Long, int[]> e : lists.entrySet()) {
            int l = e.getValue()[part];
            if (l == 0) continue;
            long k = e.getKey();
            GL11.glPushMatrix();
            GL11.glTranslated((Cells.kx(k) << 4) - cam[0], (Cells.ky(k) << 4) - cam[1], (Cells.kz(k) << 4) - cam[2]);
            GL11.glCallList(l);
            GL11.glPopMatrix();
        }
    }

    /** Выделение: грани снаружи; собирается заново, когда сменилось. */
    static final class Skin {
        private int list, version = -1;
        private Sel of;
        private int[] org;
        /** слишком много граней — только рамка */
        boolean big;

        void show(Sel s) {
            if (s == of && s != null && s.version == version) return;
            of = s;
            version = s == null ? -1 : s.version;
            big = false;
            if (list != 0) GL11.glDeleteLists(list, 1);
            list = 0;
            if (s == null || s.isEmpty() || s.solid != null) return;
            List<int[]> l = s.shell();
            if (l.size() > 150_000) {
                big = true;
                return;
            }
            org = l.get(0);
            list = GL11.glGenLists(1);
            GL11.glNewList(list, GL11.GL_COMPILE);
            GL11.glBegin(GL11.GL_QUADS);
            for (int[] c : l) for (int i = 0; i < 6; i++) {
                int[] d = Sel.SIDES[i];
                if (!s.has(c[0] + d[0], c[1] + d[1], c[2] + d[2])) face(c[0] - org[0], c[1] - org[1], c[2] - org[2], i, 0.006);
            }
            GL11.glEnd();
            GL11.glEndList();
        }

        void draw(double[] cam) {
            if (list == 0) return;
            GL11.glPushMatrix();
            GL11.glTranslated(org[0] - cam[0], org[1] - cam[1], org[2] - cam[2]);
            GL11.glCallList(list);
            GL11.glPopMatrix();
        }
    }
}
