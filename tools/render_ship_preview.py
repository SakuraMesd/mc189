"""Превью кораблей из loader/res/mc189_ships/*.json: три вида (сбоку, сверху, спереди-сверху-сбоку).
  python tools/render_ship_preview.py [выход.png] [вид]
Система корабля: нос +Z, верх +Y, левый борт +X. Подпись «НОС» ставится у +Z."""
import json, math, os, sys
import numpy as np
from PIL import Image, ImageDraw

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
RES = os.path.join(ROOT, "loader", "res")
W = 520


def render(ship, tex, yaw, pitch):
    th, tw = tex.shape[:2]
    size = max(2 * h for h in ship["half"]) * 1.15
    cy, cp, sy, sp = math.cos(yaw), math.cos(pitch), math.sin(yaw), math.sin(pitch)

    def proj(p):
        x, y, z = p
        x, z = x * cy - z * sy, x * sy + z * cy
        y, z = y * cp - z * sp, y * sp + z * cp
        s = W / size
        return W / 2 + x * s, W / 2 - y * s, z

    img = np.zeros((W, W, 4), np.uint8)
    img[..., :3] = (34, 38, 46); img[..., 3] = 255
    zb = np.full((W, W), np.inf)
    for t in ship["tris"]:
        pts = [(proj(t[k * 5:k * 5 + 3]), t[k * 5 + 3:k * 5 + 5]) for k in range(3)]
        n = t[15:18]
        # нормаль в вид: свет сверху-спереди; обе стороны (материал двусторонний)
        shade = 0.45 + 0.55 * abs(n[1] * 0.7 + n[2] * 0.3 + n[0] * 0.2)
        (a, ua), (b, ub), (c, uc) = pts
        xs, ys = [a[0], b[0], c[0]], [a[1], b[1], c[1]]
        x0, x1 = max(0, int(min(xs))), min(W - 1, int(max(xs)) + 1)
        y0, y1 = max(0, int(min(ys))), min(W - 1, int(max(ys)) + 1)
        den = (b[1] - c[1]) * (a[0] - c[0]) + (c[0] - b[0]) * (a[1] - c[1])
        if abs(den) < 1e-9 or x1 < x0 or y1 < y0:
            continue
        X, Y = np.meshgrid(np.arange(x0, x1 + 1) + 0.5, np.arange(y0, y1 + 1) + 0.5)
        w0 = ((b[1] - c[1]) * (X - c[0]) + (c[0] - b[0]) * (Y - c[1])) / den
        w1 = ((c[1] - a[1]) * (X - c[0]) + (a[0] - c[0]) * (Y - c[1])) / den
        w2 = 1 - w0 - w1
        inside = (w0 >= -1e-6) & (w1 >= -1e-6) & (w2 >= -1e-6)
        depth = -(w0 * a[2] + w1 * b[2] + w2 * c[2])
        u = (w0 * ua[0] + w1 * ub[0] + w2 * uc[0]) * tw
        v = (w0 * ua[1] + w1 * ub[1] + w2 * uc[1]) * th
        col = tex[np.clip(v.astype(int), 0, th - 1), np.clip(u.astype(int), 0, tw - 1)]
        sub = zb[y0:y1 + 1, x0:x1 + 1]
        m = inside & (col[..., 3] > 0) & (depth < sub)
        sub[m] = depth[m]
        region = img[y0:y1 + 1, x0:x1 + 1]
        region[m, :3] = (col[..., :3] * shade).astype(np.uint8)[m]
    return Image.fromarray(img).convert("RGB")


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "docs", "ship-preview.png")
    kind = sys.argv[2] if len(sys.argv) > 2 else "corabll"
    ship = json.load(open(os.path.join(RES, "mc189_ships", kind + ".json")))
    tex = np.asarray(Image.open(os.path.join(RES, "assets/minecraft/textures/ships", kind + ".png")).convert("RGBA"))
    # камера смотрит вдоль −z (в проекции z больше — ближе): yaw=0 → смотрим с +Z?  Подбираем так: «сзади-сверху-сбоку»
    views = [("сбоку (нос вправо)", math.radians(90), 0.0), ("сверху (нос вверх)", 0.0, math.radians(-89)),
             ("сзади-сверху-сбоку", math.radians(215), math.radians(30)), ("спереди-сверху", math.radians(30), math.radians(25))]
    sheet = Image.new("RGB", (W * 2, W * 2 + 0), (0, 0, 0))
    d = ImageDraw.Draw(sheet)
    for i, (name, yaw, pitch) in enumerate(views):
        im = render(ship, tex, yaw, pitch)
        sheet.paste(im, ((i % 2) * W, (i // 2) * W))
        d.text(((i % 2) * W + 8, (i // 2) * W + 8), name, fill=(255, 255, 120))
    sheet.save(out)
    print(out)


if __name__ == "__main__":
    main()
