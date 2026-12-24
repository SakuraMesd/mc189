//! Проверки без сети: свой HTTP на 127.0.0.1 отдаёт папку выпуска, подпись — временной парой ключей (не ключом проекта).
use super::*;
use ed25519_dalek::{Signer, SigningKey};
use serde_json::json;
use std::io::{BufRead, BufReader, Write};

fn sk(seed: u8) -> SigningKey {
    SigningKey::from_bytes(&[seed; 32])
}

fn pk(k: &SigningKey) -> [u8; 32] {
    *k.verifying_key().as_bytes()
}

fn tmp(t: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("upd26-{t}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&d);
    std::fs::create_dir_all(&d).unwrap();
    d
}

/// Хост выпусков: файлы из папки, нет файла — 404. Возвращает адрес.
fn host(dir: PathBuf) -> String {
    let l = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let port = l.local_addr().unwrap().port();
    std::thread::spawn(move || {
        for c in l.incoming().flatten() {
            let mut r = BufReader::new(c.try_clone().unwrap());
            let mut first = String::new();
            let _ = r.read_line(&mut first);
            loop {
                let mut h = String::new();
                if r.read_line(&mut h).unwrap_or(0) == 0 || h.trim().is_empty() {
                    break;
                }
            }
            let path = first.split_whitespace().nth(1).unwrap_or("/").trim_start_matches('/').to_string();
            let mut c = c;
            match std::fs::read(dir.join(&path)) {
                Ok(b) => {
                    let _ = write!(c, "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", b.len());
                    let _ = c.write_all(&b);
                }
                Err(_) => {
                    let _ = write!(c, "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
                }
            }
        }
    });
    format!("http://127.0.0.1:{port}/")
}

/// Выпуск seq в папке хоста: файлы по sha256, список и подпись ключом k.
fn release(dir: &Path, k: &SigningKey, seq: u64, files: &[(&str, &[u8])], app: Option<u64>) {
    std::fs::create_dir_all(dir.join("files")).unwrap();
    let mut f = serde_json::Map::new();
    for (name, b) in files {
        let h = hex(&Sha256::digest(b));
        std::fs::write(dir.join("files").join(&h), b).unwrap();
        f.insert(name.to_string(), json!({"sha256": h, "size": b.len()}));
    }
    let mut m = json!({"v": 1, "seq": seq, "loader_build": format!("t{seq}"), "files": f});
    if let Some(b) = app {
        m["app"] = json!({"build": b});
    }
    let data = serde_json::to_vec(&m).unwrap();
    std::fs::write(dir.join("manifest.json"), &data).unwrap();
    std::fs::write(dir.join("manifest.sig"), hex(&k.sign(&data).to_bytes())).unwrap();
}

fn upd(data: &Path, k: &SigningKey, base: &str) -> Upd {
    Upd::new(data).with_key(pk(k)).with_bases(vec![base.into()]).with_floor(0)
}

#[test]
fn pubkey_is_1_8_9() {
    assert_eq!(hex(&pubkey()), PUBKEY);
    assert_eq!(at("https://h/upd26/", "files/ab"), "https://h/upd26/files/ab");
    assert_eq!(at("https://github.com/o/r/releases/latest/download/{}", "files/ab"), "https://github.com/o/r/releases/latest/download/ab");
    assert!(unhex("zz").is_none() && unhex("абв").is_none());
}

/// Чужая подпись — отказ; своя — принят, файлы и папка загрузчика собраны.
#[test]
fn signed_and_files() {
    let (srv, data) = (tmp("sig-srv"), tmp("sig-data"));
    let (k, evil) = (sk(1), sk(2));
    let base = host(srv.clone());
    release(&srv, &evil, 5, &[("loader26", b"jar")], None);
    let u = upd(&data, &k, &base);
    assert!(u.fetch().unwrap_err().contains("подпись"));
    assert!(u.cached().is_none());
    release(&srv, &k, 5, &[("loader26", b"jar5"), ("lib/asm-9.8.jar", b"asm"), ("lib/../x.jar", b"bad")], None);
    let m = u.fetch().unwrap();
    assert_eq!((m.seq, m.loader_build(), m.libs()), (5, "t5", vec!["asm-9.8.jar".to_string()]));
    assert_eq!(u.file(&m, "loader26").unwrap().unwrap(), b"jar5");
    assert!(u.file(&m, "нет").unwrap().is_none());
    let jar = u.loader(&m).unwrap().unwrap();
    assert_eq!(std::fs::read(&jar).unwrap(), b"jar5");
    assert_eq!(std::fs::read(jar.parent().unwrap().join("lib/asm-9.8.jar")).unwrap(), b"asm");
    // список с хоста не той подписью при принятом — отказ, принятый цел
    release(&srv, &evil, 6, &[("loader26", b"evil")], None);
    assert!(u.fetch().is_err());
    let (c, why) = u.latest().unwrap();
    assert_eq!(c.seq, 5);
    assert!(why.unwrap().contains("последний принятый выпуск 5"));
    let _ = std::fs::remove_dir_all(&srv);
    let _ = std::fs::remove_dir_all(&data);
}

/// Номер ниже принятого (старый подписанный список) — отказ; нижний порог CADANCE_BUILD — тоже.
#[test]
fn seq_never_goes_back() {
    let (srv, data) = (tmp("seq-srv"), tmp("seq-data"));
    let k = sk(3);
    let base = host(srv.clone());
    let u = upd(&data, &k, &base);
    release(&srv, &k, 7, &[("loader26", b"a")], None);
    assert_eq!(u.fetch().unwrap().seq, 7);
    release(&srv, &k, 6, &[("loader26", b"old")], None);
    assert!(u.fetch().unwrap_err().contains("старее принятого"));
    assert_eq!(std::fs::read_to_string(data.join("upd26/seq")).unwrap(), "7");
    assert_eq!(u.latest().unwrap().0.seq, 7);
    // свежий лаунчер выпуска 9: список 7 и сохранённый 7 — не берём
    let u9 = upd(&data, &k, &base).with_floor(9);
    assert!(u9.fetch().is_err() && u9.cached().is_none() && u9.latest().is_err());
    let _ = std::fs::remove_dir_all(&srv);
    let _ = std::fs::remove_dir_all(&data);
}

/// Повреждённый файл на хосте (sha256 не тот) — отказ; битый кэш — перекачать.
#[test]
fn broken_file() {
    let (srv, data) = (tmp("bad-srv"), tmp("bad-data"));
    let k = sk(4);
    let base = host(srv.clone());
    let u = upd(&data, &k, &base);
    release(&srv, &k, 1, &[("loader26", b"good")], None);
    let m = u.fetch().unwrap();
    let (sha, _) = m.entry("loader26").unwrap();
    std::fs::write(srv.join("files").join(&sha), b"evil").unwrap();
    assert!(u.file(&m, "loader26").unwrap_err().contains("sha256"));
    assert!(!data.join("upd26/files").join(&sha).exists());
    std::fs::write(srv.join("files").join(&sha), b"good").unwrap();
    assert_eq!(u.file(&m, "loader26").unwrap().unwrap(), b"good");
    std::fs::write(data.join("upd26/files").join(&sha), b"rot!").unwrap();
    assert_eq!(u.file(&m, "loader26").unwrap().unwrap(), b"good");
    let _ = std::fs::remove_dir_all(&srv);
    let _ = std::fs::remove_dir_all(&data);
}

/// Без сети: последний принятый выпуск (подпись проверяется снова), файлы из кэша; испорченный сохранённый — не берём.
#[test]
fn offline() {
    let (srv, data) = (tmp("off-srv"), tmp("off-data"));
    let k = sk(5);
    let base = host(srv.clone());
    release(&srv, &k, 3, &[("loader26", b"l3")], None);
    let m = upd(&data, &k, &base).fetch().unwrap();
    upd(&data, &k, &base).file(&m, "loader26").unwrap();
    let off = upd(&data, &k, "http://127.0.0.1:9/");
    let (c, why) = off.latest().unwrap();
    assert_eq!((c.seq, off.file(&c, "loader26").unwrap().unwrap()), (3, b"l3".to_vec()));
    assert!(why.is_some());
    let mut j = std::fs::read(data.join("upd26/manifest.json")).unwrap();
    j[2] ^= 1;
    std::fs::write(data.join("upd26/manifest.json"), j).unwrap();
    assert!(off.latest().is_err());
    let _ = std::fs::remove_dir_all(&srv);
    let _ = std::fs::remove_dir_all(&data);
}

/// Самообновление: новее build — в b<N> с загрузчиком и пометка current; уже скачан, «bad» и не новее — не берём.
#[test]
fn self_update_dirs() {
    let (srv, data, base) = (tmp("self-srv"), tmp("self-data"), tmp("self-launcher"));
    let k = sk(6);
    let url = host(srv.clone());
    let u = upd(&data, &k, &url);
    release(&srv, &k, 12, &[("app_win26", b"exe12"), ("loader26", b"l12"), ("lib/asm-9.8.jar", b"asm")], Some(12));
    assert_eq!(u.self_update(12, &base).unwrap(), None);
    assert_eq!(u.self_update(11, &base).unwrap(), Some(12));
    assert_eq!(std::fs::read_to_string(base.join("current")).unwrap(), "12 b12");
    assert_eq!(std::fs::read(base.join("b12").join(APP_EXE)).unwrap(), b"exe12");
    assert_eq!(std::fs::read(base.join("b12/lib/asm-9.8.jar")).unwrap(), b"asm");
    assert_eq!(u.self_update(11, &base).unwrap(), None); // уже скачан
    std::fs::remove_file(base.join("current")).unwrap();
    std::fs::write(base.join("bad"), "12").unwrap();
    assert_eq!(u.self_update(11, &base).unwrap(), None);
    for d in [srv, data, base] {
        let _ = std::fs::remove_dir_all(d);
    }
}

/// Быстрый запуск: проверка была только что — без сети (принятый список или «нет списка»); устарела — снова хост.
#[test]
fn fresh_check_skips_network() {
    let (srv, data) = (tmp("fresh-srv"), tmp("fresh-data"));
    let k = sk(9);
    let base = host(srv.clone());
    let u = upd(&data, &k, &base);
    // хоста ещё нет списка: отказ, но отметка проверки есть — второй раз без сети и тем же ответом
    assert!(u.latest().is_err());
    assert!(u.checked_ago().is_some_and(|a| a < 5));
    assert!(u.latest_fresh(600).unwrap_err().contains("без сети"));
    release(&srv, &k, 3, &[("loader26", b"j3")], None);
    // свежая отметка — новый список не виден, пока не устарела (fresh 0 — всегда хост)
    assert!(u.latest_fresh(600).is_err());
    let (m, why) = u.latest_fresh(0).unwrap();
    assert!(m.seq == 3 && why.is_none());
    release(&srv, &k, 4, &[("loader26", b"j4")], None);
    let (m, why) = u.latest_fresh(600).unwrap();
    assert!(m.seq == 3 && why.unwrap().contains("без сети"));
    std::fs::write(data.join("upd26/checked"), "1").unwrap();
    assert_eq!(u.latest_fresh(600).unwrap().0.seq, 4);
    let _ = std::fs::remove_dir_all(&srv);
    let _ = std::fs::remove_dir_all(&data);
}

/// Адреса files/<sha> для того, кто качает сам (приложение Mac): по всем хостам, в том же порядке.
#[test]
fn file_urls_all_hosts() {
    let k = sk(10);
    let u = Upd::new(&tmp("urls")).with_key(pk(&k)).with_bases(vec!["https://a/upd26/".into(), "https://b/x/{}".into()]);
    let m = Manifest { seq: 1, json: json!({"seq": 1}) };
    assert_eq!(u.file_urls(&m, "ab12"), vec!["https://a/upd26/files/ab12".to_string(), "https://b/x/ab12".to_string()]);
}
