"""Run with Python 3.12. Legacy data: PrismarineJS/minecraft-data (MIT)."""
import json
import sys
from pathlib import Path
from urllib.request import urlopen

HERE = Path(__file__).resolve().parent
# отчёт Mojang делает port26/tools/gen_data26.py
REPORT = HERE.parents[1] / "data26" / "blocks.json"
SOURCE = HERE.parents[2] / "loader/res/mc189_blocks.txt"
# вид блоков с состояниями в 1.8.9 — у генератора её моделей (STATIC, MP_STATIC): лишайник на полу, 4 лепестка, куст с ягодами…
sys.path.insert(0, str(HERE.parents[2] / "loader/tools"))
import make_modern_blocks as mmb  # noqa: E402

LOOK = {"minecraft:" + n: dict(v[1]) for t in (mmb.STATIC, mmb.MP_STATIC) for n, v in t.items()}
URL = "https://raw.githubusercontent.com/PrismarineJS/minecraft-data/master/data/pc/common/legacy.json"
HORIZONTAL = "south west north east".split()
FACE = "down up north south west east".split()
SIDE = "east west south north".split()


def parse(value):
    name, _, props = value.rstrip("]").partition("[")
    return name, dict(p.split("=") for p in props.split(",") if p)


def convert(name, props, report):
    block = report[name]
    values = {k: str(v).lower() for k, v in props.items()}
    # в 1.8.9 воды в блоках не было: кораллам, вееру, морскому огурцу, проводнику (по умолчанию с водой) — без воды
    default = next((s.get("properties", {}) for s in block["states"] if s.get("default")), {})
    if default.get("waterlogged") == "true" and "waterlogged" not in values:
        values["waterlogged"] = "false"
    for key, value in values.items():
        if value not in block.get("properties", {}).get(key, []):
            raise ValueError(f"{name}: {key}={value}")
    if not any(values.items() <= state.get("properties", {}).items() for state in block["states"]):
        raise ValueError(f"{name}: {values}")
    suffix = ",".join(f"{k}={v}" for k, v in sorted(values.items()))
    return name + (f"[{suffix}]" if suffix else "")


def vanilla(value):
    name, props = parse(value.removeprefix("minecraft:"))
    name = {"grass": "short_grass", "sign": "oak_sign", "wall_sign": "oak_wall_sign",
            "grass_path": "dirt_path"}.get(name, name)
    if name == "cauldron":
        if props["level"] == "0":
            props.clear()
        else:
            name = "water_cauldron"
    if name.endswith("_wall"):
        for direction in HORIZONTAL:
            props[direction] = "low" if props[direction] == "true" else "none"
    # Legacy metadata does not encode the corner shape.
    if name.endswith("_stairs"):
        props["shape"] = "straight"
    return "minecraft:" + name, props


def custom(name, kind, m):
    p = {}
    if kind in ("chain", "pillar"):
        p.update(axis="yxz"[m])
    elif kind == "stairs":
        p.update(facing=SIDE[m & 3], half="top" if m & 4 else "bottom")
    elif kind == "slab":
        # наш сервер: 0 — нижняя, 1 — верхняя, 2 — двойная (server/src/placing.rs own_slab)
        p.update(type=("bottom", "top", "double")[m])
    elif kind == "facing":
        p.update(facing=HORIZONTAL[m])
    elif kind in ("dir", "dirh"):
        p.update(facing=FACE[m])
    elif kind == "rot16":
        p.update(rotation=m)
    elif kind == "lantern":
        # server/src/blocks.rs place_meta: meta = (грань != 0) — 0 подвешен, 1–5 стоит
        p.update(hanging=m == 0)
    elif kind == "gate":
        p.update(facing=HORIZONTAL[m & 3], open=bool(m & 4), powered=bool(m & 8))
    elif kind == "trapdoor":
        p.update(facing=FACE[2 + (m & 3)], open=bool(m & 4), half="top" if m & 8 else "bottom")
    elif kind == "door":
        if m & 8:
            p.update(half="upper", hinge="right" if m & 1 else "left", powered=bool(m & 2))
        else:
            p.update(half="lower", facing=HORIZONTAL[(m - 1) & 3], open=bool(m & 4))
    elif kind == "tall":
        p.update(half="upper" if m else "lower")
    elif kind == "button":
        face = m & 7
        p.update(face={0: "ceiling", 5: "floor"}.get(face, "wall"), powered=bool(m & 8))
        if 1 <= face <= 4:
            p.update(facing=SIDE[face - 1])
    elif kind == "torch" and m != 5:
        name = name.replace("_torch", "_wall_torch")
        p.update(facing=SIDE[m-1])
    elif kind == "fan" and m != 1:
        name = name.replace("_fan", "_wall_fan")
        p.update(facing=FACE[m])
    return "minecraft:" + name, p


def with_look(name, p, report):
    """Остальные свойства — как у модели 1.8.9 (иначе 26.x возьмёт своё «по умолчанию»: лишайник кубом из 6 граней).
    Свойства, которых у блока 26.x нет, пропускаются."""
    have = report.get(name, {}).get("properties", {})
    p = dict(p)
    for k, v in LOOK.get(name, {}).items():
        if v in have.get(k, []):
            p.setdefault(k, v)
    return name, p


def look(report):
    """Вид 1.8.9 для сервера (look189.json): блок → свойства, которыми модель 1.8.9 отличается от состояния
    по умолчанию 26.x. Сервер дополняет ими неполные имена мира («minecraft:glow_lichen» → down=true)."""
    out = {}
    for name, want in sorted(LOOK.items()):
        block = report.get(name)
        if not block:
            continue
        default = next((s.get("properties", {}) for s in block["states"] if s.get("default")), {})
        diff = {k: v for k, v in want.items() if k in default and default[k] != v and v in block["properties"][k]}
        if diff:
            out[name] = diff
    return out


def build(report):
    cache = HERE / "legacy.json"
    if not cache.exists():
        with urlopen(URL, timeout=60) as response:
            data = response.read()
        json.loads(data)["blocks"]
        cache.write_bytes(data)
    legacy = json.loads(cache.read_bytes())["blocks"]
    table, own, errors = {}, {}, {}
    for i in range(198):
        for m in range(16):
            key = f"{i}:{m}"
            if key not in legacy:
                errors[key] = "no legacy state"
                continue
            try:
                table[key] = convert(*vanilla(legacy[key]), report)
            except (KeyError, ValueError) as e:
                errors[key] = str(e)
    metas = dict(chain=range(3), pillar=range(3), stairs=range(8), slab=range(3),
                 facing=range(4), dir=range(6), dirh=range(2, 6), rot16=range(16),
                 lantern=range(6), gate=range(16), trapdoor=range(16), door=range(12),
                 tall=(0, 8), button=(*range(6), *range(8, 14)), torch=range(1, 6), fan=range(1, 6))
    for line in SOURCE.read_text(encoding="utf-8-sig").splitlines():
        fields = line.split(";")
        i, name = fields[:2]
        kind = fields[5] if len(fields) > 5 else "cube"
        for m in metas.get(kind, (0,)):
            key = f"{i}:{m}"
            if name.startswith("mc189_") and "minecraft:" + name not in report:
                own[key] = table[key] = "honoka:" + name
                continue
            try:
                table[key] = convert(*with_look(*custom(name, kind, m), report), report)
            except (KeyError, ValueError) as e:
                errors[key] = str(e)
    # Подстановки (их список — fallback.txt): у видов без значимого meta (куб, декор, растения, заборы, стены, плиты-
    # нажимные…) любой meta = meta 0 — редактор иногда ставит 15, клиент 1.8.9 рисует его как 0. Ванильный блок с
    # недопустимым meta (печь 61:0, угольный блок 173:1) — первое допустимое состояние того же блока.
    fallback = {}
    meaningful = set(metas)
    for line in SOURCE.read_text(encoding="utf-8-sig").splitlines():
        fields = line.split(";")
        i = fields[0]
        kind = fields[5] if len(fields) > 5 else "cube"
        base = table.get(f"{i}:0")
        if base and kind not in meaningful:
            for m in range(1, 16):
                key = f"{i}:{m}"
                if key not in table:
                    table[key] = fallback[key] = base
                    if base.startswith("honoka:"):
                        own[key] = base
    for i in range(198):
        known = [f"{i}:{m}" for m in range(16) if f"{i}:{m}" in table]
        for m in range(16):
            key = f"{i}:{m}"
            if key not in table and known:
                table[key] = fallback[key] = table[known[0]]
                errors.pop(key, None)
    return table, own, errors, fallback


if __name__ == "__main__":
    report = json.loads((Path(sys.argv[1]) if len(sys.argv)>1 else REPORT).read_bytes())
    table, own, errors, fallback = build(report)
    (HERE / "look189.json").write_text(json.dumps(look(report), indent=1, sort_keys=True), encoding="utf8")
    for name, result in [("blocks26", table), ("own_blocks", own)]:
        (HERE / (name + ".json")).write_text(json.dumps(result, indent=2), encoding="utf8")
    (HERE / "fallback.txt").write_text("".join(f"{k} {v}\n" for k, v in sorted(fallback.items())), encoding="utf8")
    (HERE / "unmapped.txt").write_text("".join(f"{k} {v}\n" for k,v in errors.items()), encoding="utf8")
    print(len(table), "mapped,", len(own), "own,", len(fallback), "fallback,", len(errors), "unmapped")

