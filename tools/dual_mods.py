#!/usr/bin/env python3
"""Ядро модов Fabric для режимов на 26.3 (docs/DUAL.md): список проектов Modrinth → dual/mods.json (файл, адрес, sha1, размер).
Лаунчеры берут список из загрузчика и сами качают моды с Modrinth в game-26.3/mods (раздаём не мы — лицензии модов).
    python tools/dual_mods.py          — обновить dual/mods.json до последних версий под 26.3 (с зависимостями)
Потом: проверка без игры (docs/DUAL.md «Проверки») и выпуск клиента.
"""
import json, os, sys, urllib.parse, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
GAME = "26.3"
# ядро Fabulously Optimized без украшений и без модов, ломающих общее окно (Ixeris, Controlify, Essential — см. docs/DUAL.md)
CORE = ["sodium", "sodium-extra", "reeses-sodium-options", "iris", "sodium-shadowy-path-blocks", "lambdynamiclights",
        "lithium", "ferrite-core", "immediatelyfast", "entityculling", "moreculling", "dynamic-fps", "better-block-entities",
        "modmenu"]
UA = {"User-Agent": "cadance-launcher (mc189 dual mods)"}


def get(u):
    return json.load(urllib.request.urlopen(urllib.request.Request(u, headers=UA), timeout=30))


def main():
    q = urllib.parse.quote
    out, seen, todo = [], set(), list(CORE)
    while todo:
        slug = todo.pop(0)
        if slug in seen:
            continue
        seen.add(slug)
        vs = get(f"https://api.modrinth.com/v2/project/{slug}/version?loaders={q(json.dumps(['fabric']))}&game_versions={q(json.dumps([GAME]))}")
        if not vs:
            sys.exit(f"{slug}: нет версии под {GAME}")
        v = ([x for x in vs if x["version_type"] == "release"] or vs)[0]
        f = ([x for x in v["files"] if x["primary"]] or v["files"])[0]
        p = get(f"https://api.modrinth.com/v2/project/{slug}")
        team = get(f"https://api.modrinth.com/v2/project/{slug}/members")
        authors = [m["user"]["username"] for m in team if m.get("accepted", True)]
        out.append({"id": slug, "name": p["title"], "version": v["version_number"], "file": f["filename"], "url": f["url"],
                    "sha1": f["hashes"]["sha1"], "size": f["size"], "license": p["license"]["id"], "authors": authors,
                    "page": f"https://modrinth.com/mod/{slug}"})
        print(f"{slug:24} {v['version_number']:28} {f['size'] // 1024} КБ")
        for d in v["dependencies"]:
            if d["dependency_type"] == "required" and d.get("project_id"):
                todo.append(get(f"https://api.modrinth.com/v2/project/{d['project_id']}")["slug"])
    # указание авторов: этот файл лаунчеры кладут игроку (game-26.3/МОДЫ-АВТОРЫ.txt); в игре — Mod Menu
    lines = ["Моды Fabric в режимах Honoka на 26.3. Скачиваются с Modrinth у авторов, мы их не изменяем.", ""]
    for m in out:
        lines.append(f"{m['name']} {m['version']} — авторы: {', '.join(m['authors'])}; лицензия: {m['license']}; {m['page']}")
    path = os.path.join(ROOT, "dual", "mods.json")
    json.dump({"game": GAME, "credits": "\n".join(lines) + "\n", "mods": out}, open(path, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    print(f"{len(out)} модов -> {path}")


if __name__ == "__main__":
    main()
