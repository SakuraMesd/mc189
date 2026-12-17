//! Обновления клиента с нашего хоста без перекачивания лаунчера (docs/CLIENT-UPDATES.md).
//!
//! На хосте (BASES): `manifest.json` — что сейчас актуально, `manifest.sig` — подпись ed25519 (hex) его байтов
//! закрытым ключом проекта (tools/cadance-sign; открытый — PUBKEY ниже), и `files/<sha256>` — сами файлы.
//! Лаунчер: скачать список → проверить подпись → номер `seq` не меньше уже принятого (нельзя подсунуть старый
//! подписанный список) → нужные файлы из кэша `<данные>/upd/files/<sha256>` или с хоста (проверка sha256 и размера).
//! Хост недоступен, подпись не сошлась, файл битый — берём то, что вшито в лаунчер (игра всё равно запускается).
use ed25519_dalek::{Signature, Verifier, VerifyingKey};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::io::Read;
use std::path::{Path, PathBuf};
use std::time::Duration;

/// Открытый ключ подписи обновлений (закрытый — ~/.mc189-sign.key у разработчиков и /root/keys на сервере).
pub const PUBKEY: &str = "15579be6886c3dd438413a23baa1b2f1cd37402d30d7434b09a269b76372a8e6";
/// Сайт (docs/WEB-HOST.md); последний — прежний адрес, запасной на время переезда. Между ними — зеркала из подписанного списка.
const BASES: [&str; 2] = ["https://mc-ru.org/upd/", "https://node.hoka.ink:8444/cadance/upd/"];
/// Больше не качаем (защита от подмены размера на хосте).
const MAX_FILE: u64 = 256 << 20;

/// Принятый список обновлений.
#[derive(Clone, Debug)]
pub struct Manifest {
    pub seq: u64,
    pub json: Value,
}

impl Manifest {
    /// Запись о файле: (sha256, размер).
    pub fn entry(&self, name: &str) -> Option<(String, u64)> {
        let e = &self.json["files"][name];
        let sha = e["sha256"].as_str()?.to_ascii_lowercase();
        (sha.len() == 64 && sha.bytes().all(|c| c.is_ascii_hexdigit())).then(|| (sha, e["size"].as_u64().unwrap_or(0)))
    }
}

/// Обновления включены (CADANCE_UPD=0 — нет).
pub fn on() -> bool {
    std::env::var("CADANCE_UPD").as_deref() != Ok("0")
}

/// Откуда качать, по очереди: CADANCE_UPD_BASE (проверки на своём HTTP; через пробел — несколько) или сайт, зеркала
/// («mirrors» в списке m) и прежний адрес.
fn bases(m: Option<&Value>) -> Vec<String> {
    if !on() {
        return Vec::new();
    }
    if let Ok(b) = std::env::var("CADANCE_UPD_BASE") {
        return b.split_whitespace().map(str::to_string).collect();
    }
    let extra = m.and_then(|m| m["mirrors"].as_array()).into_iter().flatten().filter_map(Value::as_str);
    let mut out = vec![BASES[0].to_string()];
    for b in extra.filter(|b| b.starts_with("https://")).take(4).chain([BASES[1]]) {
        if !out.iter().any(|x| x == b) {
            out.push(b.to_string());
        }
    }
    out
}

/// Адрес файла. В зеркале с «{}» папок нет (выпуски GitHub) — на его место встаёт одно имя.
fn at(base: &str, path: &str) -> String {
    if base.contains("{}") {
        return base.replace("{}", path.rsplit('/').next().unwrap_or(path));
    }
    format!("{}/{path}", base.trim_end_matches('/'))
}

/// Первый адрес, с которого получилось; ошибка — все причины.
fn first<T>(bases: &[String], f: impl Fn(&str) -> Result<T, String>) -> Result<T, String> {
    let mut why = Vec::new();
    for b in bases {
        match f(b) {
            Ok(v) => return Ok(v),
            Err(e) => why.push(e),
        }
    }
    Err(if why.is_empty() { "обновления выключены (CADANCE_UPD=0)".into() } else { why.join("; ") })
}

fn agent() -> ureq::Agent {
    crate::install::agent()
}

fn get(url: &str, limit: u64) -> Result<Vec<u8>, String> {
    let r = agent().get(url).timeout(Duration::from_secs(if limit > 1 << 20 { 600 } else { 10 })).call().map_err(|e| format!("{url}: {e}"))?;
    let mut b = Vec::new();
    r.into_reader().take(limit + 1).read_to_end(&mut b).map_err(|e| format!("{url}: {e}"))?;
    if b.len() as u64 > limit {
        return Err(format!("{url}: больше {limit} байт"));
    }
    Ok(b)
}

fn unhex(s: &str) -> Option<Vec<u8>> {
    let s = s.trim();
    // только hex-цифры: иначе срез по байтам разрезал бы букву (не-ASCII от чужого хоста — паника вместо отказа)
    if s.len() % 2 != 0 || !s.bytes().all(|c| c.is_ascii_hexdigit()) {
        return None;
    }
    (0..s.len() / 2).map(|i| u8::from_str_radix(&s[2 * i..2 * i + 2], 16).ok()).collect()
}

pub fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

/// Подпись списка: верна ли (открытый ключ — PUBKEY).
pub fn verify(data: &[u8], sig_hex: &str) -> bool {
    let (Some(pk), Some(sig)) = (unhex(PUBKEY), unhex(sig_hex)) else { return false };
    let (Ok(pk), Ok(sig)) = (<[u8; 32]>::try_from(pk), <[u8; 64]>::try_from(sig)) else { return false };
    let Ok(pk) = VerifyingKey::from_bytes(&pk) else { return false };
    pk.verify(data, &Signature::from_bytes(&sig)).is_ok()
}

fn dir(root: &Path) -> PathBuf {
    root.join("upd")
}

/// Нижний порог номера выпуска: выпуск, с которым собран этот лаунчер (CADANCE_BUILD — tools/publish_client.py
/// --cadance). Список старее него не берём даже при первом запуске: вшитое в лаунчер не старее его.
pub fn floor() -> u64 {
    option_env!("CADANCE_BUILD").and_then(|s| s.parse().ok()).unwrap_or(0)
}

fn seen(d: &Path) -> u64 {
    let f: u64 = std::fs::read_to_string(d.join("seq")).ok().and_then(|s| s.trim().parse().ok()).unwrap_or(0);
    f.max(floor())
}

/// Запись файла целиком: во временный и переименование (оборванная запись не оставит полфайла).
fn put(path: &Path, b: &[u8]) {
    let tmp = path.with_extension(format!("tmp{}", std::process::id()));
    if std::fs::write(&tmp, b).is_ok() && std::fs::rename(&tmp, path).is_err() {
        let _ = std::fs::remove_file(&tmp);
    }
}

/// Проверка обновлений из двух мест сразу (самообновление и «Играть») — по очереди.
static LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());

fn parse(data: &[u8], sig: &str) -> Result<Manifest, String> {
    if !verify(data, sig) {
        return Err("подпись списка обновлений не сошлась — не беру".into());
    }
    let json: Value = serde_json::from_slice(data).map_err(|e| format!("список обновлений: {e}"))?;
    let seq = json["seq"].as_u64().ok_or("список обновлений: нет seq")?;
    Ok(Manifest { seq, json })
}

/// Последний принятый список (сохранён у игрока с подписью): без связи с хостом играем на нём, а не на вшитом.
pub fn cached(root: &Path) -> Option<Manifest> {
    let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let d = dir(root);
    let m = parse(&std::fs::read(d.join("manifest.json")).ok()?, &std::fs::read_to_string(d.join("manifest.sig")).ok()?).ok()?;
    (m.seq >= seen(&d)).then_some(m)
}

/// Скачать и проверить список. Ошибка — строка для журнала (лаунчер играет на сохранённом или вшитом).
pub fn fetch(root: &Path) -> Result<Manifest, String> {
    let old = cached(root);
    let floor = seen(&dir(root));
    let (data, sig, m) = first(&bases(old.as_ref().map(|m| &m.json)), |b| {
        let data = get(&at(b, "manifest.json"), 1 << 20)?;
        let sig = String::from_utf8_lossy(&get(&at(b, "manifest.sig"), 4096)?).trim().to_string();
        let m = parse(&data, &sig).map_err(|e| format!("{b}: {e}"))?;
        // зеркало отстало — спросить следующее
        if m.seq < floor {
            return Err(format!("{b}: список обновлений старее принятого ({} < {floor})", m.seq));
        }
        Ok((data, sig, m))
    })?;
    let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let d = dir(root);
    let seen = seen(&d);
    if m.seq < seen {
        return Err(format!("список обновлений старее принятого ({} < {seen}) — не беру", m.seq));
    }
    let _ = std::fs::create_dir_all(&d);
    // сначала список с подписью, потом номер: оборвалось посередине — номер старый, список читается заново
    put(&d.join("manifest.json"), &data);
    put(&d.join("manifest.sig"), sig.as_bytes());
    put(&d.join("seq"), m.seq.to_string().as_bytes());
    Ok(m)
}

/// Файл из списка: из кэша или с хоста; sha256 проверяется всегда. None — нет в списке или не скачать.
pub fn file(root: &Path, m: &Manifest, name: &str) -> Result<Option<Vec<u8>>, String> {
    let Some((sha, size)) = m.entry(name) else { return Ok(None) };
    let cache = dir(root).join("files");
    let path = cache.join(&sha);
    let ok = |b: &[u8]| hex(&Sha256::digest(b)) == sha && (size == 0 || b.len() as u64 == size);
    if let Ok(b) = std::fs::read(&path) {
        if ok(&b) {
            return Ok(Some(b));
        }
    }
    // без связи с хостом файла нет в кэше — не скачать
    let b = first(&bases(Some(&m.json)), |b| {
        let d = get(&at(b, &format!("files/{sha}")), if size > 0 { size.min(MAX_FILE) } else { MAX_FILE })?;
        if ok(&d) { Ok(d) } else { Err(format!("{b}: {name}: sha256 не сошёлся — не беру")) }
    })?;
    std::fs::create_dir_all(&cache).map_err(|e| e.to_string())?;
    let tmp = cache.join(format!("{sha}.part{}", std::process::id()));
    std::fs::write(&tmp, &b).map_err(|e| e.to_string())?;
    let _ = std::fs::rename(&tmp, &path);
    // старые версии того же файла не копим: оставить только упомянутые в текущем списке
    if let (Ok(rd), Some(files)) = (std::fs::read_dir(&cache), m.json["files"].as_object()) {
        let keep: Vec<String> = files.values().filter_map(|e| e["sha256"].as_str().map(str::to_ascii_lowercase)).collect();
        for e in rd.flatten() {
            let n = e.file_name().to_string_lossy().to_string();
            if n.len() == 64 && !keep.contains(&n) {
                let _ = std::fs::remove_file(e.path());
            }
        }
    }
    Ok(Some(b))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_bad_signatures() {
        assert!(!verify(b"{}", "00"));
        assert!(!verify(b"{}", &"ab".repeat(64)));
        assert!(!verify(b"{}", "не hex"));
        assert!(!verify(b"{}", "a\u{43d}a")); // не-ASCII чётной длины в байтах — отказ, не паника
        assert_eq!(unhex("0aFf"), Some(vec![10, 255]));
        assert_eq!(unhex("+1"), None);
    }

    #[test]
    fn mirrors_between_site_and_old_host() {
        let m = serde_json::json!({"mirrors": ["https://github.com/x/y/releases/latest/download/{}", "http://нет", BASES[0]]});
        let b = bases(Some(&m));
        assert_eq!(b, [BASES[0], "https://github.com/x/y/releases/latest/download/{}", BASES[1]]);
        assert_eq!(at(&b[0], "files/ab"), "https://mc-ru.org/upd/files/ab");
        assert_eq!(at(&b[1], "files/ab"), "https://github.com/x/y/releases/latest/download/ab");
        assert_eq!(first(&b, |u| if u.contains("github") { Ok(1) } else { Err("нет".into()) }), Ok(1));
        assert_eq!(first::<u8>(&b[..2], |_| Err("а".into())), Err("а; а".into()));
    }

    #[test]
    fn entry_needs_sha256() {
        let m = Manifest { seq: 1, json: serde_json::json!({"files": {"a": {"sha256": "AB".repeat(32), "size": 5}, "b": {"sha256": "xyz"}}}) };
        assert_eq!(m.entry("a"), Some(("ab".repeat(32), 5)));
        assert_eq!(m.entry("b"), None);
        assert_eq!(m.entry("c"), None);
    }
}
