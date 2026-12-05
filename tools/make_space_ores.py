"""Руды, материалы и растения планет v2 (docs/PLANETS-V2.md §3): 15 своих блоков, текстуры 16×16 процедурно.
Руда = порода своей планеты + вкрапления цвета металла; кристаллы — с гранями; растения — силуэт с прозрачностью.
python tools/make_space_ores.py [папка res] [превью.png]
  по умолчанию loader/res и docs/space-ores-preview.png (пути от корня репо).
Пишет текстуры, blockstates, модели блока и предмета; строки в loader/res/mc189_blocks.txt ДОПИСЫВАЕТ в конец
(только тех блоков, которых там ещё нет по имени; id — следующие свободные; существующие строки не трогает)."""
import json, math, os, random, sys
from PIL import Image, ImageDraw, ImageFont

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8")

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "loader", "res")
PREVIEW = sys.argv[2] if len(sys.argv) > 2 else os.path.join(ROOT, "docs", "space-ores-preview.png")
N = 16
T = (0, 0, 0, 0)  # прозрачный пиксель

# имя, русское название, свечение, металл(0/1), вид, слой, материал — порядок = порядок id
BLOCKS = [
    ("mc189_titanium_ore", "Титановая руда", 0, 0, "cube", "solid", "rock"),
    ("mc189_solar_quartz_ore", "Солнечный кварц", 7, 0, "cube", "solid", "rock"),
    ("mc189_cryo_ice", "Криолёд", 0, 0, "cube", "translucent", "rock"),
    ("mc189_obsidian_shale", "Обсидиановый сланец", 0, 0, "cube", "solid", "rock"),
    ("mc189_plasma_crystal_ore", "Плазменные кристаллы", 9, 0, "cube", "solid", "rock"),
    ("mc189_rare_earth_ore", "Редкоземельная руда", 0, 0, "cube", "solid", "rock"),
    ("mc189_nickel_ore", "Никелевая руда", 0, 0, "cube", "solid", "rock"),
    ("mc189_ai_scrap", "Лом техники", 0, 1, "cube", "solid", "metal"),
    ("mc189_nanochip_node", "Узел наночипов", 5, 1, "cube", "solid", "metal"),
    ("mc189_ai_core", "Ядро ИИ", 12, 1, "cube", "solid", "metal"),
    ("mc189_ai_plating", "Обшивка ИИ", 0, 1, "cube", "solid", "metal"),
    ("mc189_ai_conduit", "Кабель-канал ИИ", 10, 1, "cube", "solid", "metal"),
    ("mc189_biomass", "Биомасса", 0, 0, "plant", "cutout", "plant"),
    ("mc189_healing_herb", "Лечебная трава", 0, 0, "plant", "cutout", "plant"),
    ("mc189_toxic_mushroom", "Ядовитый гриб", 4, 0, "plant", "cutout", "plant"),
]

# породы планет: от тёмного к светлому
SANDSTONE = [(150, 118, 72), (180, 148, 96), (204, 176, 120), (222, 198, 144), (238, 220, 172)]  # пустынная
BASALT = [(30, 32, 40), (42, 45, 55), (55, 58, 70), (68, 72, 86), (84, 89, 104)]  # астероиды (как в make_space_blocks)
VOLCANIC = [(22, 16, 18), (36, 26, 28), (50, 36, 36), (66, 46, 44), (84, 58, 54)]  # вулканическая
TUFF = [(66, 72, 60), (86, 94, 78), (106, 114, 96), (126, 134, 112), (150, 158, 132)]  # кислотная
STEEL = [(30, 34, 44), (52, 58, 72), (78, 86, 102), (108, 118, 136), (150, 160, 178)]  # ИИ


def wrap(d):
    return (d + N / 2) % N - N / 2


def blank(c=T):
    return [[c] * N for _ in range(N)]


def voronoi(rnd, count):
    """Ячейки Вороного, бесшовные по краям: номер ближайшей точки и разница расстояний (для швов)."""
    pts = [(rnd.uniform(0, N), rnd.uniform(0, N)) for _ in range(count)]
    cell, edge = [[0] * N for _ in range(N)], [[0.0] * N for _ in range(N)]
    for y in range(N):
        for x in range(N):
            ds = sorted((math.hypot(wrap(x + 0.5 - px), wrap(y + 0.5 - py)), i) for i, (px, py) in enumerate(pts))
            cell[y][x], edge[y][x] = ds[0][1], ds[1][0] - ds[0][0]
    return pts, cell, edge


def chunks(pal, seed, count, seam=0.9):
    """Порода «кусками»: у каждого куска свой тон, свет сверху-слева, тёмные швы."""
    rnd = random.Random(seed)
    pts, cell, edge = voronoi(rnd, count)
    tone = [rnd.choice([1, 2, 2, 3, 3]) for _ in pts]
    px = blank()
    for y in range(N):
        for x in range(N):
            i = cell[y][x]
            cx, cy = pts[i]
            k = (-wrap(x + 0.5 - cx) - wrap(y + 0.5 - cy)) / 3.0
            t = tone[i] + (1 if k > 0.55 else -1 if k < -0.75 else 0)
            if edge[y][x] < seam:
                t = 0
            elif edge[y][x] < seam + 0.6 and k < 0:
                t = max(0, t - 1)
            px[y][x] = pal[max(0, min(len(pal) - 1, t))]
    return px


def sandstone(seed):
    """Песчаник: горизонтальные слои с волнистыми границами и зерном."""
    rnd = random.Random(seed)
    px = blank()
    bands = [2, 3, 2, 3, 2, 1, 3, 2]
    for y in range(N):
        for x in range(N):
            yy = (y + (1 if (x // 4 + seed) % 3 == 0 else 0)) % N
            t = bands[yy // 2]
            if yy % 4 == 3:
                t -= 1  # тонкая тёмная прослойка
            r = rnd.random()
            t += 1 if r < 0.12 else -1 if r < 0.22 else 0
            px[y][x] = SANDSTONE[max(0, min(4, t))]
    return px


def tuff(seed):
    """Туф: пористая зеленовато-серая порода."""
    px = chunks(TUFF, seed, 8, seam=0.6)
    rnd = random.Random(seed + 9)
    for _ in range(14):
        x, y = rnd.randrange(N), rnd.randrange(N)
        px[y][x] = TUFF[0]
    return px


def nuggets(px, pal, seed, count=4, sizes=(4, 5, 6, 6, 7)):
    """Самородки: обводка, основной цвет, тень снизу-справа, светлая грань и блик сверху-слева."""
    rnd = random.Random(seed)
    outline, dark, mid, light, spec = pal
    taken, placed = set(), 0
    for _ in range(80):
        if placed >= count:
            break
        cx, cy = rnd.randrange(2, N - 2), rnd.randrange(2, N - 2)
        size = rnd.choice(sizes)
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
        for x, y in cells:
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
        px[top[1]][top[0]] = spec
    return px


def crystal(px, x0, y0, h, w, pal, lean=0):
    """Кристалл-призма остриём вверх: левая грань светлая, правая тёмная, ребро-блик, тёмная обводка.
    pal: обводка, тёмная грань, светлая грань, блик."""
    outline, darkf, lightf, spec = pal
    cells = {}
    for i in range(h):
        y = y0 - i
        half = w if i < h - 2 else max(0, w - (i - (h - 3)))
        cx = x0 + (lean * i) // h
        for dx in range(-half, half + 1):
            cells[(cx + dx, y)] = dx
    for (x, y), dx in cells.items():  # обводка
        for ox, oy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            q = (x + ox, y + oy)
            if q not in cells and 0 <= q[0] < N and 0 <= q[1] < N:
                px[q[1]][q[0]] = outline
    for (x, y), dx in cells.items():
        if 0 <= x < N and 0 <= y < N:
            px[y][x] = spec if dx == 0 else lightf if dx < 0 else darkf
    return px


def plates(seed):
    """Обшивка ИИ: 4 панели 8×8 со швами, фаской и заклёпками."""
    px = blank()
    for y in range(N):
        for x in range(N):
            lx, ly = x % 8, y % 8
            if lx == 7 or ly == 7:
                c = STEEL[0]  # шов
            elif lx == 0 or ly == 0:
                c = STEEL[4] if lx == 0 and ly == 0 else STEEL[3]  # фаска к свету
            elif lx == 6 or ly == 6:
                c = STEEL[1]
            else:
                c = STEEL[2]
            px[y][x] = c
    for x, y in ((1, 1), (5, 1), (1, 5), (5, 5)):  # заклёпки — одна на панель по углам
        for ox in (0, 8):
            for oy in (0, 8):
                if (x + y + ox + oy + seed) % 3 == 0:
                    px[y + oy][x + ox] = STEEL[4]
                    px[y + oy + 1][x + ox + 1] = STEEL[1]
    # диагональная насечка на двух панелях
    for i in range(2, 6):
        px[8 + i][i] = STEEL[1]
        px[i][8 + i] = STEEL[1]
    return px


def make(name, seed):
    rnd = random.Random(seed)
    if name == "mc189_titanium_ore":
        px = sandstone(seed)
        return nuggets(px, [(60, 64, 76), (150, 160, 178), (196, 206, 222), (226, 234, 246), (255, 255, 255)], seed + 1)
    if name == "mc189_solar_quartz_ore":
        px = sandstone(seed)
        pal = [(122, 62, 8), (240, 150, 20), (255, 216, 72), (255, 252, 210)]
        crystal(px, 4, 13, 7, 1, pal, lean=-1)
        crystal(px, 7, 12, 9, 1, pal)
        crystal(px, 12, 14, 6, 1, pal, lean=1)
        crystal(px, 11, 5, 4, 1, pal)
        px[2][2] = (255, 236, 140)
        return px
    if name == "mc189_cryo_ice":
        # полупрозрачный голубой: крупные грани, трещины, иней — альфа 150..230
        pts, cell, edge = voronoi(rnd, 5)
        tone = [rnd.choice([0, 1, 1, 2]) for _ in pts]
        pal = [(110, 186, 236, 150), (140, 208, 246, 165), (176, 228, 252, 180), (226, 246, 255, 215)]
        px = blank()
        for y in range(N):
            for x in range(N):
                i = cell[y][x]
                cx, cy = pts[i]
                k = (-wrap(x + 0.5 - cx) - wrap(y + 0.5 - cy)) / 3.0
                t = tone[i] + (1 if k > 0.7 else 0)
                c = pal[t]
                if edge[y][x] < 0.45:
                    c = (232, 250, 255, 225)  # светлая трещина
                elif edge[y][x] < 0.9 and k < 0:
                    c = (84, 160, 222, 170)  # тень у трещины
                px[y][x] = c
        for x, y in ((3, 2), (4, 3), (11, 9), (12, 10), (13, 11)):  # блики
            px[y][x] = (255, 255, 255, 235)
        return px
    if name == "mc189_obsidian_shale":
        # тёмные косые пласты с фиолетовым отливом и стеклянными сколами
        pal = [(10, 6, 16), (20, 12, 30), (32, 20, 48), (48, 30, 72), (78, 52, 112)]
        px = blank()
        for y in range(N):
            for x in range(N):
                layer = (y * 2 + x // 3) % 16
                t = [1, 2, 2, 3, 1, 0, 2, 2, 3, 2, 1, 0, 2, 3, 2, 1][layer]
                if rnd.random() < 0.1:
                    t = max(0, t - 1)
                px[y][x] = pal[t]
        for x, y, l in ((2, 3, 3), (9, 6, 4), (5, 11, 3), (12, 13, 2)):  # сколы: блик + отлив
            for i in range(l):
                px[(y - i // 2) % N][(x + i) % N] = pal[4] if i else (170, 140, 220)
        return px
    if name == "mc189_plasma_crystal_ore":
        px = chunks(VOLCANIC, seed, 7)
        for y in range(N):  # раскалённые трещины у кристаллов
            for x in range(N):
                if px[y][x] == VOLCANIC[0] and rnd.random() < 0.35:
                    px[y][x] = (120, 30, 60)
        pal = [(60, 0, 50), (170, 30, 190), (240, 90, 255), (255, 220, 255)]
        crystal(px, 5, 13, 8, 1, pal, lean=-2)
        crystal(px, 10, 14, 10, 1, pal, lean=1)
        crystal(px, 13, 6, 4, 1, pal)
        crystal(px, 2, 5, 3, 0, pal)
        return px
    if name == "mc189_rare_earth_ore":
        px = tuff(seed)
        for pal, s in (
            ([(60, 16, 46), (176, 60, 140), (226, 110, 196), (250, 170, 230), (255, 236, 252)], 1),  # неодим-розовый
            ([(10, 50, 54), (30, 150, 150), (70, 210, 200), (150, 240, 230), (240, 255, 255)], 2),  # бирюзовый
            ([(60, 40, 8), (200, 150, 30), (240, 200, 70), (255, 230, 140), (255, 250, 220)], 3),  # церий-жёлтый
        ):
            nuggets(px, pal, seed * 7 + s, count=2, sizes=(2, 3, 3, 4))
        return px
    if name == "mc189_nickel_ore":
        px = chunks(BASALT, seed, 7)
        return nuggets(px, [(40, 48, 36), (140, 150, 116), (186, 196, 156), (218, 226, 192), (250, 255, 236)], seed + 1)
    if name == "mc189_ai_scrap":
        # навал обломков: пластины разного металла, ржавчина, провода
        cols = [(92, 98, 112), (120, 126, 140), (74, 78, 90), (150, 110, 70), (106, 116, 100)]
        pts, cell, edge = voronoi(rnd, 7)
        base = [rnd.choice(cols) for _ in pts]
        px = blank()
        for y in range(N):
            for x in range(N):
                c = base[cell[y][x]]
                if edge[y][x] < 0.7:
                    c = (18, 18, 22)
                elif edge[y][x] < 1.4:
                    c = tuple(min(255, v + 34) for v in c)  # загнутая кромка
                px[y][x] = c
        for _ in range(10):  # ржавчина
            x, y = rnd.randrange(N), rnd.randrange(N)
            px[y][x] = (140, 70, 30)
        for x in range(N):  # провода: красный и жёлтый
            y1 = 4 + int(2 * math.sin(x * 0.7))
            px[y1][x] = (196, 40, 40)
            y2 = 11 + int(1.5 * math.cos(x * 0.55 + 1))
            px[y2][x] = (220, 190, 40)
        return px
    if name == "mc189_nanochip_node":
        px = plates(seed)
        glow = (80, 255, 170)
        dim = (30, 140, 100)
        for x0, y0 in ((2, 2), (10, 3), (3, 10), (10, 10)):  # микросхемы с ножками
            for y in range(y0, y0 + 4):
                for x in range(x0, x0 + 4):
                    px[y][x] = (16, 18, 24)
            px[y0 + 1][x0 + 1] = glow
            px[y0 + 2][x0 + 2] = dim
            for i in range(4):
                if x0 - 1 >= 0:
                    px[y0 + i][x0 - 1] = (200, 180, 90) if i % 2 == 0 else px[y0 + i][x0 - 1]
                if x0 + 4 < N:
                    px[y0 + i][x0 + 4] = (200, 180, 90) if i % 2 == 0 else px[y0 + i][x0 + 4]
        for x in range(6, 10):  # светящиеся дорожки между чипами
            px[4][x] = glow
            px[12][x] = glow
        for y in range(6, 10):
            px[y][4] = glow
            px[y][12] = glow
        px[7][7] = px[8][8] = (220, 255, 240)
        return px
    if name == "mc189_ai_core":
        px = blank((22, 24, 32))
        for y in range(N):
            for x in range(N):
                if x in (0, 15) or y in (0, 15):
                    px[y][x] = STEEL[3] if x == 0 or y == 0 else STEEL[0]
                elif x in (1, 14) or y in (1, 14):
                    px[y][x] = STEEL[1]
        # кольцо и светящийся «глаз»
        for y in range(N):
            for x in range(N):
                d = math.hypot(x - 7.5, y - 7.5)
                if 5.2 < d < 6.3:
                    px[y][x] = STEEL[2]
                elif d <= 1.6:
                    px[y][x] = (255, 250, 220)
                elif d <= 3.0:
                    px[y][x] = (255, 170, 40)
                elif d <= 4.4:
                    px[y][x] = (220, 50, 20)
                elif d <= 5.2:
                    px[y][x] = (90, 16, 12)
        for x, y in ((7, 1), (8, 1), (1, 7), (1, 8), (14, 7), (14, 8), (7, 14), (8, 14)):  # вводы питания
            px[y][x] = (255, 120, 40)
        px[5][6] = (255, 255, 255)
        return px
    if name == "mc189_ai_plating":
        return plates(seed)
    if name == "mc189_ai_conduit":
        # тёмный корпус, через центр по обеим осям — светящиеся кабели (стыкуются с соседними блоками)
        px = blank((26, 30, 40))
        for y in range(N):
            for x in range(N):
                if (x + y) % 4 == 0:
                    px[y][x] = (34, 40, 52)
                if x in (0, 15) or y in (0, 15):
                    px[y][x] = (44, 50, 64)
        for i in range(N):
            for a in (6, 9):  # стенки канала
                px[a][i] = px[i][a] = (60, 70, 90)
            for a in (7, 8):
                px[a][i] = px[i][a] = (60, 230, 255) if a == 7 else (30, 170, 220)
        for y in range(6, 10):  # узел в центре
            for x in range(6, 10):
                px[y][x] = (200, 255, 255)
        px[6][6] = px[9][9] = px[6][9] = px[9][6] = (60, 230, 255)
        return px
    if name == "mc189_biomass":
        # сочный комок: пузыри-клетки зелёной массы с прожилками, низкий, по земле
        px = blank()
        out, d, m, l, s = (24, 60, 20, 255), (52, 120, 34, 255), (86, 170, 50, 255), (140, 214, 84, 255), (210, 250, 150, 255)
        blobs = [(4, 11, 3.6), (9, 10, 4.2), (13, 12, 2.8), (7, 6, 2.6), (11, 5, 2.0), (2, 14, 2.0)]
        mask = [[False] * N for _ in range(N)]
        shade = [[0.0] * N for _ in range(N)]
        for y in range(N):
            for x in range(N):
                for bx, by, r in blobs:
                    dd = math.hypot(x + 0.5 - bx, y + 0.5 - by)
                    if dd <= r:
                        mask[y][x] = True
                        shade[y][x] = max(shade[y][x], ((bx - x - 0.5) + (by - y - 0.5)) / r)
        for y in range(N):
            for x in range(N):
                if not mask[y][x]:
                    continue
                edge = any(not (0 <= x + ox < N and 0 <= y + oy < N and mask[y + oy][x + ox])
                           for ox, oy in ((1, 0), (-1, 0), (0, 1), (0, -1)))
                k = shade[y][x]
                px[y][x] = out if edge else l if k > 0.7 else d if k < -0.2 else m
        for x, y in ((8, 8), (3, 9), (6, 4), (12, 10), (10, 3)):  # блики пузырей
            if mask[y][x]:
                px[y][x] = s
        for x, y in ((9, 12), (10, 13), (5, 13), (12, 14)):  # тёмные прожилки
            if mask[y][x]:
                px[y][x] = out
        return px
    if name == "mc189_healing_herb":
        # пучок стеблей с парными листьями и розово-красными ягодами-цветками
        px = blank()
        stem, leafd, leaf, leafl = (60, 120, 40, 255), (40, 110, 50, 255), (70, 170, 70, 255), (130, 220, 110, 255)
        for sx, top, lean in ((4, 5, -1), (8, 2, 0), (12, 4, 1)):
            for y in range(top, N):
                x = sx + (lean if y < top + 4 else 0)
                px[y][x] = stem
                if (y - top) % 3 == 1 and y < N - 1:  # парные листья
                    for dx, c in ((-1, leaf), (-2, leafd), (1, leaf), (2, leafl)):
                        if 0 <= x + dx < N:
                            px[y][x + dx] = c
                    if 0 <= x - 2 < N and y + 1 < N:
                        px[y + 1][x - 2] = leafd
            fx = sx + lean
            for dx, dy, c in ((0, -1, (255, 120, 150, 255)), (-1, 0, (220, 40, 70, 255)), (1, 0, (220, 40, 70, 255)),
                              (0, 0, (255, 240, 200, 255)), (0, 1, (170, 20, 50, 255))):
                if 0 <= fx + dx < N and 0 <= top + dy < N:
                    px[top + dy][fx + dx] = c
        return px
    if name == "mc189_toxic_mushroom":
        # ядовито-лаймовая светящаяся шляпка с фиолетовыми пятнами, бледная ножка
        px = blank()
        for y in range(8, N):  # ножка
            for x in (7, 8):
                px[y][x] = (210, 220, 190, 255) if x == 7 else (160, 170, 150, 255)
        px[11][6] = px[13][9] = (120, 200, 60, 255)  # капли
        px[12][6] = (180, 255, 90, 255)
        cap = {}
        for y in range(2, 9):
            w = [2, 4, 5, 6, 6, 7, 7][y - 2]
            for x in range(8 - w, 8 + w):
                cap[(x, y)] = True
        for (x, y) in cap:
            edge = (x - 1, y) not in cap or (x + 1, y) not in cap or (x, y - 1) not in cap
            c = (40, 90, 10, 255) if edge else (150, 240, 40, 255) if y < 5 else (110, 200, 30, 255)
            if y == 8:
                c = (60, 110, 20, 255)  # испод шляпки
            px[y][x] = c
        for x, y in ((5, 4), (6, 4), (10, 3), (9, 6), (4, 6), (12, 6)):  # пятна
            px[y][x] = (130, 40, 170, 255)
        px[3][6] = px[2][7] = (230, 255, 170, 255)  # блик
        return px
    raise KeyError(name)


def to_img(px):
    img = Image.new("RGBA", (N, N))
    for y in range(N):
        for x in range(N):
            c = px[y][x]
            img.putpixel((x, y), tuple(c) if len(c) == 4 else tuple(c) + (255,))
    return img


tex = os.path.join(RES, "assets/minecraft/textures/blocks")
bs = os.path.join(RES, "assets/minecraft/blockstates")
mb = os.path.join(RES, "assets/minecraft/models/block")
mi = os.path.join(RES, "assets/minecraft/models/item")
for d in (tex, bs, mb, mi):
    os.makedirs(d, exist_ok=True)


def dump(obj, path):
    with open(path, "w", encoding="utf-8") as f:
        json.dump(obj, f)


imgs = []
for i, (name, ru, light, metal, kind, layer, mat) in enumerate(BLOCKS):
    img = to_img(make(name, 1000 + i * 37))
    img.save(os.path.join(tex, name + ".png"))
    imgs.append((img, ru))
    dump({"variants": {"normal": {"model": name}}}, os.path.join(bs, name + ".json"))
    if kind == "plant":
        # крест без оттенка; предмет — плоская картинка, как у прочих растений
        dump({"parent": "block/m/cross", "textures": {"cross": "blocks/" + name}}, os.path.join(mb, name + ".json"))
        dump({"parent": "builtin/generated", "textures": {"layer0": "blocks/" + name},
              "display": {"thirdperson": {"rotation": [-90, 0, 0], "translation": [0, 1, -3], "scale": [0.55, 0.55, 0.55]},
                          "firstperson": {"rotation": [0, -135, 25], "translation": [0, 4, 2], "scale": [1.7, 1.7, 1.7]}}},
             os.path.join(mi, name + ".json"))
    else:
        dump({"parent": "block/cube_all", "textures": {"all": "blocks/" + name}}, os.path.join(mb, name + ".json"))
        dump({"parent": "block/" + name, "display": {"thirdperson": {"rotation": [10, -45, 170], "translation": [0, 1.5, -2.75],
                                                                     "scale": [0.375, 0.375, 0.375]}}},
             os.path.join(mi, name + ".json"))

# список блоков: только дописать недостающие в конец, id — следующие свободные
lst = os.path.join(RES, "mc189_blocks.txt")
with open(lst, encoding="utf-8") as f:
    text = f.read()
have = {}
for line in text.splitlines():
    p = line.strip().split(";")
    if len(p) >= 2 and p[0].isdigit():
        have[p[1]] = int(p[0])
next_id = max(have.values()) + 1
added = []
for name, ru, light, metal, kind, layer, mat in BLOCKS:
    if name in have:
        continue
    added.append(f"{next_id};{name};{ru};{light};{metal};{kind};{layer};;{mat}")
    have[name] = next_id
    next_id += 1
if added:
    with open(lst, "a", encoding="utf-8", newline="\n") as f:
        if text and not text.endswith("\n"):
            f.write("\n")
        f.write("\n".join(added) + "\n")
print(f"дописано строк: {len(added)}; id: " + ", ".join(f"{n}={have[n]}" for n, *_ in BLOCKS))

# превью: каждая текстура ×8 (прозрачные — на шахматке), под ней 3×3 плитка ×2 для проверки стыков, подпись
S, cols = 8, 5
font = ImageFont.truetype("C:/Windows/Fonts/segoeui.ttf", 15)
cw, ch = N * S + 16 + N * 3 * 2, N * S + 40
rows = (len(imgs) + cols - 1) // cols
sheet = Image.new("RGB", (cols * (cw + 14) + 14, rows * (ch + 14) + 14), (12, 14, 22))
dr = ImageDraw.Draw(sheet)


def checker(w, h, s):
    c = Image.new("RGBA", (w, h))
    p = c.load()
    for y in range(h):
        for x in range(w):
            p[x, y] = (70, 74, 84, 255) if (x // s + y // s) % 2 else (110, 116, 128, 255)
    return c


for i, (img, ru) in enumerate(imgs):
    x0, y0 = 14 + (i % cols) * (cw + 14), 14 + (i // cols) * (ch + 14)
    big = img.resize((N * S, N * S), Image.NEAREST)
    bg = checker(N * S, N * S, S * 2)
    bg.alpha_composite(big)
    sheet.paste(bg.convert("RGB"), (x0, y0))
    tile = Image.new("RGBA", (N * 3, N * 3))
    for ty in range(3):
        for tx in range(3):
            tile.paste(img, (tx * N, ty * N))
    tile = tile.resize((N * 3 * 2, N * 3 * 2), Image.NEAREST)
    bg2 = checker(tile.size[0], tile.size[1], 4)
    bg2.alpha_composite(tile)
    sheet.paste(bg2.convert("RGB"), (x0 + N * S + 16, y0))
    dr.text((x0, y0 + N * S + 8), ru, fill=(210, 220, 235), font=font)
os.makedirs(os.path.dirname(PREVIEW), exist_ok=True)
sheet.save(PREVIEW)
print(f"превью {PREVIEW}")
