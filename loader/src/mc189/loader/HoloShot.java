package mc189.loader;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Проверка голограмм без игры: java mc189.loader.HoloShot &lt;out.png&gt; [время, с] [ресурс имя=файл …] -- &lt;json&gt; [&lt;json&gt; …]
 * Невидимый GL-контекст, панели в ряд перед камерой (камера смотрит на юг, как игра при повороте 0). Ресурсы
 * («images/logo.png=C:/…/logo.png», «fonts/x.ttf=…», «videos/v.mjv=…») кладутся в Assets и в карту панели.
 */
public final class HoloShot {
    public static void main(String[] a) throws Exception {
        String out = a[0];
        float t = a.length > 1 ? Float.parseFloat(a[1]) : 1f;
        List<String[]> res = new ArrayList<String[]>();
        List<String> specs = new ArrayList<String>();
        boolean js = false;
        for (int i = 2; i < a.length; i++) {
            if (a[i].equals("--")) js = true;
            else if (js) specs.add(new String(Files.readAllBytes(Paths.get(a[i])), "UTF-8"));
            else res.add(a[i].split("=", 2));
        }
        int S = 360, W = S * specs.size();
        new org.lwjgl.opengl.Pbuffer(W, S, new org.lwjgl.opengl.PixelFormat(8, 24, 0), null).makeCurrent();
        GL11.glClearColor(0.45f, 0.62f, 0.85f, 1);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        for (int k = 0; k < specs.size(); k++) {
            Holo.Panel p = new Holo.Panel(k + 1);
            com.google.gson.JsonObject o = new com.google.gson.JsonParser().parse(specs.get(k)).getAsJsonObject();
            com.google.gson.JsonObject am = new com.google.gson.JsonObject();
            for (String[] r : res) {
                byte[] d = Files.readAllBytes(Paths.get(r[1]));
                String sha = Assets.hex(d);
                Assets.ready.put(sha, d);
                am.addProperty(r[0], sha);
            }
            o.add("assets", am);
            Holo.style(p, o.toString());
            p.t0 = System.nanoTime() - (long) (t * 1e9);
            p.x = 0;
            p.y = -1.0;
            p.z = 5;
            GL11.glViewport(k * S, 0, S, S);
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glLoadIdentity();
            double fh = Math.tan(Math.toRadians(30)) * 0.05; // перспектива 60° без GLU
            GL11.glFrustum(-fh, fh, -fh, fh, 0.05, 100);
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glLoadIdentity();
            GL11.glRotatef(180, 0, 1, 0); // камера игры при повороте 0 смотрит на юг (+Z)
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glEnable(GL11.GL_ALPHA_TEST);
            GL11.glAlphaFunc(GL11.GL_GREATER, 0.004f);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDepthMask(false); // как Holo.render в игре
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            Holo.draw(p, 0, 0, 0, 0f, 0f, 0);
        }
        ByteBuffer buf = BufferUtils.createByteBuffer(W * S * 4);
        GL11.glReadPixels(0, 0, W, S, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        BufferedImage img = new BufferedImage(W, S, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < S; y++)
            for (int x = 0; x < W; x++) {
                int i = ((S - 1 - y) * W + x) * 4;
                img.setRGB(x, y, (buf.get(i) & 255) << 16 | (buf.get(i + 1) & 255) << 8 | (buf.get(i + 2) & 255));
            }
        ImageIO.write(img, "png", new File(out));
        System.out.println("HoloShot: панелей " + specs.size() + " → " + out);
    }
}
