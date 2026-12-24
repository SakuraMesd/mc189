//! Режимы (docs/LAUNCHER-MODES.md 1.8.9, launcher/src/modes.rs): имена, описания, адреса и онлайн приходят с базы
//! аккаунтов — меняются без выпуска лаунчера. Сервера не слышно — прошлый ответ (<данные>/launcher/modes26.json), а его
//! нет — вшитый список (assets/modes26.json). Отличие от 1.8.9: свой список для клиента 26 — `<база>status26`
//! (launcher-modes26.json на RU, формат — README), «Призон» (1.21.11) в нём не показываем.
use serde_json::{json, Value};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

const MAX: usize = 3;
/// Как часто спрашивать, пока игра не запущена (app.js 1.8.9 — раз в 30 с).
pub const EVERY: Duration = Duration::from_secs(30);
const BUILTIN: &str = include_str!("../assets/modes26.json");

#[derive(Clone, Debug, PartialEq)]
pub struct Mode {
    pub id: String,
    pub name: String,
    pub desc: String,
    pub image: String,
    /// куда ведёт «Играть»
    pub server: String,
    /// режим, в который войти сразу из лобби (-Dhonoka.go, как -Dmc189.go 1.8.9); пусто — остаться в лобби
    pub go: String,
    pub online: Option<i64>,
}

/// Имя из букв a-z, цифр, _ и -.
fn word(s: &str) -> bool {
    s.len() <= 32 && s.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_' || b == b'-')
}

fn line(s: &str, max: usize) -> bool {
    s.chars().count() <= max && !s.chars().any(char::is_control)
}

fn address(s: &str) -> bool {
    s.rsplit_once(':').is_some_and(|(h, p)| {
        !h.is_empty()
            && h.len() <= 64
            && h.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'-')
            && p.parse::<u16>().is_ok()
    })
}

/// Ответ сервера → режимы; непонятный режим — пропустить. «Призон» (paper, 1.21.11) клиенту 26 недоступен.
pub fn parse(v: &Value, live: bool) -> Vec<Mode> {
    let mut out = Vec::new();
    for m in v["modes"].as_array().into_iter().flatten() {
        let s = |k: &str| m[k].as_str().unwrap_or("").trim().to_string();
        let (id, name, desc, image, server, go) = (s("id"), s("name"), s("desc"), s("image"), s("server"), s("go"));
        if id.is_empty() || !word(&id) || name.is_empty() || !line(&name, 40) || !address(&server) {
            continue;
        }
        if id == "paper" || go == "paper" {
            continue;
        }
        out.push(Mode {
            id,
            name,
            desc: if line(&desc, 60) { desc } else { String::new() },
            image: if matches!(image.as_str(), "nebula" | "outpost") { image } else { "odyssey".into() },
            server,
            go: if word(&go) { go } else { String::new() },
            online: if live { m["online"].as_i64().map(|n| n.max(0)) } else { None },
        });
        if out.len() == MAX {
            break;
        }
    }
    out
}

pub fn builtin() -> Vec<Mode> {
    parse(&serde_json::from_str(BUILTIN).expect("assets/modes26.json"), false)
}

fn cache(root: &Path) -> PathBuf {
    root.join("launcher").join("modes26.json")
}

/// Что известно без сети. root — папка данных лаунчера.
pub fn known(root: &Path) -> Vec<Mode> {
    let l = std::fs::read(cache(root))
        .ok()
        .and_then(|b| serde_json::from_slice::<Value>(&b).ok())
        .map(|v| parse(&v, false))
        .unwrap_or_default();
    if l.is_empty() { builtin() } else { l }
}

/// Спросить базу; не ответила — то, что известно.
pub fn ask(root: &Path) -> Vec<Mode> {
    let r = crate::accounts::call(6, |u, t| crate::install::agent().get(&format!("{u}status26")).timeout(t).call());
    let Some(v) = r.ok().and_then(|r| r.into_json::<Value>().ok()) else { return known(root) };
    let l = parse(&v, true);
    if l.is_empty() {
        return known(root);
    }
    let f = cache(root);
    let _ = std::fs::create_dir_all(f.parent().unwrap());
    let _ = std::fs::write(f, json!({"modes": v["modes"]}).to_string());
    l
}

/// Выбранный режим. Такого больше нет — первый.
pub fn pick(root: &Path, id: &str) -> Mode {
    let l = known(root);
    l.iter().find(|m| m.id == id).unwrap_or(&l[0]).clone()
}

/// Опрос раз в 30 с в фоне, пока игра не запущена (playing). Сразу — известное без сети.
pub fn poll(root: PathBuf, playing: Arc<AtomicBool>) -> Arc<Mutex<Vec<Mode>>> {
    let out = Arc::new(Mutex::new(known(&root)));
    let o = out.clone();
    std::thread::spawn(move || loop {
        if !playing.load(Ordering::Relaxed) {
            let l = ask(&root);
            *o.lock().unwrap() = l;
        }
        std::thread::sleep(EVERY);
    });
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::accounts::stub;

    #[test]
    fn answer_is_checked() {
        let v = json!({"modes": [
            {"id": "sao", "name": "SAO", "server": "2.152.87.39:25591", "online": 3, "image": "чужая"},
            {"id": "плохой", "name": "x", "server": "a:1"},
            {"id": "x", "name": "x", "server": "a b:1"},
            {"id": "paper", "name": "Призон", "server": "play.mc-ru.org:25565", "go": "paper"},
            {"id": "cham", "name": "Хамелеон", "server": "node.hoka.ink:25591", "go": "cham; rm", "online": null},
        ]});
        let l = parse(&v, true);
        assert_eq!(l.len(), 2);
        assert_eq!((l[0].online, l[0].image.as_str()), (Some(3), "odyssey"));
        assert_eq!((l[1].go.as_str(), l[1].online), ("", None));
        assert!(parse(&v, false)[0].online.is_none());
        let b = builtin();
        assert_eq!(b.iter().map(|m| m.id.as_str()).collect::<Vec<_>>(), ["sao", "cham"]);
    }

    /// Разбор ответа базы, кэш и вшитый список: база молчит — прошлый ответ; нет и его — вшитый.
    #[test]
    fn status_and_cache() {
        let s = stub::get();
        let _g = stub::lock();
        let root = std::env::temp_dir().join(format!("cadance26-modes-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        assert_eq!(known(&root), builtin());
        *s.status.lock().unwrap() = json!({"ok": true, "modes": [
            {"id": "sao", "name": "Лобби", "server": "127.0.0.1:25699", "online": 5},
            {"id": "cham", "name": "Хамелеон", "server": "127.0.0.1:25699", "go": "cham", "online": 2},
        ]});
        let l = ask(&root);
        assert_eq!((l.len(), l[0].online, l[1].go.as_str()), (2, Some(5), "cham"));
        assert!(cache(&root).is_file());
        s.down.store(true, Ordering::SeqCst);
        let off = ask(&root);
        s.down.store(false, Ordering::SeqCst);
        assert_eq!((off.len(), off[0].server.as_str(), off[0].online), (2, "127.0.0.1:25699", None));
        assert_eq!(pick(&root, "cham").go, "cham");
        assert_eq!(pick(&root, "нет").id, "sao");
        // пустой или чужой ответ — не затирает кэш
        *s.status.lock().unwrap() = json!({"ok": true, "modes": []});
        assert_eq!(ask(&root).len(), 2);
        *s.status.lock().unwrap() = json!({"ok": true, "modes": []});
        let _ = std::fs::remove_dir_all(&root);
    }
}
