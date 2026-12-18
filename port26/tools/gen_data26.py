#!/usr/bin/env python3
"""Данные Mojang для server26 (docs/PORT-26.md): скачать серверный jar нужной версии с серверов Mojang (sha1 сверяется),
снять отчёты генератором данных самой игры и положить нужное в port26/data26/ (в git не идёт — это файлы Mojang).

    python port26/tools/gen_data26.py [версия]      (по умолчанию 26.4.1; нужна Java 25 в PATH)

В data26/: blocks.json (все блоки и состояния с номерами), registries.json (номера встроенных реестров: предметы,
сущности, звуки…), packets.json, version.txt.
"""
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import urllib.request

VERSION = sys.argv[1] if len(sys.argv) > 1 else "26.4.1"
OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "data26")
MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"


def get(url):
    with urllib.request.urlopen(url, timeout=120) as r:
        return r.read()


def main():
    m = json.loads(get(MANIFEST))
    v = next((x for x in m["versions"] if x["id"] == VERSION), None)
    if not v:
        sys.exit(f"нет версии {VERSION} в списке Mojang")
    j = json.loads(get(v["url"]))
    d = j["downloads"]["server"]
    with tempfile.TemporaryDirectory() as tmp:
        jar = os.path.join(tmp, "server.jar")
        b = get(d["url"])
        if hashlib.sha1(b).hexdigest() != d["sha1"]:
            sys.exit("sha1 серверного jar не сошёлся — не беру")
        open(jar, "wb").write(b)
        subprocess.run(["java", "-DbundlerMainClass=net.minecraft.data.Main", "-jar", jar, "--reports", "--output", "out"],
                       cwd=tmp, check=True, stdout=subprocess.DEVNULL)
        os.makedirs(OUT, exist_ok=True)
        for f in ("blocks.json", "registries.json", "packets.json"):
            shutil.copyfile(os.path.join(tmp, "out", "reports", f), os.path.join(OUT, f))
    open(os.path.join(OUT, "version.txt"), "w").write(VERSION)
    blocks = json.load(open(os.path.join(OUT, "blocks.json")))
    print(f"data26: Minecraft {VERSION}, блоков {len(blocks)}, состояний {sum(len(x['states']) for x in blocks.values())} → {OUT}")


if __name__ == "__main__":
    main()
