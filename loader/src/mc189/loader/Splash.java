package mc189.loader;

import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;

/**
 * Свой экран загрузки вместо «Mojang» (docs/FAST-START.md, раунд 2): с первого мгновения окна и до мира лобби — одна картинка,
 * луна и кольцо, которое заполняется. Пока игра грузится, главный поток занят: кадр показываем сами между файлами (tick из
 * менеджера ресурсов), не чаще раза в 40 мс. Потом игра рисует свои кадры, а мы — поверх них (frame), пока не покажется лобби.
 * Картинки и надписи готовит tools/make_splash.py. Выключить: -Dmc189.splash=0.
 */
public final class Splash {
    static final long STEP = 40_000_000L, FADE = 350, AFTER = 200, SLOW = 12_000, LONGEST = 45_000;
    static final int RING = 48;

    /** Что делаем: надпись, отрезок полосы, сколько обычно длится (мс) — чтобы кольцо двигалось ровно. */
    static final Object[][] STAGES = {
        {"open", 0.00, 0.22, 1400.0}, {"sounds", 0.22, 0.30, 400.0}, {"models", 0.30, 0.78, 3500.0},
        {"almost", 0.78, 0.88, 900.0}, {"join", 0.88, 0.99, 2500.0}};

    static final int OFF = 0, LOAD = 1, OVER = 2;
    static volatile int state = OFF;
    static Thread main;
    static int stage, bg = -1, art = -1, bgW, bgH, artW, artH;
    static long stageAt, openAt, lastDraw, overAt, readyAt;
    static double shown;
    static final Map<String, int[]> rects = new HashMap<String, int[]>();

    /** Сразу после создания окна (вшито в startGame): первый кадр вместо белого окна. */
    public static void open() {
        if ("0".equals(System.getProperty("mc189.splash"))) return;
        try {
            load();
            main = Thread.currentThread();
            openAt = System.currentTimeMillis();
            state = LOAD;
            stage(0);
            Display.setVSyncEnabled(false); // иначе каждый наш кадр ждал бы экран; в конце startGame игра ставит своё
            lastDraw = 0;
            tick();
            Join.boot("экран загрузки: первый кадр");
        } catch (Throwable t) {
            fail(t);
        }
    }

    /** Вместо картинки «Mojang» (вшито в начало drawSplashScreen). true — её рисовать не надо. */
    public static boolean instead() {
        return state == LOAD;
    }

    static void stage(int n) {
        if (n < stage && state != OFF && n != 0) return;
        stage = n;
        stageAt = System.currentTimeMillis();
    }

    /** Началась загрузка слушателя ресурсов (Join.reloadStart). */
    static void listener(String name) {
        if (state != LOAD) return;
        if (name.equals("bpz")) stage(1);
        else if (name.equals("bou")) stage(2);
        tick();
    }

    static void listenerDone(String name) {
        if (state == LOAD && name.equals("bou")) stage(3);
        tick();
    }

    /** Игра открывает файл ресурсов: пора ли показать кадр. Зовётся тысячи раз — сначала дешёвая проверка. */
    public static void tick() {
        if (state != LOAD) return;
        long now = System.nanoTime();
        if (lastDraw != 0 && now - lastDraw < STEP || Thread.currentThread() != main) return;
        try {
            if (GLContext.getCapabilities().OpenGL30 && GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING) != 0) return;
            draw(Display.getWidth(), Display.getHeight(), 1, System.currentTimeMillis());
            Display.swapBuffers();
            Display.processMessages(); // окно не должно «не отвечать»
        } catch (Throwable t) {
            fail(t);
        }
        lastDraw = System.nanoTime();
    }

    /** Конец startGame: дальше кадры рисует игра, мы поверх. */
    static void started() {
        if (state != LOAD) return;
        state = OVER;
        overAt = System.currentTimeMillis();
        stage(4);
    }

    /** Можно ли ещё закрывать экран: идёт вход (соединение, загрузка местности) — да; мир, ошибка или меню — нет. */
    private static boolean waiting(long now) {
        if (now - overAt > LONGEST) return false;
        if (Join.ready()) return false;
        Object s = Join.screen();
        if (s == null) return true;
        String n = s.getClass().getName();
        if (n.equals("awz") || n.endsWith(".GuiConnecting")) return now - overAt < SLOW; // долго — пусть видит кнопку «Отмена»
        return n.equals("axs") || n.endsWith(".GuiDownloadTerrain");
    }

    /** Перед показом кадра игры (Perf.beforeSwap) — поверх всего. */
    static void frame() {
        if (state != OVER) return;
        long now = System.currentTimeMillis();
        try {
            if (readyAt == 0 && !waiting(now)) {
                readyAt = now + (Join.ready() ? AFTER : 0); // ближняя земля собирается следом
                Join.boot("экран загрузки: закрываем");
            }
            double a = readyAt == 0 || now < readyAt ? 1 : 1 - (now - readyAt) / (double) FADE;
            if (a <= 0) {
                close();
                return;
            }
            draw(Display.getWidth(), Display.getHeight(), (float) (a * a * (3 - 2 * a)), now);
        } catch (Throwable t) {
            fail(t);
        }
    }

    private static void close() {
        state = OFF;
        if (bg >= 0) GL11.glDeleteTextures(bg);
        if (art >= 0) GL11.glDeleteTextures(art);
        bg = art = -1;
    }

    private static void fail(Throwable t) {
        state = OFF;
        System.err.println("[loader] экран загрузки: " + t);
    }

    // ---------- картинка ----------

    /** Насколько заполнено кольцо: внутри отрезка — быстро в начале и всё медленнее, назад не ходит. */
    static double progress(long now) {
        Object[] s = STAGES[stage];
        double from = (Double) s[1], to = (Double) s[2], k = 1 - Math.exp(-1.6 * (now - stageAt) / (Double) s[3]);
        double want = readyAt != 0 ? 1 : from + (to - from) * k;
        shown = Math.max(shown, shown + (want - shown) * 0.35);
        return shown;
    }

    static void load() throws Exception {
        int[] wh = new int[2];
        bg = texture("/mc189_gui/splash_bg.jpg", wh);
        bgW = wh[0];
        bgH = wh[1];
        art = texture("/mc189_gui/splash.png", wh);
        artW = wh[0];
        artH = wh[1];
        BufferedReader r = new BufferedReader(new InputStreamReader(Splash.class.getResourceAsStream("/mc189_gui/splash.txt"), "UTF-8"));
        try {
            for (String l; (l = r.readLine()) != null;) {
                String[] p = l.trim().split(" ");
                if (p.length == 5) rects.put(p[0], new int[] {Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]), Integer.parseInt(p[4])});
            }
        } finally {
            r.close();
        }
    }

    private static int texture(String path, int[] wh) throws Exception {
        BufferedImage im;
        InputStream in = Splash.class.getResourceAsStream(path);
        try {
            im = javax.imageio.ImageIO.read(in);
        } finally {
            if (in != null) in.close();
        }
        int w = im.getWidth(), h = im.getHeight();
        int[] px = im.getRGB(0, 0, w, h, null, 0, w);
        byte[] d = new byte[w * h * 4];
        for (int i = 0, o = 0; i < px.length; i++) {
            int p = px[i];
            d[o++] = (byte) (p >> 16);
            d[o++] = (byte) (p >> 8);
            d[o++] = (byte) p;
            d[o++] = (byte) (p >>> 24);
        }
        ByteBuffer b = BufferUtils.createByteBuffer(d.length);
        b.put(d).flip();
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D), t = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, t);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, 0x812F); // CLAMP_TO_EDGE
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, 0x812F);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
        wh[0] = w;
        wh[1] = h;
        return t;
    }

    static void draw(int w, int h, float a, long now) {
        if (w <= 0 || h <= 0 || bg < 0) return;
        double p = progress(now);
        // состояние игры — сырыми вызовами и целиком назад: её GlStateManager помнит своё и не должен разойтись с картой
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        boolean gl20 = GLContext.getCapabilities().OpenGL20;
        int prog = gl20 ? GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM) : 0;
        if (prog != 0) GL20.glUseProgram(0);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glMatrixMode(GL11.GL_TEXTURE);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, w, h, 0, -1, 1);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        try {
            GL11.glViewport(0, 0, w, h);
            for (int c : new int[] {GL11.GL_SCISSOR_TEST, GL11.GL_DEPTH_TEST, GL11.GL_CULL_FACE, GL11.GL_LIGHTING, GL11.GL_FOG, GL11.GL_ALPHA_TEST, GL11.GL_STENCIL_TEST, GL11.GL_COLOR_LOGIC_OP}) GL11.glDisable(c);
            GL11.glPolygonMode(GL11.GL_FRONT_AND_BACK, GL11.GL_FILL);
            GL11.glShadeModel(GL11.GL_SMOOTH);
            GL11.glColorMask(true, true, true, true);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
            paint(w, h, a, p, now);
        } finally {
            GL11.glMatrixMode(GL11.GL_TEXTURE);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPopMatrix();
            GL11.glPopAttrib();
            if (prog != 0) GL20.glUseProgram(prog);
        }
    }

    private static void paint(int w, int h, float a, double p, long now) {
        // фон «cover»: заполнить окно, лишнее срезать
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, bg);
        double k = Math.max(w / (double) bgW, h / (double) bgH), u = w / (bgW * k) / 2, v = h / (bgH * k) / 2;
        GL11.glColor4f(1, 1, 1, a);
        quad(0, 0, w, h, 0.5 - u, 0.5 - v, 0.5 + u, 0.5 + v);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        color(0x030612, 0.55f * a);
        quad(0, 0, w, h, 0, 0, 0, 0);
        double un = Math.min(h, w * 0.75), cx = w / 2.0, cy = h / 2.0 - un * 0.10, r = un * 0.185;
        // кольцо: 48 делений, заполняется по часовой; по незаполненным бежит блик — видно, что не зависло
        double on = p * RING, spin = (now % 1800) / 1800.0 * RING, half = un * 0.0052, in = r - un * 0.011, out = r + un * 0.011;
        GL11.glBegin(GL11.GL_QUADS);
        for (int i = 0; i < RING; i++) {
            double lit = Math.max(0, Math.min(1, on - i)), d = ((spin - i) % RING + RING) % RING, tail = d < 9 ? 1 - d / 9 : 0;
            double an = Math.PI * 2 * (i + 0.5) / RING, sx = Math.sin(an), sy = -Math.cos(an);
            double c = lit + (1 - lit) * tail * 0.45;
            GL11.glColor4f((float) (0.11 + 0.43 * c), (float) (0.23 + 0.64 * c), (float) (0.59 + 0.41 * c), (float) (a * (0.55 + 0.45 * c)));
            GL11.glVertex2d(cx + sx * in - sy * half, cy + sy * in + sx * half);
            GL11.glVertex2d(cx + sx * out - sy * half, cy + sy * out + sx * half);
            GL11.glVertex2d(cx + sx * out + sy * half, cy + sy * out - sx * half);
            GL11.glVertex2d(cx + sx * in + sy * half, cy + sy * in - sx * half);
        }
        GL11.glEnd();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, art);
        double m = r * 1.62;
        piece("moon", cx - m / 2, cy - m / 2, m, 0xffffff, a);
        text("title", cx, cy + r + un * 0.055, un * 0.085, 0xffffff, a);
        text((String) STAGES[stage][0], cx, cy + r + un * 0.150, un * 0.042, 0x8adeff, a);
    }

    private static void text(String name, double cx, double y, double height, int rgb, float a) {
        int[] q = rects.get(name);
        if (q == null) return;
        double width = height * q[2] / q[3], x = Math.round(cx - width / 2), s = Math.max(1, Math.round(height / 22));
        y = Math.round(y);
        piece(name, x + s, y + s, height, 0x050b24, a * 0.8f);
        piece(name, x, y, height, rgb, a);
    }

    private static void piece(String name, double x, double y, double height, int rgb, float a) {
        int[] q = rects.get(name);
        if (q == null) return;
        color(rgb, a);
        quad(x, y, height * q[2] / q[3], height, q[0] / (double) artW, q[1] / (double) artH, (q[0] + q[2]) / (double) artW, (q[1] + q[3]) / (double) artH);
    }

    private static void color(int rgb, float a) {
        GL11.glColor4f((rgb >> 16 & 255) / 255f, (rgb >> 8 & 255) / 255f, (rgb & 255) / 255f, a);
    }

    private static void quad(double x, double y, double w, double h, double u0, double v0, double u1, double v1) {
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2d(u0, v0);
        GL11.glVertex2d(x, y);
        GL11.glTexCoord2d(u0, v1);
        GL11.glVertex2d(x, y + h);
        GL11.glTexCoord2d(u1, v1);
        GL11.glVertex2d(x + w, y + h);
        GL11.glTexCoord2d(u1, v0);
        GL11.glVertex2d(x + w, y);
        GL11.glEnd();
    }

    private Splash() {}
}
