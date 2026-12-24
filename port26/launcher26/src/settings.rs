//! Настройки Cadance26 — settings.json (как load_config/save_config launcher-tauri 1.8.9). Тот же файл ведут remember.rs
//! («remembered», «session») и пока ещё окно main.rs: запись — слиянием, чужие поля не теряются.
use crate::install::{LaunchOpts, Paths, Res};
use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};

/// Наш сервер для клиента 26 (вход через proxy26; порт согласовать с proxy26 — README).
pub const DEFAULT_SERVER: &str = "node.hoka.ink:25591";
pub const MEM_MIN: u32 = 1024;
pub const MEM_MAX: u32 = 8192;
pub const MEM_STEP: u32 = 512;

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
#[serde(default)]
pub struct Settings {
    pub nick: String,
    /// наш адрес хранится пустым: сменится в новом выпуске — подхватится сам
    pub server: String,
    pub remember: bool,
    /// автонастройка качества (-Dhonoka.auto); «Подобрать заново» — fresh()
    pub auto: bool,
    /// выбранный режим (modes.rs)
    pub mode: String,
    /// память игры, МБ: 1024..8192, шаг 512 (выбор игрока; при mem_auto не используется)
    pub mem_mb: u32,
    /// память по компьютеру (auto_mem); ползунок выключает, «Авто» включает
    pub mem_auto: bool,
    /// сборщик мусора: "zgc" | "g1" (выбор игрока; при gc_auto не используется)
    pub gc: String,
    /// сборщик по компьютеру (auto_gc)
    pub gc_auto: bool,
    /// запись Java Flight Recorder в game/bench
    pub jfr: bool,
    /// быстрый запуск (FAST-START26): без ожидания сети, если выпуски проверены при открытии лаунчера, и client.jar без
    /// подписи. false (в settings.json `"fast_start": false`) или CADANCE26_FAST=0 — как раньше.
    pub fast_start: bool,
    /// окно загрузки после «Играть» (ui/boot.rs): false или CADANCE26_BOOT_SCREEN=0 — как раньше
    pub boot_screen: bool,
    /// игра во весь экран без рамки (F11 в игре — обычное окно); по умолчанию — обычное окно на месте лаунчера
    pub game_fullscreen: bool,
    /// AOT-кэш классов Java 25 (aot.rs): по умолчанию выключен; работает только с быстрым запуском (client.jar без
    /// подписи) и G1. CADANCE26_AOT=0 — выключить для всех.
    pub aot_cache: bool,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            nick: String::new(),
            server: DEFAULT_SERVER.into(),
            remember: false,
            auto: true,
            mode: String::new(),
            mem_mb: 4096,
            mem_auto: true,
            gc: "zgc".into(),
            gc_auto: true,
            jfr: false,
            fast_start: true,
            boot_screen: true,
            game_fullscreen: false,
            aot_cache: false,
        }
    }
}

/// Память к ближайшему допустимому (шаг 512).
pub fn mem_fix(mb: u32) -> u32 {
    ((mb.clamp(MEM_MIN, MEM_MAX) + MEM_STEP / 2) / MEM_STEP * MEM_STEP).clamp(MEM_MIN, MEM_MAX)
}

/// Что знаем о компьютере для выбора памяти и сборщика.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Machine {
    /// вся физическая память, МБ (None — не узнали)
    pub ram_mb: Option<u64>,
    /// потоков процессора
    pub threads: usize,
}

/// Класс «16 ГБ»: от него — как раньше (ZGC, вся куча сразу). Windows показывает 15,8…, а ноутбук со встроенной
/// видеокартой, которой BIOS отдал 1,5–2 ГБ, — около 14; поэтому порог 13,5 ГБ.
const BIG_RAM: u64 = 13 * 1024 + 512;

impl Machine {
    /// Один раз за запуск лаунчера.
    pub fn get() -> Machine {
        static M: std::sync::OnceLock<Machine> = std::sync::OnceLock::new();
        *M.get_or_init(|| Machine {
            ram_mb: physical_mb().filter(|&m| m >= 512),
            threads: std::thread::available_parallelism().map_or(4, |n| n.get()),
        })
    }

    /// Куча по памяти компьютера. Живых данных у игры ~0,7–1,1 ГБ (JFR), остальное — запас.
    /// На 8 ГБ с встроенной видеокартой (берёт память у системы) 4 ГБ кучи — подкачка и фризы.
    pub fn auto_mem(&self) -> u32 {
        match self.ram_mb {
            None => 4096, // не узнали — как раньше
            Some(m) if m < 6 * 1024 => 2048,
            Some(m) if m < 11 * 1024 => 2560,
            Some(m) if m < BIG_RAM => 3072,
            Some(_) => 4096,
        }
    }

    /// G1 на слабых (меньше 12 потоков или меньше класса 16 ГБ): сжатые ссылки, нет фоновых потоков ZGC, отнимающих ядра у игры.
    pub fn auto_gc(&self) -> &'static str {
        let big = self.ram_mb.map_or(true, |m| m >= BIG_RAM);
        if self.threads >= 12 && big {
            "zgc"
        } else {
            "g1"
        }
    }

    /// -Xms: на 16 ГБ и больше — вся куча сразу (как раньше), иначе 1 ГБ — растёт по нужде и не держит память зря.
    pub fn xms(&self, mem: u32) -> u32 {
        if self.ram_mb.map_or(true, |m| m >= BIG_RAM) {
            mem
        } else {
            mem.min(1024)
        }
    }
}

/// Физическая память, МБ.
#[cfg(windows)]
pub fn physical_mb() -> Option<u64> {
    #[repr(C)]
    struct Mem {
        len: u32,
        load: u32,
        v: [u64; 7],
    }
    #[link(name = "kernel32")]
    extern "system" {
        fn GlobalMemoryStatusEx(m: *mut Mem) -> i32;
    }
    let mut m = Mem { len: std::mem::size_of::<Mem>() as u32, load: 0, v: [0; 7] };
    // SAFETY: структура MEMORYSTATUSEX по документации, длина заполнена
    (unsafe { GlobalMemoryStatusEx(&mut m) } != 0).then(|| m.v[0] >> 20)
}

#[cfg(target_os = "macos")]
pub fn physical_mb() -> Option<u64> {
    let o = std::process::Command::new("sysctl").args(["-n", "hw.memsize"]).output().ok()?;
    String::from_utf8_lossy(&o.stdout).trim().parse::<u64>().ok().map(|b| b >> 20)
}

#[cfg(not(any(windows, target_os = "macos")))]
pub fn physical_mb() -> Option<u64> {
    let t = std::fs::read_to_string("/proc/meminfo").ok()?;
    let l = t.lines().find(|l| l.starts_with("MemTotal:"))?;
    l.split_whitespace().nth(1)?.parse::<u64>().ok().map(|k| k >> 10)
}

/// Старый settings.json (без mem_auto/gc_auto): 4096 и "zgc" писал прежний лаунчер сам — это «авто»;
/// другое значение двигал игрок — его выбор.
fn migrate(s: &mut Settings, raw: &serde_json::Value) {
    if raw.get("mem_auto").is_none() {
        s.mem_auto = raw.get("mem_mb").and_then(|v| v.as_u64()).map_or(true, |m| m == 4096);
    }
    if raw.get("gc_auto").is_none() {
        s.gc_auto = raw.get("gc").and_then(|v| v.as_str()) != Some("g1");
    }
}

/// exe, рядом с которым ищем server.txt: у игроков exe — распаковщик stub/, он передаёт свой путь в CADANCE_EXE.
fn exe() -> Option<PathBuf> {
    std::env::var_os("CADANCE_EXE")
        .map(PathBuf::from)
        .or_else(|| std::env::current_exe().ok())
}

/// Прежние адреса по умолчанию (локальная проверка) → наш сервер.
fn old_default(s: &str) -> bool {
    // Только пустой: введённый вручную адрес (в т.ч. тестовый 127.0.0.1:25699) — выбор игрока, не подменяем.
    s.trim().is_empty()
}

impl Settings {
    pub fn load(paths: &Paths) -> Self {
        Self::load_from(&paths.root, exe().as_deref())
    }

    pub fn load_from(root: &Path, exe: Option<&Path>) -> Self {
        let raw = std::fs::read(root.join("settings.json"))
            .ok()
            .and_then(|b| serde_json::from_slice::<serde_json::Value>(&b).ok())
            .filter(|v| v.is_object());
        let parsed: Option<Settings> = raw.as_ref().and_then(|v| serde_json::from_value(v.clone()).ok());
        // старые поля переводим, только если файл прочитался целиком: из испорченного — настройки по умолчанию (авто)
        let mut s = match (parsed, &raw) {
            (Some(mut s), Some(v)) => {
                migrate(&mut s, v);
                s
            }
            _ => Settings::default(),
        };
        if old_default(&s.server) {
            s.server = DEFAULT_SERVER.into();
        }
        // server.txt рядом с exe — адрес по умолчанию для раздачи игрокам
        if let Some(t) = exe.and_then(|e| std::fs::read_to_string(e.with_file_name("server.txt")).ok()) {
            let t = t.trim();
            if !t.is_empty() && split_host(t).is_ok() {
                s.server = t.to_string();
            }
        }
        s.mem_mb = mem_fix(s.mem_mb);
        if s.gc != "g1" {
            s.gc = "zgc".into();
        }
        s
    }

    /// Слиянием: поля remember.rs в том же файле не трогаем; наш адрес — пустым.
    pub fn save(&self, paths: &Paths) -> Res<()> {
        std::fs::create_dir_all(&paths.root).map_err(|e| e.to_string())?;
        let f = paths.root.join("settings.json");
        let mut v = std::fs::read(&f)
            .ok()
            .and_then(|b| serde_json::from_slice::<serde_json::Value>(&b).ok())
            .filter(|v| v.is_object())
            .unwrap_or_else(|| serde_json::json!({}));
        if let serde_json::Value::Object(m) = serde_json::to_value(self).unwrap() {
            for (k, x) in m {
                v[k] = x;
            }
        }
        if self.server.trim() == DEFAULT_SERVER {
            v["server"] = "".into();
        }
        v["mem_mb"] = mem_fix(self.mem_mb).into();
        let tmp = f.with_extension("json.part");
        std::fs::write(&tmp, serde_json::to_vec_pretty(&v).unwrap())
            .and_then(|_| std::fs::rename(&tmp, &f))
            .map_err(|e| e.to_string())
    }

    /// «Подобрать заново»: загрузчик (Quality) при следующем запуске подберёт качество с чистого листа.
    pub fn fresh(paths: &Paths) -> Res<()> {
        let g = paths.game();
        std::fs::create_dir_all(&g).map_err(|e| e.to_string())?;
        std::fs::write(g.join(".cadance-auto"), "fresh=1\n").map_err(|e| e.to_string())
    }

    /// Быстрый запуск включён: настройка и не выключен CADANCE26_FAST=0.
    pub fn fast(&self) -> bool {
        self.fast_start && std::env::var("CADANCE26_FAST").as_deref() != Ok("0")
    }

    /// AOT-кэш классов включён: настройка, быстрый запуск (без подписи client.jar классы игры в кэш не попадают)
    /// и не выключен CADANCE26_AOT=0.
    pub fn aot(&self) -> bool {
        self.aot_cache && self.fast() && crate::aot::env_on()
    }

    /// Память для игры: выбор игрока или по компьютеру.
    pub fn mem_on(&self, m: &Machine) -> u32 {
        if self.mem_auto {
            mem_fix(m.auto_mem())
        } else {
            mem_fix(self.mem_mb)
        }
    }

    /// Сборщик для игры: выбор игрока или по компьютеру.
    pub fn gc_on(&self, m: &Machine) -> String {
        if self.gc_auto {
            m.auto_gc().into()
        } else {
            self.gc.clone()
        }
    }

    /// Куда и с чем запускать: свой адрес важнее выбранного режима (как play() Cadance 1.8.9).
    pub fn launch_opts(&self, root: &Path, nick: &str) -> LaunchOpts {
        self.launch_opts_on(root, nick, &Machine::get())
    }

    pub fn launch_opts_on(&self, root: &Path, nick: &str, mach: &Machine) -> LaunchOpts {
        let mut extra = Vec::new();
        let mut server = self.server.trim().to_string();
        if !self.mode.is_empty() {
            let m = crate::modes::pick(root, &self.mode);
            if server == DEFAULT_SERVER && !m.server.is_empty() {
                server = m.server.clone();
            }
            if m.server == server && !m.go.is_empty() {
                extra.push(format!("-Dhonoka.go={}", m.go));
            }
        }
        if let Ok(p) = std::env::var("CADANCE_PILOT") {
            if !p.is_empty()
                && p.len() <= 200
                && p.bytes().all(|b| b.is_ascii_alphanumeric() || b",=._".contains(&b))
            {
                extra.push(format!("-Dhonoka.pilot={p}"));
            }
        }
        LaunchOpts {
            nick: nick.to_string(),
            hosts: hosts(root, &server),
            server,
            mem_mb: self.mem_on(mach),
            xms_mb: mach.xms(self.mem_on(mach)),
            gc: self.gc_on(mach),
            jfr: self.jfr,
            auto: self.auto,
            extra,
            aot: self.aot(),
        }
    }
}

/// «хост:порт» без превращения имени в IP (для --quickPlayMultiplayer): ("play.mc-ru.org", 25565). Без порта — 25565.
pub fn split_host(s: &str) -> Res<(String, u16)> {
    let s = s.trim();
    let bad = || "Проверьте адрес и порт".to_string();
    let (h, port) = if let Some(r) = s.strip_prefix('[') {
        let (h, rest) = r.split_once(']').ok_or_else(bad)?;
        let port = match rest.strip_prefix(':') {
            Some(p) => p.parse().map_err(|_| bad())?,
            None if rest.is_empty() => 25565,
            None => return Err(bad()),
        };
        (h, port)
    } else {
        match s.rsplit_once(':') {
            Some((h, p)) if !h.contains(':') => (h, p.parse().map_err(|_| bad())?),
            Some(_) => return Err(bad()),
            None => (s, 25565),
        }
    };
    if h.is_empty()
        || h.len() > 253
        || port == 0
        || !h.bytes().all(|b| b.is_ascii_alphanumeric() || b".-_:".contains(&b))
    {
        return Err(bad());
    }
    Ok((h.to_lowercase(), port))
}

/// Адрес для игры: имя, как ввели («[v6]:порт» для IPv6).
pub fn quick_play(s: &str) -> Res<String> {
    let (h, p) = split_host(s)?;
    Ok(if h.contains(':') { format!("[{h}]:{p}") } else { format!("{h}:{p}") })
}

/// IP сервера для HOKA26_IP (загрузчик отвечает ключом только своим): первый адрес с портом.
pub fn resolve(s: &str) -> Res<std::net::SocketAddr> {
    use std::net::ToSocketAddrs;
    let (h, p) = split_host(s)?;
    (h.as_str(), p)
        .to_socket_addrs()
        .map_err(|_| "Сервер не найден".to_string())?
        .next()
        .ok_or("Сервер не найден".into())
}

/// HOKA26_HOSTS: выбранный адрес, наш по умолчанию и адреса всех режимов (хост:порт, без повторов).
pub fn hosts(root: &Path, server: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    let all = std::iter::once(server.to_string())
        .chain(std::iter::once(DEFAULT_SERVER.to_string()))
        .chain(crate::modes::known(root).into_iter().map(|m| m.server));
    for s in all {
        if let Ok(q) = quick_play(&s) {
            if !out.contains(&q) {
                out.push(q);
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hosts_by_name() {
        assert_eq!(split_host("Play.mc-ru.org:25565").unwrap(), ("play.mc-ru.org".into(), 25565));
        assert_eq!(split_host("mc-ru.org").unwrap(), ("mc-ru.org".into(), 25565));
        assert_eq!(quick_play("[::1]:25699").unwrap(), "[::1]:25699");
        assert_eq!(quick_play("10.0.0.5:1").unwrap(), "10.0.0.5:1");
        for b in ["", "a b:1", "x:0", "x:99999", "::1:5", "x:y", "[::1]x"] {
            assert!(split_host(b).is_err(), "{b}");
        }
        assert_eq!(resolve("127.0.0.1:25699").unwrap().to_string(), "127.0.0.1:25699");
        assert_eq!(mem_fix(100), 1024);
        assert_eq!(mem_fix(3000), 3072);
        assert_eq!(mem_fix(99999), 8192);
    }

    /// Память, сборщик и -Xms по компьютеру.
    #[test]
    fn machine_choice() {
        let gb = |g: u64| Some(g * 1024 - 200); // Windows показывает чуть меньше
        for (ram, threads, mem, gc, xms) in [
            (gb(4), 4, 2048, "g1", 1024),
            (gb(8), 4, 2560, "g1", 1024),
            (gb(8), 8, 2560, "g1", 1024),
            (gb(8), 16, 2560, "g1", 1024),
            (gb(12), 12, 3072, "g1", 1024),
            (gb(16), 8, 4096, "g1", 4096),
            (gb(16), 12, 4096, "zgc", 4096),
            (gb(32), 16, 4096, "zgc", 4096),
            (gb(64), 32, 4096, "zgc", 4096),
            (None, 16, 4096, "zgc", 4096),
            (None, 4, 4096, "g1", 4096),
        ] {
            let m = Machine { ram_mb: ram, threads };
            assert_eq!((m.auto_mem(), m.auto_gc(), m.xms(m.auto_mem())), (mem, gc, xms), "{m:?}");
            assert_eq!(mem_fix(mem), mem);
            // авто в опциях запуска; выбор игрока важнее, -Xms не больше -Xmx
            let root = std::env::temp_dir();
            let o = Settings::default().launch_opts_on(&root, "x", &m);
            assert_eq!((o.mem_mb, o.gc.as_str(), o.xms_mb), (mem, gc, xms));
            let s = Settings { mem_mb: 1536, mem_auto: false, gc: "zgc".into(), gc_auto: false, ..Default::default() };
            let o = s.launch_opts_on(&root, "x", &m);
            assert_eq!((o.mem_mb, o.gc.as_str()), (1536, "zgc"));
            assert!(o.xms_mb <= o.mem_mb && o.xms_mb >= 1024);
        }
        let m = Machine::get();
        assert!(m.threads >= 1 && m.ram_mb.is_some(), "{m:?}");
    }

    /// Старый settings.json: 4096/"zgc" писал прежний лаунчер — авто; другое — выбор игрока. Новые поля сохраняются.
    #[test]
    fn mem_gc_migrate() {
        let root = std::env::temp_dir().join(format!("cadance26-migrate-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        std::fs::create_dir_all(&root).unwrap();
        let paths = Paths { root: root.clone() };
        let f = root.join("settings.json");
        let s = Settings::load_from(&root, None);
        assert!(s.mem_auto && s.gc_auto);
        for (json, mem_auto, gc_auto, mem, gc) in [
            (serde_json::json!({"nick": "a", "mem_mb": 4096, "gc": "zgc"}), true, true, 4096, "zgc"),
            (serde_json::json!({"nick": "a", "mem_mb": 3072, "gc": "zgc"}), false, true, 3072, "zgc"),
            (serde_json::json!({"nick": "a", "mem_mb": 4096, "gc": "g1"}), true, false, 4096, "g1"),
            (serde_json::json!({"nick": "a", "mem_mb": 6000, "gc": "g1"}), false, false, 6144, "g1"),
            (serde_json::json!({"nick": "a"}), true, true, 4096, "zgc"),
            (serde_json::json!({"mem_mb": 4096, "mem_auto": false, "gc": "zgc", "gc_auto": false}), false, false, 4096, "zgc"),
            (serde_json::json!({"mem_mb": 2048, "mem_auto": true, "gc": "g1", "gc_auto": true}), true, true, 2048, "g1"),
        ] {
            std::fs::write(&f, json.to_string()).unwrap();
            let s = Settings::load_from(&root, None);
            assert_eq!((s.mem_auto, s.gc_auto, s.mem_mb, s.gc.as_str()), (mem_auto, gc_auto, mem, gc), "{json}");
            s.save(&paths).unwrap();
            let v: serde_json::Value = serde_json::from_slice(&std::fs::read(&f).unwrap()).unwrap();
            assert_eq!((v["mem_auto"].as_bool(), v["gc_auto"].as_bool()), (Some(mem_auto), Some(gc_auto)));
            assert_eq!(Settings::load_from(&root, None), s, "после сохранения то же");
        }
        let _ = std::fs::remove_dir_all(&root);
    }

    /// Наш адрес на диске пустой, свой цел (и тестовый локальный тоже), server.txt рядом с exe важнее.
    #[test]
    fn server_kept() {
        let root = std::env::temp_dir().join(format!("cadance26-settings-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        std::fs::create_dir_all(&root).unwrap();
        let paths = Paths { root: root.clone() };
        let f = root.join("settings.json");
        for (old, now, disk) in [
            ("127.0.0.1:25699", "127.0.0.1:25699", "127.0.0.1:25699"),
            ("", DEFAULT_SERVER, ""),
            ("10.0.0.5:25565", "10.0.0.5:25565", "10.0.0.5:25565"),
        ] {
            std::fs::write(&f, serde_json::json!({"nick": "Zz_probe", "server": old, "remembered": ["zz_probe"], "mem_mb": 3000}).to_string()).unwrap();
            let s = Settings::load_from(&root, None);
            assert_eq!((s.server.as_str(), s.mem_mb), (now, 3072));
            s.save(&paths).unwrap();
            let v: serde_json::Value = serde_json::from_slice(&std::fs::read(&f).unwrap()).unwrap();
            assert_eq!((v["server"].as_str(), v["nick"].as_str(), v["remembered"][0].as_str()), (Some(disk), Some("Zz_probe"), Some("zz_probe")));
        }
        let exe = root.join("bin").join("Cadance26.exe");
        std::fs::create_dir_all(exe.parent().unwrap()).unwrap();
        std::fs::write(exe.with_file_name("server.txt"), "test.mc-ru.org:25570\n").unwrap();
        assert_eq!(Settings::load_from(&root, Some(&exe)).server, "test.mc-ru.org:25570");
        std::fs::write(exe.with_file_name("server.txt"), "мусор адрес").unwrap();
        assert_eq!(Settings::load_from(&root, Some(&exe)).server, "10.0.0.5:25565");
        // опции запуска: адрес режима, переход go, список доверенных
        std::fs::create_dir_all(root.join("launcher")).unwrap();
        std::fs::write(
            root.join("launcher/modes26.json"),
            r#"{"modes":[{"id":"sao","name":"Лобби","server":"play.mc-ru.org:25565","go":""},{"id":"cham","name":"Хамелеон","server":"cham.mc-ru.org:25565","go":"cham"}]}"#,
        )
        .unwrap();
        let s = Settings { mode: "cham".into(), gc: "g1".into(), gc_auto: false, ..Default::default() };
        let o = s.launch_opts(&root, "Zz_probe");
        assert_eq!((o.server.as_str(), o.extra.as_slice(), o.gc.as_str()), ("cham.mc-ru.org:25565", &["-Dhonoka.go=cham".to_string()][..], "g1"));
        assert_eq!(o.hosts, ["cham.mc-ru.org:25565", DEFAULT_SERVER, "play.mc-ru.org:25565"]);
        let o = Settings { server: "10.0.0.5:1".into(), ..s }.launch_opts(&root, "Zz_probe");
        assert!(o.server == "10.0.0.5:1" && o.extra.is_empty() && o.hosts[0] == "10.0.0.5:1");
        Settings::fresh(&paths).unwrap();
        assert_eq!(std::fs::read_to_string(root.join("game/.cadance-auto")).unwrap(), "fresh=1\n");
        let _ = std::fs::remove_dir_all(&root);
    }
}
