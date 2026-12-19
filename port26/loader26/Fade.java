package honoka.loader26;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.texture.TextureResources;

/**
 * Плавная смена мира (перенос Fade.java + Mc189Tp 1.8.9): honoka:tpsoon — снять последний кадр; пока идёт смена мира
 * (возрождение в другом измерении, экран «Загрузка местности») — показывать его поверх, потом за 230 мс растворить в
 * новом месте. Ванильный экран загрузки местности не виден, земля, которая дособирается, — тоже.
 * В 26.4.1 кадр снимается из главной цели отрисовки (Screenshot.takeScreenshot — асинхронно, через долю кадра).
 * Выключить: -Dhonoka.fade=0.
 */
public final class Fade {
    static final long HOLD = 70, OUT = 230, FRESH = 2500, LONGEST = 8000, SETTLE = 400;
    static TextureResources tex;
    static TextureSetup setup;
    /** снимок заказан, получен; когда заказан; когда началось растворение; был ли экран загрузки */
    static volatile boolean want, have;
    static long soonAt, start;
    static boolean loading;

    static boolean enabled() { return !"0".equals(System.getProperty("honoka.fade")); }

    /** honoka:tpsoon (главный поток): сейчас — смена мира. */
    static void soon() {
        if (!enabled()) return;
        soonAt = System.currentTimeMillis();
        start = 0;
        loading = false;
        want = true;
        have = false;
        try {
            net.minecraft.client.Screenshot.takeScreenshot(Minecraft.getInstance().gameRenderer.mainRenderTarget(), img -> {
                try (NativeImage n = img) {
                    if (!want) return;
                    if (tex != null) tex.close();
                    tex = TextureResources.from2dImage(() -> "honoka fade", n, Gfx.sampler(true));
                    setup = Gfx.tex(tex, true);
                    have = true;
                } catch (Throwable e) {
                    Log.error("снимок кадра (tpsoon)", e);
                }
            });
            Log.line("tpsoon: снимок кадра заказан");
        } catch (Throwable e) {
            want = false;
            Log.error("tpsoon", e);
        }
    }

    /** Насколько виден прошлый кадр. */
    static double alpha(long now) {
        if (start == 0) return have ? 1 : 0;
        long t = now - start;
        if (t < HOLD) return 1;
        double k = 1 - (t - HOLD) / (double) OUT;
        return k <= 0 ? 0 : k * k * (3 - 2 * k);
    }

    /** Каждый кадр (Transfer.frame): держать снимок, пока меняется мир, потом растворить. */
    static void frame(GuiGraphicsExtractor g, long now) {
        if (!want) return;
        var mc = Minecraft.getInstance();
        var s = mc.gui.screen();
        boolean busy = s instanceof LevelLoadingScreen || s instanceof ProgressScreen || mc.level == null;
        if (busy) loading = true;
        if (start == 0 && !busy && (loading || now - soonAt > SETTLE)) start = now; // мир показан — растворяем
        if (now - soonAt > LONGEST || start == 0 && !have && now - soonAt > FRESH) { done(); return; }
        double a = alpha(now);
        if (start != 0 && a <= 0) { done(); return; }
        if (!have || setup == null) return;
        var win = mc.getWindow();
        int w = win.getWidth(), h = win.getHeight();
        if (w <= 0 || h <= 0) return;
        g.nextStratum();
        var gx = new Gfx(g, true);
        try {
            gx.image(setup, 0, 0, w, h, Look.a(0xFFFFFF, a));
        } finally { gx.end(); }
    }

    static void done() {
        want = have = false;
        start = 0;
        Log.often("fade", "tpsoon: растворение закончено");
    }

    private Fade() {}
}
