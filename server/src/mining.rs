//! Добыча в выживании (docs/ITEMS-V1.md §5–§6): сырьё из руд, опыт и двойная добыча навыков, свои инструменты —
//! прочность, бережливость, кирка-молот 3×3, удача, магнит, бонус опыта шахтёрства.
use crate::drops;
use crate::inventory::{Item, HOTBAR};
use crate::items::{self, ToolKind};
use crate::skills;
use crate::world::{in_bench, BlockState, AIR, MIN_Y};
use crate::{space, Conn, EARTH, SPACE};
use std::collections::HashMap;
use std::sync::OnceLock;

/// Свои блоки: материал (как у загрузчика, Blocks.java: 5-е поле «1» — металл, 9-е — материал).
fn custom_mat(id: u16) -> Option<&'static str> {
    static T: OnceLock<HashMap<u16, &'static str>> = OnceLock::new();
    T.get_or_init(|| {
        let mut m = HashMap::new();
        for line in include_str!("../../loader/res/mc189_blocks.txt").lines() {
            let p: Vec<&'static str> = line.trim().split(';').collect();
            if p.len() < 5 {
                continue;
            }
            let Ok(id) = p[0].parse::<u16>() else { continue };
            let mut mat = if p[4] == "1" { "metal" } else { "rock" };
            if p.len() >= 9 {
                mat = p[8];
            }
            m.insert(id, mat);
        }
        m
    })
    .get(&id)
    .copied()
}

/// Твёрдость блока (как у игры; свои — по материалу, как Blocks.MATS у загрузчика). None — кирка-молот его не берёт.
pub fn hammer_hardness(state: BlockState) -> Option<f32> {
    let id = state >> 4;
    Some(match id {
        1 => 1.5,
        2 | 13 | 60 | 82 | 110 => 0.6,
        3 | 12 | 88 => 0.5,
        4 | 45 | 48 | 112 => 2.0,
        14 | 15 | 16 | 21 | 56 | 73 | 74 | 121 | 129 | 153 => 3.0,
        24 | 155 | 179 => 0.8,
        49 => 50.0,
        87 => 0.4,
        98 | 168 => 1.5,
        159 | 172 => 1.25,
        _ if id >= 200 => {
            let d = crate::blocks::get(id)?;
            if !matches!(d.kind, crate::blocks::Kind::Cube | crate::blocks::Kind::Pillar) {
                return None;
            }
            match custom_mat(id)? {
                "rock" | "sand" | "clay" => 1.5,
                "metal" | "iron" => 5.0,
                "ground" => 0.5,
                _ => return None,
            }
        }
        _ => return None,
    })
}

/// Базовая добыча блока: сырьё из руды (реестр своих предметов) или обычная добыча блока.
pub fn base_drops(old: BlockState) -> Vec<Item> {
    match items::get().ore_drop(old >> 4) {
        Some(d) => vec![(d.id, 1, 0, 0)],
        None => drops::drops(old),
    }
}

/// Добыча с навыком (общая для рук и бура корабля, docs/TOWERS-DRILL-5G.md §10.3 п.7): базовая и двойная по навыку
/// блока (`level` — уровень этого навыка); `extra_double` — прибавка к шансу двойной из руды (свойство ручного
/// инструмента; у бура 0). Опыт — отдельно (`skills::block_xp`), удача и магнит ручного инструмента — у `mined`.
pub fn drop_list(old: BlockState, level: u32, extra_double: f64, rnd: &mut dyn FnMut() -> f64) -> Vec<Item> {
    let mut out = base_drops(old);
    if let Some((sk, _)) = skills::block_xp(old) {
        let ore = items::get().ore_drop(old >> 4).is_some();
        let is_ore = skills::is_ore(old) || (ore && sk == "mining");
        if sk == "gathering" || is_ore {
            let chance = skills::double_chance(level) + if is_ore { extra_double } else { 0.0 };
            if rnd() < chance {
                out.extend(out.clone());
            }
        }
    }
    out
}

impl Conn {
    /// Блок (x, y, z) сломан в выживании (уже воздух; old — что было, placed — его ставил игрок):
    /// добыча (сырьё из руд), опыт навыков, двойная добыча, удача, магнит — со свойствами инструмента в руке.
    pub fn mined(&mut self, x: i32, y: i32, z: i32, old: BlockState, placed: bool) {
        let st = items::held_tool(self.inv.held(self.held)).map(|t| t.1).unwrap_or_default();
        let reg = items::get();
        let bid = old >> 4;
        let ore = reg.ore_drop(bid);
        let mut out: Vec<Item> = base_drops(old);
        if !placed {
            if let Some((sk, xp)) = skills::block_xp(old) {
                let mult = if sk == "mining" { 1.0 + st.xp / 100.0 } else { 1.0 };
                self.sh.add_xp(self.eid, sk, (xp as f64 * mult).round() as u64);
            }
            let lvl = skills::block_xp(old).map_or(1, |(sk, _)| self.skill_level(sk));
            out = drop_list(old, lvl, st.double / 100.0, &mut items::rnd);
            let mining_ore = ore.is_some() && skills::block_xp(old).is_some_and(|e| e.0 == "mining");
            if mining_ore && st.luck > 0.0 && items::rnd() < st.luck / 100.0 {
                if let Some(d) = reg.luck_drop(bid) {
                    out.push((d.id, 1, 0, 0));
                }
            }
        }
        // голова — с той же картинкой, что стояла (heads.rs)
        if bid == crate::heads::BLOCK {
            if let Some(it) = crate::heads::take_drop(&self.sh, (self.wid, x, y, z)) {
                out = vec![it];
            }
        }
        if st.magnet {
            let mut rest = Vec::new();
            let mut got = false;
            for it in out {
                let left = self.inv.add(it);
                got |= left < it.1;
                if left > 0 {
                    rest.push((it.0, left, it.2, it.3));
                }
            }
            if got {
                self.inv_changed();
            }
            out = rest;
        }
        self.spawn_block_drops(x, y, z, out);
    }

    /// Свой инструмент в руке потратил прочность (бережливость может спасти). false — инструмента нет или сломан.
    pub(crate) fn wear_tool(&mut self) -> bool {
        let slot = HOTBAR + self.held;
        let Some(it) = self.inv.s[slot] else { return false };
        let Some((_, st)) = items::held_tool(Some(it)) else { return false };
        if st.broken {
            return false;
        }
        if items::rnd() < st.unbreaking / 100.0 {
            return true;
        }
        let nd = it.2.saturating_add(1);
        self.inv.s[slot] = Some((it.0, it.1, nd, it.3));
        if nd as i32 >= st.dmax {
            self.msg("§cИнструмент сломан — нужен ремонт");
            return false;
        }
        true
    }

    /// После ломания блока в выживании (не мгновенного): прочность инструмента; кирка-молот — ещё до 8 блоков
    /// в плоскости 3×3, перпендикулярной стороне удара (face из 0x07), с теми же проверками, что у обычного ломания.
    pub fn tool_after_break(&mut self, x: i32, y: i32, z: i32, old: BlockState, face: i8) {
        let Some((_, st)) = items::held_tool(self.inv.held(self.held)) else { return };
        let was_ok = !st.broken;
        let mut ok = self.wear_tool();
        if was_ok && ok && st.kind == Some(ToolKind::Hammer) {
            if let Some(h0) = hammer_hardness(old) {
                let offs: Vec<(i32, i32, i32)> = (-1..=1)
                    .flat_map(|a| (-1..=1).map(move |b| (a, b)))
                    .filter(|&(a, b)| a != 0 || b != 0)
                    .map(|(a, b)| match face {
                        0 | 1 => (a, 0, b),
                        2 | 3 => (a, b, 0),
                        _ => (0, a, b),
                    })
                    .collect();
                for (dx, dy, dz) in offs {
                    if !ok {
                        break;
                    }
                    let (nx, ny, nz) = (x + dx, y + dy, z + dz);
                    if ny <= MIN_Y || (self.wid == SPACE && space::is_wall(nx, ny, nz)) || (self.wid == EARTH && in_bench(nx, nz)) {
                        continue;
                    }
                    let nb = self.sh.worlds[self.wid].lock().unwrap().get(nx, ny, nz);
                    if nb == AIR || crate::instant_break(nb) || hammer_hardness(nb).map_or(true, |h| h > h0 + 1e-6) {
                        continue;
                    }
                    let placed = self.sh.placed.lock().unwrap().is_placed(self.wid, nx, ny, nz);
                    self.set_block(nx, ny, nz, AIR); // модули block_break могут отменить
                    if self.sh.worlds[self.wid].lock().unwrap().get(nx, ny, nz) != AIR {
                        continue;
                    }
                    self.mined(nx, ny, nz, nb, placed);
                    ok = self.wear_tool();
                }
            }
        }
        let _ = ok;
        self.inv_changed();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hammer_takes_rock_not_bedrock() {
        assert_eq!(hammer_hardness(1 << 4), Some(1.5));
        assert_eq!(hammer_hardness(7 << 4), None); // бедрок
        assert_eq!(hammer_hardness(9 << 4), None); // вода
        assert_eq!(hammer_hardness(1028 << 4), Some(1.5)); // титановая руда (rock)
        assert_eq!(hammer_hardness(1037 << 4), Some(5.0)); // ядро ИИ (metal)
        assert_eq!(hammer_hardness(1040 << 4), None); // биомасса (растение)
        assert_eq!(hammer_hardness(208 << 4), Some(1.5));
    }

    #[test]
    fn drop_list_base_and_double() {
        // руда астероида: сырьё из реестра; шанс двойной по навыку — бросок ниже шанса удваивает
        let ore = 212 << 4; // медная руда
        let one = drop_list(ore, 1, 0.0, &mut || 0.999);
        assert_eq!(one, base_drops(ore));
        assert!(!one.is_empty());
        let two = drop_list(ore, 100, 0.0, &mut || 0.0);
        assert_eq!(two.len(), one.len() * 2);
        // порода без опыта — не удваивается
        let rock = 200 << 4;
        assert_eq!(drop_list(rock, 100, 1.0, &mut || 0.0), base_drops(rock));
    }
}
