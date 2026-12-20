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
    /// память игры, МБ: 1024..8192, шаг 512
    pub mem_mb: u32,
    /// сборщик мусора: "zgc" | "g1"
    pub gc: String,
    /// запись Java Flight Recorder в game/bench
    pub jfr: bool,
    /// быстрый запуск (FAST-START26): без ожидания сети, если выпуски проверены при открытии лаунчера, и client.jar без
    /// подписи. false (в settings.json `"fast_start": false`) или CADANCE26_FAST=0 — как раньше.
    pub fast_start: bool,
    /// окно загрузки после «Играть» (ui/boot.rs): false или CADANCE26_BOOT_SCREEN=0 — как раньше
    pub boot_screen: bool,
    /// игра во весь экран без рамки (F11 в игре — обычное окно); по умолчанию — обычное окно на месте лаунчера
    pub game_fullscreen: bool,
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
            gc: "zgc".into(),
            jfr: false,
            fast_start: true,
            boot_screen: true,
            game_fullscreen: false,
        }
    }
}

/// Память к ближайшему допустимому (шаг 512).
pub fn mem_fix(mb: u32) -> u32 {
    ((mb.clamp(MEM_MIN, MEM_MAX) + MEM_STEP / 2) / MEM_STEP * MEM_STEP).clamp(MEM_MIN, MEM_MAX)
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
        let mut s: Settings = std::fs::read(root.join("settings.json"))
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default();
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

    /// Куда и с чем запускать: свой адрес важнее выбранного режима (как play() Cadance 1.8.9).
    pub fn launch_opts(&self, root: &Path, nick: &str) -> LaunchOpts {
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
            mem_mb: mem_fix(self.mem_mb),
            gc: self.gc.clone(),
            jfr: self.jfr,
            auto: self.auto,
            extra,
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
        let s = Settings { mode: "cham".into(), gc: "g1".into(), ..Default::default() };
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
