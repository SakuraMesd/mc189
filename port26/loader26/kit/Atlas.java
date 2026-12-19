package honoka.loader26.kit;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Атлас меню режимов 1.8.9 (loader/res/mc189_gui/modes_atlas.png/.txt, в jar — honoka26/) и рисование им — дословно ModeSelect 1.8.9
 * (atlas, nine, strip, vgrad, sky), только поверх kit.GL11. Картинка своя, не Mojang.
 */
public final class Atlas {
    static final String ATLAS = "/honoka26/modes_atlas";
    static int tex = -1, texW = 1, texH = 1;
    static boolean texFailed;
    static final Map<String, int[]> SPR = new HashMap<>();

    private Atlas() {}

    public static boolean atlas() {
        if (tex >= 0) return true;
        if (texFailed || Gfx.headless && Soft.image == null) return false;
        try (InputStream lst = Atlas.class.getResourceAsStream(ATLAS + ".txt"); InputStream png = Atlas.class.getResourceAsStream(ATLAS + ".png")) {
            SPR.clear();
            BufferedReader r = new BufferedReader(new InputStreamReader(lst, StandardCharsets.UTF_8));
            for (String l; (l = r.readLine()) != null; ) {
                String[] p = l.trim().split("\\s+");
                if (p.length == 5) SPR.put(p[0], new int[] {Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]), Integer.parseInt(p[4])});
            }
            if (Gfx.headless) { // снимок проверки
                tex = Soft.load(png, true);
                texW = GL11.textures.get(tex).w;
                texH = GL11.textures.get(tex).h;
                return true;
            }
            NativeImage img = NativeImage.read(png);
            texW = img.getWidth();
            texH = img.getHeight();
            tex = GL11.texture(img, true);
            return true;
        } catch (Throwable t) {
            texFailed = true;
            Kit.warn("атлас меню режимов", t);
            return false;
        }
    }

    static boolean has(String n) {
        return SPR.containsKey(n);
    }

    /** Кусок атласа (точки атласа sx,sy,sw,sh) в прямоугольник экрана. */
    static void quad(double sx, double sy, double sw, double sh, double x, double y, double w, double h) {
        if (w <= 0 || h <= 0) return;
        double u0 = sx / texW, v0 = sy / texH, u1 = (sx + sw) / texW, v1 = (sy + sh) / texH;
        GL11.glTexCoord2d(u0, v0);
        GL11.glVertex2d(x, y);
        GL11.glTexCoord2d(u0, v1);
        GL11.glVertex2d(x, y + h);
        GL11.glTexCoord2d(u1, v1);
        GL11.glVertex2d(x + w, y + h);
        GL11.glTexCoord2d(u1, v0);
        GL11.glVertex2d(x + w, y);
    }

    static void begin(float r, float g, float b, float a) {
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glColor4f(r, g, b, a);
        GL11.glBegin(GL11.GL_QUADS);
    }

    /** Картинка целиком. */
    public static void spr(String n, double x, double y, double w, double h, float a) {
        tinted(n, x, y, w, h, 1f, 1f, 1f, a);
    }

    static void tinted(String n, double x, double y, double w, double h, float r, float g, float b, float a) {
        int[] s = SPR.get(n);
        if (s == null || a <= 0) return;
        begin(r, g, b, a);
        quad(s[0], s[1], s[2], s[3], x, y, w, h);
        GL11.glEnd();
    }

    /**
     * Девять частей: углы как есть (cx, cy точек атласа → dx, dy на экране), края и середина тянутся.
     * Полоска (cy = 0) — тянется только по ширине; столбик (cx = 0) — только по высоте.
     */
    public static void nine(String n, double x, double y, double w, double h, int cx, int cy, double dx, double dy, float a) {
        nine(n, x, y, w, h, cx, cy, dx, dy, a, true);
    }

    public static void nine(String n, double x, double y, double w, double h, int cx, int cy, double dx, double dy, float a, boolean center) {
        int[] s = SPR.get(n);
        if (s == null || a <= 0) return;
        dx = Math.min(dx, w / 2);
        dy = Math.min(dy, h / 2);
        double[] sxs = {s[0], s[0] + cx, s[0] + s[2] - cx, s[0] + s[2]};
        double[] sys = {s[1], s[1] + cy, s[1] + s[3] - cy, s[1] + s[3]};
        double[] xs = {x, x + dx, x + w - dx, x + w};
        double[] ys = {y, y + dy, y + h - dy, y + h};
        begin(1f, 1f, 1f, a);
        for (int j = 0; j < 3; j++)
            for (int i = 0; i < 3; i++)
                if (center || i != 1 || j != 1) quad(sxs[i], sys[j], sxs[i + 1] - sxs[i], sys[j + 1] - sys[j], xs[i], ys[j], xs[i + 1] - xs[i], ys[j + 1] - ys[j]);
        GL11.glEnd();
    }

    /** Полоска (кнопка, заголовок, ярлык): концы по cap точек атласа, высота — как у картинки в масштабе h. */
    public static void strip(String n, double x, double y, double w, double h, int cap, float a) {
        int[] s = SPR.get(n);
        if (s == null) return;
        double d = cap * h / s[3];
        nine(n, x, y, w, h, cap, 0, d, 0, a);
    }

    /** Вертикальный градиент (ARGB сверху и снизу). */
    public static void vgrad(double x, double y, double w, double h, int top, int bot) {
        Ui.flat();
        GL11.glBegin(GL11.GL_QUADS);
        Ui.color(top);
        GL11.glVertex2d(x, y);
        Ui.color(bot);
        GL11.glVertex2d(x, y + h);
        GL11.glVertex2d(x + w, y + h);
        Ui.color(top);
        GL11.glVertex2d(x + w, y);
        GL11.glEnd();
    }

    /** Середина окна: тёмно-синий градиент и мелкие мерцающие звёзды (растянутые звёзды картинки вышли бы кляксами). */
    public static void sky(double x, double y, double w, double h, double t, float a) {
        int al = (int) (255 * a);
        vgrad(x, y, w, h, al << 24 | 0x0B1A5A, al << 24 | 0x060C2E);
        long seed = 1189;
        for (int i = 0; i < 46; i++) {
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            double sx = ((seed >>> 33) % 10000) / 10000.0, sy = ((seed >>> 13) % 10000) / 10000.0;
            int big = (int) ((seed >>> 50) % 5) == 0 ? 2 : 1;
            double tw = 0.45 + 0.55 * Math.abs(Math.sin(t * (0.6 + (i % 7) * 0.17) + i));
            int sa = (int) (al * tw * (big == 2 ? 0.9 : 0.6));
            Ui.rect(Math.floor(x + 3 + sx * (w - 6)), Math.floor(y + 3 + sy * (h - 6)), big, big, sa << 24 | (i % 3 == 0 ? 0x8ADEFF : 0xFFFFFF));
        }
    }
}
