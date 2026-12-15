"""Сквозная проверка студии для Dot без игры: curl-запросы → ядро (HTTP на порту игры) → модуль canvas → стенд-клиент.
python tools/gpt-menu/test/dot_run.py <рабочая папка> <natives LWJGL 2>   (собраны: сервер, бот, модули canvas и npc, loader/build, стенд в <папка>/cls)"""
import glob, json, os, re, shutil, struct, subprocess, sys, threading, time, urllib.request, urllib.error, zlib
R = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
W, NAT = os.path.join(os.path.abspath(sys.argv[1]), "dot-" + time.strftime("%H%M%S")), sys.argv[2]
SRV = W + "/srv"; T = R + "/target/release/"; exe = ".exe" if os.name == "nt" else ""
os.makedirs(SRV + "/module/npc", exist_ok=True)
for m in ("canvas", "npc"):
    for f in (f"{m}.dll", f"lib{m}.so"):
        if os.path.exists(T + f): shutil.copy(T + f, SRV + "/module/")
json.dump({"ops": ["bota"]}, open(SRV + "/perms.json", "w"))
json.dump({"arcade": {"world": 0, "x": 0.5, "y": 5.0, "z": 5.5, "yaw": 0.0, "pitch": 0.0, "lines": [], "actions": []}}, open(SRV + "/module/npc/npcs.json", "w"))
env = dict(os.environ, MC189_ADDR="127.0.0.1:25599", MC189_MODE="sao", MC189_WORLD=SRV + "/world", PYTHONIOENCODING="utf-8")
kids = []
def up(cmd, **k):
    p = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=env, **k); kids.append(p); p.out = []
    threading.Thread(target=lambda: [p.out.append(l.decode("utf-8", "replace").rstrip()) for l in p.stdout], daemon=True).start()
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
    global n; n += 1
    print(("✓ " if c else "✗ НЕТ ") + what, "" if c else str(info)[:400])
    if not c: raise SystemExit(1)
def lab(nick, port):
    g = f"{W}/{nick}"; os.makedirs(g)
    up([T + "mc189-bot" + exe, "127.0.0.1:25599", "--canvas-relay", str(port), nick]); time.sleep(0.7)
    cp = os.pathsep.join([R + "/loader/build/classes", os.path.dirname(W) + "/cls"] + glob.glob(R + "/loader/lib/*.jar"))
    p = up(["java", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Djava.library.path=" + NAT, "-cp", cp, "mc189.loader.CanvasLab", str(port), g])
    def say(s): p.stdin.write((s + "\n").encode()); p.stdin.flush()
    p.say = say
    def ask(cmd, mark): p.out.clear(); say(cmd); return wait(p, mark)
    p.ask = ask
    return p
def http(method, path, token=None, body=None, ctype="application/json"):
    req = urllib.request.Request("http://127.0.0.1:25599/studio" + path, data=body, method=method)
    if token: req.add_header("Authorization", "Bearer " + token)
    if body is not None: req.add_header("Content-Type", ctype)
    try:
        with urllib.request.urlopen(req, timeout=40) as r: return r.status, r.headers.get("Content-Type", ""), r.read()
    except urllib.error.HTTPError as e: return e.code, e.headers.get("Content-Type", ""), e.read()
def js(r): return json.loads(r[2].decode("utf-8"))
def png(path):
    raw = b"".join(b"\0" + bytes(v for x in range(64) for v in (x * 4, y * 4, 200)) for y in range(64))
    ch = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d))
    return b"\x89PNG\r\n\x1a\n" + ch(b"IHDR", struct.pack(">IIBBBBB", 64, 64, 8, 2, 0, 0, 0)) + ch(b"IDAT", zlib.compress(raw)) + ch(b"IEND", b"")
try:
    srv = up([T + "mc189-server" + exe], cwd=SRV); wait(srv, "[модули] canvas"); time.sleep(1.5)
    a, b = lab("BotA", 25620), lab("BotB", 25621); time.sleep(2.5)
    g = http("GET", "/guide"); ok(g[0] == 200 and "Авторизац" not in g[2].decode() and "/menu/show" in g[2].decode(), "инструкция без ключа")
    ok(http("GET", "/status")[0] == 401 and http("GET", "/status", "0" * 32)[0] == 401, "без ключа и с чужим — 401")
    ok(http("GET", "/nothing")[0] in (401, 404), "чужой путь не отвечает данными")
    b.say("chat /ui dot"); time.sleep(1); ok("СКОПИРОВАНО null" in b.ask("copied", "СКОПИРОВАНО"), "игроку без права ключ не выдан")
    a.say("chat /ui dot"); wait(a, "скопировано"); c = a.ask("copied", "СКОПИРОВАНО")
    tok = re.search(r"Bearer ([0-9a-f]{32})", c).group(1); ok(len(tok) == 32 and "/guide" in c, "ключ в буфере обмена с готовым сообщением")
    st = js(http("GET", "/status", tok)); ok(st["ok"] and st["player"] == "BotA" and "menu" in st["commands"], "состояние", st)
    demo = open(R + "/loader/res/mc189_gui/canvas_demo.json", "rb").read()
    r = js(http("POST", "/menu/show", tok, demo)); ok(r["ok"] and r["check"] == [], "черновик меню", r)
    ok("черновик=true" in a.ask("open", "ОТКРЫТО") and "ОТКРЫТО -" in b.ask("open", "ОТКРЫТО"), "черновик виден только автору")
    s = http("GET", "/shot", tok); ok(s[0] == 200 and s[1] == "image/png" and s[2][:8] == b"\x89PNG\r\n\x1a\n" and len(s[2]) > 5000, "снимок меню", s[:2])
    open(W + "/shot.png", "wb").write(s[2])
    hud = {"hide": ["health", "hotbar"], "els": [{"id": "hp", "type": "text", "anchor": "top_left", "x": 4, "y": 4, "text": "{health}"}]}
    ok(js(http("POST", "/hud/show", tok, json.dumps(hud).encode()))["ok"] and "черновик=true" in a.ask("hud", "HUD ") and "черновик=false" in b.ask("hud", "HUD "), "черновик HUD только у автора")
    s = http("GET", "/shot?hud=1", tok); ok(s[0] == 200 and s[2][:4] == b"\x89PNG", "снимок HUD", s[:2])
    im = js(http("POST", "/image", tok, png(W + "/p.png"), "image/png")); ok(im["ok"] and len(im["sha"]) == 64, "картинка", im)
    ok(not js(http("POST", "/image", tok, b"not an image", "image/png"))["ok"], "не картинку не берёт")
    d = json.loads(demo); d["id"] = "dotshop"; d["els"].append({"id": "pic", "type": "image", "img": im["sha"], "x": 400, "y": 50, "w": 30})
    ok(js(http("POST", "/menu/save", tok, json.dumps(d).encode()))["ok"], "меню сохранено")
    bad = dict(d); bad["els"] = d["els"] + [{"id": "op", "type": "button", "x": 1, "y": 1, "w": 9, "h": 9, "action": "cmd:op BotB"}]
    r = js(http("POST", "/menu/save", tok, json.dumps(bad).encode())); ok(not r["ok"] and any("не разрешена" in e for e in r["errors"]), "опасная кнопка не сохраняется", r)
    b.say("forget"); b.say("chat /ui dotshop"); time.sleep(2.5); r = b.ask("open", "ОТКРЫТО"); ok("dotshop черновик=false" in r and "картинок=1" in r, "игрок открыл сохранённое, картинка скачалась", r)
    ok(js(http("GET", "/menu/load?id=dotshop", tok))["doc"]["id"] == "dotshop", "загрузка меню")
    ok(js(http("POST", "/hud/save", tok, json.dumps(hud).encode()))["ok"], "HUD сохранён"); time.sleep(1)
    ok("HUD 1 скрыто=[health, hotbar] черновик=false" in b.ask("hud", "HUD "), "HUD у другого игрока сразу", b.out[-3:])
    ok(js(http("POST", "/hud/reset", tok))["ok"], "HUD по умолчанию")
    r = js(http("POST", "/npc/bind", tok, json.dumps({"menu": "dotshop", "npc": "arcade", "replace": True}).encode())); time.sleep(1)
    ok(r["ok"] and json.load(open(SRV + "/module/npc/npcs.json", encoding="utf-8"))["arcade"]["actions"] == ["cmd:ui dotshop"], "меню на НПС", r)
    ok(js(http("POST", "/close", tok))["ok"], "убрать черновики")
    time.sleep(1); ok("ОТКРЫТО -" in a.ask("open", "ОТКРЫТО"), "черновик закрыт")
    s = http("GET", "/shot", tok); ok(s[0] == 409, "снимок без меню — понятная ошибка", s)
    a.out.clear(); a.say("chat /ui dot"); wait(a, "скопировано")
    tok2 = re.search(r"Bearer ([0-9a-f]{32})", a.ask("copied", "СКОПИРОВАНО")).group(1)
    ok(tok2 != tok and http("GET", "/status", tok)[0] == 401 and http("GET", "/status", tok2)[0] == 200, "новый ключ отменяет старый")
    a.say("chat /ui dot off"); time.sleep(1); ok(http("GET", "/status", tok2)[0] == 401, "ключ отключается")
    print(f"ВСЁ ОК: {n}; снимок {W}/shot.png")
finally:
    for p in reversed(kids): p.kill()
    open(W + "/log.txt", "w", encoding="utf-8").write("\n=====\n".join("\n".join(getattr(p, "out", [])[-60:]) for p in kids))
