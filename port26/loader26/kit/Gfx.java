package honoka.loader26.kit;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix3x2f;

/** Кадр окна 1.8.9 в GuiGraphicsExtractor 26.4.1: свои элементы, надписи шрифтом игры, предметы — под матрицей GL11. */
public final class Gfx {
    /** нынешний кадр; null — проверка без окна */
    static GuiGraphicsExtractor g;
    static Font font;
    static int guiScale = 1;
    /** проверка без игры: ничего не рисуется, пакеты — в Kit.sink */
    public static boolean headless;
    /** проверка: надписи кадра */
    static final List<String> drawn = new ArrayList<>();
    private static Field fState;

    private Gfx() {}

    static void begin(GuiGraphicsExtractor gg) {
        g = gg;
        if (gg != null) {
            Minecraft mc = Minecraft.getInstance();
            font = mc.font;
            guiScale = Math.max(1, mc.getWindow().getGuiScale());
        }
        drawn.clear();
        GL11.frame(guiScale);
    }

    static void end() {
        GL11.flushUploads();
        g = null;
    }

    static void add(GuiElementRenderState e) {
        try {
            if (fState == null) {
                fState = GuiGraphicsExtractor.class.getDeclaredField("guiRenderState");
                fState.setAccessible(true);
            }
            ((GuiRenderState) fState.get(g)).addGuiElement(e);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Matrix3x2f pose(double x, double y, double k) {
        double[] m = GL11.m;
        return new Matrix3x2f((float) (m[0] * k), (float) (m[1] * k), (float) (m[2] * k), (float) (m[3] * k),
            (float) GL11.tx(x, y), (float) GL11.ty(x, y));
    }

    /** Обрезка Kit.clip для надписей и предметов (их рисует сама игра). */
    private static boolean cut() {
        double[] s = GL11.scissor;
        if (s == null) return false;
        g.enableScissor((int) Math.round(s[0]), (int) Math.round(s[1]), (int) Math.round(s[2]), (int) Math.round(s[3]));
        return true;
    }

    static int width(String s) {
        if (s == null) return 0;
        if (font == null) return s.length() * 6; // без игры — оценка, как в 1.8.9
        return font.width(s);
    }

    /** Строка шрифтом игры в точке (x, y) нынешней матрицы; argb — с прозрачностью. */
    static void text(String s, double x, double y, int argb, boolean shadow) {
        if (s == null || s.isEmpty()) return;
        GL11.texts++;
        if (g == null) {
            drawn.add(s);
            return;
        }
        if ((argb >>> 24) == 0) return;
        var p = g.pose();
        p.pushMatrix();
        p.identity();
        boolean c = cut();
        p.set(pose(x, y, 1));
        g.text(font, s, 0, 0, argb, shadow);
        p.popMatrix();
        if (c) g.disableScissor();
    }

    /** Предмет в клетке size×size (левый верх x, y). */
    static void item(ItemStack st, double x, double y, double size) {
        if (g == null || st == null || st.isEmpty()) return;
        var p = g.pose();
        p.pushMatrix();
        p.identity();
        boolean c = cut();
        p.set(pose(x, y, size / 16));
        g.item(st, 0, 0);
        p.popMatrix();
        if (c) g.disableScissor();
    }
}
