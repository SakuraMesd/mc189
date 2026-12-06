package mc189.loader.gun;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.Reader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Модель bedrock geo.json (format_version 1.12.0 / 1.16.0, как в TACZ; старый 1.8.0 «geometry.имя» тоже читается).
 * Чистая Java 8 + gson, без классов игры. Значения — как в файле: пиксели, градусы, оси bedrock.
 * Договор: docs/TACZ-CLIENT.md.
 */
public final class Geo {
    /** Порядок граней в {@link Cube#faceUv}. */
    public static final String[] FACES = {"north", "east", "south", "west", "up", "down"};

    public final int texW, texH;
    /** Кости в порядке файла. */
    public final List<Bone> bones;
    private final Map<String, Bone> byName;

    private Geo(int texW, int texH, List<Bone> bones) {
        this.texW = texW;
        this.texH = texH;
        this.bones = Collections.unmodifiableList(bones);
        Map<String, Bone> m = new HashMap<String, Bone>();
        for (Bone b : bones) if (!m.containsKey(b.name)) m.put(b.name, b);
        this.byName = m;
    }

    /** Кость по имени (как в файле) или null. */
    public Bone bone(String name) {
        return byName.get(name);
    }

    public static final class Bone {
        public final String name;
        /** Родитель или null. */
        public final Bone parent;
        /** Как в файле (пиксели; градусы, оси bedrock); нет в файле — нули. */
        public final float[] pivot, rotation;
        public final List<Cube> cubes;
        /** Locator-ы кости: имя → {x,y,z} (пиксели). */
        public final Map<String, float[]> locators;

        Bone(String name, Bone parent, float[] pivot, float[] rotation, List<Cube> cubes, Map<String, float[]> locators) {
            this.name = name;
            this.parent = parent;
            this.pivot = pivot;
            this.rotation = rotation;
            this.cubes = Collections.unmodifiableList(cubes);
            this.locators = Collections.unmodifiableMap(locators);
        }

        @Override
        public String toString() {
            return "Bone(" + name + ", " + cubes.size() + " cubes)";
        }
    }

    public static final class Cube {
        /** origin/size — пиксели; pivot/rotation — точка и градусы поворота куба (нет в файле — нули). */
        public final float[] origin, size, pivot, rotation;
        public final float inflate;
        public final boolean mirror;
        /**
         * UV 6 граней: faceUv[face] = {u0,v0,u1,v1} в пикселях текстуры (u1 = u0 + uv_size, может быть меньше u0 —
         * так в файле означается отражение) или null, если грани нет. Порядок граней — {@link #FACES}.
         * Box UV (uv: [u,v]) разворачивается как в Blockbench.
         */
        public final float[][] faceUv;

        Cube(float[] origin, float[] size, float[] pivot, float[] rotation, float inflate, boolean mirror, float[][] faceUv) {
            this.origin = origin;
            this.size = size;
            this.pivot = pivot;
            this.rotation = rotation;
            this.inflate = inflate;
            this.mirror = mirror;
            this.faceUv = faceUv;
        }
    }

    /** Разобрать geo.json (берётся первая геометрия файла). Ошибка формата — IllegalArgumentException. */
    public static Geo load(Reader r) {
        JsonElement rootEl = new JsonParser().parse(r);
        if (rootEl == null || !rootEl.isJsonObject()) throw new IllegalArgumentException("geo: не объект");
        JsonObject root = rootEl.getAsJsonObject();
        JsonObject geo = null;
        JsonObject desc = null;
        if (root.has("minecraft:geometry")) {
            JsonArray arr = root.getAsJsonArray("minecraft:geometry");
            if (arr.size() == 0) throw new IllegalArgumentException("geo: пустой minecraft:geometry");
            geo = arr.get(0).getAsJsonObject();
            desc = geo.has("description") ? geo.getAsJsonObject("description") : new JsonObject();
        } else {
            for (Map.Entry<String, JsonElement> e : root.entrySet()) {
                if (e.getKey().startsWith("geometry.") && e.getValue().isJsonObject()) {
                    geo = e.getValue().getAsJsonObject();
                    desc = geo; // 1.8.0: texturewidth/textureheight прямо в объекте
                    break;
                }
            }
        }
        if (geo == null) throw new IllegalArgumentException("geo: нет геометрии");
        int tw = desc.has("texture_width") ? desc.get("texture_width").getAsInt() : desc.has("texturewidth") ? desc.get("texturewidth").getAsInt() : 64;
        int th = desc.has("texture_height") ? desc.get("texture_height").getAsInt() : desc.has("textureheight") ? desc.get("textureheight").getAsInt() : 64;

        List<Bone> bones = new ArrayList<Bone>();
        Map<String, Bone> made = new HashMap<String, Bone>();
        JsonArray jb = geo.has("bones") ? geo.getAsJsonArray("bones") : new JsonArray();
        // родитель может стоять в файле позже ребёнка: сначала собираем по имени, потом строим с родителями
        Map<String, JsonObject> raw = new LinkedHashMap<String, JsonObject>();
        List<JsonObject> order = new ArrayList<JsonObject>();
        for (JsonElement e : jb) {
            JsonObject o = e.getAsJsonObject();
            order.add(o);
            String n = o.get("name").getAsString();
            if (!raw.containsKey(n)) raw.put(n, o);
        }
        for (JsonObject o : order) bones.add(build(o, raw, made, tw, th, 0));
        return new Geo(tw, th, bones);
    }

    private static Bone build(JsonObject o, Map<String, JsonObject> raw, Map<String, Bone> made, int tw, int th, int depth) {
        String name = o.get("name").getAsString();
        Bone done = made.get(name);
        if (done != null && raw.get(name) == o) return done;
        if (depth > 256) throw new IllegalArgumentException("geo: цикл родителей у кости " + name);
        Bone parent = null;
        if (o.has("parent") && !o.get("parent").isJsonNull()) {
            String pn = o.get("parent").getAsString();
            JsonObject po = raw.get(pn);
            if (po != null && po != o) parent = build(po, raw, made, tw, th, depth + 1);
        }
        boolean boneMirror = o.has("mirror") && o.get("mirror").getAsBoolean();
        float boneInflate = o.has("inflate") ? o.get("inflate").getAsFloat() : 0f;
        List<Cube> cubes = new ArrayList<Cube>();
        if (o.has("cubes")) {
            for (JsonElement ce : o.getAsJsonArray("cubes")) cubes.add(cube(ce.getAsJsonObject(), boneMirror, boneInflate));
        }
        Map<String, float[]> loc = new LinkedHashMap<String, float[]>();
        if (o.has("locators") && o.get("locators").isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("locators").entrySet()) {
                JsonElement v = e.getValue();
                if (v.isJsonArray()) loc.put(e.getKey(), vec(v, 0f));
                else if (v.isJsonObject() && v.getAsJsonObject().has("offset")) loc.put(e.getKey(), vec(v.getAsJsonObject().get("offset"), 0f));
            }
        }
        Bone b = new Bone(name, parent, vec(o.get("pivot"), 0f), vec(o.get("rotation"), 0f), cubes, loc);
        if (raw.get(name) == o) made.put(name, b);
        return b;
    }

    private static Cube cube(JsonObject c, boolean boneMirror, float boneInflate) {
        float[] origin = vec(c.get("origin"), 0f);
        float[] size = vec(c.get("size"), 0f);
        boolean mirror = c.has("mirror") ? c.get("mirror").getAsBoolean() : boneMirror;
        float inflate = c.has("inflate") ? c.get("inflate").getAsFloat() : boneInflate;
        float[][] uv = new float[6][];
        JsonElement u = c.get("uv");
        if (u != null && u.isJsonObject()) {
            JsonObject faces = u.getAsJsonObject();
            for (int i = 0; i < 6; i++) {
                JsonElement f = faces.get(FACES[i]);
                if (f == null || !f.isJsonObject()) continue;
                JsonObject fo = f.getAsJsonObject();
                if (!fo.has("uv")) continue;
                float[] p = vec2(fo.get("uv"));
                float[] s = fo.has("uv_size") ? vec2(fo.get("uv_size")) : new float[]{0, 0};
                uv[i] = new float[]{p[0], p[1], p[0] + s[0], p[1] + s[1]};
            }
        } else if (u != null && u.isJsonArray()) {
            boxUv(vec2(u), size, mirror, uv);
        }
        return new Cube(origin, size, vec(c.get("pivot"), 0f), vec(c.get("rotation"), 0f), inflate, mirror, uv);
    }

    /** Box UV как в Blockbench (размеры не округляются). */
    static void boxUv(float[] at, float[] size, boolean mirror, float[][] out) {
        float u = at[0], v = at[1], w = size[0], h = size[1], d = size[2];
        out[0] = new float[]{u + d, v + d, u + d + w, v + d + h};                 // north
        out[1] = new float[]{u, v + d, u + d, v + d + h};                         // east
        out[2] = new float[]{u + 2 * d + w, v + d, u + 2 * d + 2 * w, v + d + h}; // south
        out[3] = new float[]{u + d + w, v + d, u + 2 * d + w, v + d + h};         // west
        out[4] = new float[]{u + d + w, v + d, u + d, v};                         // up
        out[5] = new float[]{u + d + 2 * w, v, u + d + w, v + d};                 // down
        if (mirror) {
            float[] e = out[1];
            out[1] = out[3];
            out[3] = e;
            for (float[] f : out) {
                float t = f[0];
                f[0] = f[2];
                f[2] = t;
            }
        }
    }

    static float[] vec(JsonElement e, float def) {
        float[] r = {def, def, def};
        if (e == null || e.isJsonNull()) return r;
        if (e.isJsonArray()) {
            JsonArray a = e.getAsJsonArray();
            for (int i = 0; i < 3 && i < a.size(); i++) r[i] = a.get(i).getAsFloat();
        } else if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()) {
            float f = e.getAsFloat();
            r[0] = r[1] = r[2] = f;
        }
        return r;
    }

    private static float[] vec2(JsonElement e) {
        float[] r = {0, 0};
        if (e != null && e.isJsonArray()) {
            JsonArray a = e.getAsJsonArray();
            for (int i = 0; i < 2 && i < a.size(); i++) r[i] = a.get(i).getAsFloat();
        }
        return r;
    }
}
