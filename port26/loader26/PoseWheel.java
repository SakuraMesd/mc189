package honoka.loader26;

import java.lang.reflect.Field;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Круглое меню поз «Хамелеона» — перенос PoseWheel 1.8.9 (Pose.java): пока держат X. Куда от середины отведена мышь —
 * та поза; отпустил X или кликнул — выбрал (Pose.choose). В 26.4.1 это не экран, а слой поверх игры: бегать, прыгать
 * и приседать можно как без меню (в 1.8.9 для этого клавиши держал Mc189Pose.keys). Мышь водит курсор меню, а не
 * голову (вставка chamUiTurn → {@link #turn}), клик не уходит в игру (chamUiClick → {@link #button}).
 */
final class PoseWheel {
    private PoseWheel() {}

    static volatile boolean open;
    /** курсор меню — от середины экрана, в пикселях окна */
    static double cx, cy;
    /** наведено: 1..4, 0 — ничего */
    static int hover;
    static long openedAt, lastFrame;
    /** плавное выделение секторов */
    static final double[] lit = new double[5];
    static int w = 1, h = 1, sc = 2;

    /** X в игре: открыть — только в мини-игре. */
    static void openByKey() {
        if (!Arena.on && !Channels.arena) return;
        open = true;
        cx = cy = 0;
        hover = 0;
        java.util.Arrays.fill(lit, 0);
        openedAt = System.currentTimeMillis();
        lastFrame = 0;
    }

    static void close() {
        open = false;
    }

    /** Поза в сторону точки (от середины, пиксели): вверх — 1, вправо — 2, вниз — 3, влево — 4; у самой середины — 0. */
    static int at(double dx, double dy, int sc) {
        if (Math.hypot(dx, dy) < 12 * sc) return 0;
        double deg = Math.toDegrees(Math.atan2(dx, -dy));
        return (int) (((deg + 360 + 45) % 360) / 90) + 1;
    }

    /** Выбрать то, на что навели, и закрыть. */
    static void finish() {
        if (!open) return;
        open = false;
        if (hover > 0) Pose.choose(hover);
    }

    static Field fDX, fDY;

    /** Начало MouseHandler.turnPlayer: меню открыто — движение мыши водит его курсор; true — голову не крутить. */
    static boolean turn(MouseHandler m) throws ReflectiveOperationException {
        if (!open) return false;
        if (fDX == null) {
            Field a = MouseHandler.class.getDeclaredField("accumulatedDX"), b = MouseHandler.class.getDeclaredField("accumulatedDY");
            a.setAccessible(true);
            b.setAccessible(true);
            fDY = b;
            fDX = a;
        }
        cx += fDX.getDouble(m);
        cy += fDY.getDouble(m);
        fDX.setDouble(m, 0);
        fDY.setDouble(m, 0);
        double r = Math.min(w, h) * 0.5, d = Math.hypot(cx, cy);
        if (d > r) {
            cx *= r / d;
            cy *= r / d;
        }
        return true;
    }

    /** Начало MouseHandler.onButton: меню открыто — нажатие выбирает (левая — наведённую позу, другие — ничего). */
    static boolean button(int btn, int action) {
        if (!open) return false;
        if (action == 1) {
            hover = btn == 0 ? at(cx, cy, sc) : 0;
            finish();
        }
        return true;
    }

    /** Каждый кадр (Channels.hud): отпустил X — выбрал; открылся экран игры (чат, пауза) — закрыть без выбора. */
    static void draw(GuiGraphicsExtractor g) {
        if (!open) return;
        var mc = Minecraft.getInstance();
        if (mc.gui.screen() != null || mc.player == null) {
            open = false;
            return;
        }
        hover = at(cx, cy, sc);
        if (!com.mojang.blaze3d.platform.InputConstants.isKeyDown(com.mojang.blaze3d.platform.InputConstants.KEY_X)) { // X (скан-код SDL) отпустили — выбрал то, на что навёл
            finish();
            return;
        }
        var win = mc.getWindow();
        Gfx gx = new Gfx(g, true);
        try {
            frame(win.getWidth(), win.getHeight(), System.currentTimeMillis(), false);
        } catch (Exception e) {
            Log.often("pose-wheel", "[pose] меню: " + e);
        } finally {
            gx.end();
        }
    }

    /** Кусок кольца с переливом: in — цвет у середины, out — у края (GL_TRIANGLE_STRIP 1.8.9). */
    static void ring(double x, double y, double r0, double r1, double from, double to, int in, int out) {
        int n = 32;
        double[] a = new double[(n + 1) * 2], b = new double[(n + 1) * 2];
        for (int i = 0; i <= n; i++) {
            double t = Math.toRadians(from + (to - from) * i / n);
            a[2 * i] = x + Math.sin(t) * r0;
            a[2 * i + 1] = y - Math.cos(t) * r0;
            b[2 * i] = x + Math.sin(t) * r1;
            b[2 * i + 1] = y - Math.cos(t) * r1;
        }
        // Gfx.ring замыкает контур — здесь дуга: четвёрки по отрезкам
        float[] xy = new float[n * 8];
        int[] col = new int[n * 4];
        for (int i = 0; i < n; i++) {
            double[] q = {a[2 * i], a[2 * i + 1], b[2 * i], b[2 * i + 1], b[2 * i + 2], b[2 * i + 3], a[2 * i + 2], a[2 * i + 3]};
            for (int k = 0; k < 8; k++) xy[i * 8 + k] = (float) q[k];
            col[i * 4] = in;
            col[i * 4 + 1] = out;
            col[i * 4 + 2] = out;
            col[i * 4 + 3] = in;
        }
        if (Gfx.seen(in) || Gfx.seen(out)) Gfx.cur.add(net.minecraft.client.gui.GuiPipeline.DEFAULT, net.minecraft.client.gui.render.TextureSetup.noTexture(), xy, null, col);
    }

    static void ring(double x, double y, double r0, double r1, double from, double to, int argb) {
        ring(x, y, r0, r1, from, to, argb, argb);
    }

    /** Кадр меню в пикселях окна w × h (still — без анимации: проверка без окна). */
    static void frame(int pw, int ph, long ms, boolean still) throws Exception {
        w = pw;
        h = ph;
        sc = Ui.windowScale(ph);
        Object fr = null;
        Paint p = Paint.INSTANCE;
        p.ensureCanvas();
        p.upload();
        Gfx.push();
        try {
            Gfx.scale(sc, sc);
            double W = w / (double) sc, H = h / (double) sc, x0 = W / 2, y0 = H / 2;
            double dt = lastFrame == 0 ? 0 : Math.min(0.1, (ms - lastFrame) / 1000.0), open = still ? 1 : Toasts.ease((ms - openedAt) / 180.0);
            lastFrame = ms;
            double R = Math.min(W, H) * 0.42 * (0.8 + 0.2 * open), r = R * 0.36, mid = (R + r) / 2;
            int now = Pose.local();
            ring(x0, y0, r - 6, R + 12, 0, 360, Look.a(0x02040F, 0.55 * open), Look.a(0x02040F, 0));
            for (int i = 1; i <= 4; i++) {
                lit[i] += ((i == hover ? 1 : 0) - lit[i]) * (still ? 1 : Math.min(1, dt * 16));
                double a = (i - 1) * 90, k = lit[i], out = R + 5 * k;
                boolean cur = i == now;
                ring(x0, y0, r, out + 2, a - 44, a + 44, Look.a(Look.DARK, 0.9 * open)); // тёмный край
                ring(x0, y0, r + 1, out, a - 43.4, a + 43.4, Look.a(Look.mix(Look.BOT, 0x1D46D8, k), (0.86 + 0.1 * k) * open), Look.a(Look.mix(Look.TOP, 0x3F9BFF, k), (0.86 + 0.1 * k) * open));
                ring(x0, y0, out - 2, out, a - 43.4, a + 43.4, Look.a(Look.mix(Look.EDGE, 0xC8F0FF, k), open));
                ring(x0, y0, r + 1, r + 3, a - 43.4, a + 43.4, Look.a(cur ? Look.GOLD : Look.mix(Look.EDGE, 0xC8F0FF, k), (cur ? 1 : 0.55 + 0.45 * k) * open));
            }
            // середина
            ring(x0, y0, 0, r - 2, 0, 360, Look.a(Look.TOP, 0.92 * open), Look.a(Look.BOT, 0.92 * open));
            ring(x0, y0, r - 4, r - 2, 0, 360, Look.a(Look.EDGE, 0.8 * open));
            for (int i = 1; i <= 4; i++) {
                double a = Math.toRadians((i - 1) * 90), far = mid + 2 * lit[i], x = x0 + Math.sin(a) * far, y = y0 - Math.cos(a) * far;
                double k = (R - r) * (0.4 + 0.04 * lit[i]), foot = i == 3 ? k * 0.1 : i == 4 ? k * 0.5 : k * 0.85;
                Paint.figure(x, y + foot - 6, k, i);
                Look.center(fr, Pose.NAMES[i], x, y + (R - r) * 0.34, i == now ? Look.GOLD : i == hover ? 0xFFFFFF : Look.SOFT, open);
            }
            String t = hover == 0 ? "Поза" : hover == now ? "Встать" : Pose.NAMES[hover];
            Gfx.push();
            Gfx.translate(x0, y0 - 5);
            Gfx.scale(1.35, 1.35);
            Look.center(fr, t, 0, -4, hover == 0 ? Look.SOFT : 0xFFFFFF, open);
            Gfx.pop();
            Look.center(fr, hover == 0 ? "наведи мышь" : "отпусти X", x0, y0 + 6, Look.DIM, open);
            // курсор меню (в 1.8.9 — курсор окна)
            if (!still) Ui.rect(x0 + cx / sc - 1.5, y0 + cy / sc - 1.5, 3, 3, 0xE0FFFFFF);
        } finally {
            Gfx.pop();
        }
    }
}
