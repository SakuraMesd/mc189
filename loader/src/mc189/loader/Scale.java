package mc189.loader;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Рост игроков («Хамелеон»: прячущиеся ростом в полблока, docs/CHAMELEON-MODE.md). Сервер: MC189|Scale
 * {"name", "scale"} (1 — обычный). Вшито: RenderPlayer.preRenderCallback (bln.a(bet,F)) — модель меньше;
 * EntityPlayer.getEyeHeight (wn.aS) — глаза ниже у себя; каждый кадр — размер тела своего игрока (Entity.setSize).
 */
public final class Scale {
    static final Map<String, Float> byName = new ConcurrentHashMap<String, Float>();
    static volatile Object local;
    static volatile float localScale = 1f;
    static final int[][] SIDE = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    static Object appliedTo;
    static float applied = 1f, appliedTall = 1f, appliedWide = 0.6f;
    static Method mName, mSetSize;
    static Field fPlayer;
    static Method mMc;
    static boolean broken;
    public static volatile boolean hookRender, hookEye, hookPush, hookShadow, hookDrawn;
    /** сколько раз вшита ближняя граница обзора; камера; качание */
    public static volatile int hookNear;
    public static volatile boolean hookOrient, hookBob;
    static Field fShadow, fX, fY, fZ, fWorld;
    static Method mSetPos, mColliding;
    static java.lang.reflect.Constructor<?> kBox;

    static void onPayload(byte[] d) {
        try {
            JsonObject o = new JsonParser().parse(new String(d, Charset.forName("UTF-8"))).getAsJsonObject();
            String n = o.get("name").getAsString().toLowerCase(Locale.ROOT);
            float s = o.get("scale").getAsFloat();
            if (!(s > 0.05f) || s > 4f) return;
            if (Math.abs(s - 1f) < 0.001f) byName.remove(n);
            else byName.put(n, s);
        } catch (Throwable t) {
            System.err.println("[scale] " + t);
        }
    }

    static void reset() {
        byName.clear();
    }

    static String name(Object player) {
        try {
            if (mName == null) mName = Class.forName("wn", true, Items.cl()).getMethod("e_");
            return ((String) mName.invoke(player)).toLowerCase(Locale.ROOT);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Вшито в начало RenderPlayer.preRenderCallback: уменьшить модель (вокруг ног — сюда уже перенесено). */
    public static void pre(Object player) {
        if (!byName.isEmpty()) {
            String n = name(player);
            Float s = n == null ? null : byName.get(n);
            if (s != null) GL11.glScalef(s, s, s);
        }
        if (!Pose.byName.isEmpty()) {
            Pose.P q = Pose.of(name(player));
            if (q != null) {
                Float s = byName.get(name(player));
                Pose.shift(q.yaw, s == null ? 1f : s);
                Pose.transform(q.pose);
                Pose.uncrouch();
            }
        }
        if (Cam.paint && player == local) Cam.body(); // раскраска: где на экране свой игрок
    }

    /** Рост своего игрока (камера — Mc189Cam). */
    public static float localScale() {
        return localScale;
    }

    /** Вшито перед gluPerspective: ближняя граница обзора 0,05 — у маленького игрока меньше (видел сквозь блоки). */
    public static float near(float v) {
        return localScale < 1f ? v * Math.max(0.2f, localScale) : v;
    }

    /** Вшито в EntityRenderer.setupViewBobbing: качание шага уводит камеру маленького в соседний блок — не качать. */
    public static boolean noBob() {
        return localScale < 1f || Cam.paint;
    }

    /** Вшито в начало EntityPlayerSP.pushOutOfBlocks: маленького не выталкивать из щелей ниже обычного роста. */
    public static boolean noPush(Object player) {
        return player == local && (localScale < 1f || Pose.local() != 0);
    }

    /** Вшито в начало RenderPlayer.doRender: тень по росту (Render.shadowSize = 0,5 × рост). */
    public static void shadow(Object renderer, Object player) {
        try {
            if (fShadow == null) {
                fShadow = Class.forName("biv", true, Items.cl()).getDeclaredField("c");
                fShadow.setAccessible(true);
                hookShadow = true;
            }
            Float s = byName.isEmpty() ? null : byName.get(name(player));
            fShadow.setFloat(renderer, Arena.on ? 0f : s == null ? 0.5f : 0.5f * s); // в мини-игре тени выдают — без них
        } catch (Throwable t) {
            // нет поля — тень как есть
        }
    }

    /** Вшито в конец EntityPlayer.getEyeHeight: у своего маленького игрока глаза ниже. */
    public static float eye(float v, Object player) {
        return player == local ? v * localScale * appliedTall : v;
    }

    /** Каждый кадр: свой игрок и размер его тела (столкновения: пролезть в щель в полблока). */
    static void pump() {
        if (broken) return;
        try {
            if (mMc == null) {
                Class<?> ave = Class.forName("ave", true, Items.cl());
                mMc = ave.getMethod("A");
                fPlayer = ave.getField("h");
                Class<?> pk = Class.forName("pk", true, Items.cl());
                mSetSize = pk.getDeclaredMethod("a", float.class, float.class);
                mSetSize.setAccessible(true);
                mSetPos = pk.getMethod("b", double.class, double.class, double.class);
                fX = pk.getField("s");
                fY = pk.getField("t");
                fZ = pk.getField("u");
                fWorld = pk.getField("o");
                Class<?> adm = Class.forName("adm", true, Items.cl());
                Class<?> aug = Class.forName("aug", true, Items.cl());
                mColliding = adm.getMethod("a", pk, aug);
                kBox = aug.getConstructor(double.class, double.class, double.class, double.class, double.class, double.class);
            }
            Object p = fPlayer.get(mMc.invoke(null));
            local = p;
            if (p == null) return;
            String n = name(p);
            Float s = n == null ? null : byName.get(n);
            float want = s == null ? 1f : s;
            localScale = want;
            float tall = Pose.tall();
            // в позе тело уже: чуть тоньше самой тонкой стороны фигуры (головы) — тогда, пойдя, никогда не окажется в стене (вширь до частей тела — Mc189Pose.settle)
            float wide = Pose.local() == 0 ? 0.6f : 0.46f;
            if (p != appliedTo || want != applied || tall != appliedTall || wide != appliedWide) {
                float w = wide * want, h = 1.8f * want * tall;
                double x = fX.getDouble(p), y = fY.getDouble(p), z = fZ.getDouble(p);
                if (p == appliedTo) {
                    boolean grow = want > applied || tall > appliedTall || wide > appliedWide;
                    // вырасти — только если есть место (иначе застрянет в потолке или стене); ждём, пока выйдет
                    // рамку игра строит заново от середины: у самой стены из-за округления она заходила в неё на
                    // миллиардную долю — а такую стену игра уже не держит, проходишь насквозь
                    // у самой стены — отступить от неё на то, на сколько раздался
                    double d = Math.max(0, w - appliedWide * applied) / 2 + 0.002;
                    boolean room = false;
                    for (int i = 0; i < SIDE.length && !room; i++) {
                        double bx = x + SIDE[i][0] * d, bz = z + SIDE[i][1] * d;
                        Object box = kBox.newInstance(bx - w / 2, y, bz - w / 2, bx + w / 2, y + h, bz + w / 2);
                        if (!((java.util.List<?>) mColliding.invoke(fWorld.get(p), p, box)).isEmpty()) continue;
                        room = true;
                        x = bx;
                        z = bz;
                    }
                    if (!room && grow) return;
                }
                mSetSize.invoke(p, w, h);
                mSetPos.invoke(p, x, y, z); // рамка — вокруг ног (setSize двигает её от угла)
                appliedTo = p;
                applied = want;
                appliedTall = tall;
                appliedWide = wide;
            }
        } catch (Throwable t) {
            broken = true;
            System.err.println("[scale] выключено: " + t);
        }
    }
}
