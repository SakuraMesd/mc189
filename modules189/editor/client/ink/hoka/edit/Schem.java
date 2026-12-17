package ink.hoka.edit;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Постройки других программ и версий → наши блоки (docs/EDITOR.md §8): .schem (WorldEdit, FAWE: версии 1–3), .litematic (Litematica), .nbt (блок
 * структуры), .bp (чертёж Axiom), .schematic (1.8–1.12). Какой блок во что — {@link Modern}.
 */
final class Schem {
    private static final int AXIOM = 0x0AE5BB36;
    static final String[] KINDS = {".mcs", ".schem", ".litematic", ".schematic", ".nbt", ".bp"};

    static boolean fits(String file) {
        String f = file.toLowerCase(java.util.Locale.ROOT);
        for (String k : KINDS) if (f.endsWith(k)) return true;
        return false;
    }

    static boolean axiom(byte[] f) {
        return f.length > 12 && java.nio.ByteBuffer.wrap(f).getInt() == AXIOM;
    }

    static Clip read(byte[] f, Modern.Notes n) throws IOException {
        if (axiom(f)) return axiom(new DataInputStream(new ByteArrayInputStream(f)), n);
        Map<String, Object> m = Nbt.read(f);
        if (m.get("Schematic") instanceof Map) m = Nbt.map(m.get("Schematic")); // .schem третьей версии
        if (m.get("Blocks") instanceof byte[]) return old(m, n);
        if (m.get("Regions") instanceof Map) return litematic(m, n);
        if (m.get("Width") instanceof Number) return sponge(m, n);
        if (m.get("size") instanceof List && m.get("blocks") instanceof List) return structure(m, n);
        throw new IOException("не знаю такой постройки");
    }

    private static Clip clip(long w, long h, long l) throws IOException {
        if (w <= 0 || h <= 0 || l <= 0) throw new IOException("постройка пустая");
        if (w > 65535 || h > 65535 || l > 65535 || w * h * l > 40_000_000) throw new IOException("слишком большая: " + w + "×" + h + "×" + l);
        return new Clip((int) w, (int) h, (int) l);
    }

    // ---------- .schem ----------

    private static Clip sponge(Map<String, Object> m, Modern.Notes n) throws IOException {
        Clip c = clip(Nbt.num(m.get("Width"), 0) & 65535, Nbt.num(m.get("Height"), 0) & 65535, Nbt.num(m.get("Length"), 0) & 65535);
        Map<String, Object> box = m.get("Blocks") instanceof Map ? Nbt.map(m.get("Blocks")) : m;
        Object data = box.containsKey("Data") ? box.get("Data") : box.get("BlockData");
        Map<String, Object> pal = Nbt.map(box.get("Palette"));
        if (!(data instanceof byte[]) || pal.isEmpty()) throw new IOException("в файле нет блоков");
        int most = 0;
        for (Object v : pal.values()) most = Math.max(most, Nbt.num(v, 0));
        if (most > 1_000_000) throw new IOException("файл испорчен: список блоков");
        int[] to = new int[most + 1];
        String[] names = new String[most + 1];
        for (Map.Entry<String, Object> e : pal.entrySet()) {
            int i = Nbt.num(e.getValue(), -1);
            if (i >= 0) names[i] = e.getKey();
        }
        for (int i = 0; i < to.length; i++) to[i] = n.of(names[i]);
        byte[] b = (byte[]) data;
        int[] count = new int[to.length];
        int p = 0;
        for (int i = 0; i < c.d.length; i++) {
            int v = 0, s = 0;
            while (true) {
                if (p >= b.length || s > 28) throw new IOException("файл оборван");
                int q = b[p++];
                v |= (q & 127) << s;
                if (q >= 0) break;
                s += 7;
            }
            if (v < 0 || v >= to.length) throw new IOException("файл испорчен: блок " + v);
            c.d[i] = cell(to[v]);
            count[v]++;
        }
        for (int i = 0; i < to.length; i++) n.count(names[i], count[i]);
        return c;
    }

    private static char cell(int b) {
        return b < 0 ? Cells.NONE : (char) b;
    }

    // ---------- .litematic ----------

    private static Clip litematic(Map<String, Object> m, Modern.Notes n) throws IOException {
        Map<String, Object> regions = Nbt.map(m.get("Regions"));
        long[] lo = {Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE}, hi = {Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE};
        for (Object r : regions.values()) {
            int[][] b = region(Nbt.map(r));
            for (int i = 0; i < 3; i++) {
                lo[i] = Math.min(lo[i], b[0][i]);
                hi[i] = Math.max(hi[i], (long) b[0][i] + b[1][i]);
            }
        }
        if (regions.isEmpty()) throw new IOException("постройка пустая");
        Clip c = clip(hi[0] - lo[0], hi[1] - lo[1], hi[2] - lo[2]);
        for (Object o : regions.values()) {
            Map<String, Object> r = Nbt.map(o);
            int[][] b = region(r);
            int w = b[1][0], h = b[1][1], l = b[1][2];
            List<?> pal = Nbt.list(r.get("BlockStatePalette"));
            if (!(r.get("BlockStates") instanceof long[]) || pal.isEmpty()) throw new IOException("в файле нет блоков");
            String[] names = names(pal);
            int[] to = ids(names, n), count = new int[to.length];
            // номера идут подряд, без пропусков на границе long
            long[] d = (long[]) r.get("BlockStates");
            int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(pal.size() - 1));
            long mask = (1L << bits) - 1, size = (long) w * h * l;
            if ((size * bits + 63) / 64 > d.length) throw new IOException("файл оборван");
            int dx = (int) (b[0][0] - lo[0]), dy = (int) (b[0][1] - lo[1]), dz = (int) (b[0][2] - lo[2]);
            for (long i = 0; i < size; i++) {
                long at = i * bits;
                int k = (int) (at >> 6), s = (int) (at & 63);
                long v = d[k] >>> s;
                if (s + bits > 64) v |= d[k + 1] << 64 - s;
                int q = (int) (v & mask);
                if (q >= to.length) throw new IOException("файл испорчен: блок " + q);
                count[q]++;
                int x = (int) (i % w), z = (int) (i / w % l), y = (int) (i / ((long) w * l));
                // области могут перекрываться: воздух одной не стирает другую
                if (to[q] > 0 || c.get(dx + x, dy + y, dz + z) < 0) c.set(dx + x, dy + y, dz + z, to[q]);
            }
            for (int i = 0; i < to.length; i++) n.count(names[i], count[i]);
        }
        return c;
    }

    /** {угол, размер}; размер в файле бывает отрицательным: область тянули назад. */
    private static int[][] region(Map<String, Object> r) throws IOException {
        Map<String, Object> p = Nbt.map(r.get("Position")), s = Nbt.map(r.get("Size"));
        int[][] b = new int[2][3];
        String[] k = {"x", "y", "z"};
        for (int i = 0; i < 3; i++) {
            int z = Nbt.num(s.get(k[i]), 0), at = Nbt.num(p.get(k[i]), 0);
            if (z == 0 || Math.abs((long) z) > 65535) throw new IOException("файл испорчен: размер области");
            b[0][i] = z < 0 ? at + z + 1 : at;
            b[1][i] = Math.abs(z);
        }
        return b;
    }

    // ---------- .nbt ----------

    private static Clip structure(Map<String, Object> m, Modern.Notes n) throws IOException {
        List<?> s = Nbt.list(m.get("size")), all = Nbt.list(m.get("palettes"));
        if (s.size() < 3) throw new IOException("файл испорчен: размер");
        Clip c = clip(Nbt.num(s.get(0), 0), Nbt.num(s.get(1), 0), Nbt.num(s.get(2), 0));
        // несколько списков — случайные виды одной постройки; берём первый
        String[] names = names(all.isEmpty() ? Nbt.list(m.get("palette")) : Nbt.list(all.get(0)));
        int[] to = ids(names, n), count = new int[to.length];
        for (Object o : Nbt.list(m.get("blocks"))) {
            Map<String, Object> b = Nbt.map(o);
            List<?> p = Nbt.list(b.get("pos"));
            int q = Nbt.num(b.get("state"), -1);
            if (p.size() < 3 || q < 0 || q >= to.length) throw new IOException("файл испорчен: блок " + q);
            int x = Nbt.num(p.get(0), -1), y = Nbt.num(p.get(1), -1), z = Nbt.num(p.get(2), -1);
            if (x < 0 || y < 0 || z < 0 || x >= c.w || y >= c.h || z >= c.l) continue;
            c.set(x, y, z, to[q]);
            count[q]++;
        }
        for (int i = 0; i < to.length; i++) n.count(names[i], count[i]);
        return c;
    }

    // ---------- .bp ----------

    /** Чертёж Axiom: число-метка, заголовок, картинка, потом блоки кубами 16³, как в мире игры; вне постройки — structure_void. */
    private static Clip axiom(DataInputStream in, Modern.Notes n) throws IOException {
        in.readInt();
        for (int i = 0; i < 2; i++) { // заголовок и картинка нам не нужны
            int k = in.readInt();
            if (k < 0 || k > in.available()) throw new IOException("чертёж оборван");
            in.skipBytes(k);
        }
        in.readInt();
        Map<String, Object> m = Nbt.read(new DataInputStream(new java.io.BufferedInputStream(new java.util.zip.GZIPInputStream(in), 65536)));
        Map<Integer, Map<Long, int[]>> cubes = new TreeMap<>();
        int[] lo = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE}, hi = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (Object o : Nbt.list(m.get("BlockRegion"))) {
            Map<String, Object> r = Nbt.map(o), st = Nbt.map(r.get("BlockStates"));
            String[] names = names(Nbt.list(st.get("palette")));
            if (names.length == 0) continue;
            int[] to = ids(names, n), count = new int[to.length], v = new int[4096];
            long[] d = st.get("data") instanceof long[] ? (long[]) st.get("data") : null;
            if (d == null && names.length > 1) throw new IOException("чертёж испорчен: нет блоков");
            if (d != null) {
                int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(names.length - 1)), per = 64 / bits;
                if (d.length < (4095 + per) / per) throw new IOException("чертёж оборван");
                for (int i = 0; i < 4096; i++) {
                    v[i] = (int) (d[i / per] >>> i % per * bits & (1L << bits) - 1);
                    if (v[i] >= to.length) throw new IOException("чертёж испорчен: блок " + v[i]);
                }
            }
            int cx = Nbt.num(r.get("X"), 0), cy = Nbt.num(r.get("Y"), 0), cz = Nbt.num(r.get("Z"), 0);
            if (Math.abs(cx) > 4096 || Math.abs(cy) > 4096 || Math.abs(cz) > 4096) throw new IOException("слишком большая");
            for (int i = 0; i < 4096; i++) {
                count[v[i]]++;
                v[i] = to[v[i]];
                if (v[i] < 0) continue;
                int[] p = {cx * 16 + (i & 15), cy * 16 + (i >> 8), cz * 16 + (i >> 4 & 15)};
                for (int k = 0; k < 3; k++) {
                    lo[k] = Math.min(lo[k], p[k]);
                    hi[k] = Math.max(hi[k], p[k]);
                }
            }
            for (int i = 0; i < to.length; i++) n.count(names[i], count[i]);
            cubes.computeIfAbsent(cy, q -> new TreeMap<>()).put((long) cx << 32 | cz & 0xFFFFFFFFL, v);
        }
        if (cubes.isEmpty() || hi[0] < lo[0]) throw new IOException("постройка пустая");
        Clip c = clip((long) hi[0] - lo[0] + 1, (long) hi[1] - lo[1] + 1, (long) hi[2] - lo[2] + 1);
        cubes.forEach((cy, row) -> row.forEach((k, v) -> {
            int cx = (int) (k >> 32), cz = (int) (long) k;
            for (int i = 0; i < 4096; i++) if (v[i] >= 0) c.set(cx * 16 + (i & 15) - lo[0], cy * 16 + (i >> 8) - lo[1], cz * 16 + (i >> 4 & 15) - lo[2], v[i]);
        }));
        return c;
    }

    // ---------- .schematic ----------

    /** Номера и виды 1.8–1.12. Свои блоки занимают те же номера 198–255, что новые блоки 1.9–1.12: наш файл узнаём по метке или номерам за 255. */
    private static Clip old(Map<String, Object> m, Modern.Notes n) throws IOException {
        Clip c = clip(Nbt.num(m.get("Width"), 0) & 65535, Nbt.num(m.get("Height"), 0) & 65535, Nbt.num(m.get("Length"), 0) & 65535);
        byte[] b = (byte[]) m.get("Blocks"), d = m.get("Data") instanceof byte[] ? (byte[]) m.get("Data") : null;
        byte[] a = m.get("AddBlocks") instanceof byte[] ? (byte[]) m.get("AddBlocks") : null;
        if (d == null || b.length < c.d.length || d.length < c.d.length) throw new IOException("файл оборван");
        boolean ours = m.containsKey("MC189");
        for (int i = 0; i < c.d.length; i++) {
            int id = b[i] & 255;
            if (a != null && i >> 1 < a.length) id |= ((i & 1) == 0 ? a[i >> 1] & 15 : a[i >> 1] >> 4 & 15) << 8;
            ours |= id > 255;
            c.d[i] = (char) (id << 4 | d[i] & 15);
        }
        if (ours) return c;
        int[] to = new int[4096], count = new int[4096];
        Arrays.fill(to, -2);
        for (int i = 0; i < c.d.length; i++) {
            int v = c.d[i];
            if (v < 198 << 4) continue;
            if (to[v] == -2) to[v] = n.of(Modern.legacy(v >> 4, v & 15));
            count[v]++;
            c.d[i] = cell(to[v]);
        }
        for (int v = 198 << 4; v < 4096; v++) if (count[v] > 0) n.count(Modern.legacy(v >> 4, v & 15), count[v]);
        return c;
    }

    // ---------- списки блоков ----------

    /** {Name, Properties} (или id, properties) → «minecraft:oak_log[axis=y]». */
    private static String[] names(List<?> pal) {
        String[] s = new String[pal.size()];
        for (int i = 0; i < s.length; i++) {
            if (pal.get(i) instanceof String) {
                s[i] = (String) pal.get(i);
                continue;
            }
            Map<String, Object> q = Nbt.map(pal.get(i));
            boolean fresh = !q.containsKey("Name"); // 26-я версия пишет то же другими словами
            StringBuilder b = new StringBuilder(String.valueOf(q.get(fresh ? "id" : "Name")));
            Map<String, Object> p = Nbt.map(q.get(fresh ? "properties" : "Properties"));
            if (!p.isEmpty()) {
                char c = '[';
                for (Map.Entry<String, Object> e : p.entrySet()) {
                    b.append(c).append(e.getKey()).append('=').append(e.getValue());
                    c = ',';
                }
                b.append(']');
            }
            s[i] = b.toString();
        }
        return s;
    }

    private static int[] ids(String[] names, Modern.Notes n) {
        int[] to = new int[names.length];
        for (int i = 0; i < to.length; i++) to[i] = n.of(names[i]);
        return to;
    }

    private Schem() {}
}
