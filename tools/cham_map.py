"""Мир Minecraft (1.16–1.21, папка сохранения) → карты режима «Хамелеон»: каждая зона — отдельный мир сервера (docs/CHAMELEON-MODE.md, «Карты»).

  python -X utf8 tools/cham_map.py <карта.json> <папка мира> <выход>

карта.json — maps/<id>.json: id, name, first (номер первого мира, 12…47), zones {"4"|"8"|"16": {at: [x, z], half}}, center [x, z] — куда выходят охотники,
ground — на каких блоках могут появляться прячущиеся, margin — сколько блоков мира оставить за краем, bottom — ниже этого ничего нет.
Выход: папки world_mapN (кубы сервера) и <id>.json — запись для maps в module/chameleon/config.json.
Блоки переводит редактор построек (modules189/editor, Modern): нужны собранный loader/build и JDK 17+."""
import glob, json, os, struct, subprocess, sys, tempfile, zlib

import numpy as np

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
sys.path.insert(0, os.path.join(ROOT, "tools"))
import anvil  # noqa: E402

AIR, BARRIER, BEDROCK, BRICK, GLOW = 0, 166 << 4, 7 << 4, 98 << 4, 89 << 4
FIRST, TOP = 12, 256
# за краем карты стена из барьеров встаёт только там, где можно пройти; эти блоки и так не пускают
FULL = "stone granite diorite andesite dirt grass_block podzol coarse_dirt sand gravel clay bedrock cobblestone planks _log _wood leaves _ore _block concrete wool bricks sandstone terracotta obsidian netherrack".split()
THIN = "slab stairs wall fence carpet pane door button plate sign bed torch grass_path".split()


def sections(c):
    """Секции чанка: 1.18+ и 1.13–1.17 (Level.Sections; до 1.16 номера переходили через границу long)."""
    level, version = c.get("Level", c), c.get("DataVersion", 0)
    for s in level.get("Sections", level.get("sections", [])):
        if "Palette" in s and "BlockStates" in s:
            pal = [anvil.state_name(q) for q in s["Palette"]]
            bits, d = max(4, (len(pal) - 1).bit_length()), [v & (1 << 64) - 1 for v in s["BlockStates"]]
            mask = (1 << bits) - 1
            if version >= 2529:
                per = 64 // bits
                out = [d[i // per] >> i % per * bits & mask for i in range(4096)]
            else:
                big = sum(v << 64 * i for i, v in enumerate(d))
                out = [big >> i * bits & mask for i in range(4096)]
            yield s["Y"], pal, out
        else:
            r = anvil.section_blocks(s)
            if r:
                yield s["Y"], r[0], r[1]


def read(world, x0, x1, z0, z1):
    names = {"minecraft:air": 0}
    a = np.zeros((TOP, z1 - z0, x1 - x0), np.uint16)
    for f in glob.glob(os.path.join(world, "region", "*.mca")):
        rx, rz = (int(v) * 512 for v in os.path.basename(f).split(".")[1:3])
        if rx + 512 <= x0 or rx >= x1 or rz + 512 <= z0 or rz >= z1:
            continue
        for cx, cz, c in anvil.chunks(f):
            bx, bz = cx * 16 - x0, cz * 16 - z0
            if not (0 <= bx < x1 - x0 and 0 <= bz < z1 - z0):
                continue
            for y, pal, out in sections(c):
                if 0 <= y < TOP // 16:
                    m = np.array([names.setdefault(p, len(names)) for p in pal], np.uint16)
                    a[y * 16:y * 16 + 16, bz:bz + 16, bx:bx + 16] = m[np.array(out)].reshape(16, 16, 16)
    return list(names), a


def ours(names):
    with tempfile.TemporaryDirectory() as t:
        ed = os.path.join(ROOT, "modules189", "editor")
        cp = os.pathsep.join([t, os.path.join(ROOT, "loader", "build", "classes"), *glob.glob(os.path.join(ROOT, "loader", "lib", "*.jar"))])
        src = [p for p in glob.glob(os.path.join(ed, "client", "**", "*.java"), recursive=True)] + [os.path.join(ed, "test", "ink", "hoka", "edit", "Names.java")]
        subprocess.run(["javac", "-nowarn", "-encoding", "UTF-8", "--release", "17", "-cp", cp, "-d", t, *src], check=True, stderr=subprocess.DEVNULL)
        i, o = os.path.join(t, "in.txt"), os.path.join(t, "out.txt")
        open(i, "w", encoding="utf8").write("\n".join(names) + "\n")
        subprocess.run(["java", "-cp", cp, "ink.hoka.edit.Names", os.path.join(ed, "test", "data", "states.txt.gz"), i, o], check=True)
        return [l.split(" ", 2) for l in open(o, encoding="utf8").read().splitlines()]


def main():
    cfg, world, out = json.load(open(sys.argv[1], encoding="utf8")), sys.argv[2], sys.argv[3]
    m, bottom, zones = cfg.get("margin", 96), cfg.get("bottom", 32), cfg["zones"]
    lo = [min(z["at"][i] - z["half"] for z in zones.values()) - m for i in (0, 1)]
    hi = [max(z["at"][i] + z["half"] for z in zones.values()) + m for i in (0, 1)]
    x0, z0 = (v >> 4 << 4 for v in lo)
    x1, z1 = ((v >> 4) + 1 << 4 for v in hi)
    names, a = read(world, x0, x1, z0, z1)
    conv = ours(names)
    ids = np.array([int(c[0]) for c in conv], np.uint16)
    short = [n.split("[")[0].replace("minecraft:", "") for n in names]
    near = {}
    used = np.bincount(a[bottom:].ravel(), minlength=len(names))
    for i, c in enumerate(conv):
        if c[1] != "0" and used[i]:
            k = (short[i], c[2].split("[")[0].replace("minecraft:", ""))
            near[k] = near.get(k, 0) + int(used[i])
    print("заменено похожим:", ", ".join(f"{k[0]} → {k[1]} ×{n}" for k, n in sorted(near.items(), key=lambda q: -q[1])) or "ничего")
    full = np.array([any(q in s for q in FULL) and not any(q in s for q in THIN) for s in short])
    tree = np.array(["leaves" in s or s.endswith("_log") for s in short])
    soft = np.array([int(c[0]) == 0 or s in ("grass", "short_grass", "fern", "dandelion", "poppy", "azure_bluet", "oxeye_daisy", "cornflower", "allium", "blue_orchid", "lily_of_the_valley") or "tulip" in s for c, s in zip(conv, short)])
    ground = np.isin(np.array(short), cfg["ground"])
    w = ids[a]
    w[:bottom] = AIR
    w[bottom] = BEDROCK
    rnd = np.random.default_rng(cfg.get("seed", 7))
    rooms = {}
    cx, cz = cfg["center"]

    def stand(x, z):
        """Высота, на которой стоят в этом столбце под открытым небом (деревья не в счёт); None — вода, крыша, тесно."""
        col = a[:, z - z0, x - x0]
        for y in range(TOP - 3, bottom, -1):
            if soft[col[y]] or tree[col[y]]:
                continue
            return y + 1 if ground[col[y]] and soft[col[y + 1]] and soft[col[y + 2]] else None

    cy = stand(cx, cz)
    if cy is None:
        sys.exit(f"center {cx} {cz}: там нельзя стоять")
    for n, (size, z) in enumerate(sorted(zones.items(), key=lambda q: int(q[0]))):
        (ax, az), h, wid = z["at"], z["half"], cfg["first"] + n
        bx0, bx1, bz0, bz1 = (v >> 4 << 4 for v in (ax - h - m, ax + h + m + 15, az - h - m, az + h + m + 15))
        sl = np.s_[:, bz0 - z0:bz1 - z0, bx0 - x0:bx1 - x0]
        v, raw = w[sl].copy(), a[sl]
        # стена по краю зоны
        for k in range(-h, h + 1):
            for x, q in ((ax + k, az - h), (ax + k, az + h), (ax - h, az + k), (ax + h, az + k)):
                c = v[bottom + 1:160, q - bz0, x - bx0]
                c[~full[raw[bottom + 1:160, q - bz0, x - bx0]]] = BARRIER
        # комната охотников — под землёй: её не видно и из неё не видно
        ry = bottom + 4
        v[ry - 1:ry + 4, cz - bz0 - 2:cz - bz0 + 3, cx - bx0 - 2:cx - bx0 + 3] = BRICK
        v[ry:ry + 3, cz - bz0 - 1:cz - bz0 + 2, cx - bx0 - 1:cx - bx0 + 2] = AIR
        v[ry + 3, cz - bz0, cx - bx0] = GLOW
        # точки прячущихся: вразброс, не ближе gap друг к другу
        pts, gap = [], h / 5
        for _ in range(20000):
            x, q = int(rnd.integers(ax - h + 4, ax + h - 3)), int(rnd.integers(az - h + 4, az + h - 3))
            if len(pts) >= 24 or any((x - p[0]) ** 2 + (q - p[2]) ** 2 < gap * gap for p in pts):
                continue
            y = stand(x, q)
            if y is not None and abs(y - cy) <= cfg.get("climb", 14):
                pts.append((x, y, q))
        d = os.path.join(out, f"world_map{wid - FIRST + 1}")
        os.makedirs(d, exist_ok=True)
        for f in glob.glob(os.path.join(d, "c.*.bin")):
            os.remove(f)
        n = 0
        for y in range(bottom >> 4, TOP >> 4):
            for q in range(0, bz1 - bz0, 16):
                for x in range(0, bx1 - bx0, 16):
                    c = v[y * 16:y * 16 + 16, q:q + 16, x:x + 16]
                    if c.any():
                        open(os.path.join(d, f"c.{bx0 + x >> 4}.{y}.{bz0 + q >> 4}.bin"), "wb").write(zlib.compress(c.astype("<u2").tobytes(), 6))
                        n += 1
        rooms[size] = {"world": wid, "center": [cx + 0.5, cy, cz + 0.5], "hunters_room": [cx + 0.5, ry, cz + 0.5], "spawns": [[p[0] + 0.5, p[1], p[2] + 0.5] for p in pts]}
        print(f"на {size}: мир {wid} ({os.path.basename(d)}), зона {2 * h}×{2 * h}, кубов {n}, точек {len(pts)}")
    json.dump({"id": cfg["id"], "name": cfg["name"], "on": True, "rooms": rooms}, open(os.path.join(out, cfg["id"] + ".json"), "w", encoding="utf8"), ensure_ascii=False, indent=1)


main()
