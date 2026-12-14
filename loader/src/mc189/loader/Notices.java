package mc189.loader;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Оповещения справа сверху (MC189|Toast {kind, title, text}) — выезжают, висят и пропадают сами; и панель раунда
 * «Хамелеона» посередине сверху (MC189|Round, раз в секунду): фаза, часы, сколько прячущихся. docs/CHAMELEON-MODE.md.
 */
public final class Notices {
    static final Charset UTF8 = Charset.forName("UTF-8");
    static final int MAX = 5, W = 168;
    static final double IN = 0.28, OUT = 0.45;

    static final class N {
        String kind = "info", title = "", text = "";
        long at;
        double life = 6, y = Double.NaN;
        int times = 1;
        /** идёт работа неизвестной длины: крутится и висит, пока её не уберут (busy) */
        boolean busy;
        List<String> lines, heads;
        Object font;
    }

    static final List<N> list = new ArrayList<N>();

    static void onPayload(byte[] d) {
        try {
            JsonObject o = new JsonParser().parse(new String(d, UTF8)).getAsJsonObject();
            add(ModeSelect.str(o, "kind", "info"), ModeSelect.str(o, "title", ""), ModeSelect.str(o, "text", ""));
        } catch (Throwable t) {
            System.err.println("[toast] " + t);
        }
    }

    static synchronized void add(String kind, String title, String text) {
        long now = System.currentTimeMillis();
        // то же самое ещё раз — не копить столбик, а продлить («×2»)
        for (N n : list)
            if (n.title.equals(title) && n.text.equals(text) && now - n.at < (n.life - OUT) * 1000) {
                n.times++;
                n.at = now - (long) (IN * 1000);
                return;
            }
        N n = new N();
        n.kind = kind;
        n.title = title;
        n.text = text;
        n.at = now;
        n.life = 4.5 + Math.min(4, (title.length() + text.length()) * 0.045);
        list.add(n);
        while (list.size() > MAX) list.remove(list.get(0).busy ? 1 : 0);
    }

    /** Каждый кадр: режим готовится — держать крутящееся уведомление с этим текстом; text == null — убрать. */
    static synchronized void busy(String title, String text) {
        N n = null;
        for (N x : list) if (x.busy && x.life == Double.MAX_VALUE) n = x;
        long now = System.currentTimeMillis();
        if (text == null) {
            if (n != null) n.life = (now - n.at) / 1000.0 + OUT; // уезжает
            return;
        }
        if (n == null) {
            n = new N();
            n.busy = true;
            n.life = Double.MAX_VALUE;
            n.at = now;
            list.add(0, n);
        }
        if (!title.equals(n.title) || !text.equals(n.text)) {
            n.title = title;
            n.text = text;
            n.lines = null; // перенести строки заново
        }
    }

    /** Кольцо из восьми точек: бежит по кругу без конца. */
    static void spinner(double cx, double cy, int c, double t, double alpha) {
        Ui.flat();
        for (int i = 0; i < 8; i++) {
            double an = Math.PI * 2 * i / 8, p = ((i / 8.0 - t * 1.1) % 1 + 1) % 1, k = p * p;
            Ui.rect(cx + Math.sin(an) * 7 - 1.5, cy - Math.cos(an) * 7 - 1.5, 3, 3, Look.a(Look.mix(c, 0xFFFFFF, 0.5 * k), alpha * (0.2 + 0.8 * k)));
        }
    }

    static synchronized void reset() {
        list.clear();
        round = null;
    }

    static double ease(double t) {
        t = Math.max(0, Math.min(1, t));
        return 1 - Math.pow(1 - t, 3);
    }

    static long lastFrame;

    /** Оповещения; W0 — ширина экрана в единицах интерфейса. */
    static synchronized void drawList(Object fr, double W0, long now) throws Exception {
        double dt = lastFrame == 0 ? 0 : Math.min(0.1, (now - lastFrame) / 1000.0);
        lastFrame = now;
        double y = 6;
        for (Iterator<N> it = list.iterator(); it.hasNext(); ) {
            N n = it.next();
            double t = (now - n.at) / 1000.0;
            if (t >= n.life) {
                it.remove();
                continue;
            }
            if (n.lines == null || n.font != fr) {
                n.font = fr;
                n.lines = n.text.isEmpty() ? new ArrayList<String>() : Ui.wrap(fr, n.text, W - 38);
                n.heads = Ui.wrap(fr, n.title, W - 48);
            }
            int rows = n.heads.size() + n.lines.size();
            double h = Math.max(29, 11 + rows * 10 + (n.lines.isEmpty() ? 2 : 4));
            if (Double.isNaN(n.y)) n.y = y;
            n.y += (y - n.y) * Math.min(1, dt * 14);
            double in = ease(t / IN), out = ease((t - (n.life - OUT)) / OUT), alpha = Math.min(in, 1 - out);
            double x = W0 - W - 6 + (1 - in) * (W + 10) + out * 40;
            int c = Look.color(n.kind);
            Look.box(x, n.y, W, h, Look.mix(Look.TOP, c, 0.16), Look.mix(Look.BOT, c, 0.06), Look.mix(Look.EDGE, c, 0.75), 0.95 * alpha);
            if (n.busy) spinner(x + 15.5, n.y + h / 2, c, t, alpha);
            else Look.tile(n.kind, x + 6, n.y + (h - 19) / 2, alpha);
            double ty = n.y + 7 + (n.lines.isEmpty() ? (h - 14 - n.heads.size() * 10) / 2 : 0);
            for (String l : n.heads) {
                Look.text(fr, l, x + 31, ty, Look.mix(c, 0xFFFFFF, 0.45), alpha);
                ty += 10;
            }
            if (n.times > 1) {
                String k = "×" + n.times;
                Look.text(fr, k, x + W - 7 - Ui.width(fr, k), n.y + 7, Look.DIM, alpha);
            }
            ty += 1;
            for (String l : n.lines) {
                Look.text(fr, l, x + 31, ty, 0xDCE6FF, alpha);
                ty += 10;
            }
            // сколько ещё висеть
            Ui.flat();
            if (!n.busy) Ui.rect(x + 4, n.y + h - 4, (W - 8) * Math.max(0, 1 - t / n.life), 1, Look.a(c, 0.9 * alpha));
            y += (h + 4) * (1 - out * 0.999);
        }
    }

    // ---------- панель раунда ----------

    static volatile JsonObject round;
    static volatile long roundAt;
    static String lastState = "";
    static long stateAt;

    static void onRound(byte[] d) {
        try {
            round = new JsonParser().parse(new String(d, UTF8)).getAsJsonObject();
            roundAt = System.currentTimeMillis();
        } catch (Throwable t) {
            System.err.println("[round] " + t);
        }
    }

    static int num(JsonObject o, String k) {
        return o.has(k) ? o.get(k).getAsInt() : 0;
    }

    static void drawRound(Object fr, double W0, long now) throws Exception {
        JsonObject o = round;
        if (o == null || now - roundAt > 4000) return;
        String st = ModeSelect.str(o, "state", "");
        if (st.isEmpty()) return;
        if (!st.equals(lastState)) {
            lastState = st;
            stateAt = now;
        }
        double in = ease((now - stateAt) / 350.0), cx = W0 / 2, w = 150, h = 34, y = 4 - (1 - in) * 10;
        int left = num(o, "left"), total = Math.max(1, num(o, "total"));
        String role = ModeSelect.str(o, "role", "");
        if (st.equals("lobby") || st.equals("wait") || st.equals("busy")) {
            int n = num(o, "n"), need = num(o, "need");
            String t = st.equals("lobby") ? "Выбери режим: компас, ПКМ" : st.equals("busy") ? "Карта занята, ждём" : "Ждём игроков: " + n + " из " + need;
            String head = st.equals("lobby") ? "Хамелеон" : ModeSelect.str(o, "mode", "");
            w = Math.max(120, Ui.width(fr, t) + 24);
            Look.box(cx - w / 2, y, w, 29, Look.TOP, Look.BOT, Look.EDGE, 0.9 * in);
            Look.center(fr, head, cx, y + 5, Look.GOLD, in);
            Look.center(fr, t, cx, y + 15, 0xFFFFFF, in);
            if (st.equals("wait")) {
                Ui.flat();
                Look.bar(cx - w / 2 + 4, y + 25, w - 8, 2, n / (double) Math.max(1, need), 0x58D86A, in);
            }
            return;
        }
        boolean huntersWon = "hunters".equals(ModeSelect.str(o, "won", ""));
        String kind = st.equals("hunt") ? "hunter" : st.equals("prep") ? "hider" : st.equals("end") ? huntersWon ? "hunter" : "hider" : "info";
        String head = st.equals("start") ? "До начала" : st.equals("prep") ? (role.equals("hunter") ? "Прячущиеся маскируются" : "Прячься и маскируйся")
                : st.equals("hunt") ? (role.equals("hider") ? "Охота: не шевелись" : "Охота") : huntersWon ? "Охотники победили" : "Прячущиеся победили";
        int c = Look.color(kind);
        boolean dots = st.equals("prep") || st.equals("hunt") || st.equals("end");
        int hiders = num(o, "hiders"), caught = num(o, "caught"), all = Math.min(16, hiders + caught);
        h = dots && all > 0 ? 42 : 34;
        w = Math.max(w, Math.max(Ui.width(fr, head) + 60, all * 8 + 24));
        Look.box(cx - w / 2, y, w, h, Look.mix(Look.TOP, c, 0.2), Look.mix(Look.BOT, c, 0.08), Look.mix(Look.EDGE, c, 0.75), 0.92 * in);
        if (!role.isEmpty() && !role.equals("watch")) Look.tile(role, cx - w / 2 + 6, y + 7, in);
        Look.center(fr, head, cx, y + 5, Look.mix(c, 0xFFFFFF, 0.5), in);
        // часы крупно; последние 10 секунд — пульс и красный
        boolean hot = !st.equals("end") && left >= 0 && left <= 10;
        String clock = (left / 60) + ":" + (left % 60 < 10 ? "0" : "") + left % 60;
        double k = 1.6 + (hot ? 0.25 * Math.max(0, 1 - (now - roundAt) / 450.0) : 0);
        GL11.glPushMatrix();
        GL11.glTranslated(cx, y + 22, 0);
        GL11.glScaled(k, k, 1);
        Look.center(fr, clock, 0, -4, hot ? 0xFF6A5E : 0xFFFFFF, in);
        GL11.glPopMatrix();
        Ui.flat();
        if (h > 34) {
            // прячущиеся: зелёные — на свободе, тёмные — пойманы
            double dx = cx - (all * 8 - 2) / 2.0;
            for (int i = 0; i < all; i++) {
                boolean free = i < hiders;
                Ui.rect(dx + i * 8, y + 31, 6, 5, Look.a(0x050A24, in));
                Ui.rect(dx + i * 8 + 1, y + 32, 4, 3, Look.a(free ? 0x3FDC97 : 0x4A2430, in));
            }
        }
        Look.bar(cx - w / 2 + 4, y + h - 4, w - 8, 2, left / (double) total, c, in);
    }

    // ---------- кадр ----------

    static boolean warned;

    /** Поверх игры (Ships.crosshair — вызывается из renderGameOverlay). */
    public static void draw() {
        if (Cam.paint || list.isEmpty() && round == null) return; // в раскраске рисует она сама: иначе попали бы в пипетку
        Ships.ensure();
        if (Ships.failed) return;
        int w = Display.getWidth(), h = Display.getHeight();
        if (w <= 0 || h <= 0) return;
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            Object fr = Ships.fFont.get(Ships.mc());
            Ships.begin2d(w, h);
            try {
                draw2d(fr, w, h);
            } finally {
                Ships.end2d();
                Ships.restoreGs(prevTex);
            }
        } catch (Throwable t) {
            if (!warned) {
                warned = true;
                System.err.println("[toast] " + t);
                t.printStackTrace();
            }
        }
    }

    static void draw2d(Object fr, int w, int h) throws Exception {
        int sc = Ui.windowScale(h);
        long now = System.currentTimeMillis();
        GL11.glScalef(sc, sc, 1);
        Ui.flat();
        if (Arena.on) drawRound(fr, w / (double) sc, now);
        drawList(fr, w / (double) sc, now);
    }

    private Notices() {}
}
