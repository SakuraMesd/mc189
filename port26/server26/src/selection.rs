//! Выделение мира (две точки) — как sel у 1.8.9: его задают модули (selection_set, регионы) и команды //pos1 //pos2
//! (точка под ногами), читают модули (selection — /rg define…). Клиенту — `honoka:editsel` (рамка в редакторе loader26):
//! для каждой точки u8 есть ли, затем три i32.

use std::{
    collections::HashMap,
    sync::{Mutex, OnceLock},
};

use crate::game::{Out, World};

type Sel = [Option<[i32; 3]>; 2];

fn all() -> std::sync::MutexGuard<'static, HashMap<i32, Sel>> {
    static S: OnceLock<Mutex<HashMap<i32, Sel>>> = OnceLock::new();
    S.get_or_init(Default::default).lock().unwrap()
}

/// Обе точки (иначе None).
pub fn get(p: i32) -> Option<[[i32; 3]; 2]> {
    match all().get(&p) {
        Some([Some(a), Some(b)]) => Some([*a, *b]),
        _ => None,
    }
}

pub fn body(sel: &Sel) -> Vec<u8> {
    let mut b = Vec::new();
    for pt in sel {
        b.push(pt.is_some() as u8);
        if let Some(v) = pt {
            for c in v {
                b.extend_from_slice(&c.to_be_bytes());
            }
        }
    }
    b
}

/// Поставить точки (None — оставить прежнюю) и показать игроку.
pub fn set(w: &World, p: i32, a: Option<[i32; 3]>, b: Option<[i32; 3]>) {
    let sel = {
        let mut m = all();
        let s = m.entry(p).or_default();
        *s = [a.or(s[0]), b.or(s[1])];
        *s
    };
    w.send_to(p, Out::Payload("honoka:editsel".into(), body(&sel)));
}

pub fn forget(p: i32) {
    all().remove(&p);
}

#[cfg(test)]
mod tests {
    #[test]
    fn body_format() {
        let b = super::body(&[Some([1, -2, 3]), None]);
        assert_eq!(b, vec![1, 0, 0, 0, 1, 255, 255, 255, 254, 0, 0, 0, 3, 0]);
    }
}
