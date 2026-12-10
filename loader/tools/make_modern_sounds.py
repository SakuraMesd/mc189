#!/usr/bin/env python3
"""Звуки блоков из свежей версии (MODERN, как make_modern_blocks.py) для наших новых блоков.

    python loader/tools/make_modern_sounds.py            # пересобрать
    python loader/tools/make_modern_sounds.py --report   # только показать группы

Что делает:
  - подбирает каждому блоку из loader/res/mc189_blocks.txt группу звуков свежей версии по имени (события
    block.<группа>.break/place/step есть в её sounds.json): медь, глубинный сланец, туф, вишня, бамбук, незерское дерево,
    аметист, грязь, мох, свечи, цепи, фонари… — и пишет её 11-м полем строки (пусто — звук по материалу, как в 1.8.9);
  - loader/res/assets/mc189s/sounds.json — события этих групп в формате 1.8.9 (домен mc189s, категория block);
  - launcher/assets/modern_sounds.txt — «sha1 размер путь» файлов .ogg: лаунчер сам качает их с серверов Mojang
    в MC189/modern/<версия>/assets/mc189s/sounds/ (файлы Mojang мы не раздаём).
"""
import json
import os
import sys
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, "..", "res")
ROOT = os.path.join(HERE, "..", "..")
CACHE = os.path.join(HERE, "..", "build", "modern-cache")
sys.path.insert(0, HERE)
from make_modern_blocks import ASSET_INDEX, MODERN  # noqa: E402

EVENTS = ("break", "place", "step", "hit", "fall")
OXID = ("waxed_", "exposed_", "weathered_", "oxidized_")
SUFFIX = ("_pressure_plate", "_fence_gate", "_trapdoor", "_button", "_stairs", "_slab", "_wall", "_fence", "_door",
          "_planks", "_log", "_wood", "_hyphae", "_stem", "_sapling")
WOODY = ("_planks", "_log", "_wood", "_fence", "_fence_gate", "_stairs", "_slab", "_door", "_trapdoor", "_button", "_pressure_plate")


def fetch(url, name):
    os.makedirs(CACHE, exist_ok=True)
    p = os.path.join(CACHE, name)
    if not os.path.exists(p):
        with urllib.request.urlopen(url) as r:
            open(p, "wb").write(r.read())
    return open(p, "rb").read()


def obj_url(h):
    return "https://resources.download.minecraft.net/%s/%s" % (h[:2], h)


def group_of(name, events):
    ok = lambda g: all("block.%s.%s" % (g, e) in events for e in ("break", "place", "step"))
    n = name
    cands = [n]
    for pre in OXID:
        if n.startswith(pre):
            n = n[len(pre):]
            cands.append(n)
    for pre in OXID:  # waxed_exposed_…
        if n.startswith(pre):
            n = n[len(pre):]
            cands.append(n)
    base = n
    if base.endswith("_block"):
        cands.append(base[: -len("_block")])
    for s in SUFFIX:
        if base.endswith(s):
            cands.append(base[: -len(s)])
    # семейства: дерево вишни/бамбука/незера, ножки грибов, глубинный сланец
    if "cherry" in name and name.endswith(WOODY + ("cherry_log",)):
        cands.append("cherry_wood")
    if name.startswith("bamboo") and name.endswith(WOODY + ("_mosaic", "_mosaic_slab", "_mosaic_stairs", "bamboo_block")):
        cands.append("bamboo_wood")
    if name.startswith(("crimson", "warped")):
        cands.append("stem" if name.endswith(("_stem", "_hyphae")) else "nether_wood" if name.endswith(WOODY) else "")
    if "deepslate" in name and "bricks" not in name and "tiles" not in name and "brick" not in name and "tile" not in name:
        cands.append("deepslate")
    if "deepslate_brick" in name:
        cands.append("deepslate_bricks")
    if "deepslate_tile" in name:
        cands.append("deepslate_tiles")
    if "tuff_brick" in name:
        cands.append("tuff_bricks")
    if name.endswith("candle"):
        cands.append("candle")
    if name.endswith("_chain") or name == "chain":
        cands += ["chain", "iron_chain"]
    if name.endswith("lantern") and name != "jack_o_lantern":
        cands.append("lantern")
    if name.endswith("_leaves") and "cherry" in name:
        cands.append("cherry_leaves")
    if "amethyst" in name and name.endswith("_bud"):
        cands.append(name)
    if name.startswith("mud_brick"):
        cands.append("mud_bricks")
    if name.startswith(("nether_brick", "red_nether_brick")):
        cands.append("nether_bricks")
    if "resin_brick" in name:
        cands.append("resin_bricks")
    for c in cands:
        if c and ok(c):
            return c
    return ""


def flatten(ev, all_events, depth=0):
    """Звуки события: [{name, volume, pitch, weight, stream}], ссылки type=event раскрыты."""
    out = []
    for s in all_events.get(ev, {}).get("sounds", []):
        if isinstance(s, str):
            s = {"name": s}
        if s.get("type") == "event" and depth < 4:
            out += flatten(s["name"].replace("minecraft:", ""), all_events, depth + 1)
            continue
        out.append(s)
    return out


def main():
    report = "--report" in sys.argv
    idx = json.loads(fetch(ASSET_INDEX, "index-%s.json" % MODERN))
    sj = idx["objects"]["minecraft/sounds.json"]
    events = json.loads(fetch(obj_url(sj["hash"]), "sounds-%s.json" % MODERN))
    path = os.path.join(RES, "mc189_blocks.txt")
    lines = open(path, encoding="utf-8").read().splitlines()
    out, used, groups = [], set(), {}
    for l in lines:
        p = l.split(";")
        if len(p) < 9:
            out.append(l)
            continue
        name = p[1]
        g = "" if name.startswith("mc189_") else group_of(name, events)
        while len(p) < 11:
            p.append("")
        p[10] = g
        # хвост из пустых полей не пишем (строки без звука и без рамок остаются как были)
        while len(p) > 9 and p[-1] == "":
            p.pop()
        out.append(";".join(p))
        if g:
            used.add(g)
            groups.setdefault(g, []).append(name)
    if report:
        for g in sorted(groups):
            print("%-22s %3d  %s" % (g, len(groups[g]), " ".join(groups[g][:6])))
        print("групп %d, блоков со своим звуком %d" % (len(groups), sum(len(v) for v in groups.values())))
        return
    sounds, files = {}, {}
    for g in sorted(used):
        for e in EVENTS:
            ev = "block.%s.%s" % (g, e)
            ss = flatten(ev, events)
            if not ss:
                continue
            lst = []
            for s in ss:
                nm = s["name"].replace("minecraft:", "")
                key = "minecraft/sounds/%s.ogg" % nm
                if key not in idx["objects"]:
                    continue
                files[nm] = idx["objects"][key]
                o = {"name": nm}
                for k in ("volume", "pitch", "weight", "stream"):
                    if k in s:
                        o[k] = s[k]
                lst.append(o)
            if lst:
                sounds[ev] = {"category": "block", "sounds": lst}
    d = os.path.join(RES, "assets", "mc189s")
    os.makedirs(d, exist_ok=True)
    json.dump(sounds, open(os.path.join(d, "sounds.json"), "w", encoding="utf-8"), indent=1, sort_keys=True)
    with open(os.path.join(ROOT, "launcher", "assets", "modern_sounds.txt"), "w", encoding="utf-8", newline="\n") as f:
        f.write("# sha1 размер путь (assets/mc189s/sounds/<путь>.ogg) — loader/tools/make_modern_sounds.py, версия %s\n" % MODERN)
        for nm in sorted(files):
            f.write("%s %d %s\n" % (files[nm]["hash"], files[nm]["size"], nm))
    open(path, "w", encoding="utf-8", newline="\n").write("\n".join(out) + "\n")
    total = sum(v["size"] for v in files.values())
    print("групп %d, событий %d, файлов %d (%.1f МБ), блоков со своим звуком %d" % (len(used), len(sounds), len(files), total / 1048576, sum(len(v) for v in groups.values())))


if __name__ == "__main__":
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    main()
