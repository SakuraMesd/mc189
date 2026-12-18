//! Сундуки (как server/src/chest.rs 1.8.9): сундук, бочка, медные сундуки — окно 9×3; содержимое на сервере по миру и
//! координатам, файл `<папка мира>/chests.json` ТОГО ЖЕ формата (предметы — номера 1.8.9), так что сундуки переносятся
//! вместе с миром. Окно: 0..26 сундук, 27..53 рюкзак (ячейки 9..35), 54..62 хотбар (36..44). Сломан — вещи на землю.
//! Лут руин (pending) пока не раскрывается — сохраняется как есть (руины ещё не перенесены).

use std::{
    collections::HashMap,
    path::PathBuf,
    sync::{Mutex, MutexGuard, OnceLock},
};

use azalea_inventory::ItemStack;
use azalea_registry::builtin::MenuKind;
use azalea_protocol::packets::{
    Packet,
    game::{ClientboundGamePacket, c_container_set_content::ClientboundContainerSetContent, c_container_set_slot::ClientboundContainerSetSlot, c_open_screen::ClientboundOpenScreen},
};
use serde_json::{Value, json};

pub const WIN: i32 = 121;
pub const SIZE: usize = 27;
pub type Item = (i16, u8, i16, u64);
pub type Key = (u32, i32, i32, i32);

const KINDS: [(&str, &str); 9] = [
    ("minecraft:chest", "Сундук"),
    ("minecraft:barrel", "Бочка"),
    ("minecraft:copper_chest", "Медный сундук"),
    ("minecraft:exposed_copper_chest", "Медный сундук"),
    ("minecraft:weathered_copper_chest", "Медный сундук"),
    ("minecraft:oxidized_copper_chest", "Медный сундук"),
    ("minecraft:waxed_copper_chest", "Медный сундук"),
    ("minecraft:waxed_exposed_copper_chest", "Медный сундук"),
    ("minecraft:waxed_weathered_copper_chest", "Медный сундук"),
];

/// Заголовок окна, если блок (имя с состоянием или без) — хранилище.
pub fn title(block: &str) -> Option<&'static str> {
    let base = block.split('[').next().unwrap_or(block);
    KINDS.iter().find(|(n, _)| *n == base).map(|(_, t)| *t).or((base == "minecraft:waxed_oxidized_copper_chest").then_some("Медный сундук"))
}

#[derive(Clone, Default)]
pub struct Chest {
    pub slots: [Option<Item>; SIZE],
    pub pending: Option<(String, u64)>,
}

#[derive(Default)]
struct All {
    map: HashMap<Key, Chest>,
    loaded: HashMap<u32, (PathBuf, Value)>,
    viewers: HashMap<i32, Key>,
    dirty: Vec<u32>,
}

fn all() -> MutexGuard<'static, All> {
    static A: OnceLock<Mutex<All>> = OnceLock::new();
    A.get_or_init(Default::default).lock().unwrap()
}

fn stack(it: Option<Item>) -> ItemStack {
    it.and_then(|i| crate::legacy::item(i.0 as i32, i.2 as i32, i.1 as i32)).unwrap_or(ItemStack::Empty)
}

/// Подгрузить сундуки мира (один раз): файл того же формата, что у 1.8.9.
pub fn load(wid: u32, dir: PathBuf) {
    let mut a = all();
    if a.loaded.contains_key(&wid) {
        return;
    }
    let v: Value = std::fs::read(dir.join("chests.json")).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or(json!({}));
    for e in v["chests"].as_array().into_iter().flatten() {
        let g = |k: &str| e[k].as_i64().map(|n| n as i32);
        let (Some(x), Some(y), Some(z)) = (g("x"), g("y"), g("z")) else { continue };
        let mut c = Chest::default();
        for it in e["slots"].as_array().into_iter().flatten() {
            let Some(s) = it.as_array() else { continue };
            let n = s.first().and_then(Value::as_u64).unwrap_or(99) as usize;
            let item = (|| Some((s.get(1)?.as_i64()? as i16, s.get(2)?.as_u64()? as u8, s.get(3)?.as_i64()? as i16, s.get(4)?.as_u64()?)))().filter(|i| i.0 > 0 && i.1 > 0);
            if n < SIZE {
                c.slots[n] = item;
            }
        }
        if let (Some(t), Some(seed)) = (e["loot"].as_str(), e["seed"].as_u64()) {
            c.pending = Some((t.to_string(), seed));
        }
        a.map.insert((wid, x, y, z), c);
    }
    a.loaded.insert(wid, (dir, v));
}

/// Записать изменённые миры (looted и прочие поля файла сохраняются как были).
pub fn save() {
    let mut a = all();
    let dirty: Vec<u32> = std::mem::take(&mut a.dirty);
    for wid in dirty {
        let Some((dir, old)) = a.loaded.get(&wid).cloned() else { continue };
        let mut list: Vec<(&Key, &Chest)> = a.map.iter().filter(|(k, c)| k.0 == wid && (c.pending.is_some() || c.slots.iter().any(Option::is_some))).collect();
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
        let mut v = if old.is_object() { old } else { json!({}) };
        v["version"] = json!(1);
        v["chests"] = json!(arr);
        if v.get("looted").is_none() {
            v["looted"] = json!([]);
        }
        if let Ok(b) = serde_json::to_vec_pretty(&v) {
            let tmp = dir.join("chests.json.tmp");
            if std::fs::create_dir_all(&dir).is_ok() && std::fs::write(&tmp, b).is_ok() {
                let _ = std::fs::rename(&tmp, dir.join("chests.json"));
            }
        }
    }
}

/// Открыть: пакеты окна для игрока (он запоминается как смотрящий).
pub fn open(player: i32, key: Key, title: &str, inv: &[ItemStack]) -> Vec<ClientboundGamePacket> {
    let mut a = all();
    a.viewers.insert(player, key);
    let c = a.map.entry(key).or_default();
    let mut items: Vec<ItemStack> = c.slots.iter().map(|s| stack(*s)).collect();
    items.extend(inv[9..45].iter().cloned());
    vec![
        ClientboundOpenScreen { container_id: WIN, menu_type: MenuKind::Generic9x3, title: crate::menus::text(title) }.into_variant(),
        ClientboundContainerSetContent { container_id: WIN, state_id: 0, items, carried_item: ItemStack::Empty }.into_variant(),
    ]
}

pub fn viewing(player: i32) -> Option<Key> {
    all().viewers.get(&player).copied()
}

pub fn close(player: i32) {
    all().viewers.remove(&player);
}

/// Клик в окне сундука по ячейке сундука: итог от клиента. Возвращает пакеты другим смотрящим (игрок, пакет).
pub fn set_slot(player: i32, slot: usize, kind: Option<(String, i32)>) -> Vec<(i32, ClientboundGamePacket)> {
    let mut a = all();
    let Some(&key) = a.viewers.get(&player) else { return Vec::new() };
    if slot >= SIZE {
        return Vec::new();
    }
    let c = a.map.entry(key).or_default();
    c.slots[slot] = match kind {
        None => None,
        Some((name, count)) => {
            let count = count.clamp(1, 64) as u8;
            match c.slots[slot] {
                Some(o) if stack(Some(o)).as_present().is_some_and(|d| d.kind.to_string() == name) => Some((o.0, count, o.2, o.3)),
                _ => crate::legacy::old_item(&name).map(|(id, d)| (id, count, d, 0)),
            }
        }
    };
    let st = stack(c.slots[slot]);
    if !a.dirty.contains(&key.0) {
        a.dirty.push(key.0);
    }
    a.viewers
        .iter()
        .filter(|(p, k)| **p != player && **k == key)
        .map(|(p, _)| (*p, ClientboundContainerSetSlot { container_id: WIN, state_id: 0, slot: slot as u16, item_stack: st.clone() }.into_variant()))
        .collect()
}

/// Блок сломан: забыть сундук, вернуть его вещи (номера 1.8.9) и кто смотрел (им закрыть окно).
pub fn broken(key: Key) -> (Vec<(i16, u8, i16)>, Vec<i32>) {
    let mut a = all();
    let items = a.map.remove(&key).map(|c| c.slots.iter().flatten().map(|i| (i.0, i.1, i.2)).collect()).unwrap_or_default();
    let who: Vec<i32> = a.viewers.iter().filter(|(_, k)| **k == key).map(|(p, _)| *p).collect();
    for p in &who {
        a.viewers.remove(p);
    }
    if !a.dirty.contains(&key.0) {
        a.dirty.push(key.0);
    }
    (items, who)
}

#[cfg(test)]
mod tests {
    #[test]
    fn titles() {
        assert_eq!(super::title("minecraft:chest[facing=north,type=single,waterlogged=false]"), Some("Сундук"));
        assert_eq!(super::title("minecraft:barrel[facing=up,open=false]"), Some("Бочка"));
        assert_eq!(super::title("minecraft:stone"), None);
    }
}
