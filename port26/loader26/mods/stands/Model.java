package honoka.loader26.mods.stands;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.LinkedHashMap;
import java.util.Map;

/** Стойка, как её знает редактор. */
final class Model {
    static final String[] PARTS = {"head", "body", "larm", "rarm", "lleg", "rleg"};
    static final String[] SLOTS = {"hand", "off", "helmet", "chest", "legs", "boots"};
    static final String[] FLAGS = {"show_name", "gravity", "arms", "base", "small", "invisible", "marker"};

    static final class Wear {
        int id, damage, color = -1;
        boolean glint;
        /** голова с картинкой: хэш и название */
        String head, label;
        /** сдвиг x y z, поворот x y z, размер; ещё три — углы руки, от которой предмет отвязан; null — как обычно */
        double[] fit;

        Wear(int id, int damage) {
            this.id = id;
            this.damage = damage;
        }

        Wear copy() {
            Wear w = new Wear(id, damage);
            w.color = color;
            w.glint = glint;
            w.head = head;
            w.label = label;
            w.fit = fit == null ? null : fit.clone();
            return w;
        }

        /** Кожаная броня — красится. */
        boolean dye() {
            return id >= 298 && id <= 301;
        }
    }

    double x, y, z, yaw;
    String name = "";
    double[][] pose = new double[6][3];
    final Map<String, Wear> wear = new LinkedHashMap<>();
    final Map<String, Boolean> flags = new LinkedHashMap<>();

    static double[][] pose(JsonObject o) {
        double[][] r = new double[6][3];
        for (int i = 0; i < 6; i++)
            if (o.has(PARTS[i])) for (int k = 0; k < 3; k++) r[i][k] = o.getAsJsonArray(PARTS[i]).get(k).getAsDouble();
        return r;
    }

    static Model read(JsonObject o) {
        Model m = new Model();
        m.x = o.get("x").getAsDouble();
        m.y = o.get("y").getAsDouble();
        m.z = o.get("z").getAsDouble();
        m.yaw = o.get("yaw").getAsDouble();
        m.name = o.get("name").getAsString();
        m.pose = pose(o.getAsJsonObject("pose"));
        for (String f : FLAGS) m.flags.put(f, o.has(f) && o.get(f).getAsBoolean());
        for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("wear").entrySet()) {
            JsonObject w = e.getValue().getAsJsonObject();
            Wear q = new Wear(w.get("id").getAsInt(), w.get("damage").getAsInt());
            if (w.has("color") && !w.get("color").isJsonNull()) q.color = w.get("color").getAsInt();
            q.glint = w.has("glint") && w.get("glint").getAsBoolean();
            if (w.has("head")) q.head = w.get("head").getAsString();
            if (w.has("label")) q.label = w.get("label").getAsString();
            if (w.has("fit")) {
                JsonArray a = w.getAsJsonArray("fit");
                q.fit = new double[a.size()];
                for (int i = 0; i < q.fit.length; i++) q.fit[i] = a.get(i).getAsDouble();
            }
            m.wear.put(e.getKey(), q);
        }
        return m;
    }

    static JsonObject poseJson(double[][] p) {
        JsonObject o = new JsonObject();
        for (int i = 0; i < 6; i++) o.add(PARTS[i], angles(p[i]));
        return o;
    }

    static JsonArray angles(double[] a) {
        JsonArray r = new JsonArray();
        for (double v : a) r.add(new JsonPrimitive(Math.round(v * 10) / 10.0));
        return r;
    }

    static JsonObject wearJson(Wear w) {
        JsonObject o = new JsonObject();
        o.addProperty("id", w.id);
        o.addProperty("damage", w.damage);
        if (w.color >= 0) o.addProperty("color", w.color);
        o.addProperty("glint", w.glint);
        if (w.head != null) {
            o.addProperty("head", w.head);
            o.addProperty("label", w.label == null ? "" : w.label);
        }
        if (w.fit != null) {
            JsonArray a = new JsonArray();
            for (double v : w.fit) a.add(new JsonPrimitive(Math.round(v * 1000) / 1000.0));
            o.add("fit", a);
        }
        return o;
    }
}
