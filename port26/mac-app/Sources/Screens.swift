// Кадр окна Cadance для Mac: большой фон, сверху логотип, вкладки «Главная»/«Новости» и кнопка «Настройки»,
// слева стеклянная колонка (профиль, избранное), ряд скруглённых карточек режимов, внизу синяя «Играть».
// Лёгкое для старых Mac (MacBook Pro 2013): без размытия и живых теней — панели просто полупрозрачные, тени — готовые
// картинки, фон с логотипом и картинки карточек готовятся один раз; окно перерисовывается только по событиям.
import AppKit

/// Кнопка «Играть»: компактная, по центру внизу.
let PLAY_RECT = R(482, 566, 216, 48)
/// Дорожка ползунка памяти в настройках.
let RAM = R(170, 230, 432, 6)
/// Область страниц справа от колонки.
private let PAGE = R(116, 96, 1036, 532)

struct AuthGeom {
    var card: CGRect
    var y0: CGFloat, d: CGFloat
    var nick: CGRect, pass: CGRect
}

struct RegGeom {
    var card: CGRect
    var y0: CGFloat, d: CGFloat
    var fields: [CGRect]
}

extension Canvas {
    // ---------------------------------------------------------------- геометрия форм (и для полей ввода)

    func msgLines(_ s: String, _ w: CGFloat) -> [String] {
        return s.isEmpty ? [] : wrap(s, f(13), w)
    }

    func authGeom() -> AuthGeom {
        let n = msgLines(aMsg, 336).count
        let d: CGFloat = n == 0 ? 0 : CGFloat(n) * 18 + 8
        let h = 432 + d
        let y0 = ((H - h) / 2).rounded()
        return AuthGeom(card: R(390, y0, 400, h), y0: y0, d: d, nick: R(422, y0 + 172, 336, 44), pass: R(422, y0 + 252, 336, 44))
    }

    func regGeom() -> RegGeom {
        let n = msgLines(rMsg, 356).count
        let d: CGFloat = n == 0 ? 0 : CGFloat(n) * 18 + 8
        let h = 492 + d
        let y0 = ((H - h) / 2).rounded()
        let fields = (0..<3).map { R(412, y0 + 150 + 74 * CGFloat($0), 356, 44) }
        return RegGeom(card: R(380, y0, 420, h), y0: y0, d: d, fields: fields)
    }

    // ---------------------------------------------------------------- фон и «стекло»

    /// Фон окна с затемнением сверху и снизу — одна готовая картинка (на главной — вместе с логотипом и «Cadance»,
    /// на входе — с общим затемнением). Готовится один раз на масштаб экрана.
    func bgImage(_ main: Bool) -> CGImage {
        return tex.get(main ? "bg:main" : "bg:auth", scale, W, H) { c in
            let p = P(c: c)
            p.cover(Res.image("bg"), R(0, 0, W, H))
            // сверху и снизу чуть темнее — надписи и кнопка читаются на любой картинке
            p.vertical(CGPath(rect: R(0, 0, W, H), transform: nil), R(0, 0, W, H),
                       [(0, black(0.5)), (0.16, black(0.22)), (0.3, black(0.04)), (0.66, black(0.04)), (1, black(0.45))])
            if main {
                p.shadowed { p.image(Res.image("logo"), R(28, 22, 40, 40)) }
                p.shadowed { p.mid("Cadance", b(24), WHITE, 78, 42) }
            } else {
                p.fill(0, 0, W, H, black(0.22))
            }
        }
    }

    /// Тень под скруглённым прямоугольником: готовая картинка (не считается каждый кадр).
    func softShadow(_ p: P, _ r: CGRect, _ rad: CGFloat, blur: CGFloat = 18, dy: CGFloat = 8, alpha: CGFloat = 0.35) {
        let (img, pad) = tex.shadow(r.width.rounded(), r.height.rounded(), rad, blur, alpha)
        p.image(img, R(r.minX - pad, r.minY - pad + dy, r.width.rounded() + 2 * pad, r.height.rounded() + 2 * pad))
    }

    /// Панель: простая полупрозрачная заливка tint и тонкая светлая кромка (без размытия фона), по желанию — тень.
    func glass(_ p: P, _ r: CGRect, _ rad: CGFloat, tint: CGColor, edge: CGColor = white(0.2), shadow: Bool = true) {
        if shadow { softShadow(p, r, rad) }
        p.fill(rounded(r, rad), tint)
        p.ring(r, rad, edge, 1)
    }

    /// Надпись с дешёвой тенью: тёмная копия на 1 точку ниже (вместо размытой тени каждый кадр).
    func shadowMid(_ p: P, _ s: String, _ font: CTFont, _ col: CGColor, _ x: CGFloat, _ midY: CGFloat) {
        p.mid(s, font, black(0.45), x, midY + 1.5)
        p.mid(s, font, col, x, midY)
    }

    /// Картинка режима, уже уменьшенная под карточку (цветная или серая) — готовится один раз.
    func cardImage(_ name: String, _ grey: Bool, _ r: CGRect) -> CGImage {
        let w = r.width, h = r.height
        return tex.get("cardimg:\(name):\(grey):\(w)x\(h)", scale, w, h) { c in
            let src = Res.image("servers/\(name)")
            P(c: c).cover(grey ? filtered(src, 0.8, 0) : src, R(0, 0, w, h), 0.5, 0.45)
        }
    }

    /// Тихая подложка раздела внутри страницы.
    func section(_ p: P, _ r: CGRect) {
        p.round(r, 14, white(0.055))
        p.ring(r, 14, white(0.09), 1)
    }

    func drawWindow(_ c: CGContext) {
        let p = P(c: c)
        p.image(bgImage(screen == .main), R(0, 0, W, H), smooth: false)
        if screen == .main {
            drawMain(p)
        } else {
            drawAuth(p)
        }
    }

    // ---------------------------------------------------------------- кнопки и ссылки

    /// Синяя кнопка (Играть, Войти): наведение — светлее, нажатие — темнее (сразу, без переходов).
    func blueButton(_ p: P, _ id: String, _ r: CGRect, _ label: String, _ font: CTFont, kern: CGFloat = 0, busy: Bool, rad: CGFloat = 16) {
        let (a, d) = an(id)
        softShadow(p, r, rad, blur: 10, dy: 5, alpha: 0.35)
        let col: CGColor = busy ? hex(0x5a6890) : (d > 0 ? hex(BLUE_LO) : (a > 0 ? hex(BLUE_HI) : hex(BLUE)))
        let path = rounded(r, rad)
        p.fill(path, col)
        p.vertical(path, r, [(0, white(0.2)), (0.55, white(0.02)), (1, white(0))])
        p.ring(r, rad, white(0.16), 1)
        p.center(label, font, white(busy ? 0.75 : 1), r, kern: kern)
    }

    /// Тихая кнопка (стекло): наведение — светлее.
    func softButton(_ p: P, _ id: String, _ r: CGRect, _ label: String, en: Bool = true, font: CTFont = md(14)) {
        let a = en ? an(id).0 : 0
        let d = en ? an(id).1 : 0
        p.round(r, min(12, r.height / 2), white(0.1 + 0.1 * a - 0.04 * d))
        p.ring(r, min(12, r.height / 2), white(0.16 + 0.12 * a), 1)
        p.center(label, font, en ? WHITE : white(0.45), r)
    }

    /// Ссылка (голубой текст; наведение — белый): x — левый край, midY — середина строки. Ответ — ширина.
    @discardableResult
    func link(_ p: P, _ id: String, _ s: String, _ x: CGFloat, _ midY: CGFloat, _ font: CTFont, en: Bool = true) -> CGFloat {
        let w = width(s, font)
        _ = hit(id, R(x - 4, midY - 12, w + 8, 24), true, en)
        let col = !en ? DIM : mix(0x8fc3ff, 0xffffff, an(id).0)
        p.mid(s, font, col, x, midY)
        return w
    }

    /// Пометка «Авто»: включено — синяя плашка, иначе — кнопка-ссылка, включающая авто.
    func chip(_ p: P, _ id: String, _ x: CGFloat, _ midY: CGFloat, _ on: Bool, en: Bool) {
        let fnt = md(12)
        let w = width("Авто", fnt) + 18
        let r = R(x, midY - 11, w, 22)
        if on {
            p.round(r, 11, hex(0x3d7cf0, 0.35))
            p.center("Авто", fnt, hex(0xcfe0ff), r)
        } else {
            _ = hit(id, r, true, en)
            let a = an(id).0
            p.ring(r, 11, white(0.25 + 0.3 * a), 1)
            p.center("Авто", fnt, en ? mix(0xb4bdd8, 0xffffff, a) : DIM, r)
        }
    }

    // ---------------------------------------------------------------- главная часть

    func drawMain(_ p: P) {
        drawTop(p)
        drawSide(p)
        switch page {
        case "profile":
            glass(p, PAGE, 22, tint: hex(0x0c1130, 0.88))
            drawProfile(p, run.busy)
        case "settings":
            // обычные настройки короче страницы — панель по содержимому, «Дополнительно» (журнал) — во всю высоту
            let pr = advanced ? PAGE : R(PAGE.minX, PAGE.minY, PAGE.width, 380)
            glass(p, pr, 22, tint: hex(0x0c1130, 0.88))
            drawSettings(p, run.busy)
        case "news":
            drawNews(p)
            drawPlay(p)
        default:
            drawHome(p)
            drawPlay(p)
        }
    }

    /// Шапка: логотип, вкладки по центру, «Настройки» справа.
    func drawTop(_ p: P) {
        // логотип и «Cadance» уже нарисованы в готовом фоне (bgImage)
        let tf = b(28)
        let tabs: [(String, String, String)] = [("tab_home", "Главная", "home"), ("tab_news", "Новости", "news")]
        let gap: CGFloat = 36
        let total = tabs.map { width($0.1, tf) }.reduce(0, +) + gap * CGFloat(tabs.count - 1)
        var x = (W / 2 - total / 2).rounded()
        // Тёмная стеклянная подложка под вкладками: на светлых облаках фона неактивная вкладка иначе почти не видна.
        glass(p, R(x - 26, 16, total + 52, 52), 26, tint: hex(0x0c1130, 0.74), edge: white(0.18), shadow: false)
        for (id, label, pg) in tabs {
            let w = width(label, tf)
            _ = hit(id, R(x - 10, 20, w + 20, 44))
            let on = page == pg
            let col = on ? WHITE : white(0.62 + 0.3 * an(id).0)
            shadowMid(p, label, tf, col, x, 42)
            x += w + gap
        }

        let sf = sb(14)
        let sw = (width("Настройки", sf) + 40).rounded()
        let sr = R(1152 - sw, 25, sw, 34)
        _ = hit("top_settings", sr)
        let a = an("top_settings").0
        if page == "settings" {
            p.round(sr, 17, white(0.92))
            p.center("Настройки", sf, hex(0x131a3c), sr)
        } else {
            glass(p, sr, 17, tint: a > 0 ? hex(0x2a3466, 0.8) : hex(0x0c1130, 0.74), edge: white(0.3 + 0.2 * a), shadow: false)
            p.center("Настройки", sf, WHITE, sr)
        }
    }

    /// Колонка слева: профиль и избранное.
    func drawSide(_ p: P) {
        let r = R(28, 96, 64, 532)
        glass(p, r, 32, tint: hex(0x0c1130, 0.76), edge: white(0.2))
        let items: [(String, CGFloat, Bool)] = [("side_profile", 140, page == "profile"), ("side_fav", 196, favOnly)]
        for (id, cy, on) in items {
            let cx: CGFloat = 60
            let br = R(cx - 22, cy - 22, 44, 44)
            _ = hit(id, br)
            let a = an(id).0
            if on || a > 0 {
                p.c.setFillColor(white(on ? 0.26 : 0.14 * a))
                p.c.fillEllipse(in: br)
            }
            let col = white(on ? 1 : 0.86 + 0.14 * a)
            if id == "side_profile" {
                p.c.setFillColor(col)
                p.c.fillEllipse(in: R(cx - 6.5, cy - 12, 13, 13))
                p.c.saveGState()
                p.c.clip(to: R(cx - 13, cy + 3, 26, 10))
                p.fill(rounded(R(cx - 11, cy + 3, 22, 20), 10), col)
                p.c.restoreGState()
            } else {
                p.fill(starPath(CGPoint(x: cx, y: cy + 0.5), 12), col)
            }
        }
    }

    // ---------------------------------------------------------------- главная: карточки режимов

    func drawHome(_ p: P) {
        let list = shownModes()
        let x0 = PAGE.minX, top = PAGE.minY, full = PAGE.width
        let gap: CGFloat = 22, ch: CGFloat = 200
        if list.isEmpty {
            let r = R(x0, top, full, ch)
            glass(p, r, 18, tint: hex(0x0c1130, 0.7))
            let t = favOnly ? "Отметь режим звёздочкой — он появится здесь" : "Загружаем режимы…"
            p.center(t, md(16), MUTED, r)
            return
        }
        let n = CGFloat(max(list.count, 3))
        let cw = ((full - gap * (n - 1)) / n).rounded(.down)
        for (i, mode) in list.enumerated() {
            let r = R(x0 + CGFloat(i) * (cw + gap), top, cw, ch)
            modeCard(p, mode, i, r, mode.id == chosen, favs.contains(mode.id))
        }
    }

    func modeCard(_ p: P, _ mode: Mode, _ i: Int, _ r0: CGRect, _ on: Bool, _ fav: Bool) {
        let s = scale
        let id = "srv\(i)"
        _ = hit(id, r0)
        let a = an(id).0
        let r = r0
        let rad: CGFloat = 16
        let imgH = (r.height * 0.64).rounded()
        softShadow(p, r, rad, blur: 12, dy: 6, alpha: 0.4)
        let name = ["nebula", "outpost"].contains(mode.image) ? mode.image : "odyssey"
        let imgR = R(r.minX, r.minY, r.width, imgH)
        p.c.saveGState()
        p.c.addPath(rounded(r, rad))
        p.c.clip()
        // наведение — сразу цветная картинка (без плавного перехода)
        p.image(cardImage(name, !(on || a > 0), imgR), imgR, smooth: false)
        p.vertical(CGPath(rect: imgR, transform: nil), imgR, [(0, black(0.28)), (0.45, black(0)), (1, black(0.12))])
        p.fill(r.minX, r.minY + imgH, r.width, r.height - imgH, hex(0x151829, 0.97))
        p.c.restoreGState()
        if on {
            p.ring(r, rad, WHITE, 2.5)
        } else {
            p.ring(r, rad, white(0.14 + 0.22 * a), 1)
        }
        // значок режима и звёздочка «в избранное»
        p.image(tex.img("logo", s, 30, 30), R(r.minX + 12, r.minY + 11, 30, 30))
        let fid = "fav\(i)"
        let sc = CGPoint(x: r.maxX - 24, y: r.minY + 25)
        _ = hit(fid, R(sc.x - 16, sc.y - 16, 32, 32))
        let fa = an(fid).0
        let star = starPath(sc, 11)
        if fav {
            p.fill(star, hex(0xffd75e))
        } else {
            p.fill(star, white(0.12 + 0.2 * fa))
            p.c.setLineJoin(.round)
            p.stroke(star, white(0.8 + 0.2 * fa), 1.5)
        }
        // имя и онлайн
        var size: CGFloat = 17
        while size > 13 && width(mode.name, sb(size)) > r.width - 32 { size -= 1 } // длинное имя — мельче, а не обрезать
        let nf = sb(size)
        let ny = r.minY + imgH + 14
        p.text(ellipsis(mode.name, nf, r.width - 32), nf, WHITE, r.minX + 16, ny)
        let oy = ny + size + 14
        let up = mode.online != nil
        p.c.setFillColor(up ? hex(0x5bd96f) : hex(0x6f7896))
        p.c.fillEllipse(in: R(r.minX + 16, oy - 3.5, 7, 7))
        let o = mode.online.map { "В игре: \($0)" } ?? "Нет данных"
        p.mid(o, f(13), up ? hex(0xc9cfe2) : DIM, r.minX + 30, oy)
    }

    // ---------------------------------------------------------------- «Играть», строка состояния, карточка ошибки

    func drawPlay(_ p: P) {
        let busy = run.busy
        if let t = run.trouble {
            troubleCard(p, t)
        } else if !run.status.isEmpty {
            let r = R(390, 514, 400, 32)
            glass(p, r, 16, tint: black(0.55), shadow: false)
            let frac: CGFloat = busy && run.total > 0 ? min(CGFloat(run.done) / CGFloat(run.total), 1) : 0
            if frac > 0 {
                p.c.saveGState()
                p.c.addPath(rounded(r, 16)); p.c.clip()
                p.fill(r.minX, r.minY, r.width * frac, r.height, hex(0x3d7cf0, 0.8))
                p.c.restoreGState()
            }
            let warn = run.status.hasPrefix("Ошибка")
            let sf = md(13)
            p.center(ellipsis(run.status, sf, r.width - 32), sf, warn ? WARN : TEXT, r)
        }
        _ = hit("play", PLAY_RECT, true, !busy)
        blueButton(p, "play", PLAY_RECT, busy ? "Подготовка…" : "ИГРАТЬ", b(busy ? 16 : 19), kern: busy ? 0 : 1.5, busy: busy, rad: 24)
    }

    func troubleCard(_ p: P, _ t: Trouble) {
        let tw: CGFloat = 540
        let lines = wrap(t.text, f(14), tw - 64)
        let h: CGFloat = 26 + 24 + 12 + CGFloat(lines.count) * 20 + 22 + 40 + 24
        let r = R(W / 2 - tw / 2, 548 - h, tw, h)
        glass(p, r, 20, tint: hex(0x10142c, 0.92))
        p.centerTop(t.title, sb(18), WARN, r.minX, r.width, r.minY + 26)
        var y = r.minY + 62
        for l in lines {
            p.centerTop(l, f(14), TEXT, r.minX, r.width, y)
            y += 20
        }
        let fix = t.action != "-"
        let bw: CGFloat = 220, by = r.maxY - 24 - 40
        var bx = fix ? r.midX - bw - 6 : r.midX - bw / 2
        if fix {
            let fr = R(bx, by, bw, 40)
            _ = hit("t_fix", fr)
            blueButton(p, "t_fix", fr, t.action == "settings" ? "Открыть настройки" : "Проверить файлы", sb(14), busy: false, rad: 12)
            bx += bw + 12
        }
        let rr = R(bx, by, bw, 40)
        _ = hit("t_report", rr)
        softButton(p, "t_report", rr, "Собрать отчёт")
        // крестик
        let cr = R(r.maxX - 40, r.minY + 14, 26, 26)
        _ = hit("t_close", cr)
        let ca = an("t_close").0
        if ca > 0 { p.c.setFillColor(white(0.12 * ca)); p.c.fillEllipse(in: cr) }
        p.c.setStrokeColor(white(0.6 + 0.4 * ca)); p.c.setLineWidth(1.8); p.c.setLineCap(.round)
        p.c.move(to: CGPoint(x: cr.midX - 5, y: cr.midY - 5)); p.c.addLine(to: CGPoint(x: cr.midX + 5, y: cr.midY + 5))
        p.c.move(to: CGPoint(x: cr.midX + 5, y: cr.midY - 5)); p.c.addLine(to: CGPoint(x: cr.midX - 5, y: cr.midY + 5))
        p.c.strokePath()
    }

    // ---------------------------------------------------------------- новости

    func drawNews(_ p: P) {
        drawNewsFeed(p)
        return
        let r = R(PAGE.minX, PAGE.minY, PAGE.width, 380)
        glass(p, r, 22, tint: hex(0x0c1130, 0.75))
        p.text("Новости", b(22), WHITE, r.minX + 28, r.minY + 24)
        p.center("Новостей пока нет", sb(18), TEXT, R(r.minX, r.minY + 160, r.width, 28))
        p.center("Здесь появятся обновления Cadance и режимов", f(14), MUTED, R(r.minX, r.minY + 194, r.width, 22))
    }

    // ---------------------------------------------------------------- профиль

    func drawProfile(_ p: P, _ busy: Bool) {
        let skinName = view.opt("skin"), capeName = view.opt("cape")
        let own = skinName != nil
        p.text("Профиль", b(26), WHITE, 148, 116)

        // скин: плоско, спереди
        let sr = R(148, 172, 260, 424)
        p.vertical(rounded(sr, 18), sr, [(0, hex(0x3a5bd0, 0.42)), (1, hex(0x0a0f2c, 0.5))])
        p.ring(sr, 18, white(0.12), 1)
        skin.slim = view.bool("slim")
        skin.draw(p, R(sr.minX + 30, sr.minY + 36, sr.width - 60, sr.height - 72))

        // аккаунт
        let ar = R(432, 172, 688, 132)
        section(p, ar)
        p.text("Аккаунт", md(13), MUTED, 452, 188)
        let nick = session ?? settings.str("nick")
        p.text(ellipsis(nick.isEmpty ? "—" : nick, b(24), 640), b(24), WHITE, 452, 208)
        var bx: CGFloat = 452
        for (id, label) in [("logout", "Выйти из аккаунта"), ("passwd", "Сменить пароль")] {
            let w = (width(label, md(14)) + 32).rounded()
            let r = R(bx, 254, w, 32)
            _ = hit(id, r)
            softButton(p, id, r, label)
            bx += w + 10
        }

        // внешний вид
        let ah: CGFloat = 172 + (own ? 44 : 0)
        let vr = R(432, 320, 688, ah)
        section(p, vr)
        p.text("Внешний вид", md(13), MUTED, 452, 336)
        let rows: [(String, String?, String, String, String)] = [
            ("Скин", skinName, "Стандартный", "skin_pick", "skin_clear"),
            ("Плащ", capeName, "Не выбран", "cape_pick", "cape_clear"),
        ]
        for (i, row) in rows.enumerated() {
            let top = 364 + 64 * CGFloat(i)
            if i > 0 { p.fill(452, top - 12, 648, 1, white(0.08)) }
            p.text(row.0, sb(15), TEXT, 452, top)
            p.text(ellipsis(row.1 ?? row.2, f(13), 420), f(13), row.1 != nil ? OK : MUTED, 452, top + 22)
            var rx: CGFloat = 1100
            if row.1 != nil {
                let w = (width("Убрать", md(14)) + 32).rounded()
                let r = R(rx - w, top + 2, w, 32)
                _ = hit(row.4, r, true, !busy)
                softButton(p, row.4, r, "Убрать", en: !busy)
                rx -= w + 10
            }
            let w = (width("Выбрать…", md(14)) + 32).rounded()
            let r = R(rx - w, top + 2, w, 32)
            _ = hit(row.3, r, true, !busy)
            softButton(p, row.3, r, "Выбрать…", en: !busy)
        }
        if own {
            let top: CGFloat = 364 + 128
            p.fill(452, top - 12, 648, 1, white(0.08))
            _ = hit("slim", R(448, top - 4, 220, 28), true, !busy)
            p.checkbox(452, top + 1, view.bool("slim"))
            p.mid("Тонкие руки", f(14), mix(0xdfe5f5, 0xffffff, an("slim").0), 480, top + 10)
        }
        if !profMsg.isEmpty {
            var y = vr.maxY + 14
            for l in wrap(profMsg, f(13), 688) {
                p.text(l, f(13), profOk ? OK : WARN, 436, y)
                y += 18
            }
        }
    }

    // ---------------------------------------------------------------- настройки

    func choice(_ p: P, _ id: String, _ r: CGRect, _ strong: String, _ small: String, _ on: Bool, _ en: Bool) {
        _ = hit(id, r, true, en && !on)
        let a = en ? an(id).0 : 0
        p.round(r, 11, on ? hex(0x3d7cf0, 0.24) : white(0.04 + 0.06 * a))
        p.ring(r, 11, on ? hex(0x6aa6ff, 0.9) : white(0.09 + 0.1 * a), 1)
        p.radio(r.minX + 22, r.midY, on)
        p.mid(strong, sb(14), en || on ? TEXT : DIM, r.minX + 42, r.midY)
        let sf = f(12)
        p.mid(small, sf, MUTED, r.maxX - 16 - width(small, sf), r.midY)
    }

    func drawSettings(_ p: P, _ busy: Bool) {
        let adv = advanced
        let v = view
        p.text(adv ? "Дополнительно" : "Настройки", b(26), WHITE, 148, 116)
        let ll = adv ? "‹ Назад" : "Дополнительно ›"
        link(p, "adv", ll, 1120 - width(ll, md(14)), 132, md(14))
        if adv {
            drawAdvanced(p, busy, v)
            return
        }

        // память
        let mr = R(148, 172, 476, 112)
        section(p, mr)
        p.text("Память", sb(16), TEXT, 168, 188)
        let memAuto = settings.bool("mem_auto")
        chip(p, "mem_auto", 168 + width("Память", sb(16)) + 12, 198, memAuto, en: !busy)
        let mem = CGFloat(v.int("mem") ?? 4096)
        let rv = "\(Int(mem)) МБ"
        p.text(rv, sb(16), WHITE, 604 - width(rv, sb(16)), 188)
        _ = hit("ram", R(RAM.minX - 12, RAM.midY - 14, RAM.width + 24, 28), true, !busy)
        let k = max(0, min(1, (mem - 1024) / 7168))
        let al: CGFloat = busy ? 0.5 : 1
        p.round(RAM, 3, white(0.16))
        p.round(R(RAM.minX, RAM.minY, max(6, RAM.width * k), RAM.height), 3, hex(0x3d7cf0, al))
        let tx = RAM.minX + RAM.width * k
        // бегунок без живой тени: тонкое тёмное кольцо
        p.c.setFillColor(white(busy ? 0.6 : 1))
        p.c.fillEllipse(in: R(tx - 10, RAM.midY - 10, 20, 20))
        p.c.setStrokeColor(black(0.3)); p.c.setLineWidth(1)
        p.c.strokeEllipse(in: R(tx - 9.5, RAM.midY - 9.5, 19, 19))
        p.text("1 ГБ", f(12), DIM, RAM.minX, 252)
        p.text("8 ГБ", f(12), DIM, RAM.maxX - width("8 ГБ", f(12)), 252)

        // автонастройка
        let qr = R(148, 300, 476, 66)
        _ = hit("auto", qr, true, !busy)
        section(p, qr)
        if an("auto").0 > 0 { p.ring(qr, 14, white(0.12 * an("auto").0), 1) }
        p.text("Автонастройка качества", sb(15), TEXT, 168, 312)
        p.text(ellipsis(v.str("auto_text"), f(12), 380), f(12), MUTED, 168, 334)
        p.toggle(566, 322, settings.bool("auto"), !busy)

        // папка и проверка
        let fr = R(148, 382, 232, 44), rr = R(392, 382, 232, 44)
        _ = hit("folder", fr)
        _ = hit("repair", rr, true, !busy)
        softButton(p, "folder", fr, "Папка игры")
        softButton(p, "repair", rr, "Проверить файлы", en: !busy)
        p.text("Игра не запускается — нажми «Проверить файлы»", f(12), DIM, 148, 440)

        // эффекты
        let er = R(648, 172, 472, 254)
        section(p, er)
        p.text("Эффекты", sb(16), TEXT, 668, 188)
        let note = "со следующего запуска игры"
        p.text(note, f(12), DIM, 1100 - width(note, f(12)), 191)
        let fx = v.str("effects")
        let rows: [(String, String, String, String)] = [
            ("fx_orig", "orig", "Исходный", "Всё как задумано"),
            ("fx_bal", "bal", "Баланс", "Меньше частиц окружения"),
            ("fx_low", "low", "Слабый ПК", "Без погоды и мелких частиц"),
            ("fx_own", "own", "Свой", "Правка honoka-perf.json"),
        ]
        for (i, row) in rows.enumerated() {
            let r = R(664, 216 + CGFloat(i) * 50, 440, 44)
            choice(p, row.0, r, row.2, row.3, fx == row.1, !busy && row.1 != "own")
        }
    }

    func drawAdvanced(_ p: P, _ busy: Bool, _ v: J) {
        // сборщик мусора Java
        let gr = R(148, 172, 476, 170)
        section(p, gr)
        p.text("Сборщик", sb(16), TEXT, 168, 188)
        let gcAuto = settings.bool("gc_auto")
        chip(p, "gc_auto", 168 + width("Сборщик", sb(16)) + 12, 198, gcAuto, en: !busy)
        let isG1 = v.str("gc") == "g1"
        choice(p, "zgc", R(168, 222, 436, 44), "ZGC", "Ровнее", !isG1, !busy)
        choice(p, "g1", R(168, 276, 436, 44), "G1", "Выше средний FPS", isG1, !busy)

        // AOT-кэш классов Java (aot.rs): по умолчанию выключен; строится фоном после закрытия игры
        let ar = R(648, 172, 472, 170)
        _ = hit("aot", ar, true, !busy)
        section(p, ar)
        if an("aot").0 > 0 { p.ring(ar, 14, white(0.12 * an("aot").0), 1) }
        p.text("Быстрая загрузка", sb(16), TEXT, 668, 188)
        p.toggle(1062, 186, settings.bool("aot_cache"), !busy)
        p.text("Кэш классов Java", sb(14), TEXT, 668, 222)
        p.text(ellipsis(v.str("aot_text"), f(12), 432), f(12), MUTED, 668, 244)
        var y: CGFloat = 274
        for l in wrap("Игра грузится быстрее. Первый раз — несколько минут фоном после закрытия игры.", f(12), 432) {
            p.text(l, f(12), DIM, 668, y)
            y += 17
        }

        // журнал лаунчера — последние строки, прилипает к низу (колесо — вверх)
        let lr = R(148, 358, 972, 246)
        section(p, lr)
        p.text("Журнал лаунчера", sb(15), TEXT, 168, 372)
        let fnt = mono(11)
        let box = R(168, 400, 932, 190)
        let lines = logLines.suffix(60).flatMap { wrap($0, fnt, box.width) }
        if lines.isEmpty {
            p.text("Пока пусто", f(12), DIM, box.minX, box.minY)
            return
        }
        let lh: CGFloat = 15
        let total = CGFloat(lines.count) * lh
        logScroll = min(logScroll, max(0, total - box.height))
        p.c.saveGState()
        p.c.clip(to: box)
        // только целые строки: снизу вверх от последней видимой
        let fit = Int(box.height / lh)
        let skip = Int((logScroll / lh).rounded())
        let end = max(0, lines.count - skip)
        let start = max(0, end - fit)
        var ly = box.minY
        for l in lines[start..<end] {
            p.text(l, fnt, hex(0xc3cbe4), box.minX, ly)
            ly += lh
        }
        p.c.restoreGState()
    }

    // ---------------------------------------------------------------- вход и регистрация

    /// Рамка и заливка поля (сам текст — NSTextField поверх): в фокусе — голубая кромка и мягкое кольцо.
    func fieldBox(_ p: P, _ r: CGRect, _ fl: NSTextField, hint: String) {
        let foc = isFocused(fl)
        if foc { p.stroke(rounded(r.insetBy(dx: -2.5, dy: -2.5), 14.5), hex(0x5b9bff, 0.35), 3) }
        p.round(r, 12, black(0.3))
        p.ring(r, 12, foc ? hex(0x6aa6ff) : white(0.16), foc ? 1.5 : 1)
        if !hint.isEmpty && fl.stringValue.isEmpty {
            p.mid(hint, f(15), DIM, r.minX + 16, r.midY)
        }
    }

    func drawAuth(_ p: P) {
        let s = scale
        if screen == .auth {
            let g = authGeom()
            let (card, y0, d) = (g.card, g.y0, g.d)
            glass(p, card, 24, tint: hex(0x0c1130, 0.84), edge: white(0.18))
            p.image(tex.img("logo", s, 56, 56), R(card.midX - 28, y0 + 28, 56, 56))
            p.centerTop("Вход в Cadance", b(24), WHITE, card.minX, card.width, y0 + 98)
            p.text("Ник", md(13), MUTED, 422, y0 + 150)
            p.text("Пароль", md(13), MUTED, 422, y0 + 230)
            if aHint && !asking {
                let fw = width("Забыть", md(13))
                link(p, "a_forget", "Забыть", 758 - fw, y0 + 238, md(13))
            }
            fieldBox(p, g.nick, aNick, hint: "")
            fieldBox(p, g.pass, aPass, hint: aHint ? "Пароль запомнен" : "")
            var ty = y0 + 308
            for l in msgLines(aMsg, 336) {
                p.centerTop(l, f(13), WARN, 422, 336, ty)
                ty += 18
            }
            let br = R(422, y0 + 312 + d, 336, 48)
            _ = hit("a_go", br, true, !asking)
            blueButton(p, "a_go", br, asking ? "Проверяем…" : "Войти", sb(17), busy: asking, rad: 12)
            p.fill(422, y0 + 380 + d, 336, 1, white(0.12))
            footer(p, "Нет аккаунта?", "Зарегистрироваться", "a_register", card, y0 + 404 + d)
            return
        }
        let ch = changing
        let g = regGeom()
        let (card, y0, d) = (g.card, g.y0, g.d)
        glass(p, card, 24, tint: hex(0x0c1130, 0.84), edge: white(0.18))
        p.image(tex.img("logo", s, 48, 48), R(card.midX - 24, y0 + 26, 48, 48))
        p.centerTop(ch ? "Сменить пароль" : "Создать аккаунт", b(22), WHITE, card.minX, card.width, y0 + 86)
        let ls = ch ? ["Старый пароль", "Новый пароль", "Повтори новый пароль"] : ["Ник", "Пароль", "Повтори пароль"]
        for (i, l) in ls.enumerated() { p.text(l, md(13), MUTED, 412, y0 + 128 + 74 * CGFloat(i)) }
        fieldBox(p, g.fields[0], ch ? rOld as NSTextField : rNick as NSTextField, hint: "")
        fieldBox(p, g.fields[1], rPass, hint: "")
        fieldBox(p, g.fields[2], rRepeat, hint: "")
        var ty = y0 + 358
        for l in msgLines(rMsg, 356) {
            p.centerTop(l, f(13), WARN, 412, 356, ty)
            ty += 18
        }
        let br = R(412, y0 + 362 + d, 356, 48)
        _ = hit("r_go", br, true, !asking)
        blueButton(p, "r_go", br, asking ? "Проверяем…" : (ch ? "Сохранить" : "Зарегистрироваться"), sb(17), busy: asking, rad: 12)
        p.fill(412, y0 + 430 + d, 356, 1, white(0.12))
        if ch {
            let fw = width("Назад", sb(14))
            link(p, "r_back", "Назад", card.midX - fw / 2, y0 + 460 + d, sb(14), en: !asking)
        } else {
            footer(p, "Уже есть аккаунт?", "Войти", "r_back", card, y0 + 460 + d)
        }
    }

    /// «Вопрос? Ссылка» по центру карточки.
    func footer(_ p: P, _ q: String, _ l: String, _ id: String, _ card: CGRect, _ midY: CGFloat) {
        let qf = f(14), lf = sb(14)
        let tw = width(q, qf) + 6 + width(l, lf)
        let x = card.midX - tw / 2
        p.mid(q, qf, MUTED, x, midY)
        link(p, id, l, x + width(q, qf) + 6, midY, lf, en: !asking)
    }
}
