#!/usr/bin/env python3
"""Видео → .mjv для голограмм (docs/HOLO.md §6): кадры JPEG подряд, без звука.

    python tools/holo_video.py ролик.mp4 [выход.mjv] [--width 320] [--fps 15] [--quality 5] [--max-seconds 120]

Нужен ffmpeg в PATH. Формат .mjv: "MJV1", i32 ширина, i32 высота, f32 кадров/с, i32 кадров, затем размеры кадров
(i32 каждый) и сами JPEG подряд; числа big-endian. Готовый файл кладётся на сервер в module/holograms/videos/.
Ширина 320 и 15 кадров/с — ~1 МБ на 10 с: клиент качает видео один раз и хранит у себя.
"""
import argparse
import os
import struct
import subprocess
import sys
import tempfile


def main():
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("src")
    ap.add_argument("out", nargs="?")
    ap.add_argument("--width", type=int, default=320)
    ap.add_argument("--fps", type=float, default=15)
    ap.add_argument("--quality", type=int, default=5, help="2 (лучше, больше) … 15 (хуже, меньше)")
    ap.add_argument("--max-seconds", type=float, default=120)
    a = ap.parse_args()
    out = a.out or os.path.splitext(a.src)[0] + ".mjv"
    with tempfile.TemporaryDirectory() as tmp:
        # ширина кратна 2, высота по пропорции (кратна 2)
        cmd = ["ffmpeg", "-v", "error", "-y", "-i", a.src, "-t", str(a.max_seconds), "-an",
               "-vf", f"fps={a.fps},scale={a.width}:-2:flags=lanczos", "-q:v", str(a.quality),
               os.path.join(tmp, "f%06d.jpg")]
        r = subprocess.run(cmd)
        if r.returncode != 0:
            sys.exit("ffmpeg не справился")
        frames = sorted(f for f in os.listdir(tmp) if f.endswith(".jpg"))
        if not frames:
            sys.exit("нет кадров")
        blobs = [open(os.path.join(tmp, f), "rb").read() for f in frames]
    # размер кадра — из заголовка JPEG (маркер SOF)
    d = blobs[0]
    i, w, h = 2, 0, 0
    while i < len(d):
        if d[i] != 0xFF:
            i += 1
            continue
        m = d[i + 1]
        if m in (0xC0, 0xC1, 0xC2):
            h, w = struct.unpack(">HH", d[i + 5:i + 9])
            break
        i += 2 + struct.unpack(">H", d[i + 2:i + 4])[0]
    with open(out, "wb") as f:
        f.write(b"MJV1" + struct.pack(">iifi", w, h, a.fps, len(blobs)))
        f.write(b"".join(struct.pack(">i", len(b)) for b in blobs))
        for b in blobs:
            f.write(b)
    size = os.path.getsize(out)
    print(f"{out}: {w}x{h}, {len(blobs)} кадров, {a.fps:g} к/с ({len(blobs) / a.fps:.1f} с), {size / 1024:.0f} КБ")


if __name__ == "__main__":
    main()
