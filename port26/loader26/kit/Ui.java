package honoka.loader26.kit;

import java.util.ArrayList;
import java.util.List;

/**
 * Перенос loader/src/mc189/loader/Ui.java 1.8.9 на 26.4.1 (рисование — kit.GL11, шрифт — Font189).
 * Окна интерфейса в стиле docs/ui-refs (docs/NAV-V2.md, раздел 7): тёмные панели с пиксельной «бевел»-рамкой (углы
 * срезаны на 1 px), синий выбранный пункт, заголовки ванильным пиксельным шрифтом капсом с разрядкой, пиксельные
 * значки 8×8. Координаты — в пикселях интерфейса: вызывающий уже сделал 2D в пикселях экрана (Ships.begin2d) и
 * glScalef(scale). Переиспользуется окнами следующих этапов (список с выбором колесом — {@link #step}).
 */
public final class Ui {
    // палитра (ARGB для подложек, RGB для текста)
    public static final int BG = 0xEB1A1E28, SUB = 0xFF232838, OUT = 0xFF0B0D12, EDGE = 0xFF3A4156, SHADE = 0xFF141821;
    public static final int SEL = 0xFF4C6EF5, SEL_EDGE = 0xFF6F8BFF, SEL_SHADE = 0xFF3A56C8;
    public static final int TEXT = 0xFFFFFF, DIM = 0x8A93A8, OFF = 0x555C6E, ACCENT = 0x9FB4FF;
    /** Высота строки основного шрифта (как FONT_HEIGHT игры). */
    public static final int LINE = 9;

    /** Масштаб интерфейса — как у игры: max(1, round(h/300)). */
    public static int scale(int h) {
        return Math.max(1, Math.round(h / 300f));
    }

    /**
     * Масштаб окон (docs/UI-V1.md §1): как у интерфейса, но не крупнее, чем нужно, чтобы по высоте было не меньше
     * 340 единиц (на 1080p игра даёт 4 — окно вышло бы 230 единиц и не вместило бы список; берём 3).
     */
    public static int windowScale(int h) {
        int sc = scale(h);
        while (sc > 1 && h / sc < 340) sc--;
        return sc;
    }

    // ---------- прямоугольники ----------

    public static void color(int argb) {
        GL11.glColor4f((argb >> 16 & 255) / 255f, (argb >> 8 & 255) / 255f, (argb & 255) / 255f, (argb >>> 24) / 255f);
    }

    /** Прямоугольник цветом ARGB (текстуры выключаются и включаются обратно не здесь — см. {@link #flat}). */
    public static void rect(double x, double y, double w, double h, int argb) {
        if (w <= 0 || h <= 0) return;
        color(argb);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2d(x, y);
        GL11.glVertex2d(x, y + h);
        GL11.glVertex2d(x + w, y + h);
        GL11.glVertex2d(x + w, y);
        GL11.glEnd();
    }

    /** Перед прямоугольниками: без текстуры. */
    public static void flat() {
        GL11.glDisable(GL11.GL_TEXTURE_2D);
    }

    /** Рамка толщиной t цветом c, углы срезаны на 1 px (пиксельный край без скругления). */
    public static void border(int x, int y, int w, int h, int t, int c) {
        rect(x + 1, y, w - 2, t, c);
        rect(x + 1, y + h - t, w - 2, t, c);
        rect(x, y + 1, t, h - 2, c);
        rect(x + w - t, y + 1, t, h - 2, c);
    }

    /** Панель: внешняя тёмная рамка 2 px, фон, светлая кромка сверху/слева 1 px и тень снизу/справа. */
    public static void panel(int x, int y, int w, int h) {
        border(x, y, w, h, 2, OUT);
        rect(x + 2, y + 2, w - 4, h - 4, BG);
        rect(x + 2, y + 2, w - 4, 1, EDGE);
        rect(x + 2, y + 3, 1, h - 5, EDGE);
        rect(x + 3, y + h - 3, w - 5, 1, 0x80000000);
    }

    /** Пункт/кнопка: подложка #232838 (выбранный — синий с кромкой), тёмная рамка 1 px со срезанными углами. */
    public static void item(int x, int y, int w, int h, boolean selected) {
        border(x, y, w, h, 1, OUT);
        rect(x + 1, y + 1, w - 2, h - 2, selected ? SEL : SUB);
        rect(x + 1, y + 1, w - 2, 1, selected ? SEL_EDGE : EDGE);
        rect(x + 1, y + 2, 1, h - 3, selected ? SEL_EDGE : EDGE);
        rect(x + 2, y + h - 2, w - 3, 1, selected ? SEL_SHADE : SHADE);
    }

    /** Полоска (корпус, щит, зарядка): тёмная ячейка, заливка цветом на долю frac, светлая кромка заливки. */
    public static void bar(int x, int y, int w, int h, double frac, int argb) {
        border(x, y, w, h, 1, OUT);
        rect(x + 1, y + 1, w - 2, h - 2, 0xFF10131A);
        int fw = (int) Math.round((w - 2) * Math.max(0, Math.min(1, frac)));
        rect(x + 1, y + 1, fw, h - 2, argb);
        rect(x + 1, y + 1, fw, 1, 0x50FFFFFF);
    }

    // ---------- значки 8×8 ----------

    public static final String[] ICON_ROUTE = {
            "##......", "#####...", "#######.", "#####...", "##......", "#.......", "#.......", "#......."};
    public static final String[] ICON_INFO = {
            "...##...", "...##...", "........", "..###...", "...##...", "...##...", "...##...", "..####.."};
    public static final String[] ICON_WARP = {
            "...#....", "...##...", "#######.", "########", "#######.", "...##...", "...#....", "........"};
    public static final String[] ICON_AUTO = {
            "..####..", ".#....#.", "#..##..#", "#.####.#", "#.####.#", "#..##..#", ".#....#.", "..####.."};
    public static final String[] ICON_CLOSE = {
            "##....##", "###..###", ".######.", "..####..", "..####..", ".######.", "###..###", "##....##"};

    /** Пиксельный значок: '#' — пиксель цветом c. */
    public static void icon(String[] rows, int x, int y, int c) {
        for (int r = 0; r < rows.length; r++) {
            String s = rows[r];
            int run = -1;
            for (int i = 0; i <= s.length(); i++) {
                boolean on = i < s.length() && s.charAt(i) == '#';
                if (on && run < 0) run = i;
                if (!on && run >= 0) {
                    rect(x + run, y + r, i - run, 1, c);
                    run = -1;
                }
            }
        }
    }

    // ---------- текст ----------

    /** Как в 1.8.9: ничего не держит, шрифт — Font189 (Monocraft, как у 1.8.9). */
    public static void ensure(Object fr) {}

    public static void resetColorCache() {}

    /** Строка основным шрифтом игры, без тени. */
    public static void text(Object fr, String s, double x, double y, int rgb) {
        Font189.draw(s, x, y, 0xFF000000 | rgb);
    }

    /** Строка с прозрачностью (ARGB, альфа ≥ 4 — как в 1.8.9), без тени. */
    public static void textA(Object fr, String s, double x, double y, int argb) {
        Font189.draw(s, x, y, (argb >>> 24) < 4 ? 0x04000000 | (argb & 0xFFFFFF) : argb);
    }

    public static int width(Object fr, String s) {
        return Font189.width(s);
    }

    /** Заголовок: КАПСОМ, разрядка +1 px. */
    public static void header(Object fr, String s, double x, double y, int rgb) {
        String u = s.toUpperCase(java.util.Locale.ROOT);
        for (int i = 0; i < u.length(); i++) {
            String c = u.substring(i, i + 1);
            Font189.draw(c, x, y, 0xFF000000 | rgb);
            x += Font189.width(c) + 1;
        }
    }

    public static int headerWidth(Object fr, String s) {
        String u = s.toUpperCase(java.util.Locale.ROOT);
        int w = 0;
        for (int i = 0; i < u.length(); i++) w += Font189.width(u.substring(i, i + 1)) + 1;
        return Math.max(0, w - 1);
    }

    /** Перенос по словам под ширину maxW (длинное слово режется по буквам). */
    public static List<String> wrap(Object fr, String s, int maxW) {
        List<String> out = new ArrayList<String>();
        for (String para : s.split("\n")) {
            StringBuilder line = new StringBuilder();
            for (String word : para.split(" ")) {
                if (word.isEmpty()) continue;
                String cand = line.length() == 0 ? word : line + " " + word;
                if (width(fr, cand) <= maxW) {
                    line.setLength(0);
                    line.append(cand);
                    continue;
                }
                if (line.length() > 0) out.add(line.toString());
                line.setLength(0);
                while (width(fr, word) > maxW && word.length() > 1) { // слово длиннее строки
                    int k = word.length() - 1;
                    while (k > 1 && width(fr, word.substring(0, k)) > maxW) k--;
                    out.add(word.substring(0, k));
                    word = word.substring(k);
                }
                line.append(word);
            }
            if (line.length() > 0 || para.isEmpty()) out.add(line.toString());
        }
        return out;
    }

    // ---------- элементы окон (docs/UI-V1.md §1) ----------

    /** Стили кнопок. */
    public static final int B_NORMAL = 0, B_PRIMARY = 1, B_DANGER = 2, B_OFF = 3;
    public static final int DANGER = 0xFFC0392B, DANGER_EDGE = 0xFFE05A4C, DANGER_SHADE = 0xFF8E2A20;
    public static final int HOVER = 0xFF2C3346, HOVER_EDGE = 0xFF4A5470;
    public static final int WELL = 0xFF12151D;
    public static final int ROUTE = 0xFFD060;

    public static int style(String s) {
        if ("primary".equals(s)) return B_PRIMARY;
        if ("danger".equals(s)) return B_DANGER;
        return B_NORMAL;
    }

    /** Кнопка/вкладка стилем st с наведением; рамка 1 px со срезанными углами, кромка сверху/слева, тень снизу. */
    public static void button(int x, int y, int w, int h, int st, boolean hover) {
        int bg, edge, shade;
        if (st == B_PRIMARY) {
            bg = hover ? 0xFF5C7CFF : SEL;
            edge = SEL_EDGE;
            shade = SEL_SHADE;
        } else if (st == B_DANGER) {
            bg = hover ? 0xFFD44A3B : DANGER;
            edge = DANGER_EDGE;
            shade = DANGER_SHADE;
        } else if (st == B_OFF) {
            bg = 0xFF1C202B;
            edge = 0xFF262B39;
            shade = 0xFF161A22;
        } else {
            bg = hover ? HOVER : SUB;
            edge = hover ? HOVER_EDGE : EDGE;
            shade = SHADE;
        }
        border(x, y, w, h, 1, OUT);
        rect(x + 1, y + 1, w - 2, h - 2, bg);
        rect(x + 1, y + 1, w - 2, 1, edge);
        rect(x + 1, y + 2, 1, h - 3, edge);
        rect(x + 2, y + h - 2, w - 3, 1, shade);
    }

    /** Цвет текста кнопки по стилю. */
    public static int buttonText(int st) {
        return st == B_OFF ? OFF : st == B_NORMAL ? 0xD5DAE6 : TEXT;
    }

    /** Углублённая подложка (список, подробности): тёмный фон, тёмная рамка, тень сверху/слева, кромка снизу. */
    public static void well(int x, int y, int w, int h) {
        border(x, y, w, h, 1, OUT);
        rect(x + 1, y + 1, w - 2, h - 2, WELL);
        rect(x + 1, y + 1, w - 2, 1, 0xFF0D1016);
        rect(x + 2, y + h - 2, w - 3, 1, 0xFF1B2029);
    }

    /** Полоса прокрутки: дорожка и ползунок (доля видимого vis/total, сдвиг off). */
    public static void scrollbar(int x, int y, int w, int h, double off, double vis, double total, boolean hover) {
        rect(x, y, w, h, 0xFF0B0D12);
        if (total <= vis || total <= 0) return;
        int th = Math.max(10, (int) Math.round(h * vis / total));
        int ty = y + (int) Math.round((h - th) * Math.max(0, Math.min(1, off / (total - vis))));
        rect(x, ty, w, th, hover ? 0xFF6F8BFF : 0xFF4A5470);
        rect(x, ty, w, 1, hover ? 0xFF9FB4FF : 0xFF5E6A8A);
    }

    /** Строка «ключ — значение»: ключ слева второстепенным цветом, значение справа. */
    public static void kv(Object fr, String k, String v, int x, int y, int w, int vc) {
        text(fr, k, x, y, DIM);
        text(fr, v, x + w - width(fr, v), y, vc);
    }

    /** Проверка окон: -Dmc189.fitlog=true — писать в журнал каждую обрезанную строку (по разу). */
    private static final java.util.Set<String> FIT_LOG = Boolean.getBoolean("mc189.fitlog") ? new java.util.HashSet<String>() : null;

    /** Вместить строку в ширину: сперва сузить пробелы (U+2009, вдвое уже обычного), не помогло — обрезать с «…». */
    public static String fit(Object fr, String s, int maxW) {
        if (s == null) return "";
        if (width(fr, s) - 1 <= maxW) return s; // −1: за последней буквой пустая точка
        String t = s.replace(' ', '\u2009');
        if (width(fr, t) - 1 <= maxW) return t;
        while (t.length() > 0 && width(fr, t + "…") > maxW) t = t.substring(0, t.length() - 1);
        if (FIT_LOG != null && FIT_LOG.add(s + maxW)) System.out.println("[fit] " + width(fr, s) + " > " + maxW + ": " + s);
        return t + "…";
    }

    /** Предел ужатия надписи: мельче буквы уже не прочесть. */
    private static final double SQUEEZE = 0.7;

    /**
     * Надпись, которая обязана влезть в maxW: не влезает — узкие пробелы, потом буквы мельче (до {@link #SQUEEZE}),
     * и только потом «…». at — где стоять в полосе x…x+w: 0 слева, 0.5 посередине, 1 справа; shadow 0 — без тени.
     */
    public static void line(Object fr, String s, double x, double y, double w, double at, int maxW, int argb, int shadow) {
        if (s == null || s.isEmpty() || maxW <= 0) return;
        String t = width(fr, s) - 1 <= maxW ? s : fit(fr, s.replace(' ', '\u2009'), (int) Math.ceil(maxW / SQUEEZE));
        int tw = width(fr, t);
        if (tw - 1 <= maxW) {
            double tx = x + (w - tw) * at;
            if (shadow != 0) textA(fr, t, tx + 1, y + 1, shadow);
            textA(fr, t, tx, y, argb);
            return;
        }
        double k = maxW / (double) (tw - 1);
        GL11.glPushMatrix();
        GL11.glTranslated(x + (w - tw * k) * at, y + 3.5 * (1 - k), 0); // по середине высоты буквы
        GL11.glScaled(k, k, 1);
        if (shadow != 0) textA(fr, t, 1, 1, shadow);
        textA(fr, t, 0, 0, argb);
        GL11.glPopMatrix();
    }

    /** Заголовок с обрезкой под ширину. */
    public static String fitHeader(Object fr, String s, int maxW) {
        if (s == null) return "";
        if (headerWidth(fr, s) <= maxW) return s;
        String t = s;
        while (t.length() > 0 && headerWidth(fr, t + "…") > maxW) t = t.substring(0, t.length() - 1);
        return t + "…";
    }

    /** Цвет «#RRGGBB» → RGB; не разобрался — def. */
    public static int parseColor(String s, int def) {
        if (s == null) return def;
        String t = s.startsWith("#") ? s.substring(1) : s;
        if (t.length() != 6) return def;
        try {
            return Integer.parseInt(t, 16);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    // ---------- значки окон 8×8 ----------

    public static final String[] ICON_SHIP = {
            "...##...", "..####..", "..#..#..", ".######.", "########", "##.##.##", "#..##..#", "...##..."};
    public static final String[] ICON_STAR = {
            "#..##..#", ".#....#.", "..####..", "#.####.#", "#.####.#", "..####..", ".#....#.", "#..##..#"};
    public static final String[] ICON_PLANET = {
            "..####..", ".#..###.", "#.######", "########", "########", "########", ".######.", "..####.."};
    public static final String[] ICON_STATION = {
            "...##...", ".######.", ".#....#.", "###..###", "###..###", ".#....#.", ".######.", "...##..."};
    public static final String[] ICON_POINT = {
            "...##...", "..####..", ".##..##.", "##....##", "##....##", ".##..##.", "..####..", "...##..."};
    public static final String[] ICON_MODULE = {
            ".#.##.#.", "########", ".#....#.", "##.##.##", "##.##.##", ".#....#.", "########", ".#.##.#."};
    public static final String[] ICON_HANGAR = {
            "...##...", ".######.", "########", "#......#", "#.####.#", "#......#", "#.####.#", "#......#"};

    // навыки (docs/SKILLS.md): общий — шеврон уровня, ветки — меч, бластер, кирка, листок, молот
    public static final String[] ICON_SKILL = {
            "...##...", "..####..", ".##..##.", "##....##", "...##...", "..####..", ".##..##.", "##....##"};
    public static final String[] ICON_SWORD = {
            ".......#", "......##", ".....##.", "#...##..", ".#.##...", "..##....", ".#.#....", "#...#..."};
    public static final String[] ICON_BLASTER = {
            "........", ".######.", "########", "#####...", "##.#....", "##......", "##......", "........"};
    public static final String[] ICON_PICK = {
            ".#####..", "#.....##", "....##.#", "...##..#", "..##....", ".##.....", "##......", "#......."};
    public static final String[] ICON_LEAF = {
            "....####", "..######", ".####.##", ".###.###", "###.####", "##.####.", ".#.###..", "#......."};
    public static final String[] ICON_HAMMER = {
            "#####...", "######..", "#####...", "...##...", "....##..", ".....##.", "......##", ".......#"};

    // HUD от GPT (docs/GPT-MENU.md): сердце, еда, броня, воздух
    public static final String[] ICON_HEART = {
            ".##..##.", "########", "########", "########", ".######.", "..####..", "...##...", "........"};
    public static final String[] ICON_FOOD = {
            "....##..", "...#..#.", "..#....#", ".#....#.", "#.#..#..", ".#.##...", "#.#.....", "##......"};
    public static final String[] ICON_ARMOR = {
            ".##..##.", "########", "########", ".######.", ".######.", ".######.", "..####..", "........"};
    public static final String[] ICON_BUBBLE = {
            "..####..", ".#....#.", "#..#...#", "#.#....#", "#......#", "#......#", ".#....#.", "..####.."};

    /** Значок по имени из JSON окна; неизвестный — точка. */
    public static String[] iconByName(String n) {
        if (n == null) return ICON_POINT;
        switch (n) {
            case "ship": return ICON_SHIP;
            case "star": case "sun": return ICON_STAR;
            case "planet": return ICON_PLANET;
            case "station": return ICON_STATION;
            case "module": return ICON_MODULE;
            case "hangar": return ICON_HANGAR;
            case "route": return ICON_ROUTE;
            case "info": return ICON_INFO;
            case "warp": return ICON_WARP;
            case "auto": return ICON_AUTO;
            case "close": return ICON_CLOSE;
            case "skill": case "skills": case "endurance": case "navigation": return ICON_SKILL;
            case "combat": case "melee": case "sword": return ICON_SWORD;
            case "plasma": case "ship_weapons": case "weapon": case "blaster": return ICON_BLASTER;
            case "mining": case "pick": case "pickaxe": case "hunting": return ICON_PICK;
            case "gathering": case "gather": case "leaf": return ICON_LEAF;
            case "craft": case "crafting": case "engineering": case "gunsmith": case "cooking": case "chemistry": case "hammer": return ICON_HAMMER;
            case "pilot": case "piloting": return ICON_SHIP;
            case "heart": return ICON_HEART;
            case "food": return ICON_FOOD;
            case "armor": return ICON_ARMOR;
            case "bubble": case "air": return ICON_BUBBLE;
            default: return ICON_POINT;
        }
    }

    // ---------- список с выбором колесом ----------

    /** Следующий доступный пункт в сторону dir (±1) по кругу; нет доступных — остаётся sel. */
    public static int step(int sel, int dir, boolean[] on) {
        int n = on.length;
        for (int k = 1; k <= n; k++) {
            int i = ((sel + dir * k) % n + n) % n;
            if (on[i]) return i;
        }
        return sel;
    }

    /** Первый доступный пункт (или 0). */
    public static int first(boolean[] on) {
        for (int i = 0; i < on.length; i++) if (on[i]) return i;
        return 0;
    }

    private Ui() {}
}
