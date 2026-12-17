package mc189.loader;

import net.minecraft.launchwrapper.Launch;
import org.lwjgl.opengl.GL11;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Свой шрифт (Monocraft: TTF → атлас, tools/make_font.py) для ВСЕГО текста игры: меню, чат, предметы, таблички.
 * Вшито в начало FontRenderer.renderChar / getCharWidth (и getCharWidthFloat у OptiFine): если символ есть в нашем
 * шрифте — рисуем и меряем сами, иначе игра как обычно. Кнопка «Юникод» на это не влияет. Только основной шрифт
 * (textures/font/ascii.png), «галактический» шрифт стола зачарований остаётся как был.
 */
public final class Fonts {
    static final int MAX = 0x10000;
    static final short[] X = new short[MAX], Y = new short[MAX];
    static final float[] ADV = new float[MAX];
    static final boolean[] HAS = new boolean[MAX];
    static int cellH, capTop, texW, texH;
    static float scale;
    /** атлас крупнее экрана, фильтр линейный (заглавная 28 текселей; у пиксельного шрифта точка = 4×4) */
    static boolean smooth;
    static boolean ready, failed;

    static Object main;      // основной FontRenderer (узнаём по текстуре ascii.png)
    static Object notMainA, notMainB;
    static Field fPosX, fPosY, fTex, fEngine;
    static Method bind;
    static Object atlas;     // ResourceLocation атласа

    static boolean init(Object fr) {
        if (ready) return true;
        if (failed) return false;
        try {
            InputStream in = Fonts.class.getResourceAsStream("/mc189_font.txt");
            BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            String[] h = r.readLine().trim().split(" ");
            cellH = Integer.parseInt(h[0]);
            scale = Float.parseFloat(h[1]);
            capTop = Integer.parseInt(h[2]);
            texW = Integer.parseInt(h[3]);
            texH = Integer.parseInt(h[4]);
            smooth = h.length > 5 && h[5].equals("1");
            for (String l; (l = r.readLine()) != null; ) {
                String[] p = l.trim().split(" ");
                if (p.length < 4) continue;
                int c = Integer.parseInt(p[0]);
                if (c < 0 || c >= MAX) continue;
                X[c] = (short) Integer.parseInt(p[1]);
                Y[c] = (short) Integer.parseInt(p[2]);
                ADV[c] = Float.parseFloat(p[3]);
                HAS[c] = true;
            }
            r.close();
            ClassLoader cl = Launch.classLoader;
            Class<?> cFr = Class.forName("avn", false, cl), cLoc = Class.forName("jy", false, cl), cTm = Class.forName("bmj", false, cl);
            fPosX = cFr.getDeclaredField("i");
            fPosY = cFr.getDeclaredField("j");
            fTex = cFr.getDeclaredField("g");
            fEngine = cFr.getDeclaredField("h");
            for (Field f : new Field[] {fPosX, fPosY, fTex, fEngine}) f.setAccessible(true);
            bind = cTm.getMethod("a", cLoc);
            Constructor<?> k = cLoc.getConstructor(String.class);
            atlas = k.newInstance("textures/font/mc189_font.png");
            ready = true;
            System.out.println("[font] свой шрифт: " + count() + " символов");
        } catch (Throwable t) {
            failed = true;
            System.err.println("[font] шрифт не подключился, остаётся шрифт игры: " + t);
        }
        return ready;
    }

    static int count() {
        int n = 0;
        for (boolean b : HAS) if (b) n++;
        return n;
    }

    /** Этот FontRenderer — основной (не «галактический»)? */
    static boolean isMain(Object fr) {
        if (fr == main) return true;
        if (fr == notMainA || fr == notMainB) return false;
        try {
            Object tex = fTex.get(fr);
            boolean m = tex != null && tex.toString().endsWith("textures/font/ascii.png");
            if (m) main = fr;
            else if (notMainA == null) notMainA = fr;
            else notMainB = fr;
            return m;
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean ours(Object fr, char c) {
        return c < MAX && init(fr) && HAS[c] && isMain(fr);
    }

    /** renderChar: рисует символ на (posX, posY), возвращает шаг; −1 — не наш символ, рисует игра. */
    public static float render(Object fr, char c, boolean italic) {
        if (!ours(fr, c)) return -1f;
        try {
            float adv = ADV[c] * scale; // шаг с дробью, как getCharWidthFloat у OptiFine — ширина строки сходится
            if (c == ' ') return adv;
            float x = fPosX.getFloat(fr), y = fPosY.getFloat(fr) - capTop * scale;
            Object engine = fEngine.get(fr);
            bind.invoke(engine, atlas);
            if (smooth) mipmaps(engine); // линейный фильтр
            float u0 = X[c] / (float) texW, v0 = Y[c] / (float) texH;
            // клетка глифа шире шага (выступы «j», «f», курсив) — рисуем её целиком
            float cw = (float) Math.ceil(ADV[c]) + 2;
            float u1 = (X[c] + cw) / (float) texW, v1 = (Y[c] + cellH) / (float) texH;
            float w = cw * scale, h = cellH * scale, sh = italic ? 1f : 0f;
            GL11.glBegin(GL11.GL_TRIANGLE_STRIP);
            GL11.glTexCoord2f(u0, v0);
            GL11.glVertex3f(x + sh, y, 0f);
            GL11.glTexCoord2f(u0, v1);
            GL11.glVertex3f(x - sh, y + h, 0f);
            GL11.glTexCoord2f(u1, v0);
            GL11.glVertex3f(x + w + sh, y, 0f);
            GL11.glTexCoord2f(u1, v1);
            GL11.glVertex3f(x + w - sh, y + h, 0f);
            GL11.glEnd();
            return adv;
        } catch (Throwable t) {
            return -1f;
        }
    }

    /**
     * Сглаженный шрифт: атлас крупный (заглавная 28 текселей), линейный фильтр — при масштабе интерфейса 2 это ровно
     * половина, чисто. (Мип-уровни пробовал: у текстуры игры они ломают прозрачность — сплошные прямоугольники.)
     */
    static void mipmaps(Object engine) {
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
    }

    /** getCharWidth: целая ширина; −1 — не наш символ. */
    public static int width(Object fr, char c) {
        return ours(fr, c) ? Math.max(1, Math.round(ADV[c] * scale)) : -1; // целая — для старой раскладки игры
    }

    /** getCharWidthFloat (OptiFine): ширина как у renderChar; −1 — не наш. */
    public static float widthF(Object fr, char c) {
        return ours(fr, c) ? ADV[c] * scale : -1f;
    }

    /**
     * Надпись кнопки игры (GuiButton, вместо drawCenteredString): cx — середина кнопки, w — её ширина.
     * Длинная («Расширенные настройки графики…») — мельче, чтобы не залезала на соседнюю кнопку.
     */
    public static void button(Object gui, Object fr, String s, int cx, int y, int color, int w) {
        try {
            Ui.ensure(fr);
            int tw = Ui.width(fr, s);
            double k = tw <= w - 4 ? 1 : Math.max(0.5, (w - 4) / (double) tw);
            if (k == 1) {
                Ui.mDraw.invoke(fr, s, (float) (cx - tw / 2), (float) y, color, true);
                return;
            }
            GL11.glPushMatrix();
            GL11.glTranslated(cx - tw * k / 2, y + 3.5 * (1 - k), 0);
            GL11.glScaled(k, k, 1);
            Ui.mDraw.invoke(fr, s, 0f, 0f, color, true);
            GL11.glPopMatrix();
        } catch (Exception e) {
            throw new IllegalStateException("надпись кнопки: " + e, e);
        }
    }

    private Fonts() {}
}
