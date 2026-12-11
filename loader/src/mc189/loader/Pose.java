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
 * Игрок остановился у стены — фигура ровно по сетке блоков и вплотную к ней (fit, Mc189Pose.settle), C→S точное место.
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
    /** туловище, руки и ноги — на 2 пикселя к спине: сзади всё вровень с затылком и касается стены (пола) целиком */
    static final float[][] STAND = {{0, 0, 0}, {0, 0, 2}, {-5, 2, 2}, {5, 2, 2}, {-1.9f, 12, 2}, {1.9f, 12, 2}};
    /** то же, вровень с лицом — когда стена спереди */
    static final float[][] FRONT = {{0, 0, 0}, {0, 0, -2}, {-5, 2, -2}, {5, 2, -2}, {-1.9f, 12, -2}, {1.9f, 12, -2}};
    /** половина ширины и толщины фигуры в позе (пиксели модели, вдоль её осей): до чего достают части тела */
    public static final double[][] HALF = {null, {8, 4}, {13.7, 4}, {8, 16}, {7.2, 7.2}};
    /** высота фигуры (пиксели модели) */
    public static final double[] HIGH = {0, 32, 32, 8, 14.4};
    /** пиксель модели в блоках при росте 1 */
    public static final double PX = 0.9375 / 16;
    /** калачик — сплошной брусок 8×12×12 (растянут в куб): спереди ноги, в середине туловище, сзади руки */
    static final float[][] CUBE = {{0, 22, 0}, {0, 12, 0}, {-1, 14, 4}, {1, 14, 4}, {-2, 12, -4}, {2, 12, -4}};
    public static final int CURL = 4;

    /** Точки поворота частей (пиксели модели). */
    public static float[][] place(int pose, boolean front) {
        return pose == CURL ? CUBE : front ? FRONT : STAND;
    }
    /** всё тело: сдвиг x, y (вниз), z (к спине) в блоках обычного роста и наклон вокруг x, градусы */
    static final float[][] BODY = {null, {0, 0.0073f, 0, 0}, {0, 0.0073f, 0, 0}, {0, -0.2364f, -0.9448f, -90}, {0, 0.0088f, 0, 0}};
    /** какая часть роста остаётся (глаза, рамка тела) */
    static final float[] TALL = {1, 1, 1, 0.35f, 0.47f};
    static final Charset UTF8 = Charset.forName("UTF-8");

    public static final class P {
        public volatile int pose;
        public volatile float yaw;
        /** где игрок встал точно (NaN — идёт или неизвестно): в сети места округлены до 1/32 блока */
        public volatile double x = Double.NaN, z;
        /** стена перед лицом: части тела вровень с лицом */
        public volatile boolean front;
    }

    static final Map<String, P> byName = new ConcurrentHashMap<String, P>();

    /** Свой игрок сейчас прячется (идёт раунд). */
    public static boolean hider() {
        return Paint.allowed;
    }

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
            String n = o.get("name").getAsString();
            int pose = o.get("pose").getAsInt();
            // свою позу знаем сами и точнее; с сервера — только «встать»
            if (pose > 0 && Scale.local != null && n.equalsIgnoreCase(Scale.name(Scale.local))) return;
            P p = make(pose, o.get("yaw").getAsFloat());
            if (p != null && o.has("x") && o.has("z")) {
                p.z = o.get("z").getAsDouble();
                p.x = o.get("x").getAsDouble();
            }
            if (p != null) p.front = o.has("front") && o.get("front").getAsBoolean();
            put(n, p);
        } catch (Throwable t) {
            System.err.println("[pose] " + t);
        }
    }

    static P make(int pose, float yaw) {
        if (pose <= 0 || pose >= NAMES.length) return null;
        P p = new P();
        p.pose = pose;
        p.yaw = yaw;
        return p;
    }

    static void put(String name, P p) {
        String k = name.toLowerCase(Locale.ROOT);
        if (p == null) byName.remove(k);
        else byName.put(k, p);
    }

    static void set(String name, int pose, float yaw) {
        put(name, make(pose, yaw));
    }

    // ---------- фигура вплотную к блокам ----------

    /** насколько притянуть к стене, до которой осталось чуть-чуть (блоков); дальше чем на MOVE не двигаем */
    static final double PULL = 0.12, MOVE = 0.4, GAP = 0.001;

    /**
     * Куда сдвинуть фигуру с половинами размера hx, hz, чтобы она стояла у стен вплотную и ни в одну не заходила.
     * walls — коробки {x0, z0, x1, z1}; small — половина тела, которым игрок стоит сейчас (оно точно свободно).
     * Ответ {x, z, стены: 1 — к −x, 2 — к +x, 4 — к −z, 8 — к +z}; null — не помещается.
     */
    public static double[] fit(java.util.List<double[]> walls, double x, double z, double hx, double hz, double small) {
        for (int order = 0; order < 2; order++) {
            double[] at = {x, z}, half = {hx, hz};
            int touch = 0;
            boolean ok = true;
            for (int step = 0; step < 2 && ok; step++) {
                int a = order == 0 ? step : 1 - step, o = 1 - a; // ось и поперёк неё
                double wide = step == 0 ? small : half[o];
                double lo = Double.NEGATIVE_INFINITY, hi = Double.POSITIVE_INFINITY;
                for (double[] w : walls) {
                    if (w[o + 2] <= at[o] - wide + 1e-6 || w[o] >= at[o] + wide - 1e-6) continue;
                    if ((w[a] + w[a + 2]) / 2 > at[a]) hi = Math.min(hi, w[a]);
                    else lo = Math.max(lo, w[a + 2]);
                }
                double min = lo + half[a] + GAP, max = hi - half[a] - GAP, v = at[a];
                if (min > max) {
                    ok = false;
                    break;
                }
                // стоит наискось — углы фигуры достают дальше: тогда тоже выровнять
                double pull = Math.max(PULL, Math.hypot(hx, hz) - half[a]);
                double dl = v - min, dr = max - v;
                if (dl < pull && dl <= dr) {
                    v = min;
                    touch |= a == 0 ? 1 : 4;
                } else if (dr < pull) {
                    v = max;
                    touch |= a == 0 ? 2 : 8;
                }
                at[a] = v;
            }
            if (!ok || Math.hypot(at[0] - x, at[1] - z) > MOVE) continue;
            for (double[] w : walls)
                if (w[2] > at[0] - hx + 1e-6 && w[0] < at[0] + hx - 1e-6 && w[3] > at[1] - hz + 1e-6 && w[1] < at[1] + hz - 1e-6) ok = false;
            if (ok) return new double[] {at[0], at[1], touch};
        }
        return null;
    }

    /** Из Mc189Pose.start — для игрока, которого сейчас рисуют: сдвиг в точное место, приседание (поднять обратно). */
    public static float sx, sz, up;
    public static boolean crouch;

    /** Перед позой (из Scale.pre, рост s учтён): сдвиг по миру — в осях повёрнутого тела. */
    static void shift(float yaw, float s) {
        if (sx == 0 && sz == 0 && up == 0) return;
        double a = Math.toRadians(180 - yaw), c = Math.cos(a), n = Math.sin(a);
        GL11.glTranslated(-(c * sx - n * sz) / s, -up / s, (n * sx + c * sz) / s);
    }

    /** После позы: игра опускает модель присевшего — в позе не надо. */
    static void uncrouch() {
        if (crouch) GL11.glTranslatef(0, -0.1875f, 0);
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

    static Field fYaw;
    static java.lang.reflect.Method mSettle;
    static boolean warned;

    static float yaw() throws Exception {
        if (fYaw == null) {
            Class<?> pk = Class.forName("pk", true, Items.cl());
            fYaw = pk.getField("y");
        }
        return fYaw.getFloat(Scale.local);
    }

    /** Каждый кадр: пошёл — тело поворачивается за взглядом; встал — вплотную к стенам, сказать всем (Mc189Pose.settle). */
    static void pump() {
        if (keysHeld && !(Screens.current instanceof PoseWheel)) {
            keysHeld = false;
            keys("keysEnd");
        }
        if (byName.isEmpty()) return;
        if (!Arena.on) {
            reset();
            return;
        }
        try {
            if (mSettle == null) mSettle = Class.forName("Mc189Pose", true, Items.cl()).getMethod("settle");
            mSettle.invoke(null);
        } catch (Throwable t) {
            if (!warned) System.err.println("[pose] вплотную: " + (t.getCause() == null ? t : t.getCause()));
            warned = true;
        }
    }

    /** Выбрали позу в меню: ту же ещё раз — встать обычно. */
    static void choose(int pose) {
        if (Scale.local == null) return;
        try {
            int next = pose == local() ? 0 : pose;
            float y = yaw();
            set(Scale.name(Scale.local), next, y);
            send(next, y, Double.NaN, 0, false);
        } catch (Throwable t) {
            System.err.println("[pose] " + t);
        }
    }

    /** x — NaN: место неизвестно (идёт). */
    public static void send(int pose, float yaw, double x, double z, boolean front) {
        try {
            Object hnd = Tall.session == null ? null : Tall.session.get();
            if (hnd != null) Tall.sendBytes(hnd, "MC189|PoseC", Double.isNaN(x)
                    ? ByteBuffer.allocate(5).put((byte) pose).putFloat(yaw).array()
                    : ByteBuffer.allocate(22).put((byte) pose).putFloat(yaw).putDouble(x).putDouble(z).put((byte) (front ? 1 : 0)).array());
        } catch (Throwable t) {
            System.err.println("[pose] отправка: " + t);
        }
    }

    /** X в игре (Screens.tick): открыть меню — только в мини-игре. */
    static void openByKey() {
        if (!Arena.on) return;
        Screens.open(new PoseWheel());
        keys();
    }

    /** Меню поз открыто: бег, прыжок и присед — по клавишам, как без окна (игра при окне их отпускает). */
    static void keys() {
        if (Screens.headless) return;
        keysHeld = true;
        keys("keys");
    }

    static boolean keysHeld;

    static void keys(String what) {
        try {
            Class.forName("Mc189Pose", true, Items.cl()).getMethod(what).invoke(null);
        } catch (Throwable t) {
            if (!warned) System.err.println("[pose] клавиши: " + t);
            warned = true;
        }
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
        float[][] at = place(pose, false);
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
        ring(cx, cy, r0, r1, from, to, argb, argb);
    }

    /** Кусок кольца с переливом: in — цвет у середины, out — у края. */
    static void ring(double cx, double cy, double r0, double r1, double from, double to, int in, int out) {
        GL11.glShadeModel(GL11.GL_SMOOTH);
        GL11.glBegin(GL11.GL_TRIANGLE_STRIP);
        for (int i = 0; i <= 32; i++) {
            double a = Math.toRadians(from + (to - from) * i / 32);
            Ui.color(in);
            GL11.glVertex2d(cx + Math.sin(a) * r0, cy - Math.cos(a) * r0);
            Ui.color(out);
            GL11.glVertex2d(cx + Math.sin(a) * r1, cy - Math.cos(a) * r1);
        }
        GL11.glEnd();
        GL11.glShadeModel(GL11.GL_FLAT);
    }

    long openedAt = System.currentTimeMillis();
    /** плавное выделение секторов */
    final double[] lit = new double[5];
    long lastFrame;

    public void draw(int pmx, int pmy, float pt) {
        hover = at(pmx, pmy);
        if (!Screens.headless && !Keyboard.isKeyDown(Keyboard.KEY_X)) { // отпустил — выбрал то, на что навёл
            finish();
            return;
        }
        Pose.keys();
        GL11.glPushMatrix();
        try {
            Object fr = Screens.font();
            Paint p = Paint.INSTANCE;
            p.ensureCanvas();
            p.upload();
            GL11.glScalef(sc, sc, 1);
            double W = w / (double) sc, H = h / (double) sc, cx = W / 2, cy = H / 2;
            long ms = System.currentTimeMillis();
            double dt = lastFrame == 0 ? 0 : Math.min(0.1, (ms - lastFrame) / 1000.0), open = Screens.headless ? 1 : Notices.ease((ms - openedAt) / 180.0);
            lastFrame = ms;
            double R = Math.min(W, H) * 0.42 * (0.8 + 0.2 * open), r = R * 0.36, mid = (R + r) / 2;
            int now = Pose.local();
            Ui.flat();
            GL11.glDisable(GL11.GL_CULL_FACE);
            ring(cx, cy, r - 6, R + 12, 0, 360, Look.a(0x02040F, 0.55 * open), Look.a(0x02040F, 0));
            for (int i = 1; i <= 4; i++) {
                lit[i] += ((i == hover ? 1 : 0) - lit[i]) * (Screens.headless ? 1 : Math.min(1, dt * 16));
                double a = (i - 1) * 90, k = lit[i], out = R + 5 * k;
                boolean cur = i == now;
                ring(cx, cy, r, out + 2, a - 44, a + 44, Look.a(Look.DARK, 0.9 * open)); // тёмный край
                ring(cx, cy, r + 1, out, a - 43.4, a + 43.4, Look.a(Look.mix(Look.BOT, 0x1D46D8, k), (0.86 + 0.1 * k) * open), Look.a(Look.mix(Look.TOP, 0x3F9BFF, k), (0.86 + 0.1 * k) * open));
                ring(cx, cy, out - 2, out, a - 43.4, a + 43.4, Look.a(Look.mix(Look.EDGE, 0xC8F0FF, k), open));
                ring(cx, cy, r + 1, r + 3, a - 43.4, a + 43.4, Look.a(cur ? Look.GOLD : Look.mix(Look.EDGE, 0xC8F0FF, k), (cur ? 1 : 0.55 + 0.45 * k) * open));
            }
            // середина
            ring(cx, cy, 0, r - 2, 0, 360, Look.a(Look.TOP, 0.92 * open), Look.a(Look.BOT, 0.92 * open));
            ring(cx, cy, r - 4, r - 2, 0, 360, Look.a(Look.EDGE, 0.8 * open));
            for (int i = 1; i <= 4; i++) {
                double a = Math.toRadians((i - 1) * 90), far = mid + 2 * lit[i], x = cx + Math.sin(a) * far, y = cy - Math.cos(a) * far;
                double k = (R - r) * (0.4 + 0.04 * lit[i]), foot = i == 3 ? k * 0.1 : i == 4 ? k * 0.5 : k * 0.85;
                Pose.figure(x, y + foot - 6, k, i, p.tex);
                Ui.flat();
                Look.center(fr, Pose.NAMES[i], x, y + (R - r) * 0.34, i == now ? Look.GOLD : i == hover ? 0xFFFFFF : Look.SOFT, open);
            }
            String t = hover == 0 ? "Поза" : hover == now ? "Встать" : Pose.NAMES[hover];
            GL11.glPushMatrix();
            GL11.glTranslated(cx, cy - 5, 0);
            GL11.glScaled(1.35, 1.35, 1);
            Look.center(fr, t, 0, -4, hover == 0 ? Look.SOFT : 0xFFFFFF, open);
            GL11.glPopMatrix();
            Look.center(fr, hover == 0 ? "наведи мышь" : "отпусти X", cx, cy + 6, Look.DIM, open);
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
