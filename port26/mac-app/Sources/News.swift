// Вкладка «Новости»: список с сайта (ядро: cad_news → port26/launcher26/src/news.rs, источник — блок #news страницы
// mc-ru.org, tools/site_news.py). Ничего не выдумывается: нет сети и нет сохранённой копии — «Новостей пока нет».
// Вид — как у остальных страниц: полупрозрачная панель без размытия, тихие подложки разделов, без анимаций; картинка
// первой новости уменьшается один раз (Tex). Подключение к Screens.swift — README, раздел «Новости».
import AppKit
import ImageIO
import CadanceCore

struct NewsItem {
    let title: String, date: String, when: String, text: String
    let image: String?

    init(_ j: J) {
        title = j.str("title"); date = j.str("date"); when = j.str("when"); text = j.str("text")
        image = j.opt("image")
    }
}

extension Core {
    /// Блокирует (сеть) — звать из Core.bg.
    static func news() -> J { return take(cad_news()) }
}

/// Новости и картинки к ним: грузятся фоном, окно перерисовывается по готовности (changed — в главном потоке).
final class NewsFeed {
    static let shared = NewsFeed()
    /// Не чаще раза в 10 минут: новости пишутся руками, редко.
    static let every: TimeInterval = 600

    private(set) var items: [NewsItem] = []
    /// ядро уже ответило хотя бы раз
    private(set) var loaded = false
    /// показана сохранённая копия (сайт не ответил)
    private(set) var fromCache = false
    private var loading = false
    private var last: Date? = nil
    private var images: [String: CGImage] = [:]
    private var imgLoading: Set<String> = []

    func refresh(_ changed: @escaping () -> Void) {
        if Canvas.offline || loading { return }
        if let l = last, Date().timeIntervalSince(l) < NewsFeed.every { return }
        loading = true
        last = Date()
        Core.bg.async {
            let j = Core.news()
            let list = j.list("items").compactMap { ($0 as? J).map(NewsItem.init) }.filter { !$0.title.isEmpty }
            DispatchQueue.main.async {
                self.loading = false
                self.loaded = true
                // ошибка без копии — прежний список (если был) не стирать
                if j.ok || self.items.isEmpty {
                    self.items = list
                    self.fromCache = j.str("source") == "cache"
                }
                changed()
            }
        }
    }

    /// Картинка новости (только https), уменьшенная при чтении до ~900 пикселей; пока не готова — nil.
    func image(_ url: String, _ changed: @escaping () -> Void) -> CGImage? {
        if let i = images[url] { return i }
        if Canvas.offline || imgLoading.contains(url) { return nil }
        guard let u = URL(string: url), u.scheme == "https" else { return nil }
        imgLoading.insert(url)
        URLSession.shared.dataTask(with: u) { d, _, _ in
            var img: CGImage? = nil
            if let d = d, d.count < (8 << 20), let src = CGImageSourceCreateWithData(d as CFData, nil) {
                let o: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
                                          kCGImageSourceThumbnailMaxPixelSize: 900,
                                          kCGImageSourceCreateThumbnailWithTransform: true]
                img = CGImageSourceCreateThumbnailAtIndex(src, 0, o as CFDictionary)
            }
            DispatchQueue.main.async {
                if let i = img {
                    self.images[url] = i
                    changed()
                }
                // не вышло — не повторять до перезапуска (без картинки новость всё равно видна)
            }
        }.resume()
        return nil
    }
}

/// Панель новостей: та же область, что у прежней заглушки, но до кнопки «Играть».
private let NEWS_RECT = R(116, 96, 1036, 452)

extension Canvas {
    /// Вся вкладка «Новости» (вместо drawNews в Screens.swift).
    func drawNewsFeed(_ p: P) {
        let feed = NewsFeed.shared
        let redraw: () -> Void = { [weak self] in self?.needsDisplay = true }
        feed.refresh(redraw)

        let r = NEWS_RECT
        glass(p, r, 22, tint: hex(0x0c1130, 0.75))
        p.text("Новости", b(22), WHITE, r.minX + 28, r.minY + 24)
        if feed.fromCache {
            let s = "Сайт не ответил — показаны сохранённые"
            p.text(s, f(13), DIM, r.maxX - 28 - width(s, f(13)), r.minY + 31)
        }

        if feed.items.isEmpty {
            if !feed.loaded && !Canvas.offline {
                p.center("Загружаем новости…", sb(18), TEXT, R(r.minX, r.minY + 190, r.width, 28))
            } else {
                p.center("Новостей пока нет", sb(18), TEXT, R(r.minX, r.minY + 190, r.width, 28))
                p.center("Здесь появятся обновления Cadance и режимов", f(14), MUTED, R(r.minX, r.minY + 224, r.width, 22))
            }
            return
        }

        let x0 = r.minX + 28, w0 = r.width - 56, bottom = r.maxY - 24
        var y = r.minY + 70
        y = newsLead(p, feed.items[0], x0, y, w0, redraw) + 14

        // остальные — карточками в две колонки, сколько влезет
        let gap: CGFloat = 14
        let cw = ((w0 - gap) / 2).rounded(.down)
        let rest = Array(feed.items.dropFirst())
        var i = 0
        var cut = false
        while i < rest.count {
            let pair = Array(rest[i..<min(i + 2, rest.count)])
            let h = pair.map { newsCardHeight($0, cw) }.max() ?? 0
            if y + h > bottom - (i + 2 < rest.count ? 22 : 0) {
                cut = true
                break
            }
            for (k, it) in pair.enumerated() {
                newsCard(p, it, R(x0 + CGFloat(k) * (cw + gap), y, cw, h))
            }
            y += h + gap
            i += 2
        }
        if cut {
            p.centerTop("Остальные новости — на mc-ru.org", f(13), DIM, r.minX, r.width, bottom - 16)
        }
    }

    /// Строки, не больше max; последняя — с «…», если текст длиннее.
    private func newsLines(_ s: String, _ font: CTFont, _ w: CGFloat, _ max: Int) -> [String] {
        let all = wrap(s, font, w).filter { !$0.isEmpty }
        if all.count <= max { return all }
        var out = Array(all.prefix(max))
        out[max - 1] = ellipsis(out[max - 1] + "…", font, w)
        return out
    }

    private func newsWhen(_ it: NewsItem) -> String {
        return it.when.isEmpty ? it.date : it.when
    }

    /// Первая (главная) новость: картинка слева (если есть), дата, заголовок, текст. Ответ — нижний край.
    private func newsLead(_ p: P, _ it: NewsItem, _ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ redraw: @escaping () -> Void) -> CGFloat {
        let pad: CGFloat = 18
        let iw: CGFloat = it.image == nil ? 0 : 300, ih: CGFloat = 188
        let tx = x + pad + (iw > 0 ? iw + 22 : 0)
        let tw = x + w - pad - tx
        let title = newsLines(it.title, b(21), tw, 2)
        let text = newsLines(it.text, f(14), tw, 5)
        let th = 20 + CGFloat(title.count) * 27 + (text.isEmpty ? 0 : 8 + CGFloat(text.count) * 20)
        let h = max(iw > 0 ? ih : 0, th) + 2 * pad
        let box = R(x, y, w, h)
        section(p, box)

        if let url = it.image {
            let ir = R(x + pad, y + pad, iw, ih)
            if let img = NewsFeed.shared.image(url, redraw) {
                let small = tex.get("news:\(url):\(iw)x\(ih)", scale, iw, ih) { c in
                    P(c: c).cover(img, R(0, 0, iw, ih), 0.5, 0.5, clip: rounded(R(0, 0, iw, ih), 12))
                }
                p.image(small, ir)
            } else {
                p.round(ir, 12, white(0.06))
            }
            p.ring(ir, 12, white(0.1), 1)
        }

        var ty = y + pad
        p.text(newsWhen(it), md(13), ACCENT, tx, ty)
        ty += 20
        for l in title {
            p.text(l, b(21), WHITE, tx, ty)
            ty += 27
        }
        if !text.isEmpty { ty += 8 }
        for l in text {
            p.text(l, f(14), MUTED, tx, ty)
            ty += 20
        }
        return box.maxY
    }

    private func newsCardHeight(_ it: NewsItem, _ w: CGFloat) -> CGFloat {
        let tw = w - 32
        let t = newsLines(it.title, sb(16), tw, 2).count
        let s = newsLines(it.text, f(13), tw, 3).count
        return 14 + 18 + CGFloat(t) * 21 + (s == 0 ? 0 : 4 + CGFloat(s) * 18) + 14
    }

    /// Остальные новости: дата, заголовок, до трёх строк текста.
    private func newsCard(_ p: P, _ it: NewsItem, _ r: CGRect) {
        section(p, r)
        let x = r.minX + 16, tw = r.width - 32
        var y = r.minY + 14
        p.text(newsWhen(it), md(12), ACCENT, x, y)
        y += 18
        for l in newsLines(it.title, sb(16), tw, 2) {
            p.text(l, sb(16), WHITE, x, y)
            y += 21
        }
        let s = newsLines(it.text, f(13), tw, 3)
        if !s.isEmpty { y += 4 }
        for l in s {
            p.text(l, f(13), MUTED, x, y)
            y += 18
        }
    }
}
