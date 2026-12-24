//! Новости для окон лаунчера (вкладка «Новости» на Mac; C API `cad_news`). Источник — только сайт: блок #news в
//! site/cadance/index.html пишет владелец, tools/site_news.py превращает его в news.json, tools/publish_site.py
//! выкладывает рядом со страницей (https://mc-ru.org/news.json). Здесь ничего не выдумывается: нет сети и нет
//! сохранённой копии — пустой список.
//!
//! news.json: `{"v":1,"items":[{"title","date":"ГГГГ-ММ-ДД","when":"20 декабря","text","image":"https://…"}]}`
//! (кроме title всё по желанию). Принятый список сохраняется в <root>/news.json — его показывают без сети.
use serde_json::{json, Value};
use std::io::Read;
use std::path::{Path, PathBuf};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

/// Больше — не новости, а ошибка хостинга.
const LIMIT: u64 = 256 << 10;
const MAX_ITEMS: usize = 30;
const WAIT: Duration = Duration::from_secs(8);

/// Сайт, за ним прежний адрес страницы (docs/DOWNLOAD-PAGE.md). CADANCE_NEWS — свои адреса через пробел (проверки).
pub fn urls() -> Vec<String> {
    match std::env::var("CADANCE_NEWS") {
        Ok(u) => u.split_whitespace().map(str::to_string).collect(),
        Err(_) => vec![
            "https://mc-ru.org/news.json".into(),
            "https://node.hoka.ink:8444/cadance/news.json".into(),
        ],
    }
}

pub fn cache_file(root: &Path) -> PathBuf {
    root.join("news.json")
}

/// Строка из поля: обрезать пробелы, не длиннее max знаков; пустая — None.
fn field(v: &Value, k: &str, max: usize) -> Option<String> {
    let s = v[k].as_str()?.trim();
    if s.is_empty() {
        return None;
    }
    Some(s.chars().take(max).collect())
}

fn iso_date(s: &str) -> bool {
    let b = s.as_bytes();
    b.len() == 10
        && b[4] == b'-'
        && b[7] == b'-'
        && b.iter().enumerate().all(|(i, c)| i == 4 || i == 7 || c.is_ascii_digit())
}

/// Разобрать и очистить news.json: только известные поля, картинка — только https. Ошибка — не список новостей.
pub fn parse(bytes: &[u8]) -> Result<Vec<Value>, String> {
    let v: Value = serde_json::from_slice(bytes).map_err(|e| format!("не JSON: {e}"))?;
    let list = v["items"].as_array().ok_or("нет items")?;
    let mut out = Vec::new();
    for it in list.iter().take(MAX_ITEMS) {
        let Some(title) = field(it, "title", 200) else { continue };
        let mut n = json!({"title": title});
        if let Some(d) = field(it, "date", 10).filter(|d| iso_date(d)) {
            n["date"] = d.into();
        }
        if let Some(w) = field(it, "when", 40) {
            n["when"] = w.into();
        }
        if let Some(t) = field(it, "text", 2000) {
            n["text"] = t.into();
        }
        if let Some(i) = field(it, "image", 500).filter(|i| i.starts_with("https://") && !i.contains(char::is_whitespace)) {
            n["image"] = i.into();
        }
        out.push(n);
    }
    Ok(out)
}

fn get(url: &str) -> Result<Vec<u8>, String> {
    let r = crate::install::agent().get(url).timeout(WAIT).call().map_err(|e| format!("{url}: {e}"))?;
    let mut b = Vec::new();
    r.into_reader().take(LIMIT + 1).read_to_end(&mut b).map_err(|e| format!("{url}: {e}"))?;
    if b.len() as u64 > LIMIT {
        return Err(format!("{url}: больше {LIMIT} байт"));
    }
    Ok(b)
}

fn now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_secs())
}

/// Новости: с первого ответившего адреса (и сохранить), иначе — сохранённая копия.
/// Ответ: {"ok":true,"items":[...],"source":"net"|"cache","fetched":секунды Unix} | {"ok":false,"error","items":[]}.
pub fn load(root: &Path, urls: &[String]) -> Value {
    let mut errors = Vec::new();
    for u in urls {
        match get(u).and_then(|b| parse(&b).map(|items| (b, items))) {
            Ok((_, items)) => {
                let t = now();
                let saved = json!({"v": 1, "fetched": t, "items": items});
                let f = cache_file(root);
                let tmp = f.with_extension("json.tmp");
                if std::fs::write(&tmp, saved.to_string()).is_ok() {
                    let _ = std::fs::rename(&tmp, &f);
                }
                return json!({"ok": true, "items": items, "source": "net", "fetched": t});
            }
            Err(e) => errors.push(e),
        }
    }
    let error = errors.join("; ");
    match std::fs::read(cache_file(root)) {
        Ok(b) => match (parse(&b), serde_json::from_slice::<Value>(&b)) {
            (Ok(items), Ok(v)) => json!({"ok": true, "items": items, "source": "cache", "fetched": v["fetched"], "error": error}),
            _ => json!({"ok": false, "error": error, "items": []}),
        },
        Err(_) => json!({"ok": false, "error": if error.is_empty() { "нет адреса".into() } else { error }, "items": []}),
    }
}

#[cfg(test)]
pub(crate) mod fake {
    //! Поддельный сайт: на каждый запрос — (код, тело) по пути.
    use std::io::{BufRead, BufReader, Write};
    use std::sync::{Arc, Mutex};

    pub type Pages = Arc<Mutex<Vec<(String, u16, String)>>>;

    /// Адрес http://127.0.0.1:порт и страницы (путь, код, тело) — менять можно на ходу.
    pub fn serve() -> (String, Pages) {
        let pages: Pages = Default::default();
        let l = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let base = format!("http://127.0.0.1:{}", l.local_addr().unwrap().port());
        let p = pages.clone();
        std::thread::spawn(move || {
            for mut c in l.incoming().flatten() {
                let mut r = BufReader::new(c.try_clone().unwrap());
                let mut first = String::new();
                let _ = r.read_line(&mut first);
                loop {
                    let mut h = String::new();
                    if r.read_line(&mut h).unwrap_or(0) == 0 || h.trim().is_empty() {
                        break;
                    }
                }
                let path = first.split_whitespace().nth(1).unwrap_or("").to_string();
                let (code, body) = p
                    .lock()
                    .unwrap()
                    .iter()
                    .find(|(q, _, _)| *q == path)
                    .map(|(_, c, b)| (*c, b.clone()))
                    .unwrap_or((404, "нет".into()));
                let _ = write!(
                    c,
                    "HTTP/1.1 {code} X\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                    body.len()
                );
            }
        });
        (base, pages)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tmp(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("cadance26-news-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn parse_keeps_only_known_and_safe() {
        let b = r#"{"v":1,"items":[
            {"title":"  Первая ","date":"2026-12-20","when":"20 декабря","text":"Текст","image":"https://mc-ru.org/img/a.webp","x":1},
            {"title":"","text":"без заголовка — пропустить"},
            {"title":"Вторая","date":"20.12.2026","image":"http://mc-ru.org/a.webp"},
            {"title":"Третья","image":"https://a b/c.webp"}]}"#.as_bytes();
        let v = parse(b).unwrap();
        assert_eq!(v.len(), 3);
        assert_eq!(v[0], json!({"title":"Первая","date":"2026-12-20","when":"20 декабря","text":"Текст","image":"https://mc-ru.org/img/a.webp"}));
        assert_eq!(v[1], json!({"title":"Вторая"}), "дата не ГГГГ-ММ-ДД и картинка не https — выкинуты");
        assert_eq!(v[2], json!({"title":"Третья"}));
        assert!(parse(b"<html>").is_err());
        assert!(parse(br#"{"v":1}"#).is_err());
        let many = json!({"items": (0..100).map(|i| json!({"title": format!("n{i}")})).collect::<Vec<_>>()});
        assert_eq!(parse(many.to_string().as_bytes()).unwrap().len(), MAX_ITEMS);
    }

    #[test]
    fn load_from_fake_site_then_cache_then_fallback() {
        let (base, pages) = fake::serve();
        let root = tmp("load");
        let body = r#"{"v":1,"items":[{"title":"Мы перешли","date":"2026-12-20","text":"Т"}]}"#;
        pages.lock().unwrap().push(("/news.json".into(), 200, body.into()));
        let urls = vec![format!("{base}/old-dns/news.json"), format!("{base}/news.json")];

        // первый адрес — 404, второй отвечает: новости с сети и копия на диске
        let v = load(&root, &urls);
        assert_eq!((v["ok"].clone(), v["source"].clone()), (json!(true), json!("net")), "{v}");
        assert_eq!(v["items"][0]["title"], json!("Мы перешли"));
        assert!(cache_file(&root).is_file());

        // сайт сломался (не JSON) — показываем сохранённое
        pages.lock().unwrap()[0] = ("/news.json".into(), 200, "<html>ошибка</html>".into());
        let v = load(&root, &urls);
        assert_eq!((v["ok"].clone(), v["source"].clone()), (json!(true), json!("cache")), "{v}");
        assert_eq!(v["items"][0]["date"], json!("2026-12-20"));
        assert!(v["error"].as_str().unwrap().contains("не JSON"));

        // 500 — тоже копия
        pages.lock().unwrap()[0] = ("/news.json".into(), 500, "{}".into());
        assert_eq!(load(&root, &urls)["source"], json!("cache"));

        // без копии и без сети — пусто и ошибка, ничего не выдумано
        let empty = tmp("empty");
        let v = load(&empty, &urls);
        assert_eq!((v["ok"].clone(), v["items"].clone()), (json!(false), json!([])), "{v}");
        let _ = std::fs::remove_dir_all(&root);
        let _ = std::fs::remove_dir_all(&empty);
    }

    #[test]
    fn too_big_is_refused() {
        let (base, pages) = fake::serve();
        let root = tmp("big");
        let big = format!(r#"{{"items":[{{"title":"{}"}}]}}"#, "я".repeat(LIMIT as usize));
        pages.lock().unwrap().push(("/news.json".into(), 200, big));
        let v = load(&root, &[format!("{base}/news.json")]);
        assert_eq!(v["ok"], json!(false), "{v}");
        let _ = std::fs::remove_dir_all(&root);
    }
}
