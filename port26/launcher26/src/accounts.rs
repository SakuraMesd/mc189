//! Общая база аккаунтов (docs/ACCOUNTS.md): регистрация, проверка пароля, смена. По HTTPS уходит только ключ — PBKDF2 от
//! пароля (auth.rs), сам пароль остаётся на этом компьютере. Один в один с launcher/src/accounts.rs 1.8.9.
use serde_json::{json, Value};
use std::time::Duration;

/// База: сайт (docs/WEB-HOST.md), за ним прежний адрес — запасной на время переезда. CADANCE_ACCOUNTS — своя (проверки),
/// несколько адресов через пробел.
pub fn urls() -> Vec<String> {
    match std::env::var("CADANCE_ACCOUNTS") {
        Ok(u) => u.split_whitespace().map(str::to_string).collect(),
        Err(_) => vec![
            "https://mc-ru.org/account/".into(),
            "https://node.hoka.ink:8444/account/".into(),
        ],
    }
}

/// Запрос к базе по очереди адресов: следующий — только если этот не ответил или ответил ошибкой
/// (у игрока может быть старая запись DNS — там чужой сайт с 404).
pub fn call(
    wait: u64,
    send: impl Fn(&str, Duration) -> Result<ureq::Response, ureq::Error>,
) -> Result<ureq::Response, ureq::Error> {
    let l = urls();
    for u in &l[..l.len().saturating_sub(1)] {
        match send(u, Duration::from_secs(wait)) {
            Err(ureq::Error::Transport(e)) => eprintln!("[аккаунты] {u}: {e}"),
            Err(ureq::Error::Status(c, _)) if c != 429 => eprintln!("[аккаунты] {u}: ответ {c}"),
            r => return r,
        }
    }
    send(l.last().map_or("", |u| u), Duration::from_secs(wait))
}

/// Ok — да; Err — код: none, wrong, taken, wait, nick, key, net (база не ответила).
pub fn ask(op: &str, body: Value) -> Result<(), String> {
    let r = call(10, |u, t| {
        crate::install::agent()
            .post(&format!("{u}{op}"))
            .timeout(t)
            .send_json(&body)
    });
    let v: Value = match r {
        Ok(r) => r.into_json().map_err(|_| "net".to_string())?,
        Err(ureq::Error::Status(429, _)) => return Err("wait".into()),
        Err(_) => return Err("net".into()),
    };
    if v["ok"] == json!(true) {
        return Ok(());
    }
    Err(v["error"].as_str().unwrap_or("net").into())
}

/// Смена пароля: старый и новый — уже ключами (auth::key).
pub fn change(nick: &str, old_key: &str, new_key: &str) -> Result<(), String> {
    ask("change", json!({"nick": nick, "key": old_key, "new": new_key}))
}

/// Код → слова для игрока.
pub fn text(code: &str) -> String {
    match code {
        "none" => "Такого аккаунта нет. Нажми «Зарегистрироваться» ниже.".into(),
        "wrong" => "Неверный пароль. Забыл — напиши администрации, пароль сбросят.".into(),
        "taken" => "Этот ник уже занят. Если он твой — нажми «Войти».".into(),
        "wait" => "Слишком много попыток. Подожди 10 минут.".into(),
        "nick" => "Ник: от 3 до 16 латинских букв, цифр или _".into(),
        "net" => "Сервер аккаунтов не отвечает. Проверь интернет и попробуй ещё раз.".into(),
        c => format!("Не получилось ({c}). Попробуй ещё раз."),
    }
}

/// Поддельная база для проверок (как прокси proxy/src/accounts.rs: всегда 200 и {"ok","error"}): первый адрес отдаёт 404
/// (проверка запасного), «down» — рвёт соединение (база молчит). Заодно отдаёт /account/status26 (modes.rs).
#[cfg(test)]
pub mod stub {
    use serde_json::{json, Value};
    use std::collections::HashMap;
    use std::io::{BufRead, BufReader, Read, Write};
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::{Mutex, OnceLock};

    pub struct Stub {
        pub down: AtomicBool,
        pub keys: Mutex<HashMap<String, String>>,
        pub status: Mutex<Value>,
        pub hits: Mutex<Vec<String>>,
    }

    /// Общий на все проверки: CADANCE_ACCOUNTS ставится один раз.
    pub fn get() -> &'static Stub {
        static S: OnceLock<&'static Stub> = OnceLock::new();
        S.get_or_init(|| {
            let s: &'static Stub = Box::leak(Box::new(Stub {
                down: AtomicBool::new(false),
                keys: Default::default(),
                status: Mutex::new(json!({"ok": true, "modes": []})),
                hits: Default::default(),
            }));
            let l = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
            let port = l.local_addr().unwrap().port();
            std::env::set_var(
                "CADANCE_ACCOUNTS",
                format!("http://127.0.0.1:{port}/old-dns/ http://127.0.0.1:{port}/account/"),
            );
            std::thread::spawn(move || {
                for c in l.incoming().flatten() {
                    let _ = serve(s, c);
                }
            });
            s
        })
    }

    /// Ключ для проверок «смена пароля на другом компьютере».
    pub fn set_key(nick: &str, key: &str) {
        get().keys.lock().unwrap().insert(nick.to_lowercase(), key.into());
    }

    fn serve(s: &Stub, mut c: std::net::TcpStream) -> std::io::Result<()> {
        let mut r = BufReader::new(c.try_clone()?);
        let mut first = String::new();
        r.read_line(&mut first)?;
        let mut len = 0usize;
        loop {
            let mut h = String::new();
            r.read_line(&mut h)?;
            if h.trim().is_empty() {
                break;
            }
            if let Some((k, v)) = h.split_once(':') {
                if k.eq_ignore_ascii_case("content-length") {
                    len = v.trim().parse().unwrap_or(0);
                }
            }
        }
        let mut body = vec![0u8; len];
        r.read_exact(&mut body)?;
        if s.down.load(Ordering::SeqCst) {
            return Ok(()); // молчит: соединение закрыто без ответа
        }
        let path = first.split_whitespace().nth(1).unwrap_or("").to_string();
        s.hits.lock().unwrap().push(path.clone());
        let v: Value = serde_json::from_slice(&body).unwrap_or(Value::Null);
        let nick = v["nick"].as_str().unwrap_or("").to_lowercase();
        let key = v["key"].as_str().unwrap_or("").to_string();
        let mut m = s.keys.lock().unwrap();
        let fail = |e: &str| json!({"ok": false, "error": e});
        let (code, out) = match path.strip_prefix("/account/") {
            None => (404, json!({"ok": false, "error": "path"})),
            Some("status26") => (200, s.status.lock().unwrap().clone()),
            Some("login") => (200, match m.get(&nick) {
                None => fail("none"),
                Some(k) if *k != key => fail("wrong"),
                _ => json!({"ok": true}),
            }),
            Some("register") if !crate::auth::valid_nick(&nick) => (200, fail("nick")),
            Some("register") if m.contains_key(&nick) => (200, fail("taken")),
            Some("register") => {
                m.insert(nick, key);
                (200, json!({"ok": true}))
            }
            Some("change") => (200, match m.get(&nick) {
                None => fail("none"),
                Some(k) if *k != key => fail("wrong"),
                _ => {
                    m.insert(nick, v["new"].as_str().unwrap_or("").into());
                    json!({"ok": true})
                }
            }),
            Some(_) => (404, json!({"ok": false, "error": "path"})),
        };
        drop(m);
        let b = out.to_string();
        let t = if code == 200 { "OK" } else { "Not Found" };
        write!(c, "HTTP/1.1 {code} {t}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{b}", b.len())
    }

    /// Проверки, которые трогают down/базу, — по одной.
    pub fn lock() -> std::sync::MutexGuard<'static, ()> {
        static L: Mutex<()> = Mutex::new(());
        L.lock().unwrap_or_else(|e| e.into_inner())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::Ordering;

    #[test]
    fn default_urls() {
        // CADANCE_ACCOUNTS ставит заглушка; здесь — только её разбор
        let s = stub::get();
        let _g = stub::lock();
        let l = urls();
        assert_eq!(l.len(), 2);
        assert!(l[0].ends_with("/old-dns/") && l[1].ends_with("/account/"));
        let _ = s;
    }

    #[test]
    fn ask_codes() {
        let s = stub::get();
        let _g = stub::lock();
        let k = "a".repeat(64);
        assert_eq!(ask("login", json!({"nick": "Acc_Ask", "key": k})), Err("none".into()));
        assert_eq!(ask("register", json!({"nick": "Acc_Ask", "key": k})), Ok(()));
        assert_eq!(ask("register", json!({"nick": "acc_ask", "key": k})), Err("taken".into()));
        assert_eq!(ask("login", json!({"nick": "ACC_ASK", "key": k})), Ok(()));
        assert_eq!(ask("login", json!({"nick": "Acc_Ask", "key": "b".repeat(64)})), Err("wrong".into()));
        assert_eq!(change("Acc_Ask", &"b".repeat(64), &"c".repeat(64)), Err("wrong".into()));
        assert_eq!(change("Acc_Ask", &k, &"c".repeat(64)), Ok(()));
        assert_eq!(ask("login", json!({"nick": "Acc_Ask", "key": "c".repeat(64)})), Ok(()));
        // запасной адрес: первый отдаёт 404, ответ взят со второго
        assert!(s.hits.lock().unwrap().iter().any(|h| h.starts_with("/old-dns/")));
        s.down.store(true, Ordering::SeqCst);
        let r = ask("login", json!({"nick": "Acc_Ask", "key": k}));
        s.down.store(false, Ordering::SeqCst);
        assert_eq!(r, Err("net".into()));
    }

    #[test]
    fn texts() {
        assert_eq!(text("wrong"), "Неверный пароль. Забыл — напиши администрации, пароль сбросят.");
        assert_eq!(text("x"), "Не получилось (x). Попробуй ещё раз.");
    }

    /// Живые сайт и прежний адрес (только «check» и вход несуществующего ника, без регистрации) — по просьбе юзера:
    /// cargo test live -- --ignored --nocapture
    #[test]
    #[ignore]
    fn live() {
        std::env::remove_var("CADANCE_ACCOUNTS");
        for u in urls() {
            let r = crate::install::agent()
                .post(&format!("{u}check"))
                .timeout(Duration::from_secs(10))
                .send_json(json!({"nick": "Zz_probe_0"}));
            println!("{u} → {:?}", r.map(|r| r.into_string()));
        }
        assert_eq!(ask("login", json!({"nick": "Zz_probe_0", "key": "0".repeat(64)})), Err("none".into()));
    }
}
