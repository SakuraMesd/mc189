package mc189.loader;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Проверка вкладки TaCZ и страниц творческого инвентаря без окна (loader/src-mc/Mc189Tab.java, Mc189Creative.java):
 * вставки в CreativeTabs/GuiContainerCreative, массив вкладок, предметы "tab":"tacz" из поддельного пакета во вкладке,
 * иконка, клик/подсказка/листание по страницам; без OptiFine — картинка окна на странице 2 (game/creative-tacz-test.png).
 */
final class VerifyCreative {
    static Boolean shotOk;
    static final String[] HOOKS = {"tabs", "init", "drawTab", "overTab", "hoverTab", "initGui", "action", "drawPage"};

    static void p(String s) {
        System.out.println("VERIFY: вкладка TaCZ: " + s);
    }

    /** После поддельного пакета MC189|Items (VerifyItems.run): в нём 5200/5201 с "tab":"tacz". */
    static int run(ClassLoader lcl) {
        int fail = 0;
        StringBuilder miss = new StringBuilder();
        for (String h : HOOKS) if (!Boolean.TRUE.equals(HookTransformer.injectedCreative.get(h))) miss.append(" ").append(h);
        p("вставки CreativeTabs/GuiContainerCreative " + (HOOKS.length - (miss.length() == 0 ? 0 : miss.toString().trim().split(" ").length)) + "/" + HOOKS.length
                + (miss.length() == 0 ? " (массив 12→14, Mc189Tab.init, drawTab, isMouseOverTab, подсказка, initGui, actionPerformed, drawScreen)" : " НЕТ:" + miss));
        if (miss.length() > 0) fail++;
        try {
            List<String> out = new ArrayList<String>();
            int f = 0;
            Throwable err = null;
            try {
                f = (Integer) Class.forName("Mc189CreativeTest", true, lcl).getMethod("logic", List.class).invoke(null, out);
            } catch (Throwable e) {
                err = e;
            }
            for (String s : out) p(s);
            if (err != null) {
                Throwable c = err;
                while (c.getCause() != null) c = c.getCause();
                p("ОШИБКА " + c);
                c.printStackTrace(System.out);
                f++;
            }
            fail += f;
        } catch (Throwable e) {
            p("ОШИБКА " + e);
            fail++;
        }
        return fail;
    }

    /**
     * Окно на странице 2 (выбрана TaCZ) — настоящая отрисовка игры в невидимом GL-контексте, масштаб 3. Контекст
     * общий с картинкой предметов (VerifyItems: атлас, шрифт). Проверка по точкам: вкладка TaCZ в колонке 0 нарисована,
     * колонки 1..4 сверху и 0..4 снизу пустые (ванильные скрыты), поиск и инвентарь на месте, «2/2» и предметы есть.
     */
    static Boolean shot(ClassLoader lcl, Object pbuffer, Object[] r, Object fr) {
        if (r == null || r.length < 3 || fr == null) return null;
        try {
            final int S = 3, w = 240, h = 250, W = w * S, H = h * S;
            new org.lwjgl.opengl.Pbuffer(W, H, new org.lwjgl.opengl.PixelFormat(8, 24, 0), (org.lwjgl.opengl.Drawable) pbuffer).makeCurrent();
            org.lwjgl.opengl.GL11.glViewport(0, 0, W, H);
            org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_PROJECTION);
            org.lwjgl.opengl.GL11.glLoadIdentity();
            org.lwjgl.opengl.GL11.glOrtho(0, w, h, 0, 1000, 3000);
            org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_MODELVIEW);
            org.lwjgl.opengl.GL11.glLoadIdentity();
            org.lwjgl.opengl.GL11.glTranslatef(0, 0, -2000);
            org.lwjgl.opengl.GL11.glClearColor(0.0625f, 0.0625f, 0.0625f, 1f); // тёмный фон за окном (как drawDefaultBackground)
            org.lwjgl.opengl.GL11.glClear(org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT | org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT);
            Class<?> test = Class.forName("Mc189CreativeTest", true, lcl);
            Class<?> mine = Class.forName("Mc189Creative", true, lcl);
            int draws0 = mine.getField("draws").getInt(null);
            Object[] res = (Object[]) test.getMethod("draw", Object.class, Object.class, Object.class, int.class, int.class).invoke(null, r[0], r[2], fr, w, h);
            int draws = mine.getField("draws").getInt(null) - draws0;
            Object g = res[0];
            Class<?> cont = Class.forName("ayl", false, lcl);
            java.lang.reflect.Field fi = cont.getDeclaredField("i"), fr2 = cont.getDeclaredField("r");
            fi.setAccessible(true);
            fr2.setAccessible(true);
            int left = fi.getInt(g), top = fr2.getInt(g);
            java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(W * H * 4);
            org.lwjgl.opengl.GL11.glReadPixels(0, 0, W, H, org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, buf);
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(W, H, java.awt.image.BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < H; y++)
                for (int x = 0; x < W; x++) {
                    int o = ((H - 1 - y) * W + x) * 4;
                    img.setRGB(x, y, (buf.get(o) & 255) << 16 | (buf.get(o + 1) & 255) << 8 | (buf.get(o + 2) & 255));
                }
            File out = new File(net.minecraft.launchwrapper.Launch.minecraftHome, "creative-tacz-test.png");
            javax.imageio.ImageIO.write(img, "png", out);
            // точки не фона в прямоугольнике вкладки: колонка c (0..5), верх/низ (как GuiContainerCreative.func_147051_a)
            int bg = img.getRGB(2, 2) & 0xFFFFFF;
            int[] top6 = new int[6], bot6 = new int[6];
            for (int c = 0; c < 6; c++) {
                int x = c == 5 ? left + 195 - 28 : left + 28 * c + c;
                top6[c] = count(img, bg, S, x + 4, top - 28 + 4, 20, 20);
                bot6[c] = count(img, bg, S, x + 4, top + 136 + 4, 20, 20);
            }
            int label = count(img, bg, S, left + 195 / 2 - 8, top - 44, 16, 8);
            int slot0 = count2(img, 0x8B8B8B, S, left + 9, top + 18, 16, 16), slot1 = count2(img, 0x8B8B8B, S, left + 27, top + 18, 16, 16);
            int btnL = count(img, bg, S, left, top - 50, 20, 20), btnR = count(img, bg, S, left + 195 - 20, top - 50, 20, 20);
            boolean hiddenOk = true;
            // на 2-й странице сверху две свои вкладки: TaCZ (колонка 0) и «Cadance» (колонка 1); остальные места пусты
            for (int c = 1; c < 5; c++) if ((c > 1 && top6[c] > 0) || bot6[c] > 0) hiddenOk = false;
            if (bot6[0] > 0) hiddenOk = false;
            int min = 20 * 20 * S * S / 3;
            int tz = 0; // предметов TaCZ в пакете (настоящий пакет сервера может быть ещё без них)
            for (com.google.gson.JsonObject d : Items.defs.values()) if ("tacz".equals(Items.str(d, "tab", null))) tz++;
            boolean slots = (tz < 1 || slot0 > 0) && (tz < 2 || slot1 > 0);
            boolean good = hiddenOk && top6[0] > min && top6[1] > min && top6[5] > min && bot6[5] > min && label > 0 && slots && btnL > min && btnR > min && draws == 1;
            p("окно на странице 2 → " + out + ": точек вкладки TaCZ " + top6[0] + ", Cadance " + top6[1] + ", поиска " + top6[5] + ", инвентаря " + bot6[5]
                    + ", скрытых (колонки 2..4 сверху, 0..4 снизу) " + (hiddenOk ? "пусто" : "НЕ ПУСТО " + java.util.Arrays.toString(top6) + java.util.Arrays.toString(bot6))
                    + "; «2/2» " + label + ", кнопки " + btnL + "/" + btnR + ", предметов TaCZ в пакете " + tz + ", в слотах 1–2 " + slot0 + "/" + slot1 + (good ? " — верно" : " — НЕВЕРНО"));
            return good;
        } catch (Throwable e) {
            Throwable c = e;
            while (c.getCause() != null) c = c.getCause();
            p("картинку окна не сделать: " + c);
            c.printStackTrace(System.out);
            return Boolean.FALSE;
        }
    }

    /** точек, отличных от фона, в прямоугольнике (координаты окна) */
    static int count(java.awt.image.BufferedImage img, int bg, int S, int x0, int y0, int w, int h) {
        int n = 0;
        for (int y = Math.max(0, y0 * S); y < Math.min(img.getHeight(), (y0 + h) * S); y++)
            for (int x = Math.max(0, x0 * S); x < Math.min(img.getWidth(), (x0 + w) * S); x++)
                if (Math.abs((img.getRGB(x, y) & 255) - (bg & 255)) > 6) n++;
        return n;
    }

    static int count2(java.awt.image.BufferedImage img, int bg, int S, int x0, int y0, int w, int h) {
        int n = 0;
        for (int y = y0 * S; y < (y0 + h) * S; y++)
            for (int x = x0 * S; x < (x0 + w) * S; x++) if ((img.getRGB(x, y) & 0xFFFFFF) != bg) n++;
        return n;
    }

    private VerifyCreative() {}
}
