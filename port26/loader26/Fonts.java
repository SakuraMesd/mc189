package honoka.loader26;

import com.mojang.blaze3d.font.GlyphBitmap;
import com.mojang.blaze3d.font.GlyphInfo;
import com.mojang.blaze3d.font.GlyphProvider;
import com.mojang.blaze3d.font.UnbakedGlyph;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.ints.IntSets;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ActiveTextCollector;
import net.minecraft.client.gui.TextAlignment;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.font.FontOption;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.joml.Matrix3x2f;

/**
 * Шрифт и надписи кнопок как в 1.8.9 (loader Fonts.java).
 * Шрифт: Monocraft — тот же атлас 1.8.9 (mc189_font.png/.txt, OFL; PanelData.atlas), пиксель в пиксель: клетка глифа
 * ceil(шаг)+2 × высота ячейки, масштаб 0.25, верх букв на capTop·масштаб выше строки, шаг дробный из таблицы.
 * Подключается первым поставщиком шрифтов minecraft:default и minecraft:uniform (кнопка «Юникод» не влияет, как в 1.8.9),
 * в FontManager.createFontSet (правка lookFont). «Галактический» (alt) и прочие — как были. Чего нет в атласе — шрифтом игры.
 * Выборка у текстур этих шрифтов — линейная, как Fonts.mipmaps 1.8.9 (правка lookFontFilter).
 */
public final class Fonts {
    private Fonts() {}

    static volatile Provider provider;
    static boolean failed;

    /** Правка lookFont: начало FontManager.createFontSet — свой поставщик первым у шрифта игры. */
    public static List<GlyphProvider.Conditional> providers(Identifier id, List<GlyphProvider.Conditional> list) {
        if (!ours(id)) return list;
        Provider p = provider();
        if (p == null) return list;
        var out = new ArrayList<GlyphProvider.Conditional>(list.size() + 1);
        out.add(new GlyphProvider.Conditional(p, FontOption.Filter.ALWAYS_PASS));
        out.addAll(list);
        return out;
    }

    static boolean ours(Identifier id) {
        return id != null && id.getNamespace().equals("minecraft") && (id.getPath().equals("default") || id.getPath().equals("uniform"));
    }

    /** Правка lookFontFilter: FontTexture(…, id «default/0»…) — линейная выборка у текстур нашего шрифта. */
    public static FilterMode filter(FilterMode mode, Identifier texture) {
        if (texture == null || provider == null || !provider.smooth) return mode;
        String path = texture.getPath();
        return texture.getNamespace().equals("minecraft") && (path.startsWith("default/") || path.startsWith("uniform/"))
            ? FilterMode.LINEAR : mode;
    }

    static synchronized Provider provider() {
        if (provider != null || failed) return provider;
        try {
            var a = PanelData.atlas();
            if (a == null) throw new IllegalStateException("нет атласа honoka26/mc189_font.*");
            provider = new Provider(a);
            Log.line("шрифт Monocraft 1.8.9: " + provider.glyphs.size() + " символов");
        } catch (Throwable t) {
            failed = true;
            Log.error("шрифт Monocraft (остаётся шрифт игры)", t);
        }
        return provider;
    }

    /** Поставщик глифов из атласа 1.8.9; пиксели атласа — в памяти (ARGB), в текстуру шрифта — по одному глифу. */
    static final class Provider implements GlyphProvider {
        final Int2ObjectOpenHashMap<Glyph> glyphs = new Int2ObjectOpenHashMap<>();
        final int[] argb;
        final int texW, cellH;
        final float scale, capTop;
        final boolean smooth;

        Provider(PanelData.Atlas a) {
            texW = a.img().getWidth();
            argb = a.img().getRGB(0, 0, texW, a.img().getHeight(), null, 0, texW);
            cellH = a.cell();
            scale = (float) (9 / a.line()); // PanelData: line = 9 / масштаб
            capTop = a.cap();
            smooth = a.smooth();
            a.glyphs().forEach((c, g) -> glyphs.put((int) c, new Glyph(this, (int) g[0], (int) g[1], g[2])));
        }

        @Override public UnbakedGlyph getGlyph(int c) { return glyphs.get(c); }
        @Override public IntSet getSupportedGlyphs() { return IntSets.unmodifiable(glyphs.keySet()); }
        @Override public void close() {} // общий для default и uniform, живёт всю игру
    }

    /** Глиф: шаг — ADV·масштаб (6 у большинства), клетка ceil(ADV)+2 текселей (выступы «j», «f», курсив). */
    record Glyph(Provider p, int x, int y, float adv) implements UnbakedGlyph, GlyphBitmap {
        @Override public GlyphInfo info() { return GlyphInfo.simple(adv * p.scale); }
        @Override public BakedGlyph bake(UnbakedGlyph.Stitcher s) { return s.stitch(info(), this); }
        @Override public int getPixelWidth() { return (int) Math.ceil(adv) + 2; }
        @Override public int getPixelHeight() { return p.cellH; }
        @Override public boolean isColored() { return true; }
        @Override public float getOversample() { return 1 / p.scale; }
        @Override public float getBearingLeft() { return 0; }
        /** верх клетки = y − capTop·масштаб (Fonts.render 1.8.9); у игры верх = 7 − bearingTop */
        @Override public float getBearingTop() { return 7 + p.capTop * p.scale; }
        /** пиксель клетки (ARGB); за краем атласа — пусто */
        int pixel(int i, int j) {
            int px = x + i, py = y + j, h = p.argb.length / p.texW;
            return px < p.texW && py < h ? p.argb[py * p.texW + px] : 0;
        }
        @Override public void upload(int tx, int ty, GpuTexture tex) {
            int w = getPixelWidth(), h = getPixelHeight();
            try (var img = new NativeImage(w, h, false)) {
                for (int j = 0; j < h; j++) for (int i = 0; i < w; i++) img.setPixel(i, j, pixel(i, j));
                img.writeToGpuTexture(RenderSystem.getDevice().createCommandEncoder(), tex, 0, 0, tx, ty);
            }
        }
    }

    /**
     * Правка lookButton: начало AbstractWidget.extractScrollingStringOverContents (надпись кнопки, ползунка).
     * Влезает — как игра (по середине); длинная — мельче, до половины (Fonts.button 1.8.9), вместо прокрутки 26.
     * true — нарисовано, игре не надо.
     */
    public static boolean button(AbstractWidget w, ActiveTextCollector out, Component text, int margin) {
        try {
            var mc = Minecraft.getInstance();
            if (mc == null || mc.font == null || text == null) return false;
            int tw = mc.font.width(text), room = w.getWidth() - 2 * margin;
            if (tw <= room || tw <= 0) return false;
            double k = Math.max(0.5, room / (double) tw);
            double cx = w.getX() + w.getWidth() / 2.0;
            int y = (w.getY() + w.getY() + w.getHeight() - 9) / 2 + 1; // как ActiveTextCollector.defaultScrollingHelper
            var params = out.defaultParameters();
            var pose = new Matrix3x2f(params.pose()).translate((float) (cx - tw * k / 2), (float) (y + 3.5 * (1 - k))).scale((float) k);
            out.accept(TextAlignment.LEFT, 0, 0, params.withPose(pose), text.getVisualOrderText());
            return true;
        } catch (Throwable t) {
            Log.error("надпись кнопки", t);
            return false;
        }
    }
}
