"""
Шрифт игры из TTF: атлас глифов + таблица. Игра рисует им ВСЁ (меню, чат, предметы, таблички),
независимо от кнопки «Юникод» — см. loader/src/mc189/loader/Fonts.java (вставка в FontRenderer).

  python tools/make_font.py [fonts/rostov.ttf]

Пиксельный шрифт (есть размер, где он рисуется без полутонов) — в родном размере, фильтр «ближайший».
Векторный — сглаженным, заглавная ≈ 28 текселей, линейный фильтр (при масштабе интерфейса 2 — ровно половина).
Высота заглавной — как у шрифта игры (7 единиц), выносные не дальше 9.7 единиц от верха строки.
Пишет loader/res/assets/minecraft/textures/font/mc189_font.png и loader/res/mc189_font.txt:
  строка 1: «cell_h scale cap_top W H smooth» (cap_top — от верха клетки до верха заглавной);
  дальше «код x y шаг» (тексели, шаг — с дробью).
"""
import os
import sys
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
TTF = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "fonts", "rostov.ttf")
CAP, BOTTOM = 7.0, 9.7  # единицы GUI: высота заглавной; низ выносных от верха заглавной
RANGES = [(0x20, 0x7F), (0xA0, 0x250), (0x370, 0x400), (0x400, 0x530), (0x2010, 0x2070), (0x2100, 0x2200)]
SAMPLE = "AaЖжgyДд0Hq"


def native_size():
    for s in range(6, 49):
        m = ImageFont.truetype(TTF, s).getmask(SAMPLE, mode="L")
        if all(m.getpixel((x, y)) in (0, 255) for x in range(m.size[0]) for y in range(m.size[1])):
            return s
    return None


size = native_size()
smooth = size is None
if smooth:  # векторный: размер, где заглавная ≈ 28 текселей
    size = 10
    while -ImageFont.truetype(TTF, size).getbbox("H", anchor="ls")[1] < 28:
        size += 1
font = ImageFont.truetype(TTF, size)
missing = bytes(font.getmask("", mode="1"))
chars, seen = [], set()
for a, b in RANGES:
    for c in range(a, b):
        ch = chr(c)
        if c in seen or c == 0xA7:  # § — коды цвета, рисует игра
            continue
        if c != 0x20 and (bytes(font.getmask(ch, mode="1")) == missing or font.getbbox(ch) is None):
            continue
        seen.add(c)
        chars.append((c, ch))

cap = -font.getbbox("H", anchor="ls")[1]            # высота заглавной, текселей
desc = font.getbbox("g", anchor="ls")[3]             # низ выносных
scale = min(CAP / cap, BOTTOM / (cap + desc))
pad = 4 if smooth else 0  # поля, чтобы линейный фильтр не цеплял соседние буквы
top = -int(cap * 1.45)                                # верх клетки: запас над заглавной под Ё, Й, Å
bottom = desc + 2
cell_h = bottom - top + pad
adv = {c: font.getlength(ch) for c, ch in chars}
right = max((font.getbbox(ch, anchor="ls") or (0, 0, 0, 0))[2] for _, ch in chars)
cell_w = int(max(max(adv.values()), right)) + 2 + pad
W = 2048
cols = W // cell_w
rows = (len(chars) + cols - 1) // cols
H = 1
while H < rows * cell_h:
    H *= 2
img = Image.new("LA", (W, H), (255, 0))
d = ImageDraw.Draw(img)
d.fontmode = "L" if smooth else "1"
lines = ["%d %.6f %d %d %d %d" % (cell_h, scale, -top - cap + pad // 2, W, H, 1 if smooth else 0)]
for i, (c, ch) in enumerate(chars):
    x, y = (i % cols) * cell_w, (i // cols) * cell_h
    d.text((x + pad // 2, y + pad // 2 - top), ch, font=font, fill=(255, 255), anchor="ls")
    lines.append("%d %d %d %.3f" % (c, x + pad // 2, y, adv[c]))
out_png = os.path.join(ROOT, "loader/res/assets/minecraft/textures/font/mc189_font.png")
os.makedirs(os.path.dirname(out_png), exist_ok=True)
img.convert("RGBA").save(out_png)
open(os.path.join(ROOT, "loader/res/mc189_font.txt"), "w", encoding="utf-8", newline="\n").write("\n".join(lines) + "\n")
print("%s: %s, размер %d, глифов %d (кириллица %d), атлас %dx%d, клетка %dx%d, %.3f ед./тексель, заглавная %.1f ед., низ %.1f" % (
    os.path.basename(TTF), "векторный (сглаженный)" if smooth else "пиксельный", size, len(chars),
    sum(1 for c, _ in chars if 0x400 <= c < 0x530), W, H, cell_w, cell_h, scale, cap * scale, (cap + desc) * scale))
