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
    legacy = json.loads((mc.parents[1]/f"mc189_bb/{key}.json").read_bytes())["bounds"]
    delta = max(abs(a-b) for u,v in zip(bounds(elements),legacy) for a,b in zip(u,v))
    assert delta < 1e-5, (key,delta)
    # Uniformly fit large models around the attachment point, preserving proportions.
    anchor = [8,16 if min(e["from"][1] for e in elements)<-16 else 0,8]
    scale = min([1]+[(32-a)/(x-a) if x>32 else (-16-a)/(x-a)
                     for e in elements for k in ("from","to") for a,x in zip(anchor,e[k]) if x>32 or x< -16])
    def fit(point):
        return [round(a+(x-a)*scale,6) for x,a in zip(point,anchor)]
    for e in elements:
        for k in ("from","to"):
            e[k]=fit(e[k])
        if "rotation" in e:
            e["rotation"]["origin"]=fit(e["rotation"]["origin"])
    box = [max(0,min(1,round(v,7))) for corner in bounds(elements) for v in corner]
    assert all(lo<hi for lo,hi in zip(box,box[3:])), key
    print(f"{key}: {len(elements)} elements, rotations={rotations}, scale={scale:.5f}, box={box}")
    return {"textures":dict(textures,particle=textures["0"]), "elements":elements}, box
