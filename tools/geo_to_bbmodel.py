"""Bedrock geo.json (формат 1.12, UV по граням) + PNG -> .bbmodel (java_block), который читает server/src/bbmesh.rs.

  python -I tools/geo_to_bbmodel.py <geo.json> <текстура.png> <выход.bbmodel> [--name имя] [--size 16]
         [--yaw -90] [--exclude кость,кость,...] [--display gun|item]

Только перевод формата, содержимое (кубы, UV, текстура) не меняется: кубы, кости с поворотами и точками вращения
переносятся как при импорте в Blockbench (ось X отражается: from.x = -(origin.x + size.x), поворот [-x, -y, z],
точка вращения [-x, y, z]; у граней up/down UV разворачивается), текстура кладётся внутрь base64 как есть.
Чтобы модель уместилась в предмет, все координаты умножаются на один множитель (самая длинная сторона = --size
точек) и сдвигаются в центр блока (8, 8, 8); --yaw поворачивает всю модель вокруг вертикали (корневая группа).
--exclude — кости (вместе с вложенными), которых нет в обычном виде предмета (варианты магазинов, руки и т.п.).
Зависимости: stdlib + PIL (PIL — только чтобы прочитать размер текстуры)."""
import argparse, base64, json, math, re, uuid, hashlib

from PIL import Image


def load_json(path):
    with open(path, encoding="utf-8") as f:
        text = f.read()
    try:
        return json.loads(text)
    except ValueError:  # на всякий случай: комментарии // в начале строки
        return json.loads(re.sub(r"(?m)^\s*//.*$", "", text))


def uid(*parts):
    return str(uuid.UUID(hashlib.md5("|".join(map(str, parts)).encode()).hexdigest()))


def rot_matrix(r):
    """Эйлер ZYX как в Blockbench/bbmesh.rs: M = Rz*Ry*Rx (градусы)."""
    x, y, z = (math.radians(v) for v in r)
    cx, sx, cy, sy, cz, sz = math.cos(x), math.sin(x), math.cos(y), math.sin(y), math.cos(z), math.sin(z)
    rx = [[1, 0, 0], [0, cx, -sx], [0, sx, cx]]
    ry = [[cy, 0, sy], [0, 1, 0], [-sy, 0, cy]]
    rz = [[cz, -sz, 0], [sz, cz, 0], [0, 0, 1]]
    return mul(mul(rz, ry), rx)


def mul(a, b):
    return [[sum(a[i][k] * b[k][j] for k in range(3)) for j in range(3)] for i in range(3)]


def apply(m, o, p):
    d = [p[i] - o[i] for i in range(3)]
    return [sum(m[i][k] * d[k] for k in range(3)) + o[i] for i in range(3)]


def nonzero(v):
    return any(abs(x) > 0 for x in v)


DISPLAY = {
    # оружие: модель лежит вдоль X (ствол в +X), боком к югу; повороты — правила 1.9+ (как пишет Blockbench)
    "gun": {
        "thirdperson_righthand": {"rotation": [0, -90, 0], "translation": [0, 2.5, 1.5], "scale": [0.85, 0.85, 0.85]},
        "thirdperson_lefthand": {"rotation": [0, 90, 0], "translation": [0, 2.5, 1.5], "scale": [0.85, 0.85, 0.85]},
        "firstperson_righthand": {"rotation": [0, -90, 5], "translation": [1.13, 3.2, 1.13], "scale": [0.68, 0.68, 0.68]},
        "firstperson_lefthand": {"rotation": [0, 90, -5], "translation": [1.13, 3.2, 1.13], "scale": [0.68, 0.68, 0.68]},
        "gui": {"rotation": [0, 180, 0], "translation": [0, 0, 0], "scale": [1, 1, 1]},
        "ground": {"rotation": [0, 0, 0], "translation": [0, 2, 0], "scale": [0.5, 0.5, 0.5]},
        "fixed": {"rotation": [0, 180, 0], "translation": [0, 0, 0], "scale": [1, 1, 1]},
    },
    # мелкий объёмный предмет (как у заглушек make_item_models.py)
    "item": {
        "thirdperson_righthand": {"rotation": [0, 0, 0], "translation": [0, 3, 1], "scale": [0.55, 0.55, 0.55]},
        "firstperson_righthand": {"rotation": [0, -90, 25], "translation": [1.13, 3.2, 1.13], "scale": [0.68, 0.68, 0.68]},
        "gui": {"rotation": [30, 225, 0], "translation": [0, 0, 0], "scale": [1, 1, 1]},
        "ground": {"rotation": [0, 0, 0], "translation": [0, 3, 0], "scale": [0.5, 0.5, 0.5]},
        "fixed": {"rotation": [0, 90, 0], "translation": [0, 0, 0], "scale": [1, 1, 1]},
    },
}


def convert(geo, png_bytes, name, size, yaw, exclude, display):
    g = geo["minecraft:geometry"][0]
    tw, th = g["description"]["texture_width"], g["description"]["texture_height"]
    bones = g["bones"]
    by_name = {b["name"]: b for b in bones}
    children = {}
    for b in bones:
        children.setdefault(b.get("parent"), []).append(b["name"])

    def excluded(n):
        while n is not None:
            if n in exclude:
                return True
            n = by_name[n].get("parent") if n in by_name else None
        return False

    def chain(n):  # кости от внутренней к внешней
        out = []
        while n is not None:
            out.append(by_name[n])
            n = by_name[n].get("parent")
        return out

    # 1) кубы в координатах Blockbench (до масштаба)
    cubes = []
    for b in bones:
        if excluded(b["name"]):
            continue
        for i, c in enumerate(b.get("cubes", [])):
            o, s = c["origin"], c["size"]
            frm = [-(o[0] + s[0]), o[1], o[2]]
            to = [frm[0] + s[0], o[1] + s[1], o[2] + s[2]]
            piv = c.get("pivot", [0, 0, 0])
            r = c.get("rotation", [0, 0, 0])
            faces = {}
            for fname in ("north", "east", "south", "west", "up", "down"):
                f = c["uv"].get(fname) if isinstance(c["uv"], dict) else None
                if not f:
                    continue
                u, v = f["uv"]
                w, h = f.get("uv_size", [0, 0])
                uv = [u, v, u + w, v + h]
                if fname in ("up", "down"):
                    uv = [uv[2], uv[3], uv[0], uv[1]]
                faces[fname] = {"uv": uv, "texture": 0}
            if not isinstance(c["uv"], dict):
                raise SystemExit("box UV (uv: [u, v]) не поддержан — в этой модели UV по граням ожидались")
            cubes.append({"bone": b["name"], "i": i, "from": frm, "to": to, "origin": [-piv[0], piv[1], piv[2]],
                          "rotation": [-r[0], -r[1], r[2]], "inflate": c.get("inflate", 0), "faces": faces})

    def gr(b):
        p, r = b.get("pivot", [0, 0, 0]), b.get("rotation", [0, 0, 0])
        return [-p[0], p[1], p[2]], [-r[0], -r[1], r[2]]

    # 2) рамка всех вершин (повороты куба, затем кости наружу) — чтобы подобрать масштаб и центр
    lo, hi = [1e9] * 3, [-1e9] * 3
    for c in cubes:
        f0 = [c["from"][k] - c["inflate"] for k in range(3)]
        t0 = [c["to"][k] + c["inflate"] for k in range(3)]
        steps = [(rot_matrix(c["rotation"]), c["origin"])]
        for b in chain(c["bone"]):
            o, r = gr(b)
            if nonzero(r):
                steps.append((rot_matrix(r), o))
        for k in range(8):
            p = [t0[a] if k >> a & 1 else f0[a] for a in range(3)]
            for m, o in steps:
                p = apply(m, o, p)
            for a in range(3):
                lo[a], hi[a] = min(lo[a], p[a]), max(hi[a], p[a])
    ext = [hi[a] - lo[a] for a in range(3)]
    k = size / max(ext)
    center = [(lo[a] + hi[a]) / 2 for a in range(3)]
    C = [8.0, 8.0, 8.0]

    def tp(p):  # масштаб и сдвиг центра рамки в C
        return [round((p[a] - center[a]) * k + C[a], 6) for a in range(3)]

    # 3) группы (кости) и элементы
    groups, elements = [], []
    gnode = {}
    for b in bones:
        if excluded(b["name"]):
            continue
        o, r = gr(b)
        gu = uid(name, "bone", b["name"])
        groups.append({"name": b["name"], "origin": tp(o), "color": 0, "uuid": gu, "export": True,
                       "mirror_uv": False, "isOpen": False, "locked": False, "visibility": True, "autouv": 0,
                       **({"rotation": [round(v, 6) for v in r]} if nonzero(r) else {})})
        gnode[b["name"]] = {"uuid": gu, "isOpen": False, "children": []}
    for c in cubes:
        eu = uid(name, "cube", c["bone"], c["i"])
        el = {"name": c["bone"], "box_uv": False, "rescale": False, "locked": False, "light_emission": 0,
              "render_order": "default", "allow_mirror_modeling": True,
              "from": tp(c["from"]), "to": tp(c["to"]), "autouv": 0, "color": 0,
              "origin": tp(c["origin"]), "faces": c["faces"], "type": "cube", "uuid": eu}
        if c["inflate"]:
            el["inflate"] = round(c["inflate"] * k, 6)
        if nonzero(c["rotation"]):
            el["rotation"] = [round(v, 6) for v in c["rotation"]]
        elements.append(el)
        gnode[c["bone"]]["children"].append(eu)
    top = []
    for b in bones:  # вложенность костей (кость-ребёнок после своих кубов)
        if b["name"] not in gnode:
            continue
        p = b.get("parent")
        (gnode[p]["children"] if p in gnode else top).append(gnode[b["name"]])
    if yaw:
        ru = uid(name, "root")
        groups.append({"name": "root_yaw", "origin": C, "rotation": [0, yaw, 0], "color": 0, "uuid": ru,
                       "export": True, "mirror_uv": False, "isOpen": True, "locked": False, "visibility": True,
                       "autouv": 0})
        top = [{"uuid": ru, "isOpen": True, "children": top}]

    w, h = Image.open(__import__("io").BytesIO(png_bytes)).size
    model = {
        "meta": {"format_version": "4.10", "model_format": "java_block", "box_uv": False},
        "name": name, "model_identifier": "", "visible_box": [1, 1, 0], "variable_placeholders": "",
        "variable_placeholder_buttons": [], "timeline_setups": [], "unhandled_marks": [],
        "resolution": {"width": tw, "height": th},
        "elements": elements, "groups": groups, "outliner": top,
        "textures": [{"path": "", "name": name + ".png", "folder": "", "namespace": "", "id": "0",
                      "width": w, "height": h, "uv_width": tw, "uv_height": th, "particle": True,
                      "use_as_default": True, "layers_enabled": False, "sync_to_project": "", "render_mode": "default",
                      "render_sides": "auto", "frame_time": 1, "frame_order_type": "loop", "frame_order": "",
                      "frame_interpolate": False, "visible": True, "internal": True, "saved": True,
                      "uuid": uid(name, "tex"),
                      "source": "data:image/png;base64," + base64.b64encode(png_bytes).decode("ascii")}],
        "display": DISPLAY[display],
    }
    info = {"cubes": len(elements), "bones": len(groups), "scale": k,
            "size_px": [round(e * k, 3) for e in ext], "src_size_px": [round(e, 3) for e in ext]}
    return model, info


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("geo")
    ap.add_argument("png")
    ap.add_argument("out")
    ap.add_argument("--name")
    ap.add_argument("--size", type=float, default=16.0, help="самая длинная сторона, точек (16 = блок)")
    ap.add_argument("--yaw", type=float, default=0.0, help="поворот всей модели вокруг Y, градусы")
    ap.add_argument("--exclude", default="", help="кости через запятую (с вложенными)")
    ap.add_argument("--display", default="item", choices=sorted(DISPLAY))
    a = ap.parse_args()
    geo = load_json(a.geo)
    with open(a.png, "rb") as f:
        png = f.read()
    name = a.name or a.out.replace("\\", "/").rsplit("/", 1)[-1].rsplit(".", 1)[0]
    exclude = {s.strip() for s in a.exclude.split(",") if s.strip()}
    model, info = convert(geo, png, name, a.size, a.yaw, exclude, a.display)
    with open(a.out, "w", encoding="utf-8", newline="\n") as f:
        json.dump(model, f, ensure_ascii=False, separators=(",", ":"))
    print(a.out, json.dumps(info, ensure_ascii=False))


if __name__ == "__main__":
    main()
