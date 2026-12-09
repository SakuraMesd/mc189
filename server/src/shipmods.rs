//! Модули кораблей (корабли v2, docs/SHIPS-V2.md §1): двигатели, варп-приводы, защита, оружие, отсеки.
//! Модуль ставится в слот своего типа; характеристики корабля (ships::Stats) считаются из корпуса и модулей.

/// Тип слота корпуса.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Slot {
    /// двигатель
    Engine,
    /// варп-привод
    Warp,
    /// щит или броня
    Defense,
    /// оружие
    Weapon,
    /// трюм или бур
    Utility,
}

impl Slot {
    pub fn id(self) -> &'static str {
        match self {
            Slot::Engine => "engine",
            Slot::Warp => "warp",
            Slot::Defense => "defense",
            Slot::Weapon => "weapon",
            Slot::Utility => "utility",
        }
    }

    pub fn title(self) -> &'static str {
        match self {
            Slot::Engine => "двигатель",
            Slot::Warp => "варп",
            Slot::Defense => "защита",
            Slot::Weapon => "оружие",
            Slot::Utility => "отсек",
        }
    }
}

/// Что модуль даёт кораблю.
#[derive(Clone, Copy, Debug)]
pub enum Effect {
    /// скорость, форсаж (б/с), множитель поворота
    Engine { speed: f64, boost: f64, turn: f64 },
    /// зарядка и перезарядка, с
    Warp { charge: f64, cooldown: f64 },
    /// ёмкость щита и восстановление в секунду (через 5 с после урона)
    Shield { cap: f64, regen: f64 },
    /// прибавка к прочности корпуса
    Armor { hull: f64 },
    /// урон, выстрелов в секунду, захват цели (стрельба — этап 6)
    Weapon { damage: f64, rate: f64, lock: bool },
    /// ячеек трюма (сам трюм — этап 5)
    Cargo { cells: u32 },
    /// добыча астероидов с корабля (drill.rs, docs/TOWERS-DRILL-5G.md §10): дальность луча, блоков; мощность — делитель
    /// времени копания
    Drill { range: f64, power: f64 },
}

pub struct Module {
    pub id: &'static str,
    pub slot: Slot,
    pub title: &'static str,
    pub fx: Effect,
}

const fn m(id: &'static str, slot: Slot, title: &'static str, fx: Effect) -> Module {
    Module { id, slot, title, fx }
}

pub const MODULES: &[Module] = &[
    m("engine_1", Slot::Engine, "Двигатель I", Effect::Engine { speed: 30.0, boost: 50.0, turn: 1.0 }),
    m("engine_2", Slot::Engine, "Двигатель II", Effect::Engine { speed: 38.0, boost: 62.0, turn: 1.1 }),
    m("engine_3", Slot::Engine, "Двигатель III", Effect::Engine { speed: 46.0, boost: 75.0, turn: 1.2 }),
    m("warp_1", Slot::Warp, "Варп-привод I", Effect::Warp { charge: 5.0, cooldown: 60.0 }),
    m("warp_2", Slot::Warp, "Варп-привод II", Effect::Warp { charge: 4.0, cooldown: 40.0 }),
    m("warp_3", Slot::Warp, "Варп-привод III", Effect::Warp { charge: 3.0, cooldown: 25.0 }),
    m("shield_1", Slot::Defense, "Щит I", Effect::Shield { cap: 100.0, regen: 5.0 }),
    m("shield_2", Slot::Defense, "Щит II", Effect::Shield { cap: 200.0, regen: 8.0 }),
    m("shield_3", Slot::Defense, "Щит III", Effect::Shield { cap: 350.0, regen: 12.0 }),
    m("armor_1", Slot::Defense, "Броня I", Effect::Armor { hull: 150.0 }),
    m("armor_2", Slot::Defense, "Броня II", Effect::Armor { hull: 300.0 }),
    m("laser_1", Slot::Weapon, "Лазер I", Effect::Weapon { damage: 8.0, rate: 4.0, lock: false }),
    m("plasma_1", Slot::Weapon, "Плазменная пушка I", Effect::Weapon { damage: 20.0, rate: 1.5, lock: false }),
    m("rockets_1", Slot::Weapon, "Ракеты I", Effect::Weapon { damage: 60.0, rate: 0.25, lock: true }),
    m("cargo_1", Slot::Utility, "Трюм I", Effect::Cargo { cells: 27 }),
    m("drill_1", Slot::Utility, "Бур I", Effect::Drill { range: 32.0, power: 1.0 }),
];

pub fn get(id: &str) -> Option<&'static Module> {
    MODULES.iter().find(|m| m.id.eq_ignore_ascii_case(id))
}

/// Короткое описание действия модуля (для /ship info).
pub fn describe(m: &Module) -> String {
    match m.fx {
        Effect::Engine { speed, boost, turn } => format!("скорость {speed}, форсаж {boost} б/с, поворот ×{turn}"),
        Effect::Warp { charge, cooldown } => format!("зарядка {charge} с, перезарядка {cooldown} с"),
        Effect::Shield { cap, regen } => format!("щит {cap}, +{regen}/с"),
        Effect::Armor { hull } => format!("+{hull} к прочности"),
        Effect::Weapon { damage, rate, lock } => format!("урон {damage}, {rate} выстр/с{}", if lock { ", захват цели" } else { "" }),
        Effect::Cargo { cells } => format!("{cells} ячеек"),
        Effect::Drill { range, power } => format!("добыча астероидов: луч {range} блоков, мощность ×{power} (ЛКМ в корабле)"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn table() {
        assert_eq!(MODULES.len(), 16);
        assert_eq!(get("WARP_2").unwrap().slot, Slot::Warp);
        assert!(get("nope").is_none());
        assert!(matches!(get("drill_1").unwrap().fx, Effect::Drill { range, power } if range == 32.0 && power == 1.0));
        assert_eq!(get("drill_1").unwrap().slot, Slot::Utility);
        assert_eq!(get("cargo_1").unwrap().slot, Slot::Utility);
        // id уникальны
        for (i, a) in MODULES.iter().enumerate() {
            assert!(MODULES[i + 1..].iter().all(|b| b.id != a.id), "повтор {}", a.id);
        }
    }
}
