"""
Каталог всех блоков, которые можно ставить на сервере MC189: ванильные 1.8.9 (id 0..197, имена как в //set)
и наши (loader/res/mc189_blocks.txt). Для сборщиков карт и схем.

  python tools/blocks_catalog.py                 — таблица в консоль
  python tools/blocks_catalog.py --md out.md     — то же в Markdown
  python tools/blocks_catalog.py --json out.json — для скриптов: [{id, name, ru, kind, light, state}]
  python tools/blocks_catalog.py --grep copper   — только совпадения по имени/описанию

state = id << 4 | meta (meta 0) — значение для .mcs. Kind подсказывает, что значит meta (см. server/src/blocks.rs).
"""
import json
import os
import re
import sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")


def vanilla():
    src = open(os.path.join(ROOT, "server/src/edit.rs"), encoding="utf-8").read()
    body = re.search(r"const VANILLA: \[&str; \d+\] = \[(.*?)\];", src, re.S).group(1)
    return re.findall(r'"([a-z0-9_]+)"', body)


def ours():
    out = []
    for line in open(os.path.join(ROOT, "loader/res/mc189_blocks.txt"), encoding="utf-8"):
        p = line.strip().split(";")
        if len(p) < 5 or not p[0].isdigit():
            continue
        out.append({"id": int(p[0]), "name": p[1], "ru": p[2], "light": int(p[3] or 0),
                    "kind": p[5] if len(p) > 5 and p[5] else "cube"})
    return out


def main():
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    args = sys.argv[1:]
    rows = [{"id": i, "name": n, "ru": "", "light": 0, "kind": "vanilla"} for i, n in enumerate(vanilla())]
    rows += ours()
    for r in rows:
        r["state"] = r["id"] << 4
    if "--grep" in args:
        q = args[args.index("--grep") + 1].lower()
        rows = [r for r in rows if q in r["name"] or q in r["ru"].lower()]
    if "--json" in args:
        json.dump(rows, open(args[args.index("--json") + 1], "w", encoding="utf-8"), ensure_ascii=False, indent=1)
        return
    if "--md" in args:
        with open(args[args.index("--md") + 1], "w", encoding="utf-8") as f:
            f.write("| id | имя (для //set) | описание | вид | свет |\n|---|---|---|---|---|\n")
            for r in rows:
                f.write(f"| {r['id']} | `{r['name']}` | {r['ru']} | {r['kind']} | {r['light'] or ''} |\n")
        return
    for r in rows:
        print(f"{r['id']:5}  {r['name']:42} {r['kind']:9} {r['light'] or '':3} {r['ru']}")
    print(f"всего: {len(rows)}", file=sys.stderr)


if __name__ == "__main__":
    main()
