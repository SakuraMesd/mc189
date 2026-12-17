"""
Шрифт игры из TTF: атлас глифов + таблица. Игра рисует им ВСЁ (меню, чат, предметы, таблички),
независимо от кнопки «Юникод» — см. loader/src/mc189/loader/Fonts.java (вставка в FontRenderer).

  python tools/make_font.py [launcher-jar/res/fonts/Monocraft.ttf]

Заглавная ≈ 28 текселей, фильтр линейный. Пиксельный шрифт (есть размер, где он рисуется без полутонов) — кратно
родному размеру: у Monocraft точка буквы = 4×4 текселя = 1 единица интерфейса, поэтому при масштабе 1–4 точки ровные,
а вдали и при дробном масштабе буквы не рассыпаются. Векторный — сглаженным.
Буква шире своего шага (тире, «…», «½») получает шаг по своей ширине. Чего нет в шрифте — DRAWN.
Высота заглавной — как у шрифта игры (7 единиц), выносные не дальше 9.7 единиц от верха строки.
Пишет loader/res/assets/minecraft/textures/font/mc189_font.png и loader/res/mc189_font.txt:
  строка 1: «cell_h scale cap_top W H smooth» (cap_top — от верха клетки до верха заглавной);
  дальше «код x y шаг» (тексели, шаг — с дробью).
"""
import os
import sys
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
TTF = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "launcher-jar", "res", "fonts", "Monocraft.ttf")
CAP, BOTTOM = 7.0, 9.7  # единицы GUI: высота заглавной; низ выносных от верха заглавной
RANGES = [(0x20, 0x7F), (0xA0, 0x250), (0x370, 0x400), (0x400, 0x530), (0x2010, 0x2070), (0x20A0, 0x20C0), (0x2100, 0x2200),
          (0x2200, 0x2400), (0x25A0, 0x2800)]
SAMPLE = "AaЖжgyДд0Hq"
# дорисованное: точки от верха заглавной до строки (только для пиксельного шрифта)
DRAWN = {"\u2009": ["  "],  # узкий пробел: 3 единицы вместо 6 (Ui.fit сужает им строку, которая не влезла)
         "№": ["#...#....",
               "#...#....",
               "##..#.###",
               "#.#.#.#.#",
               "#..##.###",
               "#...#....",
               "#...#.###"]}


def native_size():
    for s in range(6, 49):
        m = ImageFont.truetype(TTF, s).getmask(SAMPLE, mode="L")
        if all(m.getpixel((x, y)) in (0, 255) for x in range(m.size[0]) for y in range(m.size[1])):
            return s
    return None


def cap_at(s):
    return -ImageFont.truetype(TTF, s).getbbox("H", anchor="ls")[1]


native = native_size()
if native:
    k = max(1, round(28 / cap_at(native)))  # во сколько раз увеличена точка буквы
    size = native * k
else:
    k, size = 0, 10
    while cap_at(size) < 28:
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
drawn = {ord(ch): rows for ch, rows in DRAWN.items() if native and ord(ch) not in seen}
chars = sorted(chars + [(c, chr(c)) for c in drawn])

cap = -font.getbbox("H", anchor="ls")[1]            # высота заглавной, текселей
desc = font.getbbox("g", anchor="ls")[3]             # низ выносных
scale = min(CAP / cap, BOTTOM / (cap + desc))
pad = 4  # поля, чтобы линейный фильтр не цеплял соседние буквы
top = -int(cap * 1.45)                                # верх клетки: запас над заглавной под Ё, Й, Å
bottom = desc + 2
cell_h = bottom - top + pad
dot = max(k, 1)


def edge(c, ch):  # правый край рисунка
    return len(drawn[c][0]) * dot if c in drawn else (font.getbbox(ch, anchor="ls") or (0, 0, 0, 0))[2]


adv = {c: font.getlength(ch) if c not in drawn else 0 for c, ch in chars}
if native:
    adv = {c: max(adv[c], edge(c, ch) + dot) if edge(c, ch) > adv[c] or c in drawn else adv[c] for c, ch in chars}
right = max(edge(c, ch) for c, ch in chars)
cell_w = int(max(max(adv.values()), right)) + 2 + pad
W = 2048
cols = W // cell_w
rows = (len(chars) + cols - 1) // cols
H = 1
while H < rows * cell_h:
    H *= 2
img = Image.new("LA", (W, H), (255, 0))
d = ImageDraw.Draw(img)
d.fontmode = "1" if native else "L"
lines = ["%d %.6f %d %d %d %d" % (cell_h, scale, -top - cap + pad // 2, W, H, 1)]
for i, (c, ch) in enumerate(chars):
    x, y = (i % cols) * cell_w, (i // cols) * cell_h
    if c in drawn:
        for r, row in enumerate(drawn[c]):
            for q, p in enumerate(row):
                if p == "#":
                    px, py = x + pad // 2 + q * dot, y + pad // 2 - top + (r - len(drawn[c])) * dot
                    d.rectangle((px, py, px + dot - 1, py + dot - 1), fill=(255, 255))
    else:
        d.text((x + pad // 2, y + pad // 2 - top), ch, font=font, fill=(255, 255), anchor="ls")
    lines.append("%d %d %d %.3f" % (c, x + pad // 2, y, adv[c]))
out_png = os.path.join(ROOT, "loader/res/assets/minecraft/textures/font/mc189_font.png")
os.makedirs(os.path.dirname(out_png), exist_ok=True)
img.convert("RGBA").save(out_png)
open(os.path.join(ROOT, "loader/res/mc189_font.txt"), "w", encoding="utf-8", newline="\n").write("\n".join(lines) + "\n")
print("%s: %s, размер %d, глифов %d (кириллица %d), атлас %dx%d, клетка %dx%d, %.3f ед./тексель, заглавная %.1f ед., низ %.1f" % (
    os.path.basename(TTF), "пиксельный ×%d" % k if native else "векторный (сглаженный)", size, len(chars),
    sum(1 for c, _ in chars if 0x400 <= c < 0x530), W, H, cell_w, cell_h, scale, cap * scale, (cap + desc) * scale))
