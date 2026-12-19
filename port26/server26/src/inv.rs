//! Инвентарь игрока на сервере для модулей (get_slot / set_slot / lock_items, module-api ABI 2 и 10).
//! Ячейки — как окно игрока 1.8.9 и 26.x: 0 результат, 1–4 крафт, 5–8 броня, 9–35 рюкзак, 36–44 хотбар, 45 вторая рука.
//! Хранится и предмет 26.x (что видит клиент), и его номер 1.8.9 (что видят модули) — перевод по items26.json.

use std::{collections::HashMap, sync::Mutex};

use azalea_inventory::ItemStack;
use azalea_protocol::packets::{
    Packet,
    game::{ClientboundGamePacket, c_container_set_slot::ClientboundContainerSetSlot},
};

pub const SLOTS: usize = 46;
pub const HOTBAR: usize = 36;
/// вторая рука: ячейка окна 26 и элемент 45 профиля (как ветка второй руки 1.8.9, docs/OFFHAND-WIP.md)
pub const OFFHAND: usize = 45;

#[derive(Clone)]
pub struct Inv {
    pub stacks: Vec<ItemStack>,
    /// номер, количество, урон 1.8.9 (как Item у module-api); None — пусто
    pub old: Vec<Option<(i16, u8, i16)>>,
    /// закреплённые ячейки лобби (lock_items)
    pub locked: Vec<usize>,
    /// головы с картинкой: ячейка → хэш текстуры (head_at)
    pub heads: HashMap<usize, String>,
    /// последний взятый кликом свой предмет 5000–5999 (компоненты не приходят в клике — только вид)
    pub carried: Option<ItemStack>,
}

impl Default for Inv {
    fn default() -> Self {
        Inv { stacks: vec![ItemStack::Empty; SLOTS], old: vec![None; SLOTS], locked: Vec::new(), heads: HashMap::new(), carried: None }
    }
}

#[derive(Default)]
pub struct Invs(Mutex<HashMap<i32, Inv>>);

fn set_packet(slot: usize, st: &ItemStack) -> ClientboundGamePacket {
    ClientboundContainerSetSlot { container_id: 0, state_id: 0, slot: slot as u16, item_stack: st.clone() }.into_variant()
}

impl Invs {
    pub fn join(&self, p: i32) {
        self.0.lock().unwrap().insert(p, Inv::default());
    }
    pub fn quit(&self, p: i32) {
        self.0.lock().unwrap().remove(&p);
    }
    pub fn get(&self, p: i32, slot: usize) -> Option<Option<(i16, u8, i16)>> {
        self.0.lock().unwrap().get(&p).and_then(|i| i.old.get(slot).copied())
    }
    pub fn stack(&self, p: i32, slot: usize) -> ItemStack {
        self.0.lock().unwrap().get(&p).and_then(|i| i.stacks.get(slot).cloned()).unwrap_or(ItemStack::Empty)
    }
    /// Модуль кладёт предмет (номера 1.8.9). `expect` — что должно лежать (номер 1.8.9, −1 пусто; i32::MIN — не проверять).
    pub fn set_old(&self, p: i32, slot: usize, expect: i32, it: Option<(i16, u8, i16)>) -> Option<ClientboundGamePacket> {
        let mut m = self.0.lock().unwrap();
        let inv = m.get_mut(&p)?;
        let cur = inv.old.get(slot)?.map_or(-1, |i| i.0 as i32);
        if expect != i32::MIN && cur != expect {
            return None;
        }
        let st = it.and_then(|(id, c, d)| crate::legacy::item(id as i32, d as i32, c as i32)).unwrap_or(ItemStack::Empty);
        inv.old[slot] = it.filter(|_| !st.is_empty());
        inv.stacks[slot] = st.clone();
        Some(set_packet(slot, &st))
    }
    /// Клиент сам положил предмет (творческий режим).
    pub fn set_from_client(&self, p: i32, slot: usize, st: ItemStack) {
        let mut m = self.0.lock().unwrap();
        let Some(inv) = m.get_mut(&p) else { return };
        if slot >= SLOTS {
            return;
        }
        inv.old[slot] = st.as_present().and_then(|d| {
            if let Some((id, dmg, _)) = crate::items::old_of(&st) {
                return Some((id, d.count.clamp(0, 127) as u8, dmg));
            }
            let (id, dmg) = crate::legacy::old_item(&d.kind.to_string())?;
            Some((id, d.count.clamp(0, 127) as u8, dmg))
        });
        inv.stacks[slot] = st;
    }
    /// Закреплённые предметы лобби: описание `[{"slot":0..8,"id","damage","name","lore","glow","head"}]` (как locks.rs 1.8.9).
    pub fn lock(&self, p: i32, spec: &str) -> Result<Vec<ClientboundGamePacket>, String> {
        let v: serde_json::Value = serde_json::from_str(spec).map_err(|e| format!("JSON: {e}"))?;
        let mut m = self.0.lock().unwrap();
        let inv = m.get_mut(&p).ok_or("нет игрока")?;
        let mut out = Vec::new();
        // прежние закреплённые — убрать
        for s in std::mem::take(&mut inv.locked) {
            inv.stacks[s] = ItemStack::Empty;
            inv.old[s] = None;
            out.push(set_packet(s, &ItemStack::Empty));
        }
        for e in v.as_array().ok_or("нужен список")? {
            let (slot, st) = crate::menus::slot_item(e).ok_or("предмет: id/head")?;
            if slot >= 9 {
                return Err("slot: 0…8".into());
            }
            let s = HOTBAR + slot;
            let id = e.get("id").and_then(|x| x.as_i64()).unwrap_or(397) as i16;
            let dmg = e.get("damage").and_then(|x| x.as_i64()).unwrap_or(if e.get("head").is_some() { 3 } else { 0 }) as i16;
            inv.old[s] = Some((id, 1, dmg));
            inv.stacks[s] = st.clone();
            inv.locked.push(s);
            out.push(set_packet(s, &st));
        }
        Ok(out)
    }
    /// Голову с картинкой — в первую свободную ячейку хотбара, потом рюкзака.
    pub fn give_head(&self, p: i32, spec: &serde_json::Value, hash: &str) -> Option<ClientboundGamePacket> {
        let (_, st) = crate::menus::slot_item(spec)?;
        let mut m = self.0.lock().unwrap();
        let inv = m.get_mut(&p)?;
        let slot = (HOTBAR..HOTBAR + 9).chain(9..HOTBAR).find(|&s| inv.old[s].is_none())?;
        let count = spec.get("count").and_then(|c| c.as_u64()).unwrap_or(1) as u8;
        inv.old[slot] = Some((397, count, 3));
        inv.stacks[slot] = st.clone();
        inv.heads.insert(slot, hash.to_ascii_lowercase());
        Some(set_packet(slot, &st))
    }
    pub fn head_at(&self, p: i32, slot: usize) -> Option<String> {
        self.0.lock().unwrap().get(&p).and_then(|i| i.heads.get(&slot).cloned())
    }
    /// Подобрать (номера 1.8.9): сначала доложить в такие же стопки, потом в пустые; хотбар, затем рюкзак (как 1.8.9).
    /// Возвращает, сколько не влезло, и пакеты ячеек.
    pub fn add(&self, p: i32, it: (i16, u8, i16)) -> (u8, Vec<ClientboundGamePacket>) {
        let mut m = self.0.lock().unwrap();
        let Some(inv) = m.get_mut(&p) else { return (it.1, Vec::new()) };
        let max = max_stack(it.0);
        let order: Vec<usize> = (HOTBAR..HOTBAR + 9).chain(9..HOTBAR).collect();
        let mut left = it.1;
        let mut touched = Vec::new();
        for &i in &order {
            if left == 0 {
                break;
            }
            if let Some(s) = inv.old[i].filter(|s| s.0 == it.0 && s.2 == it.2 && s.1 < max) {
                let k = left.min(max - s.1);
                inv.old[i] = Some((s.0, s.1 + k, s.2));
                left -= k;
                touched.push(i);
            }
        }
        for &i in &order {
            if left == 0 {
                break;
            }
            if inv.old[i].is_none() && !inv.locked.contains(&i) {
                let k = left.min(max);
                inv.old[i] = Some((it.0, k, it.2));
                left -= k;
                touched.push(i);
            }
        }
        let mut out = Vec::new();
        for i in touched {
            let st = inv.old[i].and_then(|(id, c, d)| crate::legacy::item(id as i32, d as i32, c as i32)).unwrap_or(ItemStack::Empty);
            inv.stacks[i] = st.clone();
            out.push(set_packet(i, &st));
        }
        (left, out)
    }
    /// Свой предмет 5000–5999 с x (редкость инструмента, items.rs): как add, но в ячейку кладётся именно он.
    pub fn add_custom(&self, p: i32, it: crate::items::Item) -> (u8, Vec<ClientboundGamePacket>) {
        if it.3 == 0 {
            return self.add(p, (it.0, it.1, it.2));
        }
        let mut m = self.0.lock().unwrap();
        let Some(inv) = m.get_mut(&p) else { return (it.1, Vec::new()) };
        let Some(i) = (HOTBAR..HOTBAR + 9).chain(9..HOTBAR).find(|&i| inv.old[i].is_none() && !inv.locked.contains(&i)) else { return (it.1, Vec::new()) };
        let Some(st) = crate::items::stack(it) else { return (it.1, Vec::new()) };
        inv.old[i] = Some((it.0, it.1, it.2));
        inv.stacks[i] = st.clone();
        (0, vec![set_packet(i, &st)])
    }
    /// Свои предметы — заново по реестру (новые имена, описания; x сохраняется): всё окно, если что-то есть.
    pub fn restack(&self, p: i32) -> Option<ClientboundGamePacket> {
        let mut m = self.0.lock().unwrap();
        let inv = m.get_mut(&p)?;
        let mut any = false;
        for i in 0..SLOTS {
            if let Some((id, dmg, x)) = crate::items::old_of(&inv.stacks[i]) {
                let n = inv.stacks[i].as_present().map_or(1, |d| d.count) as u8;
                if let Some(st) = crate::items::stack((id, n, dmg, x)) {
                    inv.stacks[i] = st;
                    any = true;
                }
            }
        }
        drop(m);
        if any { self.content(p) } else { None }
    }
    /// Смерть: что выпадает (броня 5–8, снаряжение и закреплённое остаются — как death_loot 1.8.9) + пакеты ячеек.
    pub fn death_loot(&self, p: i32) -> (Vec<(i16, u8, i16)>, Vec<ClientboundGamePacket>) {
        let mut m = self.0.lock().unwrap();
        let Some(inv) = m.get_mut(&p) else { return (Vec::new(), Vec::new()) };
        let (mut loot, mut out) = (Vec::new(), Vec::new());
        for i in 1..SLOTS {
            if (5..=8).contains(&i) || inv.locked.contains(&i) {
                continue;
            }
            if let Some(it) = inv.old[i].filter(|it| !is_equipment(it.0)) {
                loot.push(it);
                inv.old[i] = None;
                inv.stacks[i] = ItemStack::Empty;
                out.push(set_packet(i, &ItemStack::Empty));
            }
        }
        (loot, out)
    }
    /// Клик в окне инвентаря (выживание): клиент сообщает итог ячейки — предмет и количество (компоненты — только хэшем).
    /// Тот же предмет — меняем только количество (сохраняя имя/описание); другой — новый по таблице. Закреплённые ячейки
    /// трогать нельзя: false — откатить у клиента.
    pub fn set_from_click(&self, p: i32, slot: usize, kind: Option<(String, i32)>) -> bool {
        let mut m = self.0.lock().unwrap();
        let Some(inv) = m.get_mut(&p) else { return false };
        if slot >= SLOTS || inv.locked.contains(&slot) {
            return false;
        }
        if crate::items::old_of(&inv.stacks[slot]).is_some() {
            inv.carried = Some(inv.stacks[slot].clone()); // взяли свой предмет — помнить, куда положат
        }
        match kind {
            None => {
                inv.stacks[slot] = ItemStack::Empty;
                inv.old[slot] = None;
            }
            Some((name, count)) => {
                let count = count.clamp(1, 99);
                let same = inv.stacks[slot].as_present().is_some_and(|d| d.kind.to_string() == name);
                if same {
                    if let ItemStack::Present(d) = &mut inv.stacks[slot] {
                        d.count = count;
                    }
                    if let Some(o) = &mut inv.old[slot] {
                        o.1 = count as u8;
                    }
                } else if let Some(src) = (name == crate::items::BASE).then(|| inv.carried.clone().or_else(|| inv.stacks.iter().find(|s| crate::items::old_of(s).is_some()).cloned())).flatten() {
                    // свой предмет (бумага + компоненты): клик сообщает только вид — берём тот, что несли или лежит рядом
                    let (id, dmg, _) = crate::items::old_of(&src).unwrap();
                    let mut st = src;
                    if let ItemStack::Present(d) = &mut st {
                        d.count = count;
                    }
                    inv.old[slot] = Some((id, count as u8, dmg));
                    inv.stacks[slot] = st;
                } else {
                    let (id, dmg) = crate::legacy::old_item(&name).unwrap_or((1, 0));
                    inv.old[slot] = Some((id, count as u8, dmg));
                    inv.stacks[slot] = crate::legacy::item(id as i32, dmg as i32, count).unwrap_or(ItemStack::Empty);
                }
            }
        }
        true
    }
    /// Всё окно игрока — откатить клиента к тому, что знает сервер.
    pub fn content(&self, p: i32) -> Option<ClientboundGamePacket> {
        let m = self.0.lock().unwrap();
        let inv = m.get(&p)?;
        Some(
            azalea_protocol::packets::game::c_container_set_content::ClientboundContainerSetContent {
                container_id: 0,
                state_id: 0,
                items: inv.stacks.clone(),
                carried_item: ItemStack::Empty,
            }
            .into_variant(),
        )
    }
    /// Забрать из ячейки n штук (установка блока, выброс): что забрали и пакет ячейки.
    pub fn take(&self, p: i32, slot: usize, n: u8) -> Option<((i16, u8, i16), ClientboundGamePacket)> {
        let mut m = self.0.lock().unwrap();
        let inv = m.get_mut(&p)?;
        if inv.locked.contains(&slot) {
            return None;
        }
        let it = inv.old.get(slot).copied().flatten()?;
        let k = n.min(it.1);
        let left = it.1 - k;
        inv.old[slot] = (left > 0).then_some((it.0, left, it.2));
        if let ItemStack::Present(d) = &mut inv.stacks[slot] {
            d.count = left as i32;
        }
        if left == 0 {
            inv.stacks[slot] = ItemStack::Empty;
        }
        Some(((it.0, k, it.2), set_packet(slot, &inv.stacks[slot])))
    }
    /// Все 46 ячеек игрока (для окна сундука).
    pub fn all_stacks(&self, p: i32) -> Vec<ItemStack> {
        self.0.lock().unwrap().get(&p).map(|i| i.stacks.clone()).unwrap_or_else(|| vec![ItemStack::Empty; SLOTS])
    }
    /// F (PlayerAction SwapItemWithOffhand): ячейка хотбара `held` ↔ вторая рука (45), предметы целиком, как
    /// swap_offhand 1.8.9 и ванильный 26. Закреплённые предметы лобби не уезжают: None — отказ (переслать окно).
    pub fn swap_offhand(&self, p: i32, held: usize) -> Option<Vec<ClientboundGamePacket>> {
        let mut m = self.0.lock().unwrap();
        let inv = m.get_mut(&p)?;
        let s = HOTBAR + held;
        if held >= 9 || inv.locked.contains(&s) || inv.locked.contains(&OFFHAND) {
            return None;
        }
        inv.stacks.swap(s, OFFHAND);
        inv.old.swap(s, OFFHAND);
        let (a, b) = (inv.heads.remove(&s), inv.heads.remove(&OFFHAND));
        if let Some(h) = a {
            inv.heads.insert(OFFHAND, h);
        }
        if let Some(h) = b {
            inv.heads.insert(s, h);
        }
        Some(vec![set_packet(s, &inv.stacks[s]), set_packet(OFFHAND, &inv.stacks[OFFHAND])])
    }
    pub fn is_locked(&self, p: i32, slot: usize) -> bool {
        self.0.lock().unwrap().get(&p).is_some_and(|i| i.locked.contains(&slot))
    }
    /// Какой по счёту закреплённый предмет (номер в описании lock_items) лежит в ячейке окна; None — обычный или пусто.
    pub fn locked_index(&self, p: i32, slot: usize) -> Option<usize> {
        self.0.lock().unwrap().get(&p).and_then(|i| i.locked.iter().position(|&s| s == slot))
    }
}

/// Снаряжение 1.8.9 (инструменты, оружие, броня): не выпадает при смерти, в стопку по одному (inventory.rs 1.8.9).
pub fn is_equipment(id: i16) -> bool {
    matches!(id, 256..=259 | 261 | 267..=279 | 283..=286 | 290..=294 | 298..=317 | 346 | 359 | 398 | 5100..=5199)
}

pub fn max_stack(id: i16) -> u8 {
    match id {
        323 | 332 | 344 | 368 | 325 => 16,
        _ if is_equipment(id) => 1,
        326 | 327 | 335 | 282 | 355 | 358 | 373 | 386 | 387 | 403 | 329 | 342 | 343 | 333 | 407 | 408 | 417..=419 => 1,
        5000..=5999 => crate::items::stack_of(id).unwrap_or(64),
        2256..=2267 => 1,
        _ => 64,
    }
}

#[cfg(test)]
mod lock_tests {
    /// lobbyitems: компас в ячейке 1, сундук в 5 (хотбар 0 и 4) → ячейки окна 36 и 40 → номера 0 и 1 в описании
    #[test]
    fn locked_index_is_position_in_spec() {
        let invs = super::Invs::default();
        invs.join(7);
        invs.0.lock().unwrap().get_mut(&7).unwrap().locked = vec![super::HOTBAR, super::HOTBAR + 4];
        assert_eq!(invs.locked_index(7, 36), Some(0));
        assert_eq!(invs.locked_index(7, 40), Some(1));
        assert_eq!(invs.locked_index(7, 4), None); // номер ячейки хотбара — не ячейка окна
        assert_eq!(invs.locked_index(7, 37), None);
        assert_eq!(invs.locked_index(8, 36), None);
    }

    /// F: закреплённый компас (36) не уезжает; обычная вещь меняется со второй рукой и обратно, клик по 45 разбирается
    #[test]
    fn swap_offhand_respects_locks() {
        use super::*;
        let invs = Invs::default();
        invs.join(7);
        {
            let mut m = invs.0.lock().unwrap();
            let i = m.get_mut(&7).unwrap();
            i.locked = vec![HOTBAR];
            i.old[HOTBAR] = Some((345, 1, 0));
            i.old[HOTBAR + 2] = Some((1, 5, 0));
        }
        assert!(invs.swap_offhand(7, 0).is_none());
        assert_eq!(invs.get(7, HOTBAR), Some(Some((345, 1, 0))));
        assert_eq!(invs.get(7, OFFHAND), Some(None));
        assert_eq!(invs.swap_offhand(7, 2).map(|v| v.len()), Some(2));
        assert_eq!(invs.get(7, OFFHAND), Some(Some((1, 5, 0))));
        assert_eq!(invs.get(7, HOTBAR + 2), Some(None));
        assert!(invs.set_from_click(7, OFFHAND, None));
        assert_eq!(invs.get(7, OFFHAND), Some(None));
        assert!(!invs.set_from_click(7, HOTBAR, None)); // закреплённое кликом не взять
        assert!(invs.swap_offhand(7, 9).is_none());
    }
}
