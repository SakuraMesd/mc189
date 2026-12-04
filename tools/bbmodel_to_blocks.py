"""
Модели Blockbench (.bbmodel) → блоки MC189. Список — models/bbmodel/blocks.txt (файл;id;название).

  python tools/bbmodel_to_blocks.py

Модель не грузит игру: вся геометрия (с поворотами элементов и групп любых углов) запекается здесь в готовые
четырёхугольники, загрузчик кладёт их в BakedQuad, и игра рисует их в сетке чанка, как обычные блоки —
ни сущностей, ни отрисовки каждый кадр. Что пишется:
  loader/res/mc189_bb/<id>.json — четырёхугольники: [текстура, (x y z u v)×4, nx ny nz] в долях блока, рамка;
  loader/res/assets/minecraft/textures/blocks/bb/<id>_<n>.png — текстуры из .bbmodel;
  blockstates/mc189_<id>.json, models/block/bb/<id>.json (заглушка: только чтобы игра сшила текстуры в атлас),
  models/item/mc189_<id>.json; строки в loader/res/mc189_blocks.txt (вид model).
Координаты: формат free — начало в центре низа блока; java_block — в углу блока (0..16).
Поворот: как в Blockbench (Эйлер ZYX, сначала X, потом Y, потом Z), элемент вокруг своей точки, затем группы наружу.
"""
import base64
import json
import math
import os
import struct
import zlib

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
SRC = os.path.join(ROOT, "models", "bbmodel")
RES = os.path.join(ROOT, "loader", "res")

# вершины граней в порядке игры (EnumFaceDirection 1.8) и номер угла UV для каждой
FACES = {
    "down": ([(0, 0, 1), (0, 0, 0), (1, 0, 0), (1, 0, 1)], (0, -1, 0)),
    "up": ([(0, 1, 0), (0, 1, 1), (1, 1, 1), (1, 1, 0)], (0, 1, 0)),
    "north": ([(1, 1, 0), (1, 0, 0), (0, 0, 0), (0, 1, 0)], (0, 0, -1)),
    "south": ([(0, 1, 1), (0, 0, 1), (1, 0, 1), (1, 1, 1)], (0, 0, 1)),
    "west": ([(0, 1, 0), (0, 0, 0), (0, 0, 1), (0, 1, 1)], (-1, 0, 0)),
    "east": ([(1, 1, 1), (1, 0, 1), (1, 0, 0), (1, 1, 0)], (1, 0, 0)),
}


def rot_matrix(r):
    """Эйлер ZYX как в three.js/Blockbench: M = Rz·Ry·Rx."""
    x, y, z = (math.radians(a) for a in r)
    cx, sx, cy, sy, cz, sz = math.cos(x), math.sin(x), math.cos(y), math.sin(y), math.cos(z), math.sin(z)
    rx = [[1, 0, 0], [0, cx, -sx], [0, sx, cx]]
    ry = [[cy, 0, sy], [0, 1, 0], [-sy, 0, cy]]
    rz = [[cz, -sz, 0], [sz, cz, 0], [0, 0, 1]]
    mul = lambda a, b: [[sum(a[i][k] * b[k][j] for k in range(3)) for j in range(3)] for i in range(3)]
    return mul(mul(rz, ry), rx)


def apply(m, o, p):
    d = [p[i] - o[i] for i in range(3)]
    return [sum(m[i][k] * d[k] for k in range(3)) + o[i] for i in range(3)]


def parents(outliner):
    """uuid элемента → список групп от внутренней к внешней."""
    out = {}

    def walk(nodes, chain):
        for n in nodes:
            if isinstance(n, str):
                out[n] = list(chain)
            else:
                walk(n.get("children", []), [n["uuid"]] + chain)

    walk(outliner, [])
    return out


def png_alpha_kind(png):
    """'solid' | 'cutout' — есть ли прозрачные пиксели (мини-декодер RGBA PNG)."""
    pos, idat, ihdr = 8, b"", None
    while pos < len(png):
        n, t = struct.unpack(">I4s", png[pos:pos + 8])
        if t == b"IHDR":
            ihdr = png[pos + 8:pos + 8 + n]
        elif t == b"IDAT":
            idat += png[pos + 8:pos + 8 + n]
        pos += 12 + n
    w, h, depth, ctype = struct.unpack(">IIBB", ihdr[:10])
    if ctype != 6 or depth != 8:
        return "solid"
    raw, stride, prev, i, alpha = zlib.decompress(idat), w * 4, bytearray(w * 4), 0, set()
    for _ in range(h):
        f, line = raw[i], bytearray(raw[i + 1:i + 1 + stride])
        i += 1 + stride
        for x in range(stride):
            a = line[x - 4] if x >= 4 else 0
            b, c = prev[x], prev[x - 4] if x >= 4 else 0
            if f == 1: line[x] = (line[x] + a) & 255
            elif f == 2: line[x] = (line[x] + b) & 255
            elif f == 3: line[x] = (line[x] + (a + b) // 2) & 255
            elif f == 4:
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                line[x] = (line[x] + (a if pa <= pb and pa <= pc else b if pb <= pc else c)) & 255
        alpha.update(line[3::4])
        prev = line
    return "cutout" if min(alpha) < 255 else "solid"


def convert(path):
    m = json.load(open(path, encoding="utf-8"))
    free = m.get("meta", {}).get("model_format") != "java_block"
    shift = 8 if free else 0
    groups = {g["uuid"]: g for g in m.get("groups", [])}
    chain = parents(m.get("outliner", []))
    tw, th = m["resolution"]["width"], m["resolution"]["height"]
    quads, lo, hi = [], [1e9] * 3, [-1e9] * 3
    for e in m["elements"]:
        if e.get("type", "cube") != "cube" or e.get("export") is False or e.get("visibility") is False:
            continue
        g = chain.get(e["uuid"], [])
        if any(groups.get(u, {}).get("visibility") is False or groups.get(u, {}).get("export") is False for u in g):
            continue
        inf = e.get("inflate", 0)
        f0 = [e["from"][i] - inf for i in range(3)]
        t0 = [e["to"][i] + inf for i in range(3)]
        steps = [(rot_matrix(e.get("rotation", [0, 0, 0])), e.get("origin", [0, 0, 0]))]
        for u in g:
            gr = groups.get(u)
            if gr and any(gr.get("rotation", [0, 0, 0])):
                steps.append((rot_matrix(gr["rotation"]), gr.get("origin", [0, 0, 0])))
        for fname, face in e.get("faces", {}).items():
            if face.get("texture") is None or fname not in FACES or "uv" not in face:
                continue
            corners, _ = FACES[fname]
            pts = []
            for c in corners:
                p = [f0[i] if c[i] == 0 else t0[i] for i in range(3)]
                for mtx, o in steps:
                    p = apply(mtx, o, p)
                pts.append([p[0] + shift, p[1], p[2] + shift])
            # пустая грань (толщина 0 по своей оси сама по себе нормальна, а вот нулевая площадь — нет)
            a = [pts[1][i] - pts[0][i] for i in range(3)]
            b = [pts[3][i] - pts[0][i] for i in range(3)]
            n = [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]]
            ln = math.sqrt(sum(v * v for v in n))
            if ln < 1e-9:
                continue
            n = [v / ln for v in n]
            u1, v1, u2, v2 = face["uv"]
            uvc = [(u1, v1), (u1, v2), (u2, v2), (u2, v1)]
            r = (int(face.get("rotation", 0)) // 90) % 4
            q = [int(face["texture"])]
            for k, p in enumerate(pts):
                u, v = uvc[(k + r) % 4]
                q += [round(p[0] / 16, 5), round(p[1] / 16, 5), round(p[2] / 16, 5), round(u / tw, 5), round(v / th, 5)]
                for i in range(3):
                    lo[i] = min(lo[i], p[i])
                    hi[i] = max(hi[i], p[i])
            q += [round(v, 4) for v in n]
            quads.append(q)
    texs = []
    for t in m.get("textures", []):
        src = t.get("source", "")
        if not src.startswith("data:image/png;base64,"):
            raise SystemExit("%s: текстура не встроена в .bbmodel" % path)
        texs.append(base64.b64decode(src.split(",", 1)[1]))
    return quads, texs, [v / 16 for v in lo], [v / 16 for v in hi]


def main():
    lines = [l.strip() for l in open(os.path.join(SRC, "blocks.txt"), encoding="utf-8") if l.strip() and not l.startswith("#")]
    bl_path = os.path.join(RES, "mc189_blocks.txt")
    blocks = open(bl_path, encoding="utf-8").read().splitlines()
    have = {b.split(";")[1]: b for b in blocks if b.strip()}
    used = {int(b.split(";")[0]) for b in blocks if b.strip()}

    def next_id():
        i = 217
        while i in used or 256 <= i <= 431 or 2256 <= i <= 2267:
            i += 1
        used.add(i)
        return i

    for d in ("mc189_bb", "assets/minecraft/textures/blocks/bb", "assets/minecraft/models/block/bb"):
        os.makedirs(os.path.join(RES, d), exist_ok=True)
    total = 0
    for line in lines:
        rel, bid, title = line.split(";")
        name = "mc189_" + bid
        quads, texs, lo, hi = convert(os.path.join(SRC, rel))
        tex_names = []
        kinds = set()
        for n, png in enumerate(texs):
            tn = "blocks/bb/%s_%d" % (bid, n)
            open(os.path.join(RES, "assets/minecraft/textures", tn + ".png"), "wb").write(png)
            tex_names.append(tn)
            kinds.add(png_alpha_kind(png))
        # рамка для столкновений — в пределах своей клетки (модель может свисать дальше)
        box = [max(0.0, min(1.0, v)) for v in lo] + [max(0.0, min(1.0, v)) for v in hi]
        json.dump({"tex": tex_names, "quads": quads, "bounds": [lo, hi], "box": box},
                  open(os.path.join(RES, "mc189_bb", bid + ".json"), "w"), separators=(",", ":"))
        # заглушка: текстуры должны попасть в атлас блоков — поэтому крошечный элемент на каждую
        stub = {"textures": {"particle": tex_names[0], **{"t%d" % i: t for i, t in enumerate(tex_names)}},
                "elements": [{"from": [0, 0, 0], "to": [1, 1, 1], "faces": {"up": {"texture": "#t%d" % i}}} for i in range(len(tex_names))]}
        json.dump(stub, open(os.path.join(RES, "assets/minecraft/models/block/bb", bid + ".json"), "w"), indent=1)
        json.dump({"variants": {"facing=%s" % f: {"model": "bb/" + bid} for f in ("north", "south", "east", "west")}},
                  open(os.path.join(RES, "assets/minecraft/blockstates", name + ".json"), "w"), indent=1)
        json.dump({"parent": "block/bb/" + bid}, open(os.path.join(RES, "assets/minecraft/models/item", name + ".json"), "w"), indent=1)
        layer = "cutout" if "cutout" in kinds else "solid"
        entry = ";".join([name, title, "0", "0", "model", "cutout", "", "metal"])
        if name in have:
            blocks = [have[name].split(";")[0] + ";" + entry if b.split(";")[1:2] == [name] else b for b in blocks]
        else:
            blocks.append("%d;%s" % (next_id(), entry))
        total += len(quads)
        print("%-18s %4d четырёхугольников, текстур %d (%s), размер %.2f×%.2f×%.2f блока" % (
            bid, len(quads), len(texs), layer, hi[0] - lo[0], hi[1] - lo[1], hi[2] - lo[2]))
    open(bl_path, "w", encoding="utf-8", newline="\n").write("\n".join(blocks) + "\n")
    print("всего моделей %d, четырёхугольников %d" % (len(lines), total))


if __name__ == "__main__":
    main()
