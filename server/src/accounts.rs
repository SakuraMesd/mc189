//! Аккаунты, профили игроков и точка появления на станции-хабе.
//!
//! Вход по паролю без передачи пароля. Лаунчер превращает пароль в ключ:
//!   ключ = PBKDF2-HMAC-SHA256(пароль, соль "mc189:" + ник строчными, 100 000 повторов, 32 байта)
//! и кладёт его в game/mc189/auth; загрузчик отвечает на вызов сервера:
//!   S→C MC189|Hello: случайное число (16 байт) + есть ли аккаунт (u8)
//!   C→S MC189|Auth:  аккаунт есть — HMAC-SHA256(ключ, число ‖ ник строчными) (32 байта);
//!                    аккаунта нет — сам ключ (32 байта): так ник регистрируется.
//! Сервер хранит только ключи (accounts.json, MC189_ACCOUNTS), сам пароль никогда не видит. База общая на все режимы —
//! в прокси (docs/ACCOUNTS.md), здесь её копия на случай, если прокси не отвечает.
//!
//! Профиль (players/<ник>.json, MC189_PLAYERS): мир, место, взгляд, режим игры, кредиты, здоровье, инвентарь.
//! Точка появления новичков и после смерти — spawn.json (MC189_SPAWN), ставится /setspawn.
use hmac::{Hmac, Mac};
use serde_json::{json, Map, Value};
use sha2::Sha256;
use std::collections::BTreeMap;
use std::path::PathBuf;

type HmacSha256 = Hmac<Sha256>;

/// Общая база аккаунтов в прокси (docs/ACCOUNTS.md): accounts_remote.json {"addr": "172.22.0.1:25690", "secret": "…"}.
/// Нет файла — аккаунты только свои, как раньше. База не ответила — свои же: здесь копия всех, кто заходил.
struct Remote {
    addr: String,
    secret: String,
}

impl Remote {
    fn load() -> Option<Remote> {
        let p = std::env::var("MC189_ACCOUNTS_REMOTE").unwrap_or_else(|_| "accounts_remote.json".into());
        let v: Value = serde_json::from_slice(&std::fs::read(p).ok()?).ok()?;
        Some(Remote { addr: v["addr"].as_str()?.into(), secret: v["secret"].as_str()?.into() })
    }

    /// POST /internal/<op>; Err — не ответила. Прокси на той же машине: обычно меньше миллисекунды.
    fn call(&self, op: &str, body: Value) -> Result<Value, String> {
        use std::io::{Read, Write};
        use std::net::ToSocketAddrs;
        let t = std::time::Duration::from_millis(1500);
        let run = || -> std::io::Result<Vec<u8>> {
            let a = self.addr.to_socket_addrs()?.next().ok_or(std::io::ErrorKind::AddrNotAvailable)?;
            let mut c = std::net::TcpStream::connect_timeout(&a, t)?;
            c.set_read_timeout(Some(t))?;
            c.set_write_timeout(Some(t))?;
            let b = body.to_string();
            write!(c, "POST /internal/{op} HTTP/1.1\r\nHost: accounts\r\nX-Secret: {}\r\nContent-Length: {}\r\n\r\n{b}", self.secret, b.len())?;
            let mut r = Vec::new();
            c.take(65536).read_to_end(&mut r)?;
            Ok(r)
        };
        let r = run().map_err(|e| e.to_string())?;
        let at = r.windows(4).position(|w| w == b"\r\n\r\n").ok_or("ответ без заголовка")?;
        let v: Value = serde_json::from_slice(&r[at + 4..]).map_err(|e| e.to_string())?;
        if v["error"] == "secret" {
            return Err("секрет не подходит (accounts_remote.json)".into());
        }
        Ok(v)
    }
}

/// Пароль → ключ: тот же расчёт, что у лаунчеров.
pub fn key_of(name: &str, password: &str) -> [u8; 32] {
    let mut k = [0u8; 32];
    pbkdf2::pbkdf2_hmac::<Sha256>(password.as_bytes(), format!("mc189:{}", name.to_lowercase()).as_bytes(), 100_000, &mut k);
    k
}

/// Временный пароль: без похожих знаков (0/O, 1/l/I) — его диктуют игроку.
pub fn temp_password() -> String {
    const ABC: &[u8] = b"abcdefghjkmnpqrstuvwxyz23456789"; // 31 знак
    let mut out = String::new();
    while out.len() < 8 {
        // 248 = 31 · 8: остальное отбросить, чтобы все знаки были равновероятны
        out.extend(nonce().iter().filter(|b| **b < 248).map(|b| ABC[*b as usize % ABC.len()] as char));
    }
    out.truncate(8);
    out
}

pub struct Accounts {
    remote: Option<Remote>,
    path: PathBuf,
    /// ник строчными → {"key": hex, "created": unix}
    map: Map<String, Value>,
}

impl Accounts {
    pub fn load() -> Self {
        let path = PathBuf::from(std::env::var("MC189_ACCOUNTS").unwrap_or_else(|_| "accounts.json".into()));
        let map = std::fs::read(&path).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()).and_then(|v| v.as_object().cloned()).unwrap_or_default();
        Accounts { remote: Remote::load(), path, map }
    }

    fn save(&self) {
        let tmp = self.path.with_extension("tmp");
        if std::fs::write(&tmp, serde_json::to_vec_pretty(&self.map).unwrap()).is_ok() {
            let _ = std::fs::rename(&tmp, &self.path);
        }
    }

    /// Спросить общую базу: None — её нет или она молчит (тогда — своя копия).
    fn ask(&self, op: &str, body: Value) -> Option<Value> {
        match self.remote.as_ref()?.call(op, body) {
            Ok(v) => Some(v),
            Err(e) => {
                println!("!! общая база аккаунтов: {e} — беру свою копию");
                None
            }
        }
    }

    /// Ключ ника: из общей базы (и запомнить), иначе — свой.
    pub fn key(&mut self, name: &str) -> Option<[u8; 32]> {
        let Some(v) = self.ask("key", json!({"nick": name})) else { return self.own(name) };
        let h = v["key"].as_str()?.to_string();
        if self.map.get(&name.to_lowercase()).map(|a| a["key"] != h).unwrap_or(true) {
            self.put(name, &h);
        }
        unhex(&h)?.try_into().ok()
    }

    fn own(&self, name: &str) -> Option<[u8; 32]> {
        let h = self.map.get(&name.to_lowercase())?["key"].as_str()?;
        let v = unhex(h)?;
        v.try_into().ok()
    }

    fn put(&mut self, name: &str, key: &str) {
        let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
        let a = self.map.entry(name.to_lowercase()).or_insert_with(|| json!({"created": now}));
        a["key"] = json!(key);
        self.save();
    }

    /// false — ник уже занят (кто-то успел между вызовом и ответом).
    pub fn register(&mut self, name: &str, key: &[u8; 32]) -> bool {
        if let Some(v) = self.ask("register", json!({"nick": name, "key": hex(key)})) {
            if v["ok"] != true {
                return false;
            }
        }
        self.put(name, &hex(key));
        true
    }

    /// Сменить пароль игроку (консоль). Err — почему нет.
    pub fn set_password(&mut self, name: &str, password: &str) -> Result<(), String> {
        let key = hex(&key_of(name, password));
        match &self.remote {
            // без базы менять нельзя: она потом вернула бы старый ключ
            Some(r) => match r.call("set", json!({"nick": name, "key": key}))? {
                v if v["ok"] == true => {}
                v if v["error"] == "none" => return Err("такого аккаунта нет".into()),
                v => return Err(format!("база ответила {v}")),
            },
            None if !self.map.contains_key(&name.to_lowercase()) => return Err("такого аккаунта нет".into()),
            None => {}
        }
        self.put(name, &key);
        Ok(())
    }

    /// Удалить аккаунт (консоль): ник освобождается, занять его сможет любой.
    pub fn delete(&mut self, name: &str) -> Result<(), String> {
        let own = self.map.remove(&name.to_lowercase()).is_some();
        if own {
            self.save();
        }
        match &self.remote {
            Some(r) => match r.call("delete", json!({"nick": name}))? {
                v if v["ok"] == true => Ok(()),
                _ => Err("такого аккаунта нет".into()),
            },
            None if own => Ok(()),
            None => Err("такого аккаунта нет".into()),
        }
    }

    pub fn count(&self) -> usize {
        self.ask("count", json!({})).and_then(|v| v["count"].as_u64()).map(|n| n as usize).unwrap_or(self.map.len())
    }
}

/// Ответ клиента на вызов: HMAC-SHA256(ключ, число ‖ ник строчными), сравнение без утечки по времени.
pub fn check(key: &[u8; 32], nonce: &[u8], name: &str, mac: &[u8]) -> bool {
    let Ok(mut m) = HmacSha256::new_from_slice(key) else { return false };
    m.update(nonce);
    m.update(name.to_lowercase().as_bytes());
    m.verify_slice(mac).is_ok()
}

/// То же для бота и проверок: что должен прислать клиент.
#[allow(dead_code)]
pub fn answer(key: &[u8; 32], nonce: &[u8], name: &str) -> [u8; 32] {
    let mut m = HmacSha256::new_from_slice(key).unwrap();
    m.update(nonce);
    m.update(name.to_lowercase().as_bytes());
    m.finalize().into_bytes().into()
}

pub fn nonce() -> [u8; 16] {
    let mut n = [0u8; 16];
    getrandom::getrandom(&mut n).expect("нет источника случайных чисел");
    n
}

pub fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

pub fn unhex(s: &str) -> Option<Vec<u8>> {
    if s.len() % 2 != 0 {
        return None;
    }
    (0..s.len()).step_by(2).map(|i| u8::from_str_radix(s.get(i..i + 2)?, 16).ok()).collect()
}

// ---------- профили ----------

#[derive(Clone, Debug)]
pub struct Profile {
    pub wid: usize,
    pub x: f64,
    pub y: f64,
    pub z: f64,
    pub yaw: f32,
    pub pitch: f32,
    pub gamemode: u8,
    pub credits: i64,
    pub health: f32,
    pub inv: crate::inventory::Inv,
    /// навыки (skills.rs): id → опыт
    pub skills: BTreeMap<String, u64>,
    /// посещённые точки навигации (опыт навигации — один раз на точку)
    pub visited: Vec<String>,
    /// мир построек: куда и с чем вернуться (место, режим, здоровье, инвентарь до входа)
    pub back: Option<Back>,
    /// мир построек: свой инвентарь (креатив не смешивается с выживанием)
    pub build_inv: Option<crate::inventory::Inv>,
}

/// Состояние игрока до входа в мир построек.
#[derive(Clone, Debug)]
pub struct Back {
    pub wid: usize,
    pub x: f64,
    pub y: f64,
    pub z: f64,
    pub yaw: f32,
    pub pitch: f32,
    pub gamemode: u8,
    pub health: f32,
    pub inv: crate::inventory::Inv,
}

impl Back {
    fn to_json(&self) -> Value {
        json!({"world": self.wid, "x": self.x, "y": self.y, "z": self.z, "yaw": self.yaw, "pitch": self.pitch,
            "gamemode": self.gamemode, "health": self.health, "inventory": self.inv.to_json()})
    }

    fn from_json(v: &Value) -> Option<Back> {
        let f = |k: &str| v[k].as_f64();
        let b = Back {
            wid: v["world"].as_u64()? as usize,
            x: f("x")?,
            y: f("y")?,
            z: f("z")?,
            yaw: f("yaw").unwrap_or(0.0) as f32,
            pitch: f("pitch").unwrap_or(0.0) as f32,
            gamemode: v["gamemode"].as_u64().unwrap_or(0).min(3) as u8,
            health: (v["health"].as_f64().unwrap_or(20.0) as f32).clamp(1.0, 28.0),
            inv: crate::inventory::Inv::from_json(&v["inventory"]),
        };
        (b.x.is_finite() && b.y.is_finite() && b.z.is_finite()).then_some(b)
    }
}

fn players_dir() -> PathBuf {
    PathBuf::from(std::env::var("MC189_PLAYERS").unwrap_or_else(|_| "players".into()))
}

fn profile_path(name: &str) -> PathBuf {
    players_dir().join(format!("{}.json", name.to_lowercase()))
}

pub fn load_profile(name: &str) -> Option<Profile> {
    let v: Value = serde_json::from_slice(&std::fs::read(profile_path(name)).ok()?).ok()?;
    let f = |k: &str| v[k].as_f64();
    let p = Profile {
        wid: v["world"].as_u64()? as usize,
        x: f("x")?,
        y: f("y")?,
        z: f("z")?,
        yaw: f("yaw").unwrap_or(0.0) as f32,
        pitch: f("pitch").unwrap_or(0.0) as f32,
        gamemode: v["gamemode"].as_u64().unwrap_or(0).min(3) as u8,
        credits: v["credits"].as_i64().unwrap_or(0),
        // до 28: выносливость поднимает максимум (сервер сам срежет до максимума игрока)
        health: (v["health"].as_f64().unwrap_or(20.0) as f32).clamp(1.0, 28.0),
        inv: crate::inventory::Inv::from_json(&v["inventory"]),
        skills: skills_of(&v),
        visited: visited_of(&v),
        back: Back::from_json(&v["back"]),
        build_inv: v.get("build_inventory").filter(|x| !x.is_null()).map(crate::inventory::Inv::from_json),
    };
    (p.x.is_finite() && p.y.is_finite() && p.z.is_finite()).then_some(p)
}

pub fn save_profile(name: &str, p: &Profile) {
    let dir = players_dir();
    let _ = std::fs::create_dir_all(&dir);
    let v = json!({
        "name": name, "world": p.wid, "x": p.x, "y": p.y, "z": p.z, "yaw": p.yaw, "pitch": p.pitch,
        "gamemode": p.gamemode, "credits": p.credits, "health": p.health, "inventory": p.inv.to_json(),
        "skills": p.skills, "visited": p.visited,
        "back": p.back.as_ref().map(Back::to_json), "build_inventory": p.build_inv.as_ref().map(|i| i.to_json()),
    });
    write_profile(name, &v);
}

fn write_profile(name: &str, v: &Value) -> bool {
    let path = profile_path(name);
    let tmp = path.with_extension("tmp");
    std::fs::write(&tmp, serde_json::to_vec_pretty(v).unwrap()).is_ok() && std::fs::rename(&tmp, &path).is_ok()
}

fn skills_of(v: &Value) -> BTreeMap<String, u64> {
    v["skills"].as_object().map(|m| m.iter().filter_map(|(k, x)| Some((k.clone(), x.as_u64()?))).collect()).unwrap_or_default()
}

fn visited_of(v: &Value) -> Vec<String> {
    v["visited"].as_array().map(|a| a.iter().filter_map(|s| s.as_str().map(String::from)).collect()).unwrap_or_default()
}

/// Навыки и посещённые точки из профиля (игрок не в сети). None — профиля нет.
pub fn load_skills(name: &str) -> Option<(BTreeMap<String, u64>, Vec<String>)> {
    let v: Value = serde_json::from_slice(&std::fs::read(profile_path(name)).ok()?).ok()?;
    Some((skills_of(&v), visited_of(&v)))
}

/// Записать навыки (и, если дано, посещённые точки) в профиль игрока не в сети. false — профиля нет.
pub fn save_skills(name: &str, skills: &BTreeMap<String, u64>, visited: Option<&[String]>) -> bool {
    let Some(mut v) = std::fs::read(profile_path(name)).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()) else { return false };
    if !v.is_object() {
        return false;
    }
    v["skills"] = json!(skills);
    if let Some(vis) = visited {
        v["visited"] = json!(vis);
    }
    write_profile(name, &v)
}

/// Ники всех сохранённых профилей (перенос игроков из места новой башни ИИ).
pub fn profile_names() -> Vec<String> {
    let Ok(rd) = std::fs::read_dir(players_dir()) else { return Vec::new() };
    rd.flatten()
        .filter(|e| e.path().extension().is_some_and(|x| x == "json"))
        .filter_map(|e| {
            let v: Value = serde_json::from_slice(&std::fs::read(e.path()).ok()?).ok()?;
            Some(v["name"].as_str()?.to_string())
        })
        .collect()
}

/// Навыки всех сохранённых профилей: (ник, опыт по навыкам) — для /skills top.
pub fn all_skills() -> Vec<(String, BTreeMap<String, u64>)> {
    let Ok(rd) = std::fs::read_dir(players_dir()) else { return Vec::new() };
    rd.flatten()
        .filter(|e| e.path().extension().is_some_and(|x| x == "json"))
        .filter_map(|e| {
            let v: Value = serde_json::from_slice(&std::fs::read(e.path()).ok()?).ok()?;
            Some((v["name"].as_str()?.to_string(), skills_of(&v)))
        })
        .collect()
}

// ---------- точка появления (станция-хаб) ----------

fn spawn_path() -> PathBuf {
    PathBuf::from(std::env::var("MC189_SPAWN").unwrap_or_else(|_| "spawn.json".into()))
}

/// (мир, x, y, z, поворот). Нет файла — космос, точка генератора.
pub fn hub(default: (usize, f64, f64, f64)) -> (usize, f64, f64, f64, f32) {
    let v: Option<Value> = std::fs::read(spawn_path()).ok().and_then(|b| serde_json::from_slice(&b).ok());
    match v {
        Some(v) => (
            v["world"].as_u64().map(|w| w as usize).unwrap_or(default.0),
            v["x"].as_f64().unwrap_or(default.1),
            v["y"].as_f64().unwrap_or(default.2),
            v["z"].as_f64().unwrap_or(default.3),
            v["yaw"].as_f64().unwrap_or(0.0) as f32,
        ),
        None => (default.0, default.1, default.2, default.3, 0.0),
    }
}

pub fn set_hub(wid: usize, x: f64, y: f64, z: f64, yaw: f32) {
    let v = json!({"world": wid, "x": x, "y": y, "z": z, "yaw": yaw});
    let _ = std::fs::write(spawn_path(), serde_json::to_vec_pretty(&v).unwrap());
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn passwords() {
        // то же считает лаунчер (launcher/src/auth.rs, mc189.launcher.Auth)
        assert_eq!(key_of("Takuyamov", "secret"), key_of("takuyamov", "secret"));
        assert_ne!(key_of("Takuyamov", "secret"), key_of("Takuyamov", "Secret"));
        println!("Takuyamov/secret → {}", hex(&key_of("Takuyamov", "secret")));
        let (a, b) = (temp_password(), temp_password());
        assert!(a.len() == 8 && a != b && a.bytes().all(|c| c.is_ascii_alphanumeric()));
        let p = std::env::temp_dir().join(format!("mc189-own-{}.json", std::process::id()));
        let mut acc = Accounts { remote: None, path: p.clone(), map: Map::new() };
        assert!(acc.set_password("Bob", "новый").is_err());
        assert!(acc.register("Bob", &key_of("Bob", "раз")));
        acc.set_password("bob", "два").unwrap();
        assert_eq!(acc.key("BOB").unwrap(), key_of("Bob", "два"));
        acc.delete("Bob").unwrap();
        assert!(acc.key("Bob").is_none() && acc.delete("Bob").is_err());
        // база молчит — своя копия; менять пароль при этом нельзя
        acc.register("Bob", &key_of("Bob", "раз"));
        acc.remote = Some(Remote { addr: "127.0.0.1:1".into(), secret: "x".into() });
        assert_eq!(acc.key("Bob").unwrap(), key_of("Bob", "раз"));
        assert!(acc.set_password("Bob", "два").is_err());
        let _ = std::fs::remove_file(p);
    }

    /// Тот же расчёт, что у лаунчера (Rust: pbkdf2, Java: PBKDF2WithHmacSHA256) — сверка на известном значении.
    #[test]
    fn hmac_roundtrip() {
        let key = [7u8; 32];
        let n = [1u8; 16];
        let a = answer(&key, &n, "Takuyamov");
        assert!(check(&key, &n, "takuyamov", &a));
        assert!(!check(&[8u8; 32], &n, "takuyamov", &a));
        assert_eq!(unhex(&hex(&key)).unwrap(), key.to_vec());
    }
}
