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
Лишнее не пишется: грань, целиком закрытая снаружи другими непрозрачными кубами модели (без поворотов), выбрасывается —
её всё равно не видно. Грани на краю клетки загрузчик отдаёт игре как «прячущиеся» за непрозрачным соседом.
"""
import base64
import io
import json
import math
import os
import struct
import zlib
from PIL import Image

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


def quads_layer(quads, texs):
    """'solid' | 'cutout' по тому, что грани модели берут на самом деле: прозрачный (alpha < 255) тексель под
    какой-либо гранью — 'cutout'. Пустое место текстуры, куда не смотрит ни одна грань, не в счёт.
    Тексель — под гранью, если его центр внутри UV-прямоугольника; у грани меньше текселя — тексель под её центром."""
    imgs = [Image.open(io.BytesIO(t)).convert("RGBA") for t in texs]
    for q in quads:
        img = imgs[min(q[0], len(imgs) - 1)]
        w, h = img.size
        a = img.getchannel("A").load()
        us, vs = [q[4 + k * 5] * w for k in range(4)], [q[5 + k * 5] * h for k in range(4)]
        x1, x2, y1, y2 = min(us), max(us), min(vs), max(vs)
        cells = [(x, y) for x in range(int(math.floor(x1)), int(math.ceil(x2))) for y in range(int(math.floor(y1)), int(math.ceil(y2)))
                 if x1 <= x + 0.5 <= x2 and y1 <= y + 0.5 <= y2]
        if not cells:
            cells = [(int((x1 + x2) / 2), int((y1 + y2) / 2))]
        if any(a[min(max(x, 0), w - 1), min(max(y, 0), h - 1)] < 255 for x, y in cells):
            return "cutout"
    return "solid"


def opaque_quad(q, imgs):
    """Грань берёт только непрозрачные тексели (как в quads_layer, но для одной грани)."""
    img = imgs[min(q[0], len(imgs) - 1)]
    w, h = img.size
    a = img.getchannel("A").load()
    us, vs = [q[4 + k * 5] * w for k in range(4)], [q[5 + k * 5] * h for k in range(4)]
    x1, x2, y1, y2 = min(us), max(us), min(vs), max(vs)
    cells = [(x, y) for x in range(int(math.floor(x1)), int(math.ceil(x2))) for y in range(int(math.floor(y1)), int(math.ceil(y2)))
             if x1 <= x + 0.5 <= x2 and y1 <= y + 0.5 <= y2]
    if not cells:
        cells = [(int((x1 + x2) / 2), int((y1 + y2) / 2))]
    return all(a[min(max(x, 0), w - 1), min(max(y, 0), h - 1)] == 255 for x, y in cells)


def hidden_quads(quads, texs, grid=4, dirs=96):
    """Номера граней, которых не видно ни откуда: из сетки grid×grid точек на грани (и 4 углов чуть внутрь)
    лучи по dirs направлениям полусферы перед ней — каждый упирается в другую грань модели. Загораживает только
    лицевая сторона непрозрачной грани (изнанку игра не рисует, сквозь неё видно). Загрузчик выбрасывает их
    только с -Dmc189.bb.hidden=1."""
    import numpy as np
    if not quads:
        return []
    imgs = [Image.open(io.BytesIO(t)).convert("RGBA") for t in texs]
    Q = np.array([[q[1 + k * 5:4 + k * 5] for k in range(4)] for q in quads], float)
    N = np.array([q[21:24] for q in quads], float)
    opq = np.array([opaque_quad(q, imgs) for q in quads])
    tris = np.concatenate([Q[:, [0, 1, 2]], Q[:, [0, 2, 3]]], 0)
    tn = np.concatenate([N, N], 0)
    owner = np.concatenate([np.arange(len(Q))] * 2)
    blocker = np.concatenate([opq, opq])
    v0, e1, e2 = tris[:, 0], tris[:, 1] - tris[:, 0], tris[:, 2] - tris[:, 0]
    i = np.arange(dirs) + 0.5  # полусфера z >= 0, точки Фибоначчи
    phi, th = np.arccos(1 - i / dirs), np.pi * (1 + 5 ** 0.5) * i
    H = np.stack([np.cos(th) * np.sin(phi), np.sin(th) * np.sin(phi), np.cos(phi)], 1)
    st = [((a + 0.5) / grid, (b + 0.5) / grid) for a in range(grid) for b in range(grid)]
    st += [(0.01, 0.01), (0.01, 0.99), (0.99, 0.01), (0.99, 0.99)]
    out = []
    for qi in range(len(Q)):
        nrm = N[qi] / np.linalg.norm(N[qi])
        a = np.cross(nrm, [1, 0, 0] if abs(nrm[0]) < 0.9 else [0, 1, 0])
        a /= np.linalg.norm(a)
        b = np.cross(nrm, a)
        D = H[:, 0:1] * a + H[:, 1:2] * b + H[:, 2:3] * nrm
        # точки на четырёхугольнике (билинейно по вершинам — грань может быть и не параллелограммом)
        P = np.array([Q[qi, 0] * (1 - s) * (1 - t) + Q[qi, 1] * s * (1 - t) + Q[qi, 2] * s * t + Q[qi, 3] * (1 - s) * t
                      for s, t in st]) + nrm * 1e-4
        O, R = np.repeat(P, len(D), 0), np.tile(D, (len(P), 1))
        mask = (owner != qi) & blocker
        if not mask.any():
            continue
        pv = np.cross(R[:, None, :], e2[None, mask])
        det = np.einsum('ij,rij->ri', e1[mask], pv)
        ok = np.abs(det) > 1e-12
        inv = 1 / np.where(ok, det, 1.0)
        tv = O[:, None, :] - v0[None, mask]
        u = np.einsum('rij,rij->ri', tv, pv) * inv
        qv = np.cross(tv, e1[None, mask])
        v = np.einsum('rj,rij->ri', R, qv) * inv
        t = np.einsum('ij,rij->ri', e2[mask], qv) * inv
        front = (R @ tn[mask].T) < 0
        hit = ok & (u >= -1e-6) & (v >= -1e-6) & (u + v <= 1 + 1e-6) & (t > 1e-5) & front
        if hit.any(1).all():
            out.append(qi)
    return out


AXES = {"west": (0, -1), "east": (0, 1), "down": (1, -1), "up": (1, 1), "north": (2, -1), "south": (2, 1)}


def opaque_uv(img, face, tw, th):
    """Область UV грани на текстуре без прозрачных пикселей."""
    if img is None:
        return False
    u1, v1, u2, v2 = face["uv"]
    sx, sy = img.size[0] / tw, img.size[1] / th
    x1, x2 = sorted((u1 * sx, u2 * sx))
    y1, y2 = sorted((v1 * sy, v2 * sy))
    x1, y1 = int(math.floor(x1)), int(math.floor(y1))
    x2, y2 = max(x1 + 1, int(math.ceil(x2))), max(y1 + 1, int(math.ceil(y2)))
    crop = img.crop((x1, y1, min(x2, img.size[0]), min(y2, img.size[1])))
    lo, _ = crop.getchannel("A").getextrema()
    return lo == 255


def covered(rect, rects):
    """Прямоугольник (a1, b1, a2, b2) целиком покрыт объединением rects (точно, сжатием координат)."""
    a1, b1, a2, b2 = rect
    rs = [(max(a1, r[0]), max(b1, r[1]), min(a2, r[2]), min(b2, r[3])) for r in rects]
    rs = [r for r in rs if r[2] > r[0] + 1e-9 and r[3] > r[1] + 1e-9]
    if not rs:
        return False
    xs = sorted({a1, a2, *[r[0] for r in rs], *[r[2] for r in rs]})
    ys = sorted({b1, b2, *[r[1] for r in rs], *[r[3] for r in rs]})
    for i in range(len(xs) - 1):
        cx = (xs[i] + xs[i + 1]) / 2
        if xs[i + 1] - xs[i] < 1e-9:
            continue
        for j in range(len(ys) - 1):
            if ys[j + 1] - ys[j] < 1e-9:
                continue
            cy = (ys[j] + ys[j + 1]) / 2
            if not any(r[0] <= cx <= r[2] and r[1] <= cy <= r[3] for r in rs):
                return False
    return True


def hidden_faces(m, chain, groups, images, tw, th, only=None):
    """(индекс элемента, грань) — грани, закрытые снаружи другими непрозрачными кубами без поворотов
    (only — множество элементов, которые могут закрывать; None — все)."""
    boxes = []
    for e in m["elements"]:
        if e.get("type", "cube") != "cube":
            boxes.append(None)
            continue
        g = chain.get(e["uuid"], [])
        if any(e.get("rotation", [0, 0, 0])) or any(any(groups.get(u, {}).get("rotation", [0, 0, 0])) for u in g):
            boxes.append(None)
            continue
        inf = e.get("inflate", 0)
        boxes.append(([e["from"][i] - inf for i in range(3)], [e["to"][i] + inf for i in range(3)]))
    occ = []
    for idx, e in enumerate(m["elements"]):
        b = boxes[idx]
        if b is None or e.get("export") is False or e.get("visibility") is False or (only is not None and idx not in only):
            continue
        if any(groups.get(u, {}).get("visibility") is False or groups.get(u, {}).get("export") is False for u in chain.get(e["uuid"], [])):
            continue
        faces = e.get("faces", {})
        if any(b[1][i] - b[0][i] < 1e-6 for i in range(3)):
            continue  # плоскость — не тело
        ok = all(fn in faces and faces[fn].get("texture") is not None and "uv" in faces[fn]
                 and opaque_uv(images.get(int(faces[fn]["texture"])), faces[fn], tw, th) for fn in AXES)
        if ok:
            occ.append((idx, b))
    out = set()
    for idx, e in enumerate(m["elements"]):
        b = boxes[idx]
        if b is None:
            continue
        f0, t0 = b
        for fn, face in e.get("faces", {}).items():
            if fn not in AXES:
                continue
            ax, sg = AXES[fn]
            plane = t0[ax] if sg > 0 else f0[ax]
            o0, o1 = [i for i in range(3) if i != ax]
            rects = []
            for j, (lo, hi) in occ:
                # закрывает: тело соседа есть сразу снаружи грани
                if j != idx and lo[ax] - 1e-6 <= plane and plane <= hi[ax] + 1e-6 and (
                        (sg > 0 and hi[ax] > plane + 1e-6) or (sg < 0 and lo[ax] < plane - 1e-6)):
                    rects.append((lo[o0], lo[o1], hi[o0], hi[o1]))
            if covered((f0[o0], f0[o1], t0[o0], t0[o1]), rects):
                out.add((idx, fn))
    return out


def convert(path):
    m = json.load(open(path, encoding="utf-8"))
    free = m.get("meta", {}).get("model_format") != "java_block"
    shift = 8 if free else 0
    groups = {g["uuid"]: g for g in m.get("groups", [])}
    chain = parents(m.get("outliner", []))
    tw, th = m["resolution"]["width"], m["resolution"]["height"]
    images = {}
    for i, t in enumerate(m.get("textures", [])):
        src = t.get("source", "")
        if src.startswith("data:image/png;base64,"):
            images[i] = Image.open(io.BytesIO(base64.b64decode(src.split(",", 1)[1]))).convert("RGBA")
    hidden = hidden_faces(m, chain, groups, images, tw, th)
    keep = lod_keep(m, chain, groups)
    hidden_keep = hidden_faces(m, chain, groups, images, tw, th, keep)
    quads, lo, hi = [], [1e9] * 3, [-1e9] * 3
    detail, far = [], []
    for idx, e in enumerate(m["elements"]):
        if not exported(e, chain, groups):
            continue
        g = chain.get(e["uuid"], [])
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
            if (idx, fname) in hidden:
                # дальняя сетка: грань главного куба была закрыта только мелочью, которой вдали нет — там она нужна
                if idx in keep and (idx, fname) not in hidden_keep:
                    q = face_quad(face, fname, f0, t0, steps, shift, tw, th, None, None)
                    if q:
                        far.append(q)
                continue
            q = face_quad(face, fname, f0, t0, steps, shift, tw, th, lo, hi)
            if q:
                if idx not in keep:
                    detail.append(len(quads))
                quads.append(q)
    texs = []
    for t in m.get("textures", []):
        src = t.get("source", "")
        if not src.startswith("data:image/png;base64,"):
            raise SystemExit("%s: текстура не встроена в .bbmodel" % path)
        texs.append(base64.b64decode(src.split(",", 1)[1]))
    return quads, texs, [v / 16 for v in lo], [v / 16 for v in hi], (detail, far)


def face_quad(face, fname, f0, t0, steps, shift, tw, th, lo, hi):
    """Грань элемента → [текстура, (x y z u v)×4, nx ny nz] (None — нулевая площадь); lo/hi — расширить рамку."""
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
        return None
    n = [v / ln for v in n]
    u1, v1, u2, v2 = face["uv"]
    uvc = [(u1, v1), (u1, v2), (u2, v2), (u2, v1)]
    r = (int(face.get("rotation", 0)) // 90) % 4
    q = [int(face["texture"])]
    for k, p in enumerate(pts):
        u, v = uvc[(k + r) % 4]
        q += [round(p[0] / 16, 5), round(p[1] / 16, 5), round(p[2] / 16, 5), round(u / tw, 5), round(v / th, 5)]
        if lo is not None:
            for i in range(3):
                lo[i] = min(lo[i], p[i])
                hi[i] = max(hi[i], p[i])
    q += [round(v, 4) for v in n]
    return q


def exported(e, chain, groups):
    if e.get("type", "cube") != "cube" or e.get("export") is False or e.get("visibility") is False:
        return False
    return not any(groups.get(u, {}).get("visibility") is False or groups.get(u, {}).get("export") is False
                   for u in chain.get(e["uuid"], []))


# дальняя сетка (-Dmc189.bb.lod=1): главные кубы по площади (xy+yz+zx) — пока не наберётся LOD_SHARE всей площади,
# но не больше LOD_MAX кубов (≤ 6·LOD_MAX граней); остальные кубы — «мелочь», вдали не рисуется
LOD_SHARE, LOD_MAX = 0.8, 4


def lod_keep(m, chain, groups):
    """Номера элементов дальней сетки."""
    area = []
    for idx, e in enumerate(m["elements"]):
        if not exported(e, chain, groups):
            continue
        inf = e.get("inflate", 0)
        s = [abs(e["to"][i] - e["from"][i]) + 2 * inf for i in range(3)]
        area.append((-(s[0] * s[1] + s[1] * s[2] + s[0] * s[2]), idx))
    area.sort()
    total = -sum(a for a, _ in area)
    keep, got = set(), 0.0
    for a, idx in area:
        if len(keep) >= LOD_MAX or (total > 0 and got >= LOD_SHARE * total):
            break
        keep.add(idx)
        got -= a
    return keep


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
        quads, texs, lo, hi, (detail, far) = convert(os.path.join(SRC, rel))
        tex_names = []
        kinds = set()
        for n, png in enumerate(texs):
            tn = "blocks/bb/%s_%d" % (bid, n)
            open(os.path.join(RES, "assets/minecraft/textures", tn + ".png"), "wb").write(png)
            tex_names.append(tn)
            kinds.add(png_alpha_kind(png))
        # рамка для столкновений — в пределах своей клетки (модель может свисать дальше)
        box = [max(0.0, min(1.0, v)) for v in lo] + [max(0.0, min(1.0, v)) for v in hi]
        # слой по тексёлям под гранями (у png_alpha_kind — по всей текстуре, а она почти всегда с пустыми местами);
        # загрузчик берёт его только с -Dmc189.bb.solid=1, иначе модели всегда CUTOUT_MIPPED. В mc189_blocks.txt
        # столбец 6 остаётся «cutout»: по нему сервер считает блок непрозрачным для света (server/src/blocks.rs)
        mesh_layer = quads_layer(quads, texs)
        # грани, закрытые со всех сторон самой моделью (луч-тест) — загрузчик выбрасывает их с -Dmc189.bb.hidden=1
        hid = hidden_quads(quads, texs)
        json.dump({"tex": tex_names, "quads": quads, "bounds": [lo, hi], "box": box, "layer": mesh_layer, "hidden": hid,
                   "lod_detail": detail, "lod_far": far},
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
        print("%-18s %4d четырёхугольников (скрытых %d, вдали %d), текстур %d (%s, под гранями %s), размер %.2f×%.2f×%.2f блока" % (
            bid, len(quads), len(hid), len(quads) - len(detail) + len(far), len(texs), layer, mesh_layer, hi[0] - lo[0], hi[1] - lo[1], hi[2] - lo[2]))
    open(bl_path, "w", encoding="utf-8", newline="\n").write("\n".join(blocks) + "\n")
    print("всего моделей %d, четырёхугольников %d" % (len(lines), total))


if __name__ == "__main__":
    main()
