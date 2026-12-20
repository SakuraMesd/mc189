package honoka.loader26;

import com.mojang.blaze3d.vertex.PoseStack;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.client.model.ArmorStandModelTransformer;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.object.armorstand.ArmorStandArmorModel;
import net.minecraft.client.model.object.armorstand.ArmorStandModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.layers.CustomHeadLayer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.state.ArmorStandRenderState;
import net.minecraft.core.Rotations;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Проверка fit стоек без игры (пакет W3-stands-fit). 1.8.9 — HokaStand.fit/turn/hold/place дословно, «GL» — матрица JOML
 * (glTranslate/glRotate/glScale умножают справа, как GlStateManager). Проверяется: разбор строки «hoka»; точка хвата 26
 * (ModelPart.translateAndRotate) = hold 1.8.9 на суставах настоящей модели стойки; place на PoseStack = place 1.8.9;
 * под -javaagent — правки PatchesStands на настоящих ItemInHandLayer и CustomHeadLayer: поза вещи с fit = матрица fit 1.8.9 ×
 * поза без fit (отвязка, маленькая стойка, свой предмет 5100), суставы и стек поз после слоя — как были. Снимок — PNG.
 * args: &lt;снимок.png&gt;
 */
final class StandsCheck {
    static int checks;

    static void ok(boolean c, String what) {
        if (!c) throw new AssertionError(what);
        checks++;
    }

    // ---------- 1.8.9: HokaStand дословно (bct → J) ----------

    /** сустав 1.8.9: c d e — точка вращения, f g h — углы, j — виден */
    record J(float c, float d, float e, float f, float g, float h, boolean j) {}

    static float[] fit189(String t) {
        String[] q = t.split(" ");
        float[] f = new float[q.length == 10 ? 10 : 7];
        f[6] = 1;
        try {
            for (int i = 0; i < f.length && i < q.length; i++) f[i] = Float.parseFloat(q[i]);
        } catch (NumberFormatException e) {
            f = new float[] {0, 0, 0, 0, 0, 0, 1};
        }
        return f;
    }

    static float[] turn(float x, float y, float z, float a, float b, float c) {
        double y1 = y * Math.cos(a) - z * Math.sin(a), z1 = y * Math.sin(a) + z * Math.cos(a);
        double x2 = x * Math.cos(b) + z1 * Math.sin(b), z2 = -x * Math.sin(b) + z1 * Math.cos(b);
        return new float[] {(float) (x2 * Math.cos(c) - y1 * Math.sin(c)), (float) (x2 * Math.sin(c) + y1 * Math.cos(c)), (float) z2};
    }

    static float[] hold189(J p, boolean head, boolean small) {
        float[] v = head ? new float[] {0, -0.25f, 0} : new float[] {-0.0625f, 0.59f, 0};
        if (p.j) v = turn(v[0], v[1], v[2], p.f, p.g, p.h);
        if (p.j) {
            v[0] += p.c / 16;
            v[1] += p.d / 16;
            v[2] += p.e / 16;
        }
        if (!small) return v;
        if (head) return new float[] {v[0] * 0.7f, 0.03125f + 0.7f * (v[1] + 1), v[2] * 0.7f};
        v = turn(v[0] / 2, v[1] / 2, v[2] / 2, (float) Math.toRadians(20), 0, 0);
        v[1] += 0.625f;
        return v;
    }

    /** place 1.8.9 на «GL»: bfl.b(x,y,z) — translate, bfl.b(угол, ось) — rotate в градусах, bfl.a — scale. */
    static Matrix4f place189(float[] q, float[] h, float k) {
        var m = new Matrix4f();
        m.translate(h[0] + q[0] * k, h[1] - q[1] * k, h[2] - q[2] * k);
        m.rotate((float) Math.toRadians(q[5]), 0, 0, 1);
        m.rotate((float) Math.toRadians(q[4]), 0, 1, 0);
        m.rotate((float) Math.toRadians(q[3]), 1, 0, 0);
        m.scale(q[6], q[6], q[6]);
        m.translate(-h[0], -h[1], -h[2]);
        return m;
    }

    static J joint(ModelPart p) {
        return new J(p.x, p.y, p.z, p.xRot, p.yRot, p.zRot, p.visible);
    }

    static boolean near(Matrix4f a, Matrix4f b, float eps) {
        return a.equals(b, eps);
    }

    static boolean near(float[] a, float[] b, float eps) {
        for (int i = 0; i < 3; i++) if (Math.abs(a[i] - b[i]) > eps) return false;
        return true;
    }

    // ---------- 26: модель и слои ----------

    static ArmorStandArmorModel model(boolean small) {
        var def = ArmorStandModel.createBodyLayer();
        return new ArmorStandModel((small ? def.apply(ArmorStandModelTransformer.ARMOR_STAND_SMALL) : def).bakeRoot());
    }

    static ArmorStandRenderState state(boolean small, Rotations head, Rotations rarm) {
        var s = new ArmorStandRenderState();
        s.isSmall = small;
        s.showArms = true;
        s.headPose = head;
        s.rightArmPose = rarm;
        return s;
    }

    static ItemStack stack(String hoka, boolean own) {
        var it = new ItemStack(Items.PAPER);
        var t = new CompoundTag();
        if (own) {
            var mc = new CompoundTag();
            mc.putInt("id", 5100);
            t.put("mc189", mc);
        }
        if (hoka != null) t.putString("hoka", hoka);
        if (!t.isEmpty()) CustomData.set(DataComponents.CUSTOM_DATA, it, t);
        return it;
    }

    /** Сборщик: поза каждого submitItem (вещь в руке и не-череп на голове). */
    static SubmitNodeCollector collector(List<Matrix4f> poses) {
        return (SubmitNodeCollector) Proxy.newProxyInstance(StandsCheck.class.getClassLoader(), new Class<?>[] {SubmitNodeCollector.class}, (o, m, a) -> {
            if (m.getName().equals("submitItem")) poses.add(new Matrix4f(((PoseStack) a[0]).last().pose()));
            Class<?> r = m.getReturnType();
            if (r == boolean.class) return Boolean.FALSE;
            if (r == int.class) return 0;
            return r == float.class ? (Object) 0f : null;
        });
    }

    /** Поза вещи после слоя руки (head=false) или головы; стек поз и суставы после слоя — как до. */
    static Matrix4f layer(ArmorStandArmorModel m, ArmorStandRenderState s, ItemStack it, boolean head) {
        m.setupAnim(s);
        ModelPart p = head ? m.head : m.rightArm;
        float ax = p.xRot, ay = p.yRot, az = p.zRot;
        var poses = new ArrayList<Matrix4f>();
        var ps = new PoseStack();
        if (head) {
            s.headEquipment = it;
            s.headItem.clear();
            s.headItem.newLayer();
            new CustomHeadLayer<ArmorStandRenderState, ArmorStandArmorModel>(() -> m, EntityModelSet.EMPTY, null).submit(ps, collector(poses), 0xF000F0, s, 0, 0);
        } else {
            s.rightHandItemStack = it;
            s.rightHandItemState.clear();
            s.rightHandItemState.newLayer();
            new ItemInHandLayer<ArmorStandRenderState, ArmorStandArmorModel>(() -> m).submit(ps, collector(poses), 0xF000F0, s, 0, 0);
        }
        ok(poses.size() == 1, "слой: вещей " + poses.size());
        ok(ps.last().pose().equals(new Matrix4f(), 0) && ps.isEmpty(), "стек поз после слоя не пуст");
        ok(p.xRot == ax && p.yRot == ay && p.zRot == az, "углы сустава после слоя не вернулись");
        return poses.get(0);
    }

    /** Теги и компоненты предметов, как Placing.tags: без них new ItemStack не создаётся. */
    static void components() throws Exception {
        var pack = net.minecraft.server.packs.repository.ServerPacksSource.createVanillaPackSource();
        try (var rm = new net.minecraft.server.packs.resources.MultiPackResourceManager(net.minecraft.server.packs.PackType.SERVER_DATA, List.of(pack.fullResources()))) {
            for (var t : net.minecraft.tags.TagLoader.loadTagsForExistingRegistries(rm,
                net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(net.minecraft.core.registries.BuiltInRegistries.REGISTRY))) t.apply();
        }
        net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(net.minecraft.data.registries.VanillaRegistries.createWorldLookup())
            .forEach(c -> c.apply());
    }

    record Shot(String name, boolean small, boolean head, Rotations pose, String fit, Matrix4f plain, Matrix4f fitted) {}

    public static void main(String[] a) throws Exception {
        Path shot = Path.of(a.length > 0 ? a[0] : "stands-shot.png");
        SharedConstants.tryDetectVersion(); // состояние стойки — сущность игры: нужны реестры
        Bootstrap.bootStrap();
        components();
        // 1. разбор «hoka» как 1.8.9
        for (String t : new String[] {"0.5 0 -1 0 90 0 2", "0 0.25 0 10 20 30 1.6 -90 0 15", "1 2", "a b c", "0.45 -0.05 -0.2 85 -10 15 1.35", "1 2 3 4 5 6 7 8"}) {
            ok(Arrays.equals(Stands.fit(t), fit189(t)), "разбор «" + t + "»: " + Arrays.toString(Stands.fit(t)));
        }
        // 2. точка хвата и place: суставы настоящей модели 26 (большая стойка) против hold 1.8.9
        var rnd = new Random(189);
        var big = model(false);
        for (int i = 0; i < 200; i++) {
            var r = new Rotations(rnd.nextFloat() * 360 - 180, rnd.nextFloat() * 360 - 180, rnd.nextFloat() * 360 - 180);
            big.setupAnim(state(false, r, r));
            for (boolean head : new boolean[] {false, true}) {
                ModelPart p = head ? big.head : big.rightArm;
                float[] h26 = Stands.hold(big.root(), p, head), h189 = hold189(joint(p), head, false);
                ok(near(h26, h189, 1e-4f), "точка хвата " + (head ? "головы" : "руки") + " " + r + ": " + Arrays.toString(h26) + " против " + Arrays.toString(h189));
                float[] q = {rnd.nextFloat() * 2 - 1, rnd.nextFloat() * 2 - 1, rnd.nextFloat() * 2 - 1, rnd.nextFloat() * 360 - 180, rnd.nextFloat() * 360 - 180,
                    rnd.nextFloat() * 360 - 180, 0.2f + rnd.nextFloat() * 3};
                for (float k : new float[] {1, 0.5f}) {
                    var ps = new PoseStack();
                    Stands.place(ps, q, h26, k);
                    ok(near(ps.last().pose(), place189(q, h189, k), 1e-4f), "place " + Arrays.toString(q) + " k=" + k);
                }
            }
        }
        big.rightArm.visible = false;
        ok(near(Stands.hold(big.root(), big.rightArm, false), hold189(joint(big.rightArm), false, false), 0), "рука без показа — точка как есть");
        var small = model(true);
        for (int i = 0; i < 200; i++) {
            var r = new Rotations(rnd.nextFloat()*360-180, rnd.nextFloat()*360-180, rnd.nextFloat()*360-180);
            small.setupAnim(state(true,r,r));
            for (boolean head : new boolean[]{true,false}) {
                ModelPart p = head ? small.head : small.rightArm;
                ok(near(Stands.smallHold(p,head),hold189(joint(p),head,true),1e-5f), "точка малой стойки " + r);
            }
        }

        // 3. настоящие слои 26 под правками (-javaagent)
        var shots = new ArrayList<Shot>();
        if (PatchesStands.installed != null) {
            Class.forName("net.minecraft.client.renderer.entity.layers.ItemInHandLayer", false, StandsCheck.class.getClassLoader());
            Class.forName("net.minecraft.client.renderer.entity.layers.CustomHeadLayer", false, StandsCheck.class.getClassLoader());
            for (var p : PatchesStands.PATCHES) ok(PatchesStands.installed.applied.contains(p.id()), "правка " + p.id() + " не применена");
            // вещи стоек SAO (sao-test/module/stands), отвязанная рука, маленькая стойка, свой предмет
            Object[][] cases = {
                {"рука SAO 1", false, false, new Rotations(-70, 0, -70), "0.45 -0.05 -0.2 85 -10 15 1.35", false},
                {"рука SAO 2", false, false, new Rotations(-40, 0, -20), "-0.05 -0.15 0 -30 0 55 1.55", false},
                {"голова SAO", false, true, new Rotations(0, 0, 0), "0 0 0 0 0 0 1.6", false},
                {"голова повёрнута", false, true, new Rotations(25, 30, 0), "0.1 0.2 -0.1 10 45 5 1.2", false},
                {"рука отвязана", false, false, new Rotations(-90, 20, 0), "0.5 0 -1 0 90 0 2 -15 0 10", false},
                {"маленькая: голова SAO", true, true, new Rotations(0, 0, 0), "0 0 0 0 0 0 2.9", false},
                {"маленькая: рука", true, false, new Rotations(-40, 0, -20), "0.2 0.1 0 0 45 0 1.5", false},
                {"свой предмет 5100", false, false, new Rotations(-15, 0, 10), "0 0.25 0 10 20 30 1.6", true}};
            for (Object[] c : cases) {
                String name = (String) c[0];
                boolean sm = (Boolean) c[1], head = (Boolean) c[2], own = (Boolean) c[5];
                Rotations r = (Rotations) c[3];
                String fit = (String) c[4];
                float[] q = fit189(fit);
                var m = model(sm);
                // без fit — обычная вещь (у отвязанной — рука в углах отвязки: так вещь висела в миг отвязки)
                Rotations base = q.length == 10 ? new Rotations(q[7], q[8], q[9]) : r;
                Matrix4f plain = layer(m, state(sm, head ? base : r, head ? r : base), stack(null, own), head);
                m.setupAnim(state(sm, head ? base : r, head ? r : base));
                ModelPart p = head ? m.head : m.rightArm;
                float[] h = sm ? hold189(joint(p), head, true) : Stands.hold(m.root(), p, head);
                if (!sm) ok(near(h, hold189(joint(p), head, false), 1e-4f), name + ": точка хвата");
                Matrix4f fitted = layer(m, state(sm, r, r), stack(fit, own), head);
                Matrix4f want = place189(q, h, sm ? 0.5f : 1).mul(plain, new Matrix4f());
                ok(near(fitted, want, 2e-4f), name + ": поза с fit\n" + fitted + "\nждали\n" + want);
                if (!head) { // fit вещи в руке не трогает голову
                    var s2 = state(sm, r, r);
                    s2.rightHandItemStack = stack(fit, own);
                    ok(near(layer(m, s2, stack(null, own), true), layer(m, state(sm, r, r), stack(null, own), true), 0), name + ": fit руки не трогает голову");
                }
                System.out.println("  " + name + ": fit «" + fit + "» — поза = fit 1.8.9 × обычная");
                shots.add(new Shot(name, sm, head, r, fit, plain, fitted));
            }
            // не стойка (игрок) — слои как в игре: правка ничего не делает
            var ps = new PoseStack();
            Stands.handIn(new ItemInHandLayer<ArmorStandRenderState, ArmorStandArmorModel>(() -> big), new net.minecraft.client.renderer.entity.state.ArmedEntityRenderState(),
                stack("1 1 1 0 0 0 2", false), net.minecraft.world.entity.HumanoidArm.RIGHT, ps);
            Stands.out(ps);
            ok(ps.isEmpty() && ps.last().pose().equals(new Matrix4f(), 0), "не стойка — поза не тронута");
            draw(shots, shot);
            System.out.println("снимок: " + shot.toAbsolutePath());
        } else System.out.println("правки PatchesStands и слои не проверены (нет -javaagent)");
        System.out.println("fit стоек как 1.8.9: проверок " + checks + " (разбор, точка хвата, place, слои руки и головы, отвязка, маленькая, свой предмет)");
    }

    // ---------- снимок: стойка спереди и сбоку, вещь без fit (синяя) и с fit (красная) ----------

    static void draw(List<Shot> shots, Path out) throws Exception {
        int cw = 220, ch = 260, cols = 4, rows = (shots.size() + cols - 1) / cols;
        var img = new BufferedImage(cols * cw * 2, rows * ch, BufferedImage.TYPE_INT_RGB);
        var g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(0xF4F1E8));
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        for (int i = 0; i < shots.size(); i++) {
            Shot s = shots.get(i);
            for (int v = 0; v < 2; v++) {
                int ox = (i % cols) * cw * 2 + v * cw, oy = (i / cols) * ch;
                g.setColor(new Color(0xCCC6B4));
                g.drawRect(ox, oy, cw - 1, ch - 1);
                g.setColor(Color.DARK_GRAY);
                g.drawString(s.name() + (v == 0 ? " — спереди" : " — сбоку"), ox + 6, oy + 14);
                double sc = 90, cx = ox + cw / 2.0, cy = oy + 30;
                int view = v;
                java.util.function.Function<Vector3f, Point> pr = p -> new Point((int) (cx + (view == 0 ? p.x : -p.z) * sc), (int) (cy + (p.y + 0.0) * sc));
                var m = model(s.small());
                m.setupAnim(state(s.small(), s.head() ? s.pose() : new Rotations(0, 0, 0), s.head() ? new Rotations(-10, 0, 10) : s.pose()));
                g.setColor(new Color(0x8A7F6A));
                m.root().visit(new PoseStack(), (pose, path, idx, cube) -> {
                    float[][] c = new float[8][];
                    for (int k = 0; k < 8; k++) {
                        var p = pose.pose().transformPosition(((k & 1) == 0 ? cube.minX : cube.maxX) / 16, ((k & 2) == 0 ? cube.minY : cube.maxY) / 16,
                            ((k & 4) == 0 ? cube.minZ : cube.maxZ) / 16, new Vector3f());
                        c[k] = new float[] {p.x, p.y, p.z};
                    }
                    for (int k = 0; k < 8; k++) for (int b = 1; b < 8; b <<= 1) if ((k & b) == 0) {
                        Point A = pr.apply(new Vector3f(c[k][0], c[k][1], c[k][2])), B = pr.apply(new Vector3f(c[k | b][0], c[k | b][1], c[k | b][2]));
                        g.drawLine(A.x, A.y, B.x, B.y);
                    }
                });
                quad(g, s.plain(), pr, new Color(0x3366CC));
                quad(g, s.fitted(), pr, new Color(0xCC3322));
                g.setColor(Color.DARK_GRAY);
                if (v == 0) g.drawString(s.fit(), ox + 6, oy + ch - 8);
            }
        }
        g.dispose();
        Files.createDirectories(out.toAbsolutePath().getParent());
        javax.imageio.ImageIO.write(img, "png", out.toFile());
    }

    /** Вещь — плоский квадрат 1×1 в её позе (как плоский предмет до своих поворотов display). */
    static void quad(Graphics2D g, Matrix4f m, java.util.function.Function<Vector3f, Point> pr, Color c) {
        float[][] q = {{-0.5f, -0.5f}, {0.5f, -0.5f}, {0.5f, 0.5f}, {-0.5f, 0.5f}};
        var poly = new Polygon();
        for (float[] p : q) {
            Point s = pr.apply(m.transformPosition(p[0], p[1], 0, new Vector3f()));
            poly.addPoint(s.x, s.y);
        }
        g.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), 90));
        g.fillPolygon(poly);
        g.setColor(c);
        g.drawPolygon(poly);
    }
}
