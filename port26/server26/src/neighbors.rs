//! Связи с соседями после перевода карты (docs/PORT-26.md §5). В 1.8.9 их считал клиент при отрисовке, в 26.x они
//! хранятся в самом блоке — без пересчёта заборы стоят столбиками, ступеньки без углов, сундуки одиночные.
//! Правила повторяют ванильные (FenceBlock, WallBlock, IronBarsBlock, StairBlock, ChestBlock, DoorBlock,
//! DoublePlantBlock); «полный ли сосед» — по формам столкновения 26.4.1 из azalea (сняты с игры).
//!
//! `server26 fix-neighbors <мир>` — пересчитать и записать изменённые кубы.

use std::collections::{BTreeMap, HashMap, HashSet};

use azalea_physics_collision::BlockWithShape;

use crate::{
    blocks::{self, canon, split},
    world::{Cube, Store},
};

type Pos = (i32, i32, i32);
const DIRS: [(&str, i32, i32); 4] = [("north", 0, -1), ("east", 1, 0), ("south", 0, 1), ("west", -1, 0)];

fn dir_vec(d: &str) -> (i32, i32) {
    DIRS.iter().find(|x| x.0 == d).map(|x| (x.1, x.2)).unwrap_or((0, 0))
}
fn cw(d: &str) -> &'static str {
    match d {
        "north" => "east",
        "east" => "south",
        "south" => "west",
        _ => "north",
    }
}
fn ccw(d: &str) -> &'static str {
    match d {
        "north" => "west",
        "west" => "south",
        "south" => "east",
        _ => "north",
    }
}
fn opposite(d: &str) -> &'static str {
    cw(cw(d))
}
fn axis(d: &str) -> char {
    if d == "north" || d == "south" { 'z' } else { 'x' }
}

/// Блок по позиции: кубы мира, вне них — генератор (`base`).
struct Level<'a> {
    store: &'a Store,
    base: &'a dyn Fn(Pos) -> &'static str,
    /// уже пересчитанные в этом проходе (чтобы стены/ступеньки видели новых соседей)
    changed: HashMap<Pos, String>,
}

impl Level<'_> {
    fn get(&self, p: Pos) -> String {
        if let Some(n) = self.changed.get(&p) {
            return n.clone();
        }
        let k = (p.0 >> 4, p.1 >> 4, p.2 >> 4);
        match self.store.cubes.get(&k) {
            Some(c) => {
                let i = ((p.1 & 15) << 8 | (p.2 & 15) << 4 | (p.0 & 15)) as usize;
                c.palette[c.idx[i] as usize].clone()
            }
            None => (self.base)(p).to_string(),
        }
    }
}

fn base_name(n: &str) -> &str {
    n.split('[').next().unwrap_or(n)
}
fn props(n: &str) -> BTreeMap<String, String> {
    split(n).map(|x| x.1).unwrap_or_default()
}

/// Сосед даёт «крепкую грань»: полный куб по форме столкновения и не исключение (листва, тыквы, ящики шалкера…).
fn sturdy(n: &str) -> bool {
    let b = base_name(n);
    if b.ends_with("_leaves") || b.ends_with("shulker_box") || matches!(b, "minecraft:barrier" | "minecraft:carved_pumpkin" | "minecraft:jack_o_lantern" | "minecraft:melon" | "minecraft:pumpkin") {
        return false;
    }
    let Some(id) = blocks::get().id(n) else { return false };
    azalea_block::BlockState::try_from(id).map(|s| s.is_collision_shape_full()).unwrap_or(false)
}

fn is_fence(n: &str) -> bool {
    base_name(n).ends_with("_fence")
}
fn is_gate(n: &str) -> bool {
    base_name(n).ends_with("_fence_gate")
}
fn is_wall(n: &str) -> bool {
    let p = props(n);
    base_name(n).ends_with("_wall") && p.contains_key("up")
}
fn is_pane(n: &str) -> bool {
    let b = base_name(n);
    b.ends_with("glass_pane") || b.ends_with("_bars") || b == "minecraft:iron_bars"
}
fn is_stairs(n: &str) -> bool {
    base_name(n).ends_with("_stairs")
}
/// Калитка соединяется со стороной `d`, если она поперёк этого направления.
fn gate_joins(n: &str, d: &str) -> bool {
    is_gate(n) && props(n).get("facing").is_some_and(|f| axis(f) == axis(cw(d)))
}

/// Новое имя блока в `p` (None — не меняется).
fn recompute(lv: &Level, p: Pos, n: &str) -> Option<String> {
    let b = base_name(n).to_string();
    let mut pr = props(n);
    let at = |dx: i32, dy: i32, dz: i32| lv.get((p.0 + dx, p.1 + dy, p.2 + dz));
    if is_fence(n) {
        let wooden = b != "minecraft:nether_brick_fence";
        for (d, dx, dz) in DIRS {
            let o = at(dx, 0, dz);
            let same = is_fence(&o) && ((base_name(&o) != "minecraft:nether_brick_fence") == wooden);
            pr.insert(d.into(), (same || gate_joins(&o, d) || sturdy(&o)).to_string());
        }
    } else if is_pane(n) {
        for (d, dx, dz) in DIRS {
            let o = at(dx, 0, dz);
            pr.insert(d.into(), (is_pane(&o) || is_wall(&o) || sturdy(&o)).to_string());
        }
    } else if is_wall(n) {
        let above = at(0, 1, 0);
        let mut con = HashMap::new();
        for (d, dx, dz) in DIRS {
            let o = at(dx, 0, dz);
            con.insert(d, is_wall(&o) || is_pane(&o) || gate_joins(&o, d) || sturdy(&o));
        }
        for (d, _, _) in DIRS {
            let tall = con[d] && (sturdy(&above) || (is_wall(&above) && props(&above).get(d).is_some_and(|v| v != "none")));
            pr.insert(d.into(), if !con[d] { "none" } else if tall { "tall" } else { "low" }.into());
        }
        let straight = (con["north"] && con["south"] && !con["east"] && !con["west"]) || (con["east"] && con["west"] && !con["north"] && !con["south"]);
        let up = !straight || (is_wall(&above) && props(&above).get("up").is_some_and(|v| v == "true"));
        pr.insert("up".into(), up.to_string());
    } else if is_stairs(n) {
        let (Some(f), Some(h)) = (pr.get("facing").cloned(), pr.get("half").cloned()) else { return None };
        let rel = |d: &str| {
            let (dx, dz) = dir_vec(d);
            at(dx, 0, dz)
        };
        let take = |d: &str| {
            let o = rel(d);
            !is_stairs(&o) || props(&o).get("facing") != Some(&f) || props(&o).get("half") != Some(&h)
        };
        let mut shape = "straight";
        let back = rel(&f);
        if is_stairs(&back) && props(&back).get("half") == Some(&h) {
            let d1 = props(&back).get("facing").cloned().unwrap_or_default();
            if axis(&d1) != axis(&f) && take(opposite(&d1)) {
                shape = if d1 == ccw(&f) { "outer_left" } else { "outer_right" };
            }
        }
        if shape == "straight" {
            let front = rel(opposite(&f));
            if is_stairs(&front) && props(&front).get("half") == Some(&h) {
                let d2 = props(&front).get("facing").cloned().unwrap_or_default();
                if axis(&d2) != axis(&f) && take(&d2) {
                    shape = if d2 == ccw(&f) { "inner_left" } else { "inner_right" };
                }
            }
        }
        pr.insert("shape".into(), shape.into());
    } else if b.ends_with("door") && pr.contains_key("hinge") {
        // половины двери: у нижней — направление и открытость, у верхней — петли и питание (как в 1.8.9)
        let (other, upper) = if pr.get("half").map(String::as_str) == Some("upper") { (at(0, -1, 0), true) } else { (at(0, 1, 0), false) };
        if base_name(&other) == b {
            let op = props(&other);
            for k in if upper { ["facing", "open"] } else { ["hinge", "powered"] } {
                if let Some(v) = op.get(k) {
                    pr.insert(k.into(), v.clone());
                }
            }
        }
    } else if pr.get("half").map(String::as_str) == Some("upper") && !b.ends_with("door") && !is_stairs(n) {
        // верх высокого растения в 1.8.9 не знал, чей он: берёт вид у нижней половины
        let low = at(0, -1, 0);
        if props(&low).get("half").map(String::as_str) == Some("lower") && base_name(&low) != b {
            return valid(canon(base_name(&low), &{
                let mut q = props(&low);
                q.insert("half".into(), "upper".into());
                q
            }))
            .filter(|x| x != n);
        }
        return None;
    } else {
        return None;
    }
    valid(canon(&b, &pr)).filter(|x| x != n)
}

fn valid(n: String) -> Option<String> {
    blocks::get().id(&n).map(|_| n)
}

/// Двойные сундуки: одиночный сундук и такой же справа по часовой (одно направление) — LEFT и RIGHT, как ставит игра.
fn pair_chests(lv: &mut Level, cells: &[Pos]) -> usize {
    let mut done = HashSet::new();
    let mut n = 0;
    for &p in cells {
        if done.contains(&p) {
            continue;
        }
        let me = lv.get(p);
        let b = base_name(&me).to_string();
        if !(b == "minecraft:chest" || b == "minecraft:trapped_chest") {
            continue;
        }
        let pr = props(&me);
        let Some(f) = pr.get("facing").cloned() else { continue };
        let (dx, dz) = dir_vec(cw(&f));
        let q = (p.0 + dx, p.1, p.2 + dz);
        let other = lv.get(q);
        if base_name(&other) != b || props(&other).get("facing") != Some(&f) || done.contains(&q) {
            continue;
        }
        let set = |name: &str, t: &str| {
            let mut x = props(name);
            x.insert("type".into(), t.into());
            canon(&b, &x)
        };
        if let (Some(a), Some(c)) = (valid(set(&me, "left")), valid(set(&other, "right"))) {
            lv.changed.insert(p, a);
            lv.changed.insert(q, c);
            done.insert(p);
            done.insert(q);
            n += 1;
        }
    }
    n
}

/// Пересчитать связи во всём мире. Возвращает (сколько блоков изменено, сколько пар сундуков, изменённые кубы);
/// кубы правит на месте.
pub fn fix(store: &mut Store, base: &dyn Fn(Pos) -> &'static str) -> (usize, usize, HashSet<(i32, i32, i32)>) {
    // кандидаты — только блоки с соседскими связями (по палитре куба, без перебора чистых кубов)
    let interesting = |n: &str| {
        is_fence(n) || is_pane(n) || is_wall(n) || is_stairs(n) || base_name(n).ends_with("chest") || props(n).contains_key("half")
    };
    let mut cells: Vec<Pos> = Vec::new();
    for (&(cx, cy, cz), c) in &store.cubes {
        let want: Vec<bool> = c.palette.iter().map(|n| interesting(n)).collect();
        if !want.iter().any(|&w| w) {
            continue;
        }
        for (i, &pi) in c.idx.iter().enumerate() {
            if want[pi as usize] {
                cells.push((cx * 16 + (i & 15) as i32, cy * 16 + (i >> 8) as i32, cz * 16 + ((i >> 4) & 15) as i32));
            }
        }
    }
    cells.sort();
    let mut lv = Level { store, base, changed: HashMap::new() };
    let chests = pair_chests(&mut lv, &cells);
    // два прохода: стены и ступеньки смотрят на уже пересчитанных соседей
    for _ in 0..2 {
        for &p in &cells {
            let n = lv.get(p);
            if let Some(new) = recompute(&lv, p, &n) {
                lv.changed.insert(p, new);
            }
        }
    }
    let changed = std::mem::take(&mut lv.changed);
    let count = changed.len();
    let mut touched = HashSet::new();
    for (p, name) in changed {
        let k = (p.0 >> 4, p.1 >> 4, p.2 >> 4);
        touched.insert(k);
        let Some(c) = store.cubes.get_mut(&k) else { continue };
        let i = ((p.1 & 15) << 8 | (p.2 & 15) << 4 | (p.0 & 15)) as usize;
        let pi = match c.palette.iter().position(|x| *x == name) {
            Some(pi) => pi,
            None => {
                c.palette.push(name);
                c.palette.len() - 1
            }
        };
        c.idx[i] = pi as u16;
    }
    (count, chests, touched)
}

/// Генератор плоского мира SAO для соседей вне сохранённых кубов.
pub fn sao_flat(p: Pos) -> &'static str {
    match p.1 {
        0 => "minecraft:bedrock",
        1 | 2 => "minecraft:dirt",
        3 => "minecraft:grass_block[snowy=false]",
        _ => "minecraft:air",
    }
}

/// Записать все кубы мира (после `fix`).
pub fn save_all(store: &Store, touched: &HashSet<(i32, i32, i32)>) -> std::io::Result<()> {
    for k in touched {
        if let Some(c) = store.cubes.get(k) {
            std::fs::write(store.dir.join(format!("c.{}.{}.{}.bin", k.0, k.1, k.2)), Cube::encode(c))?;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn world(blocks: &[(Pos, &str)]) -> Store {
        let mut cubes: HashMap<(i32, i32, i32), Cube> = HashMap::new();
        for &(p, n) in blocks {
            let c = cubes.entry((p.0 >> 4, p.1 >> 4, p.2 >> 4)).or_insert_with(|| Cube { palette: vec!["minecraft:air".into()], idx: vec![0; 4096] });
            let pi = c.palette.iter().position(|x| x == n).unwrap_or_else(|| {
                c.palette.push(n.into());
                c.palette.len() - 1
            });
            c.idx[((p.1 & 15) << 8 | (p.2 & 15) << 4 | (p.0 & 15)) as usize] = pi as u16;
        }
        Store { dir: std::env::temp_dir(), cubes }
    }
    fn at(s: &Store, p: Pos) -> String {
        let c = &s.cubes[&(p.0 >> 4, p.1 >> 4, p.2 >> 4)];
        c.palette[c.idx[((p.1 & 15) << 8 | (p.2 & 15) << 4 | (p.0 & 15)) as usize] as usize].clone()
    }
    fn have_data() -> bool {
        crate::blocks::data_dir().join("blocks.json").is_file()
    }

    #[test]
    fn fences_panes_chests_stairs_doors() {
        if !have_data() {
            return;
        }
        let air = |_| "minecraft:air";
        let f = "minecraft:oak_fence[east=false,north=false,south=false,waterlogged=false,west=false]";
        let mut s = world(&[
            ((1, 5, 1), f),
            ((2, 5, 1), f),
            ((3, 5, 1), "minecraft:stone"),
            ((1, 7, 1), "minecraft:glass_pane[east=false,north=false,south=false,waterlogged=false,west=false]"),
            ((2, 7, 1), "minecraft:glass_pane[east=false,north=false,south=false,waterlogged=false,west=false]"),
            ((5, 5, 5), "minecraft:chest[facing=north,type=single,waterlogged=false]"),
            ((6, 5, 5), "minecraft:chest[facing=north,type=single,waterlogged=false]"),
            // угол: ступенька на север, сзади (севернее) — ступенька на восток → наружный угол
            ((8, 5, 8), "minecraft:oak_stairs[facing=north,half=bottom,shape=straight,waterlogged=false]"),
            ((8, 5, 7), "minecraft:oak_stairs[facing=east,half=bottom,shape=straight,waterlogged=false]"),
            ((10, 5, 10), "minecraft:oak_door[facing=east,half=lower,hinge=left,open=true,powered=false]"),
            ((10, 6, 10), "minecraft:oak_door[facing=north,half=upper,hinge=right,open=false,powered=false]"),
        ]);
        let (n, chests, touched) = fix(&mut s, &air);
        assert!(n > 0 && chests == 1 && !touched.is_empty());
        assert_eq!(at(&s, (1, 5, 1)), "minecraft:oak_fence[east=true,north=false,south=false,waterlogged=false,west=false]");
        assert_eq!(at(&s, (2, 5, 1)), "minecraft:oak_fence[east=true,north=false,south=false,waterlogged=false,west=true]");
        assert!(at(&s, (1, 7, 1)).contains("east=true"));
        assert!(at(&s, (5, 5, 5)).contains("type=left"));
        assert!(at(&s, (6, 5, 5)).contains("type=right"));
        assert!(at(&s, (8, 5, 8)).contains("shape=outer_right"), "{}", at(&s, (8, 5, 8)));
        assert!(at(&s, (10, 6, 10)).contains("facing=east") && at(&s, (10, 6, 10)).contains("open=true"));
        assert!(at(&s, (10, 5, 10)).contains("hinge=right"));
    }
}
