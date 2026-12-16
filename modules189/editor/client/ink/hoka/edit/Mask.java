package ink.hoka.edit;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/** Где правка разрешена: список условий, все сразу. Действует на кисти и операции, пока включена. */
final class Mask {
    static final String[] KINDS = {"blocks", "solid", "air", "surface", "top", "angle", "height", "near", "above", "below", "sky", "noise", "chance", "selection", "formula"};
    static final String[] NAMES = {"эти блоки", "твёрдое", "воздух", "открытая грань", "верх земли", "наклон", "высота", "рядом с", "стоит на", "под блоком", "под небом", "шум", "случайно", "в выделении", "формула"};
    static final String[] ABOUT = {"только перечисленные блоки", "только там, где твёрдый блок", "только пустые места", "блок касается воздуха", "сверху воздух", "наклон поверхности: 0° — ровно, 90° — стена", "от и до высоты в мире",
            "не дальше стольки блоков от перечисленных", "под ним — перечисленные блоки", "над ним — перечисленные блоки", "над ним до самого верха пусто", "пятна шума: порог и размер", "с такой вероятностью", "внутри выделения", "своё условие: не ноль — можно"};

    static final class One {
        String kind = "blocks";
        boolean not;
        /** смысл чисел зависит от вида */
        double a, b;
        Palette blocks = new Palette();
        String text = "";

        static One of(String kind) {
            One o = new One();
            o.kind = kind;
            switch (kind) {
                case "angle" -> o.b = 40;
                case "height" -> {
                    o.a = 0;
                    o.b = 100;
                }
                case "near" -> o.a = 2;
                case "noise" -> {
                    o.a = 0.5;
                    o.b = 8;
                }
                case "chance" -> o.a = 50;
                case "formula" -> o.text = "noise(6) > 0.5";
                default -> { }
            }
            return o;
        }
    }

    final List<One> list = new ArrayList<>();
    boolean on = true;

    boolean active() {
        return on && !list.isEmpty();
    }

    boolean ok(World w, int x, int y, int z, Sel sel, long seed) {
        if (!active()) return true;
        for (One o : list) if (test(o, w, x, y, z, sel, seed) == o.not) return false;
        return true;
    }

    private static boolean test(One o, World w, int x, int y, int z, Sel sel, long seed) {
        switch (o.kind) {
            case "blocks":
                return has(o, w.get(x, y, z));
            case "solid":
                return Info.solid(w.get(x, y, z));
            case "air":
                return Info.air(w.get(x, y, z));
            case "surface":
                return open(w, x, y, z);
            case "top":
                return !Info.solid(w.get(x, y + 1, z));
            case "angle": {
                double a = slope(w, x, y, z);
                return a >= o.a && a <= o.b;
            }
            case "height":
                return y >= o.a && y <= o.b;
            case "near": {
                int r = (int) Math.max(1, Math.min(8, o.a));
                for (int i = -r; i <= r; i++) for (int j = -r; j <= r; j++) for (int k = -r; k <= r; k++) if (i * i + j * j + k * k <= r * r && has(o, w.get(x + i, y + j, z + k))) return true;
                return false;
            }
            case "above":
                return has(o, w.get(x, y - 1, z));
            case "below":
                return has(o, w.get(x, y + 1, z));
            case "sky":
                for (int i = 1; i <= 128; i++) if (Info.solid(w.get(x, y + i, z))) return false;
                return true;
            case "noise":
                return Noise.at("smooth", seed, x, y, z, o.b, 2) > o.a;
            case "chance":
                return Noise.rnd(seed + 77, x, y, z) * 100 < o.a;
            case "selection":
                return sel != null && sel.has(x, y, z);
            case "formula": {
                Formula f = Formula.of(o.text);
                if (f == null) return false;
                Formula.Ctx c = new Formula.Ctx();
                c.x = c.wx = x;
                c.y = c.wy = y;
                c.z = c.wz = z;
                c.w = w;
                c.seed = seed;
                return f.get(c) != 0;
            }
            default:
                return true;
        }
    }

    /** Вид 0 в списке — любой вид этого блока: «дуб» — и доски, и все их повороты. */
    private static boolean has(One o, int b) {
        for (Palette.One q : o.blocks.list) if (q.state == b || (q.state & 15) == 0 && q.state >> 4 == b >> 4) return true;
        return false;
    }

    static boolean open(World w, int x, int y, int z) {
        for (int[] d : Sel.SIDES) if (!Info.full(w.get(x + d[0], y + d[1], z + d[2]))) return true;
        return false;
    }

    /** Наклон поверхности в градусах: куда «смотрит» пустота вокруг (шар радиусом 3). */
    static double slope(World w, int x, int y, int z) {
        double nx = 0, ny = 0, nz = 0;
        for (int i = -3; i <= 3; i++) for (int j = -3; j <= 3; j++) for (int k = -3; k <= 3; k++) {
            if (i * i + j * j + k * k > 10 || Info.solid(w.get(x + i, y + j, z + k))) continue;
            nx += i;
            ny += j;
            nz += k;
        }
        double h = Math.sqrt(nx * nx + nz * nz);
        return h == 0 && ny == 0 ? 0 : Math.toDegrees(Math.atan2(h, ny));
    }

    // ---------- сохранить ----------

    JsonArray save() {
        JsonArray a = new JsonArray();
        for (One o : list) {
            JsonObject q = new JsonObject();
            q.addProperty("kind", o.kind);
            q.addProperty("not", o.not);
            q.addProperty("a", o.a);
            q.addProperty("b", o.b);
            q.addProperty("text", o.text);
            q.add("blocks", o.blocks.save());
            a.add(q);
        }
        return a;
    }

    static Mask load(JsonElement e) {
        Mask m = new Mask();
        if (e != null && e.isJsonArray()) for (JsonElement q : e.getAsJsonArray()) {
            JsonObject o = q.getAsJsonObject();
            One n = new One();
            n.kind = o.get("kind").getAsString();
            n.not = o.get("not").getAsBoolean();
            n.a = o.get("a").getAsDouble();
            n.b = o.get("b").getAsDouble();
            n.text = o.get("text").getAsString();
            n.blocks = Palette.load(o.get("blocks"));
            m.list.add(n);
        }
        return m;
    }
}
