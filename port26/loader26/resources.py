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
            data, item, boxes[name] = bb26.convert(name,MC,PACK)
            write(PACK/f"models/item/{name}.json",item)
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
        item_model = "honoka:item/"+name if kind=="model" else model
        write(PACK/f"items/{name}.json",{"model":{"type":"minecraft:model","model":item_model}})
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
                "mc189_gui/modes_atlas.png", "mc189_gui/modes_atlas.txt",
                "mc189_gui/splash.png", "mc189_gui/splash_bg.jpg", "mc189_gui/splash.txt"):  # экран загрузки (Splash)
        target = OUT/"honoka26"/Path(src).name
        target.parent.mkdir(parents=True, exist_ok=True)
        copyfile(RES/src, target)


def editors():
    """Окна администрирования 1.8.9 (kit/Items26): номера предметов 1.8.9 → 26.4.1, свои предметы 6000+."""
    for src in (BASE.parent/"tools/items26/items26.json", RES/"mc189_items.txt"):
        target = OUT/"honoka26"/src.name
        target.parent.mkdir(parents=True, exist_ok=True)
        copyfile(src, target)


def png(path, w, h, px):
    """RGBA PNG без сторонних библиотек; px[y][x] = ARGB."""
    import struct, zlib
    raw = b"".join(b"\0" + b"".join(struct.pack(">I", ((c << 8) | (c >> 24)) & 0xffffffff) for c in row) for row in px)
    chunk = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
                     + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))


def hotbar():
    """Хотбар 1.8.9 (loader/src-mc/Mc189Hud.hotbar, свой рисунок): спрайты honoka:hud/hotbar 182×22 и hotbar_selection 24×23
    (в 26 рамка на строку выше, нижняя строка пустая). Подменяет их HudCanvas.blitSprite (PatchesLook.Hotbar)."""
    bar = [[0] * 182 for _ in range(22)]
    for y in range(22):
        for x in range(182):
            u = (x + 19) % 20
            dx, dy = min(u, 18 - u), min(y - 1, 20 - y)
            c = 0
            if dx >= 0 and dy >= 0 and dx + dy >= 2:
                c = 0x68171717 if y < 18 else 0x84111111
                if dx == 0 or dy == 0 or dx + dy == 2:
                    c = 0xbf606060 if dy == 0 and y > 10 else 0x96d6d6d6
            bar[y][x] = c
    sel = [[0] * 24 for _ in range(23)]
    for y in range(22):
        for x in range(24):
            dx, dy = min(x - 1, 22 - x), min(y, 21 - y)
            edge, corner = min(dx, dy), dx + dy
            c = 0
            if edge >= 0 and corner >= 3:
                if edge == 0 or corner == 3: c = 0xf51a1a1a
                elif edge == 1 or corner == 4: c = 0xffffffff
                elif edge == 2: c = 0xffeeeeee if corner <= 7 else 0xff969696
                else: c = 0x30ffffff
            sel[y][x] = c
    png(PACK/"textures/gui/sprites/hud/hotbar.png", 182, 22, bar)
    png(PACK/"textures/gui/sprites/hud/hotbar_selection.png", 24, 23, sel)


def build_label():
    """Метка выпуска загрузчика → /build26.txt в jar (Channels.build, привет серверу в honoka:hohello).
    Выпуск кладёт её в res26/net/build26.txt; нет файла — «коммит-время», как build-loader 1.8.9."""
    import subprocess, datetime
    src = BASE / "res26/net/build26.txt"
    if src.is_file():
        label = src.read_text(encoding="utf-8").strip()
    else:
        try:
            rev = subprocess.run(["git", "rev-parse", "--short", "HEAD"], cwd=BASE, capture_output=True, text=True).stdout.strip() or "dev"
        except OSError:
            rev = "dev"
        label = rev + "-" + datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%d%H%M")
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT/"build26.txt").write_text(label, encoding="utf-8")


if __name__ == "__main__":
    build_label()
    generate()
    gui()
    editors()
    hotbar()
