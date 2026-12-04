"""Генератор «Космический верстак» 2×2 блока, высота 1,5 блока — сборочная станция.

Блок java_block: X и Z от −8 до 24 (центр 2×2 на блоке установки), Y от 0 до 24.
Плотность 16 px на блок (как у ванильных блоков), атлас 128×128.
Запуск: python create_space_workbench_2x2.py — пишет .bbmodel, PNG, превью и проверки рядом со скриптом.
"""
import base64, io, json, math, os, uuid
import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
NAME = "Космический верстак"
ATLAS = 128
NS = uuid.UUID(int=0x5EED_BE7E)
CX, CY, CZ = 8, 12, 8          # центр модели для превью


def hexc(h):
    h = h.lstrip('#'); return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4)) + (255,)

HULL = [hexc(c) for c in ('#10151f', '#1d2534', '#2d384c', '#435069')]
PANEL = [hexc(c) for c in ('#5a6c88', '#8399b6', '#b3c5dc', '#e2ecf6')]
GLOW = [hexc(c) for c in ('#0c2a55', '#1c86dc', '#55cfff', '#c6f4ff')]
P = {'0': HULL[0], '1': HULL[1], '2': HULL[2], '3': HULL[3],
     'a': PANEL[0], 'b': PANEL[1], 'c': PANEL[2], 'd': PANEL[3],
     'g': GLOW[0], 'h': GLOW[1], 'i': GLOW[2], 'j': GLOW[3], 'o': hexc('#e08a2c')}

# ---------------- рисование граней (строки символов, 1 символ = 1 px = 1/16 блока) ----------------

def fill(w, h, ch):
    return [ch * w for _ in range(h)]


def put(rows, x, y, s):
    r = rows[y]; rows[y] = r[:x] + s + r[x + len(s):]


def rect(rows, x0, y0, x1, y1, ch):
    for y in range(y0, y1):
        put(rows, x0, y, ch * (x1 - x0))


def frame(rows, x0, y0, x1, y1, ch):
    put(rows, x0, y0, ch * (x1 - x0)); put(rows, x0, y1 - 1, ch * (x1 - x0))
    for y in range(y0, y1): put(rows, x0, y, ch); put(rows, x1 - 1, y, ch)


def panel(w, h):
    """Светлая панель: светлый верх, тень снизу и справа."""
    r = fill(w, h, 'c')
    put(r, 0, 0, 'd' * w)
    for y in range(h): put(r, w - 1, y, 'b')
    put(r, 0, h - 1, 'a' * w)
    return r


def dark(w, h):
    r = fill(w, h, '1'); frame(r, 0, 0, w, h, '2'); put(r, 0, 0, '3' * w)
    return r


def dashes(w, a='i', b='h', period=4):
    return ''.join(b if x % period == period - 1 else a for x in range(w))


def base_side(w):
    return [''.join('h' if x % 8 == 3 else '3' for x in range(w))]


def base_up():
    r = fill(32, 32, '1'); frame(r, 0, 0, 32, 32, '3')
    for x in range(12, 24, 3): put(r, x, 4, 'h')          # подсветка пола под столом
    return r


def cab_front():
    r = panel(8, 10)
    for y0 in (1, 5):                                     # два ящика
        rect(r, 1, y0, 7, y0 + 3, '2'); put(r, 2, y0 + 1, 'hiih')
        put(r, 1, y0 + 3, 'aaaaaa')
    return r


def cab_side():
    r = panel(28, 10)
    for x in (9, 18):
        for y in range(1, 9): put(r, x, y, 'a')
    for y in (3, 5, 7): put(r, 11, y, '1111')             # вентиляция
    put(r, 3, 3, 'h'); put(r, 3, 5, 'h'); put(r, 3, 7, 'o')   # индикаторы
    put(r, 22, 2, 'ii'); put(r, 22, 3, 'hh')
    return r


def leg_ns():
    r = fill(6, 10, '1'); put(r, 0, 0, '3333'+'22')
    for y in range(1, 9): put(r, 2, y, 'ih')
    put(r, 0, 9, '111111')
    return r


def leg_ew():
    r = dark(8, 10)
    put(r, 3, 3, 'hh'); put(r, 3, 6, 'hh')
    return r


def top_up():
    r = panel(32, 32)
    rect(r, 2, 12, 22, 20, '2'); frame(r, 2, 12, 22, 20, 'a')     # тёмный рабочий коврик
    put(r, 6, 15, 'h'); put(r, 12, 17, 'h'); put(r, 17, 14, 'h')
    for x, y in ((1, 1), (30, 1), (1, 30), (30, 30)): put(r, x, y, '3')   # болты
    put(r, 2, 29, dashes(28, 'b', 'a', 7))                        # шов у задней кромки
    return r


def top_front(w):
    return ['d' * (w - 1) + 'b', dashes(w)]


def ring(size, ring_ch='i', core_ch='j', bg='g'):
    c = (size - 1) / 2; rows = []
    for y in range(size):
        s = ''
        for x in range(size):
            d = math.hypot(x - c, y - c)
            s += ring_ch if c - 0.7 <= d <= c + 0.3 else core_ch if d < 0.8 else 'h' if 1.3 <= d <= 1.9 else bg
        rows.append(s)
    return rows


def scr_front():
    r = fill(28, 10, 'g'); frame(r, 0, 0, 28, 10, 'a')
    for i, row in enumerate(ring(7)): put(r, 2, 1 + i + 1 - 1, row) if i < 8 else None
    put(r, 12, 2, 'jjjjjjj'); put(r, 12, 3, 'hhhhh')
    put(r, 12, 5, 'jjjjjjjjj'); put(r, 12, 6, 'hhh')
    for k, hgt in enumerate((1, 3, 2, 4, 3)):              # столбцы диаграммы
        for y in range(8 - hgt, 8): put(r, 21 + k, y, 'i')
    put(r, 25, 1, 'o'); put(r, 26, 1, 'd')
    return r


def scr_back():
    r = panel(28, 10)
    for y in (3, 5, 7): put(r, 9, y, '1' * 10)
    return r


def pad_up():
    r = fill(8, 8, 'g')
    for k, ch in enumerate('hijh'):
        if k < 4: frame(r, k, k, 8 - k, 8 - k, ch)
    return r


def tray_up():
    r = fill(6, 8, '1'); frame(r, 0, 0, 6, 8, '3')
    put(r, 1, 2, 'h'); put(r, 3, 3, 'c'); put(r, 2, 5, 'o'); put(r, 4, 6, 'i')
    return r

TEX = {
    'base_ns': base_side(32), 'base_ew': base_side(32), 'base_up': base_up(), 'base_dn': fill(32, 32, '1'),
    'cab_front': cab_front(), 'cab_side': cab_side(),
    'leg_ns': leg_ns(), 'leg_ew': leg_ew(),
    'top_front': top_front(32), 'top_back': ['c' * 31 + 'b', 'a' * 32], 'top_ew': top_front(32),
    'top_up': top_up(), 'top_dn': dark(32, 32),
    'scr_front': scr_front(), 'scr_back': scr_back(), 'scr_ew': fill(1, 10, 'a'), 'scr_ud': fill(28, 1, 'a'),
    'brace': panel(2, 4), 'brace_up': ['db', 'bb'],
    'arm_base_s': ['3o33o3'], 'arm_base_up': (lambda r: (rect(r, 2, 2, 4, 4, '2'), r)[1])(panel(6, 6)),
    'arm_post': ['cb', 'cb', 'cb', '22', 'cb', 'cb', 'ab'], 'arm_post_up': ['db', 'bb'],
    'arm_boom_ns': ['dddddddb', 'aaaaaaaa'], 'arm_boom_ew': ['db', 'ab'], 'arm_boom_ud': ['bbbbbbbb', 'aaaaaaaa'],
    'arm_head': ['32', '22', '21'], 'arm_head_dn': ['22', '22'],
    'tip_s': ['ji'], 'tip_dn': ['jj', 'ji'],
    'pad_up': pad_up(), 'pad_s': ['aiiiiiia'],
    'holo': ['jjjj', 'jiij', 'jiij', 'jjjj'],
    'tray_ns': ['3hh3o3'], 'tray_ew': ['3333h333'], 'tray_up': tray_up(),
    'hid': ['1'],
}

# ---------------- геометрия ----------------
SIDES = ('north', 'east', 'south', 'west')
ELEMENTS = []


def el(name, group, f, t, faces, rot=None, origin=None):
    ELEMENTS.append(dict(name=name, group=group, f=f, t=t, faces=faces, rot=rot, origin=origin or [8, 8, 8]))


def box(ns, ew, up, down='hid'):
    return {'north': ns, 'south': ns, 'east': ew, 'west': ew, 'up': up, 'down': down}

el('Основание', 'Корпус', [-8, 0, -8], [24, 1, 24], box('base_ns', 'base_ew', 'base_up', 'base_dn'))
el('Тумба', 'Корпус', [-7, 1, -6], [1, 11, 22], box('cab_front', 'cab_side', 'hid'))
el('Тумба: цоколь', 'Корпус', [-7, 11, -6], [1, 12, 22], box('px_line_ns', 'px_line_ew', 'hid'))
el('Опора', 'Корпус', [16, 1, 4], [22, 12, 12], box('leg_ns2', 'leg_ew2', 'hid'))
el('Столешница', 'Корпус', [-8, 12, -8], [24, 14, 24],
   {'north': 'top_front', 'south': 'top_back', 'east': 'top_ew', 'west': 'top_ew', 'up': 'top_up', 'down': 'top_dn'})
el('Лоток деталей', 'Корпус', [-6, 14, -4], [0, 15, 4], box('tray_ns', 'tray_ew', 'tray_up'))
el('Экран', 'Экран', [-6, 14, 18], [22, 24, 19],
   {'north': 'scr_front', 'south': 'scr_back', 'east': 'scr_ew', 'west': 'scr_ew', 'up': 'scr_ud', 'down': 'scr_ud'},
   rot=('x', 22.5), origin=[8, 14, 18.5])
el('Кронштейн левый', 'Экран', [-4, 14, 20], [-2, 18, 22], box('brace', 'brace', 'brace_up'))
el('Кронштейн правый', 'Экран', [18, 14, 20], [20, 18, 22], box('brace', 'brace', 'brace_up'))
el('Основание манипулятора', 'Манипулятор', [16, 14, -4], [22, 15, 2], box('arm_base_s', 'arm_base_s', 'arm_base_up'))
el('Стойка манипулятора', 'Манипулятор', [18, 15, -2], [20, 22, 0], box('arm_post', 'arm_post', 'arm_post_up'))
el('Стрела', 'Манипулятор', [10, 20, -2], [18, 22, 0], box('arm_boom_ns', 'arm_boom_ew', 'arm_boom_ud', 'arm_boom_ud'))
el('Головка', 'Манипулятор', [10, 17, -2], [12, 20, 0], box('arm_head', 'arm_head', 'hid', 'arm_head_dn'))
el('Резец', 'Манипулятор', [10, 16, -2], [12, 17, 0], box('tip_s', 'tip_s', 'hid', 'tip_dn'))
el('Площадка проектора', 'Проектор', [2, 14, -4], [10, 15, 4], box('pad_s', 'pad_s', 'pad_up'))
el('Голограмма детали', 'Проектор', [4, 16, -2], [8, 20, 2], box('holo', 'holo', 'holo', 'holo'),
   rot=('y', 45), origin=[6, 18, 0])
FLOATING = {'Голограмма детали'}     # парит намеренно — проекция над площадкой
GLOWING = {'Резец', 'Голограмма детали', 'Площадка проектора'}

TEX['px_line_ns'] = ['a' * 8]
TEX['px_line_ew'] = ['a' * 28]
TEX['leg_ns2'] = leg_ns() + ['111111']
TEX['leg_ew2'] = leg_ew() + ['11111111']


def face_size(f, t, face):
    dx, dy, dz = (t[i] - f[i] for i in range(3))
    return {'north': (dx, dy), 'south': (dx, dy), 'east': (dz, dy), 'west': (dz, dy), 'up': (dx, dz), 'down': (dx, dz)}[face]


def build_atlas():
    atlas = np.zeros((ATLAS, ATLAS, 4), np.uint8); rects = {}
    x = y = shelf = 0
    for key, rows in sorted(TEX.items(), key=lambda kv: (-len(kv[1]), -len(kv[1][0]))):
        assert len(set(map(len, rows))) == 1, key
        h, w = len(rows), len(rows[0])
        if x + w > ATLAS: x = 0; y += shelf + 1; shelf = 0
        assert y + h <= ATLAS, 'атлас переполнен'
        for yy, r in enumerate(rows):
            for xx, ch in enumerate(r): atlas[y + yy, x + xx] = P[ch]
        rects[key] = (x, y, w, h); x += w + 1; shelf = max(shelf, h)
    return atlas, rects

DISPLAY = {   # модель 2×2 блока — уменьшена вдвое относительно обычного блока
    "thirdperson_righthand": {"rotation": [75, 45, 0], "translation": [0, 2.5, 0], "scale": [0.2, 0.2, 0.2]},
    "thirdperson_lefthand": {"rotation": [75, 45, 0], "translation": [0, 2.5, 0], "scale": [0.2, 0.2, 0.2]},
    "firstperson_righthand": {"rotation": [0, 45, 0], "scale": [0.22, 0.22, 0.22]},
    "firstperson_lefthand": {"rotation": [0, 225, 0], "scale": [0.22, 0.22, 0.22]},
    "ground": {"translation": [0, 3, 0], "scale": [0.14, 0.14, 0.14]},
    "gui": {"rotation": [30, 225, 0], "translation": [0, -1, 0], "scale": [0.31, 0.31, 0.31]},
    "fixed": {"scale": [0.28, 0.28, 0.28]},
}


def make_model():
    atlas, rects = build_atlas()
    buf = io.BytesIO(); Image.fromarray(atlas, 'RGBA').save(buf, 'PNG', optimize=True); png = buf.getvalue()
    n = [0]
    def uid():
        n[0] += 1; return str(uuid.uuid5(NS, f'{NAME}-2x2-{n[0]}'))
    elements = []
    for ei, e in enumerate(ELEMENTS):
        faces = {}
        for face in ('north', 'east', 'south', 'west', 'up', 'down'):
            key = e['faces'][face]; x, y, w, h = rects[key]
            if key != 'hid':
                assert (w, h) == face_size(e['f'], e['t'], face), (e['name'], face, (w, h), face_size(e['f'], e['t'], face))
            faces[face] = {"uv": [x, y, x + w, y + h], "texture": 0}
        rot = [0, 0, 0]
        if e['rot']: rot['xyz'.index(e['rot'][0])] = e['rot'][1]
        elements.append({"name": e['name'], "box_uv": False, "rescale": False, "locked": False,
                         "render_order": "default", "allow_mirror_modeling": True, "from": e['f'], "to": e['t'],
                         "autouv": 0, "color": ei % 8, "rotation": rot, "origin": e['origin'], "faces": faces,
                         "type": "cube", "uuid": uid()})
    groups = []
    for g in ('Корпус', 'Экран', 'Манипулятор', 'Проектор'):
        groups.append({"name": g, "origin": [8, 8, 8], "color": 0, "uuid": uid(), "export": True, "mirror_uv": False,
                       "isOpen": True, "locked": False, "visibility": True, "autouv": 0,
                       "children": [elements[i]['uuid'] for i, e in enumerate(ELEMENTS) if e['group'] == g]})
    model = {
        "meta": {"format_version": "5.0", "model_format": "java_block", "box_uv": False},
        "name": NAME, "model_identifier": "", "visible_box": [2, 1.5, 0], "variable_placeholders": "",
        "variable_placeholder_buttons": [], "timeline_setups": [], "unhandled_root_fields": {},
        "resolution": {"width": ATLAS, "height": ATLAS}, "elements": elements, "outliner": groups,
        "textures": [{"path": "", "name": f"{NAME}.png", "folder": "block", "namespace": "", "id": "0", "group": "",
                      "width": ATLAS, "height": ATLAS, "uv_width": ATLAS, "uv_height": ATLAS, "particle": True,
                      "use_as_default": False, "layers_enabled": False, "sync_to_project": "", "render_mode": "default",
                      "render_sides": "auto", "frame_time": 1, "frame_order_type": "loop", "frame_order": "",
                      "frame_interpolate": False, "visible": True, "internal": True, "saved": True, "uuid": uid(),
                      "relative_path": f"{NAME}.png", "mode": "bitmap",
                      "source": "data:image/png;base64," + base64.b64encode(png).decode()}],
        "display": DISPLAY,
    }
    return model, png, atlas

# ---------------- рендер (повороты кубов как в Blockbench: R = Rz·Ry·Rx вокруг origin) ----------------
CORNERS = {
    'north': lambda f, t: [(t[0], t[1], f[2]), (f[0], t[1], f[2]), (f[0], f[1], f[2]), (t[0], f[1], f[2])],
    'south': lambda f, t: [(f[0], t[1], t[2]), (t[0], t[1], t[2]), (t[0], f[1], t[2]), (f[0], f[1], t[2])],
    'east':  lambda f, t: [(t[0], t[1], t[2]), (t[0], t[1], f[2]), (t[0], f[1], f[2]), (t[0], f[1], t[2])],
    'west':  lambda f, t: [(f[0], t[1], f[2]), (f[0], t[1], t[2]), (f[0], f[1], t[2]), (f[0], f[1], f[2])],
    'up':    lambda f, t: [(f[0], t[1], f[2]), (t[0], t[1], f[2]), (t[0], t[1], t[2]), (f[0], t[1], t[2])],
    'down':  lambda f, t: [(f[0], f[1], t[2]), (t[0], f[1], t[2]), (t[0], f[1], f[2]), (f[0], f[1], f[2])],
}
NORMAL = {'north': (0, 0, -1), 'south': (0, 0, 1), 'east': (1, 0, 0), 'west': (-1, 0, 0), 'up': (0, 1, 0), 'down': (0, -1, 0)}
BG = (16, 20, 30)
LIGHT = np.array([-0.3, 0.85, -0.45]); LIGHT /= np.linalg.norm(LIGHT)


def rot_zyx(deg):
    x, y, z = (math.radians(d) for d in deg)
    Rx = np.array([[1, 0, 0], [0, math.cos(x), -math.sin(x)], [0, math.sin(x), math.cos(x)]])
    Ry = np.array([[math.cos(y), 0, math.sin(y)], [0, 1, 0], [-math.sin(y), 0, math.cos(y)]])
    Rz = np.array([[math.cos(z), -math.sin(z), 0], [math.sin(z), math.cos(z), 0], [0, 0, 1]])
    return Rz @ Ry @ Rx


def render(model, atlas, yaw, pitch, scale=10, size=520, textured=True):
    cy, sy = math.cos(math.radians(yaw)), math.sin(math.radians(yaw))
    cp, sp = math.cos(math.radians(pitch)), math.sin(math.radians(pitch))
    def tr(p):
        x, y, z = p[0] - CX, p[1] - CY, p[2] - CZ
        x, z = x * cy + z * sy, -x * sy + z * cy
        y, z = y * cp - z * sp, z * cp + y * sp
        return np.array([size / 2 + x * scale, size / 2 - y * scale, z])
    out = np.zeros((size, size, 3), np.float32); out[:] = BG
    zb = np.full((size, size), -1e9)
    for e in model['elements']:
        R = rot_zyx(e['rotation']); o = np.array(e['origin'], float)
        for face, fd in e['faces'].items():
            pts = [R @ (np.array(p, float) - o) + o for p in CORNERS[face](e['from'], e['to'])]
            n = R @ np.array(NORMAL[face], float)
            TL, TR, BR, BL = [tr(p) for p in pts]
            A = TR[:2] - TL[:2]; B = BL[:2] - TL[:2]
            if A[0] * B[1] - A[1] * B[0] <= 1e-6: continue
            Mi = np.linalg.inv(np.array([[A[0], B[0]], [A[1], B[1]]]))
            P_ = np.array([TL, TR, BR, BL])
            x0, x1 = int(max(0, P_[:, 0].min())), int(min(size - 1, P_[:, 0].max() + 1))
            y0, y1 = int(max(0, P_[:, 1].min())), int(min(size - 1, P_[:, 1].max() + 1))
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
                uu = np.clip(np.floor(u0 + a * (u1 - u0)), 0, ATLAS - 1).astype(int)
                vv = np.clip(np.floor(v0 + b * (v1 - v0)), 0, ATLAS - 1).astype(int)
                col = atlas[vv, uu, :3].astype(np.float32)
            else:
                col = np.full(a.shape + (3,), 150.0)
            shade = 1.0 if (textured and e['name'] in GLOWING) else 0.5 + 0.5 * max(0.0, float(n @ LIGHT))
            o_ = out[y0:y1 + 1, x0:x1 + 1]; o_[win] = (col * shade)[win]; sub[win] = depth[win]
    return Image.fromarray(np.clip(out, 0, 255).astype(np.uint8))

# ---------------- проверки ----------------

def obb_touch(a, b):
    """Пересечение/касание двух (возможно повёрнутых) кубов — теорема о разделяющей оси."""
    def obb(e):
        R = rot_zyx(e['rotation']); o = np.array(e['origin'], float)
        c = (np.array(e['from'], float) + np.array(e['to'], float)) / 2
        return R @ (c - o) + o, R, (np.array(e['to'], float) - np.array(e['from'], float)) / 2
    ca, Ra, ha = obb(a); cb, Rb, hb = obb(b)
    axes = [Ra[:, i] for i in range(3)] + [Rb[:, i] for i in range(3)] + \
           [np.cross(Ra[:, i], Rb[:, j]) for i in range(3) for j in range(3)]
    d = cb - ca
    for ax in axes:
        nrm = np.linalg.norm(ax)
        if nrm < 1e-9: continue
        ax = ax / nrm
        ra = sum(ha[i] * abs(Ra[:, i] @ ax) for i in range(3)); rb = sum(hb[i] * abs(Rb[:, i] @ ax) for i in range(3))
        if abs(d @ ax) > ra + rb + 1e-6: return False
    return True


def checks(pm, pp):
    rep = {}
    m = json.load(open(pm, encoding='utf-8'))
    rep['json_reload'] = m['name'] == NAME
    rep['png_bytes_equal'] = base64.b64decode(m['textures'][0]['source'].split(',', 1)[1]) == open(pp, 'rb').read()
    at = Image.open(pp).convert('RGBA')
    rep['resolution_ok'] = m['resolution'] == {"width": ATLAS, "height": ATLAS} and at.size == (ATLAS, ATLAS)
    uu = [e['uuid'] for e in m['elements']] + [g['uuid'] for g in m['outliner']] + [m['textures'][0]['uuid']]
    rep['uuids_unique'] = len(uu) == len(set(uu))
    rep['outliner_refs_ok'] = sorted(c for g in m['outliner'] for c in g['children']) == sorted(e['uuid'] for e in m['elements'])
    lo = np.min([e['from'] for e in m['elements']], axis=0); hi = np.max([e['to'] for e in m['elements']], axis=0)
    rep['bounds'] = {'from': lo.tolist(), 'to': hi.tolist(), 'blocks': ((hi - lo) / 16).tolist()}
    rep['java_range_ok'] = bool(lo.min() >= -16 and hi.max() <= 32)
    bad = []
    for e in m['elements']:
        if not all(e['from'][i] < e['to'][i] for i in range(3)): bad.append((e['name'], 'size'))
        nz = [r for r in e['rotation'] if r]
        if len(nz) > 1 or any(abs(r) not in (22.5, 45) for r in nz): bad.append((e['name'], 'rotation java'))
        if len(e['faces']) != 6: bad.append((e['name'], 'faces'))
        for f, fd in e['faces'].items():
            l, tp, r, bt = fd['uv']
            if fd['texture'] != 0 or not (0 <= l < r <= ATLAS and 0 <= tp < bt <= ATLAS): bad.append((e['name'], f, 'uv'))
            elif at.crop((l, tp, r, bt)).getchannel('A').getextrema() != (255, 255): bad.append((e['name'], f, 'alpha'))
    rep['face_problems'] = bad
    E = [e for e in m['elements'] if e['name'] not in FLOATING]
    seen, st = {0}, [0]
    while st:
        k = st.pop()
        for j in range(len(E)):
            if j not in seen and obb_touch(E[k], E[j]): seen.add(j); st.append(j)
    rep['connected_3d'] = len(seen) == len(E)
    rep['isolated'] = [E[j]['name'] for j in range(len(E)) if j not in seen]
    rep['floating_on_purpose'] = sorted(FLOATING)
    rep['element_count'] = len(m['elements'])
    rep['level'] = 'Проверены JSON, UV, альфа, повороты java, диапазон координат, связность и программные рендеры. В Blockbench и в игре не открывалось.'
    return rep


def main():
    model, png, atlas = make_model()
    pm = os.path.join(HERE, f'{NAME}.bbmodel'); pp = os.path.join(HERE, f'{NAME}.png')
    with open(pm, 'w', encoding='utf-8') as fh: json.dump(model, fh, ensure_ascii=False, indent=1)
    open(pp, 'wb').write(png)
    pv = os.path.join(HERE, 'превью'); os.makedirs(pv, exist_ok=True)
    for fn in os.listdir(pv): os.remove(os.path.join(pv, fn))
    views = {'общий': (215, 24), 'спереди': (180, 0), 'сбоку': (-90, 0), 'сверху': (215, 60), 'сзади-сбоку': (35, 24)}
    imgs = {k: render(model, atlas, *v) for k, v in views.items()}
    for k, im in imgs.items(): im.save(os.path.join(pv, f'{NAME} — {k}.png'))
    render(model, atlas, 215, 24, textured=False).save(os.path.join(pv, f'{NAME} — силуэт без текстуры.png'))
    render(model, atlas, 215, 24, scale=0.75, size=32).resize((128, 128), Image.Resampling.NEAREST).save(
        os.path.join(pv, f'{NAME} — размер иконки.png'))
    sheet = Image.new('RGB', (520 * 3, 520 * 2), BG)
    for i, k in enumerate(('общий', 'спереди', 'сбоку', 'сверху', 'сзади-сбоку')):
        sheet.paste(imgs[k], ((i % 3) * 520, (i // 3) * 520))
    sheet.paste(Image.open(pp).convert('RGBA').resize((448, 448), Image.Resampling.NEAREST), (2 * 520 + 36, 520 + 36))
    sheet.save(os.path.join(HERE, 'Обзор.png'))
    rep = checks(pm, pp)
    json.dump(rep, open(os.path.join(pv, f'{NAME} — проверки.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    print(json.dumps({k: v for k, v in rep.items() if k != 'level'}, ensure_ascii=False))


if __name__ == '__main__':
    main()
