package ink.hoka.edit;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.InflaterInputStream;

/** Скопированный кусок: ящик w × h × l, Cells.NONE — пусто (вне выделения), ox oy oz — угол от точки, за которую держат. */
final class Clip {
    final int w, h, l;
    int ox, oy, oz;
    final char[] d;
    String name = "";

    Clip(int w, int h, int l) {
        if (w <= 0 || h <= 0 || l <= 0 || (long) w * h * l > 40_000_000 || w > 65535 || h > 65535 || l > 65535) throw new IllegalArgumentException("размер " + w + "×" + h + "×" + l + " не подходит");
        this.w = w;
        this.h = h;
        this.l = l;
        d = new char[w * h * l];
        Arrays.fill(d, Cells.NONE);
    }

    int get(int x, int y, int z) {
        if (x < 0 || y < 0 || z < 0 || x >= w || y >= h || z >= l) return -1;
        char v = d[(y * l + z) * w + x];
        return v == Cells.NONE ? -1 : v;
    }

    void set(int x, int y, int z, int b) {
        d[(y * l + z) * w + x] = b < 0 ? Cells.NONE : (char) b;
    }

    int count() {
        int n = 0;
        for (char c : d) if (c != Cells.NONE) n++;
        return n;
    }

    /** Точка, за которую держат, — середина низа. */
    Clip centered() {
        ox = -(w / 2);
        oy = 0;
        oz = -(l / 2);
        return this;
    }

    static Clip of(World w, Sel s, boolean air) {
        int[] b = s.box();
        Clip c = new Clip(b[3] - b[0] + 1, b[4] - b[1] + 1, b[5] - b[2] + 1);
        s.each((x, y, z) -> {
            int v = w.get(x, y, z);
            if (air || !Info.air(v)) c.set(x - b[0], y - b[1], z - b[2], v);
        });
        return c.centered();
    }

    static Clip of(Cells s) {
        int[] b = s.box();
        Clip c = new Clip(b[3] - b[0] + 1, b[4] - b[1] + 1, b[5] - b[2] + 1);
        s.each((x, y, z, v) -> c.set(x - b[0], y - b[1], z - b[2], v));
        return c.centered();
    }

    // ---------- превращения ----------

    /** t — Info.RIGHT, FLIP_X, FLIP_Y, FLIP_Z. */
    Clip turned(int t) {
        boolean r = t == Info.RIGHT;
        Clip c = new Clip(r ? l : w, h, r ? w : l);
        for (int y = 0; y < h; y++) for (int z = 0; z < l; z++) for (int x = 0; x < w; x++) {
            int v = Info.turn(t, get(x, y, z));
            if (r) c.set(l - 1 - z, y, x, v);
            else c.set(t == Info.FLIP_X ? w - 1 - x : x, t == Info.FLIP_Y ? h - 1 - y : y, t == Info.FLIP_Z ? l - 1 - z : z, v);
        }
        c.name = name;
        return c.centered();
    }

    /** Любые углы и размер: каждая клетка нового — ближайшая клетка старого. Угол, кратный 90°, — без потерь. */
    Clip posed(double yaw, double pitch, double roll, double sx, double sy, double sz) {
        double q = ((yaw % 360) + 360) % 360;
        if (pitch == 0 && roll == 0 && q % 90 == 0 && sx == 1 && sy == 1 && sz == 1) {
            Clip c = this;
            for (int i = 0; i < q / 90; i++) c = c.turned(Info.RIGHT);
            return c;
        }
        // сначала целые четверти — чтобы ступеньки смотрели куда надо, остаток — поворотом клеток
        int quarters = (int) Math.round(q / 90) & 3;
        Clip b = this;
        for (int i = 0; i < quarters; i++) b = b.turned(Info.RIGHT);
        double rest = yaw - Math.round(yaw / 90) * 90;
        double ax = quarters % 2 == 0 ? sx : sz, az = quarters % 2 == 0 ? sz : sx;
        double[] m = Shape.turn(-rest, pitch, roll);
        double hx = b.w * ax / 2, hy = b.h * sy / 2, hz = b.l * az / 2, ex = 0, ey = 0, ez = 0;
        for (int i = 0; i < 8; i++) {
            double[] p = Shape.mul(m, (i & 1) == 0 ? hx : -hx, (i & 2) == 0 ? hy : -hy, (i & 4) == 0 ? hz : -hz);
            ex = Math.max(ex, Math.abs(p[0]));
            ey = Math.max(ey, Math.abs(p[1]));
            ez = Math.max(ez, Math.abs(p[2]));
        }
        Clip c = new Clip(Math.max(1, (int) Math.ceil(ex * 2 - 1e-6)), Math.max(1, (int) Math.ceil(ey * 2 - 1e-6)), Math.max(1, (int) Math.ceil(ez * 2 - 1e-6)));
        for (int y = 0; y < c.h; y++) for (int z = 0; z < c.l; z++) for (int x = 0; x < c.w; x++) {
            double[] p = Shape.back(m, x + 0.5 - c.w / 2.0, y + 0.5 - c.h / 2.0, z + 0.5 - c.l / 2.0);
            int v = b.get((int) Math.floor(p[0] / ax + b.w / 2.0), (int) Math.floor(p[1] / sy + b.h / 2.0), (int) Math.floor(p[2] / az + b.l / 2.0));
            if (v >= 0) c.set(x, y, z, v);
        }
        c.name = name;
        return c.centered();
    }

    interface Put {
        void at(int x, int y, int z, int b);
    }

    void each(int x0, int y0, int z0, Put p) {
        for (int y = 0; y < h; y++) for (int z = 0; z < l; z++) for (int x = 0; x < w; x++) {
            int v = get(x, y, z);
            if (v >= 0) p.at(x0 + ox + x, y0 + oy + y, z0 + oz + z, v);
        }
    }

    // ---------- файлы: наш .mcs (edit.rs) и .schematic (MCEdit, WorldEdit 1.8) ----------

    private static final byte[] MAGIC = "MC189SC1".getBytes(StandardCharsets.US_ASCII);

    /** Пустые клетки (вне выделения) в файле — воздух: формат о них не знает. */
    byte[] save() throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(MAGIC);
        DeflaterOutputStream z = new DeflaterOutputStream(o);
        byte[] b = new byte[18 + d.length * 2];
        // заголовок — старшим байтом вперёд, блоки — младшим (так пишет сервер, edit.rs)
        java.nio.ByteBuffer.wrap(b).putShort((short) w).putShort((short) h).putShort((short) l).putInt(ox).putInt(oy).putInt(oz);
        for (int i = 0; i < d.length; i++) le(b, 18 + i * 2, d[i] == Cells.NONE ? 0 : d[i], 2);
        z.write(b);
        z.finish();
        return o.toByteArray();
    }

    private static void le(byte[] b, int at, int v, int n) {
        for (int i = 0; i < n; i++) b[at + i] = (byte) (v >> i * 8);
    }

    private static int le(byte[] b, int at, int n) {
        int v = 0;
        for (int i = 0; i < n; i++) v |= (b[at + i] & 255) << i * 8;
        return v;
    }

    static Clip load(byte[] f, String name) throws IOException {
        Clip c;
        if (f.length > 8 && Arrays.equals(Arrays.copyOf(f, 8), MAGIC)) {
            byte[] b = new InflaterInputStream(new ByteArrayInputStream(f, 8, f.length - 8)).readNBytes(90_000_000);
            if (b.length < 18) throw new IOException("файл оборван");
            java.nio.ByteBuffer q = java.nio.ByteBuffer.wrap(b);
            c = new Clip(q.getShort() & 65535, q.getShort() & 65535, q.getShort() & 65535);
            if (b.length < 18 + c.d.length * 2) throw new IOException("файл оборван");
            for (int i = 0; i < c.d.length; i++) c.d[i] = (char) le(b, 18 + i * 2, 2);
        } else if (f.length > 2 && (f[0] & 255) == 0x1F && (f[1] & 255) == 0x8B) {
            c = schematic(new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(f))));
        } else throw new IOException("не .mcs и не .schematic");
        c.name = name;
        return c.centered();
    }

    private static Clip schematic(DataInputStream in) throws IOException {
        if (in.readByte() != 10) throw new IOException("не NBT");
        in.readUTF();
        Map<String, Object> m = tag(in, 0);
        if (!(m.get("Blocks") instanceof byte[]) || !(m.get("Width") instanceof Number)) throw new IOException(m.containsKey("Palette") ? "это .schem новых версий; нужен .schematic (1.8)" : "в файле нет блоков");
        Clip c = new Clip(((Number) m.get("Width")).shortValue() & 65535, ((Number) m.get("Height")).shortValue() & 65535, ((Number) m.get("Length")).shortValue() & 65535);
        byte[] b = (byte[]) m.get("Blocks"), d = (byte[]) m.get("Data"), a = (byte[]) m.get("AddBlocks");
        if (b.length < c.d.length || d == null || d.length < c.d.length) throw new IOException("файл оборван");
        for (int i = 0; i < c.d.length; i++) {
            int id = b[i] & 255;
            if (a != null && i >> 1 < a.length) id |= ((i & 1) == 0 ? a[i >> 1] & 15 : a[i >> 1] >> 4 & 15) << 8;
            c.d[i] = (char) (id << 4 | d[i] & 15);
        }
        return c;
    }

    /** Составной тег: только то, что нам нужно; остальное — прочитать и забыть. */
    private static Map<String, Object> tag(DataInputStream in, int deep) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int t; (t = in.readByte()) != 0; ) m.put(in.readUTF(), value(in, t, deep + 1));
        return m;
    }

    private static Object value(DataInputStream in, int t, int deep) throws IOException {
        if (deep > 64) throw new IOException("слишком глубоко");
        switch (t) {
            case 1: return in.readByte();
            case 2: return in.readShort();
            case 3: return in.readInt();
            case 4: return in.readLong();
            case 5: return in.readFloat();
            case 6: return in.readDouble();
            case 7: {
                int n = in.readInt();
                if (n < 0 || n > 60_000_000) throw new IOException("массив " + n);
                byte[] b = new byte[n];
                in.readFully(b);
                return b;
            }
            case 8: return in.readUTF();
            case 9: {
                int e = in.readByte(), n = in.readInt();
                for (int i = 0; i < n && e != 0; i++) value(in, e, deep + 1);
                return null;
            }
            case 10: return tag(in, deep);
            case 11: {
                for (int n = in.readInt(); n > 0; n--) in.readInt();
                return null;
            }
            default: throw new IOException("тег " + t);
        }
    }

    /** Для WorldEdit и MCEdit на 1.8: свои блоки (номер от 198) там неизвестны, но номера сохраняются. */
    byte[] schematic() throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        DataOutputStream t = new DataOutputStream(new GZIPOutputStream(o));
        t.writeByte(10);
        t.writeUTF("Schematic");
        for (Object[] q : new Object[][] {{"Width", w}, {"Height", h}, {"Length", l}}) {
            t.writeByte(2);
            t.writeUTF((String) q[0]);
            t.writeShort((Integer) q[1]);
        }
        t.writeByte(8);
        t.writeUTF("Materials");
        t.writeUTF("Alpha");
        byte[] b = new byte[d.length], m = new byte[d.length], a = new byte[(d.length + 1) / 2];
        boolean big = false;
        for (int i = 0; i < d.length; i++) {
            int v = d[i] == Cells.NONE ? 0 : d[i], id = v >> 4;
            b[i] = (byte) id;
            m[i] = (byte) (v & 15);
            big |= id > 255;
            a[i >> 1] |= (byte) ((id >> 8) << ((i & 1) == 0 ? 0 : 4));
        }
        for (Object[] q : new Object[][] {{"Blocks", b}, {"Data", m}, {"AddBlocks", big ? a : null}}) {
            if (q[1] == null) continue;
            t.writeByte(7);
            t.writeUTF((String) q[0]);
            t.writeInt(((byte[]) q[1]).length);
            t.write((byte[]) q[1]);
        }
        for (String n : new String[] {"Entities", "TileEntities"}) {
            t.writeByte(9);
            t.writeUTF(n);
            t.writeByte(10);
            t.writeInt(0);
        }
        t.writeByte(0);
        t.close();
        return o.toByteArray();
    }
}
