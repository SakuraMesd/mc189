//! Печь (docs/CRAFT-V1.md §5): ваниль-блок 61 (горит 62), окно minecraft:furnace (id 3): 0 вход, 1 топливо, 2 выход,
//! 3..=29 рюкзак, 30..=38 хотбар. Состояние — на сервере по координатам (не в окне игрока): печь плавит, пока на неё
//! никто не смотрит, сохраняется в <папка мира>/furnaces.json. Рецепты и топливо — recipes.json (разделы smelt, fuel).
use crate::craft::Recipes;
use crate::inventory::{self, Inv, Item};
use crate::proto::Buf;
use crate::world::BlockState;
use crate::{items, send, Shared};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Duration;

pub const WIN: u8 = 3;
/// мир, x, y, z
pub type Key = (usize, i32, i32, i32);
/// Ключ с каноническими x и z: печь мира планеты в двух образах — одна (как у сундуков, chest::norm).
pub fn norm(k: Key) -> Key {
    crate::wrap::canon_key(k)
}

#[derive(Clone, Default, Debug, PartialEq)]
pub struct Furnace {
    pub input: Option<Item>,
    pub fuel: Option<Item>,
    pub out: Option<Item>,
    /// сколько секунд ещё горит текущее топливо / сколько горело всего
    pub burn: f32,
    pub burn_max: f32,
    /// сколько секунд плавится текущая штука и какой вход (id) это считалось
    pub cook: f32,
    pub cook_id: i16,
}

impl Furnace {
    pub fn lit(&self) -> bool {
        self.burn > 0.0
    }
    pub fn is_empty(&self) -> bool {
        self.input.is_none() && self.fuel.is_none() && self.out.is_none() && self.burn <= 0.0
    }
    fn room(&self, count: u8, out: i16) -> bool {
        match self.out {
            None => true,
            Some(o) => o.0 == out && o.2 == 0 && o.1 as u32 + count as u32 <= inventory::max_stack(out) as u32,
        }
    }
    fn recipe<'a>(&self, rs: &'a Recipes) -> Option<&'a crate::craft::Smelt> {
        self.input.and_then(|i| rs.smelt_for(i.0)).filter(|r| self.room(r.count, r.out))
    }
    /// Подкинуть топливо, если печь потухла, а плавить есть что.
    fn refuel(&mut self, rs: &Recipes) {
        if self.burn > 0.0 || self.recipe(rs).is_none() {
            return;
        }
        let Some(f) = self.fuel else { return };
        let Some(t) = rs.fuel_time(f.0) else { return };
        self.fuel = if f.1 > 1 { Some((f.0, f.1 - 1, f.2, f.3)) } else { None };
        self.burn = t;
        self.burn_max = t;
    }
    /// Прошло dt секунд. Возвращает, изменилось ли что-то.
    pub fn tick(&mut self, dt: f32, rs: &Recipes) -> bool {
        let before = self.clone();
        self.refuel(rs);
        if self.burn > 0.0 {
            self.burn = (self.burn - dt).max(0.0);
            match self.recipe(rs).cloned() {
                Some(r) => {
                    if self.cook_id != r.input {
                        self.cook = 0.0;
                        self.cook_id = r.input;
                    }
                    self.cook += dt;
                    if self.cook >= r.time {
                        self.cook -= r.time;
                        let i = self.input.unwrap();
                        self.input = if i.1 > 1 { Some((i.0, i.1 - 1, i.2, i.3)) } else { None };
                        self.out = Some(match self.out {
                            Some(o) => (o.0, o.1 + r.count, 0, 0),
                            None => (r.out, r.count, 0, 0),
                        });
                    }
                }
                None => self.cook = 0.0,
            }
            self.refuel(rs); // топливо кончилось ровно сейчас, а есть ещё — без мигания
        } else {
            self.cook = 0.0;
        }
        *self != before
    }
    /// 0x31: свойства окна — горение (осталось, всего), ход плавки (прошло, всего), в тиках.
    pub fn props(&self, rs: &Recipes) -> Vec<Vec<u8>> {
        let total = self.input.and_then(|i| rs.smelt_for(i.0)).map_or(200.0, |r| r.time * 20.0);
        let v = [self.burn * 20.0, self.burn_max * 20.0, self.cook * 20.0, total];
        v.iter().enumerate().map(|(p, &x)| Buf::packet(0x31).u8(WIN).i16(p as i16).i16(x.round().clamp(0.0, 32767.0) as i16).take()).collect()
    }
    pub fn items(&self) -> Vec<Item> {
        [self.input, self.fuel, self.out].into_iter().flatten().collect()
    }
}

pub struct Furnaces {
    pub map: HashMap<Key, Furnace>,
    /// кто какую печь смотрит: eid → печь
    pub viewers: HashMap<i32, Key>,
    dirs: Vec<PathBuf>,
    pub dirty: bool,
}

fn item_json(i: Option<Item>) -> Value {
    i.map_or(Value::Null, |i| json!([i.0, i.1, i.2, i.3]))
}
fn item_from(v: &Value) -> Option<Item> {
    let a = v.as_array()?;
    Some((a.first()?.as_i64()? as i16, a.get(1)?.as_u64()? as u8, a.get(2)?.as_i64()? as i16, a.get(3)?.as_u64()?)).filter(|i| i.0 > 0 && i.1 > 0)
}

impl Furnaces {
    pub fn new(dirs: Vec<PathBuf>) -> Self {
        Self { map: HashMap::new(), viewers: HashMap::new(), dirs, dirty: false }
    }

    pub fn load(dirs: Vec<PathBuf>) -> Self {
        let mut s = Self::new(dirs);
        for wid in 0..s.dirs.len() {
            let Ok(b) = std::fs::read(s.dirs[wid].join("furnaces.json")) else { continue };
            let Ok(v) = serde_json::from_slice::<Value>(&b) else {
                println!("ВНИМАНИЕ: furnaces.json мира {wid} не прочитан — печи пусты");
                continue;
            };
            for e in v["furnaces"].as_array().into_iter().flatten() {
                let g = |k: &str| e[k].as_i64().map(|n| n as i32);
                let (Some(x), Some(y), Some(z)) = (g("x"), g("y"), g("z")) else { continue };
                let f = Furnace {
                    input: item_from(&e["in"]),
                    fuel: item_from(&e["fuel"]),
                    out: item_from(&e["out"]),
                    burn: e["burn"].as_f64().unwrap_or(0.0) as f32,
                    burn_max: e["burn_max"].as_f64().unwrap_or(0.0) as f32,
                    cook: e["cook"].as_f64().unwrap_or(0.0) as f32,
                    cook_id: e["cook_id"].as_i64().unwrap_or(0) as i16,
                };
                s.map.insert(norm((wid, x, y, z)), f);
            }
        }
        s
    }

    /// Файлы к записи (по одному на мир); без force — только если что-то менялось.
    pub fn snapshot(&mut self, force: bool) -> Vec<(PathBuf, Vec<u8>)> {
        if !self.dirty && !force {
            return Vec::new();
        }
        self.dirty = false;
        (0..self.dirs.len())
            .map(|wid| {
                let mut list: Vec<(&Key, &Furnace)> = self.map.iter().filter(|(k, f)| k.0 == wid && !f.is_empty()).collect();
                list.sort_by_key(|(k, _)| **k);
                let arr: Vec<Value> = list
                    .iter()
                    .map(|(k, f)| {
                        json!({"x": k.1, "y": k.2, "z": k.3, "in": item_json(f.input), "fuel": item_json(f.fuel), "out": item_json(f.out),
                            "burn": f.burn, "burn_max": f.burn_max, "cook": f.cook, "cook_id": f.cook_id})
                    })
                    .collect();
                (self.dirs[wid].join("furnaces.json"), serde_json::to_vec_pretty(&json!({"furnaces": arr})).unwrap_or_default())
            })
            .collect()
    }

    /// Открыть (создать пустую, если нет) и записать зрителя.
    pub fn open(&mut self, key: Key, eid: i32) {
        let key = norm(key);
        self.map.entry(key).or_default();
        self.viewers.insert(eid, key);
    }

    pub fn close(&mut self, eid: i32) {
        self.viewers.remove(&eid);
    }

    /// Печь сломана: всё содержимое наружу, зрители (их eid) — закрыть окно.
    pub fn take_all(&mut self, key: Key) -> (Vec<Item>, Vec<i32>) {
        let key = norm(key);
        let items = self.map.remove(&key).map(|f| f.items()).unwrap_or_default();
        let viewers: Vec<i32> = self.viewers.iter().filter(|(_, k)| **k == key).map(|(e, _)| *e).collect();
        for e in &viewers {
            self.viewers.remove(e);
        }
        self.dirty = true;
        (items, viewers)
    }

    /// Шаг всех печей: (печь, горит, пакеты зрителям: eid → пакеты).
    pub fn tick_all(&mut self, dt: f32, rs: &Recipes) -> Vec<(Key, bool, Vec<(i32, Vec<Vec<u8>>)>)> {
        let mut ev = Vec::new();
        let mut changed_any = false;
        for (k, f) in self.map.iter_mut() {
            let ch = f.tick(dt, rs);
            changed_any |= ch;
            let mut msgs = Vec::new();
            if ch {
                for (eid, _) in self.viewers.iter().filter(|(_, vk)| *vk == k) {
                    let mut p = vec![
                        crate::survival::set_slot(WIN as i8, 0, f.input),
                        crate::survival::set_slot(WIN as i8, 1, f.fuel),
                        crate::survival::set_slot(WIN as i8, 2, f.out),
                    ];
                    p.extend(f.props(rs));
                    msgs.push((*eid, p));
                }
            }
            ev.push((*k, f.lit(), msgs));
        }
        let viewers = &self.viewers;
        self.map.retain(|k, f| !f.is_empty() || viewers.values().any(|v| v == k));
        self.dirty |= changed_any;
        ev
    }
}

pub fn save_shared(m: &Mutex<Furnaces>, force: bool) {
    let snap = m.lock().unwrap().snapshot(force);
    for (path, b) in snap {
        let tmp = path.with_extension("tmp");
        if let Err(e) = std::fs::write(&tmp, &b).and_then(|_| std::fs::rename(&tmp, &path)) {
            println!("ВНИМАНИЕ: {} не сохранён: {e}", path.display());
        }
    }
}

/// Раз в секунду: плавка, смена блока 61/62, обновление окон зрителей. Печь без блока (убрали правкой мира) выбрасывает содержимое.
pub fn spawn_ticker(sh: Arc<Shared>) {
    tokio::spawn(async move {
        let mut t = tokio::time::interval(Duration::from_secs(1));
        let mut secs = 0u64;
        loop {
            t.tick().await;
            secs += 1;
            let rs = items::get();
            let evs = sh.furn.lock().unwrap().tick_all(1.0, &rs.recipes);
            for (key, lit, msgs) in evs {
                let (wid, x, y, z) = key;
                let b = sh.worlds[wid].lock().unwrap().get(x, y, z);
                let id = b >> 4;
                if id != 61 && id != 62 {
                    let (items, viewers) = sh.furn.lock().unwrap().take_all(key);
                    for it in items {
                        sh.spawn_drop(wid, (x as f64 + 0.5, y as f64 + 0.25, z as f64 + 0.5), (0.0, 0.2, 0.0), it, None);
                    }
                    close_viewers(&sh, &viewers);
                    continue;
                }
                let want = if lit { 62 } else { 61 };
                if id != want {
                    crate::apply_block(&sh, wid, x, y, z, (want << 4) | (b & 15) as BlockState, None);
                }
                if !msgs.is_empty() {
                    let ps = sh.players.lock().unwrap();
                    for (eid, pk) in msgs {
                        if let Some(p) = ps.get(&eid) {
                            for b in pk {
                                send(&p.tx, b);
                            }
                        }
                    }
                }
            }
            if secs % 30 == 0 {
                save_shared(&sh.furn, false);
            }
        }
    });
}

pub fn close_viewers(sh: &Shared, viewers: &[i32]) {
    let ps = sh.players.lock().unwrap();
    for e in viewers {
        if let Some(p) = ps.get(e) {
            send(&p.tx, Buf::packet(0x2E).u8(WIN).take());
        }
    }
}

// ---------- клики ----------

fn at<'a>(f: &'a mut Furnace, inv: &'a mut Inv, n: usize) -> &'a mut Option<Item> {
    match n {
        0 => &mut f.input,
        1 => &mut f.fuel,
        2 => &mut f.out,
        _ => &mut inv.s[n + 6], // 3..=29 — рюкзак (9..35), 30..=38 — хотбар (36..44)
    }
}

fn accepts(n: usize, it: Item, rs: &Recipes) -> bool {
    match n {
        0 => rs.smelt_for(it.0).is_some(),
        1 => rs.fuel_time(it.0).is_some(),
        2 => false,
        _ => true,
    }
}

/// Клик в окне печи (39 ячеек). Возвращает выброшенное.
pub fn click(f: &mut Furnace, inv: &mut Inv, slot: i16, button: u8, mode: u8, rs: &Recipes) -> Vec<Item> {
    let mut dropped = Vec::new();
    let n = if (0..39).contains(&slot) { Some(slot as usize) } else { None };
    match (mode, n) {
        (0, None) => {
            if slot == -999 {
                if let Some(c) = inv.cursor {
                    let k = if button == 1 { 1 } else { c.1 };
                    dropped.push((c.0, k, c.2, c.3));
                    inv.cursor = if c.1 > k { Some((c.0, c.1 - k, c.2, c.3)) } else { None };
                }
            }
        }
        (0, Some(2)) => {
            // выход: только забрать (на курсор целиком), положить нельзя
            if let (Some(s), cur) = (f.out, inv.cursor) {
                match cur {
                    None => {
                        inv.cursor = Some(s);
                        f.out = None;
                    }
                    Some(c) if inventory::same(c, s) && c.1 as u32 + s.1 as u32 <= inventory::max_stack(c.0) as u32 => {
                        inv.cursor = Some((c.0, c.1 + s.1, c.2, c.3));
                        f.out = None;
                    }
                    _ => {}
                }
            }
        }
        (0, Some(n)) => {
            let (cur, s) = (inv.cursor, *at(f, inv, n));
            match (cur, s) {
                (None, None) => {}
                (None, Some(s)) => {
                    let k = if button == 1 { (s.1 + 1) / 2 } else { s.1 };
                    *at(f, inv, n) = if s.1 > k { Some((s.0, s.1 - k, s.2, s.3)) } else { None };
                    inv.cursor = Some((s.0, k, s.2, s.3));
                }
                (Some(c), None) if accepts(n, c, rs) => {
                    let k = if button == 1 { 1 } else { c.1.min(inventory::max_stack(c.0)) };
                    *at(f, inv, n) = Some((c.0, k, c.2, c.3));
                    inv.cursor = if c.1 > k { Some((c.0, c.1 - k, c.2, c.3)) } else { None };
                }
                (Some(c), Some(s)) if accepts(n, c, rs) => {
                    if inventory::same(c, s) {
                        let room = inventory::max_stack(s.0).saturating_sub(s.1);
                        let k = if button == 1 { 1.min(room).min(c.1) } else { room.min(c.1) };
                        *at(f, inv, n) = Some((s.0, s.1 + k, s.2, s.3));
                        inv.cursor = if c.1 > k { Some((c.0, c.1 - k, c.2, c.3)) } else { None };
                    } else if c.1 <= inventory::max_stack(c.0) {
                        *at(f, inv, n) = Some(c);
                        inv.cursor = Some(s);
                    }
                }
                _ => {}
            }
        }
        (1, Some(n)) => {
            let Some(it) = at(f, inv, n).take() else { return dropped };
            let left = if n <= 2 {
                inv.add(it)
            } else {
                // из рюкзака: плавимое — на вход, топливо — в топливо, иначе между рюкзаком и хотбаром
                let t = if accepts(0, it, rs) { Some(0) } else if accepts(1, it, rs) { Some(1) } else { None };
                match t {
                    Some(t) => {
                        let max = inventory::max_stack(it.0);
                        let slot = at(f, inv, t);
                        match *slot {
                            None => {
                                let k = it.1.min(max);
                                *slot = Some((it.0, k, it.2, it.3));
                                it.1 - k
                            }
                            Some(s) if inventory::same(s, it) => {
                                let k = it.1.min(max.saturating_sub(s.1));
                                *slot = Some((s.0, s.1 + k, s.2, s.3));
                                it.1 - k
                            }
                            _ => it.1,
                        }
                    }
                    None if n + 6 >= inventory::HOTBAR => inv.add_into(it, &(9..inventory::HOTBAR).collect::<Vec<_>>()),
                    None => inv.add_into(it, &(inventory::HOTBAR..inventory::SLOTS).collect::<Vec<_>>()),
                }
            };
            if left > 0 {
                *at(f, inv, n) = Some((it.0, left, it.2, it.3));
            }
        }
        (2, Some(n)) if button <= 8 => {
            let h = inventory::HOTBAR + button as usize;
            if n + 6 == h {
                return dropped;
            }
            if n == 2 {
                if inv.s[h].is_none() {
                    inv.s[h] = f.out.take();
                }
            } else {
                let (a, b) = (*at(f, inv, n), inv.s[h]);
                if b.map_or(true, |b| accepts(n, b, rs)) {
                    *at(f, inv, n) = b;
                    inv.s[h] = a;
                }
            }
        }
        (4, Some(n)) if n >= 3 && inv.cursor.is_none() => {
            if let Some(s) = *at(f, inv, n) {
                let k = if button == 1 { s.1 } else { 1 };
                *at(f, inv, n) = if s.1 > k { Some((s.0, s.1 - k, s.2, s.3)) } else { None };
                dropped.push((s.0, k, s.2, s.3));
            }
        }
        _ => {}
    }
    dropped
}

pub fn window_items(f: &Furnace, inv: &Inv) -> Vec<u8> {
    let mut b = Buf::packet(0x30);
    b.u8(WIN).i16(39);
    for s in [f.input, f.fuel, f.out] {
        crate::survival::write_slot(&mut b, s);
    }
    for i in 9..inventory::SLOTS {
        crate::survival::write_slot(&mut b, inv.s[i]);
    }
    b.take()
}

impl crate::Conn {
    pub fn open_furnace(&mut self, x: i32, y: i32, z: i32) {
        self.close_table(true); // закрывает и прежнюю печь
        let key = norm((self.wid, x, y, z));
        self.sh.furn.lock().unwrap().open(key, self.eid);
        self.send(Buf::packet(0x2D).u8(WIN).string("minecraft:furnace").string("{\"text\":\"Печь\"}").u8(3).take());
        self.furnace = Some(key);
        self.furnace_sync();
    }

    /// Окно целиком, курсор и свойства.
    pub fn furnace_sync(&mut self) {
        let Some(key) = self.furnace else { return };
        let Some(f) = self.sh.furn.lock().unwrap().map.get(&key).cloned() else { return };
        let rs = items::get();
        self.send(window_items(&f, &self.inv));
        self.send(crate::survival::set_slot(-1, -1, self.inv.cursor));
        for p in f.props(&rs.recipes) {
            self.send(p);
        }
    }

    pub fn furnace_click(&mut self, slot: i16, button: u8, action: i16, mode: u8) {
        let Some(key) = self.furnace else { return };
        let rs = items::get();
        let dropped = {
            let mut fs = self.sh.furn.lock().unwrap();
            let d = fs.map.get_mut(&key).map(|f| click(f, &mut self.inv, slot, button, mode, &rs.recipes));
            if d.is_some() {
                fs.dirty = true;
            }
            d
        };
        match dropped {
            Some(d) => {
                self.send(Buf::packet(0x32).u8(WIN).i16(action).bool(true).take());
                self.throw_items(d);
            }
            None => {
                // печь сломали
                self.send(Buf::packet(0x32).u8(WIN).i16(action).bool(false).take());
                self.close_furnace(true);
                return;
            }
        }
        self.inv_changed();
    }

    /// Закрыть печь: курсор — в рюкзак (не влезло — на землю). server — закрыть и у клиента.
    pub fn close_furnace(&mut self, server: bool) {
        let Some(_key) = self.furnace.take() else { return };
        self.sh.furn.lock().unwrap().close(self.eid);
        if server {
            self.send(Buf::packet(0x2E).u8(WIN).take());
        }
        if let Some(c) = self.inv.cursor.take() {
            let left = self.inv.add(c);
            if left > 0 {
                self.throw_items(vec![(c.0, left, c.2, c.3)]);
            }
        }
        self.inv_changed();
    }

    /// Блок печи сломан этим игроком: содержимое — на землю, зрителям закрыть окно.
    pub fn furnace_broken(&self, x: i32, y: i32, z: i32) {
        let (items, viewers) = self.sh.furn.lock().unwrap().take_all((self.wid, x, y, z));
        close_viewers(&self.sh, &viewers);
        self.spawn_block_drops(x, y, z, items);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::craft::Smelt;

    fn rs() -> Recipes {
        let mut r = Recipes::default();
        r.smelt.push(Smelt { id: "t".into(), input: 5011, out: 5039, count: 1, time: 8.0 });
        r.fuel.push((263, 80.0));
        r.fuel.push((5, 15.0));
        r
    }

    #[test]
    fn smelts_with_fuel() {
        let r = rs();
        let mut f = Furnace { input: Some((5011, 2, 0, 0)), fuel: Some((263, 1, 0, 0)), ..Default::default() };
        assert!(f.tick(1.0, &r));
        assert!(f.lit() && f.fuel.is_none());
        for _ in 0..7 {
            f.tick(1.0, &r);
        }
        assert_eq!(f.out, Some((5039, 1, 0, 0)));
        assert_eq!(f.input, Some((5011, 1, 0, 0)));
        for _ in 0..8 {
            f.tick(1.0, &r);
        }
        assert_eq!(f.out, Some((5039, 2, 0, 0)));
        assert!(f.input.is_none());
        assert!(f.lit()); // топливо ещё горит, но плавить нечего
        assert!((f.burn - 64.0).abs() < 0.01, "{}", f.burn);
    }

    #[test]
    fn no_fuel_no_input_and_full_output() {
        let r = rs();
        let mut f = Furnace { input: Some((5011, 1, 0, 0)), ..Default::default() };
        assert!(!f.tick(1.0, &r) && !f.lit());
        // нет рецепта (земля) — топливо не тратится
        let mut f = Furnace { input: Some((3, 1, 0, 0)), fuel: Some((263, 1, 0, 0)), ..Default::default() };
        assert!(!f.tick(1.0, &r) && f.fuel.is_some());
        // выход занят другим предметом / полон — не плавит
        let mut f = Furnace { input: Some((5011, 1, 0, 0)), fuel: Some((263, 1, 0, 0)), out: Some((5039, 64, 0, 0)), ..Default::default() };
        assert!(!f.tick(1.0, &r) && f.fuel.is_some());
        let mut f = Furnace { input: Some((5011, 1, 0, 0)), fuel: Some((263, 1, 0, 0)), out: Some((3, 1, 0, 0)), ..Default::default() };
        assert!(!f.tick(1.0, &r));
    }

    #[test]
    fn burnout_relights_without_flicker() {
        let r = rs();
        let mut f = Furnace { input: Some((5011, 64, 0, 0)), fuel: Some((5, 2, 0, 0)), ..Default::default() };
        for _ in 0..15 {
            f.tick(1.0, &r);
            assert!(f.lit());
        }
        assert!(f.fuel.is_none() && f.lit()); // второе полено подхвачено без паузы
    }

    #[test]
    fn click_rules() {
        let r = rs();
        let mut f = Furnace::default();
        let mut inv = Inv::default();
        // земля на вход / в топливо — нельзя
        inv.cursor = Some((3, 5, 0, 0));
        click(&mut f, &mut inv, 0, 0, 0, &r);
        click(&mut f, &mut inv, 1, 0, 0, &r);
        assert!(f.input.is_none() && f.fuel.is_none() && inv.cursor == Some((3, 5, 0, 0)));
        // сырьё на вход — можно, правой — одну штуку
        inv.cursor = Some((5011, 4, 0, 0));
        click(&mut f, &mut inv, 0, 1, 0, &r);
        assert_eq!(f.input, Some((5011, 1, 0, 0)));
        assert_eq!(inv.cursor, Some((5011, 3, 0, 0)));
        // в выход класть нельзя
        click(&mut f, &mut inv, 2, 0, 0, &r);
        assert!(f.out.is_none());
        // выход забирается целиком, на непустой курсор другого — нет
        f.out = Some((5039, 3, 0, 0));
        click(&mut f, &mut inv, 2, 0, 0, &r);
        assert_eq!(f.out, Some((5039, 3, 0, 0)));
        inv.cursor = None;
        click(&mut f, &mut inv, 2, 0, 0, &r);
        assert_eq!((f.out, inv.cursor), (None, Some((5039, 3, 0, 0))));
        // shift из рюкзака: уголь — в топливо, сырьё — на вход
        inv.cursor = None;
        inv.s[9] = Some((263, 2, 0, 0));
        inv.s[10] = Some((5011, 2, 0, 0));
        click(&mut f, &mut inv, 3, 0, 1, &r);
        click(&mut f, &mut inv, 4, 0, 1, &r);
        assert_eq!(f.fuel, Some((263, 2, 0, 0)));
        assert_eq!(f.input, Some((5011, 3, 0, 0)));
        assert!(inv.s[9].is_none() && inv.s[10].is_none());
        // shift с вывода: в рюкзак
        f.out = Some((5039, 2, 0, 0));
        click(&mut f, &mut inv, 2, 0, 1, &r);
        assert!(f.out.is_none());
        assert_eq!(inv.s.iter().flatten().filter(|i| i.0 == 5039).map(|i| i.1 as u32).sum::<u32>(), 2);
    }

    #[test]
    fn break_returns_contents_and_persists() {
        let dir = std::env::temp_dir().join(format!("mc189-furn-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let mut fs = Furnaces::new(vec![dir.clone()]);
        let k = (0, 5, 70, -3);
        fs.open(k, 7);
        let f = fs.map.get_mut(&k).unwrap();
        f.input = Some((5011, 3, 0, 0));
        f.fuel = Some((263, 1, 0, 0));
        f.burn = 12.5;
        f.burn_max = 80.0;
        f.cook = 3.0;
        f.cook_id = 5011;
        let want = f.clone();
        fs.dirty = true;
        for (p, b) in fs.snapshot(false) {
            std::fs::write(p, b).unwrap();
        }
        let mut again = Furnaces::load(vec![dir.clone()]);
        assert_eq!(again.map.get(&k), Some(&want));
        assert!(fs.snapshot(false).is_empty()); // не менялось — не пишем
        // тик на загруженной печи продолжает плавку
        let r = rs();
        again.tick_all(1.0, &r);
        assert!(again.map.get(&k).unwrap().cook > 3.5);
        // ломаем: содержимое наружу, зритель получает закрытие
        again.open(k, 9);
        let (items, viewers) = again.take_all(k);
        assert_eq!(items.len(), 2);
        assert_eq!(viewers, vec![9]);
        assert!(again.map.is_empty() && again.viewers.is_empty());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
