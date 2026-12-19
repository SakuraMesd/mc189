package honoka.loader26.mods.holo;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import honoka.loader26.kit.GL11;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Простая голограмма — Holo 1.8.9 (loader/Holo.java) построчно: стиль, раскладка строк, фон и рамка, картинки в строке
 * (&lt;img:имя[:высота]&gt;), шрифты TTF (&lt;font:имя&gt;), rainbow, wave, shake, obf, печатная машинка (anim typewriter), видео
 * (video.src: top, bottom, back). Рисует в единицах строки (y вниз, x = 0 — середина) тем же GL, что 1.8.9; позу мира
 * (billboard, bob, spin, pulse, размер строки 0,25·size) и прозрачность (opacity, fade, flicker, смена страниц) считает загрузчик.
 */
final class Simple {
    final List<List<String>> pages = new ArrayList<>();
    float spacing = 1, pad = 0.25f, bgAlpha = 0.25f, bgImageAlpha = 1, videoW = 2, border, typeSpeed = Float.NaN;
    int align, color = 0xFFFFFF, bg, borderColor = 0xFFFFFF;
    String bgImage, video, videoPos = "top", anchor = "bottom";
    boolean shadow = true, bgOn = true, videoLoop = true;
    final Media media = new Media();
    List<List<List<Text.Ch>>> parsed;
    private final Random rnd = new Random();

    static float f(JsonObject o, String k, float d) {
        try {
            return o.has(k) ? o.get(k).getAsFloat() : d;
        } catch (RuntimeException e) {
            return d;
        }
    }

    static String s(JsonObject o, String k, String d) {
        try {
            return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : d;
        } catch (RuntimeException e) {
            return d;
        }
    }

    static boolean b(JsonObject o, String k, boolean d) {
        try {
            return o.has(k) ? o.get(k).getAsBoolean() : d;
        } catch (RuntimeException e) {
            return d;
        }
    }

    static int col(JsonObject o, String k, int d) {
        String v = s(o, k, "").trim();
        if (v.startsWith("#")) v = v.substring(1);
        if (v.length() == 3) v = "" + v.charAt(0) + v.charAt(0) + v.charAt(1) + v.charAt(1) + v.charAt(2) + v.charAt(2);
        try {
            return v.length() == 6 ? Integer.parseInt(v, 16) : d;
        } catch (NumberFormatException e) {
            return d;
        }
    }

    static List<String> strings(JsonElement e) {
        List<String> l = new ArrayList<>();
        if (e != null && e.isJsonArray()) for (JsonElement x : e.getAsJsonArray()) l.add(x.isJsonNull() ? "" : x.getAsString());
        return l;
    }

    /** Holo.style 1.8.9 (то, что рисует; поза и анимации — у загрузчика). */
    static Simple of(JsonObject o) {
        Simple p = new Simple();
        if (o.has("pages") && o.get("pages").isJsonArray()) for (JsonElement pg : o.getAsJsonArray("pages")) p.pages.add(strings(pg));
        if (p.pages.isEmpty()) p.pages.add(strings(o.get("lines")));
        p.spacing = Math.max(0.5f, Math.min(4f, f(o, "line_spacing", 1f)));
        String al = s(o, "align", "center");
        p.align = al.equals("left") ? -1 : al.equals("right") ? 1 : 0;
        p.color = col(o, "color", 0xFFFFFF);
        p.anchor = s(o, "anchor", "bottom");
        p.shadow = b(o, "shadow", true);
        JsonObject bg = o.has("bg") && o.get("bg").isJsonObject() ? o.getAsJsonObject("bg") : new JsonObject();
        p.bgOn = b(bg, "on", true);
        p.bg = col(bg, "color", 0x000000);
        p.bgAlpha = Math.max(0f, Math.min(1f, f(bg, "alpha", 0.25f)));
        // padding в строках (0…4); больше 4 — старый вид PANELS.md 26 (в точках, 40 на строку)
        float pad = Math.max(0f, f(bg, "padding", 0.25f));
        p.pad = Math.min(4f, pad > 4 ? pad / 40 : pad);
        p.bgImage = s(bg, "image", null);
        p.bgImageAlpha = bg.has("image_alpha") ? Math.max(0f, Math.min(1f, f(bg, "image_alpha", 1f))) : bg.has("alpha") ? p.bgAlpha : 1f;
        p.border = Math.max(0f, Math.min(1f, f(bg, "border", 0f)));
        p.borderColor = col(bg, "border_color", 0xFFFFFF);
        JsonElement an = o.get("anim");
        List<JsonObject> list = new ArrayList<>();
        if (an != null && an.isJsonObject()) list.add(an.getAsJsonObject());
        if (an != null && an.isJsonArray()) for (JsonElement e : an.getAsJsonArray()) if (e.isJsonObject()) list.add(e.getAsJsonObject());
        for (JsonObject a : list) if (s(a, "type", "none").equals("typewriter") && Float.isNaN(p.typeSpeed)) p.typeSpeed = f(a, "speed", 1f);
        JsonObject v = o.has("video") && o.get("video").isJsonObject() ? o.getAsJsonObject("video") : new JsonObject();
        p.video = s(v, "src", null);
        p.videoW = Math.max(0.2f, Math.min(32f, f(v, "width", 2f)));
        p.videoPos = s(v, "position", "top");
        p.videoLoop = b(v, "loop", true);
        World.assets(p.media, o);
        return p;
    }

    // ---------- раскладка (Holo.width / lineH) ----------

    Fonts.Face font(String name, boolean bold) {
        return media.font(name == null || name.equals("default") ? null : name, bold);
    }

    float width(List<Text.Ch> line) {
        float w = 0;
        for (Text.Ch c : line) {
            if (c.img != null) {
                Media.Pic t = media.image(c.img);
                w += c.imgH * (t == null ? 1f : (float) t.w / t.h) + 0.1f;
            } else {
                boolean bold = (c.fx & Text.B) != 0;
                Fonts.Glyph g = font(c.font, bold).glyph(c.cp);
                w += (g == null ? 0.5f : g.adv) + (bold ? 0.06f : 0);
            }
        }
        return w;
    }

    float lineH(List<Text.Ch> line) {
        float h = 1f;
        for (Text.Ch c : line) if (c.img != null) h = Math.max(h, c.imgH);
        return h * spacing;
    }

    // ---------- рисование (Holo.draw 1.8.9 после позы) ----------

    /** Страница page на время t (с) с прозрачностью alpha. */
    void draw(int page, float t, float alpha) {
        if (parsed == null) {
            parsed = new ArrayList<>();
            for (List<String> pg : pages) {
                List<List<Text.Ch>> ls = new ArrayList<>();
                for (String l : pg) ls.add(Text.parse(l, color));
                parsed.add(ls);
            }
        }
        List<List<Text.Ch>> lines = parsed.get(Math.max(0, Math.min(page, parsed.size() - 1)));
        // печатная машинка: видно первые N символов (по всем строкам), цикл с паузой 2 с
        int reveal = Integer.MAX_VALUE;
        if (!Float.isNaN(typeSpeed)) {
            int total = 0;
            for (List<Text.Ch> l : lines) total += l.size();
            float cps = 18f * typeSpeed, cyc = total / cps + 2f;
            reveal = (int) ((t % cyc) * cps);
        }
        float W = 0, H = 0;
        float[] lw = new float[lines.size()], lh = new float[lines.size()];
        for (int i = 0; i < lines.size(); i++) {
            lw[i] = width(lines.get(i));
            lh[i] = lineH(lines.get(i));
            W = Math.max(W, lw[i]);
            H += lh[i];
        }
        Media.Video v = video == null ? null : media.video(video);
        float vw = 0, vh = 0;
        if (v != null) {
            vw = videoW / L;
            vh = vw * v.h / v.w;
            W = Math.max(W, vw);
        }
        float total = H + (v != null && !videoPos.equals("back") ? vh + (H > 0 ? 0.3f : 0) : 0);
        float top = anchor.equals("center") ? -total / 2 : -total;
        float x0 = -W / 2 - pad, x1 = W / 2 + pad, y0 = top - pad, y1 = top + total + pad;
        if (bgOn) {
            Media.Pic bi = bgImage == null ? null : media.image(bgImage);
            if (bi != null) {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, bi.tex);
                quad(x0, y0, x1, y1, 0, 0, 1, 1, 0xFFFFFF, alpha * bgImageAlpha);
            } else if (bgAlpha > 0) {
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                quad(x0, y0, x1, y1, 0, 0, 0, 0, bg, bgAlpha * alpha);
                GL11.glEnable(GL11.GL_TEXTURE_2D);
            }
            if (border > 0) {
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                float b = border;
                quad(x0 - b, y0 - b, x1 + b, y0, 0, 0, 0, 0, borderColor, alpha);
                quad(x0 - b, y1, x1 + b, y1 + b, 0, 0, 0, 0, borderColor, alpha);
                quad(x0 - b, y0, x0, y1, 0, 0, 0, 0, borderColor, alpha);
                quad(x1, y0, x1 + b, y1, 0, 0, 0, 0, borderColor, alpha);
                GL11.glEnable(GL11.GL_TEXTURE_2D);
            }
        }
        float y = top;
        // видео сверху (или фоном — растянуто на панель, или снизу)
        if (v != null) {
            Media.Pic f = v.frame(t, videoLoop);
            if (f != null) GL11.glBindTexture(GL11.GL_TEXTURE_2D, f.tex);
            if (videoPos.equals("back")) {
                if (f != null) quad(x0, y0, x1, y1, 0, 0, 1, 1, 0xFFFFFF, alpha);
            } else if (videoPos.equals("bottom")) {
                if (f != null) quad(-vw / 2, top + H + 0.3f, vw / 2, top + H + 0.3f + vh, 0, 0, 1, 1, 0xFFFFFF, alpha);
            } else {
                if (f != null) quad(-vw / 2, y, vw / 2, y + vh, 0, 0, 1, 1, 0xFFFFFF, alpha);
                y += vh + (H > 0 ? 0.3f : 0);
            }
        }
        int shown = 0;
        for (int i = 0; i < lines.size(); i++) {
            List<Text.Ch> line = lines.get(i);
            float x = align < 0 ? -W / 2 : align > 0 ? W / 2 - lw[i] : -lw[i] / 2;
            float base = y + (lh[i] - spacing); // строки с картинками выше — текст по низу
            for (int k = 0; k < line.size(); k++) {
                if (shown++ >= reveal) break;
                Text.Ch c = line.get(k);
                if (c.img != null) {
                    Media.Pic im = media.image(c.img);
                    float iw = c.imgH * (im == null ? 1f : (float) im.w / im.h);
                    if (im != null) {
                        GL11.glBindTexture(GL11.GL_TEXTURE_2D, im.tex);
                        quad(x, y + lh[i] - c.imgH * spacing, x + iw, y + lh[i] - c.imgH * spacing + c.imgH, 0, 0, 1, 1, 0xFFFFFF, alpha);
                    }
                    x += iw + 0.1f;
                    continue;
                }
                boolean bold = (c.fx & Text.B) != 0;
                Fonts.Face fnt = font(c.font, bold);
                int cp = c.cp;
                if ((c.fx & Text.OBF) != 0 && cp > ' ') cp = 'A' + rnd.nextInt(26);
                Fonts.Glyph g = fnt.glyph(cp);
                int rgb = c.rgb & 0xFFFFFF;
                if ((c.fx & Text.RAINBOW) != 0) rgb = Text.rainbow(t * 0.5f * c.speed + k * 0.05f);
                float ox = 0, oy = 0;
                if ((c.fx & Text.WAVE) != 0) oy = (float) Math.sin(t * 6 + k * 0.6) * 0.08f;
                if ((c.fx & Text.SHAKE) != 0) {
                    ox = (rnd.nextFloat() - 0.5f) * 0.06f;
                    oy += (rnd.nextFloat() - 0.5f) * 0.06f;
                }
                float sk = (c.fx & Text.I) != 0 ? 0.18f : 0f;
                if (g != null && cp != ' ') {
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, fnt.texture());
                    float gx = x + g.x0 + ox, gy = base + g.y0 + oy;
                    if (shadow) glyph(g, gx + 0.08f, gy + 0.08f, sk, shade(rgb), alpha);
                    glyph(g, gx, gy, sk, rgb, alpha);
                    if (bold && fnt.fakeBold()) glyph(g, gx + 0.07f, gy, sk, rgb, alpha);
                }
                float adv = (g == null ? 0.5f : g.adv) + (bold ? 0.06f : 0);
                if ((c.fx & (Text.U | Text.S)) != 0) {
                    GL11.glDisable(GL11.GL_TEXTURE_2D);
                    if ((c.fx & Text.U) != 0) quad(x, base + 0.9f, x + adv, base + 0.97f, 0, 0, 0, 0, rgb, alpha);
                    if ((c.fx & Text.S) != 0) quad(x, base + 0.45f, x + adv, base + 0.52f, 0, 0, 0, 0, rgb, alpha);
                    GL11.glEnable(GL11.GL_TEXTURE_2D);
                }
                x += adv;
            }
            y += lh[i];
        }
    }

    /** Высота строки в блоках на этом кадре (0,25·size·pulse) — ширина видео задана в блоках. */
    float L = 0.25f;

    static int shade(int rgb) {
        return ((rgb >> 16 & 255) / 4) << 16 | ((rgb >> 8 & 255) / 4) << 8 | (rgb & 255) / 4;
    }

    static void glyph(Fonts.Glyph g, float x, float y, float skew, int rgb, float a) {
        GL11.glColor4f((rgb >> 16 & 255) / 255f, (rgb >> 8 & 255) / 255f, (rgb & 255) / 255f, a);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(g.u0, g.v0);
        GL11.glVertex3d(x + skew, y, 0);
        GL11.glTexCoord2f(g.u0, g.v1);
        GL11.glVertex3d(x - skew, y + g.h, 0);
        GL11.glTexCoord2f(g.u1, g.v1);
        GL11.glVertex3d(x + g.w - skew, y + g.h, 0);
        GL11.glTexCoord2f(g.u1, g.v0);
        GL11.glVertex3d(x + g.w + skew, y, 0);
        GL11.glEnd();
    }

    static void quad(float x0, float y0, float x1, float y1, float u0, float v0, float u1, float v1, int rgb, float a) {
        GL11.glColor4f((rgb >> 16 & 255) / 255f, (rgb >> 8 & 255) / 255f, (rgb & 255) / 255f, a);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(u0, v0);
        GL11.glVertex3d(x0, y0, 0);
        GL11.glTexCoord2f(u0, v1);
        GL11.glVertex3d(x0, y1, 0);
        GL11.glTexCoord2f(u1, v1);
        GL11.glVertex3d(x1, y1, 0);
        GL11.glTexCoord2f(u1, v0);
        GL11.glVertex3d(x1, y0, 0);
        GL11.glEnd();
    }
}
