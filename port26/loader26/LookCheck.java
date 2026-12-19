package honoka.loader26;

import com.mojang.blaze3d.font.GlyphBitmap;
import com.mojang.blaze3d.font.GlyphInfo;
import com.mojang.blaze3d.font.GlyphProvider;
import com.mojang.blaze3d.font.UnbakedGlyph;
import it.unimi.dsi.fastutil.ints.IntSet;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.imageio.ImageIO;
import net.minecraft.client.gui.font.FontOption;
import net.minecraft.resources.Identifier;

/**
 * Проверка вида W2-look без окна: шрифт Monocraft (таблица 1.8.9 ↔ глифы, выбор в FontSet игры), хотбар, экран загрузки
 * (кадр в картинку). LookCheck <loader/res> <снимок.png>
 */
final class LookCheck {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] a) throws Exception {
        System.setProperty("joml.nounsafe", "true");
        Path res = Path.of(a[0]);
        if (System.getProperty("hoka26.font") == null) System.setProperty("hoka26.font", res.toString());
        if (System.getProperty("hoka26.splash") == null) System.setProperty("hoka26.splash", res.resolve("mc189_gui").toString());

        // ---- шрифт: каждая строка mc189_font.txt — глиф с тем же шагом и той же клеткой атласа ----
        var lines = Files.readAllLines(res.resolve("mc189_font.txt"), StandardCharsets.UTF_8);
        String[] h = lines.get(0).trim().split(" ");
        int cellH = Integer.parseInt(h[0]), capTop = Integer.parseInt(h[2]);
        float scale = Float.parseFloat(h[1]);
        var atlas = ImageIO.read(res.resolve("assets/minecraft/textures/font/mc189_font.png").toFile());
        var p = Fonts.provider();
        check(p != null, "шрифт не загрузился");
        int n = 0;
        for (String l : lines.subList(1, lines.size())) {
            String[] f = l.trim().split(" ");
            if (f.length < 4) continue;
            int c = Integer.parseInt(f[0]), x = Integer.parseInt(f[1]), y = Integer.parseInt(f[2]);
            float adv = Float.parseFloat(f[3]);
            var g = (Fonts.Glyph) p.getGlyph(c);
            check(g != null, "нет глифа " + c);
            // ширина 1.8.9: getCharWidthFloat = ADV·масштаб; getCharWidth = round — у всех целая
            check(g.info().getAdvance() == adv * scale, "шаг " + c + ": " + g.info().getAdvance() + " ≠ " + adv * scale);
            check(Math.round(adv * scale) == adv * scale, "дробный шаг " + c);
            check(g.getPixelWidth() == (int) Math.ceil(adv) + 2 && g.getPixelHeight() == cellH, "клетка " + c);
            check(g.getOversample() == 1 / scale && g.getLeft() == 0 && g.getTop() == -capTop * scale, "место глифа " + c);
            for (int j = 0; j < cellH; j += 3) for (int i = 0; i < g.getPixelWidth(); i += 2) {
                int want = x + i < atlas.getWidth() && y + j < atlas.getHeight() ? atlas.getRGB(x + i, y + j) : 0;
                check(g.pixel(i, j) == want, "пиксель " + c + " " + i + "," + j);
            }
            n++;
        }
        check(n == p.glyphs.size() && n > 800, "символов " + n + " / " + p.glyphs.size());
        check(p.getGlyph(0x4E00) == null, "лишний символ");

        // ---- поставщики шрифта игры: наш поставщик первый у default/uniform, у alt — нет ----
        var other = new GlyphProvider() { // как ascii.png игры: «A» шагом 6, «一» — только у него
            public UnbakedGlyph getGlyph(int c) {
                return c == 'A' || c == 0x4E00 ? new UnbakedGlyph() {
                    public GlyphInfo info() { return GlyphInfo.simple(5); }
                    public net.minecraft.client.gui.font.glyphs.BakedGlyph bake(UnbakedGlyph.Stitcher s) { return null; } // без окна не печём
                } : null;
            }
            public IntSet getSupportedGlyphs() { return it.unimi.dsi.fastutil.ints.IntSet.of('A', 0x4E00); }
        };
        List<GlyphProvider.Conditional> vanilla = List.of(new GlyphProvider.Conditional(other, FontOption.Filter.ALWAYS_PASS));
        for (String font : new String[]{"default", "uniform", "alt"}) {
            var id = Identifier.withDefaultNamespace(font);
            var list = Fonts.providers(id, vanilla);
            check(font.equals("alt") ? list == vanilla : list.size() == 2 && list.get(0).provider() == p, "поставщики " + font);
            // FontSet.reload/selectProviders без окна нельзя (SpecialGlyphs — память LWJGL, её нет в проверке):
            // выбор «первый поставщик, у кого есть символ» — код игры; здесь — что наш первый и печётся сам
            if (!font.equals("alt")) {
                var baked = new ArrayList<GlyphBitmap>();
                var st = new UnbakedGlyph.Stitcher() {
                    public net.minecraft.client.gui.font.glyphs.BakedGlyph stitch(GlyphInfo i, GlyphBitmap b) { baked.add(b); return null; }
                    public net.minecraft.client.gui.font.glyphs.BakedGlyph getMissing() { return null; }
                };
                list.get(0).provider().getGlyph('A').bake(st);
                check(baked.size() == 1 && baked.get(0) == p.getGlyph('A'), "глиф «A» печётся своей клеткой");
                check(list.get(0).provider().getGlyph(0x4E00) == null && list.get(1).provider().getGlyph(0x4E00) != null, "«一» — шрифтом игры");
            }
        }
        check(Fonts.filter(com.mojang.renderpearl.api.textures.FilterMode.NEAREST, Identifier.withDefaultNamespace("default/0"))
            == (p.smooth ? com.mojang.renderpearl.api.textures.FilterMode.LINEAR : com.mojang.renderpearl.api.textures.FilterMode.NEAREST), "выборка default");
        check(Fonts.filter(com.mojang.renderpearl.api.textures.FilterMode.NEAREST, Identifier.withDefaultNamespace("alt/0"))
            == com.mojang.renderpearl.api.textures.FilterMode.NEAREST, "выборка alt");
        System.out.println("шрифт Monocraft: " + n + " глифов, шаги и клетки = mc189_font.txt, поставщики default/uniform — наш первым, alt — как был");

        // ---- хотбар: спрайты в jar ----
        for (String[] s : new String[][]{{"hotbar", "182", "22"}, {"hotbar_selection", "24", "23"}}) {
            try (var in = LookCheck.class.getResourceAsStream("/assets/honoka/textures/gui/sprites/hud/" + s[0] + ".png")) {
                check(in != null, "нет спрайта " + s[0]);
                var i = ImageIO.read(in);
                check(i.getWidth() == Integer.parseInt(s[1]) && i.getHeight() == Integer.parseInt(s[2]), "размер " + s[0]);
            }
        }
        check(PatchesLook.Hotbar.sprite(Identifier.withDefaultNamespace("hud/hotbar")).getNamespace().equals("honoka"), "подмена хотбара");
        check(PatchesLook.Hotbar.sprite(Identifier.withDefaultNamespace("hud/heart/full")).getNamespace().equals("minecraft"), "лишняя подмена");

        // ---- экран загрузки: этапы по прогрессу и кадр в картинку ----
        Splash.load();
        Splash.state = Splash.LOAD;
        Splash.stage(0, 0);
        Splash.loading(0.5f, 1000);
        check(Splash.stage == 2, "этап при 50% — модели");
        double r = 0;
        for (int i = 0; i < 40; i++) r = Splash.ring(1000 + i * 16);
        check(Math.abs(r - 0.44) < 0.01, "кольцо при 50% ресурсов: " + r);
        Splash.loading(0.2f, 2000);
        check(Splash.stage == 2, "этап назад не ходит");
        int w = 1280, hh = 720;
        var shot = new BufferedImage(w, hh, BufferedImage.TYPE_INT_ARGB);
        var tex = new BufferedImage[]{Splash.img[0], Splash.img[1]};
        Splash.paint(w, hh, 1, r, 1500, (t, xy, uv, c) -> raster(shot, xy, uv, c, t < 0 ? null : tex[t]));
        check((shot.getRGB(5, 5) >>> 24) == 255 && (shot.getRGB(w - 5, hh - 5) >>> 24) == 255, "фон не на всё окно");
        int moon = shot.getRGB(w / 2, (int) (hh / 2.0 - Math.min(hh, w * .75) * .10)), bg = shot.getRGB(5, hh / 2);
        check(moon != bg, "нет луны");
        Path out = Path.of(a[1]);
        Files.createDirectories(out.toAbsolutePath().getParent());
        ImageIO.write(shot, "png", out.toFile());
        Splash.state = Splash.IDLE;
        System.out.println("экран загрузки: этапы, кольцо, кадр " + w + "×" + hh + " → " + out);
    }

    /** Четвёрка (0-1-2, 2-3-0) в картинку: цвет × текстура (ближайшая), смешивание по альфе. */
    static void raster(BufferedImage img, float[] xy, float[] uv, int col, BufferedImage t) {
        int[][] tri = {{0, 1, 2}, {2, 3, 0}};
        for (int[] q : tri) {
            double ax = xy[2 * q[0]], ay = xy[2 * q[0] + 1], bx = xy[2 * q[1]], by = xy[2 * q[1] + 1], dx = xy[2 * q[2]], dy = xy[2 * q[2] + 1];
            double area = (bx - ax) * (dy - ay) - (by - ay) * (dx - ax);
            if (Math.abs(area) < 1e-9) continue;
            int x0 = (int) Math.max(0, Math.floor(Math.min(ax, Math.min(bx, dx)))), x1 = (int) Math.min(img.getWidth() - 1, Math.ceil(Math.max(ax, Math.max(bx, dx))));
            int y0 = (int) Math.max(0, Math.floor(Math.min(ay, Math.min(by, dy)))), y1 = (int) Math.min(img.getHeight() - 1, Math.ceil(Math.max(ay, Math.max(by, dy))));
            for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) {
                double px = x + 0.5 + 1.3e-4, py = y + 0.5 + 0.7e-4;
                double w0 = ((bx - px) * (dy - py) - (by - py) * (dx - px)) / area, w1 = ((dx - px) * (ay - py) - (dy - py) * (ax - px)) / area, w2 = 1 - w0 - w1;
                if (w0 < 0 || w1 < 0 || w2 < 0) continue;
                int c = col;
                if (t != null) {
                    double u = w0 * uv[2 * q[0]] + w1 * uv[2 * q[1]] + w2 * uv[2 * q[2]], v = w0 * uv[2 * q[0] + 1] + w1 * uv[2 * q[1] + 1] + w2 * uv[2 * q[2] + 1];
                    int tx = (int) Math.max(0, Math.min(t.getWidth() - 1, u * t.getWidth())), ty = (int) Math.max(0, Math.min(t.getHeight() - 1, v * t.getHeight()));
                    int s = t.getRGB(tx, ty), o = 0;
                    for (int k = 0; k < 32; k += 8) o |= ((c >>> k & 255) * (s >>> k & 255) / 255) << k;
                    c = o;
                }
                int al = c >>> 24;
                if (al == 0) continue;
                int d = img.getRGB(x, y), o = 0xFF000000;
                for (int k = 0; k < 24; k += 8) o |= ((c >> k & 255) * al + (d >> k & 255) * (255 - al)) / 255 << k;
                img.setRGB(x, y, o);
            }
        }
    }
}
