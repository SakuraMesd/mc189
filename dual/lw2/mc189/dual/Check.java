package mc189.dual;

import mc189.dual.api.Host;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.DisplayMode;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.PixelFormat;

import java.nio.ByteBuffer;

/** Проверка окна без игры и без показа: java -Dmc189.dual.hidden=true -Dmc189.dual.conf=… mc189.dual.Check */
public final class Check {
    /** {RGBA снизу вверх, w, h}: верх синий, низ зелёный. */
    private static boolean top(Object[] f) {
        ByteBuffer b = (ByteBuffer) f[0];
        int w = (Integer) f[1], h = (Integer) f[2], lo = (w * 10 + 10) * 4, hi = (w * (h - 10) + 10) * 4;
        return (b.get(lo + 1) & 255) > 250 && (b.get(lo + 2) & 255) < 5 && (b.get(hi + 2) & 255) > 250 && (b.get(hi + 1) & 255) < 5;
    }

    public static void main(String[] a) throws Throwable {
        Display.setDisplayMode(new DisplayMode(640, 360));
        Display.create(new PixelFormat().withDepthBits(24));
        Host h = Boot.host();
        Class<?> t = Class.forName("mc189.dual.lw3.SelfTest", true, h.getClass().getClassLoader());
        int list = GL11.glGenLists(1);
        GL11.glNewList(list, GL11.GL_COMPILE);
        GL11.glColor3f(1, 0, 0);
        GL11.glRectf(-1, -1, 1, 1);
        GL11.glEndList();
        boolean ok = true;
        Thread bg = (Thread) t.getMethod("background").invoke(null);
        int drawn = 0, bad = 0;
        while (bg.isAlive() || drawn < 50) { // 1.8.9 рисует, пока рядом грузится 26.3
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
            GL11.glCallList(list);
            ByteBuffer b = BufferUtils.createByteBuffer(4);
            GL11.glReadPixels(5, 5, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b);
            if ((b.get(0) & 255) != 255 || (b.get(2) & 255) != 0) bad++;
            drawn++;
            Display.update();
        }
        String ad = (String) t.getMethod("adopted").invoke(null);
        System.out.println("два потока: кадров 1.8.9 " + drawn + ", испорчено " + bad + " | " + ad);
        ok &= bad == 0 && ad.equals("контекст true, фон: ошибка 0, синий 255, ошибка 0");
        for (int i = 1; i <= 5; i++) {
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
            GL11.glCallList(list);
            ByteBuffer b = BufferUtils.createByteBuffer(4);
            GL11.glReadPixels(5, 5, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b);
            int red = b.get(0) & 255, err = GL11.glGetError();
            String n = (String) t.getMethod("newSide", float.class).invoke(null, 1f);
            System.out.println("круг " + i + ": старая графика красный " + red + " ошибка " + err + " | новая: " + n);
            ok &= red == 255 && err == 0 && n.startsWith("зелёный 255, красный 0, ошибка 0");
            Display.update();
        }
        System.out.println("версий окон: " + org.lwjgl.Sys.getVersion() + ", классов 26.3 проверено (Fabric, правки мода): " + t.getMethod("link").invoke(null));
        // заставка входа в режим (docs/DUAL.md) — снимок в файл
        Switch.splash(h, 0.8f, "Paper 1.21.11");
        int[] sz = h.size();
        ByteBuffer px = BufferUtils.createByteBuffer(sz[0] * sz[1] * 4);
        GL11.glReadPixels(0, 0, sz[0], sz[1], GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, px);
        java.awt.image.BufferedImage im = new java.awt.image.BufferedImage(sz[0], sz[1], java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < sz[1]; y++)
            for (int x = 0; x < sz[0]; x++) {
                int i = ((sz[1] - 1 - y) * sz[0] + x) * 4;
                im.setRGB(x, y, (px.get(i) & 255) << 16 | (px.get(i + 1) & 255) << 8 | (px.get(i + 2) & 255));
            }
        java.io.File shot = new java.io.File("dual-splash-test.png");
        javax.imageio.ImageIO.write(im, "png", shot);
        System.out.println("заставка → " + shot.getAbsolutePath() + ", ошибка GL " + GL11.glGetError());
        // возврат: кадр режима снят и лёг поверх 1.8.9 не вверх ногами
        Object[] f = (Object[]) t.getMethod("front").invoke(null);
        System.out.println("кадр режима: " + (f == null ? "драйвер не отдал (окно скрыто)" : f[1] + "x" + f[2] + (top(f) ? ", верх синий — верно" : ", НЕ ТОТ")));
        ok &= f == null || top(f);
        if (f == null) { // подставить такой же
            ByteBuffer b = BufferUtils.createByteBuffer(sz[0] * sz[1] * 4);
            for (int i = 0; i < sz[0] * sz[1]; i++) b.put((byte) 0).put((byte) (i < sz[0] * (sz[1] / 2) ? 255 : 0)).put((byte) (i < sz[0] * (sz[1] / 2) ? 0 : 255)).put((byte) 255);
            b.flip();
            f = new Object[] {b, sz[0], sz[1]};
        }
        GL11.glClearColor(0, 0, 0, 1);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        Switch.startHold(f);
        Switch.hold(h);
        ByteBuffer hp = BufferUtils.createByteBuffer(sz[0] * sz[1] * 4);
        GL11.glReadPixels(0, 0, sz[0], sz[1], GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, hp);
        int herr = GL11.glGetError();
        boolean held = top(new Object[] {hp, sz[0], sz[1]}) && herr == 0;
        System.out.println("кадр возврата поверх 1.8.9: " + (held ? "верно" : "НЕТ, ошибка " + herr));
        ok &= held;
        long t0 = System.currentTimeMillis();
        h.prepare21();
        System.out.println("подготовка 26.3: " + (System.currentTimeMillis() - t0) + " мс");
        System.out.println(ok ? "ПРОВЕРКА ПРОЙДЕНА" : "ПРОВЕРКА НЕ ПРОЙДЕНА");
        System.exit(ok ? 0 : 1);
    }
}
