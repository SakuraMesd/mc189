//! Генератор мира космоса: солнце и планеты — скруглённые кубы, астероидные поля (15% объёма карты),
//! метеориты, стены по краям карты (по горизонтали ±SPACE_XZ, по высоте MIN_Y/MAX_Y).
//! Планеты v2 (docs/PLANETS-V2.md): 9 планет шести типов, рельеф, слои, пещеры, свои руды жилами, растения.
//! ВАЖНО: внутри 3000 блоков от (0, 65, 0) (база юзера) генерация не должна меняться — тест space_guard.

use crate::world::{block, BlockState, AIR, MAX_Y, MIN_Y};
use std::sync::OnceLock;

/// Граница карты космоса по X и Z (стена на ±SPACE_XZ).
pub const SPACE_XZ: i32 = 200_000;
const WALL: BlockState = block(7, 0); // бедрок
/// Степень «скруглённости» куба: |x|^6 + |y|^6 + |z|^6 ≤ r^6.
const P6: bool = true;
/// Защитный радиус базы: внутри него космос генерируется как до планет v2.
pub const BASE_GUARD: f64 = 3000.0;

/// Тип планеты (docs/PLANETS-V2.md §2).
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum PType {
    Living,
    Desert,
    Ice,
    Volcanic,
    Acid,
    Ai,
}

impl PType {
    pub fn title(self) -> &'static str {
        match self {
            PType::Living => "живая",
            PType::Desert => "пустынная",
            PType::Ice => "ледяная",
            PType::Volcanic => "вулканическая",
            PType::Acid => "кислотная",
            PType::Ai => "захваченная ИИ",
        }
    }
    /// Размах рельефа A: поверхность смещается на [−A, +A].
    pub fn amp(self) -> i32 {
        match self {
            PType::Living => 45,
            PType::Desert => 14,
            PType::Ice => 30,
            PType::Volcanic => 60,
            PType::Acid => 20,
            PType::Ai => 8,
        }
    }
    /// Цвета для вида издалека (MC189|Bodies).
    fn rgb(self) -> (u32, u32) {
        match self {
            PType::Living => (0x6A9F3C, 0x3E7FB8),
            PType::Desert => (0xDBCE93, 0xC2A86E),
            PType::Ice => (0xF0F6FA, 0x9FB8E8),
            PType::Volcanic => (0x6E2B2B, 0x1A1426),
            PType::Acid => (0x8FBF3A, 0x4A6B1E),
            PType::Ai => (0x5A6070, 0x2A3040),
        }
    }
    /// Что добывать (для описания точки навигации).
    pub fn resources(self) -> &'static str {
        match self {
            PType::Living => "железо, медь, уголь, биомасса, лечебная трава",
            PType::Desert => "кремний, титан, солнечный кварц",
            PType::Ice => "криолёд, кобальт, серебро",
            PType::Volcanic => "обсидиановый сланец, вольфрам, плазменные кристаллы",
            PType::Acid => "уран, редкоземельная руда, ядовитые грибы",
            PType::Ai => "лом техники, узлы наночипов, ядро ИИ",
        }
    }
}

/// Планеты по рангу (0 — первая, дальше по расстоянию от точки появления: ближе — безопаснее).
pub const PLANETS: [(&str, PType); 9] = [
    ("Гея", PType::Living),
    ("Верда", PType::Living),
    ("Сахра", PType::Desert),
    ("Кварта", PType::Desert),
    ("Криос", PType::Ice),
    ("Игнис", PType::Volcanic),
    ("Токсис", PType::Acid),
    ("Миазма", PType::Acid),
    ("Нексус", PType::Ai),
];

pub struct Body {
    /// 0 — солнце, 1 — планета
    pub kind: u8,
    pub x: i32,
    pub y: i32,
    pub z: i32,
    pub r: i32,
    /// солнце: поверхность (два блока вперемешку), под ней, ядро
    pub shell_a: BlockState,
    pub shell_b: BlockState,
    pub under: BlockState,
    pub core: BlockState,
    /// цвета для вида издалека
    pub rgb_a: u32,
    pub rgb_b: u32,
    /// полосы по высоте (газовый гигант) вместо пятен
    pub banded: bool,
    /// название («Солнце», «Гея»…)
    pub name: &'static str,
    /// тип планеты (у солнца нет)
    pub ptype: Option<PType>,
    /// размах рельефа A (у солнца 0)
    pub amp: i32,
    /// зерно шума планеты
    pub seed: u64,
}

impl Body {
    pub fn dist0(&self) -> f64 {
        ((self.x as f64).powi(2) + ((self.y - 65) as f64).powi(2) + (self.z as f64).powi(2)).sqrt()
    }
}

/// То, от чего зависят слои, руды и растения: тип, размах рельефа, зерно, глубина пещер и (для плоского мира планеты) период W.
/// Для тел космоса w = 0 — шум обычный; у мира планеты w > 0 — шум замкнут по X и Z с периодом w (docs/PLANETS-V3.md C.2).
#[derive(Clone, Copy)]
pub(crate) struct PlanetCtx {
    pub t: PType,
    pub amp: i32,
    pub seed: u64,
    pub cave_max: f64,
    pub w: i32,
}

impl PlanetCtx {
    /// Значение шума vnoise в точке (x,y,z) блоков при размере ячейки cell.
    pub fn vn(&self, x: f64, y: f64, z: f64, cell: f64, seed: u64) -> f64 {
        if self.w == 0 {
            return vnoise(x / cell, y / cell, z / cell, seed);
        }
        let p = period(self.w, cell);
        let k = p as f64 / self.w as f64;
        vnoise_p(x * k, y / cell, z * k, seed, p, p)
    }
    /// То же для fbm.
    pub fn fbm(&self, x: f64, y: f64, z: f64, cell: f64, seed: u64) -> f64 {
        if self.w == 0 {
            return fbm(x / cell, y / cell, z / cell, seed);
        }
        let p = period(self.w, cell);
        let k = p as f64 / self.w as f64;
        fbm_p(x * k, y / cell, z * k, seed, p, p)
    }
    /// Шум пещер (две «червоточины» — seed + 60 и + 61).
    pub fn cave(&self, x: f64, y: f64, z: f64, seed: u64) -> f64 {
        if self.w == 0 {
            return cave_noise(x, y, z, seed);
        }
        let p = period(self.w, 1.0 / CAVE_SCALE);
        let k = p as f64 / self.w as f64;
        fbm_p(x * k, y * CAVE_SCALE * 1.4, z * k, seed, p, p) - 0.5
    }
}

/// Целое число ячеек на период: ячейка получается дробной, шов гладкий при любом W.
pub(crate) fn period(w: i32, cell: f64) -> i64 {
    ((w as f64 / cell).round() as i64).max(1)
}

impl Body {
    pub(crate) fn ctx(&self) -> PlanetCtx {
        PlanetCtx { t: self.ptype.unwrap_or(PType::Living), amp: self.amp, seed: self.seed, cave_max: cave_max(self), w: 0 }
    }
}

static BODIES: OnceLock<Vec<Body>> = OnceLock::new();

const SUN: (i32, i32, i32, i32) = (0, 8_000, 45_000, 6_000);

/// Перебор мест планет по хэшу (как до v2): центры не ближе 70 000 друг к другу, 40 000 к солнцу, 15 000 к точке
/// появления; первая — на прежнем месте. radius — радиус по значению хэша (0..1).
fn planet_spots(count: usize, radius: impl Fn(f64) -> i32) -> Vec<(i32, i32, i32, i32)> {
    let mut planets: Vec<(i32, i32, i32, i32)> = vec![(-18_000, -3_000, 12_000, 2_500)]; // первая — видна с точки появления
    let mut n = 0u64;
    while planets.len() < count && n < 200_000 {
        n += 1;
        let h = |s: u64| unit(h3(n as i64, 7, 11, s));
        let x = ((h(1) * 2.0 - 1.0) * 185_000.0) as i32;
        let y = ((h(2) * 2.0 - 1.0) * 85_000.0) as i32;
        let z = ((h(3) * 2.0 - 1.0) * 185_000.0) as i32;
        let r = radius(h(4));
        let d = |a: (i32, i32, i32), b: (i32, i32, i32)| {
            (((a.0 - b.0) as f64).powi(2) + ((a.1 - b.1) as f64).powi(2) + ((a.2 - b.2) as f64).powi(2)).sqrt()
        };
        if planets.iter().any(|p| d((p.0, p.1, p.2), (x, y, z)) < 70_000.0) {
            continue;
        }
        if d((SUN.0, SUN.1, SUN.2), (x, y, z)) < 40_000.0 || d((0, 65, 0), (x, y, z)) < 15_000.0 {
            continue;
        }
        planets.push((x, y, z, r));
    }
    planets
}

/// Планеты до v2 (10 штук, радиус 600…2500) и их названия — для переноса точек навигации (navpoints.rs).
pub const LEGACY_NAMES: [&str; 10] = ["Зелёная", "Пустынная", "Марс", "Ледяная", "Грибная", "Океан", "Вулканическая", "Энд", "Газовый гигант", "Кварцевая"];
pub fn legacy_planets() -> Vec<(i32, i32, i32, i32)> {
    planet_spots(10, |u| 600 + (u * 1_900.0) as i32)
}

/// Солнце и планеты по рангу (детерминированно).
pub fn bodies() -> &'static [Body] {
    BODIES.get_or_init(|| {
        let mut v = vec![Body {
            kind: 0, x: SUN.0, y: SUN.1, z: SUN.2, r: SUN.3,
            shell_a: block(89, 0), shell_b: block(41, 0), under: block(89, 0), core: block(89, 0),
            rgb_a: 0xFFE07A, rgb_b: 0xFFB43A, banded: false, name: "Солнце", ptype: None, amp: 0, seed: 0,
        }];
        let mut spots = planet_spots(PLANETS.len(), |u| 1_200 + (u * 1_300.0) as i32);
        // ранг: первая — 0, остальные по расстоянию от точки появления
        let d0 = |p: &(i32, i32, i32, i32)| (p.0 as f64).powi(2) + ((p.1 - 65) as f64).powi(2) + (p.2 as f64).powi(2);
        spots[1..].sort_by(|a, b| d0(a).partial_cmp(&d0(b)).unwrap());
        for (rank, p) in spots.iter().enumerate() {
            let (name, t) = PLANETS[rank];
            let (ra, rb) = t.rgb();
            let stone = stone_of(t);
            v.push(Body {
                kind: 1, x: p.0, y: p.1, z: p.2, r: p.3,
                shell_a: stone, shell_b: stone, under: stone, core: stone,
                rgb_a: ra, rgb_b: rb, banded: false, name, ptype: Some(t), amp: t.amp(), seed: 5_000 + rank as u64 * 131,
            });
        }
        v
    })
}

/// Планеты (без солнца), по рангу.
pub fn planets() -> impl Iterator<Item = &'static Body> {
    bodies().iter().filter(|b| b.ptype.is_some())
}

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

/// Хэш и «число 0..1» для руин (space_ruins.rs).
pub fn h3_of(x: i64, y: i64, z: i64, seed: u64) -> u64 {
    h3(x, y, z, seed)
}
pub fn unit_of(h: u64) -> f64 {
    unit(h)
}
pub fn fluid_level_of(t: PType, a: f64) -> Option<(f64, BlockState)> {
    fluid_level(t, a)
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

/// vnoise, замкнутый по X и Z: узлы решётки берутся по модулю px, pz.
pub(crate) fn vnoise_p(x: f64, y: f64, z: f64, seed: u64, px: i64, pz: i64) -> f64 {
    let (xi, yi, zi) = (x.floor() as i64, y.floor() as i64, z.floor() as i64);
    let (fx, fy, fz) = (x - xi as f64, y - yi as f64, z - zi as f64);
    let s = |t: f64| t * t * (3.0 - 2.0 * t);
    let (sx, sy, sz) = (s(fx), s(fy), s(fz));
    let v = |dx: i64, dy: i64, dz: i64| unit(h3((xi + dx).rem_euclid(px), yi + dy, (zi + dz).rem_euclid(pz), seed));
    let l = |a: f64, b: f64, t: f64| a + (b - a) * t;
    let x00 = l(v(0, 0, 0), v(1, 0, 0), sx);
    let x10 = l(v(0, 1, 0), v(1, 1, 0), sx);
    let x01 = l(v(0, 0, 1), v(1, 0, 1), sx);
    let x11 = l(v(0, 1, 1), v(1, 1, 1), sx);
    l(l(x00, x10, sy), l(x01, x11, sy), sz)
}

/// fbm, замкнутый по X и Z: на октаве o период px·2^o.
pub(crate) fn fbm_p(x: f64, y: f64, z: f64, seed: u64, px: i64, pz: i64) -> f64 {
    let (mut v, mut a, mut f, mut sum) = (0.0, 0.5, 1.0, 0.0);
    for o in 0..3 {
        v += vnoise_p(x * f, y * f, z * f, seed + o, px << o, pz << o) * a;
        sum += a;
        a *= 0.5;
        f *= 2.0;
    }
    v / sum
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
    /// центр дальше защитного радиуса базы (+200): к рудам добавлены никель и платина (планеты v2)
    far: bool,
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
    let far = x * x + (y - 65.0).powi(2) + z * z > (BASE_GUARD + 200.0).powi(2);
    Some(Rock { x, y, z, r, seed: h3(cx as i64, cy as i64, cz as i64, seed + 9), meteor, far })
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
    // дальние астероиды (вне защитного радиуса базы): ещё никель 12 и платина 3 — после прежних, прежние руды на местах
    if r.far && !r.meteor {
        for (w, b) in [(12, pal().nickel), (3, PLATINUM)] {
            acc += w;
            if u < acc {
                return b;
            }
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

/// Расстояние от точки до поверхности модели тела (docs/PLANETS-V3.md D.4): `s = r·(metric^(1/6) − 1)`
/// (у шара — `r·(√metric − 1)`). На осях точно, у рёбер приблизительно; внутри — отрицательное.
pub fn shell_dist(b: &Body, x: f64, y: f64, z: f64) -> f64 {
    let m = metric(b, x, y, z);
    b.r as f64 * (m.powf(if P6 { 1.0 / 6.0 } else { 0.5 }) - 1.0)
}

/// «Длина» единичного направления n в метрике модели: точка `центр + n·ρ` лежит на `s = ρ·shell_norm(n) − r`.
pub fn shell_norm(n: [f64; 3]) -> f64 {
    if P6 {
        (n[0].powi(6) + n[1].powi(6) + n[2].powi(6)).powf(1.0 / 6.0)
    } else {
        (n[0] * n[0] + n[1] * n[1] + n[2] * n[2]).sqrt()
    }
}

/// Глубина под поверхностью (в блоках), если внутри.
fn depth(b: &Body, x: f64, y: f64, z: f64) -> Option<f64> {
    let m = metric(b, x, y, z);
    (m <= 1.0).then(|| (1.0 - m.powf(1.0 / 6.0)) * b.r as f64)
}

/// Солнце: поверхность пятнами (или полосами), под ней, ядро.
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

// ---------- планеты v2: блоки ----------

/// Блоки планет: ванильные — по id, свои и «новых версий» — по имени из loader/res/mc189_blocks.txt.
pub struct Pal {
    pub titanium: BlockState,
    pub solar_quartz: BlockState,
    pub cryo_ice: BlockState,
    pub obsidian_shale: BlockState,
    pub plasma: BlockState,
    pub rare_earth: BlockState,
    pub nickel: BlockState,
    pub ai_scrap: BlockState,
    pub nanochip: BlockState,
    pub ai_core: BlockState,
    pub ai_plating: BlockState,
    pub ai_conduit: BlockState,
    pub biomass: BlockState,
    pub healing_herb: BlockState,
    pub toxic_mushroom: BlockState,
    pub basalt: BlockState,
    pub smooth_basalt: BlockState,
    pub blackstone: BlockState,
    pub deepslate: BlockState,
    pub tuff: BlockState,
    pub crimson_nylium: BlockState,
    pub crimson_fungus: BlockState,
    pub blue_ice: BlockState,
    pub magma: BlockState,
    /// имена, которых нет в списке блоков (заменены камнем)
    pub missing: Vec<&'static str>,
}

#[cfg(test)]
const NEW_BLOCKS: [&str; 15] = [
    "mc189_titanium_ore", "mc189_solar_quartz_ore", "mc189_cryo_ice", "mc189_obsidian_shale", "mc189_plasma_crystal_ore",
    "mc189_rare_earth_ore", "mc189_nickel_ore", "mc189_ai_scrap", "mc189_nanochip_node", "mc189_ai_core", "mc189_ai_plating",
    "mc189_ai_conduit", "mc189_biomass", "mc189_healing_herb", "mc189_toxic_mushroom",
];

pub fn pal() -> &'static Pal {
    static P: OnceLock<Pal> = OnceLock::new();
    P.get_or_init(|| {
        let mut missing = Vec::new();
        let mut nb = |n: &'static str| match crate::blocks::id_by_name(n) {
            Some(id) => block(id, 0),
            None => {
                missing.push(n);
                STONE
            }
        };
        let p = Pal {
            titanium: nb("mc189_titanium_ore"),
            solar_quartz: nb("mc189_solar_quartz_ore"),
            cryo_ice: nb("mc189_cryo_ice"),
            obsidian_shale: nb("mc189_obsidian_shale"),
            plasma: nb("mc189_plasma_crystal_ore"),
            rare_earth: nb("mc189_rare_earth_ore"),
            nickel: nb("mc189_nickel_ore"),
            ai_scrap: nb("mc189_ai_scrap"),
            nanochip: nb("mc189_nanochip_node"),
            ai_core: nb("mc189_ai_core"),
            ai_plating: nb("mc189_ai_plating"),
            ai_conduit: nb("mc189_ai_conduit"),
            biomass: nb("mc189_biomass"),
            healing_herb: nb("mc189_healing_herb"),
            toxic_mushroom: nb("mc189_toxic_mushroom"),
            basalt: nb("basalt"),
            smooth_basalt: nb("smooth_basalt"),
            blackstone: nb("blackstone"),
            deepslate: nb("deepslate"),
            tuff: nb("tuff"),
            crimson_nylium: nb("crimson_nylium"),
            crimson_fungus: nb("crimson_fungus"),
            blue_ice: nb("blue_ice"),
            magma: nb("magma_block"),
            missing: Vec::new(),
        };
        if !missing.is_empty() {
            eprintln!("ВНИМАНИЕ: планеты — нет блоков {missing:?} в mc189_blocks.txt, вместо них камень");
        }
        Pal { missing, ..p }
    })
}

const STONE: BlockState = block(1, 0);
const GRASS: BlockState = block(2, 0);
const DIRT: BlockState = block(3, 0);
pub(crate) const SAND: BlockState = block(12, 0);
const GRAVEL: BlockState = block(13, 0);
const SANDSTONE: BlockState = block(24, 0);
pub(crate) const SNOW: BlockState = block(80, 0);
const ICE: BlockState = block(79, 0);
const PACKED_ICE: BlockState = block(174, 0);
const WATER: BlockState = block(9, 0);
const LAVA: BlockState = block(11, 0);
const LOG: BlockState = block(17, 0);
const LEAVES: BlockState = block(18, 4); // дуб, не опадает
const TALL_GRASS: BlockState = block(31, 1);
const FERN: BlockState = block(31, 2);
const DEAD_BUSH: BlockState = block(32, 0);
const DANDELION: BlockState = block(37, 0);
const CACTUS: BlockState = block(81, 0);
const GREEN_TERRACOTTA: BlockState = block(159, 13);
const LIME_TERRACOTTA: BlockState = block(159, 5);
const SLIME: BlockState = block(165, 0);

/// Камень недр типа (быстрый путь «весь куб в недрах»).
pub(crate) fn stone_of(t: PType) -> BlockState {
    match t {
        PType::Volcanic | PType::Ai => pal().deepslate,
        _ => STONE,
    }
}

/// Руды типа: (вес на 1000 блоков камня, блок, редкая — глубже чаще).
fn ores_of(t: PType) -> Vec<(f64, BlockState, bool)> {
    let p = pal();
    match t {
        PType::Living => vec![(18.0, IRON, false), (14.0, COPPER, false), (16.0, COAL, false)],
        PType::Desert => vec![(16.0, FLINT, false), (10.0, p.titanium, false), (4.0, p.solar_quartz, true)],
        PType::Ice => vec![(14.0, p.cryo_ice, false), (9.0, COBALT, false), (7.0, SILVER, false)],
        PType::Volcanic => vec![(14.0, p.obsidian_shale, false), (9.0, TUNGSTEN, false), (3.0, p.plasma, true)],
        PType::Acid => vec![(6.0, URANIUM, true), (8.0, p.rare_earth, true)],
        PType::Ai => vec![(20.0, p.ai_scrap, false), (6.0, p.nanochip, true), (0.5, p.ai_core, true)],
    }
}

pub(crate) fn ores_table(t: PType) -> &'static [(f64, BlockState, bool)] {
    static T: OnceLock<Vec<Vec<(f64, BlockState, bool)>>> = OnceLock::new();
    let all = T.get_or_init(|| [PType::Living, PType::Desert, PType::Ice, PType::Volcanic, PType::Acid, PType::Ai].iter().map(|&t| ores_of(t)).collect());
    &all[t as usize]
}

// ---------- планеты v2: рельеф ----------

/// Сдвиг поверхности (в блоках, до квантования террас ИИ) по направлению n (единичный вектор от центра).
fn relief(b: &Body, n: [f64; 3]) -> f64 {
    let t = b.ptype.unwrap_or(PType::Living);
    let a = b.amp as f64;
    let s = b.seed;
    let r = b.r as f64;
    let g = |f: f64| ((f - 0.5) * 3.4).clamp(-1.0, 1.0);
    let at = |k: f64, o: f64, seed: u64| fbm(n[0] * k + o, n[1] * k + o * 0.7, n[2] * k - o * 0.3, seed);
    let big = g(at(6.0, 17.3, s + 1)); // масштаб ≈ r/6
    let fine_raw = at(30.0, 3.1, s + 2); // ≈ r/30
    let fine = g(fine_raw);
    let v = match t {
        PType::Living => 0.78 * big + 0.22 * fine,
        PType::Acid => 0.7 * big + 0.3 * fine,
        PType::Desert => {
            // дюны: гребни шагом ≈ 30 блоков, вытянуты по одной оси
            let k = r / 30.0;
            let d = fbm(n[0] * k * 0.35 + 5.0, n[1] * k * 0.35, n[2] * k + 9.0, s + 3);
            let ridge = 1.0 - (2.0 * d - 1.0).abs() * 2.2;
            0.35 * big + 0.65 * ridge.clamp(-1.0, 1.0)
        }
        PType::Ice => {
            // острые пики: гребни мелкого шума поверх крупного
            let ridge = 1.0 - (2.0 * fine_raw - 1.0).abs() * 3.0;
            0.6 * big + 0.4 * ridge.clamp(-1.0, 1.0)
        }
        PType::Volcanic => 0.65 * big + 0.2 * fine + craters(n, s),
        PType::Ai => 0.85 * big + 0.15 * fine,
    };
    (v * a).clamp(-a, a)
}

/// Кратеры вулканической планеты: чаши с валом (доля от A).
fn craters(n: [f64; 3], s: u64) -> f64 {
    const K: f64 = 7.0;
    let q = [n[0] * K, n[1] * K, n[2] * K];
    let c = [q[0].floor() as i64, q[1].floor() as i64, q[2].floor() as i64];
    let mut v = 0.0;
    for dx in -1..=1 {
        for dy in -1..=1 {
            for dz in -1..=1 {
                let (cx, cy, cz) = (c[0] + dx, c[1] + dy, c[2] + dz);
                let h = |k: u64| unit(h3(cx, cy, cz, s + 40 + k));
                if h(0) > 0.45 {
                    continue;
                }
                let p = [cx as f64 + h(1), cy as f64 + h(2), cz as f64 + h(3)];
                let cr = 0.22 + h(4) * 0.25;
                let d = ((q[0] - p[0]).powi(2) + (q[1] - p[1]).powi(2) + (q[2] - p[2]).powi(2)).sqrt() / cr;
                if d < 1.6 {
                    let bowl = if d < 1.0 { -1.1 * (1.0 - d * d) } else { 0.0 };
                    let rim = 0.45 * (-((d - 1.0) / 0.2).powi(2)).exp();
                    v += bowl + rim;
                }
            }
        }
    }
    v
}

/// Уровень «моря» (сдвиг поверхности): ниже — заполнено жидкостью типа.
pub(crate) fn fluid_level(t: PType, a: f64) -> Option<(f64, BlockState)> {
    match t {
        PType::Living => Some((-0.6 * a, WATER)),
        PType::Volcanic => Some((-0.5 * a, LAVA)),
        PType::Acid => Some((-0.55 * a, LIME_TERRACOTTA)),
        _ => None,
    }
}

fn unit_dir(b: &Body, x: f64, y: f64, z: f64) -> [f64; 3] {
    let (dx, dy, dz) = (x - b.x as f64, y - b.y as f64, z - b.z as f64);
    let l = (dx * dx + dy * dy + dz * dz).sqrt().max(1e-9);
    [dx / l, dy / l, dz / l]
}

/// Глубины пещер: от 6 до r·0.25.
fn cave_max(b: &Body) -> f64 {
    b.r as f64 * 0.25
}

/// Куб целиком в недрах планеты (ниже пещер, при любом рельефе) — сплошной камень с рудами.
fn planet_deep(b: &Body, x0: i32, y0: i32, z0: i32) -> bool {
    let mut m_max: f64 = 0.0;
    for &dx in &[0, 16] {
        for &dy in &[0, 16] {
            for &dz in &[0, 16] {
                m_max = m_max.max(metric(b, (x0 + dx) as f64, (y0 + dy) as f64, (z0 + dz) as f64));
            }
        }
    }
    let r = b.r as f64;
    (r - b.amp as f64) - r * m_max.powf(1.0 / 6.0) >= cave_max(b) + 2.0
}

/// Наименьшая метрика по кубу (ближайшая к центру точка).
fn min_metric(b: &Body, x0: i32, y0: i32, z0: i32) -> f64 {
    let cl = |c: i32, lo: i32| (c as f64).clamp(lo as f64, (lo + 16) as f64);
    metric(b, cl(b.x, x0), cl(b.y, y0), cl(b.z, z0))
}

/// Значения на решётке 3×3×3 (или N×N×N) по кубу 16×17×16 и трилинейная выборка.
pub(crate) struct Grid<const N: usize> {
    v: [[[f64; N]; N]; N],
    o: [f64; 3],
}

impl<const N: usize> Grid<N> {
    const EXT: [f64; 3] = [16.0, 17.0, 16.0];
    pub(crate) fn new(o: [f64; 3], f: impl Fn(f64, f64, f64) -> f64) -> Self {
        let mut v = [[[0.0; N]; N]; N];
        let k = (N - 1) as f64;
        for (i, vi) in v.iter_mut().enumerate() {
            for (j, vj) in vi.iter_mut().enumerate() {
                for (l, vl) in vj.iter_mut().enumerate() {
                    *vl = f(o[0] + Self::EXT[0] * i as f64 / k, o[1] + Self::EXT[1] * j as f64 / k, o[2] + Self::EXT[2] * l as f64 / k);
                }
            }
        }
        Grid { v, o }
    }
    pub(crate) fn at(&self, x: f64, y: f64, z: f64) -> f64 {
        let k = (N - 1) as f64;
        let t = [(x - self.o[0]) / Self::EXT[0] * k, (y - self.o[1]) / Self::EXT[1] * k, (z - self.o[2]) / Self::EXT[2] * k];
        let i = [t[0].floor().clamp(0.0, k - 1.0), t[1].floor().clamp(0.0, k - 1.0), t[2].floor().clamp(0.0, k - 1.0)];
        let f = [t[0] - i[0], t[1] - i[1], t[2] - i[2]];
        let (a, b, c) = (i[0] as usize, i[1] as usize, i[2] as usize);
        let l = |p: f64, q: f64, s: f64| p + (q - p) * s;
        let v = &self.v;
        let x00 = l(v[a][b][c], v[a + 1][b][c], f[0]);
        let x10 = l(v[a][b + 1][c], v[a + 1][b + 1][c], f[0]);
        let x01 = l(v[a][b][c + 1], v[a + 1][b][c + 1], f[0]);
        let x11 = l(v[a][b + 1][c + 1], v[a + 1][b + 1][c + 1], f[0]);
        l(l(x00, x10, f[1]), l(x01, x11, f[1]), f[2])
    }
}

/// Сдвиг поверхности после квантования (террасы ИИ по 4 блока).
pub(crate) fn shape_h(t: PType, h: f64) -> f64 {
    if t == PType::Ai {
        (h / 4.0).round() * 4.0
    } else {
        h
    }
}

/// Пещеры: две независимые «червоточины» (|fbm − ½| < 0.035).
pub(crate) const CAVE_SCALE: f64 = 1.0 / 40.0;
fn cave_noise(x: f64, y: f64, z: f64, seed: u64) -> f64 {
    fbm(x * CAVE_SCALE, y * CAVE_SCALE * 1.4, z * CAVE_SCALE, seed) - 0.5
}
const CAVE_W: f64 = 0.035;

/// Толщина слоя «под верхом» (3–5).
fn under_thick(c: &PlanetCtx, x: i32, y: i32, z: i32) -> f64 {
    3.0 + (c.vn(x as f64, y as f64, z as f64, 7.0, c.seed + 8) * 3.0).floor().min(2.0)
}

/// Верхний блок типа (сухой, не под жидкостью); x/y/z — для пятен, (u, v) — касательные координаты грани (сетка ИИ).
fn top_block(b: &Body, t: PType, x: i32, y: i32, z: i32, h: f64) -> BlockState {
    debug_assert!(Some(t) == b.ptype || b.ptype.is_none());
    top_block_c(&b.ctx(), x, y, z, h, tangent(b, x, y, z))
}

/// tan — касательные координаты (сетка ИИ): у тела — грань, у мира планеты — просто (x, z).
pub(crate) fn top_block_c(c: &PlanetCtx, x: i32, y: i32, z: i32, h: f64, tan: (i32, i32)) -> BlockState {
    let p = pal();
    let s = c.seed;
    let spot = |k: f64, seed: u64| c.fbm(x as f64, y as f64, z as f64, k, s + seed);
    match c.t {
        PType::Living => {
            if h < -0.6 * c.amp as f64 + 1.5 { SAND } else { GRASS }
        }
        PType::Desert => {
            if spot(18.0, 20) > 0.72 { GRAVEL } else { SAND }
        }
        PType::Ice => SNOW,
        PType::Volcanic => {
            if spot(14.0, 21) > 0.71 {
                p.magma
            } else if spot(40.0, 22) > 0.5 {
                p.blackstone
            } else {
                p.basalt
            }
        }
        PType::Acid => {
            if spot(30.0, 23) > 0.55 { GREEN_TERRACOTTA } else { p.crimson_nylium }
        }
        PType::Ai => {
            let (u, v) = tan;
            if u.rem_euclid(32) == 0 || v.rem_euclid(32) == 0 { p.ai_conduit } else { p.ai_plating }
        }
    }
}

/// Касательные координаты на грани (по оси, вдоль которой точка дальше всего от центра).
fn tangent(b: &Body, x: i32, y: i32, z: i32) -> (i32, i32) {
    let (dx, dy, dz) = (x - b.x, y - b.y, z - b.z);
    if dy.abs() >= dx.abs() && dy.abs() >= dz.abs() {
        (dx, dz)
    } else if dx.abs() >= dz.abs() {
        (dy, dz)
    } else {
        (dx, dy)
    }
}

/// Блок под жидкостью (дно впадины).
fn bed_block(t: PType) -> BlockState {
    match t {
        PType::Living => SAND,
        PType::Volcanic => pal().basalt,
        PType::Acid => pal().tuff,
        _ => STONE,
    }
}

fn under_block(t: PType, top: BlockState) -> BlockState {
    let p = pal();
    match t {
        PType::Living => if top == SAND { SAND } else { DIRT },
        PType::Desert => SANDSTONE,
        PType::Ice => PACKED_ICE,
        PType::Volcanic => p.smooth_basalt,
        PType::Acid => p.tuff,
        PType::Ai => p.ai_plating,
    }
}

/// Камень коры по глубине.
fn crust_block(c: &PlanetCtx, x: i32, y: i32, z: i32, d: f64) -> BlockState {
    let t = c.t;
    let vn = |seed: u64| c.vn(x as f64, y as f64, z as f64, 9.0, seed);
    match t {
        PType::Desert => if d < 22.0 + vn(c.seed + 30) * 10.0 { SANDSTONE } else { STONE },
        PType::Acid => if d < 35.0 + vn(c.seed + 31) * 12.0 { pal().tuff } else { STONE },
        PType::Ice => if d < 9.0 { ICE } else { STONE },
        _ => stone_of(t),
    }
}

/// Камень, который могут заменять руды.
fn stoneish(t: PType, bs: BlockState) -> bool {
    bs == stone_of(t) || bs == STONE || (t == PType::Desert && bs == SANDSTONE) || (t == PType::Acid && bs == pal().tuff)
}

/// Точный блок рельефа в точке без пещер/руд/растений: (глубина d, сдвиг h). d ≥ 0 — твёрдое.
fn surface_at(b: &Body, x: f64, y: f64, z: f64) -> (f64, f64) {
    let t = b.ptype.unwrap_or(PType::Living);
    let h = shape_h(t, relief(b, unit_dir(b, x, y, z)));
    let r = b.r as f64;
    ((r + h) - r * metric(b, x, y, z).powf(1.0 / 6.0), h)
}

/// Блок планеты в точке (точно, без жил руд и растений) — для разреза в превью.
pub fn point_block(b: &Body, x: i32, y: i32, z: i32) -> BlockState {
    let t = b.ptype.unwrap_or(PType::Living);
    let (fx, fy, fz) = (x as f64 + 0.5, y as f64 + 0.5, z as f64 + 0.5);
    let m = metric(b, fx, fy, fz);
    let r = b.r as f64;
    if (r - b.amp as f64) - r * m.powf(1.0 / 6.0) > cave_max(b) + 2.0 {
        return stone_of(t);
    }
    let (d, h) = surface_at(b, fx, fy, fz);
    classify(b, t, x, y, z, d, h, || (cave_noise(fx, fy, fz, b.seed + 60), cave_noise(fx, fy, fz, b.seed + 61))).0
}

/// Блок по глубине d и сдвигу h; второе — «сухой верх» (на нём растут растения).
fn classify(b: &Body, t: PType, x: i32, y: i32, z: i32, d: f64, h: f64, cave: impl FnOnce() -> (f64, f64)) -> (BlockState, bool) {
    debug_assert!(Some(t) == b.ptype);
    classify_c(&b.ctx(), x, y, z, d, h, tangent(b, x, y, z), cave)
}

/// Блок по глубине d и сдвигу h (общий для тел космоса и миров планет).
pub(crate) fn classify_c(c: &PlanetCtx, x: i32, y: i32, z: i32, d: f64, h: f64, tan: (i32, i32), cave: impl FnOnce() -> (f64, f64)) -> (BlockState, bool) {
    let (t, a) = (c.t, c.amp as f64);
    if d < 0.0 {
        if let Some((lvl, fl)) = fluid_level(t, a) {
            if d - h + lvl >= 0.0 {
                // кислота: лаймовая терракота вперемешку со слизью
                if t == PType::Acid && unit(h3(x as i64, y as i64, z as i64, c.seed + 50)) < 0.18 {
                    return (SLIME, false);
                }
                return (fl, false);
            }
        }
        return (AIR, false);
    }
    if d >= 6.0 && d <= c.cave_max {
        let (c1, c2) = cave();
        if c1.abs() < CAVE_W && c2.abs() < CAVE_W {
            return (if t == PType::Volcanic && d > 40.0 { LAVA } else { AIR }, false);
        }
    }
    let wet = fluid_level(t, a).is_some_and(|(lvl, _)| h < lvl);
    if d < 1.0 {
        if wet {
            return (bed_block(t), false);
        }
        return (top_block_c(c, x, y, z, h, tan), true);
    }
    if d < 1.0 + under_thick(c, x, y, z) {
        let top = if wet { bed_block(t) } else if t == PType::Living && h < -0.6 * a + 1.5 { SAND } else { GRASS };
        return (if wet { bed_block(t) } else { under_block(t, top) }, false);
    }
    (crust_block(c, x, y, z, d), false)
}

enum PCube {
    /// весь куб в недрах: камень и руды
    Deep(Vec<BlockState>),
    /// куб 16×16×16 (индекс как у gen) — может быть пустым
    Part(Vec<BlockState>),
}

/// Куб планеты. None — куб мимо планеты.
fn planet_cube(b: &Body, x0: i32, y0: i32, z0: i32) -> Option<PCube> {
    let t = b.ptype?;
    let r = b.r as f64;
    let a = b.amp as f64;
    // мимо: даже с наибольшим рельефом и деревьями/шипами (до 12 над поверхностью) не достаёт
    if min_metric(b, x0, y0 - 1, z0) > ((r + a + 12.0) / r).powi(6) {
        return None;
    }
    if planet_deep(b, x0, y0, z0) {
        let mut c = vec![stone_of(t); 4096];
        veins(b, t, x0, y0, z0, &mut c);
        return Some(PCube::Deep(c));
    }
    // глубины по кубу (для пещер): самая мелкая и самая глубокая точка
    let mm = min_metric(b, x0, y0 - 1, z0);
    let d_hi = (r + a) - r * mm.powf(1.0 / 6.0);
    let mut m_max: f64 = 0.0;
    for &dx in &[0, 16] {
        for &dy in &[-1, 16] {
            for &dz in &[0, 16] {
                m_max = m_max.max(metric(b, (x0 + dx) as f64, (y0 + dy) as f64, (z0 + dz) as f64));
            }
        }
    }
    let d_lo = (r - a) - r * m_max.powf(1.0 / 6.0);
    let o = [x0 as f64, (y0 - 1) as f64, z0 as f64];
    let hg: Grid<3> = Grid::new(o, |x, y, z| relief(b, unit_dir(b, x, y, z)));
    let caves = d_hi >= 6.0 && d_lo <= cave_max(b);
    let cg = caves.then(|| {
        (
            Grid::<5>::new(o, |x, y, z| cave_noise(x, y, z, b.seed + 60)),
            Grid::<5>::new(o, |x, y, z| cave_noise(x, y, z, b.seed + 61)),
        )
    });
    // 17 слоёв: y0−1 (для растений на нижнем слое) … y0+15
    let mut arr = vec![AIR; 17 * 256];
    let mut dry = vec![false; 17 * 256];
    let mut any = false;
    for ly in 0..17 {
        let y = y0 - 1 + ly as i32;
        for lz in 0..16 {
            let z = z0 + lz as i32;
            for lx in 0..16 {
                let x = x0 + lx as i32;
                let (fx, fy, fz) = (x as f64 + 0.5, y as f64 + 0.5, z as f64 + 0.5);
                let m = metric(b, fx, fy, fz);
                let s6 = m.powf(1.0 / 6.0);
                // быстро: выше любого рельефа и любой жидкости
                if r * s6 > r + a + 0.5 {
                    continue;
                }
                let h = shape_h(t, hg.at(fx, fy, fz));
                let d = (r + h) - r * s6;
                let (bs, top) = classify(b, t, x, y, z, d, h, || {
                    let (g1, g2) = cg.as_ref().unwrap();
                    (g1.at(fx, fy, fz), g2.at(fx, fy, fz))
                });
                let i = ly << 8 | lz << 4 | lx;
                arr[i] = bs;
                dry[i] = top;
                any |= bs != AIR;
            }
        }
    }
    let mut c = arr.split_off(256); // слои y0..y0+15 (в arr остался слой y0−1)
    if any {
        veins(b, t, x0, y0, z0, &mut c);
        decorate(b, t, x0, y0, z0, &mut c, &dry, &hg);
    }
    // руины (только если рядом якорь ячейки сетки — иначе один хэш на ячейку)
    crate::space_ruins::stamp(crate::space_ruins::Src::Space(b), x0, y0, z0, &mut c);
    Some(PCube::Part(c))
}

/// Жилы руд (3–8 блоков) по ячейкам 4³; заменяют только камень типа.
fn veins(b: &Body, t: PType, x0: i32, y0: i32, z0: i32, c: &mut [BlockState]) {
    let r = b.r as f64;
    // глубина центра жилы без рельефа
    let d0_of = |cx: i32, cy: i32, cz: i32| r - r * metric(b, cx as f64 + 0.5, cy as f64 + 0.5, cz as f64 + 0.5).powf(1.0 / 6.0);
    debug_assert!(Some(t) == b.ptype);
    veins_c(&b.ctx(), x0, y0, z0, c, &d0_of);
}

/// Жилы руд для куба (x0,y0,z0). d0_of — глубина центра жилы; в мире планеты (w > 0) решётка замкнута по X и Z.
pub(crate) fn veins_c(pc: &PlanetCtx, x0: i32, y0: i32, z0: i32, c: &mut [BlockState], d0_of: &dyn Fn(i32, i32, i32) -> f64) {
    let t = pc.t;
    let seed = pc.seed;
    let wrap = (pc.w / 4) as i64;
    let ores = ores_table(t);
    const CELL: i32 = 4;
    // 1000 блоков · 5.5 (средняя жила) / 64 (блоков в ячейке)
    const SCALE: f64 = 1000.0 * 5.5 / 64.0;
    let lo = |v: i32| (v - 8).div_euclid(CELL);
    let hi = |v: i32| (v + 23).div_euclid(CELL);
    for gx in lo(x0)..=hi(x0) {
        for gy in lo(y0)..=hi(y0) {
            for gz in lo(z0)..=hi(z0) {
                let (hx, hz) = if wrap > 0 { ((gx as i64).rem_euclid(wrap), (gz as i64).rem_euclid(wrap)) } else { (gx as i64, gz as i64) };
                let hh = h3(hx, gy as i64, hz, seed + 70);
                let mut u = unit(hh) * SCALE;
                if u >= 60.0 {
                    continue; // ни в одну руду не попадёт (сумма весов ≤ 50 с запасом на глубину)
                }
                let h = |k: u64| unit(h3(hx, gy as i64, hz, seed + 71 + k));
                let (cx, cy, cz) = (gx * CELL + (h(1) * 4.0) as i32, gy * CELL + (h(2) * 4.0) as i32, gz * CELL + (h(3) * 4.0) as i32);
                let d0 = d0_of(cx, cy, cz);
                let deep = 0.5 + (d0 / 200.0).clamp(0.0, 1.0);
                let mut pick = None;
                for &(w, ore, rare) in ores {
                    let mut w = if rare { w * deep } else { w };
                    if ore == pal().cryo_ice && d0 > 60.0 {
                        w = 0.0; // криолёд — у поверхности
                    }
                    if u < w {
                        pick = Some(ore);
                        break;
                    }
                    u -= w;
                }
                let Some(ore) = pick else { continue };
                let n = 3 + (h(4) * 6.0) as i32; // 3..8
                let (mut x, mut y, mut z) = (cx, cy, cz);
                let mut step = h3(hx, gy as i64, hz, seed + 79);
                for _ in 0..n {
                    if (x0..x0 + 16).contains(&x) && (y0..y0 + 16).contains(&y) && (z0..z0 + 16).contains(&z) {
                        let i = (((y - y0) as usize) << 8) | (((z - z0) as usize) << 4) | (x - x0) as usize;
                        if stoneish(t, c[i]) {
                            c[i] = ore;
                        }
                    }
                    step = mix(step);
                    let dir = (step % 6) as i32;
                    let sg = if dir & 1 == 0 { 1 } else { -1 };
                    match dir / 2 {
                        0 => x += sg,
                        1 => y += sg,
                        _ => z += sg,
                    }
                }
            }
        }
    }
}

/// Растения, деревья, кактусы, ледяные шипы — только на верхней грани (+Y) и в пределах куба.
fn decorate(b: &Body, t: PType, x0: i32, y0: i32, z0: i32, c: &mut [BlockState], dry: &[bool], hg: &Grid<3>) {
    debug_assert!(Some(t) == b.ptype);
    // только верхняя грань (+Y)
    let upper = |x: i32, y: i32, z: i32| {
        let (dx, dz) = ((x - b.x).abs() as f64, (z - b.z).abs() as f64);
        let dy = (y - b.y) as f64;
        !(dy <= 0.0 || dx.max(dz) > 0.85 * dy)
    };
    decorate_c(&b.ctx(), x0, y0, z0, c, dry, &|x, y, z| hg.at(x, y, z), &upper);
}

/// Растения, деревья, кактусы, шипы: upper(x,y,z) — «здесь можно расти» (верхняя грань тела; в мире планеты всегда да),
/// hfun — сдвиг поверхности в точке (для шипов льда).
pub(crate) fn decorate_c(pc: &PlanetCtx, x0: i32, y0: i32, z0: i32, c: &mut [BlockState], dry: &[bool], hfun: &dyn Fn(f64, f64, f64) -> f64, upper: &dyn Fn(i32, i32, i32) -> bool) {
    let p = pal();
    let t = pc.t;
    let a = pc.amp as f64;
    let ci = |x: i32, y: i32, z: i32| (((y - y0) as usize) << 8) | (((z - z0) as usize) << 4) | (x - x0) as usize;
    for lz in 0..16i32 {
        for lx in 0..16i32 {
            let (x, z) = (x0 + lx, z0 + lz);
            for ly in 0..16i32 {
                let y = y0 + ly;
                if !upper(x, y, z) {
                    break; // не верхняя грань
                }
                let i = ci(x, y, z);
                if c[i] != AIR {
                    continue;
                }
                // под нами — сухой верх
                // dry — 17 слоёв от y0−1: блок под y — слой ly
                if !dry[(ly as usize) << 8 | (lz as usize) << 4 | lx as usize] {
                    continue;
                }
                let u = unit(h3(x as i64, y as i64, z as i64, pc.seed + 90));
                let pick = |k: u64| h3(x as i64, y as i64, z as i64, pc.seed + 91 + k);
                match t {
                    PType::Living => {
                        if u < 0.006 {
                            let hgt = 4 + (pick(0) % 3) as i32;
                            if (2..=13).contains(&lx) && (2..=13).contains(&lz) && y + hgt + 1 <= y0 + 15 {
                                tree(c, x0, y0, z0, x, y, z, hgt, pick(1));
                            }
                        } else if u < 0.20 {
                            c[i] = TALL_GRASS;
                        } else if u < 0.23 {
                            c[i] = FERN;
                        } else if u < 0.236 {
                            c[i] = DANDELION;
                        } else if u < 0.242 {
                            c[i] = block(38, (pick(0) % 9) as u16);
                        } else if u < 0.247 {
                            c[i] = p.biomass;
                        } else if u < 0.250 {
                            c[i] = p.healing_herb;
                        }
                    }
                    PType::Desert => {
                        if u < 0.004 {
                            let hgt = 1 + (pick(0) % 3) as i32;
                            for k in 0..hgt.min(y0 + 16 - y) {
                                c[ci(x, y + k, z)] = CACTUS;
                            }
                        } else if u < 0.014 {
                            c[i] = DEAD_BUSH;
                        }
                    }
                    PType::Acid => {
                        if u < 0.018 {
                            c[i] = p.toxic_mushroom;
                        } else if u < 0.034 {
                            c[i] = p.crimson_fungus;
                        }
                    }
                    PType::Ice => {
                        // шипы синего льда на пиках
                        let h = hfun(x as f64 + 0.5, y as f64, z as f64 + 0.5);
                        if h > 0.6 * a && u < 0.006 {
                            let hgt = 3 + (pick(0) % 6) as i32;
                            for k in 0..hgt.min(y0 + 16 - y) {
                                c[ci(x, y + k, z)] = p.blue_ice;
                            }
                            for (ox, oz) in [(1, 0), (-1, 0), (0, 1), (0, -1)] {
                                let (nx, nz) = (x + ox, z + oz);
                                if (x0..x0 + 16).contains(&nx) && (z0..z0 + 16).contains(&nz) {
                                    for k in 0..(hgt / 3).min(y0 + 16 - y) {
                                        let j = ci(nx, y + k, nz);
                                        if c[j] == AIR {
                                            c[j] = p.blue_ice;
                                        }
                                    }
                                }
                            }
                        }
                    }
                    _ => {}
                }
                break; // в столбце — один верх
            }
        }
    }
}

/// Дерево-куст: ствол hgt (4–6), листва (бревно и листья — в пределах куба, проверено снаружи).
fn tree(c: &mut [BlockState], x0: i32, y0: i32, z0: i32, x: i32, y: i32, z: i32, hgt: i32, seed: u64) {
    let ci = |x: i32, y: i32, z: i32| (((y - y0) as usize) << 8) | (((z - z0) as usize) << 4) | (x - x0) as usize;
    let top = y + hgt - 1;
    for ly in top - 2..=top + 1 {
        let rad: i32 = if ly <= top - 1 { 2 } else { 1 };
        for oz in -rad..=rad {
            for ox in -rad..=rad {
                let corner = ox.abs() == rad && oz.abs() == rad;
                if corner && (rad == 1 && ly == top + 1 || mix(seed ^ (ly * 31 + ox * 7 + oz) as u64) & 1 == 0) {
                    continue;
                }
                let j = ci(x + ox, ly, z + oz);
                if c[j] == AIR {
                    c[j] = LEAVES;
                }
            }
        }
    }
    for k in 0..hgt {
        c[ci(x, y + k, z)] = LOG;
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
        let (bx, by, bz) = (b.x, b.y, b.z);
        let r = if b.ptype.is_some() { b.r + b.amp + 13 } else { b.r };
        if x0 + 15 < bx - r || x0 > bx + r || y0 + 15 < by - r || y0 > by + r || z0 + 15 < bz - r || z0 > bz + r {
            continue;
        }
        if b.ptype.is_some() {
            match planet_cube(b, x0, y0, z0) {
                None => {}
                Some(PCube::Deep(v)) => return Some(v),
                Some(PCube::Part(v)) => {
                    if v.iter().any(|&s| s != AIR) {
                        if c.is_empty() {
                            c = v;
                        } else {
                            for (i, s) in v.into_iter().enumerate() {
                                if s != AIR {
                                    c[i] = s;
                                }
                            }
                        }
                    }
                }
            }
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
    bodies().iter().any(|b| if b.ptype.is_some() { planet_deep(b, x0, y0, z0) } else { far_corner_depth(b, x0, y0, z0).is_some() })
}

/// Стена карты: ломать нельзя.
pub fn is_wall(x: i32, y: i32, z: i32) -> bool {
    x.abs() >= SPACE_XZ || z.abs() >= SPACE_XZ || y <= MIN_Y || y >= MAX_Y
}

// ---------- поверхность: высота столбца, место посадки ----------

/// Верх рельефа на верхней грани (+Y) в столбце (x, z): (y твёрдого верха, сдвиг h); None — столбец мимо планеты.
/// Точный рельеф (без решётки), бисекция — генератор может отличаться на блок.
pub fn surface_y(b: &Body, x: i32, z: i32) -> Option<(i32, f64)> {
    let d = |y: i32| surface_at(b, x as f64 + 0.5, y as f64 + 0.5, z as f64 + 0.5);
    let (mut lo, mut hi) = (b.y, b.y + b.r + b.amp + 2);
    if d(lo).0 < 0.0 {
        return None;
    }
    while hi - lo > 1 {
        let mid = (lo + hi) / 2;
        if d(mid).0 >= 0.0 {
            lo = mid;
        } else {
            hi = mid;
        }
    }
    Some((lo, d(lo).1))
}

pub fn none_platform(_: &mut Vec<BlockState>, _: i32, _: i32, _: i32) {}

/// Самый верхний непустой блок столбца по генератору (в пределах y_lo..=y_hi): (y, блок).
pub fn column_top(x: i32, z: i32, y_lo: i32, y_hi: i32, cache: &mut std::collections::HashMap<(i32, i32, i32), Option<Vec<BlockState>>>) -> Option<(i32, BlockState)> {
    let mut y = y_hi;
    while y >= y_lo {
        let key = (x >> 4, y >> 4, z >> 4);
        let c = cache.entry(key).or_insert_with(|| gen(key.0, key.1, key.2, &none_platform));
        if let Some(c) = c {
            let bs = c[(((y & 15) as usize) << 8) | (((z & 15) as usize) << 4) | (x & 15) as usize];
            if bs != AIR {
                return Some((y, bs));
            }
            y -= 1;
        } else {
            y = (y & !15) - 1; // пустой куб — сразу ниже
        }
    }
    None
}

/// Место посадки на верхней грани планеты: ближайший к центру грани сухой столбец без растений; (x, y ног, z).
pub fn landing(b: &Body) -> (f64, f64, f64) {
    let t = b.ptype.unwrap_or(PType::Living);
    let mut cache = std::collections::HashMap::new();
    let ok_top = |bs: BlockState| bs == top_block(b, t, 0, 0, 0, 0.0) || bs == GRASS || bs == DIRT || bs == SAND || bs == SNOW || bs == pal().ai_plating;
    for ring in 0..60 {
        for k in 0..(ring * 8).max(1) {
            let ang = k as f64 / (ring * 8).max(1) as f64 * std::f64::consts::TAU;
            let (x, z) = (b.x + (ring as f64 * 12.0 * ang.cos()) as i32, b.z + (ring as f64 * 12.0 * ang.sin()) as i32);
            let Some((sy, h)) = surface_y(b, x, z) else { continue };
            if fluid_level(t, b.amp as f64).is_some_and(|(lvl, _)| h < lvl + 2.0) {
                continue;
            }
            if let Some((y, bs)) = column_top(x, z, sy - 8, sy + 16, &mut cache) {
                if ok_top(bs) {
                    return (x as f64 + 0.5, (y + 1) as f64, z as f64 + 0.5);
                }
            }
        }
    }
    (b.x as f64 + 0.5, (b.y + b.r + b.amp + 2) as f64, b.z as f64 + 0.5)
}

// ---------- сводка и превью ----------

/// Средняя скорость генерации куба на поверхности планеты (мс): кубы у места посадки 9×9 столбцов × 6 по высоте.
pub fn surface_speed(b: &Body) -> (f64, usize) {
    let (lx, ly, lz) = landing(b);
    let (cx, cy, cz) = ((lx as i32) >> 4, (ly as i32) >> 4, (lz as i32) >> 4);
    let t = std::time::Instant::now();
    let mut n = 0;
    for dx in -4..=4 {
        for dz in -4..=4 {
            for dy in -3..3 {
                std::hint::black_box(gen(cx + dx, cy + dy, cz + dz, &none_platform));
                n += 1;
            }
        }
    }
    (t.elapsed().as_secs_f64() * 1000.0 / n as f64, n)
}

/// Сводка для проверки: тела, расстояния, доля полей, скорость генерации.
pub fn info() {
    let bs = bodies();
    for (i, b) in bs.iter().enumerate() {
        let what = b.ptype.map_or("звезда".to_string(), |t| format!("{} (ранг {}), A={}", t.title(), i - 1, b.amp));
        println!("{:8} ({:>8}, {:>7}, {:>8}) r={:>5}  от точки появления {:>7.0}  {what}", b.name, b.x, b.y, b.z, b.r, b.dist0());
    }
    let ps: Vec<&Body> = planets().collect();
    let mut min = f64::MAX;
    for i in 0..ps.len() {
        for j in i + 1..ps.len() {
            let d = (((ps[i].x - ps[j].x) as f64).powi(2) + ((ps[i].y - ps[j].y) as f64).powi(2) + ((ps[i].z - ps[j].z) as f64).powi(2)).sqrt();
            min = min.min(d);
        }
    }
    println!("планет {}, минимум между центрами {:.0}", ps.len(), min);
    if ps.len() < PLANETS.len() {
        println!("ВНИМАНИЕ: перебор нашёл мест только для {} планет из {}", ps.len(), PLANETS.len());
    }
    if !pal().missing.is_empty() {
        println!("ВНИМАНИЕ: нет блоков {:?} — вместо них камень", pal().missing);
    }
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
    let mut all = 0.0;
    for b in &ps {
        let (ms, n) = surface_speed(b);
        all += ms;
        println!("поверхность {:8}: {n} кубов, в среднем {ms:.3} мс на куб", b.name);
    }
    println!("поверхность планет: в среднем {:.3} мс на куб (норма ≤ 2 мс)", all / ps.len().max(1) as f64);
}

/// Цвет блока для превью.
pub fn block_rgb(bs: BlockState) -> u32 {
    let p = pal();
    let id = bs >> 4;
    let custom = [
        (p.titanium, 0x9FE7FF), (p.solar_quartz, 0xFFF27A), (p.cryo_ice, 0x5CF2FF), (p.obsidian_shale, 0x3A1E52),
        (p.plasma, 0xFF3CF0), (p.rare_earth, 0xFFB020), (p.nickel, 0xC8D0A0), (p.ai_scrap, 0x9A7050),
        (p.nanochip, 0x20FF90), (p.ai_core, 0xFF2050), (p.ai_plating, 0x6A7282), (p.ai_conduit, 0x30E0FF),
        (p.biomass, 0x30E060), (p.healing_herb, 0xFF7AF0), (p.toxic_mushroom, 0xB8FF20), (p.basalt, 0x4D4D55),
        (p.smooth_basalt, 0x3E3E46), (p.blackstone, 0x2A2329), (p.deepslate, 0x4A4A50), (p.tuff, 0x6C6D62),
        (p.crimson_nylium, 0x8E1E22), (p.crimson_fungus, 0xD8402A), (p.blue_ice, 0x74A8FD), (p.magma, 0xE0601C),
    ];
    if let Some(&(_, c)) = custom.iter().find(|(b, _)| *b == bs && *b != STONE) {
        return c;
    }
    match (id, bs & 15) {
        (1, _) => 0x7D7D7D,
        (2, _) => 0x5F9F35,
        (3, _) => 0x86603B,
        (8 | 9, _) => 0x2F5FD0,
        (10 | 11, _) => 0xF06A10,
        (12, _) => 0xDBD3A0,
        (13, _) => 0x857F7B,
        (17, _) => 0x6B5130,
        (18, _) => 0x2F7A1C,
        (24, _) => 0xC9B985,
        (31, 2) => 0x4C8A2C,
        (31, _) => 0x78B848,
        (32, _) => 0x8B6B3A,
        (37, _) => 0xF0E030,
        (38, _) => 0xD02828,
        (79, _) => 0xA8C8FF,
        (80, _) => 0xF5FBFF,
        (81, _) => 0x0F7A1F,
        (159, 13) => 0x4C5A2A,
        (159, 5) => 0x7FA02C,
        (165, _) => 0x7FC86A,
        (174, _) => 0x8DB4F0,
        (208, _) => 0xE8A888, // железо
        (212, _) => 0xE07030, // медь
        (210, _) => 0x151515, // уголь
        (216, _) => 0x40405A, // кремний
        (207, _) => 0xE8F0FF, // серебро
        (215, _) => 0x2050E0, // кобальт
        (214, _) => 0x6A806A, // вольфрам
        (209, _) => 0x50FF40, // уран
        (206, _) => 0xF0F8FF, // платина
        // руины (space_ruins.rs)
        (4, _) => 0x777777,
        (5, _) => 0xA8823F,
        (41, _) => 0xF5D93A,
        (42, _) => 0xD8D8D8,
        (47, _) => 0x7A5A2E,
        (48, _) => 0x5E7A5E,
        (54, _) => 0xD07A1A,
        (58, _) => 0x8A5A2A,
        (98, 1) => 0x6E8A6E,
        (98, 2) => 0x666666,
        (98, _) => 0x8A8A8A,
        (102, _) => 0xBFE3F0,
        (112, _) => 0x4A1F26,
        (126, _) => 0xB08A45,
        (155, _) => 0xEFE9E0,
        (173, _) => 0x1C1C1C,
        (1043, _) => 0xBDBDC4,
        (1044, _) => 0x8FB6C8,
        (1045, _) => 0x7B8088,
        (1046, _) => 0xC8764A,
        (1047, _) => 0x3FBF7F,
        _ => 0xFF00FF,
    }
}

pub fn shade(c: u32, k: f64) -> u32 {
    let ch = |s: u32| (((c >> s) & 255) as f64 * k).clamp(0.0, 255.0) as u32;
    ch(16) << 16 | ch(8) << 8 | ch(0)
}

/// PNG (RGB, 8 бит) без сторонних библиотек: zlib — flate2.
pub fn write_png(path: &std::path::Path, w: usize, h: usize, px: &[u32]) -> std::io::Result<()> {
    use std::io::Write;
    fn crc(data: &[u8]) -> u32 {
        let mut c = 0xFFFF_FFFFu32;
        for &b in data {
            c ^= b as u32;
            for _ in 0..8 {
                c = if c & 1 != 0 { 0xEDB8_8320 ^ (c >> 1) } else { c >> 1 };
            }
        }
        !c
    }
    let mut raw = Vec::with_capacity(h * (w * 3 + 1));
    for y in 0..h {
        raw.push(0);
        for x in 0..w {
            let c = px[y * w + x];
            raw.extend_from_slice(&[(c >> 16) as u8, (c >> 8) as u8, c as u8]);
        }
    }
    let mut z = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::default());
    z.write_all(&raw)?;
    let idat = z.finish()?;
    let mut out = b"\x89PNG\r\n\x1a\n".to_vec();
    let mut chunk = |name: &[u8], data: &[u8]| {
        out.extend_from_slice(&(data.len() as u32).to_be_bytes());
        let mut body = name.to_vec();
        body.extend_from_slice(data);
        out.extend_from_slice(&body);
        out.extend_from_slice(&crc(&body).to_be_bytes());
    };
    let mut ihdr = Vec::new();
    ihdr.extend_from_slice(&(w as u32).to_be_bytes());
    ihdr.extend_from_slice(&(h as u32).to_be_bytes());
    ihdr.extend_from_slice(&[8, 2, 0, 0, 0]);
    chunk(b"IHDR", &ihdr);
    chunk(b"IDAT", &idat);
    chunk(b"IEND", &[]);
    std::fs::write(path, out)
}

const BG: u32 = 0x0A0A14;

/// Вид сверху на всю верхнюю грань (точный рельеф, верхний блок, тень по высоте и склону).
fn preview_top(b: &Body) -> Vec<u32> {
    let t = b.ptype.unwrap_or(PType::Living);
    let a = b.amp as f64;
    let big = (b.r + b.amp) as f64;
    let n = 512;
    let mut hs = vec![f64::NAN; n * n];
    let mut col = vec![BG; n * n];
    for j in 0..n {
        for i in 0..n {
            let x = b.x + ((i as f64 + 0.5) / n as f64 * 2.0 * big - big) as i32;
            let z = b.z + ((j as f64 + 0.5) / n as f64 * 2.0 * big - big) as i32;
            let Some((y, h)) = surface_y(b, x, z) else { continue };
            hs[j * n + i] = y as f64;
            col[j * n + i] = match fluid_level(t, a) {
                Some((lvl, fl)) if h < lvl => shade(block_rgb(fl), 0.75 + 0.25 * (h - lvl + a) / a),
                _ => block_rgb(top_block(b, t, x, y, z, h)),
            };
        }
    }
    let px = 2.0 * big / n as f64; // блоков на пиксель
    for j in 1..n {
        for i in 1..n {
            let (h0, h1) = (hs[j * n + i], hs[(j - 1) * n + i - 1]);
            if h0.is_nan() || h1.is_nan() {
                continue;
            }
            let slope = ((h0 - h1) / px).clamp(-1.5, 1.5);
            let k = (0.78 + 0.22 * (h0 - b.y as f64 - b.r as f64 + a) / (2.0 * a).max(1.0)) * (1.0 + 0.35 * slope);
            col[j * n + i] = shade(col[j * n + i], k);
        }
    }
    col
}

/// Вид сверху 128×128 блоков у места посадки по генератору (растения, деревья), 4 пикселя на блок.
fn preview_surface(b: &Body) -> Vec<u32> {
    let (lx, ly, lz) = landing(b);
    let (x0, z0) = (lx as i32 - 64, lz as i32 - 64);
    let mut cache = std::collections::HashMap::new();
    let mut col = vec![BG; 512 * 512];
    let mut hs = vec![0i32; 128 * 128];
    let mut cs = vec![BG; 128 * 128];
    for j in 0..128 {
        for i in 0..128 {
            if let Some((y, bs)) = column_top(x0 + i as i32, z0 + j as i32, ly as i32 - 2 * b.amp - 24, ly as i32 + 2 * b.amp + 24, &mut cache) {
                hs[j * 128 + i] = y;
                cs[j * 128 + i] = block_rgb(bs);
            }
        }
    }
    for j in 0..128 {
        for i in 0..128 {
            let h0 = hs[j * 128 + i];
            let h1 = if i > 0 && j > 0 { hs[(j - 1) * 128 + i - 1] } else { h0 };
            let k = 1.0 + 0.12 * ((h0 - h1) as f64).clamp(-3.0, 3.0) + 0.006 * (h0 as f64 - ly);
            let c = shade(cs[j * 128 + i], k);
            for dy in 0..4 {
                for dx in 0..4 {
                    col[(j * 4 + dy) * 512 + i * 4 + dx] = c;
                }
            }
        }
    }
    col
}

/// Разрез через центр (плоскость z = центр) — вся планета, точный блок без жил и растений.
fn preview_cut(b: &Body) -> Vec<u32> {
    let big = (b.r + b.amp + 8) as f64;
    let n = 512;
    let mut col = vec![BG; n * n];
    for j in 0..n {
        for i in 0..n {
            let x = b.x + ((i as f64 + 0.5) / n as f64 * 2.0 * big - big) as i32;
            let y = b.y + (big - (j as f64 + 0.5) / n as f64 * 2.0 * big) as i32;
            let bs = point_block(b, x, y, b.z);
            if bs != AIR {
                col[j * n + i] = block_rgb(bs);
            }
        }
    }
    col
}

/// Разрез 512×512 блоков у верхней грани по генератору (слои, пещеры, жилы руд, растения), блок = пиксель.
fn preview_cut_zoom(b: &Body) -> Vec<u32> {
    let (lx, _, lz) = landing(b);
    let x0 = lx as i32 - 256;
    let ytop = b.y + b.r + b.amp + 10;
    let z = lz as i32;
    let mut col = vec![BG; 512 * 512];
    let mut cy = (ytop - 511) >> 4;
    while cy <= ytop >> 4 {
        for cx in (x0 >> 4)..=((x0 + 511) >> 4) {
            if let Some(c) = gen(cx, cy, z >> 4, &none_platform) {
                for ly in 0..16 {
                    for lxx in 0..16 {
                        let (x, y) = (cx * 16 + lxx, cy * 16 + ly);
                        if x < x0 || x >= x0 + 512 || y > ytop || y <= ytop - 512 {
                            continue;
                        }
                        let bs = c[((ly as usize) << 8) | (((z & 15) as usize) << 4) | lxx as usize];
                        if bs != AIR {
                            col[((ytop - y) as usize) * 512 + (x - x0) as usize] = block_rgb(bs);
                        }
                    }
                }
            }
        }
        cy += 1;
    }
    col
}

/// --planet-preview <папка>: на каждую планету <NN>_<имя>_top.png и _cut.png (512×512) и лист <NN>_<имя>.png (1024×1024:
/// вид сверху на грань | 128×128 у места посадки / разрез через центр | разрез 512×512 у поверхности).
pub fn preview(dir: &std::path::Path) -> std::io::Result<()> {
    std::fs::create_dir_all(dir)?;
    let ps: Vec<(usize, &Body)> = planets().enumerate().collect();
    let res: Vec<std::io::Result<String>> = std::thread::scope(|s| {
        let hs: Vec<_> = ps
            .iter()
            .map(|&(i, b)| {
                s.spawn(move || {
                    let t0 = std::time::Instant::now();
                    let (top, surf, cut, cz) = (preview_top(b), preview_surface(b), preview_cut(b), preview_cut_zoom(b));
                    let name = format!("{i:02}_{}", translit(b.name));
                    write_png(&dir.join(format!("{name}_top.png")), 512, 512, &top)?;
                    write_png(&dir.join(format!("{name}_cut.png")), 512, 512, &cut)?;
                    let mut sheet = vec![0u32; 1024 * 1024];
                    for (q, img) in [&top, &surf, &cut, &cz].into_iter().enumerate() {
                        let (ox, oy) = ((q % 2) * 512, (q / 2) * 512);
                        for y in 0..512 {
                            sheet[(oy + y) * 1024 + ox..(oy + y) * 1024 + ox + 512].copy_from_slice(&img[y * 512..y * 512 + 512]);
                        }
                    }
                    write_png(&dir.join(format!("{name}.png")), 1024, 1024, &sheet)?;
                    Ok(format!("{name}: {} r={} — {:?}", b.ptype.unwrap().title(), b.r, t0.elapsed()))
                })
            })
            .collect();
        hs.into_iter().map(|h| h.join().unwrap()).collect()
    });
    for r in res {
        println!("{}", r?);
    }
    Ok(())
}

pub fn translit_of(s: &str) -> String {
    translit(s)
}

fn translit(s: &str) -> String {
    let map = [
        ('а', "a"), ('б', "b"), ('в', "v"), ('г', "g"), ('д', "d"), ('е', "e"), ('ж', "zh"), ('з', "z"), ('и', "i"), ('й', "y"),
        ('к', "k"), ('л', "l"), ('м', "m"), ('н', "n"), ('о', "o"), ('п', "p"), ('р', "r"), ('с', "s"), ('т', "t"), ('у', "u"),
        ('ф', "f"), ('х', "h"), ('ц', "c"), ('ч', "ch"), ('ш', "sh"), ('ы', "y"), ('э', "e"), ('ю', "yu"), ('я', "ya"),
    ];
    s.to_lowercase().chars().map(|c| map.iter().find(|m| m.0 == c).map_or(c.to_string(), |m| m.1.to_string())).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn d(a: (i32, i32, i32), b: (i32, i32, i32)) -> f64 {
        (((a.0 - b.0) as f64).powi(2) + ((a.1 - b.1) as f64).powi(2) + ((a.2 - b.2) as f64).powi(2)).sqrt()
    }

    #[test]
    fn new_blocks_present() {
        assert!(pal().missing.is_empty(), "нет блоков: {:?}", pal().missing);
        for n in NEW_BLOCKS {
            assert!(crate::blocks::id_by_name(n).is_some(), "{n}");
        }
    }

    #[test]
    fn planet_set() {
        let ps: Vec<&Body> = planets().collect();
        assert_eq!(ps.len(), 9);
        assert_eq!((ps[0].x, ps[0].y, ps[0].z, ps[0].r), (-18_000, -3_000, 12_000, 2_500));
        for (i, b) in ps.iter().enumerate() {
            assert_eq!(b.name, PLANETS[i].0);
            assert_eq!(b.ptype, Some(PLANETS[i].1));
            assert!((1_200..=2_500).contains(&b.r));
            assert!(b.dist0() >= 15_000.0);
            if i > 0 {
                assert!(d((b.x, b.y, b.z), (SUN.0, SUN.1, SUN.2)) >= 40_000.0); // первая — на прежнем месте, как была
            }
            if i >= 2 {
                assert!(b.dist0() >= ps[i - 1].dist0(), "ранги не по расстоянию");
            }
            for o in &ps[i + 1..] {
                assert!(d((b.x, b.y, b.z), (o.x, o.y, o.z)) >= 70_000.0);
            }
        }
        // места — те же, что у первых девяти прежних планет
        let old = legacy_planets();
        assert_eq!(old.len(), 10);
        for b in &ps {
            assert!(old[..9].iter().any(|o| (o.0, o.1, o.2) == (b.x, b.y, b.z)));
        }
    }

    /// Кубы у места посадки: верхние блоки, пещеры, руды своего типа и чужих нет.
    #[test]
    fn layers_caves_ores() {
        let all_ores: Vec<BlockState> = [PType::Living, PType::Desert, PType::Ice, PType::Volcanic, PType::Acid, PType::Ai]
            .iter()
            .flat_map(|&t| ores_table(t).iter().map(|o| o.1))
            .collect();
        for b in planets() {
            let t = b.ptype.unwrap();
            let (lx, ly, lz) = landing(b);
            let mut cache = std::collections::HashMap::new();
            // верх: 64 столбца рядом с местом посадки
            let mut tops = std::collections::HashMap::<BlockState, usize>::new();
            for k in 0..64 {
                let (x, z) = (lx as i32 + (k % 8) * 5 - 20, lz as i32 + (k / 8) * 5 - 20);
                if let Some((_, bs)) = column_top(x, z, ly as i32 - 120, ly as i32 + 120, &mut cache) {
                    *tops.entry(bs).or_default() += 1;
                }
            }
            let want: &[BlockState] = match t {
                PType::Living => &[GRASS, SAND, WATER, TALL_GRASS, FERN, LEAVES, LOG, DANDELION],
                PType::Desert => &[SAND, GRAVEL, CACTUS, DEAD_BUSH],
                PType::Ice => &[SNOW, pal().blue_ice],
                PType::Volcanic => &[pal().basalt, pal().blackstone, pal().magma, LAVA],
                PType::Acid => &[pal().crimson_nylium, GREEN_TERRACOTTA, LIME_TERRACOTTA, SLIME, pal().toxic_mushroom, pal().crimson_fungus],
                PType::Ai => &[pal().ai_plating, pal().ai_conduit],
            };
            let good: usize = tops.iter().filter(|(k, _)| want.contains(k) || (**k >> 4 == 38)).map(|e| e.1).sum();
            assert!(good >= 56, "{}: верх не тот: {tops:?}", b.name);
            // разрез у поверхности: 6×6 столбцов кубов × 20 по глубине
            let (mut cave, mut own, mut foreign) = (0usize, std::collections::HashSet::new(), 0usize);
            let (cx, cy, cz) = ((lx as i32) >> 4, (ly as i32) >> 4, (lz as i32) >> 4);
            for dx in 0..6 {
                for dz in 0..6 {
                    for dy in 1..20 {
                        let Some(c) = gen(cx + dx, cy - dy, cz + dz, &none_platform) else { continue };
                        for (i, &s) in c.iter().enumerate() {
                            let (x, y, z) = ((cx + dx) * 16 + (i & 15) as i32, (cy - dy) * 16 + (i >> 8) as i32, (cz + dz) * 16 + ((i >> 4) & 15) as i32);
                            if s == AIR || s == LAVA {
                                if surface_at(b, x as f64 + 0.5, y as f64 + 0.5, z as f64 + 0.5).0 > 8.0 {
                                    cave += 1;
                                }
                            } else if ores_table(t).iter().any(|o| o.1 == s) {
                                own.insert(s);
                            } else if all_ores.contains(&s) && s != pal().obsidian_shale {
                                foreign += 1;
                            }
                        }
                    }
                }
            }
            let common = ores_table(t).iter().filter(|o| o.0 >= 6.0).count();
            assert!(cave > 50, "{}: пещер нет ({cave})", b.name);
            assert!(own.len() >= common, "{}: руд своего типа {} из {common}", b.name, own.len());
            assert_eq!(foreign, 0, "{}: чужие руды", b.name);
        }
    }

    /// Недра: full() ⇒ куб из непрозрачных блоков.
    #[test]
    fn deep_is_full() {
        for b in planets() {
            let (cx, cy, cz) = (b.x >> 4, (b.y + b.r - b.r / 2) >> 4, b.z >> 4);
            assert!(full(cx, cy, cz), "{}", b.name);
            let c = gen(cx, cy, cz, &none_platform).unwrap();
            assert!(c.iter().all(|&s| crate::world::opaque(s >> 4)), "{}: в недрах не сплошное", b.name);
            // у поверхности — не «закрытый»
            let (_, ly, _) = landing(b);
            assert!(!full(b.x >> 4, (ly as i32) >> 4, b.z >> 4));
        }
    }

    /// Дальние астероиды: никель и лишняя платина встречаются, прежние руды на своих местах; у базы — как было.
    #[test]
    fn far_asteroids_nickel() {
        let (mut nickel, mut same, mut near_new) = (0, true, 0);
        for k in 0..300u64 {
            let seed = mix(k + 1);
            let far = Rock { x: 0.0, y: 0.0, z: 0.0, r: 10.0, seed, meteor: false, far: true };
            let near = Rock { far: false, ..far };
            for i in 0..200 {
                let (a, b) = (rock_block(&far, i, i * 3, i * 7), rock_block(&near, i, i * 3, i * 7));
                if a == pal().nickel {
                    nickel += 1;
                    same &= ASTEROID.contains(&b);
                } else if a != b && !(a == PLATINUM && ASTEROID.contains(&b)) {
                    same = false;
                }
                near_new += (b == pal().nickel) as i32;
            }
        }
        assert!(nickel > 300, "никеля мало: {nickel}");
        assert!(same, "у дальних астероидов сдвинулись прежние руды");
        assert_eq!(near_new, 0);
    }

    /// Скорость: куб на поверхности ≤ 2 мс в среднем (сборка release).
    #[test]
    fn surface_speed_ok() {
        if cfg!(debug_assertions) {
            return;
        }
        let mut all = 0.0;
        for b in planets() {
            all += surface_speed(b).0;
        }
        let avg = all / 9.0;
        println!("поверхность: {avg:.3} мс на куб");
        assert!(avg <= 2.0, "медленно: {avg:.3} мс");
    }
}
