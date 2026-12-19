//! Ресурсы голограмм для клиента (docs/HOLO.md §3, как server/src/assets.rs 1.8.9): шрифты, картинки, видео из папок
//! module/<модуль>/{fonts,images,videos}/. Клиент (loader26 mods/holo Assets) получает их по SHA-256 и хранит у себя
//! (<игра>/mc189/assets/<sha>). Отдача — частями по запросу: honoka:assetc 1 GET (u8 64, sha, i32 смещение) →
//! honoka:asset 2 PART (u8 64, sha, i32 смещение, i32 всего, байты); следующий кусок клиент просит, когда принял предыдущий.
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::SystemTime;

pub const KINDS: [&str; 3] = ["fonts", "images", "videos"];
/// кусок: пакет канала у загрузчика 26 — до 256 КиБ вместе с заголовком
const PART: usize = 192 * 1024;
pub const CH: &str = "honoka:asset";
pub const CH_C: &str = "honoka:assetc";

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

/// Имена файлов вида kind в папке модуля (для редактора).
pub fn list(owner: &str, kind: &str) -> Vec<String> {
    let mut v: Vec<String> = std::fs::read_dir(crate::modules::dir().join(owner).join(kind))
        .map(|r| r.flatten().filter_map(|e| e.file_name().to_str().map(str::to_string)).filter(|n| valid_name(n) && ext_ok(kind, n)).collect())
        .unwrap_or_default();
    v.sort();
    v
}

/// Кусок ресурса для клиента: 2 PART, u8 64, sha, u32 смещение, u32 всего, байты.
pub fn part(sha: &str, offset: u32) -> Option<Vec<u8>> {
    let d = ST.lock().unwrap().as_ref()?.data.get(sha)?.clone();
    let off = offset as usize;
    if off > d.len() || sha.len() != 64 {
        return None;
    }
    let end = (off + PART).min(d.len());
    let mut o = Vec::with_capacity(74 + end - off);
    o.push(2);
    o.push(64);
    o.extend_from_slice(sha.as_bytes());
    o.extend_from_slice(&offset.to_be_bytes());
    o.extend_from_slice(&(d.len() as u32).to_be_bytes());
    o.extend_from_slice(&d[off..end]);
    Some(o)
}

/// Запрос клиента honoka:assetc: 1 GET, u8 64, sha, i32 смещение → кусок.
pub fn request(body: &[u8]) -> Option<Vec<u8>> {
    if body.len() != 70 || body[0] != 1 || body[1] != 64 {
        return None;
    }
    let sha = std::str::from_utf8(&body[2..66]).ok()?;
    let off = i32::from_be_bytes(body[66..70].try_into().ok()?);
    part(sha, off.max(0) as u32)
}

/// Ресурсы, на которые ссылается стиль панели (panel_json 1.8.9): font, bg.image, video.src, теги <img:имя> и <font:имя>
/// в lines/pages (модуль holograms кладёт туда же ссылки слоёв холста) → {"вид/имя": sha}.
pub fn refs(owner: &str, p: &serde_json::Value) -> serde_json::Map<String, serde_json::Value> {
    use serde_json::Value;
    let mut refs: Vec<(&str, String)> = Vec::new();
    if let Some(f) = p.get("font").and_then(Value::as_str).filter(|f| !f.is_empty() && *f != "default") {
        refs.push(("fonts", f.to_string()));
    }
    if let Some(i) = p.pointer("/bg/image").and_then(Value::as_str).filter(|i| !i.is_empty()) {
        refs.push(("images", i.to_string()));
    }
    if let Some(i) = p.pointer("/video/src").and_then(Value::as_str).filter(|i| !i.is_empty()) {
        refs.push(("videos", i.to_string()));
    }
    let mut texts: Vec<&str> = p.get("lines").and_then(Value::as_array).into_iter().flatten().filter_map(Value::as_str).collect();
    for pg in p.get("pages").and_then(Value::as_array).into_iter().flatten() {
        texts.extend(pg.as_array().into_iter().flatten().filter_map(Value::as_str));
    }
    for t in texts {
        for (tag, kind) in [("<img:", "images"), ("<font:", "fonts")] {
            let mut rest = t;
            while let Some(i) = rest.find(tag) {
                rest = &rest[i + tag.len()..];
                let end = rest.find('>').unwrap_or(rest.len());
                let name = rest[..end].split(':').next().unwrap_or("").trim().to_string();
                if !name.is_empty() {
                    refs.push((kind, name));
                }
            }
        }
    }
    let mut map = serde_json::Map::new();
    for (kind, name) in refs {
        let key = format!("{kind}/{name}");
        if map.contains_key(&key) {
            continue;
        }
        match resolve(owner, kind, &name) {
            Ok(sha) => {
                map.insert(key, Value::String(sha));
            }
            Err(e) => println!("[{owner}] панель: {e}"),
        }
    }
    map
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

    #[test]
    fn parts_and_refs() {
        let dir = std::env::temp_dir().join(format!("assets26-{}", std::process::id()));
        std::fs::create_dir_all(dir.join("holotest/fonts")).unwrap();
        std::fs::create_dir_all(dir.join("holotest/videos")).unwrap();
        let big: Vec<u8> = (0..(PART + 10)).map(|i| i as u8).collect();
        std::fs::write(dir.join("holotest/videos/v.mjv"), &big).unwrap();
        std::fs::write(dir.join("holotest/fonts/A.ttf"), b"ttf").unwrap();
        // владелец — полный путь: dir().join(абсолютный) — он сам (без MC26_MODULES, тесты идут параллельно)
        let owner = dir.join("holotest").to_string_lossy().to_string();
        let p = serde_json::json!({"lines": ["<font:A.ttf>x<img:nope.png>"], "video": {"src": "v.mjv"}});
        let m = refs(&owner, &p);
        assert_eq!(m.len(), 2, "{m:?}");
        let sha = m["videos/v.mjv"].as_str().unwrap().to_string();
        let mut q = vec![1u8, 64];
        q.extend_from_slice(sha.as_bytes());
        q.extend_from_slice(&0i32.to_be_bytes());
        let a = request(&q).unwrap();
        assert_eq!((a[0], a[1], a.len()), (2, 64, 74 + PART));
        assert_eq!(u32::from_be_bytes(a[70..74].try_into().unwrap()) as usize, big.len());
        q[66..70].copy_from_slice(&(PART as i32).to_be_bytes());
        let b = request(&q).unwrap();
        assert_eq!(&b[74..], &big[PART..]);
        assert!(request(&q[..69]).is_none());
        let _ = std::fs::remove_dir_all(dir);
    }
}
