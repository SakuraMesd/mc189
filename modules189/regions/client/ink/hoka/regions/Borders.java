package ink.hoka.regions;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import mc189.loader.Kit;
import mc189.loader.Tall;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;

/** Границы регионов в мире: прозрачные стены с сеткой. Видно только то, что рядом; у региона во всю высоту — кусок вокруг игрока. */
final class Borders {
    /** дальше этого не рисуем, блоков */
    private static final double FAR = 96;
    private static final int STEP = 8;

    private static final class One {
        String id, title;
        double y0, y1;
        /** углы по земле: x, z */
        double[][] at;
        int[] min = new int[3], max = new int[3];
        List<int[]> poly = new ArrayList<>();
        boolean mine;

        boolean has(int x, int y, int z) {
            if (x < min[0] || x > max[0] || y < min[1] || y > max[1] || z < min[2] || z > max[2]) return false;
            return poly.isEmpty() || inside(poly, x, z);
        }
    }

    private final Kit kit;
    private final List<One> all = new ArrayList<>();
    private double[][] points = {};
    boolean on;
    /** регион, выбранный в меню, — другим цветом */
    String picked = "";

    Borders(Kit k) {
        kit = k;
    }

    void got(JsonObject o) {
        on = o.get("on").getAsBoolean();
        all.clear();
        for (JsonElement e : o.getAsJsonArray("list")) {
            JsonArray a = e.getAsJsonArray();
            One r = new One();
            r.id = a.get(0).getAsString();
            r.title = a.get(1).getAsString();
            for (int i = 0; i < 3; i++) {
                r.min[i] = a.get(2).getAsJsonArray().get(i).getAsInt();
                r.max[i] = a.get(3).getAsJsonArray().get(i).getAsInt();
            }
            r.y0 = r.min[1];
            r.y1 = r.max[1] + 1;
            for (JsonElement p : a.get(4).getAsJsonArray()) r.poly.add(new int[] {p.getAsJsonArray().get(0).getAsInt(), p.getAsJsonArray().get(1).getAsInt()});
            if (r.poly.isEmpty()) r.at = new double[][] {{r.min[0], r.min[2]}, {r.max[0] + 1, r.min[2]}, {r.max[0] + 1, r.max[2] + 1}, {r.min[0], r.max[2] + 1}};
            else {
                // вершина многоугольника — блок: линия идёт через середины блоков
                r.at = new double[r.poly.size()][];
                for (int i = 0; i < r.at.length; i++) r.at[i] = new double[] {r.poly.get(i)[0] + 0.5, r.poly.get(i)[1] + 0.5};
            }
            r.mine = a.get(5).getAsInt() != 0;
            all.add(r);
        }
        JsonArray p = o.getAsJsonArray("points");
        points = new double[p.size()][];
        for (int i = 0; i < points.length; i++) {
            JsonArray q = p.get(i).getAsJsonArray();
            points[i] = new double[] {q.get(0).getAsInt() + 0.5, q.get(1).getAsInt() + 0.1, q.get(2).getAsInt() + 0.5};
        }
    }

    /** Как на сервере (data.rs in_poly). */
    static boolean inside(List<int[]> p, int x, int z) {
        boolean in = false;
        for (int i = 0, n = p.size(); i < n; i++) {
            long ax = p.get(i)[0], az = p.get(i)[1], bx = p.get((i + 1) % n)[0], bz = p.get((i + 1) % n)[1];
            long c = (bx - ax) * (z - az) - (bz - az) * (x - ax);
            if (c == 0 && x >= Math.min(ax, bx) && x <= Math.max(ax, bx) && z >= Math.min(az, bz) && z <= Math.max(az, bz)) return true;
            if (az > z != bz > z) {
                long d = bz - az, l = (x - ax) * d, r = (bx - ax) * (z - az);
                if (d > 0 ? l < r : l > r) in = !in;
            }
        }
        return in;
    }

    // ---------- строка над игрой: где я ----------

    void hud(int w, int h, float pt) throws Exception {
        if (!on) return;
        double[] c = kit.camera(pt);
        int x = (int) Math.floor(c[0]), y = (int) Math.floor(c[1] + Tall.worldY(0)), z = (int) Math.floor(c[2]);
        StringBuilder b = new StringBuilder();
        for (One r : all) if (r.has(x, y, z)) b.append(b.length() == 0 ? "" : "§7, ").append(r.mine ? "§a" : "§6").append(r.title);
        String t = b.length() == 0 ? "§7Регионов здесь нет" : "§7Регион: " + b;
        int sc = kit.scale(h);
        kit.begin(sc);
        double tw = kit.width(t), tx = w / (double) sc / 2 - tw / 2;
        kit.rect(tx - 5, 3, tw + 10, 13, 0xA0060B22);
        kit.text(t, tx, 6, 0xFFFFFF);
        kit.end();
    }

    // ---------- стены ----------

    void world(float pt) throws Exception {
        if (!on && points.length == 0) return;
        double[] c = kit.camera(pt);
        draw(c, c[1] + Tall.worldY(0));
    }

    /** c — камера, cy — её высота в мире: клиент рисует высокий мир со сдвигом. */
    void draw(double[] c, double cy) {
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_LINE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glPushMatrix();
        try {
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_FOG);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glDepthMask(false);
            for (One r : all) {
                boolean sel = r.id.equals(picked);
                if (c[0] < r.min[0] - FAR || c[0] > r.max[0] + FAR || c[2] < r.min[2] - FAR || c[2] > r.max[2] + FAR) continue;
                double y0 = Math.max(r.y0, Math.floor((cy - 80) / STEP) * STEP), y1 = Math.min(r.y1, Math.floor((cy + 80) / STEP) * STEP);
                if (y0 >= y1) continue;
                float[] q = sel ? new float[] {0.2f, 0.9f, 1} : r.mine ? new float[] {0.35f, 0.95f, 0.5f} : new float[] {1, 0.6f, 0.2f};
                for (int i = 0; i < r.at.length; i++) wall(r, r.at[i], r.at[(i + 1) % r.at.length], y0, y1, c, cy, q, sel);
            }
            way(c, cy);
        } finally {
            GL11.glPopMatrix();
            GL11.glPopAttrib();
        }
    }

    private void wall(One r, double[] a, double[] b, double y0, double y1, double[] c, double cy, float[] q, boolean sel) {
        double dx = b[0] - a[0], dz = b[1] - a[1], len = Math.sqrt(dx * dx + dz * dz);
        if (len < 1e-6) return;
        // кусок стены рядом с игроком
        double t = ((c[0] - a[0]) * dx + (c[2] - a[1]) * dz) / len, nx = a[0] + dx / len * t - c[0], nz = a[1] + dz / len * t - c[2], d2 = nx * nx + nz * nz;
        if (d2 > FAR * FAR) return;
        double half = Math.sqrt(FAR * FAR - d2), from = Math.max(0, t - half), to = Math.min(len, t + half);
        if (from >= to) return;
        double ux = dx / len, uz = dz / len;
        GL11.glColor4f(q[0], q[1], q[2], sel ? 0.16f : 0.09f);
        GL11.glBegin(GL11.GL_QUADS);
        at(a, ux, uz, from, y0, c, cy);
        at(a, ux, uz, to, y0, c, cy);
        at(a, ux, uz, to, y1, c, cy);
        at(a, ux, uz, from, y1, c, cy);
        GL11.glEnd();
        // сетка тонкая, настоящие края — толстые
        GL11.glLineWidth(1);
        GL11.glColor4f(q[0], q[1], q[2], 0.35f);
        GL11.glBegin(GL11.GL_LINES);
        for (double s = Math.ceil(from / STEP) * STEP; s <= to; s += STEP) line(a, ux, uz, s, y0, s, y1, c, cy);
        for (double y = Math.ceil(y0 / STEP) * STEP; y <= y1; y += STEP) line(a, ux, uz, from, y, to, y, c, cy);
        GL11.glEnd();
        GL11.glLineWidth(sel ? 3.5f : 2.5f);
        GL11.glColor4f(q[0], q[1], q[2], 0.95f);
        GL11.glBegin(GL11.GL_LINES);
        if (from == 0) line(a, ux, uz, 0, y0, 0, y1, c, cy);
        if (to == len) line(a, ux, uz, len, y0, len, y1, c, cy);
        if (y0 == r.y0) line(a, ux, uz, from, y0, to, y0, c, cy);
        if (y1 == r.y1) line(a, ux, uz, from, y1, to, y1, c, cy);
        GL11.glEnd();
    }

    private static void at(double[] a, double ux, double uz, double s, double y, double[] c, double cy) {
        GL11.glVertex3d(a[0] + ux * s - c[0], y - cy, a[1] + uz * s - c[2]);
    }

    private static void line(double[] a, double ux, double uz, double s0, double y0, double s1, double y1, double[] c, double cy) {
        at(a, ux, uz, s0, y0, c, cy);
        at(a, ux, uz, s1, y1, c, cy);
    }

    /** Точки будущего многоугольника (/rg point). */
    private void way(double[] c, double cy) {
        if (points.length == 0) return;
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glLineWidth(3);
        GL11.glColor4f(1, 0.85f, 0.25f, 1);
        GL11.glBegin(GL11.GL_LINE_LOOP);
        for (double[] p : points) GL11.glVertex3d(p[0] - c[0], p[1] - cy, p[2] - c[2]);
        GL11.glEnd();
        GL11.glBegin(GL11.GL_LINES);
        for (double[] p : points) {
            GL11.glVertex3d(p[0] - c[0], p[1] - cy, p[2] - c[2]);
            GL11.glVertex3d(p[0] - c[0], p[1] + 2 - cy, p[2] - c[2]);
        }
        GL11.glEnd();
    }
}
