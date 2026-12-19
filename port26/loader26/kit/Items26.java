package honoka.loader26.kit;

import com.google.common.collect.ImmutableMultimap;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.item.component.ResolvableProfile;

/**
 * Номера предметов 1.8.9 (id, вариант) → предметы 26.4.1 по port26/tools/items26/items26.json (как сервер, legacy.rs) и свои
 * 6000+ из loader/res/mc189_items.txt. Окна шлют серверу номера 1.8.9 — сервер тот же.
 */
public final class Items26 {
    /** «id:вариант» → имя предмета 26 */
    static Map<String, String> table;
    private static final Map<String, ItemStack> stacks = new HashMap<>();

    private Items26() {}

    static synchronized Map<String, String> table() {
        if (table != null) return table;
        Map<String, String> t = new LinkedHashMap<>();
        try (InputStream in = Items26.class.getResourceAsStream("/honoka26/items26.json")) {
            JsonObject o = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            for (var e : o.entrySet()) t.put(e.getKey(), e.getValue().getAsJsonObject().get("id").getAsString());
        } catch (Exception e) {
            Kit.warn("items26.json", e);
        }
        try (InputStream in = Items26.class.getResourceAsStream("/honoka26/mc189_items.txt")) {
            for (String l : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                String[] f = l.trim().split(";");
                if (f.length > 1 && f[0].matches("\\d+")) t.putIfAbsent(f[0] + ":0", "minecraft:" + f[1]);
            }
        } catch (Exception e) {
            Kit.warn("mc189_items.txt", e);
        }
        return table = t;
    }

    /** Имя предмета 26 для номера 1.8.9; нет — null. */
    public static String name26(int id, int damage) {
        String n = table().get(id + ":" + damage);
        return n != null ? n : table().get(id + ":0");
    }

    /** Броня 1.8.9: 298…317 — кожа, кольчуга, железо, алмаз, золото по 4 (голова … ботинки). */
    static int wear(int id, ItemStack s) {
        if (id >= 298 && id <= 317) return (id - 298) % 4;
        if (id < 6000) return -1;
        var eq = s.get(DataComponents.EQUIPPABLE);
        if (eq == null) return -1;
        EquipmentSlot sl = eq.slot();
        return sl == EquipmentSlot.HEAD ? 0 : sl == EquipmentSlot.CHEST ? 1 : sl == EquipmentSlot.LEGS ? 2 : sl == EquipmentSlot.FEET ? 3 : -1;
    }

    static List<Kit.Item> list() {
        List<int[]> keys = new ArrayList<>();
        for (String k : table().keySet()) {
            String[] p = k.split(":");
            keys.add(new int[] {Integer.parseInt(p[0]), Integer.parseInt(p[1])});
        }
        keys.sort((a, b) -> a[0] != b[0] ? Integer.compare(a[0], b[0]) : Integer.compare(a[1], b[1]));
        List<Kit.Item> r = new ArrayList<>();
        for (int[] k : keys) {
            if (k[0] == 0) continue;
            ItemStack s = base(k[0], k[1]);
            if (s == null || s.isEmpty()) continue;
            r.add(new Kit.Item(k[0], k[1], s.getHoverName().getString(), wear(k[0], s), k[0] >= 298 && k[0] <= 301));
        }
        return r;
    }

    static ItemStack base(int id, int damage) {
        String n = name26(id, damage);
        if (n == null) return null;
        return stacks.computeIfAbsent(id + ":" + damage, q -> {
            var item = BuiltInRegistries.ITEM.getValue(Identifier.parse(n));
            return item == null || item == Items.AIR ? ItemStack.EMPTY : new ItemStack(item);
        });
    }

    /** Значок: цвет кожи (−1 — обычный), блеск. */
    static ItemStack stack(int id, int damage, int rgb, boolean glint) {
        ItemStack s = base(id, damage);
        if (s == null || s.isEmpty() || rgb < 0 && !glint) return s;
        s = s.copy();
        if (rgb >= 0) s.set(DataComponents.DYED_COLOR, new DyedItemColor(rgb));
        if (glint) s.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return s;
    }

    private static final Map<String, ItemStack> heads = new HashMap<>();

    /** Голова игрока с картинкой скина по её хэшу (textures.minecraft.net), как HokaStand.heads 1.8.9. */
    static ItemStack head(String hash) {
        if (hash == null || !hash.matches("[0-9a-f]{16,80}")) return ItemStack.EMPTY;
        if (heads.size() > 512 && !heads.containsKey(hash)) heads.clear();
        return heads.computeIfAbsent(hash, h -> {
            String json = "{\"textures\":{\"SKIN\":{\"url\":\"http://textures.minecraft.net/texture/" + h + "\"}}}";
            String b64 = Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
            UUID id = UUID.nameUUIDFromBytes(h.getBytes(StandardCharsets.US_ASCII));
            var props = new PropertyMap(ImmutableMultimap.of("textures", new Property("textures", b64)));
            ItemStack s = new ItemStack(Items.PLAYER_HEAD);
            s.set(DataComponents.PROFILE, ResolvableProfile.createResolved(new GameProfile(id, "", props)));
            return s;
        });
    }
}
