//! Вещи на земле и что выпадает (как server/src/drops.rs 1.8.9). Правила выпадения — ТЕ ЖЕ, на номерах 1.8.9:
//! блок 26.x → номер 1.8.9 (legacy) → правило → предметы 1.8.9 → предметы 26.x (items26). Предмет на земле — сущность
//! Item; клиент сам считает его падение; подбор — когда игрок рядом (1,5 блока), через полсекунды после появления;
//! исчезает через 5 минут. Видно только в своём мире.

use std::{
    collections::HashMap,
    sync::{Mutex, OnceLock},
    time::{Duration, Instant},
};

use azalea_core::{entity_id::MinecraftEntityId, position::Vec3};
use azalea_entity::{EntityDataItem, EntityDataValue, EntityMetadataItems};
use azalea_protocol::packets::{
    Packet,
    game::{ClientboundGamePacket, c_add_entity::ClientboundAddEntity, c_remove_entities::ClientboundRemoveEntities, c_set_entity_data::ClientboundSetEntityData, c_take_item_entity::ClientboundTakeItemEntity},
};

const PICKUP_AFTER: Duration = Duration::from_millis(500);
const LIVE: Duration = Duration::from_secs(300);

/// Вид своего блока по номеру (loader/res/mc189_blocks.txt: номер;имя;…;вид).
fn own_kind(id: i16) -> Option<&'static str> {
    static K: OnceLock<HashMap<i16, &'static str>> = OnceLock::new();
    K.get_or_init(|| {
        include_str!("../../../loader/res/mc189_blocks.txt")
            .lines()
            .filter_map(|l| {
                let f: Vec<&'static str> = l.split(';').collect();
                Some((f.first()?.trim_start_matches('\u{feff}').parse().ok()?, *f.get(5).unwrap_or(&"cube")))
            })
            .collect()
    })
    .get(&id)
    .copied()
}

pub fn drops(b: u32) -> Vec<(i16, u8, i16)> {
    let id = (b >> 4) as i16;
    let meta = (b & 15) as i16;
    let one = |id: i16, d: i16| vec![(id, 1u8, d)];
    let n = |id: i16, k: u8, d: i16| vec![(id, k, d)];
    match id {
        0 | 7 | 8..=11 | 34 | 36 | 51 | 52 | 90 | 119 | 120 | 137 | 166 | 210 | 211 => vec![], // воздух, бедрок, жидкости, огонь, порталы…
        1 => one(if meta == 0 { 4 } else { 1 }, meta),          // камень → булыжник, гранит и т.п. — сами
        2 | 60 | 110 => one(3, 0),                              // трава, грядка, мицелий → земля
        16 => one(263, 0),                                      // уголь
        21 => n(351, 5, 4),                                     // лазурит
        56 => one(264, 0),                                      // алмаз
        73 | 74 => n(331, 4, 0),                                // редстоун
        129 => one(388, 0),                                     // изумруд
        153 => one(406, 0),                                     // кварц
        89 => n(348, 3, 0),                                     // светокамень → пыль
        82 => n(337, 4, 0),                                     // глина → комки
        78 => one(332, 0),                                      // слой снега
        80 => n(332, 4, 0),                                     // снег
        18 | 161 | 20 | 102 | 95 | 160 | 79 | 174 | 31 | 32 | 106 => vec![], // листва, стекло, лёд, трава, лоза
        13 => one(13, 0),
        17 | 162 => one(id, meta & 3),                          // бревно: без оси
        43 => n(44, 2, meta & 7),                               // двойной полублок → два
        125 => n(126, 2, meta & 7),
        181 => n(182, 2, 0),
        44 | 126 => one(id, meta & 7),
        182 => one(182, 0),
        26 => one(355, 0),                                      // кровать
        55 => one(331, 0),                                      // провод
        59 => one(295, 0),                                      // пшеница → семена
        63 | 68 => one(323, 0),                                 // табличка
        64 => one(324, 0),                                      // деревянная дверь
        71 => one(330, 0),                                      // железная дверь
        193..=197 => one([427, 428, 429, 430, 431][(id - 193) as usize], 0), // двери из древесины 1.8
        62 => one(61, 0),                                       // печь
        75 | 76 => one(76, 0),                                  // редстоун-факел
        83 => one(338, 0),                                      // тростник
        92 => vec![],                                           // торт
        93 | 94 => one(356, 0),                                 // повторитель
        149 | 150 => one(404, 0),                               // компаратор
        115 => one(372, 0),                                     // адский нарост
        117 => one(379, 0),                                     // варочная стойка
        118 => one(380, 0),                                     // котёл
        124 => one(123, 0),                                     // лампа
        127 => one(351, 3),                                     // какао
        132 => one(287, 0),                                     // растяжка → нить
        140 => one(390, 0),                                     // цветочный горшок
        141 => one(391, 0),                                     // морковь
        142 => one(392, 0),                                     // картофель
        144 => one(397, 0),                                     // голова
        104 | 105 => vec![],                                    // стебли
        178 => one(151, 0),                                     // датчик света
        155 => one(155, if meta >= 2 { 2 } else { meta }),      // кварц: колонна без оси
        // блоки с вариантами (шерсть, доски, ковры…): вариант = meta
        3 | 5 | 6 | 12 | 19 | 24 | 35 | 38 | 97 | 98 | 139 | 159 | 168 | 171 | 179 => one(id, if id == 6 { meta & 7 } else { meta }),
        175 => one(175, meta & 7),
        1..=255 => one(id, 0), // остальные обычные — сами собой без поворота
        // свои блоки (номера из loader/res/mc189_blocks.txt): двойная плита — две, остальные — сами собой
        _ => match own_kind(id) {
            Some("slab") if meta == 2 => n(id, 2, 0),
            Some(_) => one(id, 0),
            None => vec![],
        },
    }
}


pub struct Ground {
    pub wid: u32,
    pub pos: Vec3,
    pub item: (i16, u8, i16),
    born: Instant,
    spawn: Vec<ClientboundGamePacket>,
}

#[derive(Default)]
pub struct Grounds(Mutex<HashMap<i32, Ground>>);

impl Grounds {
    /// Положить предмет (номера 1.8.9) на землю: пакеты появления — игрокам мира (возвращает их и номер сущности).
    pub fn spawn(&self, eid: i32, wid: u32, pos: Vec3, item: (i16, u8, i16)) -> Option<Vec<ClientboundGamePacket>> {
        let st = crate::legacy::item(item.0 as i32, item.2 as i32, item.1 as i32)?;
        let v = Vec3::new((rnd() - 0.5) * 0.2, 0.2, (rnd() - 0.5) * 0.2);
        let spawn = vec![
            ClientboundAddEntity { id: MinecraftEntityId(eid), uuid: uuid::Uuid::new_v4(), entity_type: azalea_registry::builtin::EntityKind::Item, position: pos, movement: v.into(), x_rot: 0, y_rot: 0, y_head_rot: 0, data: 1 }.into_variant(),
            ClientboundSetEntityData { id: MinecraftEntityId(eid), packed_items: EntityMetadataItems(vec![EntityDataItem { index: 8, value: EntityDataValue::ItemStack(st) }]) }.into_variant(),
        ];
        self.0.lock().unwrap().insert(eid, Ground { wid, pos, item, born: Instant::now(), spawn: spawn.clone() });
        Some(spawn)
    }
    /// Что видно в мире (при входе и переходе).
    pub fn spawn_all(&self, wid: u32) -> Vec<ClientboundGamePacket> {
        self.0.lock().unwrap().values().filter(|g| g.wid == wid).flat_map(|g| g.spawn.clone()).collect()
    }
    /// Рядом с игроком: забрать (номер сущности, предмет).
    pub fn near(&self, wid: u32, p: Vec3) -> Vec<(i32, (i16, u8, i16))> {
        self.0
            .lock()
            .unwrap()
            .iter()
            .filter(|(_, g)| g.wid == wid && g.born.elapsed() >= PICKUP_AFTER && (g.pos.x - p.x).abs() < 1.5 && (g.pos.z - p.z).abs() < 1.5 && (g.pos.y - p.y) < 2.0 && (p.y - g.pos.y) < 3.0)
            .map(|(k, g)| (*k, g.item))
            .collect()
    }
    pub fn take(&self, eid: i32) -> Option<Ground> {
        self.0.lock().unwrap().remove(&eid)
    }
    /// Прожившие 5 минут: (мир, номер).
    pub fn expired(&self) -> Vec<(u32, i32)> {
        let mut m = self.0.lock().unwrap();
        let old: Vec<(u32, i32)> = m.iter().filter(|(_, g)| g.born.elapsed() >= LIVE).map(|(k, g)| (g.wid, *k)).collect();
        for (_, k) in &old {
            m.remove(k);
        }
        old
    }
}

pub fn take_packets(item_eid: i32, player: i32, amount: u8) -> Vec<ClientboundGamePacket> {
    vec![
        ClientboundTakeItemEntity { item_id: item_eid as u32, player_id: MinecraftEntityId(player), amount: amount as u32 }.into_variant(),
        ClientboundRemoveEntities { entity_ids: vec![MinecraftEntityId(item_eid)] }.into_variant(),
    ]
}

fn rnd() -> f64 {
    use std::hash::{BuildHasher, Hasher};
    let mut h = std::collections::hash_map::RandomState::new().build_hasher();
    h.write_u128(Instant::now().elapsed().as_nanos() ^ std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_nanos()).unwrap_or(0));
    (h.finish() % 10_000) as f64 / 10_000.0
}

#[cfg(test)]
mod tests {
    #[test]
    fn drop_rules_like_189() {
        assert_eq!(super::drops(1 << 4), vec![(4, 1, 0)]); // камень → булыжник
        assert_eq!(super::drops(56 << 4), vec![(264, 1, 0)]); // алмаз
        assert_eq!(super::drops(18 << 4), vec![]); // листва
        assert_eq!(super::drops(43 << 4 | 2), vec![(44, 2, 2)]); // двойная плита
        assert_eq!(super::drops(35 << 4 | 14), vec![(35, 1, 14)]); // красная шерсть
    }
}
