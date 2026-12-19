package honoka.loader26.mods.holo;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import honoka.loader26.kit.Kit;
import java.util.HashMap;
import java.util.Map;

/**
 * Связь редактора с голограммами в мире (World 1.8.9). В 26 голограммы-холсты рисует загрузчик (Panels, канал
 * honoka:panel), поэтому здесь своих голограмм нет: правка видна в мире после сохранения на сервере (через 0.3 с),
 * а не мгновенно; «голограмма в прицеле» — нет. Остальное — как в 1.8.9.
 */
final class World {
    static final class Item {
        final int id;
        String tag = "";
        double x, y, z;
        Board board;
        Media media = new Media();
        Render render = new Render(media);

        Item(int id) {
            this.id = id;
        }

        void dropList() {}
    }

    private final Kit kit;
    final Map<Integer, Item> items = new HashMap<>();
    /** какую голограмму правит редактор */
    String editing;
    /** до этого мига место правимой голограммы — наше */
    long held;

    World(Kit k) {
        kit = k;
    }

    void close() {
        items.clear();
    }

    static void assets(Media m, JsonObject o) {
        if (!o.has("assets") || !o.get("assets").isJsonObject()) return;
        m.sha.clear();
        for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("assets").entrySet()) if (e.getValue().isJsonPrimitive()) m.sha.put(e.getKey(), e.getValue().getAsString());
    }

    Item byTag(String tag) {
        for (Item i : items.values()) if (i.tag.equals(tag)) return i;
        return null;
    }

    /** Поворот камеры {yaw, pitch}. */
    static float[] view(float pt) {
        return Kit.view();
    }

    /** Состояние GL для холста (World.state 1.8.9): смешивание и прочее держит конвейер интерфейса 26, текстуры — включить. */
    static void state() {
        honoka.loader26.kit.GL11.glEnable(honoka.loader26.kit.GL11.GL_TEXTURE_2D);
    }

    /** Голограмма, на которую смотрит игрок: в 26 своих голограмм у редактора нет. */
    Item aim(float pt) {
        return null;
    }
}
