#!/usr/bin/env python3
"""Предметы из свежей версии Minecraft (MODERN, как make_modern_blocks.py) в наш 1.8.9 — плоские иконки.

    python loader/tools/make_modern_items.py            # пересобрать
    python loader/tools/make_modern_items.py --report   # что берётся и почему остальное нет

Берутся предметы свежей версии, которых нет в 1.8.9 (нет models/item/<имя>.json в client.jar 1.8.9 и нет в списке
переименований ниже) и которые не блоки (у блоков свой генератор; блоки свежей версии с blockstates — таблички,
кровати, кампфаеры… — ждут переноса блоков). Определение предмета (assets/minecraft/items/<имя>.json) сводится к
простой модели: type model, у select/condition/range_dispatch — запасная модель; special/composite — позже.
Модель — item/generated или item/handheld* свежей версии: слои layer0.. (текстуры item/* достаёт у игрока лаунчер).

Пишет:
  - loader/res/mc189_items.txt — «id;имя;название;стопка;вкладка;в руке» (id 6000+, не меняются никогда:
    старые строки остаются, новые получают следующий свободный id); вкладка: tools | combat | food | misc | materials;
  - loader/res/assets/minecraft/models/item/<имя>.json — модель 1.8.9 (builtin/generated + повороты как у яблока
    или алмазного меча из 1.8.9).
Поведение (еда, инструменты, броня, бросаемые) — следующий этап: сейчас это обычные предметы.
"""
import io
import json
import os
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, "..", "res")
sys.path.insert(0, HERE)
import make_modern_blocks as g  # noqa: E402

OLD_JAR = os.path.join(HERE, "..", "lib", "minecraft-1.8.9.jar")
FIRST_ID = 6000
LAST_ID = 6999

# есть в 1.8.9 под другим именем (или как вариант meta) — не дублируем
RENAMED = {
    "cod", "salmon", "tropical_fish", "pufferfish", "cooked_cod", "cooked_salmon", "ink_sac", "bone_meal", "cocoa_beans",
    "lapis_lazuli", "melon_slice", "glistering_melon_slice", "nether_brick", "enchanted_golden_apple", "firework_rocket",
    "firework_star", "oak_boat", "sugar_cane", "skeleton_skull", "wither_skeleton_skull", "zombie_head", "player_head",
    "creeper_head", "red_dye", "green_dye", "purple_dye", "cyan_dye", "light_gray_dye", "gray_dye", "pink_dye", "lime_dye",
    "yellow_dye", "light_blue_dye", "magenta_dye", "orange_dye", "white_dye", "black_dye", "brown_dye", "blue_dye",
    "music_disc_13", "music_disc_cat", "music_disc_blocks", "music_disc_chirp", "music_disc_far", "music_disc_mall",
    "music_disc_mellohi", "music_disc_stal", "music_disc_strad", "music_disc_ward", "music_disc_11", "music_disc_wait",
    "oak_sign", "golden_horse_armor", "iron_horse_armor", "diamond_horse_armor", "nether_star", "experience_bottle",
    "potion",  # в 1.8.9 есть (ItemPotion), модель зовётся bottle_drinkable — Items.<clinit> приводит его к своему классу
}
ONE = ("_sword", "_pickaxe", "_axe", "_shovel", "_hoe", "_helmet", "_chestplate", "_leggings", "_boots", "_boat",
       "_chest_boat", "_raft", "_chest_raft", "_horse_armor", "_harness", "_spear", "_bundle", "_minecart")
ONE_EXACT = {"mace", "trident", "shield", "crossbow", "elytra", "bundle", "totem_of_undying", "spyglass", "brush",
             "goat_horn", "written_book", "suspicious_stew", "beetroot_soup", "rabbit_stew", "debug_stick", "knowledge_book",
             "saddle", "turtle_helmet", "wolf_armor", "recovery_compass", "warped_fungus_on_a_stick", "lingering_potion",
             "splash_potion", "honey_bottle", "ominous_bottle", "milk_bucket", "axolotl_bucket", "cod_bucket", "salmon_bucket",
             "pufferfish_bucket", "tropical_fish_bucket", "tadpole_bucket", "powder_snow_bucket", "lava_bucket",
             "water_bucket", "carrot_on_a_stick", "mushroom_stew", "copper_horse_armor", "netherite_horse_armor"}
SIXTEEN = ("_sign", "_hanging_sign", "_banner_pattern")
SIXTEEN_EXACT = {"ender_pearl", "egg", "snowball", "blue_egg", "brown_egg", "wind_charge", "armor_stand", "bucket", "honey_bottle"}
FOOD = {"beetroot", "beetroot_soup", "chorus_fruit", "dried_kelp", "glow_berries", "honey_bottle", "sweet_berries",
        "suspicious_stew", "cooked_cod", "cooked_salmon", "cod", "salmon", "tropical_fish", "pufferfish", "rabbit_stew",
        "cooked_rabbit", "rabbit", "mutton", "cooked_mutton", "baked_potato", "poisonous_potato", "ominous_bottle"}
COMBAT = ("_sword", "_helmet", "_chestplate", "_leggings", "_boots", "_spear", "_horse_armor")
COMBAT_EXACT = {"mace", "trident", "shield", "crossbow", "turtle_helmet", "wolf_armor", "totem_of_undying", "arrow",
                "spectral_arrow", "tipped_arrow", "wind_charge"}


def stack_of(n):
    if n in ONE_EXACT or n.endswith(ONE) or n.startswith("music_disc_"):
        return 1
    if n in SIXTEEN_EXACT or n.endswith(SIXTEEN):
        return 16
    return 64


def tab_of(n, handheld):
    if n in FOOD:
        return "food"
    if n in COMBAT_EXACT or n.endswith(COMBAT):
        return "combat"
    if handheld or n.endswith(("_pickaxe", "_axe", "_shovel", "_hoe")) or n in ("brush", "spyglass", "recovery_compass"):
        return "tools"
    if n.startswith("music_disc_") or n.endswith(("_spawn_egg", "_boat", "_chest_boat", "_raft", "_chest_raft", "_minecart", "_banner_pattern", "_pottery_sherd")):
        return "misc"
    return "materials"


def simple(model):
    """Модель предмета из определения: строка «item/…» или None (special/composite — пока нет)."""
    t = model.get("type", "").replace("minecraft:", "")
    if t == "model":
        return model["model"].replace("minecraft:", "")
    for k in ("fallback", "on_false"):
        if isinstance(model.get(k), dict):
            r = simple(model[k])
            if r:
                return r
    if t in ("select", "range_dispatch"):
        for c in model.get("cases", []) + model.get("entries", []):
            r = simple(c.get("model", {}))
            if r:
                return r
    return None


def main():
    report = "--report" in sys.argv
    jar = zipfile.ZipFile(io.BytesIO(g.fetch(g.MODERN_URL, g.MODERN_SHA1)))
    names = set(jar.namelist())
    idx = json.loads(g.fetch(g.ASSET_INDEX))
    ru_obj = idx["objects"]["minecraft/lang/ru_ru.json"]["hash"]
    ru = json.loads(g.fetch("https://resources.download.minecraft.net/%s/%s" % (ru_obj[:2], ru_obj)))
    old = zipfile.ZipFile(OLD_JAR)
    old_items = {n.split("/")[-1][:-5] for n in old.namelist() if n.startswith("assets/minecraft/models/item/") and n.endswith(".json")}
    disp_gen = json.loads(old.read("assets/minecraft/models/item/apple.json")).get("display", {})
    disp_hand = json.loads(old.read("assets/minecraft/models/item/diamond_sword.json")).get("display", {})
    our_blocks = {l.split(";")[1] for l in open(os.path.join(RES, "mc189_blocks.txt"), encoding="utf-8") if ";" in l}

    def model_json(ref):
        p = "assets/minecraft/models/%s.json" % ref
        return json.loads(jar.read(p)) if p in names else None

    def chain(ref):
        """Родители модели (без самой) и собранные textures."""
        tex, parents, seen = {}, [], 0
        cur = ref
        while cur and seen < 10:
            m = model_json(cur)
            if m is None:
                break
            for k, v in m.get("textures", {}).items():
                tex.setdefault(k, v)
            cur = m.get("parent", "").replace("minecraft:", "")
            if cur:
                parents.append(cur)
            seen += 1
        return parents, tex

    taken, skipped = [], {}
    for p in sorted(n for n in names if n.startswith("assets/minecraft/items/") and n.endswith(".json")):
        n = p.split("/")[-1][:-5]
        if n == "air" or n in old_items or n in RENAMED or n in our_blocks:
            continue
        if "assets/minecraft/blockstates/%s.json" % n in names:
            skipped[n] = "блок свежей версии (ждёт переноса блоков)"
            continue
        ref = simple(json.loads(jar.read(p))["model"])
        if not ref or not ref.startswith("item/"):
            skipped[n] = "особая модель (special/composite/блок)"
            continue
        parents, tex = chain(ref)
        if not any(x in ("item/generated", "builtin/generated") or x.startswith("item/handheld") for x in parents):
            skipped[n] = "модель не плоская (%s)" % (parents[:1] or ["?"])[0]
            continue
        layers = []
        for i in range(5):
            t = tex.get("layer%d" % i)
            if not t:
                break
            t = t.replace("minecraft:", "")
            if "assets/minecraft/textures/%s.png" % t not in names:
                layers = None
                break
            layers.append(t)
        if not layers:
            skipped[n] = "нет текстуры слоя"
            continue
        handheld = any(x.startswith("item/handheld") for x in parents)
        title = ru.get("item.minecraft.%s" % n) or ru.get("block.minecraft.%s" % n) or n
        taken.append((n, title, stack_of(n), tab_of(n, handheld), handheld, layers))
    if report:
        for t in taken:
            print("%-34s %-28s %2d %-9s %s" % (t[0], t[1], t[2], t[3], " ".join(t[5])))
        print("\nНе взяты (%d):" % len(skipped))
        for n, why in sorted(skipped.items()):
            print("  %-34s %s" % (n, why))
        print("\nвзято %d, не взято %d" % (len(taken), len(skipped)))
        return
    path = os.path.join(RES, "mc189_items.txt")
    lines = open(path, encoding="utf-8").read().splitlines() if os.path.exists(path) else []
    have = {l.split(";")[1]: l for l in lines if ";" in l}
    used = {int(l.split(";")[0]) for l in lines if ";" in l}
    nid = FIRST_ID
    out = list(lines)
    mdir = os.path.join(RES, "assets", "minecraft", "models", "item")
    for n, title, stack, tab, hand, layers in taken:
        rest = "%s;%s;%d;%s;%d" % (n, title, stack, tab, 1 if hand else 0)
        if n in have:
            i = out.index(have[n])
            out[i] = have[n].split(";")[0] + ";" + rest
        else:
            while nid in used:
                nid += 1
            if nid > LAST_ID:
                raise SystemExit("id кончились")
            used.add(nid)
            out.append("%d;%s" % (nid, rest))
        m = {"parent": "builtin/generated", "textures": {"layer%d" % i: t for i, t in enumerate(layers)},
             "display": disp_hand if hand else disp_gen}
        json.dump(m, open(os.path.join(mdir, n + ".json"), "w", encoding="utf-8", newline="\n"), indent=1)
    open(path, "w", encoding="utf-8", newline="\n").write("\n".join(out) + "\n")
    print("предметов %d (новых id до %d), не взято %d" % (len(taken), max(used) if used else 0, len(skipped)))


if __name__ == "__main__":
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    main()
