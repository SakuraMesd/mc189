package ink.hoka.edit;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Операции пореже: ближайшее, сугробы, падение, правка самого выделения. */
final class More {
    /** Пустые клетки занять ближайшим блоком выделения (волной от всех блоков сразу). */
    static Cells nearest(World w, Sel s, int far) {
        Cells r = new Cells();
        ArrayDeque<int[]> q = new ArrayDeque<>();
        s.each((x, y, z) -> {
            int b = w.get(x, y, z);
            if (!Info.solid(b)) return;
            for (int[] d : Sel.SIDES) if (s.has(x + d[0], y + d[1], z + d[2]) && !Info.solid(w.get(x + d[0], y + d[1], z + d[2]))) {
                q.add(new int[] {x, y, z, b, 0});
                return;
            }
        });
        while (!q.isEmpty()) {
            int[] c = q.poll();
            if (c[4] >= far) continue;
            for (int[] d : Sel.SIDES) {
                int x = c[0] + d[0], y = c[1] + d[1], z = c[2] + d[2];
                if (!s.has(x, y, z) || r.get(x, y, z) >= 0 || Info.solid(w.get(x, y, z))) continue;
                r.put(x, y, z, c[3]);
                if (r.size() > Ops.MAX) throw new Ops.TooBig();
                q.add(new int[] {x, y, z, c[3], c[4] + 1});
            }
        }
        return r;
    }

    static final int SNOW = 78 << 4;

    /** Снег слоями: там, где рядом выше — толще; ступеньки становятся гладкими. */
    static Cells snow(World w, Sel s, int base) {
        Cells r = new Cells();
        s.each((x, y, z) -> {
            int b = w.get(x, y, z);
            if (Info.solid(b) && b >> 4 != 78 || Info.liquid(b) || !Info.full(w.get(x, y - 1, z))) return;
            double sum = 0;
            int n = 0;
            for (int i = -2; i <= 2; i++) for (int k = -2; k <= 2; k++) {
                if (i * i + k * k > 5) continue;
                int h = 0;
                if (Info.full(w.get(x + i, y, z + k))) h = 8;
                else if (!Info.full(w.get(x + i, y - 1, z + k))) h = -4;
                sum += h;
                n++;
            }
            int l = (int) Math.round(base + sum / n * 1.6);
            if (l >= 8) Ops.put(r, w, x, y, z, 80 << 4);
            else if (l > 0) Ops.put(r, w, x, y, z, SNOW | l - 1);
            else if (b >> 4 == 78) Ops.put(r, w, x, y, z, 0);
        });
        return r;
    }

    /** Всё, что висит, падает вниз до опоры; loose — только песок, гравий и наковальни. */
    static Cells gravity(World w, Sel s, boolean loose) {
        Cells r = new Cells();
        int[] b = s.box();
        if (b == null) return r;
        for (int z = b[2]; z <= b[5]; z++) for (int x = b[0]; x <= b[3]; x++) {
            int floor = Integer.MIN_VALUE;
            for (int y = b[1]; y <= b[4]; y++) {
                if (!s.has(x, y, z)) continue;
                if (floor == Integer.MIN_VALUE) {
                    floor = y;
                    for (int d = 0; d < 256 && !Info.solid(w.get(x, floor - 1, z)); d++) floor--;
                }
                int v = w.get(x, y, z), id = v >> 4;
                if (Info.air(v) || Info.liquid(v)) continue;
                boolean falls = !loose || id == 12 || id == 13 || id == 145;
                if (!falls) {
                    floor = y + 1;
                    continue;
                }
                if (floor < y) {
                    r.put(x, y, z, 0);
                    r.put(x, floor, z, v);
                }
                floor++;
            }
        }
        return Ops.clean(r, w);
    }

    /** Край выделения без зазубрин. */
    static Sel smooth(Sel s) {
        Sel r = new Sel();
        Sel g = s.grown(1);
        g.each((x, y, z) -> {
            int n = 0;
            for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) for (int k = -1; k <= 1; k++) if (s.has(x + i, y + j, z + k)) n++;
            if (n >= 14) r.add(x, y, z);
        });
        return r;
    }

    /** Волнистый край выделения. */
    static Sel distort(Sel s, double far, double scale, long seed) {
        Sel r = new Sel();
        Sel g = s.grown((int) Math.ceil(far));
        g.each((x, y, z) -> {
            int dx = wave(seed, x, y, z, scale, far), dy = wave(seed + 1, x, y, z, scale, far), dz = wave(seed + 2, x, y, z, scale, far);
            if (s.has(x + dx, y + dy, z + dz)) r.add(x, y, z);
        });
        return r;
    }

    private static int wave(long seed, int x, int y, int z, double scale, double far) {
        return (int) Math.round((Noise.at("smooth", seed, x, y, z, scale, 2) - 0.5) * 2 * far);
    }

    /** Таблица «все блоки × оттенки» — поле цветов: квадрат side × side от одного цвета к другому по x и к темноте по z. */
    static Clip field(List<Integer> blocks, int from, int to, int side) {
        Clip c = new Clip(side, 1, side);
        for (int z = 0; z < side; z++) for (int x = 0; x < side; x++) {
            int rgb = Ops.mix(Ops.mix(from, to, x / (double) Math.max(1, side - 1)), 0x101010, z / (double) side * 0.85);
            c.set(x, 0, z, Ops.nearest(rgb, blocks));
        }
        return c.centered();
    }

    /** Блоки, самые близкие по цвету. */
    static List<Integer> close(int rgb, List<Integer> from, int n) {
        List<Integer> l = new ArrayList<>();
        for (int b : from) if (Info.color(b) >= 0) l.add(b);
        l.sort(java.util.Comparator.comparingDouble(b -> Ops.colors(rgb, Info.color(b))));
        return l.subList(0, Math.min(n, l.size()));
    }

    private More() {}
}
