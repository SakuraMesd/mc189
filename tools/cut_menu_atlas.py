"""Нарезка картинок меню режимов из двух холстов GPT (сетка 4×3, фон #FF00FF) в отдельные PNG с прозрачностью.

    python tools/cut_menu_atlas.py <ui_kit.(png|webp)> <icons.(png|webp)> <папка вывода>

В папке: отдельные детали (<имя>.png, как нарисовал GPT) и атлас для мода — modes_atlas.png (детали в половину
размера, сглаженно) и modes_atlas.txt (строки «имя x y ш в» в точках атласа). Атлас кладётся в
loader/res/mc189/gui/ (README «Меню режимов»).

Фон убирается заливкой от краёв клетки (только «чистый» пурпурный: розовый ярлык внутри не трогаем), кайма
вокруг детали очищается от пурпурного (полупрозрачность по его доле). Детали ищутся по всему холсту (GPT не держит
сетку строго), близкие кусочки склеиваются, порядок — по рядам слева направо. Имена — по порядку клеток, как в промте (README «Меню режимов»).
"""
import os
import sys
from collections import deque

from PIL import Image

UI = ["window", "title", "card", "card_hover", "card_locked", "badge_new", "badge_popular", "badge_event",
      "button_red", "button_blue", ("scroll_track", "scroll_thumb"), ("ic_currency", "ic_online")]
ICONS = ["farm", "sword", "bed", "crafting", "cubes", "party", "pistol", "tnt", "pickaxe", "island", "rifle", "soon"]


def bgish(p, strict):
    r, g, b = p[:3]
    m = min(r, b) - g
    return m > (150 if strict else 60) and r > 150 and b > 150


def clear_bg(im):
    """Весь холст → RGBA: фон — заливка от краёв (чистый пурпурный), кайма очищена."""
    c = im.convert("RGBA")
    w, h = c.size
    px = c.load()
    bg = bytearray(w * h)
    q = deque()
    for x in range(w):
        q.extend([(x, 0), (x, h - 1)])
    for y in range(h):
        q.extend([(0, y), (w - 1, y)])
    # замкнутые «дырки» фона (спусковая скоба пистолета): чистый пурпурный пятном от 12 точек — тоже фон
    for y in range(1, h - 1, 2):
        for x in range(1, w - 1, 2):
            if all(bgish(px[x + dx, y + dy], True) for dx in (-1, 0, 1) for dy in (-1, 0, 1)):
                q.append((x, y))
    while q:
        x, y = q.popleft()
        if x < 0 or y < 0 or x >= w or y >= h or bg[y * w + x] or not bgish(px[x, y], True):
            continue
        bg[y * w + x] = 1
        q.extend([(x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)])
    for y in range(h):
        for x in range(w):
            if bg[y * w + x]:
                px[x, y] = (0, 0, 0, 0)
    for y in range(h):
        for x in range(w):
            if bg[y * w + x]:
                continue
            near = any(0 <= x + dx < w and 0 <= y + dy < h and bg[(y + dy) * w + x + dx]
                       for dx in (-1, 0, 1) for dy in (-1, 0, 1))
            if not near:
                continue
            r, g, b, _ = px[x, y]
            t = max(0.0, min(1.0, (min(r, b) - g - 40) / 140.0))
            if t <= 0:
                continue
            if t >= 0.95:
                px[x, y] = (0, 0, 0, 0)
                continue
            a = 1.0 - t
            fix = lambda v, k: max(0, min(255, int((v - k * t) / a)))
            px[x, y] = (fix(r, 255), fix(g, 0), fix(b, 255), int(255 * a))
    return c


def objects(c, gap=16):
    """Детали холста: связные непрозрачные куски (≥ 30 точек), близкие (≤ gap точек между рамками) склеены."""
    w, h = c.size
    seen = bytearray(w * h)
    a = c.getchannel("A").load()
    boxes = []
    for y0 in range(h):
        for x0 in range(w):
            if seen[y0 * w + x0] or a[x0, y0] <= 24:
                continue
            q = deque([(x0, y0)])
            seen[y0 * w + x0] = 1
            bx = [x0, y0, x0, y0]
            n = 0
            while q:
                x, y = q.popleft()
                n += 1
                bx = [min(bx[0], x), min(bx[1], y), max(bx[2], x), max(bx[3], y)]
                for nx, ny in ((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)):
                    if 0 <= nx < w and 0 <= ny < h and not seen[ny * w + nx] and a[nx, ny] > 24:
                        seen[ny * w + nx] = 1
                        q.append((nx, ny))
            if n >= 30:
                boxes.append([bx[0], bx[1], bx[2] + 1, bx[3] + 1])
    changed = True
    while changed:
        changed = False
        for i in range(len(boxes)):
            for j in range(i + 1, len(boxes)):
                p, o = boxes[i], boxes[j]
                if p[0] - gap <= o[2] and o[0] - gap <= p[2] and p[1] - gap <= o[3] and o[1] - gap <= p[3]:
                    boxes[i] = [min(p[0], o[0]), min(p[1], o[1]), max(p[2], o[2]), max(p[3], o[3])]
                    del boxes[j]
                    changed = True
                    break
            if changed:
                break
    return boxes


def sheet(path, names, out):
    im = Image.open(path).convert("RGB")
    c = clear_bg(im)
    flat = [n for g in names for n in (g if isinstance(g, tuple) else (g,))]
    boxes = objects(c)
    if len(boxes) != len(flat):
        raise SystemExit("%s: деталей %d, а ждём %d: %s" % (path, len(boxes), len(flat), boxes))
    H = im.size[1]
    # по рядам (центр по высоте → треть холста), внутри ряда — слева направо
    boxes.sort(key=lambda b: (int(((b[1] + b[3]) / 2) // (H / 3)), b[0]))
    for n, b in zip(flat, boxes):
        p = c.crop(b)
        p.save(os.path.join(out, n + ".png"))
        print("%-14s %dx%d  @%d,%d" % (n, p.size[0], p.size[1], b[0], b[1]))


def pack(out, names, scale=0.5, width=1024, pad=2):
    """Полки по высоте: детали (уменьшенные) в один атлас шириной width; рядом список прямоугольников."""
    ims = []
    for n in names:
        im = Image.open(os.path.join(out, n + ".png")).convert("RGBA")
        im = im.resize((max(1, round(im.width * scale)), max(1, round(im.height * scale))), Image.LANCZOS)
        ims.append((n, im))
    ims.sort(key=lambda t: -t[1].height)
    x = y = row = 0
    place = []
    for n, im in ims:
        if x + im.width + pad > width:
            x, y, row = 0, y + row + pad, 0
        place.append((n, im, x, y))
        x += im.width + pad
        row = max(row, im.height)
    h = 1
    while h < y + row:
        h *= 2
    atlas = Image.new("RGBA", (width, h), (0, 0, 0, 0))
    lines = []
    for n, im, x, y in sorted(place, key=lambda t: t[0]):
        atlas.paste(im, (x, y))
        lines.append("%s %d %d %d %d" % (n, x, y, im.width, im.height))
    atlas.save(os.path.join(out, "modes_atlas.png"), optimize=True)
    with open(os.path.join(out, "modes_atlas.txt"), "w", encoding="utf-8", newline=chr(10)) as f:
        f.write(chr(10).join(lines) + chr(10))
    print("атлас %dx%d, деталей %d" % (width, h, len(lines)))


def main():
    if len(sys.argv) != 4:
        raise SystemExit(__doc__)
    os.makedirs(sys.argv[3], exist_ok=True)
    sheet(sys.argv[1], UI, sys.argv[3])
    sheet(sys.argv[2], ICONS, sys.argv[3])
    names = [n for g in UI + ICONS for n in (g if isinstance(g, tuple) else (g,))]
    pack(sys.argv[3], names)


if __name__ == "__main__":
    main()
