// Самообновление приложения (README «Самообновление»): ядро нашло в подписанном списке выпусков app_mac новее своего
// (событие notice при запуске или cad_mac_check) → спросить → скачать с ходом загрузки (cad_mac_download, sha256 и
// размер сверяет ядро) → cad_mac_apply запускает помощника apply.sh → окно выходит; помощник меняет приложение на месте
// и открывает его снова. Не вышло — прежнее приложение остаётся, причину покажем при следующем запуске (cad_mac_state).
// Вся логика — в ядре (launcher26/src/macupd.rs) и в port26/mac-app/update.sh; здесь только окна.
//
// Подключение (в существующих файлах, см. README): main.swift — вместо `Updates.watch()` звать `MacUpdate.watch()`;
// по желанию кнопка «Проверить обновления» в настройках — `MacUpdate.checkNow()`.
import AppKit
import CadanceCore

enum MacUpdate {
    /// уже спрашивали в этом запуске (повторные notice не открывают новых окон)
    static var asked = false
    static var busy = false
    static var panel: NSPanel? = nil
    static var bar: NSProgressIndicator? = nil
    static var label: NSTextField? = nil

    /// Один раз после canvas.start(): события notice → предложение; итог прошлой замены — сообщение об ошибке.
    static func watch() {
        let prev = Core.onEvent
        Core.onEvent = { e in
            prev?(e)
            if e.str("ev") == "notice", let u = e.obj("update"), u.bool("newer"), let mac = u.obj("mac") { offer(mac) }
        }
        let st = Core.take(cad_mac_state())
        if let last = st.obj("last"), !last.bool("ok") {
            let a = NSAlert()
            a.messageText = "Не получилось обновить лаунчер"
            a.informativeText = "\(last.str("why")).\nПрежний лаунчер на месте. Можно попробовать ещё раз или скачать Cadance26.dmg вручную."
            a.addButton(withTitle: "Понятно")
            a.runModal()
        }
    }

    /// «Проверить обновления» (сеть — в фоне).
    static func checkNow() {
        Core.bg.async {
            let r = Core.take(cad_mac_check())
            DispatchQueue.main.async {
                if let mac = r.obj("mac"), r.bool("newer") {
                    asked = false
                    offer(mac)
                    return
                }
                let a = NSAlert()
                a.messageText = r.ok ? "У тебя последний выпуск лаунчера" : "Не удалось проверить обновления"
                a.informativeText = r.ok ? "Выпуск \(r.int("build") ?? 0)." : r.str("error")
                a.addButton(withTitle: "Понятно")
                a.runModal()
            }
        }
    }

    static func offer(_ mac: J) {
        guard !asked, !busy else { return }
        asked = true
        let a = NSAlert()
        a.messageText = "Вышел новый лаунчер Cadance (выпуск \(mac.int("build") ?? 0))"
        a.informativeText = "Обновить сейчас? Cadance скачает его (\(mb(UInt64(mac.int("size") ?? 0))) МБ), закроется и через несколько секунд откроется уже новым. Вход и настройки сохранятся."
        a.addButton(withTitle: "Обновить")
        a.addButton(withTitle: "Позже")
        a.addButton(withTitle: "Скачать вручную")
        switch a.runModal() {
        case .alertFirstButtonReturn: start(mac)
        case .alertThirdButtonReturn: manual(mac)
        default: break
        }
    }

    static func manual(_ mac: J) {
        if let u = URL(string: mac.str("url")), u.scheme == "https" { NSWorkspace.shared.open(u) }
    }

    static func start(_ mac: J) {
        busy = true
        showProgress()
        Core.bg.async {
            // C-функция без захвата: ход — в главный поток статиком
            let cb: cad_progress = { _, done, total in
                DispatchQueue.main.async { MacUpdate.progress(done, total) }
            }
            let r = Core.take(cad_mac_download(cb, nil))
            DispatchQueue.main.async {
                guard r.ok else { failed(r.str("error"), mac); return }
                label?.stringValue = "Ставлю новый лаунчер — Cadance сейчас закроется и откроется снова…"
                bar?.isIndeterminate = true
                bar?.startAnimation(nil)
                let ap = Core.take(cad_mac_apply(Bundle.main.bundlePath))
                if ap.ok {
                    NSApp.terminate(nil)
                } else {
                    failed(ap.str("error"), mac)
                }
            }
        }
    }

    static func mb(_ b: UInt64) -> String { return String(format: "%.1f", Double(b) / 1048576) }

    static func progress(_ done: UInt64, _ total: UInt64) {
        guard let bar = bar else { return }
        bar.doubleValue = total > 0 ? Double(done) / Double(total) : 0
        label?.stringValue = "Скачиваю новый лаунчер… \(mb(done)) из \(mb(total)) МБ"
    }

    static func showProgress() {
        let p = NSPanel(contentRect: NSRect(x: 0, y: 0, width: 420, height: 100), styleMask: [.titled], backing: .buffered, defer: false)
        p.title = "Обновление Cadance"
        p.isReleasedWhenClosed = false
        p.level = .floating
        let l = NSTextField(labelWithString: "Скачиваю новый лаунчер…")
        l.frame = NSRect(x: 20, y: 58, width: 380, height: 20)
        l.lineBreakMode = .byTruncatingTail
        let b = NSProgressIndicator(frame: NSRect(x: 20, y: 26, width: 380, height: 20))
        b.style = .bar
        b.isIndeterminate = false
        b.minValue = 0
        b.maxValue = 1
        p.contentView?.addSubview(l)
        p.contentView?.addSubview(b)
        p.center()
        p.makeKeyAndOrderFront(nil)
        panel = p
        bar = b
        label = l
    }

    static func hideProgress() {
        panel?.orderOut(nil)
        panel = nil
        bar = nil
        label = nil
    }

    static func failed(_ why: String, _ mac: J) {
        hideProgress()
        busy = false
        let a = NSAlert()
        a.messageText = "Не получилось обновить лаунчер"
        a.informativeText = why.isEmpty ? "Неизвестная ошибка." : why
        a.addButton(withTitle: "Скачать вручную")
        a.addButton(withTitle: "Закрыть")
        if a.runModal() == .alertFirstButtonReturn { manual(mac) }
    }
}
