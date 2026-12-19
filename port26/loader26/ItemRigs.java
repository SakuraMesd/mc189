package honoka.loader26;

import com.google.gson.*;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.renderer.SubmitNodeCollector;

/**
 * Предметы с анимацией (перенос ItemRigs + Mc189ItemAnim 1.8.9, docs/ITEMS-V1.md §14): у модели .bbmodel есть анимации —
 * сервер кладёт в описание предмета «rig» (оснастка, как у НПС: тот же Rig из W2-npc). Рисуется вместо сетки — в руке,
 * в слоте, на земле, в рамке (модель LiveItems помечает вид «анимированным», чтобы значок перерисовывался).
 */
final class ItemRigs {
    static final class Item {
        final JsonElement src;
        final Rig rig;
        /** анимация, которая крутится всегда: idle, иначе первая по кругу, иначе первая */
        final Rig.Anim anim;
        /** сдвиг модели (точки) и подгонка под блок {размер, x, y, z} (null — есть display) */
        final float[] off, fit;

        Item(JsonElement src, Rig rig, Rig.Anim anim, float[] off, float[] fit) {
            this.src = src;
            this.rig = rig;
            this.anim = anim;
            this.off = off;
            this.fit = fit;
        }
    }

    static final Map<Integer, Item> cache = new ConcurrentHashMap<>();
    static volatile int drawn;

    /** Оснастка предмета id; null — обычный предмет. */
    static Item get(int id) {
        JsonObject d = Items.defs.get(id);
        JsonElement r = d == null ? null : d.get("rig");
        if (r == null || !r.isJsonObject()) {
            Item old = cache.remove(id);
            if (old != null && old.rig != null) old.rig.free();
            return null;
        }
        Item it = cache.get(id);
        if (it == null || !it.src.equals(r)) {
            if (it != null && it.rig != null) it.rig.free();
            cache.put(id, it = load(id, r));
        }
        return it.rig == null || it.rig.failed() ? null : it;
    }

    static Item load(int id, JsonElement r) {
        try {
            Rig rig = Rig.parse(r.toString());
            rig.sha = "i" + id + "_" + Integer.toHexString(r.hashCode()); // своё имя текстур (honoka:npcmodel/…)
            Rig.Anim a = rig.anim("idle");
            for (Rig.Anim x : rig.anims) if (a == null && x.loop == 1) a = x;
            if (a == null && !rig.anims.isEmpty()) a = rig.anims.get(0);
            float[] off = new float[3];
            JsonElement o = r.getAsJsonObject().get("off");
            if (o != null && o.isJsonArray()) for (int i = 0; i < 3; i++) off[i] = o.getAsJsonArray().get(i).getAsFloat();
            JsonObject m = Items.mesh(id);
            return new Item(r, rig, a, off, m == null ? null : Items.fit(m));
        } catch (RuntimeException t) {
            Log.often("items:rig:" + id, "[items] анимация предмета " + id + ": " + t);
            return new Item(r, null, null, null, null);
        }
    }

    /** Поза сейчас: анимация по часам (как Mc189ItemAnim — System.nanoTime). */
    static float[][] pose(Item it, long nanos) {
        return it.rig.pose(it.anim, (float) (nanos / 1000000L % 100000000L / 1000.0));
    }

    /** В долях блока (после поворотов вида и −0.5): подгонка, точки → блоки, сдвиг модели. true — нарисовали. */
    static boolean draw(Item it, PoseStack ps, SubmitNodeCollector out, int light) {
        if (it.rig == null || it.rig.failed()) return false;
        ps.pushPose();
        try {
            if (it.fit != null) {
                ps.translate(it.fit[1], it.fit[2], it.fit[3]);
                ps.scale(it.fit[0], it.fit[0], it.fit[0]);
            }
            ps.scale(1 / 16f, 1 / 16f, 1 / 16f);
            ps.translate(it.off[0], it.off[1], it.off[2]);
            it.rig.render(ps, out, pose(it, System.nanoTime()), 0, 0, light);
            drawn++;
        } finally {
            ps.popPose();
        }
        return true;
    }

    private ItemRigs() {}
}
