//! Ресурсы модулей для клиента (docs/HOLO.md §3): шрифты, картинки, видео из папок module/<модуль>/{fonts,images,videos}/.
//! Клиент получает их по SHA-256 и хранит у себя (<игра>/mc189/assets/<sha>). Отдача — частями по запросу клиента
//! (MC189|AssetC 1 GET sha смещение → MC189|Asset 2 PART sha смещение всего байты): следующий кусок клиент просит,
//! когда принял предыдущий, — большой файл не забивает канал игрока.
use crate::proto::Buf;
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::SystemTime;

pub const KINDS: [&str; 3] = ["fonts", "images", "videos"];
const PART: usize = 256 * 1024;

fn limit(kind: &str) -> u64 {
    match kind {
        "videos" => 96 << 20,
        _ => 16 << 20,
    }
}

fn ext_ok(kind: &str, name: &str) -> bool {
    let n = name.to_ascii_lowercase();
    match kind {
        "fonts" => n.ends_with(".ttf") || n.ends_with(".otf"),
        "images" => n.ends_with(".png") || n.ends_with(".jpg") || n.ends_with(".jpeg"),
        "videos" => n.ends_with(".mjv"),
        _ => false,
    }
}

struct Entry {
    sha: String,
    len: u64,
    mtime: Option<SystemTime>,
}

#[derive(Default)]
struct St {
    /// (владелец, вид, имя) → запись
    by_name: HashMap<(String, String, String), Entry>,
    /// sha → данные
    data: HashMap<String, Arc<Vec<u8>>>,
}

static ST: Mutex<Option<St>> = Mutex::new(None);

fn valid_name(name: &str) -> bool {
    !name.is_empty() && name.len() <= 96 && !name.starts_with('.') && !name.contains(['/', '\\', ':']) && !name.contains("..")
}

fn path(owner: &str, kind: &str, name: &str) -> PathBuf {
    crate::modules::dir().join(owner).join(kind).join(name)
}

/// Имя ресурса → SHA-256 (файл читается, если изменился). Ошибка — текстом для журнала.
pub fn resolve(owner: &str, kind: &str, name: &str) -> Result<String, String> {
    if !KINDS.contains(&kind) || !valid_name(name) || !ext_ok(kind, name) {
        return Err(format!("{kind}/{name}: недопустимое имя или расширение"));
    }
    let p = path(owner, kind, name);
    let meta = std::fs::metadata(&p).map_err(|e| format!("{}: {e}", p.display()))?;
    if meta.len() > limit(kind) {
        return Err(format!("{}: больше {} МБ", p.display(), limit(kind) >> 20));
    }
    let key = (owner.to_string(), kind.to_string(), name.to_string());
    let mtime = meta.modified().ok();
    {
        let g = ST.lock().unwrap();
        if let Some(e) = g.as_ref().and_then(|s| s.by_name.get(&key)) {
            if e.len == meta.len() && e.mtime == mtime {
                return Ok(e.sha.clone());
            }
        }
    }
    let d = std::fs::read(&p).map_err(|e| format!("{}: {e}", p.display()))?;
    use sha2::Digest;
    let sha: String = sha2::Sha256::digest(&d).iter().map(|b| format!("{b:02x}")).collect();
    let mut g = ST.lock().unwrap();
    let s = g.get_or_insert_with(St::default);
    s.data.insert(sha.clone(), Arc::new(d));
    s.by_name.insert(key, Entry { sha: sha.clone(), len: meta.len(), mtime });
    Ok(sha)
}

/// Готовые байты (модули клиента, clientmods.rs) — отдавать по их SHA-256.
pub fn add(d: Vec<u8>) -> String {
    use sha2::Digest;
    let sha: String = sha2::Sha256::digest(&d).iter().map(|b| format!("{b:02x}")).collect();
    ST.lock().unwrap().get_or_insert_with(St::default).data.insert(sha.clone(), Arc::new(d));
    sha
}

/// Имена файлов вида kind в папке модуля (для редактора).
pub fn list(owner: &str, kind: &str) -> Vec<String> {
    let mut v: Vec<String> = std::fs::read_dir(crate::modules::dir().join(owner).join(kind))
        .map(|r| r.flatten().filter_map(|e| e.file_name().to_str().map(str::to_string)).filter(|n| valid_name(n) && ext_ok(kind, n)).collect())
        .unwrap_or_default();
    v.sort();
    v
}

/// Кусок ресурса для клиента: MC189|Asset 2 PART sha, u32 смещение, u32 всего, байты.
pub fn part(sha: &str, offset: u32) -> Option<Vec<u8>> {
    let d = ST.lock().unwrap().as_ref()?.data.get(sha)?.clone();
    let off = offset as usize;
    if off > d.len() {
        return None;
    }
    let end = (off + PART).min(d.len());
    Some(Buf::packet(0x3F).string("MC189|Asset").u8(2).string(sha).i32(offset as i32).i32(d.len() as i32).bytes(&d[off..end]).take())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn names() {
        assert!(valid_name("logo.png") && ext_ok("images", "logo.png"));
        assert!(!valid_name("../x.png") && !valid_name(".hidden") && !valid_name("a/b.png"));
        assert!(!ext_ok("images", "x.exe") && ext_ok("fonts", "Mono.TTF") && ext_ok("videos", "intro.mjv"));
    }
}
