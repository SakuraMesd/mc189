// Кадр окна — перенос port26/launcher26/src/ui/draw.rs: те же координаты, цвета, шрифты и картинки.
import AppKit

private let SRV = ["srv0", "srv1", "srv2"]
private let HERO_RECT = R(195.5, 90.5, 575, 767)
private let AUTH_BASE: CGFloat = 462.2
private let REG_BASE: CGFloat = 444.2

extension Canvas {
    func msgH(_ s: String, _ w: CGFloat) -> CGFloat {
        return max(CGFloat(wrap(s, f(13), w).count) * 13 * 1.0898, 16)
    }

    /// Вход: верх панели, прибавка за сообщение, высота.
    func authGeom() -> (CGFloat, CGFloat, CGFloat) {
        let d = aMsg.isEmpty ? 0 : msgH(aMsg, 328) + 14
        let h = AUTH_BASE + d
        return (75 + (568 - h) / 2, d, h)
    }

    func regGeom() -> (CGFloat, CGFloat, CGFloat) {
        let d = rMsg.isEmpty ? 0 : msgH(rMsg, 356) + 10
        let h = REG_BASE + d
        return (75 + (568 - h) / 2, d, h)
    }

    /// object-fit: cover в прямоугольник r, object-position ox% oy%.
    func cover(_ p: P, _ img: CGImage, _ r: CGRect, _ ox: CGFloat, _ oy: CGFloat) {
        let iw = CGFloat(img.width), ih = CGFloat(img.height)
        let k = max(r.width / iw, r.height / ih)
        p.c.saveGState()
        p.c.clip(to: r)
        p.image(img, R(r.minX + (r.width - iw * k) * ox, r.minY + (r.height - ih * k) * oy, iw * k, ih * k))
        p.c.restoreGState()
    }

    func drawWindow(_ c: CGContext) {
        let p = P(c: c)
        let s = scale
        // фон окна: тёмно-синий и картинка со ступенчатыми углами
        let bg = tex.get("bg", s, W, H) { cc in
            let q = P(c: cc)
            let inside = stepPath(5, 5, W - 10, H - 10, 6)
            cc.setFillColor(NAVY); cc.addPath(inside); cc.fillPath()
            cc.saveGState(); cc.addPath(inside); cc.clip()
            self.cover(q, Res.image("bg"), R(5, 5, W - 10, H - 10), 0.5, 0.5)
            cc.restoreGState()
        }
        p.image(bg, R(0, 0, W, H))

        // шапка: перетаскивание окна, свернуть, закрыть
        _ = hit("drag", R(5, 5, 1170, 54))
        let wmin = hit("w_min", R(1081, 15, 40, 34))
        let wclose = hit("w_close", R(1127, 15, 40, 34))
        p.fill(5, 5, 1170, 54, veil())
        p.image(tex.img("logo", s, 52, 52), R(25, 6, 52, 52))
        p.text("Cadance", b(30), EDGE_DIM, 89, 18.5)
        p.text("Cadance", b(30), WHITE, 87, 16.5)
        for (id, h, x) in [("w_min", wmin, CGFloat(1081)), ("w_close", wclose, CGFloat(1127))] {
            if h.hover { p.fill(x, 15, 40, 34, id == "w_close" ? hex(0xd63a48) : hex(0x1a3896)) }
            p.image(tex.img(id, s, 16, 16), R(x + 12, 24, 16, 16))
        }

        if screen == .main {
            drawMain(p)
        } else {
            drawAuth(p)
        }

        // рамка окна поверх всего (#app::after)
        let ring = tex.get("ring", s, W, H) { cc in
            let path = CGMutablePath()
            path.addPath(stepPath(0, 0, W, H, 6))
            path.addPath(stepPath(5, 5, W - 10, H - 10, 6))
            cc.saveGState()
            cc.addPath(path)
            cc.clip(using: .evenOdd)
            let a = 145 * CGFloat.pi / 180
            let (dx, dy) = (sin(a), -cos(a))
            let len = abs(W * dx) + abs(H * dy)
            cc.drawLinearGradient(gradient([(0, hex(0x427de0)), (0.56, hex(0x263f92)), (1, hex(0x4f87e4))]),
                                  start: CGPoint(x: W / 2 - dx * len / 2, y: H / 2 - dy * len / 2),
                                  end: CGPoint(x: W / 2 + dx * len / 2, y: H / 2 + dy * len / 2),
                                  options: [.drawsBeforeStartLocation, .drawsAfterEndLocation])
            cc.restoreGState()
        }
        p.image(ring, R(0, 0, W, H))
    }

    // ---------------------------------------------------------------- главная, профиль, настройки, режимы

    func drawMain(_ p: P) {
        let s = scale
        let busy = run.busy
        let trouble = run.trouble
        let pages = ["home", "profile", "settings"]
        let navIds = ["nav_home", "nav_profile", "nav_settings"]
        for i in 0..<3 { _ = hit(navIds[i], R(13, 73 + 110 * CGFloat(i), 90, 96)) }
        let home = page == "home"
        let stage = R(111, 61, 744, 590)
        if home {
            // герой — под кнопкой и строкой состояния
            homeHero.draw(p.c, HERO_RECT, clip: stage)
        }
        _ = hit("play", R(283, 539.4, 400, 85.6), home, !busy)
        let tr = trouble != nil && home
        let fix = tr && trouble?.action != "-"
        let tFix = hit("t_fix", R(227, 478, 250, 38), fix)
        let tReport = hit("t_report", R(fix ? 489 : 358, 478, 250, 38), tr)
        let tClose = hit("t_close", R(735, 366, 24, 24), tr)
        for i in 0..<3 { _ = hit(SRV[i], R(873, 126 + 172 * CGFloat(i), 286, 160), i < modes.count) }

        // ---- навигация
        p.fill(5, 59, 104, 600, veil())
        let names = ["Главная", "Профиль", "Настройки"]
        let ics = ["ic_home", "ic_profile", "ic_settings"]
        for i in 0..<3 {
            let id = navIds[i]
            let y = 73 + 110 * CGFloat(i)
            let a = an(id).0
            if a > 0 { p.image(tex.img("nav_on", s, 90, 96), R(13, y - 2, 90, 96), alpha: min(a, 1)) }
            p.image(tex.img(ics[i], s, 44, 44), R(36, y + 12, 44, 44))
            let on = pages[i] == page || hov(id)
            p.center(names[i], f(15), on ? WHITE : hex(0xc4d2f0), 13, 90, y + 64)
        }

        // ---- сцена
        for (x, y, w, h) in [(109, 59, 748, 2), (109, 651, 748, 2), (109, 61, 2, 590), (855, 61, 2, 590)] as [(CGFloat, CGFloat, CGFloat, CGFloat)] {
            p.fill(x, y, w, h, hex(0x366bcb))
        }
        p.c.saveGState()
        p.c.clip(to: stage)
        if home {
            drawHomeOverlay(p, trouble, [tFix, tReport, tClose], busy)
        } else {
            p.fill(111, 61, 744, 590, CGColor(gray: 0, alpha: 107.0 / 255))
            let panel = tex.get("panel:672x534", s, 672, 534) { cc in nine(cc, Res.image("panel"), 52, 26, R(0, 0, 672, 534)) }
            p.image(panel, R(147, 89, 672, 534))
            if page == "profile" { drawProfile(p, busy) } else { drawSettings(p, busy) }
        }
        p.c.restoreGState()
        p.fill(109, 653, 748, 6, veil())

        // ---- режимы
        p.fill(857, 59, 318, 600, veil())
        p.text("Режимы", b(30), WHITE, 873, 78)
        for (i, md) in modes.enumerated() {
            serverCard(p, md, md.id == chosen, 873, 126 + 172 * CGFloat(i), an(SRV[i]).0)
        }
    }

    func drawHomeOverlay(_ p: P, _ t: Trouble?, _ b3: [Hit], _ busy: Bool) {
        let st = run.status
        if let t = t {
            p.boxed(203, 358, 560, 172, 4, 3, hex(0xb07a3a), hex(0x060e32, 0.96))
            p.center(t.title, b(19), WARN, 203, 560, 376)
            var y: CGFloat = 406
            for l in wrap(t.text, f(14), 500) {
                p.center(l, f(14), TEXT, 203, 560, y)
                y += 20
            }
            let fix = t.action != "-"
            for i in 0..<2 {
                if i == 0 && !fix { continue }
                let h = b3[i]
                let x: CGFloat = (i == 0 || !fix) ? (i == 0 ? 227 : 358) : 489
                p.boxed(x, 478, 250, 38, 4, 2, h.hover ? ACCENT : hex(0x4575cc), h.hover ? hex(0x1d4089) : hex(0x152b66))
                let l = i == 1 ? "Собрать отчёт" : (t.action == "settings" ? "Открыть настройки" : "Проверить файлы")
                p.center(l, f(15), WHITE, x, 250, 478 + 10)
            }
            let col = b3[2].hover ? WHITE : hex(0x96ace2)
            for k in 0..<6 {
                let kk = CGFloat(k)
                p.fill(735 + 6 + kk * 2, 366 + 6 + kk * 2, 2, 2, col)
                p.fill(735 + 16 - kk * 2, 366 + 6 + kk * 2, 2, 2, col)
            }
        } else if !st.isEmpty {
            let warn = st.hasPrefix("Ошибка")
            p.boxed(203, 491, 560, 36, 4, 3, EDGE_DIM, hex(0x060e32, 0.92))
            let frac: CGFloat = busy && run.total > 0 ? min(CGFloat(run.done) / CGFloat(run.total), 1) : 0
            if frac > 0 { p.fill(208, 496, max(frac * 560 - 10, 0), 26, SEL) }
            let sh = ellipsis(st, f(15), 536)
            p.center(sh, f(15), warn ? WARN : TEXT, 203, 560, 509 - 7.5)
        }
        playButton(p, "play", R(283, 539.4, 400, 85.6), busy, 0.08)
    }

    /// Кнопка-картинка play.png: при наведении растёт и светлеет; надпись — пиксельными буквами.
    func playButton(_ p: P, _ id: String, _ r: CGRect, _ busy: Bool, _ grow: CGFloat) {
        let s = scale
        let (a, bb) = an(id)
        let k = busy ? 1 : 1 + grow * a
        let cc = CGPoint(x: r.midX, y: r.midY)
        let sr = CGRect(x: cc.x - r.width * k / 2, y: cc.y - r.height * k / 2, width: r.width * k, height: r.height * k)
        let (w, h) = (r.width, r.height)
        let key = "play:\(w)x\(h)"
        let base = tex.img("play", s, w, h)
        if busy {
            let dim = tex.get("\(key):busy", s, w, h) { c in P(c: c).image(filtered(base, 0.9, 0.45), R(0, 0, w, h)) }
            p.image(dim, sr)
        } else {
            p.image(base, sr)
            if bb > 0 {
                let br = tex.get("\(key):bright", s, w, h) { c in P(c: c).image(filtered(base, 1.06, 1), R(0, 0, w, h)) }
                p.image(br, sr, alpha: min(bb, 1))
            }
        }
        let shadow = hex(0x081442, 0.25)
        let (x, y) = (r.minX, r.minY)
        if id == "play" {
            if busy {
                p.center("Подготовка…", f(30), INK, x, w, y + (h - 2.16 - 30) / 2)
            } else {
                p.mcWord("ИГРАТЬ", 5, INK, shadow, x + 97.5, y + 23.3, k, cc)
            }
        } else if asking {
            p.center("Проверяем…", f(22), INK, x, w, y + (h - 2.16 - 22) / 2)
        } else if id == "r_go" && changing {
            p.mcWord("СОХРАНИТЬ", 3, INK, shadow, x + 57, y + 20.5, k, cc)
        } else if id == "a_go" {
            p.mcWord("ВОЙТИ", 4, INK, shadow, x + 82, y + 17.2, k, cc)
        } else {
            p.mcWord("ЗАРЕГИСТРИРОВАТЬСЯ", 2, INK, shadow, x + 25, y + 24.1, k, cc)
        }
    }

    /// Карточка режима: рамка-градиент, картинка (не выбранный — приглушённая), затемнение снизу, подпись, онлайн.
    func serverCard(_ p: P, _ md: Mode, _ on: Bool, _ x: CGFloat, _ y: CGFloat, _ a: CGFloat) {
        let s = scale
        let (w, h): (CGFloat, CGFloat) = (286, 160)
        let image = ["nebula", "outpost"].contains(md.image) ? md.image : "odyssey"
        let key = "card:\(image):\(on)"
        let make = { (c: CGContext) in
            let q = P(c: c)
            let (light, dark) = on ? (hex(0xddfaff), hex(0x54baff)) : (hex(0x649ded), hex(0x3453a0))
            q.linear(stepPath(0, 0, w, h, 5), 150, R(0, 0, w, h), [(0, light), (0.58, dark), (1, light)])
            let fs: CGFloat = 4
            let inner = stepPath(fs, fs, w - 2 * fs, h - 2 * fs, 5)
            let src = Res.image("servers/\(image)")
            let img = on ? src : filtered(src, 0.77, 0.62)
            c.saveGState(); c.addPath(inner); c.clip()
            self.cover(q, img, R(fs, fs, w - 2 * fs, h - 2 * fs), 0.5, 0.42)
            c.restoreGState()
            q.linear(inner, 180, R(fs, fs, w - 2 * fs, h - 2 * fs), [(0, hex(0x070d2c, 0.06)), (0.2, hex(0x070d2c, 0.06)), (1, hex(0x070d2c, 0.96))])
        }
        let base = tex.get(key, s, w, h, make)
        p.image(base, R(x, y, w, h))
        if a > 0 {
            let br = tex.get("\(key):bright", s, w, h) { c in P(c: c).image(filtered(base, 1.14, 1), R(0, 0, w, h)) }
            p.image(br, R(x, y, w, h), alpha: min(a, 1))
        }
        var size: CGFloat = 20
        while size > 14 && width(md.name, b(size)) > w - 30 { size -= 1 } // длинное имя — мельче, а не обрезать
        p.text(md.name, b(size), NAVY, x + 17, y + 92)
        p.text(md.name, b(size), WHITE, x + 15, y + 90)
        p.text(ellipsis(md.desc, f(13), w - 30), f(13), hex(0xc9d9fb), x + 15, y + 115)
        let up = md.online != nil
        p.fill(x + 15, y + 137, 8, 8, up ? hex(0x58d86a) : hex(0x6f7fae))
        let o = md.online.map { "В игре: \($0)" } ?? "Нет данных"
        p.text(o, f(13), up ? hex(0xbff3c8) : MUTED, x + 29, y + 134)
        let st = on ? "Выбрано" : "Выбрать"
        p.text(st, f(13), on ? hex(0x9ce7ff) : hex(0xbed6ff), x + w - 15 - width(st, f(13)), y + 134)
    }

    // ---- профиль

    func sm(_ p: P, _ id: String, _ r: CGRect, _ label: String, _ e: CGColor, _ fl: CGColor, _ fh: CGColor, _ on: Bool) {
        p.boxed(r.minX, r.minY, r.width, r.height, 2, 2, e, hov(id) && on ? fh : fl)
        p.text(label, f(14), TEXT, r.minX + 8, r.minY + 7)
    }

    func drawProfile(_ p: P, _ busy: Bool) {
        let s = scale
        let skinName = view.opt("skin"), capeName = view.opt("cape")
        let own = skinName != nil
        let (p1, p2): (CGFloat, CGFloat) = (354, 413 + (own ? 30 : 0))
        _ = hit("logout", R(421, 252, 174.7, 29))
        _ = hit("passwd", R(604, 252, 148, 29))
        func acts(_ top: CGFloat, _ own: Bool) -> (CGRect, CGRect?) {
            let (pick, clear, y): (CGFloat, CGFloat, CGFloat) = (90.7, 72, top + 15.5)
            if own { return (R(769 - clear - 6 - pick, y, pick, 29), R(769 - clear, y, clear, 29)) }
            return (R(769 - pick, y, pick, 29), nil)
        }
        let (skPick, skClear) = acts(p1, own)
        let (cpPick, cpClear) = acts(p2, capeName != nil)
        _ = hit("skin_pick", skPick, true, !busy)
        if let r = skClear { _ = hit("skin_clear", r, true, !busy) }
        _ = hit("cape_pick", cpPick, true, !busy)
        if let r = cpClear { _ = hit("cape_clear", r, true, !busy) }
        _ = hit("slim", R(421, 413, 348, 30), own, !busy)

        p.text("Профиль", b(30), WHITE, 181, 120)
        // витрина: рамка-градиент, свет на фоне, подставка
        let show = tex.get("showcase", s, 208, 423) { c in
            let q = P(c: c)
            let (w, h): (CGFloat, CGFloat) = (208, 423)
            q.linear(stepPath(0, 0, w, h, 4), 155, R(0, 0, w, h), [(0, hex(0x81c7ff)), (0.58, hex(0x2e50ba)), (1, hex(0x4276dc))])
            let inner = stepPath(3, 3, w - 6, h - 6, 4)
            q.linear(inner, 180, R(3, 3, w - 6, h - 6), [(0, hex(0x101f5c)), (1, hex(0x080f34))])
            q.radial(inner, R(3, 3, w - 6, h - 6), 0.5, 0.34, [(0, hex(0x2555b2)), (0.66, hex(0x2555b2, 0))])
            // подставка: трапеция сверху (20 точек), под ней — прямоугольник
            let (px, py, pw, ph): (CGFloat, CGFloat, CGFloat, CGFloat) = (16, 373, 176, 32)
            let ped = CGMutablePath()
            ped.addLines(between: [CGPoint(x: px + 18, y: py), CGPoint(x: px + pw - 18, y: py), CGPoint(x: px + pw, y: py + 20),
                                   CGPoint(x: px + pw, y: py + ph), CGPoint(x: px, y: py + ph), CGPoint(x: px, y: py + 20)])
            ped.closeSubpath()
            c.saveGState(); c.addPath(ped); c.clip()
            q.fill(px, py, pw, 2, hex(0x4a87e2))
            c.drawLinearGradient(gradient([(0, hex(0x1a3984)), (1, hex(0x111e50))]), start: CGPoint(x: 0, y: py + 2), end: CGPoint(x: 0, y: py + 24), options: [])
            q.fill(px, py + 24, pw, 8, hex(0x284b9c))
            c.restoreGState()
        }
        p.image(show, R(181, 170, 208, 423))
        profHero.draw(p.c, R(181, 182, 208, 377), clip: R(184, 173, 202, 417))

        // аккаунт
        p.boxed(405, 170, 380, 126, 4, 2, hex(0x304fa6), hex(0x101f52))
        p.text("Аккаунт", b(19), ACCENT, 421, 186)
        p.text("Ник", f(16), MUTED, 421, 222)
        let nick = session ?? settings.str("nick")
        p.text(ellipsis(nick, b(21), 300), b(21), WHITE, 463, 217)
        let (e1, f1, f1h) = (hex(0x435b9c), hex(0x132352), hex(0x263a75))
        sm(p, "logout", R(421, 252, 174.7, 29), "Выйти из аккаунта", e1, f1, f1h, true)
        sm(p, "passwd", R(604, 252, 148, 29), "Сменить пароль", e1, f1, f1h, true)

        // внешний вид
        let ah: CGFloat = 168 + (own ? 30 : 0)
        p.boxed(405, 308, 380, ah, 4, 2, hex(0x304fa6), hex(0x101f52))
        p.text("Внешний вид", b(19), ACCENT, 421, 324)
        let (e2, f2, f2h) = (EDGE_DIM, hex(0x142c78), hex(0x1e42aa))
        let rows: [(CGFloat, String, String?, String, CGRect, CGRect?, String, String)] = [
            (p1, "Скин", skinName, "Стандартный", skPick, skClear, "skin_pick", "skin_clear"),
            (p2, "Плащ", capeName, "Не выбран", cpPick, cpClear, "cape_pick", "cape_clear"),
        ]
        for (top, name, val, none, pick, clear, pid, cid) in rows {
            p.fill(421, top, 348, 1, hex(0x2c4488))
            p.text(name, f(16), TEXT, 421, top + 12)
            p.text(ellipsis(val ?? none, f(14), 249), f(14), val != nil ? OK : MUTED, 421, top + 33)
            sm(p, pid, pick, "Выбрать…", e2, f2, f2h, !busy)
            if let c = clear { sm(p, cid, c, "Убрать", e2, f2, f2h, !busy) }
        }
        if own {
            p.checkbox(425, 418, view.bool("slim"))
            p.text("Тонкие руки", f(14), hex(0xc9d9fb), 449, 417.5)
        }
        if !profMsg.isEmpty {
            var y = 308 + ah + 12
            for l in wrap(profMsg, f(13), 372) {
                p.text(l, f(13), profOk ? OK : WARN, 409, y)
                y += 13 * 1.0898
            }
        }
    }

    // ---- настройки

    func link(_ p: P, _ id: String, _ s: String, _ x: CGFloat, _ top: CGFloat, _ size: CGFloat) {
        let c = hov(id) ? WHITE : ACCENT
        let w = p.text(s, f(size), c, x, top)
        p.fill(x, (top + size * 0.888888 + 2).rounded(), w, 1, c)
    }

    func choice(_ p: P, _ id: String, _ r: CGRect, _ strong: String, _ small: String, _ on: Bool, _ en: Bool) {
        p.fill(r.minX, r.minY, r.width, r.height, on ? hex(0x183474) : hex(0x0c1742))
        let e = on ? hex(0x6faaff) : (hov(id) && en ? hex(0x547fd7) : hex(0x2c4488))
        p.c.setStrokeColor(e)
        p.c.setLineWidth(1)
        p.c.stroke(r.insetBy(dx: 0.5, dy: 0.5))
        p.radio(r.minX + 11, r.minY + 18, on)
        p.text(strong, b(16), TEXT, r.minX + 34, r.minY + 8)
        p.text(small, f(13), hex(0xb7c9f3), r.minX + 34, r.minY + 27)
    }

    func drawSettings(_ p: P, _ busy: Bool) {
        let adv = advanced
        let linkW = width(adv ? "Назад" : "Дополнительно", f(15))
        let adY: CGFloat = adv ? 352 : 588
        _ = hit("adv", R(181, adY, linkW, 20))
        let v = view
        if adv {
            _ = hit("zgc", R(197, 216, 264, 49), true, !busy)
            _ = hit("g1", R(197, 273, 264, 49), true, !busy)
            let gcAuto = settings.bool("gc_auto")
            let aw = width("Авто", f(15))
            _ = hit("gc_auto", R(461 - aw, 188, aw, 20), true, !busy && !gcAuto)
            p.text("Дополнительно", b(30), WHITE, 181, 120)
            p.boxed(181, 170, 296, 167, 4, 2, hex(0x304fa6), hex(0x101f52))
            p.text("Сборщик", b(19), ACCENT, 197, 186)
            if gcAuto { p.text("Авто", f(15), MUTED, 461 - aw, 188) } else { link(p, "gc_auto", "Авто", 461 - aw, 188, 15) }
            let isG1 = v.str("gc") == "g1"
            choice(p, "zgc", R(197, 216, 264, 49), "ZGC", "Ровнее", !isG1, !busy)
            choice(p, "g1", R(197, 273, 264, 49), "G1", "Выше средний FPS", isG1, !busy)
            // AOT-кэш классов Java (aot.rs): по умолчанию выключен; строится фоном после закрытия игры
            let hAot = hit("aot", R(489, 170, 296, 167), true, !busy)
            p.boxed(489, 170, 296, 167, 4, 2, hAot.hover && !busy ? hex(0x547fd7) : hex(0x304fa6), hex(0x101f52))
            p.text("Быстрая загрузка", b(19), ACCENT, 505, 186)
            p.checkbox(505, 224, settings.bool("aot_cache"))
            p.text("Кэш классов Java", b(16), TEXT, 528, 213)
            p.text(v.str("aot_text"), f(13), hex(0xb7c9f3), 528, 233)
            for (i, l) in ["Игра грузится быстрее.", "Первый раз — несколько минут", "фоном после закрытия игры."].enumerated() {
                p.text(l, f(13), MUTED, 505, 262 + CGFloat(i) * 17)
            }
            link(p, "adv", "Назад", 181, adY, 15)
            // журнал лаунчера — последние строки, прилипает к низу (колесо — вверх)
            let lines = logLines.suffix(40).flatMap { wrap($0, f(12), 596) }
            if !lines.isEmpty {
                let r = R(181, 466, 604, 128)
                let lh: CGFloat = 14
                let total = CGFloat(lines.count) * lh
                logScroll = min(logScroll, max(0, total - r.height))
                p.c.saveGState()
                p.c.clip(to: r)
                var y = r.maxY - total + logScroll
                for l in lines {
                    if y + lh >= r.minY && y <= r.maxY { p.text(l, f(12), MUTED, r.minX, y) }
                    y += lh
                }
                p.c.restoreGState()
            }
            return
        }
        _ = hit("ram", R(197, 216, 572, 24), true, !busy)
        let hAuto = hit("auto", R(181, 284, 604, 54), true, !busy)
        let hFolder = hit("folder", R(181, 350, 296, 46))
        let hRep = hit("repair", R(489, 350, 296, 46), true, !busy)
        let memAuto = settings.bool("mem_auto")
        let ax = 197 + width("Память", b(19)) + 14
        let aw = width("Авто", f(15))
        _ = hit("mem_auto", R(ax, 188, aw, 20), true, !busy && !memAuto)
        let mem = CGFloat(v.int("mem") ?? 4096)
        p.text("Настройки", b(30), WHITE, 181, 120)
        p.boxed(181, 170, 604, 102, 4, 2, hex(0x304fa6), hex(0x101f52))
        p.text("Память", b(19), ACCENT, 197, 186)
        if memAuto { p.text("Авто", f(15), MUTED, ax, 188) } else { link(p, "mem_auto", "Авто", ax, 188, 15) }
        let rv = "\(Int(mem)) МБ"
        p.text(rv, b(19), WHITE, 769 - width(rv, b(19)), 186)
        let k = (mem - 1024) / 7168
        // :disabled → filter: saturate(.5)
        let k5: CGFloat = busy ? 0.5 : 1
        let (c1, c2, th, ts) = (sat(0x72ccff, k5), sat(0x253f80, k5), sat(0xd3f3ff, k5), sat(0x68b7ef, k5))
        p.fill(197, 224, 572, 8, c2)
        p.fill(197, 224, 572 * k, 8, c1)
        let tx = (197 + k * (572 - 16)).rounded()
        p.fill(tx, 220, 16, 16, th)
        p.fill(tx, 233, 16, 3, ts)
        p.text("1 ГБ", f(13), MUTED, 197, 243)
        p.text("8 ГБ", f(13), MUTED, 769 - width("8 ГБ", f(13)), 243)

        p.boxed(181, 284, 604, 54, 4, 2, hAuto.hover && !busy ? hex(0x547fd7) : hex(0x304fa6), hex(0x101f52))
        p.checkbox(197, 304, settings.bool("auto"))
        p.text("Автонастройка качества", b(16), TEXT, 220, 293)
        p.text(v.str("auto_text"), f(13), hex(0xb7c9f3), 220, 313)
        for (h, x, en) in [(hFolder, CGFloat(181), true), (hRep, CGFloat(489), !busy)] {
            let hv = h.hover && en
            p.boxed(x, 350, 296, 46, 4, 2, hv ? ACCENT : hex(0x4575cc), hv ? hex(0x1d4089) : hex(0x152b66))
        }
        // значок папки
        let (ix, iy): (CGFloat, CGFloat) = (181 + 85, 350 + 15)
        p.fill(ix, iy, 8, 4, hex(0x88d9ff))
        p.fill(ix, iy + 4, 18, 2, hex(0x88d9ff))
        p.fill(ix, iy + 6, 20, 10, hex(0x5fb3f3))
        p.text("Папка игры", f(16), hex(0xe2efff), 181 + 115, 350 + 14.5)
        p.center("Проверить файлы", f(16), !busy ? hex(0xe2efff) : MUTED, 489, 296, 350 + 14.5)
        // эффекты: профиль пишется в game/honoka-perf.json, действует со следующего запуска игры
        let fx = v.str("effects")
        p.boxed(181, 408, 604, 168, 4, 2, hex(0x304fa6), hex(0x101f52))
        p.text("Эффекты", b(19), ACCENT, 197, 424)
        let note = "со следующего запуска игры"
        p.text(note, f(13), MUTED, 769 - width(note, f(13)), 428)
        let rows: [(String, String, String, String)] = [
            ("fx_orig", "orig", "Исходный", "Всё как задумано"),
            ("fx_bal", "bal", "Баланс", "Меньше частиц окружения"),
            ("fx_low", "low", "Слабый ПК", "Без погоды и мелких частиц"),
            ("fx_own", "own", "Свой", "Правка honoka-perf.json"),
        ]
        for (i, row) in rows.enumerated() {
            let r = R(197 + CGFloat(i % 2) * 290, 454 + CGFloat(i / 2) * 57, 282, 49)
            let en = !busy && row.1 != "own" && fx != row.1
            _ = hit(row.0, r, true, en)
            choice(p, row.0, r, row.2, row.3, fx == row.1, !busy && row.1 != "own")
        }
        link(p, "adv", "Дополнительно", 181, adY, 15)
        let hint = "Игра не запускается — нажми «Проверить файлы»"
        p.text(hint, f(13), MUTED, 785 - width(hint, f(13)), adY + 1)
    }

    // ---------------------------------------------------------------- вход и регистрация

    /// Панель формы с тенью drop-shadow(0 14px 28px rgba(2,5,23,.6)).
    func authPanel(_ p: P, _ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat) {
        let pad: CGFloat = 60
        let img = tex.get("panel-shadow:\(w)x\(h)", scale, w + 2 * pad, h + 2 * pad) { c in
            c.saveGState()
            // тень — вниз на 14 (в контексте точек y вниз, а смещение тени — в пространстве устройства, y вверх)
            c.setShadow(offset: CGSize(width: 0, height: -14 * self.scale), blur: 28 * self.scale, color: hex(0x020517, 0.6))
            c.beginTransparencyLayer(auxiliaryInfo: nil)
            nine(c, Res.image("panel"), 52, 26, R(pad, pad, w, h))
            c.endTransparencyLayer()
            c.restoreGState()
        }
        p.image(img, R(x - pad, y - pad, w + 2 * pad, h + 2 * pad))
    }

    /// Логотип с голубым свечением drop-shadow(0 0 14px rgba(58,128,255,.6)).
    func glowLogo(_ p: P, _ x: CGFloat, _ y: CGFloat, _ size: CGFloat) {
        let pad: CGFloat = 30
        let img = tex.get("logo-glow:\(size)", scale, size + 2 * pad, size + 2 * pad) { c in
            c.saveGState()
            c.setShadow(offset: .zero, blur: 14 * self.scale, color: hex(0x3a80ff, 0.6))
            P(c: c).image(Res.image("logo"), R(pad, pad, size, size))
            c.restoreGState()
        }
        p.image(img, R(x - pad, y - pad, size + 2 * pad, size + 2 * pad))
    }

    /// Рамка и заливка поля (сам текст — NSTextField поверх): в фокусе — голубая рамка и подсветка снаружи.
    func fieldBox(_ p: P, _ r: CGRect, _ fl: NSTextField, hint: String) {
        let foc = isFocused(fl)
        if foc {
            let c = hex(0x3a80ff, 0.22)
            p.fill(r.minX - 2, r.minY - 2, r.width + 4, 2, c)
            p.fill(r.minX - 2, r.maxY, r.width + 4, 2, c)
            p.fill(r.minX - 2, r.minY, 2, r.height, c)
            p.fill(r.maxX, r.minY, 2, r.height, c)
        }
        p.fill(r.minX, r.minY, r.width, r.height, hex(0x040a24, 0.86))
        let e = foc ? ACCENT : EDGE_DIM
        p.fill(r.minX, r.minY, r.width, 2, e)
        p.fill(r.minX, r.maxY - 2, r.width, 2, e)
        p.fill(r.minX, r.minY, 2, r.height, e)
        p.fill(r.maxX - 2, r.minY, 2, r.height, e)
        // бледная подсказка в пустом поле — на 2 точки правее текста, по середине высоты
        if !hint.isEmpty && fl.stringValue.isEmpty {
            p.text(hint, f(16), MUTED, r.minX + 16, r.minY + (r.height - 17) / 2)
        }
    }

    func drawAuth(_ p: P) {
        let s = scale
        let vig = tex.get("auth-bg", s, 1170, 600) { c in
            P(c: c).radial(CGPath(rect: R(0, 0, 1170, 600), transform: nil), R(0, 0, 1170, 600), 0.5, 0.43,
                           [(0, hex(0x0c2373, 0.12)), (1, hex(0x040922, 0.66))])
        }
        p.image(vig, R(5, 59, 1170, 600))
        if screen == .auth {
            let (y, d, h) = authGeom()
            let by = y.rounded()
            let fw = width("Забыть", f(14))
            _ = hit("a_forget", R(754 - fw, y + 239, fw, 18), aHint && !asking)
            _ = hit("a_go", R(440, y + 318 + d, 300, 64.2), true, !asking)
            _ = hit("a_register", R(563.7, y + 414.2 + d, 183.3, 19), true, !asking)
            authPanel(p, 384, by, 412, h.rounded())
            glowLogo(p, 557, by + 35, 66)
            p.center("Вход в Cadance", f(29), WHITE, 426, 328, by + 113)
            p.text("Ник", f(15), hex(0xc9d9fb), 426, by + 162)
            p.text("Пароль", f(15), hex(0xc9d9fb), 426, by + 240)
            if aHint && !asking { link(p, "a_forget", "Забыть", 754 - fw, by + 240, 14) }
            fieldBox(p, R(426, (y + 184).rounded(), 328, 42), aNick, hint: "")
            fieldBox(p, R(426, (y + 262).rounded(), 328, 42), aPass, hint: aHint ? "Пароль запомнен" : "")
            if !aMsg.isEmpty {
                var ty = by + 318
                for l in wrap(aMsg, f(13), 328) {
                    p.center(l, f(13), WARN, 426, 328, ty + (13 * 1.0898 - 13) / 2)
                    ty += 13 * 1.0898
                }
            }
            playButton(p, "a_go", R(440, y + 318 + d, 300, 64.2), asking, 0.06)
            p.fill(426, (by + 398.2 + d).rounded(), 328, 1, hex(0x8adeff, 0.24))
            p.text("Нет аккаунта?", f(14), hex(0xc9d9fb), 433, by + 416.2 + d)
            link(p, "a_register", "Зарегистрироваться!", 566.7, by + 416.2 + d, 14)
            return
        }
        let ch = changing
        let (y, d, h) = regGeom()
        let by = y.rounded()
        _ = hit("r_go", R(440, y + 309 + d, 300, 64.2), true, !asking)
        _ = hit("r_back", R(ch ? 564 : 647.7, y + 396.2 + d, 52.7, 19), true, !asking)
        authPanel(p, 370, by, 440, h.rounded())
        glowLogo(p, 413, by + 35, 52)
        p.text(ch ? "Сменить пароль" : "Создать аккаунт", f(29), WHITE, 477, by + 46)
        let ls = ch ? ["Старый пароль", "Новый пароль", "Повтори новый пароль"] : ["Ник", "Пароль", "Повтори пароль"]
        for (i, l) in ls.enumerated() { p.text(l, f(15), hex(0xc9d9fb), 412, by + 102 + 69 * CGFloat(i)) }
        let fr = { (i: CGFloat) in R(412, (y + 123 + 69 * i).rounded(), 356, 38) }
        fieldBox(p, fr(0), ch ? rOld as NSTextField : rNick as NSTextField, hint: "")
        fieldBox(p, fr(1), rPass, hint: "")
        fieldBox(p, fr(2), rRepeat, hint: "")
        if !rMsg.isEmpty {
            var ty = by + 309
            for l in wrap(rMsg, f(13), 356) {
                p.text(l, f(13), WARN, 412, ty + (13 * 1.0898 - 13) / 2)
                ty += 13 * 1.0898
            }
        }
        playButton(p, "r_go", R(440, y + 309 + d, 300, 64.2), asking, 0.06)
        p.fill(412, (by + 385.2 + d).rounded(), 356, 1, hex(0x8adeff, 0.24))
        if ch {
            let bw = width("Назад", f(14))
            link(p, "r_back", "Назад", 564 + (52.7 - bw) / 2, by + 398.2 + d, 14)
        } else {
            p.text("Уже есть аккаунт?", f(14), hex(0xc9d9fb), 479.7, by + 398.2 + d)
            link(p, "r_back", "Войти", 650.7, by + 398.2 + d, 14)
        }
    }
}
