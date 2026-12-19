#!/usr/bin/env python3
"""Плагин (MCP-сервер) для Codex: GPT рисует меню прямо в открытой игре Honoka. docs/GPT-MENU.md.

Codex запускает этот файл сам и говорит с ним по stdin/stdout (JSON-RPC, строка — сообщение). Плагин говорит с игрой на
этом же компьютере: 127.0.0.1, порт и одноразовый ключ — в <игра>/mc189/studio.json (файл есть, только пока игра открыта
и в ней включено /ui studio on). Только стандартная библиотека Python 3.9+.
"""
import base64
import copy
import json
import os
import socket
import sys
import traceback

VERSION = "0.1.0"
HOME = os.path.join(os.path.expanduser("~"), ".honoka-menu")
DRAFT = os.path.join(HOME, "draft.json")
TYPES = ["rect", "text", "image", "icon", "pixels", "line", "bar", "button"]
ICONS = ["rifle", "pistol", "sword", "pickaxe", "tnt", "bed", "farm", "crafting", "cubes", "party", "island", "soon", "ic_currency", "ic_online"]
ICONS_MONO = ["heart", "food", "armor", "bubble", "ship", "star", "planet", "station", "module", "hangar", "route", "info", "warp", "auto", "close", "skill", "melee", "blaster", "mining", "leaf", "hammer"]

GUIDE = f"""Ты рисуешь игровые меню прямо в Minecraft (сервер Honoka). Пользователь видит каждое изменение сразу в открытой игре.

КАК РАБОТАТЬ
1. menu_new — пустой холст (обычно 640×360). Для правки готового — menu_load.
2. Рисуй частями, по 5–25 элементов за вызов menu_draw: сначала фон и рамка, потом заголовок, карточки, кнопки. Так
   пользователь видит, как меню появляется.
3. ОБЯЗАТЕЛЬНО menu_look — получишь снимок экрана игры. Проверь: текст влезает, ничего не наезжает, отступы ровные. Исправь
   через menu_edit и посмотри ещё раз. Вкладки смотри отдельно: menu_look с tab.
4. menu_save — только когда пользователь попросил сохранить или доволен. До этого меню видит он один.
Просьбы «крупнее», «другой цвет», «добавь вкладку» — правь нынешнее меню (menu_edit, menu_draw), не начинай заново.
Не проси пользователя писать JSON и не показывай его. Отвечай коротко и по-русски.
HUD (хотбар, сердца, полоски, всё, что всегда на экране) — инструменты hud_*, сначала hud_guide. Никогда не правь ради
меню или HUD код игры и не выпускай обновления клиента: всё делается этими инструментами и видно сразу.

ХОЛСТ. Начало координат — левый верхний угол, единицы условные: холст сам вписывается в экран. Порядок элементов — порядок
рисования (поздние поверх). Элемент с тем же id заменяется на своём месте. Предел — 500 элементов.

ОБЩИЕ ПОЛЯ: id (латиница, уникальный), type, x, y, w, h, alpha 0..1, tab (показывать только на этой вкладке; без поля —
всегда), anim (float — покачивание, pulse — пульс, blink — мерцание). Цвета: "#RRGGBB" или "#AARRGGBB" (первые две — непрозрачность).
ТИПЫ
- rect: color, color2 + dir "down"|"right" (градиент), radius, border, border_color, glow (цвет свечения, удобно "#70RRGGBB"), glow_size.
- text: text, size (высота строки, обычный 9, заголовок 14–20), color, align left|center|right (внутри w), h — по центру
  высоты, wrap (перенос по w), shadow, font "main" (обычный) | "pixel" (пиксельный, заглавными). \\n — новая строка.
  {{player}} и {{online}} сервер заменит на ник и число игроков (в черновике видны как есть).
- button: как rect + text, size, text_color, hover_color, icon, action, enabled; style "glow_hover" — свечение только под мышью.
- icon: icon, size. Цветные: {", ".join(ICONS)}. Одноцветные 8×8 (красит color): {", ".join(ICONS_MONO)}.
- image: img (значение из menu_image), w, h, radius, smooth (false — чёткие пиксели). Одно из w/h можно не задавать — по пропорции.
- pixels: свой пиксельный рисунок: rows — строки символов (до 64×64), pal — {{"a":"#RRGGBB"}}, прочие символы прозрачны; w — ширина.
- bar: полоска value из max, color, color2, radius. — line: x,y → x2,y2, border — толщина, color.
ДЕЙСТВИЯ КНОПОК (action): "close"; "tab:имя" (вкладка; начальная — поле tab у меню); "menu:id" (другое сохранённое меню);
"cmd:команда" от имени игрока — только разрешённые сервером (menu_status их покажет); "msg:текст" — в чат игроку, &a — цвет.
Покупка, выдача вещей и списание денег должны быть командой на сервере. Если такой команды нет в списке — нарисуй кнопку,
но честно скажи, что логику должен сделать программист сервера. Не выдумывай команды.

ЧТОБЫ БЫЛО КРАСИВО: одна-две яркие краски на тёмном фоне, общий отступ (12), скругления 6–14, у карточек одинаковые размеры,
крупный заголовок, цена и кнопка контрастные, место вокруг текста. Русский текст 9-м размером — примерно 5 единиц на букву.
"""


class Fail(Exception):
    pass


# ---------- игра ----------

def studio_file():
    p = os.environ.get("HONOKA_STUDIO")
    if p:
        return p
    base = os.environ.get("LOCALAPPDATA") or os.path.join(os.path.expanduser("~"), "AppData", "Local")
    # сначала клиент 26.4.1 (Cadance26, loader26 Studio.java), потом прежний 1.8.9
    roots = [os.path.join(base, "Cadance26", "game"), os.path.join(base, "MC189", "game")]
    if sys.platform == "darwin":
        roots.insert(1, os.path.join(os.path.expanduser("~"), "Library", "Application Support", "MC189", "game"))
    for r in roots:
        f = os.path.join(r, "mc189", "studio.json")
        if os.path.isfile(f):
            return f
    return os.path.join(roots[0], "mc189", "studio.json")


NO_GAME = ("Игра не подключена. Пусть пользователь откроет Minecraft через Cadance, зайдёт на сервер и напишет в чат игры: "
           "/ui studio on (нужны права на сервере). Потом повторите.")


def game(op, **kw):
    try:
        with open(studio_file(), encoding="utf-8") as f:
            c = json.load(f)
        s = socket.create_connection(("127.0.0.1", int(c["port"])), timeout=3)
    except (OSError, ValueError, KeyError):
        raise Fail(NO_GAME)
    with s:
        s.settimeout(60)
        s.sendall((c["token"] + "\n" + json.dumps(dict(kw, op=op), ensure_ascii=False) + "\n").encode("utf-8"))
        buf = bytearray()
        while not buf.endswith(b"\n"):
            try:
                d = s.recv(1 << 16)
            except socket.timeout:
                raise Fail("игра долго не отвечает")
            except OSError:
                d = b""
            if not d:
                raise Fail(NO_GAME)
            buf += d
    r = json.loads(buf.decode("utf-8"))
    if not r.get("ok") and op != "server":
        raise Fail(r.get("error", "игра не смогла"))
    return r


def server(**req):
    r = game("server", req=req)
    if not r.get("ok") and not r.get("errors") and not r.get("missing"):
        raise Fail(r.get("error", "сервер не смог"))
    return r


# ---------- черновик ----------

class Draft:
    def __init__(self, path, hud=False):
        self.path, self.hud = path, hud
        self.doc = None
        self.undo = []
        try:
            with open(path, encoding="utf-8") as f:
                self.doc = json.load(f)
        except (OSError, ValueError):
            pass

    def need(self):
        if self.doc is None:
            raise Fail("черновика нет: начните с " + ("hud_new или hud_load" if self.hud else "menu_new или menu_load"))
        return self.doc

    def remember(self):
        self.undo.append(copy.deepcopy(self.doc))
        del self.undo[:-40]

    def store(self):
        os.makedirs(HOME, exist_ok=True)
        with open(self.path + ".tmp", "w", encoding="utf-8") as f:
            json.dump(self.doc, f, ensure_ascii=False)
        os.replace(self.path + ".tmp", self.path)

    def show(self, **extra):
        self.store()
        game("hud" if self.hud else "show", doc=dict(self.doc, **extra))


D = Draft(DRAFT)
H = Draft(os.path.join(HOME, "hud.json"), hud=True)
PARTS = ["hotbar", "crosshair", "health", "armor", "food", "air", "mountHealth", "xp", "jump"]
VARS = ["health", "max_health", "food", "armor", "air", "level", "xp", "slot", "survival", "screen_w", "screen_h", "i"]

HUD_GUIDE = f"""HUD — то, что всегда на экране игры поверх мира (хотбар, сердца, полоски). Меняется вживую так же, как меню.
- hud_new: начать (hide — какие части игры скрыть: {", ".join(PARTS)}). hud_load — взять нынешний HUD сервера.
- hud_draw / hud_edit — элементы как у меню (кроме button), hud_look — снимок всего экрана игры. hud_save — всем игрокам сразу.
Единицы — как у интерфейса игры: экран обычно ~480×270 (screen_w × screen_h). Ванильный хотбар: 182×22, его левый край
x = -91 от середины, низ экрана; ячейки по 20, предметы игра рисует сама на своих местах — не двигай ячейки.
anchor — от какой точки экрана считаются x, y: top_left, top, top_right, left, center, right, bottom_left, bottom (по умолчанию), bottom_right.
Числа x, y, w, h, value, max, alpha можно писать выражением строкой: "-92+{{slot}}*20", "{{health}}/{{max_health}}*80".
Переменные: {", ".join(VARS)} (health 0..20, food 0..20, armor 0..20, air 0..300, xp 0..1, slot 0..8, survival 1 — режим выживания).
show_if — показать, только если выражение истинно: "{{survival}}==1", "{{air}}<300". repeat: N — нарисовать N раз, {{i}} — номер с 0.
Пример сердец: {{"id":"heart","type":"icon","icon":"heart","anchor":"bottom","x":"-91+{{i}}*8","y":-39,"size":8,"repeat":10,"show_if":"{{survival}}==1 and {{health}}>{{i}}*2","color":"#FF3B5C"}}.
В тексте {{переменная}} заменяется числом: "{{health}} / {{max_health}}"."""


def warn(doc):
    """Частые промахи — подсказать сразу, не дожидаясь снимка."""
    w = []
    tabs = {e.get("tab") for e in doc["els"] if e.get("tab")}
    for e in doc["els"]:
        i, t = e.get("id"), e.get("type")
        if t not in TYPES:
            w.append(f"{i}: нет типа «{t}» (есть {', '.join(TYPES)})")
        if t in ("rect", "button", "bar") and not (num(e.get("w")) and num(e.get("h"))):
            w.append(f"{i}: нужны w и h")
        x, y = num(e.get("x")), num(e.get("y"))
        if x < 0 or y < 0 or x + num(e.get("w")) > doc["w"] + 1 or y + num(e.get("h")) > doc["h"] + 1:
            w.append(f"{i}: выходит за холст {doc['w']}×{doc['h']}")
        a = str(e.get("action") or "")
        if a.startswith("tab:") and a[4:] not in tabs:
            w.append(f"{i}: на вкладке «{a[4:]}» пока нет элементов")
        if t == "icon" and e.get("icon") not in ICONS + ICONS_MONO:
            w.append(f"{i}: значка «{e.get('icon')}» нет — покажется точка")
    if tabs and doc.get("tab") not in tabs:
        w.append("у меню не задана начальная вкладка: menu_edit, menu: {\"tab\": \"…\"}")
    return w[:15]


def num(v):
    return v if isinstance(v, (int, float)) and not isinstance(v, bool) else 0


def said(text):
    w = warn(D.doc) if D.doc else []
    return text + ("\nПроверьте:\n- " + "\n- ".join(w) if w else "")


# ---------- инструменты ----------

def t_status(a):
    r = game("status")
    s = server(op="info")
    d = D.doc
    return (f"Игра подключена, экран {r['screen_w']}×{r['screen_h']}, игрок {s.get('player')}.\n"
            f"Сохранённые меню: {', '.join(s.get('menus', [])) or 'нет'}.\n"
            f"Команды, разрешённые кнопкам: {', '.join(s.get('commands', []))}.\n"
            f"Черновик: {d['id'] + ', элементов ' + str(len(d['els'])) if d else 'нет'}. Холст в игре: {'открыт' if r['open'].startswith('canvas:') else 'закрыт'}.")


def t_guide(a):
    return GUIDE


def t_hud_new(a):
    H.remember()
    H.doc = {"hide": a.get("hide", ["health", "xp"]), "els": []}
    H.show()
    return "Черновик HUD показан в игре (видите только вы). Рисуйте: hud_draw. Скрыто: " + (", ".join(H.doc["hide"]) or "ничего")


def t_hud_look(a):
    H.need()
    H.show()
    r = game("shot", hud=True, wait=400)
    return [{"type": "image", "data": r["png"], "mimeType": "image/png"}, {"type": "text", "text": said_hud("Так выглядит экран игры с черновиком HUD.")}]


def said_hud(text):
    w = []
    for e in (H.doc or {}).get("els", []):
        if e.get("type") == "button":
            w.append(f"{e.get('id')}: кнопки в HUD не нажимаются")
        if e.get("anchor", "bottom") not in ("top_left", "top", "top_right", "left", "center", "right", "bottom_left", "bottom", "bottom_right"):
            w.append(f"{e.get('id')}: anchor «{e.get('anchor')}» не знаю")
    bad = [p for p in (H.doc or {}).get("hide", []) if p not in PARTS]
    if bad:
        w.append("hide: нет частей " + ", ".join(bad))
    return text + ("\nПроверьте:\n- " + "\n- ".join(w[:15]) if w else "")


def t_hud_save(a):
    doc = H.need()
    for _ in range(2):
        r = server(op="hud_save", doc=doc)
        if r.get("ok"):
            game("hud_close")
            return "HUD сохранён и уже у всех игроков на сервере (у кого новый клиент). Вернуть прошлый: hud_restore."
        if r.get("errors"):
            raise Fail("Не сохранено, исправьте:\n- " + "\n- ".join(r["errors"]))
        for sha in r.get("missing", []):
            game("upload", sha=sha)
    raise Fail(r.get("error", "не сохранено"))


def t_hud_load(a):
    d = server(op="hud_load").get("doc")
    H.remember()
    H.doc = d or {"hide": ["health", "xp"], "els": []}
    H.show()
    return ("Нынешний HUD сервера открыт как черновик:\n" if d else "На сервере свой HUD не задан (стандартный). Черновик пуст.\n") + json.dumps(H.doc, ensure_ascii=False)


def t_hud_reset(a):
    server(op="hud_reset")
    game("hud_close")
    return "У всех игроков стандартный HUD. Прошлый сохранён: hud_restore."


def t_hud_restore(a):
    server(op="hud_restore")
    return "Возвращён прошлый HUD — уже у всех игроков."


def t_hud_close(a):
    game("hud_close")
    return "Черновик HUD убран с экрана, в игре HUD сервера. Черновик цел."


def t_new(a):
    D.remember()
    D.doc = {"id": a["id"], "title": a.get("title", ""), "w": a.get("w", 640), "h": a.get("h", 360), "els": []}
    for k in ("full", "dim", "tab"):
        if a.get(k) is not None:
            D.doc[k] = a[k]
    D.show()
    return f"Пустой холст {D.doc['w']}×{D.doc['h']} открыт в игре. Рисуйте: menu_draw."


def t_draw(a, D=D):
    doc, els = D.need(), a["elements"]
    if D.hud and any(e.get("type") == "button" for e in els if isinstance(e, dict)):
        raise Fail("в HUD кнопок нет: он не нажимается")
    if not isinstance(els, list) or not all(isinstance(e, dict) for e in els):
        raise Fail("elements — список объектов")
    D.remember()
    at = {e.get("id"): i for i, e in enumerate(doc["els"])}
    new = 0
    for e in els:
        e = dict(e)
        if not e.get("id"):
            n = len(doc["els"])
            while f"{e.get('type', 'el')}{n}" in at:
                n += 1
            e["id"] = f"{e.get('type', 'el')}{n}"
        if e["id"] in at:
            doc["els"][at[e["id"]]] = e
        else:
            at[e["id"]] = len(doc["els"])
            doc["els"].append(e)
            new += 1
    D.show()
    if D.hud:
        return said_hud(f"В игре: добавлено {new}, заменено {len(els) - new}, всего {len(doc['els'])}.")
    return said(f"В игре: добавлено {new}, заменено {len(els) - new}, всего {len(doc['els'])}.")


def t_edit(a, D=D):
    doc = D.need()
    D.remember()
    by = {e["id"]: e for e in doc["els"]}
    lost = [i for i in list(a.get("set") or {}) + list(a.get("remove") or []) + list(a.get("to_front") or []) if i not in by]
    for i, p in (a.get("set") or {}).items():
        if i in by:
            for k, v in p.items():
                if v is None:
                    by[i].pop(k, None)
                elif k != "id":
                    by[i][k] = v
    gone = set(a.get("remove") or [])
    doc["els"] = [e for e in doc["els"] if e["id"] not in gone]
    for i in a.get("to_front") or []:
        if i in by and i not in gone:
            doc["els"].remove(by[i])
            doc["els"].append(by[i])
    if a.get("shift"):
        s = a["shift"]
        for i in s.get("ids") or []:
            if i in by:
                for k, d in (("x", "dx"), ("y", "dy"), ("x2", "dx"), ("y2", "dy")):
                    if k in by[i]:
                        v = by[i][k]
                        by[i][k] = f"({v})+{num(s.get(d))}" if isinstance(v, str) else num(v) + num(s.get(d))
            else:
                lost.append(i)
    for k, v in (a.get("menu") or a.get("hud") or {}).items():
        if k in (("hide",) if D.hud else ("title", "w", "h", "full", "dim", "tab", "id", "perm")):
            doc[k] = v
    D.show()
    if D.hud:
        return said_hud("Изменено в игре." + (f" Нет таких элементов: {', '.join(lost)}." if lost else ""))
    return said("Изменено в игре." + (f" Нет таких элементов: {', '.join(lost)}." if lost else ""))


def t_look(a):
    doc = D.need()
    if a.get("tab"):
        D.show(tab=a["tab"], force_tab=True)
    elif not game("status")["open"].startswith("canvas:"):
        D.show()
    fresh = min(40, len(doc["els"]))
    r = game("shot", wait=min(2400, 350 + fresh * 46))
    return [{"type": "image", "data": r["png"], "mimeType": "image/png"}, {"type": "text", "text": said("Так это выглядит в игре.")}]


def t_image(a):
    p = os.path.expanduser(a["path"])
    if os.path.splitext(p)[1].lower() not in (".png", ".jpg", ".jpeg"):
        raise Fail("нужен файл PNG или JPG")
    try:
        if os.path.getsize(p) > 16 << 20:
            raise Fail("картинка больше 16 МБ")
        with open(p, "rb") as f:
            d = f.read()
    except OSError as e:
        raise Fail(f"файл не прочитать: {e}")
    r = game("image", data=base64.b64encode(d).decode())
    return f"Картинка в игре. Для элемента image: \"img\": \"{r['sha']}\" (размер {r['w']}×{r['h']})."


def t_undo(a, D=D):
    if not D.undo or D.undo[-1] is None:
        raise Fail("отменять нечего")
    D.doc = D.undo.pop()
    D.show()
    return "Последнее изменение отменено."


def t_get(a, D=D):
    return json.dumps(D.need(), ensure_ascii=False)


def t_save(a):
    doc = D.need()
    if a.get("id"):
        doc["id"] = a["id"]
        D.store()
    for _ in range(2):
        r = server(op="save", doc=doc)
        if r.get("ok"):
            return f"Меню сохранено на сервере{' (прошлое — в запасе, вернуть: menu_restore)' if r.get('replaced') else ''}. Открыть в игре: {r['open']}. Повесить на НПС: menu_bind_npc."
        if r.get("errors"):
            raise Fail("Не сохранено, исправьте:\n- " + "\n- ".join(r["errors"]))
        for sha in r.get("missing", []):
            u = game("upload", sha=sha)
            if u.get("sha") != sha:
                raise Fail("картинка дошла до сервера с ошибкой")
    raise Fail(r.get("error", "не сохранено"))


def t_load(a):
    r = server(op="load", id=a["id"])
    D.remember()
    D.doc = r["doc"]
    D.show()
    return "Меню открыто в игре как черновик:\n" + json.dumps(D.doc, ensure_ascii=False)


def t_restore(a):
    server(op="restore", id=a["id"])
    return "Возвращено прошлое сохранение. Чтобы увидеть — menu_load."


def t_npcs(a):
    l = server(op="npcs")["npcs"]
    return "\n".join(f"{n['id']}: подпись {n.get('label') or '—'}, модель {n.get('model') or 'игрок'}, действия {n.get('actions') or '—'}" for n in l) or "НПС на сервере нет. Создать в игре: /npc create <название>"


def t_bind(a):
    server(op="bind", id=a["menu"], npc=a["npc"], replace=bool(a.get("replace")))
    import time
    for _ in range(10):  # команду выполняет игра сервера — дождаться результата
        time.sleep(0.2)
        for n in server(op="npcs")["npcs"]:
            if n["id"] == a["npc"] and f"cmd:ui {a['menu']}" in (n.get("actions") or []):
                return f"Готово: клик по НПС «{a['npc']}» открывает меню «{a['menu']}»."
    raise Fail("Сервер не подтвердил: возможно, нет права на НПС. Сообщение — в чате игры.")


def t_close(a):
    game("close")
    return "Холст в игре закрыт, черновик цел."


def obj(props=None, req=()):
    return {"type": "object", "properties": props or {}, "required": list(req)}


S, N, B = {"type": "string"}, {"type": "number"}, {"type": "boolean"}
NE = {"type": ["number", "string"], "description": "число; в HUD можно выражение строкой"}
EL = {"type": "object", "description": "Элемент; поля — в menu_guide и hud_guide", "additionalProperties": True, "properties": {
    "anchor": S, "show_if": S, "repeat": N, "id": S, "type": {"type": "string", "enum": TYPES}, "x": NE, "y": NE, "w": NE, "h": NE, "value": NE, "max": NE, "text": S, "size": N, "color": S, "color2": S, "radius": N,
    "border": N, "border_color": S, "glow": S, "glow_size": N, "action": S, "tab": S, "icon": S, "img": S, "align": S, "font": S, "text_color": S,
    "hover_color": S}, "required": ["id", "type"]}
# имя: (что делает, схема, функция, только чтение)
TOOLS = {
    "menu_guide": ("Как рисовать меню: все типы элементов, поля, действия кнопок, советы. Прочитать перед первым меню.", obj(), t_guide, True),
    "menu_status": ("Подключена ли игра, какие меню сохранены, какие команды разрешены кнопкам, какой сейчас черновик.", obj(), t_status, True),
    "menu_new": ("Начать новое меню: пустой холст сразу открывается в игре.", obj({"id": dict(S, description="латиница, цифры, _ и -"), "title": S, "w": N, "h": N, "full": dict(B, description="на весь экран"), "dim": dict(S, description="затемнение мира, #AARRGGBB"), "tab": dict(S, description="начальная вкладка")}, ["id"]), t_new, False),
    "menu_draw": ("Нарисовать элементы (видно в игре сразу). Элемент с тем же id заменяется. Рисуйте частями по 5–25.", obj({"elements": {"type": "array", "items": EL}}, ["elements"]), t_draw, False),
    "menu_edit": ("Изменить черновик: поля элементов, удалить, сдвинуть, поднять наверх, размер холста и начальную вкладку.", obj({
        "set": {"type": "object", "description": "id элемента → изменяемые поля (null — убрать поле)", "additionalProperties": {"type": "object", "additionalProperties": True}},
        "remove": {"type": "array", "items": S}, "to_front": {"type": "array", "items": S},
        "shift": obj({"ids": {"type": "array", "items": S}, "dx": N, "dy": N}),
        "menu": {"type": "object", "description": "title, w, h, full, dim, tab, perm", "additionalProperties": True}}), t_edit, False),
    "menu_look": ("Снимок меню из игры — посмотреть своими глазами и проверить. Делать после каждого заметного изменения.", obj({"tab": dict(S, description="переключить на вкладку")}), t_look, True),
    "menu_image": ("Загрузить картинку PNG/JPG с этого компьютера для элемента image. Только файлы, которые назвал пользователь или нарисовали вы сами.", obj({"path": S}, ["path"]), t_image, False),
    "menu_undo": ("Отменить последнее изменение черновика.", obj(), t_undo, False),
    "menu_get": ("Описание нынешнего черновика целиком.", obj(), t_get, True),
    "menu_save": ("Сохранить меню на сервере: его смогут открыть игроки. Только по просьбе пользователя.", obj({"id": dict(S, description="сохранить под другим именем")}), t_save, False),
    "menu_load": ("Открыть сохранённое меню как черновик.", obj({"id": S}, ["id"]), t_load, False),
    "menu_restore": ("Вернуть прошлое сохранение меню на сервере.", obj({"id": S}, ["id"]), t_restore, False),
    "npc_list": ("Список НПС сервера.", obj(), t_npcs, True),
    "menu_bind_npc": ("Открывать сохранённое меню по клику на НПС.", obj({"menu": S, "npc": S, "replace": dict(B, description="убрать прежние действия НПС")}, ["menu", "npc"]), t_bind, False),
    "hud_guide": ("Как рисовать HUD (то, что всегда на экране: хотбар, сердца, полоски): привязка к краям, выражения, переменные игрока.", obj(), lambda a: HUD_GUIDE, True),
    "hud_new": ("Начать новый HUD: черновик сразу на экране игры у автора.", obj({"hide": {"type": "array", "items": {"type": "string", "enum": PARTS}, "description": "какие части игры скрыть"}}), t_hud_new, False),
    "hud_draw": ("Нарисовать элементы HUD (видно в игре сразу). Тот же id — замена.", obj({"elements": {"type": "array", "items": EL}}, ["elements"]), lambda a: t_draw(a, H), False),
    "hud_edit": ("Изменить черновик HUD: поля элементов, удалить, сдвинуть, поднять; hud.hide — какие части игры скрыть.", obj({
        "set": {"type": "object", "additionalProperties": {"type": "object", "additionalProperties": True}},
        "remove": {"type": "array", "items": S}, "to_front": {"type": "array", "items": S},
        "shift": obj({"ids": {"type": "array", "items": S}, "dx": N, "dy": N}),
        "hud": obj({"hide": {"type": "array", "items": {"type": "string", "enum": PARTS}}})}), lambda a: t_edit(a, H), False),
    "hud_look": ("Снимок всего экрана игры с черновиком HUD — проверить своими глазами.", obj(), t_hud_look, True),
    "hud_undo": ("Отменить последнее изменение черновика HUD.", obj(), lambda a: t_undo(a, H), False),
    "hud_get": ("Описание черновика HUD целиком.", obj(), lambda a: t_get(a, H), True),
    "hud_save": ("Сохранить HUD на сервере: он сразу появится у всех игроков. Только по просьбе пользователя.", obj(), t_hud_save, False),
    "hud_load": ("Взять нынешний HUD сервера как черновик.", obj(), t_hud_load, False),
    "hud_reset": ("Вернуть всем стандартный HUD. Только по просьбе пользователя.", obj(), t_hud_reset, False),
    "hud_restore": ("Вернуть прошлый сохранённый HUD.", obj(), t_hud_restore, False),
    "hud_close": ("Убрать черновик HUD с экрана (останется HUD сервера).", obj(), t_hud_close, False),
    "menu_close": ("Закрыть холст в игре (черновик остаётся).", obj(), t_close, False),
}


# ---------- MCP ----------

def handle(m):
    k = m.get("method")
    if k == "initialize":
        return {"protocolVersion": m.get("params", {}).get("protocolVersion", "2025-06-18"), "capabilities": {"tools": {}},
                "serverInfo": {"name": "honoka-menu", "title": "Меню Honoka", "version": VERSION}, "instructions": GUIDE}
    if k == "ping":
        return {}
    if k == "tools/list":
        return {"tools": [{"name": n, "description": d, "inputSchema": s, "annotations": {"readOnlyHint": ro, "destructiveHint": False, "openWorldHint": False}}
                          for n, (d, s, _, ro) in TOOLS.items()]}
    if k == "tools/call":
        p = m.get("params", {})
        t = TOOLS.get(p.get("name"))
        if not t:
            return {"content": [{"type": "text", "text": f"нет инструмента {p.get('name')}"}], "isError": True}
        a = p.get("arguments") or {}
        try:
            miss = [r for r in t[1]["required"] if a.get(r) in (None, "")]
            if miss:
                raise Fail("не хватает: " + ", ".join(miss))
            r = t[2](a)
            return {"content": r if isinstance(r, list) else [{"type": "text", "text": r}]}
        except Fail as e:
            return {"content": [{"type": "text", "text": str(e)}], "isError": True}
        except Exception as e:
            traceback.print_exc()
            return {"content": [{"type": "text", "text": f"ошибка плагина: {type(e).__name__}: {e}"}], "isError": True}
    return None


def main():
    out = sys.stdout.buffer
    for line in sys.stdin.buffer:
        try:
            m = json.loads(line.decode("utf-8"))
        except ValueError:
            continue
        if not isinstance(m, dict) or "id" not in m or "method" not in m:
            continue  # уведомления
        r = handle(m)
        a = {"jsonrpc": "2.0", "id": m["id"]}
        if r is None:
            a["error"] = {"code": -32601, "message": f"нет метода {m['method']}"}
        else:
            a["result"] = r
        out.write((json.dumps(a, ensure_ascii=False) + "\n").encode("utf-8"))
        out.flush()


if __name__ == "__main__":
    main()
