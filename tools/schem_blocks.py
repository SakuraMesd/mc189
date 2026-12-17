"""Все блоки новой версии Minecraft со всеми видами (blockstates из client.jar) — для проверки приёма построек (docs/EDITOR.md §8):
python -X utf8 tools/schem_blocks.py <client.jar> <blocks.txt>"""
import itertools, json, sys, zipfile

z = zipfile.ZipFile(sys.argv[1])
out = []
for n in sorted(z.namelist()):
    if not (n.startswith("assets/minecraft/blockstates/") and n.endswith(".json")):
        continue
    d, name = json.loads(z.read(n)), "minecraft:" + n.rsplit("/", 1)[1][:-5]
    if "variants" in d:
        out += [name + (f"[{k}]" if k else "") for k in d["variants"]]
        continue
    # составные модели: свойства — из условий
    p = {}
    for part in d["multipart"]:
        w = part.get("when", {})
        for c in w.get("OR", w.get("AND", [w])):
            for k, v in c.items():
                p.setdefault(k, set()).update(str(v).split("|"))
    for k, v in p.items():
        if v <= {"true", "false"}:
            v |= {"true", "false"}
    keys = sorted(p)
    combos = itertools.islice(itertools.product(*(sorted(p[k]) for k in keys)), 4096)
    out += [f"{name}[{','.join(f'{k}={v}' for k, v in zip(keys, c))}]" if keys else name for c in combos]
open(sys.argv[2], "w", encoding="utf8").write("\n".join(out) + "\n")
print(len(out), "видов")
