package mc189.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Оснастка модели Blockbench с сервера (server/src/rig.rs, docs/LOBBY.md §7): кости с точкой и поворотом, треугольники
 * в координатах модели (пиксели, 16 = блок, Y вверх), анимации ключевыми кадрами. Чистая Java 8 + LWJGL + gson —
 * без классов игры (проверяется без окна: RigShot). Отрисовка: кость = T(pivot + сдвиг)·Rz·Ry·Rx(поворот + анимация)·S·T(−pivot),
 * треугольники кости — display list на текстуру (собирается на потоке GL при первой отрисовке).
 */
public final class Rig {
    public static final class Bone {
        public final String name;
        public final int parent;
        public final float[] o, r;
        final List<Bone> kids = new ArrayList<Bone>();
        final List<List<float[]>> tris = new ArrayList<List<float[]>>(); // по текстурам
        int index;
        int[] lists;
        /** голова: доворачивается взглядом (имя head / голова) */
        public final boolean head;

        Bone(String name, int parent, float[] o, float[] r) {
            this.name = name;
            this.parent = parent;
            this.o = o;
            this.r = r;
            String n = name.toLowerCase();
            this.head = n.equals("head") || n.equals("голова");
        }
    }

    public static final class Anim {
        public final String name;
        /** 0 — один раз, 1 — по кругу, 2 — держать последний кадр */
        public final int loop;
        public final float len;
        final int[] bone, kind;
        final float[][][] keys; // [канал][кадр] = {t, x, y, z, интерп}

        Anim(String name, int loop, float len, int[] bone, int[] kind, float[][][] keys) {
            this.name = name;
            this.loop = loop;
            this.len = len;
            this.bone = bone;
            this.kind = kind;
            this.keys = keys;
        }
    }

    /** Привязка текстуры: в игре — через GlStateManager (иначе его кэш врёт), без игры — GL напрямую. */
    public interface Binder {
        void bind(int tex);
    }

    public static volatile Binder binder = new Binder() {
        public void bind(int tex) {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        }
    };
    /** Отсечение граней выключает/включает вызывающий (в игре — GlStateManager), без игры — сам Rig. */
    public static volatile boolean ownCull = true;

    public final List<Bone> bones = new ArrayList<Bone>();
    final List<Bone> roots = new ArrayList<Bone>();
    public final List<Anim> anims = new ArrayList<Anim>();
    final byte[][] png;
    int[] tex;
    public final float[] lo = new float[3], hi = new float[3];
    public int triangles;
    private boolean glFailed;

    private Rig(int textures) {
        png = new byte[textures][];
    }

    private static float[] vec(JsonElement e, int n) {
        float[] v = new float[n];
        JsonArray a = e != null && e.isJsonArray() ? e.getAsJsonArray() : new JsonArray();
        for (int i = 0; i < n && i < a.size(); i++) v[i] = a.get(i).getAsFloat();
        return v;
    }

    public static Rig parse(String json) {
        JsonObject root = new JsonParser().parse(json).getAsJsonObject();
        JsonArray tx = root.getAsJsonArray("tex");
        Rig r = new Rig(tx.size());
        for (int i = 0; i < tx.size(); i++) r.png[i] = java.util.Base64.getDecoder().decode(tx.get(i).getAsString());
        for (JsonElement e : root.getAsJsonArray("bones")) {
            JsonObject b = e.getAsJsonObject();
            Bone bone = new Bone(b.get("n").getAsString(), b.get("p").getAsInt(), vec(b.get("o"), 3), vec(b.get("r"), 3));
            for (int t = 0; t < tx.size(); t++) bone.tris.add(new ArrayList<float[]>());
            bone.index = r.bones.size();
            r.bones.add(bone);
        }
        for (Bone b : r.bones) {
            if (b.parent >= 0 && b.parent < r.bones.size()) r.bones.get(b.parent).kids.add(b);
            else r.roots.add(b);
        }
        for (JsonElement e : root.getAsJsonArray("tris")) {
            JsonArray a = e.getAsJsonArray();
            int bone = a.get(0).getAsInt(), t = a.get(1).getAsInt();
            if (bone < 0 || bone >= r.bones.size() || t < 0 || t >= tx.size()) continue;
            float[] v = new float[18];
            for (int i = 0; i < 18; i++) v[i] = a.get(2 + i).getAsFloat();
            r.bones.get(bone).tris.get(t).add(v);
            r.triangles++;
        }
        JsonArray an = root.has("anims") ? root.getAsJsonArray("anims") : new JsonArray();
        for (JsonElement e : an) {
            JsonObject a = e.getAsJsonObject();
            JsonArray ch = a.getAsJsonArray("ch");
            int[] bone = new int[ch.size()], kind = new int[ch.size()];
            float[][][] keys = new float[ch.size()][][];
            for (int c = 0; c < ch.size(); c++) {
                JsonArray cc = ch.get(c).getAsJsonArray();
                bone[c] = cc.get(0).getAsInt();
                kind[c] = cc.get(1).getAsInt();
                JsonArray pts = cc.get(2).getAsJsonArray();
                keys[c] = new float[pts.size()][];
                for (int k = 0; k < pts.size(); k++) keys[c][k] = vec(pts.get(k), 5);
            }
            r.anims.add(new Anim(a.get("n").getAsString(), a.get("loop").getAsInt(), a.get("len").getAsFloat(), bone, kind, keys));
        }
        float[] lo = vec(root.get("lo"), 3), hi = vec(root.get("hi"), 3);
        System.arraycopy(lo, 0, r.lo, 0, 3);
        System.arraycopy(hi, 0, r.hi, 0, 3);
        return r;
    }

    /** Анимация по имени (без учёта регистра); нет — null. */
    public Anim anim(String name) {
        for (Anim a : anims) if (a.name.equalsIgnoreCase(name)) return a;
        return null;
    }

    /** Поза: pose[кость] = {rx,ry,rz, px,py,pz, sx,sy,sz}; анимация a на время t (с), null — только исходная поза. */
    public float[][] pose(Anim a, float t) {
        float[][] p = new float[bones.size()][];
        for (int i = 0; i < p.length; i++) p[i] = new float[] {0, 0, 0, 0, 0, 0, 1, 1, 1};
        if (a == null) return p;
        if (a.len > 0) {
            if (a.loop == 1) {
                t %= a.len;
                if (t < 0) t += a.len;
            } else if (t > a.len) {
                t = a.len;
            }
        }
        float[] v = new float[3];
        for (int c = 0; c < a.bone.length; c++) {
            if (a.bone[c] < 0 || a.bone[c] >= p.length) continue;
            eval(a.keys[c], t, v);
            float[] o = p[a.bone[c]];
            if (a.kind[c] == 2) {
                o[6] *= v[0];
                o[7] *= v[1];
                o[8] *= v[2];
            } else {
                int s = a.kind[c] * 3;
                o[s] += v[0];
                o[s + 1] += v[1];
                o[s + 2] += v[2];
            }
        }
        return p;
    }

    /** Значение канала на время t: linear, catmullrom (соседние кадры), step. */
    static void eval(float[][] k, float t, float[] out) {
        if (k.length == 0) {
            out[0] = out[1] = out[2] = 0;
            return;
        }
        if (t <= k[0][0] || k.length == 1) {
            System.arraycopy(k[0], 1, out, 0, 3);
            return;
        }
        int i = 0;
        while (i < k.length - 1 && k[i + 1][0] < t) i++;
        if (i >= k.length - 1) {
            System.arraycopy(k[k.length - 1], 1, out, 0, 3);
            return;
        }
        float[] a = k[i], b = k[i + 1];
        float span = b[0] - a[0];
        float f = span <= 0 ? 1 : (t - a[0]) / span;
        int mode = (int) b[4];
        if ((int) a[4] == 2) {
            System.arraycopy(a, 1, out, 0, 3);
            return;
        }
        if (mode == 1 || (int) a[4] == 1) {
            float[] p0 = i > 0 ? k[i - 1] : a, p3 = i + 2 < k.length ? k[i + 2] : b;
            float f2 = f * f, f3 = f2 * f;
            for (int j = 1; j <= 3; j++) {
                out[j - 1] = 0.5f * ((2 * a[j]) + (-p0[j] + b[j]) * f + (2 * p0[j] - 5 * a[j] + 4 * b[j] - p3[j]) * f2 + (-p0[j] + 3 * a[j] - 3 * b[j] + p3[j]) * f3);
            }
            return;
        }
        for (int j = 1; j <= 3; j++) out[j - 1] = a[j] + (b[j] - a[j]) * f;
    }

    // ---------- GL ----------

    private void upload() {
        tex = new int[png.length];
        for (int i = 0; i < png.length; i++) {
            try {
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(png[i]));
                int w = img.getWidth(), h = img.getHeight();
                ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
                int[] px = img.getRGB(0, 0, w, h, null, 0, w);
                for (int p : px) buf.put((byte) (p >> 16)).put((byte) (p >> 8)).put((byte) p).put((byte) (p >>> 24));
                buf.flip();
                tex[i] = GL11.glGenTextures();
                binder.bind(tex[i]);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
                GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
            } catch (Throwable t) {
                System.err.println("[rig] текстура " + i + ": " + t);
                tex[i] = -1;
            }
        }
        for (Bone b : bones) {
            b.lists = new int[png.length];
            for (int t = 0; t < png.length; t++) {
                List<float[]> ts = b.tris.get(t);
                if (ts.isEmpty()) {
                    b.lists[t] = -1;
                    continue;
                }
                int l = GL11.glGenLists(1);
                GL11.glNewList(l, GL11.GL_COMPILE);
                GL11.glBegin(GL11.GL_TRIANGLES);
                for (float[] v : ts) {
                    GL11.glNormal3f(v[15], v[16], v[17]);
                    for (int k = 0; k < 3; k++) {
                        GL11.glTexCoord2f(v[k * 5 + 3], v[k * 5 + 4]);
                        GL11.glVertex3f(v[k * 5], v[k * 5 + 1], v[k * 5 + 2]);
                    }
                }
                GL11.glEnd();
                GL11.glEndList();
                b.lists[t] = l;
            }
        }
    }

    /** Освободить GL (модель заменена/выгружена). Только на потоке GL. */
    public void free() {
        if (tex == null) return;
        for (int t : tex) if (t > 0) GL11.glDeleteTextures(t);
        for (Bone b : bones) if (b.lists != null) for (int l : b.lists) if (l > 0) GL11.glDeleteLists(l, 1);
        tex = null;
    }

    /**
     * Нарисовать в текущей матрице (координаты модели, пиксели; масштаб 1/16 ставит вызывающий).
     * headYaw/headPitch — доворот головы (градусы) относительно тела.
     */
    /** Отрисовка сломалась (видеокарта, текстура): НПС показываем обычным игроком, модель потом грузится заново. */
    public boolean failed() {
        return glFailed;
    }

    public void render(float[][] pose, float headYaw, float headPitch) {
        if (glFailed) return;
        try {
            if (tex == null) upload();
            if (ownCull) GL11.glDisable(GL11.GL_CULL_FACE); // меши Blockbench — грани в любую сторону
            for (Bone b : roots) render(b, pose, headYaw, headPitch);
            if (ownCull) GL11.glEnable(GL11.GL_CULL_FACE);
        } catch (Throwable t) {
            glFailed = true;
            System.err.println("[rig] отрисовка: " + t);
        }
    }

    private void render(Bone b, float[][] pose, float hy, float hp) {
        float[] a = pose[b.index];
        if (a[6] == 0 && a[7] == 0 && a[8] == 0) return;
        GL11.glPushMatrix();
        GL11.glTranslatef(b.o[0] + a[3], b.o[1] + a[4], b.o[2] + a[5]);
        float rx = b.r[0] + a[0], ry = b.r[1] + a[1], rz = b.r[2] + a[2];
        if (b.head) {
            rx += hp;
            ry += hy;
        }
        if (rz != 0) GL11.glRotatef(rz, 0, 0, 1);
        if (ry != 0) GL11.glRotatef(ry, 0, 1, 0);
        if (rx != 0) GL11.glRotatef(rx, 1, 0, 0);
        if (a[6] != 1 || a[7] != 1 || a[8] != 1) GL11.glScalef(a[6], a[7], a[8]);
        GL11.glTranslatef(-b.o[0], -b.o[1], -b.o[2]);
        for (int t = 0; t < b.lists.length; t++) {
            if (b.lists[t] < 0 || tex[t] < 0) continue;
            binder.bind(tex[t]);
            GL11.glCallList(b.lists[t]);
        }
        for (Bone k : b.kids) render(k, pose, hy, hp);
        GL11.glPopMatrix();
    }
}
