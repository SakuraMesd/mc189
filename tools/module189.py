#!/usr/bin/env python3
"""Модули клиента 1.8.9 (docs/CLIENT-MODULES.md): приходят с сервера при входе, без выпуска лаунчера.

  python tools/module189.py build <id>                — modules189/<id> → dist/modules189/<id>.jar и <id>.json (подпись)
  python tools/module189.py deploy <id> [sao|cham]    — собрать и положить на сервер (module/client); подхватится сам за 4 с
  python tools/module189.py remove <id> [sao|cham]    — убрать с сервера; у игроков снимется сам

Нужны JDK 17+, собранный loader/build (build-loader) и ключ ~/.mc189-sign.key."""
import glob, hashlib, json, os, re, subprocess, sys, tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from module26 import ROOT, java, pack, p, sign, tree

VOLUMES = {"sao": "173411ac-e251-448b-903e-8b4b843a9b98", "cham": "a078c817-62e2-4618-af8a-126fcdfc812a"}


def build(mid):
    d = p("modules189", mid)
    with open(os.path.join(d, "module.json"), encoding="utf-8") as h:
        m = json.load(h)
    if m["id"] != mid or not re.fullmatch(r"[0-9A-Za-z._+-]{1,32}", m["version"]):
        sys.exit("module.json: id должен совпадать с папкой, version — например 1.0.0")
    cp = [p("loader", "build", "classes"), *glob.glob(p("loader", "lib", "*.jar"))]  # с игрой: класс без пакета может звать её
    if not os.path.isfile(os.path.join(cp[0], "mc189", "loader", "Kit.class")):
        sys.exit("сначала собери загрузчик: build-loader.ps1 или build-loader.sh")
    with tempfile.TemporaryDirectory() as t:
        r = subprocess.run(["javac", "-nowarn", "-encoding", "UTF-8", "--release", "17", "-cp", os.pathsep.join(cp), "-d", t, *java(os.path.join(d, "client"))])
        if r.returncode:
            sys.exit("не собралось — ошибки javac выше")
        e = tree(t)
    e.update(tree(os.path.join(d, "client-res")))
    e["client.json"] = json.dumps({"id": mid, "version": m["version"], "main": m["client"]}).encode()
    out = p("dist", "modules189")
    os.makedirs(out, exist_ok=True)
    jar = os.path.join(out, mid + ".jar")
    pack(jar, e)
    with open(jar, "rb") as h:
        sha = hashlib.sha256(h.read()).hexdigest()
    with open(os.path.join(out, mid + ".json"), "w", encoding="utf-8") as h:
        json.dump({"id": mid, "version": m["version"], "sig": sign(f"honoka-module189\n{mid}\n{m['version']}\n{sha}\n".encode())}, h)
    print(f"dist/modules189/{mid}.jar — {m['version']}, {os.path.getsize(jar)} байт")
    return jar


def deploy(mid, target):
    jar = build(mid)
    d = f"/var/lib/pterodactyl/volumes/{VOLUMES[target]}/module/client"
    subprocess.run(["scp", "-q", jar, jar[:-4] + ".json", "honoka-ru:/root/"], check=True)
    o = "install -o pterodactyl -g pterodactyl"
    subprocess.run(["ssh", "honoka-ru", f"set -e; {o} -d {d}; {o} -m 644 /root/{mid}.jar {d}/{mid}.jar.new; {o} -m 644 /root/{mid}.json {d}/{mid}.json.new; mv {d}/{mid}.jar.new {d}/{mid}.jar; mv {d}/{mid}.json.new {d}/{mid}.json; rm /root/{mid}.jar /root/{mid}.json"], check=True)
    print(f"на сервере {target}: подхватится за несколько секунд")


def remove(mid, target):
    d = f"/var/lib/pterodactyl/volumes/{VOLUMES[target]}/module/client"
    subprocess.run(["ssh", "honoka-ru", f"rm -f {d}/{mid}.json {d}/{mid}.jar"], check=True)
    print(f"{mid} убран с сервера {target}")


if __name__ == "__main__":
    a = sys.argv[1:]
    if len(a) == 2 and a[0] == "build" and re.fullmatch(r"[a-z0-9_-]{1,32}", a[1]):
        build(a[1])
    elif len(a) in (2, 3) and a[0] in ("deploy", "remove") and re.fullmatch(r"[a-z0-9_-]{1,32}", a[1]) and (a + ["sao"])[2] in VOLUMES:
        {"deploy": deploy, "remove": remove}[a[0]](a[1], (a + ["sao"])[2])
    else:
        sys.exit(__doc__)
