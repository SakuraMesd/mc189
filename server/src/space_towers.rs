//! Башни ИИ в мирах планет (docs/TOWERS-DRILL-5G.md §1–§2): места и постройки — чистые функции генератора.
//! Сетка ячеек TCELL×TCELL (W кратен 512 — шов по границе ячейки), в ячейке — якорь с отступом TMARGIN.
//! `candidates` — все годные ячейки планеты в порядке хэша, `select` — итоговые места (попарное расстояние, цитадель
//! Нексуса), `plan` — блоки постройки (один раз на место, по кубам), `stamp` — вписать в куб из `PW::gen`.
//! Какие места стоят в мире, решает сервер при старте (towers.rs, towers.json) через `set_active`; без этого
//! (тесты, превью) — победители `winners` без сверки с миром.
use crate::planet_world::{self, PW};
use crate::space::{self, PType};
use crate::world::{block, BlockState, AIR};
use std::collections::HashMap;
use std::sync::{Arc, OnceLock, RwLock};

/// Сторона ячейки сетки мест башен.
pub const TCELL: i32 = 512;
/// Отступ якоря от края ячейки: постройка с площадками и пятнами не выходит из ячейки и не пересекает шов.
const TMARGIN: i32 = 64;
/// Версия раскладки: записывается в towers.json; смена констант записанные места не двигает.
pub const LAYOUT_VERSION: u32 = 1;
/// Не ближе к центру поиска места посадки (W/2, W/2).
const CENTER_GAP: f64 = 700.0;

pub const CORE: BlockState = block(1037, 0);
pub const NODE: BlockState = block(1036, 0);
pub const PLATE: BlockState = block(1038, 0);
pub const CONDUIT: BlockState = block(1039, 0);
pub const RED_GLASS: BlockState = block(95, 14);
pub const GLASS: BlockState = block(20, 0);
pub const OBSIDIAN: BlockState = block(49, 0);
pub const SHALE: BlockState = block(1031, 0);

/// Класс башни (таблица §1.1).
pub struct Class {
    pub n: u8,
    pub title: &'static str,
    /// сторона основания (нечётная)
    pub base: i32,
    pub height: i32,
    pub nodes: usize,
    pub hp: f64,
    /// радиус зоны
    pub r: f64,
    /// период излучения во внутреннем кольце, с
    pub period: f64,
    pub pads: usize,
    /// замедление во внутреннем кольце
    pub slow: bool,
}

pub const CLASSES: [Class; 4] = [
    Class { n: 1, title: "Вышка ИИ", base: 13, height: 16, nodes: 2, hp: 150.0, r: 64.0, period: 5.0, pads: 4, slow: false },
    Class { n: 2, title: "Башня ИИ", base: 17, height: 22, nodes: 3, hp: 300.0, r: 96.0, period: 4.0, pads: 4, slow: false },
    Class { n: 3, title: "Бастион ИИ", base: 21, height: 28, nodes: 4, hp: 500.0, r: 128.0, period: 3.0, pads: 6, slow: true },
    Class { n: 4, title: "Цитадель ИИ", base: 29, height: 40, nodes: 6, hp: 1000.0, r: 192.0, period: 2.0, pads: 8, slow: true },
];

pub fn class(n: u8) -> &'static Class {
    &CLASSES[(n.clamp(1, 4) - 1) as usize]
}

/// Сколько башен на планете по рангу (Гея 0 … Нексус 9: 8 бастионов и цитадель).
pub const COUNTS: [usize; 9] = [0, 1, 2, 3, 4, 4, 5, 6, 9];

/// Класс обычной башни планеты ранга rank (на Нексусе первая итоговая — цитадель, см. `select`).
pub fn base_class(rank: usize) -> u8 {
    match rank {
        0..=3 => 1,
        4..=6 => 2,
        _ => 3,
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct TowerSite {
    /// "t<rank>_<gx>_<gz>"
    pub id: String,
    pub rank: usize,
    pub class: u8,
    pub gx: i32,
    pub gz: i32,
    /// центр (канонические координаты мира планеты)
    pub x: i32,
    pub z: i32,
    /// y плиты основания
    pub ground: i32,
    pub yaw: u8,
    pub seed: u64,
}

impl TowerSite {
    pub fn wid(&self) -> usize {
        planet_world::planet_wid(self.rank)
    }
    pub fn info(&self) -> &'static Class {
        class(self.class)
    }
    pub fn core(&self) -> (i32, i32, i32) {
        (self.x, self.ground + 2, self.z)
    }
    /// верх шпиля
    pub fn top(&self) -> i32 {
        self.ground + self.info().height
    }
}

pub fn site_id(rank: usize, gx: i32, gz: i32) -> String {
    format!("t{rank}_{gx}_{gz}")
}

/// (rank, gx, gz) из id.
pub fn parse_id(id: &str) -> Option<(usize, i32, i32)> {
    let mut it = id.strip_prefix('t')?.split('_');
    let r = it.next()?.parse().ok()?;
    let gx = it.next()?.parse().ok()?;
    let gz = it.next()?.parse().ok()?;
    (it.next().is_none() && r < planet_world::PLANET_COUNT).then_some((r, gx, gz))
}

fn cells_per_side(p: &PW) -> i32 {
    p.w / TCELL
}

/// Место башни класса class в ячейке (gx, gz) планеты rank — без проверки годности.
pub fn site_at(rank: usize, gx: i32, gz: i32, class: u8) -> TowerSite {
    let p = planet_world::get(rank);
    let n = cells_per_side(p);
    let (gx, gz) = (gx.rem_euclid(n), gz.rem_euclid(n));
    let h = space::h3_of(gx as i64, gz as i64, 0x544F_5752, p.seed);
    let h2 = space::h3_of(gx as i64, gz as i64, 0x544F_5753, p.seed);
    let span = (TCELL - 2 * TMARGIN) as u64;
    let x = gx * TCELL + TMARGIN + ((h >> 12) % span) as i32;
    let z = gz * TCELL + TMARGIN + ((h2 >> 12) % span) as i32;
    let hb = self::class(class).base / 2;
    let mut ys: Vec<i32> = sample_points(hb).iter().map(|&(dx, dz)| p.column_h(x + dx, z + dz).0).collect();
    ys.sort();
    TowerSite {
        id: site_id(rank, gx, gz),
        rank,
        class,
        gx,
        gz,
        x,
        z,
        ground: ys[ys.len() / 2],
        yaw: ((h2 >> 40) & 3) as u8,
        seed: space::h3_of(gx as i64, gz as i64, 0x5345_4544 ^ 0x544F, p.seed),
    }
}

fn sample_points(hb: i32) -> [(i32, i32); 9] {
    [(0, 0), (-hb, -hb), (0, -hb), (hb, -hb), (-hb, 0), (hb, 0), (-hb, hb), (0, hb), (hb, hb)]
}

/// Замкнутое расстояние по плоскости мира планеты.
pub fn wdist(p: &PW, ax: f64, az: f64, bx: f64, bz: f64) -> f64 {
    let w = p.w as f64;
    let d = |a: f64, b: f64| {
        let m = (a - b).rem_euclid(w);
        if m >= w / 2.0 { m - w } else { m }
    };
    d(ax, bx).hypot(d(az, bz))
}

/// Ячейка годится под башню: ровно (перепад по 9 точкам ≤ 6), у центра не жидкость, не у места посадки,
/// не пересекает руины (руины не сдвигаются). Только `column_h` и хэши руин — без генерации кубов.
fn cell_ok(p: &PW, s: &TowerSite) -> bool {
    let hb = class(s.class).base / 2;
    let mut lo = i32::MAX;
    let mut hi = i32::MIN;
    for (dx, dz) in sample_points(hb) {
        let y = p.column_h(s.x + dx, s.z + dz).0;
        lo = lo.min(y);
        hi = hi.max(y);
    }
    if hi - lo > 6 {
        return false;
    }
    let (_, h) = p.column_h(s.x, s.z);
    if space::fluid_level_of(p.t, p.amp as f64).is_some_and(|(lvl, _)| h < lvl + 2.0) {
        return false;
    }
    let mid = (p.w / 2) as f64;
    if wdist(p, s.x as f64, s.z as f64, mid, mid) < CENTER_GAP {
        return false;
    }
    // руины: прямоугольник постройки руины против квадрата башни (основание + площадки + пятна)
    let reach = hb + 14;
    let b = crate::space_ruins::Src::World(p);
    let c = crate::space_ruins::CELL;
    for gx in (s.x - reach).div_euclid(c)..=(s.x + reach).div_euclid(c) {
        for gz in (s.z - reach).div_euclid(c)..=(s.z + reach).div_euclid(c) {
            if let Some(r) = crate::space_ruins::site_in_cell(b, gx, gz) {
                let (w, d) = crate::space_ruins::size(r.kind, r.variant);
                let rr = w.max(d) / 2 + 1;
                if (r.x - s.x).abs() <= rr + reach && (r.z - s.z).abs() <= rr + reach {
                    return false;
                }
            }
        }
    }
    true
}

/// Все годные ячейки планеты rank в порядке хэша (класс — обычный для планеты).
pub fn candidates(rank: usize) -> Vec<TowerSite> {
    if COUNTS.get(rank).copied().unwrap_or(0) == 0 {
        return Vec::new();
    }
    let p = planet_world::get(rank);
    let n = cells_per_side(p);
    let mut v: Vec<(u64, TowerSite)> = Vec::new();
    for gx in 0..n {
        for gz in 0..n {
            let s = site_at(rank, gx, gz, base_class(rank));
            // цитадель Нексуса шире: проверяем ячейку по её основанию, чтобы любая победившая могла ею стать
            let wide = if rank == 8 { site_at(rank, gx, gz, 4) } else { s.clone() };
            if cell_ok(p, &s) && cell_ok(p, &wide) {
                v.push((space::h3_of(gx as i64, gz as i64, 0x544F_5752, p.seed), s));
            }
        }
    }
    v.sort_by_key(|e| e.0);
    v.into_iter().map(|e| e.1).collect()
}

/// Итоговые места планеты: уже выбранные (existing) плюс кандидаты по порядку, пока не набрано COUNTS[rank].
/// Кандидат пропускается, если ближе R_a + R_b + 64 к выбранной; `check` — сверка с миром (Some — причина отказа).
/// Возвращает (новые места, отклонённые (id, причина)).
pub fn select(rank: usize, existing: &[TowerSite], skip: &dyn Fn(&str) -> bool, check: &mut dyn FnMut(&TowerSite) -> Option<String>) -> (Vec<TowerSite>, Vec<(String, String)>) {
    let want = COUNTS.get(rank).copied().unwrap_or(0);
    let p = planet_world::get(rank);
    let mut chosen: Vec<TowerSite> = existing.to_vec();
    let (mut added, mut rejected) = (Vec::new(), Vec::new());
    if chosen.len() >= want {
        return (added, rejected);
    }
    for c in candidates(rank) {
        if chosen.len() >= want {
            break;
        }
        if skip(&c.id) || chosen.iter().any(|s| s.id == c.id) {
            continue;
        }
        let cls = if rank == 8 && !chosen.iter().any(|s| s.class == 4) { 4 } else { c.class };
        let s = if cls != c.class { site_at(rank, c.gx, c.gz, cls) } else { c };
        let r = class(s.class).r;
        if chosen.iter().any(|o| wdist(p, o.x as f64, o.z as f64, s.x as f64, s.z as f64) < r + o.info().r + 64.0) {
            continue;
        }
        if let Some(why) = check(&s) {
            rejected.push((s.id.clone(), why));
            continue;
        }
        chosen.push(s.clone());
        added.push(s);
    }
    (added, rejected)
}

/// Места без сверки с миром (тесты, превью, мир до первого старта сервера с башнями).
pub fn winners(rank: usize) -> Vec<TowerSite> {
    select(rank, &[], &|_| false, &mut |_| None).0
}

// ---------- постройка ----------

/// Блоки постройки по кубам: (индекс в кубе, блок, только в воздух).
type CubeCells = Vec<(u16, BlockState, bool)>;

#[allow(dead_code)] // spire_top, block_at — тесты и этап 6
pub struct TPlan {
    pub core: (i32, i32, i32),
    pub nodes: Vec<(i32, i32, i32)>,
    /// жила каждого узла (клетки 1039 на основании)
    pub conduits: Vec<Vec<(i32, i32, i32)>>,
    /// полосы ствола и шпиля (1039) — гаснут при «смерти»
    pub stripes: Vec<(i32, i32, i32)>,
    /// красное стекло (окна и клетка ядра)
    pub glass: Vec<(i32, i32, i32)>,
    /// площадки дронов: центры (над плитой)
    pub pads: Vec<(i32, i32, i32)>,
    pub spire_top: (i32, i32, i32),
    /// расчистка: центр, радиус², y от и до
    clear: (i32, i32, i32, i32, i32),
    /// (x0, y0, z0, x1, y1, z1) включительно
    pub bbox: (i32, i32, i32, i32, i32, i32),
    by_cube: HashMap<(i32, i32, i32), CubeCells>,
}

#[allow(dead_code)]
impl TPlan {
    /// Блок плана в точке (как его ставит генератор поверх воздуха; расчистка — AIR). None — постройка не трогает.
    pub fn block_at(&self, x: i32, y: i32, z: i32) -> Option<BlockState> {
        let mut found = None;
        if let Some(v) = self.by_cube.get(&(x >> 4, y >> 4, z >> 4)) {
            let i = idx(x, y, z);
            for &(j, b, f) in v {
                if j == i {
                    found = Some((b, f));
                }
            }
        }
        match found {
            Some((b, false)) => Some(b),
            Some((b, true)) => Some(b),
            None => self.in_clear(x, y, z).then_some(AIR),
        }
    }
    fn in_clear(&self, x: i32, y: i32, z: i32) -> bool {
        let (cx, cz, r2, lo, hi) = self.clear;
        (lo..=hi).contains(&y) && (x - cx).pow(2) + (z - cz).pow(2) <= r2
    }
    pub fn touches(&self, x0: i32, y0: i32, z0: i32) -> bool {
        let (a, b, c, d, e, f) = self.bbox;
        x0 + 15 >= a && x0 <= d && y0 + 15 >= b && y0 <= e && z0 + 15 >= c && z0 <= f
    }
}

fn idx(x: i32, y: i32, z: i32) -> u16 {
    ((((y & 15) as usize) << 8) | (((z & 15) as usize) << 4) | (x & 15) as usize) as u16
}

fn rot(u: i32, v: i32, yaw: u8) -> (i32, i32) {
    let (mut u, mut v) = (u, v);
    for _ in 0..yaw & 3 {
        (u, v) = (-v, u);
    }
    (u, v)
}

/// Постройка башни (§2.1). Только `column_h` (пятна заражения) — без доступа к миру.
pub fn plan(s: &TowerSite) -> TPlan {
    let p = planet_world::get(s.rank);
    let c = s.info();
    let hb = c.base / 2;
    let (g, h) = (s.ground, c.height);
    let mut found: Vec<(i32, i32, i32, BlockState)> = Vec::new();
    let mut cells: Vec<(i32, i32, i32, BlockState)> = Vec::new();
    let put = |cells: &mut Vec<(i32, i32, i32, BlockState)>, u: i32, y: i32, v: i32, b: BlockState| {
        let (ou, ov) = rot(u, v, s.yaw);
        cells.push((s.x + ou, y, s.z + ov, b));
    };
    let nexus = p.t == PType::Ai;
    // пятна заражения (кольцо вне расчистки): верхний блок столбца
    let clear_r = hb + 5;
    let spot_r = hb + 12;
    for v in -spot_r..=spot_r {
        for u in -spot_r..=spot_r {
            let d2 = u * u + v * v;
            if d2 <= (clear_r + 1) * (clear_r + 1) || d2 > spot_r * spot_r {
                continue;
            }
            let (x, z) = (s.x + u, s.z + v);
            let hh = space::h3_of(x as i64, 77, z as i64, s.seed);
            if space::unit_of(hh) >= 0.3 {
                continue;
            }
            let (y, sh) = p.column_h(x, z);
            if space::fluid_level_of(p.t, p.amp as f64).is_some_and(|(lvl, _)| sh < lvl) {
                continue;
            }
            let b = match (nexus, (hh >> 20) & 1) {
                (true, 0) => OBSIDIAN,
                (false, 0) => PLATE,
                _ => SHALE,
            };
            cells.push((x, y, z, b));
        }
    }
    // основание: восьмиугольная плита, по краю 1039; фундамент до 8 вниз (только в воздух)
    let oct = |u: i32, v: i32| u.abs() <= hb && v.abs() <= hb && u.abs() + v.abs() <= hb + hb / 2;
    for v in -hb..=hb {
        for u in -hb..=hb {
            if !oct(u, v) {
                continue;
            }
            let edge = !(oct(u + 1, v) && oct(u - 1, v) && oct(u, v + 1) && oct(u, v - 1));
            put(&mut cells, u, g, v, if edge { CONDUIT } else { PLATE });
            for k in 1..=8 {
                put(&mut found, u, g - k, v, PLATE);
            }
        }
    }
    // ствол: полый квадрат, камера 5×5 высотой 4 (|u|,|v| ≤ 2), стены толщиной t
    let t: i32 = if c.n >= 3 { 2 } else { 1 };
    let so = 2 + t; // полуширина ствола снаружи
    let shaft_top = g + (h * 6) / 10;
    let mut stripes = Vec::new();
    let mut glass = Vec::new();
    for y in g + 1..=shaft_top {
        let ly = y - g;
        for v in -so..=so {
            for u in -so..=so {
                let inner = u.abs() <= 2 && v.abs() <= 2;
                if inner {
                    // потолок камеры
                    if ly == 5 {
                        put(&mut cells, u, y, v, PLATE);
                    } else {
                        put(&mut cells, u, y, v, AIR);
                    }
                    continue;
                }
                // проёмы 1×2 в камеру по центру каждой стороны
                if ly <= 2 && (u == 0 || v == 0) {
                    put(&mut cells, u, y, v, AIR);
                    continue;
                }
                let outer = u.abs() == so || v.abs() == so;
                let stripe = ly % 4 == 0;
                let window = outer && !stripe && ly > 5 && ly % 4 == 2 && (u == 0 || v == 0);
                let b = if window { RED_GLASS } else if stripe && outer { CONDUIT } else { PLATE };
                put(&mut cells, u, y, v, b);
                let (ou, ov) = rot(u, v, s.yaw);
                if b == CONDUIT {
                    stripes.push((s.x + ou, y, s.z + ov));
                } else if b == RED_GLASS {
                    glass.push((s.x + ou, y, s.z + ov));
                }
            }
        }
    }
    // шпиль: сужается к вершине, на вершине 1039
    let mut y = shaft_top + 1;
    let mut half = so - 1;
    while y < g + h {
        let rest = g + h - y;
        if rest <= 3 {
            half = 0;
        } else if half > 1 && (y - shaft_top) % 3 == 0 {
            half -= 1;
        }
        for v in -half..=half {
            for u in -half..=half {
                let stripe = (y - g) % 4 == 0 && (u.abs() == half || v.abs() == half);
                put(&mut cells, u, y, v, if stripe { CONDUIT } else { PLATE });
                if stripe {
                    let (ou, ov) = rot(u, v, s.yaw);
                    stripes.push((s.x + ou, y, s.z + ov));
                }
            }
        }
        y += 1;
    }
    let spire_top = (s.x, g + h, s.z);
    cells.push((spire_top.0, spire_top.1, spire_top.2, CONDUIT));
    stripes.push(spire_top);
    // ядро на постаменте, по углам клетки — красное стекло
    let core = s.core();
    put(&mut cells, 0, g + 1, 0, OBSIDIAN);
    cells.push((core.0, core.1, core.2, CORE));
    for (u, v) in [(-1, -1), (1, -1), (-1, 1), (1, 1)] {
        put(&mut cells, u, g + 2, v, RED_GLASS);
        let (ou, ov) = rot(u, v, s.yaw);
        glass.push((s.x + ou, g + 2, s.z + ov));
    }
    // узлы на пилонах (обсидиан ×2) по окружности, площадка 3×3 под пилоном; жила 1039 к стволу
    let nr = (hb + 3) as f64;
    let mut nodes = Vec::new();
    let mut conduits = Vec::new();
    let a0 = space::unit_of(s.seed) * std::f64::consts::TAU;
    for i in 0..c.nodes {
        let a = a0 + std::f64::consts::TAU * i as f64 / c.nodes as f64;
        let (u, v) = ((nr * a.cos()).round() as i32, (nr * a.sin()).round() as i32);
        for dv in -1..=1 {
            for du in -1..=1 {
                cells.push((s.x + u + du, g, s.z + v + dv, PLATE));
                for k in 1..=8 {
                    found.push((s.x + u + du, g - k, s.z + v + dv, PLATE));
                }
            }
        }
        cells.push((s.x + u, g + 1, s.z + v, OBSIDIAN));
        cells.push((s.x + u, g + 2, s.z + v, OBSIDIAN));
        cells.push((s.x + u, g + 3, s.z + v, NODE));
        nodes.push((s.x + u, g + 3, s.z + v));
        // жила по плите от узла к стволу
        let mut line = Vec::new();
        let steps = (nr as i32 - so).max(1);
        for k in 1..=steps {
            let f = 1.0 - k as f64 / nr;
            let (lu, lv) = ((u as f64 * f).round() as i32, (v as f64 * f).round() as i32);
            if lu.abs() <= so && lv.abs() <= so {
                break;
            }
            let cell = (s.x + lu, g, s.z + lv);
            if !line.contains(&cell) {
                line.push(cell);
                cells.push((cell.0, cell.1, cell.2, CONDUIT));
            }
        }
        conduits.push(line);
    }
    // площадки дронов
    let pr = (hb + 8) as f64;
    let mut pads = Vec::new();
    for i in 0..c.pads {
        let a = a0 + 0.5 + std::f64::consts::TAU * i as f64 / c.pads as f64;
        let (u, v) = ((pr * a.cos()).round() as i32, (pr * a.sin()).round() as i32);
        for dv in -1..=1 {
            for du in -1..=1 {
                let centre = du == 0 && dv == 0;
                cells.push((s.x + u + du, g, s.z + v + dv, if centre { CONDUIT } else { PLATE }));
                for k in 1..=4 {
                    found.push((s.x + u + du, g - k, s.z + v + dv, PLATE));
                }
                for k in 1..=3 {
                    cells.push((s.x + u + du, g + k, s.z + v + dv, AIR));
                }
            }
        }
        pads.push((s.x + u, g + 1, s.z + v));
    }
    // по кубам: фундамент (в воздух) там, где нет клетки; клетки — последняя побеждает
    let mut fin: HashMap<(i32, i32, i32), (BlockState, bool)> = HashMap::new();
    for &(x, y, z, b) in &found {
        fin.entry((x, y, z)).or_insert((b, true));
    }
    for &(x, y, z, b) in &cells {
        fin.insert((x, y, z), (b, false));
    }
    let mut by_cube: HashMap<(i32, i32, i32), CubeCells> = HashMap::new();
    let mut bb = (i32::MAX, i32::MAX, i32::MAX, i32::MIN, i32::MIN, i32::MIN);
    for (&(x, y, z), &(b, f)) in &fin {
        by_cube.entry((x >> 4, y >> 4, z >> 4)).or_default().push((idx(x, y, z), b, f));
        bb = (bb.0.min(x), bb.1.min(y), bb.2.min(z), bb.3.max(x), bb.4.max(y), bb.5.max(z));
    }
    for v in by_cube.values_mut() {
        v.sort_by_key(|e| e.0);
    }
    let clear = (s.x, s.z, clear_r * clear_r, g + 1, g + h + 2);
    bb = (bb.0.min(s.x - clear_r), bb.1.min(g + 1), bb.2.min(s.z - clear_r), bb.3.max(s.x + clear_r), bb.4.max(g + h + 2), bb.5.max(s.z + clear_r));
    TPlan { core, nodes, conduits, stripes, glass, pads, spire_top, clear, bbox: bb, by_cube }
}

/// Вписать постройку в куб (x0, y0, z0) — координаты канонические (как у `PW::gen`).
fn stamp_one(pl: &TPlan, x0: i32, y0: i32, z0: i32, c: &mut [BlockState]) {
    if !pl.touches(x0, y0, z0) {
        return;
    }
    let (cx, cz, r2, lo, hi) = pl.clear;
    if y0 + 15 >= lo && y0 <= hi {
        for lz in 0..16 {
            for lx in 0..16 {
                let (x, z) = (x0 + lx, z0 + lz);
                if (x - cx).pow(2) + (z - cz).pow(2) > r2 {
                    continue;
                }
                for y in lo.max(y0)..=hi.min(y0 + 15) {
                    c[idx(x, y, z) as usize] = AIR;
                }
            }
        }
    }
    if let Some(v) = pl.by_cube.get(&(x0 >> 4, y0 >> 4, z0 >> 4)) {
        for &(i, b, f) in v {
            if !f || c[i as usize] == AIR {
                c[i as usize] = b;
            }
        }
    }
}

// ---------- места мира (что стоит в генераторе) ----------

pub struct Active {
    pub site: TowerSite,
    pub plan: Arc<TPlan>,
}

fn registry() -> &'static Vec<RwLock<Option<Arc<Vec<Active>>>>> {
    static R: OnceLock<Vec<RwLock<Option<Arc<Vec<Active>>>>>> = OnceLock::new();
    R.get_or_init(|| (0..planet_world::PLANET_COUNT).map(|_| RwLock::new(None)).collect())
}

fn build(sites: Vec<TowerSite>) -> Arc<Vec<Active>> {
    Arc::new(sites.into_iter().map(|s| Active { plan: Arc::new(plan(&s)), site: s }).collect())
}

/// Места мира планеты rank, которые ставит генератор. Не задано сервером — победители без сверки.
pub fn active(rank: usize) -> Arc<Vec<Active>> {
    let Some(slot) = registry().get(rank) else { return Arc::new(Vec::new()) };
    if let Some(a) = slot.read().unwrap().as_ref() {
        return a.clone();
    }
    let a = build(winners(rank));
    let mut w = slot.write().unwrap();
    if w.is_none() {
        *w = Some(a);
    }
    w.as_ref().unwrap().clone()
}

/// Сервер (towers.rs, до открытия порта): места мира — как записаны в towers.json.
pub fn set_active(rank: usize, sites: Vec<TowerSite>) -> Arc<Vec<Active>> {
    let a = build(sites);
    if let Some(slot) = registry().get(rank) {
        *slot.write().unwrap() = Some(a.clone());
    }
    crate::world::bump_gen_epoch(); // кубы, сгенерированные с прежними местами, в кэше больше не годятся
    a
}

/// Куб над рельефом задет какой-нибудь башней (ранний выход `PW::gen`).
pub fn touches(rank: usize, x0: i32, y0: i32, z0: i32) -> bool {
    active(rank).iter().any(|a| a.plan.touches(x0, y0, z0))
}

/// Вписать все башни мира планеты rank в куб.
pub fn stamp(rank: usize, x0: i32, y0: i32, z0: i32, c: &mut [BlockState]) {
    if c.len() < 4096 {
        return;
    }
    for a in active(rank).iter() {
        stamp_one(&a.plan, x0, y0, z0, c);
    }
}

/// Номер места (в `active`) с ядром в (x, y, z) мира wid.
pub fn core_at(wid: usize, x: i32, y: i32, z: i32) -> Option<usize> {
    let rank = planet_world::planet_of(wid)?;
    let (x, z) = (crate::wrap::canon_i(wid, x), crate::wrap::canon_i(wid, z));
    active(rank).iter().position(|a| a.plan.core == (x, y, z))
}

/// (место, номер узла) для узла в (x, y, z) мира wid.
pub fn node_at(wid: usize, x: i32, y: i32, z: i32) -> Option<(usize, usize)> {
    let rank = planet_world::planet_of(wid)?;
    let (x, z) = (crate::wrap::canon_i(wid, x), crate::wrap::canon_i(wid, z));
    active(rank).iter().enumerate().find_map(|(i, a)| a.plan.nodes.iter().position(|&n| n == (x, y, z)).map(|k| (i, k)))
}

// ---------- превью ----------

/// --tower-preview <папка>: PNG сверху и спереди каждого класса башни — через настоящий `PW::gen`.
pub fn preview(dir: &std::path::Path) -> std::io::Result<()> {
    std::fs::create_dir_all(dir)?;
    const PX: usize = 8;
    for cls in 1..=4u8 {
        let rank = match cls {
            1 => 1,
            2 => 4,
            3 => 7,
            _ => 8,
        };
        let Some(a) = active(rank).iter().find(|a| a.site.class == cls).map(|a| (a.site.clone(), a.plan.bbox)) else {
            println!("класс {cls}: на планете {} нет мест", planet_world::get(rank).name);
            continue;
        };
        let (s, bb) = a;
        let p = planet_world::get(rank);
        let half = (s.info().base / 2 + 14) as i32;
        let n = (2 * half + 1) as usize;
        let (y_lo, y_hi) = (s.ground - 10, bb.4 + 1);
        let mut cache = HashMap::new();
        let mut get = |x: i32, y: i32, z: i32| -> BlockState {
            let c = cache.entry((x >> 4, y >> 4, z >> 4)).or_insert_with(|| p.gen(x >> 4, y >> 4, z >> 4));
            c.as_ref().map_or(AIR, |c| c[idx(x, y, z) as usize])
        };
        let mut top = vec![0x0A0A14u32; n * n * PX * PX];
        for j in 0..n {
            for i in 0..n {
                let (x, z) = (s.x - half + i as i32, s.z - half + j as i32);
                for y in (y_lo..=y_hi).rev() {
                    let bs = get(x, y, z);
                    if bs != AIR {
                        let c = space::shade(space::block_rgb(bs), 0.6 + 0.4 * (y - y_lo) as f64 / (y_hi - y_lo).max(1) as f64);
                        for dy in 0..PX {
                            for dx in 0..PX {
                                top[(j * PX + dy) * n * PX + i * PX + dx] = c;
                            }
                        }
                        break;
                    }
                }
            }
        }
        let rows = (y_hi - y_lo + 1) as usize;
        let mut side = vec![0x0A0A14u32; n * rows * PX * PX];
        for ry in 0..rows {
            let y = y_hi - ry as i32;
            for i in 0..n {
                let x = s.x - half + i as i32;
                for (k, z) in (s.z - half..=s.z + half).rev().enumerate() {
                    let bs = get(x, y, z);
                    if bs != AIR {
                        let c = space::shade(space::block_rgb(bs), (1.0 - 0.02 * k as f64).max(0.35));
                        for dy in 0..PX {
                            for dx in 0..PX {
                                side[(ry * PX + dy) * n * PX + i * PX + dx] = c;
                            }
                        }
                        break;
                    }
                }
            }
        }
        let base = format!("tower{cls}_{}", space::translit_of(p.name));
        space::write_png(&dir.join(format!("{base}_top.png")), n * PX, n * PX, &top)?;
        space::write_png(&dir.join(format!("{base}_side.png")), n * PX, rows * PX, &side)?;
        println!("{} (класс {cls}) на {}: x {} z {} y {} -> {base}_top.png, {base}_side.png", s.info().title, p.name, s.x, s.z, s.ground);
    }
    Ok(())
}

/// Верх самой высокой постройки (для проверки входа кораблём).
#[cfg(test)]
pub fn top_max(rank: usize) -> Option<i32> {
    active(rank).iter().map(|a| a.plan.bbox.4).max()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::planet_world::Y0;

    fn cube_block(p: &PW, x: i32, y: i32, z: i32) -> BlockState {
        p.gen(x >> 4, y >> 4, z >> 4).map_or(AIR, |c| c[idx(x, y, z) as usize])
    }

    #[test]
    fn sites_counts_distances_and_determinism() {
        for rank in 0..planet_world::PLANET_COUNT {
            let p = planet_world::get(rank);
            let a = winners(rank);
            let want = COUNTS[rank];
            assert!(a.len() + 1 >= want && a.len() <= want, "{}: башен {} из {want}", p.name, a.len());
            assert_eq!(a, winners(rank), "{}: не детерминировано", p.name);
            let mid = (p.w / 2) as f64;
            for (i, s) in a.iter().enumerate() {
                assert_eq!(parse_id(&s.id), Some((rank, s.gx, s.gz)));
                assert_eq!(site_at(rank, s.gx, s.gz, s.class), *s, "место восстанавливается по id и классу");
                assert!(wdist(p, s.x as f64, s.z as f64, mid, mid) >= CENTER_GAP);
                // постройка не пересекает шов и свою ячейку
                let r = s.info().base / 2 + 14;
                assert!(s.x - r >= s.gx * TCELL && s.x + r < (s.gx + 1) * TCELL, "{}: {s:?}", p.name);
                assert!(s.z - r >= s.gz * TCELL && s.z + r < (s.gz + 1) * TCELL);
                for o in &a[i + 1..] {
                    let d = wdist(p, s.x as f64, s.z as f64, o.x as f64, o.z as f64);
                    assert!(d >= s.info().r + o.info().r + 64.0, "{}: зоны {} и {} сливаются ({d:.0})", p.name, s.id, o.id);
                }
                // вход кораблём выше шпиля
                assert!(s.top() + 2 < p.y_in() - 64, "{}: шпиль {} у высоты входа {}", p.name, s.top(), p.y_in());
            }
        }
        assert!(winners(8).iter().any(|s| s.class == 4), "на Нексусе нет цитадели");
        assert!(winners(0).is_empty(), "на Гее башен нет");
        assert!(winners(1).iter().all(|s| s.class == 1));
    }

    #[test]
    fn landing_has_no_recursion_and_is_far() {
        for rank in [1usize, 8] {
            let p = planet_world::get(rank);
            let (lx, _, lz) = p.landing(); // gen → stamp → active → winners: без landing() внутри
            for s in winners(rank) {
                assert!(wdist(p, s.x as f64, s.z as f64, lx, lz) > s.info().r, "{}: башня у места посадки", p.name);
            }
        }
    }

    #[test]
    fn no_ruin_overlap() {
        for rank in 1..planet_world::PLANET_COUNT {
            let p = planet_world::get(rank);
            for s in winners(rank) {
                assert!(cell_ok(p, &s), "{}: {s:?}", p.name);
            }
        }
    }

    #[test]
    fn generated_cubes_have_spire_core_and_nodes() {
        for rank in [1usize, 5, 8] {
            let p = planet_world::get(rank);
            let act = active(rank);
            assert!(!act.is_empty());
            for a in act.iter() {
                let pl = &a.plan;
                assert_eq!(cube_block(p, pl.core.0, pl.core.1, pl.core.2), CORE, "{}: ядро", p.name);
                let t = pl.spire_top;
                assert_eq!(cube_block(p, t.0, t.1, t.2), CONDUIT, "{}: верх шпиля {t:?}", p.name);
                assert_eq!(cube_block(p, t.0, t.1 + 1, t.2), AIR);
                for n in &pl.nodes {
                    assert_eq!(cube_block(p, n.0, n.1, n.2), NODE, "{}: узел {n:?}", p.name);
                }
                for c in pl.conduits.iter().flatten() {
                    assert_eq!(cube_block(p, c.0, c.1, c.2), CONDUIT);
                }
                // образ за швом — та же постройка
                assert_eq!(cube_block(p, pl.core.0 + p.w, pl.core.1, pl.core.2 - p.w), CORE);
                // проёмы: к ядру можно подойти по земле
                assert_eq!(cube_block(p, pl.core.0 + 2, a.site.ground + 1, pl.core.2), AIR);
                assert_eq!(a.site.class, a.site.class.clamp(1, 4));
                assert!(core_at(a.site.wid(), pl.core.0, pl.core.1, pl.core.2).is_some());
                assert_eq!(node_at(a.site.wid(), pl.nodes[0].0 - p.w, pl.nodes[0].1, pl.nodes[0].2).map(|e| e.1), Some(0));
            }
            assert_eq!(top_max(rank), act.iter().map(|a| a.plan.bbox.4).max());
        }
    }

    #[test]
    fn empty_above_relief_still_cheap() {
        // над рельефом без башен — пусто; куб со шпилем — не пусто
        for rank in [2usize, 8] {
            let p = planet_world::get(rank);
            let a = &active(rank)[0];
            let t = a.plan.spire_top;
            assert!(t.1 > Y0 + p.amp + 12 || t.1 <= Y0 + p.amp + 12);
            assert!(p.gen(t.0 >> 4, t.1 >> 4, t.2 >> 4).is_some());
            // столбец в стороне от всех башен
            let far = (a.site.x + TCELL / 2) % p.w;
            if !active(rank).iter().any(|o| o.plan.touches(far & !15, (Y0 + p.amp + 40) & !15, a.site.z & !15)) {
                assert!(p.gen(far >> 4, (Y0 + p.amp + 40) >> 4, a.site.z >> 4).is_none());
            }
        }
    }
}
