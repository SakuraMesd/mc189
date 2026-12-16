#!/usr/bin/env python3
"""Моды Fabric режима на 26.3 с панели — игрокам (docs/MODS26.md). Служба mc189-mods26 на RU.

Следит за папкой client-mods сервера (её видно в «Файлах» панели). Сменилась — проверяет моды, пишет рядом _СТАТУС.txt и публикует
список, который клиент спрашивает в лобби и при входе в режим. Мод есть на Modrinth — адрес оттуда (раздаём не мы), нет — с нашего хоста.

    mods26_sync.py <папка client-mods> <список для клиента> <папка файлов> <адрес этой папки> [--once]
"""
import hashlib
import io
import json
import os
import re
import sys
import time
import urllib.request
import zipfile

GAME = "26.3"
BUILTIN = {"minecraft": GAME, "fabricloader": "0.20.1", "java": "25", "fabric-loader": "0.20.1", "mixinextras": "0.5.5"}
# наш мод (приезжает с клиентом) без этого не работает
NEED = {"fabric-api": "без него 26.3 в нашем клиенте не запустится"}
STATUS = "_СТАТУС.txt"
MAX = 200 << 20
UA = {"User-Agent": "cadance-launcher (mc189 mods26)", "Content-Type": "application/json"}


# ---------- версии, как их понимает Fabric ----------

def ver(s):
    """«1.2.3-beta.1+build» → ([1, 2, 3], ['beta', '1']); None — не такая версия."""
    m = re.fullmatch(r"v?(\d+(?:\.\d+)*)(?:-([0-9A-Za-z.-]+))?(?:\+.*)?", s.strip())
    return ([int(x) for x in m[1].split(".")], m[2].split(".") if m[2] else []) if m else None


def cmp(a, b):
    for i in range(max(len(a[0]), len(b[0]))):
        x, y = (v[0][i] if i < len(v[0]) else 0 for v in (a, b))
        if x != y:
            return -1 if x < y else 1
    if bool(a[1]) != bool(b[1]):
        return -1 if a[1] else 1
    for x, y in zip(a[1], b[1]):
        if x != y:
            if x.isdigit() and y.isdigit():
                return -1 if int(x) < int(y) else 1
            return -1 if x.isdigit() or (not y.isdigit() and x < y) else 1
    return (len(a[1]) > len(b[1])) - (len(a[1]) < len(b[1]))


def one(have, rule):
    if rule in ("", "*"):
        return True
    m = re.fullmatch(r"(>=|<=|>|<|=|~|\^)?\s*(.+)", rule)
    op, want = m[1] or "=", m[2]
    x = re.fullmatch(r"(\d+(?:\.\d+)*)\.[xX*]", want)
    if x:  # 1.2.x
        p, h = [int(i) for i in x[1].split(".")], ver(have)
        return h is None or h[0][:len(p)] == p
    h, w = ver(have), ver(want.rstrip("-") if want.endswith("-") else want)
    if h is None or w is None:  # не наше дело: такие сравнивает сам Fabric
        return op != "=" or have == want or h is None
    if want.endswith("-"):
        w = (w[0], ["0"])  # «1.2-» — включая пробные
    c = cmp(h, w)
    if op == "~":
        return c >= 0 and h[0][:2] == (w[0] + [0])[:2]
    if op == "^":
        return c >= 0 and h[0][0] == w[0][0]
    return {">=": c >= 0, "<=": c <= 0, ">": c > 0, "<": c < 0, "=": c == 0}[op]


def fits(have, rule):
    """rule — строка (условия через пробел — все сразу) или список (хватит любого)."""
    rules = rule if isinstance(rule, list) else [rule]
    return any(all(one(have, p) for p in re.sub(r"(>=|<=|>|<|=|~|\^)\s+", r"\1", str(r)).split()) for r in rules) if rules else True


# ---------- моды ----------

class Bad(Exception):
    pass


def meta(b, name):
    """fabric.mod.json мода и всех вложенных: [(id, версия, provides, depends, breaks)], первый — сам мод."""
    try:
        z = zipfile.ZipFile(io.BytesIO(b))
        names = set(z.namelist())
    except zipfile.BadZipFile:
        raise Bad("файл повреждён или ещё не докачался")
    if "fabric.mod.json" not in names:
        if "plugin.yml" in names or "paper-plugin.yml" in names:
            raise Bad("это плагин сервера, а не мод: его место — папка plugins")
        if "META-INF/neoforge.mods.toml" in names or "META-INF/mods.toml" in names:
            raise Bad("это мод Forge/NeoForge, нужен для Fabric")
        raise Bad("это не мод Fabric (внутри нет fabric.mod.json)")
    try:
        j = json.loads(z.read("fabric.mod.json").decode("utf-8-sig"), strict=False)
        j = j[0] if isinstance(j, list) else j
        me = (j["id"], str(j.get("version", "0")), list(j.get("provides", [])), dict(j.get("depends", {})), dict(j.get("breaks", {})))
    except Exception as e:
        raise Bad(f"fabric.mod.json не читается: {e}")
    out = [me]
    if j.get("environment") == "server":
        raise Bad("мод только для сервера, игроку он не нужен")
    for q in j.get("jars", []):
        if q.get("file") in names:
            try:
                out += meta(z.read(q["file"]), name)
            except Bad:
                pass  # вложенная библиотека без описания — не мод
    return out


def check(files):
    """{имя: байты} → (годные имена, строки проблем {имя: почему}, заметки). Негодный мод не ставится, остальные — ставятся."""
    bad, notes, mods = {}, [], {}
    for n, b in files.items():
        try:
            if not name_ok(n):
                raise Bad("имя файла не подходит: без / \\ : * ? \" < > | и не длиннее 120 знаков")
            mods[n] = meta(b, n)
        except Bad as e:
            bad[n] = str(e)
    # одна и та же вещь дважды (положили новую версию, старую не убрали) — берём новее
    byid = {}
    for n, m in sorted(mods.items()):
        i = m[0][0]
        if i == "honoka_dual":
            bad[n] = "это часть клиента, она приезжает с обновлением Cadance"
        elif i in byid:
            o = byid[i]
            a, c = ver(mods[o][0][1]), ver(m[0][1])
            old, new = (o, n) if a is None or c is None or cmp(c, a) >= 0 else (n, o)
            byid[i] = new
            bad[old] = f"есть версия новее: {new}. Этот файл можно удалить"
        else:
            byid[i] = n
    while True:
        good = {n: m for n, m in mods.items() if n not in bad}
        have = dict(BUILTIN)
        for m in good.values():
            for i, v, prov, _, _ in m:
                if i not in have or (ver(v) and ver(have[i]) and cmp(ver(v), ver(have[i])) > 0):
                    have[i] = v
                for p in prov:
                    have.setdefault(p, v)
        fresh = {}
        for n, m in good.items():
            i, v, _, dep, brk = m[0]
            why = [f"нужен {d} {say(r)}" if d not in have else f"нужен {d} {say(r)}, а стоит {have[d]}" for d, r in dep.items() if d not in have or not fits(have[d], r)]
            why += [f"не уживается с {d} {have[d]}" for d, r in brk.items() if d in have and d != i and fits(have[d], r)]
            if why:
                fresh[n] = "; ".join(why)
        if not fresh:
            break
        bad.update(fresh)  # без него могли остаться без опоры другие — проверить ещё раз
    return sorted(good, key=str.lower), bad, notes


def say(r):
    r = r if isinstance(r, list) else [r]
    return "" if r in (["*"], []) else "(" + " или ".join(str(x) for x in r) + ")"


def name_ok(n):
    # как в клиенте (dual/lw3 Mods.name)
    return n.endswith(".jar") and len(n) <= 120 and not n.startswith(".") and not re.search(r'[\\/:*?"<>|\x00-\x1f]', n) and n.lower() != "honoka-dual.jar"


# ---------- публикация ----------

def modrinth(sums):
    """sha1 → адрес файла на Modrinth. Не ответил — None: попробуем позже, а пока раздадим сами."""
    if not sums:
        return {}
    try:
        req = urllib.request.Request("https://api.modrinth.com/v2/version_files", json.dumps({"hashes": sums, "algorithm": "sha1"}).encode(), UA)
        found = json.load(urllib.request.urlopen(req, timeout=15))
        out = {s: "" for s in sums}
        for s, v in found.items():
            out[s] = next((f["url"] for f in v["files"] if f["hashes"]["sha1"] == s and f["url"].startswith("https://cdn.modrinth.com/") and " " not in f["url"]), "")
        return out
    except Exception as e:
        log(f"Modrinth не ответил: {e}")
        return None


def log(s):
    print(s, flush=True)


def put(path, data, like=None):
    """Записать целиком: клиент и панель не увидят половину файла."""
    tmp = path + ".tmp"
    with open(tmp, "wb") as f:
        f.write(data)
    os.chmod(tmp, 0o644)
    if like and hasattr(os, "chown"):
        st = os.stat(like)
        os.chown(tmp, st.st_uid, st.st_gid)
    os.replace(tmp, path)


def scan(d):
    """Снимок папки: имя → (размер, время). Отключённые (.disabled), временные и подпапки не в счёт."""
    out = {}
    with os.scandir(d) as it:
        for e in it:
            if e.name.lower().endswith(".jar") and not e.name.startswith("_") and e.is_file(follow_symlinks=False):
                st = e.stat(follow_symlinks=False)
                out[e.name] = (st.st_size, st.st_mtime_ns)
    return out


class Sync:
    def __init__(self, src, out, files, url):
        self.src, self.out, self.files, self.url = src, out, files, url.rstrip("/") + "/"
        self.seen = self.done = None
        self.links = {}  # sha1 → адрес на Modrinth ("" — там нет)
        self.retry = 0

    def tick(self):
        if not os.path.isdir(self.src):
            return False
        now = scan(self.src)
        if now != self.seen:
            self.seen = now  # ещё загружается — подождать, пока размер перестанет меняться
            return False
        if now == self.done and not (self.retry and time.time() > self.retry):
            return False
        self.publish(now)
        self.done = now
        return True

    def publish(self, now):
        data, big = {}, {}
        for n, (size, _) in now.items():
            if size > MAX:
                big[n] = "больше 200 МБ"
            else:
                with open(os.path.join(self.src, n), "rb") as f:
                    data[n] = f.read()
        good, bad, notes = check(data)
        bad.update(big)
        stop = None
        ids = {m[0] for n in good for m in meta(data[n], n)}
        for i, why in NEED.items():
            if i not in ids:
                stop = f"нет мода {i} — {why}"
        if not good:
            stop = "в папке нет ни одного годного мода"
        if not stop:
            sha1 = {n: hashlib.sha1(data[n]).hexdigest() for n in good}
            ask = [s for s in sha1.values() if s not in self.links]
            got = modrinth(ask)
            self.retry = time.time() + 600 if got is None else 0
            self.links.update(got or {})
            lines = ["honoka-mods 1"]
            own = set()
            for n in good:
                h = hashlib.sha256(data[n]).hexdigest()
                u = self.links.get(sha1[n]) or ""
                if not u:
                    u = self.url + h
                    own.add(h)
                    p = os.path.join(self.files, h)
                    if not os.path.isfile(p) or os.path.getsize(p) != len(data[n]):
                        os.makedirs(self.files, exist_ok=True)
                        put(p, data[n])
                lines.append(f"{h} {len(data[n])} {u} {n}")
            text = "\n".join(lines) + "\n"
            os.makedirs(os.path.dirname(self.out), exist_ok=True)
            old = open(self.out, encoding="utf-8").read() if os.path.isfile(self.out) else ""
            if old != text:
                put(self.out, text.encode())
            # старое с нашего хоста — через сутки: кто-то мог получить прежний список и ещё качать
            for f in os.listdir(self.files) if os.path.isdir(self.files) else []:
                p = os.path.join(self.files, f)
                if re.fullmatch(r"[0-9a-f]{64}", f) and f not in own and time.time() - os.path.getmtime(p) > 86400:
                    os.remove(p)
            log(f"опубликовано модов {len(good)}, с нашего хоста {len(own)}, отклонено {len(bad)}")
        else:
            log(f"не опубликовано: {stop}")
        self.status(good, bad, stop, data)

    def status(self, good, bad, stop, data):
        t = time.strftime("%d.%m.%Y %H:%M:%S", time.gmtime(time.time() + 3 * 3600)) + " МСК"
        l = [f"Моды игрокам режима — {t}", ""]
        if stop:
            l += ["!!! НЕ РАЗДАЁТСЯ: " + stop + ".", "    У игроков остаётся прежний набор.", ""]
        else:
            l += [f"Раздаётся: {len(good)}. Игрок получит их, когда в следующий раз зайдёт в режим из лобби.", ""]
        if bad:
            l += [f"НЕ СТАВЯТСЯ ({len(bad)}):"] + [f"  - {n}: {w}" for n, w in sorted(bad.items())] + [""]
        l += ["Ставятся:"] + [f"  + {n}  ({meta(data[n], n)[0][0]} {meta(data[n], n)[0][1]})" for n in good] + [""]
        l += ["Как пользоваться: клади сюда моды Fabric для " + GAME + " (.jar), лишние удаляй или переименуй в .jar.disabled.",
              "Этот файл обновляется сам через несколько секунд после каждой правки.",
              "Мод выполняется на компьютере каждого игрока — клади только то, чему доверяешь."]
        put(os.path.join(self.src, STATUS), ("\n".join(l) + "\n").encode(), self.src)


def main():
    a = [x for x in sys.argv[1:] if x != "--once"]
    if len(a) != 4:
        sys.exit(__doc__)
    s = Sync(*a)
    if "--once" in sys.argv:
        s.tick()
        s.tick()
        return
    log(f"слежу за {a[0]}")
    while True:
        try:
            s.tick()
        except Exception as e:  # файл удалили во время чтения и подобное — следующий круг разберётся
            log(f"ошибка: {type(e).__name__}: {e}")
            s.seen = None
            time.sleep(5)
        time.sleep(2)


if __name__ == "__main__":
    main()
