"""Уличные предметы (свои модели по мотивам референса): стройка — ограждение, конус, стопка конусов,
табличка «ОСТОРОЖНО / РЕМОНТ», стремянка, лестница; улица — гидрант, урна.

Формат Blockbench «free» 5.0 (для мода Hoka Odyssey): низ на полу блока (y = 0), центр X/Z в 0, лицо — север (−Z).
16 px на блок; у таблички передняя грань 32 px на блок (чтобы влез текст).
Рендер, проверки стыков и запись — общие с create_hanging_tvs.py.
Запуск: python create_street_props.py
"""
import importlib.util, json, math, os, random, sys
import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
_spec = importlib.util.spec_from_file_location('tvs', os.path.join(HERE, '..', 'телевизоры', 'create_hanging_tvs.py'))
T = importlib.util.module_from_spec(_spec); _spec.loader.exec_module(T)
Canvas, shade, hx, FACES = T.Canvas, T.shade, T.hx, T.FACES

ORANGE = [hx(c) for c in ('#b8461a', '#e0622a', '#f28a4c')]
WHITE = [hx(c) for c in ('#b9bec6', '#dfe3e8', '#f6f7f9')]
RED = [hx(c) for c in ('#8f1714', '#c8261f', '#ec4b3e')]
TEAL = [hx(c) for c in ('#245d63', '#3a8a90', '#62b6b9')]
YEL = [hx(c) for c in ('#a88a1e', '#e0c23a', '#f4dc6a')]
SIGN = hx('#f2d21e'); INK = hx('#16171a')
DARK = [hx(c) for c in ('#1b1d22', '#2b2e35', '#41454e')]
METAL = [hx(c) for c in ('#6c7179', '#9097a0', '#b8bec6')]


def solid(col, top=None):
    def f(w, h, face):
        c = Canvas(w, h, top if (top and face == 'up') else col[1] if isinstance(col, list) else col)
        base = col[1] if isinstance(col, list) else col
        if w > 1 and h > 1 and face not in ('up', 'down'):
            c.rect(0, 0, w - 1, 0, col[2] if isinstance(col, list) else shade(base, 1.25))
            c.rect(0, h - 1, w - 1, h - 1, col[0] if isinstance(col, list) else shade(base, 0.72))
        return c
    return f


def stripes(a, b, period=6, slope=1):
    """Диагональные полосы (ограждение)."""
    def f(w, h, face):
        c = Canvas(w, h, a)
        for y in range(h):
            for x in range(w):
                if ((x + slope * y) // (period // 2)) % 2: c.p(x, y, b)
        c.rect(0, 0, w - 1, 0, shade(a, 1.1)); c.rect(0, h - 1, w - 1, h - 1, shade(b, 0.7))
        return c
    return f


def cone_layer(band=False):
    def f(w, h, face):
        c = Canvas(w, h, ORANGE[1])
        if face not in ('up', 'down'):
            c.rect(0, 0, 0, h - 1, ORANGE[2]); c.rect(w - 1, 0, w - 1, h - 1, ORANGE[0])
            if band: c.rect(0, 1, w - 1, h - 2, WHITE[2]); c.rect(0, h - 2, w - 1, h - 2, WHITE[1])
        else:
            c.rect(0, 0, w - 1, h - 1, ORANGE[2] if face == 'up' else ORANGE[0])
        return c
    return f


def ribbed(col, step=2):
    def f(w, h, face):
        c = Canvas(w, h, col[1])
        if face not in ('up', 'down'):
            for x in range(0, w, step): c.rect(x, 0, x, h - 1, col[2])
            c.rect(0, h - 1, w - 1, h - 1, col[0])
        return c
    return f


FONT = {   # 3×5, «#» — пиксель
    'О': ['###', '#.#', '#.#', '#.#', '###'], 'С': ['###', '#..', '#..', '#..', '###'],
    'Т': ['###', '.#.', '.#.', '.#.', '.#.'], 'Р': ['###', '#.#', '###', '#..', '#..'],
    'Ж': ['#.#', '#.#', '.#.', '#.#', '#.#'], 'Н': ['#.#', '#.#', '###', '#.#', '#.#'],
    'Е': ['###', '#..', '##.', '#..', '###'], 'М': ['#.#', '###', '###', '#.#', '#.#'],
    '!': ['.#.', '.#.', '.#.', '...', '.#.'], ' ': ['...'] * 5,
}


def text(c, s, x, y, col):
    for ch in s:
        for r, row in enumerate(FONT[ch]):
            for k, v in enumerate(row):
                if v == '#': c.p(x + k, y + r, col)
        x += 4


def caution(w, h, face):
    c = Canvas(w, h, SIGN)
    if face != 'north':
        return solid(YEL)(w, h, face)
    c.rect(0, 0, w - 1, 1, INK); c.rect(0, h - 2, w - 1, h - 1, INK); c.rect(0, 0, 1, h - 1, INK); c.rect(w - 2, 0, w - 1, h - 1, INK)
    for x in range(2, w - 2):                                              # чёрно-жёлтая кромка сверху и снизу
        if (x // 2) % 2: c.p(x, 2, INK); c.p(x, h - 3, INK)
    l1, l2 = 'ОСТОРОЖНО', 'РЕМОНТ'
    text(c, l1, (w - len(l1) * 4 + 1) // 2, 5, INK)
    text(c, l2, (w - len(l2) * 4 + 1) // 2, 12, INK)
    return c


class Model(T.Model):
    """Как в телевизорах, плюс плотность текстуры на элемент (res, px на единицу)."""

    def box(self, name, group, f, t, paint, rot=(0, 0, 0), origin=None, res=1):
        super().box(name, group, f, t, paint, rot, origin)
        self.els[-1]['res'] = res

    def build(self):
        for e in self.els:     # грань рисуем в res раз крупнее: временно растягиваем размеры для подсчёта
            e['_res'] = e.pop('res', 1)
        orig = T.Model.build
        # подменяем расчёт размера плитки через обёртку художников
        for e in self.els:
            r = e['_res']
            if r != 1:
                e['paint'] = {k: (lambda p, r=r: (lambda w, h, face: p(w * r, h * r, face)))(p) for k, p in e['paint'].items()}
        model, png, atlas = orig(self)
        model['visible_box'] = [2, 2, 0]
        return model, png, atlas


# ---------------- модели ----------------

def barrier():
    m = Model('Ограждение', 0x57EE71)
    g = m.group('Ограждение', [0, 0, 0])
    m.box('Доска верхняя', g, [-14, 11, -1], [14, 15, 0.5], {'north': stripes(WHITE[2], RED[1]), 'south': stripes(WHITE[2], RED[1]),
                                                              'all': solid(WHITE)})
    m.box('Доска нижняя', g, [-14, 6, -1], [14, 8.5, 0.5], {'north': stripes(WHITE[2], RED[1], slope=-1), 'south': stripes(WHITE[2], RED[1], slope=-1),
                                                             'all': solid(WHITE)})
    for s in (-1, 1):
        x = s * 11
        for k, ang in enumerate((-14, 14)):                                  # ноги «домиком»
            m.box(f'Нога {s:+d} {k + 1}', g, [x - 1, 0, -0.75], [x + 1, 16, 0.75], solid(WHITE),
                  rot=(ang, 0, 0), origin=[x, 15, -0.25])
        m.box(f'Шарнир {s:+d}', g, [x - 1.5, 14.5, -1.5], [x + 1.5, 16, 1], solid(DARK))
        for k, z in enumerate((-4.6, 3.6)):
            m.box(f'Опора {s:+d} {k + 1}', g, [x - 1.5, 0, z], [x + 1.5, 0.8, z + 1.5], solid(DARK))
    return m


def cone(m, g, cx, cz, y0, yaw=0, name='Конус'):
    gg = m.group(name, [cx, y0, cz], rot=(0, yaw, 0), parent=g)
    m.box(f'{name}: основание', gg, [cx - 6, y0, cz - 6], [cx + 6, y0 + 1, cz + 6], solid(ORANGE, ORANGE[2]))
    for k, (half, h, band) in enumerate(((4.5, 4, False), (3.5, 4, True), (2.5, 4, False), (1.5, 3, True))):
        y = y0 + 1 + sum((4, 4, 4, 3)[:k])
        m.box(f'{name}: ярус {k + 1}', gg, [cx - half, y, cz - half], [cx + half, y + h, cz + half], cone_layer(band))
    return gg


def single_cone():
    m = Model('Конус', 0x57EE72)
    g = m.group('Конус: корень', [0, 0, 0])
    cone(m, g, 0, 0, 0)
    return m


def cone_stack():
    """Стопка: снизу видны только основания и край нижнего яруса вложенных конусов, сверху — целый конус."""
    m = Model('Стопка конусов', 0x57EE73)
    g = m.group('Стопка', [0, 0, 0])
    for k, yaw in enumerate((0, 7, -5)):
        y0 = k * 2.2
        if k < 2:
            gg = m.group(f'Нижний конус {k + 1}', [0, y0, 0], rot=(0, yaw, 0), parent=g)
            m.box(f'Основание {k + 1}', gg, [-6, y0, -6], [6, y0 + 1, 6], solid(ORANGE, ORANGE[2]))
            m.box(f'Край яруса {k + 1}', gg, [-4.8, y0 + 1, -4.8], [4.8, y0 + 2.2, 4.8], cone_layer(False))
        else:
            cone(m, g, 0, 0, y0, yaw=yaw, name='Верхний конус')
    return m


def caution_sign():
    m = Model('Табличка Осторожно', 0x57EE74)
    g = m.group('Табличка', [0, 0, 0])
    tilt = m.group('Наклон', [0, 0, 0], rot=(-12, 0, 0), parent=g)
    m.box('Щит', tilt, [-11, 5, -1], [11, 15, 0], {'north': caution, 'all': solid(YEL)}, res=2)
    for s in (-1, 1):
        m.box(f'Стойка {s:+d}', tilt, [s * 7.5 - 0.75, 0, -0.25], [s * 7.5 + 0.75, 5.5, 0.75], solid(DARK))
    m.box('Подпорка', g, [-0.75, 0, 0.5], [0.75, 12.5, 1.5], solid(DARK), rot=(22.5, 0, 0), origin=[0, 0, 1])
    m.box('Опора', g, [-9.5, 0, -1.5], [9.5, 0.8, 1.2], solid(DARK))
    return m


def stepladder():
    m = Model('Стремянка', 0x57EE75)
    g = m.group('Стремянка', [0, 0, 0])
    front = m.group('Передняя часть', [0, 28, 0], rot=(13, 0, 0), parent=g)
    for s in (-1, 1):
        m.box(f'Тетива {s:+d}', front, [s * 5 - 1, -0.75, -1], [s * 5 + 1, 28, 0.5], solid(YEL))
        m.box(f'Ножка {s:+d}', front, [s * 5 - 1.4, -0.75, -1.4], [s * 5 + 1.4, 0.75, 0.9], solid(TEAL))
    for k in range(5):
        y = 4 + k * 5
        m.box(f'Ступень {k + 1}', front, [-4, y, -2], [4, y + 1, 0.5], solid(TEAL, TEAL[2]))
    back = m.group('Задняя часть', [0, 28, 0], rot=(-13, 0, 0), parent=g)
    for s in (-1, 1):
        m.box(f'Опора {s:+d}', back, [s * 5 - 1, -0.75, -0.5], [s * 5 + 1, 28, 1], solid(TEAL))
        m.box(f'Ножка сзади {s:+d}', back, [s * 5 - 1.4, -0.75, -0.9], [s * 5 + 1.4, 0.75, 1.4], solid(DARK))
    for k in range(3):
        m.box(f'Распорка {k + 1}', back, [-4, 6 + k * 8, -0.25], [4, 7 + k * 8, 0.75], solid(TEAL))
    m.box('Площадка', g, [-6.5, 27, -2.5], [6.5, 29, 2.5], solid(TEAL, TEAL[2]))
    m.box('Площадка: лоток', g, [-5, 29, -2], [5, 29.6, 2], solid(DARK))
    return m


def ladder():
    m = Model('Лестница', 0x57EE76)
    g = m.group('Лестница', [0, 0, 0])
    lean = m.group('Наклон', [0, 0, 0], rot=(-14, 0, 0), parent=g)
    for s in (-1, 1):
        m.box(f'Тетива {s:+d}', lean, [s * 5 - 1, 0.5, -0.75], [s * 5 + 1, 31, 0.75], solid(YEL))
        m.box(f'Башмак {s:+d}', lean, [s * 5 - 1.4, 0, -1.2], [s * 5 + 1.4, 1.8, 1.2], solid(TEAL))
        m.box(f'Колпачок {s:+d}', lean, [s * 5 - 1.2, 30.5, -1], [s * 5 + 1.2, 32, 1], solid(TEAL))
    for k in range(6):
        y = 4 + k * 4.6
        m.box(f'Перекладина {k + 1}', lean, [-4, y, -0.6], [4, y + 1, 0.6], solid(TEAL, TEAL[2]))
    return m


def hydrant():
    m = Model('Гидрант', 0x57EE77)
    g = m.group('Гидрант', [0, 0, 0])
    m.box('Фланец', g, [-5, 0, -5], [5, 1.5, 5], solid(RED, RED[2]))
    for k, (x, z) in enumerate(((-4, -4), (3, -4), (-4, 3), (3, 3))):
        m.box(f'Болт {k + 1}', g, [x, 1.5, z], [x + 1, 2, z + 1], solid(METAL))
    m.box('Ствол', g, [-3.5, 1.5, -3.5], [3.5, 11, 3.5], {'all': hydrant_body})
    m.box('Кольцо', g, [-4, 11, -4], [4, 12, 4], solid(RED, RED[2]))
    m.box('Купол', g, [-3, 12, -3], [3, 14, 3], solid(RED, RED[2]))
    m.box('Купол 2', g, [-2, 14, -2], [2, 15, 2], solid(RED, RED[2]))
    m.box('Гайка', g, [-1, 15, -1], [1, 16, 1], solid(METAL, METAL[2]))
    for s in (-1, 1):
        m.box(f'Патрубок {s:+d}', g, [s * 3.5 - (0 if s > 0 else 2), 5.5, -1.5], [s * 3.5 + (2 if s > 0 else 0), 8.5, 1.5], solid(RED))
        m.box(f'Заглушка {s:+d}', g, [s * 5.5 - (0 if s > 0 else 1), 6, -1], [s * 5.5 + (1 if s > 0 else 0), 8, 1], solid(METAL))
    m.box('Передний патрубок', g, [-2, 4.5, -5.5], [2, 8.5, -3.5], solid(RED))
    m.box('Передняя заглушка', g, [-1.5, 5, -6.5], [1.5, 8, -5.5], solid(METAL, METAL[2]))
    m.box('Цепочка', g, [1.5, 4, -6], [2, 6.5, -5.5], solid(METAL))
    return m


def hydrant_body(w, h, face):
    c = Canvas(w, h, RED[1])
    if face not in ('up', 'down'):
        c.rect(0, 0, 0, h - 1, RED[2]); c.rect(w - 1, 0, w - 1, h - 1, RED[0])
        c.rect(0, h - 3, w - 1, h - 3, WHITE[2])                            # светоотражающая полоса
    return c


def trash_can():
    m = Model('Урна', 0x57EE78)
    g = m.group('Урна', [0, 0, 0])
    m.box('Дно', g, [-5, 0, -5], [5, 1, 5], solid(TEAL, TEAL[0]))
    m.box('Корпус низ', g, [-5.5, 1, -5.5], [5.5, 7, 5.5], ribbed(TEAL))
    m.box('Корпус верх', g, [-6, 7, -6], [6, 12, 6], ribbed(TEAL))
    m.box('Обод', g, [-6.8, 12, -6.8], [6.8, 13.2, 6.8], solid(TEAL, TEAL[2]))
    m.box('Крышка', g, [-6.2, 13.2, -6.2], [6.2, 14.2, 6.2], solid(TEAL, TEAL[2]))
    for s in (-1, 1):
        m.box(f'Ручка: стойка {s:+d}', g, [s * 2.5 - 0.5, 14.2, -0.5], [s * 2.5 + 0.5, 15.6, 0.5], solid(TEAL))
        m.box(f'Ушко {s:+d}', g, [6 if s > 0 else -6.8, 9, -1], [6.8 if s > 0 else -6, 11, 1], solid(TEAL))
    m.box('Ручка', g, [-3, 15.6, -0.5], [3, 16.4, 0.5], solid(TEAL, TEAL[2]))
    return m

# ---------------- вывод ----------------

def main():
    pv = os.path.join(HERE, 'превью'); os.makedirs(pv, exist_ok=True)
    makers = (barrier, single_cone, cone_stack, caution_sign, stepladder, ladder, hydrant, trash_can)
    shots = []
    for mk in makers:
        mdl = mk(); model, png, atlas = mdl.build()
        pm = os.path.join(HERE, f'{mdl.name}.bbmodel'); pp = os.path.join(HERE, f'{mdl.name}.png')
        json.dump(model, open(pm, 'w', encoding='utf-8'), ensure_ascii=False, indent=1); open(pp, 'wb').write(png)
        for k, v in {'спереди': (205, 18), 'сбоку': (250, 10)}.items():
            im = T.render(model, atlas, *v, scale=11, size=(380, 420), cy=12)
            im.save(os.path.join(pv, f'{mdl.name} — {k}.png'))
            if k == 'спереди': shots.append(im)
        rep = T.checks(pm, pp, mdl.name); rep.pop('top_at_ceiling', None)
        rep['level'] = 'Проверены JSON, UV, альфа, стыки с учётом наклонов и программные рендеры. В Blockbench и в игре не открывалось.'
        json.dump(rep, open(os.path.join(pv, f'{mdl.name} — проверки.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
        print(mdl.name, json.dumps({k: rep[k] for k in ('png_bytes_equal', 'face_problems', 'connected', 'isolated', 'bounds_blocks', 'elements')}, ensure_ascii=False))
    sheet = Image.new('RGB', (380 * 4, 420 * 2), T.BG)
    for i, im in enumerate(shots): sheet.paste(im, ((i % 4) * 380, (i // 4) * 420))
    sheet.save(os.path.join(HERE, 'Обзор.png'))


if __name__ == '__main__':
    main()
