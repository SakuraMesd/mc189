// 3D-модель игрока (hero.rs): грани считает ядро (cad_hero_scene — те же матрицы, что у Windows), здесь — только
// закраска: каждая грань двумя треугольниками с аффинной развёрткой текстуры, без сглаживания и с ближайшим текселем
// (как Mesh egui с TextureOptions::NEAREST). Свет — заранее затемнённые копии текстуры.
import AppKit

final class Hero {
    let mode: Int32 // 0 — главная (смотрит на курсор), 1 — витрина (вращается)
    var skin: CGImage? = nil
    var cape: CGImage? = nil
    var slim = false
    var paused = false
    var t: Double = 0
    var look: (Float, Float) = (0, 0)
    private var lit: [String: CGImage] = [:]

    init(mode: Int32) { self.mode = mode }

    /// Скин и плащ из game/mc189 (после смены скина — снова).
    func load() {
        skin = Core.heroTexture(0)
        cape = Core.heroTexture(1)
        slim = Core.heroInfo().bool("slim")
        lit.removeAll()
    }

    func tick(_ dt: Double) {
        if !paused { t += min(max(dt, 0), 0.1) }
    }

    /// Курсор (точка окна) — голова плавно поворачивается к нему.
    func follow(_ p: CGPoint, _ rect: CGRect) {
        if paused || mode != 0 { return }
        let target = Core.heroLook(p, rect)
        if target.0.isFinite { look.0 += (target.0 - look.0) * 0.18 }
        if target.1.isFinite { look.1 += (target.1 - look.1) * 0.18 }
    }

    /// Текстура со светом l (0,6..1): копия, затемнённая по точкам (готовая альфа — тёмное не вылезает за прозрачное).
    private func shaded(_ img: CGImage, _ key: String, _ l: Float) -> CGImage {
        let q = Int((l * 100).rounded())
        let k = "\(key)\(q)"
        if let i = lit[k] { return i }
        let w = img.width, h = img.height
        let ctx = bitmap(w, h)
        ctx.interpolationQuality = .none
        ctx.draw(img, in: CGRect(x: 0, y: 0, width: w, height: h))
        if let data = ctx.data {
            let p = data.bindMemory(to: UInt8.self, capacity: ctx.bytesPerRow * h)
            let m = UInt32(q)
            for y in 0..<h {
                let row = p + y * ctx.bytesPerRow
                for x in 0..<w {
                    let px = row + x * 4
                    for i in 0..<3 { px[i] = UInt8(min(255, (UInt32(px[i]) * m + 50) / 100)) }
                }
            }
        }
        let out = ctx.makeImage() ?? img
        lit[k] = out
        return out
    }

    func draw(_ c: CGContext, _ rect: CGRect, clip: CGRect) {
        guard let skin = skin else { return }
        let q = Core.heroScene(mode: mode, slim: slim, cape: cape != nil, t: Float(t), look: look, rect: rect)
        c.saveGState()
        c.clip(to: clip)
        c.setShouldAntialias(false)
        c.interpolationQuality = .none
        var i = 0
        while i + 18 <= q.count {
            let isCape = q[i + 17] > 0.5
            guard let tex0 = isCape ? cape : skin else { i += 18; continue }
            let tex = shaded(tex0, isCape ? "c" : "s", q[i + 16])
            let tw = CGFloat(tex.width), th = CGFloat(tex.height)
            var pos: [CGPoint] = []
            var uv: [CGPoint] = []
            for k in 0..<4 {
                pos.append(CGPoint(x: CGFloat(q[i + k * 2]), y: CGFloat(q[i + k * 2 + 1])))
                // место текселя в пространстве рисования картинки: строка v сверху → y = высота − v
                uv.append(CGPoint(x: CGFloat(q[i + 8 + k * 2]) * tw, y: th - CGFloat(q[i + 8 + k * 2 + 1]) * th))
            }
            for tri in [[0, 1, 2], [0, 2, 3]] {
                triangle(c, tex, [pos[tri[0]], pos[tri[1]], pos[tri[2]]], [uv[tri[0]], uv[tri[1]], uv[tri[2]]])
            }
            i += 18
        }
        c.restoreGState()
    }

    /// Треугольник p с текстурой: аффинное преобразование, переводящее точки развёртки s в точки окна p.
    private func triangle(_ c: CGContext, _ tex: CGImage, _ p: [CGPoint], _ s: [CGPoint]) {
        let (x1, y1, x2, y2) = (s[1].x - s[0].x, s[1].y - s[0].y, s[2].x - s[0].x, s[2].y - s[0].y)
        let det = x1 * y2 - x2 * y1
        if abs(det) < 1e-9 { return }
        let (u1, v1, u2, v2) = (p[1].x - p[0].x, p[1].y - p[0].y, p[2].x - p[0].x, p[2].y - p[0].y)
        // M·(x1,y1) = (u1,v1), M·(x2,y2) = (u2,v2)
        let a = (u1 * y2 - u2 * y1) / det
        let cc = (u2 * x1 - u1 * x2) / det
        let b = (v1 * y2 - v2 * y1) / det
        let d = (v2 * x1 - v1 * x2) / det
        let tx = p[0].x - a * s[0].x - cc * s[0].y
        let ty = p[0].y - b * s[0].x - d * s[0].y
        c.saveGState()
        let path = CGMutablePath()
        path.addLines(between: p)
        path.closeSubpath()
        c.addPath(path)
        c.clip()
        c.concatenate(CGAffineTransform(a: a, b: b, c: cc, d: d, tx: tx, ty: ty))
        c.draw(tex, in: CGRect(x: 0, y: 0, width: tex.width, height: tex.height))
        c.restoreGState()
    }
}
