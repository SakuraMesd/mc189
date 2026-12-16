package mc189.loader;

import org.lwjgl.opengl.GL11;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;

/** Образец: меню рисует настоящий холст 1.8.9 (Canvas) в память. Аргументы: папка canvas, куда, ширина, высота, затем «вкладка:x:y»… */
public final class RefShot {
    public static void main(String[] a) throws Exception {
        int W = Integer.parseInt(a[2]), H = Integer.parseInt(a[3]);
        new org.lwjgl.opengl.Pbuffer(W, H, new org.lwjgl.opengl.PixelFormat(8, 8, 0), null).makeCurrent();
        Screens.headless = true;
        for (File f : new File(a[0], "images").listFiles()) Assets.ready.put(f.getName(), Files.readAllBytes(f.toPath()));
        for (int i = 4; i < a.length; i++) {
            String[] q = a[i].split(":");
            Canvas c = Canvas.parse(new String(Files.readAllBytes(new File(a[0], "menus/modes.json").toPath()), "UTF-8"), false);
            c.tab = q[0];
            GL11.glViewport(0, 0, W, H);
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glLoadIdentity();
            GL11.glOrtho(0, W, H, 0, -1, 1);
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glLoadIdentity();
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glClearColor(0x60 / 255f, 0x90 / 255f, 0x50 / 255f, 1);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
            c.size(W, H);
            c.draw(Integer.parseInt(q[1]), Integer.parseInt(q[2]), 0);
            ByteBuffer b = org.lwjgl.BufferUtils.createByteBuffer(W * H * 4);
            GL11.glReadPixels(0, 0, W, H, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b);
            BufferedImage m = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
                int o = ((H - 1 - y) * W + x) * 4;
                m.setRGB(x, y, (b.get(o) & 255) << 16 | (b.get(o + 1) & 255) << 8 | b.get(o + 2) & 255);
            }
            javax.imageio.ImageIO.write(m, "png", new File(a[1], "old-" + (i - 4) + ".png"));
        }
    }
}
