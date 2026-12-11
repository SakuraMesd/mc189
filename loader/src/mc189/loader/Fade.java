package mc189.loader;

import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;

/**
 * Плавный телепорт: MC189|TpSoon — снять последний кадр, после переноса (Mc189Tp.placed) показать его поверх и за
 * мгновение растворить в новом месте. Земля, которая дособирается в эти доли секунды, не видна.
 */
public final class Fade {
    static final long HOLD = 70, OUT = 230, FRESH = 2500;
    static int tex = -1, tw, th;
    static boolean want, have;
    static long shotAt, start;

    /** Скоро телепорт. */
    static void soon() {
        want = true;
        have = false;
    }

    /** Телепорт случился (после 0x08). */
    public static void placed() {
        long now = System.currentTimeMillis();
        want = false;
        if (have && now - shotAt < FRESH) start = now;
        have = false;
    }

    /** Насколько виден прошлый кадр. */
    static double alpha(long now) {
        long t = now - start;
        if (start == 0 || t < 0) return 0;
        if (t < HOLD) return 1;
        double k = 1 - (t - HOLD) / (double) OUT;
        return k <= 0 ? 0 : k * k * (3 - 2 * k);
    }

    /** Конец кадра (Perf.beforeSwap): снимок или показ. */
    static void frame() {
        long now = System.currentTimeMillis();
        double a = alpha(now);
        if (a <= 0) start = 0;
        if (!want && a <= 0) return;
        int w = Display.getWidth(), h = Display.getHeight();
        if (w <= 0 || h <= 0) return;
        try {
            if (want) {
                want = false;
                shot(w, h);
                have = true;
                shotAt = now;
            } else if (tw == w && th == h) {
                show(w, h, (float) a);
            }
        } catch (Throwable t) {
            System.err.println("[fade] " + t);
            want = have = false;
            start = 0;
        }
    }

    static void shot(int w, int h) {
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        if (tex < 0) tex = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        if (tw != w || th != h) {
            GL11.glCopyTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGB, 0, 0, w, h, 0);
            tw = w;
            th = h;
        } else GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 0, 0, w, h);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
    }

    static void show(int w, int h, float a) {
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        Ships.begin2d(w, h);
        try {
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
            GL11.glColor4f(1, 1, 1, a);
            GL11.glBegin(GL11.GL_QUADS);
            GL11.glTexCoord2f(0, 1);
            GL11.glVertex2f(0, 0);
            GL11.glTexCoord2f(0, 0);
            GL11.glVertex2f(0, h);
            GL11.glTexCoord2f(1, 0);
            GL11.glVertex2f(w, h);
            GL11.glTexCoord2f(1, 1);
            GL11.glVertex2f(w, 0);
            GL11.glEnd();
        } finally {
            Ships.end2d();
            Ships.restoreGs(prev);
        }
    }

    private Fade() {}
}
