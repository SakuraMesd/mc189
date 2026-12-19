package honoka.loader26;

import com.google.gson.*;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.item.*;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Модели предметов на ходу (перенос LiveItems + Mc189Sprite 1.8.9, docs/ITEMS-V1.md §12). В 1.8.9 новый пакет во время
 * игры дописывал текстуры в запас атласа (512×512) и клал модели в готовый реестр — иначе перезагрузка ресурсов (5 с).
 * В 26 атлас не нужен вовсе: у каждой сетки свои текстуры (TextureManager, Panels.upload) и своя модель ItemModel,
 * которую отдаёт правка ModelManager.getItemModel; новый пакет — изменившиеся модели и текстуры заменяются сразу,
 * без перезагрузки ресурсов и без зависания. Модель — слой «особой» отрисовки (как сундук/щит у игры): повороты вида
 * (ItemTransforms из display), затем сетка в долях блока (−0.5 до центра) или оснастка с анимацией (ItemRigs).
 */
final class LiveItems {
    /** что сейчас в игре: id → модель */
    static final Map<Integer, Model> models = new ConcurrentHashMap<>();
    /** текстуры в игре: ключ → (PNG, Identifier) */
    static final Map<String, Tex> tex = new ConcurrentHashMap<>();
    static int version, updated;

    record Tex(byte[] png, Identifier id) {}

    /** Сетка, готовая к отрисовке: по текстурам — четырёхугольники {x y z u v ×4, nx ny nz, цвет}. */
    static final class Mesh {
        final String[] tex;
        final List<List<float[]>> quads = new ArrayList<>();
        final float[] lo = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE}, hi = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        int count;

        Mesh(String[] tex) {
            this.tex = tex;
            for (int i = 0; i < tex.length; i++) quads.add(new ArrayList<>());
        }
    }

    /** Свой предмет: повороты вида и сетка или оснастка. */
    static final class Model implements ItemModel {
        final int id;
        final String key;
        final Mesh mesh;
        final ItemRigs.Item rig;
        final ModelRenderProperties props;
        final Supplier<Vector3fc[]> extents;

        Model(int id, String key, Mesh mesh, ItemRigs.Item rig, ModelRenderProperties props) {
            this.id = id;
            this.key = key;
            this.mesh = mesh;
            this.rig = rig;
            this.props = props;
            float[] lo = mesh.count > 0 ? mesh.lo : new float[] {0, 0, 0}, hi = mesh.count > 0 ? mesh.hi : new float[] {1, 1, 1};
            Vector3fc[] c = new Vector3fc[8];
            for (int i = 0; i < 8; i++) c[i] = new Vector3f((i & 1) == 0 ? lo[0] : hi[0], (i & 2) == 0 ? lo[1] : hi[1], (i & 4) == 0 ? lo[2] : hi[2]).sub(.5f, .5f, .5f);
            this.extents = () -> c;
        }

        @Override
        public void update(ItemStackRenderState st, ItemStack stack, ItemModelResolver r, ItemDisplayContext ctx, ClientLevel level, ItemOwner owner, int seed) {
            st.appendModelIdentityElement(this);
            var layer = st.newLayer();
            if (stack.hasFoil()) {
                layer.setFoilType(ItemStackRenderState.FoilType.STANDARD);
                st.setAnimated();
                st.appendModelIdentityElement(ItemStackRenderState.FoilType.STANDARD);
            }
            if (rig != null) st.setAnimated(); // анимация крутится всегда: в руке, в слоте, на земле
            layer.setExtents(extents);
            layer.setLocalTransform(CENTER);
            layer.setupSpecialModel(RENDER, this);
            props.applyToLayer(layer, ctx);
        }

        /** Отрисовка в долях блока (после поворотов вида и сдвига на −0.5). */
        void draw(PoseStack ps, SubmitNodeCollector out, int light, int overlay) {
            if (rig != null && ItemRigs.draw(rig, ps, out, light)) return;
            for (int t = 0; t < mesh.tex.length; t++) {
                var qs = mesh.quads.get(t);
                Identifier id = texture(mesh.tex[t]);
                if (qs.isEmpty() || id == null) continue;
                out.submitCustomGeometry(ps, RenderTypes.itemCutout(id), (pose, v) -> {
                    for (float[] q : qs)
                        for (int k = 0; k < 4; k++)
                            v.addVertex(pose, q[k * 5], q[k * 5 + 1], q[k * 5 + 2]).setColor((int) q[23], (int) q[23], (int) q[23], 255).setUv(q[k * 5 + 3], q[k * 5 + 4])
                                .setOverlay(overlay).setLight(light).setNormal(pose, q[20], q[21], q[22]);
                });
            }
            drawn++;
        }
    }

    static volatile int drawn;
    static final Matrix4f CENTER = new Matrix4f().translation(-.5f, -.5f, -.5f);

    static final SpecialModelRenderer<Model> RENDER = new SpecialModelRenderer<>() {
        @Override
        public void submit(Model m, PoseStack ps, SubmitNodeCollector out, int light, int overlay, boolean foil, int outline) {
            if (m != null) m.draw(ps, out, light, overlay);
        }

        @Override
        public void getExtents(Consumer<Vector3fc> out) {}

        @Override
        public Model extractArgument(ItemStack s) {
            return null;
        }
    };

    /** Модель предмета id (строится при первом обращении). */
    static Model model(int id) {
        Model m = models.get(id);
        if (m == null) {
            m = build(id);
            models.put(id, m);
        }
        return m;
    }

    /** Новый пакет: модели, у которых что-то поменялось, — заново; текстуры с новым содержимым — новым ключом. */
    static synchronized void update() {
        long t0 = System.nanoTime();
        var keep = Items.textures;
        int modelsN = 0;
        Set<String> redone = new HashSet<>();
        for (var e : new ArrayList<>(tex.entrySet())) {
            String k = e.getKey();
            if (k.equals(UNKNOWN)) continue;
            byte[] now = keep.get(k);
            if (now == null || !Arrays.equals(now, e.getValue().png())) {
                tex.remove(k);
                release(e.getValue().id());
                redone.add(k);
            }
        }
        for (var e : new ArrayList<>(models.entrySet())) {
            Model fresh = build(e.getKey()), was = e.getValue();
            if (!fresh.key.equals(was.key) || Arrays.stream(was.mesh.tex).anyMatch(redone::contains)) {
                models.put(e.getKey(), fresh); // новый объект — новая «личность» модели: значки в окнах перерисуются
                modelsN++;
            }
        }
        int texN = redone.size();
        updated++;
        Log.line("[items] на ходу: моделей " + modelsN + ", текстур заменено " + texN + ", " + (System.nanoTime() - t0) / 1000000 + " мс");
    }

    static void release(Identifier id) {
        try {
            if (id != null && Items.cacheDir == null) Panels.release(id);
        } catch (RuntimeException e) {
            Log.often("items:release", "[items] текстура " + id + ": " + e);
        }
    }

    static final String UNKNOWN = "items/mc189_unknown";

    /** Текстура в игре (первая отрисовка — загрузка); null — нет или не читается. */
    static Identifier texture(String k) {
        Tex t = tex.get(k);
        if (t != null) return t.id();
        byte[] png = k.equals(UNKNOWN) ? Items.unknownPng() : Items.textures.get(k);
        if (png == null) return null;
        var id = Identifier.fromNamespaceAndPath("honoka", "items26/" + k.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9/._-]", "_") + "_" + (++version));
        try {
            Panels.upload(id, png, false);
        } catch (Exception e) {
            Log.often("items:tex:" + k, "[items] текстура " + k + ": " + e);
            return null;
        }
        tex.put(k, new Tex(png, id));
        return id;
    }

    /** Модель по описанию: сетка (или кубик «неизвестный предмет»), оснастка, повороты. */
    static Model build(int id) {
        JsonObject m = Items.mesh(id);
        boolean tool = Items.isTool(id);
        Mesh mesh = m != null ? mesh(m) : unknownMesh();
        ItemRigs.Item rig = ItemRigs.get(id);
        var props = new ModelRenderProperties(true, null, Items.transforms(m != null ? m.get("display") : null, tool && m != null));
        String key = m == null ? "?" : tool + m.toString() + (rig != null ? "rig" : "");
        return new Model(id, key, mesh, rig, props);
    }

    /** Сетка с сервера: [текстура, (x y z u v)×4, nx ny nz] в долях блока; без display — вписать в блок (как BBModels.build 1.8.9). */
    static Mesh mesh(JsonObject m) {
        JsonArray names = m.getAsJsonArray("tex"), quads = m.getAsJsonArray("quads");
        String[] tx = new String[names.size()];
        for (int i = 0; i < tx.length; i++) tx[i] = names.get(i).getAsString();
        var out = new Mesh(tx);
        float[] fit = Items.fit(m);
        for (JsonElement e : quads) {
            JsonArray q = e.getAsJsonArray();
            if (q.size() < 24) continue;
            float[] v = new float[24];
            for (int k = 0; k < 4; k++) {
                int o = 1 + k * 5;
                float x = q.get(o).getAsFloat(), y = q.get(o + 1).getAsFloat(), z = q.get(o + 2).getAsFloat();
                if (fit != null) {
                    x = x * fit[0] + fit[1];
                    y = y * fit[0] + fit[2];
                    z = z * fit[0] + fit[3];
                }
                v[k * 5] = x;
                v[k * 5 + 1] = y;
                v[k * 5 + 2] = z;
                v[k * 5 + 3] = q.get(o + 3).getAsFloat();
                v[k * 5 + 4] = q.get(o + 4).getAsFloat();
                grow(out, x, y, z);
            }
            float nx = q.get(21).getAsFloat(), ny = q.get(22).getAsFloat(), nz = q.get(23).getAsFloat();
            v[20] = nx;
            v[21] = ny;
            v[22] = nz;
            v[23] = shade(nx, ny, nz);
            out.quads.get(Math.clamp(q.get(0).getAsInt(), 0, tx.length - 1)).add(v);
            out.count++;
        }
        return out;
    }

    /** Затенение граней как у игры 1.8.9: верх 1.0, низ 0.5, север/юг 0.8, запад/восток 0.6 — по нормали. */
    static float shade(float nx, float ny, float nz) {
        float s = nx * nx * 0.6f + nz * nz * 0.8f + ny * ny * (ny > 0 ? 1f : 0.5f);
        return Math.max(0, Math.min(255, (int) (s * 255f))); // яркость серого 0..255
    }

    static void grow(Mesh m, float x, float y, float z) {
        m.lo[0] = Math.min(m.lo[0], x);
        m.lo[1] = Math.min(m.lo[1], y);
        m.lo[2] = Math.min(m.lo[2], z);
        m.hi[0] = Math.max(m.hi[0], x);
        m.hi[1] = Math.max(m.hi[1], y);
        m.hi[2] = Math.max(m.hi[2], z);
    }

    /** Кубик 0..1 с текстурой «?» — у предмета без описания или без модели (как mc189_unknown 1.8.9). */
    static Mesh unknownMesh() {
        var out = new Mesh(new String[] {UNKNOWN});
        int[][][] faces = {
            {{0, 0, 1}, {0, 0, 0}, {1, 0, 0}, {1, 0, 1}}, {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}},
            {{1, 1, 0}, {1, 0, 0}, {0, 0, 0}, {0, 1, 0}}, {{0, 1, 1}, {0, 0, 1}, {1, 0, 1}, {1, 1, 1}},
            {{0, 1, 0}, {0, 0, 0}, {0, 0, 1}, {0, 1, 1}}, {{1, 1, 1}, {1, 0, 1}, {1, 0, 0}, {1, 1, 0}}};
        float[][] n = {{0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}};
        float[][] uv = {{0, 0}, {0, 1}, {1, 1}, {1, 0}};
        for (int f = 0; f < 6; f++) {
            float[] v = new float[24];
            for (int k = 0; k < 4; k++) {
                for (int i = 0; i < 3; i++) v[k * 5 + i] = faces[f][k][i];
                v[k * 5 + 3] = uv[k][0];
                v[k * 5 + 4] = uv[k][1];
                grow(out, v[k * 5], v[k * 5 + 1], v[k * 5 + 2]);
            }
            v[20] = n[f][0];
            v[21] = n[f][1];
            v[22] = n[f][2];
            v[23] = shade(n[f][0], n[f][1], n[f][2]);
            out.quads.get(0).add(v);
            out.count++;
        }
        return out;
    }

    private LiveItems() {}
}
