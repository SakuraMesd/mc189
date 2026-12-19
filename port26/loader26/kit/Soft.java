package honoka.loader26.kit;

import java.awt.image.BufferedImage;
import java.io.InputStream;
import javax.imageio.ImageIO;

/** Проверка без окна: треугольники GL11 — в картинку (снимки окон KitCheck, -Dhoka26.kitshots=папка). Не для игры. */
final class Soft {
    static BufferedImage image;

    private Soft() {}

    static int load(InputStream in, boolean smooth) {
        try (in) {
            BufferedImage i = ImageIO.read(in);
            return GL11.texture(i.getRGB(0, 0, i.getWidth(), i.getHeight(), null, 0, i.getWidth()), i.getWidth(), i.getHeight(), smooth);
        } catch (Exception e) {
            return 0;
        }
    }

    /** Четвёрки вершин (x, y, u, v) с цветами; у четвёрки рисуются треугольники 0-1-2 и 2-3-0. */
    static void draw(float[] v, int[] c, int n, GL11.Tex t) {
        for (int q = 0; q + 3 < n; q += 4) {
            tri(v, c, q, q + 1, q + 2, t);
            tri(v, c, q + 2, q + 3, q, t);
        }
    }

    private static void tri(float[] v, int[] c, int a, int b, int d, GL11.Tex t) {
        double ax = v[4 * a], ay = v[4 * a + 1], bx = v[4 * b], by = v[4 * b + 1], dx = v[4 * d], dy = v[4 * d + 1];
        double area = (bx - ax) * (dy - ay) - (by - ay) * (dx - ax);
        if (Math.abs(area) < 1e-9) return;
        int x0 = (int) Math.max(0, Math.floor(Math.min(ax, Math.min(bx, dx)))), x1 = (int) Math.min(image.getWidth() - 1, Math.ceil(Math.max(ax, Math.max(bx, dx))));
        int y0 = (int) Math.max(0, Math.floor(Math.min(ay, Math.min(by, dy)))), y1 = (int) Math.min(image.getHeight() - 1, Math.ceil(Math.max(ay, Math.max(by, dy))));
        for (int y = y0; y <= y1; y++)
            for (int x = x0; x <= x1; x++) {
                double px = x + 0.5 + 1.3e-4, py = y + 0.5 + 0.7e-4; // сдвиг: общий край двух треугольников — только одному
                double w0 = ((bx - px) * (dy - py) - (by - py) * (dx - px)) / area, w1 = ((dx - px) * (ay - py) - (dy - py) * (ax - px)) / area, w2 = 1 - w0 - w1;
                if (w0 < 0 || w1 < 0 || w2 < 0) continue;
                int col = mix(c[a], c[b], c[d], w0, w1, w2);
                if (t != null && t.argb != null) {
                    double u = w0 * v[4 * a + 2] + w1 * v[4 * b + 2] + w2 * v[4 * d + 2], vv = w0 * v[4 * a + 3] + w1 * v[4 * b + 3] + w2 * v[4 * d + 3];
                    int tx = (int) Math.max(0, Math.min(t.w - 1, Math.floor(u * t.w))), ty = (int) Math.max(0, Math.min(t.h - 1, Math.floor(vv * t.h)));
                    col = mul(col, t.argb[ty * t.w + tx]);
                }
                blend(x, y, col);
            }
    }

    private static int mix(int p, int q, int r, double a, double b, double d) {
        int o = 0;
        for (int s = 0; s < 32; s += 8) o |= (int) Math.round((p >>> s & 255) * a + (q >>> s & 255) * b + (r >>> s & 255) * d) << s;
        return o;
    }

    private static int mul(int p, int q) {
        int o = 0;
        for (int s = 0; s < 32; s += 8) o |= ((p >>> s & 255) * (q >>> s & 255) / 255) << s;
        return o;
    }

    private static void blend(int x, int y, int src) {
        int a = src >>> 24;
        if (a == 0) return;
        int dst = image.getRGB(x, y), o = 0xFF000000;
        for (int s = 0; s < 24; s += 8) o |= ((src >> s & 255) * a + (dst >> s & 255) * (255 - a)) / 255 << s;
        image.setRGB(x, y, o);
    }
}
