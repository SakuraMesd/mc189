//! Скины игроков (как MC189|Skin у 1.8.9). Клиент шлёт свой скин каналом `honoka:skin` в теле 1.8.9:
//! u8 модель (1 — тонкие руки), u16 длина + PNG скина, u16 длина + PNG плаща. Сервер проверяет и рассылает всем
//! в теле, которое рисует loader26 (как у НПС, lobby.rs): u16 длина + имя, u8 тонкие руки, PNG. Новичку — скины всех.
//! Модуль может подменить скин на время (set_skin, покраска «Хамелеона»); пустое — вернуть свой.

use std::{
    collections::HashMap,
    sync::{Mutex, OnceLock},
};

pub const CHANNEL: &str = "honoka:skin";

#[derive(Default, Clone)]
struct Skin {
    name: String,
    own: Option<Vec<u8>>,
    over: Option<Vec<u8>>,
}

fn all() -> std::sync::MutexGuard<'static, HashMap<i32, Skin>> {
    static S: OnceLock<Mutex<HashMap<i32, Skin>>> = OnceLock::new();
    S.get_or_init(Default::default).lock().unwrap()
}

/// Тело 1.8.9 → тело для loader26; None — плохое (не PNG, лишние байты, больше 32 000) или без картинки.
pub fn convert(name: &str, d: &[u8]) -> Option<Vec<u8>> {
    const PNG: &[u8] = &[0x89, 0x50, 0x4E, 0x47];
    if d.len() > 32000 || d.len() < 5 {
        return None;
    }
    let model = d[0];
    let n = u16::from_be_bytes([d[1], d[2]]) as usize;
    let skin = d.get(3..3 + n)?;
    let m = u16::from_be_bytes([*d.get(3 + n)?, *d.get(4 + n)?]) as usize;
    let cape = d.get(5 + n..5 + n + m)?;
    if model > 1 || d.len() != 5 + n + m || skin.is_empty() || !skin.starts_with(PNG) || !(cape.is_empty() || cape.starts_with(PNG)) {
        return None;
    }
    let mut b = Vec::with_capacity(3 + name.len() + skin.len());
    b.extend_from_slice(&(name.len() as u16).to_be_bytes());
    b.extend_from_slice(name.as_bytes());
    b.push(model);
    b.extend_from_slice(skin);
    Some(b)
}

pub fn join(eid: i32, name: &str) {
    all().insert(eid, Skin { name: name.to_string(), ..Default::default() });
}

/// Скины всех, кто в сети (кроме p) — новичку.
pub fn known(p: i32) -> Vec<Vec<u8>> {
    all().iter().filter(|(k, _)| **k != p).filter_map(|(_, s)| s.over.clone().or_else(|| s.own.clone())).collect()
}

/// Свой скин от клиента: что разослать всем (None — плохой или сейчас подменён модулем).
pub fn own(eid: i32, d: &[u8]) -> Option<Vec<u8>> {
    let mut a = all();
    let s = a.get_mut(&eid)?;
    let b = convert(&s.name, d)?;
    s.own = Some(b.clone());
    s.over.is_none().then_some(b)
}

/// Подмена модулем (пусто — вернуть свой): что разослать; Err — плохое тело.
pub fn set_override(eid: i32, d: &[u8]) -> Result<Option<Vec<u8>>, ()> {
    let mut a = all();
    let Some(s) = a.get_mut(&eid) else { return Err(()) };
    if d.is_empty() {
        s.over = None;
        return Ok(s.own.clone());
    }
    let b = convert(&s.name, d).ok_or(())?;
    s.over = Some(b.clone());
    Ok(Some(b))
}

/// Ушёл: если был подменён — вернуть у всех свой (иначе подмена останется у них и после перезахода).
pub fn leave(eid: i32) -> Option<Vec<u8>> {
    let s = all().remove(&eid)?;
    s.over.and(s.own)
}

#[cfg(test)]
mod tests {
    #[test]
    fn convert_body() {
        let png = [0x89, 0x50, 0x4E, 0x47, 1, 2];
        let mut d = vec![1u8];
        d.extend_from_slice(&(png.len() as u16).to_be_bytes());
        d.extend_from_slice(&png);
        d.extend_from_slice(&0u16.to_be_bytes());
        let b = super::convert("Ab", &d).unwrap();
        assert_eq!(&b[..5], &[0, 2, b'A', b'b', 1]);
        assert_eq!(&b[5..], &png);
        assert!(super::convert("Ab", &d[..d.len() - 1]).is_none());
        assert!(super::convert("Ab", &[0, 0, 1, 7, 0, 0]).is_none());
    }
}
