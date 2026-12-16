//! Сундук (docs/RUINS-V1.md §1): ваниль-блок 54 (любой meta), окно minecraft:chest (id 5), 63 ячейки:
//! 0..=26 сундук, 27..=53 рюкзак (inv 9..35), 54..=62 хотбар (inv 36..44). Содержимое — на сервере по миру и координатам,
//! хранится в <папка мира>/chests.json (пустые не пишем). Только одинарные сундуки. Лут руин: запись может нести ключ
//! таблицы и зерно (pending) — раскрывается в предметы при первом открытии/разрушении, один раз и навсегда.
use crate::inventory::{self, Inv, Item};
use crate::proto::Buf;
use crate::{send, Shared};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Duration;

pub const WIN: u8 = 5;
pub const BLOCK: u16 = 54;

/// Блоки-хранилища с окном сундука на 27 ячеек: сундук 54, бочка и медные сундуки 26.3 (id из списка блоков).
const MODERN: [(&str, &str); 5] = [
    ("barrel", "Бочка"),
    ("copper_chest", "Медный сундук"),
    ("exposed_copper_chest", "Медный сундук"),
    ("weathered_copper_chest", "Медный сундук"),
    ("oxidized_copper_chest", "Медный сундук"),
];

fn modern() -> &'static [(u16, &'static str)] {
    static M: std::sync::OnceLock<Vec<(u16, &'static str)>> = std::sync::OnceLock::new();
    M.get_or_init(|| MODERN.iter().filter_map(|(n, t)| crate::blocks::id_by_name(n).map(|id| (id, *t))).collect())
}

pub fn is_container(id: u16) -> bool {
    id == BLOCK || modern().iter().any(|(m, _)| *m == id)
}

/// Заголовок окна хранилища по блоку.
pub fn title(id: u16) -> &'static str {
    modern().iter().find(|(m, _)| *m == id).map_or("Сундук", |(_, t)| t)
}
pub const SIZE: usize = 27;
pub const TOTAL: usize = SIZE + 36;
/// мир, x, y, z
pub type Key = (usize, i32, i32, i32);
/// ключ таблицы + зерно → предметы
/// None — таблицы нет (ошибка данных): лут не тратится, останется до исправления.
pub type Expander<'a> = &'a dyn Fn(&str, u64) -> Option<Vec<Item>>;
/// Раскрытие таблиц лута руин (ruins.rs, server/items/ruin_loot.json).
pub fn expand_loot(table: &str, seed: u64) -> Option<Vec<Item>> {
    crate::ruins::expand(table, seed)
}
/// Достаёт ли игрок до блока (глаза → центр блока), для окон сундука/печи/верстака.
pub const REACH: f64 = 8.0;
/// Мир wid: в замкнутом мире планеты разность по X и Z — кратчайшая (блок может быть другим образом).
pub fn in_reach(wid: usize, p: (f64, f64, f64), x: i32, y: i32, z: i32) -> bool {
    let (dx, dy, dz) = (crate::wrap::delta(wid, x as f64 + 0.5, p.0), y as f64 + 0.5 - (p.1 + 1.62), crate::wrap::delta(wid, z as f64 + 0.5, p.2));
    dx * dx + dy * dy + dz * dz <= REACH * REACH
}
/// Ключ с каноническими x и z (docs/PLANETS-V3.md B.2): один блок мира планеты в двух образах — один сундук,
/// иначе вещи размножились бы. Все pub-методы с ключом нормализуют его сами.
pub fn norm(k: Key) -> Key {
    crate::wrap::canon_key(k)
}
/// Формат chests.json
const VERSION: u64 = 1;
type Found = Option<(String, u64)>;

#[derive(Clone, Default, Debug, PartialEq)]
pub struct Chest {
    pub slots: [Option<Item>; SIZE],
    /// ещё не раскрытый лут: (ключ таблицы, зерно)
    pub pending: Option<(String, u64)>,
}

impl Chest {
    pub fn is_empty(&self) -> bool {
        self.pending.is_none() && self.slots.iter().all(|s| s.is_none())
    }

    /// Положить: сначала в такие же стопки, потом в пустые. Возвращает, сколько не влезло.
    pub fn add(&mut self, it: Item) -> u8 {
        let mut left = it.1;
        let max = inventory::max_stack(it.0);
        for s in self.slots.iter_mut() {
            if left == 0 {
                break;
            }
            if let Some(o) = *s {
                if inventory::same(o, it) && o.1 < max {
                    let k = left.min(max - o.1);
                    *s = Some((o.0, o.1 + k, o.2, o.3));
                    left -= k;
                }
            }
        }
        for s in self.slots.iter_mut() {
            if left == 0 {
                break;
            }
            if s.is_none() {
                let k = left.min(max);
                *s = Some((it.0, k, it.2, it.3));
                left -= k;
            }
        }
        left
    }

    /// Раскрыть лут (один раз): запись pending исчезает, предметы ложатся в ячейки. Не влезшее — в Vec.
    pub fn expand(&mut self, ex: Expander) -> Vec<Item> {
        let Some((t, seed)) = self.pending.clone() else { return Vec::new() };
        // таблицы нет — лут не тратим (один раз и навсегда относится только к реально выданному)
        let Some(list) = ex(&t, seed) else { return Vec::new() };
        self.pending = None;
        let mut over = Vec::new();
        for it in list {
            if it.0 <= 0 || it.1 == 0 {
                continue;
            }
            let left = self.add(it);
            if left > 0 {
                over.push((it.0, left, it.2, it.3));
            }
        }
        over
    }

    pub fn items(&self) -> Vec<Item> {
        self.slots.iter().flatten().copied().collect()
    }
}

pub struct Chests {
    pub map: HashMap<Key, Chest>,
    /// кто какой сундук смотрит: eid → сундук
    pub viewers: HashMap<i32, Key>,
    dirs: Vec<PathBuf>,
    pub dirty: bool,
    /// сундуки руин, у которых лут уже раскрыт (или место потеряно): второй раз лута не будет, даже если сундук сломать и поставить заново
    pub looted: HashSet<Key>,
}

impl Chests {
    pub fn new(dirs: Vec<PathBuf>) -> Self {
        Self { map: HashMap::new(), viewers: HashMap::new(), dirs, dirty: false, looted: HashSet::new() }
    }

    pub fn load(dirs: Vec<PathBuf>) -> Self {
        let mut s = Self::new(dirs);
        for wid in 0..s.dirs.len() {
            let path = s.dirs[wid].join("chests.json");
            let bak = s.dirs[wid].join("chests.json.bak");
            let parse = |p: &PathBuf| -> Option<Value> {
                let v = serde_json::from_slice::<Value>(&std::fs::read(p).ok()?).ok()?;
                (v["version"].as_u64().unwrap_or(1) <= VERSION).then_some(v)
            };
            let v = match parse(&path) {
                Some(v) => v,
                None => {
                    if path.exists() {
                        // испорченный файл убираем с дороги, чтобы запись не затёрла им копию
                        let _ = std::fs::rename(&path, s.dirs[wid].join("chests.json.corrupt"));
                        println!("ВНИМАНИЕ: chests.json мира {wid} не прочитан (сохранён как chests.json.corrupt), берём копию .bak");
                    }
                    match parse(&bak) {
                        Some(v) => v,
                        None => continue,
                    }
                }
            };
            s.load_world(wid, &v);
        }
        s
    }

    fn load_world(&mut self, wid: usize, v: &Value) {
        let s = self;
        for e in v["looted"].as_array().into_iter().flatten() {
            let g = |i: usize| e.get(i).and_then(|n| n.as_i64()).map(|n| n as i32);
            if let (Some(x), Some(y), Some(z)) = (g(0), g(1), g(2)) {
                s.looted.insert(norm((wid, x, y, z)));
            }
        }
        for e in v["chests"].as_array().into_iter().flatten() {
            let g = |k: &str| e[k].as_i64().map(|n| n as i32);
            let (Some(x), Some(y), Some(z)) = (g("x"), g("y"), g("z")) else { continue };
            let mut c = Chest::default();
            for it in e["slots"].as_array().into_iter().flatten() {
                let Some(a) = it.as_array() else { continue };
                let n = a.first().and_then(|n| n.as_u64()).unwrap_or(99) as usize;
                let item = (|| Some((a.get(1)?.as_i64()? as i16, a.get(2)?.as_u64()? as u8, a.get(3)?.as_i64()? as i16, a.get(4)?.as_u64()?)))()
                    .filter(|i| i.0 > 0 && i.1 > 0);
                if n < SIZE {
                    c.slots[n] = item;
                }
            }
            if let (Some(t), Some(seed)) = (e["loot"].as_str(), e["seed"].as_u64()) {
                c.pending = Some((t.to_string(), seed));
            }
            if !c.is_empty() {
                s.map.insert(norm((wid, x, y, z)), c);
            }
        }
    }

    /// Файлы к записи (по одному на мир); без force — только если что-то менялось.
    pub fn snapshot(&mut self, force: bool) -> Vec<(PathBuf, Vec<u8>)> {
        if !self.dirty && !force {
            return Vec::new();
        }
        self.dirty = false;
        (0..self.dirs.len())
            .filter_map(|wid| {
                let mut list: Vec<(&Key, &Chest)> = self.map.iter().filter(|(k, c)| k.0 == wid && !c.is_empty()).collect();
                list.sort_by_key(|(k, _)| **k);
                let arr: Vec<Value> = list
                    .iter()
                    .map(|(k, c)| {
                        let slots: Vec<Value> = c.slots.iter().enumerate().filter_map(|(n, s)| s.map(|i| json!([n, i.0, i.1, i.2, i.3]))).collect();
                        let mut e = json!({"x": k.1, "y": k.2, "z": k.3, "slots": slots});
                        if let Some((t, seed)) = &c.pending {
                            e["loot"] = json!(t);
                            e["seed"] = json!(seed);
                        }
                        e
                    })
                    .collect();
                let mut lt: Vec<&Key> = self.looted.iter().filter(|k| k.0 == wid).collect();
                lt.sort();
                let lt: Vec<Value> = lt.iter().map(|k| json!([k.1, k.2, k.3])).collect();
                // ошибка сериализации — не пишем пустой файл поверх хорошего
                let b = serde_json::to_vec_pretty(&json!({"version": VERSION, "chests": arr, "looted": lt})).ok()?;
                Some((self.dirs[wid].join("chests.json"), b))
            })
            .collect()
    }

    /// Создать сундук с отложенным лутом (для генератора руин). false — там уже есть сундук с чем-то (не затираем).
    pub fn set_pending(&mut self, key: Key, table: &str, seed: u64) -> bool {
        let key = norm(key);
        if self.map.get(&key).is_some_and(|c| !c.is_empty()) {
            return false;
        }
        self.map.insert(key, Chest { pending: Some((table.to_string(), seed)), ..Default::default() });
        self.dirty = true;
        true
    }

    /// Сундук руины, которого ещё нет в записях и лут которого не брали: создать запись с отложенным лутом
    /// (позиция — чистая функция генератора) и запомнить навсегда. Дальше это обычный общий сундук.
    pub fn ensure_ruin(&mut self, key: Key, find: &dyn Fn(Key) -> Option<(String, u64)>) {
        let key = norm(key);
        if self.map.contains_key(&key) || self.looted.contains(&key) {
            return;
        }
        if let Some((t, seed)) = find(key) {
            self.map.insert(key, Chest { pending: Some((t, seed)), ..Default::default() });
            self.looted.insert(key);
            self.dirty = true;
        }
    }

    /// Открыть (создать пустой, если нет), раскрыть лут, записать зрителя. Не влезший лут — в Vec (выбросить).
    pub fn open(&mut self, key: Key, eid: i32, ex: Expander) -> Vec<Item> {
        self.open_with(key, eid, ex, &crate::ruins::chest_at).0
    }

    /// То же, но поиск руины передан (считают до замка). Второе — раскрыт ли лут руины (надо сразу сохранить).
    pub fn open_with(&mut self, key: Key, eid: i32, ex: Expander, find: &dyn Fn(Key) -> Found) -> (Vec<Item>, bool) {
        let key = norm(key);
        self.ensure_ruin(key, find);
        let c = self.map.entry(key).or_default();
        let (over, fresh) = if c.pending.is_some() {
            self.dirty = true;
            let o = c.expand(ex);
            (o, c.pending.is_none())
        } else {
            (Vec::new(), false)
        };
        self.viewers.insert(eid, key);
        (over, fresh)
    }

    pub fn close(&mut self, eid: i32) {
        self.viewers.remove(&eid);
    }

    pub fn viewers_of(&self, key: Key) -> Vec<i32> {
        let key = norm(key);
        self.viewers.iter().filter(|(_, k)| **k == key).map(|(e, _)| *e).collect()
    }

    /// Сундук исчез: всё содержимое наружу (отложенный лут раскрывается и выпадает), зрители — закрыть окно.
    pub fn take_all(&mut self, key: Key, ex: Expander) -> (Vec<Item>, Vec<i32>) {
        self.take_all_with(key, ex, &crate::ruins::chest_at)
    }

    pub fn take_all_with(&mut self, key: Key, ex: Expander, find: &dyn Fn(Key) -> Found) -> (Vec<Item>, Vec<i32>) {
        let key = norm(key);
        self.ensure_ruin(key, find);
        let mut failed = false;
        let items = self
            .map
            .remove(&key)
            .map(|mut c| {
                let over = c.expand(ex);
                failed = c.pending.is_some();
                let mut v = c.items();
                v.extend(over);
                v
            })
            .unwrap_or_default();
        if failed {
            // таблицы нет: лут не выдан, не считаем его взятым
            self.looted.remove(&key);
        }
        let viewers = self.viewers_of(key);
        for e in &viewers {
            self.viewers.remove(e);
        }
        self.dirty = true;
        (items, viewers)
    }

    /// Убрать запись без раскрытия лута (на месте ставят новый сундук): реальные предметы наружу, отложенный лут пропадает.
    pub fn forget(&mut self, key: Key) -> Vec<Item> {
        self.forget_with(key, &crate::ruins::chest_at)
    }

    pub fn forget_with(&mut self, key: Key, find: &dyn Fn(Key) -> Found) -> Vec<Item> {
        let key = norm(key);
        // на месте сундука руины ставят новый: лута в нём не будет
        if !self.looted.contains(&key) && find(key).is_some() {
            self.looted.insert(key);
        }
        let v = self.map.remove(&key).map(|c| c.items()).unwrap_or_default();
        self.dirty = true;
        v
    }
}

/// Поиск руины для сундука считаем ДО замка (генератор тяжёлый): нужен только если записи ещё нет.
pub fn prefetch(m: &Mutex<Chests>, key: Key) -> Found {
    let key = norm(key);
    let need = {
        let cs = m.lock().unwrap();
        !cs.map.contains_key(&key) && !cs.looted.contains(&key)
    };
    if need {
        crate::ruins::chest_at(key)
    } else {
        None
    }
}

pub fn save_shared(m: &Mutex<Chests>, force: bool) {
    let snap = m.lock().unwrap().snapshot(force);
    let mut failed = false;
    for (path, b) in snap {
        if let Err(e) = write_safe(&path, &b) {
            println!("ВНИМАНИЕ: {} не сохранён: {e}", path.display());
            failed = true;
        }
    }
    if failed {
        // повторим при следующем сохранении
        m.lock().unwrap().dirty = true;
    }
}

/// tmp + fsync + копия прежнего файла в .bak + rename.
fn write_safe(path: &std::path::Path, b: &[u8]) -> std::io::Result<()> {
    use std::io::Write;
    let tmp = path.with_extension("tmp");
    {
        let mut f = std::fs::File::create(&tmp)?;
        f.write_all(b)?;
        f.sync_all()?;
    }
    if path.exists() {
        let _ = std::fs::copy(path, path.with_extension("json.bak"));
    }
    std::fs::rename(&tmp, path)
}

pub fn close_viewers(sh: &Shared, viewers: &[i32]) {
    let ps = sh.players.lock().unwrap();
    for e in viewers {
        if let Some(p) = ps.get(e) {
            send(&p.tx, Buf::packet(0x2E).u8(WIN).take());
        }
    }
}

/// Блок сундука исчез (сломан игроком, правкой мира, кораблём): содержимое — на землю, окна — закрыть.
pub fn removed(sh: &Shared, key: Key) {
    let key = norm(key);
    let pre = prefetch(&sh.chests, key);
    let (items, viewers) = sh.chests.lock().unwrap().take_all_with(key, &expand_loot, &|_| pre.clone());
    let (wid, x, y, z) = key;
    for it in items {
        sh.spawn_drop(wid, (x as f64 + 0.5, y as f64 + 0.25, z as f64 + 0.5), (0.0, 0.2, 0.0), it, None);
    }
    close_viewers(sh, &viewers);
}

/// Раз в секунду: сундуки, у которых блока уже нет (правка мира без нашего хука), выбрасывают содержимое;
/// пустые невиденные записи убираются; раз в 30 с — запись на диск.
pub fn spawn_ticker(sh: Arc<Shared>) {
    tokio::spawn(async move {
        let mut t = tokio::time::interval(Duration::from_secs(1));
        let mut secs = 0u64;
        loop {
            t.tick().await;
            secs += 1;
            let keys: Vec<(Key, bool)> = {
                let mut cs = sh.chests.lock().unwrap();
                let viewers = cs.viewers.clone();
                cs.map.retain(|k, c| !c.is_empty() || viewers.values().any(|v| v == k));
                cs.map.keys().map(|k| (*k, viewers.values().any(|v| v == k))).collect()
            };
            for (key, viewed) in keys {
                if !viewed && secs % 5 != 0 {
                    continue;
                }
                let (wid, x, y, z) = key;
                let b = {
                    let w = sh.worlds[wid].lock().unwrap();
                    // нетронутый куб правкой мира не менялся, а генерировать ради проверки не будем
                    if !viewed && !w.is_modified(x >> 4, y >> 4, z >> 4) {
                        continue;
                    }
                    w.get(x, y, z)
                };
                if !is_container(b >> 4) {
                    removed(&sh, key);
                }
            }
            if secs % 30 == 0 {
                save_shared(&sh.chests, false);
            }
        }
    });
}

// ---------- клики ----------

type Drag = Option<(u8, Vec<usize>)>;

fn at<'a>(c: &'a mut Chest, inv: &'a mut Inv, n: usize) -> Option<&'a mut Option<Item>> {
    match n {
        0..=26 => Some(&mut c.slots[n]),
        27..=62 => Some(&mut inv.s[n - 18]), // 27..=53 → рюкзак 9..35, 54..=62 → хотбар 36..44
        _ => None,
    }
}

fn rest(c: Item, k: u8) -> Option<Item> {
    if c.1 > k {
        Some((c.0, c.1 - k, c.2, c.3))
    } else {
        None
    }
}

/// Клик в окне сундука (63 ячейки). Возвращает выброшенное. Ничего не создаёт и не теряет: сумма предметов сохраняется.
pub fn click(c: &mut Chest, inv: &mut Inv, drag: &mut Drag, slot: i16, button: u8, mode: u8) -> Vec<Item> {
    let mut dropped = Vec::new();
    if mode != 5 {
        *drag = None;
    }
    let n = if (0..TOTAL as i16).contains(&slot) { Some(slot as usize) } else { None };
    match mode {
        0 => match n {
            None => {
                if slot == -999 {
                    if let Some(cur) = inv.cursor {
                        let k = if button == 1 { 1 } else { cur.1 };
                        dropped.push((cur.0, k, cur.2, cur.3));
                        inv.cursor = rest(cur, k);
                    }
                }
            }
            Some(n) => {
                let cur = inv.cursor;
                let Some(s) = at(c, inv, n).map(|s| *s) else { return dropped };
                let (new_slot, new_cur) = match (cur, s) {
                    (None, None) => return dropped,
                    (None, Some(s)) => {
                        let k = if button == 1 { (s.1 + 1) / 2 } else { s.1 };
                        (rest(s, k), Some((s.0, k, s.2, s.3)))
                    }
                    (Some(cu), None) => {
                        let k = if button == 1 { 1 } else { cu.1.min(inventory::max_stack(cu.0)) };
                        (Some((cu.0, k, cu.2, cu.3)), rest(cu, k))
                    }
                    (Some(cu), Some(s)) => {
                        if inventory::same(cu, s) {
                            let room = inventory::max_stack(s.0).saturating_sub(s.1);
                            let k = if button == 1 { 1.min(room).min(cu.1) } else { room.min(cu.1) };
                            (Some((s.0, s.1 + k, s.2, s.3)), rest(cu, k))
                        } else if cu.1 <= inventory::max_stack(cu.0) {
                            (Some(cu), Some(s))
                        } else {
                            return dropped;
                        }
                    }
                };
                if let Some(sl) = at(c, inv, n) {
                    *sl = new_slot;
                    inv.cursor = new_cur;
                }
            }
        },
        1 => {
            let Some(n) = n else { return dropped };
            let Some(it) = at(c, inv, n).and_then(|s| s.take()) else { return dropped };
            let left = if n < SIZE { inv.add(it) } else { c.add(it) };
            if left > 0 {
                if let Some(sl) = at(c, inv, n) {
                    *sl = Some((it.0, left, it.2, it.3));
                }
            }
        }
        2 if button <= 8 => {
            let Some(n) = n else { return dropped };
            let h = inventory::HOTBAR + button as usize;
            if n >= SIZE && n - 18 == h {
                return dropped;
            }
            let b = inv.s[h];
            let Some(sl) = at(c, inv, n) else { return dropped };
            let a = std::mem::replace(sl, b);
            inv.s[h] = a;
        }
        4 if inv.cursor.is_none() => {
            let Some(n) = n else { return dropped };
            if let Some(sl) = at(c, inv, n) {
                if let Some(s) = *sl {
                    let k = if button == 1 { s.1 } else { 1 };
                    *sl = rest(s, k);
                    dropped.push((s.0, k, s.2, s.3));
                }
            }
        }
        5 => match button {
            0 | 4 => *drag = Some((button / 4, Vec::new())),
            1 | 5 => {
                if let (Some((b, v)), Some(i)) = (drag.as_mut(), n) {
                    if *b == button / 4 && !v.contains(&i) {
                        v.push(i);
                    }
                }
            }
            2 | 6 => {
                let Some((b, v)) = drag.take() else { return dropped };
                let Some(cu) = inv.cursor else { return dropped };
                let v: Vec<usize> = v.into_iter().filter(|&i| at(c, inv, i).is_some_and(|s| s.map_or(true, |s| inventory::same(s, cu)))).collect();
                if v.is_empty() {
                    return dropped;
                }
                let per = if b == 1 { 1 } else { (cu.1 as usize / v.len()).max(1) as u8 };
                let max = inventory::max_stack(cu.0);
                let mut left = cu.1;
                for i in v {
                    if left == 0 {
                        break;
                    }
                    let Some(sl) = at(c, inv, i) else { continue };
                    let have = sl.map_or(0, |s| s.1);
                    let k = per.min(left).min(max.saturating_sub(have));
                    if k > 0 {
                        *sl = Some((cu.0, have + k, cu.2, cu.3));
                        left -= k;
                    }
                }
                inv.cursor = if left > 0 { Some((cu.0, left, cu.2, cu.3)) } else { None };
            }
            _ => {}
        },
        _ => {} // 3 (средняя), 6 (двойной клик) и прочее — игнорируем, окно уйдёт клиенту заново
    }
    dropped
}

pub fn window_items(c: &Chest, inv: &Inv) -> Vec<u8> {
    let mut b = Buf::packet(0x30);
    b.u8(WIN).i16(TOTAL as i16);
    for s in c.slots {
        crate::survival::write_slot(&mut b, s);
    }
    for i in 9..inventory::SLOTS {
        crate::survival::write_slot(&mut b, inv.s[i]);
    }
    b.take()
}

/// Состояние окна у игрока: какой сундук и идущее растягивание мышью.
pub struct View {
    pub key: Key,
    pub drag: Drag,
}

impl crate::Conn {
    pub fn open_chest(&mut self, x: i32, y: i32, z: i32) {
        self.close_table(true); // закрывает и прежнее окно
        if !in_reach(self.wid, self.cur_pos(), x, y, z) {
            return;
        }
        // тайник башни ИИ первые 5 минут — только участникам зачистки
        if let Some(left) = crate::towers::chest_lock(&self.sh, self.wid, x, y, z, &self.name) {
            self.msg(&format!("§cТайник открыт участникам зачистки ещё {left} с"));
            return;
        }
        let key = norm((self.wid, x, y, z));
        let pre = prefetch(&self.sh.chests, key);
        let (over, fresh) = self.sh.chests.lock().unwrap().open_with(key, self.eid, &expand_loot, &|_| pre.clone());
        if fresh {
            // «лут взят» и содержимое — на диск сразу, не ждём 30 с
            save_shared(&self.sh.chests, false);
        }
        self.chest = Some(View { key, drag: None });
        let here = self.sh.worlds[self.wid].lock().unwrap().get(x, y, z) >> 4;
        let title = format!("{{\"text\":\"{}\"}}", title(here));
        self.send(Buf::packet(0x2D).u8(WIN).string("minecraft:chest").string(&title).u8(SIZE as u8).take());
        self.chest_sync();
        for it in over {
            self.sh.spawn_drop(self.wid, (x as f64 + 0.5, y as f64 + 1.0, z as f64 + 0.5), (0.0, 0.2, 0.0), it, None);
        }
    }

    /// Окно целиком и курсор.
    pub fn chest_sync(&mut self) {
        let Some(v) = &self.chest else { return };
        let Some(c) = self.sh.chests.lock().unwrap().map.get(&v.key).cloned() else { return };
        self.send(window_items(&c, &self.inv));
        self.send(crate::survival::set_slot(-1, -1, self.inv.cursor));
    }

    pub fn chest_click(&mut self, slot: i16, button: u8, action: i16, mode: u8) {
        let Some((key, mut drag)) = self.chest.as_mut().map(|v| (v.key, v.drag.take())) else { return };
        if key.0 != self.wid || !in_reach(self.wid, self.cur_pos(), key.1, key.2, key.3) {
            // отошёл/телепортировался с открытым окном
            self.send(Buf::packet(0x32).u8(WIN).i16(action).bool(false).take());
            self.close_chest(true);
            return;
        }
        let res = {
            let mut cs = self.sh.chests.lock().unwrap();
            if cs.viewers.get(&self.eid) != Some(&key) {
                // сундук ломали/заменили: это окно уже не наблюдатель
                drop(cs);
                self.send(Buf::packet(0x32).u8(WIN).i16(action).bool(false).take());
                self.close_chest(true);
                return;
            }
            let Chests { map, viewers, dirty, .. } = &mut *cs;
            match map.get_mut(&key) {
                Some(c) => {
                    let before = c.slots;
                    let d = click(c, &mut self.inv, &mut drag, slot, button, mode);
                    let changed: Vec<(usize, Option<Item>)> = (0..SIZE).filter(|&i| before[i] != c.slots[i]).map(|i| (i, c.slots[i])).collect();
                    if !changed.is_empty() {
                        *dirty = true;
                    }
                    let others: Vec<i32> = viewers.iter().filter(|(e, k)| **k == key && **e != self.eid).map(|(e, _)| *e).collect();
                    Some((d, changed, others))
                }
                None => None,
            }
        };
        if let Some(v) = self.chest.as_mut() {
            v.drag = drag;
        }
        match res {
            Some((d, changed, others)) => {
                self.send(Buf::packet(0x32).u8(WIN).i16(action).bool(true).take());
                self.throw_items(d);
                if !changed.is_empty() && !others.is_empty() {
                    let ps = self.sh.players.lock().unwrap();
                    for e in others {
                        if let Some(p) = ps.get(&e) {
                            for (i, s) in &changed {
                                send(&p.tx, crate::survival::set_slot(WIN as i8, *i as i16, *s));
                            }
                        }
                    }
                }
            }
            None => {
                // сундук исчез
                self.send(Buf::packet(0x32).u8(WIN).i16(action).bool(false).take());
                self.close_chest(true);
                return;
            }
        }
        self.inv_changed();
    }

    /// Закрыть сундук: курсор — в рюкзак (не влезло — на землю). server — закрыть и у клиента.
    pub fn close_chest(&mut self, server: bool) {
        let Some(_v) = self.chest.take() else { return };
        self.sh.chests.lock().unwrap().close(self.eid);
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
}

/// Рядом по горизонтали уже есть сундук (двойные не поддерживаем).
pub fn has_neighbour(get: impl Fn(i32, i32, i32) -> u16, x: i32, y: i32, z: i32) -> bool {
    [(1, 0), (-1, 0), (0, 1), (0, -1)].iter().any(|(dx, dz)| get(x + dx, y, z + dz) >> 4 == BLOCK)
}

/// meta сундука по взгляду игрока: лицом к игроку (2 север, 3 юг, 4 запад, 5 восток).
pub fn facing_meta(yaw: f32) -> u16 {
    [2, 5, 3, 4][crate::blocks::horizontal(yaw) as usize & 3]
}

#[cfg(test)]
mod tests {
    use super::*;

    fn stub(t: &str, seed: u64) -> Option<Vec<Item>> {
        assert_eq!(t, "ruin_small");
        Some(vec![(5011, 3, 0, 0), (263, 2, 0, 77 + seed)])
    }

    #[test]
    fn click_rules() {
        let mut c = Chest::default();
        let mut inv = Inv::default();
        let mut d: Drag = None;
        // курсор → сундук (левая — всё, правая — одну), x сохраняется
        inv.cursor = Some((5011, 4, 0, 9));
        click(&mut c, &mut inv, &mut d, 0, 0, 0);
        assert_eq!((c.slots[0], inv.cursor), (Some((5011, 4, 0, 9)), None));
        inv.cursor = Some((5011, 4, 0, 9));
        click(&mut c, &mut inv, &mut d, 1, 1, 0);
        assert_eq!((c.slots[1], inv.cursor), (Some((5011, 1, 0, 9)), Some((5011, 3, 0, 9))));
        // тот же x — складывается; другой x — не складывается, а меняется местами
        click(&mut c, &mut inv, &mut d, 0, 0, 0);
        assert_eq!((c.slots[0], inv.cursor), (Some((5011, 7, 0, 9)), None));
        inv.cursor = Some((5011, 4, 0, 5));
        click(&mut c, &mut inv, &mut d, 0, 0, 0);
        assert_eq!((c.slots[0], inv.cursor), (Some((5011, 4, 0, 5)), Some((5011, 7, 0, 9))));
        inv.cursor = None;
        c.slots[1] = Some((5011, 1, 0, 9));
        // правая по стопке — половина (с округлением вверх) на курсор
        inv.cursor = None;
        click(&mut c, &mut inv, &mut d, 0, 1, 0);
        assert_eq!((c.slots[0], inv.cursor), (Some((5011, 2, 0, 5)), Some((5011, 2, 0, 5))));
        // клик в хотбар окна сундука (54) = ячейка 36 инвентаря
        click(&mut c, &mut inv, &mut d, 54, 0, 0);
        assert_eq!((inv.s[36], inv.cursor), (Some((5011, 2, 0, 5)), None));
        // мимо окна: выбросить с курсора
        inv.cursor = Some((4, 5, 0, 0));
        let dr = click(&mut c, &mut inv, &mut d, -999, 1, 0);
        assert_eq!((dr, inv.cursor), (vec![(4, 1, 0, 0)], Some((4, 4, 0, 0))));
        // Q над ячейкой — только с пустым курсором
        let dr = click(&mut c, &mut inv, &mut d, 0, 0, 4);
        assert!(dr.is_empty());
        inv.cursor = None;
        let dr = click(&mut c, &mut inv, &mut d, 0, 0, 4);
        assert_eq!((dr, c.slots[0]), (vec![(5011, 1, 0, 5)], Some((5011, 1, 0, 5))));
        let dr = click(&mut c, &mut inv, &mut d, 1, 1, 4);
        assert_eq!((dr, c.slots[1]), (vec![(5011, 1, 0, 9)], None));
        // цифра: обмен с хотбаром, дважды — обратно
        inv.s[37] = Some((3, 7, 0, 0));
        click(&mut c, &mut inv, &mut d, 0, 1, 2);
        assert_eq!((c.slots[0], inv.s[37]), (Some((3, 7, 0, 0)), Some((5011, 1, 0, 5))));
        click(&mut c, &mut inv, &mut d, 0, 1, 2);
        assert_eq!((c.slots[0], inv.s[37]), (Some((5011, 1, 0, 5)), Some((3, 7, 0, 0))));
        // цифра в ту же ячейку хотбара — ничего
        click(&mut c, &mut inv, &mut d, 55, 1, 2);
        assert_eq!(inv.s[37], Some((3, 7, 0, 0)));
        // средняя кнопка и двойной клик — игнор
        let before = (c.clone(), inv.clone());
        click(&mut c, &mut inv, &mut d, 0, 2, 3);
        click(&mut c, &mut inv, &mut d, 0, 0, 6);
        click(&mut c, &mut inv, &mut d, 99, 0, 0);
        assert_eq!((c, inv), before);
    }

    fn total(c: &Chest, inv: &Inv) -> u32 {
        c.slots.iter().chain(inv.s.iter()).chain([&inv.cursor]).flatten().map(|i| i.1 as u32).sum()
    }

    #[test]
    fn shift_both_ways_and_full_inventory() {
        let mut c = Chest::default();
        let mut inv = Inv::default();
        let mut d: Drag = None;
        c.slots[3] = Some((4, 64, 0, 0));
        inv.s[9] = Some((3, 30, 0, 0));
        let t0 = total(&c, &inv);
        // из сундука в игрока: хотбар первым
        click(&mut c, &mut inv, &mut d, 3, 0, 1);
        assert!(c.slots[3].is_none());
        assert_eq!(inv.s[36], Some((4, 64, 0, 0)));
        // из хотбара обратно в сундук
        click(&mut c, &mut inv, &mut d, 54, 0, 1);
        assert_eq!(c.slots[0], Some((4, 64, 0, 0)));
        // из рюкзака — складывается с такой же? стопка полная → новая ячейка
        click(&mut c, &mut inv, &mut d, 27, 0, 1);
        assert_eq!(c.slots[1], Some((3, 30, 0, 0)));
        assert_eq!(total(&c, &inv), t0);
        // инвентарь полон: остаток остаётся в сундуке, ничего не теряется
        for i in 9..inventory::SLOTS {
            inv.s[i] = Some((1, 64, 0, 0));
        }
        inv.s[40] = Some((4, 60, 0, 0));
        let t1 = total(&c, &inv);
        click(&mut c, &mut inv, &mut d, 0, 0, 1);
        assert_eq!(inv.s[40], Some((4, 64, 0, 0)));
        assert_eq!(c.slots[0], Some((4, 60, 0, 0)));
        assert_eq!(total(&c, &inv), t1);
        // сундук полон, shift из инвентаря: остаётся в инвентаре
        for i in 0..SIZE {
            c.slots[i] = Some((2, 64, 0, 0));
        }
        let t2 = total(&c, &inv);
        click(&mut c, &mut inv, &mut d, 27, 0, 1);
        assert_eq!(inv.s[9], Some((1, 64, 0, 0)));
        assert_eq!(total(&c, &inv), t2);
    }

    #[test]
    fn drag_conserves() {
        let mut c = Chest::default();
        let mut inv = Inv::default();
        let mut d: Drag = None;
        inv.cursor = Some((4, 10, 0, 0));
        c.slots[2] = Some((4, 63, 0, 0));
        c.slots[5] = Some((3, 1, 0, 0)); // чужой — пропускается
        click(&mut c, &mut inv, &mut d, -999, 0, 5);
        for s in [0, 1, 2, 5, 30] {
            click(&mut c, &mut inv, &mut d, s, 1, 5);
        }
        click(&mut c, &mut inv, &mut d, -999, 2, 5);
        // 10 / 4 подходящих = по 2; в ячейку 2 влезает только 1
        assert_eq!(c.slots[0], Some((4, 2, 0, 0)));
        assert_eq!(c.slots[1], Some((4, 2, 0, 0)));
        assert_eq!(c.slots[2], Some((4, 64, 0, 0)));
        assert_eq!(c.slots[5], Some((3, 1, 0, 0)));
        assert_eq!(inv.s[12], Some((4, 2, 0, 0)));
        assert_eq!(inv.cursor, Some((4, 3, 0, 0)));
        assert_eq!(total(&c, &inv), 10 + 63 + 1);
        // правая кнопка — по одной
        click(&mut c, &mut inv, &mut d, -999, 4, 5);
        for s in [7, 8] {
            click(&mut c, &mut inv, &mut d, s, 5, 5);
        }
        click(&mut c, &mut inv, &mut d, -999, 6, 5);
        assert_eq!((c.slots[7], c.slots[8], inv.cursor), (Some((4, 1, 0, 0)), Some((4, 1, 0, 0)), Some((4, 1, 0, 0))));
        // другой режим сбрасывает растягивание
        click(&mut c, &mut inv, &mut d, -999, 0, 5);
        click(&mut c, &mut inv, &mut d, 0, 0, 3);
        assert!(d.is_none());
    }

    #[test]
    fn persistence_round_trip_and_break() {
        let dir = std::env::temp_dir().join(format!("mc189-chest-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let mut cs = Chests::new(vec![dir.clone()]);
        let k = (0, 5, 70, -3);
        assert!(cs.open(k, 7, &stub).is_empty());
        cs.map.get_mut(&k).unwrap().slots[4] = Some((5011, 3, 0, u64::MAX - 1));
        cs.map.get_mut(&k).unwrap().slots[26] = Some((4, 64, 3, 0));
        cs.map.insert((0, 9, 9, 9), Chest::default()); // пустой — не пишется
        cs.dirty = true;
        let want = cs.map.get(&k).cloned().unwrap();
        for (p, b) in cs.snapshot(false) {
            std::fs::write(p, b).unwrap();
        }
        assert!(cs.snapshot(false).is_empty());
        let mut again = Chests::load(vec![dir.clone()]);
        assert_eq!(again.map.len(), 1);
        assert_eq!(again.map.get(&k), Some(&want));
        // ломаем: всё наружу, зрители получают закрытие
        again.open(k, 9, &stub);
        let (items, viewers) = again.take_all(k, &stub);
        assert_eq!(items.len(), 2);
        assert_eq!(viewers, vec![9]);
        assert!(again.map.is_empty() && again.viewers.is_empty());
        // forget: реальное наружу, отложенный лут пропадает
        let mut cs2 = Chests::new(vec![]);
        cs2.set_pending(k, "ruin_small", 1);
        assert!(cs2.forget(k).is_empty() && cs2.map.is_empty());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn pending_loot_expands_once() {
        let dir = std::env::temp_dir().join(format!("mc189-chest-p-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let mut cs = Chests::new(vec![dir.clone()]);
        let k = (0, 1, 2, 3);
        assert!(cs.set_pending(k, "ruin_small", 5));
        assert!(!cs.map[&k].is_empty());
        for (p, b) in cs.snapshot(false) {
            std::fs::write(p, b).unwrap();
        }
        // pending переживает перезапуск
        let mut again = Chests::load(vec![dir.clone()]);
        assert_eq!(again.map[&k].pending, Some(("ruin_small".into(), 5)));
        // первое открытие раскрывает, лут лежит в ячейках, pending нет
        assert!(again.open(k, 1, &stub).is_empty());
        let c = &again.map[&k];
        assert!(c.pending.is_none());
        assert_eq!(c.items(), vec![(5011, 3, 0, 0), (263, 2, 0, 82)]);
        // забрали всё, открыли снова — не пополняется
        again.map.get_mut(&k).unwrap().slots = Default::default();
        again.close(1);
        assert!(again.open(k, 2, &|_: &str, _: u64| -> Option<Vec<Item>> { panic!("повторного раскрытия быть не должно") }).is_empty());
        assert!(again.map[&k].is_empty());
        // нельзя затереть сундук с вещами новым лутом
        again.map.get_mut(&k).unwrap().slots[0] = Some((4, 1, 0, 0));
        assert!(!again.set_pending(k, "ruin_small", 6));
        // ломаем нетронутый ruin-сундук: лут раскрывается и выпадает
        let k2 = (0, 8, 8, 8);
        assert!(again.set_pending(k2, "ruin_small", 7));
        let (items, _) = again.take_all(k2, &stub);
        assert_eq!(items, vec![(5011, 3, 0, 0), (263, 2, 0, 84)]);
        // переполнение (лут не влезает) возвращается наружу, а не пропадает
        let mut c = Chest::default();
        for i in 0..SIZE {
            c.slots[i] = Some((2, 64, 0, 0));
        }
        c.pending = Some(("ruin_small".into(), 0));
        assert_eq!(c.expand(&stub).len(), 2);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn ruin_chest_loot_once_even_after_replace() {
        let find = |k: Key| (k == (1, 5, 6, 7)).then(|| ("ruin_small".to_string(), 9u64));
        let mut cs = Chests::new(vec![std::env::temp_dir()]);
        let k = (1, 5, 6, 7);
        cs.ensure_ruin((1, 0, 0, 0), &find);
        assert!(cs.map.is_empty() && cs.looted.is_empty());
        cs.ensure_ruin(k, &find);
        assert_eq!(cs.map[&k].pending, Some(("ruin_small".into(), 9)));
        assert!(cs.looted.contains(&k));
        // раскрыли, забрали всё, сундук убрали; на том же месте — новый: лута нет
        let c = cs.map.get_mut(&k).unwrap();
        c.expand(&stub);
        cs.map.remove(&k);
        cs.ensure_ruin(k, &find);
        assert!(!cs.map.contains_key(&k));
        // «лут уже брали» переживает перезапуск
        let dir = std::env::temp_dir().join(format!("mc189-chest-looted-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let mut a = Chests::new(vec![dir.clone(), dir.join("w1")]);
        std::fs::create_dir_all(dir.join("w1")).unwrap();
        a.looted.insert((1, 5, 6, 7));
        for (path, b) in a.snapshot(true) {
            std::fs::write(path, b).unwrap();
        }
        let back = Chests::load(vec![dir.clone(), dir.join("w1")]);
        assert!(back.looted.contains(&(1, 5, 6, 7)) && back.looted.len() == 1);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn neighbours_and_facing() {
        let w = |x: i32, _y: i32, z: i32| -> u16 { if (x, z) == (1, 0) { (54 << 4) | 3 } else { 0 } };
        assert!(has_neighbour(w, 0, 70, 0) && has_neighbour(w, 2, 70, 0) && has_neighbour(w, 1, 70, 1));
        assert!(!has_neighbour(w, 0, 70, 1)); // по диагонали — не сосед
        assert_eq!(facing_meta(0.0), 2);
        assert_eq!(facing_meta(90.0), 5);
        assert_eq!(facing_meta(180.0), 3);
        assert_eq!(facing_meta(-90.0), 4);
    }

    #[test]
    fn reach_check() {
        assert!(in_reach(0, (0.0, 64.0, 0.0), 3, 64, 3));
        assert!(!in_reach(0, (0.0, 64.0, 0.0), 30, 64, 0));
        assert!(!in_reach(0, (0.0, 64.0, 0.0), 0, 100, 0));
        // мир планеты: блок у шва досягаем и в другом образе
        let wid = crate::planet_world::planet_wid(0);
        let w = crate::planet_world::get(0).w;
        assert!(in_reach(wid, (w as f64 + 1.0, 400.0, 5.0), 1, 400, 5));
        assert!(in_reach(wid, (-1.0, 400.0, 5.0), w - 2, 400, 5));
        assert!(!in_reach(0, (w as f64 + 1.0, 400.0, 5.0), 1, 400, 5));
    }

    #[test]
    fn wrapped_world_one_chest_for_all_images() {
        // B.4: сундук мира планеты, открытый по x и по x + W, — одна запись (нет размножения вещей)
        let wid = crate::planet_world::planet_wid(1);
        let w = crate::planet_world::get(1).w;
        let mut cs = Chests::new(vec![]);
        cs.open_with((wid, w + 1, 400, -3), 7, &stub, &|_| None);
        cs.map.get_mut(&(wid, 1, 400, w - 3)).unwrap().slots[0] = Some((4, 10, 0, 0));
        cs.open_with((wid, 1, 400, w - 3), 8, &stub, &|_| None);
        cs.open_with((wid, 1 - 2 * w, 400, 2 * w - 3), 9, &stub, &|_| None);
        assert_eq!(cs.map.len(), 1);
        assert_eq!(cs.viewers_of((wid, w + 1, 400, -3)).len(), 3);
        let (items, viewers) = cs.take_all_with((wid, 1 + w, 400, w - 3), &stub, &|_| None);
        assert_eq!(items, vec![(4, 10, 0, 0)]);
        assert_eq!(viewers.len(), 3);
        assert!(cs.map.is_empty());
        // в незамкнутом мире — разные места, разные сундуки
        let mut flat = Chests::new(vec![]);
        flat.open_with((1, 1, 70, 1), 1, &stub, &|_| None);
        flat.open_with((1, 1 + w, 70, 1), 2, &stub, &|_| None);
        assert_eq!(flat.map.len(), 2);
    }

    #[test]
    fn missing_table_keeps_loot() {
        let k = (1, 4, 70, 4);
        let find = |_: Key| Some(("нет_такой".to_string(), 5u64));
        let missing = |_: &str, _: u64| -> Option<Vec<Item>> { None };
        let mut cs = Chests::new(vec![PathBuf::new(), PathBuf::new()]);
        let (over, fresh) = cs.open_with(k, 1, &missing, &find);
        assert!(over.is_empty() && !fresh);
        assert!(cs.map[&k].pending.is_some());
        // после исправления таблицы лут раскрывается
        let (_, fresh) = cs.open_with(k, 1, &|_: &str, _: u64| Some(vec![(5011, 3, 0, 0)]), &find);
        assert!(fresh && cs.map[&k].pending.is_none());
        assert_eq!(cs.map[&k].slots[0], Some((5011, 3, 0, 0)));
        // слом при отсутствующей таблице: лут не считается взятым
        let k2 = (1, 8, 70, 8);
        let find2 = |_: Key| Some(("нет_такой".to_string(), 6u64));
        let (items, _) = cs.take_all_with(k2, &missing, &find2);
        assert!(items.is_empty() && !cs.looted.contains(&k2));
    }

    #[test]
    fn corrupt_file_falls_back_to_backup_and_keeps_looted() {
        let dir = std::env::temp_dir().join(format!("mc189-chest-bak-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let k = (0, 1, 2, 3);
        let mut cs = Chests::new(vec![dir.clone()]);
        cs.looted.insert(k);
        cs.dirty = true;
        let m = Mutex::new(cs);
        save_shared(&m, false);
        m.lock().unwrap().dirty = true;
        save_shared(&m, false); // второй раз — первая копия уходит в .bak
        assert!(dir.join("chests.json.bak").exists());
        std::fs::write(dir.join("chests.json"), b"").unwrap(); // обрыв записи
        let again = Chests::load(vec![dir.clone()]);
        assert!(again.looted.contains(&k));
        assert!(dir.join("chests.json.corrupt").exists());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn failed_save_stays_dirty() {
        let mut cs = Chests::new(vec![PathBuf::from("/нет/такого/каталога")]);
        cs.looted.insert((0, 1, 1, 1));
        cs.dirty = true;
        let m = Mutex::new(cs);
        save_shared(&m, false);
        assert!(m.lock().unwrap().dirty);
    }
}
