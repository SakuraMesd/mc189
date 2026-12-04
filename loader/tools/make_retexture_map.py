#!/usr/bin/env python3
"""Карта «старая текстура 1.8.9 → текстура 26.3» для старых ванильных блоков.

  python loader/tools/make_retexture_map.py            # пересобрать launcher/assets/retexture.txt и показать отчёт
  python loader/tools/make_retexture_map.py --preview  # ещё и docs/retexture-preview.png (до/после)

Читает textures/blocks/* из loader/lib/minecraft-1.8.9.jar и textures/block/* из кэшированного client.jar 26.3
(качает make_modern_blocks.fetch). Файлов Mojang не пишет: в репозиторий идёт только текстовая карта «старое=новое».
Лаунчеры при распаковке 26.3 кладут новую текстуру под старым именем (textures/blocks/<старое>.png), игра берёт её
из classpath раньше, чем из client.jar 1.8.9.
Защиты: серая (тонируемая биомом) vs цветная; размер (раскладка кадров/UV) должен совпасть; анимация — у обеих
или ни у одной; вода пропускается.
"""
import io, json, os, sys, zipfile
from PIL import Image
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import make_modern_blocks as mm

HERE = os.path.dirname(os.path.abspath(__file__))
OLD_JAR = os.path.join(HERE, "..", "lib", "minecraft-1.8.9.jar")
OUT = os.path.join(HERE, "..", "..", "launcher", "assets", "retexture.txt")
PREVIEW = os.path.join(HERE, "..", "..", "docs", "retexture-preview.png")
VERSION = 1  # поднять при изменении правил — карта хэшируется и так, но номер виден в файле

COLORS = {"white": "white", "orange": "orange", "magenta": "magenta", "light_blue": "light_blue", "yellow": "yellow",
          "lime": "lime", "pink": "pink", "gray": "gray", "silver": "light_gray", "cyan": "cyan", "purple": "purple",
          "blue": "blue", "brown": "brown", "green": "green", "red": "red", "black": "black"}
WOODS = {"oak": "oak", "spruce": "spruce", "birch": "birch", "jungle": "jungle", "acacia": "acacia", "big_oak": "dark_oak"}

R = {}  # старое -> новое (без .png)
for o, n in WOODS.items():
    R["planks_" + o] = n + "_planks"
    R["log_" + o] = n + "_log"
    R["log_" + o + "_top"] = n + "_log_top"
    R["leaves_" + o] = n + "_leaves"
    R["sapling_" + o] = n + "_sapling"
R["sapling_roofed_oak"] = "dark_oak_sapling"
R["leaves_big_oak"] = "dark_oak_leaves"
for o, n in {"andesite": "andesite", "diorite": "diorite", "granite": "granite"}.items():
    R["stone_" + o] = n
    R["stone_" + o + "_smooth"] = "polished_" + n
R["hardened_clay"] = "terracotta"
for o, n in COLORS.items():
    R["wool_colored_" + o] = n + "_wool"
    R["hardened_clay_stained_" + o] = n + "_terracotta"
    R["glass_" + o] = n + "_stained_glass"
    R["glass_pane_top_" + o] = n + "_stained_glass_pane_top"
R.update({
    "flower_allium": "allium", "flower_blue_orchid": "blue_orchid", "flower_dandelion": "dandelion",
    "flower_houstonia": "azure_bluet", "flower_oxeye_daisy": "oxeye_daisy", "flower_rose": "poppy",
    "flower_tulip_orange": "orange_tulip", "flower_tulip_pink": "pink_tulip", "flower_tulip_red": "red_tulip",
    "flower_tulip_white": "white_tulip",
    "double_plant_fern_bottom": "large_fern_bottom", "double_plant_fern_top": "large_fern_top",
    "double_plant_grass_bottom": "tall_grass_bottom", "double_plant_grass_top": "tall_grass_top",
    "double_plant_paeonia_bottom": "peony_bottom", "double_plant_paeonia_top": "peony_top",
    "double_plant_rose_bottom": "rose_bush_bottom", "double_plant_rose_top": "rose_bush_top",
    "double_plant_syringa_bottom": "lilac_bottom", "double_plant_syringa_top": "lilac_top",
    "double_plant_sunflower_bottom": "sunflower_bottom", "double_plant_sunflower_top": "sunflower_top",
    "double_plant_sunflower_front": "sunflower_front", "double_plant_sunflower_back": "sunflower_back",
    "rail_normal": "rail", "rail_normal_turned": "rail_corner", "rail_golden": "powered_rail",
    "rail_golden_powered": "powered_rail_on", "rail_activator": "activator_rail",
    "rail_activator_powered": "activator_rail_on", "rail_detector": "detector_rail",
    "rail_detector_powered": "detector_rail_on",
    "brick": "bricks", "cobblestone_mossy": "mossy_cobblestone", "stonebrick": "stone_bricks",
    "stonebrick_carved": "chiseled_stone_bricks", "stonebrick_cracked": "cracked_stone_bricks",
    "stonebrick_mossy": "mossy_stone_bricks", "web": "cobweb", "deadbush": "dead_bush", "tallgrass": "short_grass",
    "reeds": "sugar_cane", "waterlily": "lily_pad", "noteblock": "note_block", "mob_spawner": "spawner",
    "slime": "slime_block", "sponge_wet": "wet_sponge", "ice_packed": "packed_ice", "nether_brick": "nether_bricks",
    "quartz_block_chiseled": "chiseled_quartz_block", "quartz_block_chiseled_top": "chiseled_quartz_block_top",
    "quartz_block_lines": "quartz_pillar_side", "quartz_block_lines_top": "quartz_pillar_top",
    "quartz_ore": "nether_quartz_ore", "redstone_lamp_off": "redstone_lamp",
    "sandstone_normal": "sandstone", "sandstone_carved": "chiseled_sandstone", "sandstone_smooth": "cut_sandstone",
    "red_sandstone_normal": "red_sandstone", "red_sandstone_carved": "chiseled_red_sandstone",
    "red_sandstone_smooth": "cut_red_sandstone",
    "prismarine_rough": "prismarine", "prismarine_dark": "dark_prismarine",
    "pumpkin_face_off": "carved_pumpkin", "pumpkin_face_on": "jack_o_lantern",
    "pumpkin_stem_disconnected": "pumpkin_stem", "pumpkin_stem_connected": "attached_pumpkin_stem",
    "melon_stem_disconnected": "melon_stem", "melon_stem_connected": "attached_melon_stem",
    "mushroom_block_skin_red": "red_mushroom_block", "mushroom_block_skin_brown": "brown_mushroom_block",
    "mushroom_block_skin_stem": "mushroom_stem", "mushroom_brown": "brown_mushroom", "mushroom_red": "red_mushroom",
    "farmland_dry": "farmland", "farmland_wet": "farmland_moist",
    "dirt_podzol_side": "podzol_side", "dirt_podzol_top": "podzol_top",
    "grass_side": "grass_block_side", "grass_top": "grass_block_top", "grass_side_snowed": "grass_block_snow",
    "grass_side_overlay": "grass_block_side_overlay",
    "furnace_front_off": "furnace_front", "dispenser_front_horizontal": "dispenser_front",
    "dropper_front_horizontal": "dropper_front",
    "piston_top_normal": "piston_top", "piston_top_sticky": "piston_top_sticky",
    "endframe_eye": "end_portal_frame_eye", "endframe_side": "end_portal_frame_side", "endframe_top": "end_portal_frame_top",
    "trapdoor": "oak_trapdoor", "torch_on": "torch", "redstone_torch_on": "redstone_torch",
    "repeater_off": "repeater", "comparator_off": "comparator",
    "trip_wire": "tripwire", "trip_wire_source": "tripwire_hook", "portal": "nether_portal",
    "fire_layer_0": "fire_0", "fire_layer_1": "fire_1", "anvil_top_damaged_0": "anvil_top",
    "anvil_top_damaged_1": "chipped_anvil_top", "anvil_top_damaged_2": "damaged_anvil_top",
    "hay_block_side": "hay_block_side", "hay_block_top": "hay_block_top",
    "anvil_base": "anvil", "stone_slab_side": "smooth_stone_slab_side", "stone_slab_top": "smooth_stone",
    "iron_bars": "iron_bars", "iron_trapdoor": "iron_trapdoor",
})
for i in range(8):
    R["wheat_stage_%d" % i] = "wheat_stage%d" % i
for i in range(4):
    R["carrots_stage_%d" % i] = "carrots_stage%d" % i
    R["potatoes_stage_%d" % i] = "potatoes_stage%d" % i
for i in range(3):
    R["nether_wart_stage_%d" % i] = "nether_wart_stage%d" % i
    R["cocoa_stage_%d" % i] = "cocoa_stage%d" % i
for o, n in {"wood": "oak", "iron": "iron", "spruce": "spruce", "birch": "birch", "jungle": "jungle",
             "acacia": "acacia", "dark_oak": "dark_oak"}.items():
    R["door_%s_lower" % o] = n + "_door_bottom"
    R["door_%s_upper" % o] = n + "_door_top"

NEVER = {"water_still": "вода: в 26.3 серая и тонируется, в 1.8.9 нет",
         "water_flow": "вода: в 26.3 серая и тонируется, в 1.8.9 нет",
         "command_block": "в 26.3 раскладка командных блоков другая",
         "redstone_dust_line": "раскладка пыли в 26.3 другая (line0/line1/dot)", "redstone_dust_cross": "то же", "redstone_dust_line_overlay": "то же", "redstone_dust_cross_overlay": "то же",
         "itemframe_background": "нет в 26.3 как текстуры блока"}


def load(z, name):
    if name not in z.namelist():
        return None, None
    im = Image.open(io.BytesIO(z.read(name))).convert("RGBA")
    meta = None
    if name + ".mcmeta" in z.namelist():
        try:
            meta = json.loads(z.read(name + ".mcmeta").decode("utf-8"))
        except Exception:
            meta = {}
    return im, meta


def sat(im):
    """Средняя «цветность» (max-min по каналам) непрозрачных пикселей: у тонируемых биомом текстур она ~0."""
    px = [max(p[:3]) - min(p[:3]) for p in im.get_flattened_data() if p[3] > 0] if hasattr(im, "get_flattened_data")         else [max(p[:3]) - min(p[:3]) for p in im.getdata() if p[3] > 0]
    return sum(px) / len(px) if px else 0


def tint_mismatch(a, b):
    """Одна почти серая (тонируется игрой), другая заметно цветная — менять нельзя (вода, трава и т.п.)."""
    sa, sb = sat(a), sat(b)
    return (min(sa, sb) < 10 and max(sa, sb) > 40) or (min(sa, sb) < 3 and max(sa, sb) > 15)


def anim(meta):
    return isinstance(meta, dict) and "animation" in meta


def main():
    zo = zipfile.ZipFile(OLD_JAR)
    zn = zipfile.ZipFile(io.BytesIO(mm.fetch(mm.MODERN_URL, mm.MODERN_SHA1)))
    olds = sorted(n[len("assets/minecraft/textures/blocks/"):-4] for n in zo.namelist()
                  if n.startswith("assets/minecraft/textures/blocks/") and n.endswith(".png"))
    newset = {n[len("assets/minecraft/textures/block/"):-4] for n in zn.namelist()
              if n.startswith("assets/minecraft/textures/block/") and n.endswith(".png")}
    pairs, skipped = [], []
    for o in olds:
        n = R.get(o, o)
        if o in NEVER:
            skipped.append((o, n, NEVER[o])); continue
        if n not in newset:
            skipped.append((o, n, "нет такой текстуры в 26.3")); continue
        io_, mo = load(zo, "assets/minecraft/textures/blocks/%s.png" % o)
        in_, mn = load(zn, "assets/minecraft/textures/block/%s.png" % n)
        if io_.size != in_.size:
            skipped.append((o, n, "размер %s != %s (раскладка UV/кадров)" % (io_.size, in_.size))); continue
        if tint_mismatch(io_, in_):
            skipped.append((o, n, "серая (тонируемая) vs цветная")); continue
        if anim(mo) != anim(mn):
            skipped.append((o, n, "анимация у одной из двух")); continue
        if anim(mn) and in_.size[1] % in_.size[0]:
            skipped.append((o, n, "кадры не квадратные")); continue
        pairs.append((o, n))
    with open(OUT, "w", encoding="utf-8", newline="\n") as f:
        f.write("# retexture v%d: старая текстура 1.8.9 (textures/blocks/<старое>.png) = текстура 26.3 (textures/block/<новое>.png)\n" % VERSION)
        f.write("# генерирует loader/tools/make_retexture_map.py, не править руками\n")
        for o, n in pairs:
            f.write("%s=%s\n" % (o, n))
    print("отображено %d из %d, пропущено %d -> %s" % (len(pairs), len(olds), len(skipped), os.path.normpath(OUT)))
    for o, n, why in skipped:
        print("  пропуск %-34s (%s): %s" % (o, n, why))
    if "--preview" in sys.argv:
        preview(zo, zn, pairs)


SHOW = ("planks_oak log_oak_top log_oak stone_andesite wool_colored_red hardened_clay_stained_red glass_blue cobblestone "
        "stone stonebrick brick bookshelf sandstone_normal netherrack sand dirt gravel gold_ore iron_ore diamond_ore "
        "coal_ore lapis_block obsidian tnt_side furnace_front_off crafting_table_front pumpkin_face_on melon_side "
        "ice snow cactus_side hay_block_side quartz_block_side nether_brick glowstone redstone_lamp_on bedrock "
        "flower_dandelion flower_rose rail_normal door_wood_lower ladder").split()


def preview(zo, zn, pairs):
    m = dict(pairs)
    cols, s, pad = 10, 40, 4
    names = [x for x in SHOW if x in m]
    rows = (len(names) + cols - 1) // cols
    W = cols * (s + pad) + pad
    img = Image.new("RGBA", (W, rows * (2 * s + pad * 2) + pad), (60, 60, 60, 255))
    for i, o in enumerate(names):
        a = Image.open(io.BytesIO(zo.read("assets/minecraft/textures/blocks/%s.png" % o))).convert("RGBA")
        b = Image.open(io.BytesIO(zn.read("assets/minecraft/textures/block/%s.png" % m[o]))).convert("RGBA")
        a, b = a.crop((0, 0, a.width, a.width)), b.crop((0, 0, b.width, b.width))
        x, y = pad + (i % cols) * (s + pad), pad + (i // cols) * (2 * s + pad * 2)
        img.alpha_composite(a.resize((s, s), Image.NEAREST), (x, y))
        img.alpha_composite(b.resize((s, s), Image.NEAREST), (x, y + s + 2))
    os.makedirs(os.path.dirname(PREVIEW), exist_ok=True)
    img.save(PREVIEW)
    print("превью (сверху старое, снизу 26.3):", os.path.normpath(PREVIEW))


main()
