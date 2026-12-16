package ink.hoka.holo;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL14;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Шрифты голограмм: свой шрифт игры (атлас загрузчика) и TTF/OTF с сервера (глифы рисует AWT). Единица — высота строки. */
final class Fonts {
    /** Буква: место в атласе; рамка и шаг — в долях высоты строки. */
    static final class Glyph {
        float u0, v0, u1, v1, x0, y0, w, h, adv;
    }

    abstract static class Face {
        int tex = -1;

        abstract Glyph glyph(int cp);

        abstract int texture();

        /** жирный — вторым проходом со сдвигом */
        boolean fakeBold() {
            return true;
        }

        void free() {
            if (tex >= 0) GL11.glDeleteTextures(tex);
            tex = -1;
        }
    }

    private static final class Atlas extends Face {
        final Map<Integer, Glyph> glyphs = new HashMap<>();
        BufferedImage img;

        Atlas() throws Exception {
            Class<?> home = mc189.loader.HoloText.class;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(home.getResourceAsStream("/mc189_font.txt"), StandardCharsets.UTF_8))) {
                String[] h = r.readLine().trim().split(" ");
                int cellH = Integer.parseInt(h[0]), capTop = Integer.parseInt(h[2]), tw = Integer.parseInt(h[3]), th = Integer.parseInt(h[4]);
                float line = 9f / Float.parseFloat(h[1]); // строка игры — 9 единиц интерфейса
                for (String l; (l = r.readLine()) != null; ) {
                    String[] p = l.trim().split(" ");
                    if (p.length < 4) continue;
                    float x = Integer.parseInt(p[1]), y = Integer.parseInt(p[2]), adv = Float.parseFloat(p[3]), cw = (float) Math.ceil(adv) + 2;
                    Glyph g = new Glyph();
                    g.u0 = x / tw;
                    g.v0 = y / th;
                    g.u1 = (x + cw) / tw;
                    g.v1 = (y + cellH) / th;
                    g.y0 = -capTop / line;
                    g.w = cw / line;
                    g.h = cellH / line;
                    g.adv = adv / line;
                    glyphs.put(Integer.parseInt(p[0]), g);
                }
            }
            try (InputStream in = home.getResourceAsStream("/assets/minecraft/textures/font/mc189_font.png")) {
                img = ImageIO.read(in);
            }
        }

        @Override
        Glyph glyph(int cp) {
            Glyph g = glyphs.get(cp);
            return g != null ? g : glyphs.get((int) '?');
        }

        @Override
        int texture() {
            if (tex < 0) tex = upload(img, true);
            return tex;
        }
    }

    private static final class Ttf extends Face {
        static final int PX = 64, W = 2048, H = 2048, GUTTER = 8;
        final java.awt.Font font;
        final FontMetrics fm;
        final BufferedImage atlas = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        final Map<Integer, Glyph> glyphs = new HashMap<>();
        final float line;
        int cx = 1, cy = 1, rowH, lo = Integer.MAX_VALUE, hi = -1;

        Ttf(java.awt.Font base) {
            int[] row = new int[W];
            Arrays.fill(row, 0x00FFFFFF); // прозрачный белый: усреднение вдали не даёт тёмной каймы
            for (int y = 0; y < H; y++) atlas.setRGB(0, y, W, 1, row, 0, W);
            font = base.deriveFont((float) PX);
            Graphics2D g = atlas.createGraphics();
            fm = g.getFontMetrics(font);
            g.dispose();
            line = fm.getAscent() + fm.getDescent();
        }

        @Override
        boolean fakeBold() {
            return false;
        }

        @Override
        Glyph glyph(int cp) {
            Glyph gl = glyphs.get(cp);
            if (gl != null) return gl;
            String s = new String(Character.toChars(cp));
            int adv = fm.stringWidth(s), pad = 4, gw = Math.max(1, adv) + pad * 2 + PX / 4, gh = fm.getAscent() + fm.getDescent() + pad * 2;
            if (cx + gw >= W) {
                cx = 1;
                cy += rowH + GUTTER;
                rowH = 0;
            }
            if (cy + gh >= H) return null; // атлас кончился
            Graphics2D g = atlas.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            g.setFont(font);
            g.setColor(Color.WHITE);
            g.drawString(s, cx + pad, cy + pad + fm.getAscent());
            g.dispose();
            gl = new Glyph();
            gl.u0 = (float) cx / W;
            gl.v0 = (float) cy / H;
            gl.u1 = (float) (cx + gw) / W;
            gl.v1 = (float) (cy + gh) / H;
            gl.x0 = gl.y0 = -pad / line;
            gl.w = gw / line;
            gl.h = gh / line;
            gl.adv = adv / line;
            glyphs.put(cp, gl);
            lo = Math.min(lo, cy);
            hi = Math.max(hi, cy + gh);
            cx += gw + GUTTER;
            rowH = Math.max(rowH, gh);
            return gl;
        }

        @Override
        int texture() {
            if (tex < 0) tex = upload(atlas, true);
            else if (hi >= lo) {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
                GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, lo, W, hi - lo + 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, bytes(atlas, 0, lo, W, hi - lo + 1));
            }
            lo = Integer.MAX_VALUE;
            hi = -1;
            return tex;
        }
    }

    static ByteBuffer bytes(BufferedImage img, int x, int y, int w, int h) {
        return bytes(img.getRGB(x, y, w, h, null, 0, w), w, 0, 0, w, h);
    }

    /** Кусок точек ARGB шириной строки stride → RGBA. */
    static ByteBuffer bytes(int[] px, int stride, int x, int y, int w, int h) {
        byte[] b = new byte[w * h * 4];
        for (int j = 0, o = 0; j < h; j++)
            for (int i = 0; i < w; i++) {
                int p = px[(y + j) * stride + x + i];
                b[o++] = (byte) (p >> 16);
                b[o++] = (byte) (p >> 8);
                b[o++] = (byte) p;
                b[o++] = (byte) (p >>> 24);
            }
        ByteBuffer r = BufferUtils.createByteBuffer(b.length);
        r.put(b).flip();
        return r;
    }

    /** Картинка → текстура; больше 2048 по стороне — уменьшить. */
    static int upload(BufferedImage img, boolean smooth) {
        int max = Math.min(2048, Math.max(256, GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE)));
        if (img.getWidth() > max || img.getHeight() > max) {
            double k = (double) max / Math.max(img.getWidth(), img.getHeight());
            BufferedImage s = new BufferedImage(Math.max(1, (int) (img.getWidth() * k)), Math.max(1, (int) (img.getHeight() * k)), BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = s.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(img, 0, 0, s.getWidth(), s.getHeight(), null);
            g.dispose();
            img = s;
        }
        int t = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, t);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL14.GL_GENERATE_MIPMAP, GL11.GL_TRUE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 4);
        smooth(smooth);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, img.getWidth(), img.getHeight(), 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, bytes(img, 0, 0, img.getWidth(), img.getHeight()));
        return t;
    }

    /** Сгладить вблизи или оставить «пиксели» (текстура привязана). */
    static void smooth(boolean on) {
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, on ? GL11.GL_LINEAR : GL11.GL_NEAREST);
    }

    private static Face builtin;
    private static final Map<String, Face[]> BY_SHA = new HashMap<>();

    static Face builtin() {
        if (builtin == null) try {
            builtin = new Atlas();
        } catch (Exception e) {
            throw new IllegalStateException("шрифт игры: " + e, e);
        }
        return builtin;
    }

    /** Шрифт с сервера; не скачан или битый — шрифт игры. */
    static Face of(String sha, boolean bold) {
        if (sha == null) return builtin();
        Face[] f = BY_SHA.get(sha);
        if (f == null) {
            byte[] d = mc189.loader.Assets.get(sha);
            if (d == null) return builtin();
            try {
                java.awt.Font b = java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, new ByteArrayInputStream(d));
                f = new Face[] {new Ttf(b), new Ttf(b.deriveFont(java.awt.Font.BOLD))};
            } catch (Exception e) {
                System.err.println("[holograms] шрифт " + sha.substring(0, 8) + ": " + e);
                f = new Face[2];
            }
            BY_SHA.put(sha, f);
        }
        return f[0] == null ? builtin() : f[bold ? 1 : 0];
    }

    static void free() {
        if (builtin != null) builtin.free();
        for (Face[] f : BY_SHA.values()) for (Face x : f) if (x != null) x.free();
        BY_SHA.clear();
    }

    private Fonts() {}
}
