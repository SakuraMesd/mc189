// Скин игрока в профиле — плоско, спереди (без вращения и 3D): голова, тело, руки, ноги и второй слой из
// развёртки 64×64 (или старой 64×32). Текстуру даёт ядро (cad_hero_texture), здесь только раскладка.
import AppKit

final class SkinFlat {
    var skin: CGImage? = nil
    var slim = false
    private var parts: [String: CGImage] = [:]

    /// Скин из game/ (после смены скина — снова). Без ядра (снимки экрана) — силуэт.
    func load(offline: Bool) {
        parts.removeAll()
        if offline {
            skin = nil
            return
        }
        skin = Core.heroTexture(0)
        slim = Core.heroInfo().bool("slim")
    }

    private func part(_ x: Int, _ y: Int, _ w: Int, _ h: Int, mirror: Bool = false) -> CGImage? {
        guard let s = skin else { return nil }
        let k = s.width / 64
        let key = "\(x),\(y),\(w),\(h),\(mirror)"
        if let p = parts[key] { return p }
        guard y * k + h * k <= s.height, let crop = s.cropping(to: CGRect(x: x * k, y: y * k, width: w * k, height: h * k)) else { return nil }
        var out = crop
        if mirror {
            let c = bitmap(crop.width, crop.height)
            c.translateBy(x: CGFloat(crop.width), y: 0)
            c.scaleBy(x: -1, y: 1)
            c.draw(crop, in: CGRect(x: 0, y: 0, width: crop.width, height: crop.height))
            out = c.makeImage() ?? crop
        }
        parts[key] = out
        return out
    }

    /// Фигура 16×32 «единиц» по центру прямоугольника r.
    func draw(_ p: P, _ r: CGRect) {
        let u = floor(min(r.width / 16, r.height / 32))
        let ox = (r.midX - 8 * u).rounded(), oy = (r.midY - 16 * u).rounded()
        func at(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat) -> CGRect { return R(ox + x * u, oy + y * u, w * u, h * u) }
        guard let s = skin else {
            // нет скина — мягкий силуэт
            let col = white(0.16)
            p.round(at(4, 0, 8, 8), 2 * u / 2, col)
            p.round(at(4, 8.3, 8, 11.7), u / 2, col)
            p.round(at(0.6, 8.3, 3.1, 11.4), u / 2, col)
            p.round(at(12.3, 8.3, 3.1, 11.4), u / 2, col)
            p.round(at(4, 20.3, 3.85, 11.7), u / 2, col)
            p.round(at(8.15, 20.3, 3.85, 11.7), u / 2, col)
            return
        }
        let old = s.height * 2 == s.width
        let aw = slim ? 3 : 4
        let awf = CGFloat(aw)
        // (развёртка x, y, w, h; второй слой x, y; место на фигуре x, y; зеркало для старых скинов)
        typealias Piece = (Int, Int, Int, Int, Int?, Int?, CGFloat, CGFloat, Bool)
        var list: [Piece] = [
            (8, 8, 8, 8, 40, 8, 4, 0, false),                         // голова, шляпа
            (20, 20, 8, 12, old ? nil : 20, old ? nil : 36, 4, 8, false), // тело
            (44, 20, aw, 12, old ? nil : 44, old ? nil : 36, 4 - awf, 8, false), // правая рука (слева на экране)
            (4, 20, 4, 12, old ? nil : 4, old ? nil : 36, 4, 20, false),   // правая нога
        ]
        if old {
            list.append((44, 20, aw, 12, nil, nil, 12, 8, true))
            list.append((4, 20, 4, 12, nil, nil, 8, 20, true))
        } else {
            list.append((36, 52, aw, 12, 52, 52, 12, 8, false))
            list.append((20, 52, 4, 12, 4, 52, 8, 20, false))
        }
        p.c.saveGState()
        // мягкая тень под фигурой
        p.c.setShadow(offset: CGSize(width: 0, height: -6), blur: 18, color: black(0.45))
        p.c.beginTransparencyLayer(auxiliaryInfo: nil)
        for (x, y, w, h, lx, ly, dx, dy, mir) in list {
            let dst = at(dx, dy, CGFloat(w), CGFloat(h))
            if let img = part(x, y, w, h, mirror: mir) { p.image(img, dst, smooth: false) }
            if let lx = lx, let ly = ly, let ov = part(lx, ly, w, h, mirror: mir) {
                // второй слой чуть крупнее — как в игре
                p.image(ov, dst.insetBy(dx: -u * 0.25, dy: -u * 0.25), smooth: false)
            }
        }
        p.c.endTransparencyLayer()
        p.c.restoreGState()
    }
}
