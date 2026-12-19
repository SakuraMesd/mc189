package honoka.loader26.kit;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Шрифт окон 1.8.9 — Monocraft (атлас loader/res/mc189_font.*, OFL; в jar — honoka26/, его кладёт resources.py) с
 * §-кодами, как FontRenderer 1.8.9: §0…§f — цвет (альфа прежняя), §r — сброс, §l — жирный (вторая копия +1), §o — наклон,
 * §n — подчёркнуто, §m — зачёркнуто, §k — мешанина.
 * Ширина — целая по символу (getStringWidth 1.8.9), шаг рисования — с дробью. Чего нет в атласе — шрифтом игры.
 */
final class Font189 {
    static final int MAX = 0x10000;
    static final short[] X = new short[MAX], Y = new short[MAX];
    static final float[] ADV = new float[MAX];
    static final boolean[] HAS = new boolean[MAX];
    static int cellH, capTop, texW, texH, tex;
    static float scale;
    static boolean ready, failed;
    static final int[] MC = {0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
        0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF};

    private Font189() {}

    static InputStream res(String name) {
        return Font189.class.getResourceAsStream("/honoka26/" + name);
    }

    static boolean init() {
        if (ready) return true;
        if (failed) return false;
        try (InputStream in = res("mc189_font.txt")) {
            if (in == null) throw new IllegalStateException("нет honoka26/mc189_font.txt в jar");
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String[] h = r.readLine().trim().split(" ");
            cellH = Integer.parseInt(h[0]);
            scale = Float.parseFloat(h[1]);
            capTop = Integer.parseInt(h[2]);
            texW = Integer.parseInt(h[3]);
            texH = Integer.parseInt(h[4]);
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
            ready = true;
        } catch (Throwable t) {
            failed = true;
            Kit.warn("шрифт окон Monocraft (остаётся шрифт игры)", t);
        }
        return ready;
    }

    private static int texture() {
        if (tex != 0) return tex;
        if (Gfx.headless) return tex = Soft.load(res("mc189_font.png"), true);
        try (InputStream in = res("mc189_font.png")) {
            tex = GL11.texture(NativeImage.read(in), true);
        } catch (Throwable t) {
            failed = true;
            Kit.warn("атлас шрифта окон", t);
        }
        return tex;
    }

    /** getCharWidth 1.8.9: целая ширина символа. */
    static int width(char c) {
        if (init() && HAS[c]) return Math.max(1, Math.round(ADV[c] * scale));
        if (Gfx.font == null) return 6;
        return Gfx.font.width(String.valueOf(c));
    }

    /** getStringWidth 1.8.9: §x не в счёт, жирный — +1 на символ. */
    static int width(String s) {
        if (s == null) return 0;
        int w = 0;
        boolean bold = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '§' && i + 1 < s.length()) {
                char k = Character.toLowerCase(s.charAt(++i));
                if (k == 'l') bold = true;
                else if (k == 'r' || "0123456789abcdef".indexOf(k) >= 0) bold = false;
                continue;
            }
            w += width(c) + (bold && c != ' ' ? 1 : 0);
        }
        return w;
    }

    /** drawString 1.8.9 без тени; argb — с альфой. */
    static void draw(String s, double x, double y, int argb) {
        if (s == null || s.isEmpty()) return;
        GL11.texts++;
        if (Gfx.headless) {
            Gfx.drawn.add(s);
            if (Soft.image == null) return; // снимок проверки — буквами атласа
        }
        int a = argb & 0xFF000000, c = argb;
        boolean bold = false, obf = false, ital = false, under = false, strike = false;
        List<double[]> lines = new ArrayList<>(); // черты: x0, x1, y, цвет
        int t = init() ? texture() : 0;
        double px = x;
        int prevTex = GL11.bound, prevColor = GL11.color;
        boolean prevOn = GL11.texOn, open = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '§' && i + 1 < s.length()) {
                char k = Character.toLowerCase(s.charAt(++i));
                int at = "0123456789abcdef".indexOf(k);
                if (at >= 0) {
                    c = a | MC[at];
                    bold = obf = ital = under = strike = false;
                } else if (k == 'r') {
                    c = argb;
                    bold = obf = ital = under = strike = false;
                } else if (k == 'l') bold = true;
                else if (k == 'k') obf = true;
                else if (k == 'o') ital = true;
                else if (k == 'n') under = true;
                else if (k == 'm') strike = true;
                continue;
            }
            if (obf && ch > ' ' && HAS[ch]) ch = (char) ('A' + (int) (Math.random() * 26));
            if (t == 0 || !HAS[ch]) { // нет в атласе — шрифтом игры, тем же местом строки
                if (open) {
                    GL11.glEnd();
                    open = false;
                }
                String one = String.valueOf(ch);
                Gfx.text(one, px, y, c, false);
                if (bold) Gfx.text(one, px + 1, y, c, false);
                double nx = px + Gfx.width(one) + (bold ? 1 : 0);
                if (under) lines.add(new double[] {px, nx, y + 8, c});
                if (strike) lines.add(new double[] {px, nx, y + 4, c});
                px = nx;
                continue;
            }
            float adv = ADV[ch] * scale;
            if (ch != ' ') {
                if (!open) { // буквы подряд — одним элементом
                    GL11.glEnable(GL11.GL_TEXTURE_2D);
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, t);
                    GL11.glBegin(GL11.GL_QUADS);
                    open = true;
                }
                glyph(t, ch, px, y, c, ital);
                if (bold) glyph(t, ch, px + 1, y, c, ital);
            }
            double nx = px + adv + (bold && ch != ' ' ? 1 : 0);
            if (under) lines.add(new double[] {px, nx, y + 8, c});
            if (strike) lines.add(new double[] {px, nx, y + 4, c});
            px = nx;
        }
        if (open) GL11.glEnd();
        if (!lines.isEmpty()) {
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            for (double[] l : lines) Ui.rect(l[0], l[2], l[1] - l[0], 1, (int) (long) l[3]);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
        }
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
        GL11.color = prevColor;
        if (!prevOn) GL11.glDisable(GL11.GL_TEXTURE_2D);
    }

    /** Буква атласа; наклон — как 1.8.9: верх +1, низ −1. */
    private static void glyph(int t, char ch, double px, double y, int c, boolean ital) {
        double gx = px, gy = y - capTop * scale, sk = ital ? 1 : 0;
        double cw = Math.ceil(ADV[ch]) + 2, w = cw * scale, h = cellH * scale;
        double u0 = X[ch] / (double) texW, v0 = Y[ch] / (double) texH, u1 = (X[ch] + cw) / texW, v1 = (Y[ch] + cellH) / (double) texH;
        GL11.color = c;
        GL11.glTexCoord2d(u0, v0);
        GL11.glVertex2d(gx + sk, gy);
        GL11.glTexCoord2d(u0, v1);
        GL11.glVertex2d(gx - sk, gy + h);
        GL11.glTexCoord2d(u1, v1);
        GL11.glVertex2d(gx + w - sk, gy + h);
        GL11.glTexCoord2d(u1, v0);
        GL11.glVertex2d(gx + w + sk, gy);
    }
}
