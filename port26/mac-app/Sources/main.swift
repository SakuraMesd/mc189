// Cadance26 для macOS (11 Big Sur и новее, Intel и Apple Silicon): окно без системной рамки 1180×664 со своей шапкой,
// как CadanceApp26.exe на Windows. Логика — ядро на Rust (libcadance_core.a), окно — AppKit + Core Graphics.
import AppKit

/// Окно без рамки: прозрачное за ступенчатыми углами, может быть ключевым (ввод в поля), сворачивается в Dock.
final class LauncherWindow: NSWindow {
    override var canBecomeKey: Bool { return true }
    override var canBecomeMain: Bool { return true }

    /// Своих init нет (наследуются все init NSWindow) — настройка здесь.
    static func make() -> LauncherWindow {
        let w = LauncherWindow(contentRect: NSRect(x: 0, y: 0, width: W, height: H), styleMask: [.borderless, .miniaturizable],
                               backing: .buffered, defer: false)
        w.isOpaque = false
        w.backgroundColor = .clear
        w.hasShadow = true
        w.title = "Cadance"
        w.isReleasedWhenClosed = false
        w.center()
        return w
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    var window: LauncherWindow!
    var canvas: Canvas!

    func applicationDidFinishLaunching(_ n: Notification) {
        Fonts.load()
        menu()
        window = LauncherWindow.make()
        canvas = Canvas(frame: NSRect(x: 0, y: 0, width: W, height: H))
        window.contentView = canvas
        window.makeKeyAndOrderFront(nil)
        window.makeFirstResponder(canvas)
        NSApp.activate(ignoringOtherApps: true)
        canvas.start()
        Updates.watch()
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ s: NSApplication) -> Bool { return true }

    /// Щелчок по значку в Dock — окно назад (после окна загрузки оно спрятано, пока идёт игра).
    func applicationShouldHandleReopen(_ s: NSApplication, hasVisibleWindows: Bool) -> Bool {
        window.alphaValue = 1
        window.makeKeyAndOrderFront(nil)
        return true
    }

    /// Меню: «Выйти» (⌘Q) и «Правка» — без него в полях не работают ⌘C, ⌘V, ⌘A.
    func menu() {
        let main = NSMenu()
        let appItem = NSMenuItem()
        main.addItem(appItem)
        let app = NSMenu()
        app.addItem(withTitle: "Свернуть", action: #selector(NSWindow.miniaturize(_:)), keyEquivalent: "m")
        app.addItem(NSMenuItem.separator())
        app.addItem(withTitle: "Выйти из Cadance", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        appItem.submenu = app
        let editItem = NSMenuItem()
        main.addItem(editItem)
        let edit = NSMenu(title: "Правка")
        edit.addItem(withTitle: "Отменить", action: Selector(("undo:")), keyEquivalent: "z")
        edit.addItem(NSMenuItem.separator())
        edit.addItem(withTitle: "Вырезать", action: #selector(NSText.cut(_:)), keyEquivalent: "x")
        edit.addItem(withTitle: "Скопировать", action: #selector(NSText.copy(_:)), keyEquivalent: "c")
        edit.addItem(withTitle: "Вставить", action: #selector(NSText.paste(_:)), keyEquivalent: "v")
        edit.addItem(withTitle: "Выбрать всё", action: #selector(NSText.selectAll(_:)), keyEquivalent: "a")
        editItem.submenu = edit
        NSApp.mainMenu = main
    }
}

/// Новое приложение для Mac: ядро нашло в подписанном списке выпусков запись app_mac новее своей (cad_init → событие
/// notice с update). Самообновления .app нет — предлагаем скачать Cadance26.dmg с сайта.
enum Updates {
    static var offered = false

    static func watch() {
        let prev = Core.onEvent
        Core.onEvent = { e in
            prev?(e)
            if e.str("ev") == "notice", let mac = e.obj("update")?.obj("mac") { offer(mac) }
        }
    }

    static func offer(_ mac: J) {
        guard !offered, let url = URL(string: mac.str("url")), url.scheme == "https" else { return }
        offered = true
        let a = NSAlert()
        a.messageText = "Вышел новый лаунчер Cadance"
        a.informativeText = "Скачай Cadance26.dmg, открой его и перетащи Cadance в «Программы» с заменой. Настройки и вход сохранятся."
        a.addButton(withTitle: "Скачать")
        a.addButton(withTitle: "Позже")
        if a.runModal() == .alertFirstButtonReturn {
            NSWorkspace.shared.open(url)
        }
    }
}

let app = NSApplication.shared
let delegate = AppDelegate()
app.delegate = delegate
app.setActivationPolicy(.regular)
app.run()
