"""
Модели кораблей Blockbench (.bbmodel, элементы-«mesh») → сетка корабля MC189. Список видов — SHIPS ниже.

  python tools/bbmodel_to_ship.py

Пишет:
  loader/res/mc189_ships/<kind>.json — {"tris": [[x,y,z,u,v ×3, nx,ny,nz], ...], "hull": [[x,y,z], ...], "half": [hx,hy,hz]}
    треугольники в СИСТЕМЕ КОРАБЛЯ, в блоках: начало — центр габаритного ящика модели, нос +Z, верх +Y, левый борт +X;
    u,v — доли текстуры 0..1 (v вниз, как в Minecraft); hull — клетки 1×1×1 (целые смещения центров клеток), которых касаются треугольники;
  loader/res/assets/minecraft/textures/ships/<kind>.png — текстура из .bbmodel;
  строка вида в loader/res/mc189_ships.txt:
    kind;scale;seat_x,seat_y,seat_z;half_x,half_y,half_z;speed;boost;title
Поворот — как в Blockbench (Эйлер ZYX, элемент вокруг своей точки, затем группы наружу), как в tools/bbmodel_to_blocks.py.
UV вершин граней mesh — в пикселях «разрешения» модели (resolution 16×16), а не текстуры 512×512: u/resolution.
"""
import base64
import json
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from bbmodel_to_blocks import rot_matrix, apply, parents  # noqa: E402

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
RES = os.path.join(ROOT, "loader", "res")
SRC = os.path.join(ROOT, "models", "ships")

# файл; вид; масштаб (блоков на 16 px); разворот вокруг Y (°); место пилота (система корабля, блоки); ход; форсаж; название
SHIPS = [
    ("corabll.bbmodel", "corabll", 1.0, 180, (0.0, 1.04, -0.18), 30, 50, "Corabll"),
]


def build(fname, kind, scale, turn, seat, speed, boost, title):
    m = json.load(open(os.path.join(SRC, fname), encoding="utf-8"))
    groups = {g["uuid"]: g for g in m.get("groups", [])}
    chain = parents(m.get("outliner", []))
    rw, rh = m["resolution"]["width"], m["resolution"]["height"]
    tris = []
    for e in m["elements"]:
        if e.get("type") != "mesh" or e.get("export") is False or e.get("visibility") is False:
            continue
        g = chain.get(e["uuid"], [])
        if any(groups.get(u, {}).get("visibility") is False for u in g):
            continue
        steps = [(rot_matrix(e.get("rotation", [0, 0, 0])), e.get("origin", [0, 0, 0]))]
        for u in g:
            gr = groups.get(u)
            if gr and any(gr.get("rotation", [0, 0, 0])):
                steps.append((rot_matrix(gr["rotation"]), gr.get("origin", [0, 0, 0])))
        pos = {}
        for vid, p in e["vertices"].items():
            p = list(p)
            for mtx, o in steps:
                p = apply(mtx, o, p)
            pos[vid] = p
        for face in e["faces"].values():
            ids = face["vertices"]
            if len(ids) != 3:
                continue  # только треугольники (в corabll других нет)
            uv = face["uv"]
            tris.append([(pos[i], (uv[i][0] / rw, uv[i][1] / rh)) for i in ids])
    # габаритный ящик в осях модели → центр; затем разворот turn вокруг Y и масштаб
    allp = [p for t in tris for p, _ in t]
    lo = [min(p[i] for p in allp) for i in range(3)]
    hi = [max(p[i] for p in allp) for i in range(3)]
    c = [(lo[i] + hi[i]) / 2 for i in range(3)]
    ct, st = math.cos(math.radians(turn)), math.sin(math.radians(turn))

    def tf(p):
        x, y, z = p[0] - c[0], p[1] - c[1], p[2] - c[2]
        return [(x * ct + z * st) * scale / 16, y * scale / 16, (-x * st + z * ct) * scale / 16]

    out, hull, half = [], set(), [0, 0, 0]
    for t in tris:
        ps = [tf(p) for p, _ in t]
        a = [ps[1][i] - ps[0][i] for i in range(3)]
        b = [ps[2][i] - ps[0][i] for i in range(3)]
        n = [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]]
        ln = math.sqrt(sum(v * v for v in n))
        n = [v / ln for v in n] if ln > 1e-12 else [0, 1, 0]
        row = []
        for p, (u, v) in zip(ps, [uv for _, uv in t]):
            row += [round(p[0], 4), round(p[1], 4), round(p[2], 4), round(u, 5), round(v, 5)]
            for i in range(3):
                half[i] = max(half[i], abs(p[i]))
        out.append(row + [round(v, 4) for v in n])
        # клетки, которых касается треугольник: точки сетки барицентрических координат с шагом ~1/3 блока
        edge = max(math.dist(ps[0], ps[1]), math.dist(ps[1], ps[2]), math.dist(ps[0], ps[2]))
        k = max(1, int(math.ceil(edge * 3)))
        for i in range(k + 1):
            for j in range(k + 1 - i):
                w1, w2 = i / k, j / k
                w0 = 1 - w1 - w2
                q = [w0 * ps[0][d] + w1 * ps[1][d] + w2 * ps[2][d] for d in range(3)]
                hull.add(tuple(int(math.floor(v + 0.5)) for v in q))
    hull = sorted(hull)
    half = [round(h, 3) for h in half]
    json.dump({"tris": out, "hull": [list(h) for h in hull], "half": half},
              open(os.path.join(RES, "mc189_ships", kind + ".json"), "w"), separators=(",", ":"))
    # текстура
    src = m["textures"][0]["source"]
    png = base64.b64decode(src.split(",", 1)[1])
    tdir = os.path.join(RES, "assets", "minecraft", "textures", "ships")
    os.makedirs(tdir, exist_ok=True)
    open(os.path.join(tdir, kind + ".png"), "wb").write(png)
    line = "%s;%g;%g,%g,%g;%g,%g,%g;%g;%g;%s" % (kind, scale, *seat, *half, speed, boost, title)
    print(kind, "треугольников", len(out), "клеток корпуса", len(hull), "half", half, "bbox", [round(h - l, 2) for l, h in zip(lo, hi)])
    return line


def main():
    os.makedirs(os.path.join(RES, "mc189_ships"), exist_ok=True)
    lines = ["# kind;scale;seat_x,seat_y,seat_z;half_x,half_y,half_z;speed;boost;title  (генерирует tools/bbmodel_to_ship.py)"]
    for s in SHIPS:
        lines.append(build(*s))
    open(os.path.join(RES, "mc189_ships.txt"), "w", encoding="utf-8", newline="\n").write("\n".join(lines) + "\n")


if __name__ == "__main__":
    main()
