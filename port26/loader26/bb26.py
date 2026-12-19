"""Blockbench cubes. Use the original converter's Euler and outliner conventions (Pillow)."""
import json
import math
from itertools import product
import sys
from pathlib import Path
from shutil import copyfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT/"tools"))
from bbmodel_to_blocks import parents, rot_matrix, apply

SRC = ROOT/"models/bbmodel"
FILES = {line.split(";")[1]:SRC/line.split(";")[0] for line in
         (SRC/"blocks.txt").read_text(encoding="utf8").splitlines() if line and not line.startswith("#")}
ZERO = [0,0,0]

def euler(basis):
    # Columns of the composed Blockbench rotation Rz * Ry * Rx.
    a,b,c = basis
    horizontal = math.hypot(a[0], a[1])
    y = math.atan2(-a[2], horizontal)
    if horizontal > 1e-10:
        x,z = math.atan2(b[2], c[2]), math.atan2(a[1], a[0])
    else:
        x,z = 0, math.atan2(-b[0], b[1])
    angles = [round(math.degrees(v), 8) for v in (x,y,z)]
    check = rot_matrix(angles)
    assert max(abs(check[i][j]-basis[j][i]) for i in range(3) for j in range(3)) < 1e-8
    return angles


def bounds(elements):
    points = []
    for e in elements:
        r = e.get("rotation", {})
        matrix = rot_matrix([r.get(k, 0) for k in "xyz"])
        for vertex in product(*zip(e["from"], e["to"])):
            points.append(apply(matrix,r.get("origin",ZERO),vertex))
    return [[f(v)/16 for v in zip(*points)] for f in (min,max)]


def convert(name, mc, pack):
    key = name.removeprefix("mc189_")
    m = json.loads(FILES[key].read_bytes())
    groups = {g["uuid"]:g for g in m.get("groups",[])}
    chain = parents(m["outliner"])
    shift = 0 if m["meta"]["model_format"]=="java_block" else 8
    res = [m["resolution"][k] for k in ("width","height")]
    textures = {}
    for i in range(len(m["textures"])):
        stem = f"bb/{key}_{i}"
        dest = pack/f"textures/block/{stem}.png"
        dest.parent.mkdir(parents=True,exist_ok=True)
        copyfile(mc/f"textures/blocks/{stem}.png",dest)
        textures[str(i)] = "honoka:block/"+stem
    elements = []
    rotations = 0
    for cube in m["elements"]:
        nodes = [cube]+[groups.get(g,{}) for g in chain.get(cube["uuid"],[])]
        if any(n.get("visibility") is False or n.get("export") is False for n in nodes):
            continue
        assert cube.get("type","cube")=="cube"
        center = [(a+b)/2 for a,b in zip(cube["from"],cube["to"])]
        half = [(b-a)/2+cube.get("inflate",0) for a,b in zip(cube["from"],cube["to"])]
        basis = rot_matrix(ZERO)
        for node in nodes:
            mat = rot_matrix(node.get("rotation",ZERO))
            center = apply(mat,node.get("origin",ZERO),center)
            basis = [apply(mat,ZERO,v) for v in basis]
        center[0] += shift
        center[2] += shift

        angles = euler(basis)
        faces = {}
        for side,face in cube["faces"].items():
            if face.get("texture") is None or "uv" not in face:
                continue
            tex = str(face["texture"])
            assert tex in textures
            faces[side] = dict(texture="#"+tex, rotation=int(face.get("rotation",0))%360,
                               uv=[16*u/res[j%2] for j,u in enumerate(face["uv"])])
        if not faces:
            continue
        out = {"from":[a-b for a,b in zip(center,half)],"to":[a+b for a,b in zip(center,half)],"faces":faces}
        if any(angles):
            rotations += 1
            out["rotation"] = dict(zip("xyz",angles),origin=center)
        elements.append(out)
    old = json.loads((mc.parents[1]/f"mc189_bb/{key}.json").read_bytes())
    delta = max(abs(a-b) for u,v in zip(bounds(elements),old["bounds"]) for a,b in zip(u,v))
    assert delta < 1e-5, (key,delta)
    # Как 1.8.9 (BBModels + Mc189BakedModel): блок — в полный размер, свисающее за клетку рисуется в сетке чанка
    # (рамку элементов −16…32 снимает PatchesBlocks.modelBounds), без мягкого света; грань на краю клетки прячется
    # за непрозрачным соседом (cullface); столкновения — часть модели внутри клетки (box из mc189_bb).
    for e in elements:
        if "rotation" in e:
            continue
        lo, hi = e["from"], e["to"]
        inside = all(-1e-6 <= v <= 16+1e-6 for v in lo+hi)
        for side, axis, edge in (("down",1,lo),("up",1,hi),("north",2,lo),("south",2,hi),("west",0,lo),("east",0,hi)):
            if side in e["faces"] and inside and abs(edge[axis]-(0 if edge is lo else 16)) < 1e-6:
                e["faces"][side]["cullface"] = side
    box = [round(v,7) for v in old["box"]]
    assert all(0 <= lo < hi <= 1 for lo,hi in zip(box,box[3:])), key
    tex = dict(textures,particle=textures["0"])
    block = {"ambientocclusion": False, "textures": tex, "elements": elements}
    # предмет (1.8.9 BBModels.inject «inventory»): вся модель уменьшена в один блок, стоит на дне по центру,
    # повороты в руке — как у обычного блока
    lo, hi = old["bounds"]
    size = max(b-a for a,b in zip(lo,hi))
    s = 1/size if size > 1 else 1
    shift = [0.5-(lo[0]+hi[0])/2*s, -lo[1]*s, 0.5-(lo[2]+hi[2])/2*s]
    def fit(point):
        return [round(x*s+16*d,6) for x,d in zip(point,shift)]
    items = []
    for e in elements:
        f = {"from":fit(e["from"]),"to":fit(e["to"]),
             "faces":{k:{q:w for q,w in v.items() if q!="cullface"} for k,v in e["faces"].items()}}
        if "rotation" in e:
            f["rotation"] = dict(e["rotation"],origin=fit(e["rotation"]["origin"]))
        items.append(f)
    item = {"parent":"minecraft:block/block","ambientocclusion": False,"textures":tex,"elements":items}
    span = [round(b-a,3) for a,b in zip(*bounds(elements))]
    print(f"{key}: {len(elements)} elements, rotations={rotations}, size={span}, box={box}")
    return block, item, box


def shot(models, out, size=360):
    """Снимки моделей для юзера (без игры): вид спереди-сбоку и сзади-сбоку, клетка блока — рамкой.
    models — {имя: (модель блока, папка пака)}; out — PNG на каждую."""
    from PIL import Image, ImageDraw
    out.mkdir(parents=True, exist_ok=True)
    cache = {}
    def texel(pack, ref):
        if ref not in cache:
            ns, path = ref.split(":")
            cache[ref] = Image.open(pack/f"textures/{path}.png").convert("RGBA")
        return cache[ref]
    SHADE = {"up":1.0,"down":0.5,"north":0.8,"south":0.8,"west":0.6,"east":0.6}
    for name, (model, pack) in models.items():
        polys = []
        for e in model["elements"]:
            a, b = e["from"], e["to"]
            r = e.get("rotation")
            m = rot_matrix([r.get(k,0) for k in "xyz"]) if r else None
            def P(x,y,z):
                p = [x,y,z]
                return apply(m, r["origin"], p) if m else p
            for side, face in e["faces"].items():
                img = texel(pack, model["textures"][face["texture"][1:]])
                W, H = img.size
                u0,v0,u1,v1 = face["uv"]
                rot = face.get("rotation",0)//90
                # точка грани (s,t ∈ 0..1) → 3D, как раскладывает UV игра (FaceBakery): s — вправо по текстуре, t — вниз
                corner = {
                    "north": lambda s,t: P(b[0]-(b[0]-a[0])*s, b[1]-(b[1]-a[1])*t, a[2]),
                    "south": lambda s,t: P(a[0]+(b[0]-a[0])*s, b[1]-(b[1]-a[1])*t, b[2]),
                    "west":  lambda s,t: P(a[0], b[1]-(b[1]-a[1])*t, a[2]+(b[2]-a[2])*s),
                    "east":  lambda s,t: P(b[0], b[1]-(b[1]-a[1])*t, b[2]-(b[2]-a[2])*s),
                    "up":    lambda s,t: P(a[0]+(b[0]-a[0])*s, b[1], a[2]+(b[2]-a[2])*t),
                    "down":  lambda s,t: P(a[0]+(b[0]-a[0])*s, a[1], b[2]-(b[2]-a[2])*t),
                }[side]
                nu = max(1,min(32,round(abs(u1-u0)*W/16))); nv = max(1,min(32,round(abs(v1-v0)*H/16)))
                for i in range(nu):
                    for j in range(nv):
                        s0,s1,t0,t1 = i/nu,(i+1)/nu,j/nv,(j+1)/nv
                        sc,tc = (s0+s1)/2,(t0+t1)/2
                        for _ in range(rot):
                            sc,tc = tc,1-sc
                        px = int((u0+(u1-u0)*sc)/16*W) % W; py = int((v0+(v1-v0)*tc)/16*H) % H
                        c = img.getpixel((px,py))
                        if c[3] < 128:
                            continue
                        k = SHADE[side]
                        polys.append(([corner(s0,t0),corner(s1,t0),corner(s1,t1),corner(s0,t1)],
                                      (int(c[0]*k),int(c[1]*k),int(c[2]*k))))
        canvas = Image.new("RGB",(size*2,size),(176,186,198))
        draw = ImageDraw.Draw(canvas)
        for view,(yaw,ox) in enumerate(((-35,0),(145,size))):
            cy, sy = math.cos(math.radians(yaw)), math.sin(math.radians(yaw))
            cp, sp = math.cos(math.radians(30)), math.sin(math.radians(30))
            def proj(p):
                x,y,z = p[0]-8,p[1]-8,p[2]-8
                x,z = x*cy-z*sy, x*sy+z*cy
                y,z = y*cp-z*sp, y*sp+z*cp
                return x, y, z
            pts = [proj(p) for quad,_ in polys for p in quad]+[proj((x,y,z)) for x in (0,16) for y in (0,16) for z in (0,16)]
            x0,x1 = min(p[0] for p in pts),max(p[0] for p in pts)
            y0,y1 = min(p[1] for p in pts),max(p[1] for p in pts)
            scale = size*0.85/max(x1-x0,y1-y0)
            def screen(q):
                return (ox+size/2+(q[0]-(x0+x1)/2)*scale, size/2+8-(q[1]-(y0+y1)/2)*scale)
            items = []
            for quad,col in polys:
                q = [proj(p) for p in quad]
                # обход против часовой на экране — лицевая
                (a0,b0,_),(a1,b1,_),(a2,b2,_) = q[:3]
                if (a1-a0)*(b2-b0)-(b1-b0)*(a2-a0) > 0:
                    continue
                items.append((sum(p[2] for p in q)/4, [screen(p) for p in q], col))
            items.sort(key=lambda t: -t[0])
            cell = [(x,y,z) for x in (0,16) for y in (0,16) for z in (0,16)]
            for i,a in enumerate(cell):
                for b in cell[i+1:]:
                    if sum(u!=v for u,v in zip(a,b)) == 1:
                        draw.line([screen(proj(a)),screen(proj(b))],fill=(0,90,220),width=1)
            for _,pts,col in items:
                draw.polygon(pts,fill=col)
            for i,a in enumerate(cell):
                for b in cell[i+1:]:
                    if sum(u!=v for u,v in zip(a,b)) == 1 and (a[1] == 0 and b[1] == 0):
                        draw.line([screen(proj(a)),screen(proj(b))],fill=(0,90,220),width=2)
        draw.text((6,4),f"{name}  (blue = block cell)",fill=(20,20,20))
        canvas.save(out/f"{name}.png")


if __name__ == "__main__":
    # python bb26.py <папка снимков> — снимки моделей из собранного пака (dist/resources после resources.py)
    pack = Path(__file__).resolve().parent/"dist/resources/assets/honoka"
    names = sys.argv[2:] or [p.stem for p in (pack/"models/block").glob("mc189_*.json")
                             if "elements" in json.loads(p.read_bytes())]
    shot({n:(json.loads((pack/f"models/block/{n}.json").read_bytes()),pack) for n in names}, Path(sys.argv[1]))
