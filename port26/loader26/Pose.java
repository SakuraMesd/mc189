package honoka.loader26;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.PoseStack;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix4f;

/**
 * Позы «Хамелеона» (перенос mc189.loader.Pose и src-mc/Mc189Pose 1.8.9, docs/CHAMELEON-MODE.md).
 * Клиент → сервер honoka:posec: u8 поза (0 — обычная), f32 поворот [, f64 x, f64 z, u8 стена спереди];
 * сервер → всем honoka:pose {name, pose, yaw, front, x, z}. Игрок остановился у стены — фигура ровно по сетке блоков и
 * вплотную к ней (fit, settle), на сервер — точное место. В позе тело не крутится за взглядом (поворот — когда идёт);
 * части тела ставит angles (конец PlayerModel.setupAnim), всё тело — body (начало AvatarRenderer.scale, после роста).
 * Круглое меню поз — пакет W2-cham-ui (вызов choose).
 */
final class Pose {
    private Pose() {}

    static final String[] NAMES = {"Обычная", "Столб", "Звезда", "Лёжа", "Калачик"};
    /** углы частей (x, y, z): голова, тело, правая рука, левая рука, правая нога, левая нога */
    static final float[][][] ANGLES = {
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
    static final double[][] HALF = {null, {8, 4}, {13.7, 4}, {8, 16}, {7.2, 7.2}};
    /** высота фигуры (пиксели модели) */
    static final double[] HIGH = {0, 32, 32, 8, 14.4};
    /** пиксель модели в блоках при росте 1 */
    static final double PX = 0.9375 / 16;
    /** калачик — сплошной брусок 8×12×12 (растянут в куб): спереди ноги, в середине туловище, сзади руки */
    static final float[][] CUBE = {{0, 22, 0}, {0, 12, 0}, {-1, 14, 4}, {1, 14, 4}, {-2, 12, -4}, {2, 12, -4}};
    static final int CURL = 4;
    /** всё тело: сдвиг x, y (вниз), z (к спине) в блоках обычного роста и наклон вокруг x, градусы */
    static final float[][] BODY = {null, {0, 0.0073f, 0, 0}, {0, 0.0073f, 0, 0}, {0, -0.2364f, -0.9448f, -90}, {0, 0.0088f, 0, 0}};
    /** какая часть роста остаётся (глаза, рамка тела) */
    static final float[] TALL = {1, 1, 1, 0.35f, 0.47f};

    static final class P {
        volatile int pose;
        volatile float yaw;
        /** где игрок встал точно (NaN — идёт или неизвестно) */
        volatile double x = Double.NaN, z;
        /** стена перед лицом: части тела вровень с лицом */
        volatile boolean front;
    }

    static final Map<String, P> byName = new ConcurrentHashMap<>();

    /** Точки поворота частей (пиксели модели). */
    static float[][] place(int pose, boolean front) {
        return pose == CURL ? CUBE : front ? FRONT : STAND;
    }

    static String name(Player p) {
        return p == null || p.getGameProfile() == null ? null : p.getGameProfile().name().toLowerCase(Locale.ROOT);
    }

    static String localName() {
        var mc = Minecraft.getInstance();
        return mc == null ? null : name(mc.player);
    }

    /** Поза игрока; null — обычная. */
    static P of(String name) {
        return byName.isEmpty() || name == null ? null : byName.get(name.toLowerCase(Locale.ROOT));
    }

    static int local() {
        if (byName.isEmpty()) return 0;
        P p = of(localName());
        return p == null ? 0 : p.pose;
    }

    /** Часть роста своего игрока в его позе. */
    static float tall() {
        return TALL[local()];
    }

    /** honoka:pose {name, pose, yaw [, front, x, z]}. */
    static void onPayload(JsonObject o) {
        try {
            String n = o.get("name").getAsString();
            int pose = o.get("pose").getAsInt();
            // свою позу знаем сами и точнее; с сервера — только «встать»
            if (pose > 0 && n.equalsIgnoreCase(String.valueOf(localName()))) return;
            P p = make(pose, o.has("yaw") ? o.get("yaw").getAsFloat() : 0);
            if (p != null && o.has("x") && o.has("z")) {
                p.z = o.get("z").getAsDouble();
                p.x = o.get("x").getAsDouble();
            }
            if (p != null) p.front = o.has("front") && o.get("front").getAsBoolean();
            put(n, p);
        } catch (RuntimeException e) {
            Log.often("pose", "[pose] " + e);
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

    static void reset() {
        byName.clear();
        shifts.clear();
        settled = null;
        boxed = false;
    }

    // ---------- выбор и отправка ----------

    /** Выбрали позу в меню (W2-cham-ui): ту же ещё раз — встать обычно. */
    static void choose(int pose) {
        var p = Minecraft.getInstance().player;
        String n = name(p);
        if (n == null) return;
        int next = pose == local() ? 0 : pose;
        float y = p.getYRot();
        put(n, make(next, y));
        send(next, y, Double.NaN, 0, false);
    }

    /** Тело honoka:posec; x — NaN: место неизвестно (идёт) — 5 байт, иначе 22. */
    static byte[] packet(int pose, float yaw, double x, double z, boolean front) {
        return Double.isNaN(x) ? ByteBuffer.allocate(5).put((byte) pose).putFloat(yaw).array()
            : ByteBuffer.allocate(22).put((byte) pose).putFloat(yaw).putDouble(x).putDouble(z).put((byte) (front ? 1 : 0)).array();
    }

    static void send(int pose, float yaw, double x, double z, boolean front) {
        Channels.send("posec", packet(pose, yaw, x, z, front));
    }

    // ---------- фигура вплотную к блокам ----------

    /** насколько притянуть к стене, до которой осталось чуть-чуть (блоков); дальше чем на MOVE не двигаем */
    static final double PULL = 0.12, MOVE = 0.4, GAP = 0.001;

    /**
     * Куда сдвинуть фигуру с половинами размера hx, hz, чтобы она стояла у стен вплотную и ни в одну не заходила.
     * walls — коробки {x0, z0, x1, z1}; small — половина тела, которым игрок стоит сейчас (оно точно свободно).
     * Ответ {x, z, стены: 1 — к −x, 2 — к +x, 4 — к −z, 8 — к +z}; null — не помещается.
     */
    static double[] fit(List<double[]> walls, double x, double z, double hx, double hz, double small) {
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

    // ---------- свой игрок: вплотную к блокам (Mc189Pose.settle) ----------

    /** поза, в которой уже встал, и где */
    static P settled;
    static double atX, atY, atZ;
    /** рамка тела сейчас по фигуре (шире обычной): половины ширины по x и z */
    static volatile boolean boxed;
    static volatile double boxX, boxZ;

    /** Каждый тик (ChamWorld.tick): в мини-игре — settle, вне её позы сбросить. */
    static void tick(Minecraft mc) {
        if (byName.isEmpty() && !boxed) return;
        if (!Arena.on) {
            reset();
            if (mc.player != null) unbox(mc.player);
            return;
        }
        settle(mc.player);
    }

    static void unbox(LocalPlayer p) {
        if (!boxed) return;
        boxed = false;
        p.setPos(p.getX(), p.getY(), p.getZ()); // рамка — снова квадрат вокруг ног (тоньше фигуры: в стену не попадёт)
    }

    /**
     * Свой игрок в позе: остановился — у стены повернуть тело по сетке блоков и придвинуть (отодвинуть), чтобы части тела
     * касались стены и не входили в неё; рамка тела — по фигуре. Пошёл — снова обычная рамка.
     */
    static void settle(LocalPlayer p) {
        P q = p == null ? null : of(name(p));
        if (q == null || p.level() == null) {
            settled = null;
            if (p != null) unbox(p); // встал обычно — и рамка обычная
            return;
        }
        // жмёт клавиши движения — рамка сразу обычная: широкая фигура не пустила бы в проход, куда сам игрок пролезает
        var mv = p.input == null ? null : p.input.getMoveVector();
        boolean go = !Move.stuck && mv != null && (mv.x != 0 || mv.y != 0);
        if (!go && settled == q && Math.abs(p.getX() - atX) < 0.01 && Math.abs(p.getZ() - atZ) < 0.01 && Math.abs(p.getY() - atY) < 0.05) return;
        if (settled != null) {
            settled = null;
            unbox(p);
        }
        q.x = Double.NaN;
        double dx = p.getX() - p.xo, dz = p.getZ() - p.zo;
        if (dx * dx + dz * dz > 1e-4) q.yaw = p.getYRot();
        if (go || !p.onGround() && !Move.stuck || dx * dx + dz * dz > 1e-8) return; // ещё идёт или в воздухе
        double k = PX * Scale.localScale, a = HALF[q.pose][0] * k, b = HALF[q.pose][1] * k, h = HIGH[q.pose] * k;
        double r = Math.max(a, b) + 0.6, x = p.getX(), y = p.getY(), z = p.getZ();
        List<double[]> walls = new ArrayList<>();
        for (VoxelShape s : p.level().getBlockCollisions(p, new AABB(x - r, y + 0.01, z - r, x + r, y + h - 0.01, z + r)))
            for (AABB w : s.toAabbs()) walls.add(new double[] {w.minX, w.minZ, w.maxX, w.maxZ});
        boolean front = false;
        if (!walls.isEmpty()) {
            float yaw = ((q.yaw % 360) + 360) % 360;
            int near = Math.round(yaw / 90), other = near * 90 > yaw ? near - 1 : near + 1;
            for (int t : new int[] {near, other}) {
                int turn = (t + 4) % 4; // 0 — лицом к +z, 1 — к −x, 2 — к −z, 3 — к +x
                double hx = turn % 2 == 0 ? a : b, hz = turn % 2 == 0 ? b : a;
                double[] f = fit(walls, x, z, hx, hz, p.getBbWidth() / 2);
                if (f == null) continue;
                int touch = (int) f[2], face = new int[] {8, 1, 4, 2}[turn], back = new int[] {4, 2, 8, 1}[turn];
                if (touch == 0) break; // стены далеко — стоит, как стоял
                x = f[0];
                z = f[1];
                q.yaw = turn * 90;
                front = (touch & face) != 0 && (touch & back) == 0 && q.pose <= 2;
                boxX = hx;
                boxZ = hz;
                boxed = true;
                p.setPos(x, y, z); // рамка — по фигуре (ChamWorld.box)
                break;
            }
        }
        q.front = front;
        q.z = z;
        q.x = x;
        settled = q;
        atX = x;
        atY = y;
        atZ = z;
        send(q.pose, q.yaw, x, z, front);
    }

    /** Рамка своего игрока у стены — по фигуре (вшито в конец Entity.makeBoundingBox). */
    static AABB box(AABB box, Entity e) {
        if (!boxed) return box;
        var mc = Minecraft.getInstance();
        if (mc == null || e != mc.player) return box;
        double cx = (box.minX + box.maxX) / 2, cz = (box.minZ + box.maxZ) / 2;
        return new AABB(cx - boxX, box.minY, cz - boxZ, cx + boxX, box.maxY, cz + boxZ);
    }

    // ---------- рисование (Mc189Pose.start, Scale.pre) ----------

    /** id сущности → сдвиг в точное место {x, z} (из extractRenderState в body) */
    static final Map<Integer, float[]> shifts = new ConcurrentHashMap<>();

    static Player player(int id) {
        var level = Minecraft.getInstance().level;
        return level != null && level.getEntity(id) instanceof Player p ? p : null;
    }

    /** Конец AvatarRenderer.extractRenderState: тело стоит, куда стояло, а не крутится за взглядом. */
    static void yaw(AvatarRenderState s) {
        if (byName.isEmpty()) {
            if (!shifts.isEmpty()) shifts.clear();
            return;
        }
        shifts.remove(s.id);
        Player p = player(s.id);
        P q = of(name(p));
        if (q == null) return;
        double dx = p.getX() - p.xo, dz = p.getZ() - p.zo, ex = q.x - p.getX(), ez = q.z - p.getZ(); // ex — NaN, если место неизвестно
        boolean far = !(ex * ex + ez * ez < 0.45 * 0.45);
        if (dx * dx + dz * dz > 1e-4 && far) q.yaw = p.getYRot(); // идёт — лицом, куда смотрит (а не встаёт к стене)
        s.bodyRot = q.yaw;
        s.yRot = 0; // голова — по телу (углы головы в позе — из ANGLES)
        s.xRot = 0;
        if (p != Minecraft.getInstance().player && dx == 0 && dz == 0 && ex * ex + ez * ez < 0.08 * 0.08)
            shifts.put(s.id, new float[] {(float) ex, (float) ez}); // стоит — точно туда, где он у себя
    }

    /** Начало AvatarRenderer.scale (рост уже учтён, y вниз, лицо к −z): сдвиг, присед, всё тело в позе. */
    static void body(AvatarRenderState s, PoseStack ps) {
        if (byName.isEmpty()) return;
        P q = of(name(player(s.id)));
        if (q == null) return;
        float sc = s.scale > 0 ? s.scale : 1;
        float[] sh = shifts.get(s.id);
        if (sh != null) {
            double a = Math.toRadians(180 - q.yaw), c = Math.cos(a), n = Math.sin(a);
            ps.translate((float) (-(c * sh[0] - n * sh[1]) / sc), 0f, (float) ((n * sh[0] + c * sh[1]) / sc));
        }
        // присевшего игра рисует ниже на 2/16 роста — в позе не надо
        if (s.isCrouching) ps.translate(0f, -0.125f, 0f);
        transform(q.pose, ps);
    }

    /** Всё тело в позе (у ног игрока, рост уже учтён, y вниз, лицо к −z). */
    static void transform(int pose, PoseStack ps) {
        float[] b = BODY[pose];
        if (b == null) return;
        ps.translate(b[0], b[1], b[2]);
        ps.mulPose(new Matrix4f().rotationX((float) Math.toRadians(b[3])));
        if (pose == CURL) ps.scale(1.8f, 1.2f, 1.2f); // брусок 8×12×12 → куб
    }

    /** модели, у которых спрятана голова (калачик): модель одна на всех — у прочих вернуть */
    static final Set<PlayerModel> headless = Collections.newSetFromMap(new IdentityHashMap<>());

    /** Конец PlayerModel.setupAnim: части тела — как в позе. */
    static void angles(PlayerModel m, AvatarRenderState s) {
        P q = byName.isEmpty() ? null : of(name(player(s.id)));
        boolean curl = q != null && q.pose == CURL;
        if (curl) {
            m.head.visible = false; // калачик: голова внутри — не рисовать
            headless.add(m);
        } else if (!headless.isEmpty() && headless.remove(m)) m.head.visible = true;
        if (q == null) return;
        float[][] a = ANGLES[q.pose], at = place(q.pose, q.front);
        ModelPart[] b = {m.head, m.body, m.rightArm, m.leftArm, m.rightLeg, m.leftLeg};
        for (int i = 0; i < 6; i++) {
            b[i].xRot = a[i][0];
            b[i].yRot = a[i][1];
            b[i].zRot = a[i][2];
            if (curl) b[i].setPos(at[i][0], at[i][1], at[i][2]);
        }
        if (!curl) { // присел или бил рукой — игра сдвинула точки поворота; в позе они обычные
            b[0].setPos(0, 0, 0);
            b[1].setPos(b[1].getInitialPose().x(), b[1].getInitialPose().y(), at[1][2]);
            b[2].setPos(-5, b[2].getInitialPose().y(), at[2][2]);
            b[3].setPos(5, b[3].getInitialPose().y(), at[3][2]);
            b[4].setPos(b[4].getInitialPose().x(), 12, at[4][2]);
            b[5].setPos(b[5].getInitialPose().x(), 12, at[5][2]);
        }
    }
}
