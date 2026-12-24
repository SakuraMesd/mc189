// Оформление Cadance для Mac: гладкий вид — системный шрифт (SF), скруглённые углы, мягкие тени, «стекло»
// (размытый фон под полупрозрачной заливкой). Координаты — точки области окна 1180×664 под системной шапкой macOS,
// вид перевёрнут (y вниз), на Retina всё рисуется в удвоенном разрешении само.
import AppKit
import CoreText
import CoreImage
import ImageIO

let W: CGFloat = 1180
let H: CGFloat = 664

// ---------------------------------------------------------------- цвета

let srgb = CGColorSpace(name: CGColorSpace.sRGB)!

func hex(_ c: UInt32, _ a: CGFloat = 1) -> CGColor {
    let r = CGFloat((c >> 16) & 255) / 255, g = CGFloat((c >> 8) & 255) / 255, b = CGFloat(c & 255) / 255
    return CGColor(colorSpace: srgb, components: [r, g, b, a])!
}

/// Смесь двух цветов rgb: t = 0 — первый, 1 — второй.
func mix(_ a: UInt32, _ b: UInt32, _ t: CGFloat, _ alpha: CGFloat = 1) -> CGColor {
    let k = max(0, min(1, t))
    func ch(_ v: UInt32, _ s: UInt32) -> CGFloat { return CGFloat((v >> s) & 255) / 255 }
    let r = ch(a, 16) + (ch(b, 16) - ch(a, 16)) * k
    let g = ch(a, 8) + (ch(b, 8) - ch(a, 8)) * k
    let bl = ch(a, 0) + (ch(b, 0) - ch(a, 0)) * k
    return CGColor(colorSpace: srgb, components: [r, g, bl, alpha])!
}

let NAVY = hex(0x070d2c)
let BLUE: UInt32 = 0x3d7cf0       // кнопки «Играть», «Войти»
let BLUE_HI: UInt32 = 0x5590ff
let BLUE_LO: UInt32 = 0x2c64cf
let ACCENT = hex(0x8fc3ff)
let TEXT = hex(0xf2f5ff)
let MUTED = hex(0xb4bdd8)
let DIM = hex(0x8c95b2)
let WARN = hex(0xffc46b)
let OK = hex(0x8de39a)
let WHITE = hex(0xffffff)

func white(_ a: CGFloat) -> CGColor { return CGColor(colorSpace: srgb, components: [1, 1, 1, a])! }
func black(_ a: CGFloat) -> CGColor { return CGColor(colorSpace: srgb, components: [0, 0, 0, a])! }

func nsColor(_ c: CGColor) -> NSColor { return NSColor(cgColor: c) ?? NSColor.white }

// ---------------------------------------------------------------- ресурсы приложения

enum Res {
    /// Contents/Resources/ui (img — те же файлы, что port26/launcher26/assets/ui)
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

// ---------------------------------------------------------------- шрифт: системный (SF на macOS 11+)

enum Fonts {
    static var cache: [String: CTFont] = [:]

    static func font(_ size: CGFloat, _ weight: NSFont.Weight, mono: Bool = false) -> CTFont {
        let key = "\(weight.rawValue):\(size):\(mono)"
        if let f = cache[key] { return f }
        let ns = mono ? NSFont.monospacedSystemFont(ofSize: size, weight: weight) : NSFont.systemFont(ofSize: size, weight: weight)
        let f = ns as CTFont
        cache[key] = f
        return f
    }
}

/// Обычный, средний, полужирный, жирный, моноширинный.
func f(_ size: CGFloat) -> CTFont { return Fonts.font(size, .regular) }
func md(_ size: CGFloat) -> CTFont { return Fonts.font(size, .medium) }
func sb(_ size: CGFloat) -> CTFont { return Fonts.font(size, .semibold) }
func b(_ size: CGFloat) -> CTFont { return Fonts.font(size, .bold) }
func mono(_ size: CGFloat) -> CTFont { return Fonts.font(size, .regular, mono: true) }

/// Шрифт полей ввода AppKit.
func nsFont(_ size: CGFloat) -> NSFont { return NSFont.systemFont(ofSize: size) }

func line(_ s: String, _ font: CTFont, _ color: CGColor, kern: CGFloat = 0) -> CTLine {
    var attrs: [NSAttributedString.Key: Any] = [
        NSAttributedString.Key(kCTFontAttributeName as String): font,
        NSAttributedString.Key(kCTForegroundColorAttributeName as String): color,
    ]
    if kern != 0 { attrs[NSAttributedString.Key(kCTKernAttributeName as String)] = kern }
    return CTLineCreateWithAttributedString(NSAttributedString(string: s, attributes: attrs))
}

func width(_ s: String, _ font: CTFont, kern: CGFloat = 0) -> CGFloat {
    if s.isEmpty { return 0 }
    return CGFloat(CTLineGetTypographicBounds(line(s, font, WHITE, kern: kern), nil, nil, nil))
}

// ---------------------------------------------------------------- фигуры

func R(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat) -> CGRect {
    return CGRect(x: x, y: y, width: w, height: h)
}

/// Скруглённый прямоугольник (радиус не больше половины стороны).
func rounded(_ r: CGRect, _ rad: CGFloat) -> CGPath {
    let k = max(0, min(rad, r.width / 2, r.height / 2))
    return CGPath(roundedRect: r, cornerWidth: k, cornerHeight: k, transform: nil)
}

/// Пятиконечная звезда с центром c и внешним радиусом r.
func starPath(_ c: CGPoint, _ r: CGFloat) -> CGPath {
    let p = CGMutablePath()
    for i in 0..<10 {
        let a = -CGFloat.pi / 2 + CGFloat(i) * .pi / 5
        let rr = i % 2 == 0 ? r : r * 0.45
        let pt = CGPoint(x: c.x + cos(a) * rr, y: c.y + sin(a) * rr)
        if i == 0 { p.move(to: pt) } else { p.addLine(to: pt) }
    }
    p.closeSubpath()
    return p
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

    func fill(_ path: CGPath, _ col: CGColor) {
        c.setFillColor(col)
        c.addPath(path)
        c.fillPath()
    }

    func round(_ r: CGRect, _ rad: CGFloat, _ col: CGColor) { fill(rounded(r, rad), col) }

    func stroke(_ path: CGPath, _ col: CGColor, _ w: CGFloat) {
        c.setStrokeColor(col)
        c.setLineWidth(w)
        c.addPath(path)
        c.strokePath()
    }

    /// Обводка внутри скруглённого прямоугольника толщиной w.
    func ring(_ r: CGRect, _ rad: CGFloat, _ col: CGColor, _ w: CGFloat) {
        stroke(rounded(r.insetBy(dx: w / 2, dy: w / 2), max(0, rad - w / 2)), col, w)
    }

    /// Надпись: top — верх строки (базовая линия = top + подъём шрифта). Ответ — ширина.
    @discardableResult
    func text(_ s: String, _ font: CTFont, _ col: CGColor, _ x: CGFloat, _ top: CGFloat, kern: CGFloat = 0) -> CGFloat {
        if s.isEmpty { return 0 }
        return draw(s, font, col, x, top + CTFontGetAscent(font), kern)
    }

    /// Надпись по середине высоты midY (по высоте прописных).
    @discardableResult
    func mid(_ s: String, _ font: CTFont, _ col: CGColor, _ x: CGFloat, _ midY: CGFloat, kern: CGFloat = 0) -> CGFloat {
        if s.isEmpty { return 0 }
        return draw(s, font, col, x, midY + CTFontGetCapHeight(font) / 2, kern)
    }

    /// По центру прямоугольника r (и по ширине, и по высоте).
    func center(_ s: String, _ font: CTFont, _ col: CGColor, _ r: CGRect, kern: CGFloat = 0) {
        mid(s, font, col, r.midX - width(s, font, kern: kern) / 2, r.midY, kern: kern)
    }

    /// По центру ширины [x, x+w], верх строки top.
    func centerTop(_ s: String, _ font: CTFont, _ col: CGColor, _ x: CGFloat, _ w: CGFloat, _ top: CGFloat) {
        text(s, font, col, x + (w - width(s, font)) / 2, top)
    }

    private func draw(_ s: String, _ font: CTFont, _ col: CGColor, _ x: CGFloat, _ base: CGFloat, _ kern: CGFloat) -> CGFloat {
        let l = line(s, font, col, kern: kern)
        c.saveGState()
        c.setShouldSmoothFonts(true)
        c.textMatrix = CGAffineTransform(scaleX: 1, y: -1)
        c.textPosition = CGPoint(x: x, y: base)
        CTLineDraw(l, c)
        c.restoreGState()
        return CGFloat(CTLineGetTypographicBounds(l, nil, nil, nil))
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

    /// object-fit: cover картинки в прямоугольник r, точка привязки ox, oy (0..1), в фигуре clip (или r).
    func cover(_ img: CGImage, _ r: CGRect, _ ox: CGFloat = 0.5, _ oy: CGFloat = 0.5, clip: CGPath? = nil, alpha: CGFloat = 1) {
        let iw = CGFloat(img.width), ih = CGFloat(img.height)
        let k = max(r.width / iw, r.height / ih)
        c.saveGState()
        c.addPath(clip ?? CGPath(rect: r, transform: nil))
        c.clip()
        image(img, R(r.minX + (r.width - iw * k) * ox, r.minY + (r.height - ih * k) * oy, iw * k, ih * k), alpha: alpha)
        c.restoreGState()
    }

    /// Переключатель как в macOS (ширина 38, высота 22).
    func toggle(_ x: CGFloat, _ y: CGFloat, _ on: Bool, _ enabled: Bool = true) {
        let r = R(x, y, 38, 22)
        round(r, 11, on ? hex(0x3d7cf0, enabled ? 1 : 0.5) : white(enabled ? 0.22 : 0.12))
        let kx = on ? x + 18 : x + 2
        c.saveGState()
        c.setShadow(offset: CGSize(width: 0, height: -1), blur: 3, color: black(0.3))
        c.setFillColor(white(enabled ? 1 : 0.7))
        c.fillEllipse(in: R(kx, y + 2, 18, 18))
        c.restoreGState()
    }

    /// Кружок выбора.
    func radio(_ cx: CGFloat, _ cy: CGFloat, _ on: Bool) {
        let r: CGFloat = 8
        if on {
            c.setFillColor(hex(0x3d7cf0)); c.fillEllipse(in: R(cx - r, cy - r, 2 * r, 2 * r))
            c.setFillColor(WHITE); c.fillEllipse(in: R(cx - 3, cy - 3, 6, 6))
        } else {
            c.setStrokeColor(white(0.45)); c.setLineWidth(1.5)
            c.strokeEllipse(in: R(cx - r + 0.75, cy - r + 0.75, 2 * r - 1.5, 2 * r - 1.5))
        }
    }

    /// Флажок (скруглённый квадрат 18).
    func checkbox(_ x: CGFloat, _ y: CGFloat, _ on: Bool) {
        let r = R(x, y, 18, 18)
        if on {
            round(r, 5, hex(0x3d7cf0))
            c.setStrokeColor(WHITE); c.setLineWidth(2); c.setLineCap(.round); c.setLineJoin(.round)
            c.move(to: CGPoint(x: x + 4.5, y: y + 9.5)); c.addLine(to: CGPoint(x: x + 7.8, y: y + 12.8))
            c.addLine(to: CGPoint(x: x + 13.5, y: y + 5.5)); c.strokePath()
        } else {
            ring(r, 5, white(0.45), 1.5)
        }
    }

    /// Всё, что нарисует body, — с мягкой тенью (надписи поверх яркой картинки).
    func shadowed(blur: CGFloat = 8, alpha: CGFloat = 0.55, _ body: () -> Void) {
        c.saveGState()
        c.setShadow(offset: CGSize(width: 0, height: -1), blur: blur, color: black(alpha))
        c.beginTransparencyLayer(auxiliaryInfo: nil)
        body()
        c.endTransparencyLayer()
        c.restoreGState()
    }

    /// Градиент сверху вниз в фигуре path для прямоугольника r.
    func vertical(_ path: CGPath, _ r: CGRect, _ stops: [(CGFloat, CGColor)]) {
        c.saveGState()
        c.addPath(path); c.clip()
        c.drawLinearGradient(gradient(stops), start: CGPoint(x: r.midX, y: r.minY), end: CGPoint(x: r.midX, y: r.maxY),
                             options: [.drawsBeforeStartLocation, .drawsAfterEndLocation])
        c.restoreGState()
    }
}

func gradient(_ stops: [(CGFloat, CGColor)]) -> CGGradient {
    return CGGradient(colorsSpace: srgb, colors: stops.map { $0.1 } as CFArray, locations: stops.map { $0.0 })!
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

// ---------------------------------------------------------------- готовые картинки (кэш под масштаб экрана)

/// Всё, что дорого рисовать каждый кадр (размытый фон, тени, серые картинки режимов), готовится в картинку
/// размером w×h точек при масштабе экрана и хранится до его смены.
final class Tex {
    var scale: CGFloat = 0
    var map: [String: CGImage] = [:]

    private func check(_ scale: CGFloat) {
        if scale != self.scale {
            map.removeAll()
            self.scale = scale
        }
        if map.count > 120 {
            map = map.filter { !$0.key.hasPrefix("card:") && !$0.key.hasPrefix("shadow:") }
        }
    }

    func get(_ key: String, _ scale: CGFloat, _ w: CGFloat, _ h: CGFloat, _ make: (CGContext) -> Void) -> CGImage {
        check(scale)
        if let i = map[key] { return i }
        let ctx = bitmap(Int((w * scale).rounded()), Int((h * scale).rounded()))
        // точки, y вниз — как в окне
        ctx.translateBy(x: 0, y: CGFloat(ctx.height))
        ctx.scaleBy(x: scale, y: -scale)
        make(ctx)
        let img = ctx.makeImage()!
        map[key] = img
        return img
    }

    /// Готовая картинка из своей функции (например, размытие).
    func custom(_ key: String, _ scale: CGFloat, _ make: () -> CGImage) -> CGImage {
        check(scale)
        if let i = map[key] { return i }
        let img = make()
        map[key] = img
        return img
    }

    /// Картинка из ресурсов, уменьшенная до w×h (качественно).
    func img(_ name: String, _ scale: CGFloat, _ w: CGFloat, _ h: CGFloat) -> CGImage {
        return get("\(name):\(w)x\(h)", scale, w, h) { c in
            P(c: c).image(Res.image(name), R(0, 0, w, h))
        }
    }

    /// Мягкая тень скруглённого прямоугольника w×h (радиус rad, размытие blur, сдвиг вниз dy): картинка с полями
    /// pad = blur·2 со всех сторон — рисовать в R(x − pad, y − pad + dy, w + 2pad, h + 2pad).
    func shadow(_ w: CGFloat, _ h: CGFloat, _ rad: CGFloat, _ blur: CGFloat, _ alpha: CGFloat) -> (CGImage, CGFloat) {
        let pad = blur * 2
        let s = scale == 0 ? 2 : scale
        let img = get("shadow:\(w)x\(h):\(rad):\(blur):\(alpha)", s, w + 2 * pad, h + 2 * pad) { c in
            c.saveGState()
            // сама фигура — далеко за краем, на холст попадает только её тень (смещение в пикселях устройства)
            let far: CGFloat = 4000
            c.setShadow(offset: CGSize(width: far * s, height: 0), blur: blur * s, color: black(alpha))
            c.setFillColor(black(1))
            c.addPath(rounded(R(pad - far, pad, w, h), rad))
            c.fillPath()
            c.restoreGState()
        }
        return (img, pad)
    }
}

/// Размытие по Гауссу (Core Image), размер не меняется.
func blurred(_ img: CGImage, _ radius: CGFloat) -> CGImage {
    let ci = CIImage(cgImage: img)
    guard let fl = CIFilter(name: "CIGaussianBlur") else { return img }
    fl.setValue(ci.clampedToExtent(), forKey: kCIInputImageKey)
    fl.setValue(radius, forKey: kCIInputRadiusKey)
    guard let out = fl.outputImage?.cropped(to: ci.extent) else { return img }
    let ctx = CIContext(options: nil)
    return ctx.createCGImage(out, from: ci.extent) ?? img
}

/// Яркость bright и насыщенность sat (0 — серое) по точкам.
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

/// Картинка, перекрашенная умножением на rgb (надписи окна загрузки).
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
