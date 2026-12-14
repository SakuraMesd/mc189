package mc189.launcher;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * Оформление jar-лаунчера — то же, что у основного лаунчера Cadance (launcher-tauri/ui/style.css): цвета, шрифт Monocraft
 * (OFL, res/fonts), картинки (res/img), ступенчатые «пиксельные» углы, рамки .box, панель «девятью кусками», надписи
 * пиксельными буквами на кнопках-картинках. Все размеры — в пикселях CSS (окно 1180×664, как у Cadance).
 */
final class Look {
    // :root из style.css
    static final Color NAVY = new Color(0x070d2c), PANEL = new Color(0x0a184e), SHEET = new Color(0x08123e);
    static final Color EDGE = new Color(0x3a80ff), EDGE_DIM = new Color(0x1c3a96), SEL = new Color(0x1848e2);
    static final Color ACCENT = new Color(0x8adeff), INK = new Color(0x081442), TEXT = new Color(0xe2ecff), MUTED = new Color(0x96ace2), WARN = new Color(0xffc478), OK = new Color(0x90ee90);
    static final Color VEIL = rgba(0x070d2c, .93);

    static Font regular, bold;
    static BufferedImage bg, logo, play, panel, navOn, icHome, icProfile, icSettings, wMin, wClose, srvOdyssey, srvNebula, srvOutpost;
    static boolean loaded;

    static synchronized void load() {
        if (loaded) return;
        loaded = true;
        regular = font("fonts/Monocraft.ttf", new Font(Font.MONOSPACED, Font.PLAIN, 14));
        bold = font("fonts/Monocraft-Bold.ttf", new Font(Font.MONOSPACED, Font.BOLD, 14));
        bg = img("img/bg.png");
        logo = img("img/logo.png");
        play = img("img/play.png");
        panel = img("img/panel.png");
        navOn = img("img/nav_on.png");
        icHome = img("img/ic_home.png");
        icProfile = img("img/ic_profile.png");
        icSettings = img("img/ic_settings.png");
        wMin = img("img/w_min.png");
        wClose = img("img/w_close.png");
        srvOdyssey = img("img/servers/odyssey.png");
        srvNebula = img("img/servers/nebula.png");
        srvOutpost = img("img/servers/outpost.png");
    }

    static Font font(String path, Font fallback) {
        try (InputStream in = Look.class.getResourceAsStream("/res/" + path)) {
            Font f = Font.createFont(Font.TRUETYPE_FONT, in);
            GraphicsEnvironment.getLocalGraphicsEnvironment().registerFont(f);
            return f;
        } catch (Exception e) {
            return fallback;
        }
    }

    static BufferedImage img(String path) {
        try (InputStream in = Look.class.getResourceAsStream("/res/" + path)) {
            if (in == null) return null;
            BufferedImage src = ImageIO.read(in);
            if (src == null) return null;
            // одинаковый формат (ARGB с готовой альфой) — быстрее рисуется и масштабируется
            BufferedImage o = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB_PRE);
            Graphics2D g = o.createGraphics();
            g.drawImage(src, 0, 0, null);
            g.dispose();
            return o;
        } catch (Exception e) {
            return null;
        }
    }

    static Font f(float size) {
        return regular.deriveFont(size);
    }

    static Font b(float size) {
        return bold.deriveFont(size);
    }

    static Color rgba(int rgb, double a) {
        return new Color((rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255, (int) Math.round(a * 255));
    }

    static Color hex(int rgb) {
        return new Color(rgb);
    }

    /** Сглаживание текста как у WebView2: на Windows — субпиксельное (ClearType), иначе обычное. */
    static void hints(Graphics2D g) {
        boolean win = Install.OS == Install.Os.WINDOWS;
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, win ? RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB : RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    }

    // ---------- ступенчатые углы (clip-path у .px/.box) ----------

    /** Прямоугольник со ступенчатыми углами: ступенька s (две ступеньки на угол, как polygon в style.css). */
    static Shape step(double x, double y, double w, double h, double s) {
        Path2D.Double p = new Path2D.Double();
        double r = x + w, b = y + h;
        p.moveTo(x, y + 2 * s);
        p.lineTo(x + s, y + 2 * s);
        p.lineTo(x + s, y + s);
        p.lineTo(x + 2 * s, y + s);
        p.lineTo(x + 2 * s, y);
        p.lineTo(r - 2 * s, y);
        p.lineTo(r - 2 * s, y + s);
        p.lineTo(r - s, y + s);
        p.lineTo(r - s, y + 2 * s);
        p.lineTo(r, y + 2 * s);
        p.lineTo(r, b - 2 * s);
        p.lineTo(r - s, b - 2 * s);
        p.lineTo(r - s, b - s);
        p.lineTo(r - 2 * s, b - s);
        p.lineTo(r - 2 * s, b);
        p.lineTo(x + 2 * s, b);
        p.lineTo(x + 2 * s, b - s);
        p.lineTo(x + s, b - s);
        p.lineTo(x + s, b - 2 * s);
        p.lineTo(x, b - 2 * s);
        p.closePath();
        return p;
    }

    /** .box: рамка цвета e толщиной b и заливка f; углы — ступеньки s (у заливки тоже). */
    static void box(Graphics2D g, double x, double y, double w, double h, double s, double b, Paint e, Paint f) {
        Object aa = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
        g.setPaint(e);
        g.fill(step(x, y, w, h, s));
        g.setPaint(f);
        // у заливки (.box::before) ступенька всегда 4 px: style.css задаёт --s: 4px прямо псевдоэлементу
        g.fill(step(x + b, y + b, w - 2 * b, h - 2 * b, 4));
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, aa);
    }

    /** linear-gradient(<deg>, …) для прямоугольника — как в CSS (линия градиента проходит через центр, длина — до углов). */
    static Paint linear(double deg, double x, double y, double w, double h, float[] at, Color[] cs) {
        double a = Math.toRadians(deg), dx = Math.sin(a), dy = -Math.cos(a);
        double len = Math.abs(w * dx) + Math.abs(h * dy), cx = x + w / 2, cy = y + h / 2;
        Point2D p0 = new Point2D.Double(cx - dx * len / 2, cy - dy * len / 2), p1 = new Point2D.Double(cx + dx * len / 2, cy + dy * len / 2);
        if (p0.distance(p1) < 1e-3) return cs[0];
        Object[] pm = premul(at, cs);
        at = (float[]) pm[0];
        cs = (Color[]) pm[1];
        return new LinearGradientPaint(p0, p1, at, cs, MultipleGradientPaint.CycleMethod.NO_CYCLE, MultipleGradientPaint.ColorSpaceType.SRGB, new AffineTransform());
    }

    /** CSS смешивает цвета градиента с готовой альфой (premultiplied): при разной прозрачности — разбить на частые остановки. */
    static Object[] premul(float[] at, Color[] cs) {
        boolean same = true;
        for (Color c : cs) same &= c.getAlpha() == cs[0].getAlpha();
        if (same) return new Object[] {at, cs};
        int n = 48;
        float[] a2 = new float[n + 1];
        Color[] c2 = new Color[n + 1];
        for (int i = 0; i <= n; i++) {
            float t = at[0] + (at[at.length - 1] - at[0]) * i / n;
            int k = 0;
            while (k < at.length - 2 && t > at[k + 1]) k++;
            float u = at[k + 1] == at[k] ? 0 : Math.max(0, Math.min(1, (t - at[k]) / (at[k + 1] - at[k])));
            Color p = cs[k], q = cs[k + 1];
            double pa = p.getAlpha() / 255.0, qa = q.getAlpha() / 255.0, al = pa + (qa - pa) * u;
            double r = (p.getRed() * pa + (q.getRed() * qa - p.getRed() * pa) * u), g = (p.getGreen() * pa + (q.getGreen() * qa - p.getGreen() * pa) * u), b = (p.getBlue() * pa + (q.getBlue() * qa - p.getBlue() * pa) * u);
            c2[i] = al <= 0 ? new Color(0, 0, 0, 0) : new Color(cl(r / al), cl(g / al), cl(b / al), cl(al * 255));
            a2[i] = i == 0 ? t : Math.max(t, a2[i - 1] + 1e-5f);
        }
        return new Object[] {a2, c2};
    }

    /** radial-gradient(ellipse at px% py%, …) с размером farthest-corner — как в CSS. */
    static Paint radial(double x, double y, double w, double h, double px, double py, float[] at, Color[] cs) {
        Object[] pm = premul(at, cs);
        at = (float[]) pm[0];
        cs = (Color[]) pm[1];
        double cx = x + w * px, cy = y + h * py;
        double rx = Math.max(w * px, w - w * px) * Math.sqrt(2), ry = Math.max(h * py, h - h * py) * Math.sqrt(2);
        AffineTransform t = new AffineTransform();
        t.translate(cx, cy);
        t.scale(1, ry / rx);
        return new RadialGradientPaint(new Point2D.Double(0, 0), (float) rx, new Point2D.Double(0, 0), at, cs, MultipleGradientPaint.CycleMethod.NO_CYCLE, MultipleGradientPaint.ColorSpaceType.SRGB, t);
    }

    // ---------- текст ----------

    /** Высота «ascent» Monocraft — 0.8889 em (ascent+descent = 1 em, как у текста в Chrome). */
    static final double ASC = 0.888888;

    /** Надпись: top — верх строки текста (как Range.getBoundingClientRect в Chrome), x — левый край. */
    static void text(Graphics2D g, String s, Font f, Paint c, double x, double top) {
        g.setFont(f);
        g.setPaint(c);
        // как Chrome: ascent округляется до пикселя, базовая линия — тоже
        g.drawString(s, (float) x, (float) Math.round(top + Math.round(f.getSize2D() * ASC)));
    }

    static double width(Font f, String s) {
        return f.getStringBounds(s, new java.awt.font.FontRenderContext(null, true, true)).getWidth();
    }

    /** Надпись по центру ширины w. */
    static void center(Graphics2D g, String s, Font f, Paint c, double x, double w, double top) {
        text(g, s, f, c, x + (w - width(f, s)) / 2, top);
    }

    /** Надпись с обрезкой «…», если не влезает в max. */
    static String ellipsis(Font f, String s, double max) {
        if (width(f, s) <= max) return s;
        while (s.length() > 0 && width(f, s + "…") > max) s = s.substring(0, s.length() - 1);
        return s + "…";
    }

    /** Перенос по словам в ширину max. */
    static java.util.List<String> wrap(Font f, String s, double max) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        for (String para : s.split("\n")) {
            String line = "";
            for (String w : para.split(" ")) {
                String t = line.isEmpty() ? w : line + " " + w;
                if (width(f, t) <= max || line.isEmpty()) line = t;
                else {
                    out.add(line);
                    line = w;
                }
            }
            out.add(line);
        }
        return out;
    }

    // ---------- надписи пиксельными буквами (mcWord из app.js) ----------

    static final Map<Character, String[]> MC = new HashMap<Character, String[]>();

    static {
        String[][] g = {
            {"И", "#...#", "#...#", "#..##", "#.#.#", "##..#", "#...#", "#...#"},
            {"Г", "#####", "#....", "#....", "#....", "#....", "#....", "#...."},
            {"Р", "####.", "#...#", "#...#", "####.", "#....", "#....", "#...."},
            {"А", ".###.", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"},
            {"Т", "#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."},
            {"Ь", "#....", "#....", "#....", "####.", "#...#", "#...#", "####."},
            {"В", "####.", "#...#", "#...#", "####.", "#...#", "#...#", "####."},
            {"О", ".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."},
            {"Й", "..#..", ".....", "#...#", "#..##", "#.#.#", "##..#", "#...#"},
            {"З", ".###.", "#...#", "....#", "..##.", "....#", "#...#", ".###."},
            {"Е", "#####", "#....", "#....", "####.", "#....", "#....", "#####"},
            {"С", ".####", "#....", "#....", "#....", "#....", "#....", ".####"},
            {"Х", "#...#", "#...#", ".#.#.", "..#..", ".#.#.", "#...#", "#...#"},
            {"Н", "#...#", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"},
            {"Я", ".####", "#...#", "#...#", ".####", "..#.#", ".#..#", "#...#"},
        };
        for (String[] r : g) {
            String[] rows = new String[7];
            System.arraycopy(r, 1, rows, 0, 7);
            MC.put(r[0].charAt(0), rows);
        }
    }

    static final int BOLD = 2;

    static int mcWidth(String word, int px) {
        return (word.length() * (5 + BOLD) - 1) * px;
    }

    /** Слово жирными буквами 5×7 (как §l в игре), тень — на точку вправо-вниз; (x, y) — левый верх букв. */
    static void mcWord(Graphics2D g, String word, double px, Color color, Color shadow, double x, double y) {
        Object aa = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int x0 = 0;
        for (int i = 0; i < word.length(); i++) {
            String[] gl = MC.get(word.charAt(i));
            if (gl != null)
                for (int sh = 1; sh >= 0; sh--) {
                    g.setColor(sh == 1 ? shadow : color);
                    for (int yy = 0; yy < 7; yy++)
                        for (int xx = 0; xx < 5; xx++)
                            if (gl[yy].charAt(xx) == '#')
                                for (int k = 0; k < BOLD; k++)
                                    g.fill(new java.awt.geom.Rectangle2D.Double(x + (x0 + xx + k + sh) * px, y + (yy + sh) * px, px, px));
                }
            x0 += 5 + BOLD;
        }
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, aa);
    }

    // ---------- картинки ----------

    /** Кэш уменьшенных картинок: качественное уменьшение (по половинке за шаг), как у браузера. */
    static final Map<String, BufferedImage> SCALED = new HashMap<String, BufferedImage>();

    static double scaleOf(Graphics2D g) {
        AffineTransform t = g.getTransform();
        return Math.max(1, Math.abs(t.getScaleX()));
    }

    static synchronized BufferedImage scaled(BufferedImage src, int w, int h) {
        if (src == null || w <= 0 || h <= 0) return null;
        if (src.getWidth() == w && src.getHeight() == h) return src;
        String k = System.identityHashCode(src) + ":" + w + "x" + h;
        BufferedImage c = SCALED.get(k);
        if (c != null) return c;
        BufferedImage cur = src;
        int cw = src.getWidth(), ch = src.getHeight();
        do {
            if (cw > w) cw = Math.max(w, cw / 2);
            else cw = w;
            if (ch > h) ch = Math.max(h, ch / 2);
            else ch = h;
            BufferedImage n = new BufferedImage(cw, ch, BufferedImage.TYPE_INT_ARGB_PRE);
            Graphics2D g = n.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(cur, 0, 0, cw, ch, null);
            g.dispose();
            cur = n;
        } while (cw != w || ch != h);
        if (SCALED.size() > 200) SCALED.clear();
        SCALED.put(k, cur);
        return cur;
    }

    /** Картинка в прямоугольник (растянуть), с учётом масштаба экрана (HiDPI). */
    static void image(Graphics2D g, BufferedImage img, double x, double y, double w, double h) {
        if (img == null) return;
        double s = scaleOf(g);
        BufferedImage sc = scaled(img, (int) Math.round(w * s), (int) Math.round(h * s));
        AffineTransform t = g.getTransform();
        g.translate(x, y);
        g.scale(w / sc.getWidth(), h / sc.getHeight());
        g.drawImage(sc, 0, 0, null);
        g.setTransform(t);
    }

    /** object-fit: cover; object-position: px% py%. */
    static void cover(Graphics2D g, BufferedImage img, double x, double y, double w, double h, double px, double py) {
        if (img == null) return;
        double k = Math.max(w / img.getWidth(), h / img.getHeight());
        double iw = img.getWidth() * k, ih = img.getHeight() * k;
        Shape clip = g.getClip();
        g.clip(new java.awt.geom.Rectangle2D.Double(x, y, w, h));
        image(g, img, x + (w - iw) * px, y + (h - ih) * py, iw, ih);
        g.setClip(clip);
    }

    /** CSS filter: brightness(b) saturate(s) — новая картинка. */
    static BufferedImage filter(BufferedImage src, double bright, double sat) {
        int w = src.getWidth(), h = src.getHeight();
        int[] p = src.getRGB(0, 0, w, h, null, 0, w);
        // матрица saturate из спецификации Filter Effects
        double s = sat;
        double[] m = {
            0.213 + 0.787 * s, 0.715 - 0.715 * s, 0.072 - 0.072 * s,
            0.213 - 0.213 * s, 0.715 + 0.285 * s, 0.072 - 0.072 * s,
            0.213 - 0.213 * s, 0.715 - 0.715 * s, 0.072 + 0.928 * s};
        for (int i = 0; i < p.length; i++) {
            int a = p[i] >>> 24, r = (p[i] >> 16) & 255, gg = (p[i] >> 8) & 255, b = p[i] & 255;
            double nr = (m[0] * r + m[1] * gg + m[2] * b) * bright, ng = (m[3] * r + m[4] * gg + m[5] * b) * bright, nb = (m[6] * r + m[7] * gg + m[8] * b) * bright;
            p[i] = a << 24 | cl(nr) << 16 | cl(ng) << 8 | cl(nb);
        }
        BufferedImage o = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        o.setRGB(0, 0, w, h, p, 0, w);
        BufferedImage pre = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB_PRE);
        Graphics2D g = pre.createGraphics();
        g.drawImage(o, 0, 0, null);
        g.dispose();
        return pre;
    }

    static int cl(double v) {
        return v <= 0 ? 0 : v >= 255 ? 255 : (int) Math.round(v);
    }

    /** border-image: url(img) slice fill / border stretch — панель «девятью кусками» (углы не тянутся). */
    static void nine(Graphics2D g, BufferedImage img, int slice, int border, int x, int y, int w, int h) {
        if (img == null) return;
        double s = scaleOf(g);
        String k = "nine:" + System.identityHashCode(img) + ":" + w + "x" + h + "@" + s;
        BufferedImage c;
        synchronized (Look.class) {
            c = SCALED.get(k);
        }
        if (c == null) {
            int W = (int) Math.round(w * s), H = (int) Math.round(h * s), B = (int) Math.round(border * s);
            double f = (double) B / slice;
            // картинку целиком уменьшить так, чтобы срез стал ровно рамкой: углы — без растяжения
            BufferedImage half = scaled(img, (int) Math.round(img.getWidth() * f), (int) Math.round(img.getHeight() * f));
            int iw = half.getWidth(), ih = half.getHeight();
            c = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB_PRE);
            Graphics2D q = c.createGraphics();
            q.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            int[] sx = {0, B, iw - B, iw}, sy = {0, B, ih - B, ih}, dx = {0, B, W - B, W}, dy = {0, B, H - B, H};
            for (int i = 0; i < 3; i++)
                for (int j = 0; j < 3; j++)
                    q.drawImage(half, dx[i], dy[j], dx[i + 1], dy[j + 1], sx[i], sy[j], sx[i + 1], sy[j + 1], null);
            q.dispose();
            synchronized (Look.class) {
                SCALED.put(k, c);
            }
        }
        AffineTransform t = g.getTransform();
        g.translate(x, y);
        g.scale((double) w / c.getWidth(), (double) h / c.getHeight());
        g.drawImage(c, 0, 0, null);
        g.setTransform(t);
    }

    /** filter: drop-shadow(dx dy blur color) — размытая тень по альфе картинки (картинка уже нужного размера). */
    static BufferedImage shadow(BufferedImage src, double blur, Color col, int pad) {
        int w = src.getWidth() + 2 * pad, h = src.getHeight() + 2 * pad;
        float[] a = new float[w * h];
        for (int y = 0; y < src.getHeight(); y++)
            for (int x = 0; x < src.getWidth(); x++) a[(y + pad) * w + x + pad] = (src.getRGB(x, y) >>> 24) / 255f;
        // гаусс (σ = blur/2) — тремя проходами «коробкой» по каждой оси
        double sigma = blur / 2;
        int r = (int) Math.round((Math.sqrt(12 * sigma * sigma / 3 + 1) - 1) / 2);
        for (int pass = 0; pass < 3 && r > 0; pass++) {
            a = boxBlur(a, w, h, r, true);
            a = boxBlur(a, w, h, r, false);
        }
        BufferedImage o = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int rgb = col.getRGB() & 0xFFFFFF;
        double ca = col.getAlpha() / 255.0;
        for (int i = 0; i < a.length; i++) o.setRGB(i % w, i / w, (cl(a[i] * ca * 255) << 24) | rgb);
        return o;
    }

    static float[] boxBlur(float[] a, int w, int h, int r, boolean horiz) {
        float[] o = new float[a.length];
        int n = horiz ? w : h, m = horiz ? h : w;
        float k = 1f / (2 * r + 1);
        for (int j = 0; j < m; j++) {
            float sum = 0;
            for (int i = -r; i <= r; i++) sum += get(a, w, h, horiz, i, j);
            for (int i = 0; i < n; i++) {
                if (horiz) o[j * w + i] = sum * k;
                else o[i * w + j] = sum * k;
                sum += get(a, w, h, horiz, i + r + 1, j) - get(a, w, h, horiz, i - r, j);
            }
        }
        return o;
    }

    static float get(float[] a, int w, int h, boolean horiz, int i, int j) {
        if (horiz) return i < 0 || i >= w ? 0 : a[j * w + i];
        return i < 0 || i >= h ? 0 : a[i * w + j];
    }

    private Look() {}
}
