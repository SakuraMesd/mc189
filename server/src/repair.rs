//! Станция ремонта (docs/CRAFT-V1.md §6): блок «Космический верстак» (834), окно minecraft:hopper (id 4, 5 ячеек):
//! 0 инструмент, 1 материал, 2..=3 заглушки, 4 результат (виртуальный, считается при каждом изменении);
//! далее рюкзак (5..=31 → ячейки 9..35) и хотбар (32..=40 → 36..44). Правила — recipes.json, раздел repair.
//! Ремонт тратит материал, сохраняет редкость и свойства (x), убирает сломанное состояние и качает навык «Инженерия».
use crate::inventory::{self, Inv, Item};
use crate::items::{self, Registry};
use crate::proto::Buf;

pub const WIN: u8 = 4;
/// ваниль-ид блока «Космический верстак» (mc189_space_workbench)
pub const BLOCK: u16 = 834;

#[derive(Clone, Default, Debug)]
pub struct Repair {
    /// 0 — инструмент, 1 — материал
    pub cells: [Option<Item>; 2],
    /// для ячеек-заглушек 2..=4: всегда пусто (запись туда стирается) — не трогает броню и не паникует
    pub stub: Option<Item>,
}

/// Что получится, если забрать результат.
#[derive(Clone, Debug, PartialEq)]
pub struct Preview {
    pub result: Item,
    pub cost: u8,
    pub xp: u64,
}

pub fn preview(cells: &[Option<Item>; 2], reg: &Registry) -> Option<Preview> {
    let (tool, mat) = (cells[0]?, cells[1]?);
    let d = reg.def(tool.0).filter(|d| d.tool.is_some())?;
    if tool.2 <= 0 {
        return None;
    }
    let rule = reg.recipes.repair_for(tool.0).filter(|r| r.mat == mat.0 && mat.1 >= r.n)?;
    let dmax = items::tool_stats(d, tool).dmax.max(1);
    let back = ((rule.restore * dmax as f32).ceil() as i32).max(1);
    let new_dmg = (tool.2 as i32 - back).max(0);
    let restored = tool.2 as i32 - new_dmg;
    Some(Preview { result: (tool.0, 1, new_dmg as i16, tool.3), cost: rule.n, xp: ((restored / 20) as u64).max(5) })
}

fn at<'a>(r: &'a mut Repair, inv: &'a mut Inv, n: usize) -> &'a mut Option<Item> {
    match n {
        0 | 1 => &mut r.cells[n],
        2..=4 => {
            r.stub = None;
            &mut r.stub
        }
        _ => &mut inv.s[n + 4], // 5..=31 — рюкзак (9..35), 32..=40 — хотбар (36..44)
    }
}

fn accepts(n: usize, it: Item, reg: &Registry) -> bool {
    match n {
        0 => reg.recipes.repair_for(it.0).is_some(),
        1 => reg.recipes.repair.iter().any(|r| r.mat == it.0),
        2..=4 => false,
        _ => true,
    }
}

#[derive(Default, Debug)]
pub struct Out {
    pub dropped: Vec<Item>,
    /// опыт Инженерии за забранный результат
    pub xp: u64,
}

/// Забрать результат: инструмент убирается, материал тратится. into_inv — shift (в рюкзак, только если влезает целиком).
fn take_result(r: &mut Repair, inv: &mut Inv, reg: &Registry, into: Option<usize>) -> u64 {
    let Some(p) = preview(&r.cells, reg) else { return 0 };
    let ok = match into {
        Some(h) => {
            if inv.s[h].is_none() {
                inv.s[h] = Some(p.result);
                true
            } else {
                false
            }
        }
        None => inv.cursor.is_none() && {
            inv.cursor = Some(p.result);
            true
        },
    };
    if !ok {
        return 0;
    }
    r.cells[0] = None;
    r.cells[1] = r.cells[1].and_then(|m| if m.1 > p.cost { Some((m.0, m.1 - p.cost, m.2, m.3)) } else { None });
    p.xp
}

/// Клик в окне станции (41 ячейка).
pub fn click(r: &mut Repair, inv: &mut Inv, slot: i16, button: u8, mode: u8, reg: &Registry) -> Out {
    let mut out = Out::default();
    let n = if (0..41).contains(&slot) { Some(slot as usize) } else { None };
    match (mode, n) {
        (0, None) => {
            if slot == -999 {
                if let Some(c) = inv.cursor {
                    let k = if button == 1 { 1 } else { c.1 };
                    out.dropped.push((c.0, k, c.2, c.3));
                    inv.cursor = if c.1 > k { Some((c.0, c.1 - k, c.2, c.3)) } else { None };
                }
            }
        }
        (0, Some(2 | 3)) => {}
        (0, Some(4)) => out.xp = take_result(r, inv, reg, None),
        (1, Some(4)) => {
            // shift: в рюкзак (хотбар или рюкзак, первая свободная ячейка)
            if let Some(p) = preview(&r.cells, reg) {
                let mut t = inv.clone();
                if t.add(p.result) == 0 {
                    *inv = t;
                    r.cells[0] = None;
                    r.cells[1] = r.cells[1].and_then(|m| if m.1 > p.cost { Some((m.0, m.1 - p.cost, m.2, m.3)) } else { None });
                    out.xp = p.xp;
                }
            }
        }
        (0, Some(n)) => {
            let (cur, s) = (inv.cursor, *at(r, inv, n));
            match (cur, s) {
                (None, None) => {}
                (None, Some(s)) => {
                    let k = if button == 1 { (s.1 + 1) / 2 } else { s.1 };
                    *at(r, inv, n) = if s.1 > k { Some((s.0, s.1 - k, s.2, s.3)) } else { None };
                    inv.cursor = Some((s.0, k, s.2, s.3));
                }
                (Some(c), None) if accepts(n, c, reg) => {
                    let k = if button == 1 { 1 } else { c.1.min(inventory::max_stack(c.0)) };
                    *at(r, inv, n) = Some((c.0, k, c.2, c.3));
                    inv.cursor = if c.1 > k { Some((c.0, c.1 - k, c.2, c.3)) } else { None };
                }
                (Some(c), Some(s)) if accepts(n, c, reg) => {
                    if inventory::same(c, s) {
                        let room = inventory::max_stack(s.0).saturating_sub(s.1);
                        let k = if button == 1 { 1.min(room).min(c.1) } else { room.min(c.1) };
                        *at(r, inv, n) = Some((s.0, s.1 + k, s.2, s.3));
                        inv.cursor = if c.1 > k { Some((c.0, c.1 - k, c.2, c.3)) } else { None };
                    } else if c.1 <= inventory::max_stack(c.0) {
                        *at(r, inv, n) = Some(c);
                        inv.cursor = Some(s);
                    }
                }
                _ => {}
            }
        }
        (1, Some(n)) if n != 2 && n != 3 => {
            let Some(it) = at(r, inv, n).take() else { return out };
            let left = if n <= 1 {
                inv.add(it)
            } else {
                // из рюкзака: инструмент — в ячейку инструмента, материал — в ячейку материала, иначе рюкзак ↔ хотбар
                let t = if accepts(0, it, reg) { Some(0) } else if accepts(1, it, reg) { Some(1) } else { None };
                match t {
                    Some(t) => {
                        let max = inventory::max_stack(it.0);
                        let slot = at(r, inv, t);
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
                    None if n + 4 >= inventory::HOTBAR => inv.add_into(it, &(9..inventory::HOTBAR).collect::<Vec<_>>()),
                    None => inv.add_into(it, &(inventory::HOTBAR..inventory::SLOTS).collect::<Vec<_>>()),
                }
            };
            if left > 0 {
                *at(r, inv, n) = Some((it.0, left, it.2, it.3));
            }
        }
        (2, Some(n)) if button <= 8 && n != 2 && n != 3 => {
            let h = inventory::HOTBAR + button as usize;
            if n >= 5 && n + 4 == h {
                return out;
            }
            if n == 4 {
                if inv.s[h].is_none() {
                    out.xp = take_result(r, inv, reg, Some(h));
                }
            } else {
                let (a, b) = (*at(r, inv, n), inv.s[h]);
                if b.map_or(true, |b| accepts(n, b, reg)) {
                    *at(r, inv, n) = b;
                    inv.s[h] = a;
                }
            }
        }
        (4, Some(n)) if n >= 5 && inv.cursor.is_none() => {
            if let Some(s) = *at(r, inv, n) {
                let k = if button == 1 { s.1 } else { 1 };
                *at(r, inv, n) = if s.1 > k { Some((s.0, s.1 - k, s.2, s.3)) } else { None };
                out.dropped.push((s.0, k, s.2, s.3));
            }
        }
        _ => {}
    }
    out
}

pub fn window_items(r: &Repair, inv: &Inv, reg: &Registry) -> Vec<u8> {
    let mut b = Buf::packet(0x30);
    b.u8(WIN).i16(41);
    for s in [r.cells[0], r.cells[1], None, None, preview(&r.cells, reg).map(|p| p.result)] {
        crate::survival::write_slot(&mut b, s);
    }
    for i in 9..inventory::SLOTS {
        crate::survival::write_slot(&mut b, inv.s[i]);
    }
    b.take()
}

impl crate::Conn {
    pub fn open_repair(&mut self) {
        self.close_table(true);
        self.send(Buf::packet(0x2D).u8(WIN).string("minecraft:hopper").string("{\"text\":\"Станция ремонта\"}").u8(5).take());
        self.repair = Some(Repair::default());
        self.repair_sync();
    }

    pub fn repair_sync(&mut self) {
        let Some(r) = self.repair.as_ref() else { return };
        let reg = items::get();
        let w = window_items(r, &self.inv, &reg);
        self.send(w);
        self.send(crate::survival::set_slot(-1, -1, self.inv.cursor));
    }

    pub fn repair_click(&mut self, slot: i16, button: u8, action: i16, mode: u8) {
        let Some(mut r) = self.repair.take() else { return };
        let reg = items::get();
        let out = click(&mut r, &mut self.inv, slot, button, mode, &reg);
        self.repair = Some(r);
        self.send(Buf::packet(0x32).u8(WIN).i16(action).bool(true).take());
        self.throw_items(out.dropped);
        if out.xp > 0 {
            self.sh.add_xp(self.eid, "engineering", out.xp);
        }
        self.inv_changed();
    }

    /// Закрыть станцию: инструмент, материал и курсор — в рюкзак (не влезло — на землю). server — закрыть и у клиента.
    pub fn close_repair(&mut self, server: bool) {
        let Some(r) = self.repair.take() else { return };
        if server {
            self.send(Buf::packet(0x2E).u8(WIN).take());
        }
        let mut back: Vec<Item> = r.cells.iter().flatten().copied().collect();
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
    use std::collections::HashMap;

    fn reg() -> Registry {
        let list = json!({"items": [
            {"key": "ing", "id": 5000, "name": "I", "kind": "material"},
            {"key": "junk", "id": 5001, "name": "J", "kind": "material"},
            {"key": "t", "id": 5100, "name": "T", "kind": "tool", "tool": "drill", "durability": 1000}]});
        let mut r = items::build(&list, &HashMap::new(), vec![]);
        let rj = json!({"repair": [{"id": "t", "tool": "t", "materials": [{"item": "ing", "n": 2}], "restore": 0.5}]});
        let mut e = vec![];
        r.recipes = crate::craft::build(&rj, &r, &mut e);
        assert!(e.is_empty(), "{e:?}");
        r
    }
    #[test]
    fn stubs_do_not_touch_armor() {
        let r = reg();
        let (mut st, mut inv) = setup();
        inv.s[6] = Some((298, 1, 0, 0));
        inv.s[7] = Some((300, 1, 0, 0));
        inv.s[8] = Some((301, 1, 0, 0));
        for n in [2i16, 3, 4] {
            for m in [0u8, 1] {
                click(&mut st, &mut inv, n, 0, m, &r);
            }
            click(&mut st, &mut inv, n, 0, 2, &r);
        }
        assert!(inv.cursor.is_none());
        assert!(inv.s[6].is_some() && inv.s[7].is_some() && inv.s[8].is_some());
    }

    fn setup() -> (Repair, Inv) {
        (Repair::default(), Inv::default())
    }

    #[test]
    fn preview_rules() {
        let r = reg();
        let x = items::pack(2, &[]);
        let p = preview(&[Some((5100, 1, 700, x)), Some((5000, 2, 0, 0))], &r).unwrap();
        assert_eq!(p.result, (5100, 1, 200, x), "чинит половину прочности, редкость x на месте");
        assert_eq!(p.cost, 2);
        let p = preview(&[Some((5100, 1, 300, 0)), Some((5000, 5, 0, 0))], &r).unwrap();
        assert_eq!(p.result.2, 0, "не уходит ниже нуля");
        assert!(preview(&[Some((5100, 1, 300, 0)), Some((5000, 1, 0, 0))], &r).is_none(), "мало материала");
        assert!(preview(&[Some((5100, 1, 300, 0)), Some((5001, 9, 0, 0))], &r).is_none(), "не тот материал");
        assert!(preview(&[Some((5100, 1, 0, 0)), Some((5000, 9, 0, 0))], &r).is_none(), "целый инструмент не чинится");
    }

    #[test]
    fn take_and_rules() {
        let r = reg();
        let (mut st, mut inv) = setup();
        // в ячейки идёт только своё
        inv.cursor = Some((5001, 3, 0, 0));
        click(&mut st, &mut inv, 1, 0, 0, &r);
        assert!(st.cells[1].is_none() && inv.cursor.is_some(), "чужой материал не лёг");
        inv.cursor = Some((5100, 1, 1000, 0));
        click(&mut st, &mut inv, 0, 0, 0, &r);
        inv.cursor = Some((5000, 5, 0, 0));
        click(&mut st, &mut inv, 1, 0, 0, &r);
        assert!(st.cells[0].is_some() && st.cells[1].is_some() && inv.cursor.is_none());
        // в результат и заглушки класть нельзя
        inv.cursor = Some((5000, 1, 0, 0));
        click(&mut st, &mut inv, 4, 0, 0, &r);
        click(&mut st, &mut inv, 2, 0, 0, &r);
        assert_eq!(inv.cursor, Some((5000, 1, 0, 0)));
        inv.cursor = None;
        // взять результат: broken (dmg 1000 = dmax) → 500, материал 5-2=3, опыт
        let o = click(&mut st, &mut inv, 4, 0, 0, &r);
        assert_eq!(inv.cursor, Some((5100, 1, 500, 0)));
        assert_eq!(st.cells[1], Some((5000, 3, 0, 0)));
        assert!(st.cells[0].is_none() && o.xp >= 5);
        // Q по результату даром не даёт
        assert!(click(&mut st, &mut inv, 4, 0, 4, &r).dropped.is_empty());
    }

    #[test]
    fn shift_result_and_inv_shift() {
        let r = reg();
        let (mut st, mut inv) = setup();
        inv.s[9] = Some((5100, 1, 800, 0));
        inv.s[10] = Some((5000, 4, 0, 0));
        click(&mut st, &mut inv, 5, 0, 1, &r); // ячейка 9 → инструмент
        click(&mut st, &mut inv, 6, 0, 1, &r); // ячейка 10 → материал
        assert!(st.cells[0].is_some() && st.cells[1] == Some((5000, 4, 0, 0)));
        let o = click(&mut st, &mut inv, 4, 0, 1, &r);
        assert!(o.xp > 0);
        assert_eq!(inv.s.iter().flatten().filter(|i| i.0 == 5100).map(|i| i.2).collect::<Vec<_>>(), vec![300]);
        assert_eq!(st.cells[1], Some((5000, 2, 0, 0)));
    }
}
