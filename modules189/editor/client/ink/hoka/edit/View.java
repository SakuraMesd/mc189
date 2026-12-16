package ink.hoka.edit;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

/** Камера игры (матрицы кадра) и рисование редактора в мире: предпросмотр, выделение, линии, стрелки. */
final class View {
    private final Editor ed;
    private final FloatBuffer buf = BufferUtils.createFloatBuffer(16);
    private final float[] mv = new float[16], pr = new float[16];
    private double[] inv;
    /** начало координат кадра: ноги наблюдателя, мировая высота */
    final double[] cam = new double[3];
    int w = 1, h = 1;
    private final Ghost tool, place, wait;
    private final Ghost.Skin skin = new Ghost.Skin();
    private Clip local;
    private Cells localCells;
    /** ручка под мышью, −1 — нет */
    int hot = -1;

    /** Стрелка: точка, направление, цвет; тянут — run(на сколько блоков с начала). */
    static final class Handle {
        double[] at, dir;
        int rgb;
        java.util.function.IntConsumer pull;

        Handle(double[] at, double[] dir, int rgb, java.util.function.IntConsumer pull) {
            this.at = at;
            this.dir = dir;
            this.rgb = rgb;
            this.pull = pull;
        }
    }

    List<Handle> handles = new ArrayList<>();

    View(Editor e) {
        ed = e;
        tool = new Ghost(e.game);
        place = new Ghost(e.game);
        wait = new Ghost(e.game);
    }

    void free() {
        tool.free();
        place.free();
        wait.free();
        skin.show(null);
    }

    // ---------- камера ----------

    /** В начале рисования мира. */
    void capture(int w, int h, double[] feet) {
        this.w = w;
        this.h = h;
        buf.clear();
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, buf);
        buf.get(mv);
        buf.clear();
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, buf);
        buf.get(pr);
        System.arraycopy(feet, 0, cam, 0, 3);
        inv = invert(mul(pr, mv));
        double[] o = un(0, 0, -1), f = un(0, 0, 1);
        double[] m = invert(d(mv));
        if (m == null || o == null || f == null) return;
        double[] e = ed.eye;
        e[0] = m[12] + cam[0];
        e[1] = m[13] + cam[1];
        e[2] = m[14] + cam[2];
        double x = f[0] - o[0], y = f[1] - o[1], z = f[2] - o[2], l = Math.sqrt(x * x + y * y + z * z);
        e[3] = x / l;
        e[4] = y / l;
        e[5] = z / l;
        System.arraycopy(e, 0, ed.look, 0, 6);
    }

    /** Инструменты смотрят туда, куда показывает мышь. */
    void point(double mx, double my) {
        System.arraycopy(dir(mx, my), 0, ed.eye, 3, 3);
    }

    private static double[] d(float[] a) {
        double[] r = new double[16];
        for (int i = 0; i < 16; i++) r[i] = a[i];
        return r;
    }

    /** a · b, матрицы по столбцам. */
    static double[] mul(float[] a, float[] b) {
        double[] r = new double[16];
        for (int c = 0; c < 4; c++) for (int i = 0; i < 4; i++) for (int k = 0; k < 4; k++) r[c * 4 + i] += (double) a[k * 4 + i] * b[c * 4 + k];
        return r;
    }

    static double[] invert(double[] m) {
        double[][] a = new double[4][8];
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 4; j++) a[i][j] = m[j * 4 + i];
            a[i][4 + i] = 1;
        }
        for (int c = 0; c < 4; c++) {
            int p = c;
            for (int i = c; i < 4; i++) if (Math.abs(a[i][c]) > Math.abs(a[p][c])) p = i;
            if (Math.abs(a[p][c]) < 1e-14) return null;
            double[] t = a[p];
            a[p] = a[c];
            a[c] = t;
            double k = a[c][c];
            for (int j = 0; j < 8; j++) a[c][j] /= k;
            for (int i = 0; i < 4; i++) if (i != c) {
                double q = a[i][c];
                for (int j = 0; j < 8; j++) a[i][j] -= q * a[c][j];
            }
        }
        double[] r = new double[16];
        for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) r[j * 4 + i] = a[i][4 + j];
        return r;
    }

    private double[] un(double x, double y, double z) {
        if (inv == null) return null;
        double[] r = new double[4];
        for (int i = 0; i < 4; i++) r[i] = inv[i] * x + inv[4 + i] * y + inv[8 + i] * z + inv[12 + i];
        return new double[] {r[0] / r[3], r[1] / r[3], r[2] / r[3]};
    }

    /** Луч через точку экрана: {направление}; начало — глаз. */
    double[] dir(double mx, double my) {
        double nx = mx / w * 2 - 1, ny = 1 - my / h * 2;
        double[] a = un(nx, ny, -1), b = un(nx, ny, 1);
        if (a == null || b == null) return new double[] {0, 0, 1};
        double x = b[0] - a[0], y = b[1] - a[1], z = b[2] - a[2], l = Math.sqrt(x * x + y * y + z * z);
        return new double[] {x / l, y / l, z / l};
    }

    Tool.Hit pick(double mx, double my, double far) {
        return Editor.ray(ed.world(), ed.eye, dir(mx, my), far, false);
    }

    /** Точка мира → пиксели экрана; null — за спиной. */
    double[] screen(double x, double y, double z) {
        double[] m = mul(pr, mv);
        double a = x - cam[0], b = y - cam[1], c = z - cam[2];
        double q = m[3] * a + m[7] * b + m[11] * c + m[15];
        if (q <= 0.01) return null;
        double sx = (m[0] * a + m[4] * b + m[8] * c + m[12]) / q, sy = (m[1] * a + m[5] * b + m[9] * c + m[13]) / q;
        return new double[] {(sx + 1) / 2 * w, (1 - sy) / 2 * h};
    }

    // ---------- стрелки ----------

    /** Длина стрелки — чтобы на экране была одного размера. */
    private double size(double[] p) {
        double[] e = ed.eye;
        return Math.max(1.5, Math.sqrt(Math.pow(p[0] - e[0], 2) + Math.pow(p[1] - e[1], 2) + Math.pow(p[2] - e[2], 2)) * 0.12);
    }

    int handle(double mx, double my) {
        int best = -1;
        double min = 9;
        for (int i = 0; i < handles.size(); i++) {
            Handle q = handles.get(i);
            double l = size(q.at);
            double[] a = screen(q.at[0], q.at[1], q.at[2]), b = screen(q.at[0] + q.dir[0] * l, q.at[1] + q.dir[1] * l, q.at[2] + q.dir[2] * l);
            if (a == null || b == null) continue;
            double vx = b[0] - a[0], vy = b[1] - a[1], n = vx * vx + vy * vy, t = n == 0 ? 0 : Math.max(0.25, Math.min(1, ((mx - a[0]) * vx + (my - a[1]) * vy) / n));
            double d = Math.hypot(a[0] + vx * t - mx, a[1] + vy * t - my);
            if (d < min) {
                min = d;
                best = i;
            }
        }
        return best;
    }

    /** Где луч мыши ближе всего к прямой стрелки: расстояние вдоль неё. */
    double along(Handle q, double mx, double my) {
        double[] d = dir(mx, my), e = ed.eye, u = q.dir;
        double[] r = {e[0] - q.at[0], e[1] - q.at[1], e[2] - q.at[2]};
        double b = d[0] * u[0] + d[1] * u[1] + d[2] * u[2], dr = d[0] * r[0] + d[1] * r[1] + d[2] * r[2], ur = u[0] * r[0] + u[1] * r[1] + u[2] * r[2];
        double den = 1 - b * b;
        return den < 1e-4 ? 0 : (ur - b * dr) / den;
    }

    private void arrows() {
        handles.clear();
        Place p = ed.place;
        if (p != null) {
            int[] b = p.box();
            double[] c = {(b[0] + b[3] + 1) / 2.0, (b[1] + b[4] + 1) / 2.0, (b[2] + b[5] + 1) / 2.0};
            for (int i = 0; i < 3; i++) {
                int a = i;
                double[] d = new double[3];
                d[i] = 1;
                handles.add(new Handle(c, d, i == 0 ? 0xFF5A5A : i == 1 ? 0x7BE08A : 0x5C9BFF, n -> p.shift(a == 0 ? n : 0, a == 1 ? n : 0, a == 2 ? n : 0)));
            }
        } else if (ed.sel.solid != null && ed.tool.cat.equals(Selects.CAT)) {
            int[] b = ed.sel.solid;
            for (int i = 0; i < 6; i++) {
                int a = i % 3;
                boolean plus = i > 2;
                int f = i;
                double[] c = {(b[0] + b[3] + 1) / 2.0, (b[1] + b[4] + 1) / 2.0, (b[2] + b[5] + 1) / 2.0}, d = new double[3];
                c[a] = b[f] + (plus ? 1 : 0);
                d[a] = plus ? 1 : -1;
                handles.add(new Handle(c, d, a == 0 ? 0xFF5A5A : a == 1 ? 0x7BE08A : 0x5C9BFF, n -> {
                    int[] q = ed.sel.solid == null ? null : ed.sel.solid.clone();
                    if (q == null) return;
                    q[f] += plus ? n : -n;
                    if (q[a] <= q[a + 3] && Sel.volume(q) <= Sel.MAX) {
                        ed.sel = Sel.box(q);
                        ed.said = "Ящик " + (q[3] - q[0] + 1) + " × " + (q[4] - q[1] + 1) + " × " + (q[5] - q[2] + 1);
                        ed.saidTill = System.currentTimeMillis() + 3000;
                    }
                }));
            }
        }
    }

    // ---------- рисование ----------

    /** Всё, что редактор показывает в мире. full — открыто окно: стрелки и линии инструмента. */
    void draw(boolean full, Cells extra, List<double[]> more) {
        arrows();
        World world = ed.game.world();
        Cells g = full ? ed.tool.ghost() : null;
        if (extra != null) g = extra;
        Place p = ed.place;
        boolean plain = p != null && !ed.mask.active() && !p.onlyAir && !p.ground && !p.air;
        Cells pc = null;
        if (p != null) try {
            if (plain) {
                if (p.posed() != local) {
                    local = p.posed();
                    localCells = new Cells();
                    Cells q = localCells;
                    local.each(0, 0, 0, (x, y, z, b) -> {
                        if (!Info.air(b)) q.put(x, y, z, b);
                    });
                }
                pc = localCells;
            } else pc = p.cells(ed.world(), ed.mask, ed.sel, 1);
        } catch (Ops.TooBig e) {
            ed.say(e.getMessage(), true);
            ed.place = p = null;
        }
        if (p == null) {
            local = null;
            localCells = null;
        }

        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D), unit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glPushClientAttrib(GL11.GL_ALL_CLIENT_ATTRIB_BITS);
        GL11.glPushMatrix();
        try {
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            tool.show(g);
            place.show(pc);
            wait.show(ed.waiting());
            tool.build(world, 6);
            place.build(plain ? (x, y, z) -> 0 : world, 6);
            wait.build(world, 4);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_FOG);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glDepthMask(true);
            GL11.glEnable(GL11.GL_ALPHA_TEST);
            GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
            GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL);
            GL11.glPolygonOffset(-1, -2);
            GL11.glColor4f(1, 1, 1, 1);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            ed.game.call("atlas");
            wait.draw(0, cam);
            GL14.glBlendColor(1, 1, 1, 0.82f);
            GL11.glBlendFunc(GL11.GL_CONSTANT_ALPHA, GL11.GL_ONE_MINUS_CONSTANT_ALPHA);
            tool.draw(0, cam);
            double[] at = plain ? new double[] {cam[0] - p.x, cam[1] - p.y, cam[2] - p.z} : cam;
            place.draw(0, at);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glDepthMask(false);
            GL11.glColor4f(1, 0.25f, 0.2f, 0.35f);
            tool.draw(1, cam);
            place.draw(1, at);
            if (!ed.sel.isEmpty() && ed.is("showSel", true)) selection();

            List<double[]> l = new ArrayList<>();
            if (full) ed.tool.lines(l);
            if (more != null) l.addAll(more);
            ed.sym.lines(l);
            if (ed.is("showNotes", true)) ((Points.Notes) ed.find("notes")).draw(l);
            if (p != null) {
                int[] b = p.box();
                Tool.boxLines(l, b[0] - 0.02, b[1] - 0.02, b[2] - 0.02, b[3] + 1.02, b[4] + 1.02, b[5] + 1.02, 0x2EE6FF);
                if (p.from != null && (b = p.from.box()) != null) Tool.boxLines(l, b[0], b[1], b[2], b[3] + 1, b[4] + 1, b[5] + 1, 0xFF5A5A);
            }
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
            // сквозь стены — бледно, на виду — ярко
            GL11.glDepthFunc(GL11.GL_GREATER);
            lines(l, 0x40);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            lines(l, 0xE0);
            if (full && !handles.isEmpty()) {
                GL11.glDisable(GL11.GL_DEPTH_TEST);
                for (int i = 0; i < handles.size(); i++) arrow(handles.get(i), i == hot);
            }
        } finally {
            GL11.glPopMatrix();
            GL11.glPopClientAttrib();
            GL11.glPopAttrib();
            GL13.glActiveTexture(unit);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
        }
    }

    private void selection() {
        skin.show(ed.sel);
        int[] b = ed.sel.solid;
        GL11.glColor4f(0.18f, 0.9f, 1, 0.16f);
        if (b != null) {
            GL11.glBegin(GL11.GL_QUADS);
            double e = 0.006, x0 = b[0] - cam[0] - e, y0 = b[1] - cam[1] - e, z0 = b[2] - cam[2] - e, x1 = b[3] + 1 - cam[0] + e, y1 = b[4] + 1 - cam[1] + e, z1 = b[5] + 1 - cam[2] + e;
            quad(x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1);
            quad(x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1);
            quad(x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0);
            quad(x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1);
            quad(x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0);
            quad(x1, y0, z0, x1, y0, z1, x1, y1, z1, x1, y1, z0);
            GL11.glEnd();
        } else skin.draw(cam);
        if (b != null || skin.big) {
            List<double[]> l = new ArrayList<>();
            if (b == null) b = ed.sel.box();
            Tool.boxLines(l, b[0] - 0.01, b[1] - 0.01, b[2] - 0.01, b[3] + 1.01, b[4] + 1.01, b[5] + 1.01, 0x2EE6FF);
            GL11.glDepthFunc(GL11.GL_GREATER);
            lines(l, 0x50);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            lines(l, 0xF0);
        }
    }

    private static void quad(double... p) {
        for (int i = 0; i < 12; i += 3) GL11.glVertex3d(p[i], p[i + 1], p[i + 2]);
    }

    private void lines(List<double[]> l, int alpha) {
        GL11.glLineWidth(2);
        GL11.glBegin(GL11.GL_LINES);
        for (double[] q : l) {
            int c = (int) q[6];
            GL11.glColor4ub((byte) (c >> 16), (byte) (c >> 8), (byte) c, (byte) alpha);
            GL11.glVertex3d(q[0] - cam[0], q[1] - cam[1], q[2] - cam[2]);
            GL11.glVertex3d(q[3] - cam[0], q[4] - cam[1], q[5] - cam[2]);
        }
        GL11.glEnd();
    }

    private void arrow(Handle q, boolean hot) {
        double l = size(q.at), x = q.at[0] - cam[0], y = q.at[1] - cam[1], z = q.at[2] - cam[2];
        int c = hot ? 0xFFFFFF : q.rgb;
        GL11.glColor4ub((byte) (c >> 16), (byte) (c >> 8), (byte) c, (byte) 0xFF);
        GL11.glLineWidth(hot ? 5 : 3);
        GL11.glBegin(GL11.GL_LINES);
        GL11.glVertex3d(x, y, z);
        GL11.glVertex3d(x + q.dir[0] * l, y + q.dir[1] * l, z + q.dir[2] * l);
        GL11.glEnd();
        // наконечник: пирамида
        double s = l * 0.07, t = l * 0.22;
        double[] d = q.dir, u = Math.abs(d[1]) > 0.5 ? new double[] {1, 0, 0} : new double[] {0, 1, 0};
        double[] v = {d[1] * u[2] - d[2] * u[1], d[2] * u[0] - d[0] * u[2], d[0] * u[1] - d[1] * u[0]};
        double ex = x + d[0] * l, ey = y + d[1] * l, ez = z + d[2] * l;
        GL11.glBegin(GL11.GL_TRIANGLE_FAN);
        GL11.glVertex3d(ex + d[0] * t, ey + d[1] * t, ez + d[2] * t);
        for (int i = 0; i <= 8; i++) {
            double a = i * Math.PI / 4, p = Math.cos(a) * s, r = Math.sin(a) * s;
            GL11.glVertex3d(ex + u[0] * p + v[0] * r, ey + u[1] * p + v[1] * r, ez + u[2] * p + v[2] * r);
        }
        GL11.glEnd();
    }
}
