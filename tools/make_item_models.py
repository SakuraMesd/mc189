"""Заглушки моделей предметов (ITEMS-V1 §9): server/items/items.json + server/items/models/*.bbmodel.
  python tools/make_item_models.py [--preview лист.png]
Детерминированно (seed от ключа), PIL, без сети. Юзер потом заменяет модели своими (тот же файл, тот же ключ)."""
import base64, io, json, math, os, random, sys, uuid
from PIL import Image

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
OUT = os.path.join(ROOT, "server", "items")
MODELS = os.path.join(OUT, "models")

# ---- список: (ключ, id, имя, форма, цвет, описание) ----
MATERIALS = [
    ("raw_platinum", 5000, "Сырая платина", "lump", (200, 215, 225), "Плавится в платиновый слиток (этап 5в)."),
    ("raw_silver", 5001, "Сырое серебро", "lump", (196, 200, 210), "Плавится в серебряный слиток (этап 5в)."),
    ("raw_space_iron", 5002, "Сырое космическое железо", "lump", (190, 150, 125), "Плавится в железный слиток (этап 5в)."),
    ("raw_uranium", 5003, "Сырой уран", "lump", (110, 220, 70), "Радиоактивная руда. Плавится в этап 5в."),
    ("space_coal", 5004, "Космический уголь", "lump", (40, 42, 52), "Топливо и сырьё для сплавов."),
    ("raw_brass", 5005, "Сырая латунь", "lump", (215, 180, 70), "Плавится в латунный слиток (этап 5в)."),
    ("raw_copper", 5006, "Сырая медь", "lump", (205, 120, 70), "Плавится в медный слиток (этап 5в)."),
    ("raw_gold", 5007, "Сырое золото", "lump", (250, 205, 50), "Плавится в золотой слиток (этап 5в)."),
    ("raw_tungsten", 5008, "Сырой вольфрам", "lump", (110, 115, 130), "Плавится в вольфрамовый слиток (этап 5в)."),
    ("raw_cobalt", 5009, "Сырой кобальт", "lump", (50, 90, 200), "Плавится в кобальтовый слиток (этап 5в)."),
    ("flint_chunk", 5010, "Кремнёвый обломок", "lump", (95, 100, 105), "Кремний для электроники."),
    ("raw_titanium", 5011, "Сырой титан", "lump", (160, 170, 185), "Плавится в титановый слиток (этап 5в)."),
    ("solar_quartz", 5012, "Солнечный кварц", "crystal", (255, 225, 110), "Светящийся кристалл пустынных планет."),
    ("cryo_ice", 5013, "Криолёд", "crystal", (130, 220, 255), "Вечно холодный лёд."),
    ("obsidian_shale", 5014, "Обсидиановый сланец", "lump", (45, 30, 70), "Хрупкий вулканический сланец."),
    ("plasma_crystal", 5015, "Плазменный кристалл", "crystal", (255, 70, 200), "Нестабильный кристалл, заряженный энергией."),
    ("raw_rare_earth", 5016, "Сырая редкоземельная руда", "lump", (150, 200, 150), "Плавится в этап 5в."),
    ("raw_nickel", 5017, "Сырой никель", "lump", (185, 190, 160), "Плавится в никелевый слиток (этап 5в)."),
    ("tech_scrap", 5018, "Лом техники", "scrap", (120, 130, 140), "Обломки старых машин ИИ."),
    ("nanochip", 5019, "Наночип", "chip", (60, 200, 120), "Микросхема из узла наночипов."),
    ("ai_core", 5020, "Ядро ИИ", "core", (80, 190, 255), "Редкий вычислительный модуль ИИ."),
    ("ai_plating", 5021, "Обшивка ИИ", "scrap", (170, 180, 195), "Лёгкая броня машин ИИ."),
    ("ai_conduit", 5022, "Кабель ИИ", "conduit", (255, 150, 60), "Кабель с энергетической жилой."),
    ("biomass", 5023, "Биомасса", "plant", (90, 150, 50), "Органическое сырьё."),
    ("healing_herb", 5024, "Лечебная трава", "plant", (70, 220, 120), "Целебная трава планет."),
    ("toxic_mushroom", 5025, "Ядовитый гриб", "mushroom", (170, 80, 220), "Ядовит. Нужен для зелий."),
]

# ---- слитки (CRAFT-V1 §2): по одному на каждое raw_* из MATERIALS; id 5030.. (только добавлять, не менять) ----
INGOT_IDS = {  # ключ сырья -> id слитка
    "raw_platinum": 5030, "raw_silver": 5031, "raw_space_iron": 5032, "raw_uranium": 5033, "raw_brass": 5034,
    "raw_copper": 5035, "raw_gold": 5036, "raw_tungsten": 5037, "raw_cobalt": 5038, "raw_titanium": 5039,
    "raw_rare_earth": 5040, "raw_nickel": 5041,
}
INGOT_NAMES = {
    "raw_platinum": "Платиновый слиток", "raw_silver": "Серебряный слиток", "raw_space_iron": "Железный слиток",
    "raw_uranium": "Урановый слиток", "raw_brass": "Латунный слиток", "raw_copper": "Медный слиток",
    "raw_gold": "Золотой слиток", "raw_tungsten": "Вольфрамовый слиток", "raw_cobalt": "Кобальтовый слиток",
    "raw_titanium": "Титановый слиток", "raw_rare_earth": "Редкоземельный слиток", "raw_nickel": "Никелевый слиток",
}
# ---- компоненты для крафта (id 5050..) ----
COMPONENTS = [
    ("machine_frame", 5050, "Рама механизма", "scrap", (150, 160, 175), "Основа для инструментов и машин."),
    ("circuit_board", 5051, "Плата управления", "chip", (40, 150, 90), "Электроника из наночипа и меди."),
    ("laser_emitter", 5052, "Лазерный излучатель", "core", (255, 80, 80), "Фокусирует луч бура."),
    ("heavy_head", 5053, "Тяжёлая головка", "lump", (120, 125, 140), "Литая ударная часть молота."),
]
ORES = {  # блок руды -> ключ предмета
    206: "raw_platinum", 207: "raw_silver", 208: "raw_space_iron", 209: "raw_uranium", 210: "space_coal",
    211: "raw_brass", 212: "raw_copper", 213: "raw_gold", 214: "raw_tungsten", 215: "raw_cobalt", 216: "flint_chunk",
    1028: "raw_titanium", 1029: "solar_quartz", 1030: "cryo_ice", 1031: "obsidian_shale", 1032: "plasma_crystal",
    1033: "raw_rare_earth", 1034: "raw_nickel", 1035: "tech_scrap", 1036: "nanochip", 1037: "ai_core",
    1038: "ai_plating", 1039: "ai_conduit", 1040: "biomass", 1041: "healing_herb", 1042: "toxic_mushroom",
}
TOOLS = [
    {"key": "laser_drill", "id": 5100, "name": "Лазерный бур", "kind": "tool", "tool": "drill", "durability": 1200,
     "speed": 14.0, "stack": 1, "model": "laser_drill.bbmodel",
     "desc": "Быстро добывает камень и руды. Редкость задаёт свойства."},
    {"key": "hammer_pick", "id": 5101, "name": "Кирка-молот", "kind": "tool", "tool": "hammer", "durability": 1800,
     "speed": 7.0, "stack": 1, "model": "hammer_pick.bbmodel",
     "desc": "Ломает область 3×3. Медленнее бура."},
]

# ---- display как у ваниллы ----
DISP_ITEM = {
    "thirdperson_righthand": {"rotation": [0, 0, 0], "translation": [0, 3, 1], "scale": [0.55, 0.55, 0.55]},
    "firstperson_righthand": {"rotation": [0, -90, 25], "translation": [1.13, 3.2, 1.13], "scale": [0.68, 0.68, 0.68]},
    "gui": {"rotation": [30, 225, 0], "translation": [0, 0, 0], "scale": [0.8, 0.8, 0.8]},
    "ground": {"rotation": [0, 0, 0], "translation": [0, 3, 0], "scale": [0.5, 0.5, 0.5]},
    "fixed": {"rotation": [0, 90, 0], "translation": [0, 0, 0], "scale": [0.9, 0.9, 0.9]},
}
DISP_TOOL = {
    "thirdperson_righthand": {"rotation": [0, -90, 55], "translation": [0, 4, 0.5], "scale": [0.85, 0.85, 0.85]},
    "firstperson_righthand": {"rotation": [0, -90, 25], "translation": [1.13, 3.2, 1.13], "scale": [0.68, 0.68, 0.68]},
    "gui": {"rotation": [0, 0, 0], "translation": [0, 0, 0], "scale": [1, 1, 1]},
    "ground": {"rotation": [0, 0, 0], "translation": [0, 3, 0], "scale": [0.5, 0.5, 0.5]},
    "fixed": {"rotation": [0, 180, 0], "translation": [0, 0, 0], "scale": [1, 1, 1]},
}


def uid(rnd):
    return str(uuid.UUID(int=rnd.getrandbits(128), version=4))


def clamp(v):
    return max(0, min(255, int(v)))


def texture(shape, col, rnd, extra=None):
    """16×16: основа цвета с шумом + вкрапления."""
    img = Image.new("RGBA", (16, 16))
    px = img.load()
    base = col
    for y in range(16):
        for x in range(16):
            k = rnd.uniform(-22, 22)
            c = tuple(clamp(base[i] + k) for i in range(3))
            if shape in ("lump", "scrap") and rnd.random() < 0.10:
                c = tuple(clamp(v * 0.45) for v in base) if shape == "lump" else tuple(clamp(v * 0.7 + 20) for v in base)
            if shape in ("crystal", "core", "mushroom") and (x + y) % 5 == 0:
                c = tuple(clamp(v + 45) for v in c)
            if shape == "chip" and (x % 4 == 0 or y % 4 == 0):
                c = tuple(clamp(v * 0.55) for v in base)
            px[x, y] = c + (255,)
    if shape == "lump":  # серая порода вокруг: половина пикселей — тёмный камень
        for y in range(16):
            for x in range(16):
                if rnd.random() < 0.16:
                    g = rnd.randint(70, 105)
                    px[x, y] = (g, g, g + 6, 255)
    b = io.BytesIO()
    img.save(b, "PNG")
    return "data:image/png;base64," + base64.b64encode(b.getvalue()).decode()


class Model:
    def __init__(self, key, rnd):
        self.key, self.rnd, self.els, self.tex = key, rnd, [], []

    def cube(self, name, fr, to, rot=None, origin=None):
        """rot — (ось 'x'|'y'|'z', градусы) вокруг origin (по умолчанию центр куба)."""
        o = origin or [(fr[i] + to[i]) / 2 for i in range(3)]
        r = [0, 0, 0]
        if rot:
            r["xyz".index(rot[0])] = rot[1]
        faces = {f: {"uv": [0, 0, 16, 16], "texture": 0} for f in ("north", "east", "south", "west", "up", "down")}
        self.els.append({"name": name, "box_uv": False, "rescale": False, "locked": False, "light_emission": 0,
                         "render_order": "default", "allow_mirror_modeling": True, "from": [round(v, 3) for v in fr],
                         "to": [round(v, 3) for v in to], "autouv": 0, "color": 0, "origin": [round(v, 3) for v in o],
                         "rotation": r, "faces": faces, "type": "cube", "uuid": uid(self.rnd)})

    def dump(self, png, display):
        return {"meta": {"format_version": "4.10", "model_format": "java_block", "box_uv": False},
                "name": self.key, "model_identifier": "", "visible_box": [1, 1, 0], "variable_placeholders": "",
                "variable_placeholder_buttons": [], "timeline_setups": [], "unhandled_marks": [],
                "resolution": {"width": 16, "height": 16}, "elements": self.els,
                "outliner": [e["uuid"] for e in self.els],
                "textures": [{"path": "", "name": self.key + ".png", "folder": "", "namespace": "", "id": "0",
                              "width": 16, "height": 16, "uv_width": 16, "uv_height": 16, "particle": True,
                              "use_as_default": True, "layers_enabled": False, "sync_to_project": "",
                              "render_mode": "default", "render_sides": "auto", "frame_time": 1,
                              "frame_order_type": "loop", "frame_order": "", "frame_interpolate": False,
                              "visible": True, "internal": True, "saved": True, "uuid": uid(self.rnd),
                              "source": png}],
                "display": display}


def build(shape, key, col):
    rnd = random.Random(key)
    m = Model(key, rnd)
    if shape == "lump":
        m.cube("ядро", [4, 3, 4], [11, 9, 11], ("y", 25))
        m.cube("левый", [3, 3, 6], [8, 7, 11], ("z", 20))
        m.cube("правый", [8, 3, 3], [12, 6, 8], ("x", 30))
        m.cube("верх", [6, 8, 6], [10, 11, 10], ("y", 50))
    elif shape == "crystal":
        m.cube("главный", [6, 2, 6], [10, 13, 10], ("z", 8))
        m.cube("левый", [3, 2, 5], [6, 8, 8], ("z", 25))
        m.cube("правый", [10, 2, 7], [13, 7, 10], ("z", -22))
        m.cube("задний", [6, 2, 10], [9, 6, 13], ("x", -20))
    elif shape == "scrap":
        m.cube("пластина1", [3, 2, 3], [12, 3, 11], ("y", 20))
        m.cube("пластина2", [5, 3, 5], [13, 4, 10], ("y", -30))
        m.cube("пластина3", [4, 4, 6], [9, 5, 12], ("y", 55))
        m.cube("болт", [7, 4, 7], [9, 7, 9])
    elif shape == "chip":
        m.cube("плата", [3, 1, 3], [13, 2.5, 13])
        m.cube("кристалл", [6, 2.5, 6], [10, 4.5, 10])
        for i in range(4):
            m.cube("ножка%d" % i, [4 + i * 2.4, 0.5, 2], [5 + i * 2.4, 1, 3])
            m.cube("ножка_з%d" % i, [4 + i * 2.4, 0.5, 13], [5 + i * 2.4, 1, 14])
    elif shape == "core":
        m.cube("ядро", [5, 4, 5], [11, 10, 11], ("y", 45))
        m.cube("кольцо1", [3, 6, 3], [13, 8, 13])
        m.cube("кольцо2", [6, 3, 6], [10, 11, 10], ("y", 45))
    elif shape == "conduit":
        m.cube("отрезок", [2, 6, 6], [14, 10, 10], ("z", 20))
        m.cube("муфта1", [2, 5, 5], [4, 11, 11], ("z", 20), [8, 8, 8])
        m.cube("муфта2", [12, 5, 5], [14, 11, 11], ("z", 20), [8, 8, 8])
    elif shape == "ingot":
        m.cube("основание", [3, 3, 5], [13, 6, 11])
        m.cube("верх", [4, 6, 6], [12, 8, 10])
        m.cube("скос1", [3, 3, 4.5], [13, 5, 5])
    elif shape == "plant":
        m.cube("стебель", [7.5, 1, 7.5], [8.5, 9, 8.5])
        m.cube("лист1", [3, 7, 7.5], [8, 8, 8.5], ("z", 25))
        m.cube("лист2", [8, 7, 7.5], [13, 8, 8.5], ("z", -25))
        m.cube("лист3", [7.5, 9, 3], [8.5, 10, 8], ("x", -25))
        m.cube("лист4", [7.5, 5, 8], [8.5, 6, 13], ("x", 25))
    elif shape == "mushroom":
        m.cube("ножка", [6.5, 1, 6.5], [9.5, 7, 9.5])
        m.cube("шляпка", [3, 7, 3], [13, 10, 13])
        m.cube("шляпка_верх", [5, 10, 5], [11, 11.5, 11])
    return m, DISP_ITEM


def build_tool(key):
    rnd = random.Random(key)
    m = Model(key, rnd)
    # как ванильная кирка: плоский рисунок в плоскости XY, толщина по Z, рукоять по диагонали
    O = [8, 8, 8]
    if key == "laser_drill":
        m.cube("рукоять", [7, 0, 7], [9.5, 8, 9], ("z", -45), O)
        m.cube("корпус", [7, 7, 6.5], [13, 11, 9.5], ("z", -45), O)
        m.cube("катушка", [8, 10.5, 7], [12, 12, 9], ("z", -45), O)
        m.cube("сопло", [13, 8, 7.2], [15.5, 10, 8.8], ("z", -45), O)
        m.cube("линза", [15.5, 8.5, 7.5], [16, 9.5, 8.5], ("z", -45), O)
    else:
        m.cube("рукоять", [7, 0, 7.2], [9, 12, 8.8], ("z", -45), O)
        m.cube("голова", [4, 10, 5.5], [14, 14, 10.5], ("z", -45), O)
        m.cube("ударник1", [2.5, 10.5, 6], [4, 13.5, 10], ("z", -45), O)
        m.cube("ударник2", [14, 10.5, 6], [15.5, 13.5, 10], ("z", -45), O)
    if key == "hammer_pick":  # голова шире блока — в слоте чуть меньше, чтобы не вылезала
        return m, {**DISP_TOOL, "gui": {"rotation": [0, 0, 0], "translation": [0, 0, 0], "scale": [0.8, 0.8, 0.8]}}
    return m, DISP_TOOL


def tool_texture(key, rnd):
    img = Image.new("RGBA", (16, 16))
    px = img.load()
    base = (70, 150, 200) if key == "laser_drill" else (130, 130, 140)
    for y in range(16):
        for x in range(16):
            k = rnd.uniform(-18, 18)
            c = tuple(clamp(v + k) for v in base)
            if y < 6:
                c = tuple(clamp(v * 0.55) for v in (150, 100, 60))
            if key == "laser_drill" and y > 12:
                c = (255, 80, 60)
            px[x, y] = c + (255,)
    b = io.BytesIO()
    img.save(b, "PNG")
    return "data:image/png;base64," + base64.b64encode(b.getvalue()).decode()


def main():
    os.makedirs(MODELS, exist_ok=True)
    items = []
    for key, iid, name, shape, col, desc in MATERIALS:
        m, disp = build(shape, key, col)
        png = texture(shape, col, random.Random(key + "t"))
        fn = key + ".bbmodel"
        json.dump(m.dump(png, disp), open(os.path.join(MODELS, fn), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
        items.append({"key": key, "id": iid, "name": name, "kind": "material", "stack": 64, "model": fn, "desc": desc})
    colors = {k: c for k, _, _, _, c, _ in MATERIALS}
    for rk, iid in INGOT_IDS.items():
        key = rk[4:] + "_ingot"
        col = tuple(min(255, int(v * 1.1) + 12) for v in colors[rk])
        m, disp = build("ingot", key, col)
        png = texture("crystal", col, random.Random(key + "t"))
        fn = key + ".bbmodel"
        json.dump(m.dump(png, disp), open(os.path.join(MODELS, fn), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
        items.append({"key": key, "id": iid, "name": INGOT_NAMES[rk], "kind": "material", "stack": 64, "model": fn,
                      "desc": "Выплавлен из сырья. Основа крафта."})
    for key, iid, name, shape, col, desc in COMPONENTS:
        m, disp = build(shape, key, col)
        png = texture(shape, col, random.Random(key + "t"))
        fn = key + ".bbmodel"
        json.dump(m.dump(png, disp), open(os.path.join(MODELS, fn), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
        items.append({"key": key, "id": iid, "name": name, "kind": "material", "stack": 64, "model": fn, "desc": desc})
    for t in TOOLS:
        m, disp = build_tool(t["key"])
        png = tool_texture(t["key"], random.Random(t["key"] + "t"))
        json.dump(m.dump(png, disp), open(os.path.join(MODELS, t["model"]), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
        items.append(t)
    # записи, которые этот скрипт не делает (напр. оружие TACZ из tools/geo_to_bbmodel.py), — сохранить как есть
    gen = {i["key"] for i in items}
    try:
        old = json.load(open(os.path.join(OUT, "items.json"), encoding="utf-8"))["items"]
    except (OSError, ValueError, KeyError):
        old = []
    items += [i for i in old if i.get("key") not in gen]
    assert len({i["id"] for i in items}) == len(items)
    keys = {i["key"] for i in items}
    assert all(v in keys for v in ORES.values())
    json.dump({"items": items, "ores": {str(k): v for k, v in sorted(ORES.items())}},
              open(os.path.join(OUT, "items.json"), "w", encoding="utf-8", newline="\n"), ensure_ascii=False, indent=1)
    print("предметов %d, руд %d, моделей %d" % (len(items), len(ORES), len(items)))
    if "--preview" in sys.argv:
        preview(sys.argv[sys.argv.index("--preview") + 1], items)


def preview(out, items):
    sys.path.insert(0, os.path.join(ROOT, "tools"))
    from bbmodel_to_blocks import convert
    from PIL import ImageDraw
    cell, cols = 160, 7
    rows = (len(items) + cols - 1) // cols
    sheet = Image.new("RGB", (cols * cell, rows * cell), (60, 64, 72))
    d = ImageDraw.Draw(sheet)
    for n, it in enumerate(items):
        quads, texs, lo, hi = convert(os.path.join(MODELS, it["model"]))  # проверка конвертером
        tex = Image.open(io.BytesIO(texs[0])).convert("RGB")
        c = [(lo[i] + hi[i]) / 2 for i in range(3)]
        sz = max(hi[i] - lo[i] for i in range(3)) or 1
        yaw, pitch = math.radians(180 - 35), math.radians(25)
        cx, cy = (n % cols) * cell + cell / 2, (n // cols) * cell + cell / 2
        polys = []
        for q in quads:
            pts, zs = [], 0
            for k in range(4):
                x, y, z = (q[1 + k * 5 + i] - c[i] for i in range(3))
                x, z = x * math.cos(yaw) - z * math.sin(yaw), x * math.sin(yaw) + z * math.cos(yaw)
                y, z = y * math.cos(pitch) - z * math.sin(pitch), y * math.sin(pitch) + z * math.cos(pitch)
                s = cell * 0.8 / sz
                pts.append((cx + x * s, cy - y * s))
                zs += z
            u = sum(q[4 + k * 5] for k in range(4)) / 4
            v = sum(q[5 + k * 5] for k in range(4)) / 4
            col = tex.getpixel((min(15, int(u * 16)), min(15, int(v * 16))))
            light = 0.6 + 0.4 * max(0, q[22])
            polys.append((zs, pts, tuple(int(a * light) for a in col)))
        for zs, pts, col in sorted(polys, key=lambda p: -p[0]):
            d.polygon(pts, fill=col, outline=(20, 20, 20))
        d.text((n % cols * cell + 4, n // cols * cell + 2), it["key"], fill=(255, 255, 255))
    sheet.save(out)
    print("превью", out)


if __name__ == "__main__":
    main()
