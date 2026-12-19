package ink.hoka.menu;

import java.awt.image.BufferedImage;

/** Картинку — в нужный размер: уменьшение средним по площади, увеличение плавное. Прозрачные точки цвет не портят. */
final class Scale {
    static BufferedImage to(BufferedImage im, int w, int h) {
        int sw = im.getWidth(), sh = im.getHeight();
        int[] src = im.getRGB(0, 0, sw, sh, null, 0, sw), out = new int[w * h];
        int[][] xi = new int[w][], yi = new int[h][];
        double[][] xw = new double[w][], yw = new double[h][];
        weights(sw, w, xi, xw);
        weights(sh, h, yi, yw);
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                double a = 0, r = 0, g = 0, b = 0;
                for (int j = 0; j < yi[y].length; j++)
                    for (int i = 0; i < xi[x].length; i++) {
                        int c = src[yi[y][j] * sw + xi[x][i]];
                        double q = yw[y][j] * xw[x][i] * (c >>> 24);
                        a += q;
                        r += q * (c >> 16 & 255);
                        g += q * (c >> 8 & 255);
                        b += q * (c & 255);
                    }
                if (a > 0) out[y * w + x] = clamp(a) << 24 | clamp(r / a) << 16 | clamp(g / a) << 8 | clamp(b / a);
            }
        BufferedImage o = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        o.setRGB(0, 0, w, h, out, 0, w);
        return o;
    }

    private static int clamp(double v) {
        return (int) Math.clamp(Math.round(v), 0, 255);
    }

    private static void weights(int from, int to, int[][] idx, double[][] wt) {
        double k = (double) from / to, half = Math.max(1, k);
        for (int i = 0; i < to; i++) {
            double c = (i + 0.5) * k - 0.5;
            int a = (int) Math.ceil(c - half), z = (int) Math.floor(c + half);
            idx[i] = new int[z - a + 1];
            wt[i] = new double[z - a + 1];
            double sum = 0;
            for (int j = a; j <= z; j++) {
                idx[i][j - a] = Math.clamp(j, 0, from - 1);
                sum += wt[i][j - a] = Math.max(0, 1 - Math.abs(j - c) / half);
            }
            for (int j = 0; j < wt[i].length; j++) wt[i][j] /= sum;
        }
    }

    private Scale() {}
}
