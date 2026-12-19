//! Какой блок ставится (docs/PORT-26.md §2 «Установка блоков»): то же, что поставит сама игра — справочник снят с её кода
//! (loader26 `Placing`, `--honoka-placing`, как docs/PLACING.md у 1.8.9), руками не правится:
//! - `placing26.txt`: что ставит предмет по грани × половине клика × 32 поворотам × 6 видам взгляда (запасные варианты —
//!   если прежний не устоит: факел на стене или на полу, кнопка…), что нужно блоку, чтобы стоять (опора с одной стороны —
//!   набор блоков), вторые клетки (дверь, кровать, высокое растение), достройка своего блока (плита в двойную, свечи, снег);
//! - `states26.txt` (neighbors.rs): что заменяемо, крепкие грани, связи с соседями.
//!
//! Связи поставленного блока и его соседей (забор, стекло, стена, ступеньки, сундук, снег на траве) — neighbors.rs, тоже по
//! данным игры; петли двери и пара сундука — по правилам игры (DoorBlock.getHinge, ChestBlock.getStateForPlacement).
//! Тест `same_as_game` сверяет с 4000 случайными установками игры (`placing26_test.txt`).
//! Не как в игре: игрок, стоящий в клетке, не мешает; редстоун не считается; блоки, которым нужна опора сразу с нескольких
//! сторон (лиана, лишайник, кактус, тростник, хорус, подвесные таблички…), сервер ставит без проверки опоры; головы на стене
//! выбирают сторону по первому незаменяемому соседу — сервер ставит их как в мире из одного блока клика.

use std::collections::HashMap;
use std::sync::OnceLock;

use azalea_core::{direction::Direction, position::BlockPos};

use crate::blocks::{self, State};
use crate::neighbors::{self as nb, block_of, prop, with, DIRS6};

/// Сторона света, куда смотрит игрок (по горизонтали): yaw 0 — юг, 90 — запад, 180 — север, 270 — восток.
pub fn horizontal(yaw: f32) -> &'static str {
    match (((yaw.rem_euclid(360.0) + 45.0) / 90.0) as i32) & 3 {
        0 => "south",
        1 => "west",
        2 => "north",
        _ => "east",
    }
}
pub fn dir_name(d: Direction) -> &'static str {
    nb::NAMES6[face_idx(d)]
}
fn face_idx(d: Direction) -> usize {
    match d {
        Direction::Down => 0,
        Direction::Up => 1,
        Direction::North => 2,
        Direction::South => 3,
        Direction::West => 4,
        Direction::East => 5,
    }
}
fn step(p: BlockPos, d: usize) -> BlockPos {
    let (x, y, z) = DIRS6[d];
    BlockPos::new(p.x + x, p.y + y, p.z + z)
}
pub fn offset(p: BlockPos, d: Direction) -> BlockPos {
    step(p, face_idx(d))
}

/// Можно ли поставить поверх (трава, вода, воздух — `canBeReplaced` игры, states26.txt).
pub fn replaceable(name: &str) -> bool {
    blocks::get().id(name).is_some_and(nb::replaceable_id)
}

#[derive(Clone, Copy)]
enum Merge {
    To(State),
    Fail,
    NotHere,
}

struct Data {
    /// таблица: отрезки (конец, варианты)
    tables: Vec<Vec<(u32, Vec<State>)>>,
    items: HashMap<String, usize>,
    /// (предмет, было, грань, половина, клик по нему же) → стало (None — не ставится; Some(None) у «n» — своим не заменить)
    merge: HashMap<(String, State, u8, u8, u8), Merge>,
    /// состояние → (сторона, набор); сторона −2 — никогда, −3 — сложно (не проверяем)
    rules: HashMap<State, (i32, usize)>,
    cats: Vec<Vec<(State, State)>>,
    extras: HashMap<State, Vec<((i32, i32, i32), State)>>,
}

fn data() -> &'static Data {
    static D: OnceLock<Data> = OnceLock::new();
    D.get_or_init(|| {
        let mut d = Data { tables: vec![], items: HashMap::new(), merge: HashMap::new(), rules: HashMap::new(), cats: vec![], extras: HashMap::new() };
        let list = |s: &str| -> Vec<State> { if s == "x" { vec![] } else { s.split('/').map(|x| x.parse().unwrap()).collect() } };
        for l in include_str!("placing26.txt").lines().filter(|l| !l.starts_with('#')) {
            let w: Vec<&str> = l.split(' ').collect();
            match w[0] {
                "T" => {
                    let mut runs = Vec::new();
                    let mut end = 0u32;
                    for r in &w[2..] {
                        let (n, v) = r.split_once('*').unwrap();
                        end += n.parse::<u32>().unwrap();
                        runs.push((end, list(v)));
                    }
                    assert_eq!(end, 2 * 6 * 2 * 32 * 6, "placing26.txt: таблица {}", w[1]);
                    d.tables.push(runs);
                }
                "I" => {
                    d.items.insert(w[1].to_string(), w[2].parse().unwrap());
                }
                "A" => {
                    let r = match w[6] {
                        "x" => Merge::Fail,
                        "n" => Merge::NotHere,
                        v => Merge::To(v.parse().unwrap()),
                    };
                    d.merge.insert((w[1].to_string(), w[2].parse().unwrap(), w[3].parse().unwrap(), w[4].parse().unwrap(), w[5].parse().unwrap()), r);
                }
                "R" => {
                    d.rules.insert(w[1].parse().unwrap(), (w[2].parse().unwrap(), w.get(3).map(|c| c.parse().unwrap()).unwrap_or(0)));
                }
                "K" => {
                    let c: usize = w[1].parse().unwrap();
                    let mut v = Vec::new();
                    for r in &w[2..] {
                        if *r == "-" {
                            continue;
                        }
                        let (a, b) = r.split_once('-').unwrap_or((r, r));
                        v.push((a.parse().unwrap(), b.parse().unwrap()));
                    }
                    if d.cats.len() <= c {
                        d.cats.resize(c + 1, vec![]);
                    }
                    d.cats[c] = v;
                }
                "E" => {
                    let mut v = Vec::new();
                    for c in &w[2..] {
                        let (p, s) = c.split_once('=').unwrap();
                        let p: Vec<i32> = p.split(',').map(|x| x.parse().unwrap()).collect();
                        v.push(((p[0], p[1], p[2]), s.parse().unwrap()));
                    }
                    d.extras.insert(w[1].parse().unwrap(), v);
                }
                _ => {}
            }
        }
        d
    })
}

/// Вид взгляда как Direction.orderedByNearest: место вертикали среди ближних направлений (0, 1, 2) × вверх (0..2) / вниз (3..5).
fn look_class(yaw: f32, pitch: f32) -> usize {
    let (f, g) = (pitch.to_radians(), -yaw.to_radians());
    let (h, i, j, k) = (f.sin(), f.cos(), g.sin(), g.cos());
    let (l, m, n) = (j.abs(), h.abs(), k.abs());
    let (o, p) = (l * i, n * i);
    let rank = if l > n {
        if m > o { 0 } else if p > m { 2 } else { 1 }
    } else if m > p {
        0
    } else if o > m {
        2
    } else {
        1
    };
    if h < 0.0 { rank } else { 3 + rank }
}

/// Мир установки: клетки игры плюс уже поставленное (в порядке изменения).
struct W<'a> {
    get: &'a dyn Fn(BlockPos) -> String,
    over: HashMap<BlockPos, State>,
    order: Vec<BlockPos>,
}
impl W<'_> {
    fn at(&self, p: BlockPos) -> State {
        self.over.get(&p).copied().unwrap_or_else(|| blocks::get().id(&(self.get)(p)).unwrap_or(0))
    }
    fn set(&mut self, p: BlockPos, s: State) {
        if self.over.insert(p, s).is_none() {
            self.order.push(p);
        }
    }
    /// Соседи узнают о новом блоке (updateNeighbourShapes игры: запад, восток, север, юг, низ, верх; дальше — по цепочке).
    fn notify(&mut self, p: BlockPos, s: State, depth: u32) {
        if depth > 64 {
            return;
        }
        for d in [4, 5, 2, 3, 0, 1] {
            let q = step(p, d);
            let n = self.at(q);
            if !nb::has_links(n) {
                continue;
            }
            let new = nb::update_shape(n, d ^ 1, s, &|k| self.at(step(q, k)));
            if new != n {
                self.set(q, new);
                self.notify(q, new, depth + 1);
            }
        }
    }
}

fn survives(d: &Data, s: State, pos: BlockPos, w: &W) -> bool {
    match d.rules.get(&s) {
        None => true,
        Some(&(-2, _)) => false,
        Some(&(dir, c)) if dir >= 0 => {
            let n = w.at(step(pos, dir as usize));
            d.cats.get(c).is_some_and(|v| v.binary_search_by(|&(a, b)| if b < n { std::cmp::Ordering::Less } else if a > n { std::cmp::Ordering::Greater } else { std::cmp::Ordering::Equal }).is_ok())
        }
        _ => true,
    }
}

/// Вторые клетки (дверь, кровать, высокое растение) у поставленного `s`: снятые с игры для варианта `cand`, со свойствами
/// итогового `s` (петли двери и т.п.), кроме тех, что поменял setPlacedBy (половина, часть кровати).
fn extras(d: &Data, cand: State, s: State) -> Vec<((i32, i32, i32), State)> {
    let Some(list) = d.extras.get(&s).or_else(|| d.extras.get(&cand)) else { return vec![] };
    list.iter()
        .map(|&(rel, e)| {
            if block_of(e) != block_of(s) {
                return (rel, e);
            }
            let (_, cp) = blocks::split(nb::name(cand)).unwrap_or_default();
            let (_, ep) = blocks::split(nb::name(e)).unwrap_or_default();
            let changed: Vec<(String, String)> = ep.iter().filter(|(k, v)| cp.get(*k) != Some(v)).map(|(k, v)| (k.clone(), v.clone())).collect();
            let kv: Vec<(&str, &str)> = changed.iter().map(|(k, v)| (k.as_str(), v.as_str())).collect();
            (rel, with(s, &kv).unwrap_or(e))
        })
        .collect()
}

fn side(name: &str) -> usize {
    nb::NAMES6.iter().position(|x| *x == name).unwrap_or(2)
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

/// Что поставить. `clicked` — блок, по которому кликнули; `hit` — точка клика от угла клетки `clicked_pos`.
/// Возвращает изменённые клетки: первая — поставленный блок, дальше вторые клетки и соседи, у которых поменялись связи.
pub fn place(
    item: &str,
    clicked_pos: BlockPos,
    clicked: &str,
    face: Direction,
    hit: (f64, f64, f64),
    yaw: f32,
    pitch: f32,
    get: &dyn Fn(BlockPos) -> String,
) -> Option<Vec<(BlockPos, String)>> {
    let d = data();
    let table = &d.tables[*d.items.get(item)?];
    let f = face_idx(face);
    let half = u8::from(hit.1 > 0.5);
    let mut w = W { get, over: HashMap::new(), order: vec![] };
    let clicked_id = w.at(clicked_pos);
    let _ = clicked;
    let key = |s: State, own: u8| (item.to_string(), s, f as u8, half, own);
    let merge = |s: State, own: u8| d.merge.get(&key(s, own)).copied();
    let (pos, target, merged, replace) = match merge(clicked_id, 1) {
        Some(Merge::To(s)) => (clicked_pos, clicked_id, Some(s), true),
        Some(Merge::Fail) => return None,
        m => {
            let replace = nb::replaceable_id(clicked_id) && !matches!(m, Some(Merge::NotHere));
            let pos = if replace { clicked_pos } else { step(clicked_pos, f) };
            let target = w.at(pos);
            match if replace { None } else { merge(target, 0) } {
                Some(Merge::To(s)) => (pos, target, Some(s), replace),
                Some(_) => return None,
                None if !nb::replaceable_id(target) => return None,
                None => (pos, target, None, replace),
            }
        }
    };
    let fits = |s: State, w: &W| survives(d, s, pos, w) && extras(d, s, s).iter().all(|&((x, y, z), _)| nb::replaceable_id(w.at(BlockPos::new(pos.x + x, pos.y + y, pos.z + z))));
    let (cand, mut main) = match merged {
        Some(s) => {
            if !fits(s, &w) {
                return None;
            }
            (s, s)
        }
        None => {
            let yb = ((yaw.rem_euclid(360.0) / 11.25) as usize).min(31);
            let idx = ((((replace as usize * 6 + f) * 2 + half as usize) * 32 + yb) * 6 + look_class(yaw, pitch)) as u32;
            let run = &table[table.partition_point(|r| r.0 <= idx)].1;
            let s = *run.iter().find(|&&s| fits(s, &w))?;
            let mut m = s;
            if prop(m, "waterlogged").is_some() {
                m = with(m, &[("waterlogged", if nb::water_source(target) { "true" } else { "false" })]).unwrap_or(m);
            }
            if block_of(m).ends_with("campfire") {
                // CampfireBlock.getStateForPlacement: в воде не горит
                m = with(m, &[("lit", if nb::water_source(target) { "false" } else { "true" })]).unwrap_or(m);
            }
            (s, m)
        }
    };
    let around = |w: &W, k: usize| w.at(step(pos, k));
    if block_of(main).ends_with("_concrete_powder") && merged.is_none() {
        // ConcretePowderBlock.getStateForPlacement: в воде или рядом с водой (не под крепкой гранью) — сразу бетон
        let water = |id: State| nb::flags(id) >> 38 & 1 == 1;
        // как у игры (touchesLiquid): вниз — только если вода в самой клетке
        let touches = (1..6).any(|k| {
            let n = around(&w, k);
            water(n) && !(nb::flags(n) >> (1 + (k ^ 1)) & 1 == 1)
        });
        if water(target) || touches {
            if let Some(c) = blocks::get().id(&block_of(main).replace("_concrete_powder", "_concrete")) {
                main = c;
            }
        }
    }
    if prop(main, "type").is_some() && prop(main, "facing").is_some() && matches!(prop(main, "type").as_deref(), Some("single")) && merged.is_none() {
        // ChestBlock.getStateForPlacement (не крадучись): пара — такой же одиночный сундук сбоку, смотрящий туда же
        let fc = side(&prop(main, "facing").unwrap_or_default());
        let partner = |dir: usize| {
            let n = around(&w, dir);
            (nb::chest_joins(main, n) && prop(n, "type").as_deref() == Some("single")).then(|| side(&prop(n, "facing").unwrap_or_default()))
        };
        let t = if partner(cw(fc)) == Some(fc) { "left" } else if partner(ccw(fc)) == Some(fc) { "right" } else { "single" };
        main = with(main, &[("type", t)]).unwrap_or(main);
    } else if nb::has_links(main) {
        main = nb::shape_all(main, &|k| around(&w, k));
    }
    if block_of(main).ends_with("_leaves") && prop(main, "distance").is_some() {
        // LeavesBlock.updateDistance: ближе всех к бревну через соседей
        let dist = (0..6).map(|k| (nb::flags(around(&w, k)) >> 46 & 7) as u32 + 1).min().unwrap_or(7).min(7);
        main = with(main, &[("distance", &dist.to_string())]).unwrap_or(main);
    }
    if prop(main, "hinge").is_some() && prop(main, "half").as_deref() == Some("lower") {
        main = with(main, &[("hinge", door_hinge(main, pos, clicked_pos, hit, &w))]).unwrap_or(main);
    }
    w.set(pos, main);
    w.notify(pos, main, 0);
    for (rel, e) in extras(d, cand, main) {
        let p = BlockPos::new(pos.x + rel.0, pos.y + rel.1, pos.z + rel.2);
        w.set(p, e);
        w.notify(p, e, 0);
    }
    let b = blocks::get();
    let out: Vec<(BlockPos, String)> = w
        .order
        .iter()
        .filter(|p| **p == pos || b.id(&get(**p)) != Some(w.over[*p]))
        .map(|p| (*p, nb::name(w.over[p]).to_string()))
        .collect();
    Some(out)
}

/// DoorBlock.getHinge: по полным соседям слева/справа (и над ними), по дверям рядом, иначе — по точке клика.
fn door_hinge(door: State, pos: BlockPos, clicked_pos: BlockPos, hit: (f64, f64, f64), w: &W) -> &'static str {
    let fc = side(&prop(door, "facing").unwrap_or_default());
    let up = step(pos, 1);
    let full = |p: BlockPos| nb::flags(w.at(p)) >> 7 & 1 == 1;
    let (l, r) = (ccw(fc), cw(fc));
    let i = -(full(step(pos, l)) as i32) - (full(step(up, l)) as i32) + (full(step(pos, r)) as i32) + (full(step(up, r)) as i32);
    let lower_door = |p: BlockPos| {
        let n = w.at(p);
        block_of(n) == block_of(door) && prop(n, "half").as_deref() == Some("lower")
    };
    let (ld, rd) = (lower_door(step(pos, l)), lower_door(step(pos, r)));
    if (!ld || rd) && i <= 0 {
        if (!rd || ld) && i >= 0 {
            let (sx, _, sz) = DIRS6[fc];
            let hx = clicked_pos.x as f64 + hit.0 - pos.x as f64;
            let hz = clicked_pos.z as f64 + hit.2 - pos.z as f64;
            if (sx >= 0 || hz >= 0.5) && (sx <= 0 || hz <= 0.5) && (sz >= 0 || hx <= 0.5) && (sz <= 0 || hx >= 0.5) {
                "left"
            } else {
                "right"
            }
        } else {
            "left"
        }
    } else {
        "right"
    }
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

    /// Не 1:1 с игрой (см. шапку): опора сразу с нескольких сторон или по «заменяем ли сосед» — их случаи не считаем.
    fn not_same(item: &str) -> bool {
        item.ends_with("_hanging_sign") || item.ends_with("_head") || item.ends_with("_skull")
            || ["minecraft:chorus_flower", "minecraft:potent_sulfur"].contains(&item)
    }

    /// 4000 случайных установок игры (placing26_test.txt, BlockItem.place в игрушечном мире) — сервер ставит то же.
    #[test]
    fn same_as_game() {
        if !blocks::data_dir().join("blocks.json").is_file() {
            return;
        }
        let dirs = [Direction::Down, Direction::Up, Direction::North, Direction::South, Direction::West, Direction::East];
        let (mut n, mut skipped, mut bad) = (0, 0, Vec::new());
        let mut by: std::collections::BTreeMap<String, usize> = Default::default();
        for l in include_str!("placing26_test.txt").lines().filter(|l| !l.starts_with('#')) {
            let part: Vec<&str> = l.split(" | ").collect();
            let h: Vec<&str> = part[0].split(' ').collect();
            let item = h[0];
            if not_same(item) {
                skipped += 1;
                continue;
            }
            let num = |i: usize| h[i].parse::<f64>().unwrap();
            let cell = |s: &str| -> (BlockPos, State) {
                let (p, b) = s.split_once('=').unwrap();
                let p: Vec<i32> = p.split(',').map(|x| x.parse().unwrap()).collect();
                (BlockPos::new(p[0], p[1] + 64, p[2]), b.parse().unwrap())
            };
            let world: HashMap<BlockPos, State> = part[1].split(' ').filter(|s| !s.is_empty()).map(cell).collect();
            let mut want: Vec<(BlockPos, State)> = if part[2] == "-" { vec![] } else { part[2].split(' ').map(cell).collect() };
            let get = |p: BlockPos| nb::name(world.get(&p).copied().unwrap_or(0)).to_string();
            let at = BlockPos::new(0, 64, 0);
            let mut got: Vec<(BlockPos, State)> = place(item, at, &get(at), dirs[h[1].parse::<usize>().unwrap()], (num(2), num(3), num(4)), num(5) as f32, num(6) as f32, &get)
                .unwrap_or_default()
                .into_iter()
                .map(|(p, s)| (p, blocks::get().id(&s).unwrap()))
                .filter(|(p, s)| world.get(p).copied().unwrap_or(0) != *s)
                .collect();
            got.sort_by_key(|(p, s)| (p.x, p.y, p.z, *s));
            want.sort_by_key(|(p, s)| (p.x, p.y, p.z, *s));
            n += 1;
            if got != want {
                *by.entry(item.to_string()).or_default() += 1;
                let show = |v: &[(BlockPos, State)]| v.iter().map(|(p, s)| format!("{},{},{}={}", p.x, p.y - 64, p.z, nb::name(*s))).collect::<Vec<_>>().join(" ");
                bad.push(format!("{}\n    игра: {}\n  сервер: {}", part[0], show(&want), show(&got)));
            }
        }
        assert!(bad.is_empty(), "не совпало {} из {n} (пропущено {skipped}): {by:?}\n{}", bad.len(), bad.iter().take(15).cloned().collect::<Vec<_>>().join("\n"));
    }
}
