"""
Шрифт игры из TTF (пиксельного): атлас глифов + таблица. Игра рисует им ВСЁ (меню, чат, предметы, таблички),
независимо от кнопки «Юникод» — см. loader/src/mc189/loader/Fonts.java (вставка в FontRenderer).

  python tools/make_font.py [fonts/pikseli-prosto-regular.ttf]

Пишет loader/res/assets/minecraft/textures/font/mc189_font.png и loader/res/mc189_font.txt:
  строка 1: «cell_h scale top W H» — высота клетки (текселей), единиц GUI на тексель, верх заглавной в клетке, размер атласа;
  дальше «код x y ширина» — клетка глифа в атласе и его ширина-шаг в текселях.
Шрифт рисуется в родном размере (без полутонов), высота с выносными подгоняется к строке игры (9 единиц).
"""
import os
import sys
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
TTF = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "fonts", "pikseli-prosto-regular.ttf")
SIZE = 20          # родной размер: все пиксели целые
LINE = 9.0         # высота строки игры (FONT_HEIGHT), единиц GUI
RANGES = [(0x20, 0x7F), (0xA0, 0x180), (0x370, 0x400), (0x400, 0x530), (0x2010, 0x2070), (0x2100, 0x2200), (0x2190, 0x2200)]

font = ImageFont.truetype(TTF, SIZE)
ascent, descent = font.getmetrics()


def mask(ch):
    m = font.getmask(ch, mode="1")
    return bytes(m), m.size


missing = mask("")  # так выглядит отсутствующий символ (.notdef)
chars = []
for a, b in RANGES:
    for c in range(a, b):
        ch = chr(c)
        if c == 0xA7:  # § — коды цвета, рисует игра
            continue
        if c != 0x20 and (mask(ch) == missing or font.getbbox(ch) is None):
            continue
        if c not in [x for x, _ in chars]:
            chars.append((c, ch))

# общая полоса строк: от самого верхнего до самого нижнего пикселя всех глифов (по базовой линии)
H = ascent + descent + 4
tops, bots = [], []
for c, ch in chars:
    bb = font.getbbox(ch, anchor="ls")
    if bb and c != 0x20:
        tops.append(bb[1])
        bots.append(bb[3])
cap = font.getbbox("H", anchor="ls")
top, bottom = min(tops), max(bots)
# масштаб: от верха заглавной до низа выносных — ровно строка игры
scale = LINE / (bottom - cap[1])
cell_h = bottom - top
adv = {c: int(round(font.getlength(ch))) for c, ch in chars}
cell_w = max(max(adv.values()), 1) + 2
cols = 2048 // cell_w
rows = (len(chars) + cols - 1) // cols
W = 2048
Hh = 1
while Hh < rows * cell_h:
    Hh *= 2
img = Image.new("LA", (W, Hh), (255, 0))
d = ImageDraw.Draw(img)
d.fontmode = "1"
lines = ["%d %.6f %d %d %d" % (cell_h, scale, cap[1] - top, W, Hh)]
for i, (c, ch) in enumerate(chars):
    x, y = (i % cols) * cell_w, (i // cols) * cell_h
    d.text((x, y - top), ch, font=font, fill=(255, 255), anchor="ls")
    lines.append("%d %d %d %d" % (c, x, y, adv[c]))
img = img.convert("RGBA")
out_png = os.path.join(ROOT, "loader/res/assets/minecraft/textures/font/mc189_font.png")
os.makedirs(os.path.dirname(out_png), exist_ok=True)
img.save(out_png)
open(os.path.join(ROOT, "loader/res/mc189_font.txt"), "w", encoding="utf-8", newline="\n").write("\n".join(lines) + "\n")
print("глифов %d, атлас %dx%d, клетка %dx%d, масштаб %.3f ед./тексель, верх заглавной %d" % (len(chars), W, Hh, cell_w, cell_h, scale, cap[1] - top))
print("кириллица:", sum(1 for c, _ in chars if 0x400 <= c < 0x530), "латиница:", sum(1 for c, _ in chars if c < 0x180))
