"""Build the shared state list and immutable client assets from project sources."""
import json
import bb26
from pathlib import Path
from shutil import copyfile

BASE = Path(__file__).resolve().parent
RES = BASE.parents[1] / "loader/res"
MC = RES / "assets/minecraft"
OUT = BASE / "dist/resources"
PACK = OUT / "assets/honoka"
CONTRACT = BASE.parent / "tools/blocks26/own26.json"


def write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2)+"\n", encoding="utf8")


def generate():
    blocks, lang, boxes, look = [], {}, {}, {}
    for line in (RES/"mc189_blocks.txt").read_text(encoding="utf-8-sig").splitlines():
        fields = line.split(";")
        legacy, name, label = fields[:3]
        if not name.startswith("mc189_"):
            continue
        kind = fields[5] if len(fields)>5 else "cube"
        assert kind in ("cube","plant","model")
        props = {"facing":["north","south","west","east"]} if kind=="model" else {}
        blocks.append(dict(legacy=int(legacy), name="honoka:"+name, kind=kind, properties=props))
        lang["block.honoka."+name] = label
        # свойства блока 1.8.9 (loader Blocks.java): свечение, слой, материал; старые (id ≤ 216) — без вида и материала
        look["honoka:"+name] = dict(light=int(fields[3]), layer=fields[6] if len(fields)>8 else "solid",
                                    mat=fields[8] if len(fields)>8 else ("metal" if fields[4]=="1" else "rock"),
                                    old=int(legacy)<=216)
        model = "honoka:block/"+name
        if kind=="model":
            data, boxes[name] = bb26.convert(name,MC,PACK)
            variants = {"facing="+face:{"model":model,"y":i*90}
                        for i,face in enumerate(("north","east","south","west"))}
        else:
            variants = {"":{"model":model}}
            data = json.loads((MC/f"models/block/{name}.json").read_bytes())
            data["parent"] = "minecraft:"+data["parent"].replace("block/m/","block/")
            for k, old in data["textures"].items():
                stem = old.split("/")[-1]
                target = PACK/f"textures/block/{stem}.png"
                target.parent.mkdir(parents=True, exist_ok=True)
                copyfile(MC/f"textures/{old}.png", target)
                data["textures"][k] = "honoka:block/"+stem
        write(PACK/f"models/block/{name}.json",data)
        write(PACK/f"blockstates/{name}.json",{"variants":variants})
        write(PACK/f"items/{name}.json",{"model":{"type":"minecraft:model","model":model}})
    blocks.sort(key=lambda b:b["legacy"])
    assert len({b["name"] for b in blocks}) == len(blocks) == 54
    state = 37840
    for b in blocks:
        b["first_state"] = state
        state += len(b["properties"].get("facing",[None]))
    if CONTRACT.exists() and json.loads(CONTRACT.read_bytes()) != blocks:
        raise ValueError("state contract changed; review before regenerating")
    if not CONTRACT.exists():
        write(CONTRACT,blocks)
    write(OUT/"model_boxes.json",boxes)
    write(OUT/"own26.json",blocks)
    write(OUT/"own_look26.json",look)
    write(PACK/"lang/ru_ru.json",lang)


def gui():
    """Окна как в 1.8.9: шрифт Monocraft (атлас tools/make_font.py, OFL) и атлас меню режимов — в honoka26/ jar."""
    for src in ("mc189_font.txt", "mc189_font-OFL.txt", "assets/minecraft/textures/font/mc189_font.png",
                "mc189_gui/modes_atlas.png", "mc189_gui/modes_atlas.txt"):
        target = OUT/"honoka26"/Path(src).name
        target.parent.mkdir(parents=True, exist_ok=True)
        copyfile(RES/src, target)


def editors():
    """Окна администрирования 1.8.9 (kit/Items26): номера предметов 1.8.9 → 26.4.1, свои предметы 6000+."""
    for src in (BASE.parent/"tools/items26/items26.json", RES/"mc189_items.txt"):
        target = OUT/"honoka26"/src.name
        target.parent.mkdir(parents=True, exist_ok=True)
        copyfile(src, target)


if __name__ == "__main__":
    generate()
    gui()
    editors()
