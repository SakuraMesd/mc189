package mc189.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

/**
 * Меню выбора режима (docs/MODES-MENU.md): сервер шлёт MC189|Modes (JSON: заголовок, кредиты, онлайн, режимы),
 * окно рисуется картинками из атласа loader/res/mc189_gui/modes_atlas.png (tools/cut_menu_atlas.py), клик по
 * режиму уходит серверу MC189|ModesC (id режима). Новое сообщение при открытом окне — обновить (онлайн).
 */
final class ModeSelect implements Window {
    static final ModeSelect INSTANCE = new ModeSelect();
    static final Charset UTF8 = Charset.forName("UTF-8");

    static final class Mode {
        String id = "", name = "", icon = "soon", badge = "", badgeText = "", desc = "";
        int color = -1, online = -1;
        boolean locked;
    }

    String title = "Выбор режима";
    long currency = -1;
    int online = -1;
    final List<Mode> modes = new ArrayList<Mode>();

    // ---------- атлас ----------

    static final String ATLAS = "/mc189_gui/modes_atlas";
    static int tex = -1, texW = 1, texH = 1;
    static boolean texFailed;
    static final Map<String, int[]> SPR = new HashMap<String, int[]>();
    static Method gsBind;

    static boolean atlas() {
        if (tex >= 0) return true;
        if (texFailed) return false;
        try {
            SPR.clear();
            InputStream lst = ModeSelect.class.getResourceAsStream(ATLAS + ".txt");
            BufferedReader r = new BufferedReader(new InputStreamReader(lst, UTF8));
            for (String l; (l = r.readLine()) != null; ) {
                String[] p = l.trim().split("\\s+");
                if (p.length == 5) SPR.put(p[0], new int[] {Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]), Integer.parseInt(p[4])});
            }
            r.close();
            BufferedImage img = ImageIO.read(ModeSelect.class.getResourceAsStream(ATLAS + ".png"));
            texW = img.getWidth();
            texH = img.getHeight();
            int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            tex = HoloText.upload(img, true);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev); // upload привязал мимо кэша GlStateManager — вернуть как было
            return true;
        } catch (Throwable t) {
            texFailed = true;
            Screens.warn("атлас меню режимов", t);
            return false;
        }
    }

    /** Привязать атлас через кэш GlStateManager (bfl.i): иначе шрифт игры решит, что его текстура ещё привязана. */
    static void bind() {
        try {
            if (gsBind == null) {
                gsBind = Class.forName("bfl", false, net.minecraft.launchwrapper.Launch.classLoader).getDeclaredMethod("i", int.class);
                gsBind.setAccessible(true);
            }
            gsBind.invoke(null, tex);
        } catch (Throwable t) {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        }
    }

    static boolean has(String n) {
        return SPR.containsKey(n);
    }

    /** Кусок атласа (точки атласа sx,sy,sw,sh) в прямоугольник экрана. */
    static void quad(double sx, double sy, double sw, double sh, double x, double y, double w, double h) {
        if (w <= 0 || h <= 0) return;
        double u0 = sx / texW, v0 = sy / texH, u1 = (sx + sw) / texW, v1 = (sy + sh) / texH;
        GL11.glTexCoord2d(u0, v0);
        GL11.glVertex2d(x, y);
        GL11.glTexCoord2d(u0, v1);
        GL11.glVertex2d(x, y + h);
        GL11.glTexCoord2d(u1, v1);
        GL11.glVertex2d(x + w, y + h);
        GL11.glTexCoord2d(u1, v0);
        GL11.glVertex2d(x + w, y);
    }

    static void begin(float r, float g, float b, float a) {
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        bind();
        GL11.glColor4f(r, g, b, a);
        GL11.glBegin(GL11.GL_QUADS);
    }

    /** Картинка целиком. */
    static void spr(String n, double x, double y, double w, double h, float a) {
        tinted(n, x, y, w, h, 1f, 1f, 1f, a);
    }

    static void tinted(String n, double x, double y, double w, double h, float r, float g, float b, float a) {
        int[] s = SPR.get(n);
        if (s == null || a <= 0) return;
        begin(r, g, b, a);
        quad(s[0], s[1], s[2], s[3], x, y, w, h);
        GL11.glEnd();
    }

    /**
     * Девять частей: углы как есть (cx, cy точек атласа → dx, dy на экране), края и середина тянутся.
     * Полоска (cy = 0) — тянется только по ширине; столбик (cx = 0) — только по высоте.
     */
    static void nine(String n, double x, double y, double w, double h, int cx, int cy, double dx, double dy, float a) {
        nine(n, x, y, w, h, cx, cy, dx, dy, a, true);
    }

    static void nine(String n, double x, double y, double w, double h, int cx, int cy, double dx, double dy, float a, boolean center) {
        int[] s = SPR.get(n);
        if (s == null || a <= 0) return;
        dx = Math.min(dx, w / 2);
        dy = Math.min(dy, h / 2);
        double[] sxs = {s[0], s[0] + cx, s[0] + s[2] - cx, s[0] + s[2]};
        double[] sys = {s[1], s[1] + cy, s[1] + s[3] - cy, s[1] + s[3]};
        double[] xs = {x, x + dx, x + w - dx, x + w};
        double[] ys = {y, y + dy, y + h - dy, y + h};
        begin(1f, 1f, 1f, a);
        for (int j = 0; j < 3; j++)
            for (int i = 0; i < 3; i++)
                if (center || i != 1 || j != 1) quad(sxs[i], sys[j], sxs[i + 1] - sxs[i], sys[j + 1] - sys[j], xs[i], ys[j], xs[i + 1] - xs[i], ys[j + 1] - ys[j]);
        GL11.glEnd();
    }

    /** Полоска (кнопка, заголовок, ярлык): концы по cap точек атласа, высота — как у картинки в масштабе h. */
    static void strip(String n, double x, double y, double w, double h, int cap, float a) {
        int[] s = SPR.get(n);
        if (s == null) return;
        double d = cap * h / s[3];
        nine(n, x, y, w, h, cap, 0, d, 0, a);
    }

    /** Вертикальный градиент (ARGB сверху и снизу). */
    static void vgrad(double x, double y, double w, double h, int top, int bot) {
        Ui.flat();
        GL11.glBegin(GL11.GL_QUADS);
        Ui.color(top);
        GL11.glVertex2d(x, y);
        Ui.color(bot);
        GL11.glVertex2d(x, y + h);
        GL11.glVertex2d(x + w, y + h);
        Ui.color(top);
        GL11.glVertex2d(x + w, y);
        GL11.glEnd();
    }

    /** Середина окна: тёмно-синий градиент и мелкие мерцающие звёзды (растянутые звёзды картинки вышли бы кляксами). */
    static void sky(double x, double y, double w, double h, double t, float a) {
        int al = (int) (255 * a);
        vgrad(x, y, w, h, al << 24 | 0x0B1A5A, al << 24 | 0x060C2E);
        long seed = 1189;
        for (int i = 0; i < 46; i++) {
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            double sx = ((seed >>> 33) % 10000) / 10000.0, sy = ((seed >>> 13) % 10000) / 10000.0;
            int big = (int) ((seed >>> 50) % 5) == 0 ? 2 : 1;
            double tw = 0.45 + 0.55 * Math.abs(Math.sin(t * (0.6 + (i % 7) * 0.17) + i));
            int sa = (int) (al * tw * (big == 2 ? 0.9 : 0.6));
            Ui.rect(Math.floor(x + 3 + sx * (w - 6)), Math.floor(y + 3 + sy * (h - 6)), big, big, sa << 24 | (i % 3 == 0 ? 0x8ADEFF : 0xFFFFFF));
        }
    }

    static double[] fit(String n, double bw, double bh) {
        int[] s = SPR.get(n);
        if (s == null) return new double[] {bw, bh};
        double k = Math.min(bw / s[2], bh / s[3]);
        return new double[] {s[2] * k, s[3] * k};
    }

    // ---------- данные ----------

    static void onPayload(byte[] d) {
        try {
            JsonObject o = new JsonParser().parse(new String(d, UTF8)).getAsJsonObject();
            ModeSelect m = INSTANCE;
            if (o.has("close")) {
                Screens.close(m);
                return;
            }
            m.load(o);
            Dual.warm(); // режим на 1.21.11 могут выбрать — пусть готовится заранее (docs/DUAL.md)
            if (Screens.current == m) return; // уже открыто — только обновили
            if (Screens.otherScreen()) return; // чат, инвентарь… — не перебиваем
            m.opened();
            Screens.open(m);
        } catch (Throwable t) {
            Screens.warn("меню режимов", t);
        }
    }

    void opened() {
        openedAt = System.currentTimeMillis();
        lastFrame = 0;
        scroll = scrollTo = 0;
        shake = -1;
        dragThumb = false;
    }

    void load(JsonObject o) {
        // сначала всё разобрать, потом подменить: ошибка в середине не оставит окно полупустым
        String nt = str(o, "title", "Выбор режима");
        long nc = o.has("currency") ? o.get("currency").getAsLong() : -1;
        int no = o.has("online") ? o.get("online").getAsInt() : -1;
        List<Mode> list = new ArrayList<Mode>();
        JsonArray a = o.has("modes") ? o.getAsJsonArray("modes") : new JsonArray();
        for (JsonElement e : a) {
            if (!e.isJsonObject()) continue;
            JsonObject j = e.getAsJsonObject();
            Mode m = new Mode();
            m.id = str(j, "id", "");
            m.name = str(j, "name", m.id);
            m.icon = str(j, "icon", "soon");
            m.badge = str(j, "badge", "");
            m.badgeText = str(j, "badge_text", "");
            m.desc = str(j, "desc", "");
            m.color = j.has("color") ? Ui.parseColor(str(j, "color", ""), -1) : -1;
            m.online = j.has("online") ? j.get("online").getAsInt() : -1;
            m.locked = j.has("locked") && j.get("locked").getAsBoolean();
            list.add(m);
        }
        title = nt;
        currency = nc;
        online = no;
        modes.clear();
        modes.addAll(list);
    }

    static String str(JsonObject o, String k, String def) {
        JsonElement e = o.get(k);
        return e == null || e.isJsonNull() ? def : e.getAsString();
    }

    void choose(Mode m) {
        if (Screens.headless) {
            if (Screens.sink != null) Screens.sink.add(m.id.getBytes(UTF8));
        } else {
            try {
                Object hnd = Tall.session == null ? null : Tall.session.get();
                if (hnd != null) Tall.sendBytes(hnd, "MC189|ModesC", m.id.getBytes(UTF8));
            } catch (Throwable t) {
                System.err.println("[modes] отправка: " + t);
            }
        }
        Screens.close(this);
    }

    // ---------- раскладка ----------

    static final int CW = 80, CH = 96, GAP = 9, PAD = 20, TOP = 46, FOOT = 60, SB = 12;
    int w, h, sc = 1, W, H;
    int px, py, pw, ph, gx, gy, gw, gh, cols, contentH;
    int bx, by, bw = 84, bh = 22;
    int tx0, ty0, tw0, th0; // полоса прокрутки
    Object fr;
    int mx, my;
    long openedAt, lastFrame, shakeAt;
    int shake = -1;
    double scroll, scrollTo;
    boolean dragThumb;
    int dragY0;
    double dragS0;

    public void size(int w, int h) {
        this.w = w;
        this.h = h;
        sc = Ui.windowScale(h);
        W = w / sc;
        H = h / sc;
    }

    void layout() {
        cols = Math.max(2, Math.min(5, (W - 2 * PAD - SB - 24 + GAP) / (CW + GAP)));
        cols = Math.min(cols, Math.max(3, modes.size())); // мало режимов — окно уже
        int rows = Math.max(1, (modes.size() + cols - 1) / cols);
        contentH = rows * (CH + GAP) - GAP;
        gw = cols * (CW + GAP) - GAP;
        // видно столько, сколько влезает по высоте (не меньше ряда); остальное — прокруткой
        gh = Math.min(contentH, Math.max(CH, H - 28 - TOP - FOOT));
        pw = gw + 2 * PAD + SB;
        ph = TOP + gh + FOOT;
        px = (W - pw) / 2;
        py = Math.max(14, (H - ph) / 2 + 4);
        gx = px + PAD;
        gy = py + TOP;
        bx = px + (pw - bw) / 2;
        by = py + ph - bh - 12;
        tx0 = gx + gw + 6;
        ty0 = gy;
        tw0 = 6;
        th0 = gh;
        scrollTo = clampScroll(scrollTo);
        scroll = clampScroll(scroll);
    }

    double maxScroll() {
        return Math.max(0, contentH - gh);
    }

    double clampScroll(double s) {
        return Math.max(0, Math.min(maxScroll(), s));
    }

    int[] cardPos(int i) {
        return new int[] {gx + (i % cols) * (CW + GAP), gy + (i / cols) * (CH + GAP) - (int) Math.round(scroll)};
    }

    /** Режим под мышью (в пределах видимой части сетки) или −1. */
    int cardAt(int x, int y) {
        if (x < gx || x >= gx + gw || y < gy || y >= gy + gh) return -1;
        for (int i = 0; i < modes.size(); i++) {
            int[] p = cardPos(i);
            if (x >= p[0] && x < p[0] + CW && y >= p[1] && y < p[1] + CH) return i;
        }
        return -1;
    }

    boolean overClose(int x, int y) {
        return x >= bx && x < bx + bw && y >= by && y < by + bh;
    }

    /** Сдвиг окна вниз при открытии (выезжает 0.22 с): рисование, наведение и клики — с ним. */
    int slide(long now) {
        return Math.round((1 - ease((now - openedAt) / 1000.0 / 0.22)) * 10);
    }

    static float ease(double t) {
        t = Math.max(0, Math.min(1, t));
        return (float) (1 - Math.pow(1 - t, 3));
    }

    // ---------- рисование ----------

    public void draw(int pmx, int pmy, float pt) {
        GL11.glPushMatrix();
        try {
            fr = Screens.font();
            if (!atlas()) {
                Screens.close(this);
                return;
            }
            long now = System.currentTimeMillis();
            double dt = lastFrame == 0 ? 0 : Math.min(0.1, (now - lastFrame) / 1000.0);
            lastFrame = now;
            double t = (now - openedAt) / 1000.0;
            mx = pmx / sc;
            my = pmy / sc;
            layout();
            scroll += (scrollTo - scroll) * Math.min(1, dt * 14);
            if (Math.abs(scrollTo - scroll) < 0.05) scroll = scrollTo;
            GL11.glScalef(sc, sc, 1);
            float k = ease(t / 0.22);
            int slide = slide(now);
            GL11.glTranslatef(0, slide, 0);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

            // окно и заголовок
            sky(px + 8, py + 8, pw - 16, ph - 16, t, k);
            nine("window", px, py, pw, ph, 16, 16, 12, 12, k, false);
            String head = title.toUpperCase(java.util.Locale.ROOT);
            int hw = Ui.headerWidth(fr, head);
            int plW = Math.max(160, (int) (hw * 1.5) + 56), plH = 28, plX = px + (pw - plW) / 2, plY = py - 12;
            strip("title", plX, plY, plW, plH, 22, k);
            GL11.glPushMatrix();
            try {
                GL11.glTranslated(plX + plW / 2.0, plY + plH / 2.0, 0);
                GL11.glScalef(1.5f, 1.5f, 1);
                shadowHeader(head, -hw / 2.0, -4, 0xFFFFFF);
            } finally {
                GL11.glPopMatrix();
            }
            // онлайн слева, кредиты справа
            if (online >= 0) {
                spr("ic_online", px + PAD, py + 22, 8, 8.4, k);
                shadowText(online + " в игре", px + PAD + 11, py + 22, 0xBFD8FF);
            }
            if (currency >= 0) {
                String c = String.valueOf(currency);
                int cw = Ui.width(fr, c);
                int ix = px + pw - PAD - SB - 10;
                spr("ic_currency", ix, py + 19, 10, 12, k);
                shadowText(c, ix - 4 - cw, py + 21, 0xFFFFFF);
            }

            // карточки (обрезка по видимой части сетки)
            int hover = dragThumb ? -1 : cardAt(mx, my - slide);
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
            GL11.glScissor((gx - 6) * sc, h - (gy + gh + 4 + slide) * sc, (gw + 12) * sc, (gh + 16) * sc);
            for (int i = 0; i < modes.size(); i++) {
                int[] p = cardPos(i);
                if (p[1] + CH < gy - 8 || p[1] > gy + gh + 8) continue;
                float ki = ease((t - 0.06 - i * 0.04) / 0.28);
                if (ki <= 0) continue;
                double ox = 0;
                if (i == shake) {
                    double st = (now - shakeAt) / 1000.0;
                    if (st < 0.35) ox = Math.sin(st * 60) * 3 * (1 - st / 0.35);
                    else shake = -1;
                }
                card(modes.get(i), p[0] + ox, p[1] + (1 - ki) * 10 - (i == hover && !modes.get(i).locked ? 2 : 0), ki * k, i == hover, t);
            }
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            // край прокрутки: карточки уходят под окно плавно
            if (scroll > 0.5) vgrad(gx - 6, gy - 12, gw + 12, 12, (int) (255 * k) << 24 | 0x0A1856, 0x000A1856);
            if (scroll < maxScroll() - 0.5) vgrad(gx - 6, gy + gh - 8, gw + 12, 12, 0x00081040, (int) (255 * k) << 24 | 0x081040);

            // прокрутка
            if (maxScroll() > 0) {
                nine("scroll_track", tx0, ty0, tw0, th0, 0, 8, 0, 4, k);
                double size = Math.max(18, (double) gh * gh / contentH);
                double ty = ty0 + (th0 - size) * scroll / maxScroll();
                nine("scroll_thumb", tx0, ty, tw0, size, 0, 8, 0, 4, k);
            }

            // описание и «Закрыть»
            String desc = hover >= 0 ? modes.get(hover).desc : "";
            if (hover >= 0 && modes.get(hover).locked && desc.isEmpty()) desc = "Скоро";
            if (desc.isEmpty()) desc = modes.isEmpty() ? "Режимов пока нет" : "Выбери режим";
            desc = Ui.fit(fr, desc, pw - 2 * PAD);
            shadowText(desc, px + (pw - Ui.width(fr, desc)) / 2.0, by - 16, hover >= 0 ? 0xDCE8FF : 0x8FA6D8);
            boolean ch = overClose(mx, my - slide);
            strip("button_red", bx, by - (ch ? 1 : 0), bw, bh, 20, k);
            if (ch) {
                Ui.flat();
                Ui.rect(bx + 4, by + 3 - 1, bw - 8, bh - 8, 0x22FFFFFF);
            }
            String cl = "Закрыть";
            shadowText(cl, bx + (bw - Ui.width(fr, cl)) / 2.0, by + (bh - 8) / 2.0 - (ch ? 1 : 0) - 1, 0xFFFFFF);
        } catch (Throwable e) {
            Screens.warn("меню режимов", e);
        } finally {
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glColor4f(1, 1, 1, 1);
            GL11.glPopMatrix();
        }
    }

    void card(Mode m, double x, double y, float a, boolean hov, double t) throws Exception {
        String base = m.locked ? "card_locked" : hov ? "card_hover" : "card";
        spr(base, x, y, CW, CH, a);
        // цвет режима — лёгкой подсветкой верхней части
        if (m.color >= 0 && !m.locked) {
            Ui.flat();
            int al = (int) ((hov ? 0x46 : 0x30) * a);
            Ui.rect(x + 5, y + 5, CW - 10, CH * 0.78 - 7, al << 24 | (m.color & 0xFFFFFF));
        }
        // значок
        String ic = has(m.icon) ? m.icon : "soon";
        double[] s = fit(ic, CW * 0.66, CH * 0.5);
        double bob = hov && !m.locked ? Math.sin(t * 5) * 1.6 : 0;
        double grow = hov && !m.locked ? 1.08 : 1;
        double iw = s[0] * grow, ih = s[1] * grow;
        double icx = x + CW / 2.0, icy = y + CH * 0.42 + bob;
        float g = m.locked ? 0.5f : 1f;
        tinted(ic, icx - iw / 2, icy - ih / 2, iw, ih, g, g, m.locked ? 0.58f : 1f, a * (m.locked ? 0.8f : 1f));
        // название в нижней полосе
        int na = Math.max(4, Math.min(255, (int) (a * 255))) << 24;
        Ui.line(fr, m.name, x, y + CH * 0.855 - 1, CW, 0.5, CW - 12, na | (m.locked ? 0x9AA3B8 : 0xFFFFFF), na | 0x0A1238);
        // онлайн в правом верхнем углу
        if (m.online >= 0 && !m.locked) {
            String o = String.valueOf(m.online);
            int ow = Ui.width(fr, o);
            double ox = x + CW - 7 - ow;
            spr("ic_online", ox - 8, y + 7, 6, 6.3, a);
            shadowTextA(o, ox, y + 6, 0xE8F0FF, a);
        }
        // ярлык «Новинка» / «Популярно» / событие
        if (!m.badge.isEmpty() && has("badge_" + m.badge)) {
            String bt = m.badgeText.isEmpty() ? defaultBadge(m.badge) : m.badgeText;
            bt = Ui.fit(fr, bt, CW + 8);
            int bw = Ui.width(fr, bt) + 18;
            strip("badge_" + m.badge, x - 4, y - 9, bw, 14, 26, a); // над карточкой: не закрывает онлайн
            shadowTextA(bt, x + 2, y - 6, 0xFFFFFF, a);
        }
    }

    static String defaultBadge(String b) {
        return b.equals("new") ? "Новинка" : b.equals("popular") ? "Популярно" : b.equals("event") ? "Событие" : b;
    }

    void shadowText(String s, double x, double y, int rgb) throws Exception {
        Ui.text(fr, s, x + 1, y + 1, 0x0A1238);
        Ui.text(fr, s, x, y, rgb);
    }

    void shadowTextA(String s, double x, double y, int rgb, float a) throws Exception {
        int al = Math.max(4, Math.min(255, (int) (a * 255)));
        Ui.textA(fr, s, x + 1, y + 1, al << 24 | 0x0A1238);
        Ui.textA(fr, s, x, y, al << 24 | rgb);
    }

    void shadowHeader(String s, double x, double y, int rgb) throws Exception {
        Ui.header(fr, s, x + 1, y + 1, 0x0A1238);
        Ui.header(fr, s, x, y, rgb);
    }

    // ---------- ввод ----------

    public void click(int pmx, int pmy, int btn) {
        if (btn != 0) return;
        layout();
        int x = pmx / sc, y = pmy / sc - slide(System.currentTimeMillis());
        if (overClose(x, y)) {
            Screens.close(this);
            return;
        }
        if (maxScroll() > 0 && x >= tx0 - 3 && x < tx0 + tw0 + 3 && y >= ty0 && y < ty0 + th0) {
            double size = Math.max(18, (double) gh * gh / contentH);
            double top = ty0 + (th0 - size) * scroll / maxScroll();
            if (y < top || y > top + size) scrollTo = scroll = clampScroll((y - ty0 - size / 2) / (th0 - size) * maxScroll());
            dragThumb = true;
            dragY0 = y;
            dragS0 = scroll;
            return;
        }
        int i = cardAt(x, y);
        if (i < 0) return;
        Mode m = modes.get(i);
        if (m.locked) {
            shake = i;
            shakeAt = System.currentTimeMillis();
            return;
        }
        choose(m);
    }

    public void drag(int pmx, int pmy) {
        if (!dragThumb || maxScroll() <= 0) return;
        double size = Math.max(18, (double) gh * gh / contentH);
        double s = dragS0 + (pmy / sc - dragY0) * maxScroll() / Math.max(1, th0 - size);
        scroll = scrollTo = clampScroll(s);
    }

    public void release(int pmx, int pmy) {
        dragThumb = false;
    }

    public void wheel(int pmx, int pmy, int d) {
        scrollTo = clampScroll(scrollTo - Math.signum(d) * (CH + GAP) * 0.6);
    }

    public void key(char c, int code) {
        if (code == Keyboard.KEY_ESCAPE) Screens.close(this);
    }

    public void close() {
        dragThumb = false;
    }

    public String id() {
        return "modes";
    }
}
