package ink.hoka.menu;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Меню 26.3 без игры: тот же Canvas модуля, закраска как у видеокарты (точка закрашена, если её центр внутри). Аргументы — как у RefShot. */
public final class NewShot implements Painter {
    final int w, h;
    final int[] px;
    final Map<String, BufferedImage> im = new HashMap<>();

    NewShot(int w, int h) {
        this.w = w;
        this.h = h;
        px = new int[w * h];
        java.util.Arrays.fill(px, 0x609050);
    }

    void dot(int x, int y, int c) {
        int a = c >>> 24, o = px[y * w + x], r = 0;
        for (int s = 0; s < 24; s += 8) r |= (int) Math.round(((c >> s & 255) * a + (o >> s & 255) * (255 - a)) / 255.0) << s;
        px[y * w + x] = r;
    }

    interface At {
        int color(double u, double v);
    }

    void quad(double x, double y, double qw, double qh, At c) {
        for (int j = Math.max(0, (int) Math.ceil(y - 0.5)); j < h && j + 0.5 < y + qh; j++)
            for (int i = Math.max(0, (int) Math.ceil(x - 0.5)); i < w && i + 0.5 < x + qw; i++) dot(i, j, c.color((i + 0.5 - x) / qw, (j + 0.5 - y) / qh));
    }

    @Override
    public void rect(double x, double y, double qw, double qh, int top, int bottom) {
        quad(x, y, qw, qh, (u, v) -> top == bottom ? top : Canvas.mix(top, bottom, v));
    }

    @Override
    public int[] size(String s) {
        return im.get(s) == null ? null : new int[] {im.get(s).getWidth(), im.get(s).getHeight()};
    }

    @Override
    public void image(String s, boolean smooth, double x, double y, double qw, double qh, int pw, int ph, int color) {
        BufferedImage m = smooth ? Scale.to(im.get(s), pw, ph) : im.get(s);
        quad(x, y, qw, qh, (u, v) -> {
            int c = m.getRGB(Math.min(m.getWidth() - 1, (int) (u * m.getWidth())), Math.min(m.getHeight() - 1, (int) (v * m.getHeight()))), r = 0;
            for (int q = 0; q < 32; q += 8) r |= (c >>> q & 255) * (color >>> q & 255) / 255 << q;
            return r;
        });
    }

    @Override
    public void text(String s, double x, double y, double k, int color) { } // у образца без игры шрифта нет

    @Override
    public double width(String s) {
        return s.length() * 6;
    }

    public static void main(String[] a) throws Exception {
        int w = Integer.parseInt(a[2]), h = Integer.parseInt(a[3]);
        for (int i = 4; i < a.length; i++) {
            String[] q = a[i].split(":");
            NewShot n = new NewShot(w, h);
            for (File f : new File(a[0], "images").listFiles()) n.im.put(f.getName(), javax.imageio.ImageIO.read(f));
            Canvas c = Canvas.parse(Files.readString(Path.of(a[0], "menus/modes.json")));
            c.tab = q[0];
            c.draw(n, w, h, Double.parseDouble(q[1]), Double.parseDouble(q[2]), System.nanoTime(), true);
            BufferedImage o = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            o.setRGB(0, 0, w, h, n.px, 0, w);
            javax.imageio.ImageIO.write(o, "png", new File(a[1], "new-" + (i - 4) + ".png"));
        }
        logic(Files.readString(Path.of(a[0], "menus/modes.json")));
    }

    /** Нажатия: вкладки, «назад», запуск, закрыть, мимо. */
    static void logic(String json) {
        Canvas c = Canvas.parse(json);
        c.size(1280, 720);
        long t = 1_000_000_000L;
        is(press(c, "card1", t) == null && c.tab.equals("sao"), "карточка SAO открыла вкладку");
        is(press(c, "saostart", t) == null, "пока карточка раскрывается, кнопки не нажимаются");
        t += 300_000_000L;
        is("saostart".equals(press(c, "saostart", t)), "«Играть» в SAO уходит серверу");
        press(c, "saoback", t);
        is(c.tab.equals("catalog"), "«Назад» вернул к карточкам");
        press(c, "card2", t);
        t += 300_000_000L;
        is("chamstart".equals(press(c, "chamstart", t)), "«Играть» в Хамелеоне уходит серверу");
        is(c.click(c.ox + 2 * c.sc, c.oy + 2 * c.sc, t) == null && c.tab.equals("catalog"), "нажатие мимо панели закрыло её");
        is("close".equals(press(c, "exit", t)), "«Закрыть» закрывает меню");
    }

    static String press(Canvas c, String id, long t) {
        for (Canvas.El e : c.els) if (e.id.equals(id)) return c.click(c.ox + (e.x + e.w / 2) * c.sc, c.oy + (e.y + e.h / 2) * c.sc, t);
        throw new IllegalStateException("нет кнопки " + id);
    }

    static void is(boolean ok, String what) {
        System.out.println((ok ? "верно: " : "НЕВЕРНО: ") + what);
        if (!ok) System.exit(1);
    }
}
