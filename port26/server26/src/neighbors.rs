//! Связи с соседями (docs/PORT-26.md §5): забор, стекло/решётка, стена, ступеньки, сундук, снег на траве. В 1.8.9 их считал
//! клиент при отрисовке, в 26.x они хранятся в самом блоке. Правила — updateShape игры (FenceBlock, IronBarsBlock, WallBlock,
//! StairBlock, ChestBlock, SnowyBlock), а «к чему цепляется», «крепкая ли грань», «высокая ли сторона стены под этим блоком» —
//! не по памяти, а сняты с игры: `states26.txt` (loader26 Placing). Тест `same_as_game` сверяет с 4000 случаями из игры
//! (`neighbors26.txt`). Нужно и установке блока (place.rs: соседи после установки), и переводу карты.
//!
//! `server26 fix-neighbors <мир>` — пересчитать и записать изменённые кубы. Половины дверей, верх высоких растений и пары
//! сундуков при переводе — по-1.8.9 (там их хранили иначе).

use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::OnceLock;

use crate::{
    blocks::{self, canon, split, State},
    world::{Cube, Store},
};

/// Стороны как у игры (Direction.ordinal): вниз, вверх, север, юг, запад, восток.
pub const DIRS6: [(i32, i32, i32); 6] = [(0, -1, 0), (0, 1, 0), (0, 0, -1), (0, 0, 1), (-1, 0, 0), (1, 0, 0)];
pub const NAMES6: [&str; 6] = ["down", "up", "north", "south", "west", "east"];
pub fn opp(d: usize) -> usize {
    d ^ 1
}
/// север, восток, юг, запад → сторона (0..5) и обратно (битовые поля states26.txt идут в этом порядке)
const HORIZ: [usize; 4] = [2, 5, 3, 4];
fn horiz_index(d: usize) -> Option<usize> {
    HORIZ.iter().position(|&h| h == d)
}

/// Флаги состояний (states26.txt): см. шапку файла.
pub fn flags(id: State) -> u64 {
    static F: OnceLock<Vec<u64>> = OnceLock::new();
    let f = F.get_or_init(|| {
        let mut v = Vec::new();
        for l in include_str!("states26.txt").lines().filter(|l| !l.starts_with('#')) {
            let (i, h) = l.split_once(' ').unwrap();
            let i: usize = i.parse().unwrap();
            if v.len() <= i {
                v.resize(i + 1, 0);
            }
            v[i] = u64::from_str_radix(h, 16).unwrap();
        }
        v
    });
    f.get(id as usize).copied().unwrap_or(0)
}
fn bit(id: State, b: u32) -> bool {
    flags(id) >> b & 1 == 1
}
pub fn replaceable_id(id: State) -> bool {
    bit(id, 0)
}
pub fn water_source(id: State) -> bool {
    bit(id, 31)
}

pub fn name(id: State) -> &'static str {
    blocks::get().name(id).unwrap_or("minecraft:air")
}
pub fn block_of(id: State) -> &'static str {
    blocks::get().block_name(id).unwrap_or("minecraft:air")
}
pub fn prop(id: State, k: &str) -> Option<String> {
    split(name(id)).and_then(|x| x.1.get(k).cloned())
}
/// То же состояние с другими свойствами (None — такого нет).
pub fn with(id: State, kv: &[(&str, &str)]) -> Option<State> {
    let (b, mut p) = split(name(id))?;
    for (k, v) in kv {
        if !p.contains_key(*k) {
            return None;
        }
        p.insert((*k).into(), (*v).into());
    }
    blocks::get().id(&canon(&b, &p))
}

fn side_dir(d: &str) -> usize {
    NAMES6.iter().position(|x| *x == d).unwrap_or(2)
}
fn cw(d: usize) -> usize {
    match d {
        2 => 5,
        5 => 3,
        3 => 4,
        _ => 2,
    }
}
fn ccw(d: usize) -> usize {
    cw(cw(cw(d)))
}
fn axis_of(d: usize) -> usize {
    d / 2
}

pub fn chest_like(id: State) -> bool {
    matches!(prop(id, "type").as_deref(), Some("single" | "left" | "right")) && prop(id, "facing").is_some()
}
fn is_copper_chest(id: State) -> bool {
    block_of(id).ends_with("copper_chest")
}
/// ChestBlock.chestCanConnectTo: тот же блок; медные — любой медный.
pub fn chest_joins(s: State, n: State) -> bool {
    chest_like(n) && (block_of(s) == block_of(n) || (is_copper_chest(s) && is_copper_chest(n)))
}
/// ChestBlock.getConnectedDirection: левая половина — по часовой от взгляда, правая — против.
fn chest_link(id: State) -> Option<usize> {
    let f = side_dir(&prop(id, "facing")?);
    match prop(id, "type")?.as_str() {
        "left" => Some(cw(f)),
        "right" => Some(ccw(f)),
        _ => None,
    }
}

/// Инструмент нотного блока у состояния (NoteBlock.setInstrument): по блоку сверху (голова) или снизу.
pub fn note_instrument(above: State, below: State) -> &'static str {
    static NAMES: OnceLock<Vec<&'static str>> = OnceLock::new();
    let names = NAMES.get_or_init(|| {
        let l = include_str!("states26.txt").lines().find(|l| l.starts_with("# instruments:")).unwrap_or("");
        l.split(' ').skip(2).collect()
    });
    let ins = |id: State| (flags(id) >> 40 & 31) as usize;
    let i = if bit(above, 45) { ins(above) } else if bit(below, 45) { 0 } else { ins(below) };
    names.get(i).copied().unwrap_or("harp")
}

/// updateShape игры: блок `s` узнал, что с его стороны `d` теперь `n`; `at(сторона)` — соседи `s` (для ступенек и стены).
pub fn update_shape(s: State, d: usize, n: State, at: &dyn Fn(usize) -> State) -> State {
    let f = flags(s);
    let h = horiz_index(d);
    if f >> 33 & 1 == 1 || f >> 34 & 1 == 1 {
        // забор / стекло: сторона цепляется к соседу (биты соседа: деревянный забор 8.., незерский 12.., стекло 16..)
        let Some(k) = h else { return s };
        let base = if f >> 34 & 1 == 1 { 16 } else if f >> 32 & 1 == 1 { 8 } else { 12 };
        return with(s, &[(NAMES6[d], if bit(n, base + k as u32) { "true" } else { "false" })]).unwrap_or(s);
    }
    if f >> 35 & 1 == 1 {
        if d == 0 {
            return s;
        }
        let mut con = [false; 4];
        for (k, c) in con.iter_mut().enumerate() {
            *c = prop(s, NAMES6[HORIZ[k]]).is_some_and(|v| v != "none");
        }
        let top = if d == 1 { n } else { at(1) };
        if let Some(k) = h {
            con[k] = bit(n, 20 + k as u32);
        }
        let side: Vec<&str> = (0..4).map(|k| if !con[k] { "none" } else if bit(top, 26 + k as u32) { "tall" } else { "low" }).collect();
        // WallBlock.shouldRaisePost
        let up = if bit(top, 24) {
            true
        } else {
            let none = |k: usize| side[k] == "none";
            if (none(0) && none(1) && none(2) && none(3)) || none(0) != none(2) || none(1) != none(3) {
                true
            } else if (side[0] == "tall" && side[2] == "tall") || (side[1] == "tall" && side[3] == "tall") {
                false
            } else {
                bit(top, 25)
            }
        };
        return with(s, &[("north", side[0]), ("east", side[1]), ("south", side[2]), ("west", side[3]), ("up", if up { "true" } else { "false" })])
            .unwrap_or(s);
    }
    if f >> 36 & 1 == 1 {
        if h.is_none() {
            return s;
        }
        return with(s, &[("shape", stairs_shape(s, at))]).unwrap_or(s);
    }
    if chest_like(s) {
        let mut r = s;
        if chest_joins(s, n) && h.is_some() {
            let nt = prop(n, "type").unwrap_or_default();
            if prop(s, "type").as_deref() == Some("single") && nt != "single" && prop(s, "facing") == prop(n, "facing") && chest_link(n) == Some(opp(d)) {
                r = with(s, &[("type", if nt == "left" { "right" } else { "left" })]).unwrap_or(s);
            }
        } else if chest_link(s) == Some(d) {
            r = with(s, &[("type", "single")]).unwrap_or(s);
        }
        // CopperChestBlock: в паре медные сундуки берут блок соседа (окисление, воск)
        if is_copper_chest(s) && chest_joins(r, n) && chest_link(r) == Some(d) && block_of(n) != block_of(r) {
            let (_, p) = split(name(r)).unwrap_or_default();
            r = blocks::get().id(&canon(block_of(n), &p)).unwrap_or(r);
        }
        return r;
    }
    if let (Some(_), Some(fc)) = (prop(s, "in_wall"), prop(s, "facing")) {
        // FenceGateBlock: калитка опускается, если стена с любой стороны поперёк неё
        let fc = side_dir(&fc);
        if h.is_some() && axis_of(d) == axis_of(cw(fc)) {
            let wall = bit(n, 37) || bit(at(opp(d)), 37);
            return with(s, &[("in_wall", if wall { "true" } else { "false" })]).unwrap_or(s);
        }
        return s;
    }
    if prop(s, "instrument").is_some() && prop(s, "note").is_some() {
        if d > 1 {
            return s;
        }
        let (above, below) = if d == 1 { (n, at(0)) } else { (at(1), n) };
        return with(s, &[("instrument", note_instrument(above, below))]).unwrap_or(s);
    }
    if block_of(s).ends_with("campfire") && prop(s, "signal_fire").is_some() {
        // CampfireBlock: дым-сигнал над стогом сена
        if d != 0 {
            return s;
        }
        return with(s, &[("signal_fire", if block_of(n) == "minecraft:hay_block" { "true" } else { "false" })]).unwrap_or(s);
    }
    if d == 1 && prop(s, "snowy").is_some() {
        return with(s, &[("snowy", if bit(n, 30) { "true" } else { "false" })]).unwrap_or(s);
    }
    s
}

/// StairBlock.getStairsShape.
fn stairs_shape(s: State, at: &dyn Fn(usize) -> State) -> &'static str {
    let (Some(f), Some(half)) = (prop(s, "facing"), prop(s, "half")) else { return "straight" };
    let f = side_dir(&f);
    let stairs = |id: State| bit(id, 36);
    let take = |face: usize| {
        let n = at(face);
        !stairs(n) || prop(n, "facing").map(|x| side_dir(&x)) != Some(f) || prop(n, "half") != Some(half.clone())
    };
    let front = at(f);
    if stairs(front) && prop(front, "half") == Some(half.clone()) {
        let d1 = side_dir(&prop(front, "facing").unwrap_or_default());
        if axis_of(d1) != axis_of(f) && take(opp(d1)) {
            return if d1 == ccw(f) { "outer_left" } else { "outer_right" };
        }
    }
    let back = at(opp(f));
    if stairs(back) && prop(back, "half") == Some(half.clone()) {
        let d2 = side_dir(&prop(back, "facing").unwrap_or_default());
        if axis_of(d2) != axis_of(f) && take(d2) {
            return if d2 == ccw(f) { "inner_left" } else { "inner_right" };
        }
    }
    "straight"
}

/// Все связи заново: updateShape со всех сторон по очереди (вниз, вверх, север, юг, запад, восток), как сняты тесты.
pub fn shape_all(s: State, at: &dyn Fn(usize) -> State) -> State {
    let mut s = s;
    for d in 0..6 {
        s = update_shape(s, d, at(d), at);
    }
    s
}

/// Есть ли у блока связи с соседями, которые считает сервер.
pub fn has_links(id: State) -> bool {
    let f = flags(id);
    f >> 33 & 0xF != 0 || chest_like(id) || prop(id, "snowy").is_some() || prop(id, "in_wall").is_some() || prop(id, "note").is_some() || prop(id, "signal_fire").is_some()
}

type Pos = (i32, i32, i32);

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

/// Новое имя блока в `p` при переводе карты (None — не меняется).
fn recompute(lv: &Level, p: Pos, n: &str) -> Option<String> {
    let b = base_name(n).to_string();
    let mut pr = props(n);
    let at = |dx: i32, dy: i32, dz: i32| lv.get((p.0 + dx, p.1 + dy, p.2 + dz));
    let id = blocks::get().id(n)?;
    if has_links(id) {
        let near = |d: usize| {
            let (dx, dy, dz) = DIRS6[d];
            blocks::get().id(&at(dx, dy, dz)).unwrap_or(0)
        };
        let new = shape_all(id, &near);
        return Some(name(new).to_string()).filter(|x| x != n);
    }
    if b.ends_with("door") && pr.contains_key("hinge") {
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
    } else if pr.get("half").map(String::as_str) == Some("upper") && !b.ends_with("door") && !bit(id, 36) {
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
        let (dx, _, dz) = DIRS6[cw(side_dir(&f))];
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
    let interesting = |n: &str| blocks::get().id(n).is_some_and(has_links) || props(n).contains_key("half");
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

    /// updateShape как у игры: 4000 случаев из neighbors26.txt (loader26 Placing).
    #[test]
    fn same_as_game() {
        if !have_data() {
            return;
        }
        let (mut n, mut bad) = (0, Vec::new());
        for l in include_str!("neighbors26.txt").lines().filter(|l| !l.starts_with('#')) {
            let part: Vec<&str> = l.split(" | ").collect();
            let c: State = part[0].parse().unwrap();
            let nb: Vec<State> = part[1].split(' ').map(|x| x.parse().unwrap()).collect();
            let want: State = part[2].parse().unwrap();
            let at = |d: usize| nb[d];
            let mut s = c;
            for (d, &x) in nb.iter().enumerate() {
                s = update_shape(s, d, x, &at);
            }
            n += 1;
            if s != want {
                bad.push(format!("{} | {:?}\n   игра {}\n сервер {}", name(c), nb.iter().map(|&x| name(x)).collect::<Vec<_>>(), name(want), name(s)));
            }
        }
        assert!(bad.is_empty(), "не совпало {} из {n}:\n{}", bad.len(), bad.iter().take(8).cloned().collect::<Vec<_>>().join("\n"));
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
