//! Какой блок ставится (docs/PORT-26.md §2 «Установка блоков»): по предмету в руке, грани и точке клика, взгляду игрока.
//! Сейчас — правила основных видов по образцу ванили (getStateForPlacement): ступеньки, плиты (вкл. двойную), брёвна/столбы
//! по оси, блоки «лицом к игроку» (печь, сундук…), шестисторонние (раздатчик, наблюдатель…), факелы/кнопки/рычаги на стене,
//! двери в два блока, люки. TODO: снять справочник установки с самой игры, как docs/PLACING.md для 1.8.9.

use std::collections::BTreeMap;

use azalea_core::{direction::Direction, position::BlockPos};

use crate::blocks::{self, canon, split};

/// Сторона света, куда смотрит игрок (по горизонтали): yaw 0 — юг, 90 — запад, 180 — север, 270 — восток.
pub fn horizontal(yaw: f32) -> &'static str {
    match (((yaw.rem_euclid(360.0) + 45.0) / 90.0) as i32) & 3 {
        0 => "south",
        1 => "west",
        2 => "north",
        _ => "east",
    }
}
fn opposite(d: &str) -> &'static str {
    match d {
        "north" => "south",
        "south" => "north",
        "east" => "west",
        "west" => "east",
        "up" => "down",
        _ => "up",
    }
}
pub fn dir_name(d: Direction) -> &'static str {
    match d {
        Direction::Down => "down",
        Direction::Up => "up",
        Direction::North => "north",
        Direction::South => "south",
        Direction::West => "west",
        Direction::East => "east",
    }
}
pub fn offset(p: BlockPos, d: Direction) -> BlockPos {
    let (x, y, z) = match d {
        Direction::Down => (0, -1, 0),
        Direction::Up => (0, 1, 0),
        Direction::North => (0, 0, -1),
        Direction::South => (0, 0, 1),
        Direction::West => (-1, 0, 0),
        Direction::East => (1, 0, 0),
    };
    BlockPos::new(p.x + x, p.y + y, p.z + z)
}

/// Можно ли поставить поверх (трава, вода, воздух — как `canBeReplaced`).
pub fn replaceable(name: &str) -> bool {
    let b = name.split('[').next().unwrap_or(name);
    matches!(
        b,
        "minecraft:air" | "minecraft:cave_air" | "minecraft:void_air" | "minecraft:short_grass" | "minecraft:tall_grass" | "minecraft:fern"
            | "minecraft:large_fern" | "minecraft:water" | "minecraft:lava" | "minecraft:snow" | "minecraft:vine" | "minecraft:dead_bush"
            | "minecraft:seagrass" | "minecraft:fire" | "minecraft:structure_void" | "minecraft:light"
    )
}

/// Предмет → блок (у большинства имя то же; у некоторых — своё).
fn item_block(item: &str) -> Option<String> {
    let alias = match item {
        "minecraft:redstone" => "minecraft:redstone_wire",
        "minecraft:string" => "minecraft:tripwire",
        "minecraft:wheat_seeds" => "minecraft:wheat",
        "minecraft:carrot" => "minecraft:carrots",
        "minecraft:potato" => "minecraft:potatoes",
        "minecraft:beetroot_seeds" => "minecraft:beetroots",
        "minecraft:glow_berries" => "minecraft:cave_vines",
        "minecraft:sweet_berries" => "minecraft:sweet_berry_bush",
        _ => item,
    };
    blocks::get().id(alias).map(|_| alias.to_string())
}

/// Что поставить. `clicked` — блок, по которому кликнули, `at_name` — что сейчас в месте установки;
/// `hit_y` — доля высоты точки клика в блоке (0..1). Возвращает список (позиция, имя) — у двери два блока.
pub fn place(
    item: &str,
    clicked_pos: BlockPos,
    clicked: &str,
    face: Direction,
    hit_y: f64,
    yaw: f32,
    pitch: f32,
    get: &dyn Fn(BlockPos) -> String,
) -> Option<Vec<(BlockPos, String)>> {
    let block = item_block(item)?;
    let bname = block.as_str();
    // плита в плиту — двойная
    if bname.ends_with("_slab") && clicked.starts_with(&format!("{bname}[")) {
        let p = split(clicked)?.1;
        let t = p.get("type").map(String::as_str);
        if (t == Some("bottom") && face == Direction::Up) || (t == Some("top") && face == Direction::Down) {
            let mut q = p.clone();
            q.insert("type".into(), "double".into());
            return Some(vec![(clicked_pos, canon(bname, &q))]);
        }
    }
    let pos = if replaceable(clicked) { clicked_pos } else { offset(clicked_pos, face) };
    if !replaceable(&get(pos)) {
        return None;
    }
    let def = blocks::get().id(bname).and_then(|id| blocks::get().name(id)).map(str::to_string)?;
    let mut pr: BTreeMap<String, String> = split(&def)?.1;
    let look = horizontal(yaw);
    let top_half = face == Direction::Down || (face != Direction::Up && hit_y > 0.5);
    let set = |pr: &mut BTreeMap<String, String>, k: &str, v: &str| {
        if pr.contains_key(k) {
            pr.insert(k.into(), v.into());
        }
    };
    if pr.contains_key("waterlogged") {
        let water = get(pos).starts_with("minecraft:water");
        pr.insert("waterlogged".into(), water.to_string());
    }
    let mut name = bname.to_string();
    if bname.ends_with("_stairs") {
        set(&mut pr, "facing", look);
        set(&mut pr, "half", if top_half { "top" } else { "bottom" });
    } else if bname.ends_with("_slab") {
        set(&mut pr, "type", if top_half { "top" } else { "bottom" });
    } else if bname.ends_with("_door") {
        set(&mut pr, "facing", look);
        set(&mut pr, "half", "lower");
        let up = BlockPos::new(pos.x, pos.y + 1, pos.z);
        if !replaceable(&get(up)) {
            return None;
        }
        let lower = canon(bname, &pr);
        let mut upr = pr.clone();
        upr.insert("half".into(), "upper".into());
        return Some(vec![(pos, lower), (up, canon(bname, &upr))]);
    } else if bname.ends_with("_trapdoor") {
        set(&mut pr, "facing", opposite(look));
        set(&mut pr, "half", if top_half { "top" } else { "bottom" });
    } else if bname.ends_with("_torch") || bname == "minecraft:torch" {
        if face != Direction::Up && face != Direction::Down {
            // на стену — отдельный блок «настенный факел»
            let wall = bname.replace("torch", "wall_torch");
            if let Some(id) = blocks::get().id(&format!("{wall}[facing={}]", dir_name(face))) {
                return Some(vec![(pos, blocks::get().name(id)?.to_string())]);
            }
        }
    } else if pr.contains_key("face") {
        // кнопки, рычаги: пол/потолок/стена
        let f = match face {
            Direction::Up => "floor",
            Direction::Down => "ceiling",
            _ => "wall",
        };
        set(&mut pr, "face", f);
        set(&mut pr, "facing", if f == "wall" { dir_name(face) } else { look });
    } else if pr.contains_key("axis") {
        let a = match face {
            Direction::Up | Direction::Down => "y",
            Direction::North | Direction::South => "z",
            _ => "x",
        };
        set(&mut pr, "axis", a);
    } else if let Some(f) = pr.get("facing").cloned() {
        // шестисторонние (раздатчик, наблюдатель, поршень) — по взгляду с учётом наклона; прочие — лицом к игроку
        let six = ["up", "down"].iter().any(|v| blocks::get().id(&format!("{bname}[facing={v}]")).is_some());
        let v = if six && pitch > 45.0 {
            "up"
        } else if six && pitch < -45.0 {
            "down"
        } else {
            opposite(look)
        };
        let _ = f;
        set(&mut pr, "facing", v);
    }
    name = canon(&name, &pr);
    blocks::get().id(&name)?;
    Some(vec![(pos, name)])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn yaw_to_side() {
        assert_eq!(horizontal(0.0), "south");
        assert_eq!(horizontal(90.0), "west");
        assert_eq!(horizontal(180.0), "north");
        assert_eq!(horizontal(-90.0), "east");
        assert_eq!(horizontal(359.0), "south");
    }

    #[test]
    fn stairs_slabs_logs_doors() {
        if !blocks::data_dir().join("blocks.json").is_file() {
            return;
        }
        let air = |_| "minecraft:air".to_string();
        let p = BlockPos::new(0, 4, 0);
        let st = place("minecraft:oak_stairs", p, "minecraft:stone", Direction::Up, 1.0, 180.0, 0.0, &air).unwrap();
        assert_eq!(st[0].0, BlockPos::new(0, 5, 0));
        assert!(st[0].1.contains("facing=north") && st[0].1.contains("half=bottom"), "{}", st[0].1);
        let sl = place("minecraft:oak_slab", p, "minecraft:stone", Direction::North, 0.8, 0.0, 0.0, &air).unwrap();
        assert!(sl[0].1.contains("type=top"));
        let dbl = place("minecraft:oak_slab", p, "minecraft:oak_slab[type=bottom,waterlogged=false]", Direction::Up, 0.5, 0.0, 0.0, &air).unwrap();
        assert_eq!(dbl[0], (p, "minecraft:oak_slab[type=double,waterlogged=false]".into()));
        let log = place("minecraft:oak_log", p, "minecraft:stone", Direction::East, 0.5, 0.0, 0.0, &air).unwrap();
        assert!(log[0].1.contains("axis=x"));
        let door = place("minecraft:oak_door", p, "minecraft:stone", Direction::Up, 1.0, 90.0, 0.0, &air).unwrap();
        assert_eq!(door.len(), 2);
        assert!(door[1].1.contains("half=upper") && door[1].1.contains("facing=west"));
        let furnace = place("minecraft:furnace", p, "minecraft:stone", Direction::Up, 1.0, 0.0, 0.0, &air).unwrap();
        assert!(furnace[0].1.contains("facing=north"), "{}", furnace[0].1);
        let torch = place("minecraft:torch", p, "minecraft:stone", Direction::East, 0.5, 0.0, 0.0, &air).unwrap();
        assert!(torch[0].1.starts_with("minecraft:wall_torch[facing=east"), "{}", torch[0].1);
    }
}
