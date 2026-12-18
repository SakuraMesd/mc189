//! Общая база аккаунтов (docs/ACCOUNTS.md): регистрация, проверка пароля, смена. По HTTPS уходит только ключ — PBKDF2 от
//! пароля (auth.rs), сам пароль остаётся на этом компьютере. То же — в jar-лаунчере (Accounts.java).
use serde_json::{json, Value};
use std::time::Duration;

pub fn urls() -> Vec<String> {
    vec!["https://mc-ru.org/account/".into()]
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
