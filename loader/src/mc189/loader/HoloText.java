package mc189.loader;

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
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Текст голограмм (docs/HOLO.md §4): шрифты (свой шрифт игры из атласа загрузчика или TTF/OTF с сервера через AWT)
 * и разметка строки. Без классов игры: проверяется без окна (HoloShot). Единица длины — высота строки.
 *
 * Разметка: &amp;0-f/§0-f, &amp;l &amp;o &amp;n &amp;m &amp;k &amp;r, &amp;#RRGGBB; теги &lt;#RRGGBB&gt; &lt;color:#…&gt; &lt;red&gt;…,
 * &lt;gradient:#A:#B[:#C…]&gt;…&lt;/gradient&gt;, &lt;rainbow[:скорость]&gt;, &lt;b&gt; &lt;i&gt; &lt;u&gt; &lt;s&gt; &lt;obf&gt; &lt;wave&gt; &lt;shake&gt;
 * (закрываются &lt;/…&gt;), &lt;reset&gt;, &lt;img:имя[:высота]&gt;, &lt;font:имя&gt;…&lt;/font&gt;.
 */
public final class HoloText {
    public static final int B = 1, I = 2, U = 4, S = 8, WAVE = 16, SHAKE = 32, RAINBOW = 64, OBF = 128;

    // ---------- шрифты ----------

    /** Глиф: uv в атласе; рамка и шаг в долях высоты строки, y0 — от верха строки. */
    public static final class Glyph {
        public float u0, v0, u1, v1, x0, y0, w, h, adv;
    }

    public abstract static class Font {
        abstract Glyph glyph(int cp);

        /** GL-текстура атласа (на потоке GL); −1 — нет. */
        abstract int texture();

        /** жирный рисуется вторым проходом со сдвигом (у AWT — отдельный жирный шрифт) */
        boolean fakeBold() {
            return true;
        }

        float adv(int cp) {
            Glyph g = glyph(cp);
            return g == null ? 0.5f : g.adv;
        }
    }

    /** Свой шрифт игры: атлас mc189_font.png + mc189_font.txt (tools/make_font.py) из загрузчика. */
    static final class AtlasFont extends Font {
        final Map<Integer, Glyph> glyphs = new HashMap<Integer, Glyph>();
        BufferedImage img;
        int tex = -1;
        boolean smooth;

        AtlasFont() throws Exception {
            InputStream in = HoloText.class.getResourceAsStream("/mc189_font.txt");
            BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            String[] h = r.readLine().trim().split(" ");
            int cellH = Integer.parseInt(h[0]);
            float scale = Float.parseFloat(h[1]);
            int capTop = Integer.parseInt(h[2]), tw = Integer.parseInt(h[3]), th = Integer.parseInt(h[4]);
            smooth = h.length > 5 && h[5].equals("1");
            float line = 9f / scale; // строка игры — 9 единиц интерфейса
            for (String l; (l = r.readLine()) != null; ) {
                String[] p = l.trim().split(" ");
                if (p.length < 4) continue;
                int c = Integer.parseInt(p[0]);
                float x = Integer.parseInt(p[1]), y = Integer.parseInt(p[2]), adv = Float.parseFloat(p[3]);
                float cw = (float) Math.ceil(adv) + 2;
                Glyph g = new Glyph();
                g.u0 = x / tw;
                g.v0 = y / th;
                g.u1 = (x + cw) / tw;
                g.v1 = (y + cellH) / th;
                g.x0 = 0;
                g.y0 = -capTop / line;
                g.w = cw / line;
                g.h = cellH / line;
                g.adv = adv / line;
                glyphs.put(c, g);
            }
            r.close();
            InputStream pi = HoloText.class.getResourceAsStream("/assets/minecraft/textures/font/mc189_font.png");
            img = ImageIO.read(pi);
            pi.close();
        }

        Glyph glyph(int cp) {
            Glyph g = glyphs.get(cp);
            return g != null ? g : glyphs.get((int) '?');
        }

        int texture() {
            if (tex < 0 && img != null) {
                tex = upload(img, smooth);
                img = null;
            }
            return tex;
        }
    }

    /** TTF/OTF с сервера: глифы рисует AWT по мере надобности в атлас 2048², GL-копия дописывается полосами. */
    static final class AwtFont extends Font {
        static final int PX = 64, W = 2048, H = 2048;
        final java.awt.Font font;
        final FontMetrics fm;
        final BufferedImage atlas = clearAtlas(new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB));
        final Map<Integer, Glyph> glyphs = new HashMap<Integer, Glyph>();
        final float line;
        int cx = 1, cy = 1, rowH, tex = -1, dirtyLo = Integer.MAX_VALUE, dirtyHi = -1;
        boolean full;

        AwtFont(java.awt.Font base) {
            font = base.deriveFont((float) PX);
            Graphics2D g = atlas.createGraphics();
            g.setFont(font);
            fm = g.getFontMetrics();
            g.dispose();
            line = fm.getAscent() + fm.getDescent();
        }

        boolean fakeBold() {
            return false;
        }

        Glyph glyph(int cp) {
            Glyph gl = glyphs.get(cp);
            if (gl != null || full) return gl;
            String s = new String(Character.toChars(cp));
            int adv = fm.stringWidth(s), pad = 4;
            int gw = Math.max(1, adv) + pad * 2 + PX / 4, gh = fm.getAscent() + fm.getDescent() + pad * 2;
            if (cx + gw >= W) {
                cx = 1;
                cy += rowH + GUTTER;
                rowH = 0;
            }
            if (cy + gh >= H) {
                full = true; // атлас кончился — дальше символы не рисуем
                return null;
            }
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
            gl.x0 = -pad / line;
            gl.y0 = -pad / line;
            gl.w = gw / line;
            gl.h = gh / line;
            gl.adv = adv / line;
            glyphs.put(cp, gl);
            dirtyLo = Math.min(dirtyLo, cy);
            dirtyHi = Math.max(dirtyHi, cy + gh);
            cx += gw + GUTTER;
            rowH = Math.max(rowH, gh);
            return gl;
        }

        int texture() {
            if (tex < 0) {
                tex = upload(atlas, true);
                dirtyHi = -1;
                dirtyLo = Integer.MAX_VALUE;
            } else if (dirtyHi >= dirtyLo) {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
                int h = dirtyHi - dirtyLo + 1;
                GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, dirtyLo, W, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, rgba(atlas, 0, dirtyLo, W, h));
                dirtyHi = -1;
                dirtyLo = Integer.MAX_VALUE;
            }
            return tex;
        }
    }

    static ByteBuffer rgba(BufferedImage img, int x, int y, int w, int h) {
        int[] px = img.getRGB(x, y, w, h, null, 0, w);
        ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
        for (int p : px) buf.put((byte) (p >> 16)).put((byte) (p >> 8)).put((byte) p).put((byte) (p >>> 24));
        buf.flip();
        return buf;
    }

    /** Картинка → GL-текстура (поток GL). smooth — линейный фильтр с мип-уровнями (GL 1.4), иначе «пиксели». */
    /** Зазор между глифами в атласе: на мип-уровнях вдали соседние буквы не «наползают» (рябь текста). */
    static final int GUTTER = 8;

    /** Пустой атлас — прозрачный белый, не чёрный: усреднение на мип-уровнях не даёт тёмной каймы у букв. */
    static BufferedImage clearAtlas(BufferedImage a) {
        int[] row = new int[a.getWidth()];
        java.util.Arrays.fill(row, 0x00FFFFFF);
        for (int y = 0; y < a.getHeight(); y++) a.setRGB(0, y, a.getWidth(), 1, row, 0, a.getWidth());
        return a;
    }

    /** Картинки больше этого по длинной стороне уменьшаются (видеокарта может не принять, фото выходило пустым). */
    static final int MAX_SIDE = 2048;

    static int upload(BufferedImage img, boolean smooth) {
        img = fit(img);
        for (int i = 0; i < 16 && GL11.glGetError() != GL11.GL_NO_ERROR; i++) { } // чужие ошибки — не наши
        int t = GL11.glGenTextures();
        return uploadInto(t, img, smooth);
    }

    /** Уменьшить до MAX_SIDE (и предела видеокарты) по длинной стороне; меньше — как есть. */
    static BufferedImage fit(BufferedImage img) {
        int max = Math.min(MAX_SIDE, Math.max(256, GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE)));
        if (img.getWidth() > max || img.getHeight() > max) {
            double k = (double) max / Math.max(img.getWidth(), img.getHeight());
            int w = Math.max(1, (int) (img.getWidth() * k)), h = Math.max(1, (int) (img.getHeight() * k));
            BufferedImage s = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            java.awt.Graphics2D g = s.createGraphics();
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(img, 0, 0, w, h, null);
            g.dispose();
            System.out.println("[holo] картинка " + img.getWidth() + "×" + img.getHeight() + " → " + w + "×" + h);
            img = s;
        }
        return img;
    }

    static int uploadInto(int t, BufferedImage img, boolean smooth) {
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, t);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        if (smooth) {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL14.GL_GENERATE_MIPMAP, GL11.GL_TRUE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        } else {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        }
        if (smooth) GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 4); // дальние мип-уровни — каша из соседей
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, img.getWidth(), img.getHeight(), 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, rgba(img, 0, 0, img.getWidth(), img.getHeight()));
        int err = GL11.glGetError();
        if (err != GL11.GL_NO_ERROR) System.err.println("[holo] текстура " + img.getWidth() + "×" + img.getHeight() + ": ошибка GL " + err);
        return t;
    }

    static AtlasFont builtin;
    static boolean builtinFailed;
    /** шрифты с сервера: sha → шрифт (обычный и жирный) */
    static final Map<String, AwtFont[]> awt = new HashMap<String, AwtFont[]>();

    static Font builtin() {
        if (builtin == null && !builtinFailed) {
            try {
                builtin = new AtlasFont();
            } catch (Throwable t) {
                builtinFailed = true;
                System.err.println("[holo] свой шрифт: " + t);
            }
        }
        return builtin;
    }

    /** Шрифт по sha (байты TTF/OTF из Assets); null — ещё не скачан или не шрифт. */
    static Font fromBytes(String sha, byte[] d, boolean bold) {
        AwtFont[] f = awt.get(sha);
        if (f == null) {
            try {
                java.awt.Font base = java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, new java.io.ByteArrayInputStream(d));
                f = new AwtFont[] {new AwtFont(base), new AwtFont(base.deriveFont(java.awt.Font.BOLD))};
            } catch (Throwable t) {
                System.err.println("[holo] шрифт " + sha.substring(0, 8) + ": " + t);
                f = new AwtFont[] {null, null};
            }
            awt.put(sha, f);
        }
        return f[bold ? 1 : 0];
    }

    // ---------- разметка ----------

    /** Символ строки (или картинка: img != null). */
    public static final class Ch {
        public int cp, argb, fx;
        public String font, img;
        public float imgH = 1f, rainbowSpeed = 1f;
        int grad = -1;
    }

    static final int[] MC = {0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
            0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF};
    static final String[] NAMES = {"black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple", "gold", "gray",
            "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow", "white"};

    static int hex(String s) {
        s = s.trim();
        if (s.startsWith("#")) s = s.substring(1);
        if (s.length() == 3) s = "" + s.charAt(0) + s.charAt(0) + s.charAt(1) + s.charAt(1) + s.charAt(2) + s.charAt(2);
        if (s.length() != 6) return -1;
        try {
            return Integer.parseInt(s, 16);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static int named(String s) {
        for (int i = 0; i < NAMES.length; i++) if (NAMES[i].equals(s)) return MC[i];
        return -1;
    }

    /** Разобрать строку; def — цвет по умолчанию (RGB). */
    public static List<Ch> parse(String s, int def) {
        List<Ch> out = new ArrayList<Ch>();
        List<int[]> grads = new ArrayList<int[]>(); // цвета градиента по группам
        int color = def, fx = 0, grad = -1;
        String font = null;
        float rspeed = 1f;
        for (int i = 0; i < s.length(); ) {
            char c = s.charAt(i);
            // &x / §x, &#RRGGBB
            if ((c == '&' || c == '§') && i + 1 < s.length()) {
                char k = Character.toLowerCase(s.charAt(i + 1));
                if (k == '#' && i + 8 <= s.length() && hex(s.substring(i + 2, i + 8)) >= 0) {
                    color = hex(s.substring(i + 2, i + 8));
                    grad = -1;
                    i += 8;
                    continue;
                }
                int d = "0123456789abcdef".indexOf(k);
                if (d >= 0) {
                    color = MC[d];
                    fx = 0;
                    grad = -1;
                    i += 2;
                    continue;
                }
                int f = "lonmk".indexOf(k);
                if (f >= 0) {
                    fx |= new int[] {B, I, U, S, OBF}[f];
                    i += 2;
                    continue;
                }
                if (k == 'r') {
                    color = def;
                    fx = 0;
                    grad = -1;
                    font = null;
                    i += 2;
                    continue;
                }
            }
            if (c == '<') {
                int e = s.indexOf('>', i);
                if (e > i) {
                    String tag = s.substring(i + 1, e);
                    String t = tag.toLowerCase();
                    boolean ok = true;
                    if (t.startsWith("#") && hex(t) >= 0) {
                        color = hex(t);
                        grad = -1;
                    } else if ((t.startsWith("color:") || t.startsWith("c:")) && hex(t.substring(t.indexOf(':') + 1)) >= 0) {
                        color = hex(t.substring(t.indexOf(':') + 1));
                        grad = -1;
                    } else if (named(t) >= 0) {
                        color = named(t);
                        grad = -1;
                    } else if (t.startsWith("gradient")) {
                        String[] p = tag.split(":");
                        List<Integer> cs = new ArrayList<Integer>();
                        for (int k = 1; k < p.length; k++) if (hex(p[k]) >= 0) cs.add(hex(p[k]));
                        if (cs.size() < 2) {
                            cs.clear();
                            cs.add(0xFF5555);
                            cs.add(0x5555FF);
                        }
                        int[] arr = new int[cs.size()];
                        for (int k = 0; k < arr.length; k++) arr[k] = cs.get(k);
                        grads.add(arr);
                        grad = grads.size() - 1;
                    } else if (t.startsWith("rainbow")) {
                        fx |= RAINBOW;
                        int col = t.indexOf(':');
                        try {
                            rspeed = col > 0 ? Float.parseFloat(t.substring(col + 1)) : 1f;
                        } catch (NumberFormatException ex) {
                            rspeed = 1f;
                        }
                    } else if (t.equals("b") || t.equals("bold")) fx |= B;
                    else if (t.equals("i") || t.equals("italic")) fx |= I;
                    else if (t.equals("u") || t.equals("underline")) fx |= U;
                    else if (t.equals("s") || t.equals("st") || t.equals("strike")) fx |= S;
                    else if (t.equals("obf") || t.equals("obfuscated")) fx |= OBF;
                    else if (t.equals("wave")) fx |= WAVE;
                    else if (t.equals("shake")) fx |= SHAKE;
                    else if (t.equals("reset") || t.equals("r")) {
                        color = def;
                        fx = 0;
                        grad = -1;
                        font = null;
                    } else if (t.startsWith("font:")) font = tag.substring(5).trim();
                    else if (t.startsWith("img:")) {
                        String[] p = tag.substring(4).split(":");
                        Ch ch = new Ch();
                        ch.img = p[0].trim();
                        try {
                            ch.imgH = p.length > 1 ? Math.max(0.2f, Math.min(16f, Float.parseFloat(p[1]))) : 1f;
                        } catch (NumberFormatException ex) {
                            ch.imgH = 1f;
                        }
                        ch.argb = 0xFFFFFFFF;
                        out.add(ch);
                    } else if (t.startsWith("/")) {
                        String n = t.substring(1);
                        if (n.equals("gradient")) grad = -1;
                        else if (n.startsWith("rainbow")) fx &= ~RAINBOW;
                        else if (n.equals("b") || n.equals("bold")) fx &= ~B;
                        else if (n.equals("i") || n.equals("italic")) fx &= ~I;
                        else if (n.equals("u") || n.equals("underline")) fx &= ~U;
                        else if (n.equals("s") || n.equals("st") || n.equals("strike")) fx &= ~S;
                        else if (n.startsWith("obf")) fx &= ~OBF;
                        else if (n.equals("wave")) fx &= ~WAVE;
                        else if (n.equals("shake")) fx &= ~SHAKE;
                        else if (n.equals("font")) font = null;
                        else if (n.equals("color") || n.equals("c") || n.startsWith("#") || named(n) >= 0) color = def;
                        else ok = false;
                    } else ok = false;
                    if (ok) {
                        i = e + 1;
                        continue;
                    }
                }
            }
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            Ch ch = new Ch();
            ch.cp = cp;
            ch.argb = 0xFF000000 | color;
            ch.fx = fx;
            ch.font = font;
            ch.grad = grad;
            ch.rainbowSpeed = rspeed;
            out.add(ch);
        }
        // градиенты: цвет по месту символа в своей группе
        for (int g = 0; g < grads.size(); g++) {
            int n = 0;
            for (Ch ch : out) if (ch.grad == g) n++;
            int k = 0;
            int[] cs = grads.get(g);
            for (Ch ch : out) {
                if (ch.grad != g) continue;
                float t = n <= 1 ? 0 : (float) k++ / (n - 1);
                float seg = t * (cs.length - 1);
                int a = Math.min(cs.length - 2, (int) seg);
                ch.argb = 0xFF000000 | lerp(cs[a], cs[a + 1], seg - a);
            }
        }
        return out;
    }

    static int lerp(int a, int b, float t) {
        int r = (int) (((a >> 16) & 255) + (((b >> 16) & 255) - ((a >> 16) & 255)) * t);
        int g = (int) (((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * t);
        int bl = (int) ((a & 255) + ((b & 255) - (a & 255)) * t);
        return r << 16 | g << 8 | bl;
    }

    /** Цвет радуги (RGB) по фазе 0..1. */
    static int rainbow(float h) {
        return Color.HSBtoRGB(h - (float) Math.floor(h), 0.75f, 1f) & 0xFFFFFF;
    }

    private HoloText() {}
}
