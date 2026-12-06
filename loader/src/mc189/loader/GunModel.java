package mc189.loader;

import mc189.loader.gun.Geo;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.nio.DoubleBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Модель bedrock geo (из mc189.loader.gun.Geo) — отрисовка как у TACZ (BedrockModel/BedrockPart): пространство «Java-модели»
 * (Y вниз, точка поворота корня — (x, 24 − y, z), у ребёнка — относительно родителя), повороты Z·Y·X, единица — пиксель
 * (1/16 блока). Грани — как BedrockCubePerFace: west → +X, east → −X, up → −Y, down → +Y, north → −Z, south → +Z,
 * UV {u0,v0,u1,v1} из файла (u1 = u0 + uv_size, знак сохраняется). Сетка кости — display list (собирается на потоке GL).
 * Анимация: pose[кость] = {rx,ry,rz, px,py,pz, sx,sy,sz} из Anim.sample — повороты добавляются к повороту кости,
 * сдвиг в Java-пространстве (px, −py, pz), как Blockbench/TACZ.
 */
public final class GunModel {
    public static final class Node {
        public final String name;
        public final Node parent;
        public final List<Node> kids = new ArrayList<Node>();
        /** точка поворота в Java-пространстве (пиксели) и поворот (градусы) */
        public final float x, y, z, rx, ry, rz;
        public final Geo.Bone bone;
        int list = -1;

        Node(Geo.Bone b, Node parent) {
            this.bone = b;
            this.name = b.name;
            this.parent = parent;
            if (parent == null) {
                x = b.pivot[0];
                y = 24 - b.pivot[1];
                z = b.pivot[2];
            } else {
                x = b.pivot[0] - parent.bone.pivot[0];
                y = parent.bone.pivot[1] - b.pivot[1];
                z = b.pivot[2] - parent.bone.pivot[2];
            }
            rx = b.rotation[0];
            ry = b.rotation[1];
            rz = b.rotation[2];
        }
    }

    /** Вставка при отрисовке кости (после её сдвига/поворота): true — свои кубы кости не рисовать. */
    public interface Hook {
        boolean at(Node n);
    }

    public final Geo geo;
    public final List<Node> roots = new ArrayList<Node>();
    public final Map<String, Node> byName = new HashMap<String, Node>();
    /** скрытые кости (с детьми): обвесы, которых нет, и т.п. — меняет Mc189Gun */
    public final Set<String> hidden = new HashSet<String>();
    public int quads;

    public GunModel(Geo geo) {
        this.geo = geo;
        Map<Geo.Bone, Node> made = new HashMap<Geo.Bone, Node>();
        for (Geo.Bone b : geo.bones) node(b, made);
        for (Geo.Bone b : geo.bones) for (Geo.Cube c : b.cubes) for (float[] f : c.faceUv) if (f != null) quads++;
    }

    private Node node(Geo.Bone b, Map<Geo.Bone, Node> made) {
        Node n = made.get(b);
        if (n != null) return n;
        Node p = b.parent == null ? null : node(b.parent, made);
        n = new Node(b, p);
        made.put(b, n);
        if (!byName.containsKey(n.name)) byName.put(n.name, n);
        if (p == null) roots.add(n);
        else p.kids.add(n);
        return n;
    }

    // ---------- отрисовка ----------

    /** забыть display list-ы (проверка: другой GL-контекст) */
    public void resetLists() {
        for (Node n : byName.values()) n.list = -1;
    }

    /** Все корни (без сдвига на 1.5 — его ставит вызывающий). */
    public void render(Map<String, float[]> pose, Hook hook) {
        for (Node n : roots) render(n, pose, hook);
    }

    public void render(Node n, Map<String, float[]> pose, Hook hook) {
        if (hidden.contains(n.name)) return;
        float[] a = pose == null ? null : pose.get(n.name);
        if (a != null && a[6] == 0 && a[7] == 0 && a[8] == 0) return; // масштаб 0 — кость спрятана анимацией
        GL11.glPushMatrix();
        transform(n, a);
        boolean skip = hook != null && hook.at(n);
        if (!skip && !n.bone.cubes.isEmpty()) {
            if (n.list < 0) build(n);
            GL11.glCallList(n.list);
        }
        for (Node k : n.kids) render(k, pose, hook);
        GL11.glPopMatrix();
    }

    /** Сдвиг/поворот/масштаб кости в текущую матрицу GL (как BedrockPart.translateAndRotateAndScale). */
    static void transform(Node n, float[] a) {
        if (a != null) GL11.glTranslatef(a[3] / 16f, -a[4] / 16f, a[5] / 16f);
        GL11.glTranslatef(n.x / 16f, n.y / 16f, n.z / 16f);
        float rx = n.rx, ry = n.ry, rz = n.rz;
        if (a != null) {
            rx += a[0];
            ry += a[1];
            rz += a[2];
        }
        if (rz != 0) GL11.glRotatef(rz, 0, 0, 1);
        if (ry != 0) GL11.glRotatef(ry, 0, 1, 0);
        if (rx != 0) GL11.glRotatef(rx, 1, 0, 0);
        if (a != null && (a[6] != 1 || a[7] != 1 || a[8] != 1)) GL11.glScalef(a[6], a[7], a[8]);
    }

    /** Сетка кости в display list (координаты — блоки). */
    void build(Node n) {
        n.list = GL11.glGenLists(1);
        GL11.glNewList(n.list, GL11.GL_COMPILE);
        GL11.glBegin(GL11.GL_QUADS);
        float[] bp = n.bone.pivot;
        for (Geo.Cube c : n.bone.cubes) {
            boolean rot = c.rotation[0] != 0 || c.rotation[1] != 0 || c.rotation[2] != 0;
            if (rot) {
                GL11.glEnd();
                GL11.glPushMatrix();
                GL11.glTranslatef((c.pivot[0] - bp[0]) / 16f, (bp[1] - c.pivot[1]) / 16f, (c.pivot[2] - bp[2]) / 16f);
                if (c.rotation[2] != 0) GL11.glRotatef(c.rotation[2], 0, 0, 1);
                if (c.rotation[1] != 0) GL11.glRotatef(c.rotation[1], 0, 1, 0);
                if (c.rotation[0] != 0) GL11.glRotatef(c.rotation[0], 1, 0, 0);
                GL11.glBegin(GL11.GL_QUADS);
                cube(c, c.pivot);
                GL11.glEnd();
                GL11.glPopMatrix();
                GL11.glBegin(GL11.GL_QUADS);
            } else cube(c, bp);
        }
        GL11.glEnd();
        GL11.glEndList();
    }

    /** Куб относительно точки p (bedrock): углы в Java-пространстве, грани как BedrockCubePerFace. */
    void cube(Geo.Cube c, float[] p) {
        float g = c.inflate;
        float x0 = c.origin[0] - p[0] - g, y0 = p[1] - c.origin[1] - c.size[1] - g, z0 = c.origin[2] - p[2] - g;
        float x1 = x0 + c.size[0] + 2 * g, y1 = y0 + c.size[1] + 2 * g, z1 = z0 + c.size[2] + 2 * g;
        x0 /= 16f; y0 /= 16f; z0 /= 16f; x1 /= 16f; y1 /= 16f; z1 /= 16f;
        float[] v1 = {x0, y0, z0}, v2 = {x1, y0, z0}, v3 = {x1, y1, z0}, v4 = {x0, y1, z0};
        float[] v5 = {x0, y0, z1}, v6 = {x1, y0, z1}, v7 = {x1, y1, z1}, v8 = {x0, y1, z1};
        float tw = geo.texW, th = geo.texH;
        // порядок Geo.FACES: north, east, south, west, up, down
        quad(c.faceUv[3], v6, v2, v3, v7, 1, 0, 0, tw, th);  // west → +X
        quad(c.faceUv[1], v1, v5, v8, v4, -1, 0, 0, tw, th); // east → −X
        quad(c.faceUv[4], v6, v5, v1, v2, 0, -1, 0, tw, th); // up → −Y (Java-модель: Y вниз)
        quad(c.faceUv[5], v3, v4, v8, v7, 0, 1, 0, tw, th);  // down → +Y
        quad(c.faceUv[0], v2, v1, v4, v3, 0, 0, -1, tw, th); // north → −Z
        quad(c.faceUv[2], v5, v6, v7, v8, 0, 0, 1, tw, th);  // south → +Z
    }

    static void quad(float[] uv, float[] a, float[] b, float[] c, float[] d, float nx, float ny, float nz, float tw, float th) {
        if (uv == null) return;
        float u1 = uv[0] / tw, v1 = uv[1] / th, u2 = uv[2] / tw, v2 = uv[3] / th;
        GL11.glNormal3f(nx, ny, nz);
        GL11.glTexCoord2f(u2, v1);
        GL11.glVertex3f(a[0], a[1], a[2]);
        GL11.glTexCoord2f(u1, v1);
        GL11.glVertex3f(b[0], b[1], b[2]);
        GL11.glTexCoord2f(u1, v2);
        GL11.glVertex3f(c[0], c[1], c[2]);
        GL11.glTexCoord2f(u2, v2);
        GL11.glVertex3f(d[0], d[1], d[2]);
    }

    // ---------- матрицы (4×4 по столбцам, как OpenGL) ----------

    public static double[] ident() {
        return new double[] {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
    }

    public static double[] mul(double[] a, double[] b) {
        double[] r = new double[16];
        for (int c = 0; c < 4; c++)
            for (int row = 0; row < 4; row++) {
                double s = 0;
                for (int k = 0; k < 4; k++) s += a[k * 4 + row] * b[c * 4 + k];
                r[c * 4 + row] = s;
            }
        return r;
    }

    public static double[] trans(double x, double y, double z) {
        double[] m = ident();
        m[12] = x;
        m[13] = y;
        m[14] = z;
        return m;
    }

    /** поворот на deg° вокруг оси 0=X, 1=Y, 2=Z */
    public static double[] rot(int axis, double deg) {
        double r = Math.toRadians(deg), s = Math.sin(r), c = Math.cos(r);
        double[] m = ident();
        if (axis == 0) { m[5] = c; m[6] = s; m[9] = -s; m[10] = c; }
        else if (axis == 1) { m[0] = c; m[2] = -s; m[8] = s; m[10] = c; }
        else { m[0] = c; m[1] = s; m[4] = -s; m[5] = c; }
        return m;
    }

    public static double[] apply(double[] m, double x, double y, double z) {
        return new double[] {m[0] * x + m[4] * y + m[8] * z + m[12], m[1] * x + m[5] * y + m[9] * z + m[13], m[2] * x + m[6] * y + m[10] * z + m[14]};
    }

    /** путь от корня до кости */
    public List<Node> path(String name) {
        Node n = byName.get(name);
        List<Node> p = new ArrayList<Node>();
        for (; n != null; n = n.parent) p.add(0, n);
        return p;
    }

    /**
     * Обратная матрица кости-локатора вида (TACZ getPositioningNodeInverse): камеру ставит в точку кости. Вызывающий:
     * T(0,1.5,0) · M · T(0,−1.5,0). Повороты/сдвиги — без анимации (кости видов не анимируются).
     */
    public double[] viewInverse(String name) {
        List<Node> p = path(name);
        double[] m = ident();
        for (int i = p.size() - 1; i >= 0; i--) {
            Node t = p.get(i);
            m = mul(m, rot(0, -t.rx));
            m = mul(m, rot(1, -t.ry));
            m = mul(m, rot(2, -t.rz));
            if (t.parent != null) m = mul(m, trans(-t.x / 16.0, -t.y / 16.0, -t.z / 16.0));
            else m = mul(m, trans(-t.x / 16.0, 1.5 - t.y / 16.0, -t.z / 16.0));
        }
        return m;
    }

    /** Прямая матрица кости (с анимацией), от начала модели (корни на своих точках): точка кости = apply(m, 0,0,0). */
    public double[] forward(String name, Map<String, float[]> pose) {
        double[] m = ident();
        for (Node t : path(name)) {
            float[] a = pose == null ? null : pose.get(t.name);
            if (a != null) m = mul(m, trans(a[3] / 16.0, -a[4] / 16.0, a[5] / 16.0));
            m = mul(m, trans(t.x / 16.0, t.y / 16.0, t.z / 16.0));
            double rx = t.rx + (a != null ? a[0] : 0), ry = t.ry + (a != null ? a[1] : 0), rz = t.rz + (a != null ? a[2] : 0);
            m = mul(m, rot(2, rz));
            m = mul(m, rot(1, ry));
            m = mul(m, rot(0, rx));
            if (a != null) {
                double[] s = ident();
                s[0] = a[6];
                s[5] = a[7];
                s[10] = a[8];
                m = mul(m, s);
            }
        }
        return m;
    }

    /** Плавный переход между двумя жёсткими матрицами: сдвиг — линейно, поворот — по кватерниону. */
    public static double[] lerp(double[] a, double[] b, double t) {
        if (t <= 0) return a.clone();
        if (t >= 1) return b.clone();
        double[] qa = quat(a), qb = quat(b);
        double dot = qa[0] * qb[0] + qa[1] * qb[1] + qa[2] * qb[2] + qa[3] * qb[3];
        if (dot < 0) for (int i = 0; i < 4; i++) qb[i] = -qb[i];
        double[] q = new double[4];
        double n = 0;
        for (int i = 0; i < 4; i++) {
            q[i] = qa[i] + (qb[i] - qa[i]) * t;
            n += q[i] * q[i];
        }
        n = Math.sqrt(n);
        for (int i = 0; i < 4; i++) q[i] /= n;
        double[] m = fromQuat(q);
        for (int i = 12; i < 15; i++) m[i] = a[i] + (b[i] - a[i]) * t;
        return m;
    }

    /** кватернион {x,y,z,w} верхней 3×3 */
    static double[] quat(double[] m) {
        double m00 = m[0], m11 = m[5], m22 = m[10], m01 = m[4], m10 = m[1], m02 = m[8], m20 = m[2], m12 = m[9], m21 = m[6];
        double tr = m00 + m11 + m22, x, y, z, w;
        if (tr > 0) {
            double s = Math.sqrt(tr + 1) * 2;
            w = 0.25 * s; x = (m21 - m12) / s; y = (m02 - m20) / s; z = (m10 - m01) / s;
        } else if (m00 > m11 && m00 > m22) {
            double s = Math.sqrt(1 + m00 - m11 - m22) * 2;
            w = (m21 - m12) / s; x = 0.25 * s; y = (m01 + m10) / s; z = (m02 + m20) / s;
        } else if (m11 > m22) {
            double s = Math.sqrt(1 + m11 - m00 - m22) * 2;
            w = (m02 - m20) / s; x = (m01 + m10) / s; y = 0.25 * s; z = (m12 + m21) / s;
        } else {
            double s = Math.sqrt(1 + m22 - m00 - m11) * 2;
            w = (m10 - m01) / s; x = (m02 + m20) / s; y = (m12 + m21) / s; z = 0.25 * s;
        }
        return new double[] {x, y, z, w};
    }

    static double[] fromQuat(double[] q) {
        double x = q[0], y = q[1], z = q[2], w = q[3];
        double[] m = ident();
        m[0] = 1 - 2 * (y * y + z * z); m[4] = 2 * (x * y - z * w); m[8] = 2 * (x * z + y * w);
        m[1] = 2 * (x * y + z * w); m[5] = 1 - 2 * (x * x + z * z); m[9] = 2 * (y * z - x * w);
        m[2] = 2 * (x * z - y * w); m[6] = 2 * (y * z + x * w); m[10] = 1 - 2 * (x * x + y * y);
        return m;
    }

    static final DoubleBuffer BUF = BufferUtils.createDoubleBuffer(16);

    public static void glMult(double[] m) {
        BUF.clear();
        BUF.put(m).flip();
        GL11.glMultMatrix(BUF);
    }
}
