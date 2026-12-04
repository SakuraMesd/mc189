"""Чтение миров Minecraft новых версий (Anvil, 1.18+): NBT, регионы .mca, секции 16³ с палитрой состояний блоков.
Только стандартная библиотека. Используется tools/world_to_schem.py."""
import gzip
import os
import struct
import zlib


class _R:
    def __init__(self, b):
        self.b, self.p = b, 0

    def take(self, n):
        v = self.b[self.p:self.p + n]
        self.p += n
        return v

    def u(self, fmt):
        n = struct.calcsize(fmt)
        v = struct.unpack(">" + fmt, self.b[self.p:self.p + n])
        self.p += n
        return v[0]


def _payload(r, t):
    if t == 1: return r.u("b")
    if t == 2: return r.u("h")
    if t == 3: return r.u("i")
    if t == 4: return r.u("q")
    if t == 5: return r.u("f")
    if t == 6: return r.u("d")
    if t == 7: return r.take(r.u("i"))
    if t == 8: return r.take(r.u("H")).decode("utf-8", "replace")
    if t == 9:
        et, n = r.u("b"), r.u("i")
        return [_payload(r, et) for _ in range(n)]
    if t == 10:
        d = {}
        while True:
            ct = r.u("b")
            if ct == 0:
                return d
            name = r.take(r.u("H")).decode("utf-8", "replace")
            d[name] = _payload(r, ct)
    if t == 11:
        n = r.u("i")
        return list(struct.unpack(">%di" % n, r.take(4 * n)))
    if t == 12:
        n = r.u("i")
        return list(struct.unpack(">%dq" % n, r.take(8 * n)))
    raise ValueError("тег NBT %d" % t)


def nbt(data):
    """Корневой compound (имя корня отбрасывается)."""
    if data[:2] == b"\x1f\x8b":
        data = gzip.decompress(data)
    r = _R(data)
    t = r.u("b")
    r.take(r.u("H"))
    return _payload(r, t)


def chunks(region_path):
    """Все чанки региона: (cx, cz, nbt)."""
    data = open(region_path, "rb").read()
    if len(data) < 8192:
        return
    name = os.path.basename(region_path).split(".")
    rx, rz = int(name[1]), int(name[2])
    for i in range(1024):
        off, = struct.unpack(">I", data[i * 4:i * 4 + 4])
        if off == 0:
            continue
        sector = (off >> 8) * 4096
        ln, comp = struct.unpack(">IB", data[sector:sector + 5])
        raw = data[sector + 5:sector + 4 + ln]
        if comp == 2:
            raw = zlib.decompress(raw)
        elif comp == 1:
            raw = gzip.decompress(raw)
        elif comp != 3:
            continue
        yield rx * 32 + (i & 31), rz * 32 + (i >> 5), nbt(raw)


def state_name(p):
    """Состояние из палитры → 'minecraft:oak_stairs[facing=east,half=bottom]'."""
    props = p.get("Properties") or {}
    if not props:
        return p["Name"]
    return p["Name"] + "[" + ",".join("%s=%s" % (k, props[k]) for k in sorted(props)) + "]"


def section_blocks(sec):
    """Секция → (палитра имён, список 4096 индексов) или None, если только воздух. Порядок индексов: y, z, x."""
    bs = sec.get("block_states")
    if not bs:
        return None
    pal = [state_name(p) for p in bs["palette"]]
    if len(pal) == 1:
        if pal[0].endswith(":air") or pal[0].endswith("cave_air") or pal[0].endswith("void_air"):
            return None
        return pal, [0] * 4096
    bits = max(4, (len(pal) - 1).bit_length())
    per = 64 // bits
    mask = (1 << bits) - 1
    out = []
    for v in bs["data"]:
        v &= (1 << 64) - 1
        for k in range(per):
            out.append((v >> (k * bits)) & mask)
            if len(out) == 4096:
                return pal, out
    return pal, out[:4096]
