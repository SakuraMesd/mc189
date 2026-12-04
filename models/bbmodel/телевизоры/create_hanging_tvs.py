"""Четыре свисающих с потолка телевизора (свои модели по мотивам референсов).

1 «Телевизор на проводах», 2 «Связка мониторов», 3 «Монитор на кронштейне», 4 «Весёлый телевизор».
Формат Blockbench «free» 5.0: кости с наклонами под любым углом (кость повёрнута вокруг своего пивота —
так же считает мод Hoka Odyssey). Потолок — верх блока установки: y = 16, всё свисает вниз; X/Z — центр 0.
Лицо экранов — север (−Z). 16 px на блок.
Запуск: python create_hanging_tvs.py
"""
import base64, io, json, math, os, random, uuid
import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))


def hx(h):
    h = h.lstrip('#'); return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))


def shade(c, k):
    return tuple(max(0, min(255, int(v * k))) for v in c[:3])

PLASTIC = hx('#8a9384')      # серо-зелёный пластик
DARKP = hx('#4b524a')
METAL = hx('#7d828a'); DMETAL = hx('#3a3e45'); BLACK = hx('#16181c')
YELLOW = hx('#c9a43a'); RED = hx('#b8352d'); ORANGE = hx('#d66a2a')
G = [hx(c) for c in ('#041a0c', '#0b3a1a', '#1c8a3c', '#3fe36a', '#b8ffcf')]   # зелёный люминофор
CABLE = hx('#202227'); RUBBER = hx('#2d3036')


class Canvas:
    def __init__(self, w, h, c):
        self.w, self.h = w, h
        self.a = np.zeros((h, w, 4), np.uint8); self.a[:] = c[:3] + (255,)

    def p(self, x, y, c):
        x, y = int(round(x)), int(round(y))
        if 0 <= x < self.w and 0 <= y < self.h: self.a[y, x] = c[:3] + (255,)

    def rect(self, x0, y0, x1, y1, c):
        for y in range(int(y0), int(y1) + 1):
            for x in range(int(x0), int(x1) + 1): self.p(x, y, c)

    def line(self, x0, y0, x1, y1, c):
        n = int(max(abs(x1 - x0), abs(y1 - y0))) + 1
        for i in range(n):
            t = i / max(1, n - 1); self.p(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t, c)


def solid(col, top=None):
    def f(w, h, face):
        c = Canvas(w, h, top if (top and face == 'up') else col)
        if w > 1 and h > 1 and face not in ('up', 'down'):
            c.rect(0, 0, w - 1, 0, shade(col, 1.25)); c.rect(0, h - 1, w - 1, h - 1, shade(col, 0.72))
        return c
    return f


def cable_paint(col):
    def f(w, h, face):
        c = Canvas(w, h, col)
        for y in range(0, h, 4): c.rect(0, y, w - 1, y, shade(col, 1.4))
        return c
    return f

# ---------------- экраны (w×h — вся передняя грань рамки) ----------------

def bezel(screen, body, inset=2, bottom=3):
    """Передняя рамка: пластик, тёмный край экрана, скруглённые углы экрана, сам экран — screen(c, x0,y0,x1,y1)."""
    def f(w, h, face):
        c = Canvas(w, h, body)
        c.rect(0, 0, w - 1, 0, shade(body, 1.25)); c.rect(0, h - 1, w - 1, h - 1, shade(body, 0.7))
        x0, y0, x1, y1 = inset, inset, w - 1 - inset, h - 1 - bottom
        c.rect(x0 - 1, y0 - 1, x1 + 1, y1 + 1, shade(body, 0.55))
        c.rect(x0, y0, x1, y1, G[0])
        screen(c, x0, y0, x1, y1)
        for (x, y) in ((x0, y0), (x1, y0), (x0, y1), (x1, y1)): c.p(x, y, shade(body, 0.55))
        for y in range(y0, y1 + 1, 2):                          # строки развёртки
            for x in range(x0, x1 + 1):
                px = c.a[y, x, :3]; c.p(x, y, shade(tuple(int(v) for v in px), 0.82))
        return c
    return f


def scr_text(c, x0, y0, x1, y1):
    r = random.Random(3)
    for y in range(y0 + 1, y1, 2):
        x = x0 + 1
        while x < x1:
            L = r.randint(1, 3)
            if r.random() < 0.75: c.rect(x, y, min(x1 - 1, x + L - 1), y, G[3] if r.random() < 0.8 else G[4])
            x += L + 1


def scr_triangle(c, x0, y0, x1, y1):
    pts = [(x0 + 2, y1 - 1), (x1 - 1, y1 - 2), (x0 + (x1 - x0) * 0.6, y0 + 1)]
    for i in range(3): c.line(*pts[i], *pts[(i + 1) % 3], G[3])
    c.line(pts[0][0], pts[0][1], (pts[1][0] + pts[2][0]) / 2, (pts[1][1] + pts[2][1]) / 2, G[2])


def scr_grid(c, x0, y0, x1, y1):
    for x in range(x0, x1 + 1, 2):
        for y in range(y0, y1 + 1): c.p(x, y, G[1])
    for y in range(y0, y1 + 1, 2):
        for x in range(x0, x1 + 1): c.p(x, y, G[1])
    for x in range(x0, x1 + 1):                                   # заполненный график
        top = y1 - int((math.sin((x - x0) / 2.0) * 0.4 + 0.6) * (y1 - y0) * ((x - x0) / max(1, x1 - x0)))
        for y in range(max(top, y0), y1 + 1): c.p(x, y, G[3] if (x + y) % 2 else G[2])
    c.rect(x0, y0, x0 + 3, y0, G[4])


def scr_wave(c, x0, y0, x1, y1):
    cy = (y0 + y1) / 2
    for x in range(x0, x1 + 1):
        c.p(x, cy + math.sin((x - x0) / 1.3) * (y1 - y0) * 0.35, G[3])
    c.rect(x0, y1, x1, y1, G[1])


def scr_smile(c, x0, y0, x1, y1):
    c.rect(x0, y0, x1, y1, hx('#7fd85a'))
    for y in range(y0, y1 + 1, 2):
        for x in range(x0, x1 + 1): c.p(x, y, hx('#6cc44a'))
    w = x1 - x0
    c.rect(x0 + w * 0.3, y0 + 2, x0 + w * 0.3, y0 + 3, hx('#1e5a1a')); c.rect(x0 + w * 0.7, y0 + 2, x0 + w * 0.7, y0 + 3, hx('#1e5a1a'))
    my = y1 - 3
    c.rect(x0 + 2, my, x1 - 2, my, hx('#f4f8ee'))                 # зубы
    c.rect(x0 + 2, my + 1, x1 - 2, my + 1, hx('#1e5a1a')); c.rect(x0 + 3, my + 2, x1 - 3, my + 2, hx('#1e5a1a'))
    c.p(x0 + 1, my - 1, hx('#1e5a1a')); c.p(x1 - 1, my - 1, hx('#1e5a1a'))


def panel_buttons(col, lights=(RED, hx('#e0b030'))):
    def f(w, h, face):
        c = Canvas(w, h, col)
        c.rect(0, 0, w - 1, 0, shade(col, 1.25)); c.rect(0, h - 1, w - 1, h - 1, shade(col, 0.7))
        if face == 'north' and w >= 4:
            for i, lc in enumerate(lights): c.p(1 + i * 2, h // 2, lc)
            for x in range(1 + len(lights) * 2, w - 1, 2): c.p(x, h // 2, shade(col, 1.5))
        return c
    return f


def speaker(col):
    def f(w, h, face):
        c = solid(col)(w, h, face)
        if face in ('east', 'west'):
            for y in range(2, h - 2, 2): c.rect(2, y, w - 3, y, shade(col, 0.6))
        return c
    return f

# ---------------- модель ----------------
FACES = ('north', 'east', 'south', 'west', 'up', 'down')


class Model:
    def __init__(self, name, seed):
        self.name, self.seed, self.groups, self.els = name, seed, [], []

    def group(self, name, pivot, rot=(0, 0, 0), parent=None):
        self.groups.append(dict(name=name, pivot=list(pivot), rot=list(rot), parent=parent)); return name

    def box(self, name, group, f, t, paint, rot=(0, 0, 0), origin=None):
        if not isinstance(paint, dict): paint = {'all': paint}
        self.els.append(dict(name=name, group=group, f=list(f), t=list(t), paint=paint, rot=list(rot),
                             origin=list(origin or [(f[i] + t[i]) / 2 for i in range(3)])))

    def crt(self, g, name, cx, top, cz, w, h, d, screen, body=PLASTIC, visor=True, knobs=True, back=True):
        """Кинескопный монитор: корпус, рамка с экраном (север), сужающийся зад, козырёк, ручки сбоку.
        cx/cz — центр, top — верх корпуса."""
        x0, x1, y0, y1, z0, z1 = cx - w / 2, cx + w / 2, top - h, top, cz - d / 2, cz + d / 2
        self.box(f'{name}: рамка', g, [x0, y0, z0 - 1], [x1, y1, z0], {'north': bezel(screen, body), 'all': solid(body)})
        self.box(f'{name}: корпус', g, [x0 + 0.5, y0 + 0.5, z0], [x1 - 0.5, y1 - 0.5, z0 + d * 0.55], solid(body, shade(body, 1.1)))
        if back:
            self.box(f'{name}: кинескоп', g, [x0 + 2.5, y0 + 2, z0 + d * 0.55], [x1 - 2.5, y1 - 2, z1], solid(shade(body, 0.85)))
        if visor:
            self.box(f'{name}: козырёк', g, [x0 - 0.5, y1, z0 - 2], [x1 + 0.5, y1 + 0.6, z0 + 3], solid(shade(body, 0.9), shade(body, 1.15)))
        if knobs:
            self.box(f'{name}: ручка 1', g, [x1 - 0.7, y0 + 3, z0 + 1], [x1 + 0.4, y0 + 4.5, z0 + 2.5], solid(DMETAL))
            self.box(f'{name}: ручка 2', g, [x1 - 0.7, y0 + 5.5, z0 + 1], [x1 + 0.4, y0 + 7, z0 + 2.5], solid(DMETAL))

    def build(self):
        tiles = []
        for ei, e in enumerate(self.els):
            for face in FACES:
                dx, dy, dz = (e['t'][i] - e['f'][i] for i in range(3))
                w, h = {'north': (dx, dy), 'south': (dx, dy), 'east': (dz, dy), 'west': (dz, dy), 'up': (dx, dz), 'down': (dx, dz)}[face]
                w, h = max(1, round(w)), max(1, round(h))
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
                     "rotation": e['rot'], "origin": e['origin'],
                     "faces": {fc: {"uv": uv[(ei, fc)], "texture": 0} for fc in FACES}, "type": "cube", "uuid": uid()}
                    for ei, e in enumerate(self.els)]
        groups, nodes = [], {}
        for g in self.groups:
            u = uid()
            groups.append({"name": g['name'], "uuid": u, "export": True, "locked": False, "visibility": True,
                           "origin": g['pivot'], "rotation": g['rot'], "color": 0, "children": [], "reset": False,
                           "shade": True, "mirror_uv": False, "autouv": 0, "isOpen": True})
            nodes[g['name']] = {"uuid": u, "isOpen": True, "children": []}
            if g['parent']: nodes[g['parent']]['children'].append(nodes[g['name']])
        for ei, e in enumerate(self.els): nodes[e['group']]['children'].append(elements[ei]['uuid'])
        model = {"meta": {"format_version": "5.0", "model_format": "free", "box_uv": False}, "name": self.name,
                 "model_identifier": "", "visible_box": [2, 4, 0], "variable_placeholders": "", "variable_placeholder_buttons": [],
                 "timeline_setups": [], "unhandled_root_fields": {}, "resolution": {"width": W, "height": W},
                 "elements": elements, "groups": groups, "outliner": [nodes[g['name']] for g in self.groups if not g['parent']],
                 "textures": [{"path": "", "name": f"{self.name}.png", "folder": "", "namespace": "", "id": "0", "group": "",
                               "width": W, "height": W, "uv_width": W, "uv_height": W, "particle": True, "use_as_default": False,
                               "layers_enabled": False, "sync_to_project": "", "render_mode": "default", "render_sides": "auto",
                               "frame_time": 1, "frame_order_type": "loop", "frame_order": "", "frame_interpolate": False,
                               "visible": True, "internal": True, "saved": True, "uuid": uid(), "relative_path": f"{self.name}.png",
                               "mode": "bitmap", "source": "data:image/png;base64," + base64.b64encode(png).decode()}],
                 "animations": []}
        return model, png, atlas


def ceiling_plate(m, g, w=8, d=8):
    m.box('Потолочная пластина', g, [-w / 2, 15, -d / 2], [w / 2, 16, d / 2], solid(DMETAL, METAL))

# ---------------- 1. телевизор на двух проводах ----------------

def tv_on_cables():
    m = Model('Телевизор на проводах', 0x7E1E01)
    root = m.group('Крепление', [0, 16, 0])
    ceiling_plate(m, root, 14, 6)
    for s in (-1, 1):
        m.box(f'Кабель {"+X" if s > 0 else "−X"}', root, [s * 5 - 0.5, -16.5, -0.5], [s * 5 + 0.5, 15, 0.5], cable_paint(CABLE))
        m.box(f'Зажим {"+X" if s > 0 else "−X"}', root, [s * 5 - 1, 13, -1], [s * 5 + 1, 15, 1], solid(METAL))
    tv = m.group('Телевизор', [0, -16, 0], rot=(-14, 8, 4), parent=root)
    m.crt(tv, 'Монитор', 0, -16.5, 0, 16, 13, 13, scr_text)
    for s in (-1, 1):
        m.box(f'Ушко {"+X" if s > 0 else "−X"}', tv, [s * 5 - 1, -16.5, -1], [s * 5 + 1, -15.5, 1], solid(METAL))
    m.box('Кнопки', tv, [-6, -30.5, -7], [2, -29.5, -6], panel_buttons(DARKP))
    return m

# ---------------- 2. связка мониторов на трубе ----------------

def tv_cluster():
    m = Model('Связка мониторов', 0x7E1E02)
    root = m.group('Труба', [0, 16, 0])
    ceiling_plate(m, root, 10, 10)
    m.box('Труба', root, [-1.5, -20, -1.5], [1.5, 15, 1.5], solid(METAL))
    m.box('Хомут', root, [-2, 2, -2], [2, 4, 2], solid(DMETAL))
    m.box('Труба оранжевая', root, [-6, -14, 3], [-4.5, 15, 4.5], {'all': solid(ORANGE)})
    m.box('Хомут оранжевой', root, [-6.5, -2, 2.5], [-4, 0, 5], solid(METAL))
    m.box('Кабель тёмный', root, [4, -12, 3.5], [5, 15, 4.5], cable_paint(CABLE))
    m.box('Кабель тёмный 2', root, [-3, -10, -4], [-2.2, 15, -3.2], cable_paint(CABLE))
    m.box('Пульт на трубе', root, [-4, -20, -3.5], [4, -17, 1], {'north': panel_buttons(PLASTIC), 'all': solid(PLASTIC)})
    a = m.group('Монитор A', [-2, -22, 0], rot=(6, 28, -4), parent=root)
    m.crt(a, 'Монитор A', -9, -14, 0, 13, 10, 10, scr_text)
    m.box('Монитор A: держатель', a, [-3, -20, -1], [-2, -18, 1], solid(DMETAL))
    b = m.group('Монитор B', [2, -18, 0], rot=(-4, -32, 6), parent=root)
    m.crt(b, 'Монитор B', 9, -10, 1, 13, 10, 10, scr_triangle)
    m.box('Монитор B: держатель', b, [1.5, -16, -1], [2.6, -14, 1], solid(DMETAL))
    c = m.group('Монитор C', [0, -20, 0], rot=(22, -12, 0), parent=root)
    m.crt(c, 'Монитор C', 2, -21, -1, 13, 10, 10, scr_grid, visor=False)
    m.box('Пульт C', c, [-5, -33, -6], [5, -31, -2], {'north': panel_buttons(PLASTIC, (RED, RED)), 'all': solid(PLASTIC)})
    return m

# ---------------- 3. монитор на кронштейне ----------------

def tv_arm():
    m = Model('Монитор на кронштейне', 0x7E1E03)
    root = m.group('Стойка', [0, 16, 0])
    ceiling_plate(m, root, 9, 9)
    m.box('Мотор', root, [-3, 9, -3], [3, 15, 3], solid(DMETAL, METAL))
    m.box('Ребро мотора', root, [-3.5, 11, -3.5], [3.5, 12, 3.5], solid(METAL))
    m.box('Труба стойки', root, [-1.2, -5, -1.2], [1.2, 9, 1.2], solid(METAL))
    m.box('Шарнир', root, [-2.5, -8, -2.5], [2.5, -4, 2.5], solid(DMETAL))
    m.box('Кабель стойки', root, [1.4, -6, 1], [2.1, 9, 1.7], cable_paint(CABLE))
    arm = m.group('Рука', [0, -6, 0], rot=(40, 0, 0), parent=root)
    m.box('Рука', arm, [-1, -20, -1], [1, -6, 1], solid(METAL))
    m.box('Рука: кабель', arm, [1, -19, -0.4], [1.6, -7, 0.3], cable_paint(CABLE))
    m.box('Рука: шарнир', arm, [-2, -23, -2], [2, -19, 2], solid(DMETAL))
    tv = m.group('Монитор', [0, -21, 0], rot=(-52, 0, 0), parent=arm)
    m.box('Кронштейн: пластина', tv, [-2.5, -23, 1.5], [2.5, -19, 2.5], solid(DMETAL))
    m.crt(tv, 'Монитор', 0, -15, -4.5, 16, 14, 12, scr_grid)
    for s in (-1, 1):
        m.box(f'Боковая скоба {"+X" if s > 0 else "−X"}', tv, [s * 8 - 0.5, -26, -8], [s * 8 + 0.5, -18, -3], solid(DMETAL))
    box = m.group('Пульт', [0, -29, -4.5], rot=(12, 0, 0), parent=tv)   # 40 − 52 + 12 = 0: провода отвесно
    m.box('Пульт', box, [-7, -32, -8.5], [7, -28.3, -0.5], {'north': panel_buttons(METAL, (ORANGE, RED)), 'all': solid(METAL)})
    m.box('Пульт: ручки', box, [-1, -31.5, -9.1], [6, -30, -8.5], solid(DMETAL))
    for k, x in enumerate((-3, 0.5)):
        m.box(f'Провод {k + 1}', box, [x, -46, -4.9], [x + 0.8, -32, -4.1], cable_paint(hx('#b06a2a') if k else CABLE))
    m.box('Коробка', box, [-4.5, -50, -6.5], [2.5, -46, -2.5], {'north': panel_buttons(METAL, (ORANGE,)), 'all': solid(METAL)})
    m.box('Коробка 2', box, [-4.5, -53.5, -6.5], [2.5, -50, -2.5], {'north': panel_buttons(METAL, ()), 'all': solid(METAL)})
    return m

# ---------------- 4. весёлый жёлтый телевизор на цепи ----------------

def tv_happy():
    m = Model('Весёлый телевизор', 0x7E1E04)
    root = m.group('Цепь', [0, 16, 0])
    ceiling_plate(m, root, 6, 6)
    for k in range(6):                                                    # звенья цепи, через одно повёрнуты
        y = 15 - k * 3.6
        m.box(f'Звено {k + 1}', root, [-1.2, y - 3.6, -0.35], [1.2, y + 0.4, 0.35], solid(METAL),
              rot=(0, 90 if k % 2 else 0, 0), origin=[0, y - 1.6, 0])
    m.box('Крюк', root, [-0.6, -12.5, -0.6], [0.6, -6.3, 0.6], solid(DMETAL))
    tv = m.group('Телевизор', [0, -12, 0], rot=(-8, 18, 13), parent=root)
    # ручка-дуга сверху
    m.box('Ручка: верх', tv, [-5, -12.8, -1], [5, -11.8, 1], solid(hx('#8b8f6a')))
    for s in (-1, 1):
        m.box(f'Ручка: стойка {s}', tv, [s * 5 - 0.5, -17.3, -1], [s * 5 + 0.5, -11.8, 1], solid(hx('#8b8f6a')))
    m.crt(tv, 'Телевизор', 0, -16.5, 0, 16, 14, 12, scr_smile, body=YELLOW, knobs=False)
    m.box('Панель кнопок', tv, [-7, -30, -7.6], [7, -28.5, -6], {'north': panel_buttons(BLACK, (RED, RED, RED)), 'all': solid(BLACK)})
    m.box('Динамик', tv, [7.3, -29, -5], [8.4, -19, 3], speaker(shade(YELLOW, 0.8)))
    m.box('Крутилка 1', tv, [7.3, -18.5, -5], [8.4, -17.3, -3.8], solid(RED))
    m.box('Антенна', tv, [-7, -17.5, 0], [-6.4, -6, 0.6], solid(DMETAL), rot=(0, 0, 22.5), origin=[-6.7, -16.5, 0.3])
    m.box('Антенна: шарик', tv, [-11.3, -7.9, -0.3], [-10.1, -6.7, 0.9], solid(RED))
    return m

# ---------------- поза, рендер, проверки ----------------
CORNERS = {
    'north': lambda f, t: [(t[0], t[1], f[2]), (f[0], t[1], f[2]), (f[0], f[1], f[2]), (t[0], f[1], f[2])],
    'south': lambda f, t: [(f[0], t[1], t[2]), (t[0], t[1], t[2]), (t[0], f[1], t[2]), (f[0], f[1], t[2])],
    'east':  lambda f, t: [(t[0], t[1], t[2]), (t[0], t[1], f[2]), (t[0], f[1], f[2]), (t[0], f[1], t[2])],
    'west':  lambda f, t: [(f[0], t[1], f[2]), (f[0], t[1], t[2]), (f[0], f[1], t[2]), (f[0], f[1], f[2])],
    'up':    lambda f, t: [(f[0], t[1], f[2]), (t[0], t[1], f[2]), (t[0], t[1], t[2]), (f[0], t[1], t[2])],
    'down':  lambda f, t: [(f[0], f[1], t[2]), (t[0], f[1], t[2]), (t[0], f[1], f[2]), (f[0], f[1], f[2])],
}
NORMAL = {'north': (0, 0, -1), 'south': (0, 0, 1), 'east': (1, 0, 0), 'west': (-1, 0, 0), 'up': (0, 1, 0), 'down': (0, -1, 0)}
BG = hx('#1b2030')
LIGHT = np.array([-0.4, 0.7, -0.6]); LIGHT /= np.linalg.norm(LIGHT)
GLOWY = ('рамка',)


def rot_zyx(deg):
    x, y, z = (math.radians(d) for d in deg)
    Rx = np.array([[1, 0, 0], [0, math.cos(x), -math.sin(x)], [0, math.sin(x), math.cos(x)]])
    Ry = np.array([[math.cos(y), 0, math.sin(y)], [0, 1, 0], [-math.sin(y), 0, math.cos(y)]])
    Rz = np.array([[math.cos(z), -math.sin(z), 0], [math.sin(z), math.cos(z), 0], [0, 0, 1]])
    return Rz @ Ry @ Rx


def affine(R, o):
    M = np.eye(4); M[:3, :3] = R; M[:3, 3] = np.array(o, float) - R @ np.array(o, float); return M


def element_mats(model):
    """Матрица каждого элемента в позе по умолчанию: кости (вложенно) · поворот куба."""
    gname = {g['uuid']: g for g in model['groups']}; bm, own = {}, {}
    def walk(nd, parentM):
        g = gname[nd['uuid']]; M = parentM @ affine(rot_zyx(g['rotation']), g['origin']); bm[g['name']] = M
        for c in nd['children']:
            if isinstance(c, dict): walk(c, M)
            else: own[c] = M
    for nd in model['outliner']: walk(nd, np.eye(4))
    return {e['uuid']: own[e['uuid']] @ affine(rot_zyx(e['rotation']), e['origin']) for e in model['elements']}


def render(model, atlas, yaw, pitch, scale=6, size=(420, 600), cy=-8):
    Wd, Hd = size
    c_, s_ = math.cos(math.radians(yaw)), math.sin(math.radians(yaw))
    cp, sp = math.cos(math.radians(pitch)), math.sin(math.radians(pitch))
    def tr(p):
        x, y, z = p[0], p[1] - cy, p[2]
        x, z = x * c_ + z * s_, -x * s_ + z * c_
        y, z = y * cp - z * sp, z * cp + y * sp
        return np.array([Wd / 2 + x * scale, Hd / 2 - y * scale, z])
    out = np.zeros((Hd, Wd, 3), np.float32); out[:] = BG
    for x in range(0, Wd, 24): out[:, x] = (32, 40, 60)
    zb = np.full((Hd, Wd), -1e9); AW = atlas.shape[1]
    EM = element_mats(model)
    for e in model['elements']:
        M = EM[e['uuid']]
        for face, fd in e['faces'].items():
            TL, TR, BR, BL = [tr((M @ np.array([*p, 1.0]))[:3]) for p in CORNERS[face](e['from'], e['to'])]
            n = M[:3, :3] @ np.array(NORMAL[face], float)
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
            col = atlas[vv, uu, :3].astype(np.float32)
            k = 0.55 + 0.45 * max(0.0, float(n @ LIGHT))
            if face == 'north' and e['name'].endswith('рамка'):                   # экран светится
                lum = col.max(axis=2, keepdims=True)
                k = np.where((col[..., 1:2] > col[..., 0:1] + 20) & (lum > 30), 1.0, k)
            o_ = out[y0:y1 + 1, x0:x1 + 1]; o_[win] = (col * k)[win]; sub[win] = depth[win]
    return Image.fromarray(np.clip(out, 0, 255).astype(np.uint8))


def obb(e, M):
    c = (np.array(e['from'], float) + np.array(e['to'], float)) / 2
    return (M @ np.array([*c, 1.0]))[:3], M[:3, :3], (np.array(e['to'], float) - np.array(e['from'], float)) / 2


def touch(a, b):
    ca, Ra, ha = a; cb, Rb, hb = b; d = cb - ca
    for ax in [Ra[:, i] for i in range(3)] + [Rb[:, i] for i in range(3)] + [np.cross(Ra[:, i], Rb[:, j]) for i in range(3) for j in range(3)]:
        nl = np.linalg.norm(ax)
        if nl < 1e-9: continue
        ax = ax / nl
        if abs(d @ ax) > sum(ha[i] * abs(Ra[:, i] @ ax) for i in range(3)) + sum(hb[i] * abs(Rb[:, i] @ ax) for i in range(3)) + 1e-4:
            return False
    return True


def checks(pm, pp, name):
    m = json.load(open(pm, encoding='utf-8')); rep = {'json_reload': m['name'] == name and m['meta']['model_format'] == 'free'}
    rep['png_bytes_equal'] = base64.b64decode(m['textures'][0]['source'].split(',', 1)[1]) == open(pp, 'rb').read()
    at = Image.open(pp).convert('RGBA'); rep['atlas'] = list(at.size)
    uu = [e['uuid'] for e in m['elements']] + [g['uuid'] for g in m['groups']]
    rep['uuids_unique'] = len(uu) == len(set(uu))
    rep['face_problems'] = [(e['name'], f) for e in m['elements'] for f, fd in e['faces'].items()
                            if at.crop(tuple(fd['uv'])).getchannel('A').getextrema() != (255, 255)]
    EM = element_mats(m); E = m['elements']; O = [obb(e, EM[e['uuid']]) for e in E]
    seen, st = {0}, [0]
    while st:
        k = st.pop()
        for j in range(len(E)):
            if j not in seen and touch(O[k], O[j]): seen.add(j); st.append(j)
    rep['connected'] = len(seen) == len(E); rep['isolated'] = [E[j]['name'] for j in range(len(E)) if j not in seen]
    pts = np.array([(EM[e['uuid']] @ np.array([*p, 1.0]))[:3] for e in E for f in FACES for p in CORNERS[f](e['from'], e['to'])])
    rep['bounds_blocks'] = {'min': (pts.min(0) / 16).round(2).tolist(), 'max': (pts.max(0) / 16).round(2).tolist()}
    rep['top_at_ceiling'] = bool(abs(pts[:, 1].max() - 16) < 1e-6)
    rep['elements'] = len(E)
    rep['level'] = 'Проверены JSON, UV, альфа, стыки с учётом наклонов костей и программные рендеры. В Blockbench и в игре не открывалось.'
    return rep


def main():
    pv = os.path.join(HERE, 'превью'); os.makedirs(pv, exist_ok=True)
    shots = []
    for mk in (tv_on_cables, tv_cluster, tv_arm, tv_happy):
        mdl = mk(); model, png, atlas = mdl.build()
        pm = os.path.join(HERE, f'{mdl.name}.bbmodel'); pp = os.path.join(HERE, f'{mdl.name}.png')
        json.dump(model, open(pm, 'w', encoding='utf-8'), ensure_ascii=False, indent=1); open(pp, 'wb').write(png)
        for k, v in {'спереди': (200, 10), 'сбоку': (250, 10), 'сзади': (20, 10)}.items():
            im = render(model, atlas, *v); im.save(os.path.join(pv, f'{mdl.name} — {k}.png'))
            if k == 'спереди': shots.append(im)
        rep = checks(pm, pp, mdl.name)
        json.dump(rep, open(os.path.join(pv, f'{mdl.name} — проверки.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
        print(mdl.name, json.dumps({k: v for k, v in rep.items() if k != 'level'}, ensure_ascii=False))
    sheet = Image.new('RGB', (420 * 4, 600), BG)
    for i, im in enumerate(shots): sheet.paste(im, (420 * i, 0))
    sheet.save(os.path.join(HERE, 'Обзор.png'))


if __name__ == '__main__':
    main()
