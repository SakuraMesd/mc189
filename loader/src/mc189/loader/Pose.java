package mc189.loader;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.lwjgl.BufferUtils;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.charset.Charset;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Позы «Хамелеона» (docs/CHAMELEON-MODE.md): зажал X — круглое меню (PoseWheel), повёл мышью, отпустил X или кликнул.
 * Клиент → сервер MC189|PoseC: u8 поза (0 — обычная), f32 поворот; сервер → всем MC189|Pose {name, pose, yaw}.
 * В позе тело не крутится за взглядом (поворот — когда игрок идёт); части тела ставит Mc189Pose.angles, всё тело —
 * transform (из Scale.pre, после роста).
 */
public final class Pose {
    public static final String[] NAMES = {"Обычная", "Столб", "Звезда", "Лёжа", "Калачик"};
    /** углы частей (x, y, z): голова, тело, правая рука, левая рука, правая нога, левая нога */
    public static final float[][][] ANGLES = {
        null,
        {{0, 0, 0}, {0, 0, 0}, {0, 0, 0}, {0, 0, 0}, {0, 0, 0}, {0, 0, 0}},
        {{0, 0, 0}, {0, 0, 0}, {0, 0, 2.2f}, {0, 0, -2.2f}, {0, 0, 0.35f}, {0, 0, -0.35f}},
        {{0, 0, 0}, {0, 0, 0}, {0, 0, 0}, {0, 0, 0}, {0, 0, 0}, {0, 0, 0}},
        {{0, 0, 0}, {0, 0, 0}, {0, 0, 0}, {0, 0, 0}, {0, 0, 0}, {0, 0, 0}},
    };
    static final float[][] STAND = {{0, 0, 0}, {0, 0, 0}, {-5, 2, 0}, {5, 2, 0}, {-1.9f, 12, 0}, {1.9f, 12, 0}};
    /** калачик — сплошной брусок 8×12×12 (растянут в куб): спереди ноги, в середине туловище, сзади руки */
    static final float[][] CUBE = {{0, 22, 0}, {0, 12, 0}, {-1, 14, 4}, {1, 14, 4}, {-2, 12, -4}, {2, 12, -4}};
    public static final int CURL = 4;

    /** Точки поворота частей (пиксели модели). */
    public static float[][] place(int pose) {
        return pose == CURL ? CUBE : STAND;
    }
    /** всё тело: сдвиг x, y (вниз), z (к спине) в блоках обычного роста и наклон вокруг x, градусы */
    static final float[][] BODY = {null, {0, 0, 0, 0}, {0, 0, 0, 0}, {0, -0.2f, -0.94f, -90}, {0, 0, 0, 0}};
    /** какая часть роста остаётся (глаза, рамка тела) */
    static final float[] TALL = {1, 1, 1, 0.35f, 0.45f};
    static final Charset UTF8 = Charset.forName("UTF-8");

    public static final class P {
        public volatile int pose;
        public volatile float yaw;
    }

    static final Map<String, P> byName = new ConcurrentHashMap<String, P>();
    static boolean wasMoving;

    /** Поза игрока; null — обычная. */
    public static P of(String name) {
        return byName.isEmpty() || name == null ? null : byName.get(name.toLowerCase(Locale.ROOT));
    }

    static int local() {
        P p = Scale.local == null ? null : of(Scale.name(Scale.local));
        return p == null ? 0 : p.pose;
    }

    static void onPayload(byte[] d) {
        try {
            JsonObject o = new JsonParser().parse(new String(d, UTF8)).getAsJsonObject();
            set(o.get("name").getAsString(), o.get("pose").getAsInt(), o.get("yaw").getAsFloat());
        } catch (Throwable t) {
            System.err.println("[pose] " + t);
        }
    }

    static void set(String name, int pose, float yaw) {
        String k = name.toLowerCase(Locale.ROOT);
        if (pose <= 0 || pose >= NAMES.length) {
            byName.remove(k);
            return;
        }
        P p = new P();
        p.pose = pose;
        p.yaw = yaw;
        byName.put(k, p);
    }

    static void reset() {
        byName.clear();
    }

    /** Часть роста своего игрока в его позе. */
    public static float tall() {
        return TALL[local()];
    }

    /** Всё тело в позе (матрица OpenGL: у ног игрока, рост уже учтён, y вниз, лицо к −z). */
    static void transform(int pose) {
        float[] b = BODY[pose];
        if (b == null) return;
        GL11.glTranslatef(b[0], b[1], b[2]);
        GL11.glRotatef(b[3], 1, 0, 0);
        if (pose == CURL) GL11.glScalef(1.8f, 1.2f, 1.2f); // брусок 8×12×12 → куб
    }

    // ---------- свой игрок ----------

    static Field fX, fZ, fPx, fPz, fYaw;

    static float yaw() throws Exception {
        if (fYaw == null) {
            Class<?> pk = Class.forName("pk", true, Items.cl());
            fX = pk.getField("s");
            fZ = pk.getField("u");
            fPx = pk.getField("p");
            fPz = pk.getField("r");
            fYaw = pk.getField("y");
        }
        return fYaw.getFloat(Scale.local);
    }

    /** Каждый кадр: пошёл — тело поворачивается за взглядом; встал — сказать всем, куда смотрит тело. */
    static void pump() {
        if (byName.isEmpty()) return;
        if (!Arena.on) {
            reset();
            return;
        }
        try {
            P p = Scale.local == null ? null : of(Scale.name(Scale.local));
            if (p == null) {
                wasMoving = false;
                return;
            }
            float y = yaw();
            double dx = fX.getDouble(Scale.local) - fPx.getDouble(Scale.local), dz = fZ.getDouble(Scale.local) - fPz.getDouble(Scale.local);
            boolean moving = dx * dx + dz * dz > 1e-4;
            if (moving) p.yaw = y;
            else if (wasMoving) send(p.pose, p.yaw);
            wasMoving = moving;
        } catch (Throwable ignored) {
        }
    }

    /** Выбрали позу в меню: ту же ещё раз — встать обычно. */
    static void choose(int pose) {
        if (Scale.local == null) return;
        try {
            int next = pose == local() ? 0 : pose;
            float y = yaw();
            set(Scale.name(Scale.local), next, y);
            send(next, y);
        } catch (Throwable t) {
            System.err.println("[pose] " + t);
        }
    }

    static void send(int pose, float yaw) {
        try {
            Object hnd = Tall.session == null ? null : Tall.session.get();
            if (hnd != null) Tall.sendBytes(hnd, "MC189|PoseC", ByteBuffer.allocate(5).put((byte) pose).putFloat(yaw).array());
        } catch (Throwable t) {
            System.err.println("[pose] отправка: " + t);
        }
    }

    /** X в игре (Screens.tick): открыть меню — только в мини-игре. */
    static void openByKey() {
        if (Arena.on) Screens.open(new PoseWheel());
    }

    // ---------- фигурка в меню ----------

    /** Игрок в позе: cx, cy — ноги (единицы интерфейса), k — единиц в блоке роста. */
    static void figure(double cx, double cy, double k, int pose, int tex) {
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        FloatBuffer pm = BufferUtils.createFloatBuffer(16); // своя глубина — как у модели в раскраске
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, pm);
        pm.put(10, -1f / 2500f);
        pm.put(14, 0f);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadMatrix(pm);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glTranslated(cx, cy, 300);
        GL11.glScaled(k, k, k);
        GL11.glRotatef(-22, 1, 0, 0);
        GL11.glRotatef(180 + (pose == 3 ? 65 : 28), 0, 1, 0);
        transform(pose);
        GL11.glScalef(0.9375f, 0.9375f, 0.9375f);
        GL11.glTranslatef(0, -1.5078125f, 0);
        GL11.glScalef(0.0625f, 0.0625f, 0.0625f);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthFunc(GL11.GL_LEQUAL);
        GL11.glDepthMask(true);
        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glDisable(GL11.GL_CULL_FACE);
        float[][] at = place(pose);
        for (int i = pose == CURL ? 1 : 0; i < 6; i++) { // у калачика голова внутри
            float[] a = ANGLES[pose][i];
            GL11.glPushMatrix();
            GL11.glTranslatef(at[i][0], at[i][1], at[i][2]);
            GL11.glRotated(Math.toDegrees(a[2]), 0, 0, 1);
            GL11.glRotated(Math.toDegrees(a[1]), 0, 1, 0);
            GL11.glRotated(Math.toDegrees(a[0]), 1, 0, 0);
            int[] b = Paint.BOX[i], c = Cam.CORNER[i];
            int[][] f = Paint.faces(b);
            float x0 = c[0], y0 = c[1], z0 = c[2], x1 = x0 + b[2], y1 = y0 + b[3], z1 = z0 + b[4];
            GL11.glBegin(GL11.GL_QUADS);
            GL11.glColor3f(0.85f, 0.85f, 0.85f);
            Paint.quad(f[3], x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0);
            Paint.quad(f[5], x1, y0, z1, x0, y0, z1, x0, y1, z1, x1, y1, z1);
            GL11.glColor3f(0.65f, 0.65f, 0.65f);
            Paint.quad(f[2], x0, y0, z1, x0, y0, z0, x0, y1, z0, x0, y1, z1);
            Paint.quad(f[4], x1, y0, z0, x1, y0, z1, x1, y1, z1, x1, y1, z0);
            GL11.glColor3f(1, 1, 1);
            Paint.quad(f[0], x0, y0, z1, x1, y0, z1, x1, y0, z0, x0, y0, z0);
            GL11.glColor3f(0.5f, 0.5f, 0.5f);
            Paint.quad(f[1], x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0);
            GL11.glEnd();
            GL11.glPopMatrix();
        }
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopAttrib();
    }

    private Pose() {}
}

/** Круглое меню поз: пока держат X. Куда от середины отведена мышь — та поза; отпустил X или кликнул — выбрал. */
final class PoseWheel implements Window {
    int w = 1, h = 1, sc = 2;
    /** наведено: 1..4, 0 — ничего */
    int hover;
    boolean done;

    public String id() {
        return "pose";
    }

    public void size(int w, int h) {
        this.w = w;
        this.h = h;
        sc = Ui.windowScale(h);
    }

    /** Поза в сторону точки экрана: вверх — 1, вправо — 2, вниз — 3, влево — 4; у самой середины — 0. */
    int at(int px, int py) {
        double dx = px - w / 2.0, dy = py - h / 2.0;
        if (Math.hypot(dx, dy) < 12 * sc) return 0;
        double deg = Math.toDegrees(Math.atan2(dx, -dy));
        return (int) (((deg + 360 + 45) % 360) / 90) + 1;
    }

    static void ring(double cx, double cy, double r0, double r1, double from, double to, int argb) {
        Ui.color(argb);
        GL11.glBegin(GL11.GL_TRIANGLE_STRIP);
        for (int i = 0; i <= 24; i++) {
            double a = Math.toRadians(from + (to - from) * i / 24);
            GL11.glVertex2d(cx + Math.sin(a) * r0, cy - Math.cos(a) * r0);
            GL11.glVertex2d(cx + Math.sin(a) * r1, cy - Math.cos(a) * r1);
        }
        GL11.glEnd();
    }

    public void draw(int pmx, int pmy, float pt) {
        hover = at(pmx, pmy);
        if (!Screens.headless && !Keyboard.isKeyDown(Keyboard.KEY_X)) { // отпустил — выбрал то, на что навёл
            finish();
            return;
        }
        GL11.glPushMatrix();
        try {
            Object fr = Screens.font();
            Paint p = Paint.INSTANCE;
            p.ensureCanvas();
            p.upload();
            GL11.glScalef(sc, sc, 1);
            double W = w / (double) sc, H = h / (double) sc, cx = W / 2, cy = H / 2;
            double R = Math.min(W, H) * 0.42, r = R * 0.36, mid = (R + r) / 2;
            int now = Pose.local();
            for (int i = 1; i <= 4; i++) {
                double a = (i - 1) * 90;
                boolean on = i == hover;
                Ui.flat();
                GL11.glDisable(GL11.GL_CULL_FACE);
                ring(cx, cy, r, on ? R + 5 : R, a - 44, a + 44, on ? 0xE03F63E8 : 0xB0141826);
                ring(cx, cy, r - 3, r - 1, a - 44, a + 44, i == now ? 0xFFFFD060 : on ? 0xFFFFFFFF : 0x60FFFFFF);
            }
            for (int i = 1; i <= 4; i++) {
                double a = Math.toRadians((i - 1) * 90), x = cx + Math.sin(a) * mid, y = cy - Math.cos(a) * mid;
                double k = (R - r) * 0.4, foot = i == 3 ? k * 0.1 : i == 4 ? k * 0.5 : k * 0.85;
                Pose.figure(x, y + foot - 4, k, i, p.tex);
                Ui.flat();
                String t = Pose.NAMES[i];
                Ui.text(fr, t, x - Ui.width(fr, t) / 2.0, y + (R - r) * 0.36, i == hover ? 0xFFFFFF : 0xC8D0E0);
            }
            String t = hover == 0 ? "Поза" : hover == now ? "Встать" : Pose.NAMES[hover];
            Ui.text(fr, t, cx - Ui.width(fr, t) / 2.0, cy - 4, hover == 0 ? 0xC8D0E0 : 0xFFFFFF);
        } catch (Throwable t) {
            System.err.println("[pose] меню: " + t);
        }
        GL11.glPopMatrix();
    }

    void finish() {
        if (done) return;
        done = true;
        if (hover > 0) Pose.choose(hover);
        Screens.close(this);
    }

    public void click(int px, int py, int btn) {
        hover = btn == 0 ? at(px, py) : 0;
        finish();
    }

    public void drag(int px, int py) {}

    public void release(int px, int py) {}

    public void wheel(int px, int py, int d) {}

    public void key(char c, int code) {
        if (code == Keyboard.KEY_ESCAPE) {
            hover = 0;
            finish();
        }
    }

    public void close() {}
}
