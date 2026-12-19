package honoka.loader26;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

/**
 * Рост игроков (перенос mc189.loader.Scale 1.8.9: прячущиеся «Хамелеона» ростом в полблока). Сервер: honoka:scale
 * {"name", "scale"} (1 — обычный) → Channels.scales; модель и рамка меньше — LivingEntity.getScale (Channels.scale).
 * Здесь: размер тела своего игрока с позой (Avatar.getDefaultDimensions → dims, refreshDimensions при смене), глаза ниже,
 * ближняя граница камеры, камера F5, без качания шага, без выталкивания из щелей. Тень по росту игра считает сама
 * (радиус × scale), на арене теней нет (Channels.shadow).
 */
final class Scale {
    private Scale() {}

    static final int[][] SIDE = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    /** рост своего игрока */
    static volatile float localScale = 1f;
    /** что применено к рамке своего игрока: рост, часть роста в позе, ширина */
    static Player appliedTo;
    static float applied = 1f, appliedTall = 1f, appliedWide = 0.6f;
    /** чужие игроки: id → рост, с которым пересчитана рамка */
    static final Map<Integer, Float> seen = new HashMap<>();

    static float of(Player p) {
        if (p == null || Channels.scales.isEmpty() || p.getGameProfile() == null) return 1f;
        return Channels.scales.getOrDefault(p.getGameProfile().name().toLowerCase(Locale.ROOT), 1f);
    }

    static void reset() {
        seen.clear();
    }

    /** Каждый тик: размер тела своего игрока (столкновения: пролезть в щель в полблока), рамки чужих — по росту. */
    static void tick(Minecraft mc) {
        var p = mc.player;
        if (mc.level != null) for (AbstractClientPlayer o : mc.level.players()) {
            if (o == p) continue;
            float s = of(o);
            Float was = seen.get(o.getId());
            if (was == null ? s != 1f : was != s) {
                o.refreshDimensions();
                seen.put(o.getId(), s);
            }
        }
        if (p == null) return;
        float want = of(p);
        localScale = want;
        float tall = Pose.tall();
        // в позе тело уже: чуть тоньше самой тонкой стороны фигуры (головы) — тогда, пойдя, никогда не окажется в стене
        float wide = Pose.local() == 0 ? 0.6f : 0.46f;
        if (p == appliedTo && want == applied && tall == appliedTall && wide == appliedWide) return;
        double x = p.getX(), y = p.getY(), z = p.getZ();
        if (p == appliedTo) {
            boolean grow = want > applied || tall > appliedTall || wide > appliedWide;
            // вырасти — только если есть место (иначе застрянет в потолке или стене); ждём, пока выйдет.
            // у самой стены — отступить от неё на то, на сколько раздался
            float w = wide * want, h = 1.8f * want * tall;
            double d = Math.max(0, w - appliedWide * applied) / 2 + 0.002;
            boolean room = false;
            for (int i = 0; i < SIDE.length && !room; i++) {
                double bx = x + SIDE[i][0] * d, bz = z + SIDE[i][1] * d;
                if (!p.level().noCollision(p, new AABB(bx - w / 2, y, bz - w / 2, bx + w / 2, y + h, bz + w / 2))) continue;
                room = true;
                x = bx;
                z = bz;
            }
            if (!room && grow) return;
        }
        appliedTo = p;
        applied = want;
        appliedTall = tall;
        appliedWide = wide;
        p.refreshDimensions();
        p.setPos(x, y, z); // рамка — вокруг ног
    }

    /** Конец Avatar.getDefaultDimensions: свой игрок в позе — тоньше и ниже (глаза тоже); рост игра умножит сама. */
    static EntityDimensions dims(EntityDimensions d, Avatar a) {
        if (a != appliedTo || appliedTall == 1f && appliedWide == 0.6f) return d;
        return EntityDimensions.scalable(appliedWide, 1.8f * appliedTall).withEyeHeight(d.eyeHeight() * appliedTall);
    }

    /** Ближняя граница обзора 0,05 — у маленького игрока меньше (видел сквозь блоки). */
    static float near(float v) {
        return localScale < 1f ? v * Math.max(0.2f, localScale) : v;
    }

    /** Камера F5: игра отводит на 4 × рост — маленькому хотя бы 1,6 (как Mc189Cam.orient). */
    static float zoom(float v) {
        return localScale < 1f ? Math.max(1.6f, v) : v;
    }

    /** Качание шага уводит камеру маленького в соседний блок — не качать. */
    static boolean noBob() {
        return localScale < 1f;
    }

    /** Маленького и в позе не выталкивать из щелей ниже обычного роста. */
    static boolean noPush(Object player) {
        var mc = Minecraft.getInstance();
        return mc != null && player == mc.player && (localScale < 1f || Pose.local() != 0);
    }
}
