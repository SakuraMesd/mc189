#!/usr/bin/env python3
"""Сборка модов для режимов на 26.3 из готовой папки-сборки (zip папки игры, например «Fabulously Optimized»): моды и
настройки (docs/DUAL.md «Моды Fabric»).

    python tools/dual_pack.py <сборка.zip>            — лёгкий состав (LIGHT), ради FPS
    python tools/dual_pack.py <сборка.zip> --full     — вся сборка, кроме SKIP_MODS

Что делает:
- dual/mods.json — моды ровно тех версий, что в сборке. Найденные на Modrinth (по sha1) лаунчер качает с Modrinth; прочие —
  с нашего хоста (files/mods/<имя>), их файлы кладутся в dual/extra/ (не в git: чужие jar) — залить: --upload.
  Там же список авторов и лицензий (лаунчер кладёт игроку МОДЫ-АВТОРЫ.txt).
- dual/config.zip — config/** и options.txt сборки (без кэшей и отпечатков железа); лаунчер раскладывает их в
  game-26.3 один раз на каждую новую сборку, свои ключи (язык, OpenGL, приветствия) оставляет нашими.
Личное из сборки (скриншоты, серверы, журналы, аккаунты Essential, миры) не берётся.
"""
import hashlib, io, json, os, shutil, subprocess, sys, urllib.parse, urllib.request, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
UA = {"User-Agent": "cadance-launcher (mc189 dual mods)", "Content-Type": "application/json"}
HOST_URL = "https://node.hoka.ink:8444/cadance/upd/files/mods/"
HOST_DIR = "/opt/cadance/upd/files/mods/"
# не ставим: ломают общее окно или вредят в нём (docs/DUAL.md «Скорость в игре»)
SKIP_MODS = {
    "ixeris": "забирает у нас главный поток: 26.3 зависает при входе",
    "crash_assistant": "вторая Java на 512 МБ и окно «игра упала» при обычном выходе из 1.8.9",
}
# лёгкий состав (docs/DUAL.md «Лёгкая сборка»): что поднимает FPS, свои моды второго разработчика и то, чем пользуется игрок
LIGHT = {
    "sodium", "lithium", "entityculling", "moreculling", "immediatelyfast", "ferritecore", "modernfix", "betterblockentities",
    "fabric-api", "cloth-config", "yet_another_config_lib_v3", "fabric-language-kotlin", "forgeconfigapiport",  # библиотеки (More Culling, Zoomify, RRLS — две последние нигде не указаны в зависимостях)
    "sodium-extra",  # выключенные небо и звёзды — его настройка
    "rrls",  # без экрана перезагрузки: вход в режим быстрее
    "iris", "lambdynlights", "zoomify", "modmenu",
    "oculusvisuals", "auraf3",
}
# настройки поверх сборки: меньше работы на кадр; ресурспаков сборки у нас нет, Continuity убрана
LIGHT_OPTIONS = {"renderDistance": "6", "simulationDistance": "6", "entityDistanceScaling": "0.5", "resourcePacks": '["vanilla"]'}
SKIP_CONFIG = (".puzzle_cache/", "sodium-fingerprint.json", "crash_assistant/")


def api(path, body=None):
    req = urllib.request.Request("https://api.modrinth.com/v2/" + path, data=None if body is None else json.dumps(body).encode(), headers=UA)
    return json.load(urllib.request.urlopen(req, timeout=60))


def main():
    a = sys.argv[1:]
    if not a:
        sys.exit(__doc__)
    full = "--full" in a
    z = zipfile.ZipFile(a[0])
    names = [i.filename for i in z.infolist()]
    top = next(n.split("/")[0] for n in names if "/mods/" in n)
    jars = {}
    for n in names:
        p = n.split("/")
        if len(p) == 3 and p[0] == top and p[1] == "mods" and p[2].endswith(".jar"):
            b = z.read(n)
            mid = json.loads(zipfile.ZipFile(io.BytesIO(b)).read("fabric.mod.json"), strict=False).get("id", "")
            if mid in SKIP_MODS:
                print(f"НЕ БЕРУ {p[2]}: {SKIP_MODS[mid]}")
                continue
            if not full and mid not in LIGHT:
                print(f"лёгкая: без {p[2]}")
                continue
            jars[p[2]] = b
    sha = {f: hashlib.sha1(b).hexdigest() for f, b in jars.items()}
    found = api("version_files", {"hashes": list(sha.values()), "algorithm": "sha1"})
    pids = sorted({v["project_id"] for v in found.values()})
    projs = {p["id"]: p for p in api("projects?ids=" + urllib.parse.quote(json.dumps(pids)))}
    teams = {}
    for p in projs.values():
        teams[p["id"]] = [m["user"]["username"] for m in api(f"project/{p['id']}/members") if m.get("accepted", True)]
    extra = os.path.join(ROOT, "dual", "extra")
    shutil.rmtree(extra, ignore_errors=True)
    os.makedirs(extra)
    mods, lines = [], ["Моды Fabric в режимах Honoka на 26.3 (сборка на основе Fabulously Optimized).", ""]
    for f in sorted(jars, key=str.lower):
        h, b = sha[f], jars[f]
        v = found.get(h)
        if v:
            p = projs[v["project_id"]]
            fi = next(x for x in v["files"] if x["hashes"]["sha1"] == h)
            m = {"id": p["slug"], "name": p["title"], "version": v["version_number"], "file": f, "url": fi["url"], "sha1": h,
                 "size": len(b), "license": p["license"]["id"], "authors": teams[p["id"]], "page": f"https://modrinth.com/mod/{p['slug']}"}
        else:
            fm = json.loads(zipfile.ZipFile(io.BytesIO(b)).read("fabric.mod.json"))
            authors = [x if isinstance(x, str) else x.get("name", "") for x in fm.get("authors", [])]
            m = {"id": fm.get("id", f), "name": fm.get("name", f), "version": fm.get("version", ""), "file": f, "url": HOST_URL + urllib.parse.quote(f),
                 "sha1": h, "size": len(b), "license": fm.get("license") or "не указана", "authors": authors,
                 "page": (fm.get("contact") or {}).get("homepage") or (fm.get("contact") or {}).get("sources") or "", "host": True}
            open(os.path.join(extra, f), "wb").write(b)
        mods.append(m)
        src = "Modrinth" if not m.get("host") else "наш хост"
        lines.append(f"{m['name']} {m['version']} — авторы: {', '.join(m['authors']) or 'не указаны'}; лицензия: {m['license']}; {m['page']} ({src})")
        print(f"{'MR ' if not m.get('host') else 'ХОСТ'} {f:58} {m['license']}")
    json.dump({"game": "26.3", "credits": "\n".join(lines) + "\n", "mods": mods}, open(os.path.join(ROOT, "dual", "mods.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)

    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as c:
        for n in names:
            rel = n[len(top) + 1:]
            if n.endswith("/") or not (rel.startswith("config/") or rel == "options.txt"):
                continue
            if any(s in rel for s in SKIP_CONFIG) or "/." in rel or rel.endswith(".DS_Store"):
                continue
            b = z.read(n)
            if rel == "options.txt" and not full:
                ls = [l for l in b.decode("utf-8").splitlines() if l.split(":")[0] not in LIGHT_OPTIONS]
                b = "\n".join(ls + [f"{k}:{v}" for k, v in LIGHT_OPTIONS.items()] + [""]).encode()
            if rel == "config/dynamic_fps.json":
                # вне фокуса 30, курсор над окном 60 кадров: в общем окне фокус мод узнаёт не всегда — выключен
                d = json.loads(b)
                d["enabled"] = False
                b = json.dumps(d).encode()
            c.writestr(zipfile.ZipInfo(rel), b, zipfile.ZIP_DEFLATED) # без дат: одинаковый состав — одинаковый архив
    open(os.path.join(ROOT, "dual", "config.zip"), "wb").write(out.getvalue())
    print(f"{len(mods)} модов ({sum(1 for m in mods if m.get('host'))} с нашего хоста), настройки {len(out.getvalue()) // 1024} КБ")

    if "--upload" in a:
        files = [os.path.join(extra, f) for f in os.listdir(extra)]
        if files:
            subprocess.run(["ssh", "honoka-ru", f"mkdir -p {HOST_DIR}"], check=True)
            subprocess.run(["scp", "-q"] + files + [f"honoka-ru:{HOST_DIR}"], check=True)
            subprocess.run(["ssh", "honoka-ru", f"chmod -R a+rX {HOST_DIR}"], check=True)
            print("залито на хост:", ", ".join(os.listdir(extra)))


if __name__ == "__main__":
    main()
