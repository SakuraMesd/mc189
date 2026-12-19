package honoka.loader26.kit;


/**
 * Перенос loader/src/mc189/loader/Look.java 1.8.9 на 26.4.1 (рисование — kit.GL11).
 * Нарядное оформление окон «Хамелеона» — как у меню режимов (ModeSelect): тёмно-синий перелив, светлая пиксельная рамка,
 * глянцевые кнопки. Координаты — единицы интерфейса (glScalef(scale) уже сделан).
 */
public final class Look {
    public static final int TOP = 0x10236E, BOT = 0x070E33, EDGE = 0x3F73FF, GLOW = 0x7FD4FF, DARK = 0x050A24;
    public static final int TEXT = 0xFFFFFF, SOFT = 0xB9CCFF, DIM = 0x7F95CF, GOLD = 0xFFD65A;

    public static int a(int rgb, double alpha) {
        return Math.max(0, Math.min(255, (int) (alpha * 255))) << 24 | rgb & 0xFFFFFF;
    }

    /** Смесь цветов: k = 0 — a, 1 — b. */
    public static int mix(int a, int b, double k) {
        int r = 0;
        for (int s = 0; s <= 16; s += 8) r |= (int) Math.round((a >> s & 255) + ((b >> s & 255) - (a >> s & 255)) * k) << s;
        return r;
    }

    /** Подложка с переливом сверху вниз, рамкой и срезанными на 2 точки углами; alpha — прозрачность всего. */
    public static void box(double x, double y, double w, double h, int top, int bot, int edge, double alpha) {
        // тень
        shape(x + 1, y + 2, w, h, a(0, 0.35 * alpha), a(0, 0.35 * alpha));
        shape(x, y, w, h, a(DARK, alpha), a(DARK, alpha));
        shape(x + 1, y + 1, w - 2, h - 2, a(mix(edge, 0xFFFFFF, 0.35), alpha), a(edge, alpha));
        shape(x + 2, y + 2, w - 4, h - 4, a(top, alpha), a(bot, alpha));
        Ui.rect(x + 4, y + 2, w - 8, 1, a(0xFFFFFF, 0.18 * alpha));
    }

    /** Прямоугольник без четырёх уголков (ступенька 2 + 1 точка). */
    public static void shape(double x, double y, double w, double h, int top, int bot) {
        if (w < 6 || h < 6) {
            Ui.rect(x, y, w, h, bot);
            return;
        }
        Ui.flat();
        Ui.rect(x + 2, y, w - 4, 1, top);
        Ui.rect(x + 1, y + 1, w - 2, 1, top);
        grad(x, y + 2, w, h - 4, top, bot);
        Ui.rect(x + 1, y + h - 2, w - 2, 1, bot);
        Ui.rect(x + 2, y + h - 1, w - 4, 1, bot);
    }

    public static void grad(double x, double y, double w, double h, int top, int bot) {
        GL11.glShadeModel(GL11.GL_SMOOTH);
        Atlas.vgrad(x, y, w, h, top, bot);
        GL11.glShadeModel(GL11.GL_FLAT);
    }

    /** Большая панель окна: перелив, звёзды, рамка меню режимов, табличка с названием сверху. */
    public static void panel(Object fr, String title, int x, int y, int w, int h) {
        boolean art = Atlas.atlas();
        GL11.glShadeModel(GL11.GL_SMOOTH);
        Atlas.sky(x + 3, y + 3, w - 6, h - 6, System.currentTimeMillis() % 1000000 / 1000.0, 0.94f);
        GL11.glShadeModel(GL11.GL_FLAT);
        if (art) Atlas.nine("window", x, y, w, h, 16, 16, 10, 10, 1f, false);
        else Ui.border(x, y, w, h, 2, 0xFF000000 | EDGE);
        String t = title.toUpperCase(java.util.Locale.ROOT);
        int tw = Ui.headerWidth(fr, t), pw = Math.max(70, tw + 36), px = x + (w - pw) / 2;
        if (art) Atlas.strip("title", px, y + 1, pw, 20, 22, 1f);
        Ui.header(fr, t, x + (w - tw) / 2.0 + 1, y + 8, DARK);
        Ui.header(fr, t, x + (w - tw) / 2.0, y + 7, TEXT);
        Ui.flat();
    }

    /** Углубление под картинку, поле ввода. */
    public static void well(double x, double y, double w, double h, boolean focus) {
        shape(x, y, w, h, 0xFF000000 | (focus ? GLOW : mix(EDGE, DARK, 0.45)), 0xFF000000 | (focus ? EDGE : mix(EDGE, DARK, 0.25)));
        shape(x + 1, y + 1, w - 2, h - 2, 0xFF040818, 0xFF0A1338);
    }

    /** Кнопка с переливом и бликом. */
    public static void button(Object fr, String label, int x, int y, int w, int h, int style, boolean hover) {
        int top, bot, edge, text = TEXT;
        if (style == Ui.B_PRIMARY) {
            top = 0x57A8FF;
            bot = 0x1D52E8;
            edge = 0xA8DBFF;
        } else if (style == Ui.B_DANGER) {
            top = 0xFF6470;
            bot = 0xC01530;
            edge = 0xFFB0B8;
        } else if (style == Ui.B_OFF) {
            top = 0x161F4A;
            bot = 0x111838;
            edge = 0x26336B;
            text = 0x54639A;
        } else {
            top = 0x2A419C;
            bot = 0x1A2A6E;
            edge = 0x4C6BD8;
            text = 0xDDE7FF;
        }
        boolean up = hover && style != Ui.B_OFF;
        if (up) {
            top = mix(top, 0xFFFFFF, 0.16);
            bot = mix(bot, 0xFFFFFF, 0.10);
            edge = mix(edge, 0xFFFFFF, 0.4);
        }
        shape(x, y, w, h, 0xFF000000 | DARK, 0xFF000000 | DARK);
        shape(x + 1, y + 1, w - 2, h - 2, 0xFF000000 | edge, 0xFF000000 | mix(edge, bot, 0.75));
        shape(x + 2, y + 2, w - 4, h - 4, 0xFF000000 | top, 0xFF000000 | bot);
        if (style != Ui.B_OFF) Ui.rect(x + 4, y + 2, w - 8, Math.max(1, (h - 6) / 3), 0x22FFFFFF);
        Ui.line(fr, label, x, y + (h - 8) / 2.0, w, 0.5, w - 6, 0xFF000000 | text, style == Ui.B_OFF ? 0 : 0xFF000000 | DARK);
        Ui.flat();
    }

    public static void text(Object fr, String s, double x, double y, int rgb, double alpha) {
        if (alpha < 0.03) return;
        Ui.textA(fr, s, x + 1, y + 1, a(DARK, alpha * 0.8));
        Ui.textA(fr, s, x, y, a(rgb, alpha));
    }

    public static void center(Object fr, String s, double cx, double y, int rgb, double alpha) {
        text(fr, s, cx - Ui.width(fr, s) / 2.0, y, rgb, alpha);
    }

    /** Полоска: заливка на долю frac с бликом. */
    public static void bar(double x, double y, double w, double h, double frac, int rgb, double alpha) {
        Ui.rect(x, y, w, h, a(DARK, 0.8 * alpha));
        double f = w * Math.max(0, Math.min(1, frac));
        Ui.rect(x, y, f, h, a(rgb, alpha));
        Ui.rect(x, y, f, Math.max(1, h / 3), a(0xFFFFFF, 0.3 * alpha));
    }

    // ---------- значки 11×11 ----------

    public static final String[] EYE = {
        "...........", "...........", "...#####...", ".##.....##.", "#...###...#", "#..#####..#", "#...###...#", ".##.....##.", "...#####...", "...........", "..........."};
    public static final String[] AIM = {
        ".....#.....", ".....#.....", "...#####...", "..#..#..#..", ".#.......#.", "####.#.####", ".#.......#.", "..#..#..#..", "...#####...", ".....#.....", ".....#....."};
    public static final String[] OK = {
        "...........", ".........#.", "........###", ".......###.", "......###..", ".#...###...", "###.###....", ".#####.....", "..###......", "...#.......", "..........."};
    public static final String[] NO = {
        "...........", ".##.....##.", ".###...###.", "..###.###..", "...#####...", "....###....", "...#####...", "..###.###..", ".###...###.", ".##.....##.", "..........."};
    public static final String[] WARN = {
        ".....#.....", "....###....", "....#.#....", "...##.##...", "...##.##...", "..###.###..", "..###.###..", ".#########.", ".####.####.", "###########", "..........."};
    public static final String[] INFO = {
        "...#####...", "..#######..", ".####.####.", ".#########.", ".####.####.", ".####.####.", ".####.####.", ".####.####.", "..#######..", "...#####...", "..........."};
    public static final String[] CLOCK = {
        "...#####...", "..#.....#..", ".#...#...#.", "#....#....#", "#....#....#", "#....###..#", "#.........#", "#.........#", ".#.......#.", "..#.....#..", "...#####..."};

    public static String[] icon(String kind) {
        switch (kind) {
            case "hider": return EYE;
            case "hunter": return AIM;
            case "good": return OK;
            case "bad": return NO;
            case "warn": return WARN;
            case "clock": return CLOCK;
            default: return INFO;
        }
    }

    public static int color(String kind) {
        switch (kind) {
            case "hider": return 0x3FDC97;
            case "hunter": return 0xFF5464;
            case "good": return 0x58D86A;
            case "bad": return 0xFF5A4E;
            case "warn": return 0xFFB53E;
            default: return 0x5AA2FF;
        }
    }

    /** Плитка со значком (19×19): перелив цвета вида. */
    public static void tile(String kind, double x, double y, double alpha) {
        int c = color(kind);
        shape(x, y, 19, 19, a(mix(c, 0xFFFFFF, 0.45), alpha), a(c, alpha));
        shape(x + 1, y + 1, 17, 17, a(mix(c, 0xFFFFFF, 0.12), alpha), a(mix(c, 0x000000, 0.45), alpha));
        String[] i = icon(kind);
        Ui.icon(i, (int) x + 5, (int) y + 5, a(0x000000, 0.35 * alpha));
        Ui.icon(i, (int) x + 4, (int) y + 4, a(0xFFFFFF, alpha));
    }

    private Look() {}
}
