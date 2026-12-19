package honoka.loader26;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.Collection;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3fc;

/**
 * Вход вставок «Хамелеона» (PatchesCham): правила арены (Arena), рост (Scale), позы (Pose), движение (Move).
 * Всё, что зовёт код игры, — здесь; ошибка вставки не роняет игру — в журнал, дальше как в игре.
 */
public final class ChamWorld {
    private ChamWorld() {}

    static boolean broken;

    static void fail(String where, Throwable t) {
        Log.often("cham:" + where, "[cham] " + where + ": " + t);
    }

    /** Начало Minecraft.tick. */
    public static void tick() {
        try {
            var mc = Minecraft.getInstance();
            if (mc == null) return;
            Arena.tick(mc);
            Scale.tick(mc);
            Pose.tick(mc);
        } catch (Throwable t) {
            fail("tick", t);
        }
    }

    // ---------- арена ----------
    public static float gamma(float v) { return Arena.gamma(v); }
    public static boolean ao(boolean v) { return Arena.ao(v); }
    public static boolean noDust() { return Arena.noDust(); }
    public static Collection<String> packs(Collection<String> ids, PackRepository repo) { return Arena.packs(ids, repo); }
    public static boolean keepOptions() { return Arena.keepOptions(); }
    public static String include(String src, Identifier id) {
        try {
            return Arena.include(src, id);
        } catch (Throwable t) {
            fail("include", t);
            return src;
        }
    }
    public static Vector3fc light(Lighting.Entry e, Vector3fc v, int which) { return Arena.light(e, v, which); }

    // ---------- рост и камера ----------
    public static EntityDimensions dims(EntityDimensions d, Avatar a) { return Scale.dims(d, a); }
    public static float near(float v) { return Scale.near(v); }
    public static float zoom(float v) { return Scale.zoom(v); }
    public static boolean noBob() { return Scale.noBob(); }
    public static boolean noPush(LocalPlayer p) { return Scale.noPush(p); }

    // ---------- позы ----------
    public static AABB box(AABB b, Entity e) { return Pose.box(b, e); }
    public static void body(AvatarRenderState s, PoseStack ps) {
        try {
            Pose.body(s, ps);
        } catch (Throwable t) {
            fail("body", t);
        }
    }

    // ---------- движение (Entity.move) ----------
    static final Move.Body BODY = new Move.Body();

    static LocalPlayer local(Entity e, MoverType t) {
        if (t != MoverType.SELF) return null;
        var mc = Minecraft.getInstance();
        return mc != null && e == mc.player ? mc.player : null;
    }

    static Move.Body read(LocalPlayer p) {
        var b = BODY;
        b.x = p.getX();
        b.y = p.getY();
        b.z = p.getZ();
        Vec3 v = p.getDeltaMovement();
        b.vx = v.x;
        b.vy = v.y;
        b.vz = v.z;
        b.fall = p.fallDistance;
        b.onGround = p.onGround();
        b.inWater = p.isInWater();
        b.climb = p.onClimbable();
        b.fly = p.getAbilities().mayfly;
        var in = p.input;
        b.jump = in != null && in.keyPresses.jump();
        b.shift = in != null && in.keyPresses.shift();
        var mv = in == null ? null : in.getMoveVector();
        b.moving = mv != null && (mv.x != 0 || mv.y != 0);
        b.wall = p.horizontalCollision;
        return b;
    }

    static void write(LocalPlayer p, Move.Body b) {
        p.setDeltaMovement(b.vx, b.vy, b.vz);
        p.fallDistance = b.fall;
        if (!b.onGround && p.onGround()) p.setOnGround(false);
    }

    /** Начало Entity.move: true — не двигаться в этот тик (висит на стене или земля не загрузилась). */
    public static boolean moveBefore(Entity e, MoverType t, Vec3 v) {
        try {
            LocalPlayer p = local(e, t);
            if (p == null) return false;
            var level = p.level();
            boolean hold = level != null && !level.hasChunk(net.minecraft.util.Mth.floor(p.getX()) >> 4, net.minecraft.util.Mth.floor(p.getZ()) >> 4);
            var b = read(p);
            boolean stop = Move.before(b, v.y, Arena.on, hold);
            if (Arena.on || hold) write(p, b); // вне арены игре ничего не менять
            return stop;
        } catch (Throwable x) {
            fail("move", x);
            return false;
        }
    }

    /** Перед выходом из Entity.move. */
    public static void moveAfter(Entity e) {
        try {
            var mc = Minecraft.getInstance();
            if (mc == null || e != mc.player || !Arena.on || !Move.hider || Move.stuck) return;
            var b = read(mc.player);
            Move.after(b, Arena.on);
            if (Move.stuck) mc.player.setDeltaMovement(0, 0, 0);
        } catch (Throwable x) {
            fail("moveAfter", x);
        }
    }
}
