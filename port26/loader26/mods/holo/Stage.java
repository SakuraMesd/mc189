package honoka.loader26.mods.holo;

import honoka.loader26.kit.Kit;
import honoka.loader26.kit.GL11;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/** Холст посередине окна: приближение, рамки и ручки слоёв, прилипание, инструменты мыши, рисование кистью. */
final class Stage {
    private final Editor e;
    private final Kit kit;
    private final Gui g;
    String tool = "select", newShape = "rect";
    /** единиц интерфейса на точку холста и где его угол */
    double zoom = 1, ox, oy;
    boolean fitted, grid = true, snap = true;
    double gridStep = 10;
    private double cx0, cy0, cx1, cy1;
    private final List<double[]> guides = new ArrayList<>();
    private double[] marquee;
    private long lastClick;
    private Layer lastHit;

    Stage(Editor e) {
        this.e = e;
        kit = e.kit;
        g = e.g;
    }

    String hint() {
        return switch (tool) {
            case "select" -> e.sel.isEmpty() ? "Колесо — крупнее, правая кнопка — сдвиг" : "Углы — размер, кружок — поворот";
            case "text" -> "Нажми, где поставить текст";
            case "brush" -> "[ и ] — размер, с Shift — прямая";
            case "eraser" -> "Стирай мышью. [ и ] — размер";
            case "fill" -> "Нажми на место, которое залить";
            case "pick" -> "Нажми на любой цвет на экране";
            default -> "Растяни на холсте. С Shift — ровно";
        };
    }

    // ---------- координаты ----------

    double sx(double x) {
        return ox + x * zoom;
    }

    double sy(double y) {
        return oy + y * zoom;
    }

    private double bx() {
        return (g.mx - ox) / zoom;
    }

    private double by() {
        return (g.my - oy) / zoom;
    }

    boolean over() {
        return !e.worldView && e.board != null && g.mx >= cx0 && g.mx < cx1 && g.my >= cy0 && g.my < cy1;
    }

    private void fit() {
        Board b = e.board;
        zoom = Math.max(0.02, Math.min((cx1 - cx0 - 24) / b.w, (cy1 - cy0 - 24) / b.h));
        ox = (cx0 + cx1 - b.w * zoom) / 2;
        oy = (cy0 + cy1 - b.h * zoom) / 2;
        fitted = true;
    }

    void wheel(int s) {
        if (kit.ctrl() && (tool.equals("brush") || tool.equals("eraser"))) {
            e.panels.brush = Layer.clamp(e.panels.brush * (s > 0 ? 1.15 : 0.87), 1, 300);
            return;
        }
        double bx = bx(), by = by();
        zoom = Layer.clamp(zoom * (s > 0 ? 1.15 : 1 / 1.15), 0.02, 40);
        ox = g.mx - bx * zoom;
        oy = g.my - by * zoom;
    }

    // ---------- рисование ----------

    void draw(int windowH) throws Exception {
        Board b = e.board;
        cx0 = Editor.LEFT + 6;
        cy0 = Editor.TOP + 4;
        cx1 = e.uw - Editor.RIGHT - 6;
        cy1 = e.uh - 18;
        if (!fitted) fit();
        kit.rect(cx0, cy0, cx1 - cx0, cy1 - cy0, 0xD0101426);
        kit.clip(cx0, cy0, cx1 - cx0, cy1 - cy0, g.sc, windowH);
        double w = b.w * zoom, h = b.h * zoom, px = 1.0 / g.sc;
        g.checker(ox, oy, w, h, Math.max(6, Math.max(w, h) / 120));
        if (grid && gridStep * zoom >= 3) {
            for (double i = gridStep; i < b.w; i += gridStep) kit.rect(sx(i), oy, px, h, 0x24FFFFFF);
            for (double i = gridStep; i < b.h; i += gridStep) kit.rect(ox, sy(i), w, px, 0x24FFFFFF);
        }
        board();
        line(ox, oy, ox + w, oy, 0xFF5C7BE0);
        line(ox, oy + h, ox + w, oy + h, 0xFF5C7BE0);
        line(ox, oy, ox, oy + h, 0xFF5C7BE0);
        line(ox + w, oy, ox + w, oy + h, 0xFF5C7BE0);
        boolean select = tool.equals("select");
        Layer hot = select && g.drag == null && over() && g.focus.isEmpty() ? hit(bx(), by()) : null;
        if (hot != null && !e.sel.contains(hot)) frame(hot, 0x90FFFFFF, false);
        for (Layer l : e.sel) frame(l, 0xFF2EE6FF, e.sel.size() == 1 && select);
        for (double[] q : guides) {
            if (q[0] == 0) kit.rect(sx(q[1]), cy0, px, cy1 - cy0, 0xFFFF5FB2);
            else kit.rect(cx0, sy(q[1]), cx1 - cx0, px, 0xFFFF5FB2);
        }
        if (marquee != null) kit.rect(sx(Math.min(marquee[0], marquee[2])), sy(Math.min(marquee[1], marquee[3])), Math.abs(marquee[2] - marquee[0]) * zoom, Math.abs(marquee[3] - marquee[1]) * zoom, 0x302EE6FF);
        if (over() && (tool.equals("brush") || tool.equals("eraser"))) ring(g.mx, g.my, e.panels.brush * zoom / 2);
        kit.unclip();
        if (g.drag == null) guides.clear();
    }

    /** Холст — тем же рисовальщиком, что и в мире. */
    private void board() {
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glPushMatrix();
        try {
            World.state();
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glTranslated(ox, oy, 0);
            GL11.glScaled(zoom, zoom, 1);
            e.render.edit = true;
            e.render.alpha = 1;
            e.render.page(e.board, e.page);
        } finally {
            GL11.glPopMatrix();
            GL11.glPopAttrib();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
            kit.drawItems(new double[] {-1, 0, -1, 0, 0, 0}, 1); // ничего не рисует — приводит в порядок кэш состояний загрузчика
        }
    }

    private final java.util.Map<Board, Render> previews = new java.util.HashMap<>();

    /** Образец: холст целиком в рамке. */
    void preview(Board b, double x, double y, double w, double h) {
        double k = Math.min(w / b.w, h / b.h);
        Render r = previews.computeIfAbsent(b, q -> new Render(new Media()));
        small(x + (w - b.w * k) / 2, y + (h - b.h * k) / 2, k, () -> {
            r.t = e.render.t;
            r.edit = true;
            r.page(b, 0);
        });
    }

    /** Значок фигуры. */
    void mini(String shape, double x, double y, double w, double h) {
        Layer l = new Layer("shape");
        l.shape = shape;
        l.w = w;
        l.h = h;
        l.fillColor = 0xFFB9CCFF;
        small(x, y, 1, () -> e.render.shape(l, 1, Double.NaN));
    }

    private void small(double x, double y, double k, Runnable r) {
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glPushMatrix();
        try {
            World.state();
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glTranslated(x, y, 0);
            GL11.glScaled(k, k, 1);
            r.run();
        } finally {
            GL11.glPopMatrix();
            GL11.glPopAttrib();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
            kit.drawItems(new double[] {-1, 0, -1, 0, 0, 0}, 1);
        }
    }

    private void line(double ax, double ay, double bx, double by, int c) {
        double px = 1.0 / g.sc, l = Math.hypot(bx - ax, by - ay);
        if (Math.abs(ax - bx) < px) kit.rect(ax, Math.min(ay, by), px, l, c);
        else if (Math.abs(ay - by) < px) kit.rect(Math.min(ax, bx), ay, l, px, c);
        else for (int i = 0, n = (int) Math.max(1, l * g.sc); i <= n; i++) kit.rect(ax + (bx - ax) * i / n, ay + (by - ay) * i / n, px, px, c);
    }

    private void ring(double x, double y, double r) {
        double px = 1.0 / g.sc;
        int n = (int) Math.max(12, Math.min(600, r * 6));
        for (int i = 0; i < n; i++) {
            double a = Math.PI * 2 * i / n;
            kit.rect(x + Math.cos(a) * r, y + Math.sin(a) * r, px * 1.5, px * 1.5, i % 4 < 2 ? 0xFFFFFFFF : 0xFF000000);
        }
    }

    // ---------- рамки ----------

    /** Точка слоя (доли рамки) на холсте — с поворотом. */
    private static double[] corner(Layer l, double u, double v) {
        double a = Math.toRadians(l.rot), x = (u - 0.5) * l.w, y = (v - 0.5) * l.h;
        return new double[] {l.x + l.w / 2 + x * Math.cos(a) - y * Math.sin(a), l.y + l.h / 2 + x * Math.sin(a) + y * Math.cos(a)};
    }

    /** Точка холста → точка слоя от его левого верхнего угла, без поворота. */
    private static double[] local(Layer l, double x, double y) {
        double a = -Math.toRadians(l.rot), dx = x - l.x - l.w / 2, dy = y - l.y - l.h / 2;
        return new double[] {dx * Math.cos(a) - dy * Math.sin(a) + l.w / 2, dx * Math.sin(a) + dy * Math.cos(a) + l.h / 2};
    }

    private static final double[][] HANDLES = {{0, 0}, {1, 0}, {1, 1}, {0, 1}, {0.5, 0}, {1, 0.5}, {0.5, 1}, {0, 0.5}};

    private double[] knob(Layer l) {
        double[] t = corner(l, 0.5, 0);
        double a = Math.toRadians(l.rot);
        return new double[] {sx(t[0]) + Math.sin(a) * 14, sy(t[1]) - Math.cos(a) * 14};
    }

    private void frame(Layer l, int c, boolean handles) {
        double[][] q = {corner(l, 0, 0), corner(l, 1, 0), corner(l, 1, 1), corner(l, 0, 1)};
        for (int i = 0; i < 4; i++) line(sx(q[i][0]), sy(q[i][1]), sx(q[(i + 1) % 4][0]), sy(q[(i + 1) % 4][1]), c);
        if (!handles || l.lock) return;
        double[] t = corner(l, 0.5, 0), k = knob(l);
        line(sx(t[0]), sy(t[1]), k[0], k[1], c);
        kit.rect(k[0] - 2, k[1] - 3, 4, 6, 0xFF2EE6FF);
        kit.rect(k[0] - 3, k[1] - 2, 6, 4, 0xFF2EE6FF);
        for (double[] h : HANDLES) {
            double[] p = corner(l, h[0], h[1]);
            kit.rect(sx(p[0]) - 2.5, sy(p[1]) - 2.5, 5, 5, 0xFF050A24);
            kit.rect(sx(p[0]) - 1.5, sy(p[1]) - 1.5, 3, 3, 0xFFFFFFFF);
        }
    }

    /** Верхний слой под точкой холста. */
    private Layer hit(double x, double y) {
        double m = 3 / zoom;
        for (int i = e.layers().size() - 1; i >= 0; i--) {
            Layer l = e.layers().get(i);
            if (l.hide || l.lock) continue;
            double[] p = local(l, x, y);
            if (p[0] >= -m && p[1] >= -m && p[0] <= l.w + m && p[1] <= l.h + m) return l;
        }
        return null;
    }

    // ---------- нажатия ----------

    /** Правая и средняя кнопка — двигать холст. */
    void pan() {
        if (!over()) return;
        double a = g.mx - ox, b = g.my - oy;
        g.drag = (ux, uy) -> {
            ox = ux - a;
            oy = uy - b;
        };
    }

    private Runnable made;

    /** Отпустили кнопку: закончить начатое. */
    void up() {
        Runnable r = made;
        made = null;
        if (r != null) {
            r.run();
            e.touch();
        }
        if (marquee == null) return;
        double a = Math.min(marquee[0], marquee[2]), b = Math.min(marquee[1], marquee[3]), c = Math.max(marquee[0], marquee[2]), d = Math.max(marquee[1], marquee[3]);
        marquee = null;
        if (c - a > 2 && d - b > 2) for (Layer l : e.layers()) if (!l.hide && !l.lock && l.x < c && l.x + l.w > a && l.y < d && l.y + l.h > b && !e.sel.contains(l)) e.sel.add(l);
    }

    void down() {
        double x = bx(), y = by();
        switch (tool) {
            case "select" -> select(x, y);
            case "text" -> {
                Layer l = e.addText(x, y);
                tool = "select";
                e.panels.tab = 0;
                startText(l);
            }
            case "rect", "shape", "line" -> shape(x, y);
            case "brush", "eraser" -> brush(x, y);
            case "fill" -> {
                Layer l = target();
                Paint p = paint(l);
                if (p == null) {
                    e.say("Рисунок ещё качается — секунду", true);
                    return;
                }
                e.editPaint(l, p);
                e.panels.dress(p, false);
                double[] q = local(l, x, y);
                p.fill((int) Math.floor(q[0] / l.w * p.w), (int) Math.floor(q[1] / l.h * p.h), e.panels.tolerance);
                e.drawn(l);
            }
            case "pick" -> sampling = take = true;
            default -> { }
        }
    }

    void startText(Layer l) {
        e.sel.clear();
        e.sel.add(l);
        e.box.set(l.text);
        e.box.focus = true;
        e.box.from = 0;
        e.box.at = l.text.length();
    }

    private void select(double x, double y) {
        Layer s = e.one();
        if (s != null && !s.lock && grab(s)) return;
        Layer l = hit(x, y);
        long now = System.currentTimeMillis();
        if (l != null && l == lastHit && now - lastClick < 350 && l.is("text")) {
            e.panels.tab = 0;
            startText(l);
            return;
        }
        lastClick = now;
        lastHit = l;
        if (l == null) {
            if (!kit.shift()) e.sel.clear();
            marquee = new double[] {x, y, x, y};
            g.drag = (ux, uy) -> {
                if (marquee == null) return;
                marquee[2] = bx();
                marquee[3] = by();
            };
            return;
        }
        if (kit.shift()) {
            if (!e.sel.remove(l)) e.sel.add(l);
            return;
        }
        if (!e.sel.contains(l)) {
            e.sel.clear();
            e.sel.add(l);
            e.panels.picker = null;
        }
        move(x, y);
    }

    /** Ручки выбранного слоя: поворот и размер. */
    private boolean grab(Layer s) {
        double[] k = knob(s);
        if (Math.hypot(g.mx - k[0], g.my - k[1]) < 6) {
            e.edit("rot");
            g.drag = (ux, uy) -> {
                double a = Math.toDegrees(Math.atan2(by() - s.y - s.h / 2, bx() - s.x - s.w / 2)) + 90, st = kit.shift() ? 1 : 5;
                s.rot = Editor.wrap(Math.round(a / st) * st);
                e.touch();
            };
            return true;
        }
        for (double[] h : HANDLES) {
            double[] p = corner(s, h[0], h[1]);
            if (Math.abs(g.mx - sx(p[0])) > 4.5 || Math.abs(g.my - sy(p[1])) > 4.5) continue;
            resize(s, h);
            return true;
        }
        return false;
    }

    private void move(double x, double y) {
        List<Layer> what = new ArrayList<>(e.sel);
        double[][] from = new double[what.size()][];
        for (int i = 0; i < from.length; i++) from[i] = new double[] {what.get(i).x, what.get(i).y};
        boolean[] begun = {false};
        g.drag = (ux, uy) -> {
            double dx = bx() - x, dy = by() - y;
            if (!begun[0] && Math.hypot(dx, dy) * zoom < 2) return;
            if (!begun[0]) e.edit("move");
            begun[0] = true;
            guides.clear();
            if (kit.shift()) { // по одной оси
                if (Math.abs(dx) > Math.abs(dy)) dy = 0;
                else dx = 0;
            }
            double[] d = snapped(what, from, dx, dy);
            for (int i = 0; i < what.size(); i++) {
                what.get(i).x = Math.round((from[i][0] + d[0]) * 2) / 2.0;
                what.get(i).y = Math.round((from[i][1] + d[1]) * 2) / 2.0;
            }
            e.touch();
        };
    }

    /** Прилипание: края и середина выбранного — к краям и середине холста и других слоёв; иначе — к сетке. */
    private double[] snapped(List<Layer> what, double[][] from, double dx, double dy) {
        if (!snap || kit.ctrl()) return new double[] {dx, dy};
        double x0 = 1e9, y0 = 1e9, x1 = -1e9, y1 = -1e9;
        for (int i = 0; i < what.size(); i++) {
            x0 = Math.min(x0, from[i][0]);
            y0 = Math.min(y0, from[i][1]);
            x1 = Math.max(x1, from[i][0] + what.get(i).w);
            y1 = Math.max(y1, from[i][1] + what.get(i).h);
        }
        return new double[] {near(0, edges(what, true), dx, x0, (x0 + x1) / 2, x1), near(1, edges(what, false), dy, y0, (y0 + y1) / 2, y1)};
    }

    private List<Double> edges(List<Layer> me, boolean x) {
        double s = x ? e.board.w : e.board.h;
        List<Double> r = new ArrayList<>(List.of(0.0, s / 2, s));
        for (Layer l : e.layers()) if (!me.contains(l) && !l.hide) Collections.addAll(r, x ? l.x : l.y, x ? l.x + l.w / 2 : l.y + l.h / 2, x ? l.x + l.w : l.y + l.h);
        return r;
    }

    private double near(int axis, List<Double> lines, double d, double... mine) {
        double best = 4 / zoom, r = Double.NaN, at = 0;
        for (double v : lines)
            for (double m : mine) {
                double q = Math.abs(m + d - v);
                if (q < best) {
                    best = q;
                    r = v - m;
                    at = v;
                }
            }
        if (!Double.isNaN(r)) {
            guides.add(new double[] {axis, at});
            return r;
        }
        return grid ? Math.round((mine[0] + d) / gridStep) * gridStep - mine[0] : d;
    }

    private void resize(Layer l, double[] h) {
        e.edit("size");
        double w0 = l.w, h0 = l.h, size0 = l.size, o0 = l.outline;
        double[] fixed = corner(l, 1 - h[0], 1 - h[1]);
        boolean diag = h[0] != 0.5 && h[1] != 0.5;
        g.drag = (ux, uy) -> {
            double px = bx(), py = by();
            guides.clear();
            if (snap && !kit.ctrl() && l.rot == 0) {
                if (h[0] != 0.5) px += near(0, edges(List.of(l), true), 0, px);
                if (h[1] != 0.5) py += near(1, edges(List.of(l), false), 0, py);
            }
            double a = -Math.toRadians(l.rot), dx = px - fixed[0], dy = py - fixed[1];
            double lx = dx * Math.cos(a) - dy * Math.sin(a), ly = dx * Math.sin(a) + dy * Math.cos(a);
            double w = h[0] == 0.5 ? w0 : Math.max(2, h[0] == 1 ? lx : -lx), q = h[1] == 0.5 ? h0 : Math.max(2, h[1] == 1 ? ly : -ly);
            boolean text = l.is("text") && l.auto;
            if (diag && (text || kit.shift() || l.is("image") || l.is("video"))) { // с той же пропорцией
                double k = Math.max(w / w0, q / h0);
                w = w0 * k;
                q = h0 * k;
            }
            if (text && diag) { // текст растёт буквами
                l.size = Math.max(2, size0 * w / w0);
                l.outline = o0 * w / w0;
            } else if (text) l.auto = false; // а за сторону — рамкой: слова переносятся
            l.w = w;
            l.h = q;
            if (text && diag) {
                e.render.fitText(l);
                w = l.w;
                q = l.h;
            }
            // противоположный угол стоит на месте
            double b = Math.toRadians(l.rot), kx = (h[0] - 0.5) * w, ky = (h[1] - 0.5) * q;
            l.x = fixed[0] + kx * Math.cos(b) - ky * Math.sin(b) - w / 2;
            l.y = fixed[1] + kx * Math.sin(b) + ky * Math.cos(b) - q / 2;
            e.touch();
        };
    }

    private void shape(double x, double y) {
        boolean line = tool.equals("line"), step = snap && grid && !kit.ctrl();
        Layer l = new Layer("shape");
        l.shape = tool.equals("shape") ? newShape : "rect";
        l.fillColor = e.panels.color;
        double ax = step ? Math.round(x / gridStep) * gridStep : x, ay = step ? Math.round(y / gridStep) * gridStep : y;
        l.x = ax;
        l.y = ay;
        l.w = line ? 1 : 2;
        l.h = line ? 4 : 2;
        e.add(l);
        g.drag = (ux, uy) -> {
            double qx = step ? Math.round(bx() / gridStep) * gridStep : bx(), qy = step ? Math.round(by() / gridStep) * gridStep : by();
            if (line) {
                double len = Math.max(1, Math.hypot(qx - ax, qy - ay)), a = Math.toDegrees(Math.atan2(qy - ay, qx - ax));
                if (kit.shift()) a = Math.round(a / 15) * 15;
                l.w = len;
                l.rot = a;
                l.x = ax + Math.cos(Math.toRadians(a)) * len / 2 - len / 2;
                l.y = ay + Math.sin(Math.toRadians(a)) * len / 2 - l.h / 2;
            } else {
                double w = Math.abs(qx - ax), h = Math.abs(qy - ay);
                if (kit.shift()) w = h = Math.max(w, h);
                l.w = Math.max(2, w);
                l.h = Math.max(2, h);
                l.x = qx < ax ? ax - l.w : ax;
                l.y = qy < ay ? ay - l.h : ay;
            }
            e.touch();
        };
        made = () -> {
            if (l.w < 4 && l.h < 5) { // просто нажали — обычный размер
                l.w = line ? e.board.w / 2 : Math.min(e.board.w, e.board.h) / 2;
                l.h = line ? 4 : l.w;
                l.x = ax - l.w / 2;
                l.y = ay - l.h / 2;
            }
            tool = "select";
        };
    }

    // ---------- рисунок ----------

    /** точек рисунка на точку холста для нового рисунка; мельче половины — «пиксели» */
    double resolution = 1;
    private double[] lastDab;

    /** Холст рисунка слоя; null — ещё качается. */
    Paint paint(Layer l) {
        Paint p = e.media.live.get(l.id);
        if (p != null) return p;
        if (l.src.isEmpty()) p = new Paint((int) Layer.clamp(l.w, 1, Paint.MAX), (int) Layer.clamp(l.h, 1, Paint.MAX));
        else {
            byte[] d = e.media.bytes(l.src);
            if (d == null) return null;
            try {
                BufferedImage i = ImageIO.read(new ByteArrayInputStream(d));
                if (i == null) return null;
                p = Paint.of(i);
            } catch (java.io.IOException x) {
                return null;
            }
        }
        e.media.live.put(l.id, p);
        e.known(l, p);
        return p;
    }

    /** Слой, по которому рисовать: выбранный рисунок, иначе верхний, иначе новый — над фоном, под остальным. */
    Layer target() {
        Layer s = e.one();
        if (s != null && s.is("paint") && !s.lock) return s;
        for (int i = e.layers().size() - 1; i >= 0; i--) {
            Layer l = e.layers().get(i);
            if (!l.is("paint") || l.hide || l.lock) continue;
            e.sel.clear();
            e.sel.add(l);
            return l;
        }
        return newPaint();
    }

    Layer newPaint() {
        Board b = e.board;
        e.edit("");
        Layer l = new Layer("paint");
        l.id = b.freeId();
        l.w = b.w;
        l.h = b.h;
        l.pixel = resolution < 0.5;
        int at = 0;
        for (Layer q : e.layers()) {
            if (q.is("text") || q.w * q.h < b.w * b.h * 0.8) break;
            at++;
        }
        e.layers().add(at, l);
        double k = Math.min(resolution, Paint.MAX / Math.max(b.w, b.h));
        Paint p = new Paint((int) Math.max(4, Math.round(b.w * k)), (int) Math.max(4, Math.round(b.h * k)));
        e.media.live.put(l.id, p);
        e.known(l, p);
        e.sel.clear();
        e.sel.add(l);
        return l;
    }

    private void brush(double x, double y) {
        Layer l = target();
        Paint p = paint(l);
        if (p == null) {
            e.say("Рисунок ещё качается — секунду", true);
            return;
        }
        e.editPaint(l, p);
        e.panels.dress(p, tool.equals("eraser"));
        double kx = p.w / l.w, ky = p.h / l.h;
        p.size = (int) Math.max(1, Math.round(e.panels.brush * (kx + ky) / 2));
        double[] q = local(l, x, y);
        if (kit.shift() && lastDab != null) { // прямая от прошлого мазка
            p.begin(lastDab[0], lastDab[1]);
            p.to(q[0] * kx, q[1] * ky);
        } else p.begin(q[0] * kx, q[1] * ky);
        lastDab = new double[] {q[0] * kx, q[1] * ky};
        e.drawn(l);
        g.drag = (ux, uy) -> {
            double[] r = local(l, bx(), by());
            p.to(r[0] * kx, r[1] * ky);
            lastDab = new double[] {r[0] * kx, r[1] * ky};
            e.drawn(l);
        };
        made = () -> {
            p.end();
            e.drawn(l);
        };
    }

    // ---------- пипетка ----------

    private boolean sampling, take;
    private Consumer<Integer> sampled;

    void startSample(Consumer<Integer> to) {
        sampling = true;
        sampled = to;
    }

    /** Нажали с пипеткой в руке. */
    boolean taking() {
        if (sampling) take = true;
        return sampling;
    }

    /** Цвет точки экрана под мышью — после того, как всё нарисовано. */
    void sample(int x, int y, int windowH) {
        if (!sampling) return;
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(4);
        GL11.glReadPixels(x, windowH - 1 - y, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b);
        int c = b.get(3) == 0 ? canvasColor() : 0xFF000000 | (b.get(0) & 255) << 16 | (b.get(1) & 255) << 8 | b.get(2) & 255;
        kit.rect(g.mx + 8, g.my + 8, 18, 18, 0xFF050A24);
        kit.rect(g.mx + 9, g.my + 9, 16, 16, c);
        if (!take) return;
        take = sampling = false;
        if (sampled != null) sampled.accept(c);
        else e.panels.color = c;
        sampled = null;
        e.panels.remember(c);
        if (tool.equals("pick")) tool = "brush";
    }

    /**
     * 26: прочитать кадр нельзя (glReadPixels) — цвет берётся с холста: точка рисунка под мышью, иначе цвет верхнего слоя
     * (текст — цвет букв, фигура — заливка), иначе — фон холста под шахматкой.
     */
    private int canvasColor() {
        if (!over()) return 0xFF000000;
        double x = bx(), y = by();
        for (int i = e.layers().size() - 1; i >= 0; i--) {
            Layer l = e.layers().get(i);
            if (l.hide) continue;
            double[] p = local(l, x, y);
            if (p[0] < 0 || p[1] < 0 || p[0] >= l.w || p[1] >= l.h) continue;
            if (l.is("paint") || l.is("image")) {
                Paint q = e.media.live.get(l.id);
                if (q == null) continue;
                int px = (int) (p[0] / l.w * q.w), py = (int) (p[1] / l.h * q.h), v = q.px[Math.min(q.h - 1, py) * q.w + Math.min(q.w - 1, px)];
                if (v >>> 24 == 0) continue;
                return 0xFF000000 | v;
            }
            return 0xFF000000 | (l.is("text") ? l.textColor : l.fillColor);
        }
        return 0xFF2A2F45;
    }

    /** Esc: бросить пипетку или вернуться к выбору; true — было что бросить. */
    boolean cancel() {
        boolean was = sampling || !tool.equals("select") && !e.worldView;
        sampling = take = false;
        if (!e.worldView) tool = "select";
        return was;
    }

    void key(int code) {
        Panels p = e.panels;
        switch (code) {
            case 47 -> tool = "select";
            case 20 -> tool = "text";
            case 19 -> tool = "rect";
            case 24 -> tool = "shape";
            case 38 -> tool = "line";
            case 48 -> tool = "brush";
            case 18 -> tool = "eraser";
            case 34 -> tool = "fill";
            case 23 -> tool = "pick";
            case 11 -> fitted = false; // 0
            case 26 -> p.brush = Math.max(1, p.brush - Math.max(1, p.brush * 0.15));
            case 27 -> p.brush = Math.min(300, p.brush + Math.max(1, p.brush * 0.15));
            default -> { }
        }
    }

    // ---------- картинка из буфера и с компьютера ----------

    private volatile byte[] pasted;
    private volatile String pasteNote;

    void pasteImage() {
        e.say("Смотрю буфер обмена…", false);
        Clip.image(i -> {
            if (i == null) {
                pasteNote = "В буфере нет картинки";
                return;
            }
            try {
                java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
                ImageIO.write(i, "png", o);
                pasted = o.toByteArray();
            } catch (java.io.IOException x) {
                pasteNote = "Картинка не читается";
            }
        });
    }

    /** Из тика игры: что принёс поток буфера обмена. */
    void tick() {
        byte[] d = pasted;
        String n = pasteNote;
        pasted = null;
        pasteNote = null;
        if (d != null) e.upload("paste_" + Long.toString(System.currentTimeMillis() / 1000, 36) + ".png", d);
        if (n != null) e.say(n, true);
    }

    /** Папка, откуда берутся картинки с компьютера. */
    File folder() {
        File f = new File(kit.dir(), "pictures");
        f.mkdirs();
        return f;
    }
}
