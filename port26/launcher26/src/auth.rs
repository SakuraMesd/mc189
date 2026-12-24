//! Пароль аккаунта: в лаунчере он превращается в ключ (PBKDF2-HMAC-SHA256, соль — ник, 100 000 повторов).
//! Сам пароль нигде не хранится и в сеть не уходит; ключ — в системном хранилище (remember.rs) и в окружении игры
//! (HOKA26_KEY), загрузчик отвечает серверу подписью ключа. Как launcher/src/auth.rs 1.8.9.

/// для входа — прежний минимум 1.8.9 (старые короткие пароли продолжают работать)
pub const MIN_LEN: usize = 4;
/// для новых паролей (регистрация, смена) — длиннее
pub const NEW_LEN: usize = 6;

pub fn key(nick: &str, password: &str) -> String {
    let mut k = [0u8; 32];
    pbkdf2::pbkdf2_hmac::<sha2::Sha256>(
        password.as_bytes(),
        format!("mc189:{}", nick.to_lowercase()).as_bytes(),
        100_000,
        &mut k,
    );
    k.iter().map(|b| format!("{b:02x}")).collect()
}

/// Ник: 3–16 латинских букв, цифр или _ (как valid_nick 1.8.9).
pub fn valid_nick(n: &str) -> bool {
    (3..=16).contains(&n.len()) && n.chars().all(|c| c.is_ascii_alphanumeric() || c == '_')
}

/// Тексты 1.8.9 (launcher-tauri main.rs и app.js).
pub fn short(min: usize) -> String {
    format!("Пароль: не короче {min} символов")
}
pub fn short_new() -> String {
    format!("Новый пароль: не короче {NEW_LEN} символов")
}
pub const EMPTY: &str = "Введи пароль";
pub const MISMATCH: &str = "Пароли не совпадают.";

/// «Повтори пароль» (app.js doRegister — до запроса к базе).
pub fn same(pass: &str, repeat: &str) -> Result<(), String> {
    if pass == repeat {
        Ok(())
    } else {
        Err(MISMATCH.into())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Тот же ключ считают лаунчеры 1.8.9 (Rust и Java PBKDF2WithHmacSHA256) — сверено с hashlib.pbkdf2_hmac.
    #[test]
    fn known() {
        assert_eq!(
            key("Takuyamov", "secret"),
            "d4121ccfc954d51496426d8864f174ecc108f986595c119ceb64313d7c9c104b"
        );
        // соль — ник строчными
        assert_eq!(key("TAKUYAMOV", "secret"), key("takuyamov", "secret"));
    }

    #[test]
    fn lengths_and_texts() {
        assert_eq!((MIN_LEN, NEW_LEN), (4, 6));
        assert_eq!(short(NEW_LEN), "Пароль: не короче 6 символов");
        assert_eq!(short(MIN_LEN), "Пароль: не короче 4 символов");
        assert_eq!(short_new(), "Новый пароль: не короче 6 символов");
        assert_eq!(same("abc", "abd").unwrap_err(), "Пароли не совпадают.");
        assert!(same("abcdef", "abcdef").is_ok());
        assert!(valid_nick("Test_1") && !valid_nick("a b") && !valid_nick("ab") && !valid_nick("Ник"));
        assert!(!valid_nick("a234567890123456_"));
    }
}
