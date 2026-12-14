//! Общая база аккаунтов (docs/ACCOUNTS.md): регистрация, проверка пароля, смена. По HTTPS уходит только ключ — PBKDF2 от
//! пароля (auth.rs), сам пароль остаётся на этом компьютере. То же — в jar-лаунчере (Accounts.java).
use serde_json::{json, Value};
use std::time::Duration;

fn url() -> String {
    std::env::var("CADANCE_ACCOUNTS").unwrap_or_else(|_| "https://node.hoka.ink:8444/account/".into())
}

/// Ok — да; Err — код: none, wrong, taken, wait, nick, key, net (база не ответила).
pub fn ask(op: &str, body: Value) -> Result<(), String> {
    let r = crate::install::agent().post(&format!("{}{op}", url())).timeout(Duration::from_secs(10)).send_json(body);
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
