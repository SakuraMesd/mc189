"""Анимированный «Космический верстак» 2×2×1,5 — формат Blockbench «free» 5.0 (кости + анимация idle),
как понимает мод Hoka Odyssey (client/core model/BbModel, BbAnimation, Pose). Геометрия и текстура — из
create_space_workbench_2x2.py; дополнительно — искры под резцом.

Пишет: «Космический верстак.bbmodel» (анимированный), «Космический верстак (статичный).bbmodel» (java_block),
PNG, превью, GIF анимации, проверки.
"""
import base64, copy, json, math, os, uuid
import numpy as np
from PIL import Image
import create_space_workbench_2x2 as W

HERE = W.HERE
NAME = W.NAME
NS = uuid.UUID(int=0x5EED_BE7F)
LEN = 4.0

W.TEX['spark'] = ['j']
W.TEX['rod'] = ['c', 'b']
W.GLOWING |= {'Искра 1', 'Искра 2', 'Искра 3', 'Искра 4'}

# кость: (пивот, родитель, элементы)
BONES = {
    'Корпус': ([8, 0, 8], None, ['Основание', 'Тумба', 'Тумба: цоколь', 'Опора', 'Столешница', 'Лоток деталей',
                                  'Площадка проектора', 'Основание манипулятора']),
    'Экран': ([8, 14, 18.5], None, ['Экран', 'Кронштейн левый', 'Кронштейн правый']),
    'Манипулятор': ([19, 15, -1], None, ['Стойка манипулятора', 'Стрела', 'Шток']),
    'Головка': ([11, 20, -1], 'Манипулятор', ['Головка', 'Резец']),
    'Искры': ([11, 16, -1], 'Головка', ['Искра 1', 'Искра 2', 'Искра 3', 'Искра 4']),
    'Голограмма': ([6, 18, 0], None, ['Голограмма детали']),
}
SPARKS = [('Искра 1', [9.25, 15.25, -2.75]), ('Искра 2', [12.25, 15.25, -2.75]),
          ('Искра 3', [9.25, 15.25, 0.25]), ('Искра 4', [12.25, 15.25, 0.25])]


def K(ch, t, x, y, z, ip='linear'):
    return dict(channel=ch, time=t, x=x, y=y, z=z, interp=ip)

HIDE, SHOW = 0.01, 1.0
ANIM = {
    # поворот к детали слева/справа, пауза, обратно
    'Манипулятор': [K('rotation', t, 0, a, 0, 'catmullrom') for t, a in
                    ((0, 0), (0.7, 22), (1.6, 22), (2.3, -18), (3.3, -18), (4, 0))],
    # нажатие головкой в паузах
    'Головка': [K('position', t, 0, y, 0) for t, y in
                ((0, 0), (0.85, 0), (1.05, -1.5), (1.4, -1.5), (1.55, 0), (2.45, 0), (2.65, -1.5), (3.0, -1.5), (3.15, 0), (4, 0))],
    # искры — пока головка внизу (step: включено/выключено)
    'Искры': [K('scale', t, s, s, s, 'step') for t, s in
              ((0, HIDE), (1.05, SHOW), (1.2, HIDE), (1.25, SHOW), (1.4, HIDE),
               (2.65, SHOW), (2.8, HIDE), (2.85, SHOW), (3.0, HIDE), (4, HIDE))],
    'Голограмма': [K('rotation', LEN * i / 4, 0, 90 * i, 0) for i in range(5)]
                  + [K('position', t, 0, y, 0, 'catmullrom') for t, y in ((0, 0), (1, 0.5), (2, 0), (3, -0.5), (4, 0))],
}


def sample(keys, t):
    if not keys: return None
    ks = sorted(keys, key=lambda k: k['time'])
    v = lambda k: np.array([k['x'], k['y'], k['z']], float)
    if t <= ks[0]['time']: return v(ks[0])
    if t >= ks[-1]['time']: return v(ks[-1])
    for i in range(len(ks) - 1):
        a, b = ks[i], ks[i + 1]
        if a['time'] <= t <= b['time']:
            if b['interp'] == 'step' or a['interp'] == 'step': return v(a)
            u = (t - a['time']) / (b['time'] - a['time'])
            if a['interp'] == 'catmullrom' or b['interp'] == 'catmullrom':
                p0, p1, p2, p3 = v(ks[max(0, i - 1)]), v(a), v(b), v(ks[min(len(ks) - 1, i + 2)])
                return 0.5 * (2 * p1 + (-p0 + p2) * u + (2 * p0 - 5 * p1 + 4 * p2 - p3) * u * u + (-p0 + 3 * p1 - 3 * p2 + p3) * u ** 3)
            return v(a) + (v(b) - v(a)) * u


def bone_mats(t):
    """Как Pose мода: M = M_родителя · T(пивот+сдвиг) · R(поворот) · S · T(−пивот)."""
    out = {}
    for name, (piv, parent, _) in BONES.items():      # родители объявлены раньше детей
        keys = ANIM.get(name, []) if t is not None else []
        r, p, s = np.zeros(3), np.zeros(3), np.ones(3)
        for ch in ('rotation', 'position', 'scale'):
            v = sample([k for k in keys if k['channel'] == ch], t)
            if v is None: continue
            if ch == 'rotation': r = r + v
            elif ch == 'position': p = v
            else: s = v
        piv = np.array(piv, float)
        M = np.eye(4); M[:3, :3] = W.rot_zyx(r) @ np.diag(s); M[:3, 3] = piv + p - M[:3, :3] @ piv
        out[name] = (out[parent] if parent else np.eye(4)) @ M
    return out


def build():
    static, png, atlas = W.make_model()
    _, rects = W.build_atlas()
    model = copy.deepcopy(static)
    n = [0]
    def uid():
        n[0] += 1; return str(uuid.uuid5(NS, f'{NAME}-anim-{n[0]}'))
    for name, f in SPARKS:
        x, y, w, h = rects['spark']
        model['elements'].append({"name": name, "box_uv": False, "render_order": "default", "locked": False,
                                  "export": True, "allow_mirror_modeling": True, "from": f,
                                  "to": [f[0] + 0.5, f[1] + 0.5, f[2] + 0.5], "autouv": 0, "color": 4,
                                  "rotation": [0, 0, 0], "origin": [f[0] + 0.25, f[1] + 0.25, f[2] + 0.25],
                                  "faces": {fc: {"uv": [x, y, x + w, y + h], "texture": 0} for fc in W.NORMAL},
                                  "type": "cube", "uuid": uid()})
    x, y, w, h = rects['rod']; hx, hy, hw, hh = rects['hid']
    rod_faces = {fc: {"uv": [x, y, x + w, y + h], "texture": 0} for fc in ('north', 'south', 'east', 'west')}
    rod_faces.update({fc: {"uv": [hx, hy, hx + hw, hy + hh], "texture": 0} for fc in ('up', 'down')})
    model['elements'].append({"name": 'Шток', "box_uv": False, "render_order": "default", "locked": False,
                              "export": True, "allow_mirror_modeling": True, "from": [10.5, 18, -1.5],
                              "to": [11.5, 20, -0.5], "autouv": 0, "color": 2, "rotation": [0, 0, 0],
                              "origin": [11, 19, -1], "faces": rod_faces, "type": "cube", "uuid": uid()})
    by_name = {e['name']: e['uuid'] for e in model['elements']}
    groups, nodes, buuid = [], {}, {}
    for name, (piv, parent, els) in BONES.items():
        u = uid(); buuid[name] = u
        groups.append({"name": name, "uuid": u, "export": True, "locked": False, "visibility": True, "origin": piv,
                       "rotation": [0, 0, 0], "color": 0, "children": [], "reset": False, "shade": True,
                       "mirror_uv": False, "autouv": 0, "isOpen": True})
        nodes[name] = {"uuid": u, "isOpen": True, "children": [by_name[e] for e in els]}
        if parent: nodes[parent]['children'].append(nodes[name])
    assert sorted(sum((b[2] for b in BONES.values()), [])) == sorted(by_name), 'не все элементы в костях'
    animators = {buuid[b]: {"name": b, "type": "bone", "rotation_global": False, "quaternion_interpolation": False,
                            "keyframes": [{"channel": k['channel'], "data_points": [{"x": f"{k['x']:g}", "y": f"{k['y']:g}", "z": f"{k['z']:g}"}],
                                           "uuid": uid(), "time": k['time'], "color": -1, "interpolation": k['interp']} for k in ks]}
                 for b, ks in ANIM.items()}
    model['meta'] = {"format_version": "5.0", "model_format": "free", "box_uv": False}
    model['model_identifier'] = 'space_workbench'
    model['groups'] = groups
    model['outliner'] = [nodes[b] for b, v in BONES.items() if v[1] is None]
    model.pop('display', None)
    model['textures'][0]['particle'] = False
    model['animations'] = [{"uuid": uid(), "name": "idle", "loop": "loop", "override": False, "length": LEN,
                            "snapping": 24, "selected": True, "anim_time_update": "", "blend_weight": "",
                            "start_delay": "", "loop_delay": "", "animators": animators}]
    return static, model, png, atlas


def owner_map(model):
    m = {}
    def walk(node, bone):
        for c in node['children']:
            if isinstance(c, dict): walk(c, gname[c['uuid']])
            else: m[c] = bone
    gname = {g['uuid']: g['name'] for g in model['groups']}
    for nd in model['outliner']: walk(nd, gname[nd['uuid']])
    return m


def posed(model, t):
    """Элементы модели в позе t: тот же список, у каждого матрица кости."""
    bm = bone_mats(t); own = owner_map(model)
    return [(e, bm[own[e['uuid']]]) for e in model['elements']]


def render(model, atlas, yaw, pitch, t, scale=10, size=520):
    """Рендер с костями: вершины = M_кости · (поворот куба) · v. Повторяет W.render, но с матрицей кости."""
    cy, sy = math.cos(math.radians(yaw)), math.sin(math.radians(yaw))
    cp, sp = math.cos(math.radians(pitch)), math.sin(math.radians(pitch))
    def tr(p):
        x, y, z = p[0] - W.CX, p[1] - W.CY, p[2] - W.CZ
        x, z = x * cy + z * sy, -x * sy + z * cy
        y, z = y * cp - z * sp, z * cp + y * sp
        return np.array([size / 2 + x * scale, size / 2 - y * scale, z])
    out = np.zeros((size, size, 3), np.float32); out[:] = W.BG
    zb = np.full((size, size), -1e9)
    for e, M in posed(model, t):
        R = W.rot_zyx(e['rotation']); o = np.array(e['origin'], float)
        for face, fd in e['faces'].items():
            pts = [(M @ np.array([*(R @ (np.array(p, float) - o) + o), 1.0]))[:3] for p in W.CORNERS[face](e['from'], e['to'])]
            nrm = M[:3, :3] @ R @ np.array(W.NORMAL[face], float); nl = np.linalg.norm(nrm)
            if nl < 1e-6: continue
            nrm /= nl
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
            uu = np.clip(np.floor(u0 + a * (u1 - u0)), 0, W.ATLAS - 1).astype(int)
            vv = np.clip(np.floor(v0 + b * (v1 - v0)), 0, W.ATLAS - 1).astype(int)
            col = atlas[vv, uu, :3].astype(np.float32)
            shade = 1.0 if e['name'] in W.GLOWING else 0.5 + 0.5 * max(0.0, float(nrm @ W.LIGHT))
            o_ = out[y0:y1 + 1, x0:x1 + 1]; o_[win] = (col * shade)[win]; sub[win] = depth[win]
    return Image.fromarray(np.clip(out, 0, 255).astype(np.uint8))


def obb(e, M):
    R = M[:3, :3] @ W.rot_zyx(e['rotation'])
    o = np.array(e['origin'], float); c = (np.array(e['from'], float) + np.array(e['to'], float)) / 2
    c = W.rot_zyx(e['rotation']) @ (c - o) + o
    c = (M @ np.array([*c, 1.0]))[:3]
    h = (np.array(e['to'], float) - np.array(e['from'], float)) / 2
    sc = np.linalg.norm(R, axis=0); R = R / np.where(sc < 1e-9, 1, sc)
    return c, R, h * sc


def sep_gap(a, b):
    """Наибольший зазор по разделяющим осям (>0 — не пересекаются, ≤0 — пересекаются/касаются)."""
    ca, Ra, ha = a; cb, Rb, hb = b
    axes = [Ra[:, i] for i in range(3)] + [Rb[:, i] for i in range(3)] + \
           [np.cross(Ra[:, i], Rb[:, j]) for i in range(3) for j in range(3)]
    d = cb - ca; best = -1e9
    for ax in axes:
        nl = np.linalg.norm(ax)
        if nl < 1e-9: continue
        ax = ax / nl
        ra = sum(ha[i] * abs(Ra[:, i] @ ax) for i in range(3)); rb = sum(hb[i] * abs(Rb[:, i] @ ax) for i in range(3))
        best = max(best, abs(d @ ax) - ra - rb)
    return best


def checks(model, pm, pp):
    rep = {}
    m = json.load(open(pm, encoding='utf-8'))
    rep['json_reload'] = m['meta']['model_format'] == 'free' and m['name'] == NAME
    rep['png_bytes_equal'] = base64.b64decode(m['textures'][0]['source'].split(',', 1)[1]) == open(pp, 'rb').read()
    ids = {e['uuid'] for e in m['elements']}
    rep['all_elements_in_bones'] = set(owner_map(m)) == ids
    uu = [e['uuid'] for e in m['elements']] + [g['uuid'] for g in m['groups']]
    rep['uuids_unique'] = len(uu) == len(set(uu))
    an = m['animations'][0]
    rep['animation'] = {'name': an['name'], 'length': an['length'], 'loop': an['loop'],
                        'keyframes': sum(len(a['keyframes']) for a in an['animators'].values())}
    a0, a1 = bone_mats(0.0), bone_mats(LEN)
    rep['loop_seamless'] = all(np.allclose(a0[k], a1[k], atol=1e-6) for k in a0)
    # движущиеся части не врезаются в неподвижные (кроме своих опор)
    moving = {'Стойка манипулятора', 'Стрела', 'Шток', 'Головка', 'Резец', 'Голограмма детали'}
    allowed = {('Стойка манипулятора', 'Основание манипулятора')}
    worst = {}
    for t in np.linspace(0, LEN, 161):
        P = {e['name']: obb(e, M) for e, M in posed(m, float(t)) if not e['name'].startswith('Искра')}
        for a in moving:
            for b, ob in P.items():
                if b == a or (a, b) in allowed or (b in moving and b != 'Голограмма детали' and a != 'Голограмма детали'):
                    continue
                g = sep_gap(P[a], ob)
                key = f'{a} ↔ {b}'
                worst[key] = min(worst.get(key, 9e9), g)
    hits = {k: round(v, 3) for k, v in worst.items() if v < -1e-6}
    rep['motion_collisions'] = hits
    rep['tightest_gaps_px'] = dict(sorted(((k, round(v, 3)) for k, v in worst.items()), key=lambda kv: kv[1])[:4])
    rep['level'] = 'Проверены JSON, кости, петля, столкновения в движении и программные рендеры. В Blockbench и в игре не открывалось.'
    return rep


def main():
    static, model, png, atlas = build()
    pa = os.path.join(HERE, f'{NAME}.bbmodel')
    ps = os.path.join(HERE, f'{NAME} (статичный).bbmodel')
    pp = os.path.join(HERE, f'{NAME}.png')
    json.dump(model, open(pa, 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    json.dump(static, open(ps, 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    open(pp, 'wb').write(png)
    pv = os.path.join(HERE, 'превью'); os.makedirs(pv, exist_ok=True)
    for fn in os.listdir(pv): os.remove(os.path.join(pv, fn))
    for k, (yw, pt) in {'общий': (215, 24), 'спереди': (180, 0), 'сбоку': (-90, 0), 'сверху': (215, 60), 'сзади-сбоку': (35, 24)}.items():
        render(model, atlas, yw, pt, t=1.2).save(os.path.join(pv, f'{NAME} — {k}.png'))
    frames = [render(model, atlas, 215, 24, t=LEN * i / 48, scale=11, size=480) for i in range(48)]
    pal = frames[0].quantize(colors=255, method=Image.Quantize.MEDIANCUT)
    q = [f.quantize(palette=pal, dither=Image.Dither.NONE) for f in frames]
    q[0].save(os.path.join(HERE, f'{NAME} — анимация.gif'), save_all=True, append_images=q[1:], duration=83, loop=0)
    sheet = Image.new('RGB', (480 * 4, 480), W.BG)
    for i, t in enumerate((0.0, 1.2, 2.0, 2.8)):
        sheet.paste(render(model, atlas, 215, 24, t=t, scale=11, size=480), (480 * i, 0))
    sheet.save(os.path.join(HERE, 'Обзор анимации.png'))
    rep = checks(model, pa, pp)
    json.dump(rep, open(os.path.join(pv, f'{NAME} — проверки анимации.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    rs = W.checks(ps, pp)
    json.dump(rs, open(os.path.join(pv, f'{NAME} — проверки статичного.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    print(json.dumps({k: v for k, v in rep.items() if k != 'level'}, ensure_ascii=False))
    print(json.dumps({k: rs[k] for k in ('json_reload', 'png_bytes_equal', 'face_problems', 'connected_3d', 'java_range_ok')}, ensure_ascii=False))


if __name__ == '__main__':
    main()
