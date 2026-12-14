//! Аккаунты — одни на все режимы (docs/ACCOUNTS.md). Хранит ник → ключ (PBKDF2 от пароля считает лаунчер, сам пароль сюда
//! не приходит). Крошечный HTTP/JSON:
//!   /account/*  — лаунчеру, снаружи через nginx по HTTPS: check, register, login, change;
//!   /internal/* — серверам режимов, с секретом в X-Secret: key, register, set, delete, count. nginx их не пропускает.
use anyhow::{bail, Context, Result};
use serde::Deserialize;
use serde_json::{json, Map, Value};
use std::collections::HashMap;
use std::net::IpAddr;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};

/// GET /account/status — режимы и онлайн для лаунчера (status.rs).
pub type Answer = Arc<dyn Fn() -> Value + Send + Sync>;

#[derive(Deserialize, Clone, Debug)]
pub struct Cfg {
    /// где слушать: 127.0.0.1:25690 (nginx) и адрес моста docker — для серверов в контейнерах
    pub listen: Vec<String>,
    /// файл аккаунтов; нет пути — относительно $STATE_DIRECTORY (systemd), иначе рабочей папки
    #[serde(default = "file_name")]
    pub file: String,
    /// файл с общим секретом серверов; нет пути — относительно $CREDENTIALS_DIRECTORY (systemd)
    #[serde(default = "secret_name")]
    pub secret_file: String,
    /// режимы в лаунчере (docs/LAUNCHER-MODES.md)
    #[serde(default = "modes_name")]
    pub modes_file: String,
}

fn modes_name() -> String {
    "launcher-modes.json".into()
}

fn file_name() -> String {
    "accounts.json".into()
}
fn secret_name() -> String {
    "accounts_secret".into()
}

fn place(name: &str, env: &str) -> PathBuf {
    let p = PathBuf::from(name);
    match std::env::var(env) {
        Ok(d) if p.is_relative() => PathBuf::from(d).join(p),
        _ => p,
    }
}

pub struct Store {
    path: PathBuf,
    secret: String,
    /// ник строчными → {"key": hex, "created": unix}
    map: Mutex<Map<String, Value>>,
    /// кто и сколько раз ошибся или регистрировался: «что:кто» → (когда началось окно, сколько)
    hits: Mutex<HashMap<String, (Instant, u32)>>,
}

const WINDOW: Duration = Duration::from_secs(600);

fn now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
}

pub fn valid_nick(n: &str) -> bool {
    (3..=16).contains(&n.len()) && n.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
}

fn valid_key(k: &str) -> bool {
    k.len() == 64 && k.bytes().all(|b| b.is_ascii_hexdigit())
}

/// Сравнение без утечки по времени.
fn same(a: &str, b: &str) -> bool {
    a.len() == b.len() && a.bytes().zip(b.bytes()).fold(0u8, |r, (x, y)| r | (x ^ y)) == 0
}

impl Store {
    pub fn open(cfg: &Cfg) -> Result<Store> {
        let path = place(&cfg.file, "STATE_DIRECTORY");
        let map = match std::fs::read(&path) {
            // испорченный файл — не начинать с пустого: иначе чужие ники зарегистрирует кто угодно
            Ok(b) => serde_json::from_slice::<Value>(&b).ok().and_then(|v| v.as_object().cloned()).with_context(|| format!("{} испорчен", path.display()))?,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Map::new(),
            Err(e) => bail!("{}: {e}", path.display()),
        };
        let sp = place(&cfg.secret_file, "CREDENTIALS_DIRECTORY");
        let secret = std::fs::read_to_string(&sp).with_context(|| format!("секрет {}", sp.display()))?.trim().to_string();
        if secret.len() < 32 {
            bail!("секрет {} короче 32 знаков", sp.display());
        }
        Ok(Store { path, secret, map: Mutex::new(map), hits: Mutex::new(HashMap::new()) })
    }

    /// На диск; не записалось — вернуть как было и ошибку: иначе после перезапуска аккаунт пропал бы.
    fn edit(&self, f: impl FnOnce(&mut Map<String, Value>) -> Result<(), &'static str>) -> Result<(), &'static str> {
        let mut m = self.map.lock().unwrap();
        let was = m.clone();
        f(&mut m)?;
        let tmp = self.path.with_extension("tmp");
        let ok = std::fs::write(&tmp, serde_json::to_vec_pretty(&*m).unwrap()).and_then(|_| std::fs::rename(&tmp, &self.path));
        if let Err(e) = ok {
            eprintln!("аккаунты: {}: {e}", self.path.display());
            *m = was;
            return Err("disk");
        }
        Ok(())
    }

    fn key(&self, nick: &str) -> Option<String> {
        Some(self.map.lock().unwrap().get(&nick.to_lowercase())?["key"].as_str()?.to_string())
    }

    fn register(&self, nick: &str, key: &str) -> Result<(), &'static str> {
        self.edit(|m| {
            if m.contains_key(&nick.to_lowercase()) {
                return Err("taken");
            }
            m.insert(nick.to_lowercase(), json!({"key": key.to_lowercase(), "created": now()}));
            Ok(())
        })
    }

    /// Сменить ключ существующему аккаунту.
    fn set(&self, nick: &str, key: &str) -> Result<(), &'static str> {
        self.edit(|m| {
            let a = m.get_mut(&nick.to_lowercase()).ok_or("none")?;
            a["key"] = json!(key.to_lowercase());
            a["changed"] = json!(now());
            Ok(())
        })
    }

    fn delete(&self, nick: &str) -> Result<(), &'static str> {
        self.edit(|m| m.remove(&nick.to_lowercase()).map(|_| ()).ok_or("none"))
    }

    /// Не больше max событий «что» от «кого» за 10 минут; add — посчитать и это.
    fn over(&self, what: &str, who: &str, max: u32, add: bool) -> bool {
        let mut h = self.hits.lock().unwrap();
        if h.len() > 10_000 {
            h.retain(|_, (t, _)| t.elapsed() < WINDOW);
        }
        let e = h.entry(format!("{what}:{who}")).or_insert((Instant::now(), 0));
        if e.0.elapsed() >= WINDOW {
            *e = (Instant::now(), 0);
        }
        if add {
            e.1 += 1;
        }
        e.1 > max
    }

    /// Пароль верен? Подбор: 10 ошибок с адреса и 30 на ник за 10 минут — пауза.
    fn login(&self, ip: &str, nick: &str, key: &str) -> Result<(), &'static str> {
        let low = nick.to_lowercase();
        if self.over("ip", ip, 9, false) || self.over("nick", &low, 29, false) {
            return Err("wait");
        }
        let have = self.key(nick).ok_or("none")?;
        if !same(&have, &key.to_lowercase()) {
            self.over("ip", ip, 9, true);
            self.over("nick", &low, 29, true);
            return Err("wrong");
        }
        Ok(())
    }

    /// Ответ на запрос: код HTTP и JSON {"ok":bool,"error":…}.
    pub fn handle(&self, path: &str, secret: Option<&str>, ip: &str, body: &[u8]) -> (u16, Value) {
        let v: Value = serde_json::from_slice(body).unwrap_or(Value::Null);
        let s = |k: &str| v[k].as_str().unwrap_or("").trim().to_string();
        let (nick, key) = (s("nick"), s("key"));
        let fail = |e: &str| (200, json!({"ok": false, "error": e}));
        let done = |r: Result<(), &'static str>| match r {
            Ok(()) => (200, json!({"ok": true})),
            Err(e) => (200, json!({"ok": false, "error": e})),
        };
        if let Some(op) = path.strip_prefix("/internal/") {
            if !secret.is_some_and(|x| same(x, &self.secret)) {
                return (403, json!({"ok": false, "error": "secret"}));
            }
            if op == "count" {
                return (200, json!({"ok": true, "count": self.map.lock().unwrap().len()}));
            }
            // серверы пускают и короткие старые ники — здесь проверяем только, что он есть
            if nick.is_empty() || nick.len() > 16 {
                return fail("nick");
            }
            if matches!(op, "register" | "set") && !valid_key(&key) {
                return fail("key");
            }
            return match op {
                "key" => (200, json!({"ok": true, "key": self.key(&nick)})),
                "register" => done(self.register(&nick, &key)),
                "set" => done(self.set(&nick, &key)),
                "delete" => done(self.delete(&nick)),
                _ => (404, json!({"ok": false, "error": "path"})),
            };
        }
        let Some(op) = path.strip_prefix("/account/") else { return (404, json!({"ok": false, "error": "path"})) };
        if !valid_nick(&nick) {
            return fail("nick");
        }
        if op != "check" && !valid_key(&key) {
            return fail("key");
        }
        match op {
            "check" => {
                if self.over("check", ip, 120, true) {
                    return fail("wait");
                }
                (200, json!({"ok": true, "exists": self.key(&nick).is_some()}))
            }
            "login" => done(self.login(ip, &nick, &key)),
            "register" => {
                if self.over("reg", ip, 5, false) {
                    return fail("wait");
                }
                let r = self.register(&nick, &key);
                if r.is_ok() {
                    self.over("reg", ip, 5, true);
                    println!("аккаунт: {nick} зарегистрирован в лаунчере ({ip})");
                }
                done(r)
            }
            "change" => {
                let new = s("new");
                if !valid_key(&new) {
                    return fail("key");
                }
                let r = self.login(ip, &nick, &key).and_then(|_| self.set(&nick, &new));
                if r.is_ok() {
                    println!("аккаунт: {nick} сменил пароль ({ip})");
                }
                done(r)
            }
            _ => (404, json!({"ok": false, "error": "path"})),
        }
    }
}

/// Один запрос POST с JSON; соединение закрывается после ответа.
async fn serve(st: Arc<Store>, mut c: TcpStream, peer: IpAddr, status: Answer) -> Result<()> {
    let mut b = Vec::with_capacity(1024);
    let (path, secret, ip, start, len) = loop {
        let mut t = [0u8; 1024];
        let n = c.read(&mut t).await?;
        if n == 0 || b.len() + n > 16 * 1024 {
            return Ok(());
        }
        b.extend_from_slice(&t[..n]);
        let Some(at) = b.windows(4).position(|w| w == b"\r\n\r\n") else { continue };
        let head = String::from_utf8_lossy(&b[..at]).to_string();
        let mut lines = head.split("\r\n");
        let first: Vec<&str> = lines.next().unwrap_or("").split(' ').collect();
        let h: HashMap<String, String> = lines.filter_map(|l| l.split_once(':')).map(|(k, v)| (k.trim().to_lowercase(), v.trim().to_string())).collect();
        if first.len() >= 2 && first[0] == "GET" && first[1] == "/account/status" {
            let body = status().to_string();
            c.write_all(format!("HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nCache-Control: no-cache\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len()).as_bytes()).await?;
            c.shutdown().await.ok();
            return Ok(());
        }
        if first.len() < 2 || first[0] != "POST" {
            c.write_all(b"HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").await?;
            return Ok(());
        }
        // адрес игрока говорит nginx — он только на этой же машине
        let ip = if peer.is_loopback() { h.get("x-real-ip").cloned().unwrap_or_else(|| peer.to_string()) } else { peer.to_string() };
        break (first[1].to_string(), h.get("x-secret").cloned(), ip, at + 4, h.get("content-length").and_then(|v| v.parse::<usize>().ok()).unwrap_or(0));
    };
    if len > 4096 {
        c.write_all(b"HTTP/1.1 413 Too Large\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").await?;
        return Ok(());
    }
    while b.len() < start + len {
        let mut t = [0u8; 1024];
        let n = c.read(&mut t).await?;
        if n == 0 {
            return Ok(());
        }
        b.extend_from_slice(&t[..n]);
    }
    let (code, v) = st.handle(&path, secret.as_deref(), &ip, &b[start..start + len]);
    let body = v.to_string();
    let text = match code { 200 => "OK", 403 => "Forbidden", _ => "Not Found" };
    c.write_all(format!("HTTP/1.1 {code} {text}\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len()).as_bytes()).await?;
    c.shutdown().await.ok();
    Ok(())
}

pub async fn run(cfg: Cfg, status: Answer) -> Result<()> {
    let st = Arc::new(Store::open(&cfg)?);
    println!("аккаунты: {} шт., {}", st.map.lock().unwrap().len(), st.path.display());
    for a in &cfg.listen {
        let l = TcpListener::bind(a).await.with_context(|| format!("аккаунты: {a}"))?;
        let (st, status) = (st.clone(), status.clone());
        println!("аккаунты: слушаю {a}");
        tokio::spawn(async move {
            loop {
                let Ok((c, peer)) = l.accept().await else {
                    tokio::time::sleep(Duration::from_millis(100)).await;
                    continue;
                };
                let (st, status) = (st.clone(), status.clone());
                tokio::spawn(async move {
                    let _ = tokio::time::timeout(Duration::from_secs(10), serve(st, c, peer.ip(), status)).await;
                });
            }
        });
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn store(n: &str) -> Store {
        let d = std::env::temp_dir().join(format!("mc189acc-{}-{n}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        std::fs::write(d.join("secret"), "s".repeat(64)).unwrap();
        Store::open(&Cfg { listen: vec![], file: d.join("a.json").to_str().unwrap().into(), secret_file: d.join("secret").to_str().unwrap().into(), modes_file: String::new() }).unwrap()
    }

    fn post(s: &Store, path: &str, v: Value) -> Value {
        s.handle(path, None, "1.2.3.4", v.to_string().as_bytes()).1
    }

    #[test]
    fn launcher_flow() {
        let s = store("flow");
        let (a, b) = ("a".repeat(64), "b".repeat(64));
        assert_eq!(post(&s, "/account/login", json!({"nick": "Test_1", "key": a}))["error"], "none");
        assert_eq!(post(&s, "/account/register", json!({"nick": "Test_1", "key": a}))["ok"], true);
        assert_eq!(post(&s, "/account/register", json!({"nick": "test_1", "key": b}))["error"], "taken");
        assert_eq!(post(&s, "/account/check", json!({"nick": "TEST_1"}))["exists"], true);
        assert_eq!(post(&s, "/account/login", json!({"nick": "TEST_1", "key": a}))["ok"], true);
        assert_eq!(post(&s, "/account/login", json!({"nick": "Test_1", "key": b}))["error"], "wrong");
        assert_eq!(post(&s, "/account/change", json!({"nick": "Test_1", "key": b, "new": a}))["error"], "wrong");
        assert_eq!(post(&s, "/account/change", json!({"nick": "Test_1", "key": a, "new": b}))["ok"], true);
        assert_eq!(post(&s, "/account/login", json!({"nick": "Test_1", "key": b}))["ok"], true);
        assert_eq!(post(&s, "/account/register", json!({"nick": "плохой", "key": a}))["error"], "nick");
        assert_eq!(post(&s, "/account/register", json!({"nick": "Other", "key": "12"}))["error"], "key");
        // с диска — то же самое
        let again = Store::open(&Cfg { listen: vec![], file: s.path.to_str().unwrap().into(), secret_file: s.path.with_file_name("secret").to_str().unwrap().into(), modes_file: String::new() }).unwrap();
        assert_eq!(again.key("test_1").unwrap(), b);
        // испорченный файл — отказ, а не пустая база
        std::fs::write(&s.path, b"{").unwrap();
        assert!(Store::open(&Cfg { listen: vec![], file: s.path.to_str().unwrap().into(), secret_file: s.path.with_file_name("secret").to_str().unwrap().into(), modes_file: String::new() }).is_err());
    }

    #[test]
    fn guessing_stops() {
        let s = store("guess");
        let (a, b) = ("a".repeat(64), "b".repeat(64));
        post(&s, "/account/register", json!({"nick": "Victim", "key": a}));
        for _ in 0..10 {
            assert_eq!(post(&s, "/account/login", json!({"nick": "Victim", "key": b}))["error"], "wrong");
        }
        assert_eq!(post(&s, "/account/login", json!({"nick": "Victim", "key": a}))["error"], "wait");
        // хозяин со своего адреса войдёт
        assert_eq!(s.handle("/account/login", None, "5.6.7.8", json!({"nick": "Victim", "key": a}).to_string().as_bytes()).1["ok"], true);
    }

    #[test]
    fn internal_needs_secret() {
        let s = store("int");
        let k = "c".repeat(64);
        let b = json!({"nick": "Bob", "key": k}).to_string();
        assert_eq!(s.handle("/internal/key", None, "x", b.as_bytes()).0, 403);
        assert_eq!(s.handle("/internal/key", Some("нет"), "x", b.as_bytes()).0, 403);
        let sec = "s".repeat(64);
        assert!(s.handle("/internal/key", Some(&sec), "x", b.as_bytes()).1["key"].is_null());
        assert_eq!(s.handle("/internal/set", Some(&sec), "x", b.as_bytes()).1["error"], "none");
        assert_eq!(s.handle("/internal/register", Some(&sec), "x", b.as_bytes()).1["ok"], true);
        assert_eq!(s.handle("/internal/key", Some(&sec), "x", b.as_bytes()).1["key"], k);
        assert_eq!(s.handle("/internal/count", Some(&sec), "x", b"{}").1["count"], 1);
        assert_eq!(s.handle("/internal/delete", Some(&sec), "x", b.as_bytes()).1["ok"], true);
        // снаружи служебных команд нет
        assert_eq!(s.handle("/account/delete", Some(&sec), "x", b.as_bytes()).0, 404);
    }
}
