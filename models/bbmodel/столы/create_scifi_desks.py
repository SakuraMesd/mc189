"""Два sci-fi стола в стиле «тёмный потёртый металл с косыми усилениями» (свои модели, не копия набора).

«Пульт управления» — монитор с графиками, клавиатура, бумаги, кнопки, рычаг; спереди вентиляция, знак, ниша.
«Терминал» — два монитора-коробки, наклонная приборная панель, бумаги; спереди стойка с огоньками, знак, ящик.
Блоки java_block 2×1 блока (X −8…24, Z 0…16), 16 px на блок. Лицо — север (−Z).
Запуск: python create_scifi_desks.py
"""
import base64, io, json, math, os, random, uuid
import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
D = 1


def hx(h):
    h = h.lstrip('#'); return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))

M = [hx(c) for c in ('#232529', '#303338', '#3d4046', '#4b4f56', '#5c6168', '#727780', '#8c929a')]
SCR = hx('#121417')
CYAN, YEL, RED, GRN, ORG, BLU = hx('#3fb7cb'), hx('#e6c03b'), hx('#cf4a3e'), hx('#5cb84a'), hx('#e08a2b'), hx('#4b78c8')
PAPER = [hx(c) for c in ('#8f8570', '#c9bc9c', '#e6dbbf', '#f3ecd8')]
WOOD = hx('#7a3b2e')


# ---------------- рисование ----------------
class Canvas:
    def __init__(self, w, h, c=M[2]):
        self.w, self.h = w, h
        self.a = np.zeros((h, w, 4), np.uint8); self.a[:] = c + (255,)

    def p(self, x, y, c):
        x, y = int(x), int(y)
        if 0 <= x < self.w and 0 <= y < self.h: self.a[y, x] = c[:3] + (255,)

    def rect(self, x0, y0, x1, y1, c):
        for y in range(int(y0), int(y1) + 1):
            for x in range(int(x0), int(x1) + 1): self.p(x, y, c)

    def line(self, x0, y0, x1, y1, c):
        n = int(max(abs(x1 - x0), abs(y1 - y0))) + 1
        for i in range(n):
            t = i / max(1, n - 1); self.p(round(x0 + (x1 - x0) * t), round(y0 + (y1 - y0) * t), c)


def metal(w, h, seed=1, base=2):
    """Тёмный металл: лёгкие царапины, светлая кромка сверху/слева, тень снизу/справа."""
    c = Canvas(w, h, M[base]); r = random.Random(seed)
    for _ in range(w * h // 9):
        x, y = r.randrange(w), r.randrange(h); c.p(x, y, M[base + r.choice((-1, 1))])
    if w > 2 and h > 2:
        c.rect(0, 0, w - 1, 0, M[base + 2]); c.rect(0, 0, 0, h - 1, M[base + 1])
        c.rect(0, h - 1, w - 1, h - 1, M[base - 2]); c.rect(w - 1, 0, w - 1, h - 1, M[base - 1])
    return c


def xplate(c, x0, y0, x1, y1, seed=3):
    """Утопленная панель с косыми усилениями: тёмная рамка, светлые диагонали, заклёпки в углах."""
    c.rect(x0, y0, x1, y1, M[2])
    c.rect(x0, y0, x1, y0, M[0]); c.rect(x0, y0, x0, y1, M[0])
    c.rect(x0, y1, x1, y1, M[4]); c.rect(x1, y0, x1, y1, M[3])
    c.line(x0 + 1, y0 + 1, x1 - 1, y1 - 1, M[4]); c.line(x0 + 1, y1 - 1, x1 - 1, y0 + 1, M[4])
    c.line(x0 + 2, y0 + 1, x1 - 1, y1 - 2, M[1]); c.line(x0 + 2, y1 - 1, x1 - 1, y0 + 2, M[1])
    for x, y in ((x0 + 1, y0 + 1), (x1 - 1, y0 + 1), (x0 + 1, y1 - 1), (x1 - 1, y1 - 1)): c.p(x, y, M[6])


def hazard(c, x, y):
    """Жёлтый треугольник со знаком «!» (5×4)."""
    for k, (a, b) in enumerate(((2, 2), (1, 3), (1, 3), (0, 4))):
        c.rect(x + a, y + k, x + b, y + k, YEL)
    c.p(x + 2, y + 1, M[0]); c.p(x + 2, y + 3, M[0])


def chip(c, x, y):
    """Оранжевый знак из двух квадратов (5×5)."""
    c.rect(x, y, x + 3, y + 3, ORG); c.rect(x + 1, y + 1, x + 4, y + 4, ORG)
    c.rect(x + 1, y + 1, x + 2, y + 2, hx('#a85e17')); c.p(x + 4, y, M[1])


def paper(w, h, seed=7, lines=True):
    c = Canvas(w, h, PAPER[2]); r = random.Random(seed)
    if lines and h >= 3 and w >= 3:
        for y in range(1, h - 1, 2):
            L = r.randint(max(1, w // 3), w - 2); c.rect(1, y, L, y, PAPER[0])
    c.rect(0, h - 1, w - 1, h - 1, PAPER[1])
    return c


def stack_side(w, h, seed=9):
    c = Canvas(w, h, PAPER[2])
    for y in range(h):
        if y % 2: c.rect(0, y, w - 1, y, PAPER[1])
    return c

# ---- особые грани ----

def body_front_console(w, h):
    c = metal(w, h, 11)
    xplate(c, 1, 1, 10, h - 3)
    # вентиляция по центру
    vx = w // 2 - 4
    c.rect(vx, 1, vx + 7, 6, M[1])
    for y in range(2, 6): c.rect(vx + 1, y, vx + 6, y, M[0] if y % 2 else M[3])
    hazard(c, vx + 1, 7)
    # ниша с папками справа
    nx = w - 11
    c.rect(nx, 2, nx + 9, h - 4, M[0])
    for k, col in enumerate((BLU, RED, PAPER[2], GRN, PAPER[1])):
        c.rect(nx + 5 + k, 4 + (k % 2), nx + 5 + k, h - 5, col)
    c.rect(nx + 1, h - 5, nx + 3, h - 5, PAPER[2])
    c.rect(0, h - 2, w - 1, h - 1, M[1])                     # цоколь
    return c


def body_front_terminal(w, h):
    c = metal(w, h, 13)
    # стойка с огоньками слева
    c.rect(1, 1, 9, h - 3, M[1]); c.rect(1, 1, 9, 1, M[0])
    for y in range(2, h - 3, 2):
        c.rect(2, y, 6, y, M[3]); c.p(8, y, (GRN, RED, GRN, YEL, GRN)[y // 2 % 5])
    # панель со знаком
    xplate(c, 11, 1, 20, h - 3)
    c.rect(13, 3, 19, 8, M[2]); chip(c, 14, 3)
    # ящик справа: ручка и датчики
    c.rect(22, 1, w - 2, h - 3, M[3]); c.rect(22, 1, w - 2, 1, M[4]); c.rect(22, h - 3, w - 2, h - 3, M[1])
    c.rect(24, 2, 25, 4, RED); c.rect(27, 2, 28, 4, GRN); c.rect(23, 6, w - 3, 6, M[1]); c.rect(25, 6, 27, 6, M[5])
    c.rect(0, h - 2, w - 1, h - 1, M[1])
    return c


def body_side(w, h):
    c = metal(w, h, 17)
    xplate(c, 1, 1, w - 2, h - 3)
    c.rect(0, h - 2, w - 1, h - 1, M[1])
    return c


def body_back(w, h):
    c = metal(w, h, 19)
    xplate(c, 1, 1, w // 2 - 1, h - 3); xplate(c, w // 2 + 1, 1, w - 2, h - 3)
    c.rect(0, h - 2, w - 1, h - 1, M[1])
    return c


def top_up(w, h):
    c = metal(w, h, 23, base=3)
    c.rect(1, 1, w - 2, h - 2, M[2])
    return c


def top_edge(w, h):
    c = metal(w, h, 29, base=3)
    c.rect(0, 0, w - 1, 0, M[5])
    return c


def screen_chart(w, h):
    """Монитор: рамка, тёмный экран, «радар» и строки данных."""
    c = Canvas(w, h, M[1])
    c.rect(1, 1, w - 2, h - 2, SCR)
    c.rect(0, 0, w - 1, 0, M[3]); c.rect(0, h - 1, w - 1, h - 1, M[0])
    cx, cy = 7, 6
    for a in range(0, 360, 45):
        c.line(cx, cy, cx + round(4 * math.cos(math.radians(a))), cy + round(4 * math.sin(math.radians(a))), YEL if a % 90 else CYAN)
    for a in range(0, 360, 20):
        c.p(cx + round(4 * math.cos(math.radians(a))), cy + round(4 * math.sin(math.radians(a))), CYAN)
    c.rect(4, 10, 10, 11, RED); c.rect(5, 12, 9, 12, RED); c.p(7, 13, RED)
    for y, col, L in ((3, CYAN, 6), (5, YEL, 4), (7, RED, 7), (9, CYAN, 5), (11, RED, 3)):
        c.rect(14, y, 14 + L, y, col); c.rect(w - 5, y, w - 3, y, col)
    return c


def screen_back(w, h):
    c = metal(w, h, 31, base=1)
    c.rect(2, 2, w - 3, h - 3, M[2])
    c.line(2, 2, w - 3, h - 3, M[3]); c.line(2, h - 3, w - 3, 2, M[3])
    chip(c, w // 2 - 2, h // 2 - 2)
    return c


def crt_front(w, h, kind=0):
    c = Canvas(w, h, M[1])
    c.rect(1, 1, w - 2, h - 2, SCR)
    if kind == 0:
        for y in range(2, h - 1, 2): c.rect(1, y, min(w - 2, 1 + (y * 3) % (w - 1)), y, GRN)
    else:
        c.rect(1, h - 2, w - 2, h - 2, CYAN); c.p(2, 2, RED); c.p(w - 3, 3, YEL)
    return c


def keyboard(w, h):
    c = Canvas(w, h, M[3])
    for x in range(0, w, 2):
        for y in range(0, h):
            if (x + y) % 2 == 0: c.p(x, y, PAPER[2] if x < w // 2 else M[5])
    return c


def instruments(w, h):
    """Наклонная приборная панель: циферблаты, лампочки, лист бумаги."""
    c = metal(w, h, 37, base=1)
    for x, col in ((2, RED), (5, GRN), (8, YEL)):
        c.rect(x, 2, x + 1, 3, col)
    c.rect(1, h - 5, 4, h - 2, M[4]); c.p(2, h - 4, M[0]); c.p(3, h - 3, RED)
    pc = paper(5, 6, 41).a
    c.a[h - 8:h - 2, w - 7:w - 2] = pc
    return c

# ---------------- модель ----------------

def face_size(f, t, face):
    dx, dy, dz = (t[i] - f[i] for i in range(3))
    w, h = {'north': (dx, dy), 'south': (dx, dy), 'east': (dz, dy), 'west': (dz, dy), 'up': (dx, dz), 'down': (dx, dz)}[face]
    return max(1, round(w * D)), max(1, round(h * D))


def solid(col, edge=None):
    def f(w, h):
        c = Canvas(w, h, col)
        if edge and h > 1: c.rect(0, 0, w - 1, 0, edge)
        return c
    return f


class Desk:
    def __init__(self, name, seed):
        self.name, self.seed, self.els = name, seed, []

    def box(self, name, group, f, t, paint, rot=None, origin=None):
        if not isinstance(paint, dict): paint = {'all': paint}
        self.els.append(dict(name=name, group=group, f=f, t=t, paint=paint, rot=rot, origin=origin or [8, 8, 8]))

    def build(self):
        tiles = []
        for ei, e in enumerate(self.els):
            for face in ('north', 'east', 'south', 'west', 'up', 'down'):
                w, h = face_size(e['f'], e['t'], face)
                p = e['paint'].get(face) or e['paint'].get('all')
                tiles.append((ei, face, p(w, h).a))
        W = 64
        area = sum(a.shape[0] * a.shape[1] for *_, a in tiles)
        while W * W < area * 1.35: W *= 2
        while True:
            x = y = rh = 0; pos = {}
            for i in sorted(range(len(tiles)), key=lambda i: (-tiles[i][2].shape[0], -tiles[i][2].shape[1])):
                a = tiles[i][2]
                if x + a.shape[1] > W: x, y, rh = 0, y + rh + 1, 0
                pos[i] = (x, y); x += a.shape[1] + 1; rh = max(rh, a.shape[0])
            if y + rh <= W: break
            W *= 2
        atlas = np.zeros((W, W, 4), np.uint8); uv = {}
        for i, (ei, face, a) in enumerate(tiles):
            x, y = pos[i]; atlas[y:y + a.shape[0], x:x + a.shape[1]] = a
            uv[(ei, face)] = [x, y, x + a.shape[1], y + a.shape[0]]
        buf = io.BytesIO(); Image.fromarray(atlas, 'RGBA').save(buf, 'PNG', optimize=True); png = buf.getvalue()
        ns = uuid.UUID(int=self.seed); n = [0]
        def uid():
            n[0] += 1; return str(uuid.uuid5(ns, f'{self.name}-{n[0]}'))
        elements = []
        for ei, e in enumerate(self.els):
            rot = [0, 0, 0]
            if e['rot']: rot['xyz'.index(e['rot'][0])] = e['rot'][1]
            elements.append({"name": e['name'], "box_uv": False, "rescale": False, "locked": False, "render_order": "default",
                             "allow_mirror_modeling": True, "from": e['f'], "to": e['t'], "autouv": 0, "color": ei % 8,
                             "rotation": rot, "origin": e['origin'],
                             "faces": {fc: {"uv": uv[(ei, fc)], "texture": 0} for fc in ('north', 'east', 'south', 'west', 'up', 'down')},
                             "type": "cube", "uuid": uid()})
        groups = []
        for g in dict.fromkeys(e['group'] for e in self.els):
            groups.append({"name": g, "origin": [8, 8, 8], "color": 0, "uuid": uid(), "export": True, "mirror_uv": False,
                           "isOpen": True, "locked": False, "visibility": True, "autouv": 0,
                           "children": [elements[i]['uuid'] for i, e in enumerate(self.els) if e['group'] == g]})
        display = {
            "thirdperson_righthand": {"rotation": [75, 45, 0], "translation": [0, 2.5, 0], "scale": [0.25, 0.25, 0.25]},
            "thirdperson_lefthand": {"rotation": [75, 45, 0], "translation": [0, 2.5, 0], "scale": [0.25, 0.25, 0.25]},
            "firstperson_righthand": {"rotation": [0, 45, 0], "scale": [0.28, 0.28, 0.28]},
            "firstperson_lefthand": {"rotation": [0, 225, 0], "scale": [0.28, 0.28, 0.28]},
            "ground": {"translation": [0, 3, 0], "scale": [0.18, 0.18, 0.18]},
            "gui": {"rotation": [30, 225, 0], "translation": [0, -1, 0], "scale": [0.36, 0.36, 0.36]},
            "fixed": {"scale": [0.35, 0.35, 0.35]},
        }
        model = {"meta": {"format_version": "5.0", "model_format": "java_block", "box_uv": False}, "name": self.name,
                 "model_identifier": "", "visible_box": [2, 2, 0], "variable_placeholders": "", "variable_placeholder_buttons": [],
                 "timeline_setups": [], "unhandled_root_fields": {}, "resolution": {"width": W, "height": W},
                 "elements": elements, "outliner": groups,
                 "textures": [{"path": "", "name": f"{self.name}.png", "folder": "block", "namespace": "", "id": "0", "group": "",
                               "width": W, "height": W, "uv_width": W, "uv_height": W, "particle": True, "use_as_default": False,
                               "layers_enabled": False, "sync_to_project": "", "render_mode": "default", "render_sides": "auto",
                               "frame_time": 1, "frame_order_type": "loop", "frame_order": "", "frame_interpolate": False,
                               "visible": True, "internal": True, "saved": True, "uuid": uid(), "relative_path": f"{self.name}.png",
                               "mode": "bitmap", "source": "data:image/png;base64," + base64.b64encode(png).decode()}],
                 "display": display}
        return model, png, atlas


def base_body(d, front):
    d.box('Корпус', 'Корпус', [-8, 0, 1], [24, 11, 15],
          {'north': front, 'south': body_back, 'east': body_side, 'west': body_side, 'up': solid(M[1]), 'down': solid(M[0])})
    d.box('Столешница', 'Корпус', [-8.5, 11, 0.5], [24.5, 12, 15.5], {'up': top_up, 'all': top_edge, 'down': solid(M[1])})


def console():
    d = Desk('Пульт управления', 0xDE51)
    base_body(d, body_front_console)
    d.box('Монитор', 'Монитор', [-6, 12, 11], [22, 27, 13],
          {'north': screen_chart, 'south': screen_back, 'all': solid(M[1], M[3])})
    d.box('Подставка монитора', 'Монитор', [5, 12, 13], [11, 15, 15], solid(M[2], M[3]))
    d.box('Пачка бумаг', 'Стол', [-6, 12, 2], [-1, 13, 7], {'up': lambda w, h: paper(w, h, 51), 'all': stack_side})
    d.box('Клавиатура', 'Стол', [0, 12, 2], [9, 13, 6], {'up': keyboard, 'all': solid(M[2], M[4])})
    d.box('Лист', 'Стол', [10, 12, 3], [14, 12.25, 7], {'up': lambda w, h: paper(w, h, 53), 'all': solid(PAPER[1])}, rot=('y', 22.5), origin=[12, 12, 5])
    d.box('Пульт с кнопкой', 'Стол', [15, 12, 2], [18, 13.5, 5], {'up': solid(GRN, hx('#8fe07a')), 'all': solid(M[2], M[3])})
    d.box('Кнопка', 'Стол', [16, 13.5, 3], [17, 14, 4], solid(GRN))
    d.box('Основание рычага', 'Стол', [19, 12, 3], [22, 13, 6], solid(M[3], M[4]))
    d.box('Рычаг', 'Стол', [20, 12.5, 4], [21, 16, 5], solid(M[4]), rot=('x', -22.5), origin=[20.5, 13, 4.5])
    d.box('Ручка рычага', 'Стол', [19, 15.5, 2.5], [22, 17, 4.5], solid(WOOD, hx('#9c5a46')), rot=('x', -22.5), origin=[20.5, 13, 4.5])
    return d


def terminal():
    d = Desk('Терминал', 0xDE52)
    base_body(d, body_front_terminal)
    d.box('Монитор-коробка 1', 'Мониторы', [-5, 12, 8], [0, 17, 14], {'north': lambda w, h: crt_front(w, h, 0), 'all': solid(M[2], M[4])})
    d.box('Монитор-коробка 2', 'Мониторы', [1, 12, 9], [5, 16, 14], {'north': lambda w, h: crt_front(w, h, 1), 'all': solid(M[2], M[4])})
    d.box('Пачка бумаг', 'Стол', [-7, 12, 1.5], [-2, 14, 6.5], {'up': lambda w, h: paper(w, h, 61), 'all': stack_side})
    d.box('Пачка бумаг 2', 'Стол', [-6.5, 14, 2], [-2.5, 14.5, 6], {'up': lambda w, h: paper(w, h, 62), 'all': stack_side},
          rot=('y', 22.5), origin=[-4.5, 14, 4])
    d.box('Опора панели', 'Приборы', [13, 12, 9], [23, 16, 13], body_side)
    d.box('Тумба панели', 'Приборы', [13, 12, 3], [23, 13, 13], solid(M[2], M[3]))
    d.box('Приборная панель', 'Приборы', [13, 13, 3], [23, 14, 13], {'up': instruments, 'all': solid(M[2], M[4])},
          rot=('x', -22.5), origin=[18, 13, 3])
    d.box('Лист на столе', 'Стол', [5, 12, 2], [10, 12.25, 6], {'up': lambda w, h: paper(w, h, 63), 'all': solid(PAPER[1])},
          rot=('y', -22.5), origin=[7.5, 12, 4])
    return d

# ---------------- рендер и проверки ----------------
CORNERS = {
    'north': lambda f, t: [(t[0], t[1], f[2]), (f[0], t[1], f[2]), (f[0], f[1], f[2]), (t[0], f[1], f[2])],
    'south': lambda f, t: [(f[0], t[1], t[2]), (t[0], t[1], t[2]), (t[0], f[1], t[2]), (f[0], f[1], t[2])],
    'east':  lambda f, t: [(t[0], t[1], t[2]), (t[0], t[1], f[2]), (t[0], f[1], f[2]), (t[0], f[1], t[2])],
    'west':  lambda f, t: [(f[0], t[1], f[2]), (f[0], t[1], t[2]), (f[0], f[1], t[2]), (f[0], f[1], f[2])],
    'up':    lambda f, t: [(f[0], t[1], f[2]), (t[0], t[1], f[2]), (t[0], t[1], t[2]), (f[0], t[1], t[2])],
    'down':  lambda f, t: [(f[0], f[1], t[2]), (t[0], f[1], t[2]), (t[0], f[1], f[2]), (f[0], f[1], f[2])],
}
NORMAL = {'north': (0, 0, -1), 'south': (0, 0, 1), 'east': (1, 0, 0), 'west': (-1, 0, 0), 'up': (0, 1, 0), 'down': (0, -1, 0)}
BG = hx('#6f9ec9')
LIGHT = np.array([-0.35, 0.8, -0.5]); LIGHT /= np.linalg.norm(LIGHT)


def rot_zyx(deg):
    x, y, z = (math.radians(d) for d in deg)
    Rx = np.array([[1, 0, 0], [0, math.cos(x), -math.sin(x)], [0, math.sin(x), math.cos(x)]])
    Ry = np.array([[math.cos(y), 0, math.sin(y)], [0, 1, 0], [-math.sin(y), 0, math.cos(y)]])
    Rz = np.array([[math.cos(z), -math.sin(z), 0], [math.sin(z), math.cos(z), 0], [0, 0, 1]])
    return Rz @ Ry @ Rx


def render(model, atlas, yaw, pitch, scale=12, size=(520, 420), textured=True):
    Wd, Hd = size
    c_, s_ = math.cos(math.radians(yaw)), math.sin(math.radians(yaw))
    cp, sp = math.cos(math.radians(pitch)), math.sin(math.radians(pitch))
    def tr(p):
        x, y, z = p[0] - 8, p[1] - 11, p[2] - 8
        x, z = x * c_ + z * s_, -x * s_ + z * c_
        y, z = y * cp - z * sp, z * cp + y * sp
        return np.array([Wd / 2 + x * scale, Hd / 2 - y * scale, z])
    out = np.zeros((Hd, Wd, 3), np.float32); out[:] = BG
    zb = np.full((Hd, Wd), -1e9); AW = atlas.shape[1]
    for e in model['elements']:
        Re = rot_zyx(e['rotation']); o = np.array(e['origin'], float)
        for face, fd in e['faces'].items():
            pts = [Re @ (np.array(p, float) - o) + o for p in CORNERS[face](e['from'], e['to'])]
            n = Re @ np.array(NORMAL[face], float)
            TL, TR, BR, BL = [tr(p) for p in pts]
            A = TR[:2] - TL[:2]; B = BL[:2] - TL[:2]
            if A[0] * B[1] - A[1] * B[0] <= 1e-6: continue
            Mi = np.linalg.inv(np.array([[A[0], B[0]], [A[1], B[1]]]))
            Q = np.array([TL, TR, BR, BL])
            x0, x1 = int(max(0, Q[:, 0].min())), int(min(Wd - 1, Q[:, 0].max() + 1))
            y0, y1 = int(max(0, Q[:, 1].min())), int(min(Hd - 1, Q[:, 1].max() + 1))
            if x1 < x0 or y1 < y0: continue
            xs, ys = np.meshgrid(np.arange(x0, x1 + 1) + 0.5, np.arange(y0, y1 + 1) + 0.5)
            dx, dy = xs - TL[0], ys - TL[1]
            a = Mi[0, 0] * dx + Mi[0, 1] * dy; b = Mi[1, 0] * dx + Mi[1, 1] * dy
            inside = (a >= 0) & (a < 1) & (b >= 0) & (b < 1)
            depth = TL[2] + a * (TR[2] - TL[2]) + b * (BL[2] - TL[2])
            sub = zb[y0:y1 + 1, x0:x1 + 1]; win = inside & (depth > sub + 1e-6)
            if not win.any(): continue
            u0, v0, u1, v1 = fd['uv']
            if textured:
                uu = np.clip(np.floor(u0 + a * (u1 - u0)), 0, AW - 1).astype(int)
                vv = np.clip(np.floor(v0 + b * (v1 - v0)), 0, AW - 1).astype(int)
                col = atlas[vv, uu, :3].astype(np.float32)
            else:
                col = np.full(a.shape + (3,), 160.0)
            shade = 0.55 + 0.45 * max(0.0, float(n @ LIGHT))
            o_ = out[y0:y1 + 1, x0:x1 + 1]; o_[win] = (col * shade)[win]; sub[win] = depth[win]
    return Image.fromarray(np.clip(out, 0, 255).astype(np.uint8))


def obb_touch(a, b):
    def obb(e):
        R = rot_zyx(e['rotation']); o = np.array(e['origin'], float)
        c = (np.array(e['from'], float) + np.array(e['to'], float)) / 2
        return R @ (c - o) + o, R, (np.array(e['to'], float) - np.array(e['from'], float)) / 2
    ca, Ra, ha = obb(a); cb, Rb, hb = obb(b); d = cb - ca
    for ax in [Ra[:, i] for i in range(3)] + [Rb[:, i] for i in range(3)] + [np.cross(Ra[:, i], Rb[:, j]) for i in range(3) for j in range(3)]:
        nl = np.linalg.norm(ax)
        if nl < 1e-9: continue
        ax = ax / nl
        if abs(d @ ax) > sum(ha[i] * abs(Ra[:, i] @ ax) for i in range(3)) + sum(hb[i] * abs(Rb[:, i] @ ax) for i in range(3)) + 1e-6:
            return False
    return True


def checks(pm, pp, name):
    m = json.load(open(pm, encoding='utf-8')); rep = {'json_reload': m['name'] == name}
    rep['png_bytes_equal'] = base64.b64decode(m['textures'][0]['source'].split(',', 1)[1]) == open(pp, 'rb').read()
    at = Image.open(pp).convert('RGBA'); rep['atlas'] = list(at.size)
    uu = [e['uuid'] for e in m['elements']] + [g['uuid'] for g in m['outliner']]
    rep['uuids_unique'] = len(uu) == len(set(uu))
    rep['outliner_ok'] = sorted(c for g in m['outliner'] for c in g['children']) == sorted(e['uuid'] for e in m['elements'])
    bad = []
    for e in m['elements']:
        nz = [r for r in e['rotation'] if r]
        if len(nz) > 1 or any(abs(r) not in (22.5, 45) for r in nz): bad.append((e['name'], 'rotation'))
        if not all(e['from'][i] < e['to'][i] for i in range(3)): bad.append((e['name'], 'size'))
        for f, fd in e['faces'].items():
            if at.crop(tuple(fd['uv'])).getchannel('A').getextrema() != (255, 255): bad.append((e['name'], f, 'alpha'))
    rep['face_problems'] = bad
    lo = np.min([e['from'] for e in m['elements']], axis=0); hi = np.max([e['to'] for e in m['elements']], axis=0)
    rep['bounds'] = [lo.tolist(), hi.tolist()]; rep['java_range_ok'] = bool(lo.min() >= -16 and hi.max() <= 32)
    E = m['elements']; seen, st = {0}, [0]
    while st:
        k = st.pop()
        for j in range(len(E)):
            if j not in seen and obb_touch(E[k], E[j]): seen.add(j); st.append(j)
    rep['connected'] = len(seen) == len(E); rep['isolated'] = [E[j]['name'] for j in range(len(E)) if j not in seen]
    rep['elements'] = len(E)
    rep['level'] = 'Проверены JSON, UV, альфа, повороты java, связность, программные рендеры. В Blockbench и в игре не открывалось.'
    return rep


def main():
    imgs = []
    for desk in (console(), terminal()):
        model, png, atlas = desk.build()
        pm = os.path.join(HERE, f'{desk.name}.bbmodel'); pp = os.path.join(HERE, f'{desk.name}.png')
        json.dump(model, open(pm, 'w', encoding='utf-8'), ensure_ascii=False, indent=1); open(pp, 'wb').write(png)
        pv = os.path.join(HERE, 'превью'); os.makedirs(pv, exist_ok=True)
        for k, v in {'спереди-слева': (205, 22), 'спереди-справа': (155, 22), 'сзади': (20, 22)}.items():
            im = render(model, atlas, *v); im.save(os.path.join(pv, f'{desk.name} — {k}.png'))
            if k != 'сзади': imgs.append(im)
        rep = checks(pm, pp, desk.name)
        json.dump(rep, open(os.path.join(pv, f'{desk.name} — проверки.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
        print(desk.name, json.dumps({k: v for k, v in rep.items() if k != 'level'}, ensure_ascii=False))
    sheet = Image.new('RGB', (1040, 840), BG)
    for i, im in enumerate(imgs): sheet.paste(im, ((i % 2) * 520, (i // 2) * 420))
    sheet.save(os.path.join(HERE, 'Обзор.png'))


if __name__ == '__main__':
    main()
