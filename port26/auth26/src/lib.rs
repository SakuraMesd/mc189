use hmac::{Hmac, KeyInit, Mac};
use sha2::Sha256;
use std::path::{Path, PathBuf};

pub type Refusal = &'static str;
const INVALID: Refusal = "Неверное имя или ключ Honoka. Войдите заново в лаунчере.";
const UNAVAILABLE: Refusal = "Проверка аккаунта временно недоступна.";

pub struct Challenge([u8; 16]);
impl Challenge {
    pub fn new() -> Result<Self, Refusal> {
        let mut nonce = [0; 16];
        getrandom::fill(&mut nonce).map_err(|_| UNAVAILABLE)?;
        Ok(Self(nonce))
    }
    pub fn bytes(&self) -> &[u8; 16] {
        &self.0
    }
}

pub struct Accounts(PathBuf);
impl Accounts {
    pub fn new(file: impl AsRef<Path>) -> Self {
        Self(file.as_ref().to_owned())
    }

    /// Synchronous. Call on a blocking worker.
    /// Файл — либо снимок базы {"ник": {"key": hex}}, либо accounts_remote.json сервера 1.8.9
    /// {"addr": "172.22.0.1:25690", "secret": "…"}: тогда ключ спрашивается у прокси (POST /internal/key, как
    /// server/src/accounts.rs), а если прокси молчит — берётся accounts.json рядом (копия тех, кто заходил).
    pub fn verify(&self, name: &str, challenge: Challenge, answer: &[u8]) -> Result<(), Refusal> {
        let bytes = std::fs::read(&self.0).map_err(|_| UNAVAILABLE)?;
        let v: serde_json::Value = serde_json::from_slice(&bytes).map_err(|_| UNAVAILABLE)?;
        if let (Some(addr), Some(secret)) = (v["addr"].as_str(), v["secret"].as_str()) {
            let local = self.0.with_file_name("accounts.json");
            let snap = match remote_key(addr, secret, name) {
                Ok(Some(key)) => serde_json::json!({ name.to_ascii_lowercase(): { "key": key } }).to_string().into_bytes(),
                Ok(None) => return Err(INVALID),
                Err(_) => std::fs::read(&local).map_err(|_| UNAVAILABLE)?,
            };
            return verify_snapshot(&snap, name, challenge, answer);
        }
        verify_snapshot(&bytes, name, challenge, answer)
    }
}

/// Ключ ника у прокси 1.8.9: Ok(None) — такого аккаунта нет, Err — прокси не ответил.
fn remote_key(addr: &str, secret: &str, name: &str) -> Result<Option<String>, String> {
    use std::io::{Read, Write};
    use std::net::ToSocketAddrs;
    let t = std::time::Duration::from_millis(1500);
    let a = addr.to_socket_addrs().map_err(|e| e.to_string())?.next().ok_or("нет адреса")?;
    let mut c = std::net::TcpStream::connect_timeout(&a, t).map_err(|e| e.to_string())?;
    c.set_read_timeout(Some(t)).map_err(|e| e.to_string())?;
    c.set_write_timeout(Some(t)).map_err(|e| e.to_string())?;
    let b = serde_json::json!({ "nick": name }).to_string();
    write!(c, "POST /internal/key HTTP/1.1\r\nHost: accounts\r\nX-Secret: {secret}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{b}", b.len())
        .map_err(|e| e.to_string())?;
    let mut r = Vec::new();
    // сброс соединения после полного ответа (Windows, RST) — не ошибка, если ответ уже пришёл
    if let Err(e) = c.take(65536).read_to_end(&mut r) {
        if r.is_empty() {
            return Err(e.to_string());
        }
    }
    let at = r.windows(4).position(|w| w == b"\r\n\r\n").ok_or("ответ без заголовка")?;
    let v: serde_json::Value = serde_json::from_slice(&r[at + 4..]).map_err(|e| e.to_string())?;
    if v["error"] == "secret" {
        return Err("секрет не подходит".into());
    }
    Ok(v["key"].as_str().map(str::to_string))
}

fn verify_snapshot(
    bytes: &[u8],
    name: &str,
    challenge: Challenge,
    answer: &[u8],
) -> Result<(), Refusal> {
    if answer.len() != 32
        || !(3..=16).contains(&name.len())
        || !name.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
    {
        return Err(INVALID);
    }
    let db: serde_json::Value = serde_json::from_slice(bytes).map_err(|_| UNAVAILABLE)?;
    let nickname = name.to_ascii_lowercase();
    let hex = db[&nickname]["key"].as_str().ok_or(INVALID)?;
    if hex.len() != 64 || !hex.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(UNAVAILABLE);
    }
    let mut key = [0u8; 32];
    for (i, b) in key.iter_mut().enumerate() {
        *b = u8::from_str_radix(&hex[2 * i..2 * i + 2], 16).map_err(|_| UNAVAILABLE)?;
    }
    let mut mac = Hmac::<Sha256>::new_from_slice(&key).map_err(|_| UNAVAILABLE)?;
    mac.update(b"honoka:auth/v1\0");
    mac.update(nickname.as_bytes());
    mac.update(&[0]);
    mac.update(challenge.bytes());
    mac.verify_slice(answer).map_err(|_| INVALID)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// accounts_remote.json: ключ берётся у прокси; прокси молчит — accounts.json рядом; нет ника — отказ.
    #[test]
    fn remote_then_local() {
        use std::io::{Read, Write};
        let key = [7u8; 32];
        let hex: String = key.iter().map(|b| format!("{b:02x}")).collect();
        let l = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = l.local_addr().unwrap().to_string();
        let h2 = hex.clone();
        std::thread::spawn(move || {
            for (i, s) in l.incoming().take(2).enumerate() {
                let mut s = s.unwrap();
                let mut b = Vec::new();
                let mut chunk = [0u8; 4096];
                while !b.ends_with(b"}") {
                    let n = s.read(&mut chunk).unwrap();
                    if n == 0 { break; }
                    b.extend_from_slice(&chunk[..n]);
                }
                assert!(String::from_utf8_lossy(&b).contains("X-Secret: sec"));
                let body = if i == 0 { format!("{{\"ok\":true,\"key\":\"{h2}\"}}") } else { "{\"ok\":true,\"key\":null}".into() };
                write!(s, "HTTP/1.1 200 OK\r\nContent-Length: {}\r\n\r\n{body}", body.len()).unwrap();
            }
        });
        let dir = std::env::temp_dir().join(format!("auth26-remote-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let f = dir.join("accounts_remote.json");
        std::fs::write(&f, serde_json::json!({"addr": addr, "secret": "sec"}).to_string()).unwrap();
        let answer = |c: &Challenge, nick: &str| {
            let mut mac = Hmac::<Sha256>::new_from_slice(&key).unwrap();
            mac.update(b"honoka:auth/v1\0");
            mac.update(nick.as_bytes());
            mac.update(&[0]);
            mac.update(c.bytes());
            mac.finalize().into_bytes().to_vec()
        };
        let acc = Accounts::new(&f);
        let c = Challenge::new().unwrap();
        let a = answer(&c, "alice");
        assert_eq!(acc.verify("Alice", c, &a), Ok(()));
        let c = Challenge::new().unwrap();
        let a = answer(&c, "bob");
        assert_eq!(acc.verify("Bob", c, &a), Err(INVALID));
        // прокси больше не слушает → своя копия accounts.json
        std::fs::write(&f, serde_json::json!({"addr": "127.0.0.1:1", "secret": "sec"}).to_string()).unwrap();
        std::fs::write(dir.join("accounts.json"), serde_json::json!({"carl": {"key": hex}}).to_string()).unwrap();
        let c = Challenge::new().unwrap();
        let a = answer(&c, "carl");
        assert_eq!(acc.verify("carl", c, &a), Ok(()));
        let _ = std::fs::remove_dir_all(&dir);
    }
    #[test]
    fn verify_java_vector() {
        let key = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f";
        let db = serde_json::json!({"alice":{"key":key},"clara":{"key":key}}).to_string();
        let sig = "3f95f99c3eaf4430f9093299f4100dad6f563c06213ff31c20e19b8b24484df4";
        let answer: Vec<u8> = (0..64)
            .step_by(2)
            .map(|i| u8::from_str_radix(&sig[i..i + 2], 16).unwrap())
            .collect();
        let nonce = || Challenge(std::array::from_fn(|i| i as u8));
        assert_eq!(
            verify_snapshot(db.as_bytes(), "Alice", nonce(), &answer),
            Ok(())
        );
        for n in ["Clara", "Missing", ""] {
            assert_eq!(
                verify_snapshot(db.as_bytes(), n, nonce(), &answer),
                Err(INVALID)
            );
        }
        assert_eq!(
            verify_snapshot(db.as_bytes(), "Alice", Challenge([0; 16]), &answer),
            Err(INVALID)
        );
        assert_eq!(
            verify_snapshot(
                db.replace(key, &"00".repeat(32)).as_bytes(),
                "Alice",
                nonce(),
                &answer
            ),
            Err(INVALID)
        );
        assert_eq!(
            verify_snapshot(db.as_bytes(), "Alice", nonce(), &answer[..31]),
            Err(INVALID)
        );
        assert_ne!(
            Challenge::new().unwrap().bytes(),
            Challenge::new().unwrap().bytes()
        );
    }
}
