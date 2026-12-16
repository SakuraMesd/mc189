//! Модули клиента 1.8.9 (docs/CLIENT-MODULES.md): окна и прочий код клиента, который приходит с сервера при входе, — без
//! выпуска лаунчера и без перезапуска игры. Папка module/client: `<id>.jar` и `<id>.json` {id, version, sig}. Подпись
//! ставит tools/module189.py ключом обновлений; проверяет её клиент — сервер файл только отдаёт (assets.rs, по SHA-256).
//! Клиент говорит MC189|ModsC (умею), сервер отвечает MC189|Mods (JSON-список) и шлёт его снова, когда файлы изменились.
use crate::proto::Buf;
use crate::{send, Shared};
use serde_json::{json, Value};
use std::collections::HashSet;
use std::sync::Mutex;
use std::time::SystemTime;

const MAX: u64 = 8 << 20;

#[derive(Default)]
struct St {
    /// файлы папки: имя, время, длина — чтобы заметить правку
    stamp: Vec<(String, Option<SystemTime>, u64)>,
    list: String,
    able: HashSet<i32>,
}

static ST: Mutex<Option<St>> = Mutex::new(None);

fn with<R>(f: impl FnOnce(&mut St) -> R) -> R {
    f(ST.lock().unwrap().get_or_insert_with(|| St { list: "[]".into(), ..Default::default() }))
}

fn dir() -> std::path::PathBuf {
    crate::modules::dir().join("client")
}

fn valid_id(s: &str) -> bool {
    !s.is_empty() && s.len() <= 32 && s.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_' || b == b'-')
}

fn stamp() -> Vec<(String, Option<SystemTime>, u64)> {
    let mut v: Vec<_> = std::fs::read_dir(dir())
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

/// Описания и файлы папки → список для клиента. Непарный или испорченный модуль — в журнал и пропустить.
fn read() -> Vec<Value> {
    let mut names: Vec<String> = std::fs::read_dir(dir()).map(|r| r.flatten().filter_map(|e| e.file_name().to_str()?.strip_suffix(".json").map(str::to_string)).collect()).unwrap_or_default();
    names.sort();
    let mut out = Vec::new();
    for n in names {
        let one = || -> Result<Value, String> {
            let v: Value = serde_json::from_slice(&std::fs::read(dir().join(format!("{n}.json"))).map_err(|e| e.to_string())?).map_err(|e| e.to_string())?;
            let (id, ver, sig) = (v["id"].as_str().unwrap_or(""), v["version"].as_str().unwrap_or(""), v["sig"].as_str().unwrap_or(""));
            if id != n || !valid_id(id) || ver.is_empty() || ver.len() > 32 || sig.len() != 128 {
                return Err("в описании не то id, version или sig".into());
            }
            let jar = dir().join(format!("{n}.jar"));
            let len = std::fs::metadata(&jar).map_err(|e| format!("{}: {e}", jar.display()))?.len();
            if len > MAX {
                return Err(format!("больше {} МБ", MAX >> 20));
            }
            let d = std::fs::read(&jar).map_err(|e| e.to_string())?;
            let size = d.len();
            Ok(json!({ "id": id, "version": ver, "sha": crate::assets::add(d), "size": size, "sig": sig }))
        };
        match one() {
            Ok(v) => out.push(v),
            Err(e) => println!("[модули клиента] {n}: {e} — пропущен"),
        }
    }
    out
}

fn packet(list: &str) -> Vec<u8> {
    Buf::packet(0x3F).string("MC189|Mods").bytes(list.as_bytes()).take()
}

/// Клиент умеет модули: запомнить и ответить списком.
pub fn hello(player: i32) -> Vec<u8> {
    with(|s| {
        s.able.insert(player);
        packet(&s.list)
    })
}

pub fn forget(player: i32) {
    with(|s| s.able.remove(&player));
}

/// Раз в две секунды: файлы заменили — новый список всем, кто умеет. Файл ещё копируют — подождать, пока не устоится.
pub fn tick(sh: &Shared, n: u64) {
    if n % 40 != 0 {
        return;
    }
    static LAST: Mutex<Vec<(String, Option<SystemTime>, u64)>> = Mutex::new(Vec::new());
    let now = stamp();
    let steady = std::mem::replace(&mut *LAST.lock().unwrap(), now.clone()) == now;
    if !steady || with(|s| s.stamp == now) {
        return;
    }
    let list = read();
    println!("[модули клиента] {}", if list.is_empty() { "нет".into() } else { list.iter().map(|v| format!("{} {}", v["id"].as_str().unwrap_or(""), v["version"].as_str().unwrap_or(""))).collect::<Vec<_>>().join(", ") });
    let (pkt, who) = with(|s| {
        s.stamp = now;
        s.list = Value::Array(list).to_string();
        (packet(&s.list), s.able.clone())
    });
    let players = sh.players.lock().unwrap();
    for p in who {
        if let Some(pl) = players.get(&p) {
            send(&pl.tx, pkt.clone());
        }
    }
}
