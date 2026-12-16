package ink.hoka.edit;

import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Инструменты выделения: ящик, палочка, кисть, лассо. */
abstract class Selects extends Tool {
    static final String CAT = "Выделение";

    private Selects(String id, String name, int icon, int dmg, String about) {
        super(id, name, CAT, icon, dmg, about);
    }

    static List<Tool> all() {
        List<Tool> l = new ArrayList<>();
        l.add(new Box());
        l.add(new Magic());
        l.add(new Paint());
        l.add(new Lasso());
        return l;
    }

    static int[] norm(int[] a, int[] b) {
        return new int[] {Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.min(a[2], b[2]), Math.max(a[0], b[0]), Math.max(a[1], b[1]), Math.max(a[2], b[2])};
    }

    /** Ящик: нажал — первый угол, отпустил на другом блоке или кликнул ещё раз — второй. */
    static final class Box extends Selects {
        private int[] a, seen, start;
        private boolean drag, moved;

        Box() {
            super("box", "Ящик", 271, 0, "Нажми на угол и веди до другого угла. Колесо — сдвинуть дальнюю грань готового ящика");
        }

        @Override
        void down(Hit h) {
            if (h == null) return;
            int[] c = {h.x, h.y, h.z};
            if (a != null) {
                done(c);
                return;
            }
            a = start = c;
            drag = true;
            moved = false;
        }

        @Override
        void move(Hit h) {
            if (!drag || h == null) return;
            int[] c = {h.x, h.y, h.z};
            moved |= !Arrays.equals(c, start);
            if (moved) seen = c;
        }

        @Override
        void hover(Hit h) {
            if (a != null && !drag) seen = h == null ? null : new int[] {h.x, h.y, h.z};
        }

        @Override
        void up() {
            if (drag && moved && seen != null) done(seen);
            drag = false;
        }

        private void done(int[] b) {
            int[] q = norm(a, b);
            if (Sel.volume(q) > Sel.MAX) ctx.say("Слишком большая область", true);
            else ctx.sel(Sel.box(q), null);
            a = seen = null;
        }

        @Override
        boolean wheel(int d) {
            Sel s = ctx.sel();
            if (s == null || s.solid == null) return false;
            int[] q = s.solid.clone();
            double[] e = ctx.eye();
            int i = Math.abs(e[4]) > 0.7 ? 1 : Math.abs(e[3]) > Math.abs(e[5]) ? 0 : 2;
            boolean plus = e[3 + i] > 0;
            q[plus ? i + 3 : i] += plus ? d : -d;
            if (q[i] <= q[i + 3] && Sel.volume(q) <= Sel.MAX) ctx.sel(Sel.box(q), "replace");
            return true;
        }

        @Override
        boolean cancel() {
            boolean was = a != null;
            a = seen = null;
            drag = false;
            return was;
        }

        private int[] now() {
            return norm(a, seen == null ? a : seen);
        }

        @Override
        void lines(List<double[]> out) {
            if (a == null) return;
            int[] q = now();
            boxLines(out, q[0] - 0.01, q[1] - 0.01, q[2] - 0.01, q[3] + 1.01, q[4] + 1.01, q[5] + 1.01, 0xFFD65A);
        }

        @Override
        String hint() {
            if (a == null) return about;
            int[] q = now();
            return "Второй угол: " + (q[3] - q[0] + 1) + " × " + (q[4] - q[1] + 1) + " × " + (q[5] - q[2] + 1) + ". Esc — сначала";
        }
    }

    /** Палочка: всё связанное с блоком. */
    static final class Magic extends Selects {
        final Opt mode = opt(Opt.choice("mode", "Что связано", new String[] {"block", "state", "solid", "any"}, new String[] {"такой блок", "точно такой", "твёрдое", "всё"}, "По каким блокам расползаться"));
        final Opt face = opt(Opt.bool("face", "Только грань", false, "Только открытая плоская грань, по которой кликнул"));
        final Opt corner = opt(Opt.bool("corner", "Через углы", false, "Считать связанными и блоки, которые касаются углом"));
        final Opt max = opt(Opt.num("max", "Не больше, тыс.", 100, 1, 2000, 1, "Предел блоков"));
        final Opt range = opt(Opt.num("range", "Не дальше", 128, 4, 512, 4, "Блоков от клика"));

        Magic() {
            super("magic", "Палочка", 369, 0, "Клик — выделить всё, что связано с этим блоком");
        }

        @Override
        void down(Hit h) {
            if (h == null) return;
            int n = max.i() * 1000;
            Sel s = face.on ? Ops.face(ctx.world(), h.x, h.y, h.z, h.side, mode.text, n, range.i()) : Ops.magic(ctx.world(), h.x, h.y, h.z, mode.text, n, corner.on, range.i());
            if (s.count >= n) ctx.say("Взят предел: " + max.i() + " тыс. блоков, дальше тоже связано", true);
            ctx.sel(s, null);
        }
    }

    /** Кисть выделения. */
    static final class Paint extends Selects {
        final Opt r = opt(Opt.num("r", "Радиус", 3, 0, 32, 1, "Колесо — больше и меньше"));
        final Opt solid = opt(Opt.bool("solid", "Только блоки", true, "Воздух не выделять"));
        private Sel s;
        private Hit at;

        Paint() {
            super("selpaint", "Кистью", 280, 0, "Веди мышью — выделяется всё, чего коснулся");
        }

        @Override
        void down(Hit h) {
            s = new Sel();
            move(h);
        }

        @Override
        void move(Hit h) {
            at = h;
            if (s == null || h == null) return;
            int n = r.i();
            for (int y = -n; y <= n; y++) for (int z = -n; z <= n; z++) for (int x = -n; x <= n; x++)
                if (x * x + y * y + z * z <= (n + 0.35) * (n + 0.35) && (!solid.on || !Info.air(ctx.world().get(h.x + x, h.y + y, h.z + z)))) s.add(h.x + x, h.y + y, h.z + z);
        }

        @Override
        void hover(Hit h) {
            at = h;
        }

        @Override
        void up() {
            Sel q = s;
            s = null;
            if (q != null && !q.isEmpty()) ctx.sel(q, null);
        }

        @Override
        boolean cancel() {
            boolean was = s != null;
            s = null;
            return was;
        }

        @Override
        boolean wheel(int d) {
            r.num(r.v + d);
            return true;
        }

        @Override
        void lines(List<double[]> out) {
            if (at != null) boxLines(out, at.x - r.v, at.y - r.v, at.z - r.v, at.x + r.v + 1, at.y + r.v + 1, at.z + r.v + 1, 0xFFD65A);
            if (s == null) return;
            int k = 0;
            for (int[] c : s.shell()) if (k++ < 3000) cell(out, c[0], c[1], c[2], 0xFFD65A);
        }
    }

    /** Лассо: обвести на экране; берёт поверхность, которую видно, на глубину depth. */
    static final class Lasso extends Selects {
        interface Ray {
            /** Блок под точкой экрана; null — небо. */
            Hit at(double x, double y);
        }

        final Opt depth = opt(Opt.num("depth", "Глубина", 1, 1, 64, 1, "Сколько блоков вглубь от поверхности"));
        final Opt solid = opt(Opt.bool("solid", "Только твёрдое", true, "Траву и цветы не брать"));
        /** точки на экране; как по точке найти блок — даёт окно */
        final List<double[]> path = new ArrayList<>();
        Ray ray;
        private boolean drawing;

        Lasso() {
            super("lasso", "Лассо", 420, 0, "Обведи мышью место на экране — выделится то, что внутри");
        }

        void begin() {
            path.clear();
            drawing = true;
        }

        void point(double x, double y) {
            if (!drawing) return;
            if (path.isEmpty() || Math.hypot(path.get(path.size() - 1)[0] - x, path.get(path.size() - 1)[1] - y) > 4) path.add(new double[] {x, y});
        }

        @Override
        boolean cancel() {
            boolean was = drawing;
            drawing = false;
            path.clear();
            return was;
        }

        @Override
        void up() {
            if (!drawing) return;
            drawing = false;
            List<double[]> l = new ArrayList<>(path);
            path.clear();
            if (l.size() < 3 || ray == null) return;
            Path2D p = new Path2D.Double();
            p.moveTo(l.get(0)[0], l.get(0)[1]);
            for (double[] q : l) p.lineTo(q[0], q[1]);
            p.closePath();
            java.awt.Rectangle r = p.getBounds();
            Sel s = new Sel();
            double step = Math.max(2, Math.sqrt(r.width * (double) r.height / 60000));
            for (double y = r.y; y <= r.y + r.height; y += step) for (double x = r.x; x <= r.x + r.width; x += step) {
                Hit h = p.contains(x, y) ? ray.at(x, y) : null;
                if (h == null) continue;
                int[] d = Sel.SIDES[h.side];
                for (int i = 0; i < depth.i(); i++) {
                    int a = h.x - d[0] * i, b = h.y - d[1] * i, c = h.z - d[2] * i, v = ctx.world().get(a, b, c);
                    if (Info.air(v) || solid.on && !Info.solid(v)) break;
                    s.add(a, b, c);
                }
            }
            if (!s.isEmpty()) ctx.sel(s, null);
        }
    }
}
