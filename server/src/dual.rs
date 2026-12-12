//! Режимы на настоящей 1.21.11 (docs/DUAL.md): команда `dual <id>` даёт клиенту адрес сервера Paper и одноразовый
//! пропуск. Клиент переключает окно на 1.21.11 и кладёт пропуск в адрес рукопожатия; плагин HonokaBridge его сверяет.
use hmac::{Hmac, Mac};
use serde_json::Value;
use sha2::Sha256;

/// Сколько живёт пропуск (с), Paper принимает не дальше 300.
const TTL: u64 = 120;

pub struct Target {
    pub host: String,
    pub port: u16,
    pub name: String,
}

/// Цель из dual.json (папка сервера; другой путь — MC189_DUAL).
pub fn target(id: &str) -> Result<Target, String> {
    let path = std::env::var("MC189_DUAL").unwrap_or_else(|_| "dual.json".into());
    let t = std::fs::read_to_string(&path).map_err(|_| format!("нет {path}"))?;
    parse(&t, id)
}

fn parse(t: &str, id: &str) -> Result<Target, String> {
    let v: Value = serde_json::from_str(t).map_err(|e| format!("dual.json: {e}"))?;
    let e = v.get(id).ok_or_else(|| format!("в dual.json нет «{id}»"))?;
    let host = e["host"].as_str().filter(|s| !s.is_empty()).ok_or("dual.json: нет host")?.to_string();
    let port = e["port"].as_u64().filter(|p| (1..=65535).contains(p)).ok_or("dual.json: нет port")? as u16;
    let name = e["name"].as_str().unwrap_or(id).to_string();
    Ok(Target { host, port, name })
}

/// Секрет из dual_secret.txt (нет — создаётся случайный).
fn secret() -> Result<Vec<u8>, String> {
    let path = std::env::var("MC189_DUAL_SECRET").unwrap_or_else(|_| "dual_secret.txt".into());
    if let Ok(t) = std::fs::read_to_string(&path) {
        return unhex(t.trim()).filter(|k| k.len() == 32).ok_or_else(|| format!("{path}: нужно 64 hex-символа"));
    }
    let mut k = [0u8; 32];
    getrandom::getrandom(&mut k).map_err(|e| e.to_string())?;
    std::fs::write(&path, hex(&k)).map_err(|e| format!("{path}: {e}"))?;
    println!("создан {path} — тот же секрет нужен плагину HonokaBridge (plugins/HonokaBridge/config.yml)");
    Ok(k.to_vec())
}

fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

fn unhex(s: &str) -> Option<Vec<u8>> {
    if s.len() % 2 != 0 || !s.bytes().all(|c| c.is_ascii_hexdigit()) {
        return None;
    }
    (0..s.len() / 2).map(|i| u8::from_str_radix(&s[2 * i..2 * i + 2], 16).ok()).collect()
}

fn sign(key: &[u8], nick: &str, until: u64) -> String {
    let msg = format!("hk1~{nick}~{until}");
    let mut m = Hmac::<Sha256>::new_from_slice(key).expect("ключ любой длины");
    m.update(msg.as_bytes());
    let mac = hex(&m.finalize().into_bytes());
    format!("{msg}~{}", &mac[..32])
}

/// Пропуск для ника, годен TTL секунд.
pub fn ticket(nick: &str) -> Result<String, String> {
    let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
    Ok(sign(&secret()?, nick, now + TTL))
}

/// Тело MC189|Dual.
pub fn message(id: &str, t: &Target, ticket: &str) -> String {
    serde_json::json!({ "id": id, "host": t.host, "port": t.port, "name": t.name, "ticket": ticket }).to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ticket_format() {
        // известное значение: тот же расчёт делает самотест плагина HonokaBridge
        let key = unhex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f").unwrap();
        let t = sign(&key, "Bob_1", 1800000000);
        let p: Vec<&str> = t.split('~').collect();
        assert_eq!(&p[..3], &["hk1", "Bob_1", "1800000000"]);
        assert_eq!(p[3].len(), 32);
        assert!(p[3].bytes().all(|c| matches!(c, b'0'..=b'9' | b'a'..=b'f')));
        assert_ne!(sign(&key, "Bob_2", 1800000000), t);
        println!("пропуск для сверки: {t}");
    }

    #[test]
    fn targets() {
        let j = r#"{"paper":{"host":"2.152.87.39","port":25593,"name":"Paper 1.21.11"}}"#;
        let t = parse(j, "paper").unwrap();
        assert_eq!((t.host.as_str(), t.port), ("2.152.87.39", 25593));
        assert!(parse(j, "nope").is_err());
        assert!(parse(r#"{"x":{"host":"h","port":0}}"#, "x").is_err());
        let m: Value = serde_json::from_str(&message("paper", &t, "hk1~a~1~b")).unwrap();
        assert_eq!(m["ticket"], "hk1~a~1~b");
    }
}
