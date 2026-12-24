// Оформление Cadance — перенос port26/launcher26/src/ui/look.rs (цвета, Monocraft, картинки, ступенчатые углы,
// панель «девятью кусками», градиенты, тени, пиксельные буквы) на Core Graphics. Координаты — точки окна 1180×664
// (как пиксели CSS у Windows), вид перевёрнут (y вниз), на Retina всё рисуется в удвоенном разрешении само.
import AppKit
import CoreText
import ImageIO

let W: CGFloat = 1180
let H: CGFloat = 664

// ---------------------------------------------------------------- цвета (look.rs)

let srgb = CGColorSpace(name: CGColorSpace.sRGB)!

func hex(_ c: UInt32, _ a: CGFloat = 1) -> CGColor {
    let r = CGFloat((c >> 16) & 255) / 255, g = CGFloat((c >> 8) & 255) / 255, b = CGFloat(c & 255) / 255
    return CGColor(colorSpace: srgb, components: [r, g, b, a])!
}

let NAVY = hex(0x070d2c)
let EDGE = hex(0x3a80ff)
let EDGE_DIM = hex(0x1c3a96)
let SEL = hex(0x1848e2)
let ACCENT = hex(0x8adeff)
let INK = hex(0x081442)
let TEXT = hex(0xe2ecff)
let MUTED = hex(0x96ace2)
let WARN = hex(0xffc478)
let OK = hex(0x90ee90)
let WHITE = hex(0xffffff)
func veil() -> CGColor { return hex(0x070d2c, 0.93) }

/// Цвет rgb после CSS saturate(s) (look.rs sat): кнопки и ползунок в выключенном виде.
func sat(_ rgb: UInt32, _ s: CGFloat) -> CGColor {
    let r = CGFloat((rgb >> 16) & 255), g = CGFloat((rgb >> 8) & 255), bl = CGFloat(rgb & 255)
    let m: [CGFloat] = [0.213 + 0.787 * s, 0.715 - 0.715 * s, 0.072 - 0.072 * s,
                        0.213 - 0.213 * s, 0.715 + 0.285 * s, 0.072 - 0.072 * s,
                        0.213 - 0.213 * s, 0.715 - 0.715 * s, 0.072 + 0.928 * s]
    var o: [UInt32] = []
    for i in 0..<3 {
        let v: CGFloat = m[i * 3] * r + m[i * 3 + 1] * g + m[i * 3 + 2] * bl
        o.append(UInt32(max(0, min(255, v.rounded()))))
    }
    return hex(o[0] << 16 | o[1] << 8 | o[2])
}

func nsColor(_ c: CGColor) -> NSColor { return NSColor(cgColor: c) ?? NSColor.white }

// ---------------------------------------------------------------- ресурсы приложения

enum Res {
    /// Contents/Resources/ui (img, fonts — те же файлы, что port26/launcher26/assets/ui)
    static var dir: URL { return Bundle.main.resourceURL!.appendingPathComponent("ui") }
    static var images: [String: CGImage] = [:]

    /// Картинка по имени: "bg" → ui/img/bg.png, "servers/nebula" → ui/img/servers/nebula.png.
    static func image(_ name: String) -> CGImage {
        if let i = images[name] { return i }
        let url = dir.appendingPathComponent("img/\(name).png")
        var img: CGImage? = nil
        if let src = CGImageSourceCreateWithURL(url as CFURL, nil) {
            img = CGImageSourceCreateImageAtIndex(src, 0, nil)
        }
        let out = img ?? blank()
        images[name] = out
        return out
    }

    static func blank() -> CGImage {
        let c = bitmap(1, 1)
        return c.makeImage()!
    }
}

/// Холст RGBA (готовая альфа, sRGB) w×h пикселей устройства.
func bitmap(_ w: Int, _ h: Int) -> CGContext {
    return CGContext(data: nil, width: max(1, w), height: max(1, h), bitsPerComponent: 8, bytesPerRow: 0, space: srgb,
                     bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
}

// ---------------------------------------------------------------- шрифт Monocraft (OFL)

enum Fonts {
    static var regular: CTFontDescriptor? = nil
    static var bold: CTFontDescriptor? = nil
    static var cache: [String: CTFont] = [:]

    static func load() {
        for (file, isBold) in [("Monocraft", false), ("Monocraft-Bold", true)] {
            let url = Res.dir.appendingPathComponent("fonts/\(file).ttf") as CFURL
            CTFontManagerRegisterFontsForURL(url, .process, nil)
            if let list = CTFontManagerCreateFontDescriptorsFromURL(url) as? [CTFontDescriptor], let d = list.first {
                if isBold { bold = d } else { regular = d }
            }
        }
    }

    static func font(_ size: CGFloat, bold b: Bool) -> CTFont {
        let key = "\(b ? "b" : "r")\(size)"
        if let f = cache[key] { return f }
        let f: CTFont
        if let d = b ? bold : regular {
            f = CTFontCreateWithFontDescriptor(d, size, nil)
        } else {
            f = CTFontCreateWithName((b ? "Menlo-Bold" : "Menlo") as CFString, size, nil)
        }
        cache[key] = f
        return f
    }
}

/// Обычный и жирный Monocraft (look.rs f, b).
func f(_ size: CGFloat) -> CTFont { return Fonts.font(size, bold: false) }
func b(_ size: CGFloat) -> CTFont { return Fonts.font(size, bold: true) }

/// Тот же Monocraft для полей ввода AppKit (шрифт зарегистрирован для процесса в Fonts.load).
func nsFont(_ size: CGFloat) -> NSFont {
    let name = CTFontCopyPostScriptName(f(size)) as String
    return NSFont(name: name, size: size) ?? NSFont.monospacedSystemFont(ofSize: size, weight: .regular)
}

func line(_ s: String, _ font: CTFont, _ color: CGColor) -> CTLine {
    let attrs: [NSAttributedString.Key: Any] = [
        NSAttributedString.Key(kCTFontAttributeName as String): font,
        NSAttributedString.Key(kCTForegroundColorAttributeName as String): color,
    ]
    return CTLineCreateWithAttributedString(NSAttributedString(string: s, attributes: attrs))
}

func width(_ s: String, _ font: CTFont) -> CGFloat {
    if s.isEmpty { return 0 }
    return CGFloat(CTLineGetTypographicBounds(line(s, font, WHITE), nil, nil, nil))
}

// ---------------------------------------------------------------- рисование

/// Кисть окна: контекст вида (y вниз) и общие приёмы.
struct P {
    let c: CGContext

    func fill(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ col: CGColor) {
        if w <= 0 || h <= 0 { return }
        c.setFillColor(col)
        c.fill(CGRect(x: x, y: y, width: w, height: h))
    }

    /// Надпись: top — верх строки (базовая линия = top + round(0,8889·размер), как look.rs text). Ответ — ширина.
    @discardableResult
    func text(_ s: String, _ font: CTFont, _ col: CGColor, _ x: CGFloat, _ top: CGFloat) -> CGFloat {
        if s.isEmpty { return 0 }
        let size = CTFontGetSize(font)
        let base = (top + (size * 0.888888).rounded()).rounded()
        let l = line(s, font, col)
        c.saveGState()
        c.textMatrix = CGAffineTransform(scaleX: 1, y: -1)
        c.textPosition = CGPoint(x: x.rounded(), y: base)
        CTLineDraw(l, c)
        c.restoreGState()
        return CGFloat(CTLineGetTypographicBounds(l, nil, nil, nil))
    }

    func center(_ s: String, _ font: CTFont, _ col: CGColor, _ x: CGFloat, _ w: CGFloat, _ top: CGFloat) {
        text(s, font, col, x + (w - width(s, font)) / 2, top)
    }

    /// Прямоугольник со ступенчатыми углами (две ступеньки s на угол).
    func step(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ s: CGFloat, _ col: CGColor) {
        c.setFillColor(col)
        c.addPath(stepPath(x, y, w, h, s))
        c.fillPath()
    }

    /// .box: рамка e толщиной bw, заливка (ступенька заливки — всегда 4).
    func boxed(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ s: CGFloat, _ bw: CGFloat, _ e: CGColor, _ fl: CGColor) {
        step(x, y, w, h, s, e)
        step(x + bw, y + bw, w - 2 * bw, h - 2 * bw, 4, fl)
    }

    /// Картинка в прямоугольник (с учётом перевёрнутого вида), прозрачность alpha.
    func image(_ img: CGImage, _ r: CGRect, alpha: CGFloat = 1, smooth: Bool = true) {
        c.saveGState()
        c.setAlpha(alpha)
        c.interpolationQuality = smooth ? .high : .none
        c.translateBy(x: r.minX, y: r.maxY)
        c.scaleBy(x: 1, y: -1)
        c.draw(img, in: CGRect(x: 0, y: 0, width: r.width, height: r.height))
        c.restoreGState()
    }

    /// Флажок как в Chrome (13×13, accent-color #3a80ff).
    func checkbox(_ x: CGFloat, _ y: CGFloat, _ on: Bool) {
        let r = CGRect(x: x + 0.5, y: y + 0.5, width: 12, height: 12)
        let path = CGPath(roundedRect: r, cornerWidth: 2, cornerHeight: 2, transform: nil)
        if on {
            c.setFillColor(EDGE); c.addPath(path); c.fillPath()
            c.setStrokeColor(WHITE); c.setLineWidth(1.8)
            c.move(to: CGPoint(x: x + 3.2, y: y + 6.8)); c.addLine(to: CGPoint(x: x + 5.6, y: y + 9.2))
            c.addLine(to: CGPoint(x: x + 10, y: y + 4)); c.strokePath()
        } else {
            c.setFillColor(WHITE); c.addPath(path); c.fillPath()
            c.setStrokeColor(hex(0x767676)); c.setLineWidth(1)
            c.addPath(CGPath(roundedRect: r.insetBy(dx: 0.5, dy: 0.5), cornerWidth: 1.5, cornerHeight: 1.5, transform: nil)); c.strokePath()
        }
    }

    /// Переключатель (radio) как в Chrome.
    func radio(_ x: CGFloat, _ y: CGFloat, _ on: Bool) {
        let cx = x + 6.5, cy = y + 6.5
        func circle(_ r: CGFloat) -> CGRect { return CGRect(x: cx - r, y: cy - r, width: 2 * r, height: 2 * r) }
        if on {
            c.setFillColor(EDGE); c.fillEllipse(in: circle(6.5))
            c.setStrokeColor(WHITE); c.setLineWidth(1.4); c.strokeEllipse(in: circle(4.3))
        } else {
            c.setFillColor(WHITE); c.fillEllipse(in: circle(6.5))
            c.setStrokeColor(hex(0x767676)); c.setLineWidth(1); c.strokeEllipse(in: circle(6))
        }
    }

    /// Пиксельные буквы 5×7 (mcWord app.js): жирные, тень на точку вправо-вниз; k — увеличение вокруг cc.
    func mcWord(_ word: String, _ px: CGFloat, _ col: CGColor, _ shadow: CGColor, _ x: CGFloat, _ y: CGFloat, _ k: CGFloat, _ cc: CGPoint) {
        func at(_ p: CGPoint) -> CGPoint { return CGPoint(x: cc.x + (p.x - cc.x) * k, y: cc.y + (p.y - cc.y) * k) }
        var x0: CGFloat = 0
        for ch in word {
            if let gl = MC[ch] {
                for sh in [CGFloat(1), CGFloat(0)] {
                    c.setFillColor(sh == 1 ? shadow : col)
                    for (yy, row) in gl.enumerated() {
                        for (xx, cell) in row.enumerated() where cell == "#" {
                            let a = CGPoint(x: x + (x0 + CGFloat(xx) + sh) * px, y: y + (CGFloat(yy) + sh) * px)
                            let p0 = at(a), p1 = at(CGPoint(x: a.x + 2 * px, y: a.y + px))
                            c.fill(CGRect(x: p0.x, y: p0.y, width: p1.x - p0.x, height: p1.y - p0.y))
                        }
                    }
                }
            }
            x0 += 7
        }
    }

    /// Градиент CSS linear-gradient(deg, …) в фигуре path для прямоугольника r.
    func linear(_ path: CGPath, _ deg: CGFloat, _ r: CGRect, _ stops: [(CGFloat, CGColor)]) {
        let a = deg * .pi / 180
        let dx = sin(a), dy = -cos(a)
        let len = abs(r.width * dx) + abs(r.height * dy)
        let cx = r.midX, cy = r.midY
        let g = gradient(stops)
        c.saveGState()
        c.addPath(path); c.clip()
        c.drawLinearGradient(g, start: CGPoint(x: cx - dx * len / 2, y: cy - dy * len / 2), end: CGPoint(x: cx + dx * len / 2, y: cy + dy * len / 2),
                             options: [.drawsBeforeStartLocation, .drawsAfterEndLocation])
        c.restoreGState()
    }

    /// radial-gradient(ellipse at ox% oy%, …) размера farthest-corner в фигуре path.
    func radial(_ path: CGPath, _ r: CGRect, _ ox: CGFloat, _ oy: CGFloat, _ stops: [(CGFloat, CGColor)]) {
        let cx = r.minX + r.width * ox, cy = r.minY + r.height * oy
        let rx = max(r.width * ox, r.width - r.width * ox) * CGFloat(2).squareRoot()
        let ry = max(r.height * oy, r.height - r.height * oy) * CGFloat(2).squareRoot()
        let g = gradient(stops)
        c.saveGState()
        c.addPath(path); c.clip()
        c.translateBy(x: cx, y: cy)
        c.scaleBy(x: rx, y: ry)
        c.drawRadialGradient(g, startCenter: .zero, startRadius: 0, endCenter: .zero, endRadius: 1, options: [.drawsAfterEndLocation])
        c.restoreGState()
    }
}

func gradient(_ stops: [(CGFloat, CGColor)]) -> CGGradient {
    return CGGradient(colorsSpace: srgb, colors: stops.map { $0.1 } as CFArray, locations: stops.map { $0.0 })!
}

/// Путь ступенчатого прямоугольника (как look.rs step / in_step).
func stepPath(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ s: CGFloat) -> CGPath {
    let r = x + w, bt = y + h
    let pts: [(CGFloat, CGFloat)] = [
        (x + 2 * s, y), (r - 2 * s, y), (r - 2 * s, y + s), (r - s, y + s), (r - s, y + 2 * s), (r, y + 2 * s),
        (r, bt - 2 * s), (r - s, bt - 2 * s), (r - s, bt - s), (r - 2 * s, bt - s), (r - 2 * s, bt), (x + 2 * s, bt),
        (x + 2 * s, bt - s), (x + s, bt - s), (x + s, bt - 2 * s), (x, bt - 2 * s), (x, y + 2 * s), (x + s, y + 2 * s),
        (x + s, y + s), (x + 2 * s, y + s),
    ]
    let p = CGMutablePath()
    p.addLines(between: pts.map { CGPoint(x: $0.0, y: $0.1) })
    p.closeSubpath()
    return p
}

func R(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat) -> CGRect {
    return CGRect(x: x, y: y, width: w, height: h)
}

/// С обрезкой «…», если не влезает в max.
func ellipsis(_ s: String, _ font: CTFont, _ maxW: CGFloat) -> String {
    if width(s, font) <= maxW { return s }
    var v = Array(s)
    while !v.isEmpty && width(String(v) + "…", font) > maxW { v.removeLast() }
    return String(v) + "…"
}

/// Перенос по словам в ширину max.
func wrap(_ s: String, _ font: CTFont, _ maxW: CGFloat) -> [String] {
    var out: [String] = []
    for para in s.components(separatedBy: "\n") {
        var cur = ""
        for w in para.components(separatedBy: " ") {
            let t = cur.isEmpty ? w : cur + " " + w
            if cur.isEmpty || width(t, font) <= maxW {
                cur = t
            } else {
                out.append(cur)
                cur = w
            }
        }
        out.append(cur)
    }
    return out
}

/// Пиксельные буквы (look.rs MC).
let MC: [Character: [[Character]]] = {
    let t: [(Character, [String])] = [
        ("И", ["#...#", "#...#", "#..##", "#.#.#", "##..#", "#...#", "#...#"]),
        ("Г", ["#####", "#....", "#....", "#....", "#....", "#....", "#...."]),
        ("Р", ["####.", "#...#", "#...#", "####.", "#....", "#....", "#...."]),
        ("А", [".###.", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"]),
        ("Т", ["#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."]),
        ("Ь", ["#....", "#....", "#....", "####.", "#...#", "#...#", "####."]),
        ("В", ["####.", "#...#", "#...#", "####.", "#...#", "#...#", "####."]),
        ("О", [".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."]),
        ("Й", ["..#..", ".....", "#...#", "#..##", "#.#.#", "##..#", "#...#"]),
        ("З", [".###.", "#...#", "....#", "..##.", "....#", "#...#", ".###."]),
        ("Е", ["#####", "#....", "#....", "####.", "#....", "#....", "#####"]),
        ("С", [".####", "#....", "#....", "#....", "#....", "#....", ".####"]),
        ("Х", ["#...#", "#...#", ".#.#.", "..#..", ".#.#.", "#...#", "#...#"]),
        ("Н", ["#...#", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"]),
        ("Я", [".####", "#...#", "#...#", ".####", "..#.#", ".#..#", "#...#"]),
    ]
    var m: [Character: [[Character]]] = [:]
    for (ch, rows) in t { m[ch] = rows.map { Array($0) } }
    return m
}()

// ---------------------------------------------------------------- готовые картинки (кэш под масштаб экрана)

/// Как look.rs Tex: всё, чего нет в Core Graphics одной командой (фильтры, тень, панель девятью кусками), готовится
/// в картинку размером w×h точек при масштабе экрана и хранится до его смены.
final class Tex {
    var scale: CGFloat = 0
    var map: [String: CGImage] = [:]

    func get(_ key: String, _ scale: CGFloat, _ w: CGFloat, _ h: CGFloat, _ make: (CGContext) -> Void) -> CGImage {
        if scale != self.scale {
            map.removeAll()
            self.scale = scale
        }
        if let i = map[key] { return i }
        if map.count > 80 {
            map = map.filter { !$0.key.hasPrefix("card:") }
        }
        let ctx = bitmap(Int((w * scale).rounded()), Int((h * scale).rounded()))
        // точки, y вниз — как в окне
        ctx.translateBy(x: 0, y: CGFloat(ctx.height))
        ctx.scaleBy(x: scale, y: -scale)
        make(ctx)
        let img = ctx.makeImage()!
        map[key] = img
        return img
    }

    /// Картинка из ресурсов, уменьшенная до w×h (качественно).
    func img(_ name: String, _ scale: CGFloat, _ w: CGFloat, _ h: CGFloat) -> CGImage {
        return get("\(name):\(w)x\(h)", scale, w, h) { c in
            P(c: c).image(Res.image(name), R(0, 0, w, h))
        }
    }
}

/// CSS filter: brightness(bright) saturate(sat) — по точкам (look.rs filter).
func filtered(_ src: CGImage, _ bright: CGFloat, _ sat: CGFloat) -> CGImage {
    let w = src.width, h = src.height
    let ctx = bitmap(w, h)
    ctx.draw(src, in: CGRect(x: 0, y: 0, width: w, height: h))
    guard let data = ctx.data else { return src }
    let p = data.bindMemory(to: UInt8.self, capacity: ctx.bytesPerRow * h)
    let s = Float(sat), br = Float(bright)
    let m: [Float] = [0.213 + 0.787 * s, 0.715 - 0.715 * s, 0.072 - 0.072 * s,
                      0.213 - 0.213 * s, 0.715 + 0.285 * s, 0.072 - 0.072 * s,
                      0.213 - 0.213 * s, 0.715 - 0.715 * s, 0.072 + 0.928 * s]
    for y in 0..<h {
        let row = p + y * ctx.bytesPerRow
        for x in 0..<w {
            let q = row + x * 4
            let r = Float(q[0]), g = Float(q[1]), bl = Float(q[2]), a = Float(q[3])
            for i in 0..<3 {
                let sum: Float = m[i * 3] * r + m[i * 3 + 1] * g + m[i * 3 + 2] * bl
                let v: Float = (sum * br).rounded()
                q[i] = UInt8(max(0, min(a, v)))
            }
        }
    }
    return ctx.makeImage() ?? src
}

/// Картинка, перекрашенная умножением на rgb (как tint у egui).
func tinted(_ src: CGImage, _ rgb: UInt32) -> CGImage {
    if rgb == 0xffffff { return src }
    let w = src.width, h = src.height
    let ctx = bitmap(w, h)
    ctx.draw(src, in: CGRect(x: 0, y: 0, width: w, height: h))
    guard let data = ctx.data else { return src }
    let p = data.bindMemory(to: UInt8.self, capacity: ctx.bytesPerRow * h)
    let k = [UInt32((rgb >> 16) & 255), UInt32((rgb >> 8) & 255), UInt32(rgb & 255)]
    for y in 0..<h {
        let row = p + y * ctx.bytesPerRow
        for x in 0..<w {
            let q = row + x * 4
            for i in 0..<3 { q[i] = UInt8((UInt32(q[i]) * k[i] + 127) / 255) }
        }
    }
    return ctx.makeImage() ?? src
}

/// border-image: панель «девятью кусками» (углы не тянутся): slice — пикселей картинки, border — точек окна.
func nine(_ c: CGContext, _ img: CGImage, _ slice: CGFloat, _ border: CGFloat, _ r: CGRect) {
    let iw = CGFloat(img.width), ih = CGFloat(img.height)
    let sx: [CGFloat] = [0, slice, iw - slice, iw]
    let sy: [CGFloat] = [0, slice, ih - slice, ih]
    let dx: [CGFloat] = [r.minX, r.minX + border, r.maxX - border, r.maxX]
    let dy: [CGFloat] = [r.minY, r.minY + border, r.maxY - border, r.maxY]
    let p = P(c: c)
    for i in 0..<3 {
        for j in 0..<3 {
            let src = CGRect(x: sx[i], y: sy[j], width: sx[i + 1] - sx[i], height: sy[j + 1] - sy[j])
            let dst = CGRect(x: dx[i], y: dy[j], width: dx[i + 1] - dx[i], height: dy[j + 1] - dy[j])
            if src.width <= 0 || src.height <= 0 || dst.width <= 0 || dst.height <= 0 { continue }
            if let piece = img.cropping(to: src) {
                p.image(piece, dst)
            }
        }
    }
}
