package ink.hoka.edit;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Набор блоков «где — какой» без предела по месту: кубами 16³. Состояние — номер << 4 | вид, нет блока — −1. Высота — мировая. */
final class Cells {
    static final char NONE = 0xFFFF;

    interface Each {
        void at(int x, int y, int z, int b);
    }

    final Map<Long, char[]> cubes = new HashMap<>();
    /** какие кубы сменились с прошлого взгляда (предпросмотр перерисует только их) */
    final Set<Long> dirty = new HashSet<>();
    private int count;

    static long key(int cx, int cy, int cz) {
        return (long) (cx & 0x3FFFFF) << 42 | (long) (cz & 0x3FFFFF) << 20 | cy & 0xFFFFF;
    }

    static int kx(long k) {
        return (int) (k >> 42);
    }

    static int kz(long k) {
        return (int) (k << 22 >> 42);
    }

    static int ky(long k) {
        return (int) (k << 44 >> 44);
    }

    static int at(int x, int y, int z) {
        return (y & 15) << 8 | (z & 15) << 4 | x & 15;
    }

    int size() {
        return count;
    }

    boolean isEmpty() {
        return count == 0;
    }

    int get(int x, int y, int z) {
        char[] c = cubes.get(key(x >> 4, y >> 4, z >> 4));
        if (c == null) return -1;
        char v = c[at(x, y, z)];
        return v == NONE ? -1 : v;
    }

    /** b = −1 — убрать. */
    void put(int x, int y, int z, int b) {
        long k = key(x >> 4, y >> 4, z >> 4);
        char[] c = cubes.get(k);
        if (c == null) {
            if (b < 0) return;
            c = new char[4096];
            java.util.Arrays.fill(c, NONE);
            cubes.put(k, c);
        }
        int i = at(x, y, z);
        char v = b < 0 ? NONE : (char) b;
        if (c[i] == v) return;
        if (c[i] == NONE) count++;
        else if (v == NONE) count--;
        c[i] = v;
        dirty.add(k);
    }

    void each(Each e) {
        for (Map.Entry<Long, char[]> q : new java.util.ArrayList<>(cubes.entrySet())) {
            int x = kx(q.getKey()) << 4, y = ky(q.getKey()) << 4, z = kz(q.getKey()) << 4;
            char[] c = q.getValue();
            for (int i = 0; i < 4096; i++) if (c[i] != NONE) e.at(x + (i & 15), y + (i >> 8), z + (i >> 4 & 15), c[i]);
        }
    }

    void addAll(Cells o) {
        o.each(this::put);
    }

    Cells copy() {
        Cells r = new Cells();
        r.addAll(this);
        return r;
    }

    void clear() {
        dirty.addAll(cubes.keySet());
        cubes.clear();
        count = 0;
    }

    /** {x0, y0, z0, x1, y1, z1} включительно; null — пусто. */
    int[] box() {
        if (count == 0) return null;
        int[] b = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        each((x, y, z, s) -> grow(b, x, y, z));
        return b;
    }

    static void grow(int[] b, int x, int y, int z) {
        b[0] = Math.min(b[0], x);
        b[1] = Math.min(b[1], y);
        b[2] = Math.min(b[2], z);
        b[3] = Math.max(b[3], x);
        b[4] = Math.max(b[4], y);
        b[5] = Math.max(b[5], z);
    }

    /** Мир, поверх которого лежат эти блоки. */
    World over(World w) {
        return (x, y, z) -> {
            int v = get(x, y, z);
            return v >= 0 ? v : w.get(x, y, z);
        };
    }
}
