//! Сервер редактора построек 26.4.1 (как server/src/editor.rs 1.8.9; клиент — loader26, port26/loader26/EDITOR26.md).
//! Канал honoka:ed. Клиент: 0 привет | 1 правка кусками (zlib: имя, group, −26, палитра имён 26.x, секции с индексами
//! палитры) | 2 отменить n | 3 вернуть n. Сервер: 0 {can, max} | 1 i32 id, i32 число, ошибка | 2 история | 6 u8 успех + текст.
//! Право edit, регион (guard EDIT по рамке правки), отмена/повтор по миру. Библиотека построек (4/5/7) на 26.x — позже.

use std::{
    collections::HashMap,
    io::Read,
    sync::{Mutex, OnceLock},
};

use serde_json::json;

use crate::game::{Out, World};

pub const CH: &str = "honoka:ed";
pub const MAX_CELLS: usize = 4_000_000;
const KEEP_CELLS: usize = 12_000_000;
const KEEP_STEPS: usize = 200;
const MAX_UPLOAD: usize = 24 << 20;

/// (x, y, z, имя состояния)
pub type Change = (i32, i32, i32, String);

pub struct Step {
    wid: u32,
    name: String,
    group: u32,
    cells: Vec<Change>,
}

#[derive(Default)]
struct Ed {
    up: Option<(u32, u16, Vec<u8>)>,
    undo: Vec<Step>,
    redo: Vec<Step>,
}

fn eds() -> std::sync::MutexGuard<'static, HashMap<i32, Ed>> {
    static E: OnceLock<Mutex<HashMap<i32, Ed>>> = OnceLock::new();
    E.get_or_init(Default::default).lock().unwrap()
}

pub fn forget(p: i32) {
    eds().remove(&p);
}

fn remember(list: &mut Vec<Step>, s: Step) {
    match list.last_mut() {
        Some(l) if s.group != 0 && l.group == s.group && l.wid == s.wid => l.cells.extend(s.cells),
        _ => list.push(s),
    }
    let mut all: usize = list.iter().map(|s| s.cells.len()).sum();
    while list.len() > 1 && (all > KEEP_CELLS || list.len() > KEEP_STEPS) {
        all -= list.remove(0).cells.len();
    }
}

struct R<'a>(&'a [u8], usize);
impl R<'_> {
    fn take(&mut self, n: usize) -> Result<&[u8], String> {
        let s = self.0.get(self.1..self.1 + n).ok_or("обрыв")?;
        self.1 += n;
        Ok(s)
    }
    fn u8(&mut self) -> Result<u8, String> {
        Ok(self.take(1)?[0])
    }
    fn u16(&mut self) -> Result<u16, String> {
        let b = self.take(2)?;
        Ok(u16::from_be_bytes([b[0], b[1]]))
    }
    fn i32(&mut self) -> Result<i32, String> {
        let b = self.take(4)?;
        Ok(i32::from_be_bytes([b[0], b[1], b[2], b[3]]))
    }
    fn varint(&mut self) -> Result<u32, String> {
        let mut v = 0u32;
        for i in 0..5 {
            let b = self.u8()?;
            v |= ((b & 0x7f) as u32) << (7 * i);
            if b & 0x80 == 0 {
                return Ok(v);
            }
        }
        Err("VarInt длиннее 5 байт".into())
    }
    fn string(&mut self, max: usize) -> Result<String, String> {
        let n = self.varint()? as usize;
        if n > max * 4 {
            return Err("строка длиннее нормы".into());
        }
        String::from_utf8(self.take(n)?.to_vec()).map_err(|e| e.to_string())
    }
}

/// Разобрать распакованную правку 26.x: (название, group, клетки).
pub fn parse(d: &[u8], known: &dyn Fn(&str) -> bool) -> Result<(String, u32, Vec<Change>), String> {
    let mut r = R(d, 0);
    let name: String = r.string(64)?.chars().filter(|c| !c.is_control() && *c != '§').take(64).collect();
    let group = r.i32()? as u32;
    if r.i32()? != -26 {
        return Err("правка не в формате 26.x (нужен маркер −26)".into());
    }
    let pn = r.i32()?;
    if !(1..=65_535).contains(&pn) {
        return Err(format!("палитра {pn}"));
    }
    let mut pal = Vec::with_capacity(pn as usize);
    for _ in 0..pn {
        let n = r.string(256)?;
        if !known(&n) {
            return Err(format!("незнакомый блок «{n}»"));
        }
        pal.push(n);
    }
    let sections = r.i32()?;
    if !(0..=200_000).contains(&sections) {
        return Err(format!("секций {sections}"));
    }
    let mut cells = Vec::new();
    for _ in 0..sections {
        let (cx, cy, cz) = (r.i32()?, r.i32()?, r.i32()?);
        if cx.abs() > 1 << 21 || cz.abs() > 1 << 21 || cy.abs() > 1 << 11 {
            return Err("секция за краем мира".into());
        }
        let k = r.u16()?;
        if k == u16::MAX {
            return Err("плотная запись не поддерживается".into());
        }
        for _ in 0..k {
            let (i, p) = (r.u16()?, r.u16()? as usize);
            let b = pal.get(p).ok_or("индекс вне палитры")?;
            if i < 4096 {
                cells.push((cx * 16 + (i & 15) as i32, cy * 16 + (i >> 8) as i32, cz * 16 + (i >> 4 & 15) as i32, b.clone()));
            }
        }
        if cells.len() > MAX_CELLS {
            return Err(format!("больше {MAX_CELLS} блоков за раз"));
        }
    }
    Ok((name, group, cells))
}

fn inflate(d: &[u8], max: usize) -> Result<Vec<u8>, String> {
    let mut out = Vec::new();
    flate2::read::ZlibDecoder::new(d).take(max as u64 + 1).read_to_end(&mut out).map_err(|e| e.to_string())?;
    if out.len() > max {
        return Err("слишком большая посылка".into());
    }
    Ok(out)
}

fn send(w: &World, p: i32, op: u8, body: &[u8]) {
    let mut b = vec![op];
    b.extend_from_slice(body);
    w.send_to(p, Out::Payload(CH.into(), b));
}

fn say(w: &World, p: i32, ok: bool, text: &str) {
    let mut b = vec![ok as u8];
    b.extend_from_slice(text.as_bytes());
    send(w, p, 6, &b);
}

fn ack(w: &World, p: i32, id: u32, n: usize, why: &str) {
    let mut b = Vec::new();
    b.extend_from_slice(&id.to_be_bytes());
    b.extend_from_slice(&(n as u32).to_be_bytes());
    b.extend_from_slice(why.as_bytes());
    send(w, p, 1, &b);
}

fn history(w: &World, p: i32, wid: u32) {
    let e = eds();
    let Some(ed) = e.get(&p) else { return };
    let l = |v: &[Step]| v.iter().rev().filter(|s| s.wid == wid).take(60).map(|s| json!([s.name, s.cells.len()])).collect::<Vec<_>>();
    let body = json!({ "undo": l(&ed.undo), "redo": l(&ed.redo) }).to_string();
    drop(e);
    send(w, p, 2, body.as_bytes());
}

/// Записать клетки в мир: что было (для отмены). Только в высоте 26.x.
fn write(w: &World, wid: u32, cells: Vec<Change>) -> Vec<Change> {
    let mut old = Vec::with_capacity(cells.len());
    for (x, y, z, b) in cells {
        if !(crate::chunk::MIN_Y..crate::chunk::MIN_Y + crate::chunk::HEIGHT).contains(&y) {
            continue;
        }
        let o = w.name_at(wid, (x, y, z));
        if o != b && w.set_block(wid, (x, y, z), &b).is_some() {
            old.push((x, y, z, o));
        }
    }
    old
}

/// Пакет honoka:ed от игрока p (мир wid).
pub fn packet(w: &World, p: i32, wid: u32, d: &[u8]) {
    let Some((&op, rest)) = d.split_first() else { return };
    let can = w.has_perm(p, "edit");
    if op == 0 {
        send(w, p, 0, json!({ "can": can, "schem": w.has_perm(p, "edit.schem"), "max": MAX_CELLS }).to_string().as_bytes());
        if can {
            history(w, p, wid);
        }
        return;
    }
    if !can {
        return say(w, p, false, "Нет прав (нужно: edit)");
    }
    let mut r = R(rest, 0);
    match op {
        1 => {
            let (Ok(id), Ok(i), Ok(n)) = (r.i32(), r.u16(), r.u16()) else { return };
            let id = id as u32;
            let part = &rest[8..];
            let done = {
                let mut e = eds();
                let ed = e.entry(p).or_default();
                if i == 0 {
                    ed.up = Some((id, 0, Vec::new()));
                }
                match ed.up.as_mut() {
                    Some((uid, next, data)) if *uid == id && *next == i && n > 0 && i < n && data.len() + part.len() <= MAX_UPLOAD => {
                        data.extend_from_slice(part);
                        *next += 1;
                        if *next < n { None } else { ed.up.take().map(|u| Ok(u.2)) }
                    }
                    _ => {
                        ed.up = None;
                        Some(Err(()))
                    }
                }
            };
            match done {
                None => {}
                Some(Err(())) => ack(w, p, id, 0, "посылка пришла не целиком"),
                Some(Ok(data)) => {
                    let known = |n: &str| crate::blocks::get().id(n).is_some();
                    match inflate(&data, 64 << 20).and_then(|d| parse(&d, &known)) {
                        Err(e) => ack(w, p, id, 0, &format!("правка не разобралась: {e}")),
                        Ok((_, _, cells)) if cells.is_empty() => ack(w, p, id, 0, ""),
                        Ok((name, group, cells)) => {
                            let (mut a, mut b) = ([f64::MAX; 3], [f64::MIN; 3]);
                            for (x, y, z, _) in &cells {
                                for (k, v) in [*x, *y, *z].into_iter().enumerate() {
                                    a[k] = a[k].min(v as f64);
                                    b[k] = b[k].max(v as f64);
                                }
                            }
                            if crate::modules::guard_full(p, mc189_module_api::guard::EDIT, wid, a, b, 0, "") {
                                return ack(w, p, id, 0, "здесь чужой регион");
                            }
                            let old = write(w, wid, cells);
                            let n = old.len();
                            if n > 0 {
                                let mut e = eds();
                                let ed = e.entry(p).or_default();
                                remember(&mut ed.undo, Step { wid, name, group, cells: old });
                                ed.redo.clear();
                            }
                            ack(w, p, id, n, "");
                            history(w, p, wid);
                        }
                    }
                }
            }
        }
        2 | 3 => {
            let n = r.u8().unwrap_or(1).clamp(1, 60);
            for _ in 0..n {
                let step = {
                    let mut e = eds();
                    let ed = e.entry(p).or_default();
                    let from = if op == 2 { &mut ed.undo } else { &mut ed.redo };
                    from.iter().rposition(|s| s.wid == wid).map(|i| from.remove(i))
                };
                let Some(s) = step else { break };
                // записано по порядку — откатывать с конца
                let cells = write(w, wid, s.cells.into_iter().rev().collect());
                let mut e = eds();
                let ed = e.entry(p).or_default();
                let to = if op == 2 { &mut ed.redo } else { &mut ed.undo };
                to.push(Step { wid, name: s.name, group: 0, cells });
            }
            history(w, p, wid);
        }
        4 | 5 | 7 => say(w, p, false, "Библиотека построек на 26.4.1 пока не перенесена"),
        _ => {}
    }
}

#[cfg(test)]
mod tests {
    fn body() -> Vec<u8> {
        let mut b = Vec::new();
        let s = |b: &mut Vec<u8>, t: &str| {
            b.push(t.len() as u8);
            b.extend_from_slice(t.as_bytes());
        };
        s(&mut b, "стена");
        b.extend_from_slice(&7i32.to_be_bytes());
        b.extend_from_slice(&(-26i32).to_be_bytes());
        b.extend_from_slice(&2i32.to_be_bytes());
        s(&mut b, "minecraft:stone");
        s(&mut b, "minecraft:oak_planks");
        b.extend_from_slice(&1i32.to_be_bytes());
        for v in [-1i32, 0, 2] {
            b.extend_from_slice(&v.to_be_bytes());
        }
        b.extend_from_slice(&2u16.to_be_bytes());
        for (i, p) in [((1u16 << 8) | (2 << 4) | 3, 0u16), (0, 1)] {
            b.extend_from_slice(&i.to_be_bytes());
            b.extend_from_slice(&p.to_be_bytes());
        }
        b
    }
    #[test]
    fn parse_26() {
        let (n, g, c) = super::parse(&body(), &|_| true).unwrap();
        assert_eq!((n.as_str(), g), ("стена", 7));
        assert_eq!(c[0], (-13, 1, 34, "minecraft:stone".to_string()));
        assert_eq!(c[1], (-16, 0, 32, "minecraft:oak_planks".to_string()));
        assert!(super::parse(&body(), &|n| n != "minecraft:oak_planks").is_err());
    }
}
