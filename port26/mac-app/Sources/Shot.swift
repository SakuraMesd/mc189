// «Cadance26 --shot <папка>»: снимки главных экранов в PNG (вход, ошибка входа, регистрация, главная, наведение,
// загрузка, ошибка игры, новости, профиль, настройки, «Дополнительно», окно загрузки) — на выдуманных данных, без ядра
// и сети. Рисуется в память (cacheDisplay), разрешения на запись экрана не нужно. Потом приложение выходит.
import AppKit

enum Shot {
    static func run(dir: String, window: NSWindow, canvas: Canvas) {
        Canvas.offline = true
        Canvas.forceScale = 2
        try? FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true)
        window.orderFront(nil)
        DispatchQueue.main.async {
            for (name, setup) in scenes() {
                reset(canvas)
                setup(canvas)
                canvas.layoutFields()
                // два прохода: места нажатий (наведение) берутся из прошлого кадра
                _ = render(canvas, window)
                if let png = render(canvas, window) {
                    let url = URL(fileURLWithPath: dir).appendingPathComponent("\(name).png")
                    try? png.write(to: url)
                    print("снимок: \(url.path)")
                }
            }
            exit(0)
        }
    }

    /// Вид окна целиком (с системной шапкой), если AppKit его отдаёт, иначе только область окна.
    static func render(_ canvas: Canvas, _ window: NSWindow) -> Data? {
        let v: NSView = window.contentView?.superview ?? canvas
        let k: CGFloat = 2
        let size = v.bounds.size
        guard let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: Int(size.width * k), pixelsHigh: Int(size.height * k),
                                         bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
                                         colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0) else { return nil }
        rep.size = size
        canvas.needsDisplay = true
        v.cacheDisplay(in: v.bounds, to: rep)
        return rep.representation(using: .png, properties: [:])
    }

    static let modes: [Mode] = [
        Mode(["id": "sao", "name": "SAO: Bullet Ascension", "desc": "РПГ с огнестрелом", "image": "odyssey", "online": 128]),
        Mode(["id": "cham", "name": "Хамелеон", "desc": "Прятки с раскраской", "image": "nebula", "online": 42]),
        Mode(["id": "space", "name": "Космос", "desc": "Скоро", "image": "outpost"]),
    ]

    static func settings(skin: Bool) -> J {
        var view: J = ["mem": 4096, "gc": "zgc", "effects": "bal", "slim": false,
                       "auto_text": "Игра сама подберёт качество под этот компьютер",
                       "aot_text": "Выключено — игра грузится как обычно"]
        if skin { view["skin"] = "sakura.png" }
        return ["mem_mb": 4096, "mem_auto": true, "gc_auto": true, "gc": "zgc", "aot_cache": false, "auto": true,
                "nick": "Sakura", "view": view]
    }

    static func reset(_ c: Canvas) {
        c.screen = .main
        c.page = "home"
        c.advanced = false
        c.changing = false
        c.asking = false
        c.aHint = false
        c.aMsg = ""
        c.rMsg = ""
        c.profMsg = ""
        c.session = "Sakura"
        c.settings = settings(skin: false)
        c.run = RunState()
        c.modes = modes
        c.chosen = "sao"
        c.favs = ["sao"]
        c.favOnly = false
        c.boot = nil
        c.hover = nil
        c.down = nil
        c.anim = [:]
        c.logLines = []
        c.skin.load(offline: true)
        for fl in c.fields { fl.stringValue = "" }
    }

    static func scenes() -> [(String, (Canvas) -> Void)] {
        return [
            ("01-login", { c in
                c.screen = .auth
                c.session = nil
                c.aNick.stringValue = "Sakura"
            }),
            ("02-login-error", { c in
                c.screen = .auth
                c.session = nil
                c.aNick.stringValue = "Sakura"
                c.aHint = true
                c.aMsg = "Неверный пароль. Попробуй ещё раз или нажми «Забыть»."
            }),
            ("03-register", { c in
                c.screen = .register
                c.session = nil
                c.rNick.stringValue = "Sakura"
                c.rMsg = "Пароли не совпадают."
            }),
            ("04-home", { _ in }),
            ("05-home-hover", { c in
                c.hover = "play"
                c.anim = ["play": (1, 0), "srv1": (1, 0)]
            }),
            ("06-home-progress", { c in
                c.run.busy = true
                c.run.status = "Скачиваем файлы игры… 412 из 980"
                c.run.done = 412
                c.run.total = 980
            }),
            ("07-home-error", { c in
                c.run.trouble = Trouble(["title": "Игра закрылась с ошибкой",
                                         "text": "Похоже, повреждены файлы игры. Проверь их — лаунчер скачает заново только то, что сломано.",
                                         "action": "repair"])
            }),
            ("08-news", { c in c.page = "news" }),
            ("09-profile", { c in
                c.page = "profile"
                c.settings = settings(skin: true)
            }),
            ("10-settings", { c in c.page = "settings" }),
            ("11-settings-advanced", { c in
                c.page = "settings"
                c.advanced = true
                c.logLines = (1...14).map { "[12:0\($0 % 10)] ядро: проверка файлов, шаг \($0) из 14 — всё на месте" }
            }),
            ("12-favorites-empty", { c in
                c.favs = []
                c.favOnly = true
            }),
            ("13-boot", { c in
                c.boot = BootLook(["portal": 1, "show": 1, "alpha": 1, "ring": 0.6, "status": "Проверяем файлы…"])
            }),
        ]
    }
}
