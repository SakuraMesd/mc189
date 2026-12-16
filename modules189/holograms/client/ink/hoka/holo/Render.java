package ink.hoka.holo;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.nio.DoubleBuffer;
import java.util.List;
import java.util.Random;

/**
 * Рисует холст голограммы: в плоскости z = 0, координаты — точки холста, y вниз. Одинаково в мире и в редакторе. Состояние GL (смешивание,
 * без освещения, с текстурами) ставит тот, кто зовёт.
 */
final class Render {
    final Media media;
    /** секунд от появления; доля непрозрачности всей голограммы */
    double t, alpha = 1;
    /** редактор: слои с выключенным глазом и пустые картинки — видны контуром */
    boolean edit;
    private final Random rnd = new Random();

    Render(Media m) {
        media = m;
    }

    static int mixA(int a, int b, double t) {
        int r = 0;
        for (int s = 0; s < 32; s += 8) r |= (int) Math.round((a >>> s & 255) * (1 - t) + (b >>> s & 255) * t) << s;
        return r;
    }

    private void color(int argb, double a) {
        GL11.glColor4d((argb >> 16 & 255) / 255.0, (argb >> 8 & 255) / 255.0, (argb & 255) / 255.0, (argb >>> 24) / 255.0 * a);
    }

    static void tex(boolean on) {
        if (on) GL11.glEnable(GL11.GL_TEXTURE_2D);
        else GL11.glDisable(GL11.GL_TEXTURE_2D);
    }

    // ---------- холст ----------

    /** Страница холста (номер — с анимацией смены): угол холста — в начале координат. */
    void board(Board b) {
        int n = b.pages.size(), at = 0;
        double a = alpha, slide = 0;
        if (n > 1 && !edit) {
            double c = t / b.pageTime, f = (c - Math.floor(c)) * b.pageTime, k = 1;
            at = (int) Math.floorMod((long) Math.floor(c), n);
            if (!b.pageFx.equals("none")) k = Math.min(1, Math.min(f, b.pageTime - f) / Math.min(0.35, b.pageTime / 4));
            if (b.pageFx.equals("slide")) slide = (f < b.pageTime / 2 ? 1 : -1) * (1 - k) * (1 - k) * b.w * 0.25;
            alpha = a * k;
        }
        GL11.glPushMatrix();
        if (slide != 0) GL11.glTranslated(slide, 0, 0);
        page(b, at);
        GL11.glPopMatrix();
        alpha = a;
    }

    void page(Board b, int page) {
        if (b.clip) clip(0, 0, 0, b.w, b.h);
        List<Layer> l = b.pages.get(Math.max(0, Math.min(page, b.pages.size() - 1)));
        for (Layer x : l) if (!x.hide) layer(x);
        if (b.clip) unclip(0);
    }

    /** Обрезать по прямоугольнику в плоскости холста; at — с какой плоскости отсечения (по 4). */
    private static void clip(int at, double x0, double y0, double x1, double y1) {
        double[][] p = {{1, 0, 0, -x0}, {-1, 0, 0, x1}, {0, 1, 0, -y0}, {0, -1, 0, y1}};
        for (int i = 0; i < 4; i++) {
            DoubleBuffer d = BufferUtils.createDoubleBuffer(4);
            d.put(p[i]).flip();
            GL11.glClipPlane(GL11.GL_CLIP_PLANE0 + at + i, d);
            GL11.glEnable(GL11.GL_CLIP_PLANE0 + at + i);
        }
    }

    private static void unclip(int at) {
        for (int i = 0; i < 4; i++) GL11.glDisable(GL11.GL_CLIP_PLANE0 + at + i);
    }

    void layer(Layer l) {
        if (l.is("text") && l.auto) fitText(l);
        double a = alpha * l.alpha, dx = 0, dy = 0, rot = l.rot, k = 1, hue = Double.NaN, run = Double.NaN;
        int reveal = Integer.MAX_VALUE;
        for (Layer.Anim n : l.anims) {
            double q = Math.max(0, t - n.delay) * n.speed;
            switch (n.type) {
                case "bob" -> dy += Math.sin(q * Math.PI) * 6 * n.amount;
                case "sway" -> rot += Math.sin(q * Math.PI) * 8 * n.amount;
                case "spin" -> rot += q * 90;
                case "pulse" -> k *= 1 + Math.sin(q * Math.PI) * 0.06 * n.amount;
                case "fade" -> a *= 1 - Math.min(1, 0.5 * n.amount) * (0.5 + 0.5 * Math.sin(q * Math.PI));
                case "blink" -> a *= Math.floorMod((long) Math.floor(q * 2), 2) == 0 ? 1 : Math.max(0, 1 - n.amount);
                case "hue" -> hue = q * 0.15;
                case "slide" -> { // выезжает при появлении и каждые 8 с
                    double f = Math.min(1, q % 8 / 0.6), e = 1 - Math.pow(1 - f, 3);
                    dx -= (1 - e) * 60 * n.amount;
                    a *= e;
                }
                case "marquee" -> run = q * 40;
                case "type" -> reveal = (int) (q * 18);
                default -> { }
            }
        }
        if (a <= 0.003) return;
        GL11.glPushMatrix();
        GL11.glTranslated(l.x + l.w / 2 + dx, l.y + l.h / 2 + dy, 0);
        if (rot != 0) GL11.glRotated(rot, 0, 0, 1);
        if (k != 1) GL11.glScaled(k, k, 1);
        GL11.glTranslated(-l.w / 2, -l.h / 2, 0);
        switch (l.type) {
            case "text" -> text(l, a, hue, run, reveal);
            case "image", "paint", "video" -> picture(l, a, hue);
            default -> shape(l, a, hue);
        }
        GL11.glPopMatrix();
    }

    // ---------- фигуры ----------

    private static int hued(int argb, double hue) {
        return Double.isNaN(hue) ? argb : argb & 0xFF000000 | Text.rainbow(hue + (argb & 255) / 1020.0);
    }

    void shape(Layer l, double a, double hue) {
        double[][] p = Shapes.points(l.shape, Math.max(0.5, l.w), Math.max(0.5, l.h), l.radius);
        tex(false);
        GL11.glShadeModel(GL11.GL_SMOOTH);
        glow(l, p, a, hue);
        if (!l.fill.equals("none")) fan(l, p, a, hue);
        if (l.border > 0) {
            double[][] in = Shapes.grow(p, -l.border);
            ring(p, in, hued(l.borderColor, hue), hued(l.borderColor, hue), a);
            ring(Shapes.grow(p, 0.6), p, l.borderColor & 0xFFFFFF, hued(l.borderColor, hue), a);
        }
        GL11.glShadeModel(GL11.GL_FLAT);
        tex(true);
    }

    private void glow(Layer l, double[][] p, double a, double hue) {
        if (l.glow <= 0) return;
        int c = hued(l.glowColor, hue), prev = c;
        double[][] from = p;
        for (int i = 1; i <= 4; i++) { // спад не по прямой: у края ярче
            double k = i / 4.0;
            double[][] to = Shapes.grow(p, l.glow * k);
            int next = (int) Math.round((c >>> 24) * (1 - k) * (1 - k)) << 24 | c & 0xFFFFFF;
            ring(to, from, next, prev, a);
            from = to;
            prev = next;
        }
    }

    private int at(Layer l, double x, double y, double hue) {
        if (l.fill.equals("solid")) return hued(l.fillColor, hue);
        double d;
        if (l.fill.equals("radial")) d = Math.hypot((x - l.w / 2) / (l.w / 2), (y - l.h / 2) / (l.h / 2));
        else {
            double r = Math.toRadians(l.angle), cx = Math.cos(r), cy = Math.sin(r);
            d = 0.5 + ((x - l.w / 2) * cx + (y - l.h / 2) * cy) / Math.max(1e-6, Math.abs(l.w * cx) + Math.abs(l.h * cy));
        }
        return hued(mixA(l.fillColor, l.fill2Color, Math.max(0, Math.min(1, d))), hue);
    }

    /** Заливка веером от середины; край сглажен (soft — размыт внутрь). */
    private void fan(Layer l, double[][] p, double a, double hue) {
        double soft = Math.min(l.soft, Math.min(l.w, l.h) / 2 - 0.1);
        double[][] in = soft > 0.5 ? Shapes.grow(p, -soft) : p, out = soft > 0.5 ? p : Shapes.grow(p, l.border > 0 ? 0 : 0.6);
        // точка, из которой виден весь контур
        double mx = l.shape.equals("arrow") ? l.w * 0.62 : l.w / 2, my = l.shape.equals("bubble") ? l.h * 0.4 : l.shape.equals("triangle") ? l.h * 0.6 : l.shape.equals("heart") ? l.h * 0.45 : l.h / 2;
        GL11.glBegin(GL11.GL_TRIANGLE_FAN);
        color(at(l, mx, my, hue), a);
        GL11.glVertex2d(mx, my);
        for (int i = 0; i <= in.length; i++) {
            double[] q = in[i % in.length];
            color(at(l, q[0], q[1], hue), a);
            GL11.glVertex2d(q[0], q[1]);
        }
        GL11.glEnd();
        GL11.glBegin(GL11.GL_QUAD_STRIP);
        for (int i = 0; i <= in.length; i++) {
            double[] q = in[i % in.length], o = out[i % in.length];
            int c = at(l, q[0], q[1], hue);
            color(c, a);
            GL11.glVertex2d(q[0], q[1]);
            color(c, 0);
            GL11.glVertex2d(o[0], o[1]);
        }
        GL11.glEnd();
    }

    private void ring(double[][] out, double[][] in, int co, int ci, double a) {
        GL11.glBegin(GL11.GL_QUAD_STRIP);
        for (int i = 0; i <= out.length; i++) {
            double[] o = out[i % out.length], q = in[i % out.length];
            color(co, a);
            GL11.glVertex2d(o[0], o[1]);
            color(ci, a);
            GL11.glVertex2d(q[0], q[1]);
        }
        GL11.glEnd();
    }

    // ---------- картинки ----------

    private Media.Pic pic(Layer l) {
        if (l.is("video")) {
            Media.Video v = media.video(l.src);
            return v == null ? null : v.frame(t, l.loop);
        }
        Paint p = l.is("paint") ? media.live.get(l.id) : null;
        if (p != null) return p.texture();
        return l.src.isEmpty() ? null : media.image(l.src);
    }

    void picture(Layer l, double a, double hue) {
        Media.Pic p = pic(l);
        double[][] q = Shapes.points("rect", l.w, l.h, l.radius);
        tex(false);
        GL11.glShadeModel(GL11.GL_SMOOTH);
        if (p != null || edit) glow(l, q, a, hue);
        if (p == null) {
            if (edit && !l.is("paint")) { // место под картинку
                color(0x40FFFFFF, a);
                fill(q);
                ring(q, Shapes.grow(q, -1.5), 0xA0FFFFFF, 0xA0FFFFFF, a);
            }
            GL11.glShadeModel(GL11.GL_FLAT);
            tex(true);
            return;
        }
        tex(true);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, p.tex);
        Fonts.smooth(!l.pixel);
        double u0 = 0, v0 = 0, u1 = 1, v1 = 1, x = 0, y = 0, w = l.w, h = l.h, own = (double) p.w / p.h, box = l.w / Math.max(1e-6, l.h);
        if (l.fit.equals("contain")) {
            w = Math.min(l.w, l.h * own);
            h = w / own;
            x = (l.w - w) / 2;
            y = (l.h - h) / 2;
            q = Shapes.points("rect", w, h, l.radius);
        } else if (l.fit.equals("cover")) {
            if (own > box) {
                u0 = (1 - box / own) / 2;
                u1 = 1 - u0;
            } else {
                v0 = (1 - own / box) / 2;
                v1 = 1 - v0;
            }
        }
        if (l.flipX) {
            double s = u0;
            u0 = u1;
            u1 = s;
        }
        if (l.flipY) {
            double s = v0;
            v0 = v1;
            v1 = s;
        }
        color(hued(l.tintColor, hue), a);
        GL11.glBegin(GL11.GL_TRIANGLE_FAN);
        GL11.glTexCoord2d((u0 + u1) / 2, (v0 + v1) / 2);
        GL11.glVertex2d(x + w / 2, y + h / 2);
        for (int i = 0; i <= q.length; i++) {
            double[] o = q[i % q.length];
            GL11.glTexCoord2d(u0 + (u1 - u0) * o[0] / w, v0 + (v1 - v0) * o[1] / h);
            GL11.glVertex2d(x + o[0], y + o[1]);
        }
        GL11.glEnd();
        if (l.border > 0) {
            tex(false);
            double[][] r = q.clone();
            for (int i = 0; i < r.length; i++) r[i] = new double[] {q[i][0] + x, q[i][1] + y};
            ring(Shapes.grow(r, l.border), r, l.borderColor, l.borderColor, a);
            tex(true);
        }
        GL11.glShadeModel(GL11.GL_FLAT);
    }

    static void fill(double[][] p) {
        GL11.glBegin(GL11.GL_POLYGON);
        for (double[] q : p) GL11.glVertex2d(q[0], q[1]);
        GL11.glEnd();
    }

    // ---------- текст ----------

    /** Рамка слоя — по тексту: держится та сторона, по которой он выровнен. */
    void fitText(Layer l) {
        Text.Laid r = Text.layout(l, media);
        double w = Math.max(4, r.w * l.size), h = Math.max(l.size, r.h * l.size);
        if (Math.abs(w - l.w) < 0.01 && Math.abs(h - l.h) < 0.01) return;
        double k = l.align.equals("left") ? 0 : l.align.equals("right") ? 1 : 0.5, v = l.valign.equals("top") ? 0 : l.valign.equals("bottom") ? 1 : 0.5;
        l.x += (l.w - w) * k;
        l.y += (l.h - h) * v;
        l.w = w;
        l.h = h;
    }

    void text(Layer l, double a, double hue, double run, int reveal) {
        Text.Laid r = Text.layout(l, media);
        if (r.all.isEmpty()) return;
        if (reveal != Integer.MAX_VALUE) reveal %= r.all.size() + 40; // напечатал — постоял — сначала
        double s = l.size, top = l.valign.equals("top") ? 0 : l.valign.equals("bottom") ? l.h - r.h * s : (l.h - r.h * s) / 2;
        boolean strip = !Double.isNaN(run);
        GL11.glPushMatrix();
        if (strip) {
            clip(4, 0, -l.h, l.w, l.h * 2);
            double way = l.w + r.w * s;
            top = (l.h - r.h * s) / 2;
            GL11.glTranslated(l.w - run % way, top, 0);
        } else GL11.glTranslated(0, top, 0);
        GL11.glScaled(s, s, 1);
        double o = l.outline / s;
        int own = l.textColor >>> 24;
        double ta = a * own / 255.0;
        if (l.shadow && (l.shadowColor >>> 24) > 0)
            glyphs(l, r, reveal, l.shadowX / s, l.shadowY / s, l.shadowColor, a * own / 255.0, hue);
        if (o > 0)
            for (int i = 0; i < 8; i++) glyphs(l, r, reveal, Math.cos(i * Math.PI / 4) * o, Math.sin(i * Math.PI / 4) * o, l.outlineColor, ta, hue);
        glyphs(l, r, reveal, 0, 0, 0, ta, hue);
        GL11.glPopMatrix();
        if (strip) unclip(4);
    }

    /** one — все буквы одним цветом (тень, обводка); 0 — своим. */
    private void glyphs(Layer l, Text.Laid r, int reveal, double ox, double oy, int one, double a, double hue) {
        for (Text.Ch c : r.all) {
            if (c.index >= reveal) break;
            double x = c.x + ox, y = c.y + oy;
            if (c.img != null) {
                Media.Pic p = one != 0 ? null : media.image(c.img);
                if (p == null) continue;
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, p.tex);
                color(0xFFFFFFFF, a);
                double w = c.imgH * p.w / p.h, y0 = y + l.spacing - c.imgH;
                quad(x, y0, x + w, y0 + c.imgH, 0, 0, 1, 1, 0);
                continue;
            }
            boolean bold = (c.fx & Text.B) != 0;
            Fonts.Face f = media.font(c.font, bold);
            int cp = c.cp;
            if ((c.fx & Text.OBF) != 0 && cp > ' ') cp = 'A' + rnd.nextInt(26);
            Fonts.Glyph g = f.glyph(cp);
            int rgb = one != 0 ? one : 0xFF000000 | ((c.fx & Text.RAINBOW) != 0 ? Text.rainbow(t * 0.5 * c.speed + c.index * 0.05) : Double.isNaN(hue) ? c.rgb : Text.rainbow(hue + c.index * 0.02));
            if ((c.fx & Text.WAVE) != 0) y += Math.sin(t * 6 + c.index * 0.6) * 0.08;
            if ((c.fx & Text.SHAKE) != 0) {
                x += (rnd.nextDouble() - 0.5) * 0.06;
                y += (rnd.nextDouble() - 0.5) * 0.06;
            }
            color(rgb, a);
            if (g != null && cp != ' ') {
                int tex = f.texture();
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
                double skew = (c.fx & Text.I) != 0 ? 0.18 : 0;
                quad(x + g.x0, y + g.y0, x + g.x0 + g.w, y + g.y0 + g.h, g.u0, g.v0, g.u1, g.v1, skew);
                if (bold && f.fakeBold()) quad(x + g.x0 + 0.07, y + g.y0, x + g.x0 + g.w + 0.07, y + g.y0 + g.h, g.u0, g.v0, g.u1, g.v1, skew);
            }
            if ((c.fx & (Text.U | Text.S)) != 0) {
                tex(false);
                if ((c.fx & Text.U) != 0) quad(x, y + 0.9, x + c.adv, y + 0.97, 0, 0, 0, 0, 0);
                if ((c.fx & Text.S) != 0) quad(x, y + 0.45, x + c.adv, y + 0.52, 0, 0, 0, 0, 0);
                tex(true);
            }
        }
    }

    static void quad(double x0, double y0, double x1, double y1, double u0, double v0, double u1, double v1, double skew) {
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2d(u0, v0);
        GL11.glVertex2d(x0 + skew, y0);
        GL11.glTexCoord2d(u0, v1);
        GL11.glVertex2d(x0 - skew, y1);
        GL11.glTexCoord2d(u1, v1);
        GL11.glVertex2d(x1 - skew, y1);
        GL11.glTexCoord2d(u1, v0);
        GL11.glVertex2d(x1 + skew, y0);
        GL11.glEnd();
    }
}
