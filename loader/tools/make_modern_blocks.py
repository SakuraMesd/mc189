"""
Блоки из свежей версии Minecraft в наш 1.8.9: кубы, столбы (брёвна), ступеньки, полублоки, растения-кресты.

  python loader/tools/make_modern_blocks.py            # скачает client.jar версии MODERN (в кэш) и пересоберёт
  python loader/tools/make_modern_blocks.py --report   # только показать, что попадёт и что нет

Что делает:
  - loader/res/mc189_blocks.txt — дописывает новые блоки (id не меняются никогда: старые строки остаются,
    новые получают следующий свободный id; 256..431 и 2256..2267 заняты предметами 1.8.9);
  - loader/res/assets/minecraft/blockstates/<имя>.json, models/block/m/*.json, models/item/<имя>.json —
    модели свежей версии, переписанные под 1.8.9 (без multipart, без display новых версий, родитель block/block убран);
  - текстуры НЕ кладёт: их достаёт из client.jar сам лаунчер у игрока (textures/block/*) — файлы Mojang мы не раздаём.

Формат строки mc189_blocks.txt: id;имя;название;свет;металл;вид;слой;цвет;материал
  вид: cube | pillar | facing | slab | stairs | plant   слой: solid | cutout | translucent
  цвет: оттенок RGB hex для серых текстур (листва, трава) или пусто   материал: rock | wood | metal | leaves | plant | glass | ground | cloth
"""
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
    EXISTED |= {c + "_wool", c + "_stained_glass", c + "_terracotta"}

# служебные и «живые» блоки — у нас они были бы просто кубами без смысла
SKIP_PREFIX = ("waxed_", "infested_", "potted_", "test_")
SKIP = set("""
air cave_air void_air structure_void structure_block jigsaw command_block chain_command_block repeating_command_block light
spawner trial_spawner vault test_instance_block reinforced_deepslate
""".split())

LIGHT = {"ochre_froglight": 15, "verdant_froglight": 15, "pearlescent_froglight": 15, "shroomlight": 15,
         "crying_obsidian": 10, "magma_block": 3, "firefly_bush": 2, "open_eyeblossom": 0}

WOOD = ("planks", "_log", "_wood", "_stem", "hyphae", "bamboo", "mangrove_roots")
METAL = ("copper", "iron", "gold", "netherite", "raw_", "chain", "heavy_core", "lodestone")
GROUND = ("mud", "dirt", "moss_block", "pale_moss_block", "clay", "farmland", "snow", "powder", "rooted", "concrete_powder",
          "suspicious", "dripstone_block", "sand")
# серые текстуры, которые игра красит (как BlockColors новых версий); остальные с tintindex уже цветные
TINT = {"mangrove_leaves": "92C648", "bush": "91BD59", "tall_grass": "91BD59", "large_fern": "91BD59"}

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


class Jar:
    def __init__(self, data):
        self.z = zipfile.ZipFile(io.BytesIO(data))
        self.names = set(self.z.namelist())

    def json(self, path):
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
                tex.setdefault(k, v)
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
                tex = dict(m.get("textures", {}))
                p = parent
                while p and not p.startswith("builtin/"):
                    pm = self.jar.model(p)
                    for k, v in pm.get("textures", {}).items():
                        tex.setdefault(k, v)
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
                o["textures"] = {k: v.replace("minecraft:", "") for k, v in m["textures"].items()}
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
    return None


def material(name, kind, layer):
    if kind == "plant":
        return "plant"
    if "leaves" in name:
        return "leaves"
    if "glass" in name or layer == "translucent":
        return "glass"
    if any(w in name for w in WOOD) or name.startswith(("cherry_", "mangrove_", "crimson_", "warped_", "pale_oak_", "bamboo_")):
        return "wood"
    if "wool" in name:
        return "cloth"
    if any(w in name for w in METAL):
        return "metal"
    if any(w in name for w in GROUND):
        return "ground"
    return "rock"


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
        if name in EXISTED or name in SKIP or name.startswith(SKIP_PREFIX):
            continue
        if name in old_states:
            skipped[name] = "имя занято в 1.8.9"
            continue
        bs = jar.json(path)
        if "variants" not in bs:
            skipped[name] = "multipart (заборы, стены, панели) — позже"
            continue
        variants = bs["variants"]
        kind = kind_of(name, variants)
        refs = [x["model"] for v in variants.values() for x in (v if isinstance(v, list) else [v])]
        first = refs[0]
        if kind == "cube" and not all(conv.full_cube(r) for r in refs):
            chain = [n for n, _ in conv.chain(first)[0]]
            kind = "plant" if any(c in ("block/cross", "block/tinted_cross", "block/cross_emissive") for c in chain) else None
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
        taken.append((name, kind, layer, tint, material(name, kind, layer), title, variants, refs))

    print("берём %d блоков:" % len(taken))
    from collections import Counter
    print("  ", dict(Counter(t[1] for t in taken)), dict(Counter(t[2] for t in taken)))
    print("не берём %d (кроме тех, что уже есть в 1.8.9):" % len(skipped))
    for why, n in Counter(skipped.values()).most_common():
        print("   %3d  %s  (%s)" % (n, why, ", ".join(sorted(k for k, v in skipped.items() if v == why)[:6 if "-v" not in sys.argv else 999])))
    if report:
        return

    st_dir = os.path.join(RES, "assets/minecraft/blockstates")
    mb_dir = os.path.join(RES, "assets/minecraft/models/block/m")
    mi_dir = os.path.join(RES, "assets/minecraft/models/item")
    for d in (st_dir, mb_dir, mi_dir):
        os.makedirs(d, exist_ok=True)
    for f in os.listdir(mb_dir):
        os.remove(os.path.join(mb_dir, f))

    third = {"rotation": [10, -45, 170], "translation": [0, 1.5, -2.75], "scale": [0.375, 0.375, 0.375]}
    plant_display = {"thirdperson": {"rotation": [-90, 0, 0], "translation": [0, 1, -3], "scale": [0.55, 0.55, 0.55]},
                     "firstperson": {"rotation": [0, -135, 25], "translation": [0, 4, 2], "scale": [1.7, 1.7, 1.7]}}
    new_lines = []
    for name, kind, layer, tint, mat, title, variants, refs in taken:
        # blockstate
        out = {}
        for key, v in variants.items():
            key = ",".join(kv for kv in key.split(",") if kv and not kv.startswith("waterlogged="))
            def one(x):
                y = {"model": conv.emit(x["model"])}
                for k in ("x", "y", "uvlock", "weight"):
                    if k in x:
                        y[k] = x[k]
                return y
            out[key or "normal"] = [one(x) for x in v] if isinstance(v, list) else one(v)
        json.dump({"variants": out}, open(os.path.join(st_dir, name + ".json"), "w"), indent=1)
        # предмет
        default = {"cube": "normal", "pillar": "axis=y", "slab": "type=bottom", "stairs": "facing=east,half=bottom,shape=straight", "facing": "facing=south",
                   "plant": "normal"}[kind]
        dv = out[default]
        dv = dv[0] if isinstance(dv, list) else dv
        if kind == "plant":
            _, tex, el, resolve = conv.chain(refs[0])
            t = tex.get("cross") or tex.get("plant") or resolve(el[0]["faces"][next(iter(el[0]["faces"]))]["texture"])
            item = {"parent": "builtin/generated", "textures": {"layer0": t.replace("minecraft:", "")}, "display": plant_display}
        else:
            item = {"parent": "block/" + dv["model"], "display": {"thirdperson": third}}
            if kind == "stairs":
                item["display"]["gui"] = {"rotation": [0, 180, 0]}
        json.dump(item, open(os.path.join(mi_dir, name + ".json"), "w"), indent=1)
        line = ";".join([str(int(have[name].split(";")[0])) if name in have else "", name, title, str(LIGHT.get(name, 0)),
                         "1" if mat == "metal" else "0", kind, layer, tint, mat])
        if name in have:
            lines = [line if l.split(";")[1:2] == [name] else l for l in lines]
        else:
            new_lines.append(line)
    for l in new_lines:
        lines.append(str(next(ids)) + l)
    for name, m in conv.out.items():
        json.dump(m, open(os.path.join(mb_dir, name + ".json"), "w"), indent=1)
    open(os.path.join(RES, "mc189_blocks.txt"), "w", encoding="utf-8", newline="\n").write("\n".join(lines) + "\n")
    print("записано: блоков %d, моделей %d" % (len(taken), len(conv.out)))
    print("лаунчеру: MODERN=%s url=%s sha1=%s" % (MODERN, MODERN_URL, MODERN_SHA1))


if __name__ == "__main__":
    main()
