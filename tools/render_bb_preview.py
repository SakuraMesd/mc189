"""Превью моделей Blockbench так, как их получит игра (из loader/res/mc189_bb/*.json): лист с картинками.
  python tools/render_bb_preview.py <выход.png>"""
import io, json, math, os, sys
import numpy as np
from PIL import Image, ImageDraw

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
RES = os.path.join(ROOT, "loader", "res")
CELL = 300


def render(mesh):
    texs = [np.asarray(Image.open(os.path.join(RES, "assets/minecraft/textures", t + ".png")).convert("RGBA")) for t in mesh["tex"]]
    lo, hi = mesh["bounds"]
    c = [(lo[i] + hi[i]) / 2 for i in range(3)]
    size = max(hi[i] - lo[i] for i in range(3))
    yaw, pitch = math.radians(180 - 35), math.radians(25)  # смотрим на лицо (север): спереди-справа-сверху
    def proj(p):
        x, y, z = p[0] - c[0], p[1] - c[1], p[2] - c[2]
        x, z = x * math.cos(yaw) - z * math.sin(yaw), x * math.sin(yaw) + z * math.cos(yaw)
        y, z = y * math.cos(pitch) - z * math.sin(pitch), y * math.sin(pitch) + z * math.cos(pitch)
        s = CELL * 0.8 / size
        return CELL / 2 + x * s, CELL / 2 - y * s, z  # z: больше — ближе к камере (камера на −z)
    img = np.zeros((CELL, CELL, 4), np.uint8)
    zb = np.full((CELL, CELL), np.inf)
    for q in mesh["quads"]:
        tex = texs[q[0]]
        th, tw = tex.shape[:2]
        vs = [(q[1 + k * 5:4 + k * 5], q[4 + k * 5:6 + k * 5]) for k in range(4)]
        n = q[21:24]
        shade = n[0] ** 2 * 0.6 + n[2] ** 2 * 0.8 + n[1] ** 2 * (1 if n[1] > 0 else 0.5)
        pts = [(proj(p), uv) for p, uv in vs]
        for tri in ((0, 1, 2), (0, 2, 3)):
            (a, ua), (b, ub), (cc, uc) = (pts[i] for i in tri)
            xs, ys = [a[0], b[0], cc[0]], [a[1], b[1], cc[1]]
            x0, x1 = max(0, int(min(xs))), min(CELL - 1, int(max(xs)) + 1)
            y0, y1 = max(0, int(min(ys))), min(CELL - 1, int(max(ys)) + 1)
            den = (b[1] - cc[1]) * (a[0] - cc[0]) + (cc[0] - b[0]) * (a[1] - cc[1])
            if abs(den) < 1e-9 or x1 < x0 or y1 < y0:
                continue
            X, Y = np.meshgrid(np.arange(x0, x1 + 1) + 0.5, np.arange(y0, y1 + 1) + 0.5)
            w0 = ((b[1] - cc[1]) * (X - cc[0]) + (cc[0] - b[0]) * (Y - cc[1])) / den
            w1 = ((cc[1] - a[1]) * (X - cc[0]) + (a[0] - cc[0]) * (Y - cc[1])) / den
            w2 = 1 - w0 - w1
            inside = (w0 >= 0) & (w1 >= 0) & (w2 >= 0)
            depth = -(w0 * a[2] + w1 * b[2] + w2 * cc[2])
            u = (w0 * ua[0] + w1 * ub[0] + w2 * uc[0]) * tw
            v = (w0 * ua[1] + w1 * ub[1] + w2 * uc[1]) * th
            col = tex[np.clip(v.astype(int), 0, th - 1), np.clip(u.astype(int), 0, tw - 1)]
            sub = zb[y0:y1 + 1, x0:x1 + 1]
            m = inside & (col[..., 3] > 0) & (depth < sub)
            sub[m] = depth[m]
            rgb = (col[..., :3] * shade).astype(np.uint8)
            region = img[y0:y1 + 1, x0:x1 + 1]
            region[m, :3] = rgb[m]
            region[m, 3] = 255
    return Image.fromarray(img)


def main():
    lines = [l.strip() for l in open(os.path.join(ROOT, "models/bbmodel/blocks.txt"), encoding="utf-8") if l.strip() and not l.startswith("#")]
    cols = 6
    rows = (len(lines) + cols - 1) // cols
    sheet = Image.new("RGB", (cols * CELL, rows * (CELL + 24)), (34, 38, 46))
    d = ImageDraw.Draw(sheet)
    for i, l in enumerate(lines):
        _, bid, title = l.split(";")
        mesh = json.load(open(os.path.join(RES, "mc189_bb", bid + ".json")))
        im = render(mesh)
        x, y = (i % cols) * CELL, (i // cols) * (CELL + 24)
        sheet.paste(im, (x, y), im)
        d.text((x + 8, y + CELL + 4), "%s (%d)" % (bid, len(mesh["quads"])), fill=(220, 220, 220))
    sheet.save(sys.argv[1])
    print(sys.argv[1])


if __name__ == "__main__":
    main()
