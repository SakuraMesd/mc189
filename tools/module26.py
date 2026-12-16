#!/usr/bin/env python3
"""Модули режимов на 26.3 (docs/MODULES26.md).

  python tools/module26.py plugin            — собрать плагин HonokaModules → dist/HonokaModules.jar
  python tools/module26.py build <id>        — modules26/<id> → dist/modules26/<id>.jar (клиентская часть подписана)
  python tools/module26.py deploy <id>       — собрать, положить на «Призон» и /modules reload (без перезапуска)

Нужны JDK 25, один раз build-loader и paper/honoka-bridge/build (библиотеки), ключ ~/.mc189-sign.key."""
import glob, hashlib, json, os, re, subprocess, sys, tempfile, urllib.request, zipfile

sys.stdout.reconfigure(encoding="utf-8")
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
VOLUME = "/var/lib/pterodactyl/volumes/811f1186-3c7e-45ee-8d7f-ff07beb2db52"
NAME = r"[a-z0-9_-]{1,32}"


def p(*a):
    return os.path.join(ROOT, *a)


def java(d):
    return glob.glob(os.path.join(d, "**", "*.java"), recursive=True)


def javac(srcs, out, cp):
    r = subprocess.run(["javac", "-nowarn", "-encoding", "UTF-8", "--release", "25", "-proc:none", "-cp", os.pathsep.join(cp), "-d", out, *srcs])
    if r.returncode:
        sys.exit("не собралось — ошибки javac выше")


def lib(path):
    """Библиотека игры для сборки — в dual/lib (не в git)."""
    f = p("dual", "lib", path.rsplit("/", 1)[1])
    if not os.path.isfile(f):
        urllib.request.urlretrieve("https://libraries.minecraft.net/" + path, f)


def paper_cp():
    l = glob.glob(p("paper", "honoka-bridge", "lib", "*.jar"))
    if not any("paper-api" in x for x in l):
        sys.exit("нет библиотек Paper: сначала paper/honoka-bridge/build.ps1 (или build.sh)")
    g = p("dual", "lib", "gson-2.13.1.jar")
    if not os.path.isfile(g):
        urllib.request.urlretrieve("https://repo1.maven.org/maven2/com/google/code/gson/gson/2.13.1/gson-2.13.1.jar", g)
    return l + [g]


def pack(path, entries):
    """Воспроизводимый jar: то же содержимое — тот же sha256, игроки не качают зря."""
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        for name, data in sorted(entries.items()):
            i = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0))
            i.compress_type = zipfile.ZIP_DEFLATED
            i.external_attr = 0o644 << 16
            z.writestr(i, data)


def tree(d):
    r = {}
    for b, _, fs in os.walk(d):
        for f in fs:
            x = os.path.join(b, f)
            with open(x, "rb") as h:
                r[os.path.relpath(x, d).replace(os.sep, "/")] = h.read()
    return r


def sign(text):
    key = os.environ.get("MC189_SIGN_KEY", os.path.expanduser("~/.mc189-sign.key"))
    if not os.path.isfile(key):
        sys.exit("нет ключа подписи " + key)
    exe = p("target", "release", "cadance-sign" + (".exe" if os.name == "nt" else ""))
    if not os.path.isfile(exe):
        subprocess.run(["cargo", "build", "--release", "-q", "-p", "cadance-sign"], cwd=ROOT, check=True)
    with tempfile.TemporaryDirectory() as t:
        f = os.path.join(t, "t")
        with open(f, "wb") as h:
            h.write(text)
        return subprocess.run([exe, "sign", key, f], capture_output=True, text=True, check=True).stdout.strip()


def plugin():
    with tempfile.TemporaryDirectory() as t:
        javac(java(p("paper", "honoka-modules", "src", "main", "java")), t, paper_cp())
        e = tree(t)
        e.update(tree(p("paper", "honoka-modules", "src", "main", "resources")))
        with open(p("paper", "honoka-bridge", "src", "manifest.txt"), "rb") as h:
            e["META-INF/MANIFEST.MF"] = b"Manifest-Version: 1.0\n" + h.read().strip() + b"\n\n"
        os.makedirs(p("dist"), exist_ok=True)
        pack(p("dist", "HonokaModules.jar"), e)
    print("dist/HonokaModules.jar")


def build(mid):
    d = p("modules26", mid)
    with open(os.path.join(d, "module.json"), encoding="utf-8") as h:
        m = json.load(h)
    if m["id"] != mid or not re.fullmatch(NAME, mid) or not re.fullmatch(r"[0-9A-Za-z._+-]{1,32}", m["version"]):
        sys.exit("module.json: id должен совпадать с папкой, version — например 1.0.0")
    with tempfile.TemporaryDirectory() as t:
        sc, cc, api = (os.path.join(t, x) for x in ("s", "c", "api"))
        for x in (sc, cc, api):
            os.makedirs(x)
        e = {}
        if m.get("server"):
            javac(java(p("paper", "honoka-modules", "src", "main", "java")), api, paper_cp())
            javac(java(os.path.join(d, "server")), sc, paper_cp() + [api])
            e.update(tree(sc))
            e.update(tree(os.path.join(d, "server-res")))
        if m.get("client"):
            libs, mod = p("dual", "lib"), p("loader", "build", "dualmod")
            if not os.path.isdir(os.path.join(mod, "ink", "hoka", "client", "api")):
                sys.exit("сначала собери загрузчик: build-loader.ps1 или build-loader.sh")
            for x in ("org/joml/joml/1.10.9/joml-1.10.9.jar", "com/mojang/brigadier/1.3.11/brigadier-1.3.11.jar", "com/mojang/datafixerupper/10.0.21/datafixerupper-10.0.21.jar"):
                lib(x)
            cp = [mod] + glob.glob(os.path.join(libs, "*.jar")) + glob.glob(os.path.join(libs, "fapi", "META-INF", "jars", "*.jar"))
            javac(java(os.path.join(d, "client")), cc, cp)
            c = tree(cc)
            c.update(tree(os.path.join(d, "client-res")))
            c["client.json"] = json.dumps({"id": mid, "version": m["version"], "main": m["client"]}).encode()
            cj = os.path.join(t, "client.jar")
            pack(cj, c)
            with open(cj, "rb") as h:
                b = h.read()
            e["client.jar"] = b
            e["client.sig"] = sign(f"honoka-module26\n{mid}\n{m['version']}\n{hashlib.sha256(b).hexdigest()}\n".encode()).encode()
        e["module.json"] = json.dumps({k: m[k] for k in ("id", "version", "server") if m.get(k)}, ensure_ascii=False).encode()
        os.makedirs(p("dist", "modules26"), exist_ok=True)
        out = p("dist", "modules26", mid + ".jar")
        pack(out, e)
    print(f"dist/modules26/{mid}.jar — {m['version']}, {os.path.getsize(out)} байт")
    return out


def bash():
    """На Windows просто «bash» из Python — это WSL; нужен тот, что с Git."""
    if os.name != "nt":
        return "bash"
    git = subprocess.run(["git", "--exec-path"], capture_output=True, text=True, check=True).stdout.strip()
    for up in ("../../../bin/bash.exe", "../../bin/bash.exe"):
        f = os.path.normpath(os.path.join(git, up))
        if os.path.isfile(f):
            return f
    sys.exit("не нашёл bash из Git: выполни /modules reload на «Призоне» сам")


def deploy(mid):
    f = build(mid)
    d = VOLUME + "/plugins/HonokaModules/modules"
    tmp = f"/root/{mid}.module.jar"
    subprocess.run(["scp", "-q", f, "honoka-ru:" + tmp], check=True)
    subprocess.run(["ssh", "honoka-ru", f"test -d {d} && install -o pterodactyl -g pterodactyl -m 644 {tmp} {d}/{mid}.new && mv {d}/{mid}.new {d}/{mid}.jar; r=$?; rm -f {tmp}; exit $r"], check=True)
    subprocess.run([bash(), "tools/console.sh", "modules reload"], cwd=ROOT, env={**os.environ, "MC189_TARGET": "paper"}, check=True)


if __name__ == "__main__":
    a = sys.argv[1:]
    if a == ["plugin"]:
        plugin()
    elif len(a) == 2 and a[0] in ("build", "deploy") and re.fullmatch(NAME, a[1]):
        {"build": build, "deploy": deploy}[a[0]](a[1])
    else:
        sys.exit(__doc__)
