// Окно Cadance: состояние экранов (как App в ui/mod.rs), мышь, поля ввода, кадры. Рисование — Screens.swift.
// Экраны: вход, регистрация (и смена пароля), главная (карточки режимов, «Играть», строка состояния, карточка ошибки),
// новости, профиль, настройки (и «Дополнительно»), окно загрузки после «Играть».
import AppKit
import QuartzCore

enum Screen { case auth, register, main }

/// Поле ввода Cadance: текст рисует AppKit (ввод, выделение, вставка), рамку и заливку — Canvas (как field() в draw.rs).
final class Field: NSTextField {
    var focused: Bool {
        guard let fe = window?.firstResponder as? NSTextView else { return false }
        return fe.delegate === self
    }
}
final class SecureField: NSSecureTextField {
    var focused: Bool {
        guard let fe = window?.firstResponder as? NSTextView else { return false }
        return fe.delegate === self
    }
}

struct Hit {
    var hover = false
    var on = false
}

final class Canvas: NSView, NSTextFieldDelegate {
    let tex = Tex()
    let splash = Splash()
    var screen: Screen = .main
    var page = "home"
    var advanced = false
    var settings: J = [:]
    var view: J { return settings.obj("view") ?? [:] }
    var session: String? = nil
    var aHint = false
    var aMsg = "", rMsg = "", profMsg = ""
    var profOk = false
    var changing = false
    var asking = false
    var askingReg = false
    var run = RunState()
    var modes: [Mode] = []
    var chosen = ""
    var logLines: [String] = []
    var logScroll: CGFloat = 0
    let skin = SkinFlat()
    /// снимки экрана (--shot): без ядра и сети
    static var offline = false
    /// избранные режимы (звёздочка на карточке) и «только избранные» (звезда слева)
    var favs: Set<String> = Set(UserDefaults.standard.stringArray(forKey: "cad.fav") ?? [])
    var favOnly = false
    var anim: [String: (CGFloat, CGFloat)] = [:]
    var hover: String? = nil
    var down: String? = nil
    /// места нажатий прошлого кадра: (id, прямоугольник, можно нажать)
    var zones: [(String, CGRect, Bool)] = []
    var building: [(String, CGRect, Bool)] = []
    var mouse: CGPoint? = nil
    var lastT = CACurrentMediaTime()
    var timer: Timer? = nil
    var boot: BootLook? = nil
    var bootHidden = false
    var lastModes: Double = 0
    var lastSettings: Double = 0

    let aNick = Field(), rNick = Field()
    let aPass = SecureField(), rOld = SecureField(), rPass = SecureField(), rRepeat = SecureField()
    var fields: [NSTextField] { return [aNick as NSTextField, aPass, rNick, rOld, rPass, rRepeat] }
    /// поля формы регистрации и смены пароля
    var regFields: [NSTextField] { return [rNick as NSTextField, rOld, rPass, rRepeat] }

    override var isFlipped: Bool { return true }
    override var acceptsFirstResponder: Bool { return true }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { return true }

    override init(frame: NSRect) {
        super.init(frame: frame)
        wantsLayer = true
        layer?.backgroundColor = NSColor.clear.cgColor
        for fl in fields {
            fl.isBezeled = false
            fl.isBordered = false
            fl.drawsBackground = false
            fl.focusRingType = .none
            fl.font = nsFont(16)
            fl.textColor = nsColor(TEXT)
            fl.delegate = self
            fl.target = self
            fl.action = #selector(enter(_:))
            fl.cell?.usesSingleLineMode = true
            fl.cell?.wraps = false
            fl.cell?.isScrollable = true
            fl.cell?.sendsActionOnEndEditing = false
            fl.isHidden = true
            addSubview(fl)
        }
        aNick.nextKeyView = aPass
        aPass.nextKeyView = aNick
        rNick.nextKeyView = rPass
        rOld.nextKeyView = rPass
        rPass.nextKeyView = rRepeat
        updateTrackingAreas()
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) не нужен") }

    override func updateTrackingAreas() {
        for t in trackingAreas { removeTrackingArea(t) }
        addTrackingArea(NSTrackingArea(rect: bounds, options: [.mouseMoved, .mouseEnteredAndExited, .activeAlways, .inVisibleRect], owner: self, userInfo: nil))
        super.updateTrackingAreas()
    }

    // ---------------------------------------------------------------- запуск

    func start() {
        let i = Core.start()
        Core.onEvent = { [weak self] e in self?.event(e) }
        settings = Core.settings()
        session = i.opt("session")
        refreshModes()
        reloadSkin()
        run = Core.state()
        if session == nil { showAuth() }
        timer = Timer(timeInterval: 1.0 / 60.0, repeats: true) { [weak self] _ in self?.tick() }
        RunLoop.main.add(timer!, forMode: .common)
    }

    func event(_ e: J) {
        switch e.str("ev") {
        case "state":
            run = RunState(e)
            if run.boot && boot == nil { pollBoot() }
            needsDisplay = true
        case "log":
            logLines.append(e.str("line"))
            if logLines.count > 400 { logLines.removeFirst(logLines.count - 400) }
            if page == "settings" && advanced { needsDisplay = true }
        case "notice":
            needsDisplay = true
        default:
            break
        }
    }

    // ---------------------------------------------------------------- кадры

    /// снимки экрана рисуются в удвоенном разрешении независимо от экрана
    static var forceScale: CGFloat? = nil
    var scale: CGFloat { return Canvas.forceScale ?? window?.backingScaleFactor ?? 2 }

    var visible: Bool {
        guard let w = window else { return false }
        return w.isVisible && !w.isMiniaturized && w.occlusionState.contains(.visible)
    }

    func tick() {
        let now = CACurrentMediaTime()
        let dt = min(max(now - lastT, 0), 0.1)
        lastT = now
        if boot != nil || run.boot { pollBoot() }
        // игра закрылась после окна загрузки — лаунчер снова на экране
        if bootHidden && !run.wait && !run.busy {
            bootHidden = false
            window?.alphaValue = 1
            window?.level = .normal
            window?.makeKeyAndOrderFront(nil)
            NSApp.activate(ignoringOtherApps: true)
        }
        if !visible { return }
        var dirty = boot != nil
        if !run.wait && now - lastModes > 2 {
            lastModes = now
            refreshModes()
            dirty = true
        }
        if screen == .main && page == "settings" && now - lastSettings > 1 {
            lastSettings = now
            settings = Core.settings()
            dirty = true
        }
        if let m = window?.mouseLocationOutsideOfEventStream {
            let p = convert(m, from: nil)
            mouse = bounds.contains(p) ? p : nil
        }
        // пока открыта игра — только по событиям (как egui: окно не перерисовывается само)
        if run.wait && boot == nil { return }
        if animate(dt) { dirty = true }
        layoutFields()
        // перерисовка только когда что-то изменилось: старым Mac так легче
        if dirty { needsDisplay = true }
    }

    func pollBoot() {
        let j = Core.boot()
        guard j.bool("active") else {
            if boot != nil {
                boot = nil
                window?.level = .normal
                window?.alphaValue = 1
            }
            return
        }
        let lk = BootLook(j)
        if boot == nil {
            // поверх всех: окно игры появляется ПОД окном загрузки
            window?.level = .floating
        }
        boot = lk
        window?.alphaValue = max(0, min(1, lk.alpha))
        if lk.done {
            boot = nil
            bootHidden = true
            window?.orderOut(nil)
            window?.alphaValue = 1
            window?.level = .normal
        }
    }

    func refreshModes() {
        let m = Core.modes()
        modes = Array(m.modes.prefix(4))
        chosen = m.chosen
    }

    func reloadSkin() {
        if !Canvas.offline { settings = Core.settings() }
        skin.load(offline: Canvas.offline)
    }

    // ---------------------------------------------------------------- анимации наведения (transition в style.css)

    func hov(_ id: String) -> Bool { return hover == id || down == id }
    func an(_ id: String) -> (CGFloat, CGFloat) { return anim[id] ?? (0, 0) }

    static func approach(_ v: CGFloat, _ t: CGFloat, _ step: CGFloat) -> CGFloat {
        return v < t ? min(v + step, t) : max(v - step, t)
    }

    /// Наведение (0..1, 0,15 с) и нажатие (0..1, 0,08 с) для каждого места нажатия; ответ — что-то сдвинулось.
    func animate(_ dt: Double) -> Bool {
        let d = CGFloat(dt)
        var moved = false
        for (id, _, on) in zones {
            let ta: CGFloat = on && hov(id) ? 1 : 0
            let tb: CGFloat = on && down == id ? 1 : 0
            let cur = an(id)
            let nx = (Canvas.approach(cur.0, ta, d / 0.15), Canvas.approach(cur.1, tb, d / 0.08))
            if nx != cur {
                anim[id] = nx
                moved = true
            }
        }
        return moved
    }

    /// Режимы на экране: все или только избранные.
    func shownModes() -> [Mode] {
        return favOnly ? modes.filter { favs.contains($0.id) } : modes
    }

    func toggleFav(_ id: String) {
        if favs.contains(id) { favs.remove(id) } else { favs.insert(id) }
        if !Canvas.offline { UserDefaults.standard.set(Array(favs).sorted(), forKey: "cad.fav") }
    }

    // ---------------------------------------------------------------- мышь

    func hit(_ id: String, _ r: CGRect, _ vis: Bool = true, _ on: Bool = true) -> Hit {
        if !vis { return Hit() }
        building.append((id, r, on))
        return Hit(hover: hov(id), on: on)
    }

    func zone(at p: CGPoint) -> (String, CGRect, Bool)? {
        return zones.last(where: { $0.1.contains(p) })
    }

    func updateHover(_ p: CGPoint?) {
        let z = p.flatMap { zone(at: $0) }
        let h = z?.0
        if h != hover {
            hover = h
            needsDisplay = true
        }
        if let z = z, z.2 {
            NSCursor.pointingHand.set()
        } else {
            NSCursor.arrow.set()
        }
    }

    override func mouseMoved(with e: NSEvent) {
        let p = convert(e.locationInWindow, from: nil)
        mouse = p
        updateHover(p)
    }

    override func mouseExited(with e: NSEvent) {
        mouse = nil
        updateHover(nil)
    }

    override func mouseDown(with e: NSEvent) {
        let p = convert(e.locationInWindow, from: nil)
        window?.makeFirstResponder(self)
        guard let z = zone(at: p), z.2 else {
            needsDisplay = true
            return
        }
        down = z.0
        if z.0 == "ram" { ram(p.x) }
        needsDisplay = true
    }

    override func mouseDragged(with e: NSEvent) {
        let p = convert(e.locationInWindow, from: nil)
        if down == "ram" {
            ram(p.x)
            needsDisplay = true
        }
    }

    override func mouseUp(with e: NSEvent) {
        let p = convert(e.locationInWindow, from: nil)
        let d = down
        down = nil
        if let d = d, let z = zone(at: p), z.0 == d, z.2 {
            click(d)
        }
        updateHover(p)
        needsDisplay = true
    }

    override func scrollWheel(with e: NSEvent) {
        if screen == .main && page == "settings" && advanced {
            logScroll = max(0, logScroll + e.scrollingDeltaY * (e.hasPreciseScrollingDeltas ? 1 : 14))
            needsDisplay = true
        }
    }

    // ---------------------------------------------------------------- поля ввода

    func setFocus(_ fl: NSTextField) {
        DispatchQueue.main.async { [weak self] in
            if !fl.isHidden { self?.window?.makeFirstResponder(fl) }
        }
    }

    func isFocused(_ fl: NSTextField) -> Bool {
        if let x = fl as? Field { return x.focused }
        if let x = fl as? SecureField { return x.focused }
        return false
    }

    /// Поле в рамке r: место текста — с полями 14 по бокам, по середине высоты.
    func place(_ fl: NSTextField, _ r: CGRect?) {
        guard let r = r else {
            if !fl.isHidden { fl.isHidden = true }
            return
        }
        let lh: CGFloat = 22
        let fr = CGRect(x: r.minX + 14, y: (r.midY - lh / 2).rounded(), width: r.width - 28, height: lh)
        if fl.frame != fr { fl.frame = fr }
        if fl.isHidden { fl.isHidden = false }
        fl.isEnabled = !asking
    }

    func layoutFields() {
        let full = boot.map { $0.portal >= 1 } ?? false
        var at: [NSTextField: CGRect] = [:]
        if !full && screen == .auth {
            let g = authGeom()
            at[aNick] = g.nick
            at[aPass] = g.pass
        } else if !full && screen == .register {
            let g = regGeom()
            at[changing ? rOld as NSTextField : rNick as NSTextField] = g.fields[0]
            at[rPass] = g.fields[1]
            at[rRepeat] = g.fields[2]
        }
        for fl in fields { place(fl, at[fl]) }
    }

    func controlTextDidBeginEditing(_ n: Notification) {
        if let fe = window?.firstResponder as? NSTextView {
            fe.insertionPointColor = nsColor(TEXT)
            fe.selectedTextAttributes = [.backgroundColor: nsColor(hex(0x3d7cf0)), .foregroundColor: NSColor.white]
        }
        needsDisplay = true
    }

    func controlTextDidEndEditing(_ n: Notification) { needsDisplay = true }

    func controlTextDidChange(_ n: Notification) {
        guard let fl = n.object as? NSTextField else { return }
        if fl === aNick || fl === rNick, fl.stringValue.count > 16 {
            fl.stringValue = String(fl.stringValue.prefix(16))
        }
        if fl === aNick { nickTyped() }
        if regFields.contains(where: { $0 === fl }) { rMsg = "" }
        needsDisplay = true
    }

    @objc func enter(_ sender: Any?) {
        guard let fl = sender as? NSTextField, isFocused(fl) else { return }
        if screen == .auth { doLogin() } else if screen == .register { doRegister() }
    }

    // ---------------------------------------------------------------- вход и регистрация (как App в ui/mod.rs)

    func showAuth() {
        screen = .auth
        aNick.stringValue = Core.accounts().str("nick")
        aPass.stringValue = ""
        aMsg = ""
        nickTyped()
        layoutFields()
        setFocus(aNick.stringValue.isEmpty ? aNick as NSTextField : aPass as NSTextField)
    }

    func showRegistration(_ on: Bool) {
        if asking { return }
        let back = !on && changing
        changing = false
        form(on, back)
    }

    func showChange() {
        changing = true
        form(true, false)
    }

    func form(_ on: Bool, _ toProfile: Bool) {
        screen = on ? .register : (toProfile ? .main : .auth)
        for fl in regFields { fl.stringValue = "" }
        if on && !changing {
            rNick.stringValue = aNick.stringValue.trimmingCharacters(in: .whitespaces)
        }
        rMsg = ""
        layoutFields()
        if !toProfile {
            if on {
                let first: NSTextField = changing ? rOld as NSTextField : (rNick.stringValue.isEmpty ? rNick as NSTextField : rPass as NSTextField)
                setFocus(first)
            } else {
                setFocus(aNick)
            }
        }
    }

    func nickTyped() {
        let n = aNick.stringValue.trimmingCharacters(in: .whitespaces)
        aHint = !n.isEmpty && Core.hasKey(n)
        if !asking { aMsg = "" }
    }

    func forget() {
        _ = Core.forget(aNick.stringValue.trimmingCharacters(in: .whitespaces))
        nickTyped()
        setFocus(aPass)
    }

    /// Вопрос базе — фоном; ответ — asked().
    func ask(_ reg: Bool, _ f: @escaping () -> J) {
        if asking { return }
        asking = true
        askingReg = reg
        let ch = changing
        Core.bg.async {
            let r = f()
            DispatchQueue.main.async { [weak self] in self?.asked(reg, ch, r) }
        }
    }

    func asked(_ reg: Bool, _ ch: Bool, _ r: J) {
        asking = false
        if r.ok {
            if reg && ch {
                session = Core.accounts().opt("session")
                showRegistration(false)
                profOk = true
                profMsg = r.str("msg").isEmpty ? "Пароль изменён." : r.str("msg")
            } else {
                session = r.opt("nick")
                entered()
            }
        } else {
            if reg {
                rMsg = r.str("error")
            } else {
                nickTyped() // запомненный пароль мог оказаться старым
                aMsg = r.str("error")
            }
        }
        layoutFields()
        needsDisplay = true
    }

    func doLogin() {
        if asking { return }
        let pw = aPass.stringValue
        let nick = aNick.stringValue.trimmingCharacters(in: .whitespaces)
        aMsg = ""
        ask(false) { Core.login(nick, pw) }
    }

    func entered() {
        aPass.stringValue = ""
        for fl in regFields { fl.stringValue = "" }
        profMsg = ""
        reloadSkin()
        page = "home"
        screen = .main
        window?.makeFirstResponder(self)
    }

    func doLogout() {
        let r = Core.logout()
        if !r.ok {
            profOk = false
            profMsg = r.str("error")
            return
        }
        session = nil
        showAuth()
    }

    func doRegister() {
        if asking { return }
        let first = changing ? rOld.stringValue : rNick.stringValue.trimmingCharacters(in: .whitespaces)
        if first.isEmpty || rPass.stringValue.isEmpty || rRepeat.stringValue.isEmpty {
            rMsg = "Заполни все поля."
        } else if rPass.stringValue != rRepeat.stringValue {
            rMsg = "Пароли не совпадают."
            setFocus(rRepeat)
        } else {
            rMsg = ""
            let (nick, old, pw, rep) = (rNick.stringValue.trimmingCharacters(in: .whitespaces), rOld.stringValue, rPass.stringValue, rRepeat.stringValue)
            if changing {
                ask(true) { Core.changePass(old, pw, rep) }
            } else {
                ask(true) { Core.register(nick, pw, rep) }
            }
        }
        layoutFields()
    }

    // ---------------------------------------------------------------- действия

    func play() {
        if run.busy { return }
        if session == nil {
            showAuth()
            return
        }
        let r = Core.play(mode: chosen, win: winRect())
        if !r.ok {
            if session == nil || r.str("error") == "Сначала войди в аккаунт" { showAuth() }
            return
        }
        run.busy = true
        if r.bool("boot") { pollBoot() }
    }

    /// Место окна «x,y,ш,в» в точках экрана, верх слева (как Win.screenRect Cadance26.jar): окно игры встанет туда же.
    func winRect() -> String? {
        guard let w = window, let main = NSScreen.screens.first else { return nil }
        let fr = w.frame
        let y = main.frame.maxY - fr.maxY
        return "\(Int(fr.minX.rounded())),\(Int(y.rounded())),\(Int(fr.width.rounded())),\(Int(fr.height.rounded()))"
    }

    func report() {
        Core.bg.async { _ = Core.report() }
    }

    func pickSkin(cape: Bool) {
        let p = NSOpenPanel()
        p.allowedFileTypes = ["png"]
        p.allowsMultipleSelection = false
        p.canChooseDirectories = false
        p.title = cape ? "Плащ (PNG 64×32)" : "Скин (PNG 64×64)"
        p.begin { [weak self] resp in
            guard resp == .OK, let url = p.url, let self = self else { return }
            let r = Core.skinSet(url.path, cape: cape)
            self.profOk = r.ok
            self.profMsg = r.ok ? r.str("msg") : r.str("error")
            self.reloadSkin()
            self.needsDisplay = true
        }
    }

    func setting(_ patch: J) {
        let r = Core.set(patch)
        if r.ok { settings = r }
    }

    func ram(_ x: CGFloat) {
        if run.busy { return }
        let k = max(0, min(1, (x - RAM.minX) / RAM.width))
        let v = 1024 + Int((k * 14).rounded()) * 512
        let cur = settings.int("mem_mb") ?? 4096
        if v != cur || settings.bool("mem_auto") {
            setting(["mem_mb": v, "mem_auto": false])
        }
    }

    func click(_ id: String) {
        switch id {
        case "tab_home", "tab_news":
            page = String(id.dropFirst(4))
            advanced = false
        case "top_settings":
            page = page == "settings" ? "home" : "settings"
            advanced = false
            if page == "settings" { settings = Core.settings() }
        case "side_profile":
            page = page == "profile" ? "home" : "profile"
            advanced = false
        case "side_fav":
            favOnly = !favOnly
            page = "home"

        case "play": play()
        case "t_fix":
            let t = run.trouble
            Core.troubleClose()
            run.trouble = nil
            if t?.action == "settings" {
                page = "settings"
                advanced = false
            } else {
                _ = Core.repair()
            }
        case "t_report": report()
        case "t_close":
            Core.troubleClose()
            run.trouble = nil
        case "srv0", "srv1", "srv2", "srv3":
            let list = shownModes()
            let i = Int(String(id.dropFirst(3))) ?? 0
            if i < list.count {
                setting(["mode": list[i].id])
                chosen = list[i].id
                page = "home"
                advanced = false
            }
        case "fav0", "fav1", "fav2", "fav3":
            let list = shownModes()
            let i = Int(String(id.dropFirst(3))) ?? 0
            if i < list.count { toggleFav(list[i].id) }
        case "logout": doLogout()
        case "passwd": showChange()
        case "skin_pick": pickSkin(cape: false)
        case "cape_pick": pickSkin(cape: true)
        case "skin_clear", "cape_clear":
            Core.skinClear(cape: id == "cape_clear")
            reloadSkin()
        case "slim":
            _ = Core.skinSlim(!view.bool("slim"))
            reloadSkin()
        case "adv": advanced = !advanced
        case "zgc", "g1":
            if settings.bool("gc_auto") || settings.str("gc") != id { setting(["gc": id, "gc_auto": false]) }
        case "gc_auto": setting(["gc_auto": true])
        case "mem_auto": setting(["mem_auto": true])
        case "aot": setting(["aot_cache": !settings.bool("aot_cache")])
        case "auto": setting(["auto": !settings.bool("auto")])
        case "folder": Core.openGameDir()
        case "repair":
            page = "home"
            _ = Core.repair()
        case "fx_orig": setting(["effects": "orig"])
        case "fx_bal": setting(["effects": "bal"])
        case "fx_low": setting(["effects": "low"])
        case "a_forget": forget()
        case "a_go": doLogin()
        case "a_register": showRegistration(true)
        case "r_go": doRegister()
        case "r_back": showRegistration(false)
        default: break
        }
        layoutFields()
    }

    // ---------------------------------------------------------------- кадр

    override func draw(_ dirty: NSRect) {
        guard let c = NSGraphicsContext.current?.cgContext else { return }
        c.clear(bounds)
        building = []
        if let lk = boot {
            // пока портал раскрывается — под ним сам лаунчер
            if lk.portal < 1 { drawWindow(c) }
            splash.paint(c, bounds, PLAY_AT, lk, CACurrentMediaTime())
        } else {
            drawWindow(c)
        }
        zones = building
    }
}
