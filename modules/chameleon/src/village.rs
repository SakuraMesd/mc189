//! Тестовая карта «Хамелеона»: разукрашенная деревня 200×200 (docs/CHAMELEON-MODE.md §3).
//! Стена по краю (поверх — барьер), главные улицы крестом и кольцевая, площадь с фонтаном и лавками, дома разных
//! стилей (глина, шерсть, кирпич, доски) с окнами, мебелью и ступенчатыми цветными крышами, башни, сады, огороды,
//! деревья, колодцы, бельё на верёвках. С севера — огороженное лобби. Комната охотников — коробка над площадью.
//!
//! План строится целиком в памяти (детерминированно от зерна), ставится по частям в тиках модуля.
//! Блоки — 1.8: id << 4 | мета.

/// ширина и глубина деревни
pub const W: i32 = 200;
pub const D: i32 = 200;
/// полоса лобби севернее деревни (z < 0)
pub const M: i32 = 26;
/// высота плана: от земли −1 до +46
pub const H: i32 = 48;
/// «не трогать»
pub const KEEP: u16 = u16::MAX;

const fn b(id: u16, meta: u16) -> u16 {
    id << 4 | meta
}
const AIR: u16 = 0;
const STONE_BRICK: u16 = b(98, 0);
const GRASS: u16 = b(2, 0);
const DIRT: u16 = b(3, 0);
const BARRIER: u16 = b(166, 0);
const GLASS_PANE: u16 = b(102, 0);
const FENCE: u16 = b(85, 0);
const GLOWSTONE: u16 = b(89, 0);
const WATER: u16 = b(9, 0);
const QUARTZ: u16 = b(155, 0);
const SEA_LANTERN: u16 = b(169, 0);
const COBBLE: u16 = b(4, 0);
const GRAVEL: u16 = b(13, 0);
const SAND: u16 = b(12, 0);
const HAY: u16 = b(170, 0);
const BOOKSHELF: u16 = b(47, 0);
const CRAFTING: u16 = b(58, 0);
const CAULDRON: u16 = b(118, 0);
const PUMPKIN: u16 = b(86, 0);
const MELON: u16 = b(103, 0);
const FARMLAND: u16 = b(60, 7);
const WHEAT: u16 = b(59, 7);
const CARROTS: u16 = b(141, 7);
const TALL_GRASS: u16 = b(31, 1);
const PLANK_SLAB: u16 = b(126, 0);

fn wool(c: u16) -> u16 {
    b(35, c & 15)
}
fn clay(c: u16) -> u16 {
    b(159, c & 15)
}
fn carpet(c: u16) -> u16 {
    b(171, c & 15)
}
fn stained_pane(c: u16) -> u16 {
    b(160, c & 15)
}
fn planks(v: u16) -> u16 {
    b(5, v % 6)
}
/// бревно: 6 пород (17:0–3, 162:0–1)
fn log(v: u16) -> u16 {
    if v % 6 < 4 { b(17, v % 6) } else { b(162, v % 6 - 4) }
}
/// листва без опадания (бит 4)
fn leaves(v: u16) -> u16 {
    if v % 6 < 4 { b(18, 4 | (v % 6)) } else { b(161, 4 | (v % 6 - 4)) }
}
fn flower(v: u16) -> u16 {
    if v % 10 == 9 { b(37, 0) } else { b(38, v % 9) }
}

pub struct Rng(u64);
impl Rng {
    pub fn new(seed: u64) -> Rng {
        Rng(seed | 1)
    }
    pub fn next(&mut self) -> u64 {
        let mut x = self.0;
        x ^= x << 13;
        x ^= x >> 7;
        x ^= x << 17;
        self.0 = x;
        x
    }
    pub fn n(&mut self, k: u64) -> u64 {
        self.next() % k.max(1)
    }
    pub fn range(&mut self, a: i32, b: i32) -> i32 {
        a + self.n((b - a + 1) as u64) as i32
    }
    pub fn chance(&mut self, pct: u64) -> bool {
        self.n(100) < pct
    }
}

/// План: блок в каждой клетке (KEEP — не трогать). Координаты деревни: x 0..W, z −M..D, y от −1 (земля — 0).
pub struct Plan {
    pub cells: Vec<u16>,
    /// куда ставить игроков (x, y, z в координатах деревни, стоять на y)
    pub spawns: Vec<[i32; 3]>,
    pub center: [i32; 3],
    pub hunters: [i32; 3],
    pub lobby: [i32; 3],
    /// участки, занятые домами (чтобы сады не лезли внутрь)
    used: Vec<[i32; 4]>,
}

impl Plan {
    pub const SX: i32 = W;
    pub const SZ: i32 = D + M;

    pub fn idx(x: i32, y: i32, z: i32) -> Option<usize> {
        if !(0..W).contains(&x) || !(-M..D).contains(&z) || !(-1..H - 1).contains(&y) {
            return None;
        }
        Some((((y + 1) * Self::SZ + (z + M)) * Self::SX + x) as usize)
    }
    /// из индекса — координаты деревни
    pub fn pos(i: usize) -> (i32, i32, i32) {
        let i = i as i32;
        let x = i % Self::SX;
        let z = (i / Self::SX) % Self::SZ - M;
        let y = i / (Self::SX * Self::SZ) - 1;
        (x, y, z)
    }
    pub fn get(&self, x: i32, y: i32, z: i32) -> u16 {
        Self::idx(x, y, z).map_or(KEEP, |i| self.cells[i])
    }
    pub fn set(&mut self, x: i32, y: i32, z: i32, b: u16) {
        if let Some(i) = Self::idx(x, y, z) {
            self.cells[i] = b;
        }
    }
    fn fill(&mut self, x0: i32, y0: i32, z0: i32, x1: i32, y1: i32, z1: i32, b: u16) {
        for x in x0.min(x1)..=x0.max(x1) {
            for y in y0.min(y1)..=y0.max(y1) {
                for z in z0.min(z1)..=z0.max(z1) {
                    self.set(x, y, z, b);
                }
            }
        }
    }
    fn free(&self, x0: i32, z0: i32, x1: i32, z1: i32) -> bool {
        !self.used.iter().any(|u| x0 <= u[2] && x1 >= u[0] && z0 <= u[3] && z1 >= u[1])
    }
}

/// Маленькая карта: только середина деревни (|x−100|, |z−100| ≤ half) со своей стеной по краю; остальное не строится.
pub fn crop(p: &mut Plan, half: i32) {
    for i in 0..p.cells.len() {
        let (x, y, z) = Plan::pos(i);
        let d = (x - W / 2).abs().max((z - D / 2).abs());
        if d > half {
            p.cells[i] = KEEP;
        } else if d == half && y >= 1 {
            p.cells[i] = match y {
                1..=5 => b(98, if (x * 7 + y * 3 + z * 5) % 6 == 0 { 1 } else { 0 }),
                6 if (x + z) % 2 == 0 => STONE_BRICK,
                6 => b(44, 5),
                _ => BARRIER,
            };
        }
    }
    let inside = |v: &[i32; 3]| (v[0] - W / 2).abs().max((v[2] - D / 2).abs()) < half - 3;
    p.spawns.retain(inside);
    // по главным улицам, у краёв
    let k = half - 8;
    for &(x, z) in &[(100 - k, 100), (100 + k, 100), (100, 100 - k), (100, 100 + k), (100 - k / 2 - 6, 98), (100 + k / 2 + 6, 102)] {
        if !p.spawns.contains(&[x, 1, z]) && p.get(x, 1, z) == AIR && p.get(x, 2, z) == AIR {
            p.spawns.push([x, 1, z]);
        }
    }
}

fn is_road(x: i32, z: i32) -> bool {
    let main = |v: i32| (97..=103).contains(&v);
    let ring = |v: i32| (34..=36).contains(&v) || (163..=165).contains(&v);
    let inside = |v: i32| (34..=165).contains(&v);
    main(x) || main(z) || (ring(x) && inside(z)) || (ring(z) && inside(x))
}

fn plaza(x: i32, z: i32) -> bool {
    (80..=120).contains(&x) && (80..=120).contains(&z)
}

pub fn generate(seed: u64) -> Plan {
    let mut r = Rng::new(seed);
    let mut p = Plan { cells: vec![KEEP; (Plan::SX * Plan::SZ * H) as usize], spawns: Vec::new(), center: [100, 1, 90], hunters: [100, 40, 100], lobby: [100, 1, -13], used: Vec::new() };
    // земля и воздух над деревней
    for x in 0..W {
        for z in 0..D {
            p.set(x, -1, z, DIRT);
            p.set(x, 0, z, GRASS);
            for y in 1..=18 {
                p.set(x, y, z, AIR);
            }
        }
    }
    // улицы: главные крестом (края — каменный кирпич, середина — булыжник с гравием), кольцо — песок с гравием
    for x in 1..W - 1 {
        for z in 1..D - 1 {
            if !is_road(x, z) || plaza(x, z) {
                continue;
            }
            let main_x = (97..=103).contains(&x);
            let main_z = (97..=103).contains(&z);
            let blk = if main_x || main_z {
                let edge = (main_x && (x == 97 || x == 103) && !main_z) || (main_z && (z == 97 || z == 103) && !main_x);
                if edge { b(98, r.n(3) as u16) } else if r.chance(30) { GRAVEL } else { COBBLE }
            } else if r.chance(35) {
                GRAVEL
            } else {
                SAND
            };
            p.set(x, 0, z, blk);
        }
    }
    walls(&mut p, &mut r);
    plaza_build(&mut p, &mut r);
    // кварталы между улицами
    let cuts = [(4, 32), (38, 95), (105, 161), (167, 195)];
    for &(x0, x1) in &cuts {
        for &(z0, z1) in &cuts {
            lots(&mut p, &mut r, x0, z0, x1, z1);
        }
    }
    hunters_box(&mut p);
    lobby(&mut p, &mut r);
    // точки появления прячущихся: по улицам, вразброс
    for &(x, z) in &[
        (100, 20), (100, 50), (100, 70), (100, 130), (100, 150), (100, 180), (20, 100), (50, 100), (70, 100), (130, 100), (150, 100), (180, 100),
        (35, 35), (35, 164), (164, 35), (164, 164), (35, 70), (35, 130), (164, 70), (164, 130), (70, 35), (130, 35), (70, 164), (130, 164),
    ] {
        p.spawns.push([x, 1, z]);
    }
    p
}

/// Стена по краю: каменный кирпич 5 блоков, зубцы, над ней барьер до +14; угловые башни.
fn walls(p: &mut Plan, r: &mut Rng) {
    for i in 0..W.max(D) {
        for &(x, z) in &[(i, 0), (i, D - 1), (0, i), (W - 1, i)] {
            if !(0..W).contains(&x) || !(0..D).contains(&z) {
                continue;
            }
            for y in 1..=5 {
                p.set(x, y, z, b(98, if r.chance(20) { 1 } else if r.chance(15) { 2 } else { 0 }));
            }
            p.set(x, 6, z, if i % 2 == 0 { STONE_BRICK } else { b(44, 5) });
            for y in 7..=14 {
                p.set(x, y, z, BARRIER);
            }
        }
    }
    let colors = [14, 11, 4, 5];
    for (k, &(cx, cz)) in [(3, 3), (W - 4, 3), (3, D - 4), (W - 4, D - 4)].iter().enumerate() {
        let c = colors[k];
        for x in cx - 3..=cx + 3 {
            for z in cz - 3..=cz + 3 {
                let edge = (x - cx).abs() == 3 || (z - cz).abs() == 3;
                for y in 1..=9 {
                    p.set(x, y, z, if edge { if y % 3 == 0 { clay(c) } else { STONE_BRICK } } else { AIR });
                }
                p.set(x, 0, z, planks(1));
            }
        }
        pyramid(p, cx - 4, 10, cz - 4, cx + 4, cz + 4, wool(c));
    }
}

/// Ступенчатая крыша-пирамида (полая), снизу вверх.
fn pyramid(p: &mut Plan, x0: i32, y: i32, z0: i32, x1: i32, z1: i32, blk: u16) {
    let (mut a, mut c, mut bx, mut dz, mut yy) = (x0, z0, x1, z1, y);
    loop {
        for x in a..=bx {
            for z in c..=dz {
                if x == a || x == bx || z == c || z == dz || bx - a <= 1 || dz - c <= 1 {
                    p.set(x, yy, z, blk);
                }
            }
        }
        if bx - a <= 1 || dz - c <= 1 {
            break;
        }
        a += 1;
        c += 1;
        bx -= 1;
        dz -= 1;
        yy += 1;
    }
}

/// Площадь: цветная плитка кольцами, фонтан, четыре лавки с полосатыми навесами.
fn plaza_build(p: &mut Plan, r: &mut Rng) {
    let ring = [0u16, 4, 1, 14, 2, 11, 3, 5, 13, 9, 6, 10];
    for x in 80i32..=120 {
        for z in 80i32..=120 {
            let d = (x - 100).abs().max((z - 100).abs());
            let c = ring[(d / 2) as usize % ring.len()];
            p.set(x, 0, z, if (x + z) % 2 == 0 { clay(c) } else { wool(c) });
        }
    }
    // фонтан 11×11: кварцевая чаша, вода, столб с морским фонарём
    for x in 95..=105 {
        for z in 95..=105 {
            let edge = x == 95 || x == 105 || z == 95 || z == 105;
            if edge {
                p.set(x, 1, z, QUARTZ);
            } else {
                p.set(x, -1, z, QUARTZ);
                p.set(x, 0, z, WATER);
            }
        }
    }
    p.fill(99, 0, 99, 101, 3, 101, QUARTZ);
    p.set(100, 4, 100, SEA_LANTERN);
    for &(sx, sz) in &[(86, 86), (110, 86), (86, 110), (110, 110)] {
        stall(p, r, sx, sz);
    }
}

/// Лавка 5×4: столбы-заборы, прилавок, полосатый навес, товар.
fn stall(p: &mut Plan, r: &mut Rng, x0: i32, z0: i32) {
    let (c1, c2) = (r.n(16) as u16, r.n(16) as u16);
    for &(x, z) in &[(x0, z0), (x0 + 4, z0), (x0, z0 + 3), (x0 + 4, z0 + 3)] {
        p.fill(x, 1, z, x, 3, z, FENCE);
    }
    for x in x0..=x0 + 4 {
        for z in z0..=z0 + 3 {
            p.set(x, 4, z, wool(if x % 2 == 0 { c1 } else { c2 }));
        }
        p.set(x, 1, z0 + 1, if x % 2 == 0 { planks(r.n(6) as u16) } else { PLANK_SLAB });
    }
    let goods = [HAY, PUMPKIN, MELON, CAULDRON];
    p.set(x0 + 1, 1, z0 + 2, goods[r.n(4) as usize]);
    p.set(x0 + 3, 1, z0 + 2, goods[r.n(4) as usize]);
}

/// Квартал: дома (и иногда башня), между ними сады, огороды, деревья, колодцы, бельё.
fn lots(p: &mut Plan, r: &mut Rng, x0: i32, z0: i32, x1: i32, z1: i32) {
    let area = (x1 - x0) * (z1 - z0);
    let tries = (area / 90).max(4);
    for _ in 0..tries {
        let tower = r.chance(9);
        let (w, d) = if tower { (5, 5) } else { (r.range(7, 12), r.range(7, 11)) };
        if x1 - x0 < w + 2 || z1 - z0 < d + 2 {
            continue;
        }
        let hx = r.range(x0 + 1, x1 - w - 1);
        let hz = r.range(z0 + 1, z1 - d - 1);
        if plaza(hx, hz) || plaza(hx + w, hz + d) || plaza(hx, hz + d) || plaza(hx + w, hz) || !p.free(hx - 2, hz - 2, hx + w + 2, hz + d + 2) {
            continue;
        }
        p.used.push([hx - 1, hz - 1, hx + w, hz + d]);
        if tower {
            tower_build(p, r, hx, hz);
        } else {
            // дверь — к ближайшей улице
            let mid = |a: i32, b: i32| (a + b) / 2;
            let (cx, cz) = (mid(hx, hx + w - 1), mid(hz, hz + d - 1));
            let door = if (cx - 100).abs() > (cz - 100).abs() { if cx > 100 { 0 } else { 1 } } else if cz > 100 { 2 } else { 3 };
            house(p, r, hx, hz, w, d, door);
        }
    }
    // украшения в свободных местах
    for _ in 0..(area / 60).max(3) {
        let x = r.range(x0 + 1, x1 - 1);
        let z = r.range(z0 + 1, z1 - 1);
        if plaza(x, z) || is_road(x, z) {
            continue;
        }
        match r.n(10) {
            0..=2 => {
                if p.free(x - 2, z - 2, x + 2, z + 2) {
                    tree(p, r, x, z);
                    p.used.push([x - 2, z - 2, x + 2, z + 2]);
                }
            }
            3..=4 => garden(p, r, x, z, x1, z1),
            5 => {
                if p.free(x - 1, z - 1, x + 4, z + 4) && x + 4 < x1 && z + 4 < z1 {
                    farm(p, r, x, z);
                    p.used.push([x - 1, z - 1, x + 4, z + 4]);
                }
            }
            6 => {
                if p.free(x - 1, z - 1, x + 3, z + 3) && x + 3 < x1 && z + 3 < z1 {
                    well(p, x, z);
                    p.used.push([x - 1, z - 1, x + 3, z + 3]);
                }
            }
            7 => {
                if p.free(x, z, x + 6, z) && x + 6 < x1 {
                    laundry(p, r, x, z);
                    p.used.push([x, z, x + 6, z]);
                }
            }
            _ => {
                if p.free(x, z, x + 1, z + 1) {
                    // стог сена / ящики
                    let blk = if r.chance(50) { HAY } else { planks(r.n(6) as u16) };
                    p.fill(x, 1, z, x + 1, 1 + r.n(2) as i32, z + 1, blk);
                    p.used.push([x, z, x + 1, z + 1]);
                }
            }
        }
    }
}

/// Дом: стиль стен, окна, дверь (0 — восток, 1 — запад, 2 — юг, 3 — север), мебель, свет, цветная ступенчатая крыша.
fn house(p: &mut Plan, r: &mut Rng, x0: i32, z0: i32, w: i32, d: i32, door: u8) {
    let h = r.range(4, 5);
    let (x1, z1) = (x0 + w - 1, z0 + d - 1);
    let c = r.n(16) as u16;
    let accent = r.n(16) as u16;
    let wood = r.n(6) as u16;
    let style = r.n(5);
    let wall_at = |_r: &mut Rng, y: i32| -> u16 {
        match style {
            0 => clay(0),                       // белёная глина
            1 => wool(c),                       // шерсть цвета дома
            2 => if y == 1 { b(98, 0) } else { b(45, 0) }, // кирпич на каменном цоколе
            3 => planks(wood),                  // доски
            _ => if y % 2 == 0 { clay(c) } else { clay(accent) }, // полосатая глина
        }
    };
    let corner = match style {
        0 => log(wood),
        1 => log(wood),
        2 => b(24, 2),
        3 => log(wood + 1),
        _ => clay(0),
    };
    for x in x0..=x1 {
        for z in z0..=z1 {
            p.set(x, 0, z, planks(wood));
            let edge = x == x0 || x == x1 || z == z0 || z == z1;
            let cornerp = (x == x0 || x == x1) && (z == z0 || z == z1);
            for y in 1..=h {
                let blk = if !edge {
                    AIR
                } else if cornerp {
                    corner
                } else if y == h {
                    if style == 0 { clay(c) } else { wall_at(r, y) }
                } else {
                    wall_at(r, y)
                };
                p.set(x, y, z, blk);
            }
            // потолок
            p.set(x, h + 1, z, if edge { clay(c) } else { planks(wood) });
        }
    }
    // окна: на стенах, на высоте 2, через одну-две клетки от углов
    let pane = if r.chance(50) { GLASS_PANE } else { stained_pane(r.n(16) as u16) };
    for x in x0 + 2..x1 - 1 {
        if (x - x0) % 3 == 2 {
            p.set(x, 2, z0, pane);
            p.set(x, 2, z1, pane);
            if h >= 5 {
                p.set(x, 3, z0, pane);
                p.set(x, 3, z1, pane);
            }
        }
    }
    for z in z0 + 2..z1 - 1 {
        if (z - z0) % 3 == 2 {
            p.set(x0, 2, z, pane);
            p.set(x1, 2, z, pane);
        }
    }
    // дверной проём 1×2 и ступенька-полублок перед ним
    let (dx, dz, ox, oz) = match door {
        0 => (x1, (z0 + z1) / 2, 1, 0),
        1 => (x0, (z0 + z1) / 2, -1, 0),
        2 => ((x0 + x1) / 2, z1, 0, 1),
        _ => ((x0 + x1) / 2, z0, 0, -1),
    };
    p.set(dx, 1, dz, AIR);
    p.set(dx, 2, dz, AIR);
    p.set(dx + ox, 0, dz + oz, b(98, 0));
    // внутри: ковёр, мебель вдоль стен, свет
    let rug = r.n(16) as u16;
    for x in x0 + 2..=x1 - 2 {
        for z in z0 + 2..=z1 - 2 {
            if r.chance(85) {
                p.set(x, 1, z, carpet(rug));
            }
        }
    }
    let furniture = [BOOKSHELF, CRAFTING, CAULDRON, HAY, PUMPKIN, wool(r.n(16) as u16), planks(wood), BOOKSHELF];
    for _ in 0..r.range(3, 6) {
        let (fx, fz) = match r.n(4) {
            0 => (r.range(x0 + 1, x1 - 1), z0 + 1),
            1 => (r.range(x0 + 1, x1 - 1), z1 - 1),
            2 => (x0 + 1, r.range(z0 + 1, z1 - 1)),
            _ => (x1 - 1, r.range(z0 + 1, z1 - 1)),
        };
        if (fx - dx).abs() + (fz - dz).abs() <= 1 {
            continue; // у двери — свободно
        }
        let f = furniture[r.n(furniture.len() as u64) as usize];
        p.set(fx, 1, fz, f);
        if f == BOOKSHELF && r.chance(50) {
            p.set(fx, 2, fz, BOOKSHELF);
        }
    }
    p.set((x0 + x1) / 2, h + 1, (z0 + z1) / 2, GLOWSTONE);
    // крыша
    let roof = if r.chance(50) { clay(r.n(16) as u16) } else { wool(r.n(16) as u16) };
    pyramid(p, x0 - 1, h + 2, z0 - 1, x1 + 1, z1 + 1, roof);
    // цветы под окнами
    if r.chance(60) {
        for x in x0 + 1..x1 {
            if r.chance(60) {
                p.set(x, 1, z1 + 1, flower(r.n(10) as u16));
            }
        }
    }
}

/// Башня 5×5: полосы цветной глины, окна, зубцы, крыша из шерсти.
fn tower_build(p: &mut Plan, r: &mut Rng, x0: i32, z0: i32) {
    let h = r.range(10, 14);
    let (c1, c2) = (r.n(16) as u16, r.n(16) as u16);
    for x in x0..x0 + 5 {
        for z in z0..z0 + 5 {
            let edge = x == x0 || x == x0 + 4 || z == z0 || z == z0 + 4;
            p.set(x, 0, z, STONE_BRICK);
            for y in 1..=h {
                p.set(x, y, z, if edge { if (y / 2) % 2 == 0 { clay(c1) } else { clay(c2) } } else { AIR });
            }
            p.set(x, h + 1, z, if edge && (x + z) % 2 == 0 { FENCE } else if edge { AIR } else { planks(1) });
        }
    }
    for y in (3..h).step_by(3) {
        p.set(x0 + 2, y, z0, GLASS_PANE);
        p.set(x0 + 2, y, z0 + 4, GLASS_PANE);
        p.set(x0, y, z0 + 2, GLASS_PANE);
        p.set(x0 + 4, y, z0 + 2, GLASS_PANE);
    }
    // вход
    p.set(x0 + 2, 1, z0 + 4, AIR);
    p.set(x0 + 2, 2, z0 + 4, AIR);
    pyramid(p, x0 - 1, h + 2, z0 - 1, x0 + 5, z0 + 5, wool(r.n(16) as u16));
}

fn tree(p: &mut Plan, r: &mut Rng, x: i32, z: i32) {
    let kind = r.n(6) as u16;
    let h = r.range(4, 6);
    for y in 1..=h {
        p.set(x, y, z, log(kind));
    }
    for dx in -2i32..=2 {
        for dz in -2i32..=2 {
            for dy in -1i32..=1 {
                let d = dx * dx + dz * dz + dy * dy * 2;
                if d <= 5 && !(dx == 0 && dz == 0 && dy < 1) && r.chance(92) {
                    let (lx, ly, lz) = (x + dx, h + dy, z + dz);
                    if p.get(lx, ly, lz) == AIR {
                        p.set(lx, ly, lz, leaves(kind));
                    }
                }
            }
        }
    }
    p.set(x, h + 1, z, leaves(kind));
}

/// Цветник с травой и кустами, иногда за забором.
fn garden(p: &mut Plan, r: &mut Rng, x0: i32, z0: i32, xm: i32, zm: i32) {
    let (w, d) = (r.range(3, 6), r.range(3, 5));
    if x0 + w >= xm || z0 + d >= zm || !p.free(x0 - 1, z0 - 1, x0 + w, z0 + d) {
        return;
    }
    p.used.push([x0 - 1, z0 - 1, x0 + w, z0 + d]);
    let fenced = r.chance(40);
    for x in x0 - 1..=x0 + w {
        for z in z0 - 1..=z0 + d {
            let edge = x == x0 - 1 || x == x0 + w || z == z0 - 1 || z == z0 + d;
            if edge {
                if fenced && !(x == x0 + w / 2 && z == z0 - 1) {
                    p.set(x, 1, z, FENCE);
                }
            } else {
                p.set(x, 1, z, match r.n(10) {
                    0..=5 => flower(r.n(10) as u16),
                    6..=7 => TALL_GRASS,
                    8 => leaves(r.n(6) as u16),
                    _ => AIR,
                });
            }
        }
    }
}

/// Огород 4×4: пашня с пшеницей и морковью, по краю — вода в канавке.
fn farm(p: &mut Plan, r: &mut Rng, x0: i32, z0: i32) {
    let crop = if r.chance(50) { WHEAT } else { CARROTS };
    for x in x0..x0 + 4 {
        for z in z0..z0 + 4 {
            if x == x0 + 1 && z == z0 + 1 {
                p.set(x, 0, z, WATER);
            } else {
                p.set(x, 0, z, FARMLAND);
                p.set(x, 1, z, crop);
            }
        }
    }
}

fn well(p: &mut Plan, x0: i32, z0: i32) {
    for x in x0..x0 + 3 {
        for z in z0..z0 + 3 {
            let mid = x == x0 + 1 && z == z0 + 1;
            if mid {
                p.set(x, 0, z, WATER);
                p.set(x, -1, z, COBBLE);
            } else {
                p.set(x, 1, z, COBBLE);
            }
            p.set(x, 4, z, b(44, 3));
        }
    }
    for &(x, z) in &[(x0, z0), (x0 + 2, z0), (x0, z0 + 2), (x0 + 2, z0 + 2)] {
        p.fill(x, 2, z, x, 3, z, FENCE);
    }
}

/// Бельё: два столба и разноцветные «простыни» на высоте 2.
fn laundry(p: &mut Plan, r: &mut Rng, x0: i32, z: i32) {
    p.fill(x0, 1, z, x0, 3, z, FENCE);
    p.fill(x0 + 6, 1, z, x0 + 6, 3, z, FENCE);
    for x in x0 + 1..x0 + 6 {
        p.set(x, 3, z, FENCE);
        if r.chance(75) {
            p.set(x, 2, z, wool(r.n(16) as u16));
        }
    }
}

/// Комната охотников: замкнутая коробка 3×3×3 внутри, над площадью.
fn hunters_box(p: &mut Plan) {
    let (cx, cy, cz): (i32, i32, i32) = (100, 40, 100);
    for x in cx - 2..=cx + 2 {
        for z in cz - 2..=cz + 2 {
            for y in cy - 1..=cy + 3 {
                let inside = (x - cx).abs() <= 1 && (z - cz).abs() <= 1 && (cy..=cy + 2).contains(&y);
                p.set(x, y, z, if inside { AIR } else { STONE_BRICK });
            }
        }
    }
    p.set(cx, cy + 3, cz, GLOWSTONE);
    p.hunters = [cx, cy, cz];
}

/// Лобби севернее стены: цветной пол, стеклянная ограда, навес на столбах, скамейки.
fn lobby(p: &mut Plan, r: &mut Rng) {
    let (x0, x1, z0, z1) = (88, 112, -24, -3);
    for x in x0..=x1 {
        for z in z0..=z1 {
            for y in 1..=8 {
                p.set(x, y, z, AIR);
            }
            let edge = x == x0 || x == x1 || z == z0 || z == z1;
            p.set(x, 0, z, if edge { STONE_BRICK } else if (x / 2 + z / 2) % 2 == 0 { wool(((x - x0) / 3) as u16 % 16) } else { clay(0) });
            if edge {
                p.fill(x, 1, z, x, 3, z, b(95, ((x + z).rem_euclid(16)) as u16));
                p.fill(x, 4, z, x, 6, z, BARRIER);
            }
        }
    }
    // навес
    for &(x, z) in &[(92, -20), (108, -20), (92, -7), (108, -7)] {
        p.fill(x, 1, z, x, 4, z, FENCE);
    }
    for x in 91..=109 {
        for z in -21..=-6 {
            p.set(x, 5, z, wool(if (x / 2) % 2 == 0 { 0 } else { 14 }));
        }
    }
    // скамейки
    for x in (90..=110).step_by(4) {
        p.set(x, 1, -4, PLANK_SLAB);
        p.set(x + 1, 1, -4, PLANK_SLAB);
    }
    p.set(100, 1, -13, AIR);
    p.set(100, 0, -13, SEA_LANTERN);
    let _ = r;
    p.lobby = [100, 1, -13];
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn crop_keeps_the_middle() {
        for half in [45, 70] {
            let mut p = generate(1);
            crop(&mut p, half);
            assert_eq!(p.get(100 - half, 3, 100) >> 4, 98);
            assert_eq!(p.get(100 + half, 20, 80), BARRIER);
            assert_eq!(p.get(100 + half + 1, 1, 100), KEEP);
            assert_eq!(p.get(p.lobby[0], 0, p.lobby[2]), KEEP);
            assert!(p.spawns.len() >= 6, "точек {}", p.spawns.len());
            for s in &p.spawns {
                assert!((s[0] - 100).abs() < half && (s[2] - 100).abs() < half);
                assert!(p.get(s[0], 1, s[2]) == AIR && p.get(s[0], 0, s[2]) != AIR, "{s:?}");
            }
        }
    }

    #[test]
    fn plan_is_sane() {
        let p = generate(12345);
        // стена и барьер на месте, внутри у фонтана — вода
        assert_eq!(p.get(0, 3, 50) >> 4, 98);
        assert_eq!(p.get(50, 10, 0), BARRIER);
        let f = p.get(97, 0, 97) >> 4;
        assert!(f == 9 || f == 155, "фонтан: {f}");
        assert_eq!(p.spawns.len(), 24);
        // все точки, куда ставят игроков (появление, центр, лобби, комната охотников): ноги и голова — в воздухе,
        // под ногами — твёрдое (центр однажды попал в столб фонтана — охотник оказался внутри блока)
        let mut spots = p.spawns.clone();
        spots.extend([p.center, p.lobby, p.hunters]);
        for s in &spots {
            assert_eq!(p.get(s[0], s[1], s[2]), AIR, "ноги {s:?}");
            assert_eq!(p.get(s[0], s[1] + 1, s[2]), AIR, "голова {s:?}");
            let under = p.get(s[0], s[1] - 1, s[2]);
            assert!(under != AIR && under != KEEP && under >> 4 != 9, "под ногами {s:?}: {under}");
        }
        // домов много
        let houses = p.cells.iter().filter(|&&c| c == GLOWSTONE).count();
        assert!(houses > 40, "домов {houses}");
        // одинаковое зерно — одинаковый план
        assert!(generate(12345).cells == p.cells);
    }

    /// Карта сверху для просмотра: MC189_VILLAGE_DUMP=<файл> — сырой план (u16 LE) для tools/render_village.py.
    #[test]
    #[ignore]
    fn dump() {
        let p = generate(std::env::var("MC189_VILLAGE_SEED").ok().and_then(|s| s.parse().ok()).unwrap_or(20261210));
        let path = std::env::var("MC189_VILLAGE_DUMP").unwrap();
        let mut out = Vec::with_capacity(p.cells.len() * 2);
        for c in &p.cells {
            out.extend_from_slice(&c.to_le_bytes());
        }
        std::fs::write(path, out).unwrap();
    }
}
