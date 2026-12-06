package mc189.loader.gun;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.io.Reader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Анимация bedrock animation.json (как в TACZ / Blockbench). Чистая Java 8 + gson, без классов игры.
 * Кадры: «время → [x,y,z]», «время → число», «время → {pre, post, lerp_mode}», постоянное значение без времени.
 * Интерполяция linear и catmullrom; выражения molang не вычисляются (строка-число читается, иначе 0 и +1 в
 * {@link #MOLANG_SKIPPED}). Договор: docs/TACZ-CLIENT.md.
 */
public final class Anim {
    /** Сколько molang-выражений заменено на 0 при разборе (для предупреждения). */
    public static final AtomicInteger MOLANG_SKIPPED = new AtomicInteger();

    public final String name;
    /** Длина, с: animation_length или (нет) — время последнего кадра. */
    public final float length;
    /** "true" / "false" / "hold_on_last_frame". */
    public final String loop;
    /** sound_effects: время {t} (с) и имя звука как в файле (например "tacz:ak47/ak47_reload_magout"). */
    public final List<float[]> soundTimes;
    public final List<String> soundNames;
    /** Каналы костей: кость → [rotation, position, scale] (null — канала нет). */
    private final Map<String, Channel[]> bones;

    private Anim(String name, float length, String loop, Map<String, Channel[]> bones, List<float[]> st, List<String> sn) {
        this.name = name;
        this.length = length;
        this.loop = loop;
        this.bones = bones;
        this.soundTimes = Collections.unmodifiableList(st);
        this.soundNames = Collections.unmodifiableList(sn);
    }

    /** Имена костей, которые анимирует эта анимация (порядок файла). */
    public java.util.Set<String> boneNames() {
        return Collections.unmodifiableSet(bones.keySet());
    }

    /**
     * Значение на время t (с). out.get(кость) = float[9] {rx,ry,rz, px,py,pz, sx,sy,sz} (градусы, пиксели, множители):
     * поворот и сдвиг ДОБАВЛЯЮТСЯ к тому, что уже в out, масштаб умножается; кости нет в out — заводится
     * {0,0,0, 0,0,0, 1,1,1}. loop "true" — t по модулю длины; иначе до первого кадра — первый, после последнего — последний.
     */
    public void sample(float t, Map<String, float[]> out) {
        if ("true".equals(loop) && length > 0f) {
            t %= length;
            if (t < 0) t += length;
        }
        float[] v = new float[3];
        for (Map.Entry<String, Channel[]> e : bones.entrySet()) {
            Channel[] ch = e.getValue();
            float[] o = out.get(e.getKey());
            if (o == null) {
                o = new float[]{0, 0, 0, 0, 0, 0, 1, 1, 1};
                out.put(e.getKey(), o);
            }
            for (int c = 0; c < 3; c++) {
                if (ch[c] == null) continue;
                ch[c].eval(t, v);
                if (c == 2) {
                    o[6] *= v[0];
                    o[7] *= v[1];
                    o[8] *= v[2];
                } else {
                    o[c * 3] += v[0];
                    o[c * 3 + 1] += v[1];
                    o[c * 3 + 2] += v[2];
                }
            }
        }
    }

    // ---------- разбор ----------

    /** Все анимации файла: ключ — имя как в файле (порядок файла). */
    public static Map<String, Anim> load(Reader r) {
        JsonElement rootEl = new JsonParser().parse(r);
        if (rootEl == null || !rootEl.isJsonObject()) throw new IllegalArgumentException("animation: не объект");
        JsonObject root = rootEl.getAsJsonObject();
        Map<String, Anim> res = new LinkedHashMap<String, Anim>();
        if (!root.has("animations")) return res;
        for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("animations").entrySet()) {
            if (!e.getValue().isJsonObject()) continue;
            res.put(e.getKey(), parse(e.getKey(), e.getValue().getAsJsonObject()));
        }
        return res;
    }

    private static final String[] CHANNELS = {"rotation", "position", "scale"};

    private static Anim parse(String name, JsonObject a) {
        float maxT = 0f;
        Map<String, Channel[]> bones = new LinkedHashMap<String, Channel[]>();
        if (a.has("bones") && a.get("bones").isJsonObject()) {
            for (Map.Entry<String, JsonElement> be : a.getAsJsonObject("bones").entrySet()) {
                if (!be.getValue().isJsonObject()) continue;
                JsonObject bo = be.getValue().getAsJsonObject();
                Channel[] ch = new Channel[3];
                boolean any = false;
                for (int c = 0; c < 3; c++) {
                    JsonElement ce = bo.get(CHANNELS[c]);
                    if (ce == null || ce.isJsonNull()) continue;
                    ch[c] = Channel.parse(ce, c == 2 ? 1f : 0f);
                    any = true;
                    if (ch[c].times.length > 0) maxT = Math.max(maxT, ch[c].times[ch[c].times.length - 1]);
                }
                if (any) bones.put(be.getKey(), ch);
            }
        }
        float length = maxT;
        if (a.has("animation_length")) length = num(a.get("animation_length"), maxT);
        String loop = "false";
        JsonElement le = a.get("loop");
        if (le != null && le.isJsonPrimitive()) {
            JsonPrimitive p = le.getAsJsonPrimitive();
            loop = p.isBoolean() ? String.valueOf(p.getAsBoolean()) : p.getAsString();
        }
        List<float[]> st = new ArrayList<float[]>();
        List<String> sn = new ArrayList<String>();
        if (a.has("sound_effects") && a.get("sound_effects").isJsonObject()) {
            List<Object[]> all = new ArrayList<Object[]>();
            for (Map.Entry<String, JsonElement> se : a.getAsJsonObject("sound_effects").entrySet()) {
                float t = time(se.getKey());
                JsonElement v = se.getValue();
                List<JsonElement> items = new ArrayList<JsonElement>();
                if (v.isJsonArray()) for (JsonElement x : v.getAsJsonArray()) items.add(x);
                else items.add(v);
                for (JsonElement x : items) {
                    String eff = null;
                    if (x.isJsonObject() && x.getAsJsonObject().has("effect")) eff = x.getAsJsonObject().get("effect").getAsString();
                    else if (x.isJsonPrimitive()) eff = x.getAsString();
                    if (eff != null) all.add(new Object[]{t, eff});
                }
            }
            Collections.sort(all, new Comparator<Object[]>() {
                public int compare(Object[] x, Object[] y) {
                    return Float.compare((Float) x[0], (Float) y[0]);
                }
            });
            for (Object[] x : all) {
                st.add(new float[]{(Float) x[0]});
                sn.add((String) x[1]);
            }
        }
        return new Anim(name, length, loop, bones, st, sn);
    }

    static float time(String s) {
        try {
            return Float.parseFloat(s.trim());
        } catch (NumberFormatException e) {
            return 0f;
        }
    }

    /** Число из json: число, строка-число; molang-выражение → def (0) и +1 в счётчик. */
    static float num(JsonElement e, float def) {
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
        JsonPrimitive p = e.getAsJsonPrimitive();
        if (p.isNumber()) return p.getAsFloat();
        if (p.isBoolean()) return p.getAsBoolean() ? 1f : 0f;
        String s = p.getAsString().trim();
        if (s.isEmpty()) return def;
        try {
            return Float.parseFloat(s);
        } catch (NumberFormatException ex) {
            MOLANG_SKIPPED.incrementAndGet();
            return 0f;
        }
    }

    /** Вектор из значения кадра: [x,y,z], число (одно на все оси), {"vector": [...]}. */
    static float[] vec(JsonElement e, float def) {
        if (e != null && e.isJsonObject() && e.getAsJsonObject().has("vector")) e = e.getAsJsonObject().get("vector");
        float[] r = {def, def, def};
        if (e == null || e.isJsonNull()) return r;
        if (e.isJsonArray()) {
            JsonArray a = e.getAsJsonArray();
            if (a.size() == 1) {
                float f = num(a.get(0), def);
                r[0] = r[1] = r[2] = f;
            } else {
                for (int i = 0; i < 3 && i < a.size(); i++) r[i] = num(a.get(i), def);
            }
        } else if (e.isJsonPrimitive()) {
            float f = num(e, def);
            r[0] = r[1] = r[2] = f;
        }
        return r;
    }

    /** Один канал кости: кадры по возрастанию времени. */
    static final class Channel {
        final float[] times;
        final float[][] pre, post;
        final boolean[] smooth; // catmullrom

        Channel(float[] times, float[][] pre, float[][] post, boolean[] smooth) {
            this.times = times;
            this.pre = pre;
            this.post = post;
            this.smooth = smooth;
        }

        static Channel parse(JsonElement e, float def) {
            boolean keyed = e.isJsonObject() && !e.getAsJsonObject().has("vector") && !e.getAsJsonObject().has("pre") && !e.getAsJsonObject().has("post");
            if (!keyed) {
                // постоянное значение (или один кадр {pre, post} без времени)
                Object[] k = frame(e, def);
                return new Channel(new float[]{0f}, new float[][]{(float[]) k[0]}, new float[][]{(float[]) k[1]}, new boolean[]{(Boolean) k[2]});
            }
            List<Map.Entry<String, JsonElement>> ks = new ArrayList<Map.Entry<String, JsonElement>>(e.getAsJsonObject().entrySet());
            Collections.sort(ks, new Comparator<Map.Entry<String, JsonElement>>() {
                public int compare(Map.Entry<String, JsonElement> x, Map.Entry<String, JsonElement> y) {
                    return Float.compare(time(x.getKey()), time(y.getKey()));
                }
            });
            int n = ks.size();
            float[] t = new float[n];
            float[][] pre = new float[n][], post = new float[n][];
            boolean[] sm = new boolean[n];
            for (int i = 0; i < n; i++) {
                t[i] = time(ks.get(i).getKey());
                Object[] k = frame(ks.get(i).getValue(), def);
                pre[i] = (float[]) k[0];
                post[i] = (float[]) k[1];
                sm[i] = (Boolean) k[2];
            }
            return new Channel(t, pre, post, sm);
        }

        /** {pre, post, catmullrom?} одного кадра. */
        private static Object[] frame(JsonElement v, float def) {
            if (v.isJsonObject() && (v.getAsJsonObject().has("pre") || v.getAsJsonObject().has("post"))) {
                JsonObject o = v.getAsJsonObject();
                float[] post = o.has("post") ? vec(o.get("post"), def) : null;
                float[] pre = o.has("pre") ? vec(o.get("pre"), def) : null;
                if (post == null) post = pre;
                if (pre == null) pre = post;
                boolean sm = o.has("lerp_mode") && "catmullrom".equals(o.get("lerp_mode").getAsString());
                return new Object[]{pre, post, sm};
            }
            float[] x = vec(v, def);
            return new Object[]{x, x, false};
        }

        void eval(float t, float[] out) {
            int n = times.length;
            if (n == 0) {
                Arrays.fill(out, 0f);
                return;
            }
            if (t <= times[0]) {
                // до первого кадра — его «pre» (в самой точке кадра — «post»)
                System.arraycopy(t < times[0] ? pre[0] : post[0], 0, out, 0, 3);
                return;
            }
            if (t >= times[n - 1]) {
                System.arraycopy(post[n - 1], 0, out, 0, 3);
                return;
            }
            int i = 0;
            while (i + 1 < n && times[i + 1] <= t) i++;
            // t в [times[i], times[i+1])
            float span = times[i + 1] - times[i];
            float a = span <= 0f ? 1f : (t - times[i]) / span;
            float[] p1 = post[i], p2 = pre[i + 1];
            if (smooth[i] || smooth[i + 1]) {
                float[] p0 = i > 0 ? post[i - 1] : p1;
                float[] p3 = i + 2 < n ? pre[i + 2] : p2;
                for (int c = 0; c < 3; c++) out[c] = catmull(p0[c], p1[c], p2[c], p3[c], a);
            } else {
                for (int c = 0; c < 3; c++) out[c] = p1[c] + (p2[c] - p1[c]) * a;
            }
        }
    }

    static float catmull(float p0, float p1, float p2, float p3, float t) {
        float t2 = t * t, t3 = t2 * t;
        return 0.5f * (2f * p1 + (-p0 + p2) * t + (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2 + (-p0 + 3f * p1 - 3f * p2 + p3) * t3);
    }
}
