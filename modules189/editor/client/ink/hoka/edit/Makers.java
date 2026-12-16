package ink.hoka.edit;

import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/** Инструменты «клик — готово»: фигура, надпись, заливка, вытягивание грани. */
final class Makers {
    static List<Tool> all() {
        List<Tool> l = new ArrayList<>();
        l.add(new ShapeTool());
        l.add(new TextTool());
        l.add(new Flood());
        l.add(new Extrude());
        return l;
    }

    /** Клик ставит предпросмотр, дальше его двигают и крутят; настройки инструмента меняют его сразу. */
    abstract static class Maker extends Tool {
        final Opt now = opt(Opt.bool("now", "Сразу ставить", false, "Не подгонять, а поставить кликом"));
        private Place live;

        Maker(String id, String name, int icon, int dmg, String about) {
            super(id, name, Brush.DRAW, icon, dmg, about);
        }

        abstract Clip make();

        Opt live(Opt o) {
            o.changed = () -> {
                if (live != null) live.rebuild();
            };
            return opt(o);
        }

        @Override
        void down(Hit h) {
            if (h == null) return;
            int[] p = h.next();
            Place q = new Place(make(), p[0], p[1], p[2], name);
            // лицом к тому, кто ставит: на север — как есть, дальше по часовой
            double[] e = ctx.eye();
            int n = Math.abs(e[3]) > Math.abs(e[5]) ? e[3] > 0 ? 1 : 3 : e[5] > 0 ? 2 : 0;
            for (int i = 0; i < n; i++) q.turn(Info.RIGHT);
            if (now.on) {
                ctx.commit(q.cells(ctx.world(), ctx.mask(), ctx.sel(), ctx.seed()), name);
                return;
            }
            q.source = this::make;
            live = q;
            ctx.place(q);
        }
    }

    static final class ShapeTool extends Maker {
        final Opt kind = live(Opt.choice("kind", "Фигура", Shape.KINDS, Shape.NAMES, ""));
        final Opt same = live(Opt.bool("same", "Все стороны равны", true, "Меняется одна ширина — остальные за ней"));
        final Opt w = live(Opt.num("w", "Ширина", 11, 1, 200, 1, "Колесо тоже меняет"));
        final Opt h = live(Opt.num("h", "Высота", 11, 1, 200, 1, "")).when(this::own);
        final Opt l = live(Opt.num("l", "Длина", 11, 1, 200, 1, "")).when(this::own);
        final Opt wall = live(Opt.num("wall", "Стенка", 0, 0, 20, 1, "0 — сплошная"));
        final Opt k = live(Opt.num("k", "Сторон, витков", 6, 1, 24, 1, "У многоугольника и спирали")).when(this::sides);
        final Opt t = live(Opt.num("t", "Толщина, %", 35, 5, 95, 5, "У кольца, трубы и спирали")).when(this::thick);

        ShapeTool() {
            super("shape", "Фигура", 46, 0, "Клик — поставить фигуру; потом двигай, крути, меняй размер");
        }

        private boolean own() {
            return !same.on;
        }

        private boolean sides() {
            return kind.is("prism") || kind.is("spiral");
        }

        private boolean thick() {
            return kind.is("torus") || kind.is("tube") || kind.is("spiral");
        }

        @Override
        Clip make() {
            int a = w.i(), b = same.on ? a : h.i(), c = same.on ? a : l.i();
            Sel s = Shape.make(kind.text, a, b, c, wall.i(), k.i(), t.v / 100, 0, 0, 0);
            Clip q = new Clip(a, b, c);
            s.each((x, y, z) -> q.set(x + a / 2, y + b / 2, z + c / 2, ctx.palette().at(3, x, y, z)));
            return q.centered();
        }

        @Override
        boolean wheel(int d) {
            w.num(w.v + d);
            return true;
        }
    }

    static final class TextTool extends Maker {
        final Opt text = live(Opt.text("text", "Надпись", "Cadance", "\\n — новая строка"));
        final Opt font = live(Opt.choice("font", "Шрифт", new String[] {"SansSerif", "Serif", "Monospaced", "Impact", "Georgia"}, new String[] {"простой", "с засечками", "ровный", "плотный", "книжный"}, ""));
        final Opt size = live(Opt.num("size", "Высота букв", 14, 6, 120, 1, "В блоках"));
        final Opt deep = live(Opt.num("deep", "Толщина", 1, 1, 16, 1, "В блоках"));
        final Opt bold = live(Opt.bool("bold", "Жирный", true, ""));
        final Opt flat = live(Opt.bool("flat", "Лежит на земле", false, "Иначе стоит"));

        TextTool() {
            super("text", "Надпись", 323, 0, "Клик — поставить надпись из блоков");
        }

        @Override
        Clip make() {
            String[] rows = text.text.isEmpty() ? new String[] {"?"} : text.text.split("\\\\n");
            Font f = new Font(font.text, bold.on ? Font.BOLD : Font.PLAIN, 1).deriveFont((float) (size.v * 1.35));
            FontRenderContext fc = new FontRenderContext(null, false, false);
            int w = 1, line = (int) Math.ceil(size.v * 1.35);
            List<GlyphVector> g = new ArrayList<>();
            for (String r : rows) {
                GlyphVector v = f.createGlyphVector(fc, r.isEmpty() ? " " : r);
                g.add(v);
                w = Math.max(w, v.getPixelBounds(fc, 0, 0).width + 2);
            }
            w = Math.min(w, 2000);
            int h = line * rows.length;
            BufferedImage im = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D q = im.createGraphics();
            q.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            q.setColor(java.awt.Color.WHITE);
            for (int i = 0; i < g.size(); i++) {
                Rectangle b = g.get(i).getPixelBounds(fc, 0, 0);
                q.drawGlyphVector(g.get(i), (w - b.width) / 2 - b.x, Math.round(line * (i + 1) - line * 0.28f));
            }
            q.dispose();
            int d = deep.i();
            Clip c = flat.on ? new Clip(w, d, h) : new Clip(w, h, d);
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) if (im.getRGB(x, y) >>> 24 > 127) for (int i = 0; i < d; i++) {
                int s = ctx.palette().at(3, x, y, i);
                if (flat.on) c.set(x, i, y, s);
                else c.set(x, h - 1 - y, i, s);
            }
            return trim(c);
        }

        /** Пустые края убрать: держать за середину самих букв. */
        static Clip trim(Clip c) {
            int[] b = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
            for (int y = 0; y < c.h; y++) for (int z = 0; z < c.l; z++) for (int x = 0; x < c.w; x++) if (c.get(x, y, z) >= 0) Cells.grow(b, x, y, z);
            if (b[3] < b[0]) return c.centered();
            Clip r = new Clip(b[3] - b[0] + 1, b[4] - b[1] + 1, b[5] - b[2] + 1);
            for (int y = 0; y < r.h; y++) for (int z = 0; z < r.l; z++) for (int x = 0; x < r.w; x++) r.set(x, y, z, c.get(x + b[0], y + b[1], z + b[2]));
            return r.centered();
        }
    }

    /** Заливка пустоты: озеро, пещера, комната. */
    static final class Flood extends Tool {
        final Opt form = opt(Opt.choice("form", "Как", new String[] {"down", "all", "ball"}, new String[] {"до уровня", "всё", "шаром"}, "До уровня — не выше места клика, как вода; шаром — не дальше радиуса"));
        final Opt r = opt(Opt.num("r", "Не дальше", 48, 2, 256, 2, "Блоков от клика"));
        final Opt max = opt(Opt.num("max", "Не больше, тыс.", 200, 1, 2000, 1, "Чтобы не утекло на весь мир"));

        Flood() {
            super("flood", "Заливка", Brush.DRAW, 326, 0, "Клик — заполнить пустоту палитрой: озеро, яма, комната");
        }

        @Override
        void down(Hit h) {
            if (h == null) return;
            int[] p = h.next();
            World w = ctx.world();
            Sel s = Ops.flood(w, p[0], p[1], p[2], form.is("down"), max.i() * 1000, r.i());
            if (form.is("ball")) s = s.filter((x, y, z) -> (x - p[0]) * (x - p[0]) + (y - p[1]) * (y - p[1]) + (z - p[2]) * (z - p[2]) <= r.v * r.v);
            else if (s.count >= max.i() * 1000) {
                ctx.say("Вытекает: пустота больше " + max.i() + " тыс. блоков. Закрой дыру или увеличь предел", true);
                return;
            }
            Cells c = new Cells();
            s.each((x, y, z) -> {
                if (ctx.mask().ok(w, x, y, z, ctx.sel(), 5)) Ops.put(c, w, x, y, z, ctx.palette().at(5, x, y, z));
            });
            ctx.commit(c, name);
        }
    }

    /** Вытянуть плоскую грань наружу, вдавить внутрь или сдвинуть. */
    static final class Extrude extends Tool {
        final Opt way = opt(Opt.choice("way", "Что", new String[] {"out", "in", "move"}, new String[] {"вытянуть", "вдавить", "сдвинуть"}, "Сдвинуть — слой едет, за ним пусто"));
        final Opt n = opt(Opt.num("n", "Насколько", 1, 1, 64, 1, "Блоков; колесо тоже меняет"));
        final Opt mode = opt(Opt.choice("mode", "Что связано", new String[] {"block", "state", "solid"}, new String[] {"такой блок", "точно такой", "любое твёрдое"}, ""));
        final Opt max = opt(Opt.num("max", "Не больше, тыс.", 50, 1, 500, 1, "Блоков в грани"));
        private Hit seen;
        private List<double[]> face;

        Extrude() {
            super("extrude", "Вытянуть", Brush.DRAW, 33, 0, "Клик по стене, полу или крыше — вся грань растёт наружу");
        }

        private Sel face(Hit h) {
            return Ops.face(ctx.world(), h.x, h.y, h.z, h.side, mode.text, max.i() * 1000, 256);
        }

        @Override
        void hover(Hit h) {
            if (h == null || seen == null || h.x != seen.x || h.y != seen.y || h.z != seen.z || h.side != seen.side) face = null;
            seen = h;
        }

        @Override
        void down(Hit h) {
            if (h == null) return;
            int[] d = Sel.SIDES[h.side];
            World w = ctx.world();
            Cells c = new Cells();
            int k = n.i();
            face(h).each((x, y, z) -> {
                if (!ctx.mask().ok(w, x, y, z, ctx.sel(), 5)) return;
                int b = w.get(x, y, z);
                if (way.is("out")) for (int i = 1; i <= k; i++) Ops.put(c, w, x + d[0] * i, y + d[1] * i, z + d[2] * i, b);
                else if (way.is("in")) for (int i = 0; i < k && Info.solid(w.get(x - d[0] * i, y - d[1] * i, z - d[2] * i)); i++) Ops.put(c, w, x - d[0] * i, y - d[1] * i, z - d[2] * i, 0);
                else {
                    Ops.put(c, w, x, y, z, 0);
                    Ops.put(c, w, x + d[0] * k, y + d[1] * k, z + d[2] * k, b);
                }
            });
            face = null;
            ctx.commit(c, way.is("in") ? "Вдавить" : way.is("move") ? "Сдвинуть грань" : name);
        }

        @Override
        boolean wheel(int d) {
            n.num(n.v + d);
            return true;
        }

        @Override
        void lines(List<double[]> out) {
            if (seen == null) return;
            if (face == null) {
                face = new ArrayList<>();
                int[] d = Sel.SIDES[seen.side];
                int a = seen.side >> 1;
                int[] k = {0};
                face(seen).each((cx, cy, cz) -> {
                    if (k[0]++ > 1500) return;
                    double x = cx + 0.5 + d[0] * 0.52, y = cy + 0.5 + d[1] * 0.52, z = cz + 0.5 + d[2] * 0.52, qx = a == 2 ? 0 : 0.5, qy = a == 0 ? 0 : 0.5, qz = a == 1 ? 0 : 0.5;
                    boxLines(face, x - qx, y - qy, z - qz, x + qx, y + qy, z + qz, 0x2EE6FF);
                });
            }
            out.addAll(face);
        }
    }

    private Makers() {}
}
