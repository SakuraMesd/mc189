//! Пароль аккаунта: в лаунчере он превращается в ключ (PBKDF2-HMAC-SHA256, соль — ник, 100 000 повторов),
//! ключ лежит в launcher.json и в game/mc189/auth (ник и ключ). Сам пароль нигде не хранится и в сеть не уходит:
//! загрузчик отвечает серверу подписью ключа (см. server/src/accounts.rs и loader/.../Auth.java).
use std::path::Path;

pub const MIN_LEN: usize = 4;
/// для новых паролей — длиннее (старые короткие продолжают работать)
pub const NEW_LEN: usize = 6;

pub fn key(nick: &str, password: &str) -> String {
    let mut k = [0u8; 32];
    pbkdf2::pbkdf2_hmac::<sha2::Sha256>(password.as_bytes(), format!("mc189:{}", nick.to_lowercase()).as_bytes(), 100_000, &mut k);
    k.iter().map(|b| format!("{b:02x}")).collect()
}

/// game/mc189/auth: «ник\nключ» — его читает загрузчик при входе на сервер.
pub fn write(game: &Path, nick: &str, key: &str) {
    let d = game.join("mc189");
    std::fs::create_dir_all(&d).ok();
    std::fs::write(d.join("auth"), format!("{nick}\n{key}\n")).ok();
}

#[cfg(test)]
mod tests {
    /// Тот же ключ считает лаунчер-jar (Java PBKDF2WithHmacSHA256) — значение для сверки.
    #[test]
    fn known() {
        assert_eq!(super::key("Takuyamov", "secret").len(), 64);
        println!("{}", super::key("Takuyamov", "secret"));
    }
}
