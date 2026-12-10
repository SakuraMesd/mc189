#!/usr/bin/env python3
"""Render 1.8.9-format JSON block models to a PNG contact sheet.

Usage: python tools/preview_blocks.py out.png name1 name2 ...
       (a name may be written name:variant_key to force a blockstate variant key)
"""
import json
import math
import os
import sys

from PIL import Image, ImageDraw

ROOT = r"D:\HOKARIA-Project\mc189\loader\res\assets\minecraft"
MODELS = os.path.join(ROOT, "models", "block")
STATES = os.path.join(ROOT, "blockstates")
TEXROOT = (r"C:\Users\almer\AppData\Local\Temp\claude\s\399646789013\scratchpad"
           r"\alt\MC189\modern\26.3\assets\minecraft\textures")

TILE = 128
SS = 4          # supersampling
COLS = 8
LABEL_H = 18
BG = (212, 212, 212, 255)

_json_cache, _tex_cache = {}, {}


def load_json(path):
    if path not in _json_cache:
        try:
            with open(path, encoding="utf-8") as f:
                _json_cache[path] = json.load(f)
        except Exception:
            _json_cache[path] = None
    return _json_cache[path]


def model_path(ref):
    ref = ref.split(":", 1)[-1]
    if ref.startswith("block/"):
        ref = ref[6:]
    return os.path.join(MODELS, *ref.split("/")) + ".json"


def resolve_model(ref, depth=0):
    """Return (textures, elements) with parent inheritance."""
    data = load_json(model_path(ref)) if depth < 12 else None
    if data is None:
        return {}, None
    tex, elems = {}, None
    if data.get("parent"):
        tex, elems = resolve_model(data["parent"], depth + 1)
        tex = dict(tex)
    tex.update(data.get("textures", {}))
    if "elements" in data:
        elems = data["elements"]
    return tex, elems


def get_texture(ref):
    ref = ref.split(":", 1)[-1]
    if ref in _tex_cache:
        return _tex_cache[ref]
    p = os.path.join(TEXROOT, *ref.split("/")) + ".png"
    img = None
    if os.path.exists(p):
        img = Image.open(p).convert("RGBA")
        if img.height > img.width:
            img = img.crop((0, 0, img.width, img.width))
    _tex_cache[ref] = img
    return img


def resolve_var(tex, name):
    seen = 0
    while isinstance(name, str) and name.startswith("#") and seen < 20:
        name = tex.get(name[1:])
        seen += 1
    return name if isinstance(name, str) and not name.startswith("#") else None


# ---------------------------------------------------------------- geometry
def rot_axis(p, axis, ang, o):
    a = math.radians(ang)
    c, s = math.cos(a), math.sin(a)
    x, y, z = p[0] - o[0], p[1] - o[1], p[2] - o[2]
    if axis == "x":
        y, z = y * c - z * s, y * s + z * c
    elif axis == "y":
        x, z = x * c + z * s, -x * s + z * c
    else:
        x, y = x * c - y * s, x * s + y * c
    return (x + o[0], y + o[1], z + o[2])


def variant_rot(p, vx, vy):
    """Blockstate rotation about (8,8,8): x first, then y (clockwise from above)."""
    x, y, z = p[0] - 8, p[1] - 8, p[2] - 8
    if vx:
        a = math.radians(vx)
        c, s = math.cos(a), math.sin(a)
        y, z = y * c + z * s, -y * s + z * c
    if vy:
        a = math.radians(vy)
        c, s = math.cos(a), math.sin(a)
        x, z = x * c - z * s, x * s + z * c
    return (x + 8, y + 8, z + 8)


def face_corners(face, f, t):
    x1, y1, z1 = f
    x2, y2, z2 = t
    # TL, TR, BR, BL as seen when looking at the face
    return {
        "up": [(x1, y2, z1), (x2, y2, z1), (x2, y2, z2), (x1, y2, z2)],
        "down": [(x1, y1, z2), (x2, y1, z2), (x2, y1, z1), (x1, y1, z1)],
        "north": [(x2, y2, z1), (x1, y2, z1), (x1, y1, z1), (x2, y1, z1)],
        "south": [(x1, y2, z2), (x2, y2, z2), (x2, y1, z2), (x1, y1, z2)],
        "west": [(x1, y2, z1), (x1, y2, z2), (x1, y1, z2), (x1, y1, z1)],
        "east": [(x2, y2, z2), (x2, y2, z1), (x2, y1, z1), (x2, y1, z2)],
    }[face]


def default_uv(face, f, t):
    x1, y1, z1 = f
    x2, y2, z2 = t
    return {
        "up": [x1, z1, x2, z2],
        "down": [x1, 16 - z2, x2, 16 - z1],
        "north": [16 - x2, 16 - y2, 16 - x1, 16 - y1],
        "south": [x1, 16 - y2, x2, 16 - y1],
        "west": [z1, 16 - y2, z2, 16 - y1],
        "east": [16 - z2, 16 - y2, 16 - z1, 16 - y1],
    }[face]


# camera: from south-east, elevated
ELEV = math.radians(30)
SQ = math.sqrt(0.5)


def project(p):
    x, y, z = p[0] - 8, p[1] - 8, p[2] - 8
    right = (x - z) * SQ
    horiz = (x + z) * SQ            # toward camera
    up = y * math.cos(ELEV) - horiz * math.sin(ELEV)
    depth = horiz * math.cos(ELEV) + y * math.sin(ELEV)
    return right, up, depth


VIEW = (SQ * math.cos(ELEV), math.sin(ELEV), SQ * math.cos(ELEV))  # toward camera (x,y,z)
SHADE = {"up": 1.0, "down": 0.5, "south": 0.8, "north": 0.8, "east": 0.65, "west": 0.65}


def shade_for(n):
    ax = max(range(3), key=lambda i: abs(n[i]))
    if ax == 1:
        return 1.0 if n[1] > 0 else 0.5
    if ax == 2:
        return 0.8
    return 0.65


def build_quads(ref, vx, vy):
    tex, elems = resolve_model(ref)
    quads = []
    for el in elems or []:
        f, t = el["from"], el["to"]
        rot = el.get("rotation")
        for fname, fd in el.get("faces", {}).items():
            tref = resolve_var(tex, fd.get("texture", ""))
            uv = fd.get("uv") or default_uv(fname, f, t)
            k = (fd.get("rotation", 0) // 90) % 4
            u1, v1, u2, v2 = uv
            uvs = [(u1, v1), (u2, v1), (u2, v2), (u1, v2)]
            uvs = [uvs[(i - k) % 4] for i in range(4)]
            pts = face_corners(fname, f, t)
            if rot:
                o = rot.get("origin", [8, 8, 8])
                pts = [rot_axis(p, rot["axis"], rot["angle"], o) for p in pts]
                # (rescale ignored)
            pts = [variant_rot(p, vx, vy) for p in pts]
            quads.append((pts, uvs, tref))
    return quads


def sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def render_quads(quads, size):
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    scale = size * 0.80 / 24.0
    cx = size / 2
    cy = size / 2

    def scr(p):
        r, u, _ = project(p)
        return (cx + r * scale, cy - u * scale)

    items = []
    for pts, uvs, tref in quads:
        # normal from TL,TR,BL (outward for faces defined in view order)
        e1, e2 = sub(pts[1], pts[0]), sub(pts[3], pts[0])
        n = cross(e2, e1)
        ln = math.sqrt(sum(c * c for c in n))
        if ln < 1e-9:
            continue
        n = tuple(c / ln for c in n)
        facing = n[0] * VIEW[0] + n[1] * VIEW[1] + n[2] * VIEW[2]
        if facing <= 1e-6:
            continue
        depth = sum(project(p)[2] for p in pts) / 4
        items.append((depth, pts, uvs, tref, n))
    items.sort(key=lambda it: it[0])

    for depth, pts, uvs, tref, n in items:
        tx = get_texture(tref) if tref else None
        sh = shade_for(n)
        S = [scr(p) for p in pts]
        (u0, v0), (ua, va), (ub, vb), (uc, vc) = uvs  # TL, TR, BR, BL
        # affine: pt(s,t) = TL + s*(TR-TL) + t*(BL-TL); uv(s,t) likewise
        du_s, dv_s = ua - u0, va - v0
        du_t, dv_t = uc - u0, vc - v0

        def uv_to_st(u, v):
            det = du_s * dv_t - du_t * dv_s
            if abs(det) < 1e-9:
                return None
            a, b = u - u0, v - v0
            s = (a * dv_t - du_t * b) / det
            t = (du_s * b - a * dv_s) / det
            return s, t

        def st_to_scr(s, t):
            return (S[0][0] + s * (S[1][0] - S[0][0]) + t * (S[3][0] - S[0][0]),
                    S[0][1] + s * (S[1][1] - S[0][1]) + t * (S[3][1] - S[0][1]))

        if tx is None:
            col = (255, 0, 255, 255)
            d.polygon(S, fill=(int(col[0] * sh), 0, int(col[2] * sh), 255))
            continue
        tw = tx.width
        k = tw / 16.0
        umin, umax = sorted((u1 := u0, ua if abs(ua - u0) > 1e-9 else ub))
        # uv rect: u range from the two distinct u values, v likewise
        us = sorted({u0, ua, ub, uc})
        vs = sorted({v0, va, vb, vc})
        umin, umax, vmin, vmax = us[0], us[-1], vs[0], vs[-1]
        iu0, iu1 = int(math.floor(umin * k + 1e-6)), int(math.ceil(umax * k - 1e-6))
        iv0, iv1 = int(math.floor(vmin * k + 1e-6)), int(math.ceil(vmax * k - 1e-6))
        px = tx.load()
        for iv in range(iv0, iv1):
            for iu in range(iu0, iu1):
                a0, a1 = max(iu / k, umin), min((iu + 1) / k, umax)
                b0, b1 = max(iv / k, vmin), min((iv + 1) / k, vmax)
                if a1 <= a0 or b1 <= b0:
                    continue
                cu = int(math.floor(((a0 + a1) / 2) * k)) % tw
                cv = int(math.floor(((b0 + b1) / 2) * k)) % tw
                r, g, b, al = px[cu, cv]
                if al < 128:
                    continue
                poly = []
                ok = True
                for (uu, vv) in ((a0, b0), (a1, b0), (a1, b1), (a0, b1)):
                    st = uv_to_st(uu, vv)
                    if st is None:
                        ok = False
                        break
                    poly.append(st_to_scr(*st))
                if not ok:
                    continue
                c = (int(r * sh), int(g * sh), int(b * sh), 255)
                d.polygon(poly, fill=c, outline=c)
    return img


# ---------------------------------------------------------------- blockstates
def pick_variant(name):
    key = None
    if ":" in name:
        name, key = name.split(":", 1)
    bs = load_json(os.path.join(STATES, name + ".json"))
    if not bs:
        return None
    variants = bs.get("variants")
    if variants:
        v = None
        if key is not None and key in variants:
            v = variants[key]
        else:
            for k in variants:
                if k == "facing=south":
                    v = variants[k]
                    break
            if v is None:
                for k in variants:
                    if "facing=south" in k.split(","):
                        v = variants[k]
                        break
            if v is None:
                v = variants.get("normal") or variants.get("") or next(iter(variants.values()))
        if isinstance(v, list):
            v = v[0]
        return [v]
    if "multipart" in bs:  # apply entries without a condition
        out = []
        for part in bs["multipart"]:
            if "when" not in part:
                a = part["apply"]
                out.append(a[0] if isinstance(a, list) else a)
        return out or None
    return None


def render_block(name):
    vs = pick_variant(name)
    base = name.split(":", 1)[0]
    if vs is None:
        # fall back to a bare model of the same name
        vs = [{"model": "m/" + base}] if os.path.exists(model_path("m/" + base)) else None
    if vs is None:
        return None
    quads = []
    for v in vs:
        quads += build_quads(v["model"], v.get("x", 0), v.get("y", 0))
    return render_quads(quads, TILE * SS).resize((TILE, TILE), Image.LANCZOS)


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        sys.exit(1)
    out, names = sys.argv[1], sys.argv[2:]
    rows = (len(names) + COLS - 1) // COLS
    sheet = Image.new("RGBA", (COLS * TILE, rows * (TILE + LABEL_H)), BG)
    sd = ImageDraw.Draw(sheet)
    for i, n in enumerate(names):
        x, y = (i % COLS) * TILE, (i // COLS) * (TILE + LABEL_H)
        try:
            tile = render_block(n)
        except Exception as e:  # keep going
            print("ERROR", n, repr(e))
            tile = None
        if tile is None:
            sd.line((x + 20, y + 20, x + TILE - 20, y + TILE - 20), fill=(200, 0, 0, 255), width=3)
            sd.line((x + 20, y + TILE - 20, x + TILE - 20, y + 20), fill=(200, 0, 0, 255), width=3)
            print("no model:", n)
        else:
            sheet.alpha_composite(tile, (x, y))
        label = n if len(n) <= 21 else n[:20] + "~"
        sd.text((x + 3, y + TILE + 2), label, fill=(0, 0, 0, 255))
    sheet.convert("RGB").save(out)
    print("saved", out)


if __name__ == "__main__":
    main()
