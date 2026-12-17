#!/usr/bin/env python3
"""Публикация обновления клиента на хост (docs/CLIENT-UPDATES.md): игроки получат его при следующем «Играть»,
не перекачивая лаунчер.

    python tools/publish_client.py                  — собрать загрузчик, подписать, залить на хост
    python tools/publish_client.py --cadance        — то же + новый Cadance (собрать с номером выпуска; ветка
                                                      pc/launcher-tauri): лаунчеры обновят сами себя, а по прямой
                                                      ссылке /cadance/Cadance.exe новым игрокам — он же
    python tools/publish_client.py --app <CadanceApp.exe>  — готовый CadanceApp (проверки)
    python tools/publish_client.py --dry <папка>    — только собрать папку обновления (проверка на своём HTTP)
    python tools/publish_client.py --no-build …     — не пересобирать загрузчик (взять launcher/assets/mc189-loader.jar)
    --seq N                                         — номер выпуска вручную (проверки с --dry)

Ключ подписи: ~/.mc189-sign.key (или MC189_SIGN_KEY). Подписывает tools/cadance-sign (cargo build -p cadance-sign).
Публикуется закоммиченное: незакоммиченные правки загрузчика/лаунчера — отказ (как tools/deploy.sh).
Куда: сайт honoka-web:public_html/upd → https://mc-ru.org/upd/ (manifest.json, manifest.sig, files/<sha256>; docs/WEB-HOST.md) и прежний
адрес honoka-ru:/opt/cadance/upd → https://node.hoka.ink:8444/cadance/upd/ — пока им пользуются старые лаунчеры.
Серверам SAO/космоса пишется client_build.txt — номер выпуска загрузчика: игрокам со старым клиентом сервер скажет
«перезапусти лаунчер».
"""
import hashlib
import json
import os
import platform
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.request
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
HOST = "honoka-ru"
REMOTE = "/opt/cadance/upd"
URL = "https://node.hoka.ink:8444/cadance/upd/"
WEB = "honoka-web"
WEB_DIR = "public_html"
WEB_URL = "https://mc-ru.org/upd/"
# запасные зеркала: попадают в подписанный список, лаунчер берёт их после сайта. «{}» — место имени файла (папок нет, как в
# выпусках GitHub: https://github.com/<кто>/<что>/releases/latest/download/{})
MIRRORS = []
# серверы, которым сообщаем номер выпуска (tools/deploy-remote.sh: uuid томов Pterodactyl)
VOLUMES = {"sao": "173411ac-e251-448b-903e-8b4b843a9b98", "space": "f1d52094-1b8b-4da0-8d1d-121ee3572eac", "cham": "a078c817-62e2-4618-af8a-126fcdfc812a"}


def run(cmd, **kw):
    print("$", " ".join(cmd) if isinstance(cmd, list) else cmd)
    return subprocess.run(cmd, check=True, **kw)


def sha(b):
    return hashlib.sha256(b).hexdigest()


def signer():
    exe = os.path.join(ROOT, "target", "release", "cadance-sign" + (".exe" if os.name == "nt" else ""))
    if not os.path.isfile(exe):
        run(["cargo", "build", "--release", "-q", "-p", "cadance-sign"], cwd=ROOT)
    return exe


RECORD = os.path.expanduser("~/.mc189-upd-seq")


def current_seq():
    """Номер последнего выпуска: с хоста по ssh (не через открытую ссылку) и из своей записи ~/.mc189-upd-seq.
    Не прочитать хост — отказ: начать заново с 1 значило бы выпуск, который все лаунчеры отвергнут."""
    r = subprocess.run(["ssh", HOST, "cat %s/manifest.json 2>/dev/null || echo NONE" % REMOTE], capture_output=True, text=True)
    if r.returncode != 0:
        sys.exit("не прочитать список на хосте по ssh (%s) — не публикую" % r.stderr.strip())
    out = r.stdout.strip()
    host = 0 if out == "NONE" else int(json.loads(out)["seq"])
    rec = int(open(RECORD).read().strip()) if os.path.isfile(RECORD) else 0
    if rec > host:
        print("внимание: на хосте выпуск %d, а по записи %d — беру больший" % (host, rec))
    return max(host, rec)


def build_loader():
    if os.name == "nt":
        run(["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", "build-loader.ps1"], cwd=ROOT)
    else:
        run(["bash", "build-loader.sh"], cwd=ROOT)


def loader_build(jar):
    with zipfile.ZipFile(jar) as z:
        try:
            return z.read("mc189_build.txt").decode().strip()
        except KeyError:
            return ""


def main():
    a = sys.argv[1:]
    dry = a[a.index("--dry") + 1] if "--dry" in a else None
    app = a[a.index("--app") + 1] if "--app" in a else None
    if not dry:
        paths = ["loader", "launcher", "launcher-jar", "build-launcher-jar.ps1", "build-launcher-jar.sh", "build-loader.ps1", "build-loader.sh"] + (["launcher-tauri", "Cargo.toml", "Cargo.lock"] if "--cadance" in a or app else [])
        dirty = subprocess.run(["git", "status", "--porcelain", "--"] + paths, cwd=ROOT, capture_output=True, text=True).stdout.strip()
        if dirty:
            sys.exit("Есть незакоммиченные правки клиента — закоммить, потом публикуй:\n" + dirty)
        # как у tools/deploy.sh: выпуск без чужой работы из main стёр бы её у игроков (15 дек: выпуск из ветки без
        # студии Dot чуть не случился). Осознанно из старой ветки — MC189_PUBLISH_BRANCH=1, только по просьбе юзера.
        if os.environ.get("MC189_PUBLISH_BRANCH") != "1":
            subprocess.run(["git", "fetch", "-q", "origin", "main"], cwd=ROOT)
            if subprocess.run(["git", "merge-base", "--is-ancestor", "origin/main", "HEAD"], cwd=ROOT).returncode != 0:
                sys.exit("В этом коммите нет всего main с сервера git — выпуск стёр бы чужую работу у игроков.\n"
                         "Сначала: git pull origin main (или git merge origin/main), проверь и закоммить, потом публикуй.")
    if "--no-build" not in a:
        build_loader()
    key = os.environ.get("MC189_SIGN_KEY", os.path.expanduser("~/.mc189-sign.key"))
    if not os.path.isfile(key):
        sys.exit("нет ключа подписи " + key + " (скопировать с ПК или с honoka-ru:/root/keys/mc189-sign.key)")

    seq = int(a[a.index("--seq") + 1]) if "--seq" in a else (1 if dry else current_seq() + 1)
    stub = None
    if "--cadance" in a:
        br = subprocess.run(["git", "rev-parse", "--abbrev-ref", "HEAD"], cwd=ROOT, capture_output=True, text=True).stdout.strip()
        if not os.path.isdir(os.path.join(ROOT, "launcher-tauri", "stub")) or br != "pc/launcher-tauri":
            sys.exit("--cadance — из ветки pc/launcher-tauri (сейчас %s): git checkout pc/launcher-tauri && git merge main" % br)
        env = dict(os.environ, CADANCE_BUILD=str(seq))
        run(["cargo", "build", "--release", "-q", "-p", "cadance-launcher"], cwd=ROOT, env=env)
        env["CARGO_TARGET_DIR"] = os.path.join(ROOT, "target", "stub2")
        run(["cargo", "build", "--release", "-q", "-p", "cadance-stub"], cwd=ROOT, env=env)
        app = os.path.join(ROOT, "target", "release", "CadanceApp.exe")
        stub = os.path.join(ROOT, "target", "stub2", "release", "Cadance.exe")
        os.makedirs(os.path.join(ROOT, "dist"), exist_ok=True)
        shutil.copy(stub, os.path.join(ROOT, "dist", "Cadance.exe"))
    # jar-лаунчер (Mac и все): собрать с номером выпуска — он сам скачает себя новым (launcher-jar SelfUpdate)
    env = dict(os.environ, MC189_LAUNCHER_SEQ=str(seq))
    if os.name == "nt":
        run(["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", "build-launcher-jar.ps1"], cwd=ROOT, env=env)
    else:
        run(["bash", "build-launcher-jar.sh"], cwd=ROOT, env=env)
    jar = os.path.join(ROOT, "launcher", "assets", "mc189-loader.jar")
    parts = {
        "launcher_jar": os.path.join(ROOT, "dist", "MC189-Launcher.jar"),
        "loader": jar,
        "retexture": os.path.join(ROOT, "launcher", "assets", "retexture.txt"),
        "modern_sounds": os.path.join(ROOT, "launcher", "assets", "modern_sounds.txt"),
    }
    if app:
        parts["app_win"] = app
    out = dry or tempfile.mkdtemp(prefix="cadance-upd-")
    os.makedirs(os.path.join(out, "files"), exist_ok=True)
    files = {}
    for name, path in parts.items():
        b = open(path, "rb").read()
        h = sha(b)
        open(os.path.join(out, "files", h), "wb").write(b)
        files[name] = {"sha256": h, "size": len(b)}
    build = loader_build(jar)
    man = {"v": 1, "seq": seq, "time": int(time.time()), "loader_build": build, "files": files}
    if MIRRORS:
        man["mirrors"] = MIRRORS
    if app:
        man["app"] = {"build": seq}
    data = json.dumps(man, ensure_ascii=False, indent=1).encode("utf-8")
    open(os.path.join(out, "manifest.json"), "wb").write(data)
    sig = subprocess.run([signer(), "sign", key, os.path.join(out, "manifest.json")], capture_output=True, text=True, check=True).stdout.strip()
    open(os.path.join(out, "manifest.sig"), "w").write(sig)
    print("выпуск %d: %s; загрузчик %s" % (seq, ", ".join("%s %d КБ" % (k, v["size"] // 1024) for k, v in files.items()), build or "?"))
    if dry:
        print("папка:", out)
        return

    # заливка: сначала файлы (по хэшу — неизменяемые), потом список с подписью (переименование)
    run(["ssh", HOST, "mkdir -p %s/files" % REMOTE])
    run(["scp", "-q"] + [os.path.join(out, "files", f["sha256"]) for f in files.values()] + ["%s:%s/files/" % (HOST, REMOTE)])
    run(["scp", "-q", os.path.join(out, "manifest.json"), "%s:%s/manifest.json.new" % (HOST, REMOTE)])
    run(["scp", "-q", os.path.join(out, "manifest.sig"), "%s:%s/manifest.sig.new" % (HOST, REMOTE)])
    remote = "cd %s && mv manifest.sig.new manifest.sig && mv manifest.json.new manifest.json && chmod -R a+rX ." % REMOTE
    # на сайт — то же: файлы, потом список (до прежнего адреса: отказ сайта остановит выпуск целиком)
    run(["ssh", WEB, "mkdir -p %s/upd/files %s/dl" % (WEB_DIR, WEB_DIR)])
    run(["scp", "-q"] + [os.path.join(out, "files", f["sha256"]) for f in files.values()] + ["%s:%s/upd/files/" % (WEB, WEB_DIR)])
    run(["scp", "-q", os.path.join(out, "manifest.json"), "%s:%s/upd/manifest.json.new" % (WEB, WEB_DIR)])
    run(["scp", "-q", os.path.join(out, "manifest.sig"), "%s:%s/upd/manifest.sig.new" % (WEB, WEB_DIR)])
    if stub:
        run(["scp", "-q", stub, "%s:%s/dl/cadance-exe.new" % (WEB, WEB_DIR)])
    sums = "".join("%s  files/%s\n" % (f["sha256"], f["sha256"]) for f in files.values())
    run(["ssh", WEB, "cd %s/upd && sha256sum -c --quiet - && cp files/%s ../dl/cadance-jar.new && chmod 644 files/* *.new ../dl/*.new"
         " && for f in ../dl/*.new manifest.sig.new manifest.json.new; do mv \"$f\" \"${f%%.new}\" || exit 1; done" % (WEB_DIR, files["launcher_jar"]["sha256"])],
        input=sums.encode())
    # номер выпуска загрузчика — серверам (предупреждение «обнови клиент»)
    for vol in VOLUMES.values():
        remote += " && (d=/var/lib/pterodactyl/volumes/%s; [ -d $d ] && printf %%s '%s' > $d/client_build.txt && chown pterodactyl:pterodactyl $d/client_build.txt || true)" % (vol, build)
    run(["ssh", HOST, remote])
    open(RECORD, "w").write(str(seq))
    if stub:  # прямая ссылка для новых игроков — тот же выпуск
        run(["scp", "-q", stub, "%s:/opt/cadance/dist/launcher/Cadance.exe.new" % HOST])
        run(["ssh", HOST, "cd /opt/cadance/dist/launcher && chmod 644 Cadance.exe.new && mv Cadance.exe.new Cadance.exe"])
    run(["ssh", HOST, "install -m 644 %s/files/%s /opt/cadance/dist/launcher/Cadance.jar" % (REMOTE, files["launcher_jar"]["sha256"])])
    shutil.rmtree(out, ignore_errors=True)
    # проверка: что отдаёт хост
    for u in (WEB_URL, URL):
        try:
            req = urllib.request.Request(u + "manifest.json", headers={"User-Agent": "cadance-publish"})
            got = json.loads(urllib.request.urlopen(req, timeout=15).read())["seq"]
            print("%s: выпуск %s %s" % (u, got, "— готово" if got == seq else "— НЕ ТОТ (кэш?)"))
        except Exception as e:
            print("%s: НЕ ПРОВЕРИЛ: %s" % (u, e))


if __name__ == "__main__":
    main()
