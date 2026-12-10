#!/usr/bin/env python3
"""Картинка деревни «Хамелеона» (modules/chameleon/src/village.rs) без игры: изометрия.

    MC189_VILLAGE_DUMP=plan.bin cargo test --release -p chameleon dump -- --ignored
    python tools/render_village.py plan.bin village.png
"""
import sys
import numpy as np
from PIL import Image, ImageDraw

SX, M, D, H = 200, 26, 200, 48
SZ = D + M
KEEP = 0xFFFF
WOOL = [(233,236,236),(240,118,19),(189,68,179),(58,175,217),(248,198,39),(112,185,25),(237,141,172),(62,68,71),
        (142,142,134),(21,137,145),(121,42,172),(53,57,157),(114,71,40),(84,109,27),(160,39,34),(20,21,25)]
CLAY = [(209,178,161),(161,83,37),(149,88,108),(113,108,137),(186,133,35),(103,117,53),(161,78,78),(57,42,35),
        (135,106,97),(87,91,91),(118,70,86),(74,59,91),(77,51,35),(76,83,42),(143,61,46),(37,22,16)]
PLANK = [(162,130,78),(114,84,48),(196,179,123),(160,115,80),(168,90,50),(66,43,20)]
BASE = {1:(125,125,125),2:(95,159,53),3:(134,96,67),4:(122,122,122),9:(47,85,200),12:(219,207,163),13:(136,126,126),
        17:(102,81,50),18:(60,140,40),20:(200,230,240),24:(216,203,155),44:(160,160,160),45:(150,97,83),47:(140,110,70),
        58:(120,80,50),59:(200,180,60),60:(110,75,45),85:(140,110,70),86:(220,130,20),89:(250,220,120),95:(200,200,220),
        98:(122,121,122),102:(190,220,230),103:(150,190,40),118:(60,60,60),126:(162,130,78),141:(240,140,30),155:(235,230,225),
        159:None,160:(200,200,220),161:(70,130,40),162:(150,80,50),166:None,169:(190,230,220),170:(180,150,30),171:None,
        172:(150,92,66),31:(80,150,50),37:(240,230,40),38:(220,50,60)}

def color(c):
    i, m = c >> 4, c & 15
    if i == 35: return WOOL[m]
    if i == 159: return CLAY[m]
    if i == 171: return WOOL[m]
    if i == 95 or i == 160: return tuple(int(v*0.6+90) for v in WOOL[m])
    if i == 5 or i == 126: return PLANK[m % 6]
    return BASE.get(i, (255, 0, 255))

def main():
    a = np.fromfile(sys.argv[1], dtype='<u2').reshape(H, SZ, SX)
    solid = (a != KEEP) & (a != 0) & ((a >> 4) != 166)
    s = 4
    W = (SX + SZ) * s + 20
    Ht = (SX + SZ) * s // 2 + H * s + 20
    img = Image.new('RGB', (W, Ht), (135, 190, 235))
    d = ImageDraw.Draw(img)
    ox = SZ * s + 10
    oy = H * s + 10
    # видимые: сверху пусто, или справа/снизу пусто
    up = np.zeros_like(solid); up[:-1] = solid[1:]
    ex = np.zeros_like(solid); ex[:, :, :-1] = solid[:, :, 1:]
    ez = np.zeros_like(solid); ez[:, :-1, :] = solid[:, 1:, :]
    vis = solid & (~up | ~ex | ~ez)
    ys, zs, xs = np.nonzero(vis)
    order = np.lexsort((ys, xs + zs))
    for k in order:
        y, z, x = ys[k], zs[k], xs[k]
        c = color(int(a[y, z, x]))
        sx = ox + (x - z) * s
        sy = oy + (x + z) * s // 2 - y * s
        top = [(sx, sy), (sx + s, sy + s // 2), (sx, sy + s), (sx - s, sy + s // 2)]
        left = [(sx - s, sy + s // 2), (sx, sy + s), (sx, sy + 2 * s), (sx - s, sy + s + s // 2)]
        right = [(sx, sy + s), (sx + s, sy + s // 2), (sx + s, sy + s + s // 2), (sx, sy + 2 * s)]
        d.polygon(left, fill=tuple(int(v * 0.72) for v in c))
        d.polygon(right, fill=tuple(int(v * 0.86) for v in c))
        d.polygon(top, fill=c)
    img.save(sys.argv[2])
    # вид сверху
    top = np.zeros((SZ, SX, 3), dtype=np.uint8) + 40
    for z in range(SZ):
        for x in range(SX):
            col = a[:, z, x]
            idx = np.nonzero(solid[:, z, x])[0]
            if len(idx):
                y = idx[-1]
                c = color(int(col[y]))
                k = 0.75 + 0.25 * min(1, y / 12)
                top[z, x] = [min(255, int(v * k)) for v in c]
    Image.fromarray(top).resize((SX * 3, SZ * 3), Image.NEAREST).save(sys.argv[2].replace('.png', '-top.png'))

main()
