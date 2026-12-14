//! Режимы и онлайн для лаунчера (docs/LAUNCHER-MODES.md): GET /account/status. Имена, описания, порядок — в launcher-modes.json
//! (перечитывается сам), онлайн — кто через прокси на каком сервере; у серверов мимо прокси («ping:адрес») — их же ответом
//! на запрос списка серверов, раз в 15 с.
use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;

pub struct Status {
    path: String,
    /// настройки и время их файла
    cfg: Mutex<(Option<SystemTime>, Value)>,
    /// «ping:адрес» → онлайн; None — не ответил
    pings: Mutex<HashMap<String, Option<i64>>>,
}

impl Status {
    pub fn new(path: &str) -> Arc<Status> {
        Arc::new(Status { path: path.into(), cfg: Mutex::new((None, json!({"modes": []}))), pings: Default::default() })
    }

    /// Настройки; файл поменялся — перечитать (испорчен — остаёмся на прежних).
    fn modes(&self) -> Vec<Value> {
        let t = std::fs::metadata(&self.path).and_then(|m| m.modified()).ok();
        let mut c = self.cfg.lock().unwrap();
        if t.is_some() && c.0 != t {
            match std::fs::read(&self.path).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()).filter(|v| v["modes"].is_array()) {
                Some(v) => c.1 = v,
                None => eprintln!("{}: не JSON или нет modes — остаюсь на прежних", self.path),
            }
            c.0 = t;
        }
        c.1["modes"].as_array().cloned().unwrap_or_default()
    }

    /// Ответ лаунчеру: режимы с онлайном (null — сервер не отвечает или неизвестно).
    pub fn json(&self, online: &HashMap<String, String>) -> Value {
        let p = self.pings.lock().unwrap().clone();
        let modes: Vec<Value> = self
            .modes()
            .into_iter()
            .map(|mut m| {
                let k = m["online"].as_str().unwrap_or("").to_string();
                m["online"] = match k.as_str() {
                    "" => Value::Null,
                    k if k.starts_with("ping:") => json!(p.get(k).copied().flatten()),
                    k => json!(online.values().filter(|v| v.as_str() == k).count()),
                };
                m
            })
            .collect();
        json!({"ok": true, "modes": modes})
    }

    pub async fn watch(self: Arc<Self>) {
        loop {
            for m in self.modes() {
                let Some(k) = m["online"].as_str().filter(|k| k.starts_with("ping:")) else { continue };
                let n = tokio::time::timeout(Duration::from_secs(4), ping(&k[5..])).await.ok().flatten();
                self.pings.lock().unwrap().insert(k.to_string(), n);
            }
            tokio::time::sleep(Duration::from_secs(15)).await;
        }
    }
}

/// Запрос «список серверов» (handshake next=1, status): сколько игроков.
async fn ping(addr: &str) -> Option<i64> {
    let (host, port) = addr.rsplit_once(':')?;
    let mut c = TcpStream::connect(addr).await.ok()?;
    let mut h = vec![0u8];
    crate::put_varint(&mut h, 47);
    crate::put_varint(&mut h, host.len() as i32);
    h.extend_from_slice(host.as_bytes());
    h.extend_from_slice(&port.parse::<u16>().ok()?.to_be_bytes());
    h.push(1);
    let mut out = crate::frame(&h);
    out.extend_from_slice(&[1, 0]);
    c.write_all(&out).await.ok()?;
    let mut b = Vec::new();
    loop {
        let mut t = [0u8; 4096];
        let n = c.read(&mut t).await.ok()?;
        if n == 0 || b.len() > 1 << 20 {
            return None;
        }
        b.extend_from_slice(&t[..n]);
        let Some((len, k)) = crate::varint(&b) else { continue };
        if b.len() < k + len as usize {
            continue;
        }
        let body = &b[k + 1..k + len as usize];
        let (_, j) = crate::varint(body)?;
        let v: Value = serde_json::from_slice(&body[j..]).ok()?;
        return v["players"]["online"].as_i64();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn online_and_reload() {
        let p = std::env::temp_dir().join(format!("mc189-modes-{}.json", std::process::id()));
        std::fs::write(&p, include_str!("../../tools/launcher-modes.json")).unwrap();
        let s = Status::new(p.to_str().unwrap());
        let on: HashMap<String, String> = [("a", "sao"), ("b", "sao"), ("c", "cham")].iter().map(|(k, v)| (k.to_string(), v.to_string())).collect();
        let v = s.json(&on);
        assert_eq!(v["modes"][0]["online"], 2);
        assert_eq!(v["modes"][1]["online"], 1);
        assert!(v["modes"][2]["online"].is_null()); // ещё не спрашивали
        s.pings.lock().unwrap().insert("ping:2.152.87.39:25593".into(), Some(7));
        assert_eq!(s.json(&on)["modes"][2]["online"], 7);
        // испорченный файл — прежний список
        std::thread::sleep(Duration::from_millis(30));
        std::fs::write(&p, "{").unwrap();
        assert_eq!(s.json(&on)["modes"].as_array().unwrap().len(), 3);
        let _ = std::fs::remove_file(p);
    }
}
