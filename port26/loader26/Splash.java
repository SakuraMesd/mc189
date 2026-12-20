package honoka.loader26;

import com.mojang.blaze3d.platform.NativeImage;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.server.packs.resources.ReloadInstance;

/**
 * Свой экран загрузки вместо «Mojang» (loader Splash.java 1.8.9): одна картинка, луна, кольцо, которое заполняется,
 * надпись этапа — с первого кадра загрузки и до мира лобби, потом растворяется. Картинки — те же (mc189_gui/splash*,
 * tools/make_splash.py), в jar — honoka26/.
 * В 26.4.1 главный поток не занят загрузкой (ресурсы грузятся в фоне, игра рисует LoadingOverlay), поэтому кадры свои
 * не нужны: рисуем поверх всего интерфейса в конце Gui.extractRenderState (правка splash). Кольцо — по настоящему
 * прогрессу перезагрузки ресурсов (ReloadInstance.getActualProgress) и по этапам входа. Выключить: -Dhonoka.splash=0.
 */
public final class Splash {
    static final long FADE = 350, AFTER = 200, SLOW = 12_000, LONGEST = 45_000;
    static final int RING = 48;

    /** Надпись, отрезок кольца, сколько обычно длится (мс) — для этапа «вход», где прогресса нет. */
    static final Object[][] STAGES = {
        {"open", 0.00, 0.22, 1400.0}, {"sounds", 0.22, 0.30, 400.0}, {"models", 0.30, 0.78, 3500.0},
        {"almost", 0.78, 0.88, 900.0}, {"join", 0.88, 0.99, 2500.0}};

    static final int IDLE = 0, LOAD = 1, OVER = 2, OFF = 3;
    static int state = IDLE, stage;
    static long stageAt, overAt, readyAt;
    /** Сколько кольца уже заполнено: лаунчер Cadance26 сам рисует этот экран до первого кадра игры и передаёт, докуда дошёл. */
    static double shown = from();

    static double from() {
        try { return Math.max(0, Math.min(0.5, Double.parseDouble(System.getProperty("honoka.splashFrom", "0")))); }
        catch (NumberFormatException e) { return 0; }
    }
    static Field reloadField;

    /** Картинки: 0 — фон, 1 — луна и надписи. */
    static BufferedImage[] img;
    static final Map<String, int[]> rects = new HashMap<>();
    static TextureResources[] tex;
    static TextureSetup[] setup;

    /** Куда рисовать: игра (Gfx) или проверка без окна (LookCheck). Координаты — пиксели окна. */
    interface Out {
        /** четвёрка вершин xy (8 чисел) с uv; texture −1 — без картинки; цвет — оттенок ARGB */
        void quad(int texture, float[] xy, float[] uv, int argb);
    }

    static boolean enabled() { return !"0".equals(System.getProperty("honoka.splash")); }

    /** Правка splash: конец Gui.extractRenderState — поверх кадра. */
    public static void frame(Gui gui, GuiGraphicsExtractor g) {
        if (state == OFF) return;
        try {
            long now = System.currentTimeMillis();
            var overlay = gui.overlay();
            if (state == IDLE) {
                // только самая первая загрузка (F3+T и смена пакетов — как в игре)
                if (!enabled() || !(overlay instanceof LoadingOverlay)) { state = OFF; return; }
                load();
                state = LOAD;
                stage(0, now);
                Log.line("экран загрузки: первый кадр");
            }
            if (state == LOAD) {
                if (overlay instanceof LoadingOverlay lo) loading(progress(lo), now);
                else {
                    state = OVER;
                    overAt = now;
                    stage(4, now);
                }
            }
            float a = 1;
            if (state == OVER) {
                if (readyAt == 0 && !waiting(now)) {
                    var mc = Minecraft.getInstance();
                    readyAt = now + (mc.level != null ? AFTER : 0); // ближняя земля собирается следом
                    Log.line("экран загрузки: закрываем");
                }
                double k = readyAt == 0 || now < readyAt ? 1 : 1 - (now - readyAt) / (double) FADE;
                if (k <= 0) { close(); return; }
                a = (float) (k * k * (3 - 2 * k));
            }
            var win = Minecraft.getInstance().getWindow();
            g.nextStratum();
            var gx = new Gfx(g, true);
            try {
                paint(win.getWidth(), win.getHeight(), a, ring(now), now, (t, xy, uv, c) -> {
                    if (t < 0) gx.quad(toD(xy), new int[]{c, c, c, c});
                    else gx.tex(texture(t), xy, uv, c);
                });
            } finally { gx.end(); }
        } catch (Throwable t) {
            state = OFF;
            Join.restoreWindow();
            Log.error("экран загрузки", t);
        }
    }

    static double[] toD(float[] f) { double[] d = new double[f.length]; for (int i = 0; i < f.length; i++) d[i] = f[i]; return d; }

    static float progress(LoadingOverlay lo) throws Exception {
        if (reloadField == null) { reloadField = LoadingOverlay.class.getDeclaredField("reload"); reloadField.setAccessible(true); }
        return ((ReloadInstance) reloadField.get(lo)).getActualProgress();
    }

    /** Этап по прогрессу перезагрузки ресурсов: окно, звуки, модели, почти. */
    static void loading(float p, long now) {
        int s = p < 0.15f ? 0 : p < 0.30f ? 1 : p < 0.85f ? 2 : 3;
        if (s > stage) stage(s, now);
        want = Math.min(0.88, p * 0.88);
    }
    static double want = -1;

    static void stage(int n, long now) {
        if (n < stage && n != 0) return;
        stage = n;
        stageAt = now;
    }

    /** Ещё закрывать: идёт вход (соединение, загрузка местности) — да; мир, ошибка, меню — нет. */
    static boolean waiting(long now) {
        if (now - overAt > LONGEST) return false;
        var mc = Minecraft.getInstance();
        var s = mc.gui.screen();
        if (mc.level != null && mc.player != null && s == null) return false;
        if (s == null) return mc.gui.overlay() != null;
        if (s instanceof ConnectScreen) return now - overAt < SLOW; // долго — пусть видит «Отмена»
        return s instanceof LevelLoadingScreen || s instanceof ProgressScreen;
    }

    static void close() {
        state = OFF;
        Join.restoreWindow();
        if (tex != null) for (var t : tex) if (t != null) t.close();
        tex = null;
        setup = null;
    }

    /** Насколько заполнено кольцо: при загрузке — прогресс ресурсов, при входе — время; назад не ходит. */
    static double ring(long now) {
        double w;
        if (readyAt != 0) w = 1;
        else if (state == LOAD && want >= 0) w = want;
        else {
            Object[] s = STAGES[stage];
            double from = (Double) s[1], to = (Double) s[2], k = 1 - Math.exp(-1.6 * (now - stageAt) / (Double) s[3]);
            w = from + (to - from) * k;
        }
        shown = Math.max(shown, shown + (w - shown) * 0.35);
        return shown;
    }

    // ---------- картинки ----------

    static InputStream res(String name) {
        var in = Splash.class.getResourceAsStream("/honoka26/" + name);
        if (in != null) return in;
        String dir = System.getProperty("hoka26.splash"); // проверка без jar: loader/res/mc189_gui
        try { return dir == null ? null : java.nio.file.Files.newInputStream(java.nio.file.Path.of(dir, name)); }
        catch (Exception e) { return null; }
    }

    static void load() throws Exception {
        if (img != null) return;
        var bi = new BufferedImage[2];
        try (var a = res("splash_bg.jpg"); var b = res("splash.png")) {
            if (a == null || b == null) throw new IllegalStateException("нет honoka26/splash*");
            bi[0] = ImageIO.read(a);
            bi[1] = ImageIO.read(b);
        }
        try (var in = res("splash.txt"); var r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null; ) {
                String[] p = l.trim().split(" ");
                if (p.length == 5) rects.put(p[0], new int[]{Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]), Integer.parseInt(p[4])});
            }
        }
        img = bi;
    }

    /** Текстуры — при первом кадре, в главном потоке; линейная выборка, как в 1.8.9. */
    static TextureSetup texture(int i) {
        if (setup == null) try {
            tex = new TextureResources[2];
            setup = new TextureSetup[2];
            for (int k = 0; k < 2; k++) {
                try (var n = NativeImage.read(PanelData.encode(img[k]))) {
                    int kk = k;
                    tex[k] = TextureResources.from2dImage(() -> "honoka splash " + kk, n, Gfx.sampler(true));
                }
                setup[k] = Gfx.tex(tex[k], true);
            }
        } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        return setup[i];
    }

    // ---------- рисунок (как paint 1.8.9) ----------

    static void paint(int w, int h, float a, double p, long now, Out o) {
        if (w <= 0 || h <= 0 || img == null) return;
        // фон «cover»: заполнить окно, лишнее срезать
        int bgW = img[0].getWidth(), bgH = img[0].getHeight();
        double k = Math.max(w / (double) bgW, h / (double) bgH), u = w / (bgW * k) / 2, v = h / (bgH * k) / 2;
        quad(o, 0, 0, 0, w, h, 0.5 - u, 0.5 - v, 0.5 + u, 0.5 + v, argb(0xffffff, a));
        quad(o, -1, 0, 0, w, h, 0, 0, 0, 0, argb(0x030612, 0.55f * a));
        double un = Math.min(h, w * 0.75), cx = w / 2.0, cy = h / 2.0 - un * 0.10, r = un * 0.185;
        // кольцо: 48 делений, заполняется по часовой; по незаполненным бежит блик — видно, что не зависло
        double on = p * RING, spin = (now % 1800) / 1800.0 * RING, half = un * 0.0052, in = r - un * 0.011, out = r + un * 0.011;
        for (int i = 0; i < RING; i++) {
            double lit = Math.max(0, Math.min(1, on - i)), d = ((spin - i) % RING + RING) % RING, tail = d < 9 ? 1 - d / 9 : 0;
            double an = Math.PI * 2 * (i + 0.5) / RING, sx = Math.sin(an), sy = -Math.cos(an);
            double c = lit + (1 - lit) * tail * 0.45;
            int col = rgba(0.11 + 0.43 * c, 0.23 + 0.64 * c, 0.59 + 0.41 * c, a * (0.55 + 0.45 * c));
            o.quad(-1, new float[]{
                (float) (cx + sx * in - sy * half), (float) (cy + sy * in + sx * half),
                (float) (cx + sx * out - sy * half), (float) (cy + sy * out + sx * half),
                (float) (cx + sx * out + sy * half), (float) (cy + sy * out - sx * half),
                (float) (cx + sx * in + sy * half), (float) (cy + sy * in - sx * half)}, null, col);
        }
        double m = r * 1.62;
        piece(o, "moon", cx - m / 2, cy - m / 2, m, 0xffffff, a);
        text(o, "title", cx, cy + r + un * 0.055, un * 0.085, 0xffffff, a);
        text(o, (String) STAGES[stage][0], cx, cy + r + un * 0.150, un * 0.042, 0x8adeff, a);
    }

    static void text(Out o, String name, double cx, double y, double height, int rgb, float a) {
        int[] q = rects.get(name);
        if (q == null) return;
        double width = height * q[2] / q[3], x = Math.round(cx - width / 2), s = Math.max(1, Math.round(height / 22));
        y = Math.round(y);
        piece(o, name, x + s, y + s, height, 0x050b24, a * 0.8f);
        piece(o, name, x, y, height, rgb, a);
    }

    static void piece(Out o, String name, double x, double y, double height, int rgb, float a) {
        int[] q = rects.get(name);
        if (q == null) return;
        int aw = img[1].getWidth(), ah = img[1].getHeight();
        quad(o, 1, x, y, height * q[2] / q[3], height, q[0] / (double) aw, q[1] / (double) ah,
            (q[0] + q[2]) / (double) aw, (q[1] + q[3]) / (double) ah, argb(rgb, a));
    }

    static void quad(Out o, int t, double x, double y, double w, double h, double u0, double v0, double u1, double v1, int argb) {
        o.quad(t, new float[]{(float) x, (float) y, (float) x, (float) (y + h), (float) (x + w), (float) (y + h), (float) (x + w), (float) y},
            new float[]{(float) u0, (float) v0, (float) u0, (float) v1, (float) u1, (float) v1, (float) u1, (float) v0}, argb);
    }

    static int argb(int rgb, float a) { return Math.round(Math.max(0, Math.min(1, a)) * 255) << 24 | rgb & 0xffffff; }
    static int rgba(double r, double g, double b, double a) {
        return argb((int) Math.round(Math.min(1, r) * 255) << 16 | (int) Math.round(Math.min(1, g) * 255) << 8 | (int) Math.round(Math.min(1, b) * 255), (float) a);
    }

    private Splash() {}
}
