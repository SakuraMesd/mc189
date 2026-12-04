//! Генератор мира космоса: солнце и планеты — скруглённые кубы, астероидные поля (15% объёма карты),
//! метеориты, стены по краям карты (по горизонтали ±SPACE_XZ, по высоте MIN_Y/MAX_Y).

use crate::world::{block, BlockState, AIR, MAX_Y, MIN_Y};
use std::sync::OnceLock;

/// Граница карты космоса по X и Z (стена на ±SPACE_XZ).
pub const SPACE_XZ: i32 = 200_000;
const WALL: BlockState = block(7, 0); // бедрок
/// Степень «скруглённости» куба: |x|^6 + |y|^6 + |z|^6 ≤ r^6.
const P6: bool = true;

pub struct Body {
    /// 0 — солнце, 1 — планета
    pub kind: u8,
    pub x: i32,
    pub y: i32,
    pub z: i32,
    pub r: i32,
    /// поверхность (два блока вперемешку), под ней, ядро
    pub shell_a: BlockState,
    pub shell_b: BlockState,
    pub under: BlockState,
    pub core: BlockState,
    /// цвета для вида издалека
    pub rgb_a: u32,
    pub rgb_b: u32,
    /// полосы по высоте (газовый гигант) вместо пятен
    pub banded: bool,
}

struct Kind {
    shell_a: BlockState,
    shell_b: BlockState,
    under: BlockState,
    core: BlockState,
    rgb_a: u32,
    rgb_b: u32,
    banded: bool,
}

const fn k(a: BlockState, b: BlockState, u: BlockState, c: BlockState, ra: u32, rb: u32, banded: bool) -> Kind {
    Kind { shell_a: a, shell_b: b, under: u, core: c, rgb_a: ra, rgb_b: rb, banded }
}

const STONE: BlockState = block(1, 0);
const KINDS: [Kind; 10] = [
    k(block(2, 0), block(12, 0), block(3, 0), STONE, 0x6A9F3C, 0xD9CB8E, false), // зелёная
    k(block(12, 0), block(24, 0), block(24, 0), STONE, 0xDBCE93, 0xC2A86E, false), // пустыня
    k(block(12, 1), block(179, 0), block(172, 0), STONE, 0xB55C2B, 0x8E4422, false), // «Марс»
    k(block(80, 0), block(174, 0), block(174, 0), STONE, 0xF0F6FA, 0x9FB8E8, false), // ледяная
    k(block(110, 0), block(159, 10), block(3, 0), STONE, 0x7A667A, 0x7C3E9E, false), // грибная
    k(block(168, 0), block(168, 2), block(168, 1), STONE, 0x5FA595, 0x2F5F6A, false), // океан
    k(block(87, 0), block(49, 0), block(87, 0), block(49, 0), 0x6E2B2B, 0x1A1426, false), // вулканическая
    k(block(121, 0), block(24, 0), block(121, 0), STONE, 0xDDDFA5, 0xBFC28A, false), // «Энд»
    k(block(159, 1), block(159, 0), block(172, 0), STONE, 0xA35A2B, 0xD2B1A1, true), // газовый гигант
    k(block(155, 0), block(155, 1), block(155, 2), STONE, 0xEDE8DF, 0xB8B0A4, false), // кварцевая
];

static BODIES: OnceLock<Vec<Body>> = OnceLock::new();

fn mix(mut h: u64) -> u64 {
    h ^= h >> 33;
    h = h.wrapping_mul(0xff51_afd7_ed55_8ccd);
    h ^= h >> 33;
    h = h.wrapping_mul(0xc4ce_b9fe_1a85_ec53);
    h ^ (h >> 33)
}

fn h3(x: i64, y: i64, z: i64, seed: u64) -> u64 {
    mix((x as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15) ^ (y as u64).wrapping_mul(0xC2B2_AE3D_27D4_EB4F) ^ (z as u64).wrapping_mul(0x1656_67B1_9E37_79F9) ^ seed)
}

fn unit(h: u64) -> f64 {
    (h >> 11) as f64 / (1u64 << 53) as f64
}

/// Солнце и планеты (детерминированно): центры планет не ближе 70 000 блоков.
pub fn bodies() -> &'static [Body] {
    BODIES.get_or_init(|| {
        let mut v = vec![Body {
            kind: 0, x: 0, y: 8_000, z: 45_000, r: 6_000,
            shell_a: block(89, 0), shell_b: block(41, 0), under: block(89, 0), core: block(89, 0),
            rgb_a: 0xFFE07A, rgb_b: 0xFFB43A, banded: false,
        }];
        let mut planets: Vec<(i32, i32, i32, i32)> = vec![(-18_000, -3_000, 12_000, 2_500)]; // первая — видна с точки появления
        let mut n = 0u64;
        while planets.len() < KINDS.len() && n < 200_000 {
            n += 1;
            let h = |s: u64| unit(h3(n as i64, 7, 11, s));
            let x = ((h(1) * 2.0 - 1.0) * 185_000.0) as i32;
            let y = ((h(2) * 2.0 - 1.0) * 85_000.0) as i32;
            let z = ((h(3) * 2.0 - 1.0) * 185_000.0) as i32;
            let r = 600 + (h(4) * 1_900.0) as i32;
            let d = |a: (i32, i32, i32), b: (i32, i32, i32)| {
                (((a.0 - b.0) as f64).powi(2) + ((a.1 - b.1) as f64).powi(2) + ((a.2 - b.2) as f64).powi(2)).sqrt()
            };
            if planets.iter().any(|p| d((p.0, p.1, p.2), (x, y, z)) < 70_000.0) {
                continue;
            }
            if d((v[0].x, v[0].y, v[0].z), (x, y, z)) < 40_000.0 || d((0, 65, 0), (x, y, z)) < 15_000.0 {
                continue;
            }
            planets.push((x, y, z, r));
        }
        for (i, p) in planets.iter().enumerate() {
            let kd = &KINDS[i];
            v.push(Body {
                kind: 1, x: p.0, y: p.1, z: p.2, r: p.3,
                shell_a: kd.shell_a, shell_b: kd.shell_b, under: kd.under, core: kd.core,
                rgb_a: kd.rgb_a, rgb_b: kd.rgb_b, banded: kd.banded,
            });
        }
        v
    })
}

// ---------- шум ----------

fn vnoise(x: f64, y: f64, z: f64, seed: u64) -> f64 {
    let (xi, yi, zi) = (x.floor() as i64, y.floor() as i64, z.floor() as i64);
    let (fx, fy, fz) = (x - xi as f64, y - yi as f64, z - zi as f64);
    let s = |t: f64| t * t * (3.0 - 2.0 * t);
    let (sx, sy, sz) = (s(fx), s(fy), s(fz));
    let v = |dx: i64, dy: i64, dz: i64| unit(h3(xi + dx, yi + dy, zi + dz, seed));
    let l = |a: f64, b: f64, t: f64| a + (b - a) * t;
    let x00 = l(v(0, 0, 0), v(1, 0, 0), sx);
    let x10 = l(v(0, 1, 0), v(1, 1, 0), sx);
    let x01 = l(v(0, 0, 1), v(1, 0, 1), sx);
    let x11 = l(v(0, 1, 1), v(1, 1, 1), sx);
    l(l(x00, x10, sy), l(x01, x11, sy), sz)
}

fn fbm(x: f64, y: f64, z: f64, seed: u64) -> f64 {
    let (mut v, mut a, mut f, mut sum) = (0.0, 0.5, 1.0, 0.0);
    for o in 0..3 {
        v += vnoise(x * f, y * f, z * f, seed + o) * a;
        sum += a;
        a *= 0.5;
        f *= 2.0;
    }
    v / sum
}

// ---------- астероидные поля: 15% объёма карты ----------

const FIELD_SCALE: f64 = 1.0 / 24_000.0;
const CELL: i32 = 48; // ячейка астероида
const MAX_AR: i32 = 22; // наибольший радиус астероида
const MCELL: i32 = 160; // ячейка метеорита

static FIELD_T: OnceLock<f64> = OnceLock::new();

/// Порог поля: 85-й перцентиль шума — ровно 15% объёма в полях.
fn field_threshold() -> f64 {
    *FIELD_T.get_or_init(|| {
        let mut s: Vec<f64> = (0..40_000u64)
            .map(|i| {
                let x = (unit(h3(i as i64, 1, 0, 91)) * 2.0 - 1.0) * SPACE_XZ as f64;
                let y = (unit(h3(i as i64, 2, 0, 91)) * 2.0 - 1.0) * MAX_Y as f64;
                let z = (unit(h3(i as i64, 3, 0, 91)) * 2.0 - 1.0) * SPACE_XZ as f64;
                fbm(x * FIELD_SCALE, y * FIELD_SCALE, z * FIELD_SCALE, 500)
            })
            .collect();
        s.sort_by(|a, b| a.partial_cmp(b).unwrap());
        s[(s.len() as f64 * 0.85) as usize]
    })
}

fn in_field(x: f64, y: f64, z: f64) -> bool {
    fbm(x * FIELD_SCALE, y * FIELD_SCALE, z * FIELD_SCALE, 500) > field_threshold()
}

struct Rock {
    x: f64,
    y: f64,
    z: f64,
    r: f64,
    seed: u64,
    meteor: bool,
}

/// Астероид ячейки (если есть): центр, радиус. Ни в телах, ни у точки появления.
fn rock_in_cell(cx: i32, cy: i32, cz: i32, size: i32, meteor: bool) -> Option<Rock> {
    let seed = if meteor { 77 } else { 33 };
    let h = |s: u64| unit(h3(cx as i64, cy as i64, cz as i64, seed + s));
    let p = if meteor { 0.005 } else { 0.0175 }; // −90%, затем ещё −50% (исходно 0.10 / 0.35)
    if h(0) > p {
        return None;
    }
    let x = (cx * size) as f64 + h(1) * size as f64;
    let y = (cy * size) as f64 + h(2) * size as f64;
    let z = (cz * size) as f64 + h(3) * size as f64;
    if !meteor && !in_field(x, y, z) {
        return None;
    }
    let r = if meteor { 1.5 + h(4) * 2.0 } else { 3.0 + h(4).powf(2.5) * (MAX_AR as f64 - 3.0) };
    if x * x + (y - 65.0).powi(2) + z * z < 80.0 * 80.0 {
        return None; // точка появления
    }
    if x.abs() > (SPACE_XZ - 40) as f64 || z.abs() > (SPACE_XZ - 40) as f64 || y < (MIN_Y + 40) as f64 || y > (MAX_Y - 40) as f64 {
        return None;
    }
    for b in bodies() {
        let d = ((x - b.x as f64).powi(2) + (y - b.y as f64).powi(2) + (z - b.z as f64).powi(2)).sqrt();
        if d < b.r as f64 * 1.8 + 50.0 {
            return None;
        }
    }
    Some(Rock { x, y, z, r, seed: h3(cx as i64, cy as i64, cz as i64, seed + 9), meteor })
}

/// Глыбы рядом с точкой (для двойников у клиента): (x, y, z, r, seed, метеорит), ближние первыми, не больше max.
pub fn rocks_near(px: f64, py: f64, pz: f64, radius: f64, max: usize) -> Vec<(f32, f32, f32, f32, u64, bool)> {
    let mut v = Vec::new();
    for (size, meteor) in [(CELL, false), (MCELL, true)] {
        let lo = |c: f64| ((c - radius).floor() as i32).div_euclid(size);
        let hi = |c: f64| ((c + radius).floor() as i32).div_euclid(size);
        for gx in lo(px)..=hi(px) {
            for gy in lo(py)..=hi(py) {
                for gz in lo(pz)..=hi(pz) {
                    let Some(r) = rock_in_cell(gx, gy, gz, size, meteor) else { continue };
                    let d2 = (r.x - px).powi(2) + (r.y - py).powi(2) + (r.z - pz).powi(2);
                    if d2 <= radius * radius {
                        v.push((d2, (r.x as f32, r.y as f32, r.z as f32, r.r as f32, r.seed, meteor)));
                    }
                }
            }
        }
    }
    v.sort_by(|a, b| a.0.partial_cmp(&b.0).unwrap());
    v.into_iter().take(max).map(|e| e.1).collect()
}

// свои блоки (клиент регистрирует их загрузчиком, id совпадают — loader/res/mc189_blocks.txt)
pub const ASTEROID: [BlockState; 3] = [block(200, 0), block(201, 0), block(202, 0)];
pub const METEORITE: [BlockState; 3] = [block(203, 0), block(204, 0), block(205, 0)];
const PLATINUM: BlockState = block(206, 0);
const SILVER: BlockState = block(207, 0);
const IRON: BlockState = block(208, 0);
const URANIUM: BlockState = block(209, 0);
const COAL: BlockState = block(210, 0);
const BRASS: BlockState = block(211, 0);
const COPPER: BlockState = block(212, 0);
const GOLD: BlockState = block(213, 0);
const TUNGSTEN: BlockState = block(214, 0);
const COBALT: BlockState = block(215, 0);
const FLINT: BlockState = block(216, 0);

/// Руды в астероидах: (вес на 1000 блоков, блок) — остальное порода астероида.
const ASTEROID_ORES: [(u32, BlockState); 11] = [
    (30, COAL), (24, IRON), (20, COPPER), (16, FLINT), (10, SILVER), (9, COBALT),
    (8, BRASS), (6, TUNGSTEN), (5, GOLD), (3, PLATINUM), (2, URANIUM),
];
/// Руды в метеоритах (тяжёлые металлы чаще).
const METEOR_ORES: [(u32, BlockState); 4] = [(60, IRON), (35, COBALT), (25, TUNGSTEN), (15, PLATINUM)];

fn rock_block(r: &Rock, x: i32, y: i32, z: i32) -> BlockState {
    let u = (unit(h3(x as i64, y as i64, z as i64, r.seed)) * 1000.0) as u32;
    let (ores, kinds): (&[(u32, BlockState)], &[BlockState; 3]) = if r.meteor { (&METEOR_ORES, &METEORITE) } else { (&ASTEROID_ORES, &ASTEROID) };
    let mut acc = 0;
    for &(w, b) in ores {
        acc += w;
        if u < acc {
            return b;
        }
    }
    kinds[(r.seed % 3) as usize] // у каждой глыбы своя порода
}

// ---------- тела: скруглённый куб ----------

/// Нормированное «расстояние» точки до центра тела: ≤ 1 — внутри.
fn metric(b: &Body, x: f64, y: f64, z: f64) -> f64 {
    let r = b.r as f64;
    let (dx, dy, dz) = ((x - b.x as f64) / r, (y - b.y as f64) / r, (z - b.z as f64) / r);
    if P6 {
        let (a, bb, c) = (dx * dx, dy * dy, dz * dz);
        a * a * a + bb * bb * bb + c * c * c
    } else {
        dx * dx + dy * dy + dz * dz
    }
}

/// Глубина под поверхностью (в блоках), если внутри.
fn depth(b: &Body, x: f64, y: f64, z: f64) -> Option<f64> {
    let m = metric(b, x, y, z);
    (m <= 1.0).then(|| (1.0 - m.powf(1.0 / 6.0)) * b.r as f64)
}

fn body_block(b: &Body, x: i32, y: i32, z: i32, d: f64) -> BlockState {
    if d < 3.0 {
        let n = if b.banded {
            vnoise(0.0, y as f64 / (b.r as f64 * 0.09), 0.0, 13) * 0.7 + vnoise(x as f64 * 0.01, y as f64 * 0.01, z as f64 * 0.01, 14) * 0.3
        } else {
            fbm(x as f64 / (b.r as f64 * 0.35), y as f64 / (b.r as f64 * 0.35), z as f64 / (b.r as f64 * 0.35), 12)
        };
        if n > 0.52 { b.shell_b } else { b.shell_a }
    } else if d < 12.0 {
        b.under
    } else {
        b.core
    }
}

// ---------- куб 16³ ----------

/// Куб мира космоса; None — пустой.
pub fn gen(cx: i32, cy: i32, cz: i32, platform: &dyn Fn(&mut Vec<BlockState>, i32, i32, i32)) -> Option<Vec<BlockState>> {
    let (x0, y0, z0) = (cx * 16, cy * 16, cz * 16);
    // за стенами — ничего
    if x0 > SPACE_XZ || x0 + 15 < -SPACE_XZ || z0 > SPACE_XZ || z0 + 15 < -SPACE_XZ {
        return None;
    }
    let mut c: Vec<BlockState> = Vec::new();
    let idx = |x: i32, y: i32, z: i32| ((((y - y0) as usize) << 8) | (((z - z0) as usize) << 4) | (x - x0) as usize);
    let mut put = |c: &mut Vec<BlockState>, x: i32, y: i32, z: i32, b: BlockState| {
        if c.is_empty() {
            c.resize(4096, AIR);
        }
        c[idx(x, y, z)] = b;
    };
    // стены: бока, пол, потолок (только если куб их касается)
    let near_wall = (x0..x0 + 16).contains(&SPACE_XZ) || (x0..x0 + 16).contains(&-SPACE_XZ) || (z0..z0 + 16).contains(&SPACE_XZ)
        || (z0..z0 + 16).contains(&-SPACE_XZ) || (y0..y0 + 16).contains(&MIN_Y) || (y0..y0 + 16).contains(&MAX_Y);
    for y in if near_wall { y0..y0 + 16 } else { 0..0 } {
        for z in z0..z0 + 16 {
            for x in x0..x0 + 16 {
                if x.abs() == SPACE_XZ || z.abs() == SPACE_XZ || ((y == MIN_Y || y == MAX_Y) && x.abs() < SPACE_XZ && z.abs() < SPACE_XZ) {
                    if x.abs() <= SPACE_XZ && z.abs() <= SPACE_XZ && (MIN_Y..=MAX_Y).contains(&y) {
                        put(&mut c, x, y, z, WALL);
                    }
                }
            }
        }
    }
    // тела
    for b in bodies() {
        let (r, bx, by, bz) = (b.r, b.x, b.y, b.z);
        if x0 + 15 < bx - r || x0 > bx + r || y0 + 15 < by - r || y0 > by + r || z0 + 15 < bz - r || z0 > bz + r {
            continue;
        }
        // куб целиком в ядре — быстро
        if let Some(d) = far_corner_depth(b, x0, y0, z0) {
            if d >= 12.0 {
                return Some(vec![b.core; 4096]);
            }
        }
        for y in y0..y0 + 16 {
            for z in z0..z0 + 16 {
                for x in x0..x0 + 16 {
                    if let Some(d) = depth(b, x as f64 + 0.5, y as f64 + 0.5, z as f64 + 0.5) {
                        put(&mut c, x, y, z, body_block(b, x, y, z, d));
                    }
                }
            }
        }
    }
    // астероиды и метеориты из соседних ячеек
    for (size, meteor, reach) in [(CELL, false, MAX_AR + 2), (MCELL, true, 6)] {
        let lo = |v: i32| (v - reach).div_euclid(size);
        let hi = |v: i32| (v + 15 + reach).div_euclid(size);
        for gx in lo(x0)..=hi(x0) {
            for gy in lo(y0)..=hi(y0) {
                for gz in lo(z0)..=hi(z0) {
                    let Some(rock) = rock_in_cell(gx, gy, gz, size, meteor) else { continue };
                    let rr = rock.r * 1.35;
                    if (rock.x - (x0 as f64 + 8.0)).abs() > rr + 8.0 || (rock.y - (y0 as f64 + 8.0)).abs() > rr + 8.0 || (rock.z - (z0 as f64 + 8.0)).abs() > rr + 8.0 {
                        continue;
                    }
                    for y in y0..y0 + 16 {
                        for z in z0..z0 + 16 {
                            for x in x0..x0 + 16 {
                                let (dx, dy, dz) = (x as f64 + 0.5 - rock.x, y as f64 + 0.5 - rock.y, z as f64 + 0.5 - rock.z);
                                let d = (dx * dx + dy * dy + dz * dz).sqrt();
                                if d > rr {
                                    continue;
                                }
                                // неровная глыба: радиус зависит от направления
                                let n = vnoise(dx / rock.r * 1.6 + 50.0, dy / rock.r * 1.6, dz / rock.r * 1.6, rock.seed);
                                if d <= rock.r * (0.72 + 0.5 * n) {
                                    put(&mut c, x, y, z, rock_block(&rock, x, y, z));
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    platform(&mut c, x0, y0, z0);
    (!c.is_empty() && c.iter().any(|&b| b != AIR)).then_some(c)
}

/// Глубина самой «дальней» от центра вершины куба (если весь куб внутри тела).
fn far_corner_depth(b: &Body, x0: i32, y0: i32, z0: i32) -> Option<f64> {
    let mut min_d = f64::MAX;
    for &dx in &[0, 16] {
        for &dy in &[0, 16] {
            for &dz in &[0, 16] {
                min_d = min_d.min(depth(b, (x0 + dx) as f64, (y0 + dy) as f64, (z0 + dz) as f64)?);
            }
        }
    }
    Some(min_d)
}

/// Куб целиком сплошной (недра тела) — для «закрытых» секций.
pub fn full(cx: i32, cy: i32, cz: i32) -> bool {
    let (x0, y0, z0) = (cx * 16, cy * 16, cz * 16);
    bodies().iter().any(|b| far_corner_depth(b, x0, y0, z0).is_some())
}

/// Стена карты: ломать нельзя.
pub fn is_wall(x: i32, y: i32, z: i32) -> bool {
    x.abs() >= SPACE_XZ || z.abs() >= SPACE_XZ || y <= MIN_Y || y >= MAX_Y
}

/// Сводка для проверки: тела, расстояния, доля полей, скорость генерации.
pub fn info() {
    let bs = bodies();
    let names = ["солнце", "планета"];
    for b in bs {
        let d0 = ((b.x as f64).powi(2) + ((b.y - 65) as f64).powi(2) + (b.z as f64).powi(2)).sqrt();
        println!("{:8} ({:>8}, {:>7}, {:>8}) r={:>5}  от точки появления {:>7.0}", names[b.kind as usize], b.x, b.y, b.z, b.r, d0);
    }
    let ps: Vec<&Body> = bs.iter().filter(|b| b.kind == 1).collect();
    let mut min = f64::MAX;
    for i in 0..ps.len() {
        for j in i + 1..ps.len() {
            let d = (((ps[i].x - ps[j].x) as f64).powi(2) + ((ps[i].y - ps[j].y) as f64).powi(2) + ((ps[i].z - ps[j].z) as f64).powi(2)).sqrt();
            min = min.min(d);
        }
    }
    println!("планет {}, минимум между центрами {:.0}", ps.len(), min);
    let n = 20_000u64;
    let inside = (0..n)
        .filter(|&i| {
            let x = (unit(h3(i as i64, 4, 0, 92)) * 2.0 - 1.0) * SPACE_XZ as f64;
            let y = (unit(h3(i as i64, 5, 0, 92)) * 2.0 - 1.0) * MAX_Y as f64;
            let z = (unit(h3(i as i64, 6, 0, 92)) * 2.0 - 1.0) * SPACE_XZ as f64;
            in_field(x, y, z)
        })
        .count();
    println!("астероидные поля: {:.1}% объёма карты", inside as f64 * 100.0 / n as f64);
    let none = |_: &mut Vec<BlockState>, _: i32, _: i32, _: i32| {};
    let t = std::time::Instant::now();
    let (mut cubes, mut rock_cubes, mut solid) = (0, 0, 0u64);
    // кусок поля: 16×16×16 кубов в первой найденной точке поля
    let mut at = (0, 0, 0);
    for i in 0..10_000u64 {
        let p = ((unit(h3(i as i64, 1, 1, 7)) * 2.0 - 1.0) * 150_000.0, (unit(h3(i as i64, 2, 1, 7)) * 2.0 - 1.0) * 80_000.0, (unit(h3(i as i64, 3, 1, 7)) * 2.0 - 1.0) * 150_000.0);
        if in_field(p.0, p.1, p.2) {
            at = ((p.0 as i32) >> 4, (p.1 as i32) >> 4, (p.2 as i32) >> 4);
            break;
        }
    }
    for dx in 0..16 {
        for dy in 0..16 {
            for dz in 0..16 {
                cubes += 1;
                if let Some(c) = gen(at.0 + dx, at.1 + dy, at.2 + dz, &none) {
                    rock_cubes += 1;
                    solid += c.iter().filter(|&&b| b != AIR).count() as u64;
                }
            }
        }
    }
    println!("поле у куба {:?}: {} кубов за {:?}, с камнем {}, заполнено блоков {:.2}%", at, cubes, t.elapsed(), rock_cubes, solid as f64 * 100.0 / (cubes as f64 * 4096.0));
    let b = &bs[1];
    let t = std::time::Instant::now();
    let mut n = 0;
    for dx in -8..8 {
        for dz in -8..8 {
            for dy in -2..2 {
                let _ = gen((b.x >> 4) + dx, ((b.y + b.r) >> 4) + dy, (b.z >> 4) + dz, &none);
                n += 1;
            }
        }
    }
    println!("поверхность планеты: {n} кубов за {:?}", t.elapsed());
}
