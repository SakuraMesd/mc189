package mc189.loader;

import org.lwjgl.opengl.GL11;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.ArrayList;

/**
 * Окно модуля без игры (docs/CLIENT-MODULES.md): -Dmc189.module.jar=…, -Dmc189.module.script=…, -Dmc189.module.out=папка. Строки сценария:
 * load версия файл — заменить модуль | size Ш В | msg канал json | click x y | drag x y | release | wheel x y ±1 | key код знак | type текст | shot имя (координаты — единицы
 * интерфейса). Что модуль отправил серверу — в журнал: «МОДУЛЬ → …».
 */
final class VerifyModule {
    static void run() {
        String placing = System.getProperty("mc189.placing");
        if (placing != null) try { // справочник установки блоков для сервера (docs/PLACING.md)
            System.out.println("МОДУЛЬ: установка блоков: " + Class.forName("Mc189Placing", true, Items.cl()).getMethod("run", String.class).invoke(null, placing));
        } catch (Throwable t) {
            System.out.println("МОДУЛЬ: установка блоков — НЕВЕРНО: " + (t.getCause() == null ? t : t.getCause()));
            t.printStackTrace(System.out);
        }
        String jar = System.getProperty("mc189.module.jar"), script = System.getProperty("mc189.module.script");
        if (jar == null || script == null) return;
        File out = new File(System.getProperty("mc189.module.out", "."));
        boolean headless = Screens.headless;
        java.util.List<byte[]> sink = Screens.sink;
        Object font = Screens.testFont;
        try {
            out.mkdirs();
            Assets.dir = new File(out, "cache");
            Screens.headless = true;
            Screens.testFont = VerifyItems.font;
            Screens.sink = new ArrayList<byte[]>();
            Kit.testRender = VerifyItems.renderer[0];
            ModeSelect.tex = -1; // текстура прошлой проверки — из другого контекста
            ClientMods.testLoad("test", "test", Files.readAllBytes(new File(jar).toPath()));
            int w = 1280, h = 720, x = 0, y = 0, sc = Ui.windowScale(h);
            org.lwjgl.opengl.Pbuffer p = null;
            for (String l : Files.readAllLines(new File(script).toPath(), Nav.UTF8)) {
                if (l.trim().isEmpty() || l.startsWith("#")) continue;
                String[] q = l.split(" ", 3);
                Window win = Screens.current;
                if (q[0].equals("size")) {
                    w = Integer.parseInt(q[1]);
                    h = Integer.parseInt(q[2]);
                    sc = Ui.windowScale(h);
                    continue;
                }
                if (q[0].equals("load")) { // load версия файл — замена на ходу, как при правке на сервере
                    ClientMods.testLoad("test", q[1], Files.readAllBytes(new File(q[2]).toPath()));
                    continue;
                }
                if (q[0].equals("msg")) ClientMods.onPayload(q[1], q[2].getBytes(Nav.UTF8));
                else if (win == null) System.out.println("МОДУЛЬ: окна нет — " + l);
                else if (q[0].equals("shot")) {
                    for (int i = 0; i < 2; i++) frame(win, w, h, x, y); // первый кадр заводит текстуры
                    save(w, h, new File(out, q[1] + ".png"));
                } else {
                    if (q[0].equals("click") || q[0].equals("drag") || q[0].equals("wheel")) {
                        x = (int) (Double.parseDouble(q[1]) * sc);
                        y = (int) (Double.parseDouble(q[2].split(" ")[0]) * sc);
                    }
                    frame(win, w, h, x, y);
                    if (q[0].equals("click")) win.click(x, y, 0);
                    else if (q[0].equals("drag")) win.drag(x, y);
                    else if (q[0].equals("release")) win.release(x, y);
                    else if (q[0].equals("wheel")) win.wheel(x, y, Integer.parseInt(q[2].split(" ")[1]));
                    else if (q[0].equals("key")) win.key(q.length > 2 ? q[2].charAt(0) : 0, Integer.parseInt(q[1]));
                    else if (q[0].equals("type")) for (char c : l.substring(5).toCharArray()) win.key(c, 0);
                    Thread.sleep(60); // правки уходят не чаще раза в 50 мс
                    if (Screens.current == win) frame(win, w, h, x, y);
                }
                for (byte[] d : Screens.sink) System.out.println("МОДУЛЬ → " + new String(d, Nav.UTF8));
                Screens.sink.clear();
            }
            System.out.println("МОДУЛЬ: сценарий пройден, ошибка GL " + GL11.glGetError());
        } catch (Throwable t) {
            System.out.println("МОДУЛЬ: НЕВЕРНО " + t);
            t.printStackTrace(System.out);
        } finally {
            Screens.current = null;
            ModeSelect.tex = -1;
            org.lwjgl.opengl.GL30.glBindFramebuffer(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER, 0);
            Screens.headless = headless;
            Screens.sink = sink;
            Screens.testFont = font;
        }
    }

    static int fbo, tex, depth, fw, fh;

    /** Кадр в свой буфер: у Pbuffer проверки размер один, а окна бывают разные. */
    private static void frame(Window win, int w, int h, int x, int y) {
        if (fw != w || fh != h) {
            fbo = org.lwjgl.opengl.GL30.glGenFramebuffers();
            org.lwjgl.opengl.GL30.glBindFramebuffer(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER, fbo);
            tex = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
            org.lwjgl.opengl.GL30.glFramebufferTexture2D(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER, org.lwjgl.opengl.GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, tex, 0);
            depth = org.lwjgl.opengl.GL30.glGenRenderbuffers();
            org.lwjgl.opengl.GL30.glBindRenderbuffer(org.lwjgl.opengl.GL30.GL_RENDERBUFFER, depth);
            org.lwjgl.opengl.GL30.glRenderbufferStorage(org.lwjgl.opengl.GL30.GL_RENDERBUFFER, org.lwjgl.opengl.GL14.GL_DEPTH_COMPONENT24, w, h);
            org.lwjgl.opengl.GL30.glFramebufferRenderbuffer(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER, org.lwjgl.opengl.GL30.GL_DEPTH_ATTACHMENT, org.lwjgl.opengl.GL30.GL_RENDERBUFFER, depth);
            fw = w;
            fh = h;
        }
        org.lwjgl.opengl.GL30.glBindFramebuffer(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER, fbo);
        GL11.glViewport(0, 0, w, h);
        GL11.glClearColor(0.42f, 0.62f, 0.85f, 1);
        GL11.glClearDepth(1);
        GL11.glDepthMask(true);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        Ships.begin2d(w, h);
        try {
            Ui.rect(0, h * 0.55, w, h * 0.45, 0xFF5F8F45);
            win.size(w, h);
            win.draw(x, y, 0);
        } finally {
            Ships.end2d();
        }
    }

    private static void save(int w, int h, File f) throws Exception {
        ByteBuffer b = org.lwjgl.BufferUtils.createByteBuffer(w * h * 4);
        GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b);
        java.awt.image.BufferedImage m = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int o = ((h - 1 - y) * w + x) * 4;
            m.setRGB(x, y, (b.get(o) & 255) << 16 | (b.get(o + 1) & 255) << 8 | b.get(o + 2) & 255);
        }
        javax.imageio.ImageIO.write(m, "png", f);
        System.out.println("МОДУЛЬ: снимок " + f);
    }

    private VerifyModule() {}
}
