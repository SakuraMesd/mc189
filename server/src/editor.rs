//! Серверная часть редактора построек (docs/EDITOR.md, клиент — modules189/editor). Клиент сам считает, что изменить, и присылает готовые
//! блоки; сервер проверяет право, регионы и пределы, пишет в мир, помнит отмену и держит общую библиотеку построек.
//!
//! Канал MC189|Ed. Клиент: 0 привет | 1 правка (кусками) | 2 отменить | 3 вернуть | 4 список построек | 5 дай постройку | 6 сохрани постройку
//! (кусками) | 7 удали постройку | 8 перенеси меня. Сервер: 0 можно ли | 1 ответ на правку | 2 история | 3 таблица поворотов | 4 список
//! построек | 5 постройка (кусками) | 6 сообщение.
use crate::edit::{Change, Clip};
use crate::proto::{Buf, Reader};
use crate::world::{BlockState, AIR};
use crate::{blocks, Conn};
use anyhow::{bail, Result};
use serde_json::json;
use std::io::Read;

pub const CH: &str = "MC189|Ed";
/// блоков за одну правку
pub const MAX_CELLS: usize = 4_000_000;
/// сколько блоков помнит отмена одного игрока (~200 МБ)
const KEEP_CELLS: usize = 12_000_000;
const KEEP_STEPS: usize = 200;
const MAX_UPLOAD: usize = 24 << 20;
const PART: usize = 30_000;
/// «эту клетку не трогать» в целом кубе
const SKIP: u16 = u16::MAX;

/// Одна правка в истории: что было до неё, по порядку.
pub struct Step {
    pub wid: usize,
    pub name: String,
    /// правки с одним номером — одно движение (мазок, ряд блоков): отменяются вместе
    pub group: u32,
    pub cells: Vec<Change>,
}

/// Собираемая из кусков посылка.
#[derive(Default)]
pub struct Upload {
    key: (u8, u32),
    next: u16,
    data: Vec<u8>,
    name: String,
}

/// Запомнить шаг; старое забыть, когда блоков или шагов слишком много.
pub fn remember(list: &mut Vec<Step>, s: Step) {
    match list.last_mut() {
        Some(l) if s.group != 0 && l.group == s.group && l.wid == s.wid => l.cells.extend(s.cells),
        _ => list.push(s),
    }
    let mut all: usize = list.iter().map(|s| s.cells.len()).sum();
    while list.len() > 1 && (all > KEEP_CELLS || list.len() > KEEP_STEPS) {
        all -= list.remove(0).cells.len();
    }
}

pub struct Edit {
    pub name: String,
    pub group: u32,
    pub cells: Vec<Change>,
}

fn known(b: BlockState) -> bool {
    b >> 4 < 198 || blocks::get(b >> 4).is_some()
}

/// Разобрать правку (после распаковки): название, номер движения, кубы 16³.
pub fn parse(d: &[u8]) -> Result<Edit> {
    let mut r = Reader::new(d);
    let name: String = r.string(64)?.chars().filter(|c| !c.is_control() && *c != '§').take(64).collect();
    let group = r.i32()? as u32;
    let n = r.i32()?;
    if !(0..=200_000).contains(&n) {
        bail!("кубов {n}");
    }
    let mut cells = Vec::new();
    for _ in 0..n {
        let (cx, cy, cz) = (r.i32()?, r.i32()?, r.i32()?);
        if cx.abs() > 1 << 21 || cz.abs() > 1 << 21 || cy.abs() > 1 << 11 {
            bail!("куб за краем мира");
        }
        let k = r.u16()?;
        let mut put = |i: u16, b: u16| {
            if i < 4096 && known(b) {
                let (x, y, z) = (i & 15, i >> 8, i >> 4 & 15);
                cells.push((cx * 16 + x as i32, cy * 16 + y as i32, cz * 16 + z as i32, b));
            }
        };
        if k == SKIP {
            for i in 0..4096 {
                let b = r.u16()?;
                if b != SKIP {
                    put(i, b);
                }
            }
        } else {
            for _ in 0..k {
                let i = r.u16()?;
                put(i, r.u16()?);
            }
        }
        if cells.len() > MAX_CELLS {
            bail!("больше {MAX_CELLS} блоков за раз");
        }
    }
    Ok(Edit { name, group, cells })
}

fn inflate(d: &[u8], max: usize) -> Result<Vec<u8>> {
    let mut out = Vec::new();
    flate2::read::ZlibDecoder::new(d).take(max as u64 + 1).read_to_end(&mut out)?;
    if out.len() > max {
        bail!("слишком большая посылка");
    }
    Ok(out)
}

fn dir() -> std::path::PathBuf {
    std::path::PathBuf::from(std::env::var("MC189_SCHEMATICS").unwrap_or_else(|_| "schematics".into()))
}

/// Имя постройки → файл: буквы (любые), цифры, пробел, _ и -.
fn path(name: &str) -> Option<std::path::PathBuf> {
    let ok = !name.is_empty() && name.chars().count() <= 48 && name.trim() == name && name.chars().all(|c| c.is_alphanumeric() || matches!(c, '_' | '-' | ' '));
    ok.then(|| dir().join(format!("{name}.mcs")))
}

impl Conn {
    fn ed_send(&self, op: u8, body: &[u8]) {
        self.send(Buf::packet(0x3F).string(CH).u8(op).bytes(body).take());
    }

    fn ed_say(&self, ok: bool, text: &str) {
        let mut b = vec![ok as u8];
        b.extend_from_slice(text.as_bytes());
        self.ed_send(6, &b);
    }

    fn ed_history(&self) {
        let l = |v: &[Step]| v.iter().rev().filter(|s| s.wid == self.wid).take(60).map(|s| json!([s.name, s.cells.len()])).collect::<Vec<_>>();
        self.ed_send(2, json!({ "undo": l(&self.edit.undo), "redo": l(&self.edit.redo) }).to_string().as_bytes());
    }

    pub fn ed_hello(&self) {
        let can = self.can("edit");
        self.ed_send(0, json!({ "can": can, "schem": self.can("edit.schem"), "max": MAX_CELLS }).to_string().as_bytes());
        if can {
            self.ed_send(3, crate::turn::table());
            self.ed_history();
        }
    }

    pub fn ed_packet(&mut self, d: &[u8]) -> Result<()> {
        let mut r = Reader::new(d);
        let op = r.u8()?;
        if op == 0 {
            self.ed_hello();
            return Ok(());
        }
        if !self.can("edit") {
            self.ed_say(false, "Нет прав (нужно: edit)");
            return Ok(());
        }
        match op {
            1 | 6 => {
                let (id, i, n) = (r.i32()? as u32, r.u16()?, r.u16()?);
                let name = if op == 6 { r.string(48)? } else { String::new() };
                let up = self.edit.up.get_or_insert_with(Default::default);
                if i == 0 {
                    *up = Upload { key: (op, id), name, ..Default::default() };
                }
                if up.key != (op, id) || up.next != i || n == 0 || i >= n || up.data.len() + r.remaining() > MAX_UPLOAD {
                    self.edit.up = None;
                    if op == 1 {
                        self.ed_ack(id, 0, "посылка пришла не целиком");
                    }
                    return Ok(());
                }
                up.data.extend_from_slice(r.rest());
                up.next += 1;
                if up.next < n {
                    return Ok(());
                }
                let up = self.edit.up.take().unwrap();
                if op == 6 {
                    self.ed_save(&up.name, &up.data);
                } else {
                    match inflate(&up.data, 64 << 20).and_then(|d| parse(&d)) {
                        Ok(e) => self.ed_apply(id, e),
                        Err(e) => self.ed_ack(id, 0, &format!("правка не разобралась: {e}")),
                    }
                }
            }
            2 | 3 => {
                let n = r.u8().unwrap_or(1).clamp(1, 60);
                for _ in 0..n {
                    if !self.ed_step(op == 2) {
                        break;
                    }
                }
                self.ed_history();
            }
            4 => self.ed_list(),
            5 => {
                let name = r.string(48)?;
                match path(&name).and_then(|p| std::fs::read(p).ok()).filter(|b| b.len() <= MAX_UPLOAD) {
                    Some(b) => {
                        let n = b.len().div_ceil(PART).max(1) as u16;
                        for (i, c) in b.chunks(PART).enumerate() {
                            let mut m = Buf::packet(0x3F);
                            m.string(CH).u8(5).u16(i as u16).u16(n).string(&name).bytes(c);
                            self.send(m.take());
                        }
                    }
                    None => self.ed_say(false, "Такой постройки на сервере нет"),
                }
            }
            7 => {
                let name = r.string(48)?;
                if !self.can("edit.schem") {
                    self.ed_say(false, "Нет прав (нужно: edit.schem)");
                } else if path(&name).is_some_and(|p| std::fs::remove_file(p).is_ok()) {
                    println!("{} удаляет постройку {name}", self.name);
                    self.ed_say(true, &format!("«{name}» удалена"));
                    self.ed_list();
                } else {
                    self.ed_say(false, "Не удалилась");
                }
            }
            8 => {
                let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                let (yaw, pitch) = (r.f32()?, r.f32()?);
                let ok = [x, y, z].iter().all(|v| v.is_finite() && v.abs() < 3.0e7) && yaw.is_finite() && pitch.is_finite();
                if ok && (crate::MIN_Y as f64..=crate::MAX_Y as f64).contains(&y) && self.may_go(mc189_module_api::guard::TELEPORT, self.wid, (x, y, z), "tp") {
                    let (x, z) = self.near_me(x, z);
                    self.teleport_world(x, y, z, yaw, pitch.clamp(-90.0, 90.0));
                }
            }
            _ => {}
        }
        Ok(())
    }

    /// Ответ на правку id: сколько блоков изменилось; why не пусто — отказ.
    fn ed_ack(&self, id: u32, n: usize, why: &str) {
        let mut b = Vec::new();
        b.extend_from_slice(&id.to_be_bytes());
        b.extend_from_slice(&(n as u32).to_be_bytes());
        b.extend_from_slice(why.as_bytes());
        self.ed_send(1, &b);
    }

    fn ed_apply(&mut self, id: u32, e: Edit) {
        let Some(&(x, y, z, _)) = e.cells.first() else { return self.ed_ack(id, 0, "") };
        let mut a = [x as f64, y as f64, z as f64];
        let mut b = a;
        for (x, y, z, _) in &e.cells {
            for (i, v) in [*x, *y, *z].into_iter().enumerate() {
                a[i] = a[i].min(v as f64);
                b[i] = b[i].max(v as f64);
            }
        }
        use mc189_module_api::{guard, Guard};
        if crate::modules::guard(self.eid, &Guard { act: guard::EDIT, world: self.wid as u32, at: a, from: b, ..Guard::default() }) {
            self.ed_redraw(&e.cells);
            return self.ed_ack(id, 0, "здесь чужой регион");
        }
        let old = self.ed_write(e.cells);
        let n = old.len();
        if n > 0 {
            remember(&mut self.edit.undo, Step { wid: self.wid, name: e.name, group: e.group, cells: old });
            self.edit.redo.clear();
        }
        self.ed_ack(id, n, "");
        self.ed_history();
    }

    /// Записать в мир. Несколько блоков — одиночными пакетами: куб целиком стёр бы блоки, которые игрок поставил следом, и они мигали бы.
    fn ed_write(&self, cells: Vec<Change>) -> Vec<Change> {
        if cells.len() > 160 {
            return crate::apply_bulk(&self.sh, self.wid, cells);
        }
        let mut old = Vec::new();
        for (x, y, z, b) in cells {
            if !(crate::MIN_Y..=crate::MAX_Y).contains(&y) {
                continue;
            }
            if let Some(o) = crate::apply_block_ex(&self.sh, self.wid, x, y, z, b, None, None, true) {
                old.push((x, y, z, o));
                if b == AIR {
                    self.sh.placed.lock().unwrap().forget(self.wid, x, y, z);
                }
            }
        }
        old
    }

    /// Отказали, а клиент уже нарисовал своё: показать, как на самом деле (не больше куба-другого — остальное он не рисовал).
    fn ed_redraw(&self, cells: &[Change]) {
        for (x, y, z, _) in cells.iter().take(400) {
            self.resync_block(*x, *y, *z);
        }
    }

    /// Шаг истории назад (или вперёд). false — нечего.
    pub fn ed_step(&mut self, back: bool) -> bool {
        let wid = self.wid;
        let (from, _) = if back { (&mut self.edit.undo, 0) } else { (&mut self.edit.redo, 0) };
        let Some(i) = from.iter().rposition(|s| s.wid == wid) else { return false };
        let s = from.remove(i);
        // записано по порядку — откатывать с конца
        let cells = self.ed_write(s.cells.into_iter().rev().collect());
        let to = if back { &mut self.edit.redo } else { &mut self.edit.undo };
        to.push(Step { wid, name: s.name, group: 0, cells });
        true
    }

    fn ed_list(&self) {
        let mut l: Vec<_> = std::fs::read_dir(dir())
            .into_iter()
            .flatten()
            .flatten()
            .filter_map(|e| Some((e.file_name().to_str()?.strip_suffix(".mcs")?.to_string(), e.metadata().ok()?.len())))
            .collect();
        l.sort();
        self.ed_send(4, json!(l).to_string().as_bytes());
    }

    fn ed_save(&self, name: &str, data: &[u8]) {
        if !self.can("edit.schem") {
            return self.ed_say(false, "Нет прав (нужно: edit.schem)");
        }
        let Some(p) = path(name) else { return self.ed_say(false, "Имя: буквы, цифры, пробел, _ и -, до 48 знаков") };
        let tmp = p.with_extension("tmp");
        let r = std::fs::create_dir_all(dir()).map_err(|e| e.to_string()).and_then(|_| std::fs::write(&tmp, data).map_err(|e| e.to_string())).and_then(|_| Clip::load(&tmp).map(|_| ())).and_then(|_| std::fs::rename(&tmp, &p).map_err(|e| e.to_string()));
        let _ = std::fs::remove_file(&tmp);
        match r {
            Ok(()) => {
                println!("{} сохраняет постройку {name} ({} байт)", self.name, data.len());
                self.ed_say(true, &format!("«{name}» на сервере: её видят все строители"));
                self.ed_list();
            }
            Err(e) => self.ed_say(false, &format!("Не сохранилась: {e}")),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn step(n: usize, group: u32) -> Step {
        Step { wid: 0, name: "т".into(), group, cells: vec![(0, 0, 0, 1); n] }
    }

    #[test]
    fn reads_both_kinds_of_cubes() {
        let mut b = Buf::default();
        b.string("Шар").i32(7).i32(2);
        b.i32(-1).i32(4).i32(2).u16(3).u16(0).u16(16).u16(4095).u16(32).u16(5000).u16(16);
        b.i32(0).i32(0).i32(0).u16(SKIP);
        for i in 0..4096u16 {
            b.u16(if i == 0x123 { 0 } else { SKIP });
        }
        let e = parse(&b.0).unwrap();
        assert_eq!((e.name.as_str(), e.group), ("Шар", 7));
        assert_eq!(e.cells, vec![(-16, 64, 32, 16), (-1, 79, 47, 32), (3, 1, 2, 0)]);
        assert!(parse(&b.0[..40]).is_err());
        let mut bad = Buf::default();
        bad.string("").i32(0).i32(1).i32(1 << 22).i32(0).i32(0).u16(0);
        assert!(parse(&bad.0).is_err());
        // неизвестный блок пропускается
        let mut un = Buf::default();
        un.string("").i32(0).i32(1).i32(0).i32(0).i32(0).u16(1).u16(0).u16(4000 << 4);
        assert!(parse(&un.0).unwrap().cells.is_empty());
    }

    #[test]
    fn history_joins_strokes_and_forgets_old() {
        let mut l = Vec::new();
        remember(&mut l, step(2, 5));
        remember(&mut l, step(3, 5));
        remember(&mut l, step(1, 0));
        remember(&mut l, step(1, 0));
        assert_eq!(l.iter().map(|s| s.cells.len()).collect::<Vec<_>>(), [5, 1, 1]);
        for i in 0..300 {
            remember(&mut l, step(1, 100 + i));
        }
        assert_eq!(l.len(), KEEP_STEPS);
    }

    #[test]
    fn names_of_buildings() {
        assert!(path("Башня №1").is_none() && path("Башня 1").is_some() && path("../x").is_none() && path("a.b").is_none() && path(" a").is_none() && path("").is_none());
    }
}
