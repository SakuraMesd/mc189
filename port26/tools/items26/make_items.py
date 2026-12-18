"""Generate items26.json. convert() takes decoded 1.8 NBT, not binary NBT.
Supports display.Name/Lore/color, ench, StoredEnchantments, book pages/title/
author/generation/resolved. Unsupported tags remain in custom_data. Runtime
registration of honoka items and their model assets is separate.
"""
import json
from pathlib import Path
from urllib.request import urlopen

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
REPORT = ROOT / "port26/data26/registries.json"
if not REPORT.exists():
    REPORT = Path("D:/HOKARIA-Project/port26-ext/mc/gen/out/reports/registries.json")
URL = "https://raw.githubusercontent.com/PrismarineJS/minecraft-data/master/data/pc/common/legacy.json"
RENAMES = dict(sign="oak_sign", grass="short_grass", dandelion_yellow="yellow_dye",
               rose_red="red_dye", cactus_green="green_dye", boat="oak_boat")
ENCHANTS = {}
for offset, names in [
    (0, "protection fire_protection feather_falling blast_protection projectile_protection respiration aqua_affinity thorns depth_strider"),
    (16, "sharpness smite bane_of_arthropods knockback fire_aspect looting"),
    (32, "efficiency silk_touch unbreaking fortune"),
    (48, "power punch flame infinity"), (61, "luck_of_the_sea lure")]:
    ENCHANTS.update(enumerate(names.split(), offset))


def convert(table, ident, damage=0, nbt=None):
    key = f"{ident}:{damage}"
    worn = key not in table and (ident in {259,261,346,359,398} or
        any(a <= ident <= b for a,b in [(256,258),(267,279),(283,286),(290,294),(298,317)]))
    item = table[f"{ident}:0" if worn else key]
    c = item["components"].copy()
    if worn:
        c["minecraft:damage"] = damage
    tags = dict(nbt or {})
    display = dict(tags.pop("display", {}))
    for src, dst in [("Name","custom_name"), ("Lore","lore"), ("color","dyed_color")]:
        if src in display:
            c["minecraft:"+dst] = display.pop(src)
    if display:
        tags["display"] = display
    for src, dst in [("ench","enchantments"), ("StoredEnchantments","stored_enchantments")]:
        for e in tags.pop(src, []):
            if e["id"] in ENCHANTS:
                c.setdefault("minecraft:"+dst, {})["minecraft:"+ENCHANTS[e["id"]]] = e["lvl"]
            else:
                tags.setdefault(src, []).append(e)
    if ident in (386,387) and "pages" in tags:
        pages = list(tags.pop("pages"))
        if ident == 387:
            for i, page in enumerate(pages):
                try:
                    pages[i] = json.loads(page)
                except ValueError:
                    pass
            book = {k:tags.pop(k) for k in ("author","title","generation","resolved") if k in tags}
            c["minecraft:written_book_content"] = dict(book, pages=pages)
        else:
            c["minecraft:writable_book_content"] = {"pages":pages}
    if tags:
        c["minecraft:custom_data"] = {**c.get("minecraft:custom_data", {}), "legacy":tags}
    return {"id":item["id"], "components":c}


def build():
    registry = json.loads(REPORT.read_bytes())["minecraft:item"]["entries"]
    cache = HERE / "legacy.json"
    if not cache.exists():
        with urlopen(URL, timeout=60) as response:
            data = response.read()
        json.loads(data)["items"]
        cache.write_bytes(data)
    table, errors = {}, {}

    def add(key, name, **props):
        if name.startswith("minecraft:") and name not in registry:
            errors[key] = "not in item registry: "+name
            return
        table[key] = {"id":name, "components":{"minecraft:"+k:v for k,v in props.items()}}

    for k, v in json.loads(cache.read_bytes())["items"].items():
        i = int(k.split(":")[0])
        if i <= 197 or 256 <= i <= 431 or 2256 <= i <= 2267:
            if i == 426:
                continue
            name = v.split(":")[1]
            add(k, "minecraft:"+RENAMES.get(name,name))
    for i in [*range(198), *range(256,426), *range(427,432), *range(2256,2268)]:
        if not any(k.startswith(f"{i}:") for k in table):
            errors[f"{i}:*"] = "no legacy item form"
    for m, name in [(0,"water"),(16,"awkward"),(32,"thick"),(64,"mundane"),(8192,"mundane")]:
        add(f"373:{m}", "minecraft:potion", potion_contents={"potion":"minecraft:"+name})
    for i, name in enumerate("none regeneration swiftness fire_resistance poison healing night_vision none weakness strength slowness leaping harming water_breathing invisibility".split()):
        if name == "none":
            continue
        for flag, prefix in [(0,""),(32,"strong_"),(64,"long_")]:
            if flag == 32 and i not in (1,2,4,5,9,11,12) or flag == 64 and i in (5,12):
                continue
            for base, bottle in [(8192,"potion"),(16384,"splash_potion")]:
                add(f"373:{base+flag+i}", "minecraft:"+bottle, potion_contents={"potion":"minecraft:"+prefix+name})
    for start, names in [(50,"creeper skeleton spider giant zombie slime ghast zombified_piglin enderman cave_spider silverfish blaze magma_cube ender_dragon wither bat witch endermite guardian"),
                         (90,"pig sheep cow chicken squid wolf mooshroom snow_golem ocelot iron_golem horse rabbit"), (120,"villager")]:
        for i,name in enumerate(names.split(),start):
            if i not in (53,63,64,97,99):
                add(f"383:{i}", "minecraft:"+name+"_spawn_egg")
    forms = dict(bamboo_sapling="bamboo", kelp_plant="kelp", twisting_vines_plant="twisting_vines",
                 weeping_vines_plant="weeping_vines", beetroots="beetroot_seeds", cave_vines="glow_berries",
                 cave_vines_plant="glow_berries", pitcher_crop="pitcher_pod", sweet_berry_bush="sweet_berries",
                 torchflower_crop="torchflower_seeds")
    for line in (ROOT/"loader/res/mc189_blocks.txt").read_text(encoding="utf8").splitlines():
        i, name = line.split(";")[:2]
        name = forms.get(name, name)
        if name.endswith("_wall_hanging_sign"):
            name = name.replace("_wall_hanging_sign","_hanging_sign")
        elif name.endswith("_wall_sign"):
            name = name.replace("_wall_sign","_sign")
        add(i+":0", ("honoka:" if name.startswith("mc189_") else "minecraft:")+name)
    for line in (ROOT/"loader/res/mc189_items.txt").read_text(encoding="utf8").splitlines():
        i,name = line.split(";")[:2]
        add(i+":0", "minecraft:"+name)
    for row in json.loads((ROOT/"server/items/items.json").read_bytes())["items"]:
        name = "honoka:"+row["key"].replace(":", "/")
        add(str(row["id"])+":0", name, custom_name=row["name"], lore=row.get("desc","").splitlines(),
            item_model="honoka:"+Path(row.get("model") or row["key"]).stem.replace(":", "/"), custom_data={"honoka_id":row["id"]})
    return table, errors


if __name__ == "__main__":
    table, errors = build()
    (HERE/"items26.json").write_text(json.dumps(table,ensure_ascii=False,indent=2),encoding="utf8")
    (HERE/"unmapped.txt").write_text("".join(f"{k} {v}\n" for k,v in errors.items()),encoding="utf8")
    print(len(table), "mapped,", len(errors), "unmapped")
