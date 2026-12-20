#!/usr/bin/env python3
"""Выпуск клиента 26.4.1 (docs/CLIENT-UPDATES26.md): игроки получат его при следующем запуске Cadance26, не перекачивая
лаунчер. Перенос tools/publish_client.py 1.8.9 (--cadance) на port26.

    python tools/publish_client26.py               — собрать loader26 и launcher26 с номером выпуска, подписать, залить
    python tools/publish_client26.py --dry <папка> — только собрать папку выпуска (проверка на своём HTTP, ничего не льёт)
    --seq N             — номер выпуска вручную (проверки с --dry)
    --no-build          — не пересобирать loader26 (взять port26/loader26/dist)
    --app <exe>         — готовый лаунчер вместо сборки (проверки)
    --key <файл>        — ключ подписи (проверки — временный, upd26-sign keygen); иначе MC189_SIGN_KEY или ~/.mc189-sign.key

Ключ — тот же ed25519, что у 1.8.9 (открытый вшит в upd26: PUBKEY). Боевой выпуск чужим ключом не выйдет: лаунчеры его
отвергнут — скрипт сверяет открытый ключ с PUBKEY и отказывается. Подписывает port26/upd26 (bin upd26-sign), он же
проверяет готовую папку (check) до заливки.
Публикуется закоммиченное: незакоммиченные правки клиента — отказ; коммит без всего origin/main — отказ (как 1.8.9).
Куда: сайт honoka-web:public_html/upd26 → https://mc-ru.org/upd26/ и прежний адрес honoka-ru:/opt/cadance/upd26 →
https://node.hoka.ink:8444/cadance/upd26/ (manifest.json, manifest.sig, files/<sha256>). Cadance26.exe для новых игроков —
public_html/dl/cadance26-exe (mc-ru.org/Cadance26.exe — правило в .htaccess: хостинг держит *.exe в кэше год). Метка выпуска загрузчика — client_build26.txt в папку выпуска и серверам 26 (VOLUMES26):
игроку со старым клиентом сервер скажет «перезапусти лаунчер».
"""
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.request
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P26 = os.path.join(ROOT, "port26")
LOADER = os.path.join(P26, "loader26")
LAUNCHER = os.path.join(P26, "launcher26")
UPD = os.path.join(P26, "upd26")
TARGET = os.environ.get("CADANCE26_TARGET", os.path.join(ROOT, "target", "publish26"))
TOOLCHAIN = "+stable-x86_64-pc-windows-gnu" if os.name == "nt" else "+stable"
HOST = "honoka-ru"
REMOTE = "/opt/cadance/upd26"
URL = "https://node.hoka.ink:8444/cadance/upd26/"
WEB = "honoka-web"
WEB_DIR = "public_html"
WEB_URL = "https://mc-ru.org/upd26/"
# запасные зеркала (в подписанном списке, лаунчер берёт их после сайта); «{}» — место имени файла (выпуски GitHub)
MIRRORS = []
# серверы 26, которым пишем client_build26.txt (uuid томов Pterodactyl) — дописать, когда server26 встанет на панель
VOLUMES26 = {"sao": "173411ac-e251-448b-903e-8b4b843a9b98", "cham": "a078c817-62e2-4618-af8a-126fcdfc812a"}
RECORD = os.path.expanduser("~/.mc189-upd26-seq")


def run(cmd, **kw):
    print("$", " ".join(cmd) if isinstance(cmd, list) else cmd)
    return subprocess.run(cmd, check=True, **kw)


def sha(b):
    return hashlib.sha256(b).hexdigest()


def exe(name):
    return name + (".exe" if os.name == "nt" else "")


def signer():
    out = os.path.join(TARGET, "upd26")
    run(["cargo", TOOLCHAIN, "build", "--release", "-q", "--bin", "upd26-sign", "--target-dir", out], cwd=UPD)
    return os.path.join(out, "release", exe("upd26-sign"))


def pubkey_of_upd26():
    m = re.search(r'PUBKEY: &str = "([0-9a-f]{64})"', open(os.path.join(UPD, "src", "lib.rs"), encoding="utf-8").read())
    return m.group(1)


def current_seq():
    """Номер последнего выпуска: с хоста по ssh и из своей записи ~/.mc189-upd26-seq. Не прочитать хост — отказ."""
    r = subprocess.run(["ssh", HOST, "cat %s/manifest.json 2>/dev/null || echo NONE" % REMOTE], capture_output=True, text=True)
    if r.returncode != 0:
        sys.exit("не прочитать список на хосте по ssh (%s) — не публикую" % r.stderr.strip())
    out = r.stdout.strip()
    host = 0 if out == "NONE" else int(json.loads(out)["seq"])
    rec = int(open(RECORD).read().strip()) if os.path.isfile(RECORD) else 0
    if rec > host:
        print("внимание: на хосте выпуск %d, а по записи %d — беру больший" % (host, rec))
    return max(host, rec)


def loader_build(jar):
    with zipfile.ZipFile(jar) as z:
        try:
            return z.read("build26.txt").decode().strip()
        except KeyError:
            return ""


def main():
    a = sys.argv[1:]
    opt = lambda k: a[a.index(k) + 1] if k in a else None
    dry, app = opt("--dry"), opt("--app")
    if not dry:
        paths = ["port26/loader26", "port26/launcher26", "port26/upd26", "tools/publish_client26.py"]
        dirty = subprocess.run(["git", "status", "--porcelain", "--"] + paths, cwd=ROOT, capture_output=True, text=True).stdout.strip()
        if dirty:
            sys.exit("Есть незакоммиченные правки клиента — закоммить, потом публикуй:\n" + dirty)
        if os.environ.get("MC189_PUBLISH_BRANCH") != "1":
            subprocess.run(["git", "fetch", "-q", "origin", "main"], cwd=ROOT)
            if subprocess.run(["git", "merge-base", "--is-ancestor", "origin/main", "HEAD"], cwd=ROOT).returncode != 0:
                sys.exit("В этом коммите нет всего main с сервера git — выпуск стёр бы чужую работу у игроков.\n"
                         "Сначала: git merge origin/main, проверь и закоммить, потом публикуй.")
    key = opt("--key") or os.environ.get("MC189_SIGN_KEY", os.path.expanduser("~/.mc189-sign.key"))
    if not os.path.isfile(key):
        sys.exit("нет ключа подписи " + key)
    sign = signer()
    pub = subprocess.run([sign, "pub", key], capture_output=True, text=True, check=True).stdout.strip()
    if pub != pubkey_of_upd26() and not dry:
        sys.exit("ключ %s не тот, что вшит в лаунчеры (upd26 PUBKEY) — выпуск отвергли бы все, не публикую" % key)

    seq = int(opt("--seq")) if "--seq" in a else (1 if dry else current_seq() + 1)
    if "--no-build" not in a:
        if os.name != "nt":
            sys.exit("loader26/build.ps1 — только на Windows (или --no-build)")
        run(["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", "build.ps1"], cwd=LOADER)
    jar = os.path.join(LOADER, "dist", "loader26.jar")
    libdir = os.path.join(LOADER, "dist", "lib")
    stub = None
    if not app:
        env = dict(os.environ, CADANCE_BUILD=str(seq))
        out = os.path.join(TARGET, "launcher")
        run(["cargo", TOOLCHAIN, "build", "--release", "--locked", "-q", "--target-dir", out], cwd=LAUNCHER, env=env)
        app = os.path.join(out, "release", exe("Cadance26"))
        if os.name == "nt":
            env.update(CADANCE_APP=app, CADANCE26_LOADER=jar)
            sout = os.path.join(TARGET, "stub")
            run(["cargo", TOOLCHAIN, "build", "--release", "-q", "--target-dir", sout], cwd=os.path.join(LAUNCHER, "stub"), env=env)
            stub = os.path.join(sout, "release", "Cadance26.exe")
            os.makedirs(os.path.join(ROOT, "dist"), exist_ok=True)
            shutil.copy(stub, os.path.join(ROOT, "dist", "Cadance26.exe"))
    parts = {"loader26": jar, "app_win26": app}
    for n in sorted(os.listdir(libdir)):
        if n.endswith(".jar"):
            parts["lib/" + n] = os.path.join(libdir, n)
    out = dry or tempfile.mkdtemp(prefix="cadance26-upd-")
    os.makedirs(os.path.join(out, "files"), exist_ok=True)
    files = {}
    for name, path in parts.items():
        b = open(path, "rb").read()
        h = sha(b)
        open(os.path.join(out, "files", h), "wb").write(b)
        files[name] = {"sha256": h, "size": len(b)}
    build = loader_build(jar)
    man = {"v": 1, "seq": seq, "time": int(time.time()), "loader_build": build, "files": files, "app": {"build": seq}}
    if MIRRORS:
        man["mirrors"] = MIRRORS
    data = json.dumps(man, ensure_ascii=False, indent=1).encode("utf-8")
    open(os.path.join(out, "manifest.json"), "wb").write(data)
    sig = subprocess.run([sign, "sign", key, os.path.join(out, "manifest.json")], capture_output=True, text=True, check=True).stdout.strip()
    open(os.path.join(out, "manifest.sig"), "w").write(sig)
    open(os.path.join(out, "client_build26.txt"), "w").write(build)
    run([sign, "check", pub, out])
    print("выпуск %d: %s; загрузчик %s" % (seq, ", ".join("%s %d КБ" % (k, v["size"] // 1024) for k, v in files.items()), build or "?"))
    if dry:
        print("папка:", out)
        return

    # заливка: сначала файлы (по хэшу — неизменяемые), потом список с подписью (переименование); сайт первым —
    # его отказ останавливает выпуск целиком
    hashes = [os.path.join(out, "files", f["sha256"]) for f in files.values()]
    run(["ssh", WEB, "mkdir -p %s/upd26/files %s/dl" % (WEB_DIR, WEB_DIR)])
    run(["scp", "-q"] + hashes + ["%s:%s/upd26/files/" % (WEB, WEB_DIR)])
    run(["scp", "-q", os.path.join(out, "manifest.json"), "%s:%s/upd26/manifest.json.new" % (WEB, WEB_DIR)])
    run(["scp", "-q", os.path.join(out, "manifest.sig"), "%s:%s/upd26/manifest.sig.new" % (WEB, WEB_DIR)])
    if stub:
        run(["scp", "-q", stub, "%s:%s/dl/cadance26-exe.new" % (WEB, WEB_DIR)])
    sums = "".join("%s  files/%s\n" % (f["sha256"], f["sha256"]) for f in files.values())
    run(["ssh", WEB, "cd %s/upd26 && sha256sum -c --quiet - && chmod 644 files/* *.new && (chmod 644 ../dl/*.new 2>/dev/null; true)"
         " && for f in ../dl/cadance26-exe.new manifest.sig.new manifest.json.new; do [ -e \"$f\" ] || continue; mv \"$f\" \"${f%%.new}\" || exit 1; done" % WEB_DIR],
        input=sums.encode())
    run(["ssh", HOST, "mkdir -p %s/files" % REMOTE])
    run(["scp", "-q"] + hashes + ["%s:%s/files/" % (HOST, REMOTE)])
    run(["scp", "-q", os.path.join(out, "manifest.json"), "%s:%s/manifest.json.new" % (HOST, REMOTE)])
    run(["scp", "-q", os.path.join(out, "manifest.sig"), "%s:%s/manifest.sig.new" % (HOST, REMOTE)])
    remote = "cd %s && mv manifest.sig.new manifest.sig && mv manifest.json.new manifest.json && chmod -R a+rX ." % REMOTE
    for vol in VOLUMES26.values():
        remote += " && (d=/var/lib/pterodactyl/volumes/%s; [ -d $d ] && printf %%s '%s' > $d/client_build26.txt && chown --reference=$d/players $d/client_build26.txt || true)" % (vol, build)
    run(["ssh", HOST, remote])
    open(RECORD, "w").write(str(seq))
    shutil.rmtree(out, ignore_errors=True)
    for u in (WEB_URL, URL):
        try:
            req = urllib.request.Request(u + "manifest.json", headers={"User-Agent": "cadance-publish"})
            got = json.loads(urllib.request.urlopen(req, timeout=15).read())["seq"]
            print("%s: выпуск %s %s" % (u, got, "— готово" if got == seq else "— НЕ ТОТ (кэш?)"))
        except Exception as e:
            print("%s: НЕ ПРОВЕРИЛ: %s" % (u, e))


if __name__ == "__main__":
    main()
