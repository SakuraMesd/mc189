package honoka.loader26;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
import net.minecraft.client.renderer.entity.state.ArmorStandRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.joml.Vector3f;

/**
 * Положение вещи на стойке (fit) — перенос modules189/stands/client/HokaStand.java 1.8.9 (пакет W3-stands-fit).
 * Сервер кладёт fit вещи строкой «hoka» в custom_data предмета (server26 lobby.rs, как NBT «hoka» 1.8.9): сдвиг x y z
 * (вправо для смотрящего стойке в лицо, вверх, вперёд; блоки), поворот x y z (градусы), размер и, если вещь отвязана от
 * руки, ещё 3 угла руки. Слои ItemInHandLayer (правая рука) и CustomHeadLayer (голова) стойки рисуются как обычно, но
 * сдвинуты, повёрнуты и увеличены вокруг точки, за которую вещь держат, — так работают предметы, блоки, головы и свои
 * предметы 5000–5999 (у них custom_data mc189 рядом с hoka). Правки — PatchesStands: вход слоя → in, выход → out.
 */
public final class Stands {
    private Stands() {}

    private static final Map<String, float[]> FITS = new HashMap<>();

    /** fit предмета (custom_data «hoka»); null — обычное положение. */
    static float[] fit(ItemStack s) {
        if (s == null || s.isEmpty()) return null;
        var cd = s.get(DataComponents.CUSTOM_DATA);
        if (cd == null) return null;
        String t = cd.copyTag().getStringOr("hoka", null);
        return t == null ? null : fit(t);
    }

    /** Строка «hoka» → числа, как HokaStand.fit: 10 чисел — отвязан, иначе 7 (размер по умолчанию 1); не числа — как есть. */
    static float[] fit(String t) {
        float[] f = FITS.get(t);
        if (f == null) {
            String[] q = t.split(" ");
            f = new float[q.length == 10 ? 10 : 7];
            f[6] = 1;
            try {
                for (int i = 0; i < f.length && i < q.length; i++) f[i] = Float.parseFloat(q[i]);
            } catch (NumberFormatException e) {
                f = new float[] {0, 0, 0, 0, 0, 0, 1};
            }
            if (FITS.size() > 500) FITS.clear();
            FITS.put(t, f);
        }
        return f;
    }

    /**
     * Где вещь держат — в блоках модели (y вниз, лицо к −z), как HokaStand.hold: точка руки (−1/16, 0.59, 0) или головы
     * (0, −0.25, 0) после сустава. Сустав 26 — тем же ModelPart.translateAndRotate, что и у слоя игры (корень, сдвиг /16,
     * повороты Z·Y·X, размер — маленькая стойка 26 уменьшает сами части). Невидимый сустав — точка как есть (1.8.9: p.j).
     */
    static float[] hold(ModelPart root, ModelPart p, boolean head) {
        float x = head ? 0 : -0.0625f, y = head ? -0.25f : 0.59f;
        if (!p.visible) return new float[] {x, y, 0};
        var ps = new PoseStack();
        root.translateAndRotate(ps);
        p.translateAndRotate(ps);
        Vector3f v = ps.last().pose().transformPosition(x, y, 0, new Vector3f());
        return new float[] {v.x, v.y, v.z};
    }

    /** У 1.8.9 своя матрица ребёнка: для головы 0.7, для руки наклон 20° и половинный размер.
     * Поворот применяется к точке хвата, а не ко всему предмету. Масштаб частей 26 повторно не берём. */
    static float[] smallHold(ModelPart p, boolean head) {
        var ps = new PoseStack();
        if (head) {
            ps.translate(0, 0.03125f, 0);
            ps.scale(0.7f, 0.7f, 0.7f);
            ps.translate(0, 1, 0);
        } else {
            ps.translate(0, 0.625f, 0);
            ps.rotateDegrees(Axis.XP, 20);
            ps.scale(0.5f, 0.5f, 0.5f);
        }
        if (p.visible) {
            ps.translate(p.x / 16, p.y / 16, p.z / 16);
            ps.rotate(new org.joml.Quaternionf().rotationZYX(p.zRot, p.yRot, p.xRot));
        }
        Vector3f v = ps.last().pose().transformPosition(head ? 0 : -0.0625f, head ? -0.25f : 0.59f, 0, new Vector3f());
        return new float[] {v.x, v.y, v.z};
    }

    /** Сдвиг (k — 0.5 у маленькой стойки), поворот Z·Y·X и размер вокруг точки h — как HokaStand.place (bfl → PoseStack). */
    static void place(PoseStack ps, float[] q, float[] h, float k) {
        ps.translate(h[0] + q[0] * k, h[1] - q[1] * k, h[2] - q[2] * k);
        ps.rotateDegrees(Axis.ZP, q[5]);
        ps.rotateDegrees(Axis.YP, q[4]);
        ps.rotateDegrees(Axis.XP, q[3]);
        ps.scale(q[6], q[6], q[6]);
        ps.translate(-h[0], -h[1], -h[2]);
    }

    // ---------- правки слоёв (PatchesStands) ----------

    /** Что сделал вход слоя: сустав и его углы до отвязки; NONE — ничего (выход слоя ничего не трогает). */
    private record Saved(ModelPart p, float x, float y, float z) {}

    private static final Saved NONE = new Saved(null, 0, 0, 0);
    /** вход/выход слоёв идут парами (рисует один поток; слой игрока зовёт слой предка изнутри — потому стек) */
    private static final ArrayDeque<Saved> STACK = new ArrayDeque<>();

    private static void enter(Saved s) {
        if (STACK.size() > 32) STACK.clear(); // выход потерялся (исключение в отрисовке) — не копить
        STACK.push(s);
    }

    /** Общий вход: вещь с fit — запомнить углы сустава, отвязать (10 чисел), сдвинуть позу вокруг точки хвата. */
    private static void apply(PoseStack ps, float[] q, ModelPart root, ModelPart p, boolean head, boolean small) {
        var s = new Saved(p, p.xRot, p.yRot, p.zRot);
        if (q.length == 10) { // отвязан: рука двигается, а вещь — как была
            p.xRot = (float) Math.toRadians(q[7]);
            p.yRot = (float) Math.toRadians(q[8]);
            p.zRot = (float) Math.toRadians(q[9]);
        }
        ps.pushPose();
        place(ps, q, small ? smallHold(p, head) : hold(root, p, head), small ? 0.5f : 1);
        enter(s);
    }

    /** ItemInHandLayer.submitArmWithItem, вход: правая рука стойки (bky 1.8.9 — только вещь в руке). */
    public static void handIn(RenderLayer<?, ?> layer, ArmedEntityRenderState st, ItemStack stack, HumanoidArm arm, PoseStack ps) {
        float[] q;
        if (!(st instanceof ArmorStandRenderState a) || arm != HumanoidArm.RIGHT || !(layer.getParentModel() instanceof HumanoidModel<?> m)
            || (q = fit(stack)) == null) {
            enter(NONE);
            return;
        }
        apply(ps, q, m.root(), m.rightArm, false, a.isSmall);
    }

    /** CustomHeadLayer.submit, вход: вещь на голове стойки (bks 1.8.9). */
    public static void headIn(RenderLayer<?, ?> layer, LivingEntityRenderState st, PoseStack ps) {
        float[] q;
        if (!(st instanceof ArmorStandRenderState a) || !(layer.getParentModel() instanceof HumanoidModel<?> m) || (q = fit(a.headEquipment)) == null) {
            enter(NONE);
            return;
        }
        apply(ps, q, m.root(), m.head, true, a.isSmall);
    }

    /** Выход слоя (любой return): поза и углы сустава — как были. */
    public static void out(PoseStack ps) {
        Saved s = STACK.poll();
        if (s == null || s == NONE) return;
        ps.popPose();
        s.p().xRot = s.x();
        s.p().yRot = s.y();
        s.p().zRot = s.z();
    }
}
