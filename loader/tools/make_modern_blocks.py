"""
Блоки из свежей версии Minecraft в наш 1.8.9: кубы, столбы (брёвна), ступеньки, полублоки, растения-кресты,
заборы, стены, панели/решётки, калитки, люки, двери, кнопки, нажимные плиты, ковры.

  python loader/tools/make_modern_blocks.py            # скачает client.jar версии MODERN (в кэш) и пересоберёт
  python loader/tools/make_modern_blocks.py --report   # только показать, что попадёт и что нет

Что делает:
  - loader/res/mc189_blocks.txt — дописывает новые блоки (id не меняются никогда: старые строки остаются,
    новые получают следующий свободный id; 256..431 и 2256..2267 заняты предметами 1.8.9);
  - loader/res/assets/minecraft/blockstates/<имя>.json, models/block/m/*.json, models/item/<имя>.json —
    модели свежей версии, переписанные под 1.8.9 (без multipart, без display новых версий, родитель block/block убран);
  - текстуры НЕ кладёт: их достаёт из client.jar сам лаунчер у игрока (textures/block/*) — файлы Mojang мы не раздаём.

Формат строки mc189_blocks.txt: id;имя;название;свет;металл;вид;слой;цвет;материал
  вид: cube | pillar | facing | slab | stairs | plant | fence | wall | pane | gate | trapdoor | door | button | plate | carpet |
       torch | dir | dirh | lantern | fan | chain | decor | tall   слой: solid | cutout | translucent
  цвет: оттенок RGB hex для серых текстур (листва, трава) или пусто   материал: rock | wood | metal | leaves | plant | glass | ground | cloth
  10-е поле (необязательное): рамки по meta «meta:x1,y1,z1,x2,y2,z2|meta:…» в шестнадцатых (форма и коллизия блоков с вырезами).
"""
import copy
import hashlib
import io
import json
import os
import struct
import sys
import urllib.request
import zipfile
import zlib

MODERN = "26.3"
MODERN_URL = "https://piston-data.mojang.com/v1/objects/e877b6a07acd633fb3bb475002175cec036e7b87/client.jar"
MODERN_SHA1 = "e877b6a07acd633fb3bb475002175cec036e7b87"
ASSET_INDEX = "https://piston-meta.mojang.com/v1/packages/5f17bbc481450244cde803db58ecfc9c7fae2bc1/34.json"

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, "..", "res")
CACHE = os.path.join(HERE, "..", "build", "modern-cache")

# уже есть в 1.8.9 (под другими именами) — не дублируем
EXISTED = set("""
stone granite polished_granite diorite polished_diorite andesite polished_andesite dirt coarse_dirt cobblestone
oak_planks spruce_planks birch_planks jungle_planks acacia_planks dark_oak_planks bedrock sand red_sand gravel
gold_ore iron_ore coal_ore sponge wet_sponge glass lapis_ore lapis_block sandstone chiseled_sandstone cut_sandstone
note_block gold_block iron_block bricks tnt bookshelf mossy_cobblestone obsidian diamond_ore diamond_block crafting_table
redstone_ore ice snow_block clay pumpkin netherrack soul_sand glowstone stone_bricks mossy_stone_bricks cracked_stone_bricks
chiseled_stone_bricks melon mycelium nether_bricks end_stone redstone_lamp emerald_ore emerald_block beacon nether_quartz_ore
quartz_block chiseled_quartz_block quartz_pillar terracotta slime_block barrier prismarine prismarine_bricks dark_prismarine
sea_lantern hay_block coal_block packed_ice red_sandstone chiseled_red_sandstone cut_red_sandstone
oak_log spruce_log birch_log jungle_log acacia_log dark_oak_log
oak_leaves spruce_leaves birch_leaves jungle_leaves acacia_leaves dark_oak_leaves
oak_sapling spruce_sapling birch_sapling jungle_sapling acacia_sapling dark_oak_sapling dandelion poppy blue_orchid allium
azure_bluet red_tulip orange_tulip white_tulip pink_tulip oxeye_daisy brown_mushroom red_mushroom dead_bush cobweb
oak_stairs cobblestone_stairs brick_stairs stone_brick_stairs nether_brick_stairs sandstone_stairs spruce_stairs birch_stairs
jungle_stairs quartz_stairs acacia_stairs dark_oak_stairs red_sandstone_stairs
smooth_stone_slab sandstone_slab petrified_oak_slab cobblestone_slab brick_slab stone_brick_slab nether_brick_slab quartz_slab
oak_slab spruce_slab birch_slab jungle_slab acacia_slab dark_oak_slab red_sandstone_slab
short_grass fern sugar_cane cactus
""".split())
for c in "white orange magenta light_blue yellow lime pink gray light_gray cyan purple blue brown green red black".split():
    EXISTED |= {c + "_wool", c + "_stained_glass", c + "_terracotta", c + "_carpet"}  # цветные ковры в 1.8.9 — один блок carpet с meta

# служебные и «живые» блоки — у нас они были бы просто кубами без смысла
SKIP_PREFIX = ("waxed_", "infested_", "potted_", "test_")
SKIP = set("""
air cave_air void_air structure_void structure_block jigsaw command_block chain_command_block repeating_command_block light
spawner trial_spawner vault test_instance_block reinforced_deepslate
""".split())

LIGHT = {"ochre_froglight": 15, "verdant_froglight": 15, "pearlescent_froglight": 15, "shroomlight": 15,
         "crying_obsidian": 10, "magma_block": 3, "firefly_bush": 2, "open_eyeblossom": 0,
         "copper_torch": 14, "soul_torch": 10, "end_rod": 14, "lantern": 15, "soul_lantern": 10,
         "copper_lantern": 15, "exposed_copper_lantern": 12, "weathered_copper_lantern": 8, "oxidized_copper_lantern": 4,
         "copper_bulb": 15, "exposed_copper_bulb": 12, "weathered_copper_bulb": 8, "oxidized_copper_bulb": 4,
         "amethyst_cluster": 5, "large_amethyst_bud": 4, "medium_amethyst_bud": 2, "small_amethyst_bud": 1,
         "cave_vines": 14, "cave_vines_plant": 14, "respawn_anchor": 15,
         "glow_lichen": 7, "soul_fire": 10, "campfire": 15, "soul_campfire": 10, "sculk_catalyst": 6, "sculk_sensor": 1,
         "calibrated_sculk_sensor": 1}

WOOD = ("planks", "_log", "_wood", "_stem", "hyphae", "bamboo", "mangrove_roots")
METAL = ("copper", "iron", "gold", "netherite", "raw_", "chain", "heavy_core", "lodestone")
GROUND = ("mud", "dirt", "moss_block", "pale_moss_block", "clay", "farmland", "snow", "powder", "rooted", "concrete_powder",
          "suspicious", "dripstone_block", "sand")
# серые текстуры, которые игра красит (как BlockColors новых версий); остальные с tintindex уже цветные
TINT = {"mangrove_leaves": "92C648", "bush": "91BD59", "tall_grass": "91BD59", "large_fern": "91BD59",
        "pink_petals": "91BD59", "wildflowers": "91BD59", "leaf_litter": "B08C56"}  # стебли — травой, опавшая листва — сухой листвой

# в 1.8.9 эти блоки уже есть (двухэтажные растения — блок double_plant с meta) — переносить не надо
EXISTED |= set("large_fern lilac peony rose_bush wall_torch redstone_wall_torch".split())
# техника, жидкости, порталы и всё, что в 1.8.9 держится на tile entity или сущности — не переносим (видно в --report)
SKIP |= set("""water lava bubble_column powder_snow moving_piston end_portal end_gateway conduit seagrass tall_seagrass lava_cauldron
water_cauldron powder_snow_cauldron decorated_pot copper_golem_statue exposed_copper_golem_statue weathered_copper_golem_statue
oxidized_copper_golem_statue chest shulker_box heavy_core crafter bell comparator repeater
powered_rail glow_item_frame attached_melon_stem attached_pumpkin_stem big_dripleaf_stem shelf_mushroom nether_portal
small_dripleaf""".split())
SKIP_SUFFIX = ("_banner", "_shulker_box", "_head", "_skull", "_chest", "_bed", "_sign", "_hanging_sign", "candle_cake")
# куски, которые вливаются в соседний блок (настенный факел и настенные веера кораллов — тот же блок с другой meta)
CONSUMED = {"copper_wall_torch", "soul_wall_torch"}
for c in "tube brain bubble fire horn".split():
    CONSUMED |= {c + "_coral_wall_fan", "dead_" + c + "_coral_wall_fan"}

# блоки с состояниями, которые у нас статичные: имя → (вид, нужные значения свойств). Остальные свойства остаются как есть.
STATIC = {
    "beetroots": ("plant", {"age": "3"}), "sweet_berry_bush": ("plant", {"age": "3"}), "torchflower_crop": ("plant", {"age": "1"}),
    "mangrove_propagule": ("plant", {"age": "4", "hanging": "false"}), "cave_vines": ("plant", {"berries": "true"}),
    "cave_vines_plant": ("plant", {"berries": "true"}), "pale_hanging_moss": ("plant", {"tip": "true"}),
    "chorus_flower": ("decor", {"age": "5"}), "scaffolding": ("decor", {"bottom": "false"}), "sea_pickle": ("decor", {"pickles": "1"}),
    "pointed_dripstone": ("decor", {"thickness": "tip", "vertical_direction": "up"}),
    "sulfur_spike": ("decor", {"thickness": "tip", "vertical_direction": "up"}),
    "sniffer_egg": ("decor", {"hatch": "0"}), "turtle_egg": ("decor", {"eggs": "1", "hatch": "0"}),
    "respawn_anchor": ("cube", {"charges": "4"}), "creaking_heart": ("pillar", {"creaking_heart_state": "uprooted"}),
    "pitcher_crop": ("tall", {"age": "4"}), "pitcher_plant": ("tall", {}),
    "big_dripleaf": ("dirh", {"tilt": "none"}), "stonecutter": ("dirh", {}), "dried_ghast": ("dirh", {"hydration": "0"}),
}
STATIC.update({
    "campfire": ("dirh", {"lit": "true", "signal_fire": "false"}), "soul_campfire": ("dirh", {"lit": "true", "signal_fire": "false"}),
    "lectern": ("dirh", {"has_book": "false"}), "grindstone": ("dirh", {"face": "floor"}),
    "blast_furnace": ("dirh", {"lit": "false"}), "smoker": ("dirh", {"lit": "false"}),
    "beehive": ("dirh", {"honey_level": "0"}), "bee_nest": ("dirh", {"honey_level": "0"}),
    "barrel": ("dir", {"open": "false"}), "observer": ("dir", {"powered": "false"}),
    "sculk_sensor": ("decor", {"sculk_sensor_phase": "inactive", "power": "0"}),
    "calibrated_sculk_sensor": ("dirh", {"sculk_sensor_phase": "inactive", "power": "0"}),
    "sculk_shrieker": ("decor", {"can_summon": "false", "shrieking": "false"}), "sculk_catalyst": ("cube", {"bloom": "false"}),
    "suspicious_sand": ("cube", {"dusted": "0"}), "suspicious_gravel": ("cube", {"dusted": "0"}), "frosted_ice": ("cube", {"age": "0"}),
})
# multipart, кроме заборов/стен/панелей: одно «показательное» состояние. dirh — по модели на каждую сторону (facing),
# decor — одна модель; значения остальных свойств — здесь
MP_STATIC = {
    "pink_petals": ("dirh", {"flower_amount": "4"}), "wildflowers": ("dirh", {"flower_amount": "4"}),
    "leaf_litter": ("dirh", {"segment_amount": "4"}),
    "chiseled_bookshelf": ("dirh", {"slot_%d_occupied" % i: "true" for i in range(6)}),
    "glow_lichen": ("decor", {"down": "true", "up": "false", "north": "false", "south": "false", "west": "false", "east": "false"}),
    "sculk_vein": ("decor", {"down": "true", "up": "false", "north": "false", "south": "false", "west": "false", "east": "false"}),
    "resin_clump": ("decor", {"down": "true", "up": "false", "north": "false", "south": "false", "west": "false", "east": "false"}),
    "pale_moss_carpet": ("decor", {"bottom": "true", "north": "none", "south": "none", "west": "none", "east": "none"}),
    "composter": ("decor", {"level": "0"}), "bamboo": ("decor", {"age": "0", "leaves": "small"}), "soul_fire": ("decor", {}),
}
for _w in "acacia bamboo birch cherry crimson dark_oak jungle mangrove oak pale_oak poplar spruce warped".split():
    MP_STATIC[_w + "_shelf"] = ("dirh", {"powered": "false", "side_chain": "unconnected"})

for _n in "copper_bulb exposed_copper_bulb weathered_copper_bulb oxidized_copper_bulb".split():
    STATIC[_n] = ("cube", {"lit": "true", "powered": "false"})
for _c in "white orange magenta light_blue yellow lime pink gray light_gray cyan purple blue brown green red black".split():
    STATIC[_c + "_candle"] = ("decor", {"candles": "1", "lit": "false"})
STATIC["candle"] = ("decor", {"candles": "1", "lit": "false"})
OFF = {"powered": "false", "lit": "false", "tilt": "none", "waterlogged": "false"}  # у направленных блоков остальные свойства — в «выключенном» виде
FACES = ["down", "up", "north", "south", "west", "east"]  # порядок EnumFacing 1.8.9 = meta направленных блоков

def varify(m):
    """Грани в 1.8.9 ссылаются на текстуры только переменными «#имя» (ModelBlock.resolveTextureName добавляет «#»
    и ищет такую переменную) — прямой путь в грани даёт «missingno» (фиолетово-чёрное). Склеенные модели (flat)
    пишут пути прямо: заводим переменные t0, t1… (или берём уже объявленную с тем же путём)."""
    tex = dict(m.get("textures", {}))
    # «particle»: «#side» внутри той же модели 1.8.9 считает ссылкой вверх (missingno) — подставляем путь
    for k in list(tex):
        v, depth = tex[k], 0
        while v.startswith("#") and v[1:] in tex and depth < 8:
            v, depth = tex[v[1:]], depth + 1
        tex[k] = v
    m["textures"] = tex
    els = m.get("elements")
    if not els:
        return m
    var = {v: k for k, v in tex.items() if not v.startswith("#")}
    n = 0
    for e in els:
        for f in e.get("faces", {}).values():
            t = f.get("texture", "")
            if t and not t.startswith("#"):
                if t not in var:
                    while "t%d" % n in tex:
                        n += 1
                    tex["t%d" % n] = t
                    var[t] = "t%d" % n
                f["texture"] = "#" + var[t]
    m["textures"] = tex
    return m


# id предметов 1.8.9: 256..431 и пластинки 2256..2267 — блоки туда ставить нельзя (предмет-блок перекроет предмет)
def free_ids(used):
    i = 217
    while i < 4096:
        if i not in used and not (256 <= i <= 431) and not (2256 <= i <= 2267):
            yield i
        i += 1


def fetch(url, sha1=None):
    os.makedirs(CACHE, exist_ok=True)
    path = os.path.join(CACHE, hashlib.sha1(url.encode()).hexdigest()[:16] + "-" + url.rsplit("/", 1)[1])
    if not os.path.exists(path):
        print("скачиваю", url)
        data = urllib.request.urlopen(url).read()
        if sha1 and hashlib.sha1(data).hexdigest() != sha1:
            raise SystemExit("не сошлась sha1 у " + url)
        open(path, "wb").write(data)
    return open(path, "rb").read()


# Блоки, которые в 26.3 рисует сущность (модели нет): свои модели из loader/tools/hand/<имя>.json + свой blockstate.
# Медный сундук — закрытый одинарный, по сторонам (dirh), текстура сущности entity/chest/* (лаунчер её распаковывает).
HAND_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "hand")
HAND = {}
for _i, _st in enumerate(("", "exposed_", "weathered_", "oxidized_")):
    _m = json.load(open(os.path.join(HAND_DIR, _st + "copper_chest.json"), encoding="utf-8"))
    _m["textures"]["particle"] = "block/%scopper" % _st if _st else "block/copper_block"
    for _n in (_st + "copper_chest", "waxed_" + _st + "copper_chest"):
        HAND["assets/minecraft/models/block/%s.json" % _n] = _m
        HAND["assets/minecraft/models/item/%s.json" % _n] = {"parent": "block/" + _n}
        HAND["assets/minecraft/blockstates/%s.json" % _n] = {"variants": {
            "facing=north": {"model": "block/" + _n}, "facing=south": {"model": "block/" + _n, "y": 180},
            "facing=west": {"model": "block/" + _n, "y": 270}, "facing=east": {"model": "block/" + _n, "y": 90}}}
        STATIC[_n] = ("dirh", {})


class Jar:
    def __init__(self, data):
        self.z = zipfile.ZipFile(io.BytesIO(data))
        self.names = set(self.z.namelist()) | set(HAND)

    def json(self, path):
        if path in HAND:
            return json.loads(json.dumps(HAND[path]))
        return json.loads(self.z.read(path))

    def model(self, ref):
        return self.json("assets/minecraft/models/" + ref.replace("minecraft:", "") + ".json")

    def has_tex(self, ref):
        return "assets/minecraft/textures/" + ref.replace("minecraft:", "") + ".png" in self.names

    def png(self, ref):
        return self.z.read("assets/minecraft/textures/" + ref.replace("minecraft:", "") + ".png")


def png_alpha(data):
    """'solid' | 'cutout' | 'translucent' по альфе PNG (свой мини-декодер: RGBA/LA/палитра с tRNS)."""
    pos, chunks = 8, {}
    idat = b""
    while pos < len(data):
        n, typ = struct.unpack(">I4s", data[pos:pos + 8])
        body = data[pos + 8:pos + 8 + n]
        if typ == b"IDAT":
            idat += body
        else:
            chunks.setdefault(typ, body)
        pos += 12 + n
    w, h, depth, ctype = struct.unpack(">IIBB", chunks[b"IHDR"][:10])
    if ctype == 3:  # палитра
        trns = chunks.get(b"tRNS", b"")
        vals = set(trns)
        if not vals or vals == {255}:
            return "solid"
        return "cutout" if vals <= {0, 255} else "translucent"
    if ctype not in (4, 6) or depth != 8:
        return "solid"
    bpp = 4 if ctype == 6 else 2
    raw = zlib.decompress(idat)
    stride = w * bpp
    prev = bytearray(stride)
    alphas = set()
    i = 0
    for _ in range(h):
        f = raw[i]
        line = bytearray(raw[i + 1:i + 1 + stride])
        i += 1 + stride
        for x in range(stride):
            a = line[x - bpp] if x >= bpp else 0
            b = prev[x]
            c = prev[x - bpp] if x >= bpp else 0
            if f == 1:
                line[x] = (line[x] + a) & 255
            elif f == 2:
                line[x] = (line[x] + b) & 255
            elif f == 3:
                line[x] = (line[x] + (a + b) // 2) & 255
            elif f == 4:
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                line[x] = (line[x] + (a if pa <= pb and pa <= pc else b if pb <= pc else c)) & 255
        alphas.update(line[bpp - 1::bpp])
        prev = line
    if alphas <= {255}:
        return "solid"
    return "cutout" if alphas <= {0, 255} else "translucent"


ANGLES = {-45, -22.5, 0, 22.5, 45}
THIRD = {"rotation": [10, -45, 170], "translation": [0, 1.5, -2.75], "scale": [0.375, 0.375, 0.375]}
ITEM_FLAT = {"thirdperson": {"rotation": [-90, 0, 0], "translation": [0, 1, -3], "scale": [0.55, 0.55, 0.55]},
             "firstperson": {"rotation": [0, -135, 25], "translation": [0, 4, 2], "scale": [1.7, 1.7, 1.7]}}
FENCE_GUI = {"rotation": [30, 135, 0], "translation": [0, 0, 0], "scale": [0.625, 0.625, 0.625]}  # как у забора 1.8.9


class Converter:
    def __init__(self, jar):
        self.jar = jar
        self.out = {}  # имя файла в models/block/m → json

    def chain(self, ref):
        """[(имя, json)] от модели к корню, текстуры (переменные раскрыты), элементы."""
        items, tex, elements = [], {}, None
        ref = ref.replace("minecraft:", "")
        while ref and not ref.startswith("builtin/"):
            m = self.jar.model(ref)
            items.append((ref, m))
            for k, v in m.get("textures", {}).items():
                tex.setdefault(k, v["sprite"] if isinstance(v, dict) else v)  # в 26.3 текстура может быть {"sprite":…}
            if elements is None and "elements" in m:
                elements = m["elements"]
            ref = m.get("parent", "").replace("minecraft:", "")
        def resolve(v, depth=0):
            while v.startswith("#") and depth < 10:
                v = tex.get(v[1:], "")
                depth += 1
            return v
        return items, {k: resolve(v) for k, v in tex.items()}, elements or [], resolve

    def check(self, ref):
        """None — можно перенести, иначе причина."""
        items, tex, elements, resolve = self.chain(ref)
        if not elements:
            return "нет элементов"
        for e in elements:
            r = e.get("rotation")
            if r and (r.get("angle", 0) not in ANGLES or r.get("axis") not in ("x", "y", "z")):
                return "поворот элемента %s" % r
            for f in e.get("faces", {}).values():
                t = resolve(f["texture"])
                if not t or not self.jar.has_tex(t):
                    return "нет текстуры " + f["texture"]
        return None

    def full_cube(self, ref):
        _, _, el, _ = self.chain(ref)
        return len(el) == 1 and el[0]["from"] == [0, 0, 0] and el[0]["to"] == [16, 16, 16] and not el[0].get("rotation")

    def textures(self, ref):
        _, _, el, resolve = self.chain(ref)
        return sorted({resolve(f["texture"]) for e in el for f in e.get("faces", {}).values()})

    def tinted(self, ref):
        _, _, el, _ = self.chain(ref)
        return any("tintindex" in f for e in el for f in e.get("faces", {}).values())

    def emit(self, ref):
        """Скопировать модель и её родителей в models/block/m/; вернуть путь для blockstate ('m/имя')."""
        ref = ref.replace("minecraft:", "")
        name = ref.split("/", 1)[1]
        if name not in self.out:
            m = dict(self.jar.model(ref))
            o = {}
            parent = m.get("parent", "").replace("minecraft:", "")
            if "elements" in m and parent and not parent.startswith("builtin/"):
                # в 1.8.9 модель с элементами не может иметь родителя: забираем у родителей текстуры и AO, родителя убираем
                tex = {k: (v["sprite"] if isinstance(v, dict) else v) for k, v in m.get("textures", {}).items()}
                p = parent
                while p and not p.startswith("builtin/"):
                    pm = self.jar.model(p)
                    for k, v in pm.get("textures", {}).items():
                        tex.setdefault(k, v["sprite"] if isinstance(v, dict) else v)
                    if "ambientocclusion" in pm:
                        m.setdefault("ambientocclusion", pm["ambientocclusion"])
                    p = pm.get("parent", "").replace("minecraft:", "")
                if tex:
                    m["textures"] = tex
                parent = ""
            if parent and parent != "block/block" and not parent.startswith("builtin/"):
                o["parent"] = "block/m/" + self.emit(parent)[2:]
            elif parent.startswith("builtin/"):
                o["parent"] = parent
            if "ambientocclusion" in m:
                o["ambientocclusion"] = m["ambientocclusion"]
            if "textures" in m:
                o["textures"] = {k: (v["sprite"] if isinstance(v, dict) else v).replace("minecraft:", "") for k, v in m["textures"].items()}
            if "elements" in m:
                els = []
                for e in m["elements"]:
                    ne = {k: e[k] for k in ("from", "to", "shade") if k in e}
                    if "rotation" in e:
                        ne["rotation"] = {k: e["rotation"][k] for k in ("origin", "axis", "angle", "rescale") if k in e["rotation"]}
                    ne["faces"] = {d: {k: f[k] for k in ("uv", "texture", "cullface", "rotation", "tintindex") if k in f}
                                   for d, f in e.get("faces", {}).items()}
                    els.append(ne)
                o["elements"] = els
            self.out[name] = o
        return "m/" + name

    def flat(self, ref):
        """Модель целиком: ([элементы с готовыми путями текстур], ambientocclusion, текстура частиц)."""
        items, tex, elements, resolve = self.chain(ref)
        els = []
        for e in elements:
            ne = {k: copy.deepcopy(e[k]) for k in ("from", "to", "shade", "rotation") if k in e}
            ne["faces"] = {}
            for d, f in e.get("faces", {}).items():
                nf = {k: f[k] for k in ("uv", "cullface", "rotation", "tintindex") if k in f}
                nf["texture"] = resolve(f["texture"]).replace("minecraft:", "")
                ne["faces"][d] = nf
            els.append(ne)
        ao = next((m["ambientocclusion"] for _, m in items if "ambientocclusion" in m), True)
        particle = resolve(tex["particle"]).replace("minecraft:", "") if tex.get("particle") else ""
        return els, ao, particle


TURN = {"north": "east", "east": "south", "south": "west", "west": "north", "up": "up", "down": "down"}


def default_uv(face, f, t):
    """uv, который игра 1.8.9 берёт для грани без своего uv (по положению коробки)."""
    x1, y1, z1 = f
    x2, y2, z2 = t
    return {"down": [x1, 16 - z2, x2, 16 - z1], "up": [x1, z1, x2, z2],
            "north": [16 - x2, 16 - y2, 16 - x1, 16 - y1], "south": [x1, 16 - y2, x2, 16 - y1],
            "west": [z1, 16 - y2, z2, 16 - y1], "east": [16 - z2, 16 - y2, 16 - z1, 16 - y1]}[face]


def turn_y(els, angle, uvlock):
    """Повернуть элементы вокруг центра блока на angle (0/90/180/270) по часовой (вид сверху), как blockstate "y".
    Повёрнутый элемент: точка поворота переезжает, ось x становится z (тот же угол), ось z — x (угол с обратным знаком)."""
    els = copy.deepcopy(els)
    for _ in range(angle // 90):
        for e in els:
            if "rotation" in e:
                r = dict(e["rotation"])
                o = r["origin"]
                r["origin"] = [16 - o[2], o[1], o[0]]
                if r["axis"] == "x":
                    r["axis"] = "z"
                elif r["axis"] == "z":
                    r["axis"], r["angle"] = "x", -r["angle"]
                e["rotation"] = r
            f, t = e["from"], e["to"]
            old_f, old_t = list(f), list(t)
            # (x, z) → (16 − z, x)
            e["from"] = [16 - t[2], f[1], f[0]]
            e["to"] = [16 - f[2], t[1], t[0]]
            faces = {}
            for d, face in e["faces"].items():
                face = dict(face)
                if uvlock and "uv" in face and face["uv"] == default_uv(d, old_f, old_t):
                    del face["uv"]  # uvlock: текстура привязана к миру — как у грани без своего uv
                if "cullface" in face:
                    face["cullface"] = TURN[face["cullface"]]
                faces[TURN[d]] = face
            e["faces"] = faces
    return els


TURN_X = {"up": "north", "north": "down", "down": "south", "south": "up", "east": "east", "west": "west"}


def turn_x(els, angle):
    """Повернуть элементы как blockstate "x" (90 — верх модели смотрит на север): y' = z, z' = 16 − y.
    Только элементы без своего поворота (лишайник, жилы — плоские грани)."""
    els = copy.deepcopy(els)
    for _ in range((angle // 90) % 4):
        for e in els:
            if "rotation" in e:
                raise ValueError("поворот элемента в части с x")
            f, t = e["from"], e["to"]
            e["from"] = [f[0], f[2], 16 - t[1]]
            e["to"] = [t[0], t[2], 16 - f[1]]
            faces = {}
            for d, face in e["faces"].items():
                face = dict(face)
                if "cullface" in face:
                    face["cullface"] = TURN_X[face["cullface"]]
                faces[TURN_X[d]] = face
            e["faces"] = faces
    return els


def when_ok(when, state):
    """Условие "when" части multipart: словарь свойство → "a|b", либо OR / AND."""
    if when is None:
        return True
    if "OR" in when:
        return any(when_ok(w, state) for w in when["OR"])
    if "AND" in when:
        return all(when_ok(w, state) for w in when["AND"])
    return all(state.get(k) in str(v).split("|") for k, v in when.items())


def multipart_states(kind, name=""):
    """Все сочетания свойств 1.8.9 → (состояние в свойствах 26.3, ключ варианта, код для имени модели).
    Стена: сторона none/low (tall не берём — у 1.8.9 нет высоких боковин), плюс столб up.
    MP_STATIC: dirh — facing по всем 6 значениям 1.8.9 (вниз/вверх рисуются как север), decor — одно состояние."""
    if kind == "dirh":
        extra = MP_STATIC[name][1]
        return [(dict(extra, facing=f if f in ("north", "south", "west", "east") else "north"), "facing=" + f, f) for f in FACES]
    if kind == "decor":
        return [(dict(MP_STATIC[name][1]), "normal", "s")]
    out = []
    for n in (0, 1):
        for e in (0, 1):
            for so in (0, 1):
                for w in (0, 1):
                    for up in ((0, 1) if kind == "wall" else (None,)):
                        yes, no = ("low", "none") if kind == "wall" else ("true", "false")
                        st = {"north": yes if n else no, "east": yes if e else no, "south": yes if so else no, "west": yes if w else no}
                        key = {"east": e, "north": n, "south": so, "west": w}
                        if up is not None:
                            st["up"] = "true" if up else "false"
                            key["up"] = up
                        code = "n%de%ds%dw%d" % (n, e, so, w) + ("" if up is None else "u%d" % up)
                        out.append((st, ",".join("%s=%s" % (k, "true" if key[k] else "false") for k in sorted(key)), code))
    return out


def multipart_kind(name):
    if name in MP_STATIC:
        return MP_STATIC[name][0]
    if name.endswith("_fence"):
        return "fence"
    if name.endswith("_wall"):
        return "wall"
    if name.endswith("_pane") or name.endswith("_bars"):
        return "pane"
    return None


def build_multipart(conv, name, bs, kind):
    """Склеить multipart в обычные варианты 1.8.9: на каждое сочетание сторон — одна сгенерированная модель
    (элементы подходящих частей, повёрнутые по "y" самим генератором). Возвращает (варианты, модели, ссылки) или причину отказа (str)."""
    parts = bs["multipart"]
    refs = []
    for p in parts:
        a = p["apply"]
        a = a[0] if isinstance(a, list) else a
        if set(a) - {"model", "x", "y", "uvlock"}:
            return "multipart: %s" % sorted(set(a) - {"model", "x", "y", "uvlock"})
        refs.append(a["model"])
    for r in set(refs):
        bad = conv.check(r)
        if bad:
            return bad
    flats = {r: conv.flat(r) for r in set(refs)}
    variants, models = {}, {}
    for st, key, code in multipart_states(kind, name):
        els, ao, particle = [], True, ""
        if kind == "wall" and not any(when_ok(p.get("when"), st) for p in parts):
            st = dict(st, up="true")  # столб без боковин и без up в игре не бывает, но состояние в таблице 1.8.9 есть — рисуем столб
        for p in parts:
            if not when_ok(p.get("when"), st):
                continue
            a = p["apply"]
            a = a[0] if isinstance(a, list) else a
            fe, fao, fpart = flats[a["model"]]
            try:
                els += turn_y(turn_x(fe, a.get("x", 0)), a.get("y", 0), a.get("uvlock", False))
            except ValueError as ex:
                return str(ex)
            ao = ao and fao
            particle = particle or fpart
        if not els:
            return "пустая модель"
        tex0 = els[0]["faces"][next(iter(els[0]["faces"]))]["texture"]
        m = {"textures": {"particle": particle or tex0}, "elements": els}
        if not ao:
            m["ambientocclusion"] = False
        models["%s_%s" % (name, code)] = m
        variants[key] = {"model": "m/%s_%s" % (name, code)}
    return variants, models, sorted(set(refs))


def kind_of(name, variants):
    keys = set()
    for k in variants:
        for kv in k.split(","):
            if kv:
                keys.add(kv.split("=")[0])
    keys.discard("waterlogged")
    if not keys:
        return "cube"
    if keys == {"axis"}:
        return "pillar"
    if keys == {"facing"} and {k.split("=")[1] for k in variants} <= {"north", "south", "east", "west"}:
        return "facing"
    if keys == {"type"} and name.endswith("_slab"):
        return "slab"
    if keys == {"facing", "half", "shape"} and name.endswith("_stairs"):
        return "stairs"
    if keys == {"facing", "in_wall", "open"} and name.endswith("_fence_gate"):
        return "gate"
    if keys == {"facing", "half", "open"} and name.endswith("_trapdoor"):
        return "trapdoor"
    if keys == {"facing", "half", "hinge", "open"} and name.endswith("_door"):
        return "door"
    if keys == {"face", "facing", "powered"} and name.endswith("_button"):
        return "button"
    if keys == {"powered"} and name.endswith("_pressure_plate"):
        return "plate"
    return None


def one(vs, **want):
    """Один вариант blockstate по свойствам (остальные свойства — любые)."""
    got = pick_states(vs, want)
    return next(iter(got.values())) if got else None


def special(jar, path, name, vs):
    """Блоки, которые переносим особым образом. None — обычный путь; строка — отказ; (вид, варианты в ключах 1.8.9)."""
    keys = set()
    for k in vs:
        keys |= set(props(k))
    keys.discard("waterlogged")
    if name in ("copper_torch", "soul_torch"):  # напольный и настенный факел — один блок: meta 5 вверх, 1..4 к стене
        wall = jar.json(path.replace(name, name.replace("_torch", "_wall_torch")))["variants"]
        out = {"facing=up": vs[""]}
        for k, v in wall.items():
            out["facing=" + props(k)["facing"]] = v
        return "torch", out
    if name.endswith("_coral_fan"):  # веер на полу и на стене — один блок (как направленный)
        wall = jar.json(path.replace("_coral_fan", "_coral_wall_fan"))["variants"]
        by = {"up": vs[""]}
        for k, v in wall.items():
            by[props(k)["facing"]] = v
        return "fan", dir_states(by, {"down": "up"})
    if keys == {"hanging"} and name.endswith("lantern"):  # висит (down) или стоит (up)
        by = {"up": one(vs, hanging="false"), "down": one(vs, hanging="true")}
        return "lantern", dir_states(by, {f: "up" for f in ("north", "south", "west", "east")})
    if name in STATIC:
        kind, want = STATIC[name]
        sel = pick_states(vs, want)
        if not sel:
            return "нет нужного состояния " + str(want)
        if kind == "tall":
            if set(sel) != {"half=lower", "half=upper"}:
                return "двухэтажное: " + ",".join(sel)
            return "tall", {"upper=false": sel["half=lower"], "upper=true": sel["half=upper"]}
        if kind == "dirh":
            by = {k.split("=")[1]: v for k, v in sel.items() if k.startswith("facing=")}
            return "dirh", dir_states(by, {"up": "north", "down": "north"})
        if kind in ("plant", "decor", "cube"):
            return kind, {"": next(iter(sel.values()))}
        return kind, sel
    if keys == {"axis"} and name.endswith("chain"):
        return "chain", {k: v for k, v in vs.items()}
    if "facing" in keys and not (keys - {"facing"} - set(OFF)):
        sel = pick_states(vs, {k: OFF[k] for k in keys - {"facing"}})
        by = {k.split("=")[1]: v for k, v in (sel or {}).items()}
        if set(by) == set(FACES):
            return "dir", {"facing=" + f: by[f] for f in FACES}
    return None


def state_keys(kind, key):
    """Ключ варианта 26.3 → ключи blockstate 1.8.9 (у калитки и двери в 1.8.9 есть ещё «powered», модель от него не зависит;
    кнопка: face floor/ceiling/wall + facing → facing down/up/сторона, у пола и потолка поворот по сторонам не нужен)."""
    if kind in ("gate", "door"):
        return [key + ",powered=false", key + ",powered=true"]
    if kind == "button":
        d = dict(kv.split("=") for kv in key.split(","))
        if d["face"] == "wall":
            return ["facing=%s,powered=%s" % (d["facing"], d["powered"])]
        if d["facing"] != "north":
            return []
        return ["facing=%s,powered=%s" % ("up" if d["face"] == "floor" else "down", d["powered"])]
    return [key or "normal"]


def door_item(conv, ref):
    """Предмет-дверь: плоская дверь из двух картинок (низ и верх), как в инвентаре новых версий (item/<имя>.png лаунчер не берёт)."""
    _, tex, _, _ = conv.chain(ref)
    def quad(y0, t):
        return {"from": [4, y0, 7.5], "to": [12, y0 + 8, 8.5],
                "faces": {"south": {"uv": [0, 0, 16, 16], "texture": t}, "north": {"uv": [16, 0, 0, 16], "texture": t}}}
    return {"textures": {"particle": tex["top"].replace("minecraft:", ""), "t": tex["top"].replace("minecraft:", ""),
                         "b": tex["bottom"].replace("minecraft:", "")},
            "elements": [quad(0, "#b"), quad(8, "#t")], "display": ITEM_FLAT}


def props(key):
    return dict(kv.split("=") for kv in key.split(",") if kv)


def first_variant(v):
    return v[0] if isinstance(v, list) else v


def pick_states(variants, want):
    """Состояния, у которых свойства из want равны нужным; ключ — остальные свойства (без waterlogged).
    Если ничего не подошло — None."""
    out = {}
    for k, v in variants.items():
        d = props(k)
        if any(a in d and d[a] != b for a, b in want.items()):  # свойства, которых у блока нет, не мешают
            continue
        rest = ",".join("%s=%s" % (a, d[a]) for a in sorted(d) if a not in want and a != "waterlogged")
        out.setdefault(rest, v)
    return out or None


def dir_states(by_face, fill):
    """Шесть направлений 1.8.9 (down, up, north, south, west, east): недостающие берутся у fill."""
    out = {}
    for i, f in enumerate(FACES):
        v = by_face.get(f)
        if v is None:
            v = by_face.get(fill.get(f, "")) or next(iter(by_face.values()))
        out["facing=" + f] = v
    return out


def rot_box(box, x, y):
    """Рамка (в шестнадцатых) после поворота blockstate: сначала x, потом y (как в игре)."""
    x1, y1, z1, x2, y2, z2 = box
    pts = [(a - 8, b - 8, c - 8) for a in (x1, x2) for b in (y1, y2) for c in (z1, z2)]
    for _ in range((x // 90) % 4):  # модель «вверх» → «на север»: y' = z, z' = −y
        pts = [(a, c, -b) for a, b, c in pts]
    for _ in range((y // 90) % 4):  # по часовой сверху: (x, z) → (−z, x)
        pts = [(-c, b, a) for a, b, c in pts]
    xs, ys, zs = [p[0] + 8 for p in pts], [p[1] + 8 for p in pts], [p[2] + 8 for p in pts]
    return [min(xs), min(ys), min(zs), max(xs), max(ys), max(zs)]


def model_box(conv, v):
    """Рамка по элементам модели варианта (поворот элементов не учитывается — только from/to)."""
    v = first_variant(v)
    els, _, _ = conv.flat(v["model"])
    if not els:
        return None
    box = [min(e["from"][0] for e in els), min(e["from"][1] for e in els), min(e["from"][2] for e in els),
           max(e["to"][0] for e in els), max(e["to"][1] for e in els), max(e["to"][2] for e in els)]
    return rot_box([max(0, b) for b in box[:3]] + [min(16, b) for b in box[3:]], v.get("x", 0), v.get("y", 0))


META_OF = {"dir": lambda k: FACES.index(props(k)["facing"]), "dirh": lambda k: FACES.index(props(k)["facing"]),
           "lantern": lambda k: FACES.index(props(k)["facing"]), "fan": lambda k: FACES.index(props(k)["facing"]),
           "chain": lambda k: {"y": 0, "x": 1, "z": 2}[props(k)["axis"]], "decor": lambda k: 0}


def boxes_field(conv, kind, variants):
    """10-е поле списка: рамки по meta (для блоков не во весь куб)."""
    if kind not in META_OF:
        return ""
    got = {}
    for k, v in variants.items():
        b = model_box(conv, v)
        if b:
            for i in range(3):  # плоские модели (веер, кувшинка): выделяемая рамка не тоньше 2/16
                if b[i + 3] - b[i] < 2:
                    lo = min(max(0, (b[i] + b[i + 3]) / 2 - 1), 14)
                    b[i], b[i + 3] = lo, lo + 2
            got.setdefault(META_OF[kind](k), b)
    if kind == "fan":  # веер на полу — плоский, на стене — у стены (рамка грубо, как у выделения; коллизии у вееров нет)
        got = {0: [0, 0, 0, 16, 4, 16], 1: [0, 0, 0, 16, 4, 16], 2: [0, 0, 12, 16, 16, 16], 3: [0, 0, 0, 16, 16, 4],
               4: [12, 0, 0, 16, 16, 16], 5: [0, 0, 0, 4, 16, 16]}
    return "|".join("%d:%s" % (m, ",".join(("%.2f" % c).rstrip("0").rstrip(".") for c in b)) for m, b in sorted(got.items()))


PLANTLIKE = {"pink_petals", "wildflowers", "leaf_litter", "glow_lichen", "sculk_vein", "resin_clump", "pale_moss_carpet", "bamboo"}
WOODLIKE = {"barrel", "campfire", "soul_campfire", "lectern", "beehive", "bee_nest", "composter", "chiseled_bookshelf"}


def material(name, kind, layer):
    if kind in ("plant", "torch", "tall", "fan") or name in PLANTLIKE:
        return "plant"
    if name in WOODLIKE or name.endswith("_shelf"):
        return "wood"
    if kind in ("fence", "gate", "trapdoor", "door", "button", "plate") and not any(w in name for w in METAL):
        return "rock" if kind in ("button", "plate") and "blackstone" in name else "wood"
    if kind == "carpet":
        return "cloth"
    if "leaves" in name:
        return "leaves"
    if "glass" in name or layer == "translucent":
        return "glass"
    if any(w in name for w in WOOD) or name.startswith(("cherry_", "mangrove_", "crimson_", "warped_", "pale_oak_", "bamboo_", "poplar_")):
        return "wood"
    if "wool" in name:
        return "cloth"
    if any(w in name for w in METAL):
        return "metal"
    if any(w in name for w in GROUND):
        return "ground"
    return "rock"


def sign_blocks(conv, jar, ru):
    """Таблички 26.3 (в 1.8.9 — сущность, у нас — модель + текст отдельной отрисовкой Mc189Sign).
    На породу четыре блока: <п>_sign и <п>_hanging_sign — вид rot16 (meta = поворот 0..15, как у ванильной таблички),
    <п>_wall_sign и <п>_wall_hanging_sign — dirh. Наклон -67.5° 1.8.9 не умеет: rot_3 = +22.5° и ещё четверть оборота.
    Висячая на потолке поворачивается по 90° (цепи у неё уже под 45°, ещё наклон 1.8.9 не примет)."""
    out = []
    woods = sorted(n.rsplit("/", 1)[1][:-10] for n in jar.names
                   if n.startswith("assets/minecraft/blockstates/") and n.endswith("_sign.json")
                   and not n.endswith(("_hanging_sign.json", "_wall_sign.json")))
    flat_item = lambda t: {"parent": "builtin/generated", "textures": {"layer0": t}, "display": ITEM_FLAT}
    for w in woods:
        if not (jar.has_tex("block/%s_sign" % w) and jar.has_tex("block/%s_hanging_sign" % w)):
            continue
        # стоячая
        els, _, part = conv.flat("block/%s_sign_rot_0" % w)
        models, variants = {}, {}
        for tag, ang in (("r0", 0), ("r1", -22.5), ("r2", -45), ("rm1", 22.5)):
            m = []
            for e in els:
                e = copy.deepcopy(e)
                e["rotation"] = {"origin": [8, 0, 8], "axis": "y", "angle": ang}
                m.append(e)
            models["%s_sign_%s" % (w, tag)] = {"textures": {"particle": part}, "ambientocclusion": False, "elements": m}
        for r in range(16):
            q, k = divmod(r, 4)
            tag = ("r0", "r1", "r2", "rm1")[k]
            if k == 3:
                q += 1
            v = {"model": "m/%s_sign_%s" % (w, tag)}
            if q % 4:
                v["y"] = 90 * (q % 4)
            variants["rotation=%d" % r] = v
        box = "|".join("%d:4,0,4,12,16,12" % r for r in range(16))
        out.append((w + "_sign", "rot16", "cutout", "", "wood", ru.get("block.minecraft.%s_sign" % w, w + "_sign"), variants,
                    ["block/%s_sign_rot_0" % w], {"models": models, "item": flat_item("item/%s_sign" % w)}, box))
        # висячая под блоком
        els, _, part = conv.flat("block/%s_hanging_sign_rot_0" % w)
        for e in els:
            if "rotation" in e and abs(e["rotation"].get("angle", 0)) < 0.01:
                e["rotation"]["angle"] = 0
        models = {"%s_hanging_sign" % w: {"textures": {"particle": part}, "ambientocclusion": False, "elements": els}}
        variants = {}
        for r in range(16):
            q = int(r / 4 + 0.5) % 4
            v = {"model": "m/%s_hanging_sign" % w}
            if q:
                v["y"] = 90 * q
            variants["rotation=%d" % r] = v
        box = "|".join("%d:1,0,1,15,16,15" % r for r in range(16))
        out.append((w + "_hanging_sign", "rot16", "cutout", "", "wood", ru.get("block.minecraft.%s_hanging_sign" % w, w + "_hanging_sign"),
                    variants, ["block/%s_hanging_sign_rot_0" % w], {"models": models, "item": flat_item("item/%s_hanging_sign" % w)}, box))
        # на стене: обычная и висячая
        for kind, boxes in (("wall_sign", {"north": "0,4,14,16,13,16", "south": "0,4,0,16,13,2", "west": "14,4,0,16,13,16", "east": "0,4,0,2,13,16"}),
                            ("wall_hanging_sign", {"north": "0,0,6,16,16,10", "south": "0,0,6,16,16,10", "west": "6,0,0,10,16,16", "east": "6,0,0,10,16,16"})):
            name = "%s_%s" % (w, kind)
            els, _, part = conv.flat("block/" + name)
            for e in els:
                if "rotation" in e and abs(e["rotation"].get("angle", 0)) < 0.01:
                    e["rotation"]["angle"] = 0
            models = {name: {"textures": {"particle": part}, "ambientocclusion": False, "elements": els}}
            st = jar.json("assets/minecraft/blockstates/%s.json" % name)["variants"]
            variants = {}
            for f in FACES:
                src = st["facing=" + (f if f in ("north", "south", "west", "east") else "north")]
                v = {"model": "m/" + name}
                if src.get("y"):
                    v["y"] = src["y"]
                variants["facing=" + f] = v
            box = "|".join("%d:%s" % (i, boxes[f if f in boxes else "north"]) for i, f in enumerate(FACES))
            item = flat_item("item/%s_%s" % (w, "hanging_sign" if "hanging" in kind else "sign"))
            out.append((name, "dirh", "cutout", "", "wood", ru.get("block.minecraft." + name, name), variants,
                        ["block/" + name], {"models": models, "item": item}, box))
    return out


def main():
    report = "--report" in sys.argv
    jar = Jar(fetch(MODERN_URL, MODERN_SHA1))
    idx = json.loads(fetch(ASSET_INDEX))
    ru = json.loads(fetch("https://resources.download.minecraft.net/%s/%s" % (
        idx["objects"]["minecraft/lang/ru_ru.json"]["hash"][:2], idx["objects"]["minecraft/lang/ru_ru.json"]["hash"])))
    conv = Converter(jar)

    old_states = set()
    old_jar = os.environ.get("MC189_OLD_JAR")
    if old_jar:
        with zipfile.ZipFile(old_jar) as z:
            old_states = {n.rsplit("/", 1)[1][:-5] for n in z.namelist() if n.startswith("assets/minecraft/blockstates/")}

    lines = open(os.path.join(RES, "mc189_blocks.txt"), encoding="utf-8").read().splitlines()
    have = {l.split(";")[1]: l for l in lines if l.strip()}
    used = {int(l.split(";")[0]) for l in lines if l.strip()}
    ids = free_ids(used)

    taken, skipped = [], {}
    states = sorted(n for n in jar.names if n.startswith("assets/minecraft/blockstates/") and n.endswith(".json"))
    for path in states:
        name = path.rsplit("/", 1)[1][:-5]
        hand = "assets/minecraft/blockstates/%s.json" % name in HAND
        if name in EXISTED or name in SKIP or name in CONSUMED or name.startswith(SKIP_PREFIX) or (name.endswith(SKIP_SUFFIX) and not hand):
            continue
        if name in old_states:
            skipped[name] = "имя занято в 1.8.9"
            continue
        bs = jar.json(path)
        pre = None
        if "variants" not in bs:
            mk = multipart_kind(name)
            if not mk:
                skipped[name] = "multipart (полки, свечи-россыпи, лианы и т.п.) — позже"
                continue
            res = build_multipart(conv, name, bs, mk)
            if isinstance(res, str):
                skipped[name] = res
                continue
            variants, models, refs = res
            texs = sorted({t for r in refs for t in conv.textures(r)})
            layers = {png_alpha(jar.png(t)) for t in texs}
            layer = "translucent" if "translucent" in layers else "cutout" if "cutout" in layers else "solid"
            if mk in ("fence", "wall"):
                inv, _, ipart = conv.flat("block/%s_inventory" % name)
                models[name + "_inventory"] = {"textures": {"particle": ipart or texs[0]}, "elements": inv}
                item = {"parent": "block/m/" + name + "_inventory", "display": {"thirdperson": THIRD, "gui": FENCE_GUI}}
            else:
                try:
                    lay0 = conv.chain("item/" + name)[1].get("layer0", "").replace("minecraft:", "")
                except KeyError:  # модели предмета нет (у полок и т. п. предмет — модель блока)
                    lay0 = ""
                if lay0 or mk == "pane":
                    item = {"parent": "builtin/generated", "textures": {"layer0": lay0 or texs[0]}, "display": ITEM_FLAT}
                else:  # своего плоского значка нет (полки, книжный шкаф, компостер) — модель блока, как у забора
                    first = next(iter(models))
                    item = {"parent": "block/m/" + first, "display": {"thirdperson": THIRD, "gui": FENCE_GUI}}
            boxes = ""
            if mk in ("dirh", "decor"):  # рамки — по склеенным моделям
                got = {}
                for key, v in variants.items():
                    els = models[v["model"][2:]]["elements"]
                    b = [min(e["from"][0] for e in els), min(e["from"][1] for e in els), min(e["from"][2] for e in els),
                         max(e["to"][0] for e in els), max(e["to"][1] for e in els), max(e["to"][2] for e in els)]
                    b = [max(0, c) for c in b[:3]] + [min(16, c) for c in b[3:]]
                    for i in range(3):
                        if b[i + 3] - b[i] < 2:
                            lo = min(max(0, (b[i] + b[i + 3]) / 2 - 1), 14)
                            b[i], b[i + 3] = lo, lo + 2
                    got.setdefault(0 if mk == "decor" else FACES.index(props(key)["facing"]), b)
                boxes = "|".join("%d:%s" % (m, ",".join(("%.2f" % c).rstrip("0").rstrip(".") for c in b)) for m, b in sorted(got.items()))
            if name in PLANTLIKE and layer == "solid":
                layer = "cutout"  # плоские кусочки с прозрачностью (листва, лишайник…) — не сплошной слой
            title = ru.get("block.minecraft." + name, name)
            taken.append((name, mk, layer, TINT.get(name, ""), material(name, mk, layer), title, variants, refs, {"models": models, "item": item}, boxes))
            continue
        variants = bs["variants"]
        spec = special(jar, path, name, variants)
        if isinstance(spec, str):
            skipped[name] = spec
            continue
        if spec:
            kind, variants = spec
        else:
            kind = kind_of(name, variants)
        refs = [x["model"] for v in variants.values() for x in (v if isinstance(v, list) else [v])]
        first = refs[0]
        if kind == "cube" and not all(conv.full_cube(r) for r in refs):
            chain = [n for n, _ in conv.chain(first)[0]]
            kind = "plant" if any(c in ("block/cross", "block/tinted_cross", "block/cross_emissive") for c in chain) else None
            if kind is None and name.endswith("_carpet") and "block/carpet" in chain:
                kind = "carpet"
            if kind is None and not spec:
                kind = "decor"  # без свойств, форма не куб: свеча, мёд, дорожка… — рамка из модели
        if kind in ("pillar", "facing") and not all(conv.full_cube(r) for r in refs):
            kind = None
        if kind is None:
            skipped[name] = "форма/свойства: " + ",".join(sorted({kv.split("=")[0] for k in variants for kv in k.split(",") if kv}) or ["особая модель"])
            continue
        bad = next((b for b in (conv.check(r) for r in set(refs)) if b), None)
        if bad:
            skipped[name] = bad
            continue
        texs = sorted({t for r in set(refs) for t in conv.textures(r)})
        layers = {png_alpha(jar.png(t)) for t in texs}
        layer = "translucent" if "translucent" in layers else "cutout" if "cutout" in layers else "solid"
        if kind == "plant":
            layer = "cutout" if layer == "solid" else layer
        tint = TINT.get(name, "") if any(conv.tinted(r) for r in set(refs)) else ""
        title = ru.get("block.minecraft." + name, name)
        taken.append((name, kind, layer, tint, material(name, kind, layer), title, variants, refs, None, boxes_field(conv, kind, variants)))

    if "-k" in sys.argv:
        for t in taken:
            if t[1] in ("decor","dir","dirh","fan","lantern","chain","torch","tall") or t[1]=="plant": print(t[1], t[0], t[2], t[9] if len(t)>9 else "")
    print("берём %d блоков:" % len(taken))
    from collections import Counter
    print("  ", dict(Counter(t[1] for t in taken)), dict(Counter(t[2] for t in taken)))
    print("не берём %d (кроме тех, что уже есть в 1.8.9):" % len(skipped))
    for why, n in Counter(skipped.values()).most_common():
        print("   %3d  %s  (%s)" % (n, why, ", ".join(sorted(k for k, v in skipped.items() if v == why)[:6 if "-v" not in sys.argv else 999])))
    if report:
        return

    taken += sign_blocks(conv, jar, ru)

    st_dir = os.path.join(RES, "assets/minecraft/blockstates")
    mb_dir = os.path.join(RES, "assets/minecraft/models/block/m")
    mi_dir = os.path.join(RES, "assets/minecraft/models/item")
    for d in (st_dir, mb_dir, mi_dir):
        os.makedirs(d, exist_ok=True)
    for f in os.listdir(mb_dir):
        os.remove(os.path.join(mb_dir, f))

    third = THIRD
    plant_display = {"thirdperson": {"rotation": [-90, 0, 0], "translation": [0, 1, -3], "scale": [0.55, 0.55, 0.55]},
                     "firstperson": {"rotation": [0, -135, 25], "translation": [0, 4, 2], "scale": [1.7, 1.7, 1.7]}}
    new_lines = []
    for name, kind, layer, tint, mat, title, variants, refs, pre, bx in taken:
        # blockstate
        out = {}
        if pre:  # multipart: модели уже склеены
            out = variants
            conv.out.update(pre["models"])
        for key, v in ([] if pre else variants.items()):
            key = ",".join(kv for kv in key.split(",") if kv and not kv.startswith("waterlogged="))
            def one(x):
                y = {"model": conv.emit(x["model"])}
                for k in ("x", "y", "uvlock", "weight"):
                    if k in x:
                        y[k] = x[k]
                return y
            val = [one(x) for x in v] if isinstance(v, list) else one(v)
            for k2 in state_keys(kind, key):
                out[k2] = val
        json.dump({"variants": out}, open(os.path.join(st_dir, name + ".json"), "w"), indent=1)
        # предмет
        default = {"cube": "normal", "pillar": "axis=y", "slab": "type=bottom", "stairs": "facing=east,half=bottom,shape=straight", "facing": "facing=south",
                   "plant": "normal", "gate": "facing=south,in_wall=false,open=false,powered=false",
                   "trapdoor": "facing=north,half=bottom,open=false", "carpet": "normal", "plate": "powered=false",
                   "door": "facing=north,half=lower,hinge=left,open=false,powered=false", "button": "facing=north,powered=false",
                   "torch": "facing=up", "dir": "facing=up", "lantern": "facing=up", "fan": "facing=up", "dirh": "facing=north",
                   "chain": "axis=y", "decor": "normal", "tall": "upper=false"}.get(kind)
        dv = out[default] if default else None
        dv = dv[0] if isinstance(dv, list) else dv
        if pre:
            item = pre["item"]
        elif kind == "door":
            item = door_item(conv, refs[0])
        elif kind == "button":
            conv.emit("block/%s_inventory" % name)
            item = {"parent": "block/m/%s_inventory" % name, "display": {"thirdperson": third, "gui": FENCE_GUI}}
        elif kind in ("torch", "tall", "fan") or (kind == "dir" and ("amethyst" in name or name.endswith("_bud"))):
            t = conv.textures(dv["model"][2:] if False else refs[0])[0]  # плоский значок из текстуры блока
            item = {"parent": "builtin/generated", "textures": {"layer0": t.replace("minecraft:", "")}, "display": plant_display}
        elif kind == "plant":
            _, tex, el, resolve = conv.chain(refs[0])
            t = tex.get("cross") or tex.get("plant") or resolve(el[0]["faces"][next(iter(el[0]["faces"]))]["texture"])
            item = {"parent": "builtin/generated", "textures": {"layer0": t.replace("minecraft:", "")}, "display": plant_display}
        else:
            item = {"parent": "block/" + dv["model"], "display": {"thirdperson": third}}
            if kind == "stairs":
                item["display"]["gui"] = {"rotation": [0, 180, 0]}
            if kind in ("gate", "trapdoor", "plate", "carpet", "dir", "dirh", "lantern", "chain", "decor"):
                item["display"]["gui"] = FENCE_GUI
        json.dump(varify(item), open(os.path.join(mi_dir, name + ".json"), "w"), indent=1)
        line = ";".join([str(int(have[name].split(";")[0])) if name in have else "", name, title, str(LIGHT.get(name, 0)),
                         "1" if mat == "metal" else "0", kind, layer, tint, mat] + ([bx] if bx else []))
        if name in have:
            lines = [line if l.split(";")[1:2] == [name] else l for l in lines]
        else:
            new_lines.append(line)
    for l in new_lines:
        lines.append(str(next(ids)) + l)
    for name, m in conv.out.items():
        json.dump(varify(m), open(os.path.join(mb_dir, name + ".json"), "w"), indent=1)
    open(os.path.join(RES, "mc189_blocks.txt"), "w", encoding="utf-8", newline="\n").write("\n".join(lines) + "\n")
    print("записано: блоков %d, моделей %d" % (len(taken), len(conv.out)))
    print("лаунчеру: MODERN=%s url=%s sha1=%s" % (MODERN, MODERN_URL, MODERN_SHA1))


if __name__ == "__main__":
    main()
