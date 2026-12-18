package honoka.loader26;

import java.io.IOException;
import java.util.List;
import java.util.Map;

// Adapted from modules189/editor. Preserve native state names, never substitute unknowns with air.
final class Schem {
    static Clip read(byte[] f) throws IOException {
        var n=new Names();
        var m=Nbt.read(f);
        if(m.get("Schematic") instanceof Map)m=Nbt.map(m.get("Schematic"));
        if(m.get("Regions") instanceof Map)return litematic(m,n);
        if(m.get("Width") instanceof Number)return sponge(m,n);
        if(m.get("size") instanceof List && m.get("blocks") instanceof List)return structure(m,n);
        throw new IOException("Unknown schematic format");
    }

    static final class Names {
        int of(String text) {
            if(text==null || text.equals("minecraft:structure_void"))return -1;
            return Clip.parse(text);
        }
    }

    private static Clip clip(long w, long h, long l) throws IOException {
        if (w <= 0 || h <= 0 || l <= 0) throw new IOException("постройка пустая");
        if (w > 65535 || h > 65535 || l > 65535 || w * h * l > 4_000_000) throw new IOException("слишком большая: " + w + "×" + h + "×" + l);
        return new Clip((int) w, (int) h, (int) l);
    }

    // ---------- .schem ----------

    private static Clip sponge(Map<String, Object> m, Names n) throws IOException {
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
            if (i<0 || names[i]!=null) throw new IOException("Недопустимый индекс палитры");
            names[i] = e.getKey();
        }
        for (int i = 0; i < to.length; i++) to[i] = n.of(names[i]);
        byte[] b = (byte[]) data;

        int p = 0;
        for (int i = 0; i < c.d.length; i++) {
            int v = 0, s = 0;
            while (true) {
                if (p >= b.length || s > 28) throw new IOException("файл оборван");
                int q = b[p++];
                if(s==28 && (q & 0xf8)!=0)throw new IOException("Переполнение VarInt");
                v |= (q & 127) << s;
                if (q >= 0) break;
                s += 7;
            }
            if (v < 0 || v >= to.length || names[v]==null) throw new IOException("файл испорчен: блок " + v);
            c.d[i] = cell(to[v]);
        }
        return c;
    }

    private static char cell(int b) {
        return b < 0 ? Clip.NONE : (char) b;
    }

    // ---------- .litematic ----------

    private static Clip litematic(Map<String, Object> m, Names n) throws IOException {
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
        long processed=0;
        for (Object o : regions.values()) {
            Map<String, Object> r = Nbt.map(o);
            int[][] b = region(r);
            int w = b[1][0], h = b[1][1], l = b[1][2];
            List<?> pal = Nbt.list(r.get("BlockStatePalette"));
            if (!(r.get("BlockStates") instanceof long[]) || pal.isEmpty()) throw new IOException("в файле нет блоков");
            String[] names = names(pal);
            int[] to = ids(names, n);
            // номера идут подряд, без пропусков на границе long
            long[] d = (long[]) r.get("BlockStates");
            int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(pal.size() - 1));
            long mask = (1L << bits) - 1, size = (long) w * h * l;
            if((processed+=size)>16_000_000L)throw new IOException("Слишком много перекрывающихся областей");
            if ((size * bits + 63) / 64 > d.length) throw new IOException("файл оборван");
            int dx = (int) (b[0][0] - lo[0]), dy = (int) (b[0][1] - lo[1]), dz = (int) (b[0][2] - lo[2]);
            for (long i = 0; i < size; i++) {
                long at = i * bits;
                int k = (int) (at >> 6), s = (int) (at & 63);
                long v = d[k] >>> s;
                if (s + bits > 64) v |= d[k + 1] << 64 - s;
                int q = (int) (v & mask);
                if (q >= to.length) throw new IOException("файл испорчен: блок " + q);
                int x = (int) (i % w), z = (int) (i / w % l), y = (int) (i / ((long) w * l));
                // области могут перекрываться: воздух одной не стирает другую
                if (to[q] > 0 || c.get(dx + x, dy + y, dz + z) < 0) c.set(dx + x, dy + y, dz + z, to[q]);
            }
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
            long corner=z<0?(long)at+z+1:at;
            if(corner<Integer.MIN_VALUE || corner+Math.abs(z)-1>Integer.MAX_VALUE)
                throw new IOException("Координата области вне диапазона");
            b[0][i]=(int)corner;
            b[1][i] = Math.abs(z);
        }
        return b;
    }

    // ---------- .nbt ----------

    private static Clip structure(Map<String, Object> m, Names n) throws IOException {
        List<?> s = Nbt.list(m.get("size")), all = Nbt.list(m.get("palettes"));
        if (s.size() < 3) throw new IOException("файл испорчен: размер");
        Clip c = clip(Nbt.num(s.get(0), 0), Nbt.num(s.get(1), 0), Nbt.num(s.get(2), 0));
        // несколько списков — случайные виды одной постройки; берём первый
        String[] names = names(all.isEmpty() ? Nbt.list(m.get("palette")) : Nbt.list(all.get(0)));
        int[] to = ids(names, n);
        for (Object o : Nbt.list(m.get("blocks"))) {
            Map<String, Object> b = Nbt.map(o);
            List<?> p = Nbt.list(b.get("pos"));
            int q = Nbt.num(b.get("state"), -1);
            if (p.size() < 3 || q < 0 || q >= to.length) throw new IOException("файл испорчен: блок " + q);
            int x = Nbt.num(p.get(0), -1), y = Nbt.num(p.get(1), -1), z = Nbt.num(p.get(2), -1);
            if (x < 0 || y < 0 || z < 0 || x >= c.w || y >= c.h || z >= c.l) continue;
            c.set(x, y, z, to[q]);
        }
        return c;
    }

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

    private static int[] ids(String[] names, Names n) {
        int[] to = new int[names.length];
        for (int i = 0; i < to.length; i++) to[i] = n.of(names[i]);
        return to;
    }

    private Schem() {}
}
