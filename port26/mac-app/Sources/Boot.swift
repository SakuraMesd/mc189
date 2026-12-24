// Окно загрузки после «Играть»: простое и лёгкое для старых Mac — готовый фон с луной и надписями, кольцо из 48 делений
// по ходу загрузки (ядро: cad_boot → ring) и строка состояния. Без портала, вращения, появления и затухания.
import AppKit

private let RING = 48
/// splash.txt загрузчика 1.8.9: имя → x, y, ширина, высота в splash.png (1024×1024)
private let RECTS: [String: CGRect] = [
    "moon": CGRect(x: 0, y: 0, width: 384, height: 384),
]

struct BootLook {
    var ring: Double = 0
    var done = false, frame = false
    var status = ""
    /// сколько из 48 делений горит — окно перерисовывается только когда это число (или надпись) меняется
    var lit: Int { return max(0, min(RING, Int(ring * Double(RING)))) }

    init(_ j: J) {
        ring = j.num("ring"); done = j.bool("done"); frame = j.bool("frame"); status = j.str("status")
    }
}

final class Splash {
    private let tex = Tex()

    /// Неподвижная часть окна загрузки (фон, затемнение, луна, надписи) — одна готовая картинка на размер и масштаб.
    private func base(_ r: CGRect, _ scale: CGFloat, _ g: Geo) -> CGImage {
        return tex.get("boot:\(r.width)x\(r.height)", scale, r.width, r.height) { c in
            let p = P(c: c)
            let (w, h) = (r.width, r.height)
            let bg = Res.image("splash_bg")
            let (bw, bh) = (CGFloat(1672), CGFloat(941))
            let k = max(w / bw, h / bh)
            p.image(bg, CGRect(x: w / 2 - bw * k / 2, y: h / 2 - bh * k / 2, width: bw * k, height: bh * k))
            p.fill(0, 0, w, h, hex(0x030612, 0.55))
            if let q = RECTS["moon"], let moon = Res.image("splash").cropping(to: q) {
                let m = g.rr * 1.62
                p.image(moon, R(g.cx - m / 2, g.cy - m / 2, m, m))
            }
            // надписи с мягкой тенью — один раз, при подготовке картинки
            let tf = b(g.un * 0.075), of = md(g.un * 0.034)
            p.shadowed(blur: 12, alpha: 0.6) {
                p.text("Cadance", tf, WHITE, g.cx - width("Cadance", tf) / 2, g.cy + g.rr + g.un * 0.06)
                p.text("Открываем игру", of, hex(0x9fd0ff), g.cx - width("Открываем игру", of) / 2, g.cy + g.rr + g.un * 0.16)
            }
        }
    }

    private struct Geo {
        var un: CGFloat, cx: CGFloat, cy: CGFloat, rr: CGFloat
    }

    /// Окно загрузки в окне r (точки): готовый фон + 48 делений по ходу (без вращения) + строка состояния.
    func paint(_ c: CGContext, _ r: CGRect, _ lk: BootLook, _ scale: CGFloat) {
        let p = P(c: c)
        let un = min(r.height, r.width * 0.75)
        let g = Geo(un: un, cx: r.midX, cy: r.minY + r.height / 2 - un * 0.10, rr: un * 0.185)
        p.image(base(r, scale, g), r)
        let half = Double(un * 0.0052), inn = Double(g.rr - un * 0.011), out = Double(g.rr + un * 0.011)
        let (cx, cy) = (Double(g.cx), Double(g.cy))
        let lit = lk.lit
        for i in 0..<RING {
            let on = i < lit
            let an = 2 * Double.pi * (Double(i) + 0.5) / Double(RING)
            let (sx, sy) = (sin(an), -cos(an))
            let pts = [
                CGPoint(x: cx + sx * inn - sy * half, y: cy + sy * inn + sx * half),
                CGPoint(x: cx + sx * out - sy * half, y: cy + sy * out + sx * half),
                CGPoint(x: cx + sx * out + sy * half, y: cy + sy * out - sx * half),
                CGPoint(x: cx + sx * inn + sy * half, y: cy + sy * inn - sx * half),
            ]
            c.setFillColor(on ? hex(0x8adeff) : hex(0x1c3b96, 0.55))
            let path = CGMutablePath()
            path.addLines(between: pts)
            path.closeSubpath()
            c.addPath(path)
            c.fillPath()
        }
        if !lk.status.isEmpty {
            // первая установка или проверка файлов — видно, что идёт
            let y = g.cy + g.rr + un * 0.215
            let tw = width(lk.status, f(13))
            p.text(lk.status, f(13), hex(0x96ace2), g.cx - tw / 2, y)
        }
    }
}
