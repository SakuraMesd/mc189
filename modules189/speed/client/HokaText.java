import org.lwjgl.opengl.GL11;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Надписи игры — готовыми списками OpenGL (docs/PERF-189.md «Модуль speed»): строка, которую рисуют второй раз, записывается в список, дальше —
 * один вызов вместо сотни. Обычную строку складываем сами в один кусок ({@link #mesh}: та же раскладка, что у FontRenderer с нашим шрифтом),
 * а с чужими знаками, подчёркнутую и зачёркнутую записывает в список сама игра.
 * Имена 1.8.9: avn FontRenderer (a(String, float, float, int, boolean) — нарисовать; i — где кончили; k — «Юникод»), bfl GlStateManager
 * (i(int) — текстура, c(…) — цвет, G() — забыть цвет, d() — отсев прозрачного).
 */
public final class HokaText {
    private static final class Line {
        int list, tex;
        float end;
        float r, g, b, a;
        long at;
    }

    private static final class Key {
        final avn f;
        final String s;
        final int color;
        final boolean shadow;

        Key(avn f, String s, int color, boolean shadow) {
            this.f = f;
            this.s = s;
            this.color = color;
            this.shadow = shadow;
        }

        @Override
        public int hashCode() {
            return (s.hashCode() * 31 + color) * 2 + (shadow ? 1 : 0);
        }

        @Override
        public boolean equals(Object o) {
            Key k = (Key) o;
            return k.f == f && k.color == color && k.shadow == shadow && k.s.equals(s);
        }
    }

    /** строка длиннее — не из интерфейса */
    private static final int LONG = 400, MOST = 4000;
    /** не рисовали столько — забыть, мс */
    private static final long OLD = 4000;

    private static final Map<Key, Line> lines = new HashMap<Key, Line>();
    private static Field end, blend, smooth, codes, bold;
    /** шрифт загрузчика (Fonts): место знака на атласе, шаг, есть ли он */
    private static short[] ax, ay;
    private static float[] adv;
    private static boolean[] has;
    private static float scale, tw, th;
    private static int cell, cap;
    /** знаки, у которых тень отходит на целую точку, а не на полторы (список из самой игры) */
    private static final String PLAIN = "\u00c0\u00c1\u00c2\u00c8\u00ca\u00cb\u00cd\u00d3\u00d4\u00d5\u00da\u00df\u00e3\u00f5\u011f\u0130\u0131\u0152\u0153\u015e\u015f\u0174\u0175\u017e\u0207\u0000\u0000\u0000\u0000\u0000\u0000\u0000\u0020\u0021\"\u0023\u0024\u0025\u0026\u0027\u0028\u0029\u002a\u002b\u002c\u002d\u002e\u002f\u0030\u0031\u0032\u0033\u0034\u0035\u0036\u0037\u0038\u0039\u003a\u003b\u003c\u003d\u003e\u003f\u0040\u0041\u0042\u0043\u0044\u0045\u0046\u0047\u0048\u0049\u004a\u004b\u004c\u004d\u004e\u004f\u0050\u0051\u0052\u0053\u0054\u0055\u0056\u0057\u0058\u0059\u005a\u005b\\\u005d\u005e\u005f\u0060\u0061\u0062\u0063\u0064\u0065\u0066\u0067\u0068\u0069\u006a\u006b\u006c\u006d\u006e\u006f\u0070\u0071\u0072\u0073\u0074\u0075\u0076\u0077\u0078\u0079\u007a\u007b\u007c\u007d\u007e\u0000\u00c7\u00fc\u00e9\u00e2\u00e4\u00e0\u00e5\u00e7\u00ea\u00eb\u00e8\u00ef\u00ee\u00ec\u00c4\u00c5\u00c9\u00e6\u00c6\u00f4\u00f6\u00f2\u00fb\u00f9\u00ff\u00d6\u00dc\u00f8\u00a3\u00d8\u00d7\u0192\u00e1\u00ed\u00f3\u00fa\u00f1\u00d1\u00aa\u00ba\u00bf\u00ae\u00ac\u00bd\u00bc\u00a1\u00ab\u00bb\u2591\u2592\u2593\u2502\u2524\u2561\u2562\u2556\u2555\u2563\u2551\u2557\u255d\u255c\u255b\u2510\u2514\u2534\u252c\u251c\u2500\u253c\u255e\u255f\u255a\u2554\u2569\u2566\u2560\u2550\u256c\u2567\u2568\u2564\u2565\u2559\u2558\u2552\u2553\u256b\u256a\u2518\u250c\u2588\u2584\u258c\u2590\u2580\u03b1\u03b2\u0393\u03c0\u03a3\u03c3\u03bc\u03c4\u03a6\u0398\u03a9\u03b4\u221e\u2205\u2208\u2229\u2261\u00b1\u2265\u2264\u2320\u2321\u00f7\u2248\u00b0\u2219\u00b7\u221a\u207f\u00b2\u25a0\u0000";
    private static boolean writing, unicode;
    /** основной шрифт игры: у «галактического» свои знаки */
    private static avn main;
    private static Thread gl;
    private static int atlas = -1;
    public static int drawn, kept;
    private static int odd;
    /** сколько строк сложено одним куском — для проверки */
    static int solid;

    /** Раз за запуск модуля; исключение — не та игра, модуль работает без надписей. */
    public static void init() throws Exception {
        end = avn.class.getDeclaredField("i");
        end.setAccessible(true);
        try {
            blend = avn.class.getDeclaredField("blend"); // только OptiFine
            blend.setAccessible(true);
        } catch (NoSuchFieldException e) {
            blend = null;
        }
        Class<?> f = Class.forName("mc189.loader.Fonts");
        smooth = open(f, "smooth");
        ax = (short[]) open(f, "X").get(null);
        ay = (short[]) open(f, "Y").get(null);
        adv = (float[]) open(f, "ADV").get(null);
        has = (boolean[]) open(f, "HAS").get(null);
        codes = open(avn.class, "f");
        bold = blend == null ? null : open(avn.class, "offsetBold");
        gl = null;
    }

    private static Field open(Class<?> c, String n) throws NoSuchFieldException {
        Field f = c.getDeclaredField(n);
        f.setAccessible(true);
        return f;
    }

    /** {x, y, u, v, цвет} по вершинам треугольников; в at — {где кончили, последний цвет}. null — в строке есть что-то не по нашей части. */
    private static float[] mesh(avn f, String s, int color, boolean shadow, float[] at) throws Exception {
        if (atlas <= 0 || f != main || s.indexOf("§m") >= 0 || s.indexOf("§n") >= 0 || s.indexOf("§M") >= 0 || s.indexOf("§N") >= 0) return null;
        if (cell == 0) {
            Class<?> c = Class.forName("mc189.loader.Fonts");
            scale = open(c, "scale").getFloat(null);
            tw = open(c, "texW").getInt(null);
            th = open(c, "texH").getInt(null);
            cap = open(c, "capTop").getInt(null);
            cell = open(c, "cellH").getInt(null);
        }
        if ((color & 0xFC000000) == 0) color |= 0xFF000000;
        int[] table = (int[]) codes.get(f);
        float off = bold == null ? 1 : bold.getFloat(f);
        boolean uni = f.a(); // «Юникод» игра включает сама, когда язык русский: тень и жирный — на полточки
        float[] d = new float[s.length() * (shadow ? 2 : 1) * 2 * 30];
        int n = 0;
        for (int pass = shadow ? 0 : 1; pass < 2; pass++) {
            boolean dark = pass == 0, fat = false, slant = false;
            int base = dark ? (color & 0xFCFCFC) >> 2 | color & 0xFF000000 : color, now = base;
            float x = dark ? 1 : 0, y = x;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '§' && i + 1 < s.length()) {
                    int k = "0123456789abcdefklmnor".indexOf(Character.toLowerCase(s.charAt(++i)));
                    if (k < 16) {
                        fat = slant = false;
                        now = table[(k < 0 ? 15 : k) + (dark ? 16 : 0)] & 0xFFFFFF | base & 0xFF000000;
                    } else if (k == 17) fat = true;
                    else if (k == 20) slant = true;
                    else if (k == 21) {
                        fat = slant = false;
                        now = base;
                    }
                    continue;
                }
                if (!has[c]) return null;
                boolean odd = uni || PLAIN.indexOf(c) < 0;
                float shift = uni || odd && blend != null ? 0.5f : off, back = (c == 0 || odd) && dark ? shift : 0, step = adv[c] * scale;
                if (c != ' ') {
                    n = glyph(d, n, c, x - back, y - back, slant, now);
                    if (fat) n = glyph(d, n, c, x - back + shift, y - back, slant, now);
                }
                if (fat) step += shift;
                x += blend == null ? (int) step : step; // OptiFine считает шаг с дробью, сама игра — целыми точками
            }
            at[0] = x;
            at[1] = Float.intBitsToFloat(now);
        }
        return java.util.Arrays.copyOf(d, n);
    }

    private static int glyph(float[] d, int n, char c, float x, float y, boolean slant, int color) {
        float w = (float) Math.ceil(adv[c]) + 2, u0 = ax[c] / tw, v0 = ay[c] / th, u1 = (ax[c] + w) / tw, v1 = (ay[c] + cell) / th;
        w *= scale;
        y -= cap * scale;
        float h = cell * scale, q = slant ? 1 : 0, rgb = Float.intBitsToFloat(color);
        float[][] p = {{x + q, y, u0, v0}, {x - q, y + h, u0, v1}, {x + w + q, y, u1, v0}, {x + w - q, y + h, u1, v1}};
        for (int i : new int[] {0, 1, 2, 2, 1, 3}) {
            System.arraycopy(p[i], 0, d, n, 4);
            d[n + 4] = rgb;
            n += 5;
        }
        return n;
    }

    private static void color(int c) {
        GL11.glColor4f((c >> 16 & 255) / 255f, (c >> 8 & 255) / 255f, (c & 255) / 255f, (c >>> 24) / 255f);
    }

    /** Нарисовать строку; null — пусть рисует игра. */
    public static Integer draw(Object self, String s, float x, float y, int c, boolean shadow) throws Exception {
        if (writing || s == null || s.isEmpty() || s.length() > LONG) return null;
        if (gl == null) gl = Thread.currentThread();
        if (gl != Thread.currentThread() || s.indexOf("§k") >= 0 || s.indexOf("§K") >= 0) return null; // §k мельтешит — каждый раз другая
        avn f = (avn) self;
        if (blend != null && blend.getBoolean(f)) return null;
        Key k = new Key(f, s, c, shadow);
        Line l = lines.get(k);
        long now = System.currentTimeMillis();
        if (l == null) {
            if (lines.size() < MOST) {
                l = new Line();
                l.at = now;
                lines.put(k, l);
            }
            return null; // первый раз: может, она больше не повторится (координаты, тающий чат)
        }
        l.at = now;
        if (l.list == 0 && !write(f, s, c, shadow, l)) return null;
        bfl.d();
        bfl.i(l.tex);
        GL11.glTranslatef(x, y, 0);
        GL11.glCallList(l.list);
        GL11.glTranslatef(-x, -y, 0);
        bfl.c(l.r, l.g, l.b, l.a); // игра должна помнить цвет, который оставил список
        kept++;
        return (int) (x + (shadow ? 1 : 0) + l.end);
    }

    private static void put(float[] d, float x, float y) {
        int was = 0;
        for (int i = 0; i < d.length; i += 5) {
            int c = Float.floatToRawIntBits(d[i + 4]);
            if (i == 0 || c != was) color(was = c);
            GL11.glTexCoord2f(d[i + 2], d[i + 3]);
            GL11.glVertex3f(d[i] + x, d[i + 1] + y, 0);
        }
    }

    private static boolean write(avn f, String s, int c, boolean shadow, Line l) throws Exception {
        if (GL11.glGetInteger(GL11.GL_LIST_INDEX) != 0) return false; // кто-то уже записывает свой список
        int list = GL11.glGenLists(1);
        if (list == 0) return false;
        bfl.d();
        bfl.i(0); // чтобы привязка текстуры и цвет попали в список, даже если сейчас стоят такие же
        bfl.G();
        boolean sm = smooth.getBoolean(null), ok = false;
        smooth.setBoolean(null, false); // фильтр у текстуры уже стоит — его поставил первый показ строки
        writing = true;
        GL11.glNewList(list, GL11.GL_COMPILE);
        try {
            f.a(s, 0f, 0f, c, shadow);
            l.end = end.getFloat(f);
            ok = true;
        } finally {
            GL11.glEndList();
            writing = false;
            smooth.setBoolean(null, sm);
        }
        // то же одним куском — если сошлось, где строка кончается: раскладка у OptiFine и у самой игры разная, и это её проверка
        float[] at = new float[2], d = mesh(f, s, c, shadow, at);
        if (d != null && Math.abs(at[0] - l.end) > 0.01f) {
            if (odd++ < 5) System.err.println("[speed] надпись «" + s + "»: ширина " + at[0] + " вместо " + l.end + " — рисую как игра");
            d = null;
        }
        if (d != null) {
            GL11.glNewList(list, GL11.GL_COMPILE);
            GL11.glBegin(GL11.GL_TRIANGLES);
            put(d, 0, 0);
            GL11.glEnd();
            int last = Float.floatToRawIntBits(at[1]);
            color(last);
            GL11.glEndList();
            l.tex = atlas;
            l.r = (last >> 16 & 255) / 255f;
            l.g = (last >> 8 & 255) / 255f;
            l.b = (last & 255) / 255f;
            l.a = (last >>> 24) / 255f;
            // запись выше поменяла только память игры о текстуре и цвете, а не сами текстуру и цвет — выровнять
            bfl.i(0);
            bfl.i(atlas);
            bfl.G();
            bfl.c(l.r, l.g, l.b, l.a);
            l.list = list;
            drawn++;
            solid++;
            return true;
        }
        // список сам ставит текстуру и цвет — так узнаём, какие
        GL11.glPushMatrix();
        GL11.glScalef(0, 0, 0);
        GL11.glCallList(list);
        GL11.glPopMatrix();
        l.tex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        java.nio.FloatBuffer q = org.lwjgl.BufferUtils.createFloatBuffer(16);
        GL11.glGetFloat(GL11.GL_CURRENT_COLOR, q);
        l.r = q.get(0);
        l.g = q.get(1);
        l.b = q.get(2);
        l.a = q.get(3);
        l.list = list;
        drawn++;
        return ok;
    }

    /** Раз в тик: забыть ненужное; сменился шрифт (набор ресурсов, «Юникод») — забыть всё. */
    public static void tick() throws Exception {
        ave mc = ave.A();
        if (mc == null || mc.k == null) return;
        bmk q = mc.P().b(new jy("textures/font/mc189_font.png"));
        font(mc.k, q == null ? -1 : q.b());
        signsTick(mc);
        long now = System.currentTimeMillis();
        for (Iterator<Line> i = lines.values().iterator(); i.hasNext(); ) {
            Line l = i.next();
            if (now - l.at < (l.list == 0 ? 500 : OLD)) continue;
            if (l.list != 0) GL11.glDeleteLists(l.list, 1);
            i.remove();
        }
    }

    /** Основной шрифт и текстура его атласа. */
    public static void font(Object f, int tex) {
        if (tex == atlas && f == main && main.a() == unicode) return;
        clear();
        main = (avn) f;
        atlas = tex;
        unicode = main.a();
    }

    // ---------- таблички 26.3 (Mc189Sign): раз в тик — где стоят и как повёрнуты, текст — одним списком на табличку ----------

    private static final class Sign {
        String[] text;
        int list, state = -1;
        double x, y, z;
        float ang, up, out, scale;
        boolean near;
    }

    private static final Map<Long, Sign> signs = new HashMap<Long, Sign>();
    private static java.lang.reflect.Method kind;
    private static Map<Long, String[]> texts;

    @SuppressWarnings("unchecked")
    public static void signsInit(Class<?> sign) throws Exception {
        kind = sign.getDeclaredMethod("type", afh.class);
        kind.setAccessible(true);
        texts = (Map<Long, String[]>) open(sign, "TEXT").get(null);
    }

    private static void forget(Sign s) {
        if (s.list > 0) GL11.glDeleteLists(s.list, 1);
    }

    private static void signsTick(ave mc) throws Exception {
        if (texts == null || mc.f == null || mc.h == null) return;
        for (Iterator<Map.Entry<Long, Sign>> i = signs.entrySet().iterator(); i.hasNext(); ) {
            Map.Entry<Long, Sign> e = i.next();
            if (texts.containsKey(e.getKey())) continue;
            forget(e.getValue());
            i.remove();
        }
        for (Map.Entry<Long, String[]> e : texts.entrySet()) {
            Sign s = signs.get(e.getKey());
            if (s == null) signs.put(e.getKey(), s = new Sign());
            cj pos = cj.a(e.getKey().longValue());
            s.x = pos.n() + 0.5;
            s.y = pos.o();
            s.z = pos.p() + 0.5;
            double dx = s.x - mc.h.s, dy = s.y - mc.h.t, dz = s.z - mc.h.u;
            s.near = dx * dx + dy * dy + dz * dz < 50 * 50;
            if (!s.near) continue;
            alz st = mc.f.p(pos);
            afh b = st.c();
            int t = (Integer) kind.invoke(null, b), m = t < 0 ? 0 : b.c(st);
            if (s.text != e.getValue()) { // новый текст — новый список
                forget(s);
                s.list = 0;
                s.text = e.getValue();
            }
            if (t < 0) {
                s.near = false;
                continue;
            }
            int state = t << 4 | m;
            if (state == s.state) continue;
            s.state = state;
            s.scale = 0.015625f * 0.6666667f * (t == 1 || t == 3 ? 0.85f : 1);
            s.up = (t == 0 ? 13.333f : t == 2 ? 8.333f : 4.5f) / 16f;
            s.out = (t == 0 ? 8.667f : t == 2 ? 1.667f : 9f) / 16f - 0.5f + 0.008f;
            s.ang = t == 0 ? -m * 22.5f : t == 1 ? -((m + 2) / 4 % 4) * 90f : m == 2 ? -180f : m == 4 ? -90f : m == 5 ? -270f : 0f;
        }
    }

    /** Вместо Mc189Sign.render; false — пусть рисует загрузчик. */
    public static boolean signs(double[] cam) throws Exception {
        if (texts == null || atlas <= 0 || main == null) return false;
        boolean begun = false;
        for (Sign s : signs.values()) {
            if (!s.near || s.text == null) continue;
            double dx = s.x - cam[0], dy = s.y - cam[1], dz = s.z - cam[2];
            if (dx * dx + dy * dy + dz * dz > 48 * 48) continue;
            // текст только с лица: со спины его закрывает доска
            double a = Math.toRadians(s.ang);
            if (dx * Math.sin(a) + dz * Math.cos(a) > 0.6) continue;
            if (s.list == 0 && !signList(s)) return false;
            if (s.list == -1) continue;
            if (!begun) {
                bfl.d();
                bfl.i(atlas);
                bfl.a(false);
                begun = true;
            }
            GL11.glPushMatrix();
            GL11.glTranslated(dx, dy, dz);
            GL11.glRotatef(s.ang, 0, 1, 0);
            GL11.glTranslatef(0, s.up, s.out);
            GL11.glScalef(s.scale, -s.scale, s.scale);
            GL11.glNormal3f(0, 0, -s.scale);
            if (s.list > 0) GL11.glCallList(s.list);
            else {
                for (int i = 0; i < 4; i++) if (s.text[i] != null && !s.text[i].isEmpty()) main.a(s.text[i], -main.a(s.text[i]) / 2, i * 10 - 20, 0);
                bfl.i(atlas);
            }
            GL11.glPopMatrix();
        }
        if (begun) {
            bfl.a(true);
            bfl.G();
            bfl.c(1f, 1f, 1f, 1f);
        }
        return true;
    }

    private static boolean signList(Sign s) throws Exception {
        float[][] d = new float[4][];
        int n = 0;
        for (int i = 0; i < 4; i++) {
            if (s.text[i] == null || s.text[i].isEmpty()) continue;
            d[i] = mesh(main, s.text[i], 0, false, new float[2]);
            if (d[i] == null) { // чужие знаки или подчёркнуто — эту табличку строками, как обычный текст
                s.list = -2;
                return true;
            }
            n += d[i].length;
        }
        if (n == 0) {
            s.list = -1; // пустая
            return true;
        }
        if (GL11.glGetInteger(GL11.GL_LIST_INDEX) != 0) return false;
        int l = GL11.glGenLists(1);
        if (l == 0) return false;
        GL11.glNewList(l, GL11.GL_COMPILE);
        GL11.glBegin(GL11.GL_TRIANGLES);
        for (int i = 0; i < 4; i++) if (d[i] != null) put(d[i], -main.a(s.text[i]) / 2, i * 10 - 20);
        GL11.glEnd();
        GL11.glEndList();
        s.list = l;
        return true;
    }

    public static void clear() {
        for (Sign s : signs.values()) forget(s);
        signs.clear();
        for (Line l : lines.values()) if (l.list != 0) GL11.glDeleteLists(l.list, 1);
        lines.clear();
    }

    public static int size() {
        return lines.size();
    }

    private HokaText() {}
}
