#!/usr/bin/env python3
"""Меню 26.3 = меню 1.8.9? python tools/menu26/check.py <папка module/canvas> <natives LWJGL 2> <куда картинки>
Рисует одно меню обоими холстами (loader Canvas.java и modules26/menu) и сравнивает. Нужны собранный loader/build и Pillow."""
import glob, os, subprocess, sys, tempfile
from PIL import Image, ImageChops

sys.stdout.reconfigure(encoding="utf-8")
R = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
src, nat, out = sys.argv[1:4]
os.makedirs(out, exist_ok=True)
j = lambda *a: os.path.join(R, *a)
old = [j("loader", "build", "classes")] + glob.glob(j("loader", "lib", "*.jar"))
gson = j("dual", "lib", "gson-2.13.1.jar")
bad = 0
with tempfile.TemporaryDirectory() as t:
    a, b = os.path.join(t, "a"), os.path.join(t, "b")
    subprocess.run(["javac", "-nowarn", "-encoding", "UTF-8", "-cp", os.pathsep.join(old), "-d", a, j("tools", "menu26", "RefShot.java")], check=True)
    c = j("modules26", "menu", "client", "ink", "hoka", "menu")
    subprocess.run(["javac", "-nowarn", "-encoding", "UTF-8", "-cp", gson, "-d", b, j("tools", "menu26", "NewShot.java"), *(os.path.join(c, f) for f in ("Canvas.java", "Painter.java", "Scale.java"))], check=True)
    for w, h in ((1920, 1080), (1280, 720), (3440, 1369)):
        d = os.path.join(out, f"{w}x{h}")
        os.makedirs(d, exist_ok=True)
        args = [src, d, str(w), str(h), "catalog:0:0", f"catalog:{w // 2}:{h * 6 // 10}", "prison:0:0", "sao:0:0", "cham:0:0"]
        subprocess.run(["java", "-Dstdout.encoding=UTF-8", "-Djava.library.path=" + nat, "-cp", os.pathsep.join([a] + old), "mc189.loader.RefShot", *args], check=True)
        subprocess.run(["java", "-Dstdout.encoding=UTF-8", "-cp", os.pathsep.join([b, gson]), "ink.hoka.menu.NewShot", *args], check=True, stdout=None if w == 1920 else subprocess.DEVNULL)
        for i, n in enumerate(args[4:]):
            x, y = (Image.open(os.path.join(d, f"{k}-{i}.png")).convert("RGB") for k in ("old", "new"))
            f = ImageChops.difference(x, y).convert("L")
            hist = f.histogram()
            much = sum(hist[25:]) / (w * h) * 100
            mean = sum(v * n_ for v, n_ in enumerate(hist)) / (w * h)
            ok = much < 1.5 and mean < 1
            bad += not ok
            print(f"{w}×{h} {n}: заметно отличаются {much:.2f}% точек, в среднем на {mean:.2f} из 255 — {'верно' if ok else 'НЕВЕРНО'}")
            f.point(lambda v: min(255, v * 4)).save(os.path.join(d, f"diff-{i}.png"))
sys.exit(bool(bad))
