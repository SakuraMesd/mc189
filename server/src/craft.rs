//! Крафт v1 (docs/CRAFT-V1.md): только наши рецепты (recipes.json), без ванильных. Сетка 2×2 (окно игрока 0:
//! результат — ячейка 0, сетка — 1..=4) и верстак 3×3 (блок 58, окно minecraft:crafting_table).
use crate::inventory::{self, Inv, Item};
use crate::items::{self, Registry};
use crate::proto::Buf;
use serde_json::Value;
use std::collections::HashMap;

#[derive(Clone, Debug)]
pub enum Kind {
    /// сетка w×h без пустых краёв, по строкам; допускается зеркало по горизонтали
    Shaped { w: usize, h: usize, cells: Vec<Option<i16>> },
    Shapeless(Vec<i16>),
}

#[derive(Clone, Debug)]
pub struct Recipe {
    #[allow(dead_code)]
    pub id: String,
    pub kind: Kind,
    pub result: i16,
    pub count: u8,
    /// результат — инструмент с редкостью (бросок при выдаче)
    pub tool: bool,
}

/// Рецепт переплавки: на вход — по одной штуке, на выход — count штук, time секунд на штуку.
#[derive(Clone, Debug)]
pub struct Smelt {
    #[allow(dead_code)]
    pub id: String,
    pub input: i16,
    pub out: i16,
    pub count: u8,
    pub time: f32,
}

#[derive(Default)]
pub struct Recipes {
    pub list: Vec<Recipe>,
    /// переплавка в печи (furnace.rs) и топливо
    pub smelt: Vec<Smelt>,
    pub fuel: Vec<(i16, f32)>,
    /// правила станции ремонта (repair.rs)
    pub repair: Vec<RepairRule>,
}

impl Recipes {
    pub fn repair_for(&self, tool: i16) -> Option<&RepairRule> {
        self.repair.iter().find(|r| r.tool == tool)
    }
}

/// Ремонт: за n штук материала mat чинится доля restore максимума прочности инструмента tool.
#[derive(Clone, Debug)]
pub struct RepairRule {
    #[allow(dead_code)]
    pub id: String,
    pub tool: i16,
    pub mat: i16,
    pub n: u8,
    pub restore: f32,
}

/// Слить recipes.json: записи разделов recipes/smelt/repair по "id" (поздний перекрывает).
pub fn merge(base: &mut Value, over: Value) {
    if !base.is_object() {
        *base = serde_json::json!({});
    }
    for sec in ["recipes", "smelt", "fuel", "repair"] {
        let mut v: Vec<Value> = base[sec].as_array().cloned().unwrap_or_default();
        for it in over[sec].as_array().into_iter().flatten() {
            let id = it["id"].as_str().unwrap_or("");
            match v.iter_mut().find(|e| !id.is_empty() && e["id"].as_str() == Some(id)) {
                Some(e) => *e = it.clone(),
                None => v.push(it.clone()),
            }
        }
        base[sec] = Value::Array(v);
    }
}

fn ing(v: &Value, reg: &Registry) -> Result<i16, String> {
    match v {
        Value::String(k) => reg.by_key(k).map(|d| d.id).ok_or_else(|| format!("нет предмета {k}")),
        Value::Number(n) => n.as_i64().filter(|i| (1..5000).contains(i)).map(|i| i as i16).ok_or_else(|| format!("плохой id {n}")),
        _ => Err("ингредиент — ключ предмета или число".into()),
    }
}

fn parse(e: &Value, reg: &Registry) -> Result<Recipe, String> {
    let id = e["id"].as_str().ok_or("нет id")?.to_string();
    // результат — ключ предмета или число (id блока/ванильного предмета, например станция ремонта 834)
    let (rid, rstack, rtool) = match &e["result"] {
        Value::String(r) => {
            let rd = reg.by_key(r).ok_or_else(|| format!("нет предмета {r}"))?;
            (rd.id, rd.stack, rd.tool.is_some())
        }
        v => {
            let id = ing(v, reg).map_err(|m| format!("result: {m}"))?;
            (id, inventory::max_stack(id), false)
        }
    };
    let count = e["count"].as_u64().unwrap_or(1).clamp(1, rstack as u64) as u8;
    let kind = match e["type"].as_str() {
        Some("shaped") => {
            let rows: Vec<Vec<char>> = e["pattern"].as_array().ok_or("нет pattern")?.iter().map(|r| r.as_str().unwrap_or("").chars().collect()).collect();
            let w = rows.first().map_or(0, |r| r.len());
            if rows.is_empty() || rows.len() > 3 || w == 0 || w > 3 || rows.iter().any(|r| r.len() != w) {
                return Err("pattern: 1..3 строки одной длины 1..3".into());
            }
            let key: HashMap<char, i16> = e["key"].as_object().into_iter().flatten().map(|(k, v)| Ok((k.chars().next().unwrap_or(' '), ing(v, reg)?))).collect::<Result<_, String>>()?;
            let mut cells = Vec::new();
            for r in &rows {
                for c in r {
                    cells.push(if *c == ' ' { None } else { Some(*key.get(c).ok_or_else(|| format!("в key нет {c:?}"))?) });
                }
            }
            let (bw, bh, cells) = bbox(w, rows.len(), &cells).ok_or("pattern пуст")?;
            Kind::Shaped { w: bw, h: bh, cells }
        }
        Some("shapeless") => {
            let v: Vec<i16> = e["ingredients"].as_array().ok_or("нет ingredients")?.iter().map(|v| ing(v, reg)).collect::<Result<_, _>>()?;
            if v.is_empty() || v.len() > 9 {
                return Err("ingredients: 1..9".into());
            }
            let mut v = v;
            v.sort();
            Kind::Shapeless(v)
        }
        t => return Err(format!("type {t:?}: нужен shaped или shapeless")),
    };
    Ok(Recipe { id, kind, result: rid, count, tool: rtool })
}

pub fn build(j: &Value, reg: &Registry, errors: &mut Vec<String>) -> Recipes {
    let mut out = Recipes::default();
    for e in j["recipes"].as_array().into_iter().flatten() {
        match parse(e, reg) {
            Ok(r) => out.list.push(r),
            Err(m) => errors.push(format!("рецепт {}: {m}", e["id"].as_str().unwrap_or("?"))),
        }
    }
    for e in j["smelt"].as_array().into_iter().flatten() {
        let r = (|| -> Result<Smelt, String> {
            let (input, out_id) = (ing(&e["in"], reg)?, ing(&e["out"], reg)?);
            let time = e["time"].as_f64().unwrap_or(8.0) as f32;
            if time <= 0.0 {
                return Err("time должно быть больше 0".into());
            }
            Ok(Smelt { id: e["id"].as_str().unwrap_or("").into(), input, out: out_id, count: e["count"].as_u64().unwrap_or(1).clamp(1, 64) as u8, time })
        })();
        match r {
            Ok(r) => out.smelt.push(r),
            Err(m) => errors.push(format!("переплавка {}: {m}", e["id"].as_str().unwrap_or("?"))),
        }
    }
    for e in j["fuel"].as_array().into_iter().flatten() {
        match (ing(&e["item"], reg), e["time"].as_f64()) {
            (Ok(i), Some(t)) if t > 0.0 => out.fuel.push((i, t as f32)),
            (Err(m), _) => errors.push(format!("топливо {}: {m}", e["id"].as_str().unwrap_or("?"))),
            _ => errors.push(format!("топливо {}: нужно time > 0", e["id"].as_str().unwrap_or("?"))),
        }
    }
    for e in j["repair"].as_array().into_iter().flatten() {
        let r = (|| -> Result<RepairRule, String> {
            let tool = ing(&e["tool"], reg)?;
            let m = e["materials"].as_array().filter(|m| m.len() == 1).ok_or("materials: ровно один материал (в станции одна ячейка)")?;
            let mat = ing(&m[0]["item"], reg)?;
            let n = m[0]["n"].as_u64().unwrap_or(1).clamp(1, 64) as u8;
            let restore = e["restore"].as_f64().unwrap_or(0.5) as f32;
            if !(restore > 0.0 && restore <= 1.0) {
                return Err("restore: от 0 (не включая) до 1".into());
            }
            Ok(RepairRule { id: e["id"].as_str().unwrap_or("").into(), tool, mat, n, restore })
        })();
        match r {
            Ok(r) => out.repair.push(r),
            Err(m) => errors.push(format!("ремонт {}: {m}", e["id"].as_str().unwrap_or("?"))),
        }
    }
    out
}

/// Обрезать пустые края: (ширина, высота, ячейки).
fn bbox(w: usize, h: usize, c: &[Option<i16>]) -> Option<(usize, usize, Vec<Option<i16>>)> {
    let pts: Vec<(usize, usize)> = (0..h).flat_map(|y| (0..w).map(move |x| (x, y))).filter(|&(x, y)| c[y * w + x].is_some()).collect();
    let (x0, x1) = (pts.iter().map(|p| p.0).min()?, pts.iter().map(|p| p.0).max()?);
    let (y0, y1) = (pts.iter().map(|p| p.1).min()?, pts.iter().map(|p| p.1).max()?);
    let mut v = Vec::new();
    for y in y0..=y1 {
        for x in x0..=x1 {
            v.push(c[y * w + x]);
        }
    }
    Some((x1 - x0 + 1, y1 - y0 + 1, v))
}

impl Recipes {
    pub fn smelt_for(&self, id: i16) -> Option<&Smelt> {
        self.smelt.iter().find(|r| r.input == id)
    }
    /// Сколько секунд горит единица топлива.
    pub fn fuel_time(&self, id: i16) -> Option<f32> {
        self.fuel.iter().find(|f| f.0 == id).map(|f| f.1)
    }
    /// Рецепт для сетки w×h (по строкам). Количество в ячейках не важно (тратится по одному).
    pub fn find(&self, w: usize, h: usize, cells: &[Option<Item>]) -> Option<&Recipe> {
        let ids: Vec<Option<i16>> = cells.iter().map(|c| c.filter(|i| i.1 > 0).map(|i| i.0)).collect();
        let (bw, bh, sub) = bbox(w, h, &ids)?;
        let mirrored: Vec<Option<i16>> = (0..bh).flat_map(|y| (0..bw).rev().map(move |x| (x, y))).map(|(x, y)| sub[y * bw + x]).collect();
        let mut flat: Vec<i16> = sub.iter().flatten().copied().collect();
        flat.sort();
        self.list.iter().find(|r| match &r.kind {
            Kind::Shaped { w: rw, h: rh, cells } => *rw == bw && *rh == bh && (*cells == sub || *cells == mirrored),
            Kind::Shapeless(v) => *v == flat,
        })
    }
}

/// Результат для сетки; у инструмента редкость бросается один раз (x) и держится, пока результат не забрали.
pub fn preview(cells: &[Option<Item>], w: usize, h: usize, x: &mut u64) -> Option<Item> {
    let reg = items::get();
    let r = reg.recipes.find(w, h, cells)?;
    if r.tool {
        if *x == 0 {
            *x = items::roll_x(None);
        }
        Some((r.result, 1, 0, *x))
    } else {
        Some((r.result, r.count, 0, 0))
    }
}

/// Забрать результат: по одному разу в курсор (shift — сколько влезет в рюкзак). cells — сетка отдельно от inv.
pub fn take_result(cells: &mut [Option<Item>], w: usize, h: usize, x: &mut u64, inv: &mut Inv, shift: bool) {
    let consume = |cells: &mut [Option<Item>]| {
        for c in cells.iter_mut() {
            if let Some(it) = c {
                if it.1 > 1 {
                    it.1 -= 1;
                } else {
                    *c = None;
                }
            }
        }
    };
    if !shift {
        let Some(res) = preview(cells, w, h, x) else { return };
        match inv.cursor {
            None => inv.cursor = Some(res),
            Some(c) if inventory::same(c, res) && c.1 as u32 + res.1 as u32 <= inventory::max_stack(c.0) as u32 => inv.cursor = Some((c.0, c.1 + res.1, c.2, c.3)),
            _ => return,
        }
        consume(cells);
        *x = 0;
        return;
    }
    for _ in 0..70 {
        let Some(res) = preview(cells, w, h, x) else { break };
        let mut t = inv.clone();
        if t.add(res) > 0 {
            break;
        }
        *inv = t;
        consume(cells);
        *x = 0;
    }
}

pub const TABLE_WIN: u8 = 2;

/// Открытый верстак: ячейки 3×3, бросок редкости, текущий результат.
pub struct Table {
    pub win: u8,
    pub cells: [Option<Item>; 9],
    pub x: u64,
    pub result: Option<Item>,
}

impl Table {
    fn at<'a>(&'a mut self, inv: &'a mut Inv, n: usize) -> &'a mut Option<Item> {
        if n <= 9 {
            &mut self.cells[n - 1]
        } else {
            &mut inv.s[n - 1] // 10..=36 — рюкзак (9..35), 37..=45 — хотбар (36..44)
        }
    }
    pub fn refresh(&mut self) {
        let c = self.cells;
        self.result = preview(&c, 3, 3, &mut self.x);
    }
}

/// Клик в окне верстака (46 ячеек). Возвращает выброшенное.
pub fn table_click(t: &mut Table, inv: &mut Inv, slot: i16, button: u8, mode: u8) -> Vec<Item> {
    let mut dropped = Vec::new();
    let n = if (0..46).contains(&slot) { Some(slot as usize) } else { None };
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
        (0, Some(0)) => take_result(&mut t.cells, 3, 3, &mut t.x, inv, false),
        (0, Some(n)) => {
            let (cur, s) = (inv.cursor, *t.at(inv, n));
            match (cur, s) {
                (None, None) => {}
                (None, Some(s)) => {
                    let k = if button == 1 { (s.1 + 1) / 2 } else { s.1 };
                    *t.at(inv, n) = if s.1 > k { Some((s.0, s.1 - k, s.2, s.3)) } else { None };
                    inv.cursor = Some((s.0, k, s.2, s.3));
                }
                (Some(c), None) => {
                    let k = if button == 1 { 1 } else { c.1.min(inventory::max_stack(c.0)) };
                    *t.at(inv, n) = Some((c.0, k, c.2, c.3));
                    inv.cursor = if c.1 > k { Some((c.0, c.1 - k, c.2, c.3)) } else { None };
                }
                (Some(c), Some(s)) => {
                    let max = inventory::max_stack(s.0);
                    if inventory::same(c, s) {
                        let room = max.saturating_sub(s.1);
                        let k = if button == 1 { 1.min(room).min(c.1) } else { room.min(c.1) };
                        *t.at(inv, n) = Some((s.0, s.1 + k, s.2, s.3));
                        inv.cursor = if c.1 > k { Some((c.0, c.1 - k, c.2, c.3)) } else { None };
                    } else if c.1 <= inventory::max_stack(c.0) {
                        *t.at(inv, n) = Some(c);
                        inv.cursor = Some(s);
                    }
                }
            }
        }
        (1, Some(0)) => take_result(&mut t.cells, 3, 3, &mut t.x, inv, true),
        (1, Some(n)) => {
            let Some(it) = t.at(inv, n).take() else { return dropped };
            let left = if n <= 9 {
                inv.add(it)
            } else if n - 1 >= inventory::HOTBAR {
                let o: Vec<usize> = (9..inventory::HOTBAR).collect();
                inv.add_into(it, &o)
            } else {
                let o: Vec<usize> = (inventory::HOTBAR..inventory::SLOTS).collect();
                inv.add_into(it, &o)
            };
            if left > 0 {
                *t.at(inv, n) = Some((it.0, left, it.2, it.3));
            }
        }
        (2, Some(n)) if n >= 1 && button <= 8 => {
            let h = inventory::HOTBAR + button as usize;
            if n == h + 1 {
                return dropped;
            }
            let (a, b) = (*t.at(inv, n), inv.s[h]);
            *t.at(inv, n) = b;
            inv.s[h] = a;
        }
        (4, Some(n)) if n >= 1 && inv.cursor.is_none() => {
            if let Some(s) = *t.at(inv, n) {
                let k = if button == 1 { s.1 } else { 1 };
                *t.at(inv, n) = if s.1 > k { Some((s.0, s.1 - k, s.2, s.3)) } else { None };
                dropped.push((s.0, k, s.2, s.3));
            }
        }
        _ => {} // растягивание, двойной клик, средняя кнопка — не поддерживаем; клиент получит окно как есть
    }
    t.refresh();
    dropped
}

/// 0x30: окно верстака целиком (результат, 9 ячеек, рюкзак и хотбар).
pub fn table_items(t: &Table, inv: &Inv) -> Vec<u8> {
    let mut b = Buf::packet(0x30);
    b.u8(t.win).i16(46);
    crate::survival::write_slot(&mut b, t.result);
    for c in t.cells {
        crate::survival::write_slot(&mut b, c);
    }
    for i in 9..inventory::SLOTS {
        crate::survival::write_slot(&mut b, inv.s[i]);
    }
    b.take()
}

impl crate::Conn {
    /// Результат 2×2 в ячейку 0 окна игрока.
    pub fn craft_refresh(&mut self) {
        let g = [self.inv.s[1], self.inv.s[2], self.inv.s[3], self.inv.s[4]];
        self.inv.s[0] = preview(&g, 2, 2, &mut self.craft_x);
    }

    pub fn craft_take2(&mut self, shift: bool) {
        let mut g = [self.inv.s[1], self.inv.s[2], self.inv.s[3], self.inv.s[4]];
        take_result(&mut g, 2, 2, &mut self.craft_x, &mut self.inv, shift);
        self.inv.s[1..=4].copy_from_slice(&g);
    }

    pub fn open_table(&mut self) {
        self.close_table(true);
        // бросок редкости — общий с 2×2 и живёт до взятия результата: закрыть/открыть верстак его не перебросит
        let t = Table { win: TABLE_WIN, cells: [None; 9], x: self.craft_x, result: None };
        self.send(Buf::packet(0x2D).u8(t.win).string("minecraft:crafting_table").string("{\"text\":\"Верстак\"}").u8(0).take());
        self.table = Some(t);
        self.table_sync();
    }

    pub fn table_sync(&mut self) {
        let Some(t) = self.table.as_mut() else { return };
        t.refresh();
        let (w, c) = (crate::craft::table_items(t, &self.inv), self.inv.cursor);
        self.send(w);
        self.send(crate::survival::set_slot(-1, -1, c));
    }

    pub fn table_click(&mut self, slot: i16, button: u8, action: i16, mode: u8) {
        let Some(mut t) = self.table.take() else { return };
        let win = t.win;
        let dropped = table_click(&mut t, &mut self.inv, slot, button, mode);
        self.table = Some(t);
        self.send(Buf::packet(0x32).u8(win).i16(action).bool(true).take());
        self.throw_items(dropped);
        self.inv_changed();
    }

    /// Закрыть верстак: ячейки и курсор — в рюкзак (что не влезло — на землю). server — закрыть и у клиента.
    pub fn close_table(&mut self, server: bool) {
        self.close_repair(server);
        self.close_chest(server);
        self.close_furnace(server); // печь закрывается вместе с верстаком: смерть, выход, открытие другого окна
        let Some(t) = self.table.take() else { return };
        self.craft_x = t.x;
        if server {
            self.send(Buf::packet(0x2E).u8(t.win).take());
        }
        let mut back: Vec<Item> = t.cells.iter().flatten().copied().collect();
        back.extend(self.inv.cursor.take());
        let mut out = Vec::new();
        for it in back {
            let left = self.inv.add(it);
            if left > 0 {
                out.push((it.0, left, it.2, it.3));
            }
        }
        self.throw_items(out);
        self.inv_changed();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn reg() -> Registry {
        let list = json!({"items": [
            {"key": "a", "id": 5000, "name": "A", "kind": "material"}, {"key": "b", "id": 5001, "name": "B", "kind": "material"},
            {"key": "r", "id": 5002, "name": "R", "kind": "material"}, {"key": "t", "id": 5100, "name": "T", "kind": "tool", "tool": "drill"}]});
        let mut r = items::build(&list, &HashMap::new(), vec![]);
        let rj = json!({"recipes": [
            {"id": "s", "type": "shaped", "pattern": ["AB", " B"], "key": {"A": "a", "B": "b"}, "result": "r", "count": 2},
            {"id": "l", "type": "shapeless", "ingredients": ["a", "b", 4], "result": "t"}]});
        let mut e = vec![];
        r.recipes = build(&rj, &r, &mut e);
        assert!(e.is_empty(), "{e:?}");
        r
    }
    fn g(v: &[i16]) -> Vec<Option<Item>> {
        v.iter().map(|&i| if i == 0 { None } else { Some((i, 1, 0, 0)) }).collect()
    }

    #[test]
    fn shaped_mirror_offset_and_shapeless() {
        let r = reg();
        let (a, b, c) = (5000, 5001, 5002);
        assert_eq!(r.recipes.find(2, 2, &g(&[a, b, 0, b])).map(|x| x.result), Some(5002)); // как в рецепте
        assert!(r.recipes.find(2, 2, &g(&[b, a, b, 0])).is_some()); // зеркало
        assert!(r.recipes.find(2, 2, &g(&[a, b, b, 0])).is_none()); // другая форма
        assert!(r.recipes.find(2, 2, &g(&[a, b, 0, c])).is_none()); // другой предмет
        assert!(r.recipes.find(3, 3, &g(&[0, 0, 0, 0, a, b, 0, 0, b])).is_some()); // сдвиг в 3×3
        assert!(r.recipes.find(3, 3, &g(&[a, b, 0, 0, b, 0, 0, 0, 0])).is_some());
        assert!(r.recipes.find(3, 3, &g(&[a, b, 0, 0, 0, b, 0, 0, 0])).is_none()); // растянуто
        assert!(r.recipes.find(2, 2, &g(&[0, 0, 0, 0])).is_none());
        // бесформенный: любой порядок и места, лишнего нет
        assert!(r.recipes.find(3, 3, &g(&[4, 0, 0, 0, b, 0, 0, 0, a])).is_some());
        assert!(r.recipes.find(2, 2, &g(&[b, a, 4, 0])).is_some());
        assert!(r.recipes.find(2, 2, &g(&[b, a, 4, a])).is_none());
        assert!(r.recipes.find(2, 2, &g(&[b, a, 0, 0])).is_none());
    }

    #[test]
    fn take_and_shift() {
        // результат: count 2, расход по одному из каждой ячейки; реестр подменяем нельзя — берём настоящий items::get()
        let reg = items::get();
        let r = reg.recipes.list.iter().find(|r| r.id == "machine_frame").expect("нет machine_frame");
        let Kind::Shaped { cells, .. } = &r.kind else { panic!() };
        let id = cells[0].unwrap();
        let mut grid = [Some((id, 5, 0, 0)); 4];
        let mut inv = Inv::default();
        let mut x = 0;
        take_result(&mut grid, 2, 2, &mut x, &mut inv, false);
        assert_eq!(inv.cursor, Some((r.result, 1, 0, 0)));
        assert_eq!(grid[0], Some((id, 4, 0, 0)));
        take_result(&mut grid, 2, 2, &mut x, &mut inv, false);
        assert_eq!(inv.cursor.map(|c| c.1), Some(2));
        take_result(&mut grid, 2, 2, &mut x, &mut inv, true);
        assert_eq!(grid, [None; 4]);
        let total: u32 = inv.s.iter().flatten().map(|i| i.1 as u32).sum();
        assert_eq!(total, 3);
        take_result(&mut grid, 2, 2, &mut x, &mut inv, true); // нечего — без изменений
        assert_eq!(inv.cursor.map(|c| c.1), Some(2));
    }

    #[test]
    fn real_recipes_resolve() {
        let reg = items::get();
        assert!(reg.errors.is_empty(), "{:?}", reg.errors);
        assert!(reg.recipes.list.len() >= 6);
        for r in &reg.recipes.list {
            // каждый рецепт находит сам себя в сетке 3×3 (и в 2×2, если влезает)
            let mut grid: Vec<Option<Item>> = vec![None; 9];
            match &r.kind {
                Kind::Shaped { w, h, cells } => {
                    for y in 0..*h {
                        for x in 0..*w {
                            grid[y * 3 + x] = cells[y * w + x].map(|i| (i, 1, 0, 0));
                        }
                    }
                }
                Kind::Shapeless(v) => {
                    for (i, id) in v.iter().enumerate() {
                        grid[i] = Some((*id, 1, 0, 0));
                    }
                }
            }
            assert_eq!(reg.recipes.find(3, 3, &grid).map(|f| f.id.clone()), Some(r.id.clone()), "{}", r.id);
            let mut x = 0;
            let res = preview(&grid, 3, 3, &mut x).unwrap();
            assert_eq!(res.0, r.result);
            if r.tool {
                assert!(res.3 != 0 && res.3 == x);
            }
        }
    }

    #[test]
    fn table_clicks() {
        let reg = items::get();
        let r = reg.recipes.list.iter().find(|r| r.id == "heavy_head").unwrap();
        let Kind::Shaped { cells, .. } = &r.kind else { panic!() };
        let mut t = Table { win: TABLE_WIN, cells: [None; 9], x: 0, result: None };
        let mut inv = Inv::default();
        for (i, c) in cells.iter().enumerate() {
            t.cells[i] = c.map(|id| (id, 2, 0, 0));
        }
        t.refresh();
        assert_eq!(t.result.map(|i| i.0), Some(r.result));
        table_click(&mut t, &mut inv, 0, 0, 0); // забрали
        assert_eq!(inv.cursor.map(|i| i.0), Some(r.result));
        assert_eq!(t.cells[0].map(|i| i.1), Some(1));
        table_click(&mut t, &mut inv, 0, 0, 1); // shift: ещё один
        assert!(t.cells.iter().all(|c| c.is_none()));
        assert!(t.result.is_none());
        assert_eq!(inv.s[36].map(|i| i.0), Some(r.result)); // хотбар первым
    }
}
