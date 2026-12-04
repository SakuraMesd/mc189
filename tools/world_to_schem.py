"""
Мир новой версии (папка сохранения 1.18+) → схема MC189 (.mcs) на блоках нашего сервера: блоки 1.8.9 + наши
(loader/res/mc189_blocks.txt). Что не переводится — пишется в отчёт и заменяется (см. FALLBACK) или пропускается.

  python tools/world_to_schem.py <папка мира> <выход.mcs> [x1 y1 z1 x2 y2 z2]

Без рамки — берётся всё непустое. Схема вставляется командой //schem load <имя> и //paste (-a — без воздуха):
точка вставки — середина низа схемы под ногами.

Формат .mcs (server/src/edit.rs): b"MC189SC1" + zlib( u16 w, u16 h, u16 l, i32 ox, i32 oy, i32 oz,
затем w*h*l состояний u16 LE (id<<4 | meta), порядок y, z, x ).
"""
import collections
import glob
import os
import struct
import sys
import zlib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import anvil  # noqa: E402

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")

COLORS = "white orange magenta light_blue yellow lime pink gray light_gray cyan purple blue brown green red black".split()
WOODS = "oak spruce birch jungle acacia dark_oak".split()

# простые блоки 1.8.9: имя новой версии → (id, meta)
SIMPLE = {
    "stone": (1, 0), "granite": (1, 1), "polished_granite": (1, 2), "diorite": (1, 3), "polished_diorite": (1, 4),
    "andesite": (1, 5), "polished_andesite": (1, 6), "grass_block": (2, 0), "dirt": (3, 0), "coarse_dirt": (3, 1),
    "podzol": (3, 2), "cobblestone": (4, 0), "bedrock": (7, 0), "sand": (12, 0), "red_sand": (12, 1), "gravel": (13, 0),
    "gold_ore": (14, 0), "iron_ore": (15, 0), "coal_ore": (16, 0), "sponge": (19, 0), "wet_sponge": (19, 1),
    "glass": (20, 0), "lapis_ore": (21, 0), "lapis_block": (22, 0), "sandstone": (24, 0), "chiseled_sandstone": (24, 1),
    "cut_sandstone": (24, 2), "note_block": (25, 0), "cobweb": (30, 0), "grass": (31, 1), "short_grass": (31, 1),
    "fern": (31, 2), "dead_bush": (32, 0), "dandelion": (37, 0), "poppy": (38, 0), "blue_orchid": (38, 1),
    "allium": (38, 2), "azure_bluet": (38, 3), "red_tulip": (38, 4), "orange_tulip": (38, 5), "white_tulip": (38, 6),
    "pink_tulip": (38, 7), "oxeye_daisy": (38, 8), "brown_mushroom": (39, 0), "red_mushroom": (40, 0),
    "gold_block": (41, 0), "iron_block": (42, 0), "bricks": (45, 0), "tnt": (46, 0), "bookshelf": (47, 0),
    "mossy_cobblestone": (48, 0), "obsidian": (49, 0), "diamond_ore": (56, 0), "diamond_block": (57, 0),
    "crafting_table": (58, 0), "redstone_ore": (73, 0), "ice": (79, 0), "snow_block": (80, 0), "clay": (82, 0),
    "jukebox": (84, 0), "netherrack": (87, 0), "soul_sand": (88, 0), "glowstone": (89, 0), "stone_bricks": (98, 0),
    "mossy_stone_bricks": (98, 1), "cracked_stone_bricks": (98, 2), "chiseled_stone_bricks": (98, 3),
    "iron_bars": (101, 0), "glass_pane": (102, 0), "melon": (103, 0), "mycelium": (110, 0), "lily_pad": (111, 0),
    "nether_bricks": (112, 0), "nether_brick_fence": (113, 0), "end_stone": (121, 0), "dragon_egg": (122, 0),
    "redstone_lamp": (123, 0), "emerald_ore": (129, 0), "emerald_block": (133, 0), "beacon": (138, 0),
    "cobblestone_wall": (139, 0), "mossy_cobblestone_wall": (139, 1), "flower_pot": (140, 0), "redstone_block": (152, 0),
    "nether_quartz_ore": (153, 0), "quartz_block": (155, 0), "chiseled_quartz_block": (155, 1), "slime_block": (165, 0),
    "barrier": (166, 0), "prismarine": (168, 0), "prismarine_bricks": (168, 1), "dark_prismarine": (168, 2),
    "sea_lantern": (169, 0), "terracotta": (172, 0), "coal_block": (173, 0), "packed_ice": (174, 0),
    "red_sandstone": (179, 0), "chiseled_red_sandstone": (179, 1), "cut_red_sandstone": (179, 2),
    "oak_fence": (85, 0), "spruce_fence": (188, 0), "birch_fence": (189, 0), "jungle_fence": (190, 0),
    "dark_oak_fence": (191, 0), "acacia_fence": (192, 0), "daylight_detector": (151, 0), "brewing_stand": (117, 0),
    "cauldron": (118, 0), "enchanting_table": (116, 0), "hopper": (154, 0), "pumpkin": (86, 0),
    "potted_dead_bush": (140, 0), "smooth_stone": (43, 8), "smooth_sandstone": (24, 2), "smooth_red_sandstone": (179, 2),
}
for i, c in enumerate(COLORS):
    SIMPLE[c + "_wool"] = (35, i)
    SIMPLE[c + "_stained_glass"] = (95, i)
    SIMPLE[c + "_stained_glass_pane"] = (160, i)
    SIMPLE[c + "_terracotta"] = (159, i)
    SIMPLE[c + "_carpet"] = (171, i)
for i, w in enumerate(WOODS):
    SIMPLE[w + "_planks"] = (5, i)
    SIMPLE[w + "_sapling"] = (6, i)

# похожие, если нашего такого нет
FALLBACK = {
    "end_rod": "iron_bars", "chain": "iron_bars", "iron_chain": "iron_bars", "polished_deepslate_wall": "cobblestone_wall",
    "white_shulker_box": "white_wool", "light": "air", "player_head": "air", "orange_wall_banner": "air",
    "potted_dead_bush": "flower_pot", "waxed_oxidized_cut_copper_slab": "oxidized_cut_copper_slab",
}

VANILLA_STAIRS = {"oak": 53, "cobblestone": 67, "brick": 108, "stone_brick": 109, "nether_brick": 114, "sandstone": 128,
                  "spruce": 134, "birch": 135, "jungle": 136, "quartz": 156, "acacia": 163, "dark_oak": 164,
                  "red_sandstone": 180}
# полублоки 1.8.9: (id, meta низа); верх +8, двойной — (id двойного, meta)
VANILLA_SLABS = {"smooth_stone": (44, 0, 43), "sandstone": (44, 1, 43), "petrified_oak": (44, 2, 43), "cobblestone": (44, 3, 43),
                 "brick": (44, 4, 43), "stone_brick": (44, 5, 43), "nether_brick": (44, 6, 43), "quartz": (44, 7, 43),
                 "red_sandstone": (182, 0, 181)}
for i, w in enumerate(WOODS):
    VANILLA_SLABS[w] = (126, i, 125)
DOORS = {"oak": 64, "iron": 71, "spruce": 193, "birch": 194, "jungle": 195, "acacia": 196, "dark_oak": 197}

HORIZ = {"south": 0, "west": 1, "north": 2, "east": 3}           # горизонтальный индекс игры
STAIR_META = {"east": 0, "west": 1, "south": 2, "north": 3}      # meta ступенек 1.8 (5 − индекс направления)
FACE6 = {"down": 0, "up": 1, "north": 2, "south": 3, "west": 4, "east": 5}


def load_ours():
    t = {}
    for line in open(os.path.join(ROOT, "loader/res/mc189_blocks.txt"), encoding="utf-8"):
        p = line.strip().split(";")
        if len(p) >= 5:
            t[p[1]] = (int(p[0]), p[5] if len(p) > 5 else "cube")
    return t


OURS = load_ours()


def convert(state):
    """'minecraft:oak_stairs[facing=east,half=bottom,...]' → (id, meta) или None."""
    name = state.split("[")[0].replace("minecraft:", "")
    props = {}
    if "[" in state:
        for kv in state[state.index("[") + 1:-1].split(","):
            k, v = kv.split("=")
            props[k] = v
    if name in ("air", "cave_air", "void_air"):
        return (0, 0)
    if name in FALLBACK and name not in OURS:
        name = FALLBACK[name]
        if name == "air":
            return (0, 0)
    if name.startswith("waxed_") and name[6:] in OURS:
        name = name[6:]

    # наши блоки новых версий
    if name in OURS:
        bid, kind = OURS[name]
        meta = 0
        if kind == "pillar":
            meta = {"y": 0, "x": 1, "z": 2}.get(props.get("axis", "y"), 0)
        elif kind == "facing":
            meta = HORIZ.get(props.get("facing", "south"), 0)
        elif kind == "slab":
            meta = {"bottom": 0, "top": 1, "double": 2}.get(props.get("type", "bottom"), 0)
        elif kind == "stairs":
            meta = STAIR_META.get(props.get("facing", "east"), 0) | (4 if props.get("half") == "top" else 0)
        return (bid, meta)

    if name.endswith("_stairs") and name[:-7] in VANILLA_STAIRS:
        return (VANILLA_STAIRS[name[:-7]], STAIR_META.get(props.get("facing", "east"), 0) | (4 if props.get("half") == "top" else 0))
    if name.endswith("_slab") and name[:-5] in VANILLA_SLABS:
        sid, m, did = VANILLA_SLABS[name[:-5]]
        t = props.get("type", "bottom")
        return (did, m) if t == "double" else (sid, m | (8 if t == "top" else 0))
    if name.endswith("_log") and name[:-4] in WOODS or name.endswith("_wood") and name[:-5] in WOODS:
        w = WOODS.index(name.rsplit("_", 1)[0])
        bid, v = (17, w) if w < 4 else (162, w - 4)
        if name.endswith("_wood"):
            return (bid, v | 12)
        return (bid, v | {"y": 0, "x": 4, "z": 8}[props.get("axis", "y")])
    if name.endswith("_leaves") and name[:-7] in WOODS:
        w = WOODS.index(name[:-7])
        return (18, w) if w < 4 else (161, w - 4)
    if name == "quartz_pillar":
        return (155, {"y": 2, "x": 3, "z": 4}[props.get("axis", "y")])
    if name.endswith("_door") and name[:-5] in DOORS:
        bid = DOORS[name[:-5]]
        if props.get("half") == "upper":
            return (bid, 8 | (1 if props.get("hinge") == "right" else 0) | (2 if props.get("powered") == "true" else 0))
        f = props.get("facing", "north")
        ccw = {"north": "west", "east": "north", "south": "east", "west": "south"}[f]
        return (bid, HORIZ[ccw] | (4 if props.get("open") == "true" else 0))
    if name.endswith("_trapdoor"):
        bid = 167 if name == "iron_trapdoor" else 96
        m = {"north": 0, "south": 1, "west": 2, "east": 3}[props.get("facing", "north")]
        return (bid, m | (4 if props.get("open") == "true" else 0) | (8 if props.get("half") == "top" else 0))
    if name.endswith("_button"):
        bid = 77 if name in ("stone_button", "polished_blackstone_button") else 143
        face = props.get("face", "wall")
        m = 5 if face == "floor" else 0 if face == "ceiling" else {"east": 1, "west": 2, "south": 3, "north": 4}[props.get("facing", "north")]
        return (bid, m | (8 if props.get("powered") == "true" else 0))
    if name in ("redstone_torch", "torch", "soul_torch"):
        return (76 if name == "redstone_torch" else 50, 5)
    if name in ("redstone_wall_torch", "wall_torch", "soul_wall_torch"):
        return (76 if name.startswith("redstone") else 50, {"east": 1, "west": 2, "south": 3, "north": 4}[props.get("facing", "north")])
    if name.endswith("_wall_sign"):
        return (68, FACE6[props.get("facing", "north")])
    if name.endswith("_sign"):
        return (63, int(props.get("rotation", "0")))
    if name == "tripwire_hook":
        return (131, HORIZ[props.get("facing", "north")] | (4 if props.get("attached") == "true" else 0))
    if name in ("anvil", "chipped_anvil", "damaged_anvil"):
        return (145, HORIZ[props.get("facing", "north")] & 3 | ({"anvil": 0, "chipped_anvil": 4, "damaged_anvil": 8}[name]))
    if name in ("tall_grass", "large_fern", "sunflower", "lilac", "rose_bush", "peony"):
        v = {"sunflower": 0, "lilac": 1, "tall_grass": 2, "large_fern": 3, "rose_bush": 4, "peony": 5}[name]
        return (175, 8 if props.get("half") == "upper" else v)
    if name == "bone_block" and "bone_block" in OURS:
        return (OURS["bone_block"][0], 0)
    if name in SIMPLE:
        return SIMPLE[name]
    return None


def main():
    world, out = sys.argv[1], sys.argv[2]
    box = list(map(int, sys.argv[3:9])) if len(sys.argv) >= 9 else None
    blocks = {}  # (x,y,z) → state
    missing = collections.Counter()
    cache = {}
    for f in sorted(glob.glob(os.path.join(world, "region", "*.mca"))):
        for cx, cz, c in anvil.chunks(f):
            for sec in c.get("sections", []):
                r = anvil.section_blocks(sec)
                if not r:
                    continue
                pal, idx = r
                conv = []
                for s in pal:
                    if s not in cache:
                        cache[s] = convert(s)
                        if cache[s] is None:
                            missing[s.split("[")[0]] += 0
                    conv.append(cache[s])
                y0 = sec["Y"] * 16
                for i, v in enumerate(idx):
                    st = conv[v]
                    if st is None:
                        missing[pal[v].split("[")[0]] += 1
                        continue
                    if st == (0, 0):
                        continue
                    x, y, z = cx * 16 + (i & 15), y0 + (i >> 8), cz * 16 + ((i >> 4) & 15)
                    if box and not (box[0] <= x <= box[3] and box[1] <= y <= box[4] and box[2] <= z <= box[5]):
                        continue
                    blocks[(x, y, z)] = st[0] << 4 | (st[1] & 15)
    xs = [k[0] for k in blocks]; ys = [k[1] for k in blocks]; zs = [k[2] for k in blocks]
    x0, y0, z0 = min(xs), min(ys), min(zs)
    w, h, l = max(xs) - x0 + 1, max(ys) - y0 + 1, max(zs) - z0 + 1
    data = bytearray(w * h * l * 2)
    for (x, y, z), s in blocks.items():
        i = ((y - y0) * l + (z - z0)) * w + (x - x0)
        struct.pack_into("<H", data, i * 2, s)
    body = struct.pack(">HHHiii", w, h, l, -(w // 2), 0, -(l // 2)) + bytes(data)
    open(out, "wb").write(b"MC189SC1" + zlib.compress(body, 9))
    print("схема %s: %d×%d×%d, блоков %d, файл %d КБ" % (out, w, h, l, len(blocks), os.path.getsize(out) // 1024))
    if missing:
        print("не переведены (пропущены):")
        for k, n in missing.most_common():
            print("  %6d  %s" % (n, k))


if __name__ == "__main__":
    main()
