//! Скины игроков (как MC189|Skin у 1.8.9). Клиент шлёт свой скин каналом `honoka:skin` в теле 1.8.9:
//! u8 модель (1 — тонкие руки), u16 длина + PNG скина, u16 длина + PNG плаща (как MC189|Skin: можно только скин,
//! только плащ или оба; вместе не больше 32 000). Сервер проверяет и рассылает всем в теле, которое рисует loader26:
//! без плаща — прежнее (как у НПС, lobby.rs): u16 длина + имя, u8 тонкие руки, PNG скина;
//! с плащом — версия 2: u16 длина + имя, u8 2 + тонкие руки, u16 длина + PNG скина (0 — свой не задан), PNG плаща до конца.
//! Новичку — скины всех.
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

/// Тело 1.8.9 → тело для loader26; None — плохое (не PNG, лишние байты, больше 32 000) или пустое (ни скина, ни плаща).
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
    if model > 1 || d.len() != 5 + n + m || !(skin.is_empty() || skin.starts_with(PNG)) || !(cape.is_empty() || cape.starts_with(PNG)) {
        return None;
    }
    if skin.is_empty() && cape.is_empty() {
        return None;
    }
    let mut b = Vec::with_capacity(5 + name.len() + skin.len() + cape.len());
    b.extend_from_slice(&(name.len() as u16).to_be_bytes());
    b.extend_from_slice(name.as_bytes());
    if cape.is_empty() {
        b.push(model);
        b.extend_from_slice(skin);
    } else {
        b.push(2 | model);
        b.extend_from_slice(&(skin.len() as u16).to_be_bytes());
        b.extend_from_slice(skin);
        b.extend_from_slice(cape);
    }
    Some(b)
}

/// Исходная текстура игрока без временной раскраски режима и без плаща.
pub fn npc_skin(nick: &str) -> Option<(Vec<u8>, bool)> {
    let a = all();
    let b = a.values().find(|s| s.name.eq_ignore_ascii_case(nick))?.own.as_ref()?;
    let pos = 2 + u16::from_be_bytes([*b.first()?, *b.get(1)?]) as usize;
    let flags = *b.get(pos)?;
    let png = if flags & 2 == 0 { b.get(pos+1..)? } else {
        let n = u16::from_be_bytes([*b.get(pos+1)?, *b.get(pos+2)?]) as usize;
        b.get(pos+3..pos+3+n)?
    };
    png.starts_with(b"\x89PNG").then(|| (png.to_vec(), flags & 1 != 0))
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
        assert!(super::convert("Ab", &[0, 0, 0, 0, 0]).is_none(), "ни скина, ни плаща");
    }

    fn body(model: u8, skin: &[u8], cape: &[u8]) -> Vec<u8> {
        let mut d = vec![model];
        d.extend_from_slice(&(skin.len() as u16).to_be_bytes());
        d.extend_from_slice(skin);
        d.extend_from_slice(&(cape.len() as u16).to_be_bytes());
        d.extend_from_slice(cape);
        d
    }

    #[test]
    fn npc_ignores_cape_and_override() {
        let png = b"\x89PNGskin";
        super::join(-101, "SkinNPC");
        super::own(-101, &body(1, png, b"\x89PNGcape")).unwrap();
        super::set_override(-101, &body(0, b"\x89PNGpaint", &[])).unwrap();
        assert_eq!(super::npc_skin("skinnpc"), Some((png.to_vec(), true)));
        super::own(-101, &body(0, &[], b"\x89PNGcape"));
        assert!(super::npc_skin("skinnpc").is_none());
        super::leave(-101);
    }
    #[test]
    fn convert_keeps_cape() {
        let skin = [0x89, 0x50, 0x4E, 0x47, 1, 2];
        let cape = [0x89, 0x50, 0x4E, 0x47, 9, 8, 7];
        let b = super::convert("Ab", &body(1, &skin, &cape)).unwrap();
        assert_eq!(&b[..5], &[0, 2, b'A', b'b', 3]);
        assert_eq!(&b[5..7], &(skin.len() as u16).to_be_bytes());
        assert_eq!(&b[7..13], &skin);
        assert_eq!(&b[13..], &cape);
        // только плащ (как в 1.8.9: скин свой не выбран)
        let b = super::convert("Ab", &body(0, &[], &cape)).unwrap();
        assert_eq!(&b[4..7], &[2, 0, 0]);
        assert_eq!(&b[7..], &cape);
        // плащ не PNG — всё тело плохое
        assert!(super::convert("Ab", &body(0, &skin, &[1, 2, 3])).is_none());
    }

    #[test]
    fn size_limit() {
        let mut skin = vec![0x89, 0x50, 0x4E, 0x47];
        skin.resize(16000, 0);
        let mut cape = vec![0x89, 0x50, 0x4E, 0x47];
        cape.resize(15995, 0);
        assert_eq!(body(0, &skin, &cape).len(), 32000);
        assert!(super::convert("Ab", &body(0, &skin, &cape)).is_some());
        cape.push(0);
        assert!(super::convert("Ab", &body(0, &skin, &cape)).is_none(), "больше 32 000");
    }

    #[test]
    fn own_and_known_keep_cape() {
        let cape = [0x89, 0x50, 0x4E, 0x47, 5];
        super::join(990_001, "CapeA");
        super::join(990_002, "CapeB");
        let b = super::own(990_001, &body(0, &[], &cape)).unwrap();
        assert!(b.ends_with(&cape));
        assert!(super::known(990_002).iter().any(|k| k == &b));
        assert!(super::leave(990_001).is_none());
        super::leave(990_002);
    }
}
