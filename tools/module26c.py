#!/usr/bin/env python3
"""Модули клиента 26.4.1 на ModKit (docs/MODULES26.md «Клиент 26.4.1»): приходят с server26 при входе, без выпуска лаунчера.

  python tools/module26c.py build <id> [--out <папка>]  — port26/modules26c/<id> → dist/modules26c/<id>.jar и <id>.json (подпись)
  python tools/module26c.py all [--out <папка>]         — все модули modules26c
  --out — сразу в папку сервера (client-mods26/ рядом с server26): подхватится сам за 2–4 с, у игроков — на ходу.

Подпись — ключом обновлений ~/.mc189-sign.key (как у выпусков; другой ключ — MC189_SIGN_KEY, только для проверок).
Нужны JDK 25 и собранный загрузчик: port26/loader26/build.ps1 (классы в dist/classes); игра — MC26_CLIENT или port26-ext/mc."""
import glob, hashlib, json, os, re, shutil, sys, tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from module26 import NAME, ROOT, java, javac, pack, p, sign, tree

SIGNED = "honoka-mods26\n"  # как ClientMods.SIGNED


def classpath():
    client = os.environ.get("MC26_CLIENT", os.path.join(os.path.dirname(ROOT), "port26-ext", "mc", "client-26.4.1.jar"))
    classes = p("port26", "loader26", "dist", "classes")
    if not os.path.isfile(os.path.join(classes, "honoka", "loader26", "kit", "ModKit.class")):
        sys.exit("сначала собери загрузчик: port26/loader26/build.ps1")
    libs = glob.glob(os.path.join(os.path.dirname(client), "gen", "libraries", "**", "*.jar"), recursive=True)
    return [classes, client, *libs]


def build(mid, out=None):
    d = p("port26", "modules26c", mid)
    with open(os.path.join(d, "module.json"), encoding="utf-8") as h:
        m = json.load(h)
    if m["id"] != mid or not re.fullmatch(r"[0-9A-Za-z._+-]{1,32}", m["version"]) or not m.get("client"):
        sys.exit(f"{mid}/module.json: id как у папки, version (1.0.0) и client (главный класс)")
    with tempfile.TemporaryDirectory() as t:
        javac(java(os.path.join(d, "client")), t, classpath())
        e = tree(t)
    e.update(tree(os.path.join(d, "client-res")))
    e["client.json"] = json.dumps({"id": mid, "version": m["version"], "main": m["client"]}).encode()
    dist = p("dist", "modules26c")
    os.makedirs(dist, exist_ok=True)
    jar = os.path.join(dist, mid + ".jar")
    pack(jar, e)
    with open(jar, "rb") as h:
        sha = hashlib.sha256(h.read()).hexdigest()
    desc = os.path.join(dist, mid + ".json")
    with open(desc, "w", encoding="utf-8") as h:
        json.dump({"id": mid, "version": m["version"], "sig": sign(f"{SIGNED}{mid}\n{m['version']}\n{sha}\n".encode())}, h)
    print(f"dist/modules26c/{mid}.jar — {m['version']}, {os.path.getsize(jar)} байт, sha {sha[:12]}")
    if out:
        os.makedirs(out, exist_ok=True)
        # сначала файл, потом описание — сервер ждёт, пока папка устоится, и берёт пару целиком
        shutil.copyfile(jar, os.path.join(out, mid + ".jar.new"))
        os.replace(os.path.join(out, mid + ".jar.new"), os.path.join(out, mid + ".jar"))
        shutil.copyfile(desc, os.path.join(out, mid + ".json.new"))
        os.replace(os.path.join(out, mid + ".json.new"), os.path.join(out, mid + ".json"))
        print(f"  → {out}")
    return jar


if __name__ == "__main__":
    a = sys.argv[1:]
    out = None
    if "--out" in a:
        i = a.index("--out")
        if i + 1 >= len(a):
            sys.exit(__doc__)
        out = a[i + 1]
        del a[i:i + 2]
    if len(a) == 2 and a[0] == "build" and re.fullmatch(NAME, a[1]):
        build(a[1], out)
    elif a == ["all"]:
        for mid in sorted(os.listdir(p("port26", "modules26c"))):
            if os.path.isfile(p("port26", "modules26c", mid, "module.json")):
                build(mid, out)
    else:
        sys.exit(__doc__)
