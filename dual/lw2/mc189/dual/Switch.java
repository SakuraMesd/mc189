package mc189.dual;

import mc189.dual.api.Host;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GLContext;

/**
 * Переход 1.8.9 → 1.21.11 и назад по F9. Цикл 1.21.11 крутится ИЗ цикла 1.8.9 (Display.update), в том же потоке:
 * пока он идёт, 1.8.9 стоит на месте. Имена классов игры 1.8.9: ave Minecraft, bdb WorldClient, aya GuiMainMenu,
 * axu GuiScreen, bpz SoundHandler.
 */
public final class Switch {
    private static boolean wanted, busy;
    private static int count;

    public static void request() {
        if (!busy) wanted = true;
    }

    /** Каждый кадр 1.8.9, сразу после показа. */
    public static void tick(Host host) {
        if (!wanted || busy) return;
        wanted = false;
        busy = true;
        Object[] back = null;
        long t0 = System.currentTimeMillis();
        try {
            System.out.println("[dual] переход " + (++count) + " → 1.21.11, " + mem());
            back = leaveServer();
            Mouse.setGrabbed(false);
            loading(host);
            System.out.println("[dual] подготовка " + (System.currentTimeMillis() - t0) + " мс");
            host.run21();
            System.out.println("[dual] возврат в 1.8.9, " + mem());
        } catch (Throwable t) {
            System.err.println("[dual] 1.21.11 не запустилась: " + t);
            t.printStackTrace();
        } finally {
            Keyboard.reset();
            Mouse.reset();
            busy = false;
        }
        if (host.shouldClose()) return; // окно закрыли крестиком
        try {
            if (back != null) game("Mc189Transfer").getMethod("reconnect", String.class, int.class).invoke(null, back);
        } catch (Throwable t) {
            System.err.println("[dual] не вернулись на сервер: " + t);
        }
    }

    private static Class<?> game(String n) throws Exception {
        Class<?> launch = Class.forName("net.minecraft.launchwrapper.Launch");
        return Class.forName(n, true, (ClassLoader) launch.getField("classLoader").get(null));
    }

    /** Отключиться от сервера (выгружает мир из памяти); вернуть его адрес. */
    private static Object[] leaveServer() {
        try {
            Class<?> ave = game("ave");
            Object mc = ave.getMethod("A").invoke(null);
            Object[] addr = null;
            Class<?> bdb = game("bdb");
            Object world = ave.getField("f").get(mc);
            if (world != null) {
                Object h = ave.getMethod("u").invoke(mc);
                addr = (Object[]) game("Mc189Transfer").getMethod("address", Object.class).invoke(null, h);
                bdb.getMethod("H").invoke(world);
                ave.getMethod("a", bdb).invoke(mc, new Object[] {null});
                ave.getMethod("a", game("axu")).invoke(mc, game("aya").getConstructor().newInstance());
            }
            Object snd = ave.getMethod("W").invoke(mc);
            snd.getClass().getMethod("c").invoke(snd);
            return addr;
        } catch (Throwable t) {
            System.err.println("[dual] выход с сервера: " + t);
            return null;
        }
    }

    /** Пока 1.21.11 готовится в фоне, окно живёт: полоса загрузки в окне 1.8.9. */
    private static void loading(final Host host) throws Throwable {
        final Throwable[] err = new Throwable[1];
        Thread th = new Thread("загрузка 1.21.11") {
            @Override
            public void run() {
                try {
                    host.prepare21();
                } catch (Throwable t) {
                    err[0] = t;
                }
            }
        };
        th.setDaemon(true);
        th.start();
        long t0 = System.currentTimeMillis();
        do {
            bar(host, (System.currentTimeMillis() - t0) / 1000f);
            host.swap();
            host.poll();
            th.join(12);
        } while (th.isAlive());
        if (err[0] != null) throw err[0];
        bar(host, (System.currentTimeMillis() - t0) / 1000f);
        host.swap();
    }

    private static void bar(Host host, float t) {
        int[] s = host.size();
        int w = Math.max(1, s[0]), h = Math.max(1, s[1]);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        boolean gl20 = GLContext.getCapabilities().OpenGL20;
        int prog = gl20 ? GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM) : 0;
        if (prog != 0) GL20.glUseProgram(0);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, w, h, 0, -1, 1);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glViewport(0, 0, w, h);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_BLEND);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glColorMask(true, true, true, true);
        GL11.glClearColor(0.02f, 0.04f, 0.10f, 1);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        float bw = w * 0.4f, bh = Math.max(6, h / 90f), x = (w - bw) / 2, y = h * 0.5f;
        rect(x - 3, y - 3, bw + 6, bh + 6, 0.10f, 0.22f, 0.45f);
        rect(x, y, bw, bh, 0.03f, 0.06f, 0.14f);
        float p = (float) (0.5 - 0.5 * Math.cos(t * 2.2)), run = bw * 0.3f;
        rect(x + (bw - run) * p, y, run, bh, 0.30f, 0.62f, 1f);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glPopAttrib();
        if (prog != 0) GL20.glUseProgram(prog);
    }

    private static void rect(float x, float y, float w, float h, float r, float g, float b) {
        GL11.glColor4f(r, g, b, 1);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2f(x, y);
        GL11.glVertex2f(x, y + h);
        GL11.glVertex2f(x + w, y + h);
        GL11.glVertex2f(x + w, y);
        GL11.glEnd();
    }

    private static String mem() {
        Runtime r = Runtime.getRuntime();
        return "куча " + ((r.totalMemory() - r.freeMemory()) >> 20) + " / " + (r.totalMemory() >> 20) + " / " + (r.maxMemory() >> 20) + " МБ";
    }

    private Switch() {}
}
