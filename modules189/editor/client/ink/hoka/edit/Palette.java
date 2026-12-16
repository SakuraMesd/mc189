package ink.hoka.edit;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;

import java.util.ArrayList;
import java.util.List;

/** Чем рисовать: один блок или смесь с долями. Порядок важен для перехода цветов (gradient). */
final class Palette {
    static final class One {
        int state;
        double weight = 1;

        One(int s, double w) {
            state = s;
            weight = w;
        }
    }

    final List<One> list = new ArrayList<>();

    static Palette of(int... states) {
        Palette p = new Palette();
        for (int s : states) p.list.add(new One(s, 1));
        return p;
    }

    boolean isEmpty() {
        return list.isEmpty();
    }

    int first() {
        return list.isEmpty() ? 1 << 4 : list.get(0).state;
    }

    /** Блок для числа 0…1 по долям. */
    int pick(double u) {
        if (list.size() < 2) return first();
        double all = 0;
        for (One o : list) all += o.weight;
        u *= all;
        for (One o : list) if ((u -= o.weight) < 0) return o.state;
        return list.get(list.size() - 1).state;
    }

    /** Блок в этой клетке: смесь случайная, но одна и та же для клетки. */
    int at(long seed, int x, int y, int z) {
        return list.size() < 2 ? first() : pick(Noise.rnd(seed, x, y, z));
    }

    /** Блок перехода: k 0…1 от первого к последнему; jitter — насколько размыта граница. */
    int along(double k, double jitter, double rnd) {
        int n = list.size();
        if (n < 2) return first();
        double v = Math.max(0, Math.min(0.999999, k)) * n + (rnd - 0.5) * jitter;
        return list.get(Math.max(0, Math.min(n - 1, (int) Math.floor(v)))).state;
    }

    boolean has(int state, boolean anyKind) {
        for (One o : list) if (o.state == state || anyKind && o.state >> 4 == state >> 4) return true;
        return false;
    }

    Palette copy() {
        return load(save());
    }

    JsonArray save() {
        JsonArray a = new JsonArray();
        for (One o : list) {
            JsonArray q = new JsonArray();
            q.add(new com.google.gson.JsonPrimitive(o.state));
            q.add(new com.google.gson.JsonPrimitive(o.weight));
            a.add(q);
        }
        return a;
    }

    static Palette load(JsonElement e) {
        Palette p = new Palette();
        if (e != null && e.isJsonArray()) for (JsonElement q : e.getAsJsonArray()) {
            JsonArray a = q.getAsJsonArray();
            int s = a.get(0).getAsInt();
            if (s >= 0 && s < 65535) p.list.add(new One(s, Math.max(0.01, a.get(1).getAsDouble())));
        }
        return p;
    }
}
