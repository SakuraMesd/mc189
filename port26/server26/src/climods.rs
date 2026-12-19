//! Модули клиента 26.4.1 (clientmods.rs 1.8.9; клиент — loader26/ClientMods.java, docs/MODULES26.md): окна и прочий код клиента,
//! который приходит с сервера при входе, — без выпуска лаунчера и без перезапуска игры. Папка `client-mods26/` (или
//! `MC26_CLIENT_MODS`): `<id>.jar` и `<id>.json` {id, version, sig}. Подпись ставит tools/module26c.py ключом обновлений,
//! проверяет её клиент — сервер файлы только раздаёт.
//! Канал honoka:modsc (клиент): [1] — умею модули (после hohello, при входе); [2, 64, sha, место u32] — кусок файла.
//! Канал honoka:mods (сервер): [1] + JSON-список [{id, version, sha, size, sig}]; [2, 64, sha, место u32, всего u32, байты] — кусок.
//! Файлы заменили — новый список всем, кто умеет (прежняя версия у игрока работает, пока не скачалась новая).
use crate::game::{Out, World};
use serde_json::{Value, json};
use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Mutex};
use std::time::SystemTime;

pub const CH: &str = "honoka:mods";
pub const CH_C: &str = "honoka:modsc";
const MAX: u64 = 8 << 20;
/// кусок файла за пакет (клиент сам просит следующий)
const PIECE: usize = 30000;

type Stamp = Vec<(String, Option<SystemTime>, u64)>;

#[derive(Default)]
struct St {
    /// файлы папки: имя, время, длина — чтобы заметить правку
    stamp: Option<Stamp>,
    list: String,
    files: HashMap<String, Arc<Vec<u8>>>,
    able: HashSet<i32>,
}

static ST: Mutex<Option<St>> = Mutex::new(None);

fn with<R>(f: impl FnOnce(&mut St) -> R) -> R {
    f(ST.lock().unwrap().get_or_insert_with(|| St { list: "[]".into(), ..Default::default() }))
}

pub fn dir() -> std::path::PathBuf {
    std::env::var("MC26_CLIENT_MODS").unwrap_or_else(|_| "client-mods26".into()).into()
}

fn valid_id(s: &str) -> bool {
    !s.is_empty() && s.len() <= 32 && s.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_' || b == b'-')
}

fn valid_version(s: &str) -> bool {
    !s.is_empty() && s.len() <= 32 && s.bytes().all(|b| b.is_ascii_alphanumeric() || b"._+-".contains(&b))
}

pub fn sha256_hex(d: &[u8]) -> String {
    use sha2::Digest;
    sha2::Sha256::digest(d).iter().map(|b| format!("{b:02x}")).collect()
}

fn stamp(dir: &std::path::Path) -> Stamp {
    let mut v: Stamp = std::fs::read_dir(dir)
        .map(|r| {
            r.flatten()
                .filter_map(|e| {
                    let n = e.file_name().to_str()?.to_string();
                    let m = e.metadata().ok()?;
                    (n.ends_with(".jar") || n.ends_with(".json")).then(|| (n, m.modified().ok(), m.len()))
                })
                .collect()
        })
        .unwrap_or_default();
    v.sort();
    v
}

/// Описания и файлы папки → список для клиента и файлы по sha. Непарный или испорченный модуль — в журнал и пропустить.
pub fn read(dir: &std::path::Path) -> (Vec<Value>, HashMap<String, Arc<Vec<u8>>>) {
    let mut names: Vec<String> = std::fs::read_dir(dir)
        .map(|r| r.flatten().filter_map(|e| e.file_name().to_str()?.strip_suffix(".json").map(str::to_string)).collect())
        .unwrap_or_default();
    names.sort();
    let (mut out, mut files) = (Vec::new(), HashMap::new());
    for n in names {
        let one = || -> Result<(Value, String, Vec<u8>), String> {
            let v: Value = serde_json::from_slice(&std::fs::read(dir.join(format!("{n}.json"))).map_err(|e| e.to_string())?).map_err(|e| e.to_string())?;
            let (id, ver, sig) = (v["id"].as_str().unwrap_or(""), v["version"].as_str().unwrap_or(""), v["sig"].as_str().unwrap_or(""));
            if id != n || !valid_id(id) || !valid_version(ver) || sig.len() != 128 || !sig.bytes().all(|b| b.is_ascii_hexdigit()) {
                return Err("в описании не то id, version или sig".into());
            }
            let jar = dir.join(format!("{n}.jar"));
            let len = std::fs::metadata(&jar).map_err(|e| format!("{}: {e}", jar.display()))?.len();
            if len > MAX {
                return Err(format!("больше {} МБ", MAX >> 20));
            }
            let d = std::fs::read(&jar).map_err(|e| e.to_string())?;
            let sha = sha256_hex(&d);
            Ok((json!({ "id": id, "version": ver, "sha": sha, "size": d.len(), "sig": sig }), sha, d))
        };
        match one() {
            Ok((v, sha, d)) => {
                out.push(v);
                files.insert(sha, Arc::new(d));
            }
            Err(e) => println!("[модули клиента] {n}: {e} — пропущен"),
        }
    }
    (out, files)
}

pub fn list_packet(list: &str) -> Vec<u8> {
    let mut b = vec![1u8];
    b.extend_from_slice(list.as_bytes());
    b
}

/// Запрос куска [2, 64, sha, место] → ответ [2, 64, sha, место, всего, байты]; чужой sha или место за концом — None.
pub fn piece(files: &HashMap<String, Arc<Vec<u8>>>, req: &[u8]) -> Option<Vec<u8>> {
    if req.len() != 70 || req[0] != 2 || req[1] != 64 {
        return None;
    }
    let sha = std::str::from_utf8(&req[2..66]).ok()?;
    let off = u32::from_be_bytes(req[66..70].try_into().ok()?) as usize;
    let d = files.get(sha)?;
    if off >= d.len() {
        return None;
    }
    let end = (off + PIECE).min(d.len());
    let mut b = Vec::with_capacity(74 + end - off);
    b.extend_from_slice(&req[..66]);
    b.extend_from_slice(&(off as u32).to_be_bytes());
    b.extend_from_slice(&(d.len() as u32).to_be_bytes());
    b.extend_from_slice(&d[off..end]);
    Some(b)
}

/// Папку прочитать сейчас (первый вход или файлы поменялись); true — список другой.
fn refresh(s: &mut St, now: Stamp) -> bool {
    if s.stamp.as_ref() == Some(&now) {
        return false;
    }
    let (list, files) = read(&dir());
    println!(
        "[модули клиента] {}",
        if list.is_empty() { "нет".into() } else { list.iter().map(|v| format!("{} {}", v["id"].as_str().unwrap_or(""), v["version"].as_str().unwrap_or(""))).collect::<Vec<_>>().join(", ") }
    );
    s.stamp = Some(now);
    s.files = files;
    let list = Value::Array(list).to_string();
    std::mem::replace(&mut s.list, list) != s.list
}

/// Сообщение клиента на honoka:modsc.
pub fn packet(world: &World, eid: i32, data: &[u8]) {
    match data.first() {
        Some(1) => {
            let pkt = with(|s| {
                if s.stamp.is_none() {
                    refresh(s, stamp(&dir()));
                }
                s.able.insert(eid);
                list_packet(&s.list)
            });
            world.send_to(eid, Out::Payload(CH.into(), pkt));
        }
        Some(2) => {
            if let Some(b) = with(|s| piece(&s.files, data)) {
                world.send_to(eid, Out::Payload(CH.into(), b));
            }
        }
        _ => {}
    }
}

/// Раз в две секунды (main.rs): файлы заменили — новый список всем, кто умеет. Файл ещё копируют — подождать, пока не устоится.
pub fn tick(world: &World) {
    static LAST: Mutex<Option<Stamp>> = Mutex::new(None);
    let now = stamp(&dir());
    let steady = LAST.lock().unwrap().replace(now.clone()).as_ref() == Some(&now);
    let online: HashSet<i32> = world.player_ids().into_iter().collect();
    let send = with(|s| {
        s.able.retain(|p| online.contains(p));
        if !steady || s.stamp.is_none() || !refresh(s, now) {
            return None;
        }
        Some((list_packet(&s.list), s.able.clone()))
    });
    if let Some((pkt, who)) = send {
        for p in who {
            world.send_to(p, Out::Payload(CH.into(), pkt.clone()));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn list_and_pieces() {
        let d = std::env::temp_dir().join(format!("climods-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        let jar: Vec<u8> = (0..70000u32).map(|i| (i * 7) as u8).collect();
        std::fs::write(d.join("check.jar"), &jar).unwrap();
        let sig = "ab".repeat(64);
        std::fs::write(d.join("check.json"), format!(r#"{{"id":"check","version":"1.0.0","sig":"{sig}"}}"#)).unwrap();
        // без файла, чужой id, плохая подпись — пропущены
        std::fs::write(d.join("lost.json"), format!(r#"{{"id":"lost","version":"1","sig":"{sig}"}}"#)).unwrap();
        std::fs::write(d.join("x.json"), format!(r#"{{"id":"y","version":"1","sig":"{sig}"}}"#)).unwrap();
        std::fs::write(d.join("short.jar"), b"1").unwrap();
        std::fs::write(d.join("short.json"), r#"{"id":"short","version":"1","sig":"ab"}"#).unwrap();
        let (list, files) = read(&d);
        assert_eq!(list.len(), 1);
        let sha = sha256_hex(&jar);
        assert_eq!(list[0]["sha"], sha.as_str());
        assert_eq!(list[0]["size"], 70000);
        assert_eq!(list_packet("[]"), b"\x01[]");
        // склейка кусков
        let mut got = Vec::new();
        loop {
            let mut req = vec![2u8, 64];
            req.extend_from_slice(sha.as_bytes());
            req.extend_from_slice(&(got.len() as u32).to_be_bytes());
            let Some(p) = piece(&files, &req) else { break };
            assert_eq!(u32::from_be_bytes(p[70..74].try_into().unwrap()), 70000);
            got.extend_from_slice(&p[74..]);
        }
        assert_eq!(got, jar);
        let mut bad = vec![2u8, 64];
        bad.extend_from_slice("0".repeat(64).as_bytes());
        bad.extend_from_slice(&0u32.to_be_bytes());
        assert!(piece(&files, &bad).is_none());
        let _ = std::fs::remove_dir_all(&d);
    }
}
