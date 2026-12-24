// Окно загрузки после «Играть» (ui/boot.rs paint): портал от кнопки, фон, луна, кольцо из 48 делений, надписи.
// Что рисовать сейчас (портал, появление, прозрачность, кольцо, конец) — считает ядро (cad_boot, splash.rs).
import AppKit

/// Центр кнопки «Играть» (PLAY_RECT в Screens.swift) — оттуда раскрывается портал.
let PLAY_AT = CGPoint(x: PLAY_RECT.midX, y: PLAY_RECT.midY)
private let RING = 48
/// splash.txt загрузчика 1.8.9: имя → x, y, ширина, высота в splash.png (1024×1024)
private let RECTS: [String: CGRect] = [
    "moon": CGRect(x: 0, y: 0, width: 384, height: 384),
    "title": CGRect(x: 0, y: 388, width: 340, height: 72),
    "open": CGRect(x: 0, y: 464, width: 340, height: 36),
]

struct BootLook {
    var portal: CGFloat = 0, show: CGFloat = 0, alpha: CGFloat = 1, ring: Double = 0
    var done = false, frame = false
    var status = ""

    init(_ j: J) {
        portal = CGFloat(j.num("portal")); show = CGFloat(j.num("show")); alpha = CGFloat(j.num("alpha"))
        ring = j.num("ring"); done = j.bool("done"); frame = j.bool("frame"); status = j.str("status")
    }
}

final class Splash {
    private var pieces: [String: CGImage] = [:]

    private func piece(_ name: String, _ rgb: UInt32) -> CGImage? {
        let k = "\(name)\(rgb)"
        if let i = pieces[k] { return i }
        guard let r = RECTS[name], let crop = Res.image("splash").cropping(to: r) else { return nil }
        let img = tinted(crop, rgb)
        pieces[k] = img
        return img
    }

    private func drawPiece(_ p: P, _ name: String, _ x: CGFloat, _ y: CGFloat, _ height: CGFloat, _ rgb: UInt32, _ a: CGFloat) {
        guard let q = RECTS[name], let img = piece(name, rgb) else { return }
        p.image(img, R(x, y, height * q.width / q.height, height), alpha: a)
    }

    private func label(_ p: P, _ name: String, _ cx: CGFloat, _ y: CGFloat, _ height: CGFloat, _ rgb: UInt32, _ a: CGFloat) {
        guard let q = RECTS[name] else { return }
        let w = height * q.width / q.height
        let x = (cx - w / 2).rounded(), yy = y.rounded(), s = max(1, (height / 22).rounded())
        drawPiece(p, name, x + s, yy + s, height, 0x050b24, 0.8 * a)
        drawPiece(p, name, x, yy, height, rgb, a)
    }

    /// Как boot.rs paint, в окне r (точки); at — откуда портал; secs — часы для вращения хвоста кольца.
    func paint(_ c: CGContext, _ r: CGRect, _ at: CGPoint, _ lk: BootLook, _ secs: Double) {
        let p = P(c: c)
        let (w, h) = (r.width, r.height)
        let a = lk.alpha
        let bg = Res.image("splash_bg")
        let (bw, bh) = (CGFloat(1672), CGFloat(941))
        let k = max(w / bw, h / bh)
        let cover = CGRect(x: r.midX - bw * k / 2, y: r.midY - bh * k / 2, width: bw * k, height: bh * k)
        c.saveGState()
        if lk.portal < 1 {
            let corners: [CGPoint] = [CGPoint(x: r.minX, y: r.minY), CGPoint(x: r.maxX, y: r.minY),
                                      CGPoint(x: r.minX, y: r.maxY), CGPoint(x: r.maxX, y: r.maxY)]
            var far: CGFloat = 0
            for q in corners {
                let dx: CGFloat = q.x - at.x
                let dy: CGFloat = q.y - at.y
                far = max(far, (dx * dx + dy * dy).squareRoot())
            }
            let rad = far * lk.portal
            if rad < 1 { c.restoreGState(); return }
            let circle = CGRect(x: at.x - rad, y: at.y - rad, width: 2 * rad, height: 2 * rad)
            c.addEllipse(in: circle)
            c.clip()
            p.image(bg, cover, alpha: a)
            p.fill(r.minX, r.minY, w, h, hex(0x030612, 0.55 * a))
            c.restoreGState()
            // кромка портала — тонкое голубое кольцо
            c.setStrokeColor(hex(0x8adeff, max(0, min(1, 0.6 * (1 - lk.portal) * a))))
            c.setLineWidth(2.5)
            c.strokeEllipse(in: circle)
        } else {
            c.clip(to: r)
            p.image(bg, cover, alpha: a)
            p.fill(r.minX, r.minY, w, h, hex(0x030612, 0.55 * a))
            c.restoreGState()
        }
        let s = lk.show * a
        if s <= 0.003 { return }
        let grow = 0.92 + 0.08 * Double(lk.show)
        let un = Double(min(h, w * 0.75)) * grow
        let cx = Double(r.midX), cy = Double(r.minY) + Double(h) / 2 - un * 0.10, rr = un * 0.185
        let on = lk.ring * Double(RING)
        let spin = secs.truncatingRemainder(dividingBy: 1.8) / 1.8 * Double(RING)
        let half = un * 0.0052, inn = rr - un * 0.011, out = rr + un * 0.011
        for i in 0..<RING {
            let fi = Double(i)
            let lit = max(0, min(1, on - fi))
            let d = ((spin - fi).truncatingRemainder(dividingBy: Double(RING)) + Double(RING)).truncatingRemainder(dividingBy: Double(RING))
            let tail = d < 9 ? 1 - d / 9 : 0
            let cl = lit + (1 - lit) * tail * 0.45
            let an = 2 * Double.pi * (fi + 0.5) / Double(RING)
            let (sx, sy) = (sin(an), -cos(an))
            let pts = [
                CGPoint(x: cx + sx * inn - sy * half, y: cy + sy * inn + sx * half),
                CGPoint(x: cx + sx * out - sy * half, y: cy + sy * out + sx * half),
                CGPoint(x: cx + sx * out + sy * half, y: cy + sy * out - sx * half),
                CGPoint(x: cx + sx * inn + sy * half, y: cy + sy * inn - sx * half),
            ]
            func ch(_ v: Double) -> UInt32 { return UInt32((min(v, 1) * 255).rounded()) }
            let rgb = ch(0.11 + 0.43 * cl) << 16 | ch(0.23 + 0.64 * cl) << 8 | ch(0.59 + 0.41 * cl)
            c.setFillColor(hex(rgb, CGFloat(0.55 + 0.45 * cl) * s))
            let path = CGMutablePath()
            path.addLines(between: pts)
            path.closeSubpath()
            c.addPath(path)
            c.fillPath()
        }
        let m = CGFloat(rr * 1.62)
        drawPiece(p, "moon", CGFloat(cx) - m / 2, CGFloat(cy) - m / 2, m, 0xffffff, s)
        // надписи — гладким системным шрифтом (не пиксельными картинками из splash.png)
        let tf = b(CGFloat(un * 0.075)), of = md(CGFloat(un * 0.034))
        let ty = CGFloat(cy + rr + un * 0.06)
        p.shadowed(blur: 12, alpha: 0.6 * s) {
            p.text("Cadance", tf, white(s), CGFloat(cx) - width("Cadance", tf) / 2, ty)
            p.text("Открываем игру", of, hex(0x9fd0ff, s), CGFloat(cx) - width("Открываем игру", of) / 2, CGFloat(cy + rr + un * 0.16))
        }
        if !lk.status.isEmpty {
            // первая установка или проверка файлов — видно, что идёт
            let y = CGFloat(cy + rr + un * 0.215)
            let tw = width(lk.status, f(13))
            p.text(lk.status, f(13), hex(0x96ace2, s), CGFloat(cx) - tw / 2, y)
        }
    }
}
