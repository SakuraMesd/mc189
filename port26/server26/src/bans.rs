//! Баны — тот же bans.json, что у сервера 1.8.9 (admin.rs): { "<ник в нижнем регистре>": {name, reason, by} }.
//! Путь: MC26_BANS, иначе MC189_BANS, иначе bans.json рядом с запуском. Проверка — при входе (login.rs).

use std::{
    path::PathBuf,
    sync::{Mutex, OnceLock},
};

use serde_json::{Map, Value, json};

fn path() -> PathBuf {
    PathBuf::from(std::env::var("MC26_BANS").or_else(|_| std::env::var("MC189_BANS")).unwrap_or_else(|_| "bans.json".into()))
}

fn bans() -> &'static Mutex<Map<String, Value>> {
    static B: OnceLock<Mutex<Map<String, Value>>> = OnceLock::new();
    B.get_or_init(|| Mutex::new(std::fs::read(path()).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default()))
}

/// Причина бана (Some) — вход запрещён.
pub fn banned(name: &str) -> Option<String> {
    bans().lock().unwrap().get(&name.to_lowercase()).map(|v| v["reason"].as_str().unwrap_or("").to_string())
}

pub fn ban(name: &str, reason: &str, by: &str) {
    let mut b = bans().lock().unwrap();
    b.insert(name.to_lowercase(), json!({"name": name, "reason": reason, "by": by}));
    let _ = std::fs::write(path(), serde_json::to_vec_pretty(&*b).unwrap_or_default());
}

pub fn unban(name: &str) -> bool {
    let mut b = bans().lock().unwrap();
    let had = b.remove(&name.to_lowercase()).is_some();
    if had {
        let _ = std::fs::write(path(), serde_json::to_vec_pretty(&*b).unwrap_or_default());
    }
    had
}

pub fn list() -> Vec<String> {
    bans().lock().unwrap().values().map(|v| format!("{} ({})", v["name"].as_str().unwrap_or("?"), v["reason"].as_str().unwrap_or(""))).collect()
}

pub fn text(reason: &str) -> String {
    if reason.is_empty() { "§cТы забанен на этом сервере".into() } else { format!("§cТы забанен: {reason}") }
}
