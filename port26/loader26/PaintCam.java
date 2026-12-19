package honoka.loader26;

import java.lang.reflect.Method;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Камера раскраски «Хамелеона» и луч с экрана — перенос Cam.java + Mc189Cam (begin/end/orient/clear/unshade) 1.8.9.
 * Вид со стороны вокруг себя ставит вставка chamUiCam (конец Camera.alignWithEntity → {@link #camera}); матрицы — свои
 * у игры 26.4.1: вид·проекция камеры (Camera.getViewRotationProjectionMatrix) и матрица своего тела в конце
 * AvatarRenderer.scale (chamUiBody, относительно камеры), части тела — конец PlayerModel.setupAnim (Channels.pose).
 */
final class PaintCam {
    private PaintCam() {}

    /** открыта раскраска: камера вокруг своего игрока (yaw/pitch — куда смотрит камера, dist — сколько хочется блоков) */
    static volatile boolean paint;
    static float yaw, pitch;
    static double dist = 1.2;
    static CameraType oldView;
    /** части тела своего игрока после setupAnim: голова, тело, правая и левая рука, правая и левая нога — {x, y, z, xRot, yRot, zRot} */
    static final float[][] parts = new float[6][6];
    static volatile boolean haveParts, haveBody;
    /** матрица тела (камера в начале координат, оси мира), вид·проекция камеры, место камеры в мире */
    static Matrix4f body, viewProj;
    static Vec3 camPos;

    // ---------- открыть / закрыть ----------

    /** Раскраску открыли: вид со стороны, лицом к камере (Mc189Cam.begin); перед лицом стена — сторона, где есть место. */
    static void begin() {
        haveBody = haveParts = false;
        viewProj = null;
        pitch = 12;
        dist = Math.max(0.7, 3.2 * Scale.localScale);
        if (Gfx.headless) return;
        var mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null) return;
        if (oldView == null) oldView = mc.options.getCameraType();
        mc.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
        float face = p.getYRot() + 180f;
        double most = -1;
        yaw = face;
        search:
        for (int k = 0; k <= 6; k++)
            for (int sign = 1; sign >= -1; sign -= 2) {
                float a = face + sign * k * 30f;
                double d = clear(mc.level, p, p.getX(), p.getY() + 0.9 * Scale.localScale, p.getZ(), a, pitch, dist);
                if (d > most + 0.01) {
                    most = d;
                    yaw = a;
                }
                if (most >= dist * 0.7) break search;
            }
        paint = true;
    }

    /** Раскраска закрыта: вид как был. */
    static void end() {
        if (!paint) return;
        paint = false;
        var mc = Minecraft.getInstance();
        if (oldView != null && mc != null && mc.options != null) mc.options.setCameraType(oldView);
        oldView = null;
    }

    // ---------- камера ----------

    static Method mRot, mPos;

    /** Конец Camera.alignWithEntity: в раскраске — орбита вокруг середины тела (Mc189Cam.orient). */
    static void camera(Camera c, float pt) throws ReflectiveOperationException {
        if (!paint) return;
        var mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null || c.entity() != p) return;
        if (mRot == null) {
            Method r = Camera.class.getDeclaredMethod("setRotation", float.class, float.class), q = Camera.class.getDeclaredMethod("setPosition", Vec3.class);
            r.setAccessible(true);
            q.setAccessible(true);
            mPos = q;
            mRot = r;
        }
        Vec3 at = p.getPosition(pt).add(0, 0.9 * Scale.localScale * Pose.tall(), 0); // в середину тела
        double d = clear(mc.level, p, at.x, at.y, at.z, yaw, pitch, dist);
        mRot.invoke(c, yaw, pitch);
        mPos.invoke(c, at.subtract(look(yaw, pitch).scale(d)));
        viewProj = c.getViewRotationProjectionMatrix(new Matrix4f());
        camPos = c.position();
    }

    /** Куда смотрит камера с таким поворотом (как Entity.calculateViewVector). */
    static Vec3 look(float yaw, float pitch) {
        double ry = Math.toRadians(yaw), rp = Math.toRadians(pitch);
        return new Vec3(-Math.sin(ry) * Math.cos(rp), -Math.sin(rp), Math.cos(ry) * Math.cos(rp));
    }

    /**
     * На сколько можно отвести камеру: лучи из точки внутри тела (отступ меньше его половины — у соседнего блока не
     * упирается сразу); трава и цветы не мешают (форма столкновения).
     */
    static double clear(Level w, LocalPlayer p, double x, double y, double z, float yaw, float pitch, double want) {
        Vec3 l = look(yaw, pitch);
        double best = want;
        for (int i = 0; i < 8; i++) {
            double ox = ((i & 1) * 2 - 1) * 0.04, oy = ((i >> 1 & 1) * 2 - 1) * 0.04, oz = ((i >> 2 & 1) * 2 - 1) * 0.04;
            Vec3 from = new Vec3(x + ox, y + oy, z + oz), to = from.subtract(l.scale(want));
            var h = w.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p));
            if (h.getType() == HitResult.Type.MISS) continue;
            best = Math.min(best, h.getLocation().distanceTo(from) - 0.03);
        }
        return Math.max(0.05, best);
    }

    // ---------- своё тело ----------

    static boolean local(AvatarRenderState s) {
        var mc = Minecraft.getInstance();
        return mc != null && mc.player != null && s.id == mc.player.getId();
    }

    /** Конец AvatarRenderer.scale своего игрока (поза и 0,9375 уже в матрице). */
    static void body(AvatarRenderState s, com.mojang.blaze3d.vertex.PoseStack ps) {
        if (!paint || !local(s)) return;
        body = new Matrix4f(ps.last().pose());
        haveBody = true;
    }

    /** Конец PlayerModel.setupAnim своего игрока: точки и углы частей (модель одна на всех игроков). */
    static void parts(PlayerModel m, AvatarRenderState s) {
        if (!paint || !local(s)) return;
        var b = new net.minecraft.client.model.geom.ModelPart[] {m.head, m.body, m.rightArm, m.leftArm, m.rightLeg, m.leftLeg};
        for (int i = 0; i < 6; i++) {
            float[] q = parts[i];
            q[0] = b[i].x;
            q[1] = b[i].y;
            q[2] = b[i].z;
            q[3] = b[i].xRot;
            q[4] = b[i].yRot;
            q[5] = b[i].zRot;
        }
        haveParts = true;
    }

    /** Матрица части: пиксели части → экран (NDC), как LivingEntityRenderer (−1,501) + ModelPart.translateAndRotate. */
    static Matrix4f partMatrix(Matrix4f vp, Matrix4f bodyM, float[] q) {
        return new Matrix4f(vp).mul(bodyM).translate(0, -1.501f, 0).translate(q[0] / 16f, q[1] / 16f, q[2] / 16f)
            .rotate(new Quaternionf().rotationZYX(q[5], q[4], q[3])).scale(1 / 16f);
    }

    /** Пиксель развёртки своего игрока под точкой экрана; −1 — мимо. */
    static int pickBody(double sx, double sy, int w, int h) {
        if (!haveBody || !haveParts || viewProj == null) return -1;
        return pickBody(viewProj, body, parts, Pose.local() == Pose.CURL, sx, sy, w, h);
    }

    /** То же на данных (ChamUiCheck): луч из камеры (начало координат) через точку экрана в кубы частей. */
    static int pickBody(Matrix4f vp, Matrix4f bodyM, float[][] q, boolean curl, double sx, double sy, int w, int h) {
        float nx = (float) (2 * (sx + 0.5) / w - 1), ny = (float) (1 - 2 * (sy + 0.5) / h);
        double[] best = {Double.MAX_VALUE};
        int hit = -1;
        for (int i = curl ? 1 : 0; i < 6; i++) { // у калачика головы не видно
            Matrix4f m = partMatrix(vp, bodyM, q[i]);
            Matrix4f toPart = new Matrix4f(m).invert(), noProj = new Matrix4f(bodyM).translate(0, -1.501f, 0)
                .translate(q[i][0] / 16f, q[i][1] / 16f, q[i][2] / 16f).rotate(new Quaternionf().rotationZYX(q[i][5], q[i][4], q[i][3])).scale(1 / 16f).invert();
            Vector3f o = noProj.transformPosition(new Vector3f()), far = toPart.transformProject(new Vector3f(nx, ny, 0.5f));
            if (!o.isFinite() || !far.isFinite()) continue;
            Vector3f d = far.sub(o, new Vector3f());
            // в координаты куба развёртки: x слева направо, y снизу вверх, z от спины к лицу
            int[] b = Paint.BOX[i], c = Paint.CORNER[i];
            int px = Paint.boxPixel(b, new double[] {o.x - c[0], c[1] + b[3] - o.y, c[2] + b[4] - o.z}, new double[] {d.x, -d.y, -d.z}, best);
            if (px >= 0) hit = px;
        }
        return hit;
    }

    // ---------- цвет мира с экрана ----------

    static volatile int[] shot;
    static volatile int shotW, shotH;
    static volatile long shotAt;
    static volatile boolean busy;

    /** Снять кадр (асинхронно, Screenshot.takeScreenshot): цвет мира под пипеткой. */
    static void request() {
        if (busy || Gfx.headless) return;
        var mc = Minecraft.getInstance();
        if (mc == null || mc.gameRenderer == null) return;
        busy = true;
        long t = Paint.clock.getAsLong();
        try {
            net.minecraft.client.Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), img -> {
                try {
                    shotW = img.getWidth();
                    shotH = img.getHeight();
                    shot = img.getPixels();
                    shotAt = t;
                } finally {
                    img.close();
                    busy = false;
                }
            });
        } catch (RuntimeException e) {
            busy = false;
            Log.often("paint-shot", "[paint] снимок кадра: " + e);
        }
    }

    /** RGB точки экрана со снимка кадра; −2 — снимка ещё нет (fresh — нужен снятый не раньше этого времени). */
    static int screen(int x, int y, int w, int h, long fresh) {
        long now = Paint.clock.getAsLong();
        int[] s = shot;
        if (s == null || shotAt < fresh || fresh == 0 && now - shotAt > 120) request();
        if (s == null || shotAt < fresh) return -2;
        int sx = Math.max(0, Math.min(shotW - 1, (int) ((long) x * shotW / Math.max(1, w)))), sy = Math.max(0, Math.min(shotH - 1, (int) ((long) y * shotH / Math.max(1, h))));
        int i = sy * shotW + sx;
        return i >= 0 && i < s.length ? s[i] & 0xFFFFFF : -2;
    }

    /** Тень грани блока игры: низ 0,5, верх 1, север/юг 0,8, запад/восток 0,6 (как Mc189Cam.unshade). */
    static double faceShade(Direction d) {
        return switch (d) {
            case DOWN -> 0.5;
            case UP -> 1;
            case NORTH, SOUTH -> 0.8;
            default -> 0.6;
        };
    }

    /** Свет 0..15 → доля яркости (световая карта игры при яркости 1: v/(4−3v), потом 1−(1−x)^4), не меньше 40/255. */
    static double light(int l) {
        double v = Math.max(0, Math.min(15, l)) / 15.0, b = v / (4 - 3 * v);
        return Math.max(40 / 255.0, 1 - Math.pow(1 - b, 4));
    }

    /** Убрать из цвета тень грани и свет (face — тень грани, l — доля яркости). */
    static int unshade(int rgb, double face, double l) {
        int out = 0;
        for (int sh = 16; sh >= 0; sh -= 8) out |= Math.min(255, (int) Math.round((rgb >> sh & 255) / (face * l))) << sh;
        return out;
    }

    /**
     * Цвет точки мира без света (Mc189Cam.unshade): из цвета на экране убрать тень грани блока и освещение — покрашенный
     * этим цветом игрок, стоя рядом, выглядит так же (свет на него ляжет заново).
     */
    static int unshade(int rgb, double sx, double sy, int w, int h) {
        try {
            var mc = Minecraft.getInstance();
            LocalPlayer p = mc.player;
            if (viewProj == null || camPos == null || p == null || mc.level == null) return rgb;
            float nx = (float) (2 * (sx + 0.5) / w - 1), ny = (float) (1 - 2 * (sy + 0.5) / h);
            Vector3f d = new Matrix4f(viewProj).invert().transformProject(new Vector3f(nx, ny, 0.5f));
            if (!d.isFinite() || d.lengthSquared() < 1e-12) return rgb;
            d.normalize(120);
            var hit = mc.level.clip(new ClipContext(camPos, camPos.add(d.x, d.y, d.z), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, p));
            if (!(hit instanceof net.minecraft.world.phys.BlockHitResult b) || hit.getType() == HitResult.Type.MISS) return rgb; // небо — как на экране
            var at = net.minecraft.core.BlockPos.containing(p.getEyePosition());
            int l = Math.max(mc.level.getBrightness(LightLayer.SKY, at), mc.level.getBrightness(LightLayer.BLOCK, at));
            return unshade(rgb, faceShade(b.getDirection()), light(l));
        } catch (RuntimeException e) {
            Log.often("paint-unshade", "[paint] пипетка: " + e);
            return rgb;
        }
    }
}
