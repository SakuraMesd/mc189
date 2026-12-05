"""Текстуры 16×16 космических блоков в стиле новых версий (1.14+): порода из угловатых кусков (ячейки Вороного)
с тёмными швами и светом сверху-слева, руды — самородки с обводкой, тенью и бликом. Свои, не из Minecraft.
python make_space_blocks.py <папка res> <превью.png>
Блоки регистрирует загрузчик (Blocks.java) с id 200..216, имена minecraft:mc189_*."""
import json, math, os, random, sys

# ВНИМАНИЕ (5 дек): скрипт переписывает loader/res/mc189_blocks.txt целиком (только блоки 200–216) и стёр бы все
# остальные свои блоки, на id которых стоят миры. Запуск — только с --force и только если понимаешь, что делаешь.
if "--force" not in sys.argv:
    sys.exit("make_space_blocks.py: переписал бы mc189_blocks.txt целиком — отказ (нужен --force)")
from PIL import Image, ImageDraw, ImageFont

RES, PREVIEW = sys.argv[1], sys.argv[2]
N = 16

# палитры: от тёмного к светлому
BASALT = [(30, 32, 40), (42, 45, 55), (55, 58, 70), (68, 72, 86), (84, 89, 104)]
CARBON = [(22, 18, 17), (32, 26, 24), (43, 35, 31), (56, 46, 40), (70, 58, 50)]
ICE = [(58, 74, 98), (78, 98, 126), (100, 124, 154), (128, 154, 184), (176, 204, 228)]
CHARRED = [(16, 13, 14), (26, 21, 22), (36, 29, 30), (48, 39, 38), (60, 48, 46)]
METAL = [(70, 74, 82), (96, 101, 110), (124, 130, 140), (154, 160, 170), (196, 202, 210)]

# руда: обводка, тень, основной, светлый, блик
ORES = {
    "platinum": [(52, 58, 70), (120, 136, 156), (176, 192, 210), (214, 226, 238), (250, 252, 255)],
    "silver": [(48, 52, 60), (128, 134, 144), (182, 188, 198), (220, 226, 234), (255, 255, 255)],
    "iron": [(56, 36, 30), (150, 98, 74), (196, 140, 112), (226, 178, 150), (246, 214, 194)],
    "uranium": [(16, 60, 18), (40, 150, 40), (92, 220, 70), (160, 255, 120), (230, 255, 210)],
    "coal": [(8, 8, 10), (20, 20, 24), (34, 34, 40), (52, 52, 62), (96, 96, 112)],
    "brass": [(70, 50, 14), (168, 128, 42), (214, 176, 72), (240, 210, 116), (255, 244, 190)],
    "copper": [(62, 26, 14), (168, 80, 44), (218, 120, 72), (242, 162, 112), (128, 222, 196)],
    "gold": [(86, 56, 6), (196, 140, 20), (242, 196, 46), (255, 228, 104), (255, 250, 200)],
    "tungsten": [(30, 32, 38), (84, 90, 102), (126, 134, 148), (168, 178, 192), (226, 234, 244)],
    "cobalt": [(12, 22, 70), (30, 60, 170), (52, 104, 232), (110, 160, 255), (196, 222, 255)],
    "flint": [(12, 13, 17), (46, 50, 60), (76, 82, 96), (116, 124, 140), (232, 238, 248)],
}

# id, имя, русское название, основа, руда, свечение, металл
BLOCKS = [
    (200, "mc189_asteroid_basalt", "Астероидный базальт", "basalt", None, 0, False),
    (201, "mc189_asteroid_carbon", "Углистый астероид", "carbon", None, 0, False),
    (202, "mc189_asteroid_ice", "Ледяной астероид", "ice", None, 0, False),
    (203, "mc189_meteorite_charred", "Обгоревший метеорит", "charred", None, 4, False),
    (204, "mc189_meteorite_iron", "Железо-никелевый метеорит", "ironnickel", None, 0, True),
    (205, "mc189_meteorite_pallasite", "Палласит", "pallasite", None, 0, True),
    (206, "mc189_platinum_ore", "Платиновая руда", "basalt", "platinum", 0, False),
    (207, "mc189_silver_ore", "Серебряная руда", "basalt", "silver", 0, False),
    (208, "mc189_iron_ore", "Космическая железная руда", "carbon", "iron", 0, False),
    (209, "mc189_uranium_ore", "Урановая руда", "basalt", "uranium", 7, False),
    (210, "mc189_coal_ore", "Космическая угольная руда", "ice", "coal", 0, False),
    (211, "mc189_brass_ore", "Латунная руда", "carbon", "brass", 0, False),
    (212, "mc189_copper_ore", "Медная руда", "basalt", "copper", 0, False),
    (213, "mc189_gold_ore", "Космическая золотая руда", "carbon", "gold", 0, False),
    (214, "mc189_tungsten_ore", "Вольфрамовая руда", "carbon", "tungsten", 0, False),
    (215, "mc189_cobalt_ore", "Кобальтовая руда", "basalt", "cobalt", 0, False),
    (216, "mc189_flint_ore", "Кремнёвая порода", "carbon", "flint", 0, False),
]


def wrap(d):
    return (d + N / 2) % N - N / 2


def voronoi(rnd, count):
    """Ячейки Вороного, бесшовные по краям: номер ближайшей точки и разница расстояний (для швов)."""
    pts = [(rnd.uniform(0, N), rnd.uniform(0, N)) for _ in range(count)]
    cell, edge = [[0] * N for _ in range(N)], [[0.0] * N for _ in range(N)]
    for y in range(N):
        for x in range(N):
            ds = sorted((math.hypot(wrap(x + 0.5 - px), wrap(y + 0.5 - py)), i) for i, (px, py) in enumerate(pts))
            cell[y][x], edge[y][x] = ds[0][1], ds[1][0] - ds[0][0]
    return pts, cell, edge


def chunks(pal, seed, count, seam=0.9, light_dir=(-1, -1)):
    """Порода «кусками»: у каждого куска свой тон, свет сверху-слева внутри куска, тёмные швы."""
    rnd = random.Random(seed)
    pts, cell, edge = voronoi(rnd, count)
    tone = [rnd.choice([1, 2, 2, 3, 3]) for _ in pts]
    px = [[pal[0]] * N for _ in range(N)]
    for y in range(N):
        for x in range(N):
            i = cell[y][x]
            t = tone[i]
            cx, cy = pts[i]
            # свет: сторона куска к свету — светлее, противоположная — темнее
            lx, ly = wrap(x + 0.5 - cx), wrap(y + 0.5 - cy)
            k = (lx * light_dir[0] + ly * light_dir[1]) / 3.0
            t = t + (1 if k > 0.55 else -1 if k < -0.75 else 0)
            if edge[y][x] < seam:
                t = 0  # шов
            elif edge[y][x] < seam + 0.6 and k < 0:
                t = max(0, t - 1)  # тень у шва
            px[y][x] = pal[max(0, min(len(pal) - 1, t))]
    return px, cell, edge


def base(kind, seed):
    rnd = random.Random(seed)
    if kind == "basalt":
        px, _, _ = chunks(BASALT, seed, 7)
        for _ in range(5):  # редкие поры
            x, y = rnd.randrange(N), rnd.randrange(N)
            if px[y][x] != BASALT[0]:
                px[y][x] = BASALT[0]
        return px
    if kind == "carbon":
        px, _, _ = chunks(CARBON, seed, 9, seam=0.7)
        for _ in range(6):  # блёстки хондр
            x, y = rnd.randrange(N), rnd.randrange(N)
            px[y][x] = (154, 138, 112) if rnd.random() < 0.5 else (108, 96, 80)
        return px
    if kind == "ice":
        px, cell, edge = chunks(ICE, seed, 6, seam=0.6)
        for y in range(N):  # иней по верхним кромкам граней
            for x in range(N):
                if edge[y][x] < 0.6 and edge[(y + 1) % N][x] >= 0.6:
                    px[(y + 1) % N][x] = ICE[4]
        return px
    if kind == "charred":
        px, cell, edge = chunks(CHARRED, seed, 6, seam=0.5)
        rndc = random.Random(seed + 5)
        hot = rndc.sample(range(6), 3)  # светятся только швы у половины кусков — тонкие трещины
        for y in range(N):
            for x in range(N):
                e = edge[y][x]
                if e < 0.5 and cell[y][x] in hot:
                    px[y][x] = (255, 196, 80) if e < 0.22 else (226, 104, 30)
                elif e < 0.9 and cell[y][x] in hot:
                    px[y][x] = (96, 34, 18)
        return px
    if kind == "ironnickel":
        # гладкий металл: мягкий диагональный перелив + чистые пластины Видманштеттена
        px = [[METAL[2]] * N for _ in range(N)]
        for y in range(N):
            for x in range(N):
                g = 2 + (1 if (x + y) % 16 < 4 else 0) - (1 if (x + y) % 16 >= 12 else 0)
                if (x - y) % 8 == 0:
                    g = 3   # светлая пластина
                elif (x - y) % 8 == 1:
                    g = 1   # тень пластины
                elif (x + 2 * y) % 11 == 0 and (x - y) % 8 not in (0, 1):
                    g -= 1  # вторая система, тонкая
                px[y][x] = METAL[max(0, min(4, g))]
        for x, y in ((2, 3), (3, 3), (10, 11)):
            px[y][x] = METAL[4]
        return px
    if kind == "pallasite":
        px, cell, edge = chunks(METAL, seed, 6, seam=0.8)
        rndg = random.Random(seed + 1)
        gem = [(42, 70, 14), (110, 150, 24), (164, 204, 48), (210, 236, 110), (248, 255, 200)]
        for _ in range(5):  # кристаллы оливина
            cx, cy = rndg.randrange(N), rndg.randrange(N)
            shape = [(0, 0), (1, 0), (0, 1), (1, 1), (-1, 0), (0, -1)][: rndg.randrange(4, 7)]
            for dx, dy in shape:
                px[(cy + dy) % N][(cx + dx) % N] = gem[2]
            for dx, dy in shape:
                x, y = (cx + dx) % N, (cy + dy) % N
                if ((dx + 1, dy) not in shape) and ((dx, dy + 1) not in shape):
                    px[y][x] = gem[1]
            px[(cy - 1) % N if (0, -1) in shape else cy % N][cx % N] = gem[4]
            px[(cy + 1) % N][(cx + 1) % N] = gem[0] if (1, 1) not in shape else gem[1]
        return px
    raise ValueError(kind)


def ore(px, pal, seed):
    """Самородки 1.17+: обводка, основной цвет, тень снизу-справа, светлая грань и блик сверху-слева."""
    rnd = random.Random(seed)
    outline, dark, mid, light, spec = pal
    taken = set()
    placed = 0
    for _ in range(60):
        if placed >= 4:
            break
        cx, cy = rnd.randrange(2, N - 2), rnd.randrange(2, N - 2)
        size = rnd.choice([4, 5, 6, 6, 7])
        cells = [(cx, cy)]
        while len(cells) < size:
            x, y = rnd.choice(cells)
            dx, dy = rnd.choice([(1, 0), (-1, 0), (0, 1), (0, -1), (1, 1)])
            p = (x + dx, y + dy)
            if 1 <= p[0] < N - 1 and 1 <= p[1] < N - 1 and p not in cells:
                cells.append(p)
        ring = {(x + dx, y + dy) for x, y in cells for dx in (-1, 0, 1) for dy in (-1, 0, 1)}
        if ring & taken:
            continue
        taken |= ring
        placed += 1
        cs = set(cells)
        for x, y in cells:  # обводка — только по сторонам, не углам
            for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                q = (x + dx, y + dy)
                if q not in cs and 0 <= q[0] < N and 0 <= q[1] < N:
                    px[q[1]][q[0]] = outline
        for x, y in cells:
            r, d, l, u = (x + 1, y) in cs, (x, y + 1) in cs, (x - 1, y) in cs, (x, y - 1) in cs
            if not l and not u:
                c = light
            elif not r and not d:
                c = dark
            elif not r or not d:
                c = dark if rnd.random() < 0.5 else mid
            else:
                c = mid
            px[y][x] = c
        top = min(cells, key=lambda p: (p[1], p[0]))
        px[top[1]][top[0]] = spec  # блик
    return px


def save(px, path):
    img = Image.new("RGBA", (N, N))
    for y in range(N):
        for x in range(N):
            img.putpixel((x, y), tuple(px[y][x]) + (255,))
    img.save(path)
    return img


tex = os.path.join(RES, "assets/minecraft/textures/blocks")
bs = os.path.join(RES, "assets/minecraft/blockstates")
mb = os.path.join(RES, "assets/minecraft/models/block")
mi = os.path.join(RES, "assets/minecraft/models/item")
for d in (tex, bs, mb, mi):
    os.makedirs(d, exist_ok=True)

imgs = []
for bid, name, ru, kind, ore_name, light, metal in BLOCKS:
    px = base(kind, bid * 7 + 3)
    if ore_name:
        px = ore(px, ORES[ore_name], bid * 13)
    imgs.append((save(px, os.path.join(tex, name + ".png")), ru))
    json.dump({"variants": {"normal": {"model": name}}}, open(os.path.join(bs, name + ".json"), "w"))
    json.dump({"parent": "block/cube_all", "textures": {"all": "blocks/" + name}}, open(os.path.join(mb, name + ".json"), "w"))
    json.dump({"parent": "block/" + name, "display": {"thirdperson": {"rotation": [10, -45, 170], "translation": [0, 1.5, -2.75],
                                                                       "scale": [0.375, 0.375, 0.375]}}}, open(os.path.join(mi, name + ".json"), "w"))

with open(os.path.join(RES, "mc189_blocks.txt"), "w", encoding="utf-8") as f:
    for bid, name, ru, kind, ore_name, light, metal in BLOCKS:
        f.write(f"{bid};{name};{ru};{light};{int(metal)}\n")


def iso(img, s=8):
    """Блок в изометрии (как в инвентаре): верх светлее, левая грань средняя, правая темнее."""
    big = img.resize((N * s, N * s), Image.NEAREST).convert("RGBA")
    w = N * s
    out = Image.new("RGBA", (int(w * 1.75), int(w * 2.0)), (0, 0, 0, 0))
    def shade(im, k):
        px = im.load()
        im2 = im.copy(); p2 = im2.load()
        for y in range(im.size[1]):
            for x in range(im.size[0]):
                r, g, b, a = px[x, y]
                p2[x, y] = (int(r * k), int(g * k), int(b * k), a)
        return im2
    top = shade(big, 1.0).transform((int(w * 1.75), int(w)), Image.AFFINE,
                                   (0.5 / 0.875 * 1, 1 / 0.875 * 0.5 * 2 - 0, -w * 0.5 / 0.875 * 1 + 0, -0.5 / 0.875, 1 / 0.875, w * 0.5 / 0.875 * 0.5 * 2 - w * 0.5), Image.NEAREST)
    return big  # изометрия в PIL громоздка — оставляем плоский вид


font = ImageFont.truetype("C:/Windows/Fonts/segoeui.ttf", 18)
cell, cols = 3 * N * 6, 6
rows = (len(imgs) + cols - 1) // cols
sheet = Image.new("RGB", (cols * (cell + 16) + 16, rows * (cell + 44) + 16), (12, 14, 22))
dr = ImageDraw.Draw(sheet)
for i, (img, ru) in enumerate(imgs):
    big = img.resize((N * 6, N * 6), Image.NEAREST)
    x0, y0 = 16 + (i % cols) * (cell + 16), 16 + (i // cols) * (cell + 44)
    for ty in range(3):
        for tx in range(3):
            sheet.paste(big, (x0 + tx * N * 6, y0 + ty * N * 6))
    dr.text((x0, y0 + cell + 6), ru, fill=(210, 220, 235), font=font)
sheet.save(PREVIEW)
print(f"блоков {len(BLOCKS)}, превью {PREVIEW}")
