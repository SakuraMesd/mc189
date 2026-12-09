"""
Запись и чтение схем MC189 (.mcs) из Python — для сборки карт скриптом.

    import sys; sys.path.insert(0, "tools"); from mcs import Schem
    s = Schem()                         # пустая, растёт сама
    s.set(0, 0, 0, "stone")             # по имени (как в //set): ванильное 1.8.9 или наше (tools/blocks_catalog.py)
    s.set(1, 0, 0, "stone_slab:8")      # имя:meta
    s.fill(0, 1, 0, 9, 1, 9, "mc189_build_steel")
    s.save("map.mcs", origin="bottom-center")   # точка вставки — середина низа (как у tools/world_to_schem.py)
    w, h, l, (ox, oy, oz), blocks = Schem.load("map.mcs")

Формат (server/src/edit.rs): b"MC189SC1" + zlib( >u16 w,h,l; >i32 ox,oy,oz; затем w*h*l состояний <u16 (id<<4|meta)
в порядке y, z, x ). (ox, oy, oz) — угол схемы относительно точки вставки. Воздух = 0 (//paste -a его пропускает).
"""
import os
import struct
import sys
import zlib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from blocks_catalog import ours, vanilla  # noqa: E402

_IDS = {n: i for i, n in enumerate(vanilla())}
_IDS.update({b["name"]: b["id"] for b in ours()})


def state(name):
    """'stone' | 'wool:14' | 'minecraft:stone' | '1:0' | 'mc189_build_steel' → id<<4|meta."""
    s = name.strip().lower()
    if s.startswith("minecraft:"):
        s = s[10:]
    meta = 0
    if ":" in s:
        s, m = s.rsplit(":", 1)
        meta = int(m)
        assert 0 <= meta < 16, name
    bid = int(s) if s.isdigit() else _IDS.get(s)
    if bid is None:
        raise KeyError(f"нет такого блока: {name} (список: python tools/blocks_catalog.py)")
    return bid << 4 | meta


class Schem:
    def __init__(self):
        self.b = {}

    def set(self, x, y, z, block):
        self.b[(x, y, z)] = block if isinstance(block, int) else state(block)

    def fill(self, x1, y1, z1, x2, y2, z2, block):
        st = block if isinstance(block, int) else state(block)
        for x in range(min(x1, x2), max(x1, x2) + 1):
            for y in range(min(y1, y2), max(y1, y2) + 1):
                for z in range(min(z1, z2), max(z1, z2) + 1):
                    self.b[(x, y, z)] = st

    def save(self, path, origin="bottom-center"):
        """origin: 'bottom-center' | 'min' (точка вставки = минимальный угол) | (ox, oy, oz) — свой сдвиг угла."""
        if not self.b:
            raise ValueError("пустая схема")
        xs, ys, zs = zip(*self.b)
        x0, y0, z0 = min(xs), min(ys), min(zs)
        w, h, l = max(xs) - x0 + 1, max(ys) - y0 + 1, max(zs) - z0 + 1
        assert max(w, h, l) <= 65535 and w * h * l <= 40_000_000, "больше лимита сервера (40 млн блоков)"
        data = bytearray(w * h * l * 2)
        for (x, y, z), s in self.b.items():
            struct.pack_into("<H", data, (((y - y0) * l + (z - z0)) * w + (x - x0)) * 2, s)
        if origin == "bottom-center":
            o = (-(w // 2), 0, -(l // 2))
        elif origin == "min":
            o = (0, 0, 0)
        else:
            o = tuple(origin)
        open(path, "wb").write(b"MC189SC1" + zlib.compress(struct.pack(">HHHiii", w, h, l, *o) + bytes(data), 9))

    @staticmethod
    def load(path):
        raw = open(path, "rb").read()
        assert raw.startswith(b"MC189SC1"), "не схема MC189"
        raw = zlib.decompress(raw[8:])
        w, h, l, ox, oy, oz = struct.unpack(">HHHiii", raw[:18])
        assert len(raw) == 18 + w * h * l * 2, "размер не сходится"
        return w, h, l, (ox, oy, oz), list(struct.unpack(f"<{w * h * l}H", raw[18:]))
