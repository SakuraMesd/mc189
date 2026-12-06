/*
 * Своё (MC189): проверка OcclusionCuller и VisibilityEncoding на искусственном графе секций, без игры и GL.
 * изменено для MC189 1.8.9 (тест модуля mc189-render).
 *
 * This file is part of the mc189-render module and is licensed under the GNU Lesser General Public License,
 * version 3 (see LICENSE-LGPL-3.0.txt in this directory).
 */
package mc189.render;

import java.util.ArrayList;
import java.util.List;

/** Запускается из Verify (через загрузчик игры): run() → список строк, первая "OK" или "FAIL ...". */
public final class CullerSelfTest {
    static final int R = 4; // куб [-R..R]^3

    static final class Cube implements OcclusionCuller.Graph {
        final RenderSection[] cells = new RenderSection[(2 * R + 1) * (2 * R + 1) * (2 * R + 1)];

        Cube(long vis) {
            for (int x = -R; x <= R; x++)
                for (int y = -R; y <= R; y++)
                    for (int z = -R; z <= R; z++) {
                        RenderSection s = new RenderSection();
                        s.x = x;
                        s.y = y;
                        s.z = z;
                        s.visibility = vis;
                        s.built = true;
                        cells[idx(x, y, z)] = s;
                    }
        }

        static int idx(int x, int y, int z) {
            int n = 2 * R + 1;
            return ((x + R) * n + (y + R)) * n + (z + R);
        }

        public RenderSection get(int x, int y, int z) {
            if (Math.abs(x) > R || Math.abs(y) > R || Math.abs(z) > R) return null;
            return cells[idx(x, y, z)];
        }

        public boolean canEnter(RenderSection s) {
            return true;
        }
    }

    static final OcclusionCuller.Frustum ALL = new OcclusionCuller.Frustum() {
        public boolean isBoxVisible(double a, double b, double c, double d, double e, double f) {
            return true;
        }
    };

    static List<RenderSection> run(Cube g, OcclusionCuller.Frustum f, double cx, double cy, double cz, boolean occ, int frame) {
        final List<RenderSection> out = new ArrayList<RenderSection>();
        OcclusionCuller c = new OcclusionCuller();
        c.findVisible(new OcclusionCuller.Visitor() {
            public void visit(RenderSection s, boolean visible) {
                if (visible) out.add(s);
            }
        }, g, f, cx, cy, cz, -R, R + 1, R, occ, frame);
        return out;
    }

    public static List<String> run() {
        List<String> log = new ArrayList<String>();
        int fails = 0;
        // 0. перестановка кольца по плоскостям (ревью R1) = полной: после шагов камеры каждая клетка там же
        {
            Backend nb = (Backend) java.lang.reflect.Proxy.newProxyInstance(Backend.class.getClassLoader(), new Class<?>[] {Backend.class},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
                            return null;
                        }
                    });
            RenderSectionManager rm = new RenderSectionManager(nb, 4, 3, 0);
            int[][] steps = {{0, 0, 0}, {16, 0, 0}, {32, 16, 0}, {32, 16, -16}, {-48, -16, 80}, {200, 40, -200}, {201, 41, -199}};
            boolean okRing = true;
            for (int[] st : steps) {
                rm.updateCamera(st[0] + 8, st[1] + 8 + 400, st[2] + 8);
                int bx = rm.camSX - rm.rd, bz = rm.camSZ - rm.rd, by = rm.ry >= RenderSectionManager.WORLD_SECTIONS ? 0 : rm.camSY - rm.vr;
                for (int i = 0; i < rm.ring.length; i++) {
                    int ix = i % rm.rx, iy = (i / rm.rx) % rm.ry, iz = i / (rm.rx * rm.ry);
                    RenderSection q = rm.ring[i];
                    if (q.x != bx + Math.floorMod(ix - bx, rm.rx) || q.y != by + Math.floorMod(iy - by, rm.ry) || q.z != bz + Math.floorMod(iz - bz, rm.rz)) okRing = false;
                }
            }
            log.add("перестановка кольца по плоскостям при шагах камеры = полной: " + (okRing ? "да" : "НЕТ — ОШИБКА"));
            if (!okRing) fails++;
        }
        int total = (2 * R + 1) * (2 * R + 1) * (2 * R + 1);
        // камера в центре секции (0,0,0)
        double cx = 8, cy = 8, cz = 8;

        // 1. открытый куб: видно всё, каждая секция ровно один раз
        Cube open = new Cube(VisibilityEncoding.EVERYTHING);
        List<RenderSection> v = run(open, ALL, cx, cy, cz, true, 1);
        java.util.Set<RenderSection> uniq = new java.util.HashSet<RenderSection>(v);
        boolean ok1 = v.size() == total && uniq.size() == total;
        log.add("открытый куб " + total + " секций: видно " + v.size() + " (разных " + uniq.size() + ")" + (ok1 ? "" : " ОШИБКА"));
        if (!ok1) fails++;

        // 2. стена x=2 из непрозрачных секций (связность NULL): за ней (x>2) не видно ничего, сама стена видна
        Cube wall = new Cube(VisibilityEncoding.EVERYTHING);
        for (int y = -R; y <= R; y++) for (int z = -R; z <= R; z++) wall.get(2, y, z).visibility = VisibilityEncoding.NULL;
        v = run(wall, ALL, cx, cy, cz, true, 2);
        int behind = 0, wallSeen = 0;
        for (RenderSection s : v) {
            if (s.x > 2) behind++;
            if (s.x == 2) wallSeen++;
        }
        int expect = (2 + R + 1) * (2 * R + 1) * (2 * R + 1);
        boolean ok2 = behind == 0 && wallSeen == (2 * R + 1) * (2 * R + 1) && v.size() == expect;
        log.add("стена x=2: видно " + v.size() + "/" + expect + ", стены " + wallSeen + ", за стеной " + behind + (ok2 ? "" : " ОШИБКА"));
        if (!ok2) fails++;
        // без отсечения невидимого — видно всё
        v = run(wall, ALL, cx, cy, cz, false, 3);
        boolean ok2b = v.size() == total;
        log.add("стена, отсечение выключено: видно " + v.size() + "/" + total + (ok2b ? "" : " ОШИБКА"));
        if (!ok2b) fails++;

        // 3. без возврата к камере: входящие стороны каждой секции — только «от камеры»
        Cube open2 = new Cube(VisibilityEncoding.EVERYTHING);
        v = run(open2, ALL, cx, cy, cz, true, 4);
        int back = 0;
        for (RenderSection s : v) {
            int in = s.incoming;
            if (s.x > 0 && (in & (1 << GraphDirection.EAST)) != 0) back++;
            if (s.x < 0 && (in & (1 << GraphDirection.WEST)) != 0) back++;
            if (s.y > 0 && (in & (1 << GraphDirection.UP)) != 0) back++;
            if (s.y < 0 && (in & (1 << GraphDirection.DOWN)) != 0) back++;
            if (s.z > 0 && (in & (1 << GraphDirection.SOUTH)) != 0) back++;
            if (s.z < 0 && (in & (1 << GraphDirection.NORTH)) != 0) back++;
        }
        log.add("путь назад к камере: " + back + (back == 0 ? "" : " ОШИБКА"));
        if (back != 0) fails++;

        // 4. U-образный ход: секции-трубы по оси X (сквозь только W<->E) — с другой оси не войти
        long tubeX = (1L << VisibilityEncoding.bit(GraphDirection.WEST, GraphDirection.EAST))
                | (1L << VisibilityEncoding.bit(GraphDirection.EAST, GraphDirection.WEST));
        Cube tubes = new Cube(tubeX);
        v = run(tubes, ALL, cx, cy, cz, true, 5);
        int offAxis = 0;
        for (RenderSection s : v) if (s.y != 0 || s.z != 0) offAxis++;
        // от камеры (она собрана, связность — только W/E) — только по оси X в обе стороны: 2R+1 секций
        boolean ok4 = offAxis == 0 && v.size() == 2 * R + 1;
        log.add("трубы по X: видно " + v.size() + "/" + (2 * R + 1) + " (вне оси " + offAxis + ")" + (ok4 ? "" : " ОШИБКА"));
        if (!ok4) fails++;

        // 5. пирамида: только z >= 0 (поле зрения на юг) — секции с z < 0 целиком позади не видны
        OcclusionCuller.Frustum south = new OcclusionCuller.Frustum() {
            public boolean isBoxVisible(double x1, double y1, double z1, double x2, double y2, double z2) {
                return z2 >= 10; // секция z=-1 с запасом 9.125 доходит до z=1.125 — не видна; z=0 — видна
            }
        };
        Cube open3 = new Cube(VisibilityEncoding.EVERYTHING);
        v = run(open3, south, cx, cy, cz, true, 6);
        int behindCam = 0;
        for (RenderSection s : v) if (s.z < 0) behindCam++;
        int expect5 = (R + 1) * (2 * R + 1) * (2 * R + 1);
        boolean ok5 = behindCam == 0 && v.size() == expect5;
        log.add("пирамида на юг: видно " + v.size() + "/" + expect5 + ", позади " + behindCam + (ok5 ? "" : " ОШИБКА"));
        if (!ok5) fails++;

        // 6. несобранные секции (NULL, built=false) видны, но обход через них не идёт; камера в несобранной — во все стороны
        Cube unbuilt = new Cube(VisibilityEncoding.NULL);
        for (RenderSection s : unbuilt.cells) s.built = false;
        v = run(unbuilt, ALL, cx, cy, cz, true, 7);
        boolean ok6 = v.size() == 7;
        log.add("несобранные: видно " + v.size() + " (камера + 6 соседей)" + (ok6 ? "" : " ОШИБКА"));
        if (!ok6) fails++;

        // 7. камера над миром: старт с верхнего слоя, видно всё до низа
        v = run(open, ALL, cx, 16 * 50, cz, true, 8);
        boolean ok7 = v.size() == total;
        log.add("камера над миром (слой 4 сверху): видно " + v.size() + "/" + total + (ok7 ? "" : " ОШИБКА"));
        if (!ok7) fails++;

        // 8. кодирование связности: из (from,to) и обратно
        long enc = VisibilityEncoding.encode(new VisibilityEncoding.DataHolder() {
            public boolean canFaceSeeFace(int from, int to) {
                return from == GraphDirection.UP && to == GraphDirection.NORTH;
            }
        });
        int outFromUp = VisibilityEncoding.getConnections(enc, GraphDirectionSet.of(GraphDirection.UP));
        int outFromDown = VisibilityEncoding.getConnections(enc, GraphDirectionSet.of(GraphDirection.DOWN));
        boolean ok8 = outFromUp == GraphDirectionSet.of(GraphDirection.NORTH) && outFromDown == 0
                && VisibilityEncoding.getConnections(VisibilityEncoding.EVERYTHING, 1) == GraphDirectionSet.ALL;
        log.add("кодирование связности: из UP → " + outFromUp + ", из DOWN → " + outFromDown + (ok8 ? "" : " ОШИБКА"));
        if (!ok8) fails++;

        // 9. быстрый обход по кольцу менеджера = обычному (тот же список видимых в том же порядке, то же число посещённых)
        fails += ringEqualsGeneric(log);

        log.add(0, fails == 0 ? "OK" : "FAIL " + fails);
        return log;
    }

    /** Пирамида по плоскостям (как ClippingHelper игры: видна, если по каждой плоскости хоть один угол > 0). */
    static final class PlaneFrustum implements OcclusionCuller.Frustum {
        final float[][] p = new float[6][4];
        final double ox, oy, oz;
        final boolean exposePlanes;

        PlaneFrustum(double ox, double oy, double oz, double yaw, double pitch, double half, boolean exposePlanes) {
            this.ox = ox;
            this.oy = oy;
            this.oz = oz;
            this.exposePlanes = exposePlanes;
            double[] d = {Math.cos(pitch) * Math.sin(yaw), Math.sin(pitch), Math.cos(pitch) * Math.cos(yaw)};
            double[] r = {Math.cos(yaw), 0, -Math.sin(yaw)};
            double[] u = {d[1] * r[2] - d[2] * r[1], d[2] * r[0] - d[0] * r[2], d[0] * r[1] - d[1] * r[0]};
            double[][] side = {r, {-r[0], -r[1], -r[2]}, u, {-u[0], -u[1], -u[2]}};
            for (int i = 0; i < 4; i++) {
                for (int k = 0; k < 3; k++) p[i][k] = (float) (d[k] * Math.sin(half) + side[i][k] * Math.cos(half));
                p[i][3] = 0;
            }
            for (int k = 0; k < 3; k++) {
                p[4][k] = (float) d[k];
                p[5][k] = (float) -d[k];
            }
            p[4][3] = 0.05f;
            p[5][3] = 700f;
        }

        static double dot(float[] q, double x, double y, double z) {
            return (double) q[0] * x + (double) q[1] * y + (double) q[2] * z + (double) q[3];
        }

        public boolean isBoxVisible(double x1, double y1, double z1, double x2, double y2, double z2) {
            x1 -= ox; y1 -= oy; z1 -= oz; x2 -= ox; y2 -= oy; z2 -= oz;
            for (float[] q : p) {
                if (dot(q, x1, y1, z1) <= 0 && dot(q, x2, y1, z1) <= 0 && dot(q, x1, y2, z1) <= 0 && dot(q, x2, y2, z1) <= 0
                        && dot(q, x1, y1, z2) <= 0 && dot(q, x2, y1, z2) <= 0 && dot(q, x1, y2, z2) <= 0 && dot(q, x2, y2, z2) <= 0) {
                    return false;
                }
            }
            return true;
        }

        public boolean planes(double[] out) {
            if (!exposePlanes) return false;
            for (int i = 0; i < 6; i++) for (int k = 0; k < 4; k++) out[i * 4 + k] = p[i][k];
            out[24] = ox;
            out[25] = oy;
            out[26] = oz;
            return true;
        }
    }

    static int ringEqualsGeneric(List<String> log) {
        Backend nb = (Backend) java.lang.reflect.Proxy.newProxyInstance(Backend.class.getClassLoader(), new Class<?>[] {Backend.class},
                new java.lang.reflect.InvocationHandler() {
                    public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
                        return null;
                    }
                });
        java.util.Random rnd = new java.util.Random(189);
        final RenderSectionManager m = new RenderSectionManager(nb, 7, 5, 0);
        m.filter = new RenderSectionManager.EnterFilter() {
            public boolean allowed(int x, int y, int z, int cam) {
                return ((x * 31 + z * 17) & 7) != 0 || Math.abs(y - cam) <= 1;
            }
        };
        int runs = 0, bad = 0;
        long totalVisible = 0;
        double[][] cams = {{100.3, 16 * 60 + 5.2, -40.7}, {-3.5, 16 * 2 + 15.9, 7.1}, {0.01, 16 * 127 + 3, 0.01},
                {50, 16 * 140 + 2, 50}, {-200.7, -40, 33.3}, {8, 64, 8}};
        for (int ci = 0; ci < cams.length; ci++) {
            double cx = cams[ci][0], cy = cams[ci][1], cz = cams[ci][2];
            m.updateCamera(cx, cy, cz);
            for (RenderSection s : m.ring) {
                int k = rnd.nextInt(10);
                s.built = k != 0;
                s.visibility = k == 0 || k == 1 ? VisibilityEncoding.NULL
                        : k < 6 ? VisibilityEncoding.EVERYTHING : rnd.nextLong() & VisibilityEncoding.EVERYTHING;
            }
            for (int t = 0; t < 12; t++) {
                boolean occ = t % 3 != 2;
                boolean planes = t % 4 != 3;
                OcclusionCuller.Frustum f = t == 0 ? ALL
                        : new PlaneFrustum(cx, cy, cz, rnd.nextDouble() * 6.3, (rnd.nextDouble() - 0.5) * 3.1, 0.3 + rnd.nextDouble() * 0.9, planes);
                final List<RenderSection> a = new ArrayList<RenderSection>(), b = new ArrayList<RenderSection>();
                OcclusionCuller c = new OcclusionCuller();
                c.ensureCapacity(m.ring.length);
                int frame = 1000 + ci * 100 + t * 2;
                c.findVisible(new OcclusionCuller.Visitor() {
                    public void visit(RenderSection s, boolean visible) {
                        if (visible) a.add(s);
                    }
                }, m.graph, f, cx, cy, cz, 0, RenderSectionManager.WORLD_SECTIONS, m.rd, occ, frame);
                int va = c.visitedCount, sa = c.visibleCount;
                c.findVisibleRing(new OcclusionCuller.Visitor() {
                    public void visit(RenderSection s, boolean visible) {
                        if (visible) b.add(s);
                    }
                }, m, f, cx, cy, cz, m.rd, occ, frame + 1);
                runs++;
                totalVisible += a.size();
                if (!a.equals(b) || va != c.visitedCount || sa != c.visibleCount) {
                    bad++;
                    if (bad <= 3) log.add("  кольцо ≠ обычный: камера " + ci + " случай " + t + ": видно " + a.size() + "/" + b.size()
                            + ", посещено " + va + "/" + c.visitedCount);
                }
            }
        }
        log.add("быстрый обход по кольцу = обычному: " + (runs - bad) + "/" + runs + " случаев (видимых всего " + totalVisible + ")"
                + (bad == 0 ? "" : " ОШИБКА"));
        return bad == 0 ? 0 : 1;
    }

    private CullerSelfTest() {}
}
