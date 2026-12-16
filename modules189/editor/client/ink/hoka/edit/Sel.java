package ink.hoka.edit;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Выделение любой формы: биты кубами 16³. */
final class Sel {
    static final int MAX = 64_000_000;

    interface Each {
        void at(int x, int y, int z);
    }

    interface Test {
        boolean ok(int x, int y, int z);
    }

    final Map<Long, long[]> cubes = new HashMap<>();
    int count;
    /** растёт при каждой правке: рисунок границы пора пересобрать */
    int version;
    /** выделение — ровно ящик {x0, y0, z0, x1, y1, z1}: рисовать рамкой, а не по блокам */
    int[] solid;

    static Sel box(int[] b) {
        Sel s = new Sel();
        s.addBox(b[0], b[1], b[2], b[3], b[4], b[5]);
        return s;
    }

    boolean isEmpty() {
        return count == 0;
    }

    boolean has(int x, int y, int z) {
        long[] c = cubes.get(Cells.key(x >> 4, y >> 4, z >> 4));
        if (c == null) return false;
        int i = Cells.at(x, y, z);
        return (c[i >> 6] >>> i & 1) != 0;
    }

    void set(int x, int y, int z, boolean on) {
        long k = Cells.key(x >> 4, y >> 4, z >> 4);
        long[] c = cubes.get(k);
        if (c == null) {
            if (!on) return;
            cubes.put(k, c = new long[64]);
        }
        int i = Cells.at(x, y, z);
        long bit = 1L << i;
        if ((c[i >> 6] & bit) != 0 == on) return;
        c[i >> 6] ^= bit;
        count += on ? 1 : -1;
        version++;
        solid = null;
    }

    void add(int x, int y, int z) {
        set(x, y, z, true);
    }

    static long volume(int[] b) {
        return (b[3] - b[0] + 1L) * (b[4] - b[1] + 1L) * (b[5] - b[2] + 1L);
    }

    void addBox(int x0, int y0, int z0, int x1, int y1, int z1) {
        if (volume(new int[] {x0, y0, z0, x1, y1, z1}) > MAX) throw new IllegalArgumentException("слишком большая область");
        boolean first = count == 0;
        for (int cx = x0 >> 4; cx <= x1 >> 4; cx++) for (int cz = z0 >> 4; cz <= z1 >> 4; cz++) for (int cy = y0 >> 4; cy <= y1 >> 4; cy++) {
            long[] c = cubes.computeIfAbsent(Cells.key(cx, cy, cz), k -> new long[64]);
            int ax = Math.max(x0, cx << 4) & 15, bx = Math.min(x1, (cx << 4) + 15) & 15;
            long row = (0xFFFFL >>> (15 - bx + ax)) << ax;
            for (int y = Math.max(y0, cy << 4); y <= Math.min(y1, (cy << 4) + 15); y++) for (int z = Math.max(z0, cz << 4); z <= Math.min(z1, (cz << 4) + 15); z++) {
                int i = Cells.at(0, y, z);
                long m = row << (i & 63), was = c[i >> 6];
                c[i >> 6] = was | m;
                count += Long.bitCount(m & ~was);
            }
        }
        version++;
        solid = first ? new int[] {x0, y0, z0, x1, y1, z1} : null;
    }

    void each(Each e) {
        for (Map.Entry<Long, long[]> q : new ArrayList<>(cubes.entrySet())) {
            int x = Cells.kx(q.getKey()) << 4, y = Cells.ky(q.getKey()) << 4, z = Cells.kz(q.getKey()) << 4;
            long[] c = q.getValue();
            for (int w = 0; w < 64; w++) for (long v = c[w]; v != 0; v &= v - 1) {
                int i = w << 6 | Long.numberOfTrailingZeros(v);
                e.at(x + (i & 15), y + (i >> 8), z + (i >> 4 & 15));
            }
        }
    }

    Sel copy() {
        Sel r = new Sel();
        for (Map.Entry<Long, long[]> e : cubes.entrySet()) r.cubes.put(e.getKey(), e.getValue().clone());
        r.count = count;
        r.solid = solid;
        return r;
    }

    /** Оставить только те, что проходят. */
    Sel filter(Test t) {
        Sel r = new Sel();
        each((x, y, z) -> {
            if (t.ok(x, y, z)) r.add(x, y, z);
        });
        return r;
    }

    private static void mix(Sel a, Sel b, int op) {
        for (Map.Entry<Long, long[]> e : b.cubes.entrySet()) {
            long[] c = a.cubes.get(e.getKey()), d = e.getValue();
            if (c == null) {
                if (op != 0) continue;
                a.cubes.put(e.getKey(), c = new long[64]);
            }
            for (int i = 0; i < 64; i++) c[i] = op == 0 ? c[i] | d[i] : c[i] & ~d[i];
        }
        a.recount();
    }

    private void recount() {
        count = 0;
        cubes.values().removeIf(c -> {
            int n = 0;
            for (long v : c) n += Long.bitCount(v);
            count += n;
            return n == 0;
        });
        version++;
        solid = null;
    }

    /** replace | add | subtract | intersect */
    Sel with(String mode, Sel o) {
        if (mode.equals("add") && isEmpty() || mode.equals("replace")) return o;
        Sel r = copy();
        if (mode.equals("intersect")) {
            r.cubes.entrySet().removeIf(e -> {
                long[] d = o.cubes.get(e.getKey());
                if (d == null) return true;
                for (int i = 0; i < 64; i++) e.getValue()[i] &= d[i];
                return false;
            });
            r.recount();
        } else mix(r, o, mode.equals("add") ? 0 : 1);
        return r;
    }

    int[] box() {
        if (count == 0) return null;
        if (solid != null) return solid.clone();
        int[] b = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        each((x, y, z) -> Cells.grow(b, x, y, z));
        return b;
    }

    Sel shifted(int dx, int dy, int dz) {
        if (solid != null) return box(new int[] {solid[0] + dx, solid[1] + dy, solid[2] + dz, solid[3] + dx, solid[4] + dy, solid[5] + dz});
        Sel r = new Sel();
        each((x, y, z) -> r.add(x + dx, y + dy, z + dz));
        return r;
    }

    static final int[][] SIDES = {{0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}};

    /** На n блоков шире во все стороны (n < 0 — уже). */
    Sel grown(int n) {
        Sel r = copy();
        for (int i = 0; i < Math.abs(n); i++) {
            Sel c = r, q = r.copy();
            c.each((x, y, z) -> {
                for (int[] d : SIDES) {
                    boolean has = c.has(x + d[0], y + d[1], z + d[2]);
                    if (n > 0 && !has) q.add(x + d[0], y + d[1], z + d[2]);
                    else if (n < 0 && !has) {
                        q.set(x, y, z, false);
                        break;
                    }
                }
            });
            r = q;
        }
        return r;
    }

    /** Блоки с открытой гранью. */
    List<int[]> shell() {
        List<int[]> r = new ArrayList<>();
        each((x, y, z) -> {
            for (int[] d : SIDES) if (!has(x + d[0], y + d[1], z + d[2])) {
                r.add(new int[] {x, y, z});
                return;
            }
        });
        return r;
    }
}
