"""Два торговых автомата 2×3×1 блока (свои модели по мотивам референса).

«Автомат с едой» — витрина с полками снеков на спиралях, панель с кнопками, лоток выдачи.
«Автомат с напитками» — панель с рисунком бутылки, колонка цветных кнопок, окно выдачи.
Формат Blockbench «free» 5.0 (в java_block 3 блока высоты не помещаются: там Y от −16 до 32):
низ по центру в (0,0,0), X −16…16, Y 0…48, Z −8…8, лицо — север (−Z). 16 px на блок.
Запуск: python create_vending.py
"""
import base64, io, json, math, os, random, uuid
import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))


def hx(h):
    h = h.lstrip('#'); return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))

DK = [hx(c) for c in ('#121418', '#1c1f25', '#272b33', '#363b45', '#4a505c', '#6a7180')]
WHITE = [hx(c) for c in ('#b9bec8', '#d9dde4', '#f1f3f7')]
GLASS = [hx(c) for c in ('#141c2a', '#1d2840', '#2a3a58')]
SNACK = [hx(c) for c in ('#e0453a', '#f0b52e', '#4fb6e0', '#68c04a', '#b45ad6', '#f07a2c', '#ececec')]
BTN = [hx(c) for c in ('#e0453a', '#f0b52e', '#68c04a', '#4fb6e0', '#b45ad6', '#ececec')]
SCREEN = hx('#7ef0c0')


class Canvas:
    def __init__(self, w, h, c):
        self.w, self.h = w, h
        self.a = np.zeros((h, w, 4), np.uint8); self.a[:] = c[:3] + (255,)

    def p(self, x, y, c):
        x, y = int(x), int(y)
        if 0 <= x < self.w and 0 <= y < self.h: self.a[y, x] = c[:3] + (255,)

    def rect(self, x0, y0, x1, y1, c):
        for y in range(int(y0), int(y1) + 1):
            for x in range(int(x0), int(x1) + 1): self.p(x, y, c)

    def frame(self, x0, y0, x1, y1, hi, lo):
        self.rect(x0, y0, x1, y0, hi); self.rect(x0, y0, x0, y1, hi)
        self.rect(x0, y1, x1, y1, lo); self.rect(x1, y0, x1, y1, lo)

    def circle(self, cx, cy, r, c, fill=False):
        for y in range(int(cy - r - 1), int(cy + r + 2)):
            for x in range(int(cx - r - 1), int(cx + r + 2)):
                d = math.hypot(x - cx, y - cy)
                if (d <= r + 0.3) if fill else (r - 0.6 <= d <= r + 0.4): self.p(x, y, c)


def shade(c, k):
    return tuple(max(0, min(255, int(v * k))) for v in c[:3])


def plain(col, bevel=True):
    def f(w, h, face=None):
        c = Canvas(w, h, col)
        if bevel and w > 1 and h > 1: c.frame(0, 0, w - 1, h - 1, shade(col, 1.25), shade(col, 0.7))
        return c
    return f

# ---------------- автомат с едой ----------------
S_BODY = [hx(c) for c in ('#8e1f22', '#b7292d', '#d63a3c', '#ec6a5e')]


def snack_window(w, h, face=None):
    """Витрина 20×28: тёмная глубина, 5 полок по 4 пачки, спирали, ценники, блики стекла."""
    c = Canvas(w, h, GLASS[0])
    r = random.Random(5)
    shelf_h = (h - 2) // 5
    for k in range(5):
        y0 = 1 + k * shelf_h
        c.rect(1, y0 + shelf_h - 1, w - 2, y0 + shelf_h - 1, DK[4])              # полка
        for i in range(4):
            x0 = 1 + i * 5
            col = SNACK[(k * 2 + i) % len(SNACK)]
            ph = r.choice((3, 4))
            c.rect(x0, y0 + shelf_h - 1 - ph, x0 + 3, y0 + shelf_h - 2, col)    # пачка
            c.rect(x0, y0 + shelf_h - 1 - ph, x0 + 3, y0 + shelf_h - 1 - ph, shade(col, 1.3))
            c.p(x0 + 1, y0 + shelf_h - ph, WHITE[2])                            # логотип-блик
            for x in range(x0, x0 + 4, 2): c.p(x, y0 + shelf_h - 1, DK[5])      # спираль
            c.p(x0 + 3, y0 + shelf_h - 1, hx('#f0e070'))                         # ценник
    for d in range(0, h, 1):                                                     # блики стекла
        for off in (3, 4, 12):
            x = off + d // 2
            if x < w - 1 and d % 7 not in (5, 6):
                px = c.a[d, x, :3]; c.p(x, d, tuple(min(255, int(v * 1.35 + 18)) for v in px))
    c.frame(0, 0, w - 1, h - 1, DK[1], DK[3])
    return c


def snack_panel(w, h, face=None):
    """Панель 7×24: экран, клавиатура 3×4, приёмник монет и купюр."""
    c = Canvas(w, h, DK[2]); c.frame(0, 0, w - 1, h - 1, DK[4], DK[0])
    c.rect(1, 1, w - 2, 3, DK[0]); c.rect(2, 2, w - 3, 2, SCREEN)                # экран
    for row in range(4):
        for col in range(3):
            c.p(1 + col * 2, 6 + row * 2, WHITE[1] if (row, col) != (3, 2) else BTN[2])
    c.rect(2, 15, 4, 15, DK[0]); c.p(5, 15, hx('#f0e070'))                       # монеты
    c.rect(1, 18, w - 2, 19, DK[0]); c.rect(2, 18, w - 3, 18, DK[3])             # купюры
    c.rect(1, 21, w - 2, 22, DK[1]); c.p(w // 2, 22, BTN[0])                     # сдача
    return c


def pickup(w, h, face=None):
    c = Canvas(w, h, DK[1]); c.frame(0, 0, w - 1, h - 1, DK[4], DK[0])
    c.rect(1, 1, w - 2, h - 3, DK[3]); c.rect(1, 1, w - 2, 1, DK[4])            # откидная створка
    c.rect(w // 2 - 2, h - 2, w // 2 + 1, h - 2, DK[0])
    return c


def snack_side(w, h, face=None):
    c = Canvas(w, h, S_BODY[1])
    c.rect(w // 2 - 2, 0, w // 2 + 1, h - 1, WHITE[2]); c.rect(w // 2 - 1, 0, w // 2 - 1, h - 1, WHITE[1])
    for y in range(6, h - 4, 9):                                                 # «звёздочки»-пачки по полосе
        c.rect(w // 2 - 1, y, w // 2, y + 1, S_BODY[0])
    c.frame(0, 0, w - 1, h - 1, S_BODY[3], S_BODY[0])
    return c


def snack_sign(w, h, face=None):
    c = Canvas(w, h, WHITE[2])
    c.rect(0, h - 1, w - 1, h - 1, WHITE[0])
    # пиктограммы: бургер, пачка, пончик, бутерброд
    x = 3
    for kind in range(4):
        if kind == 0: c.rect(x, 0, x + 3, 0, SNACK[1]); c.rect(x, 1, x + 3, 1, SNACK[0]); c.rect(x, 2, x + 3, 2, SNACK[1])
        elif kind == 1: c.rect(x, 0, x + 2, 2, SNACK[2]); c.p(x + 1, 1, WHITE[2])
        elif kind == 2: c.circle(x + 1.5, 1, 1.2, SNACK[4]); c.p(x + 1, 1, WHITE[2])
        else: c.rect(x, 1, x + 3, 2, SNACK[5]); c.rect(x, 0, x + 3, 0, SNACK[3])
        x += 7
    return c

# ---------------- автомат с напитками ----------------
D_BODY = [hx(c) for c in ('#0f3a6e', '#17589e', '#2479c9', '#58a6ea')]


def drink_art(w, h, face=None):
    """Панель 19×38: градиент, большая бутылка с этикеткой, пузырьки, волна снизу."""
    c = Canvas(w, h, D_BODY[2])
    for y in range(h):
        t = y / (h - 1)
        col = tuple(int(a + (b - a) * t) for a, b in zip(hx('#7fd3ff'), hx('#1a5fae')))
        c.rect(0, y, w - 1, y, col)
    for (x, y, r) in ((3, 8, 1.5), (15, 12, 2), (2, 22, 1), (16, 25, 1.2), (4, 14, 0.8), (14, 4, 1)):
        c.circle(x, y, r, hx('#e6f8ff'))
    for x in range(w):                                                            # волна
        y = 32 + round(math.sin(x / 2.2) * 1.2)
        c.rect(x, y, x, h - 1, hx('#0f3a6e'))
        c.p(x, y, hx('#58a6ea'))
    c.frame(0, 0, w - 1, h - 1, DK[1], DK[3])
    return c


def drink_buttons(w, h, face=None):
    """Колонка 7×22: 6 цветных кнопок-баночек с подсветкой."""
    c = Canvas(w, h, DK[2]); c.frame(0, 0, w - 1, h - 1, DK[4], DK[0])
    for k, col in enumerate(BTN):
        y = 1 + k * 3 + (k > 2)
        c.rect(1, y, w - 2, y + 1, shade(col, 0.75)); c.rect(1, y, w - 2, y, col); c.p(w - 2, y, WHITE[2])
    return c


def drink_pay(w, h, face=None):
    c = Canvas(w, h, DK[2]); c.frame(0, 0, w - 1, h - 1, DK[4], DK[0])
    c.rect(1, 1, w - 2, 2, DK[0]); c.rect(2, 1, w - 3, 1, SCREEN)
    c.rect(2, 4, 3, 4, DK[0]); c.p(5, 4, hx('#f0e070'))
    return c


def drink_side(w, h, face=None):
    c = Canvas(w, h, D_BODY[1])
    for y in range(h):                                                            # волны по боку
        for x in range(w):
            if (y + round(math.sin(x / 2.5) * 1.5)) % 10 == 0: c.p(x, y, D_BODY[3])
    for (x, y, r) in ((4, 8, 2), (11, 15, 1.5), (5, 26, 2.5), (12, 34, 1.2), (6, 40, 1)):
        c.circle(x, y, r, hx('#cdeeff'))
    c.frame(0, 0, w - 1, h - 1, D_BODY[3], D_BODY[0])
    return c


def drink_sign(w, h, face=None):
    c = Canvas(w, h, hx('#ffd84a'))
    c.rect(0, h - 1, w - 1, h - 1, hx('#d9a520'))
    for x in range(2, w - 2, 6):                                                  # пиктограммы стаканов
        c.rect(x, 0, x + 2, 1, D_BODY[1]); c.p(x + 1, 0, WHITE[2])
    return c


def back(w, h, face=None):
    c = Canvas(w, h, DK[2]); c.frame(0, 0, w - 1, h - 1, DK[4], DK[0])
    for y in range(4, h - 4, 3): c.rect(4, y, w - 5, y, DK[1])                   # решётка вентиляции
    c.rect(w // 2 - 2, 2, w // 2 + 1, 3, hx('#f0e070'))                          # наклейка
    return c


def plinth(w, h, face=None):
    c = Canvas(w, h, DK[1])
    c.rect(0, 0, w - 1, 0, DK[3])
    for x in range(2, w - 2, 3): c.p(x, h - 1, DK[0])
    return c

# ---------------- сборка ----------------
FACES = ('north', 'east', 'south', 'west', 'up', 'down')


def fsize(f, t, face):
    dx, dy, dz = (t[i] - f[i] for i in range(3))
    w, h = {'north': (dx, dy), 'south': (dx, dy), 'east': (dz, dy), 'west': (dz, dy), 'up': (dx, dz), 'down': (dx, dz)}[face]
    return max(1, round(w)), max(1, round(h))


class Machine:
    def __init__(self, name, seed):
        self.name, self.seed, self.els = name, seed, []

    def box(self, name, group, f, t, paint, rot=None, origin=None):
        """Координаты итоговые: X −16…16 (лицо на −Z, «справа от зрителя» = −X), Y 0…48, Z −8…8."""
        if not isinstance(paint, dict): paint = {'all': paint}
        self.els.append(dict(name=name, group=group, f=list(f), t=list(t), paint=paint, rot=rot,
                             origin=origin or [(f[i] + t[i]) / 2 for i in range(3)]))

    def build(self):
        tiles = []
        for ei, e in enumerate(self.els):
            for face in FACES:
                w, h = fsize(e['f'], e['t'], face)
                tiles.append((ei, face, (e['paint'].get(face) or e['paint']['all'])(w, h, face).a))
        W = 64
        while W * W < sum(a.shape[0] * a.shape[1] for *_, a in tiles) * 1.35: W *= 2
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
        elements = [{"name": e['name'], "box_uv": False, "render_order": "default", "locked": False, "export": True,
                     "allow_mirror_modeling": True, "from": e['f'], "to": e['t'], "autouv": 0, "color": ei % 8,
                     "rotation": rot3(e['rot']), "origin": e['origin'],
                     "faces": {fc: {"uv": uv[(ei, fc)], "texture": 0} for fc in FACES}, "type": "cube", "uuid": uid()}
                    for ei, e in enumerate(self.els)]
        groups, outliner = [], []
        for g in dict.fromkeys(e['group'] for e in self.els):
            u = uid()
            groups.append({"name": g, "uuid": u, "export": True, "locked": False, "visibility": True, "origin": [0, 0, 0],
                           "rotation": [0, 0, 0], "color": 0, "children": [], "reset": False, "shade": True,
                           "mirror_uv": False, "autouv": 0, "isOpen": True})
            outliner.append({"uuid": u, "isOpen": True,
                             "children": [elements[i]['uuid'] for i, e in enumerate(self.els) if e['group'] == g]})
        model = {"meta": {"format_version": "5.0", "model_format": "free", "box_uv": False}, "name": self.name,
                 "model_identifier": "", "visible_box": [2, 3, 0], "variable_placeholders": "", "variable_placeholder_buttons": [],
                 "timeline_setups": [], "unhandled_root_fields": {}, "resolution": {"width": W, "height": W},
                 "elements": elements, "groups": groups, "outliner": outliner,
                 "textures": [{"path": "", "name": f"{self.name}.png", "folder": "", "namespace": "", "id": "0", "group": "",
                               "width": W, "height": W, "uv_width": W, "uv_height": W, "particle": True, "use_as_default": False,
                               "layers_enabled": False, "sync_to_project": "", "render_mode": "default", "render_sides": "auto",
                               "frame_time": 1, "frame_order_type": "loop", "frame_order": "", "frame_interpolate": False,
                               "visible": True, "internal": True, "saved": True, "uuid": uid(), "relative_path": f"{self.name}.png",
                               "mode": "bitmap", "source": "data:image/png;base64," + base64.b64encode(png).decode()}],
                 "animations": []}
        return model, png, atlas


def rot3(r):
    if not r: return [0, 0, 0]
    v = [0, 0, 0]; v['xyz'.index(r[0])] = r[1]; return v


def solid(col, top=None):
    def f(w, h, face=None):
        c = Canvas(w, h, top if (top and face == 'up') else col)
        if w > 1 and h > 1 and face not in ('up', 'down'):
            c.rect(0, 0, w - 1, 0, shade(col, 1.3)); c.rect(0, h - 1, w - 1, h - 1, shade(col, 0.7))
        return c
    return f


def shelf_front(w, h, face=None):
    c = Canvas(w, h, DK[4])
    for x in range(0, w, 2): c.p(x, 0, DK[5])
    return c


def snack_pack(w, h, col):
    c = Canvas(w, h, col)
    c.rect(0, 0, w - 1, 0, shade(col, 1.35)); c.rect(0, h - 1, w - 1, h - 1, shade(col, 0.6))
    if w > 1 and h > 2: c.p(w // 2, h // 2, WHITE[2])
    return c


def screen_box(w, h, face=None):
    c = Canvas(w, h, DK[0]); c.rect(1, 1, w - 2, h - 2, hx('#0e2a22'))
    c.rect(2, 1, w - 3, 1, SCREEN); c.rect(2, 2, 4, 2, SCREEN)
    return c


def coin_slot(w, h, face=None):
    c = Canvas(w, h, DK[3]); c.rect(1, 1, 1, h - 2, DK[0]); c.p(w - 1, 0, hx('#f0e070'))
    return c


def bill_slot(w, h, face=None):
    c = Canvas(w, h, DK[3]); c.rect(0, 1, w - 1, 1, DK[0]); c.p(w - 1, h - 1, BTN[2])
    return c


def change_cup(w, h, face=None):
    c = Canvas(w, h, DK[3]); c.rect(1, 1, w - 2, h - 1, DK[0])
    return c


def bottle_body(w, h, face=None):
    c = Canvas(w, h, hx('#ff9a3c'))
    c.rect(0, 0, 0, h - 1, hx('#ffc27a')); c.rect(w - 1, 0, w - 1, h - 1, hx('#d9741f'))
    c.rect(0, h // 2 - 2, w - 1, h // 2 + 1, WHITE[2]); c.rect(1, h // 2 - 1, w - 2, h // 2, BTN[0])
    c.p(1, 2, hx('#ffe0b8')); c.p(1, 3, hx('#ffe0b8'))
    return c


def drink_btn(w, h, col):
    c = Canvas(w, h, col)
    c.rect(0, 0, w - 1, 0, shade(col, 1.3)); c.rect(0, h - 1, w - 1, h - 1, shade(col, 0.65))
    c.rect(w - 3, 0, w - 2, h - 1, WHITE[2])
    return c


def common(m, body, side, sign_paint, sign_col):
    """Общее: утопленный цоколь с ножками, корпус, карниз, выступающий короб вывески."""
    m.box('Цоколь', 'Корпус', [-15, 0, -5], [15, 2, 7], plinth)
    for k, (x, z) in enumerate(((-15.5, -5.5), (13.5, -5.5), (-15.5, 5.5), (13.5, 5.5))):
        m.box(f'Ножка {k + 1}', 'Корпус', [x, 0, z], [x + 2, 1, z + 2], solid(DK[0]))
    m.box('Корпус', 'Корпус', [-16, 2, -4], [16, 46, 8],
          {'north': plain(DK[1], False), 'south': back, 'east': side, 'west': side, 'up': plain(body), 'down': plain(DK[1])})
    m.box('Карниз', 'Корпус', [-16, 46, -7.5], [16, 48, 8], plain(shade(body, 0.8)))
    m.box('Вывеска', 'Корпус', [-15, 42.5, -8], [15, 45.6, -4], {'north': sign_paint, 'all': solid(sign_col)})


def snack_machine():
    m = Machine('Автомат с едой', 0xF00D1)
    B = S_BODY[1]; fr = solid(B)
    common(m, B, snack_side, snack_sign, WHITE[2])
    # передняя рамка вокруг ниши витрины (X 1…14, Y 13…42) и лотка (X 1…14, Y 3…10); глубина ниши 3 px
    m.box('Стойка слева', 'Корпус', [14, 2, -7], [16, 42.5, -4], fr)
    m.box('Стойка справа', 'Корпус', [-16, 2, -7], [-14, 42.5, -4], fr)
    m.box('Перемычка', 'Корпус', [-1, 2, -7], [1, 42.5, -4], fr)
    m.box('Планка над витриной', 'Корпус', [1, 42, -7], [14, 42.5, -4], fr)
    m.box('Планка под витриной', 'Корпус', [1, 10, -7], [14, 13, -4], fr)
    m.box('Планка под лотком', 'Корпус', [1, 2, -7], [14, 3, -4], fr)
    m.box('Колонна панели', 'Панель', [-14, 2, -7], [-1, 42.5, -4], {'north': plain(DK[2]), 'all': fr})
    for k in range(5):                                                     # полки и пачки на спиралях
        y = 13 + k * 5.8
        m.box(f'Полка {k + 1}', 'Витрина', [1, y, -6.8], [14, y + 0.5, -4], {'north': shelf_front, 'all': solid(DK[3])})
        for i in range(4):
            col = SNACK[(k * 2 + i) % len(SNACK)]
            h = 3.5 if (k + i) % 3 else 4.2
            x0 = 1.6 + i * 3.1
            m.box(f'Пачка {k + 1}-{i + 1}', 'Витрина', [x0, y + 0.5, -6.3], [x0 + 2.4, y + 0.5 + h, -4.6],
                  {'north': lambda w, h_, f, col=col: snack_pack(w, h_, col), 'all': solid(shade(col, 0.85), shade(col, 1.2))})
    m.box('Ниша лотка', 'Панель', [1, 3, -5.5], [14, 10, -4], solid(DK[0]))
    m.box('Створка лотка', 'Панель', [1.5, 3.5, -6.1], [13.5, 9.5, -5.5], {'north': pickup, 'all': solid(DK[2])},
          rot=('x', 22.5), origin=[7.5, 9.5, -5.8])
    m.box('Экран', 'Панель', [-12, 35, -7.6], [-3, 39, -7], {'north': screen_box, 'all': solid(DK[1])})
    for row in range(4):
        for col in range(3):
            x = -11.5 + col * 2.8; y = 31.5 - row * 2.3
            c_ = BTN[2] if (row, col) == (3, 0) else BTN[0] if (row, col) == (3, 2) else WHITE[1]
            m.box(f'Клавиша {row * 3 + col + 1}', 'Панель', [x, y, -7.6], [x + 2, y + 1.6, -7], solid(c_, shade(c_, 1.15)))
    m.box('Монетоприёмник', 'Панель', [-11.5, 19, -7.9], [-8, 22.5, -7], {'north': coin_slot, 'all': solid(DK[3])})
    m.box('Купюроприёмник', 'Панель', [-6.5, 19, -7.7], [-2.5, 22.5, -7], {'north': bill_slot, 'all': solid(DK[3])})
    m.box('Сдача', 'Панель', [-10, 12, -8], [-5, 15, -7], {'north': change_cup, 'all': solid(DK[3])})
    return m


def drink_machine():
    m = Machine('Автомат с напитками', 0xD21C1)
    B = D_BODY[1]
    common(m, B, drink_side, drink_sign, hx('#ffd84a'))
    m.box('Лицевая панель', 'Корпус', [-16, 2, -6], [16, 42.5, -4], {'north': plain(B), 'all': solid(B)})
    # световой короб с рисунком (слева от зрителя = +X) и объёмная бутылка поверх
    m.box('Световой короб', 'Витрина', [0, 4, -7.5], [15, 41.5, -6], {'north': drink_art, 'all': solid(DK[3])})
    m.box('Бутылка: тело', 'Витрина', [5, 12, -8.0], [10, 26, -7.5], {'north': bottle_body, 'all': solid(hx('#ff9a3c'), hx('#ffc27a'))})
    m.box('Бутылка: плечи', 'Витрина', [5.7, 26, -7.9], [9.3, 28.5, -7.5], solid(hx('#c3e9ff'), hx('#e8f7ff')))
    m.box('Бутылка: горлышко', 'Витрина', [6.6, 28.5, -7.85], [8.4, 33, -7.5], solid(hx('#e8f7ff')))
    m.box('Бутылка: крышка', 'Витрина', [6.4, 33, -7.9], [8.6, 34.2, -7.5], solid(BTN[0]))
    # колонка кнопок (справа от зрителя = −X)
    m.box('Колонка кнопок', 'Панель', [-14, 20, -7], [-2, 41.5, -6], solid(DK[2]))
    for k, col in enumerate(BTN):
        y = 40.5 - k * 3.4
        m.box(f'Кнопка {k + 1}', 'Панель', [-12.5, y - 2.4, -7.9], [-3.5, y, -7],
              {'north': lambda w, h, f, col=col: drink_btn(w, h, col), 'all': solid(shade(col, 0.8), col)})
    m.box('Блок оплаты', 'Панель', [-14, 12.5, -7], [-2, 19, -6], solid(DK[2]))
    m.box('Экран', 'Панель', [-12.5, 15.5, -7.6], [-6, 18, -7], {'north': screen_box, 'all': solid(DK[1])})
    m.box('Монетоприёмник', 'Панель', [-5, 14.5, -7.9], [-3, 18, -7], {'north': coin_slot, 'all': solid(DK[3])})
    m.box('Короб выдачи', 'Панель', [-14, 3, -7.5], [-2, 11, -6], solid(DK[2]))
    m.box('Окно выдачи', 'Панель', [-13, 4, -7.7], [-3, 10, -7.5], solid(DK[0]))
    m.box('Створка выдачи', 'Панель', [-12.5, 4.5, -7.95], [-3.5, 9.5, -7.7], {'north': pickup, 'all': solid(DK[2])},
          rot=('x', 22.5), origin=[-8, 9.5, -7.8])
    return m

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
BG = hx('#3a4150')


def rot_zyx(deg):
    x, y, z = (math.radians(d) for d in deg)
    Rx = np.array([[1, 0, 0], [0, math.cos(x), -math.sin(x)], [0, math.sin(x), math.cos(x)]])
    Ry = np.array([[math.cos(y), 0, math.sin(y)], [0, 1, 0], [-math.sin(y), 0, math.cos(y)]])
    Rz = np.array([[math.cos(z), -math.sin(z), 0], [math.sin(z), math.cos(z), 0], [0, 0, 1]])
    return Rz @ Ry @ Rx
LIGHT = np.array([-0.4, 0.75, -0.55]); LIGHT /= np.linalg.norm(LIGHT)


def render(model, atlas, yaw, pitch, scale=8, size=(420, 520)):
    Wd, Hd = size
    c_, s_ = math.cos(math.radians(yaw)), math.sin(math.radians(yaw))
    cp, sp = math.cos(math.radians(pitch)), math.sin(math.radians(pitch))
    def tr(p):
        x, y, z = p[0], p[1] - 24, p[2]
        x, z = x * c_ + z * s_, -x * s_ + z * c_
        y, z = y * cp - z * sp, z * cp + y * sp
        return np.array([Wd / 2 + x * scale, Hd / 2 - y * scale, z])
    out = np.zeros((Hd, Wd, 3), np.float32); out[:] = BG
    zb = np.full((Hd, Wd), -1e9); AW = atlas.shape[1]
    for e in model['elements']:
        Re = rot_zyx(e['rotation']); o = np.array(e['origin'], float)
        for face, fd in e['faces'].items():
            TL, TR, BR, BL = [tr(Re @ (np.array(p, float) - o) + o) for p in CORNERS[face](e['from'], e['to'])]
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
            uu = np.clip(np.floor(u0 + a * (u1 - u0)), 0, AW - 1).astype(int)
            vv = np.clip(np.floor(v0 + b * (v1 - v0)), 0, AW - 1).astype(int)
            shade_ = 0.55 + 0.45 * max(0.0, float((Re @ np.array(NORMAL[face], float)) @ LIGHT))
            o_ = out[y0:y1 + 1, x0:x1 + 1]; o_[win] = (atlas[vv, uu, :3] * shade_)[win]; sub[win] = depth[win]
    return Image.fromarray(np.clip(out, 0, 255).astype(np.uint8))


def checks(pm, pp, name):
    m = json.load(open(pm, encoding='utf-8')); rep = {'json_reload': m['name'] == name and m['meta']['model_format'] == 'free'}
    rep['png_bytes_equal'] = base64.b64decode(m['textures'][0]['source'].split(',', 1)[1]) == open(pp, 'rb').read()
    at = Image.open(pp).convert('RGBA'); rep['atlas'] = list(at.size)
    uu = [e['uuid'] for e in m['elements']] + [g['uuid'] for g in m['groups']]
    rep['uuids_unique'] = len(uu) == len(set(uu))
    rep['outliner_ok'] = sorted(c for g in m['outliner'] for c in g['children']) == sorted(e['uuid'] for e in m['elements'])
    bad = [(e['name'], f) for e in m['elements'] for f, fd in e['faces'].items()
           if at.crop(tuple(fd['uv'])).getchannel('A').getextrema() != (255, 255)]
    rep['face_problems'] = bad
    lo = np.min([e['from'] for e in m['elements']], axis=0); hi = np.max([e['to'] for e in m['elements']], axis=0)
    rep['size_blocks'] = ((hi - lo) / 16).round(3).tolist(); rep['bounds'] = [lo.tolist(), hi.tolist()]
    E = m['elements']
    def touch(a, b):
        return all(a['from'][i] <= b['to'][i] and b['from'][i] <= a['to'][i] for i in range(3))
    seen, st = {0}, [0]
    while st:
        k = st.pop()
        for j in range(len(E)):
            if j not in seen and touch(E[k], E[j]): seen.add(j); st.append(j)
    rep['connected'] = len(seen) == len(E); rep['elements'] = len(E)
    rep['level'] = 'Проверены JSON, UV, альфа, связность и программные рендеры. В Blockbench и в игре не открывалось.'
    return rep


def main():
    sheet = Image.new('RGB', (420 * 4, 520), BG); i = 0
    pv = os.path.join(HERE, 'превью'); os.makedirs(pv, exist_ok=True)
    for mach in (snack_machine(), drink_machine()):
        model, png, atlas = mach.build()
        pm = os.path.join(HERE, f'{mach.name}.bbmodel'); pp = os.path.join(HERE, f'{mach.name}.png')
        json.dump(model, open(pm, 'w', encoding='utf-8'), ensure_ascii=False, indent=1); open(pp, 'wb').write(png)
        for k, v in {'спереди-слева': (210, 12), 'спереди-справа': (150, 12), 'сзади': (20, 12)}.items():
            im = render(model, atlas, *v); im.save(os.path.join(pv, f'{mach.name} — {k}.png'))
            if k != 'сзади': sheet.paste(im, (420 * i, 0)); i += 1
        rep = checks(pm, pp, mach.name)
        json.dump(rep, open(os.path.join(pv, f'{mach.name} — проверки.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
        print(mach.name, json.dumps({k: v for k, v in rep.items() if k != 'level'}, ensure_ascii=False))
    sheet.save(os.path.join(HERE, 'Обзор.png'))


if __name__ == '__main__':
    main()
