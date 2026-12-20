package honoka.loader26;

import com.google.gson.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import net.minecraft.client.resources.model.cuboid.ItemTransform;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Проверка своих предметов без игры (пакет W3-items-hands): пакет настоящего сервера (bundle.z из
 * `MC26_ITEMS_OUT=<папка> cargo test -p server26 real_bundle`), хэш, части honoka:itemsp, кэш на диске и обратно,
 * сборка моделей LiveItems (сетки, подгонка, повороты display/по умолчанию, «неизвестный предмет»), замена на ходу
 * (изменилась текстура — только её модель новая), оснастка с анимацией ItemRigs (тестовый предмет с rig НПС), рамка
 * редкости, правки PatchesItems (под -javaagent) и снимки значков (вид gui) — в папку снимков.
 * args: &lt;bundle.z&gt; &lt;оснастка .rig.json&gt; &lt;папка снимков&gt;
 */
final class ItemsCheck {
    static int checks;

    static void ok(boolean c, String what) {
        if (!c) throw new AssertionError(what);
        checks++;
    }

    static void reset(Path cache) {
        Items.defs = Map.of();
        Items.textures = Map.of();
        Items.hash = null;
        Items.cacheTried = false;
        Items.cacheDir = cache;
        Items.parts = null;
        LiveItems.models.clear();
        LiveItems.tex.clear();
        ItemRigs.cache.clear();
    }

    public static void main(String[] a) throws Exception {
        if (a.length < 3) throw new IllegalArgumentException("ItemsCheck <bundle.z> <rig.json> <shots>");
        byte[] z = Files.readAllBytes(Path.of(a[0]));
        Path tmp = Files.createTempDirectory("items26"), shots = Path.of(a[2]);
        Files.createDirectories(shots);
        try {
            run(z, Files.readString(Path.of(a[1])), tmp, shots);
        } finally {
            Items.delete(tmp);
        }
        System.out.println("свои предметы как 1.8.9: проверок " + checks + " (пакет, хэш, части, кэш, модели, на ходу, анимация, рамка, правки), снимки в " + shots);
    }

    static void run(byte[] z, String rigJson, Path tmp, Path shots) throws Exception {
        // 1. пакет целиком
        reset(tmp.resolve("a"));
        Items.receive(z);
        ok(Items.hashOk && Items.hash != null && Items.hash.length() == 64, "хэш пакета: " + Items.hash + " ok=" + Items.hashOk);
        int n = Items.defs.size();
        ok(n >= 40, "предметов " + n);
        String hash = Items.hash;
        ok(HexFormat.of().formatHex(Items.have()).equals(hash), "itemshave = хэш пакета");
        int meshes = 0, tools = 0;
        for (int id : Items.defs.keySet()) {
            if (Items.mesh(id) != null) meshes++;
            if (Items.isTool(id)) tools++;
        }
        ok(meshes == n && tools >= 2, "сетки " + meshes + "/" + n + ", инструментов " + tools);

        // 2. части honoka:itemsp в любом порядке — тот же пакет
        reset(tmp.resolve("b"));
        int parts = 3, len = (z.length + parts - 1) / parts;
        for (int i : new int[] {2, 0, 1}) {
            byte[] p = Arrays.copyOfRange(z, i * len, Math.min(z.length, (i + 1) * len));
            byte[] m = new byte[p.length + 4];
            m[1] = (byte) i;
            m[3] = (byte) parts;
            System.arraycopy(p, 0, m, 4, p.length);
            ok(Items.defs.isEmpty(), "до последней части пакет не применён");
            Items.onPayload("itemsp", m);
        }
        ok(hash.equals(Items.hash) && Items.defs.size() == n, "части: " + Items.hash);

        // 3. кэш: новый запуск читает с диска то же
        reset(tmp.resolve("b"));
        ok(Items.hash == null, "сброс");
        Items.loadCache();
        ok(hash.equals(Items.hash) && Items.defs.size() == n && Items.textures.size() > 0, "кэш: " + Items.hash + ", " + Items.defs.size());
        // битый кэш (нет текстуры) — хэш не годится, сервер пришлёт заново
        Path some;
        try (var s = Files.walk(tmp.resolve("b/textures"))) {
            some = s.filter(p -> p.toString().endsWith(".png")).findFirst().orElseThrow();
        }
        Files.delete(some);
        reset(tmp.resolve("b"));
        Items.loadCache();
        ok(Items.hash == null && Arrays.equals(Items.have(), new byte[32]), "битый кэш — нули в itemshave");

        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        StandsCheck.components();
        // 4. модели
        reset(tmp.resolve("c"));
        Items.receive(z);
        var tab = net.minecraft.core.registries.BuiltInRegistries.CREATIVE_MODE_TAB.getValue(Own.TAB);
        ok(tab != null,"Cadance");
        for (var list : java.util.List.of(tab.getDisplayItems(),tab.getSearchTabDisplayItems())) {
            var found = new java.util.HashSet<Integer>();
            for (var stack : list) {
                var tag = Items.tag(stack);
                if (tag == null) continue;
                int id = tag.getIntOr("id",-1);
                ok(found.add(id), "дубль " + id);
                if (Items.isTool(id)) {
                    ok(stack.getMaxStackSize()==1 && stack.getMaxDamage()>0 && tag.getFloatOr("spd",0)>0,"бур");
                    ok(stack.getDestroySpeed(net.minecraft.world.level.block.Blocks.STONE.defaultBlockState())==tag.getFloatOr("spd",0),"скорость камня");
                    ok(stack.getDestroySpeed(net.minecraft.world.level.block.Blocks.OAK_LOG.defaultBlockState())==1f,"дерево");
                }
            }
            ok(found.equals(Items.defs.keySet()),"вкладка и поиск: " + found);
        }
        int quads = 0;
        for (int id : Items.defs.keySet()) {
            var m = LiveItems.model(id);
            ok(m.mesh.count > 0 && m.rig == null, "модель " + id);
            for (var q : m.mesh.quads) for (float[] v : q) ok(v[23] >= 120 && v[23] <= 255, "затенение " + v[23]);
            if (Items.fit(Items.mesh(id)) != null)
                ok(m.mesh.lo[0] > -1e-3 && m.mesh.hi[0] < 1 + 1e-3 && m.mesh.lo[1] > -1e-3 && m.mesh.hi[1] < 1 + 1e-3, "вписано в блок " + id);
            quads += m.mesh.count;
        }
        int tool = Items.defs.keySet().stream().filter(Items::isTool).sorted().findFirst().orElseThrow();
        int mat = Items.defs.keySet().stream().filter(i -> !Items.isTool(i)).sorted().findFirst().orElseThrow();
        var tt = LiveItems.model(tool).props.transforms();
        var mt = LiveItems.model(mat).props.transforms();
        JsonObject tm = Items.mesh(tool);
        if (tm.get("display") == null || !tm.get("display").isJsonObject())
            ok(near(tt.firstPersonRightHand(), 0, -90, 25, 1.13f / 16, 3.2f / 16, 1.13f / 16, .68f), "инструмент в руке — как ванильная кирка");
        JsonObject mm = Items.mesh(mat);
        if (mm.get("display") == null || !mm.get("display").isJsonObject())
            ok(near(mt.gui(), 30, 225, 0, 0, 0, 0, .625f), "материал в окне — как блок");
        var unk = LiveItems.model(5997);
        ok(unk.mesh.count == 6 && unk.mesh.tex[0].equals(LiveItems.UNKNOWN), "неизвестный предмет — кубик «?»");
        ok(Items.model(null, net.minecraft.resources.Identifier.parse("honoka:item_" + mat)) == LiveItems.model(mat), "getItemModel(honoka:item_N) — своя модель");
        ok(Items.model(null, net.minecraft.resources.Identifier.parse("minecraft:stone")) == null, "чужие модели не трогаем");

        // 4б. снимки значков (вид gui, как в слоте)
        int shot = 0;
        for (int id : new TreeSet<>(Items.defs.keySet())) if (shot++ < 8 || Items.isTool(id)) shot(id, shots.resolve(id + ".png"));
        shot(5997, shots.resolve("unknown.png"));
        // 5. на ходу: поменялась одна текстура — новая только её модель, прочие те же
        Map<Integer, LiveItems.Model> before = new HashMap<>(LiveItems.models);
        String key = Items.mesh(mat).getAsJsonArray("tex").get(0).getAsString();
        LiveItems.tex.put(key, new LiveItems.Tex(Items.textures.get(key), null)); // «в игре»
        var obj = unpack(z);
        var texs = obj.getAsJsonObject("textures");
        texs.addProperty(key, Base64.getEncoder().encodeToString(Items.unknownPng()));
        Items.apply(obj, decode(texs));
        int changed = 0;
        for (var e : before.entrySet()) if (LiveItems.models.get(e.getKey()) != e.getValue()) changed++;
        ok(LiveItems.models.get(mat) != before.get(mat) && changed == 1 && !LiveItems.tex.containsKey(key), "на ходу заменена 1 модель, а не " + changed);

        // 6. оснастка с анимацией: тестовый предмет 5990 с rig модели НПС (своих анимированных предметов пока нет)
        var rig = JsonParser.parseString(rigJson).getAsJsonObject();
        rig.add("off", JsonParser.parseString("[8,0,8]"));
        var test = new JsonObject();
        test.addProperty("id", 5990);
        test.addProperty("key", "test_anim");
        test.addProperty("name", "Тест анимации");
        test.add("mesh", Items.mesh(mat).deepCopy());
        test.add("rig", rig);
        obj.getAsJsonArray("items").add(test);
        Items.apply(obj, decode(texs));
        var ri = ItemRigs.get(5990);
        ok(ri != null && ri.anim != null && LiveItems.model(5990).rig == ri, "оснастка предмета: " + (ri == null ? null : ri.anim));
        float[][] p0 = ItemRigs.pose(ri, 0), p1 = ItemRigs.pose(ri, (long) (ri.anim.len * 0.37e9));
        ok(!Arrays.deepEquals(p0, p1), "анимация идёт (" + ri.anim.name + ", " + ri.anim.len + " с)");
        ok(ItemRigs.get(mat) == null, "без rig — обычная сетка");

        // 7. рамка редкости (custom_data mc189.r)
        var t = new CompoundTag();
        ok(Items.frameOf(t) == 0 && Items.frameOf(null) == 0, "без r — без рамки");
        for (int r = 0; r <= 5; r++) {
            t.putByte("r", (byte) r);
            ok(Items.frameOf(t) == Items.FRAME[r], "рамка r=" + r);
        }

        // 8. правки (под -javaagent): классы игры с методами-местами
        if (PatchesItems.installed != null) {
            for (var p : PatchesItems.PATCHES) Class.forName(p.owner().replace('/', '.'), false, ItemsCheck.class.getClassLoader());
            for (var p : PatchesItems.PATCHES) ok(PatchesItems.installed.applied.contains(p.id()), "правка " + p.id() + " не применена");
        } else System.out.println("правки PatchesItems не проверены (нет -javaagent)");

        System.out.println("предметов " + n + ", четырёхугольников " + quads + ", хэш " + hash.substring(0, 12));
    }

    static boolean near(ItemTransform t, float rx, float ry, float rz, float tx, float ty, float tz, float s) {
        float[] want = {rx, ry, rz, tx, ty, tz, s};
        float[] got = {t.rotation().x(), t.rotation().y(), t.rotation().z(), t.translation().x(), t.translation().y(), t.translation().z(), t.scale().x()};
        for (int i = 0; i < 7; i++) if (Math.abs(want[i] - got[i]) > 1e-4) return false;
        return true;
    }

    static JsonObject unpack(byte[] z) throws Exception {
        var in = new java.util.zip.InflaterInputStream(new ByteArrayInputStream(z));
        return JsonParser.parseString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
    }

    static Map<String, byte[]> decode(JsonObject t) {
        Map<String, byte[]> m = new HashMap<>();
        for (var e : t.entrySet()) m.put(e.getKey(), Base64.getDecoder().decode(e.getValue().getAsString()));
        return m;
    }

    /** Значок 128×128 в виде gui: поворот вида, −0.5, ортогональная проекция, глубина, вырез прозрачного. */
    static void shot(int id, Path file) throws IOException {
        int W = 128;
        var m = LiveItems.model(id);
        var tr = m.props.transforms().getTransform(ItemDisplayContext.GUI);
        var mat = new Matrix4f().translate(tr.translation().x(), tr.translation().y(), tr.translation().z())
            .rotate(new Quaternionf().rotationXYZ((float) Math.toRadians(tr.rotation().x()), (float) Math.toRadians(tr.rotation().y()), (float) Math.toRadians(tr.rotation().z())))
            .scale(tr.scale().x(), tr.scale().y(), tr.scale().z()).mul(LiveItems.CENTER);
        var img = new BufferedImage(W, W, BufferedImage.TYPE_INT_ARGB);
        float[] depth = new float[W * W];
        Arrays.fill(depth, Float.NEGATIVE_INFINITY);
        for (int t = 0; t < m.mesh.tex.length; t++) {
            byte[] png = m.mesh.tex[t].equals(LiveItems.UNKNOWN) ? Items.unknownPng() : Items.textures.get(m.mesh.tex[t]);
            BufferedImage tex = png == null ? null : javax.imageio.ImageIO.read(new ByteArrayInputStream(png));
            if (tex == null) continue;
            for (float[] q : m.mesh.quads.get(t)) {
                double[][] p = new double[4][];
                for (int k = 0; k < 4; k++) {
                    var v = mat.transformPosition(new Vector3f(q[k * 5], q[k * 5 + 1], q[k * 5 + 2]));
                    p[k] = new double[] {W / 2.0 + v.x * W, W / 2.0 - v.y * W, v.z, q[k * 5 + 3], q[k * 5 + 4]};
                }
                double shade = q[23] / 255.0;
                raster(img, depth, new double[][] {p[0], p[1], p[2]}, tex, shade);
                raster(img, depth, new double[][] {p[0], p[2], p[3]}, tex, shade);
            }
        }
        javax.imageio.ImageIO.write(img, "png", file.toFile());
    }

    static void raster(BufferedImage img, float[] depth, double[][] p, BufferedImage tex, double shade) {
        int W = img.getWidth();
        double area = (p[1][0] - p[0][0]) * (p[2][1] - p[0][1]) - (p[2][0] - p[0][0]) * (p[1][1] - p[0][1]);
        if (Math.abs(area) < 1e-9) return;
        int x0 = (int) Math.max(0, Math.floor(Math.min(p[0][0], Math.min(p[1][0], p[2][0])))), x1 = (int) Math.min(W - 1, Math.ceil(Math.max(p[0][0], Math.max(p[1][0], p[2][0]))));
        int y0 = (int) Math.max(0, Math.floor(Math.min(p[0][1], Math.min(p[1][1], p[2][1])))), y1 = (int) Math.min(W - 1, Math.ceil(Math.max(p[0][1], Math.max(p[1][1], p[2][1]))));
        for (int y = y0; y <= y1; y++)
            for (int x = x0; x <= x1; x++) {
                double px = x + .5, py = y + .5;
                double w0 = ((p[1][0] - px) * (p[2][1] - py) - (p[2][0] - px) * (p[1][1] - py)) / area, w1 = ((p[2][0] - px) * (p[0][1] - py) - (p[0][0] - px) * (p[2][1] - py)) / area, w2 = 1 - w0 - w1;
                if (w0 < 0 || w1 < 0 || w2 < 0) continue;
                float zz = (float) (w0 * p[0][2] + w1 * p[1][2] + w2 * p[2][2]);
                if (zz <= depth[y * W + x]) continue;
                double u = w0 * p[0][3] + w1 * p[1][3] + w2 * p[2][3], v = w0 * p[0][4] + w1 * p[1][4] + w2 * p[2][4];
                int argb = tex.getRGB(Math.floorMod((int) Math.floor(u * tex.getWidth()), tex.getWidth()), Math.floorMod((int) Math.floor(v * tex.getHeight()), tex.getHeight()));
                if ((argb >>> 24) < 26) continue;
                depth[y * W + x] = zz;
                int r = (int) (((argb >> 16) & 255) * shade), g = (int) (((argb >> 8) & 255) * shade), b = (int) ((argb & 255) * shade);
                img.setRGB(x, y, 0xFF000000 | r << 16 | g << 8 | b);
            }
    }

    private ItemsCheck() {}
}
