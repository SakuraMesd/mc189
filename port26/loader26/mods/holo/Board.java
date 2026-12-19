package honoka.loader26.mods.holo;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/** Холст голограммы (docs/HOLO2.md §1): размер в точках, страницы слоёв, как стоит в мире. */
final class Board extends Bean {
    static final int MAX_LAYERS = 120, MAX_PAGES = 12;

    double w = 300, h = 160;
    /** точек холста в одном блоке мира */
    double ppb = 100;
    /** fixed — неподвижно (yaw, pitch, roll), full — к игроку, y — к игроку по горизонтали */
    String look = "fixed";
    double yaw, pitch, roll;
    double alpha = 1;
    /** видно сквозь стены; обрезать слои по краю холста */
    boolean through, clip;
    /** обратная сторона: read — читается так же, mirror — насквозь, none — не видна */
    String back = "read";
    /** дальше стольких блоков не видна; за последние 20 % плавно тает */
    double range = 64;
    /** точка голограммы: center или bottom */
    String anchor = "center";
    /** секунд на страницу и как сменяются: fade, slide, none */
    double pageTime = 5;
    String pageFx = "fade";
    /** движение всей голограммы: none, bob, spin, sway, pulse */
    String move = "none";
    double moveSpeed = 1, moveAmount = 1;

    final transient List<List<Layer>> pages = new ArrayList<>();

    Board() {
        pages.add(new ArrayList<>());
    }

    JsonObject json() {
        JsonObject o = write();
        JsonArray p = new JsonArray();
        for (List<Layer> l : pages) {
            JsonArray a = new JsonArray();
            for (Layer x : l) a.add(x.json());
            p.add(a);
        }
        o.add("pages", p);
        return o;
    }

    static Board of(JsonObject o) {
        Board b = new Board();
        b.read(o);
        b.w = Layer.clamp(b.w, 8, 4000);
        b.h = Layer.clamp(b.h, 8, 4000);
        b.ppb = Layer.clamp(b.ppb, 5, 2000);
        b.range = Layer.clamp(b.range, 2, 64);
        b.pageTime = Layer.clamp(b.pageTime, 0.5, 600);
        JsonElement p = o.get("pages");
        if (p != null && p.isJsonArray() && p.getAsJsonArray().size() > 0) {
            b.pages.clear();
            for (JsonElement e : p.getAsJsonArray()) {
                if (b.pages.size() >= MAX_PAGES) break;
                List<Layer> l = new ArrayList<>();
                if (e.isJsonArray()) for (JsonElement x : e.getAsJsonArray()) if (x.isJsonObject() && l.size() < MAX_LAYERS) l.add(Layer.of(x.getAsJsonObject()));
                b.pages.add(l);
            }
        }
        return b;
    }

    /** Ничего не движется и не меняется: рисунок можно собрать один раз. */
    boolean still(int page) {
        if (pages.size() > 1) return false;
        for (Layer l : pages.get(page)) {
            if (l.hide) continue;
            if (!l.anims.isEmpty() || l.is("video")) return false;
            if (l.is("text") && Text.lively(l.text)) return false;
        }
        return true;
    }

    /** Номер нового слоя: рисунки хранятся файлами по нему, поэтому не повторяется. */
    String freeId() {
        int n = 1;
        for (List<Layer> p : pages) for (Layer l : p) if (l.id.matches("l\\d{1,6}")) n = Math.max(n, Integer.parseInt(l.id.substring(1)) + 1);
        return "l" + n;
    }
}
