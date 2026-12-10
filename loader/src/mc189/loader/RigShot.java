package mc189.loader;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Проверка оснастки без игры: java mc189.loader.RigShot <rig.json> <out.png> [анимация] [время, с].
 * Невидимый GL-контекст (Pbuffer), пять видов слева направо: с севера (−Z), с востока, с юга, с запада и 3/4 сверху.
 */
public final class RigShot {
    public static void main(String[] a) throws Exception {
        Rig rig = Rig.parse(new String(Files.readAllBytes(Paths.get(a[0])), Charset.forName("UTF-8")));
        Rig.Anim an = a.length > 2 ? rig.anim(a[2]) : null;
        float t = a.length > 3 ? Float.parseFloat(a[3]) : 0f;
        int S = 320, W = S * 5;
        new org.lwjgl.opengl.Pbuffer(W, S, new org.lwjgl.opengl.PixelFormat(8, 24, 0), null).makeCurrent();
        GL11.glClearColor(0.97f, 0.69f, 0.86f, 1);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
        float cx = (rig.lo[0] + rig.hi[0]) / 2, cy = (rig.lo[1] + rig.hi[1]) / 2, cz = (rig.lo[2] + rig.hi[2]) / 2;
        float r = Math.max(rig.hi[0] - rig.lo[0], Math.max(rig.hi[1] - rig.lo[1], rig.hi[2] - rig.lo[2])) * 0.62f;
        float[][] pose = rig.pose(an, t);
        // вид: поворот камеры вокруг Y (0 — смотрим с севера на юг, то есть видим сторону −Z)
        float[][] views = {{0, 0}, {90, 0}, {180, 0}, {270, 0}, {215, 25}};
        for (int v = 0; v < 5; v++) {
            GL11.glViewport(v * S, 0, S, S);
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glLoadIdentity();
            GL11.glOrtho(-r, r, -r, r, -100 * r, 100 * r);
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glLoadIdentity();
            GL11.glRotatef(views[v][1], 1, 0, 0);
            // камера смотрит вдоль −Z; повернуть модель так, чтобы к камере была нужная сторона
            GL11.glRotatef(180 + views[v][0], 0, 1, 0);
            GL11.glTranslatef(-cx, -cy, -cz);
            GL11.glColor4f(1, 1, 1, 1);
            rig.render(pose, 0, 0);
        }
        ByteBuffer buf = BufferUtils.createByteBuffer(W * S * 4);
        GL11.glReadPixels(0, 0, W, S, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        BufferedImage img = new BufferedImage(W, S, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < S; y++)
            for (int x = 0; x < W; x++) {
                int i = ((S - 1 - y) * W + x) * 4;
                img.setRGB(x, y, (buf.get(i) & 255) << 16 | (buf.get(i + 1) & 255) << 8 | (buf.get(i + 2) & 255));
            }
        ImageIO.write(img, "png", new File(a[1]));
        System.out.println("RigShot: костей " + rig.bones.size() + ", треугольников " + rig.triangles + ", анимаций " + rig.anims.size() + " → " + a[1]);
    }
}
