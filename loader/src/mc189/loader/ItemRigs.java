package mc189.loader;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.HashMap;
import java.util.Map;

/**
 * Предметы с анимацией (docs/ITEMS-V1.md §14): у модели .bbmodel есть анимации — сервер кладёт в описание предмета
 * «rig» (оснастка, как у НПС: Rig). Рисует Mc189ItemAnim вместо готовой сетки: в руке, в слоте, на земле.
 */
public final class ItemRigs {
    public static final class Item {
        final JsonElement src;
        public final Rig rig;
        /** анимация, которая крутится всегда: idle, иначе первая по кругу, иначе первая */
        public final Rig.Anim anim;
        /** сдвиг модели (точки) и подгонка под блок {размер, x, y, z} (null — есть display) */
        public final float[] off, fit;

        Item(JsonElement src, Rig rig, Rig.Anim anim, float[] off, float[] fit) {
            this.src = src;
            this.rig = rig;
            this.anim = anim;
            this.off = off;
            this.fit = fit;
        }
    }

    static final Map<Integer, Item> cache = new HashMap<Integer, Item>();

    /** Оснастка предмета id; null — обычный предмет. Поток отрисовки. */
    public static Item get(int id) {
        JsonObject d = Items.defs.get(id);
        JsonElement r = d == null ? null : d.get("rig");
        if (r == null || !r.isJsonObject()) return null;
        Item it = cache.get(id);
        if (it == null || it.src != r) {
            if (it != null && it.rig != null) it.rig.free();
            cache.put(id, it = load(id, r));
        }
        return it.rig == null || it.rig.failed() ? null : it;
    }

    static Item load(int id, JsonElement r) {
        try {
            Rig rig = Rig.parse(r.toString());
            Rig.Anim a = rig.anim("idle");
            for (Rig.Anim x : rig.anims) if (a == null && x.loop == 1) a = x;
            if (a == null && !rig.anims.isEmpty()) a = rig.anims.get(0);
            float[] off = new float[3];
            JsonElement o = r.getAsJsonObject().get("off");
            if (o != null) for (int i = 0; i < 3; i++) off[i] = o.getAsJsonArray().get(i).getAsFloat();
            JsonObject m = Items.mesh(id);
            return new Item(r, rig, a, off, m == null ? null : Items.fit(m));
        } catch (Throwable t) {
            System.err.println("[items] анимация предмета " + id + ": " + t);
            return new Item(r, null, null, null, null);
        }
    }

    private ItemRigs() {}
}
