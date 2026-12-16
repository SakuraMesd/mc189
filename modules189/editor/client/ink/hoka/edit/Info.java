package ink.hoka.edit;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.util.zip.InflaterInputStream;

/** Что известно о блоках: сплошной ли, жидкость, цвет (из игры, HokaEdit) и как поворачиваются (таблица с сервера, turn.rs). */
final class Info {
    /** полный непрозрачный куб; мешает пройти; жидкость; полный куб (и прозрачный) */
    static final int FULL = 1, SOLID = 2, LIQUID = 4, CUBE = 8, KNOWN = 128;

    interface Source {
        int flags(int b);

        /** средний цвет RGB; −1 — не узнать */
        int color(int b);

        String name(int b);
    }

    static Source source;
    private static final byte[] FLAGS = new byte[65536];
    private static final int[] COLORS = new int[65536];

    static void source(Source s) {
        source = s;
        java.util.Arrays.fill(FLAGS, (byte) 0);
        java.util.Arrays.fill(COLORS, 0);
    }

    static int flags(int b) {
        if (b <= 15 || b > 65535) return KNOWN;
        int f = FLAGS[b];
        if (f == 0) FLAGS[b] = (byte) (f = source.flags(b) | KNOWN);
        return f;
    }

    static boolean air(int b) {
        return b >> 4 == 0;
    }

    static boolean solid(int b) {
        return (flags(b) & SOLID) != 0;
    }

    static boolean full(int b) {
        return (flags(b) & FULL) != 0;
    }

    static boolean liquid(int b) {
        return (flags(b) & LIQUID) != 0;
    }

    /** Земля для рельефа: твёрдое и не растение, не листва и не бревно. */
    static boolean ground(int b) {
        int id = b >> 4;
        return (flags(b) & (SOLID | CUBE)) == (SOLID | CUBE) && id != 17 && id != 18 && id != 161 && id != 162 && id != 99 && id != 100;
    }

    static int color(int b) {
        if (b <= 15) return -1;
        int c = COLORS[b];
        if (c == 0) COLORS[b] = c = source.color(b) | 0x1000000;
        return c == -1 ? -1 : c & 0xFFFFFF;
    }

    static String name(int b) {
        return air(b) ? "воздух" : source.name(b);
    }

    // ---------- повороты ----------

    static final int RIGHT = 0, FLIP_X = 1, FLIP_Y = 2, FLIP_Z = 3;
    private static final char[][] TURN = new char[4][];

    static {
        plain();
    }

    static void plain() {
        for (int t = 0; t < 4; t++) {
            TURN[t] = new char[65536];
            for (int i = 0; i < 65536; i++) TURN[t][i] = (char) i;
        }
    }

    /** Таблица с сервера (turn.rs table). */
    static void turns(byte[] d, int off) throws Exception {
        plain();
        byte[] b = new InflaterInputStream(new ByteArrayInputStream(d, off, d.length - off)).readAllBytes();
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(b));
        for (int i = 0; i < b.length / 10; i++) {
            int s = in.readUnsignedShort();
            for (int t = 0; t < 4; t++) TURN[t][s] = in.readChar();
        }
    }

    static int turn(int t, int b) {
        return b < 0 ? b : TURN[t][b];
    }

    /** Повернуть n раз по часовой. */
    static int yaw(int b, int n) {
        for (int i = 0; i < (n & 3); i++) b = turn(RIGHT, b);
        return b;
    }
}
