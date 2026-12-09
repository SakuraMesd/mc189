//! Руины с лутом (docs/RUINS-V1.md §2): таблицы лута (server/items/ruin_loot.json, поверх — items/ruin_loot.json на томе,
//! перечитываются /item reload), раскрытие лута сундука руины и команда /ruin near|tp (право ruins.admin).
//! Сами постройки — space_ruins.rs (генератор планет).
use crate::inventory::Item;
use crate::items::{self, Registry};
use crate::space_ruins as gen;
use serde_json::Value;
use std::collections::HashMap;
use std::sync::{Arc, RwLock};

struct Entry {
    id: i16,
    w: u32,
    min: u32,
    max: u32,
}

struct Table {
    rolls: (u32, u32),
    tool: f64,
    rarity_rolls: u32,
    entries: Vec<Entry>,
}

#[derive(Default)]
pub struct Tables {
    map: HashMap<String, Table>,
    tools: Vec<i16>,
    pub errors: Vec<String>,
}

/// Разобрать таблицы: встроенные, поверх — с тома (по ключу таблицы целиком). Неизвестные предметы отбрасываются с ошибкой.
pub fn parse(embedded: Option<&[u8]>, over: Option<&[u8]>, reg: &Registry) -> Tables {
    let mut t = Tables::default();
    let mut tables: HashMap<String, Value> = HashMap::new();
    let mut tools: Option<Value> = None;
    for (src, b) in [("встроенный ruin_loot.json", embedded), ("items/ruin_loot.json", over)] {
        let Some(b) = b else { continue };
        match serde_json::from_slice::<Value>(b) {
            Ok(v) => {
                for (k, tb) in v["tables"].as_object().into_iter().flatten() {
                    tables.insert(k.clone(), tb.clone());
                }
                if v["tools"].is_array() {
                    tools = Some(v["tools"].clone());
                }
            }
            Err(e) => t.errors.push(format!("{src}: {e}")),
        }
    }
    for k in tools.iter().flat_map(|v| v.as_array()).flatten().filter_map(|v| v.as_str()) {
        match reg.by_key(k) {
            Some(d) if d.tool.is_some() => t.tools.push(d.id),
            _ => t.errors.push(format!("ruin_loot: инструмент «{k}» не найден")),
        }
    }
    for (name, tb) in tables {
        let mut entries = Vec::new();
        for e in tb["items"].as_array().into_iter().flatten() {
            let key = e["k"].as_str().unwrap_or("");
            let Some(d) = reg.by_key(key).filter(|d| d.tool.is_none()) else {
                t.errors.push(format!("ruin_loot {name}: нет предмета «{key}»"));
                continue;
            };
            let (w, min) = (e["w"].as_u64().unwrap_or(1).clamp(1, 1000) as u32, e["min"].as_u64().unwrap_or(1).clamp(1, 512) as u32);
            let max = (e["max"].as_u64().unwrap_or(min as u64).clamp(min as u64, 512)) as u32;
            entries.push(Entry { id: d.id, w, min, max });
        }
        let r = |i: usize, d: u64| tb["rolls"][i].as_u64().unwrap_or(d).clamp(1, 20) as u32;
        let (a, b) = (r(0, 2), r(1, 4));
        t.map.insert(
            name,
            Table { rolls: (a.min(b), a.max(b)), tool: tb["tool"].as_f64().unwrap_or(0.0).clamp(0.0, 1.0), rarity_rolls: tb["rarity_rolls"].as_u64().unwrap_or(1).clamp(1, 8) as u32, entries },
        );
    }
    t
}

pub fn load() -> Tables {
    let emb = items::EMBEDDED.iter().find(|(k, _)| *k == "ruin_loot.json").map(|(_, v)| *v);
    let over = std::fs::read(items::dir().join("ruin_loot.json")).ok();
    parse(emb, over.as_deref(), &items::get())
}

static TABLES: RwLock<Option<Arc<Tables>>> = RwLock::new(None);

fn tables() -> Arc<Tables> {
    if let Some(t) = TABLES.read().unwrap().as_ref() {
        return t.clone();
    }
    let mut w = TABLES.write().unwrap();
    if w.is_none() {
        let t = load();
        for e in &t.errors {
            println!("ВНИМАНИЕ: {e}");
        }
        *w = Some(Arc::new(t));
    }
    w.as_ref().unwrap().clone()
}

/// Перечитать таблицы (вызывается после items::reload).
pub fn reload() -> Arc<Tables> {
    let t = Arc::new(load());
    *TABLES.write().unwrap() = Some(t.clone());
    t
}

fn splitmix(state: &mut u64) -> u64 {
    *state = state.wrapping_add(0x9E37_79B9_7F4A_7C15);
    let mut z = *state;
    z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
    z ^ (z >> 31)
}

/// Лут по таблице и зерну — детерминированно.
pub fn expand_with(tb: &Tables, reg: &Registry, table: &str, seed: u64) -> Vec<Item> {
    let Some(t) = tb.map.get(table) else { return Vec::new() };
    let mut st = seed ^ 0xA076_1D64_78BD_642F;
    let mut rng = move || (splitmix(&mut st) >> 11) as f64 / (1u64 << 53) as f64;
    let mut out: Vec<Item> = Vec::new();
    let total: u32 = t.entries.iter().map(|e| e.w).sum();
    if total > 0 {
        let n = t.rolls.0 + (rng() * (t.rolls.1 - t.rolls.0 + 1) as f64) as u32;
        for _ in 0..n.min(t.rolls.1) {
            let mut k = (rng() * total as f64) as u32;
            let Some(e) = t.entries.iter().find(|e| {
                if k < e.w {
                    true
                } else {
                    k -= e.w;
                    false
                }
            }) else { continue };
            let Some(d) = reg.def(e.id) else { continue };
            let mut left = e.min + (rng() * (e.max - e.min + 1) as f64) as u32;
            while left > 0 {
                let c = left.min(d.stack.max(1) as u32);
                out.push((d.id, c as u8, 0, 0));
                left -= c;
            }
        }
    }
    if !tb.tools.is_empty() && rng() < t.tool {
        let id = tb.tools[((rng() * tb.tools.len() as f64) as usize).min(tb.tools.len() - 1)];
        if let Some(d) = reg.def(id) {
            // редкость: лучшая из нескольких бросков (у опасных планет бросков больше)
            let mut best = 0;
            for _ in 0..t.rarity_rolls {
                best = best.max(items::roll_rarity(rng()));
            }
            out.push(items::new_item_with(d, 1, Some(best), &mut rng));
        }
    }
    out
}

/// None — такой таблицы нет (ошибка данных): лут сундука не расходуется.
pub fn expand(table: &str, seed: u64) -> Option<Vec<Item>> {
    let tb = tables();
    tb.map.contains_key(table).then(|| expand_with(&tb, &items::get(), table, seed))
}

/// Прочитать таблицы заранее (при старте), чтобы первое открытие сундука не читало диск под замком.
pub fn preload() {
    let _ = tables();
}

/// Сундук руины на позиции (мир, x, y, z): таблица и зерно (чистая функция генератора): в мирах планет (в космосе блочных
/// планет больше нет). Ключ разный (номер мира), так что один сундук лута дважды не даёт.
pub fn chest_at(key: (usize, i32, i32, i32)) -> Option<(String, u64)> {
    gen::chest_at_world(key.0, key.1, key.2, key.3)
}

pub fn ruin_perm(_args: &[&str]) -> Option<&'static str> {
    Some("ruins.admin")
}

impl crate::Conn {
    pub fn ruin_command(&mut self, args: &[&str]) {
        use crate::space_ruins::Src;
        let (x, _, z) = self.cur_pos();
        let here = crate::planet_world::planet_of(self.wid);
        if self.wid != crate::SPACE && here.is_none() {
            return self.msg("§cРуины есть в космосе (/space) и на планетах (/planet tp <имя>)");
        }
        let named = args.get(1).map(|n| n.to_lowercase());
        // /ruin near|tp: в мире планеты — по этой планете, от игрока (в космосе блочных планет больше нет)
        let Some(rank) = here else {
            return self.msg("§cРуины теперь только на планетах: /planet tp <имя>");
        };
        let p = crate::planet_world::get(rank);
        if named.is_some_and(|n| p.name.to_lowercase() != n && crate::space::translit_of(p.name) != n) {
            return self.msg("§cТы на другой планете: руины ищутся здесь, на другую — /planet tp <имя>");
        }
        let (b, from) = (Src::World(p), (x.floor() as i32, z.floor() as i32));
        let Some((s, d)) = gen::nearest(b, from.0, from.1, 40) else {
            return self.msg("§7Руин в пределах 5000 блоков от этой точки нет");
        };
        match args.first().copied() {
            Some("near") => {
                let plan = gen::plan(b, &s);
                // в замкнутом мире — образ, ближайший к игроку
                let ch: Vec<String> = plan
                    .chests
                    .iter()
                    .map(|c| {
                        let (cx, cz) = self.near_me(c.0 as f64 + 0.5, c.2 as f64 + 0.5);
                        format!("сундук {} {} {}", cx.floor() as i32, c.1, cz.floor() as i32)
                    })
                    .collect();
                let (sx, sz) = self.near_me(s.x as f64 + 0.5, s.z as f64 + 0.5);
                self.msg(&format!("§aРуина: {} ({}), x {} z {} y {}, до неё {:.0} блоков. {}", s.kind.title(), b.name(), sx.floor() as i32, sz.floor() as i32, s.ground, d, ch.join("; ")));
            }
            Some("tp") => {
                let (w, dd) = gen::size(s.kind, s.variant);
                let tx = s.x + w.max(dd) / 2 + 3;
                let ty = match b.surface(tx, s.z) {
                    Some((sy, _)) => sy + 3,
                    None => s.ground + 3,
                };
                if self.gamemode != 1 && self.gamemode != 3 {
                    self.set_gamemode(1);
                }
                let (x, z) = self.near_me(tx as f64 + 0.5, s.z as f64 + 0.5); // замкнутый мир: ближайший образ
                self.teleport_world(x, ty as f64, z, 90.0, 0.0);
                self.msg(&format!("§aТелепорт к руине: {} ({}), центр x {} z {}, ты на y {ty}", s.kind.title(), b.name(), s.x, s.z));
            }
            Some("reset") => {
                // вернуть сундуки ближайшей руины: блок сундука из генератора, лут заново (одноразовость — с этого момента)
                let plan = gen::plan(b, &s);
                let wid = self.wid;
                let (mut placed, mut keys) = (0, 0);
                for &(cx, cy, cz) in &plan.chests {
                    let want = p.gen(cx >> 4, cy >> 4, cz >> 4).map(|c| c[((((cy & 15) << 8) | ((cz & 15) << 4) | (cx & 15)) as usize)]);
                    let Some(want) = want.filter(|&st| st >> 4 == 54) else { continue };
                    let key = crate::chest::norm((wid, cx, cy, cz));
                    let (viewers, items) = {
                        let mut ch = self.sh.chests.lock().unwrap();
                        let viewers = ch.viewers_of(key);
                        // вещи, положенные игроками, не теряются: выпадут рядом
                        let items = ch.map.remove(&key).map(|c| c.items()).unwrap_or_default();
                        ch.looted.remove(&key);
                        ch.dirty = true;
                        (viewers, items)
                    };
                    {
                        let mut ch = self.sh.chests.lock().unwrap();
                        for &eid in &viewers {
                            ch.close(eid);
                        }
                    }
                    crate::chest::close_viewers(&self.sh, &viewers);
                    for it in items {
                        self.sh.spawn_drop(wid, (cx as f64 + 0.5, cy as f64 + 1.2, cz as f64 + 0.5), (0.0, 0.1, 0.0), it, None);
                    }
                    keys += 1;
                    if crate::apply_block(&self.sh, wid, cx, cy, cz, want, None).is_some() {
                        placed += 1;
                    }
                }
                self.msg(&format!("§aРуина {} ({}): сундуков {keys}, поставлено заново {placed}; лут будет новым", s.kind.title(), b.name()));
            }
            _ => self.msg("§7/ruin near [планета] — ближайшая руина, /ruin tp [планета] — телепорт к ней, /ruin reset — вернуть её сундуки с новым лутом"),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn reg() -> Arc<Registry> {
        Arc::new(items::load())
    }

    fn embedded_tables(r: &Registry) -> Tables {
        let emb = items::EMBEDDED.iter().find(|(k, _)| *k == "ruin_loot.json").map(|(_, v)| *v);
        parse(emb, None, r)
    }

    #[test]
    fn every_entry_resolves() {
        let r = reg();
        let t = embedded_tables(&r);
        assert!(t.errors.is_empty(), "{:?}", t.errors);
        for k in ["wreck", "base", "ancient"] {
            for tier in 0..3 {
                let tb = t.map.get(&format!("{k}:{tier}")).unwrap_or_else(|| panic!("нет таблицы {k}:{tier}"));
                assert!(!tb.entries.is_empty());
                for e in &tb.entries {
                    assert!(r.def(e.id).is_some());
                }
            }
        }
        assert!(!t.tools.is_empty());
    }

    #[test]
    fn rolls_are_deterministic_and_nonempty() {
        let r = reg();
        let t = embedded_tables(&r);
        for key in ["wreck:0", "base:1", "ancient:2"] {
            let a = expand_with(&t, &r, key, 12345);
            assert_eq!(a, expand_with(&t, &r, key, 12345));
            assert!(a.len() >= 3 && a.len() <= 27, "{key}: {}", a.len());
            assert!(a.iter().all(|i| r.def(i.0).is_some() && i.1 > 0));
        }
        // разные зёрна — разный лут (хотя бы у одного из ряда)
        let base = expand_with(&t, &r, "wreck:1", 1);
        assert!((2..40).any(|s| expand_with(&t, &r, "wreck:1", s) != base));
        // неизвестная таблица — пусто
        assert!(expand_with(&t, &r, "nope", 1).is_empty());
    }

    #[test]
    fn tool_rarity_better_on_dangerous_planets() {
        let r = reg();
        let t = embedded_tables(&r);
        let mean = |key: &str| {
            let (mut n, mut sum) = (0u32, 0u32);
            for s in 0..6000u64 {
                for it in expand_with(&t, &r, key, s) {
                    if r.def(it.0).is_some_and(|d| d.tool.is_some()) {
                        n += 1;
                        sum += items::unpack(it.3).map_or(0, |(q, _)| q as u32);
                    }
                }
            }
            assert!(n > 20, "{key}: инструментов {n}");
            sum as f64 / n as f64
        };
        assert!(mean("ancient:2") > mean("ancient:0"));
    }
}
