package ink.hoka.menu;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Меню-холст из студии (docs/GPT-MENU.md) — то же описание и те же размеры, цвета и движения, что у 1.8.9
 * (loader Canvas.java). Правишь вид там — сверить здесь: tools/menu26_check.py рисует оба и сравнивает.
 */
final class Canvas {
    static final class El {
        String id, type, text, action, tab, img, style, align, font, anim;
        double x, y, w, h, x2, y2, size, radius, border, glowSize, value, max, alpha;
        int color, color2, borderColor, glow, textColor, hover;
        boolean across, hasGlow, hasHover, shadow, wrap, smooth, on;
        String[] rows;
        Map<Character, Integer> pal;
    }

    String id, tab;
    double w, h;
    int dim;
    boolean full;
    final List<El> els = new ArrayList<>();
    private final Map<String, Long> born = new HashMap<>();

    /** Вкладка с панелью «expand» вырастает из нажатой кнопки: начало, центр панели, откуда, начальный размер. */
    private double[] grow;
    private long growAt;

    private Painter g;
    private double k, tx, ty, al;
    double sc, ox, oy;

    // ---------- разбор ----------

    static String s(JsonObject o, String k, String def) {
        JsonElement e = o.get(k);
        return e == null || !e.isJsonPrimitive() ? def : e.getAsString();
    }

    static double n(JsonObject o, String k, double def) {
        try {
            JsonElement e = o.get(k);
            double v = e == null || !e.isJsonPrimitive() ? def : e.getAsDouble();
            return Double.isNaN(v) || Math.abs(v) > 1e5 ? def : v;
        } catch (NumberFormatException x) {
            return def;
        }
    }

    static boolean b(JsonObject o, String k, boolean def) {
        JsonElement e = o.get(k);
        return e == null || !e.isJsonPrimitive() ? def : e.getAsBoolean();
    }

    static int argb(String s, int def) {
        if (s == null) return def;
        String t = s.startsWith("#") ? s.substring(1) : s;
        try {
            if (t.length() == 6) return 0xFF000000 | Integer.parseInt(t, 16);
            if (t.length() == 8) return (int) Long.parseLong(t, 16);
        } catch (NumberFormatException ignored) {
        }
        return def;
    }

    static Canvas parse(String json) {
        JsonObject o = new JsonParser().parse(json).getAsJsonObject();
        Canvas c = new Canvas();
        c.id = s(o, "id", "menu");
        c.w = Math.clamp(n(o, "w", 640), 40, 4000);
        c.h = Math.clamp(n(o, "h", 360), 40, 4000);
        c.dim = argb(s(o, "dim", null), 0x66060810);
        c.full = b(o, "full", false);
        c.tab = s(o, "tab", "");
        JsonArray a = o.has("els") && o.get("els").isJsonArray() ? o.getAsJsonArray("els") : new JsonArray();
        for (int i = 0; i < Math.min(500, a.size()); i++) if (a.get(i).isJsonObject()) c.els.add(el(a.get(i).getAsJsonObject(), i));
        return c;
    }

    private static El el(JsonObject o, int i) {
        El e = new El();
        e.id = s(o, "id", "el" + i);
        e.type = s(o, "type", "rect");
        boolean btn = e.type.equals("button");
        e.x = n(o, "x", 0);
        e.y = n(o, "y", 0);
        e.w = n(o, "w", btn ? 100 : 0);
        e.h = n(o, "h", btn ? 24 : 0);
        e.x2 = n(o, "x2", e.x);
        e.y2 = n(o, "y2", e.y);
        e.text = s(o, "text", "").replace("§", "");
        e.size = Math.clamp(n(o, "size", 9), 3, 200);
        e.radius = Math.max(0, n(o, "radius", 0));
        e.border = Math.max(0, n(o, "border", 0));
        e.alpha = Math.clamp(n(o, "alpha", 1), 0, 1);
        e.value = n(o, "value", 0);
        e.max = n(o, "max", 100);
        e.style = s(o, "style", "");
        e.align = s(o, "align", btn ? "center" : "left");
        e.font = s(o, "font", "main");
        e.anim = s(o, "anim", "");
        e.img = s(o, "img", "");
        e.action = s(o, "action", "");
        e.tab = s(o, "tab", "");
        boolean light = e.type.equals("text") || e.type.equals("image") || e.type.equals("line");
        e.color = argb(s(o, "color", null), light ? 0xFFFFFFFF : SUB);
        e.color2 = argb(s(o, "color2", null), e.color);
        e.across = "right".equals(s(o, "dir", "down"));
        e.borderColor = argb(s(o, "border_color", null), EDGE);
        e.hasGlow = o.has("glow");
        e.glow = argb(s(o, "glow", null), 0x80000000);
        e.glowSize = Math.clamp(n(o, "glow_size", 8), 0, 60);
        e.textColor = argb(s(o, "text_color", null), 0xFFFFFFFF);
        e.hasHover = o.has("hover_color");
        e.hover = argb(s(o, "hover_color", null), e.color);
        e.shadow = b(o, "shadow", false);
        e.wrap = b(o, "wrap", false);
        e.smooth = b(o, "smooth", true);
        e.on = b(o, "enabled", true);
        if (o.has("rows") && o.get("rows").isJsonArray()) {
            JsonArray r = o.getAsJsonArray("rows");
            e.rows = new String[Math.min(64, r.size())];
            for (int q = 0; q < e.rows.length; q++) {
                String t = r.get(q).getAsString();
                e.rows[q] = t.length() > 64 ? t.substring(0, 64) : t;
            }
            e.pal = new HashMap<>();
            if (o.has("pal") && o.get("pal").isJsonObject())
                for (Map.Entry<String, JsonElement> p : o.getAsJsonObject("pal").entrySet())
                    if (p.getKey().length() == 1) e.pal.put(p.getKey().charAt(0), argb(p.getValue().getAsString(), 0xFFFF00FF));
        }
        return e;
    }

    /** Картинки этого меню. */
    Set<String> images() {
        Set<String> r = new LinkedHashSet<>();
        for (El e : els) if (e.img.matches("[0-9a-f]{64}")) r.add(e.img);
        return r;
    }

    // ---------- рисование ----------

    /** Как Ui.SUB, Ui.EDGE и Ui.LINE у 1.8.9. */
    static final int SUB = 0xFF232838, EDGE = 0xFF3A4156, LINE = 9;

    private int col(int c) {
        return (int) Math.round((c >>> 24) * al) << 24 | c & 0xFFFFFF;
    }

    static int mix(int a, int b, double t) {
        int r = 0;
        for (int s = 0; s < 32; s += 8) r |= (int) Math.round((a >>> s & 255) * (1 - t) + (b >>> s & 255) * t) << s;
        return r;
    }

    void size(int dw, int dh) {
        double part = full ? 1 : 0.94;
        sc = Math.min(dw * part / w, dh * part / h);
        if (!full && sc > 1) sc = Math.floor(sc * 4) / 4;
        ox = Math.round((dw - w * sc) / 2);
        oy = Math.round((dh - h * sc) / 2);
    }

    private double left(long now) {
        if (grow == null) return 0;
        double u = Math.max(0, 1 - (now - growAt) / 260e6);
        if (u == 0) grow = null;
        return u * u * u;
    }

    boolean visible(El e) {
        return e.tab.isEmpty() || e.tab.equals(tab);
    }

    /** still — без плавного появления (снимок). mx, my — точки окна. */
    void draw(Painter p, int dw, int dh, double mx, double my, long now, boolean still) {
        g = p;
        size(dw, dh);
        g.rect(0, 0, dw, dh, dim, dim);
        double cx = (mx - ox) / sc, cy = (my - oy) / sc, left = left(now);
        for (El e : els) {
            if (!visible(e)) continue;
            double a = still ? 1 : Math.clamp((now - born.computeIfAbsent(e.id, x -> now)) / 180e6, 0, 1);
            if (a <= 0) continue;
            al = a * e.alpha;
            k = sc;
            tx = ox;
            ty = oy;
            if (!still) anim(e, now);
            if (left > 0 && !e.tab.isEmpty()) {
                if (e.anim.equals("veil")) al *= 1 - left;
                else {
                    scale(1 - (1 - grow[4]) * left, grow[0], grow[1]);
                    tx += grow[2] * left * sc;
                    ty += grow[3] * left * sc;
                }
            }
            one(e, left == 0 && e.on && e.type.equals("button") && over(e, cx, cy));
        }
    }

    /** Увеличить вокруг точки холста. */
    private void scale(double z, double px, double py) {
        tx += px * k * (1 - z);
        ty += py * k * (1 - z);
        k *= z;
    }

    private void anim(El e, long now) {
        double t = now / 1e9;
        switch (e.anim) {
            case "float" -> ty += Math.sin(t * 2) * 2 * k;
            case "blink" -> al *= 0.65 + 0.35 * Math.sin(t * 4);
            case "pulse" -> scale(1 + Math.sin(t * 3) * 0.03, e.x + e.w / 2, e.y + e.h / 2);
            default -> { }
        }
    }

    private void rect(double x, double y, double w, double h, int top, int bottom) {
        if (w > 0 && h > 0 && ((top | bottom) >>> 24) != 0) g.rect(tx + x * k, ty + y * k, w * k, h * k, col(top), col(bottom));
    }

    /** На сколько скругление уводит край внутрь на высоте d от верха. */
    private static double inset(double r, double d) {
        return d >= r ? 0 : r - Math.sqrt(Math.max(0, r * r - (r - d) * (r - d)));
    }

    /** Фигура полосами: в углах — по точке окна, середина целиком. bw > 0 — только рамка. */
    private void round(double x, double y, double w, double h, double r, int c1, int c2, double bw) {
        if (w <= 0 || h <= 0) return;
        r = Math.min(r, Math.min(w, h) / 2);
        double step = 1 / k, edge = Math.max(r, bw);
        for (double d = 0; d < h - 1e-9; ) {
            boolean mid = d >= edge && d < h - edge - 1e-9;
            double n = mid ? h - 2 * edge : r == 0 ? edge > d ? edge - d : h - d : Math.min(step, (d < edge ? edge : h) - d);
            if (n <= 1e-9) n = step;
            double m = Math.min(d + n / 2, h - d - n / 2), in = mid ? 0 : inset(r, m);
            int a = mix(c1, c2, d / h), b = mix(c1, c2, (d + n) / h);
            if (bw <= 0 || m < bw) rect(x + in, y + d, w - 2 * in, n, a, b);
            else {
                double in2 = bw + inset(Math.max(0, r - bw), m - bw);
                rect(x + in, y + d, in2 - in, n, a, b);
                rect(x + w - in2, y + d, in2 - in, n, a, b);
            }
            d += n;
        }
    }

    private void shape(double x, double y, double w, double h, double r, int c1, int c2, boolean across, double bw, int bc, boolean glow, int gc, double gs) {
        if (w <= 0 || h <= 0) return;
        if (glow && gs > 0) {
            int n = (int) Math.clamp(Math.ceil(gs * k / 2), 1, 12);
            double s = gs / n;
            for (int i = 0; i < n; i++) {
                double o = s * (i + 1);
                int c = mix(gc, gc & 0xFFFFFF, (i + 0.5) / n);
                round(x - o, y - o, w + 2 * o, h + 2 * o, r + o, c, c, s);
            }
        }
        if (across && c1 != c2) {
            int n = (int) Math.clamp(w * k / 4, 2, 48);
            for (int i = 0; i < n; i++) {
                int c = mix(c1, c2, (i + 0.5) / n);
                double in = Math.max(inset(r, w * (i + 0.5) / n), inset(r, w - w * (i + 0.5) / n));
                rect(x + w * i / n, y + in, w / n, h - 2 * in, c, c);
            }
        } else round(x, y, w, h, r, c1, c2, 0);
        if (bw > 0) round(x, y, w, h, r, bc, bc, Math.min(bw, Math.min(w, h) / 2));
    }

    private void one(El e, boolean hover) {
        switch (e.type) {
            case "rect" -> shape(e.x, e.y, e.w, e.h, e.radius, e.color, e.color2, e.across, e.border, e.borderColor, e.hasGlow, e.glow, e.glowSize);
            case "text" -> text(e, e.x, e.y, e.w, e.h, e.color);
            case "image" -> image(e);
            case "pixels" -> pixels(e);
            case "line" -> line(e);
            case "bar" -> {
                shape(e.x, e.y, e.w, e.h, e.radius, 0xFF10131A, 0xFF10131A, false, 0, 0, false, 0, 0);
                double f = e.max > 0 ? Math.clamp(e.value / e.max, 0, 1) : 0;
                shape(e.x, e.y, e.w * f, e.h, e.radius, e.color, e.color2, true, 0, 0, e.hasGlow, e.glow, e.glowSize);
                if (e.border > 0) shape(e.x, e.y, e.w, e.h, e.radius, 0, 0, false, e.border, e.borderColor, false, 0, 0);
            }
            case "button" -> button(e, hover || e.action.startsWith("tab:") && e.action.substring(4).equals(tab));
            default -> { } // значков (icon) из набора 1.8.9 здесь нет
        }
    }

    private void image(El e) {
        double iw = e.w, ih = e.h;
        int[] z = g.size(e.img);
        if (z == null) { // ещё качается
            shape(e.x, e.y, iw, ih, e.radius, 0x40222838, 0x40222838, false, 1, 0x60FFFFFF, false, 0, 0);
            return;
        }
        if (iw <= 0) iw = ih > 0 ? ih * z[0] / z[1] : z[0];
        if (ih <= 0) ih = iw * z[1] / z[0];
        g.image(e.img, e.smooth, tx + e.x * k, ty + e.y * k, iw * k, ih * k, Math.max(1, (int) Math.round(iw * sc)), Math.max(1, (int) Math.round(ih * sc)), col(e.color));
    }

    private void pixels(El e) {
        if (e.rows == null || e.rows.length == 0) return;
        int cols = 1;
        for (String r : e.rows) cols = Math.max(cols, r.length());
        double p = e.w > 0 ? e.w / cols : 1;
        for (int r = 0; r < e.rows.length; r++) {
            String q = e.rows[r];
            for (int i = 0; i < q.length(); ) {
                int j = i + 1;
                while (j < q.length() && q.charAt(j) == q.charAt(i)) j++;
                Integer c = e.pal.get(q.charAt(i));
                if (c != null) rect(e.x + i * p, e.y + r * p, (j - i) * p, p, c, c);
                i = j;
            }
        }
    }

    private void line(El e) {
        double lw = e.border > 0 ? e.border : 1, dx = e.x2 - e.x, dy = e.y2 - e.y;
        if (Math.abs(dy) < 1e-6) rect(Math.min(e.x, e.x2), e.y - lw / 2, Math.abs(dx), lw, e.color, e.color);
        else if (Math.abs(dx) < 1e-6) rect(e.x - lw / 2, Math.min(e.y, e.y2), lw, Math.abs(dy), e.color, e.color);
        else {
            int n = (int) Math.clamp(Math.max(Math.abs(dx), Math.abs(dy)) * k, 1, 2000);
            for (int i = 0; i < n; i++) rect(e.x + dx * (i + 0.5) / n - lw / 2, e.y + dy * (i + 0.5) / n - lw / 2, lw, lw, e.color, e.color);
        }
    }

    private void button(El e, boolean lit) {
        int c1 = e.color, c2 = e.color2, bc = e.borderColor;
        if (lit) {
            c1 = e.hasHover ? e.hover : mix(c1, c1 & 0xFF000000 | 0xFFFFFF, 0.16);
            c2 = e.hasHover ? e.hover : mix(c2, c2 & 0xFF000000 | 0xFFFFFF, 0.16);
            bc = mix(bc, 0xFFFFFFFF, 0.3);
        }
        if (!e.on) al *= 0.45;
        if (e.style.equals("pixel_hover")) {
            if (lit) {
                double step = Math.min(e.radius, Math.min(e.w, e.h) / 2);
                rect(e.x, e.y + step, e.w, e.h - 2 * step, c1, c1);
                rect(e.x + step, e.y, e.w - 2 * step, step, c1, c1);
                rect(e.x + step, e.y + e.h - step, e.w - 2 * step, step, c1, c1);
            }
        } else shape(e.x, e.y, e.w, e.h, e.radius, c1, c2, e.across, e.border, bc, e.hasGlow && (lit || !e.style.equals("glow_hover")), e.glow, e.glowSize);
        text(e, e.x + 4, e.y, e.w - 8, e.h, e.textColor);
    }

    // ---------- текст ----------

    private double width(El e, String t) {
        double w = 0;
        if (e.font.equals("pixel")) for (char q : t.toUpperCase(Locale.ROOT).toCharArray()) w += g.width(String.valueOf(q)) + 1;
        else w = g.width(t);
        return (e.font.equals("pixel") ? w - 1 : w) * e.size / LINE;
    }

    private void text(El e, double x, double y, double w, double h, int c) {
        if (e.text.isEmpty()) return;
        List<String> ls = new ArrayList<>();
        for (String q : e.text.split("\n")) {
            if (!e.wrap || w <= 0) {
                ls.add(q);
                continue;
            }
            String cur = "";
            for (String word : q.split(" ")) {
                String next = cur.isEmpty() ? word : cur + " " + word;
                if (!cur.isEmpty() && width(e, next) > w) {
                    ls.add(cur);
                    cur = word;
                } else cur = next;
            }
            ls.add(cur);
        }
        double step = e.size * 1.2, yy = y;
        if (h > 0) yy = y + (h - step * (ls.size() - 1) - e.size * 8 / 9) / 2;
        for (String q : ls) {
            double tw = width(e, q), xx = x;
            if (e.align.equals("center")) xx = w > 0 ? x + (w - tw) / 2 : x - tw / 2;
            else if (e.align.equals("right")) xx = w > 0 ? x + w - tw : x - tw;
            if (e.shadow) put(e, q, xx, yy, 1, (c >>> 24) * 2 / 3 << 24);
            put(e, q, xx, yy, 0, c);
            yy += step;
        }
    }

    private void put(El e, String t, double x, double y, double d, int c) {
        int a = col(c);
        if ((a >>> 24) < 4) return;
        double z = e.size / LINE;
        if (!e.font.equals("pixel")) {
            g.text(t, tx + (x + d * z) * k, ty + (y + d * z) * k, z * k, a);
            return;
        }
        double p = d;
        for (char q : t.toUpperCase(Locale.ROOT).toCharArray()) {
            g.text(String.valueOf(q), tx + (x + p * z) * k, ty + (y + d * z) * k, z * k, a);
            p += g.width(String.valueOf(q)) + 1;
        }
    }

    // ---------- ввод ----------

    static boolean over(El e, double mx, double my) {
        return mx >= e.x && mx < e.x + e.w && my >= e.y && my < e.y + e.h;
    }

    /** Нажатие: «close», id кнопки для сервера или null (вкладку переключили сами или мимо). */
    String click(double mx, double my, long now) {
        if (left(now) > 0) return null;
        double cx = (mx - ox) / sc, cy = (my - oy) / sc;
        for (int i = els.size() - 1; i >= 0; i--) {
            El e = els.get(i);
            if (!e.type.equals("button") || !visible(e) || !over(e, cx, cy)) continue;
            if (!e.on || e.action.isEmpty()) return null;
            if (!e.action.startsWith("tab:")) return e.action.equals("close") ? "close" : e.id;
            turn(e, now);
            return null;
        }
        return null;
    }

    private void turn(El from, long now) {
        tab = from.action.substring(4);
        grow = null;
        for (El e : els) {
            if (tab.isEmpty() || !e.tab.equals(tab) || !e.anim.equals("expand") || e.w <= 0 || e.h <= 0) continue;
            double x = e.x + e.w / 2, y = e.y + e.h / 2;
            grow = new double[] {x, y, from.x + from.w / 2 - x, from.y + from.h / 2 - y, Math.min(1, Math.min(from.w / e.w, from.h / e.h))};
            growAt = now;
            for (El q : els) if (q.tab.equals(tab)) born.put(q.id, now - 180_000_000L);
            break;
        }
    }
}
