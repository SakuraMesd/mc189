"""Blockbench cubes. Use the original converter's Euler and outliner conventions (Pillow)."""
import json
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
OPTIONS = [(ax,deg,rot_matrix([deg if i==ax else 0 for i in range(3)]))
           for ax in range(3) for deg in (0,-45,-22.5,22.5,45)]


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
    rounded = 0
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

        def error(option):
            matrix = option[2]
            return sum((basis[i][j]-matrix[j][i])**2 for i in range(3) for j in range(3))

        choice = min(OPTIONS,key=error)
        rounded += error(choice)>1e-10
        axis, angle, _ = choice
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
        if angle:
            out["rotation"] = dict(axis="xyz"[axis],angle=angle,origin=center)
        elements.append(out)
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
    print(f"{key}: {len(elements)} elements, {len(textures)} textures, rounded={rounded}, scale={scale:.5f}")
    return {"textures":dict(textures,particle=textures["0"]), "elements":elements}
