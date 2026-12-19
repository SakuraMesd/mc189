package honoka.loader26.mods.holo;

import honoka.loader26.kit.GL11;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Random;

/** Рисунок слоя в памяти: точки ARGB, кисти, заливка; на видеокарту уходит только изменённый кусок. */
final class Paint {
    static final int MAX = 1024;
    final int w, h;
    int[] px;
    final Media.Pic pic = new Media.Pic();
    /** изменённый кусок, ещё не на видеокарте */
    private int x0, y0, x1 = -1, y1 = -1;
    /** номер правки: по нему видно, что сохранено */
    int version;

    // кисть
    int size = 12, color = 0xFFFFFFFF;
    double hard = 0.8, flow = 1;
    boolean erase, square, spray, mirrorX, mirrorY;
    /** мазок: каким рисунок был и какую долю краски уже положили в точку — повторный проход не темнит */
    private int[] before;
    private float[] mask;
    private double lastX, lastY, rest;
    private final Random rnd = new Random();

    Paint(int w, int h) {
        this.w = w;
        this.h = h;
        px = new int[w * h];
        Arrays.fill(px, 0x00FFFFFF);
        all();
    }

    static Paint of(BufferedImage i) {
        double k = Math.min(1, (double) MAX / Math.max(i.getWidth(), i.getHeight()));
        Paint p = new Paint(Math.max(1, (int) Math.round(i.getWidth() * k)), Math.max(1, (int) Math.round(i.getHeight() * k)));
        if (k == 1) i.getRGB(0, 0, p.w, p.h, p.px, 0, p.w);
        else {
            BufferedImage s = new BufferedImage(p.w, p.h, BufferedImage.TYPE_INT_ARGB);
            java.awt.Graphics2D g = s.createGraphics();
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.drawImage(i, 0, 0, p.w, p.h, null);
            g.dispose();
            s.getRGB(0, 0, p.w, p.h, p.px, 0, p.w);
        }
        return p;
    }

    void all() {
        x0 = y0 = 0;
        x1 = w - 1;
        y1 = h - 1;
        version++;
    }

    private void touch(int ax, int ay, int bx, int by) {
        if (x1 < x0) {
            x0 = ax;
            y0 = ay;
            x1 = bx;
            y1 = by;
        } else {
            x0 = Math.min(x0, ax);
            y0 = Math.min(y0, ay);
            x1 = Math.max(x1, bx);
            y1 = Math.max(y1, by);
        }
    }

    void set(int[] p) {
        px = p.clone();
        all();
    }

    // ---------- кисть ----------

    void begin(double x, double y) {
        before = px.clone();
        mask = new float[w * h];
        lastX = x;
        lastY = y;
        rest = 0;
        dabs(x, y);
        version++;
    }

    /** Довести мазок до точки: отпечатки через долю размера. */
    void to(double x, double y) {
        if (before == null) return;
        double d = Math.hypot(x - lastX, y - lastY), step = Math.max(0.5, size * (spray ? 0.3 : 0.12)), at = step - rest;
        double sx = lastX, sy = lastY;
        for (; at <= d; at += step) dabs(sx + (x - sx) * at / d, sy + (y - sy) * at / d);
        rest = d - (at - step);
        lastX = x;
        lastY = y;
        version++;
    }

    void end() {
        before = null;
        mask = null;
    }

    boolean drawing() {
        return before != null;
    }

    private void dabs(double x, double y) {
        dab(x, y);
        if (mirrorX) dab(w - x, y);
        if (mirrorY) dab(x, h - y);
        if (mirrorX && mirrorY) dab(w - x, h - y);
    }

    private void dab(double cx, double cy) {
        double r = size / 2.0;
        if (spray) {
            int n = Math.max(1, (int) (size * 0.9));
            for (int i = 0; i < n; i++) {
                double a = rnd.nextDouble() * Math.PI * 2, d = Math.sqrt(rnd.nextDouble()) * r;
                int x = (int) Math.floor(cx + Math.cos(a) * d), y = (int) Math.floor(cy + Math.sin(a) * d);
                if (x >= 0 && y >= 0 && x < w && y < h) cover(x, y, (float) (0.35 + 0.65 * rnd.nextDouble()));
            }
            touch(Math.max(0, (int) (cx - r) - 1), Math.max(0, (int) (cy - r) - 1), Math.min(w - 1, (int) (cx + r) + 1), Math.min(h - 1, (int) (cy + r) + 1));
            return;
        }
        int ax = Math.max(0, (int) Math.floor(cx - r - 1)), ay = Math.max(0, (int) Math.floor(cy - r - 1));
        int bx = Math.min(w - 1, (int) Math.ceil(cx + r + 1)), by = Math.min(h - 1, (int) Math.ceil(cy + r + 1));
        if (square) { // «пиксели»: ровный квадрат по сетке
            ax = Math.max(0, (int) Math.round(cx - r));
            ay = Math.max(0, (int) Math.round(cy - r));
            bx = Math.min(w - 1, (int) Math.round(cx - r) + size - 1);
            by = Math.min(h - 1, (int) Math.round(cy - r) + size - 1);
        }
        for (int y = ay; y <= by; y++)
            for (int x = ax; x <= bx; x++) {
                if (square) {
                    cover(x, y, 1);
                    continue;
                }
                double d = Math.hypot(x + 0.5 - cx, y + 0.5 - cy), in = r * hard;
                double k = d <= in ? 1 : r + 0.5 <= in ? 0 : 1 - (d - in) / (r + 0.5 - in);
                if (k > 0) cover(x, y, (float) (hard > 0.95 ? k : k * k * (3 - 2 * k)));
            }
        if (bx >= ax && by >= ay) touch(ax, ay, bx, by);
    }

    private void cover(int x, int y, float k) {
        int i = y * w + x;
        if (k <= mask[i]) return;
        mask[i] = k;
        double a = k * flow * (color >>> 24) / 255.0;
        int b = before[i];
        if (erase) {
            px[i] = (int) Math.round((b >>> 24) * (1 - k * flow)) << 24 | b & 0xFFFFFF;
            return;
        }
        px[i] = over(b, color, a);
    }

    /** Краска c непрозрачностью a поверх b. */
    static int over(int b, int c, double a) {
        double ba = (b >>> 24) / 255.0, ra = a + ba * (1 - a);
        if (ra <= 0) return c & 0xFFFFFF;
        int r = 0;
        for (int s = 0; s < 24; s += 8) r |= (int) Math.round(((c >> s & 255) * a + (b >> s & 255) * ba * (1 - a)) / ra) << s;
        return (int) Math.round(ra * 255) << 24 | r;
    }

    // ---------- заливка ----------

    private static int far(int a, int b) {
        if (a >>> 24 == 0 && b >>> 24 == 0) return 0;
        int m = Math.abs((a >>> 24) - (b >>> 24));
        for (int s = 0; s < 24; s += 8) m = Math.max(m, Math.abs((a >> s & 255) - (b >> s & 255)));
        return m;
    }

    /** Залить связный участок похожего цвета (tol 0…255). */
    void fill(int x, int y, int tol) {
        if (x < 0 || y < 0 || x >= w || y >= h) return;
        int from = px[y * w + x];
        boolean[] seen = new boolean[w * h];
        ArrayDeque<int[]> q = new ArrayDeque<>();
        q.add(new int[] {x, y});
        seen[y * w + x] = true;
        while (!q.isEmpty()) {
            int[] p = q.poll();
            int i = p[1] * w + p[0];
            px[i] = erase ? px[i] & 0xFFFFFF : over(px[i], color, flow * (color >>> 24) / 255.0);
            for (int k = 0; k < 4; k++) {
                int nx = p[0] + (k == 0 ? 1 : k == 1 ? -1 : 0), ny = p[1] + (k == 2 ? 1 : k == 3 ? -1 : 0), j = ny * w + nx;
                if (nx < 0 || ny < 0 || nx >= w || ny >= h || seen[j] || far(px[j], from) > tol) continue;
                seen[j] = true;
                q.add(new int[] {nx, ny});
            }
        }
        all();
    }

    void clear() {
        Arrays.fill(px, 0x00FFFFFF);
        all();
    }

    /** Перелив двух цветов по всему рисунку под углом. */
    void gradient(int a, int b, double deg) {
        double dx = Math.cos(Math.toRadians(deg)), dy = Math.sin(Math.toRadians(deg)), len = Math.abs(w * dx) + Math.abs(h * dy);
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) px[y * w + x] = Render.mixA(a, b, Layer.clamp(0.5 + ((x - w / 2.0) * dx + (y - h / 2.0) * dy) / len, 0, 1));
        all();
    }

    /** Зерно: лёгкий шум яркости, чтобы ровный фон не выглядел пластиком. */
    void noise(int amount) {
        for (int i = 0; i < px.length; i++) {
            int n = rnd.nextInt(amount * 2 + 1) - amount, c = px[i], r = c & 0xFF000000;
            for (int s = 0; s < 24; s += 8) r |= Math.max(0, Math.min(255, (c >> s & 255) + n)) << s;
            px[i] = r;
        }
        all();
    }

    void blur() {
        int[] s = px.clone();
        int r = 2;
        for (int pass = 0; pass < 2; pass++) {
            int[] d = new int[s.length];
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++) {
                    double a = 0, cr = 0, cg = 0, cb = 0;
                    for (int k = -r; k <= r; k++) {
                        int qx = pass == 0 ? Math.max(0, Math.min(w - 1, x + k)) : x, qy = pass == 1 ? Math.max(0, Math.min(h - 1, y + k)) : y, c = s[qy * w + qx];
                        double q = c >>> 24;
                        a += q;
                        cr += (c >> 16 & 255) * q;
                        cg += (c >> 8 & 255) * q;
                        cb += (c & 255) * q;
                    }
                    d[y * w + x] = a == 0 ? s[y * w + x] & 0xFFFFFF : (int) Math.round(a / (2 * r + 1)) << 24 | (int) Math.round(cr / a) << 16 | (int) Math.round(cg / a) << 8 | (int) Math.round(cb / a);
                }
            s = d;
        }
        px = s;
        all();
    }

    // ---------- видеокарта и файл ----------

    /** Прозрачным точкам у края краски — её цвет: иначе при сглаживании вылезает белая кайма. */
    private int[] bled(int ax, int ay, int bw, int bh) {
        int[] r = new int[bw * bh];
        for (int y = 0; y < bh; y++)
            for (int x = 0; x < bw; x++) {
                int qx = ax + x, qy = ay + y, c = px[qy * w + qx];
                if (c >>> 24 == 0)
                    for (int k = 0; k < 8; k++) {
                        int nx = qx + (k < 3 ? -1 : k > 4 ? 1 : 0), ny = qy + (k == 0 || k == 3 || k == 5 ? -1 : k == 1 || k == 6 ? 0 : 1);
                        if (nx < 0 || ny < 0 || nx >= w || ny >= h || px[ny * w + nx] >>> 24 == 0) continue;
                        c = px[ny * w + nx] & 0xFFFFFF;
                        break;
                    }
                r[y * bw + x] = c;
            }
        return r;
    }

    BufferedImage image() {
        BufferedImage i = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        i.setRGB(0, 0, w, h, bled(0, 0, w, h), 0, w);
        return i;
    }

    Media.Pic texture() {
        if (pic.tex < 0) {
            pic.tex = Fonts.upload(image(), true);
            pic.w = w;
            pic.h = h;
        } else if (x1 >= x0 && y1 >= y0) {
            int ax = Math.max(0, x0 - 1), ay = Math.max(0, y0 - 1), bw = Math.min(w - 1, x1 + 1) - ax + 1, bh = Math.min(h - 1, y1 + 1) - ay + 1;
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, pic.tex);
            GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, ax, ay, bw, bh, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, Fonts.bytes(bled(ax, ay, bw, bh), bw, 0, 0, bw, bh));
        }
        x1 = y1 = -1;
        x0 = y0 = 0;
        return pic;
    }

    byte[] png() throws java.io.IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(image(), "png", o);
        return o.toByteArray();
    }

    void free() {
        if (pic.tex >= 0) GL11.glDeleteTextures(pic.tex);
        pic.tex = -1;
    }
}
