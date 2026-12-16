//! Свои блоки — тот же список, что у загрузчика (loader/res/mc189_blocks.txt, вшит при сборке):
//! какие id можно ставить, какие непрозрачны и как выбрать meta при установке (поворот, половинка полублока).
use std::sync::OnceLock;

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Kind {
    Cube,
    Pillar,
    Facing,
    Slab,
    Stairs,
    Plant,
    /// забор, стена, панель/решётка: meta всегда 0, соединения считает клиент
    Fence,
    /// калитка: meta = поворот (0 юг, 1 запад, 2 север, 3 восток) | 4 открыта | 8 запитана
    Gate,
    /// люк: meta = стена (0 север, 1 юг, 2 запад, 3 восток) | 4 открыт | 8 верхняя половинка
    Trapdoor,
    /// дверь (класс BlockDoor игры), нижняя половинка: meta = (направление взгляда + 1) & 3 (0 юг, 1 запад, 2 север, 3 восток) | 4 открыта;
    /// верхняя: 8 | 1 петли справа | 2 запитана
    Door,
    /// кнопка (BlockButton): meta = грань 0 вниз, 1 восток, 2 запад, 3 юг, 4 север, 5 вверх | 8 нажата
    Button,
    /// нажимная плита, ковёр, свеча и прочий декор с фиксированной формой: meta всегда 0, непрозрачными не бывают
    Flat,
    /// факел (BlockTorch игры): meta 5 стоит, 1 восток, 2 запад, 3 юг, 4 север — как кнопка, но «вниз» (потолок) не бывает
    Torch,
    /// шесть направлений (стержень, ловец молний, друзы): meta = индекс EnumFacing (0 вниз, 1 вверх, 2 север, 3 юг, 4 запад, 5 восток) = грань клика
    Dir,
    /// то же, но лицом к игроку по сторонам света (станок каменщика): meta 2 север, 3 юг, 4 запад, 5 восток
    DirH,
    /// фонарь: meta 0 висит (клик по нижней грани), 1 стоит
    Lantern,
    /// веер коралла: meta 1 на полу, 2..5 на стене (в какую сторону смотрит)
    Fan,
    /// двухэтажное растение: meta 0 нижняя, 8 верхняя (ставится и ломается парой, как дверь)
    Tall,
    /// поворот на 16 положений (таблички 26.3): meta = поворот, лицом к игроку, как у таблички игры
    Rot16,
}

#[derive(Clone, Copy)]
pub struct Def {
    pub kind: Kind,
    pub opaque: bool,
}

const LIST: &str = include_str!("../../loader/res/mc189_blocks.txt");

/// Звук установки блока (пакет 0x29): имя, громкость, высота — как в 1.8.9 (ItemBlock: (громкость + 1) / 2,
/// высота × 0,8). Свои блоки — группа звуков свежей версии (11-е поле списка, make_modern_sounds.py) или звук
/// по материалу; ванильные — звуковой тип блока 1.8.9.
pub fn place_sound(state: u16) -> (String, f32, f32) {
    static T: OnceLock<std::collections::HashMap<u16, (String, String)>> = OnceLock::new();
    let t = T.get_or_init(|| {
        let mut m = std::collections::HashMap::new();
        for line in LIST.lines() {
            let p: Vec<&str> = line.trim().split(';').collect();
            if let (Some(id), Some(mat)) = (p.first().and_then(|v| v.parse::<u16>().ok()), p.get(8)) {
                m.insert(id, (mat.to_string(), p.get(10).copied().unwrap_or("").to_string()));
            }
        }
        m
    });
    let id = state >> 4;
    let vanilla = |kind: &str| -> (String, f32, f32) {
        match kind {
            "wood" => ("dig.wood".into(), 1.0, 0.8),
            "gravel" => ("dig.gravel".into(), 1.0, 0.8),
            "grass" => ("dig.grass".into(), 1.0, 0.8),
            "metal" => ("dig.stone".into(), 1.0, 1.2),
            "glass" => ("step.stone".into(), 1.0, 0.8),
            "cloth" => ("dig.cloth".into(), 1.0, 0.8),
            "sand" => ("dig.sand".into(), 1.0, 0.8),
            "snow" => ("dig.snow".into(), 1.0, 0.8),
            "anvil" => ("random.anvil_land".into(), 0.65, 0.8),
            "slime" => ("mob.slime.big".into(), 1.0, 0.8),
            _ => ("dig.stone".into(), 1.0, 0.8),
        }
    };
    if let Some((mat, snd)) = t.get(&id) {
        if !snd.is_empty() {
            return (format!("mc189s:block.{snd}.place"), 1.0, 0.8);
        }
        return vanilla(match mat.as_str() {
            "wood" => "wood",
            "metal" => "metal",
            "leaves" | "plant" => "grass",
            "glass" => "glass",
            "ground" => "gravel",
            "cloth" => "cloth",
            _ => "stone",
        });
    }
    vanilla(vanilla_sound(id))
}

/// Звуковой тип ванильного блока 1.8.9 (Block.registerBlocks: setStepSound).
fn vanilla_sound(id: u16) -> &'static str {
    match id {
        2 | 6 | 18 | 19 | 31 | 32 | 37..=40 | 46 | 59 | 83 | 106 | 110 | 111 | 141 | 142 | 161 | 170 | 175 => "grass",
        3 | 13 | 60 | 82 => "gravel",
        5 | 17 | 25 | 26 | 47 | 50 | 53 | 54 | 58 | 63 | 64 | 65 | 68 | 69 | 72 | 75 | 76 | 85..=86 | 91 | 93 | 94 | 96 | 99 | 100
        | 103 | 104 | 105 | 107 | 125 | 126 | 127 | 134..=136 | 143 | 146 | 149 | 150 | 151 | 162 | 163 | 164 | 176 | 177 | 178 | 183..=197 => "wood",
        12 | 88 => "sand",
        20 | 79 | 89 | 90 | 95 | 102 | 119 | 120 | 123 | 124 | 138 | 160 | 169 | 174 => "glass",
        27 | 28 | 41 | 42 | 52 | 57 | 66 | 71 | 101 | 133 | 137 | 152 | 154 | 157 | 167 | 210 | 211 => "metal",
        35 | 51 | 81 | 92 | 171 => "cloth",
        78 | 80 => "snow",
        145 => "anvil",
        165 => "slime",
        _ => "stone",
    }
}

fn table() -> &'static [Option<Def>; 4096] {
    static T: OnceLock<Box<[Option<Def>; 4096]>> = OnceLock::new();
    T.get_or_init(|| {
        let mut t = Box::new([None; 4096]);
        for line in LIST.lines() {
            let p: Vec<&str> = line.trim().split(';').collect();
            if p.len() < 5 {
                continue;
            }
            let Ok(id) = p[0].parse::<usize>() else { continue };
            let kind = match p.get(5).copied().unwrap_or("cube") {
                "pillar" => Kind::Pillar,
                "facing" | "model" => Kind::Facing, // model — модель Blockbench: ставится лицом к игроку
                "slab" => Kind::Slab,
                "stairs" => Kind::Stairs,
                "plant" => Kind::Plant,
                "fence" | "wall" | "pane" => Kind::Fence,
                "gate" => Kind::Gate,
                "trapdoor" => Kind::Trapdoor,
                "door" => Kind::Door,
                "button" => Kind::Button,
                "plate" | "carpet" | "decor" => Kind::Flat,
                "torch" => Kind::Torch,
                "dir" => Kind::Dir,
                "dirh" => Kind::DirH,
                "rot16" => Kind::Rot16,
                "lantern" => Kind::Lantern,
                "fan" => Kind::Fan,
                "tall" => Kind::Tall,
                "chain" => Kind::Pillar, // цепь: ось по грани, как у столба (meta 0 y, 1 x, 2 z), но с вырезами
                _ => Kind::Cube,
            };
            let solid = p.get(6).map_or(true, |l| *l == "solid") && p.get(5).copied() != Some("chain");
            if id < 4096 {
                t[id] = Some(Def { kind, opaque: solid && matches!(kind, Kind::Cube | Kind::Pillar | Kind::Facing) });
            }
        }
        t
    })
}

/// id → имя и имя → id (для команд: //set tuff_bricks)
fn names() -> &'static (Vec<(u16, String)>, std::collections::HashMap<String, u16>) {
    static N: OnceLock<(Vec<(u16, String)>, std::collections::HashMap<String, u16>)> = OnceLock::new();
    N.get_or_init(|| {
        let mut v = Vec::new();
        let mut m = std::collections::HashMap::new();
        for line in LIST.lines() {
            let p: Vec<&str> = line.trim().split(';').collect();
            if let (Some(id), Some(n)) = (p.first().and_then(|s| s.parse::<u16>().ok()), p.get(1)) {
                v.push((id, n.to_string()));
                m.insert(n.to_string(), id);
            }
        }
        (v, m)
    })
}

pub fn all_names() -> Vec<(u16, String)> {
    names().0.clone()
}

pub fn id_by_name(n: &str) -> Option<u16> {
    names().1.get(n).copied()
}

pub fn name(id: u16) -> Option<String> {
    names().0.iter().find(|(i, _)| *i == id).map(|(_, n)| n.clone())
}

pub fn get(id: u16) -> Option<Def> {
    table().get(id as usize).copied().flatten()
}

/// Вид блока, как он записан в списке: «gate», «carpet»… (Kind сводит похожие вместе).
pub fn shape(id: u16) -> Option<&'static str> {
    static T: OnceLock<std::collections::HashMap<u16, &'static str>> = OnceLock::new();
    T.get_or_init(|| LIST.lines().filter_map(|l| { let p: Vec<&str> = l.trim().split(';').collect(); Some((p.first()?.parse().ok()?, p.get(5).copied().unwrap_or("cube"))) }).collect()).get(&id).copied()
}

pub fn opaque(id: u16) -> bool {
    get(id).is_some_and(|d| d.opaque)
}

pub fn count() -> usize {
    table().iter().filter(|d| d.is_some()).count()
}

/// Горизонтальное направление взгляда как у игры: 0 юг, 1 запад, 2 север, 3 восток.
pub fn horizontal(yaw: f32) -> u16 {
    ((yaw as f64 * 4.0 / 360.0 + 0.5).floor() as i64 & 3) as u16
}

/// Правый клик по калитке/люку открывает или закрывает: новый meta или None, если блок так не открывается.
/// Калитка при открытии разворачивается по игроку, если он стоит с её лицевой стороны (как onBlockActivated игры).
pub fn toggle_meta(kind: Kind, meta: u16, yaw: f32) -> Option<u16> {
    match kind {
        Kind::Trapdoor => Some(meta ^ 4),
        // дверь: открывается нижняя половинка (верхняя берёт открытость у неё), у верхней 4 — не «открыта»
        Kind::Door if meta & 8 == 0 => Some(meta ^ 4),
        Kind::Gate => {
            if meta & 4 != 0 {
                Some(meta & !4)
            } else {
                let p = horizontal(yaw);
                let facing = if meta & 3 == (p + 2) & 3 { p } else { meta & 3 };
                Some((meta & 8) | 4 | facing)
            }
        }
        _ => None,
    }
}

/// Нажатая кнопка: meta с битом 8; сколько тиков держится (20 у камня, 30 у дерева — как BlockButton игры).
pub fn press_meta(meta: u16) -> Option<u16> {
    (meta & 8 == 0).then_some(meta | 8)
}

/// Смещение (dx, dz) по направлению игры: 0 юг (+z), 1 запад (−x), 2 север (−z), 3 восток (+x). «Справа» от взгляда look — step(look + 1), «слева» — step(look + 3).
pub fn step(dir: u16) -> (i32, i32) {
    [(0, 1), (-1, 0), (0, -1), (1, 0)][(dir & 3) as usize]
}

/// Петли справа? Как ItemDoor.placeDoor игры: «левый» сосед — по rotateYCCW, «правый» — по rotateY от направления взгляда.
/// Аргументы: сколько из двух клеток слева/справа (на уровне двери и выше) — полные блоки; есть ли слева/справа половинка двери.
pub fn hinge_right(left_solid: u8, right_solid: u8, left_door: bool, right_door: bool) -> bool {
    (left_door && !right_door) || right_solid > left_solid
}

/// meta нижней половинки двери по направлению взгляда (0 юг, 1 запад, 2 север, 3 восток).
pub fn door_lower(look: u16) -> u16 {
    (look + 1) & 3
}

/// Поворот на 90° по часовой (вид сверху) meta направленного блока (индекс EnumFacing): север 2 → восток 5 → юг 3 → запад 4; вверх/вниз не меняются.
pub fn rotate_dir(m: u16) -> u16 {
    match m {
        2 => 5,
        5 => 3,
        3 => 4,
        4 => 2,
        x => x,
    }
}

/// meta верхней половинки двери.
pub fn door_upper(hinge_right: bool) -> u16 {
    8 | hinge_right as u16
}

/// meta нового блока: грань, по которой кликнули (0 низ, 1 верх, 2 север, 3 юг, 4 запад, 5 восток),
/// высота точки клика в клетке (0..1) и поворот игрока. Должно совпадать с onBlockPlaced у Mc189* в загрузчике.
/// Поворот 0..15 лицом к игроку (как ItemSign игры: floor((yaw + 180) × 16 / 360 + 0.5) & 15).
pub fn rotation16(yaw: f32) -> u16 {
    ((((yaw + 180.0) * 16.0 / 360.0) + 0.5).floor() as i32 & 15) as u16
}

pub fn place_meta(kind: Kind, face: u8, hit_y: f32, yaw: f32) -> u16 {
    let top = face == 0 || (face != 1 && hit_y > 0.5);
    match kind {
        Kind::Pillar => match face {
            0 | 1 => 0,
            2 | 3 => 2,
            _ => 1,
        },
        Kind::Facing => (horizontal(yaw) + 2) & 3, // лицом к игроку
        Kind::Slab => top as u16,
        Kind::Door => door_lower(horizontal(yaw)),
        // факел: от грани клика наружу (низ — на пол), как у кнопки
        Kind::Torch => [5u16, 5, 4, 3, 2, 1][(face as usize).min(5)],
        Kind::Dir => face.min(5) as u16,
        // лицом к игроку: смотрит в сторону, противоположную взгляду (взгляд юг 0 → север 2, запад 1 → восток 5, север 2 → юг 3, восток 3 → запад 4)
        Kind::DirH => [2u16, 5, 3, 4][horizontal(yaw) as usize],
        Kind::Rot16 => rotation16(yaw),
        Kind::Lantern => (face != 0) as u16,
        Kind::Fan => if face == 0 { 1 } else { face.min(5) as u16 },
        Kind::Tall => 0,
        // кнопка смотрит наружу от грани, по которой кликнули: низ 0 (потолок), север 4, юг 3, запад 2, восток 1, верх 5 (пол)
        Kind::Button => [0u16, 5, 4, 3, 2, 1][(face as usize).min(5)],
        // калитка смотрит туда же, куда игрок (как onBlockPlaced игры)
        Kind::Gate => horizontal(yaw),
        // люк: грань, по которой кликнули (север 0, юг 1, запад 2, восток 3), верх — если клик выше середины
        Kind::Trapdoor => {
            let side = match face {
                2 => 0,
                3 => 1,
                4 => 2,
                5 => 3,
                _ => 0,
            };
            side | if (2..=5).contains(&face) && hit_y > 0.5 { 8 } else { 0 }
        }
        // как у ступенек игры: meta = 5 − индекс направления (восток 0, запад 1, юг 2, север 3), верх +4
        Kind::Stairs => [2u16, 1, 3, 0][horizontal(yaw) as usize] | if top { 4 } else { 0 },
        _ => 0,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn list_parses() {
        assert!(count() > 400);
        assert_eq!(get(200).unwrap().kind, Kind::Cube);
        assert!(opaque(200));
    }

    #[test]
    fn stairs_face_player() {
        // смотрит на юг (yaw 0) → ступеньки «facing=south» → meta 2
        assert_eq!(place_meta(Kind::Stairs, 1, 0.0, 0.0), 2);
        assert_eq!(place_meta(Kind::Stairs, 1, 0.0, 90.0), 1); // запад
        assert_eq!(place_meta(Kind::Stairs, 1, 0.0, 180.0), 3); // север
        assert_eq!(place_meta(Kind::Stairs, 1, 0.0, -90.0), 0); // восток
        assert_eq!(place_meta(Kind::Stairs, 0, 0.0, 0.0), 6); // по нижней грани — перевёрнутые
        assert_eq!(place_meta(Kind::Slab, 2, 0.7, 0.0), 1);
        assert_eq!(place_meta(Kind::Pillar, 4, 0.0, 0.0), 1);
    }

    #[test]
    fn fences_gates_trapdoors() {
        assert_eq!(place_meta(Kind::Fence, 1, 0.5, 90.0), 0);
        // калитка смотрит как игрок: юг 0, запад 1, север 2, восток 3
        assert_eq!(place_meta(Kind::Gate, 1, 0.0, 0.0), 0);
        assert_eq!(place_meta(Kind::Gate, 1, 0.0, 90.0), 1);
        assert_eq!(place_meta(Kind::Gate, 1, 0.0, 180.0), 2);
        assert_eq!(place_meta(Kind::Gate, 1, 0.0, -90.0), 3);
        // люк: по северной грани — 0, по восточной — 3, верх выше середины клика
        assert_eq!(place_meta(Kind::Trapdoor, 2, 0.2, 0.0), 0);
        assert_eq!(place_meta(Kind::Trapdoor, 3, 0.2, 0.0), 1);
        assert_eq!(place_meta(Kind::Trapdoor, 4, 0.9, 0.0), 2 | 8);
        assert_eq!(place_meta(Kind::Trapdoor, 5, 0.9, 0.0), 3 | 8);
        assert_eq!(place_meta(Kind::Trapdoor, 1, 0.9, 0.0), 0); // сверху/снизу люк не прижать
        // открывание
        assert_eq!(toggle_meta(Kind::Trapdoor, 1 | 8, 0.0), Some(1 | 8 | 4));
        assert_eq!(toggle_meta(Kind::Trapdoor, 4 | 1, 0.0), Some(1));
        assert_eq!(toggle_meta(Kind::Gate, 0, 0.0), Some(4)); // игрок смотрит на юг, калитка «на юг»: разворачивать не надо
        assert_eq!(toggle_meta(Kind::Gate, 2, 0.0), Some(4)); // калитка на север, игрок на юг: facing == противоположное → разворот на юг
        assert_eq!(toggle_meta(Kind::Gate, 2 | 8, 180.0), Some(4 | 2 | 8));
        assert_eq!(toggle_meta(Kind::Gate, 4 | 1, 0.0), Some(1));
        assert_eq!(toggle_meta(Kind::Cube, 0, 0.0), None);
    }

    #[test]
    fn doors_buttons_plates() {
        // дверь: взгляд на юг (0) → meta нижней 1; запад 1 → 2; север 2 → 3; восток 3 → 0
        assert_eq!(place_meta(Kind::Door, 1, 0.0, 0.0), 1);
        assert_eq!(place_meta(Kind::Door, 1, 0.0, 90.0), 2);
        assert_eq!(place_meta(Kind::Door, 1, 0.0, 180.0), 3);
        assert_eq!(place_meta(Kind::Door, 1, 0.0, -90.0), 0);
        assert_eq!(toggle_meta(Kind::Door, 2, 0.0), Some(2 | 4));
        assert_eq!(toggle_meta(Kind::Door, 2 | 4, 0.0), Some(2));
        assert_eq!(toggle_meta(Kind::Door, 8 | 1, 0.0), None); // верхняя половинка сама не открывается
        assert_eq!(door_upper(false), 8);
        assert_eq!(door_upper(true), 9);
        // петли: справа больше стены — петли справа; рядом дверь слева, справа нет — тоже справа (двойная дверь)
        assert!(!hinge_right(0, 0, false, false));
        assert!(hinge_right(1, 2, false, false));
        assert!(!hinge_right(2, 1, false, false));
        assert!(hinge_right(0, 0, true, false));
        assert!(!hinge_right(0, 0, true, true));
        // шаги: юг +z, запад −x, север −z, восток +x
        assert_eq!(step(0), (0, 1));
        assert_eq!(step(3), (1, 0));
        // кнопка: по грани клика
        assert_eq!(place_meta(Kind::Button, 0, 0.5, 0.0), 0);
        assert_eq!(place_meta(Kind::Button, 1, 0.5, 0.0), 5);
        assert_eq!(place_meta(Kind::Button, 2, 0.5, 0.0), 4);
        assert_eq!(place_meta(Kind::Button, 3, 0.5, 0.0), 3);
        assert_eq!(place_meta(Kind::Button, 4, 0.5, 0.0), 2);
        assert_eq!(place_meta(Kind::Button, 5, 0.5, 0.0), 1);
        assert_eq!(press_meta(4), Some(12));
        assert_eq!(press_meta(12), None);
        // плита и ковёр — всегда 0
        assert_eq!(place_meta(Kind::Flat, 1, 0.5, 90.0), 0);
    }

    #[test]
    fn torches_dirs_tall() {
        // факел: пол 5, север 4, юг 3, запад 2, восток 1; по нижней грани — на пол
        assert_eq!(place_meta(Kind::Torch, 1, 0.5, 0.0), 5);
        assert_eq!(place_meta(Kind::Torch, 2, 0.5, 0.0), 4);
        assert_eq!(place_meta(Kind::Torch, 3, 0.5, 0.0), 3);
        assert_eq!(place_meta(Kind::Torch, 4, 0.5, 0.0), 2);
        assert_eq!(place_meta(Kind::Torch, 5, 0.5, 0.0), 1);
        assert_eq!(place_meta(Kind::Torch, 0, 0.5, 0.0), 5);
        // шесть направлений: meta = грань клика
        for f in 0..6u8 {
            assert_eq!(place_meta(Kind::Dir, f, 0.5, 0.0), f as u16);
        }
        // фонарь: висит только под блоком
        assert_eq!(place_meta(Kind::Lantern, 0, 0.5, 0.0), 0);
        assert_eq!(place_meta(Kind::Lantern, 1, 0.5, 0.0), 1);
        assert_eq!(place_meta(Kind::Lantern, 3, 0.5, 0.0), 1);
        // веер: на пол или к стене
        assert_eq!(place_meta(Kind::Fan, 0, 0.5, 0.0), 1);
        assert_eq!(place_meta(Kind::Fan, 1, 0.5, 0.0), 1);
        assert_eq!(place_meta(Kind::Fan, 4, 0.5, 0.0), 4);
        // лицом к игроку: смотрит на юг (0) — блок «север» (2); на запад (90) — «восток» (5)
        assert_eq!(place_meta(Kind::DirH, 1, 0.0, 0.0), 2);
        assert_eq!(place_meta(Kind::DirH, 1, 0.0, 90.0), 5);
        assert_eq!(place_meta(Kind::DirH, 1, 0.0, 180.0), 3);
        assert_eq!(place_meta(Kind::DirH, 1, 0.0, -90.0), 4);
        assert_eq!(place_meta(Kind::Tall, 1, 0.5, 0.0), 0);
        assert_eq!(rotate_dir(2), 5);
        assert_eq!(rotate_dir(5), 3);
        assert_eq!(rotate_dir(3), 4);
        assert_eq!(rotate_dir(4), 2);
        assert_eq!(rotate_dir(1), 1);
    }
}
