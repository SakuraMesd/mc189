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
}

#[derive(Clone, Copy)]
pub struct Def {
    pub kind: Kind,
    pub opaque: bool,
}

const LIST: &str = include_str!("../../loader/res/mc189_blocks.txt");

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
                _ => Kind::Cube,
            };
            let solid = p.get(6).map_or(true, |l| *l == "solid");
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

pub fn id_by_name(n: &str) -> Option<u16> {
    names().1.get(n).copied()
}

pub fn name(id: u16) -> Option<String> {
    names().0.iter().find(|(i, _)| *i == id).map(|(_, n)| n.clone())
}

pub fn get(id: u16) -> Option<Def> {
    table().get(id as usize).copied().flatten()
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

/// meta нового блока: грань, по которой кликнули (0 низ, 1 верх, 2 север, 3 юг, 4 запад, 5 восток),
/// высота точки клика в клетке (0..1) и поворот игрока. Должно совпадать с onBlockPlaced у Mc189* в загрузчике.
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
}
