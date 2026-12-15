"""Сквозная проверка плагина без игры: плагин → Studio/Canvas (стенд) → бот → локальный сервер с модулями canvas и npc.
python tools/gpt-menu/test/run.py <рабочая папка> <natives LWJGL 2>   (нужны собранные: сервер, бот, модули, loader/build)"""
import base64, glob, json, os, shutil, subprocess, sys, threading, time, struct, zlib
R = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
W, NAT = os.path.abspath(sys.argv[1]), sys.argv[2]
W = os.path.join(W, time.strftime("%H%M%S")); SRV = W + "/srv"
exe = ".exe" if os.name == "nt" else ""
os.makedirs(SRV + "/module/npc", exist_ok=True)
T = R + "/target/release/"
for m in ("canvas", "npc"):
    for f in (f"{m}.dll", f"lib{m}.so"):
        if os.path.exists(T + f): shutil.copy(T + f, SRV + "/module/")
json.dump({"ops": ["bota"]}, open(SRV + "/perms.json", "w"))
json.dump({"arcade": {"world": 0, "x": 0.5, "y": 5.0, "z": 5.5, "yaw": 0.0, "pitch": 0.0, "lines": [], "actions": ["msg:старое"]}}, open(SRV + "/module/npc/npcs.json", "w"))
env = dict(os.environ, MC189_ADDR="127.0.0.1:25599", MC189_MODE="sao", MC189_WORLD=SRV + "/world", PYTHONIOENCODING="utf-8")
kids = []
def up(cmd, **k):
    p = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=dict(env, **k.pop("env", {})), **k); kids.append(p)
    p.out = []
    def rd():
        for l in p.stdout: p.out.append(l.decode("utf-8", "replace").rstrip())
    if not k.get("bufsize"): threading.Thread(target=rd, daemon=True).start()
    return p
def wait(p, what, t=20):
    end = time.time() + t
    while time.time() < end:
        for l in p.out:
            if what in l: return l
        time.sleep(0.05)
    raise SystemExit(f"не дождался «{what}»:\n" + "\n".join(p.out[-25:]))
n = 0
def ok(c, what, info=""):
    global n
    n += 1
    print(("✓ " if c else "✗ НЕТ ") + what, "" if c else info)
    if not c: raise SystemExit(1)
def lab(nick, port):
    g = f"{W}/{nick}"; os.makedirs(g)
    up([T + "mc189-bot" + exe, "127.0.0.1:25599", "--canvas-relay", str(port), nick]); time.sleep(0.7)
    sep = os.pathsep
    cp = sep.join([R + "/loader/build/classes", W + "/../cls"] + glob.glob(R + "/loader/lib/*.jar"))
    p = up(["java", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Djava.library.path=" + NAT, "-cp", cp, "mc189.loader.CanvasLab", str(port), g])
    p.studio = g + "/mc189/studio.json"
    def say(s): p.stdin.write((s + "\n").encode()); p.stdin.flush()
    p.say = say
    def opened():
        p.out.clear(); say("open"); return wait(p, "ОТКРЫТО")
    p.opened = opened
    return p
class Mcp:
    def __init__(s, studio):
        s.p = subprocess.Popen([sys.executable, R + "/tools/gpt-menu/honoka_menu.py"], stdin=subprocess.PIPE, stdout=subprocess.PIPE, env=dict(env, HONOKA_STUDIO=studio, USERPROFILE=W, HOME=W)); kids.append(s.p); s.i = 0
        s.ask("initialize", {"protocolVersion": "2025-06-18"})
        s.p.stdin.write(b'{"jsonrpc":"2.0","method":"notifications/initialized"}\n')
    def ask(s, m, p=None):
        s.i += 1; s.p.stdin.write((json.dumps({"jsonrpc": "2.0", "id": s.i, "method": m, "params": p or {}}) + "\n").encode()); s.p.stdin.flush()
        r = json.loads(s.p.stdout.readline()); assert r["id"] == s.i; return r.get("result")
    def call(s, t, **a):
        r = s.ask("tools/call", {"name": t, "arguments": a}); return bool(r.get("isError")), r["content"][-1].get("text", ""), r["content"][0]
def png(path):
    raw = b"".join(b"\0" + bytes(v for x in range(64) for v in (x * 4, y * 4, 200)) for y in range(64))
    ch = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d))
    open(path, "wb").write(b"\x89PNG\r\n\x1a\n" + ch(b"IHDR", struct.pack(">IIBBBBB", 64, 64, 8, 2, 0, 0, 0)) + ch(b"IDAT", zlib.compress(raw)) + ch(b"IEND", b""))
try:
    srv = up([T + "mc189-server" + exe], cwd=SRV); wait(srv, "[модули] canvas")
    time.sleep(1.5)
    a, b = lab("BotA", 25610), lab("BotB", 25611)
    time.sleep(2)
    m = Mcp(a.studio)
    ok(len(m.ask("tools/list")["tools"]) == 27, "инструменты отданы")
    e, t, _ = m.call("menu_status"); ok(e and "/ui studio on" in t, "без включения — понятная ошибка", t)
    b.say("chat /ui studio on"); time.sleep(1); ok(not os.path.exists(b.studio), "игроку без права вход не открыт")
    a.say("chat /ui studio on"); wait(a, "GPT подключён")
    e, t, _ = m.call("menu_status"); ok(not e and "BotA" in t and "menu" in t, "игра подключена", t)
    e, t, _ = m.call("menu_new", id="shop", title="Магазин", tab="guns"); ok(not e, "пустой холст", t)
    png(W + "/pic.png"); e, t, _ = m.call("menu_image", path=W + "/pic.png"); sha = t.split('"')[3]; ok(not e and len(sha) == 64, "картинка", t)
    demo = json.load(open(R + "/loader/res/mc189_gui/canvas_demo.json", encoding="utf-8"))["els"]
    e, t, _ = m.call("menu_draw", elements=demo[:8]); ok(not e, "рисование, часть 1", t)
    e, t, _ = m.call("menu_draw", elements=demo[8:] + [{"id": "pic", "type": "image", "img": sha, "x": 400, "y": 50, "w": 30}, {"id": "hi", "type": "text", "x": 5, "y": 5, "text": "Привет, {player}"}, {"id": "bad", "type": "button", "x": 300, "y": 54, "w": 60, "h": 20, "text": "Опка", "action": "cmd:op BotB"}]); ok(not e, "рисование, часть 2", t)
    ok("черновик=true" in a.opened(), "черновик виден автору"); ok("ОТКРЫТО -" in b.opened(), "другому игроку черновик не виден")
    e, t, c = m.call("menu_look"); ok(not e and c["type"] == "image", "снимок", t); open(W + "/look.png", "wb").write(base64.b64decode(c["data"]))
    e, t, c = m.call("menu_look", tab="armor"); ok(not e and "вкладка=armor" in a.opened(), "снимок другой вкладки", t)
    e, t, _ = m.call("menu_save"); ok(e and "не разрешена" in t, "опасная кнопка не сохраняется", t)
    e, t, _ = m.call("menu_edit", set={"bad": {"action": "msg:&aПривет, {player}", "text": "Чат"}, "bg": {"color": "#FF102030"}}, remove=["px"]); ok(not e, "правка", t)
    e, t, _ = m.call("menu_save"); ok(not e and "/ui shop" in t, "сохранение с картинкой", t)
    b.say("forget"); b.say("chat /ui shop"); time.sleep(2.5); r = b.opened(); ok("shop черновик=false" in r and "картинок=1" in r, "игрок открыл меню, картинка скачалась", r)
    b.say("press bad"); wait(b, "Привет, BotB"); time.sleep(0.4); ok(True, "кнопка с сообщением")
    b.say('raw 2 {"menu":"нет","el":"bad"}'); b.say("press buy1"); time.sleep(0.8); ok("ОТКРЫТО -" in b.opened(), "кнопка с командой закрыла меню и выполнилась")
    b.out.clear(); b.say('raw 2 {"menu":"shop","el":"bad"}'); time.sleep(0.8); ok(not any("Привет" in x for x in b.out), "закрытое меню не нажимается")
    e, t, _ = m.call("npc_list"); ok("arcade" in t, "список НПС", t)
    e, t, _ = m.call("menu_bind_npc", menu="shop", npc="arcade", replace=True); ok(not e, "меню на НПС", t)
    ok(json.load(open(SRV + "/module/npc/npcs.json", encoding="utf-8"))["arcade"]["actions"] == ["cmd:ui shop"], "у НПС ровно одно действие")
    e, t, _ = m.call("menu_bind_npc", menu="shop", npc="нет"); ok(e, "несуществующий НПС — ошибка", t)
    e, t, _ = m.call("menu_edit", set={"title": {"text": "Вторая"}}); m.call("menu_save"); e, t, _ = m.call("menu_restore", id="shop"); ok(not e, "возврат прошлого", t)
    e, t, _ = m.call("menu_load", id="shop"); ok("Вторая" not in t and "Оружейная" in t, "прошлое сохранение вернулось", t)
    m.call("menu_edit", remove=["bg"]); e, t, _ = m.call("menu_undo"); ok('"bg"' in m.call("menu_get")[1], "отмена")
    # HUD: черновик только у автора, сохранённый — у всех сразу
    def hud(p): p.out.clear(); p.say("hud"); return wait(p, "HUD ")
    ok("HUD - скрыто=[health, xp]" in hud(b), "HUD по умолчанию", hud(b))
    e, t, _ = m.call("hud_new", hide=["health", "hotbar"]); ok(not e, "черновик HUD", t)
    e, t, _ = m.call("hud_draw", elements=[{"id": "sel", "type": "rect", "x": "-92+{slot}*20", "y": -23, "w": 22, "h": 22, "border": 2, "color": "#00000000"}, {"id": "hp", "type": "text", "anchor": "top_left", "x": 4, "y": 4, "text": "{health}"}]); ok(not e, "рисование HUD", t)
    e, t, _ = m.call("hud_draw", elements=[{"id": "b", "type": "button", "x": 0, "y": 0, "w": 9, "h": 9}]); ok(e, "кнопку в HUD не дал", t)
    ok("черновик=true" in hud(a) and "HUD -" in hud(b), "черновик HUD виден только автору", hud(a))
    e, t, _ = m.call("hud_save"); ok(not e, "HUD сохранён", t); time.sleep(1)
    r = hud(b); ok("HUD 2 скрыто=[health, hotbar] черновик=false" in r, "HUD пришёл другому игроку сразу", r)
    e, t, _ = m.call("hud_reset"); time.sleep(1); ok("HUD - скрыто=[health, xp]" in hud(b), "HUD по умолчанию вернулся", hud(b))
    e, t, _ = m.call("hud_restore"); time.sleep(1); ok("HUD 2" in hud(b), "прошлый HUD вернулся", hud(b))
    # запрос мимо входа от игрока без права
    evil = json.dumps({"op": "save", "doc": {"id": "evil", "els": [{"id": "x", "type": "rect"}]}})
    b.out.clear(); b.say("req " + evil); r = wait(b, "ОТВЕТ"); ok("нет права" in r and not os.path.exists(SRV + "/module/canvas/menus/evil.json"), "без права сохранить нельзя", r)
    srv.stdin.write(b"module reload canvas\n"); srv.stdin.flush(); time.sleep(2.5)
    e, t, _ = m.call("menu_status"); ok(not e, "после перезагрузки модуля всё ещё подключено", t)
    a.say("chat /ui studio off"); time.sleep(1); e, t, _ = m.call("menu_status"); ok(e and not os.path.exists(a.studio), "выключение закрывает вход", t)
    print(f"ВСЁ ОК: {n}; снимок {W}/look.png")
finally:
    for p in reversed(kids): p.kill()
    open(W + "/log.txt", "w", encoding="utf-8").write("\n".join("\n".join(getattr(p, "out", [])[-60:]) + "\n=====" for p in kids))
