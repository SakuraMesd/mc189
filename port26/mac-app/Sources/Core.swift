// Мост к ядру на Rust (libcadance_core.a, C API port26/launcher26/src/capi.rs, заголовок core/cadance_core.h).
// Вся логика лаунчера — там; здесь только вызовы и разбор JSON. Долгие вызовы (вход, регистрация, отчёт, обновления) —
// из фоновой очереди (Core.bg), ответ — в главную.
import Foundation
import CoreGraphics
import CadanceCore

typealias J = [String: Any]

extension Dictionary where Key == String, Value == Any {
    func str(_ k: String) -> String { return self[k] as? String ?? "" }
    func opt(_ k: String) -> String? { return self[k] as? String }
    func bool(_ k: String) -> Bool { return (self[k] as? NSNumber)?.boolValue ?? false }
    func num(_ k: String) -> Double { return (self[k] as? NSNumber)?.doubleValue ?? 0 }
    func int(_ k: String) -> Int? { return (self[k] as? NSNumber)?.intValue }
    func obj(_ k: String) -> J? { return self[k] as? J }
    func list(_ k: String) -> [Any] { return self[k] as? [Any] ?? [] }
    var ok: Bool { return bool("ok") }
}

struct Mode {
    let id: String, name: String, desc: String, image: String
    let online: Int?

    init(_ j: J) {
        id = j.str("id"); name = j.str("name"); desc = j.str("desc"); image = j.str("image")
        online = j.int("online")
    }
}

struct Trouble {
    let title: String, text: String, action: String
    init(_ j: J) {
        title = j.str("title"); text = j.str("text"); action = j.str("action")
    }
}

/// Снимок cad_state.
struct RunState {
    var busy = false, wait = false, boot = false
    var status = ""
    var done = 0, total = 0
    var trouble: Trouble? = nil
    var session: String? = nil

    init() {}
    init(_ j: J) {
        busy = j.bool("busy"); wait = j.bool("wait"); boot = j.bool("boot")
        status = j.str("status")
        done = j.int("done") ?? 0; total = j.int("total") ?? 0
        if let t = j.obj("trouble") { trouble = Trouble(t) }
        session = j.opt("session")
    }
}

enum Core {
    static let bg = DispatchQueue(label: "cadance.core", qos: .userInitiated, attributes: .concurrent)
    /// События ядра (уже в главном потоке).
    static var onEvent: ((J) -> Void)? = nil

    static func take(_ p: UnsafeMutablePointer<CChar>?) -> J {
        guard let p = p else { return ["ok": false, "error": "ядро не ответило"] }
        defer { cad_free(p) }
        let s = String(cString: p)
        guard let d = s.data(using: .utf8), let o = (try? JSONSerialization.jsonObject(with: d, options: [])) as? J else {
            return ["ok": false, "error": "ядро ответило не JSON"]
        }
        return o
    }

    /// Запуск ядра: папка данных по умолчанию (~/Library/Application Support/Cadance26), загрузчик — из Resources.
    static func start() -> J {
        let res = Bundle.main.resourcePath ?? ""
        let cb: cad_callback = { _, s in
            guard let s = s else { return }
            let text = String(cString: s)
            guard let d = text.data(using: .utf8), let o = (try? JSONSerialization.jsonObject(with: d, options: [])) as? J else { return }
            DispatchQueue.main.async { Core.onEvent?(o) }
        }
        // CADANCE26_HOME — своя папка (проверки), как у Windows
        let root = ProcessInfo.processInfo.environment["CADANCE26_HOME"] ?? ""
        return take(cad_init(root, res, cb, nil))
    }

    static func version() -> J { return take(cad_version()) }
    static func state() -> RunState { return RunState(take(cad_state())) }
    static func log(_ n: Int) -> [String] { return take(cad_log(UInt32(n))).list("lines").compactMap { $0 as? String } }
    static func accounts() -> J { return take(cad_accounts()) }
    static func hasKey(_ nick: String) -> Bool { return cad_has_key(nick) == 1 }
    static func login(_ n: String, _ p: String) -> J { return take(cad_login(n, p)) }
    static func register(_ n: String, _ p: String, _ r: String) -> J { return take(cad_register(n, p, r)) }
    static func changePass(_ o: String, _ p: String, _ r: String) -> J { return take(cad_change_pass(o, p, r)) }
    static func forget(_ n: String) -> J { return take(cad_forget(n)) }
    static func logout() -> J { return take(cad_logout()) }
    static func settings() -> J { return take(cad_settings_get()) }
    static func set(_ patch: J) -> J {
        let d = (try? JSONSerialization.data(withJSONObject: patch, options: [])) ?? Data("{}".utf8)
        return take(cad_settings_set(String(data: d, encoding: .utf8) ?? "{}"))
    }
    static func modes() -> (modes: [Mode], chosen: String) {
        let j = take(cad_modes())
        return (j.list("modes").compactMap { ($0 as? J).map(Mode.init) }, j.str("chosen"))
    }
    static func play(mode: String, win: String?) -> J {
        var a: J = ["mode": mode]
        if let w = win { a["win"] = w }
        let d = (try? JSONSerialization.data(withJSONObject: a, options: [])) ?? Data("{}".utf8)
        return take(cad_play(String(data: d, encoding: .utf8) ?? "{}"))
    }
    static func cancel() -> J { return take(cad_cancel()) }
    static func boot() -> J { return take(cad_boot()) }
    static func repair() -> J { return take(cad_repair()) }
    static func report() -> J { return take(cad_report()) }
    static func troubleClose() { _ = take(cad_trouble_close()) }
    static func openGameDir() { _ = take(cad_open_game_dir()) }
    static func skinSet(_ path: String, cape: Bool) -> J { return take(cad_skin_set(path, cape ? 1 : 0)) }
    static func skinClear(cape: Bool) { _ = take(cad_skin_clear(cape ? 1 : 0)) }
    static func skinSlim(_ on: Bool) -> J { return take(cad_skin_slim(on ? 1 : 0)) }
    static func heroInfo() -> J { return take(cad_hero_info()) }
    static func update() -> J { return take(cad_update()) }

    /// Текстура героя (0 — скин, 1 — плащ) как CGImage, или nil.
    static func heroTexture(_ which: Int32) -> CGImage? {
        var w: UInt32 = 0, h: UInt32 = 0
        var len: Int = 0
        guard let p = cad_hero_texture(which, &w, &h, &len) else { return nil }
        defer { cad_free_bytes(p, len) }
        let data = Data(bytes: p, count: len) as CFData
        guard let prov = CGDataProvider(data: data) else { return nil }
        return CGImage(width: Int(w), height: Int(h), bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: Int(w) * 4, space: srgb,
                       bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.last.rawValue), provider: prov, decode: nil,
                       shouldInterpolate: false, intent: .defaultIntent)
    }

    /// Грани модели (по 18 чисел, см. cad_hero_scene).
    static func heroScene(mode: Int32, slim: Bool, cape: Bool, t: Float, look: (Float, Float), rect: CGRect) -> [Float] {
        var buf = [Float](repeating: 0, count: 96 * 18)
        let n = buf.withUnsafeMutableBufferPointer { bp -> Int in
            return Int(cad_hero_scene(mode, slim ? 1 : 0, cape ? 1 : 0, t, look.0, look.1, Float(rect.minX), Float(rect.minY),
                                      Float(rect.width), Float(rect.height), bp.baseAddress, 96))
        }
        return Array(buf[0..<(n * 18)])
    }

    static func heroLook(_ p: CGPoint, _ rect: CGRect) -> (Float, Float) {
        var o: [Float] = [0, 0]
        o.withUnsafeMutableBufferPointer { bp in
            cad_hero_look(Float(p.x), Float(p.y), Float(rect.minX), Float(rect.minY), Float(rect.width), Float(rect.height), bp.baseAddress)
        }
        return (o[0], o[1])
    }
}
