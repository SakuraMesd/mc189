package ink.hoka.edit;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Операции над выделением: мир и область → что изменить. Ничего не пишут сами. */
final class Ops {
    static final int MAX = 4_000_000;

    static final class TooBig extends RuntimeException {
        TooBig() {
            super("больше " + MAX / 1_000_000 + " млн блоков за раз");
        }
    }

    /** Писать в r, считая предел. */
    static void put(Cells r, World w, int x, int y, int z, int b) {
        if (w.get(x, y, z) == b) {
            if (r.get(x, y, z) >= 0) r.put(x, y, z, -1);
            return;
        }
        r.put(x, y, z, b);
        if (r.size() > MAX) throw new TooBig();
    }

    static Cells fill(World w, Sel s, Palette p, long seed) {
        Cells r = new Cells();
        s.each((x, y, z) -> put(r, w, x, y, z, p.at(seed, x, y, z)));
        return r;
    }

    /** Заменить from (пусто — всё, кроме воздуха) на p; keep — сохранить вид (поворот ступенек, дверей), если вид нового 0. */
    static Cells replace(World w, Sel s, Palette from, Palette p, boolean keep, long seed) {
        Cells r = new Cells();
        s.each((x, y, z) -> {
            int b = w.get(x, y, z);
            if (from.isEmpty() ? Info.air(b) : !match(from, b)) return;
            int n = p.at(seed, x, y, z);
            if (keep && (n & 15) == 0 && n >> 4 != 0) n |= b & 15;
            put(r, w, x, y, z, n);
        });
        return r;
    }

    static boolean match(Palette p, int b) {
        for (Palette.One q : p.list) if (q.state == b || (q.state & 15) == 0 && q.state >> 4 == b >> 4) return true;
        return false;
    }

    /** Замена по таблице: какой блок — на какой. */
    static Cells swap(World w, Sel s, Map<Integer, Integer> map) {
        Cells r = new Cells();
        s.each((x, y, z) -> {
            Integer n = map.get(w.get(x, y, z));
            if (n != null) put(r, w, x, y, z, n);
        });
        return r;
    }

    static Cells erase(World w, Sel s) {
        return fill(w, s, Palette.of(0), 0);
    }

    /** Оболочка выделения толщиной n; walls — только стены, без пола и потолка. */
    static Cells shell(World w, Sel s, Palette p, int n, boolean walls, long seed) {
        Cells r = new Cells();
        Sel in = s;
        for (int i = 0; i < n; i++) {
            Sel c = in;
            in = c.filter((x, y, z) -> {
                for (int k = walls ? 2 : 0; k < 6; k++) if (!c.has(x + Sel.SIDES[k][0], y + Sel.SIDES[k][1], z + Sel.SIDES[k][2])) return false;
                return true;
            });
        }
        Sel inner = in;
        s.each((x, y, z) -> {
            if (!inner.has(x, y, z)) put(r, w, x, y, z, p.at(seed, x, y, z));
        });
        return r;
    }

    /** Выдолбить: убрать твёрдое, у которого до воздуха дальше n. */
    static Cells hollow(World w, Sel s, int n) {
        Sel solid = s.filter((x, y, z) -> !Info.air(w.get(x, y, z)));
        Cells r = new Cells();
        solid.grown(-n).each((x, y, z) -> put(r, w, x, y, z, 0));
        return r;
    }

    /** Пустота в выделении, до которой не добраться снаружи. */
    static Cells caves(World w, Sel s, Palette p, long seed) {
        int[] b = s.box();
        Sel out = new Sel();
        ArrayDeque<int[]> q = new ArrayDeque<>();
        s.each((x, y, z) -> {
            if (Info.solid(w.get(x, y, z)) || out.has(x, y, z)) return;
            for (int[] d : Sel.SIDES) if (!s.has(x + d[0], y + d[1], z + d[2]) && !Info.solid(w.get(x + d[0], y + d[1], z + d[2]))) {
                out.add(x, y, z);
                q.add(new int[] {x, y, z});
                return;
            }
        });
        while (!q.isEmpty()) {
            int[] c = q.poll();
            for (int[] d : Sel.SIDES) {
                int x = c[0] + d[0], y = c[1] + d[1], z = c[2] + d[2];
                if (!s.has(x, y, z) || out.has(x, y, z) || Info.solid(w.get(x, y, z))) continue;
                out.add(x, y, z);
                q.add(new int[] {x, y, z});
            }
        }
        Cells r = new Cells();
        s.each((x, y, z) -> {
            if (!out.has(x, y, z) && !Info.solid(w.get(x, y, z))) put(r, w, x, y, z, p.at(seed, x, y, z));
        });
        return r;
    }

    /** Ямки и щели: пустая клетка, у которой твёрдых соседей не меньше min из 6. */
    static Cells gaps(World w, Sel s, int min) {
        Cells r = new Cells();
        for (int pass = 0; pass < 4; pass++) {
            World v = r.copy().over(w);
            int was = r.size();
            s.each((x, y, z) -> {
                if (Info.solid(v.get(x, y, z))) return;
                int n = 0;
                for (int[] d : Sel.SIDES) if (Info.solid(v.get(x + d[0], y + d[1], z + d[2]))) n++;
                if (n >= min) put(r, w, x, y, z, common(v, x, y, z, 1, 1 << 4));
            });
            if (r.size() == was) break;
        }
        return r;
    }

    /** Самый частый твёрдый блок вокруг. */
    static int common(World w, int x, int y, int z, int rad, int def) {
        int best = def, most = 0;
        int[] seen = new int[64], n = new int[64];
        int k = 0;
        for (int i = -rad; i <= rad; i++) for (int j = -rad; j <= rad; j++) for (int l = -rad; l <= rad; l++) {
            int b = w.get(x + i, y + j, z + l);
            if (!Info.ground(b)) continue;
            int t = 0;
            while (t < k && seen[t] != b) t++;
            if (t == k) {
                if (k == 64) continue;
                seen[k++] = b;
            }
            if (++n[t] > most) {
                most = n[t];
                best = b;
            }
        }
        return best;
    }

    static Cells drain(World w, Sel s) {
        Cells r = new Cells();
        s.each((x, y, z) -> {
            if (Info.liquid(w.get(x, y, z))) put(r, w, x, y, z, 0);
        });
        return r;
    }

    /** Покрыть сверху (top) или снизу: первый пустой над твёрдым; height — слоёв. */
    static Cells cover(World w, Sel s, Palette p, boolean top, int height, boolean into, long seed) {
        Cells r = new Cells();
        int d = top ? 1 : -1;
        s.each((x, y, z) -> {
            if (!Info.solid(w.get(x, y, z)) || Info.solid(w.get(x, y + d, z))) return;
            for (int i = 0; i < height; i++) {
                int q = into ? y - d * i : y + d * (i + 1);
                if (into ? !Info.solid(w.get(x, q, z)) : Info.solid(w.get(x, q, z))) break;
                put(r, w, x, q, z, p.at(seed, x, q, z));
            }
        });
        return r;
    }

    /** Земля как в природе: сверху трава, под ней depth земли, глубже камень. */
    static Cells natural(World w, Sel s, int top, int under, int deep, int depth) {
        Cells r = new Cells();
        s.each((x, y, z) -> {
            if (!Info.ground(w.get(x, y, z))) return;
            int d = 0;
            while (d <= depth && Info.solid(w.get(x, y + d + 1, z))) d++;
            put(r, w, x, y, z, d == 0 ? top : d <= depth ? under : deep);
        });
        return r;
    }

    /** Шум: заполнить там, где шум выше порога. */
    static Cells noise(World w, Sel s, Palette p, String kind, double scale, int oct, double from, boolean onlySolid, long seed) {
        Cells r = new Cells();
        s.each((x, y, z) -> {
            if (onlySolid && !Info.solid(w.get(x, y, z))) return;
            if (Noise.at(kind, seed, x, y, z, scale, oct) >= from) put(r, w, x, y, z, p.at(seed + 5, x, y, z));
        });
        return r;
    }

    /** Сдвинутые копии: n раз на (dx, dy, dz); move — исходное место очистить. */
    static Cells stack(World w, Sel s, int dx, int dy, int dz, int n, boolean air, boolean move) {
        Cells r = new Cells();
        if (move) s.each((x, y, z) -> put(r, w, x, y, z, 0));
        for (int i = 1; i <= n; i++) {
            int k = i;
            s.each((x, y, z) -> {
                int b = w.get(x, y, z);
                if (!air && Info.air(b)) return;
                r.put(x + dx * k, y + dy * k, z + dz * k, b);
                if (r.size() > MAX) throw new TooBig();
            });
        }
        return clean(r, w);
    }

    /** Повторить выделенное: n — сколько копий по каждой оси (решёткой); smear — след от выделенного до сдвига n. */
    static Cells array(World w, Sel s, int[] n, boolean smear) {
        int[] b = s.box();
        java.util.List<int[]> at = new ArrayList<>();
        int ax = Math.abs(n[0]), ay = Math.abs(n[1]), az = Math.abs(n[2]);
        if (smear) {
            int m = Math.max(ax, Math.max(ay, az));
            for (int i = 1; i <= m; i++) at.add(new int[] {Math.round((float) n[0] * i / m), Math.round((float) n[1] * i / m), Math.round((float) n[2] * i / m)});
        } else {
            if ((ax + 1L) * (ay + 1L) * (az + 1L) > MAX) throw new TooBig();
            for (int x = 0; x <= ax; x++) for (int y = 0; y <= ay; y++) for (int z = 0; z <= az; z++) if (x + y + z > 0)
                at.add(new int[] {x * Integer.signum(n[0]) * (b[3] - b[0] + 1), y * Integer.signum(n[1]) * (b[4] - b[1] + 1), z * Integer.signum(n[2]) * (b[5] - b[2] + 1)});
        }
        Cells r = new Cells();
        long[] work = {0};
        s.each((x, y, z) -> {
            int v = w.get(x, y, z);
            if (Info.air(v)) return;
            if ((work[0] += at.size()) > 4L * MAX) throw new TooBig();
            for (int[] d : at) r.put(x + d[0], y + d[1], z + d[2], v);
            if (r.size() > MAX) throw new TooBig();
        });
        return clean(r, w);
    }

    /** Убрать из правки то, что и так стоит. */
    static Cells clean(Cells r, World w) {
        Cells q = new Cells();
        r.each((x, y, z, b) -> {
            if (w.get(x, y, z) != b) q.put(x, y, z, b);
        });
        return q;
    }

    /** Сколько каких блоков; воздух не в счёт. Самые частые — первыми. */
    static List<int[]> count(World w, Sel s) {
        Map<Integer, Integer> m = new HashMap<>();
        s.each((x, y, z) -> {
            int b = w.get(x, y, z);
            if (!Info.air(b)) m.merge(b, 1, Integer::sum);
        });
        List<int[]> r = new ArrayList<>();
        for (Map.Entry<Integer, Integer> e : m.entrySet()) r.add(new int[] {e.getKey(), e.getValue()});
        r.sort((a, b) -> b[1] - a[1]);
        return r;
    }

    /** Связанные блоки от точки: «волшебная палочка». mode: state — точно такой, block — тот же номер, solid — любой твёрдый, any — всё, кроме воздуха. */
    static Sel magic(World w, int x, int y, int z, String mode, int max, boolean corners, int range) {
        int start = w.get(x, y, z);
        Sel r = new Sel();
        if (Info.air(start)) return r;
        ArrayDeque<int[]> q = new ArrayDeque<>();
        r.add(x, y, z);
        q.add(new int[] {x, y, z});
        while (!q.isEmpty() && r.count < max) {
            int[] c = q.poll();
            for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) for (int k = -1; k <= 1; k++) {
                int d = Math.abs(i) + Math.abs(j) + Math.abs(k);
                if (d == 0 || d > 1 && !corners || r.count >= max) continue;
                int ax = c[0] + i, ay = c[1] + j, az = c[2] + k;
                if (r.has(ax, ay, az) || Math.abs(ax - x) > range || Math.abs(ay - y) > range || Math.abs(az - z) > range) continue;
                int b = w.get(ax, ay, az);
                if (!same(start, b, mode)) continue;
                r.add(ax, ay, az);
                q.add(new int[] {ax, ay, az});
            }
        }
        return r;
    }

    static boolean same(int a, int b, String mode) {
        switch (mode) {
            case "state": return a == b;
            case "block": return a >> 4 == b >> 4;
            case "solid": return Info.solid(b);
            default: return !Info.air(b);
        }
    }

    /** Пустота, связанная с точкой; не выше y, если down. */
    static Sel flood(World w, int x, int y, int z, boolean down, int max, int range) {
        Sel r = new Sel();
        ArrayDeque<int[]> q = new ArrayDeque<>();
        if (Info.solid(w.get(x, y, z))) return r;
        r.add(x, y, z);
        q.add(new int[] {x, y, z});
        while (!q.isEmpty()) {
            int[] c = q.poll();
            for (int[] d : Sel.SIDES) {
                int ax = c[0] + d[0], ay = c[1] + d[1], az = c[2] + d[2];
                if (down && ay > y || r.has(ax, ay, az) || Math.abs(ax - x) > range || Math.abs(ay - y) > range || Math.abs(az - z) > range || Info.solid(w.get(ax, ay, az))) continue;
                if (r.count >= max) return r;
                r.add(ax, ay, az);
                q.add(new int[] {ax, ay, az});
            }
        }
        return r;
    }

    /** Открытая плоская грань, связанная с блоком: side — куда смотрит. */
    static Sel face(World w, int x, int y, int z, int side, String mode, int max, int range) {
        int[] d = Sel.SIDES[side];
        int start = w.get(x, y, z);
        Sel r = new Sel();
        if (!Info.solid(start)) return r;
        ArrayDeque<int[]> q = new ArrayDeque<>();
        r.add(x, y, z);
        q.add(new int[] {x, y, z});
        while (!q.isEmpty() && r.count < max) {
            int[] c = q.poll();
            for (int k = 0; k < 6; k++) {
                if (k >> 1 == side >> 1) continue;
                int[] e = Sel.SIDES[k];
                int ax = c[0] + e[0], ay = c[1] + e[1], az = c[2] + e[2];
                if (r.has(ax, ay, az) || Math.abs(ax - x) > range || Math.abs(ay - y) > range || Math.abs(az - z) > range) continue;
                if (!same(start, w.get(ax, ay, az), mode) || Info.solid(w.get(ax + d[0], ay + d[1], az + d[2]))) continue;
                r.add(ax, ay, az);
                q.add(new int[] {ax, ay, az});
            }
        }
        return r;
    }

    /** Самый близкий по цвету блок из списка; −1 — нет. */
    static int nearest(int rgb, List<Integer> from) {
        int best = -1;
        double far = 1e18;
        for (int b : from) {
            int c = Info.color(b);
            if (c < 0) continue;
            double d = colors(rgb, c);
            if (d < far) {
                far = d;
                best = b;
            }
        }
        return best;
    }

    /** Разница цветов, как её видит глаз (приближённо). */
    static double colors(int a, int b) {
        double ra = a >> 16 & 255, ga = a >> 8 & 255, ba = a & 255, rb = b >> 16 & 255, gb = b >> 8 & 255, bb = b & 255, m = (ra + rb) / 2, r = ra - rb, g = ga - gb, q = ba - bb;
        return (2 + m / 256) * r * r + 4 * g * g + (2 + (255 - m) / 256) * q * q;
    }

    static int mix(int a, int b, double k) {
        int r = 0;
        for (int s = 0; s <= 16; s += 8) r |= (int) Math.round((a >> s & 255) + ((b >> s & 255) - (a >> s & 255)) * k) << s;
        return r;
    }

    /** Ряд блоков от цвета к цвету: по одному на шаг, повторы убраны. */
    static Palette gradient(int from, int to, int steps, List<Integer> blocks) {
        Palette p = new Palette();
        Set<Integer> was = new HashSet<>();
        for (int i = 0; i < steps; i++) {
            int b = nearest(mix(from, to, steps < 2 ? 0 : i / (steps - 1.0)), blocks);
            if (b >= 0 && was.add(b)) p.list.add(new Palette.One(b, 1));
        }
        return p;
    }

    /**
     * Тени: каждый открытый блок — на такой же по цвету, но темнее в углах и в тени от солнца. sun — {x, y, z} к солнцу; ao и shade — сила 0…1.
     */
    static Cells shade(World w, Sel s, List<Integer> blocks, double[] sun, double ao, double shade, double dither, long seed) {
        Cells r = new Cells();
        Map<Integer, Integer> cache = new HashMap<>();
        s.each((x, y, z) -> {
            int b = w.get(x, y, z);
            if (!Info.full(b) || !Mask.open(w, x, y, z)) return;
            int c = Info.color(b);
            if (c < 0) return;
            int open = 0, all = 0;
            for (int i = -2; i <= 2; i++) for (int j = -2; j <= 2; j++) for (int k = -2; k <= 2; k++) {
                if (i * i + j * j + k * k > 5) continue;
                all++;
                if (!Info.solid(w.get(x + i, y + j, z + k))) open++;
            }
            double dark = ao * Math.max(0, 0.5 - open / (double) all) * 2;
            if (shade > 0) {
                double px = x + 0.5, py = y + 0.5, pz = z + 0.5;
                boolean lit = true;
                for (int i = 2; i < 64 && lit; i++) lit = !Info.solid(w.get((int) Math.floor(px + sun[0] * i), (int) Math.floor(py + sun[1] * i), (int) Math.floor(pz + sun[2] * i)));
                if (!lit) dark += shade * 0.5;
            }
            dark = Math.max(0, Math.min(0.85, dark + (Noise.rnd(seed, x, y, z) - 0.5) * dither * 0.3));
            int q = mix(c, 0, Math.round(dark * 12) / 12.0);
            int n = cache.computeIfAbsent(q, k -> nearest(k, blocks));
            if (n >= 0) put(r, w, x, y, z, n);
        });
        return r;
    }

    private Ops() {}
}
