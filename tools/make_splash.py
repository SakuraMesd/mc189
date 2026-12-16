#!/usr/bin/env python3
"""Картинки экрана загрузки игры (docs/FAST-START.md, раунд 2): loader/res/mc189_gui/splash_bg.jpg и splash.png + splash.txt.
Надписи запечены: на старте игры нет ни её шрифта, ни (на Mac) безопасного AWT. Запуск: python tools/make_splash.py [Monocraft-Bold.ttf]"""
import os, sys
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FONT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "..", "mc189-cadrel", "launcher-tauri", "ui", "fonts", "Monocraft-Bold.ttf")
OUT = os.path.join(ROOT, "loader", "res", "mc189_gui")
ART = os.path.join(ROOT, "dual", "res", "mc189", "dual")
TEXTS = [("title", "CADANCE", 72), ("open", "Открываем игру", 36), ("sounds", "Настраиваем звук", 36), ("models", "Собираем блоки и предметы", 36),
         ("almost", "Почти готово", 36), ("join", "Входим в лобби", 36)]
W = 1024

bg = Image.open(os.path.join(ART, "bg.png")).convert("RGB")
bg.save(os.path.join(OUT, "splash_bg.jpg"), quality=88, subsampling=0, optimize=True)
atlas, rects, y = Image.new("RGBA", (W, 1024), (255, 255, 255, 0)), [], 0


def put(name, im):
    global y
    atlas.paste(im, (0, y))
    rects.append(f"{name} 0 {y} {im.width} {im.height}")
    y += im.height + 4


put("moon", Image.open(os.path.join(ART, "logo.png")).convert("RGBA").resize((384, 384), Image.LANCZOS))
for name, text, size in TEXTS:
    f = ImageFont.truetype(FONT, size)
    x0, y0, x1, y1 = f.getbbox(text)
    asc, desc = f.getmetrics()
    im = Image.new("RGBA", (x1 + 4, asc + desc), (255, 255, 255, 0))
    m = Image.new("L", im.size, 0)
    ImageDraw.Draw(m).text((2, 0), text, font=f, fill=255, features=["-liga", "-calt"] if __import__("PIL.features", fromlist=["x"]).check("raqm") else None)
    im.putalpha(m)
    put(name, im)
assert y <= 1024, y
atlas.save(os.path.join(OUT, "splash.png"), optimize=True)
open(os.path.join(OUT, "splash.txt"), "w", encoding="utf-8", newline="\n").write("\n".join(rects) + "\n")
print(rects)
