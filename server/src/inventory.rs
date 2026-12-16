//! Инвентарь игрока на сервере (выживание): 45 ячеек окна игрока 1.8 + предмет на курсоре.
//!   0 — результат крафта 2×2, 1–4 — сетка крафта, 5–8 — броня (шлем, нагрудник, поножи, ботинки),
//!   9–35 — рюкзак, 36–44 — хотбар.
//! Клики окна (0x0E) считаются здесь так же, как у игры; после каждого клика сервер шлёт окно целиком,
//! так что расхождение с предсказанием клиента сразу исправляется. В творческом режиме клиент сам кладёт
//! предметы (0x10) — их сервер просто записывает.
use serde_json::{json, Value};

/// (id, количество, урон/вариант, x). x == 0 — обычный предмет; у своих предметов с редкостью (5000..5999) —
/// упакованные редкость и свойства (items.rs, docs/ITEMS-V1.md §1, §3), урон — потраченная прочность.
pub type Item = (i16, u8, i16, u64);

/// Размер стопки своих предметов (5000..5999) из реестра — ставит сервер при запуске (у бота нет: 64).
pub static CUSTOM_STACK: std::sync::OnceLock<fn(i16) -> Option<u8>> = std::sync::OnceLock::new();

pub const SLOTS: usize = 45;
pub const HOTBAR: usize = 36;

/// Сколько помещается в стопку.
pub fn max_stack(id: i16) -> u8 {
    match id {
        323 | 332 | 344 | 368 | 325 => 16, // табличка, снежок, яйцо, жемчуг, пустое ведро
        _ if is_equipment(id) => 1,
        326 | 327 | 335 | 282 | 355 | 358 | 373 | 386 | 387 | 403 | 329 | 342 | 343 | 333 | 407 | 408 | 417..=419 => 1,
        2256..=2267 => 1,
        5100..=5199 => 1, // свои инструменты
        5000..=5999 => CUSTOM_STACK.get().and_then(|f| f(id)).unwrap_or(64).clamp(1, 64),
        6000..=6999 => modern_stack(id),
        _ => 64,
    }
}

/// Предметы свежей версии (loader/res/mc189_items.txt, make_modern_items.py): «id;имя;название;стопка;вкладка;в руке».
fn modern_stack(id: i16) -> u8 {
    static T: std::sync::OnceLock<std::collections::HashMap<i16, u8>> = std::sync::OnceLock::new();
    T.get_or_init(|| {
        include_str!("../../loader/res/mc189_items.txt")
            .lines()
            .filter_map(|l| {
                let p: Vec<&str> = l.split(';').collect();
                Some((p.first()?.parse().ok()?, p.get(3)?.parse::<u8>().ok()?.clamp(1, 64)))
            })
            .collect()
    })
    .get(&id)
    .copied()
    .unwrap_or(64)
}

/// Снаряжение (инструменты, оружие, броня) — при смерти остаётся у игрока; остальное — добыча, выпадает.
pub fn is_equipment(id: i16) -> bool {
    matches!(id, 256..=259 | 261 | 267..=279 | 283..=286 | 290..=294 | 298..=317 | 346 | 359 | 398 | 5100..=5199)
}

/// В какую ячейку брони (5..8) можно надеть предмет.
pub fn armor_slot(id: i16) -> Option<usize> {
    match id {
        298..=317 => Some(5 + ((id - 298) % 4) as usize),
        86 | 397 => Some(5), // тыква, голова — на голову
        _ => None,
    }
}

/// Закреплённый предмет лобби (locks.rs) — при смерти остаётся.
fn locked(it: Item) -> bool {
    it.3 >> 32 == crate::proto::LOCK_TAG && !(5000..=5999).contains(&it.0)
}

/// Складываются только при равных id, урона и x.
pub fn same(a: Item, b: Item) -> bool {
    a.0 == b.0 && a.2 == b.2 && a.3 == b.3
}

fn fits(slot: usize, it: Item) -> bool {
    match slot {
        0 => false, // результат крафта — только забирать
        5..=8 => armor_slot(it.0) == Some(slot),
        _ => true,
    }
}

/// Сколько можно положить в ячейку (с учётом брони — по одному).
fn limit(slot: usize, id: i16) -> u8 {
    if (5..=8).contains(&slot) {
        1
    } else {
        max_stack(id)
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct Inv {
    pub s: [Option<Item>; SLOTS],
    pub cursor: Option<Item>,
    /// Дополнительная рука хранится отдельно от 45 слотов протокола 1.8.9.
    pub offhand: Option<Item>,
    /// растягивание мышью (режим 5): кнопка (0 левая, 1 правая) и ячейки
    drag: Option<(u8, Vec<usize>)>,
}

impl Default for Inv {
    fn default() -> Self {
        Inv { s: [None; SLOTS], cursor: None, offhand: None, drag: None }
    }
}

/// Результат клика: что выпало из окна (выброшено) — сервер превратит в предметы на земле.
#[derive(Default, Debug)]
pub struct Click {
    pub dropped: Vec<Item>,
}

impl Inv {
    /// Обмен с выбранным слотом хотбара без потери свойств предметов.
    pub fn swap_offhand(&mut self, held: usize) -> bool {
        if held >= 9 { return false; }
        std::mem::swap(&mut self.s[HOTBAR + held], &mut self.offhand);
        true
    }

    /// Клик по отдельному слоту: только обычные кнопки и перенос в инвентарь.
    pub fn click_offhand(&mut self, button: u8, shift: bool) -> bool {
        if button > 1 { return false; }
        self.drag = None;
        if shift {
            if self.cursor.is_some() { return false; }
            if let Some(it) = self.offhand.take() {
                let left = self.add(it);
                if left > 0 { self.offhand = Some((it.0, left, it.2, it.3)); }
            }
            return true;
        }
        match (self.cursor, self.offhand) {
            (None, None) => {}
            (None, Some(s)) => {
                let n = if button == 1 { s.1 / 2 + s.1 % 2 } else { s.1 };
                self.cursor = Some((s.0, n, s.2, s.3));
                self.offhand = if s.1 > n { Some((s.0, s.1 - n, s.2, s.3)) } else { None };
            }
            (Some(c), None) => {
                let n = if button == 1 { 1 } else { c.1.min(max_stack(c.0)) };
                self.offhand = Some((c.0, n, c.2, c.3));
                self.cursor = if c.1 > n { Some((c.0, c.1 - n, c.2, c.3)) } else { None };
            }
            (Some(c), Some(s)) if same(c, s) => {
                let room = max_stack(s.0).saturating_sub(s.1);
                let n = if button == 1 { room.min(c.1).min(1) } else { room.min(c.1) };
                self.offhand = Some((s.0, s.1 + n, s.2, s.3));
                self.cursor = if c.1 > n { Some((c.0, c.1 - n, c.2, c.3)) } else { None };
            }
            (Some(c), Some(s)) if c.1 <= max_stack(c.0) => {
                self.offhand = Some(c);
                self.cursor = Some(s);
            }
            _ => {}
        }
        true
    }

    /// Цифра над слотом: обмен со слотом хотбара.
    pub fn offhand_hotbar(&mut self, slot: u8) -> bool {
        if slot > 8 || self.cursor.is_some() { return false; }
        self.drag = None;
        std::mem::swap(&mut self.offhand, &mut self.s[HOTBAR + slot as usize]);
        true
    }

    /// Q или Ctrl+Q над слотом; полученный предмет выбрасывает вызывающий код.
    pub fn offhand_drop(&mut self, all: bool) -> Option<Item> {
        if self.cursor.is_some() { return None; }
        self.drag = None;
        let it = self.offhand?;
        let n = if all { it.1 } else { 1 };
        self.offhand = if n == it.1 { None } else { Some((it.0, it.1 - n, it.2, it.3)) };
        Some((it.0, n, it.2, it.3))
    }

    pub fn held(&self, h: usize) -> Option<Item> {
        self.s[HOTBAR + h]
    }

    /// Убрать n штук из ячейки (сколько есть).
    pub fn take(&mut self, slot: usize, n: u8) -> Option<Item> {
        let it = self.s[slot]?;
        let k = n.min(it.1);
        self.s[slot] = if it.1 > k { Some((it.0, it.1 - k, it.2, it.3)) } else { None };
        Some((it.0, k, it.2, it.3))
    }

    /// Положить в рюкзак/хотбар (сначала в такие же стопки, потом в пустые; хотбар первым, как у игры).
    /// Возвращает, сколько не влезло.
    pub fn add(&mut self, it: Item) -> u8 {
        let order: Vec<usize> = (HOTBAR..SLOTS).chain(9..HOTBAR).collect();
        self.add_into(it, &order)
    }

    pub fn add_into(&mut self, it: Item, order: &[usize]) -> u8 {
        let mut left = it.1;
        let max = max_stack(it.0);
        for &i in order {
            if left == 0 {
                break;
            }
            if let Some(s) = self.s[i] {
                if same(s, it) && s.1 < max {
                    let k = left.min(max - s.1);
                    self.s[i] = Some((s.0, s.1 + k, s.2, s.3));
                    left -= k;
                }
            }
        }
        for &i in order {
            if left == 0 {
                break;
            }
            if self.s[i].is_none() && fits(i, it) {
                let k = left.min(limit(i, it.0));
                self.s[i] = Some((it.0, k, it.2, it.3));
                left -= k;
            }
        }
        left
    }

    /// Клик в окне игрока. Err — клик бессмысленный (ячейка вне окна и т.п.): сервер просто пришлёт окно заново.
    pub fn click(&mut self, slot: i16, button: u8, mode: u8) -> Result<Click, &'static str> {
        let mut out = Click::default();
        let si = if (0..SLOTS as i16).contains(&slot) { Some(slot as usize) } else { None };
        if si.is_none() && slot != -999 {
            return Err("ячейка вне окна");
        }
        if mode != 5 {
            self.drag = None;
        }
        match mode {
            0 => {
                let Some(i) = si else {
                    // клик мимо окна: выбросить с курсора всё (левой) или одну (правой)
                    if let Some(c) = self.cursor {
                        let k = if button == 1 { 1 } else { c.1 };
                        out.dropped.push((c.0, k, c.2, c.3));
                        self.cursor = if c.1 > k { Some((c.0, c.1 - k, c.2, c.3)) } else { None };
                    }
                    return Ok(out);
                };
                if i == 0 {
                    return Ok(out); // рецептов пока нет — результат всегда пуст
                }
                match (self.cursor, self.s[i]) {
                    (None, None) => {}
                    (None, Some(s)) => {
                        let k = if button == 1 { (s.1 + 1) / 2 } else { s.1 };
                        self.cursor = self.take(i, k);
                    }
                    (Some(c), None) => {
                        if !fits(i, c) {
                            return Ok(out);
                        }
                        let k = if button == 1 { 1 } else { c.1.min(limit(i, c.0)) };
                        self.s[i] = Some((c.0, k, c.2, c.3));
                        self.cursor = if c.1 > k { Some((c.0, c.1 - k, c.2, c.3)) } else { None };
                    }
                    (Some(c), Some(s)) => {
                        if same(c, s) {
                            let room = limit(i, s.0).saturating_sub(s.1);
                            let k = if button == 1 { 1.min(room).min(c.1) } else { room.min(c.1) };
                            self.s[i] = Some((s.0, s.1 + k, s.2, s.3));
                            self.cursor = if c.1 > k { Some((c.0, c.1 - k, c.2, c.3)) } else { None };
                        } else if fits(i, c) && c.1 <= limit(i, c.0) {
                            self.s[i] = Some(c);
                            self.cursor = Some(s);
                        }
                    }
                }
            }
            1 => {
                // Shift+клик: перенос между частями окна
                let Some(i) = si else { return Ok(out) };
                let Some(it) = self.s[i] else { return Ok(out) };
                if i == 0 {
                    return Ok(out);
                }
                self.s[i] = None;
                let mut rest = it;
                // броня из рюкзака/хотбара — сразу на себя, если ячейка свободна
                if (9..SLOTS).contains(&i) {
                    if let Some(a) = armor_slot(it.0) {
                        if self.s[a].is_none() {
                            self.s[a] = Some((it.0, 1, it.2, it.3));
                            rest.1 -= 1;
                        }
                    }
                }
                if rest.1 > 0 {
                    let order: Vec<usize> = if (HOTBAR..SLOTS).contains(&i) {
                        (9..HOTBAR).collect()
                    } else if (9..HOTBAR).contains(&i) {
                        (HOTBAR..SLOTS).collect()
                    } else {
                        (9..SLOTS).collect()
                    };
                    let left = self.add_into(rest, &order);
                    if left > 0 {
                        self.s[i] = Some((it.0, left, it.2, it.3));
                    }
                }
            }
            2 => {
                // цифра 1–9: обмен с ячейкой хотбара
                let Some(i) = si else { return Ok(out) };
                if button > 8 || i == 0 {
                    return Ok(out);
                }
                let h = HOTBAR + button as usize;
                let (a, b) = (self.s[i], self.s[h]);
                if b.is_some_and(|b| !fits(i, b)) {
                    return Ok(out);
                }
                self.s[i] = b;
                self.s[h] = a;
            }
            3 => {} // средняя кнопка — только в творческом
            4 => {
                // Q над ячейкой: выбросить одну (0) или всю стопку (1); мимо окна с пустым курсором — ничего
                let Some(i) = si else { return Ok(out) };
                if self.cursor.is_some() {
                    return Ok(out);
                }
                let n = if button == 1 { 64 } else { 1 };
                if let Some(t) = self.take(i, n) {
                    out.dropped.push(t);
                }
            }
            5 => {
                // растягивание: 0/4 начало (левая/правая), 1/5 + ячейка, 2/6 конец
                match button {
                    0 | 4 => self.drag = Some((button / 4, Vec::new())),
                    1 | 5 => {
                        if let (Some((b, v)), Some(i)) = (&mut self.drag, si) {
                            if *b == button / 4 && !v.contains(&i) && i != 0 {
                                v.push(i);
                            }
                        }
                    }
                    2 | 6 => {
                        let Some((b, v)) = self.drag.take() else { return Ok(out) };
                        let Some(c) = self.cursor else { return Ok(out) };
                        let v: Vec<usize> = v.into_iter().filter(|&i| fits(i, c) && self.s[i].map_or(true, |s| same(s, c))).collect();
                        if v.is_empty() {
                            return Ok(out);
                        }
                        let per = if b == 1 { 1 } else { (c.1 as usize / v.len()).max(1) as u8 };
                        let mut left = c.1;
                        for i in v {
                            if left == 0 {
                                break;
                            }
                            let have = self.s[i].map_or(0, |s| s.1);
                            let k = per.min(left).min(limit(i, c.0).saturating_sub(have));
                            if k > 0 {
                                self.s[i] = Some((c.0, have + k, c.2, c.3));
                                left -= k;
                            }
                        }
                        self.cursor = if left > 0 { Some((c.0, left, c.2, c.3)) } else { None };
                    }
                    _ => return Err("неизвестная кнопка растягивания"),
                }
            }
            6 => {
                // двойной клик: собрать такие же на курсор
                let Some(c) = self.cursor else { return Ok(out) };
                let max = max_stack(c.0);
                let mut have = c.1;
                for i in (1..SLOTS).filter(|&i| !(5..=8).contains(&i)) {
                    if have >= max {
                        break;
                    }
                    if let Some(s) = self.s[i] {
                        if same(s, c) {
                            let k = (max - have).min(s.1);
                            self.take(i, k);
                            have += k;
                        }
                    }
                }
                self.cursor = Some((c.0, have, c.2, c.3));
            }
            _ => return Err("неизвестный режим клика"),
        }
        Ok(out)
    }

    /// Закрыли окно: курсор и сетка крафта — обратно в рюкзак; что не влезло — выбросить.
    pub fn close(&mut self) -> Vec<Item> {
        self.drag = None;
        let mut back: Vec<Item> = self.cursor.take().into_iter().collect();
        for i in 1..=4 {
            if let Some(it) = self.s[i].take() {
                back.push(it);
            }
        }
        let mut dropped = Vec::new();
        for it in back {
            let left = self.add(it);
            if left > 0 {
                dropped.push((it.0, left, it.2, it.3));
            }
        }
        dropped
    }

    /// Смерть: добыча (всё, кроме снаряжения) уходит из инвентаря — её выбросят на месте смерти.
    pub fn death_loot(&mut self) -> Vec<Item> {
        let mut out: Vec<Item> = self.cursor.take().into_iter().collect();
        for i in 1..SLOTS {
            if (5..=8).contains(&i) {
                continue; // надетая броня остаётся
            }
            if let Some(it) = self.s[i] {
                if !is_equipment(it.0) && !locked(it) {
                    out.push(it);
                    self.s[i] = None;
                }
            }
        }
        if self.offhand.is_some_and(|it| !is_equipment(it.0) && !locked(it)) {
            out.extend(self.offhand.take());
        }
        out
    }

    pub fn to_json(&self) -> Value {
        let mut v: Vec<Value> = self
            .s
            .iter()
            .enumerate()
            .filter_map(|(i, s)| s.map(|(id, n, d, x)| if x == 0 { json!([i, id, n, d]) } else { json!([i, id, n, d, x.to_string()]) }))
            .collect();
        if let Some((id, n, d, x)) = self.offhand {
            v.push(if x == 0 { json!([45, id, n, d]) } else { json!([45, id, n, d, x.to_string()]) });
        }
        Value::Array(v)
    }

    pub fn from_json(v: &Value) -> Inv {
        let mut inv = Inv::default();
        for e in v.as_array().into_iter().flatten() {
            let (Some(i), Some(id), Some(n), Some(d)) = (e[0].as_u64(), e[1].as_i64(), e[2].as_u64(), e[3].as_i64()) else { continue };
            // x — строкой (u64 в десятичном виде, JSON не теряет точность); нет поля — 0 (старые профили)
            let x = e.get(4).and_then(|v| v.as_str().and_then(|s| s.parse::<u64>().ok()).or_else(|| v.as_u64())).unwrap_or(0);
            if (i as usize) < SLOTS && id > 0 && n > 0 {
                inv.s[i as usize] = Some((id as i16, n.min(64) as u8, d as i16, x));
            } else if i == 45 && id > 0 && n > 0 {
                inv.offhand = Some((id as i16, n.min(64) as u8, d as i16, x));
            }
        }
        inv
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const STONE: Item = (1, 64, 0, 0);

    #[test]
    fn offhand_swap_save_and_death() {
        let mut v = Inv::default();
        let custom = (5100, 1, 19, u64::MAX);
        v.s[36] = Some(custom);
        v.offhand = Some((1, 12, 0, 0));
        assert!(!v.swap_offhand(9));
        assert!(v.swap_offhand(0));
        assert_eq!(v.offhand, Some(custom));
        assert_eq!(v.s[36], Some((1, 12, 0, 0)));
        let loaded = Inv::from_json(&v.to_json());
        assert_eq!(loaded.offhand, v.offhand);
        assert_eq!(loaded.s, v.s);
        assert_eq!(v.death_loot(), vec![(1, 12, 0, 0)]);
        assert_eq!(v.offhand, Some(custom));
        v.offhand = Some((4, 3, 0, 0));
        assert_eq!(v.death_loot(), vec![(4, 3, 0, 0)]);
        assert_eq!(v.offhand, None);
        assert_eq!(Inv::from_json(&json!([[36, 1, 1, 0]])).offhand, None);
    }

    #[test]
    fn offhand_cursor_split_stack_and_shift() {
        let mut v = Inv::default();
        let x = u64::MAX;
        v.offhand = Some((5000, 7, 3, x));
        assert!(v.click_offhand(1, false));
        assert_eq!(v.cursor, Some((5000, 4, 3, x)));
        assert_eq!(v.offhand, Some((5000, 3, 3, x)));
        assert!(v.click_offhand(1, false));
        assert_eq!(v.cursor, Some((5000, 3, 3, x)));
        assert_eq!(v.offhand, Some((5000, 4, 3, x)));
        assert!(!v.click_offhand(2, false));
        assert!(!v.click_offhand(0, true));
        v.cursor = Some((4, 1, 0, 0));
        v.click_offhand(0, false);
        assert_eq!(v.offhand, Some((4, 1, 0, 0)));
        assert_eq!(v.cursor, Some((5000, 4, 3, x)));
        v.cursor = None;
        v.click_offhand(0, true);
        assert_eq!(v.offhand, None);
        assert_eq!(v.s[HOTBAR], Some((4, 1, 0, 0)));
        v.offhand = Some((1, 64, 0, 0));
        v.s[9..].fill(Some((3, 64, 0, 0)));
        v.click_offhand(0, true);
        assert_eq!(v.offhand, Some((1, 64, 0, 0)));
    }

    #[test]
    fn offhand_hotbar_and_drops_preserve_items() {
        let mut v = Inv::default();
        v.offhand = Some((5000, 7, 3, u64::MAX));
        v.s[HOTBAR + 8] = Some((4, 1, 0, 0));
        assert!(!v.offhand_hotbar(9));
        assert!(v.offhand_hotbar(8));
        assert_eq!(v.offhand, Some((4, 1, 0, 0)));
        assert_eq!(v.s[HOTBAR + 8], Some((5000, 7, 3, u64::MAX)));
        v.offhand_hotbar(8);
        assert_eq!(v.offhand_drop(false), Some((5000, 1, 3, u64::MAX)));
        assert_eq!(v.offhand, Some((5000, 6, 3, u64::MAX)));
        v.cursor = Some((1, 1, 0, 0));
        assert_eq!(v.offhand_drop(true), None);
        assert!(!v.offhand_hotbar(0));
        v.cursor = None;
        assert_eq!(v.offhand_drop(true), Some((5000, 6, 3, u64::MAX)));
        assert_eq!(v.offhand_drop(false), None);
    }

    #[test]
    fn add_stacks_hotbar_first() {
        let mut v = Inv::default();
        assert_eq!(v.add((4, 70, 0, 0)), 0);
        assert_eq!(v.s[36], Some((4, 64, 0, 0)));
        assert_eq!(v.s[37], Some((4, 6, 0, 0)));
        assert_eq!(v.add((4, 10, 0, 0)), 0);
        assert_eq!(v.s[37], Some((4, 16, 0, 0)));
        assert_eq!(v.add((276, 3, 0, 0)), 0); // мечи по одному
        assert_eq!(v.s[38..41].iter().filter(|s| s.is_some()).count(), 3);
    }

    #[test]
    fn left_right_clicks() {
        let mut v = Inv::default();
        v.s[36] = Some(STONE);
        v.click(36, 1, 0).unwrap(); // правой — половина
        assert_eq!(v.cursor, Some((1, 32, 0, 0)));
        assert_eq!(v.s[36], Some((1, 32, 0, 0)));
        v.click(9, 1, 0).unwrap(); // правой в пустую — одну
        assert_eq!(v.s[9], Some((1, 1, 0, 0)));
        v.click(9, 0, 0).unwrap(); // левой в такую же — всё
        assert_eq!(v.s[9], Some((1, 32, 0, 0)));
        assert_eq!(v.cursor, None);
        v.s[10] = Some((3, 5, 0, 0));
        v.click(9, 0, 0).unwrap();
        v.click(10, 0, 0).unwrap(); // разные — обмен
        assert_eq!(v.s[10], Some((1, 32, 0, 0)));
        assert_eq!(v.cursor, Some((3, 5, 0, 0)));
        let c = v.click(-999, 0, 0).unwrap(); // мимо окна — выбросить
        assert_eq!(c.dropped, vec![(3, 5, 0, 0)]);
        assert_eq!(v.cursor, None);
    }

    #[test]
    fn armor_only_in_its_slot() {
        let mut v = Inv::default();
        v.s[9] = Some((310, 1, 0, 0)); // алмазный шлем
        v.click(9, 0, 0).unwrap();
        v.click(6, 0, 0).unwrap(); // нагрудник — нельзя
        assert_eq!(v.s[6], None);
        v.click(5, 0, 0).unwrap();
        assert_eq!(v.s[5], Some((310, 1, 0, 0)));
        v.s[20] = Some((311, 1, 0, 0));
        v.click(20, 0, 1).unwrap(); // Shift — сразу на себя
        assert_eq!(v.s[6], Some((311, 1, 0, 0)));
    }

    #[test]
    fn shift_number_drop_drag_double() {
        let mut v = Inv::default();
        v.s[36] = Some(STONE);
        v.click(36, 0, 1).unwrap();
        assert_eq!(v.s[9], Some(STONE));
        v.click(9, 3, 2).unwrap(); // цифра 4
        assert_eq!(v.s[39], Some(STONE));
        let c = v.click(39, 0, 4).unwrap();
        assert_eq!(c.dropped, vec![(1, 1, 0, 0)]);
        assert_eq!(v.s[39], Some((1, 63, 0, 0)));
        v.click(39, 0, 0).unwrap(); // на курсор 63
        v.click(-999, 0, 5).unwrap();
        for s in [9, 10, 11] {
            v.click(s, 1, 5).unwrap();
        }
        v.click(-999, 2, 5).unwrap();
        assert_eq!((v.s[9], v.s[10], v.s[11], v.cursor), (Some((1, 21, 0, 0)), Some((1, 21, 0, 0)), Some((1, 21, 0, 0)), None));
        v.click(9, 0, 0).unwrap();
        v.click(9, 0, 6).unwrap(); // двойной — собрать
        assert_eq!(v.cursor, Some((1, 63, 0, 0)));
    }

    #[test]
    fn death_keeps_equipment() {
        let mut v = Inv::default();
        v.s[36] = Some((278, 1, 5, 0)); // алмазная кирка
        v.s[9] = Some((4, 30, 0, 0));
        v.s[6] = Some((311, 1, 0, 0));
        let loot = v.death_loot();
        assert_eq!(loot, vec![(4, 30, 0, 0)]);
        assert!(v.s[36].is_some() && v.s[6].is_some());
        let j = v.to_json();
        assert_eq!(Inv::from_json(&j).s, v.s);
    }

    #[test]
    fn x_in_profile_and_stacks() {
        // старый профиль без x — читается, x = 0
        let old: Value = serde_json::from_str("[[36, 4, 10, 0], [9, 278, 1, 7]]").unwrap();
        let v = Inv::from_json(&old);
        assert_eq!(v.s[36], Some((4, 10, 0, 0)));
        assert_eq!(v.s[9], Some((278, 1, 7, 0)));
        // x — строкой, без потери точности
        let mut v = Inv::default();
        let big = (1u64 << 63) | 0x1234_5678_9ABC;
        v.s[36] = Some((5100, 1, 3, big));
        v.s[37] = Some((5000, 5, 0, 0));
        let j = v.to_json();
        assert_eq!(j[0][4], Value::String(big.to_string()));
        assert_eq!(j[1].as_array().unwrap().len(), 4);
        assert_eq!(Inv::from_json(&j).s, v.s);
        // разные x не складываются
        let mut v = Inv::default();
        v.add((5000, 1, 0, 1));
        v.add((5000, 1, 0, 2));
        assert!(v.s[36].is_some() && v.s[37].is_some());
        v.add((5000, 1, 0, 1));
        assert_eq!(v.s[36], Some((5000, 2, 0, 1)));
        // инструменты — по одному, остаются при смерти
        assert_eq!(max_stack(5100), 1);
        assert!(is_equipment(5101));
    }
}
