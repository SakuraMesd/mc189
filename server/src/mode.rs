//! Режим сервера (docs/SAO-MODE.md §1): один бинарник, режим из переменной окружения `MC189_MODE`.
//! `space` (по умолчанию, пусто или нет переменной) — космос, как раньше, байт в байт; `sao` — «SAO: Bullet Ascension»:
//! обычный плоский мир, космические системы выключены. Любое другое значение — ошибка до открытия порта.
//! Глобальный, потому что hub(), world_name(), space_sky(), navpoints и генератор мира — свободные функции.
//! Не инициализирован (юнит-тесты) — Space.

use std::sync::OnceLock;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Mode {
    Space,
    Sao,
}

/// Название режима SAO для игроков.
pub const SAO_TITLE: &str = "SAO: Bullet Ascension";

static MODE: OnceLock<Mode> = OnceLock::new();

/// Разбор значения переменной: None/пусто/space → Space, sao → Sao, иначе ошибка.
pub fn parse(v: Option<&str>) -> Result<Mode, String> {
    match v.map(|s| s.trim().to_ascii_lowercase()).as_deref() {
        None | Some("") | Some("space") => Ok(Mode::Space),
        Some("sao") => Ok(Mode::Sao),
        Some(o) => Err(format!("неизвестный режим MC189_MODE={o:?} (можно: space, sao)")),
    }
}

/// Прочитать MC189_MODE и запомнить режим. Ошибка — вызывающий выходит до открытия порта.
pub fn init() -> Result<Mode, String> {
    let v = std::env::var("MC189_MODE").ok();
    let m = parse(v.as_deref())?;
    let _ = MODE.set(m);
    Ok(get())
}

pub fn get() -> Mode {
    MODE.get().copied().unwrap_or(Mode::Space)
}

/// Режим «SAO: Bullet Ascension».
pub fn sao() -> bool {
    get() == Mode::Sao
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_values() {
        assert_eq!(parse(None), Ok(Mode::Space));
        assert_eq!(parse(Some("")), Ok(Mode::Space));
        assert_eq!(parse(Some("space")), Ok(Mode::Space));
        assert_eq!(parse(Some("SAO")), Ok(Mode::Sao));
        assert_eq!(parse(Some(" sao ")), Ok(Mode::Sao));
        assert!(parse(Some("sa0")).is_err());
        assert!(parse(Some("flat")).is_err());
    }

    #[test]
    fn default_is_space() {
        // в тестах init не зовётся — космос
        assert_eq!(get(), Mode::Space);
        assert!(!sao());
    }
}
