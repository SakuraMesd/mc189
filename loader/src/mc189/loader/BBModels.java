package mc189.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.launchwrapper.Launch;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Модели Blockbench (tools/bbmodel_to_blocks.py → mc189_bb/<id>.json): после того как игра испекла свои модели
 * (ModelBakery.setupModelRegistry, вшито в return), кладём в реестр свои — из готовых четырёхугольников, на 4 поворота
 * и для предмета (уменьшенную в блок). Рисуются в сетке чанка, как обычные блоки: стоят только свои полигоны.
 */
public final class BBModels {
    static final String[] FACINGS = {"north", "east", "south", "west"}; // поворот 0°, 90°, 180°, 270° по часовой
    public static volatile int injected;

    static JsonObject mesh(String id) throws Exception {
        InputStream in = BBModels.class.getResourceAsStream("/mc189_bb/" + id + ".json");
        if (in == null) return null;
        try {
            return new JsonParser().parse(new InputStreamReader(in, "UTF-8")).getAsJsonObject();
        } finally {
            in.close();
        }
    }

    /** Рамка столкновений (при взгляде на север) для Mc189Model. */
    static float[] box(String name) {
        try {
            JsonObject m = mesh(name.substring("mc189_".length()));
            if (m == null) return null;
            JsonArray b = m.getAsJsonArray("box");
            float[] r = new float[6];
            for (int i = 0; i < 6; i++) r[i] = b.get(i).getAsFloat();
            return r;
        } catch (Exception e) {
            return null;
        }
    }

    /** -Dmc189.bb.solid=1: модели со слоем «solid» в mc189_bb/<id>.json — в слой SOLID (по умолчанию все CUTOUT_MIPPED) */
    public static final boolean SOLID = "1".equals(System.getProperty("mc189.bb.solid"));

    /**
     * Не класть грани из "hidden" в mc189_bb/<id>.json — закрытые самой моделью со всех сторон (луч-тест в bbmodel_to_blocks.py).
     * По умолчанию вкл. (без потерь, docs/RENDERER-R2.md «Модели Blockbench: сравнение»); -Dmc189.bb.hidden=0 — выкл.
     */
    public static final boolean HIDDEN = !"0".equals(System.getProperty("mc189.bb.hidden"));

    /** -Dmc189.bb.tiny=1: не класть грани площадью меньше половины тексёля 1/16 (|a×b| < 0.5/256 блока², в координатах модели) */
    public static final boolean TINY = "1".equals(System.getProperty("mc189.bb.tiny"));
    static final float TINY_AREA = 0.5f / 256f;

    /**
     * -Dmc189.bb.itemcache=1: модель-предмет (рука, хотбар, выпавший предмет, рамка) рисуется готовым списком отображения
     * (Mc189ItemCache): RenderItem.renderModel при первом вызове записывает свою же отрисовку в список, дальше — glCallList
     * вместо сотни квадов через Tessellator каждый кадр. Вставка в bjh — HookTransformer.patchItemCache.
     * По умолчанию вкл. (картинка байт в байт, 13.5 → 1.3 мкс на предмет); -Dmc189.bb.itemcache=0 — выкл., ничего не вшивается.
     */
    public static final boolean ITEMCACHE = !"0".equals(System.getProperty("mc189.bb.itemcache"));
    /** Для -Dmc189.bb.itemcache=1: модели-предметы последней сборки реестра (проверка Mc189RenderVerify). */
    public static final List<Object> itemModels = new ArrayList<Object>();
    static int tinyDropped;

    /** Грань q из mc189_bb/<id>.json меньше половины тексёля 1/16 (как stats.py: |(v1−v0)×(v3−v0)|). */
    static boolean tiny(JsonArray q) {
        float x0 = q.get(1).getAsFloat(), y0 = q.get(2).getAsFloat(), z0 = q.get(3).getAsFloat();
        float ax = q.get(6).getAsFloat() - x0, ay = q.get(7).getAsFloat() - y0, az = q.get(8).getAsFloat() - z0;
        float bx = q.get(16).getAsFloat() - x0, by = q.get(17).getAsFloat() - y0, bz = q.get(18).getAsFloat() - z0;
        float cx = ay * bz - az * by, cy = az * bx - ax * bz, cz = ax * by - ay * bx;
        return cx * cx + cy * cy + cz * cz < TINY_AREA * TINY_AREA;
    }

    /**
     * -Dmc189.bb.edgecull=1: грань модели на краю клетки не рисуется и тогда, когда за ней соседняя модель, чья грань
     * на противоположной стороне закрывает тот же прямоугольник (две модели вплотную — шов изнутри не виден).
     * По умолчанию выкл.: такие грани прячет только непрозрачный полный сосед.
     */
    public static final boolean EDGECULL = "1".equals(System.getProperty("mc189.bb.edgecull"));

    /**
     * Для -Dmc189.bb.edgecull=1: прямоугольники граней на краю клетки — [поворот 0..3][сторона EnumFacing 0..5][грань]
     * = {a0, b0, a1, b1} по двум осям стороны (из x, y, z без оси нормали, по порядку). Те же грани, что split кладёт в
     * списки по сторонам (с учётом hidden/tiny). Не прямоугольник по осям — null на всю сторону (её не прячем). null — нет данных.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static float[][][][] edges(String name) {
        try {
            JsonObject m = mesh(name.substring("mc189_".length()));
            if (m == null) return null;
            JsonArray quads = m.getAsJsonArray("quads");
            boolean[] skip = skip(m, quads.size());
            float[][][][] out = new float[4][6][][];
            for (int r = 0; r < 4; r++) {
                List<float[]>[] per = new List[6];
                boolean[] bad = new boolean[6];
                for (int qi = 0; qi < quads.size(); qi++) {
                    if (skip != null && skip[qi]) continue;
                    JsonArray q = quads.get(qi).getAsJsonArray();
                    if (TINY && tiny(q)) continue;
                    int[] d = new int[28];
                    float[][] v = new float[4][];
                    for (int k = 0; k < 4; k++) {
                        int o = 1 + k * 5;
                        float[] p = rot(q.get(o).getAsFloat(), q.get(o + 2).getAsFloat(), r);
                        v[k] = new float[] {p[0], q.get(o + 1).getAsFloat(), p[1]};
                        d[k * 7] = Float.floatToRawIntBits(v[k][0]);
                        d[k * 7 + 1] = Float.floatToRawIntBits(v[k][1]);
                        d[k * 7 + 2] = Float.floatToRawIntBits(v[k][2]);
                    }
                    int side = side(d);
                    if (side < 0) continue;
                    int ax = side < 2 ? 1 : side < 4 ? 2 : 0; // ось нормали
                    int a = ax == 0 ? 1 : 0, b = ax == 2 ? 1 : 2;
                    float a0 = Float.MAX_VALUE, b0 = Float.MAX_VALUE, a1 = -Float.MAX_VALUE, b1 = -Float.MAX_VALUE;
                    for (float[] p : v) {
                        a0 = Math.min(a0, p[a]); a1 = Math.max(a1, p[a]);
                        b0 = Math.min(b0, p[b]); b1 = Math.max(b1, p[b]);
                    }
                    // прямоугольник по осям: каждая вершина — в углу рамки
                    boolean rect = true;
                    for (float[] p : v)
                        if (!(near(p[a], a0) || near(p[a], a1)) || !(near(p[b], b0) || near(p[b], b1))) rect = false;
                    if (!rect) { bad[side] = true; continue; }
                    if (per[side] == null) per[side] = new ArrayList<float[]>();
                    per[side].add(new float[] {a0, b0, a1, b1});
                }
                for (int s = 0; s < 6; s++)
                    if (per[s] != null && !bad[s]) out[r][s] = per[s].toArray(new float[0][]);
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    static boolean near(float x, float y) { return Math.abs(x - y) <= EPS; }

    /**
     * -Dmc189.bb.lod=1: дальняя упрощённая сетка (только рендерер R2). bbmodel_to_blocks.py делит грани модели на главные
     * кубы и «мелочь» ("lod_detail" — номера граней мелочи) и добавляет "lod_far" — грани главных кубов, закрытые только
     * мелочью. Здесь на каждый поворот — три модели {главное, мелочь, только вдали} (Mc189Model.setLod); Mc189Mesher кладёт
     * их в секцию раздельно, а R2 вблизи рисует главное+мелочь (то же, что полная модель), вдали — главное+«только вдали».
     * Реестр игры (ваниль/OptiFine, предмет) — прежняя полная модель. По умолчанию выкл.
     */
    public static final boolean LOD = "1".equals(System.getProperty("mc189.bb.lod"));

    /** Для -Dmc189.bb.lod=1: [поворот][главное, мелочь, только вдали] — Mc189BakedModel; null — у модели нет данных. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static Object[][] lodModels(JsonObject m, JsonArray quads, boolean[] skip, Object[] sprites, Method u, Method v, Constructor<?> kQuad,
                                Object[] faces, Constructor<?> kModel, Object transforms) throws Exception {
        if (!m.has("lod_detail") || !m.has("lod_far")) return null;
        int n = quads.size();
        boolean[] notMain = new boolean[n], notDetail = new boolean[n];
        for (int i = 0; i < n; i++) notMain[i] = notDetail[i] = skip != null && skip[i];
        boolean[] detail = new boolean[n];
        for (com.google.gson.JsonElement e : m.getAsJsonArray("lod_detail")) {
            int i = e.getAsInt();
            if (i >= 0 && i < n) detail[i] = true;
        }
        for (int i = 0; i < n; i++) {
            if (detail[i]) notMain[i] = true;
            else notDetail[i] = true;
        }
        JsonArray far = m.getAsJsonArray("lod_far");
        Object[][] out = new Object[4][3];
        int keepTiny = tinyDropped; // счётчик -Dmc189.bb.tiny=1 — только по полной модели
        for (int r = 0; r < 4; r++) {
            List<Object>[] parts = new List[] {
                    build(quads, notMain, sprites, r, null, u, v, kQuad, faces),
                    build(quads, notDetail, sprites, r, null, u, v, kQuad, faces),
                    build(far, null, sprites, r, null, u, v, kQuad, faces)};
            for (int k = 0; k < 3; k++) {
                List<?>[] sides = new List<?>[6];
                split(parts[k], sides, faces);
                out[r][k] = kModel.newInstance(parts[k], sides, sprites[0], transforms);
            }
        }
        tinyDropped = keepTiny;
        return out;
    }

    /** Какие грани пропустить (по умолчанию — из "hidden"; -Dmc189.bb.hidden=0 — ничего), иначе null. */
    static boolean[] skip(JsonObject m, int n) {
        if (!HIDDEN || !m.has("hidden")) return null;
        boolean[] s = new boolean[n];
        for (com.google.gson.JsonElement e : m.getAsJsonArray("hidden")) {
            int i = e.getAsInt();
            if (i >= 0 && i < n) s[i] = true;
        }
        return s;
    }

    /** Слой модели по тексёлям под гранями (bbmodel_to_blocks.py): «solid», «cutout» или null (нет данных). */
    static String layer(String name) {
        try {
            JsonObject m = mesh(name.substring("mc189_".length()));
            return m != null && m.has("layer") ? m.get("layer").getAsString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Вшито в конец ModelBakery.setupModelRegistry: registry — то, что он возвращает. */
    public static void inject(Object registry, Object bakery) {
        try {
            ClassLoader cl = Launch.classLoader != null ? Launch.classLoader : BBModels.class.getClassLoader();
            Class<?> cBakery = Class.forName("bot", false, cl), cTexMap = Class.forName("bmh", false, cl);
            Class<?> cSprite = Class.forName("bmi", false, cl), cFacing = Class.forName("cq", false, cl);
            Class<?> cQuad = Class.forName("bgg", false, cl), cMrl = Class.forName("bov", false, cl), cReg = Class.forName("db", false, cl);
            Field fTex = cBakery.getDeclaredField("j");
            fTex.setAccessible(true);
            Object texMap = fTex.get(bakery);
            Method getSprite = cTexMap.getMethod("a", String.class), u = cSprite.getMethod("a", double.class), v = cSprite.getMethod("b", double.class);
            Constructor<?> kQuad = cQuad.getConstructor(int[].class, int.class, cFacing);
            Constructor<?> kMrl = cMrl.getConstructor(String.class, String.class);
            Method get = cReg.getMethod("a", Object.class), put = cReg.getMethod("a", Object.class, Object.class);
            Object[] faces = cFacing.getEnumConstants(); // вниз, вверх, север, юг, запад, восток
            Constructor<?> kModel = null;
            // повороты в руке и т.п. — как у обычного блока (камень)
            Object stone = get.invoke(registry, kMrl.newInstance("minecraft:stone", "inventory"));
            Object transforms = stone != null ? stone.getClass().getMethod("f").invoke(stone) : Class.forName("bgr", true, cl).getField("a").get(null);
            int n = 0;
            tinyDropped = 0;
            if (ITEMCACHE) { // реестр собирается заново (F3+T, пак ресурсов) — старые списки отображения больше не нужны
                Class.forName("Mc189ItemCache", true, cl).getMethod("reset").invoke(null);
                itemModels.clear();
            }
            for (Blocks.Def d : Blocks.defs) {
                if (!"model".equals(d.kind)) continue;
                JsonObject m = mesh(d.name.substring("mc189_".length()));
                if (m == null) continue;
                if (kModel == null)
                    for (Constructor<?> k : Class.forName("Mc189BakedModel", true, cl).getConstructors())
                        if (k.getParameterTypes().length == 4) kModel = k;
                JsonArray tex = m.getAsJsonArray("tex");
                Object[] sprites = new Object[tex.size()];
                for (int i = 0; i < sprites.length; i++) sprites[i] = getSprite.invoke(texMap, "minecraft:" + tex.get(i).getAsString());
                JsonArray quads = m.getAsJsonArray("quads");
                boolean[] skip = skip(m, quads.size());
                for (int r = 0; r < 4; r++) {
                    List<Object> list = build(quads, skip, sprites, r, null, u, v, kQuad, faces);
                    List<?>[] sides = new List<?>[6];
                    split(list, sides, faces);
                    put.invoke(registry, kMrl.newInstance("minecraft:" + d.name, "facing=" + FACINGS[r]), kModel.newInstance(list, sides, sprites[0], transforms));
                }
                if (LOD && d.block != null)
                    d.block.getClass().getMethod("setLod", Object[][].class).invoke(d.block, (Object) lodModels(m, quads, skip, sprites, u, v, kQuad, faces, kModel, transforms));
                // предмет: вся модель уменьшена в один блок, стоит на дне по центру
                JsonArray b = m.getAsJsonArray("bounds");
                float[] lo = {b.get(0).getAsJsonArray().get(0).getAsFloat(), b.get(0).getAsJsonArray().get(1).getAsFloat(), b.get(0).getAsJsonArray().get(2).getAsFloat()};
                float[] hi = {b.get(1).getAsJsonArray().get(0).getAsFloat(), b.get(1).getAsJsonArray().get(1).getAsFloat(), b.get(1).getAsJsonArray().get(2).getAsFloat()};
                float size = Math.max(hi[0] - lo[0], Math.max(hi[1] - lo[1], hi[2] - lo[2]));
                float s = size > 1f ? 1f / size : 1f;
                float[] fit = {s, 0.5f - (lo[0] + hi[0]) / 2 * s, -lo[1] * s, 0.5f - (lo[2] + hi[2]) / 2 * s};
                Object item = kModel.newInstance(build(quads, skip, sprites, 0, fit, u, v, kQuad, faces), null, sprites[0], transforms);
                if (ITEMCACHE) {
                    item.getClass().getField("itemCache").setBoolean(item, true);
                    itemModels.add(item);
                }
                put.invoke(registry, kMrl.newInstance("minecraft:" + d.name, "inventory"), item);
                n++;
            }
            injected = n;
            if (n > 0) System.out.println("[bb] моделей Blockbench: " + n);
            if (LOD) System.out.println("[bb] -Dmc189.bb.lod=1: дальняя упрощённая сетка моделей (R2)");
            if (ITEMCACHE) System.out.println("[bb] itemcache (выкл.: -Dmc189.bb.itemcache=0): предметы-модели списками отображения: " + itemModels.size());
            if (TINY) System.out.println("[bb] -Dmc189.bb.tiny=1: выброшено граней меньше половины тексёля: " + tinyDropped);
        } catch (Throwable t) {
            System.err.println("[bb] модели не встали: " + t);
            t.printStackTrace();
        }
        Items.inject(registry, bakery); // свои предметы с сервера
    }

    /** Четырёхугольники (кроме skip[i], если не null): поворот r×90° по часовой вокруг центра клетки, fit — {масштаб, сдвиг x, y, z} для предмета. */
    static List<Object> build(JsonArray quads, boolean[] skip, Object[] sprites, int r, float[] fit, Method u, Method v, Constructor<?> kQuad, Object[] faces) throws Exception {
        List<Object> out = new ArrayList<Object>(quads.size());
        for (int qi = 0; qi < quads.size(); qi++) {
            if (skip != null && skip[qi]) continue;
            JsonArray q = quads.get(qi).getAsJsonArray();
            if (TINY && tiny(q)) {
                if (r == 0 && fit == null) tinyDropped++;
                continue;
            }
            Object sprite = sprites[Math.min(q.get(0).getAsInt(), sprites.length - 1)];
            int[] data = new int[28];
            for (int k = 0; k < 4; k++) {
                int o = 1 + k * 5;
                float x = q.get(o).getAsFloat(), y = q.get(o + 1).getAsFloat(), z = q.get(o + 2).getAsFloat();
                if (fit != null) {
                    x = x * fit[0] + fit[1];
                    y = y * fit[0] + fit[2];
                    z = z * fit[0] + fit[3];
                }
                float[] p = rot(x, z, r);
                data[k * 7] = Float.floatToRawIntBits(p[0]);
                data[k * 7 + 1] = Float.floatToRawIntBits(y);
                data[k * 7 + 2] = Float.floatToRawIntBits(p[1]);
                data[k * 7 + 4] = Float.floatToRawIntBits((Float) u.invoke(sprite, q.get(o + 3).getAsDouble() * 16.0));
                data[k * 7 + 5] = Float.floatToRawIntBits((Float) v.invoke(sprite, q.get(o + 4).getAsDouble() * 16.0));
            }
            float nx = q.get(21).getAsFloat(), ny = q.get(22).getAsFloat(), nz = q.get(23).getAsFloat();
            float[] nr = rot(nx + 0.5f, nz + 0.5f, r);
            nx = nr[0] - 0.5f;
            nz = nr[1] - 0.5f;
            // затенение граней как у игры: верх 1.0, низ 0.5, север/юг 0.8, запад/восток 0.6 — по нормали
            float shade = nx * nx * 0.6f + nz * nz * 0.8f + ny * ny * (ny > 0 ? 1f : 0.5f);
            int c = Math.max(0, Math.min(255, (int) (shade * 255f)));
            int color = 0xFF000000 | c << 16 | c << 8 | c;
            for (int k = 0; k < 4; k++) data[k * 7 + 3] = color;
            float ax = Math.abs(nx), ay = Math.abs(ny), az = Math.abs(nz);
            int face = ay >= ax && ay >= az ? (ny < 0 ? 0 : 1) : az >= ax ? (nz < 0 ? 2 : 3) : (nx < 0 ? 4 : 5);
            out.add(kQuad.newInstance(data, -1, faces[face]));
        }
        return out;
    }

    static final float EPS = 1e-4f;

    /**
     * Грани на краю клетки (все 4 вершины на её стороне, внутри квадрата, нормаль наружу) — из общих в списки по
     * сторонам: такие игра не рисует, если сосед там непрозрачный (дно на полу, задник у стены).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static void split(List<Object> list, List[] sides, Object[] faces) throws Exception {
        Method dataOf = null;
        for (java.util.Iterator<Object> it = list.iterator(); it.hasNext(); ) {
            Object q = it.next();
            if (dataOf == null) dataOf = q.getClass().getMethod("a"); // BakedQuad.getVertexData
            int[] d = (int[]) dataOf.invoke(q);
            int side = side(d);
            if (side < 0) continue;
            if (sides[side] == null) sides[side] = new ArrayList<Object>();
            sides[side].add(q);
            it.remove();
        }
    }

    /** Сторона клетки (индекс EnumFacing: вниз, вверх, север, юг, запад, восток), на которой лежит грань, или −1. */
    static int side(int[] d) {
        float[] x = new float[4], y = new float[4], z = new float[4];
        for (int k = 0; k < 4; k++) {
            x[k] = Float.intBitsToFloat(d[k * 7]);
            y[k] = Float.intBitsToFloat(d[k * 7 + 1]);
            z[k] = Float.intBitsToFloat(d[k * 7 + 2]);
        }
        // нормаль (обход вершин как у игры — наружу)
        float ax = x[1] - x[0], ay = y[1] - y[0], az = z[1] - z[0], bx = x[3] - x[0], by = y[3] - y[0], bz = z[3] - z[0];
        float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
        if (!in01(x) || !in01(y) || !in01(z)) return -1;
        if (all(y, 0f) && ny < 0) return 0;
        if (all(y, 1f) && ny > 0) return 1;
        if (all(z, 0f) && nz < 0) return 2;
        if (all(z, 1f) && nz > 0) return 3;
        if (all(x, 0f) && nx < 0) return 4;
        if (all(x, 1f) && nx > 0) return 5;
        return -1;
    }

    static boolean all(float[] a, float v) {
        for (float f : a) if (Math.abs(f - v) > EPS) return false;
        return true;
    }

    static boolean in01(float[] a) {
        for (float f : a) if (f < -EPS || f > 1 + EPS) return false;
        return true;
    }

    /** (x, z) вокруг центра клетки на r×90° по часовой сверху: север → восток → юг → запад. */
    static float[] rot(float x, float z, int r) {
        for (int i = 0; i < r; i++) {
            float nx = 1f - z, nz = x;
            x = nx;
            z = nz;
        }
        return new float[] {x, z};
    }

    private BBModels() {}
}
