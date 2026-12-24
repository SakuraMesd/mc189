//! Без сети и без Mac: свой HTTP на 127.0.0.1, временные папки; помощник apply.sh проверяется отдельно
//! (port26/mac-app/update-test.sh).
use super::*;
use std::io::{BufRead, BufReader};

fn tmp(t: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("macupd-{t}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&d);
    std::fs::create_dir_all(&d).unwrap();
    d
}

/// Хост: путь → тело; нет — 404. Возвращает адрес.
fn host(files: Vec<(&'static str, Vec<u8>)>) -> String {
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
            let path = first.split_whitespace().nth(1).unwrap_or("/").to_string();
            let mut c = c;
            match files.iter().find(|(p, _)| *p == path) {
                Some((_, b)) => {
                    let _ = write!(c, "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", b.len());
                    let _ = c.write_all(b);
                }
                None => {
                    let _ = write!(c, "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
                }
            }
        }
    });
    format!("http://127.0.0.1:{port}")
}

fn app_of(b: &[u8], build: u64) -> MacApp {
    MacApp { build, sha256: hex(&Sha256::digest(b)), size: b.len() as u64, url: PAGE.into() }
}

#[test]
fn entry_from_signed_list() {
    let sha = "AB".repeat(32);
    let ok = json!({"app_mac": {"build": 45, "sha256": sha, "size": 1000, "url": "https://mc-ru.org/Cadance26.dmg"}});
    let a = MacApp::from_list(&ok).unwrap();
    assert_eq!((a.build, a.sha256.as_str(), a.size), (45, "ab".repeat(32).as_str(), 1000));
    // без адреса — страница по умолчанию
    let a = MacApp::from_list(&json!({"app_mac": {"build": 1, "sha256": "00".repeat(32), "size": 5}})).unwrap();
    assert_eq!(a.url, PAGE);
    for bad in [
        json!({"build": 45, "sha256": "ab", "size": 9}),
        json!({"build": 45, "sha256": "zz".repeat(32), "size": 9}),
        json!({"build": 0, "sha256": "00".repeat(32), "size": 9}),
        json!({"build": 45, "sha256": "00".repeat(32), "size": 0}),
        json!({"build": 45, "sha256": "00".repeat(32), "size": MAX_DMG + 1}),
        json!({"build": 45, "sha256": "00".repeat(32)}),
        json!({"build": 45, "sha256": "00".repeat(32), "size": 9, "url": "http://mc-ru.org/x.dmg"}),
        json!({"build": 45, "sha256": "00".repeat(32), "size": 9, "url": "https://a b/x.dmg"}),
        json!({"sha256": "00".repeat(32), "size": 9}),
    ] {
        assert!(MacApp::from_list(&json!({"app_mac": bad.clone()})).is_none(), "{bad}");
    }
    assert!(MacApp::from_list(&json!({})).is_none());
}

#[test]
fn download_checks_sha_and_size() {
    let body = b"fake dmg body ".repeat(20000).to_vec(); // ~280 КБ — ход загрузки несколько раз
    let a = app_of(&body, 7);
    let path: &'static str = Box::leak(format!("/files/{}", a.sha256).into_boxed_str());
    let good = host(vec![(path, body.clone()), ("/evil", b"evil".repeat(70001))]);
    let root = tmp("dl");
    let st = Stage::new(&root);
    // битый хост (не тот файл) и 404 — следующий адрес; итог сошёлся
    let mut seen = Vec::new();
    let urls = vec![format!("{good}/evil"), format!("{good}/nope"), format!("{good}{path}")];
    let p = st.download(&a, &urls, &mut |d, t| seen.push((d, t))).unwrap();
    assert_eq!(std::fs::read(&p).unwrap(), body);
    assert_eq!(seen.last(), Some(&(a.size, a.size)));
    assert!(seen.len() >= 3 && seen.windows(2).all(|w| w[0].0 <= w[1].0), "{seen:?}");
    assert_eq!(st.staged(), Some(a.clone()));
    assert!(!st.dir().join("Cadance26-7.dmg.part").exists());
    // второй раз — без сети (уже скачан)
    assert!(st.download(&a, &[], &mut |_, _| {}).is_ok());
    // испортили на диске — не готов, а без адресов — отказ
    std::fs::write(&p, b"rot").unwrap();
    assert!(st.staged().is_none() && !st.ready(&a));
    assert!(st.download(&a, &[], &mut |_, _| {}).is_err());
    // только плохие адреса: файла нет, .part убран
    let e = st.download(&a, &[format!("{good}/evil")], &mut |_, _| {}).unwrap_err();
    assert!(e.contains("размер") || e.contains("sha256") || e.contains("больше"), "{e}");
    assert!(!st.dir().join("Cadance26-7.dmg.part").exists());
    // новый выпуск вытесняет прежний файл
    let a8 = app_of(b"eight", 8);
    let p8: &'static str = Box::leak(format!("/files/{}", a8.sha256).into_boxed_str());
    let h8 = host(vec![(p8, b"eight".to_vec())]);
    st.download(&a8, &[format!("{h8}{p8}")], &mut |_, _| {}).unwrap();
    assert!(!st.dmg(7).exists() && st.dmg(8).exists());
    let _ = std::fs::remove_dir_all(&root);
}

#[test]
fn sha_mismatch_with_right_size() {
    let a = app_of(b"good!", 3);
    let h = host(vec![("/x", b"evil!".to_vec())]);
    let root = tmp("sha");
    let st = Stage::new(&root);
    assert!(st.download(&a, &[format!("{h}/x")], &mut |_, _| {}).unwrap_err().contains("sha256"));
    assert!(!st.dmg(3).exists() && st.staged().is_none());
    let _ = std::fs::remove_dir_all(&root);
}

#[test]
fn result_of_last_apply() {
    assert_eq!(Last::parse("ok 45\n"), Some(Last { ok: true, build: 45, why: String::new() }));
    assert_eq!(Last::parse("fail 45 подпись не сошлась"), Some(Last { ok: false, build: 45, why: "подпись не сошлась".into() }));
    assert!(Last::parse("что-то").is_none() && Last::parse("ok x").is_none());
    let root = tmp("last");
    let st = Stage::new(&root);
    std::fs::create_dir_all(st.dir()).unwrap();
    std::fs::write(st.dir().join("result"), "fail 9 нет места").unwrap();
    assert_eq!(st.last().unwrap().why, "нет места");
    assert!(st.last().is_none(), "один раз");
    let _ = std::fs::remove_dir_all(&root);
}

#[test]
fn app_path_rules() {
    for bad in ["Cadance26.app", "/Applications/Cadance26", "/Volumes/Cadance/Cadance26.app", "/a/../b.app",
        "/private/var/folders/x/AppTranslocation/1/d/Cadance26.app", "/нет/такого/Cadance26.app"] {
        assert!(check_app_path(bad).is_err(), "{bad}");
    }
}

/// Команда помощника: скрипт = update.sh, аргументы по порядку; без скачанного — отказ.
#[test]
fn apply_command() {
    let root = tmp("apply");
    let st = Stage::new(&root);
    // (на Windows — в папке крейта: путь «/…» читается от текущего диска)
    let apps = Path::new(env!("CARGO_MANIFEST_DIR")).join("target").join(format!("macupd-apps-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&apps);
    let app_dir = apps.join("Cadance26.app");
    std::fs::create_dir_all(&app_dir).unwrap();
    let app = app_dir.to_string_lossy().replace('\\', "/");
    let app = match app.find(':') {
        Some(i) if cfg!(windows) => app[i + 1..].to_string(),
        _ => app,
    };
    assert!(st.apply_cmd(&app, 1).unwrap_err().contains("не скачан"));
    let a = app_of(b"dmg", 12);
    std::fs::create_dir_all(st.dir()).unwrap();
    std::fs::write(st.dmg(12), b"dmg").unwrap();
    std::fs::write(st.dir().join("staged.json"), a.json().to_string()).unwrap();
    std::fs::write(st.dir().join("result"), "fail 11 старое").unwrap();
    let (got, argv) = st.apply_cmd(&format!("{app}/"), 4242).unwrap();
    assert_eq!(got, a);
    assert_eq!(std::fs::read_to_string(&argv[0]).unwrap(), SCRIPT);
    assert!(argv[0].ends_with("apply.sh"));
    assert_eq!(&argv[1..], &["4242".to_string(), st.dmg(12).to_string_lossy().into_owned(), app.clone(), a.sha256.clone(),
        "12".into(), st.dir().to_string_lossy().into_owned()]);
    assert!(!st.dir().join("result").exists(), "прежний итог убран");
    assert!(SCRIPT.starts_with("#!/bin/sh") && SCRIPT.contains("hdiutil attach") && SCRIPT.contains("-nobrowse"));
    let _ = std::fs::remove_dir_all(&root);
    let _ = std::fs::remove_dir_all(&apps);
}
