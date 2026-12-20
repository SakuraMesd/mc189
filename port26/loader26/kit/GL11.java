package honoka.loader26.kit;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.textures.FilterMode;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.IntBuffer;
import java.util.*;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.texture.TextureResources;
import org.joml.Matrix3x2f;

/**
 * Немедленный режим GL 1.8.9 поверх интерфейса 26.4.1: окна 1.8.9 (Ui, Look, холст голограмм) рисуют как раньше —
 * glBegin/glVertex/glColor/матрицы/текстуры/плоскости отсечения, а сюда собираются треугольники и уходят
 * элементами GuiRenderState (как ColoredRectangleRenderState). Только 2D: z не учитывается.
 * Координаты после матриц — точки интерфейса 26 (база кадра — 1/масштаб интерфейса, т.е. glVertex в пикселях окна).
 */
public final class GL11 {
    public static final int GL_POINTS = 0, GL_LINES = 1, GL_LINE_LOOP = 2, GL_LINE_STRIP = 3, GL_TRIANGLES = 4, GL_TRIANGLE_STRIP = 5,
        GL_TRIANGLE_FAN = 6, GL_QUADS = 7, GL_QUAD_STRIP = 8, GL_POLYGON = 9;
    public static final int GL_TEXTURE_2D = 0xDE1, GL_BLEND = 0xBE2, GL_DEPTH_TEST = 0xB71, GL_CULL_FACE = 0xB44, GL_LIGHTING = 0xB50,
        GL_FOG = 0xB60, GL_ALPHA_TEST = 0xBC0, GL_SCISSOR_TEST = 0xC11, GL_CLIP_PLANE0 = 0x3000, GL_POLYGON_OFFSET_FILL = 0x8037,
        GL_LINE_SMOOTH = 0xB20, GL_NORMALIZE = 0xBA1, GL_COLOR_MATERIAL = 0xB57, GL_RESCALE_NORMAL = 0x803A;
    public static final int GL_FLAT = 0x1D00, GL_SMOOTH = 0x1D01;
    public static final int GL_TEXTURE_BINDING_2D = 0x8069, GL_MAX_TEXTURE_SIZE = 0xD33, GL_MODELVIEW_STACK_DEPTH = 0xBA3, GL_VIEWPORT = 0xBA2;
    public static final int GL_ALL_ATTRIB_BITS = 0xFFFFF, GL_ENABLE_BIT = 0x2000, GL_LINE_BIT = 4, GL_CURRENT_BIT = 1, GL_COLOR_BUFFER_BIT = 0x4000,
        GL_DEPTH_BUFFER_BIT = 0x100, GL_TEXTURE_BIT = 0x40000, GL_TRANSFORM_BIT = 0x1000;
    public static final int GL_RGBA = 0x1908, GL_RGBA8 = 0x8058, GL_UNSIGNED_BYTE = 0x1401, GL_TEXTURE_MIN_FILTER = 0x2801, GL_TEXTURE_MAG_FILTER = 0x2800,
        GL_TEXTURE_WRAP_S = 0x2802, GL_TEXTURE_WRAP_T = 0x2803, GL_NEAREST = 0x2600, GL_LINEAR = 0x2601, GL_LINEAR_MIPMAP_LINEAR = 0x2703,
        GL_CLAMP_TO_EDGE = 0x812F, GL_TEXTURE_MAX_LEVEL = 0x813D, GL_GENERATE_MIPMAP = 0x8191, GL_TEXTURE0 = 0x84C0, GL_TEXTURE1 = 0x84C1;
    public static final int GL_TRUE = 1, GL_FALSE = 0, GL_GREATER = 0x204, GL_LEQUAL = 0x203, GL_SRC_ALPHA = 0x302, GL_ONE_MINUS_SRC_ALPHA = 0x303,
        GL_ONE = 1, GL_ZERO = 0, GL_COMPILE = 0x1300, GL_MODELVIEW = 0x1700, GL_PROJECTION = 0x1701;

    private GL11() {}

    // ---------- состояние ----------

    /** матрица x' = a·x + c·y + e, y' = b·x + d·y + f */
    static double[] m = {1, 0, 0, 1, 0, 0};
    static final ArrayDeque<double[]> stack = new ArrayDeque<>();
    static int color = 0xFFFFFFFF;
    static boolean texOn = true, smooth = false;
    static int bound;
    static double tu, tv;
    /** обрезка Kit.clip в точках интерфейса: x0, y0, x1, y1; null — нет */
    static double[] scissor;
    /** плоскости отсечения в точках интерфейса: A·x + B·y + D ≥ 0 */
    static final double[][] planes = new double[8][];
    static final boolean[] planeOn = new boolean[8];
    private static final ArrayDeque<Object[]> attribs = new ArrayDeque<>();
    /** сколько элементов ушло за кадр (проверка без окна) */
    static int emitted, texts;

    /** Начало кадра: база — пиксели окна → точки интерфейса. */
    static void frame(double guiScale) {
        m = new double[] {1 / guiScale, 0, 0, 1 / guiScale, 0, 0};
        stack.clear();
        attribs.clear();
        color = 0xFFFFFFFF;
        texOn = true;
        smooth = false;
        scissor = null;
        Arrays.fill(planeOn, false);
        frames++;
        bury();
        flushUploads();
    }

    // ---------- матрицы ----------

    public static void glPushMatrix() {
        stack.push(m.clone());
    }

    public static void glPopMatrix() {
        if (!stack.isEmpty()) m = stack.pop();
    }

    public static void glLoadIdentity() {}

    public static void glMatrixMode(int mode) {}

    public static void glTranslated(double x, double y, double z) {
        m[4] += m[0] * x + m[2] * y;
        m[5] += m[1] * x + m[3] * y;
    }

    public static void glTranslatef(float x, float y, float z) {
        glTranslated(x, y, z);
    }

    public static void glScaled(double x, double y, double z) {
        m[0] *= x;
        m[1] *= x;
        m[2] *= y;
        m[3] *= y;
    }

    public static void glScalef(float x, float y, float z) {
        glScaled(x, y, z);
    }

    /** Только вокруг z (2D). */
    public static void glRotated(double deg, double x, double y, double z) {
        if (z == 0) return;
        double r = Math.toRadians(z < 0 ? -deg : deg), cs = Math.cos(r), sn = Math.sin(r);
        double a = m[0], b = m[1], c = m[2], d = m[3];
        m[0] = a * cs + c * sn;
        m[1] = b * cs + d * sn;
        m[2] = -a * sn + c * cs;
        m[3] = -b * sn + d * cs;
    }

    public static void glRotatef(float deg, float x, float y, float z) {
        glRotated(deg, x, y, z);
    }

    static double tx(double x, double y) {
        return m[0] * x + m[2] * y + m[4];
    }

    static double ty(double x, double y) {
        return m[1] * x + m[3] * y + m[5];
    }

    // ---------- цвет и переключатели ----------

    public static void glColor4f(float r, float g, float b, float a) {
        color = c8(a) << 24 | c8(r) << 16 | c8(g) << 8 | c8(b);
    }

    public static void glColor4d(double r, double g, double b, double a) {
        glColor4f((float) r, (float) g, (float) b, (float) a);
    }

    public static void glColor3f(float r, float g, float b) {
        glColor4f(r, g, b, 1);
    }

    private static int c8(double v) {
        return (int) Math.round(Math.max(0, Math.min(1, v)) * 255);
    }

    public static void glEnable(int cap) {
        if (cap == GL_TEXTURE_2D) texOn = true;
        else if (cap >= GL_CLIP_PLANE0 && cap < GL_CLIP_PLANE0 + 8) planeOn[cap - GL_CLIP_PLANE0] = planes[cap - GL_CLIP_PLANE0] != null;
    }

    public static void glDisable(int cap) {
        if (cap == GL_TEXTURE_2D) texOn = false;
        else if (cap >= GL_CLIP_PLANE0 && cap < GL_CLIP_PLANE0 + 8) planeOn[cap - GL_CLIP_PLANE0] = false;
    }

    public static void glShadeModel(int mode) {
        smooth = mode == GL_SMOOTH;
    }

    public static void glBlendFunc(int s, int d) {}

    public static void glAlphaFunc(int f, float r) {}

    public static void glDepthMask(boolean on) {}

    public static void glDepthFunc(int f) {}

    public static void glColorMask(boolean r, boolean g, boolean b, boolean a) {}

    public static void glPolygonOffset(float f, float u) {}

    public static void glLineWidth(float w) {}

    public static void glClear(int bits) {}

    public static void glPushAttrib(int bits) {
        attribs.push(new Object[] {color, texOn, smooth, bound, planeOn.clone()});
    }

    public static void glPopAttrib() {
        Object[] a = attribs.poll();
        if (a == null) return;
        color = (Integer) a[0];
        texOn = (Boolean) a[1];
        smooth = (Boolean) a[2];
        bound = (Integer) a[3];
        System.arraycopy((boolean[]) a[4], 0, planeOn, 0, 8);
    }

    public static int glGetInteger(int what) {
        return switch (what) {
            case GL_TEXTURE_BINDING_2D -> bound;
            case GL_MAX_TEXTURE_SIZE -> 2048;
            case GL_MODELVIEW_STACK_DEPTH -> stack.size() + 1;
            default -> 0;
        };
    }

    public static void glGetInteger(int what, IntBuffer out) {
        out.put(0, glGetInteger(what));
    }

    /** Плоскость в координатах объекта (как glClipPlane): переводится в точки интерфейса нынешней матрицей. */
    public static void glClipPlane(int plane, DoubleBuffer eq) {
        int i = plane - GL_CLIP_PLANE0;
        if (i < 0 || i >= 8) return;
        double A = eq.get(0), B = eq.get(1), D = eq.get(3);
        // точка интерфейса q = M·o; условие A·ox + B·oy + D ≥ 0, o = M⁻¹(q − t)
        double det = m[0] * m[3] - m[2] * m[1];
        if (Math.abs(det) < 1e-12) return;
        double i00 = m[3] / det, i01 = -m[2] / det, i10 = -m[1] / det, i11 = m[0] / det;
        double a = A * i00 + B * i10, b = A * i01 + B * i11;
        double d = D - a * m[4] - b * m[5];
        planes[i] = new double[] {a, b, d};
    }

    /** glReadPixels из кадра 26 недоступен — пусто (пипетка «с экрана» берёт цвет холста). */
    public static void glReadPixels(int x, int y, int w, int h, int format, int type, ByteBuffer out) {}

    // ---------- примитивы ----------

    private static int mode = -1, n;
    private static double[] vx = new double[64], vy = new double[64], vu = new double[64], vv = new double[64];
    private static int[] vc = new int[64];

    public static void glBegin(int m) {
        mode = m;
        n = 0;
    }

    public static void glTexCoord2d(double u, double v) {
        tu = u;
        tv = v;
    }

    public static void glTexCoord2f(float u, float v) {
        glTexCoord2d(u, v);
    }

    public static void glVertex2d(double x, double y) {
        if (mode < 0) return;
        if (n == vx.length) {
            int k = n * 2;
            vx = Arrays.copyOf(vx, k);
            vy = Arrays.copyOf(vy, k);
            vu = Arrays.copyOf(vu, k);
            vv = Arrays.copyOf(vv, k);
            vc = Arrays.copyOf(vc, k);
        }
        vx[n] = tx(x, y);
        vy[n] = ty(x, y);
        vu[n] = tu;
        vv[n] = tv;
        vc[n] = color;
        n++;
    }

    public static void glVertex2f(float x, float y) {
        glVertex2d(x, y);
    }

    public static void glVertex3d(double x, double y, double z) {
        glVertex2d(x, y);
    }

    public static void glEnd() {
        int md = mode;
        mode = -1;
        if (n == 0 || md < 0) return;
        Mesh.Builder b = new Mesh.Builder();
        switch (md) {
            case GL_QUADS -> {
                for (int i = 0; i + 3 < n; i += 4) {
                    int f = i + 3; // GL: у четырёхугольника «главная» — последняя
                    tri(b, i, i + 1, i + 2, f);
                    tri(b, i, i + 2, i + 3, f);
                }
            }
            case GL_TRIANGLES -> {
                for (int i = 0; i + 2 < n; i += 3) tri(b, i, i + 1, i + 2, i + 2);
            }
            case GL_TRIANGLE_FAN -> {
                for (int i = 1; i + 1 < n; i++) tri(b, 0, i, i + 1, i + 1);
            }
            case GL_TRIANGLE_STRIP -> {
                for (int i = 0; i + 2 < n; i++) tri(b, i, i + 1, i + 2, i + 2);
            }
            case GL_QUAD_STRIP -> {
                for (int i = 0; i + 3 < n; i += 2) {
                    tri(b, i, i + 1, i + 3, i + 3);
                    tri(b, i, i + 3, i + 2, i + 3);
                }
            }
            case GL_POLYGON -> {
                for (int i = 1; i + 1 < n; i++) tri(b, 0, i, i + 1, 0);
            }
            case GL_LINES, GL_LINE_STRIP, GL_LINE_LOOP -> lines(b, md);
            default -> { }
        }
        b.emit(texOn ? bound : 0);
    }

    /** Линии — полосками в 1 точку экрана. */
    private static void lines(Mesh.Builder b, int md) {
        int step = md == GL_LINES ? 2 : 1, last = md == GL_LINE_LOOP ? n : n - 1;
        double w = 0.5 / Math.max(1, Gfx.guiScale);
        for (int i = 0; i < last; i += step) {
            int j = (i + 1) % n;
            double dx = vx[j] - vx[i], dy = vy[j] - vy[i], l = Math.hypot(dx, dy);
            if (l < 1e-9) continue;
            double nx = -dy / l * w, ny = dx / l * w;
            double[] px = {vx[i] + nx, vx[j] + nx, vx[j] - nx, vx[i] - nx}, py = {vy[i] + ny, vy[j] + ny, vy[j] - ny, vy[i] - ny};
            int[] c = {vc[i], vc[j], vc[j], vc[i]};
            double[] z = new double[4];
            b.poly(px, py, z, z, c, 4);
        }
    }

    private static final double[] PX = new double[3], PY = new double[3], PU = new double[3], PV = new double[3];
    private static final int[] PC = new int[3];

    private static void tri(Mesh.Builder b, int i, int j, int k, int flat) {
        int[] id = {i, j, k};
        for (int q = 0; q < 3; q++) {
            PX[q] = vx[id[q]];
            PY[q] = vy[id[q]];
            PU[q] = vu[id[q]];
            PV[q] = vv[id[q]];
            PC[q] = smooth ? vc[id[q]] : vc[flat];
        }
        b.poly(PX, PY, PU, PV, PC, 3);
    }

    /** Действующие обрезки: прямоугольник Kit.clip и включённые плоскости. */
    static List<double[]> cuts() {
        List<double[]> l = new ArrayList<>(6);
        if (scissor != null) {
            l.add(new double[] {1, 0, -scissor[0]});
            l.add(new double[] {-1, 0, scissor[2]});
            l.add(new double[] {0, 1, -scissor[1]});
            l.add(new double[] {0, -1, scissor[3]});
        }
        for (int i = 0; i < 8; i++) if (planeOn[i] && planes[i] != null) l.add(planes[i]);
        return l;
    }

    // ---------- текстуры ----------

    static final class Tex {
        NativeImage img;
        TextureResources res;
        int w, h;
        boolean smooth = true, dirty;
        /** мип-уровни, как GL_GENERATE_MIPMAP + GL_LINEAR_MIPMAP_LINEAR 1.8.9; maxLevel — GL_TEXTURE_MAX_LEVEL */
        boolean genMip, minMip;
        int maxLevel = 1000, levels;
        int[] argb; // проверка без окна
    }

    static final Map<Integer, Tex> textures = new HashMap<>();
    private static int nextTex = 1;

    public static int glGenTextures() {
        int id = nextTex++;
        textures.put(id, new Tex());
        return id;
    }

    public static void glBindTexture(int target, int id) {
        bound = id;
    }

    /** удалённые: видеокарта может ещё рисовать ими собранный кадр — закрыть через два кадра */
    private static final ArrayDeque<Object[]> dead = new ArrayDeque<>();
    private static long frames;

    public static void glDeleteTextures(int id) {
        Tex t = textures.remove(id);
        if (t == null) return;
        dirty.remove(t);
        dead.add(new Object[] {frames, t});
        if (bound == id) bound = 0;
    }

    private static void bury() {
        while (!dead.isEmpty() && frames - (Long) dead.peek()[0] >= 2) {
            Tex t = (Tex) dead.poll()[1];
            if (t.res != null) t.res.close();
            if (t.img != null) t.img.close();
        }
    }

    public static void glTexParameteri(int target, int name, int v) {
        Tex t = textures.get(bound);
        if (t == null) return;
        if (name == GL_TEXTURE_MAG_FILTER) t.smooth = v != GL_NEAREST;
        else if (name == GL_TEXTURE_MIN_FILTER) t.minMip = v == GL_LINEAR_MIPMAP_LINEAR;
        else if (name == GL_GENERATE_MIPMAP) t.genMip = v == GL_TRUE;
        else if (name == GL_TEXTURE_MAX_LEVEL) t.maxLevel = Math.max(0, v);
        else return;
        if (t.res != null && levels(t) != t.levels) t.dirty = t.img != null; // другие уровни — новая текстура при загрузке
    }

    /**
     * Сколько уровней у картинки: без мип-карт — 1; иначе пока МЕНЬШАЯ сторона не станет 1, но не больше GL_TEXTURE_MAX_LEVEL + 1.
     * Видеокарта 26.4.1 считает уровень k как (w &gt;&gt; k) × (h &gt;&gt; k) без «не меньше 1» (OpenGL 1.8.9 — с ним): рисунок 30×13
     * с 5 уровнями давал уровень 1×0 — запись падала («Dest texture (1x0)»), панель не рисовалась, мелкие уровни оставались мусором.
     */
    static int levels(Tex t) {
        if (!t.genMip || !t.minMip) return 1;
        int n = 1;
        for (int s = Math.min(t.w, t.h); s > 1 && n < t.maxLevel + 1; s >>= 1) n++;
        return n;
    }

    /** Размер уровня k как у видеокарты 26.4.1 (проверка без окна): {w &gt;&gt; k, h &gt;&gt; k}. */
    public static int[] levelSize(int id, int k) {
        Tex t = textures.get(id);
        return t == null ? new int[2] : new int[] {t.w >> k, t.h >> k};
    }

    /** Сколько раз картинки kit менялись (glTexImage2D/glTexSubImage2D) и сколько раз уходили на видеокарту — для проверок. */
    public static int changes, uploads;

    /** RGBA-байты (как в 1.8.9) → картинка; на видеокарту — перед первым рисованием. */
    public static void glTexImage2D(int target, int level, int internal, int w, int h, int border, int format, int type, ByteBuffer px) {
        Tex t = textures.get(bound);
        if (t == null || level != 0 || w <= 0 || h <= 0) return;
        t.w = w;
        t.h = h;
        if (Gfx.headless) {
            t.argb = new int[w * h];
            if (px != null) soft(t, 0, 0, w, h, px);
            return;
        }
        if (t.img != null && (t.img.getWidth() != w || t.img.getHeight() != h)) {
            t.img.close();
            t.img = null;
        }
        if (t.img == null) t.img = new NativeImage(w, h, false);
        if (px != null) write(t, 0, 0, w, h, px);
        changes++;
        t.dirty = true;
        dirty.add(t);
    }

    public static void glTexSubImage2D(int target, int level, int x, int y, int w, int h, int format, int type, ByteBuffer px) {
        Tex t = textures.get(bound);
        if (t != null && px != null) changes++;
        if (t != null && t.argb != null && px != null) soft(t, x, y, w, h, px);
        if (t == null || t.img == null || px == null) return;
        write(t, x, y, w, h, px);
        t.dirty = true;
        dirty.add(t);
    }

    /** Проверка без окна: точки RGBA → ARGB для снимков. */
    private static void soft(Tex t, int x0, int y0, int w, int h, ByteBuffer px) {
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int i = 4 * (y * w + x), tx = x0 + x, ty = y0 + y;
                if (i + 3 >= px.limit() || tx < 0 || ty < 0 || tx >= t.w || ty >= t.h) continue;
                t.argb[ty * t.w + tx] = (px.get(i + 3) & 255) << 24 | (px.get(i) & 255) << 16 | (px.get(i + 1) & 255) << 8 | px.get(i + 2) & 255;
            }
    }

    private static void write(Tex t, int x0, int y0, int w, int h, ByteBuffer px) {
        // целиком внутри — строками памяти (кадр видео 1424×818 — миллион setPixel за кадр был рывком)
        if (x0 >= 0 && y0 >= 0 && x0 + w <= t.w && y0 + h <= t.h && px.remaining() >= 4 * w * h && t.img.format() == NativeImage.Format.RGBA) {
            ByteBuffer dst = t.img.getPixelBytes();
            int src = px.position();
            if (x0 == 0 && w == t.w) dst.put(4 * y0 * t.w, px, src, 4 * w * h);
            else for (int y = 0; y < h; y++) dst.put(4 * ((y0 + y) * t.w + x0), px, src + 4 * y * w, 4 * w);
            return;
        }
        IntBuffer ib = px.duplicate().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        for (int y = 0; y < h; y++) {
            int ty = y0 + y;
            if (ty < 0 || ty >= t.h) continue;
            for (int x = 0; x < w; x++) {
                int tx = x0 + x;
                if (tx >= 0 && tx < t.w && y * w + x < ib.limit()) t.img.setPixelABGR(tx, ty, ib.get(y * w + x)); // байты RGBA = ABGR little-endian
            }
        }
    }

    /** Своя картинка из точек ARGB (Kit.texture). */
    static int texture(int[] argb, int w, int h, boolean smooth) {
        int id = glGenTextures();
        Tex t = textures.get(id);
        t.w = w;
        t.h = h;
        t.smooth = smooth;
        if (Gfx.headless) {
            t.argb = argb.clone();
            return id;
        }
        t.img = new NativeImage(w, h, false);
        for (int i = 0; i < w * h && i < argb.length; i++) t.img.setPixel(i % w, i / w, argb[i]);
        t.dirty = true;
        dirty.add(t);
        return id;
    }

    /** Картинка из файла (атлас): PNG/JPG-байты. */
    static int texture(NativeImage img, boolean smooth) {
        int id = glGenTextures();
        Tex t = textures.get(id);
        t.w = img.getWidth();
        t.h = img.getHeight();
        t.smooth = smooth;
        t.img = img;
        t.dirty = true;
        dirty.add(t);
        return id;
    }

    private static final Set<Tex> dirty = new LinkedHashSet<>();

    /** Всё изменённое — на видеокарту (до того, как кадр 26 начнёт рисовать собранное). */
    static void flushUploads() {
        if (Gfx.headless) {
            dirty.clear();
            return;
        }
        for (Tex t : dirty) upload(t);
        dirty.clear();
    }

    static void upload(Tex t) {
        if (!t.dirty || t.img == null) return;
        t.dirty = false;
        uploads++;
        int lv = levels(t);
        if (t.res == null || t.res.texture().getWidth(0) != t.w || t.res.texture().getHeight(0) != t.h || t.levels != lv) {
            if (t.res != null) { // прежняя — через два кадра (ею мог рисовать этот кадр)
                Tex old = new Tex();
                old.res = t.res;
                dead.add(new Object[] {frames, old});
            }
            var device = RenderSystem.getDevice();
            var gpu = device.createTexture(() -> "honoka:kit", 5, com.mojang.renderpearl.api.GpuFormat.RGBA8_UNORM, t.w, t.h, 1, lv);
            t.res = new TextureResources(gpu, device.createTextureView(gpu), sampler(t));
            t.levels = lv;
        }
        var enc = RenderSystem.getDevice().createCommandEncoder();
        t.img.writeToGpuTexture(enc, t.res.texture(), 0, 0, 0, 0);
        // мип-уровни — среднее 2×2, как GL_GENERATE_MIPMAP 1.8.9 (вдали текст и картинки не рябят)
        // Память уровня освобождаем не сразу, а через два кадра (как прежние текстуры, bury): запись в видеокарту может
        // читать её позже, чем вернулся writeToGpuTexture, — закрытый сразу уровень приходил мусором («штриховка» на
        // буквах голограмм вблизи и вдали, 20 дек).
        NativeImage prev = t.img;
        for (int k = 1; k < lv; k++) {
            NativeImage next = half(prev);
            next.writeToGpuTexture(enc, t.res.texture(), k, 0, 0, 0);
            if (prev != t.img) later(prev);
            prev = next;
        }
        if (prev != t.img) later(prev);
    }

    /** Освободить картинку через два кадра (её ещё может читать запись в видеокарту). */
    private static void later(NativeImage img) {
        Tex h = new Tex();
        h.img = img;
        dead.add(new Object[] {frames, h});
    }

    /**
     * Уровень вдвое меньше: среднее четырёх точек по каждому каналу (край — повтором). Прямо по памяти картинки: через
     * getPixel/setPixel уровни большой картинки (атлас шрифта, кадр видео) считались десятки миллисекунд — рывок кадра.
     */
    static NativeImage half(NativeImage a) {
        int w = Math.max(1, a.getWidth() / 2), h = Math.max(1, a.getHeight() / 2), aw = a.getWidth(), ah = a.getHeight();
        NativeImage b = new NativeImage(w, h, false);
        IntBuffer s = a.getPixelBytes().order(ByteOrder.nativeOrder()).asIntBuffer(), d = b.getPixelBytes().order(ByteOrder.nativeOrder()).asIntBuffer();
        for (int y = 0; y < h; y++) {
            int r0 = Math.min(2 * y, ah - 1) * aw, r1 = Math.min(2 * y + 1, ah - 1) * aw, o = y * w;
            for (int x = 0; x < w; x++) {
                int c0 = Math.min(2 * x, aw - 1), c1 = Math.min(2 * x + 1, aw - 1);
                d.put(o + x, avg(s.get(r0 + c0), s.get(r0 + c1), s.get(r1 + c0), s.get(r1 + c1)));
            }
        }
        return b;
    }

    static int avg(int p, int q, int r, int s) {
        int o = 0;
        for (int k = 0; k < 32; k += 8) o |= ((p >>> k & 255) + (q >>> k & 255) + (r >>> k & 255) + (s >>> k & 255) + 2) / 4 << k;
        return o;
    }

    static com.mojang.renderpearl.api.textures.GpuSampler sampler(boolean smooth) {
        return RenderSystem.getSamplerCache().getClampToEdge(smooth ? FilterMode.LINEAR : FilterMode.NEAREST);
    }

    /** Выборка картинки: с мип-уровнями — уменьшение по ним (LINEAR_MIPMAP_LINEAR), увеличение — по smooth. */
    static com.mojang.renderpearl.api.textures.GpuSampler sampler(Tex t) {
        if (t.levels <= 1) return sampler(t.smooth);
        var c = com.mojang.renderpearl.api.textures.AddressMode.CLAMP_TO_EDGE;
        return RenderSystem.getSamplerCache().getSampler(c, c, FilterMode.LINEAR, t.smooth ? FilterMode.LINEAR : FilterMode.NEAREST, true);
    }

    static TextureSetup setup(int id) {
        Tex t = textures.get(id);
        if (t == null) return null;
        if (t.dirty) upload(t);
        if (t.res == null) return null;
        return TextureSetup.singleTexture(t.res.textureView(), sampler(t));
    }

    // ---------- голограммы в мире (Holo/World 1.8.9 рисовали тем же GL в мире) ----------

    /** Треугольники одного glBegin…glEnd в плоскости рисунка (до позы мира): четвёрки (x, y, u, v), цвета ARGB; tex 0 — без картинки. */
    public record Part(int tex, float[] v, int[] c, int n) {}

    /** Подача: части подряд с одной картинкой (tex 0 — без картинки); depth — невидимый проход глубины. */
    public record Run(int tex, List<Part> parts, boolean depth) {}

    /**
     * Проходы голограммы как Holo/World 1.8.9: сначала ЦВЕТ всех частей по порядку БЕЗ записи глубины (слои в одной
     * плоскости — фон, тень, буква, рисунок поверх фона — иначе «дерутся»: буквы рвутся и мерцают при движении камеры),
     * потом невидимый проход ГЛУБИНЫ (только глубина: облака, вода и частицы игры позже не просвечивают сквозь) — части,
     * у которых прозрачность вершин не ниже depthCut (1.8.9: glAlphaFunc 0,3 у холста; невидимый фон простой — не пишет).
     * through (видно сквозь стены) — без глубины вовсе.
     */
    public static List<Run> passes(List<Part> parts, boolean through, float depthCut) {
        List<Run> r = new ArrayList<>();
        runs(parts, false, r);
        if (!through) {
            int cut = Math.round(depthCut * 255);
            List<Part> solid = new ArrayList<>();
            for (Part p : parts) {
                int a = 0;
                for (int k = 0; k < p.n(); k++) a = Math.max(a, p.c()[k] >>> 24);
                if (a >= Math.max(1, cut)) solid.add(p);
            }
            runs(solid, true, r);
        }
        return r;
    }

    private static void runs(List<Part> parts, boolean depth, List<Run> out) {
        int i = 0;
        while (i < parts.size()) {
            int tex = parts.get(i).tex(), j = i;
            while (j < parts.size() && parts.get(j).tex() == tex) j++;
            out.add(new Run(tex, parts.subList(i, j), depth));
            i = j;
        }
    }

    private static List<Part> capture;
    private static Object[] saved;

    /** Дальше glBegin…glEnd копятся здесь (единичная матрица, без обрезки окна), а не уходят в интерфейс. */
    public static void beginCapture() {
        saved = new Object[] {m, new ArrayDeque<>(stack), color, texOn, smooth, bound, scissor, planeOn.clone(), planes.clone(), new ArrayDeque<>(attribs)};
        m = new double[] {1, 0, 0, 1, 0, 0};
        stack.clear();
        attribs.clear();
        color = 0xFFFFFFFF;
        texOn = true;
        smooth = false;
        scissor = null;
        Arrays.fill(planeOn, false);
        capture = new ArrayList<>();
    }

    @SuppressWarnings("unchecked")
    public static List<Part> endCapture() {
        List<Part> r = capture == null ? List.of() : capture;
        capture = null;
        if (saved != null) {
            m = (double[]) saved[0];
            stack.clear();
            stack.addAll((ArrayDeque<double[]>) saved[1]);
            color = (Integer) saved[2];
            texOn = (Boolean) saved[3];
            smooth = (Boolean) saved[4];
            bound = (Integer) saved[5];
            scissor = (double[]) saved[6];
            System.arraycopy((boolean[]) saved[7], 0, planeOn, 0, 8);
            System.arraycopy((double[][]) saved[8], 0, planes, 0, 8);
            attribs.clear();
            attribs.addAll((ArrayDeque<Object[]>) saved[9]);
            saved = null;
        }
        return r;
    }

    private static int white;

    /** Белая точка — для частей без картинки (фон, фигуры, подчёркивание). */
    public static int white() {
        if (white == 0 || !textures.containsKey(white)) white = texture(new int[] {0xFFFFFFFF}, 1, 1, false);
        return white;
    }

    /** Сколько мип-уровней получит картинка (проверка без окна). */
    public static int mipLevels(int id) {
        Tex t = textures.get(id);
        return t == null ? 0 : levels(t);
    }

    /** Картинка уже есть (у видеокарты или, без окна, в памяти). */
    public static boolean ready(int id) {
        Tex t = textures.get(id);
        if (t == null) return false;
        if (Gfx.headless) return t.argb != null;
        if (t.dirty) upload(t);
        return t.res != null;
    }

    /** Живая ссылка на картинку для конвейера мира: после glTexSubImage2D (видео) и пересоздания — та же. */
    public static net.minecraft.client.renderer.texture.TextureHandle handle(int id) {
        return new net.minecraft.client.renderer.texture.TextureHandle() {
            Tex tex() {
                Tex t = textures.get(id);
                if (t != null && t.dirty) upload(t);
                if (t == null || t.res == null) t = textures.get(white());
                if (t.dirty) upload(t);
                return t;
            }

            @Override
            public com.mojang.renderpearl.api.textures.GpuTextureView textureView() {
                return tex().res.textureView();
            }

            @Override
            public com.mojang.renderpearl.api.textures.GpuSampler sampler() {
                return GL11.sampler(tex());
            }
        };
    }

    /** Проверка без окна: части — в картинку; точка рисунка (x, y) → (a·x + c·y + e, b·x + d·y + f). */
    public static void raster(List<Part> parts, java.awt.image.BufferedImage img, double[] k) {
        Soft.image = img;
        try {
            for (Part p : parts) {
                float[] v = p.v().clone();
                for (int i = 0; i < p.n(); i++) {
                    double x = v[4 * i], y = v[4 * i + 1];
                    v[4 * i] = (float) (k[0] * x + k[2] * y + k[4]);
                    v[4 * i + 1] = (float) (k[1] * x + k[3] * y + k[5]);
                }
                Soft.draw(v, p.c(), p.n(), p.tex() != 0 ? textures.get(p.tex()) : null);
            }
        } finally {
            Soft.image = null;
        }
    }

    // ---------- элемент интерфейса ----------

    /** Треугольники одного glBegin…glEnd; треугольник — четырёхугольник с повтором вершины (конвейеры GUI — QUADS). */
    record Mesh(GuiPipeline pipeline, TextureSetup textureSetup, float[] v, int[] c, ScreenRectangle scissorArea, ScreenRectangle bounds)
            implements GuiElementRenderState {
        static final Matrix3x2f ID = new Matrix3x2f();

        @Override
        public void buildVertices(VertexConsumer out) {
            boolean uv = textureSetup != TextureSetup.noTexture();
            for (int i = 0; i < c.length; i++) {
                VertexConsumer q = out.addVertexWith2DPose(ID, v[4 * i], v[4 * i + 1]);
                if (uv) q.setUv(v[4 * i + 2], v[4 * i + 3]);
                q.setColor(c[i]);
            }
        }

        static final class Builder {
            float[] v = new float[64];
            int[] c = new int[16];
            int k;
            double x0 = 1e18, y0 = 1e18, x1 = -1e18, y1 = -1e18;
            final List<double[]> cuts = cuts();

            /** Выпуклый многоугольник: обрезать и разложить веером. */
            void poly(double[] px, double[] py, double[] pu, double[] pv, int[] pc, int cnt) {
                double[][] p = new double[cnt][];
                for (int i = 0; i < cnt; i++) p[i] = new double[] {px[i], py[i], pu[i], pv[i], pc[i] >>> 24, pc[i] >> 16 & 255, pc[i] >> 8 & 255, pc[i] & 255};
                for (double[] cut : cuts) {
                    p = clip(p, cut);
                    if (p.length < 3) return;
                }
                // конвейеры GUI 26 отсекают изнанку (cull по умолчанию): обход — как у ванильного прямоугольника
                // (ЛВ, ЛН, ПН, ПВ — площадь по Гауссу < 0 в точках интерфейса), иначе GL-веера 1.8.9 пропадут наполовину
                double area = 0;
                for (int i = 0; i < p.length; i++) {
                    double[] a = p[i], b = p[(i + 1) % p.length];
                    area += a[0] * b[1] - b[0] * a[1];
                }
                if (area > 0) {
                    for (int i = 0, j = p.length - 1; i < j; i++, j--) {
                        double[] t = p[i];
                        p[i] = p[j];
                        p[j] = t;
                    }
                }
                for (int i = 1; i + 1 < p.length; i++) {
                    put(p[0]);
                    put(p[i]);
                    put(p[i + 1]);
                    put(p[i + 1]);
                }
            }

            private void put(double[] q) {
                if (4 * k + 4 > v.length) v = Arrays.copyOf(v, v.length * 2);
                if (k + 1 > c.length) c = Arrays.copyOf(c, c.length * 2);
                v[4 * k] = (float) q[0];
                v[4 * k + 1] = (float) q[1];
                v[4 * k + 2] = (float) q[2];
                v[4 * k + 3] = (float) q[3];
                c[k] = (int) Math.round(q[4]) << 24 | (int) Math.round(q[5]) << 16 | (int) Math.round(q[6]) << 8 | (int) Math.round(q[7]);
                k++;
                x0 = Math.min(x0, q[0]);
                y0 = Math.min(y0, q[1]);
                x1 = Math.max(x1, q[0]);
                y1 = Math.max(y1, q[1]);
            }

            /** Сазерленд — Ходжмен по полуплоскости A·x + B·y + D ≥ 0 (цвет и uv — по прямой). */
            private static double[][] clip(double[][] p, double[] cut) {
                List<double[]> out = new ArrayList<>(p.length + 2);
                for (int i = 0; i < p.length; i++) {
                    double[] a = p[i], b = p[(i + 1) % p.length];
                    double da = cut[0] * a[0] + cut[1] * a[1] + cut[2], db = cut[0] * b[0] + cut[1] * b[1] + cut[2];
                    if (da >= 0) out.add(a);
                    if (da >= 0 != db >= 0) {
                        double t = da / (da - db);
                        double[] q = new double[8];
                        for (int j = 0; j < 8; j++) q[j] = a[j] + (b[j] - a[j]) * t;
                        out.add(q);
                    }
                }
                return out.toArray(new double[0][]);
            }

            void emit(int tex) {
                if (k == 0) return;
                if (capture != null) { // голограмма в мире: треугольники в плоскости холста (Panels.world)
                    capture.add(new Part(tex, Arrays.copyOf(v, 4 * k), Arrays.copyOf(c, k), k));
                    return;
                }
                emitted++;
                if (Gfx.g == null) {
                    if (Soft.image != null) Soft.draw(v, c, k, tex != 0 ? textures.get(tex) : null);
                    return;
                }
                TextureSetup ts = tex != 0 ? setup(tex) : null;
                if (tex != 0 && ts == null) return; // картинки ещё нет
                int bx = (int) Math.floor(x0), by = (int) Math.floor(y0);
                ScreenRectangle bounds = new ScreenRectangle(bx, by, Math.max(1, (int) Math.ceil(x1) - bx), Math.max(1, (int) Math.ceil(y1) - by));
                Gfx.add(new Mesh(ts != null ? GuiPipeline.TEXTURED : GuiPipeline.DEFAULT, ts != null ? ts : TextureSetup.noTexture(),
                    Arrays.copyOf(v, 4 * k), Arrays.copyOf(c, k), null, bounds));
            }
        }
    }
}
