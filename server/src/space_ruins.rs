//! Руины на планетах (docs/RUINS-V1.md §2): обломки кораблей, заброшенные базы, древние сооружения.
//! Чистая функция от зерна планеты и ячейки сетки (ничего не хранится): `site_in_cell` решает, стоит ли в ячейке руина
//! (один дешёвый хэш), `plan` строит список блоков, `stamp` вписывает их в куб. В космосе — верхняя грань планеты (+Y),
//! в мирах планет — вся плоская поверхность. Позиции сундуков — тоже чистая функция (`chest_at`): по ним сервер при первом открытии создаёт лут.
use crate::planet_world::{self, PW};
use crate::space::{self, Body, PType};
use crate::world::{block, BlockState, AIR};

/// Где стоят руины: на верхней грани воксельной планеты космоса (старый мир, до этапа 5) или в мире планеты
/// (плоская поверхность, замкнутая по X и Z с периодом W; docs/PLANETS-V3.md C.5).
#[derive(Clone, Copy)]
pub enum Src<'a> {
    Space(&'a Body),
    World(&'a PW),
}

impl<'a> Src<'a> {
    pub fn name(self) -> &'static str {
        match self {
            Src::Space(b) => b.name,
            Src::World(p) => p.name,
        }
    }
    pub fn ptype(self) -> Option<PType> {
        match self {
            Src::Space(b) => b.ptype,
            Src::World(p) => Some(p.t),
        }
    }
    fn seed(self) -> u64 {
        match self {
            Src::Space(b) => b.seed,
            Src::World(p) => p.seed,
        }
    }
    fn amp(self) -> i32 {
        match self {
            Src::Space(b) => b.amp,
            Src::World(p) => p.amp,
        }
    }
    /// Период замыкания (0 — не замкнут).
    pub fn w(self) -> i32 {
        match self {
            Src::Space(_) => 0,
            Src::World(p) => p.w,
        }
    }
    /// Центр отсчёта сетки ячеек.
    pub fn origin(self) -> (i32, i32) {
        match self {
            Src::Space(b) => (b.x, b.z),
            Src::World(_) => (0, 0),
        }
    }
    pub fn tier(self) -> u8 {
        match self {
            Src::Space(b) => tier_of(b),
            Src::World(p) => (p.rank / 3).min(2) as u8,
        }
    }
    /// (y верхнего твёрдого блока, сдвиг h) — None, если столбец мимо планеты.
    pub fn surface(self, x: i32, z: i32) -> Option<(i32, f64)> {
        match self {
            Src::Space(b) => space::surface_y(b, x, z),
            Src::World(p) => Some(p.column_h(x, z)),
        }
    }
    /// Ячейка сетки по номеру: в замкнутом мире номер берётся по модулю.
    fn canon_cell(self, g: i32) -> i32 {
        match self.w() {
            0 => g,
            w => g.rem_euclid(w / CELL),
        }
    }
    /// Расстояние до точки (x, z) с учётом замыкания.
    fn dist(self, ax: i32, az: i32, x: i32, z: i32) -> f64 {
        let w = self.w();
        let d = |a: i32, b: i32| if w == 0 { (a - b) as f64 } else { let m = (a - b).rem_euclid(w); (if m > w / 2 { m - w } else { m }) as f64 };
        d(ax, x).hypot(d(az, z))
    }
}

/// Сторона ячейки сетки (блоков) в касательных координатах от центра планеты.
pub const CELL: i32 = 128;
/// Отступ якоря от края ячейки: постройка (до 13 блоков) не выходит за свою ячейку.
const MARGIN: i32 = 16;
/// Сколько блоков над землёй расчищается.
const CLEAR_H: i32 = 5;
/// Фундамент под полом (только в воздух).
const FOUND: i32 = 4;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Kind {
    Wreck,
    Base,
    Ancient,
}

impl Kind {
    pub fn key(self) -> &'static str {
        match self {
            Kind::Wreck => "wreck",
            Kind::Base => "base",
            Kind::Ancient => "ancient",
        }
    }
    pub fn title(self) -> &'static str {
        match self {
            Kind::Wreck => "обломки корабля",
            Kind::Base => "заброшенная база",
            Kind::Ancient => "древнее сооружение",
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Site {
    pub kind: Kind,
    pub variant: usize,
    /// центр постройки
    pub x: i32,
    pub z: i32,
    /// y блоков пола (поверхность)
    pub ground: i32,
    /// поворот 0..3 вокруг вертикали
    pub yaw: u8,
    /// опасность планеты 0..2
    pub tier: u8,
    pub seed: u64,
}

pub struct Plan {
    /// (x, y, z, блок) — по порядку записи (позже перекрывает раньше); AIR — расчистка
    pub cells: Vec<(i32, i32, i32, BlockState)>,
    /// фундамент: пишется только в воздух
    pub found: Vec<(i32, i32, i32, BlockState)>,
    pub chests: Vec<(i32, i32, i32)>,
}

/// Ранг планеты 0..8 → опасность 0..2 (ближние безопаснее).
pub fn tier_of(b: &Body) -> u8 {
    let rank = space::PLANETS.iter().position(|p| p.0 == b.name).unwrap_or(0);
    (rank / 3).min(2) as u8
}

/// Шанс руины на ячейку: у дальних планет реже (но богаче — см. таблицы лута).
fn density(tier: u8) -> f64 {
    [0.20, 0.13, 0.08][tier.min(2) as usize]
}

// ---------- раскладки ----------
// Строки — вдоль x (u), строки списка — вдоль z (v); слои — по высоте (первый — пол на уровне земли).
// ' ' воздух, '~' не трогать. P обшивка, F пол, G стекло, I железный блок, S гарь, W стена, B книги, T верстак, L колонна,
// r кровля, O золото. C сундук лицом к +v (к югу), c — лицом к −v.

type Layers = &'static [&'static [&'static str]];

const WRECK_A: Layers = &[
    &["~FFFFFFF~", "FFFFFFFFF", "FFFFFFFFF", "FFFFFFFFF", "FFFFFFFFF", "FFFFFFFFF", "~FFFFFFF~"],
    &[" PPPPPPP ", "P   C   P", "P       P", "P  S    P", "P       P", "P  c    P", " PPP PPP "],
    &[" PPPGPPP ", "P       P", "G       G", "P       P", "G       G", "P       P", " PPP PPP "],
    &["  PPPPP  ", " PPPPPPP ", " PPPPPPP ", " PPPPPPP ", " PPPPPPP ", " PPPPPPP ", "  PPPPP  "],
];
const WRECK_B: Layers = &[
    &["~FFFFF~", "FFFFFFF", "FFFFFFF", "FFFFFFF", "FFFFFFF", "FFFFFFF", "FFFFFFF", "FFFFFFF", "~FFFFF~"],
    &[" PPPPP ", "P  C  P", "P     P", "P     P", "I     I", "P     P", "P     P", "P  c  P", " PP PP "],
    &[" PGGGP ", "P     P", "G     G", "P     P", "I     I", "P     P", "G     G", "P     P", " PP PP "],
    &["       ", "  PPP  ", " PPPPP ", " PPPPP ", " PPPPP ", " PPPPP ", " PPPPP ", "  PPP  ", "       "],
];
const BASE_A: Layers = &[
    &["FFFFFFFFFFF"; 9],
    &["WWWWWWWWWWW", "WB C W  C W", "W     W   W", "W         W", "W     W  TW", "W     W   W", "W     W   W", "W c   W   W", "WWWWW WWWWW"],
    &["WWWGWWWGWWW", "W     W   W", "G     W   G", "W         W", "W     W   W", "G     W   G", "W     W   W", "W     W   W", "WWWWW WWWWW"],
    &["rrrrrrrrrrr"; 9],
];
const BASE_B: Layers = &[
    &["FFFFFFF"; 7],
    &["WWWWWWW", "WC   BW", "W     W", "W  T  W", "W     W", "Wc    W", "WWW WWW"],
    &["WWWGWWW", "W     W", "G     G", "W     W", "G     G", "W     W", "WWW WWW"],
    &["rrrrrrr"; 7],
];
const ANCIENT_A: Layers = &[
    &["FFFFFFFFF"; 9],
    &[" WWWWWWW ", " L  C  L ", "         ", "         ", "         ", "         ", "         ", " L     L ", "         "],
    &[" WWWWWWW ", " L     L ", "         ", "         ", "         ", "         ", "         ", " L     L ", "         "],
    &[" W W W W ", " L     L ", "         ", "         ", "         ", "         ", "         ", " L     L ", "         "],
];
const ANCIENT_B: Layers = &[
    &["FFFFFFF"; 7],
    &["WWWWWWW", "W  C  W", "W     W", "W  O  W", "W     W", "W     W", "WWW WWW"],
    &["WWWWWWW", "W     W", "W     W", "W  L  W", "W     W", "W     W", "WWW WWW"],
    &["rrrrrrr"; 7],
];

fn layers(kind: Kind, variant: usize) -> Layers {
    match (kind, variant & 1) {
        (Kind::Wreck, 0) => WRECK_A,
        (Kind::Wreck, _) => WRECK_B,
        (Kind::Base, 0) => BASE_A,
        (Kind::Base, _) => BASE_B,
        (Kind::Ancient, 0) => ANCIENT_A,
        (Kind::Ancient, _) => ANCIENT_B,
    }
}

/// Доля разрушенного (по высоте растёт).
fn damage(kind: Kind) -> f64 {
    match kind {
        Kind::Wreck => 0.22,
        Kind::Base => 0.18,
        Kind::Ancient => 0.12,
    }
}

fn wall_mat(t: PType, h: u64) -> BlockState {
    let u = space::unit_of(h);
    match t {
        PType::Living => if u < 0.5 { block(98, 0) } else if u < 0.8 { block(98, 1) } else { block(98, 2) },
        PType::Desert => if u < 0.7 { block(24, 0) } else { block(24, 2) },
        PType::Ice => if u < 0.6 { block(98, 0) } else if u < 0.85 { block(98, 2) } else { block(174, 0) },
        PType::Volcanic => if u < 0.75 { block(112, 0) } else { block(173, 0) },
        PType::Acid => if u < 0.6 { block(98, 1) } else { block(48, 0) },
        PType::Ai => space::pal().ai_plating,
    }
}

/// Блок по символу раскладки; None — воздух.
fn legend(kind: Kind, t: PType, ch: char, h: u64) -> Option<BlockState> {
    let u = space::unit_of(h);
    Some(match (kind, ch) {
        (_, ' ') => return None,
        (Kind::Wreck, 'P') => if u < 0.5 { block(1044, 0) } else if u < 0.85 { block(1045, 0) } else { block(1043, 0) },
        (Kind::Wreck, 'F') => if u < 0.75 { block(1045, 0) } else { block(1043, 0) },
        (Kind::Wreck, 'I') => block(42, 0),
        (Kind::Wreck, 'S') => block(173, 0),
        (_, 'G') => block(102, 0),
        (Kind::Base, 'F') => block(5, 0),
        (Kind::Base, 'B') => block(47, 0),
        (Kind::Base, 'T') => block(58, 0),
        (Kind::Base, 'r') => block(126, 0),
        (Kind::Ancient, 'F') => if u < 0.8 { block(98, 0) } else { block(98, 2) },
        (Kind::Ancient, 'L') => block(155, 2),
        (Kind::Ancient, 'O') => block(41, 0),
        (Kind::Ancient, 'r') => wall_mat(t, h),
        (_, 'W') => wall_mat(t, h),
        _ => return None,
    })
}

fn rot(u: i32, v: i32, yaw: u8) -> (i32, i32) {
    let (mut u, mut v) = (u, v);
    for _ in 0..yaw & 3 {
        (u, v) = (-v, u);
    }
    (u, v)
}

/// meta сундука: (юг, запад, север, восток) = (3, 4, 2, 5) — поворот по часовой.
fn chest_meta(south_facing: bool, yaw: u8) -> u16 {
    const CYCLE: [u16; 4] = [3, 4, 2, 5];
    let k = (yaw & 3) as usize + if south_facing { 0 } else { 2 };
    CYCLE[k & 3]
}

/// Размеры раскладки (по u, по v).
pub fn size(kind: Kind, variant: usize) -> (i32, i32) {
    let l = layers(kind, variant);
    (l[0][0].len() as i32, l[0].len() as i32)
}

/// Руина в ячейке (gx, gz) верхней грани планеты (None — нет, или не годится место). Дёшево: один хэш; рельеф — только
/// если хэш выпал.
pub fn site_in_cell(b: Src, gx: i32, gz: i32) -> Option<Site> {
    let t = b.ptype()?;
    let tier = b.tier();
    let (gx, gz) = (b.canon_cell(gx), b.canon_cell(gz));
    let seed = b.seed();
    let h = space::h3_of(gx as i64, gz as i64, 0x5255_494E, seed);
    if space::unit_of(h) >= density(tier) {
        return None;
    }
    let h2 = space::h3_of(gx as i64, gz as i64, 0x5255_4943, seed);
    let span = (CELL - 2 * MARGIN) as u64;
    let (ox, oz) = b.origin();
    let ax = ox + gx * CELL + MARGIN + ((h >> 12) % span) as i32;
    let az = oz + gz * CELL + MARGIN + ((h2 >> 12) % span) as i32;
    if let Src::Space(b) = b {
        // только верхняя грань, не у края
        if ((ax - b.x).abs().max((az - b.z).abs()) as f64) > 0.7 * b.r as f64 {
            return None;
        }
        // защита базы: рядом с (0,65,0) руин нет (планеты и так дальше 15 000)
        let (dx, dz) = (ax as f64, az as f64);
        if (dx * dx + (b.y as f64 - 65.0).powi(2) + dz * dz).sqrt() < space::BASE_GUARD + 200.0 {
            return None;
        }
    }
    // вид: у дальних планет больше древнего
    let k = space::unit_of(h2);
    let anc = [0.15, 0.28, 0.42][tier as usize];
    let kind = if k < anc {
        Kind::Ancient
    } else if k < anc + (1.0 - anc) * 0.5 {
        Kind::Wreck
    } else {
        Kind::Base
    };
    let variant = ((h >> 4) & 1) as usize;
    let yaw = ((h2 >> 40) & 3) as u8;
    // рельеф: центр и четыре точки; ровно (перепад ≤ 3), не у воды
    let mut ys = [0i32; 5];
    for (i, (ox, oz)) in [(0, 0), (-5, -5), (5, -5), (-5, 5), (5, 5)].into_iter().enumerate() {
        let (y, off) = b.surface(ax + ox, az + oz)?;
        if let Some((lvl, _)) = space::fluid_level_of(t, b.amp() as f64) {
            if off < lvl + 2.0 {
                return None;
            }
        }
        ys[i] = y;
    }
    let (lo, hi) = (*ys.iter().min()?, *ys.iter().max()?);
    if hi - lo > 3 {
        return None;
    }
    ys.sort();
    Some(Site { kind, variant, x: ax, z: az, ground: ys[2], yaw, tier, seed: space::h3_of(gx as i64, gz as i64, 0x5345_4544, seed) })
}

/// Блоки руины целиком.
pub fn plan(b: Src, s: &Site) -> Plan {
    let t = b.ptype().unwrap_or(PType::Living);
    let l = layers(s.kind, s.variant);
    let (w, d) = size(s.kind, s.variant);
    let (hw, hd) = (w / 2, d / 2);
    let reach = hw.max(hd);
    let mut p = Plan { cells: Vec::new(), found: Vec::new(), chests: Vec::new() };
    // расчистка прямоугольника над землёй (деревья, трава, холмики)
    for v in -reach..=reach {
        for u in -reach..=reach {
            for y in 1..=CLEAR_H {
                p.cells.push((s.x + u, s.ground + y, s.z + v, AIR));
            }
        }
    }
    let dmg = damage(s.kind);
    for (ly, rows) in l.iter().enumerate() {
        for (rv, row) in rows.iter().enumerate() {
            for (ru, ch) in row.chars().enumerate() {
                if ch == '~' {
                    continue;
                }
                let (lu, lv) = (ru as i32 - hw, rv as i32 - hd);
                let (ou, ov) = rot(lu, lv, s.yaw);
                let (x, y, z) = (s.x + ou, s.ground + ly as i32, s.z + ov);
                let h = space::h3_of(x as i64, y as i64, z as i64, s.seed);
                if ch == 'C' || ch == 'c' {
                    p.cells.push((x, y, z, block(54, chest_meta(ch == 'C', s.yaw))));
                    p.chests.push((x, y, z));
                    continue;
                }
                let bs = legend(s.kind, t, ch, h >> 8);
                if ly == 0 {
                    // пол цел почти всегда; под ним — фундамент
                    if let Some(bs) = bs {
                        if space::unit_of(h) >= 0.08 {
                            p.cells.push((x, y, z, bs));
                        }
                        for k in 1..=FOUND {
                            p.found.push((x, y - k, z, bs));
                        }
                    }
                    continue;
                }
                let Some(bs) = bs else {
                    p.cells.push((x, y, z, AIR));
                    continue;
                };
                // разрушение: чем выше, тем сильнее; внизу часть превращается в щебень
                let k = dmg + 0.09 * (ly as f64 - 1.0);
                let u = space::unit_of(h);
                if u < k {
                    if ly == 1 && u < k * 0.5 {
                        p.cells.push((x, y, z, if (h >> 3) & 1 == 0 { block(4, 0) } else { block(48, 0) }));
                    } else {
                        p.cells.push((x, y, z, AIR));
                    }
                } else {
                    p.cells.push((x, y, z, bs));
                }
            }
        }
    }
    p
}

/// Вписать руины в куб (x0,y0,z0) планеты b. Дёшево, если рядом нет якорей: только хэши ячеек.
pub fn stamp(b: Src, x0: i32, y0: i32, z0: i32, c: &mut [BlockState]) {
    if b.ptype().is_none() || c.len() < 4096 {
        return;
    }
    let reach = 8;
    let (ox, oz) = b.origin();
    let g = |v: i32, o: i32| (v - o).div_euclid(CELL);
    for gx in g(x0 - reach, ox)..=g(x0 + 15 + reach, ox) {
        for gz in g(z0 - reach, oz)..=g(z0 + 15 + reach, oz) {
            let Some(s) = site_in_cell(b, gx, gz) else { continue };
            if y0 + 15 < s.ground - FOUND || y0 > s.ground + CLEAR_H {
                continue;
            }
            let p = plan(b, &s);
            let inside = |x: i32, y: i32, z: i32| (x0..x0 + 16).contains(&x) && (y0..y0 + 16).contains(&y) && (z0..z0 + 16).contains(&z);
            let ci = |x: i32, y: i32, z: i32| (((y - y0) as usize) << 8) | (((z - z0) as usize) << 4) | (x - x0) as usize;
            for &(x, y, z, bs) in &p.found {
                if inside(x, y, z) && c[ci(x, y, z)] == AIR {
                    c[ci(x, y, z)] = bs;
                }
            }
            for &(x, y, z, bs) in &p.cells {
                if inside(x, y, z) {
                    c[ci(x, y, z)] = bs;
                }
            }
        }
    }
}

/// Планета, на чьей верхней грани лежит точка (по ящику вокруг планеты).
fn planet_at(x: i32, y: i32, z: i32) -> Option<&'static Body> {
    space::planets().find(|b| {
        let r = b.r + b.amp + 16;
        (x - b.x).abs() <= r && (z - b.z).abs() <= r && y >= b.y && y <= b.y + r
    })
}

/// Сундук руины на этой позиции мира космоса: (таблица лута "вид:опасность", зерно). Чистая функция.
pub fn chest_at(x: i32, y: i32, z: i32) -> Option<(String, u64)> {
    let b = planet_at(x, y, z)?;
    chest_in(Src::Space(b), x, y, z)
}

/// Сундук руины в мире с номером wid (космос — по старым воксельным планетам, мир планеты — по плоской поверхности).
pub fn chest_at_world(wid: usize, x: i32, y: i32, z: i32) -> Option<(String, u64)> {
    if wid == crate::SPACE {
        return chest_at(x, y, z);
    }
    let p = planet_world::get(planet_world::planet_of(wid)?);
    chest_in(Src::World(p), crate::wrap::canon_i(wid, x), y, crate::wrap::canon_i(wid, z))
}

fn chest_in(b: Src, x: i32, y: i32, z: i32) -> Option<(String, u64)> {
    let (ox, oz) = b.origin();
    let s = site_in_cell(b, (x - ox).div_euclid(CELL), (z - oz).div_euclid(CELL))?;
    if y < s.ground || y > s.ground + 4 {
        return None;
    }
    let p = plan(b, &s);
    p.chests.contains(&(x, y, z)).then(|| (format!("{}:{}", s.kind.key(), s.tier), space::h3_of(x as i64, y as i64, z as i64, s.seed ^ 0xC4E5)))
}

/// Ближайшая руина на планете b к точке (x, z): кольцами ячеек, до `max_rings`.
pub fn nearest(b: Src, x: i32, z: i32, max_rings: i32) -> Option<(Site, f64)> {
    let (ox, oz) = b.origin();
    let (cx, cz) = ((x - ox).div_euclid(CELL), (z - oz).div_euclid(CELL));
    // замкнутый мир: кольца шире половины периода повторяют уже виденные ячейки
    let max_rings = if b.w() > 0 { max_rings.min(b.w() / CELL / 2 + 1) } else { max_rings };
    let mut best: Option<(Site, f64)> = None;
    for ring in 0..=max_rings {
        if let Some((_, d)) = &best {
            if (ring - 1) as f64 * CELL as f64 > *d {
                break;
            }
        }
        for gx in cx - ring..=cx + ring {
            for gz in cz - ring..=cz + ring {
                if (gx - cx).abs().max((gz - cz).abs()) != ring {
                    continue;
                }
                if let Some(s) = site_in_cell(b, gx, gz) {
                    let d = b.dist(s.x, s.z, x, z);
                    if best.as_ref().is_none_or(|(_, bd)| d < *bd) {
                        best = Some((s, d));
                    }
                }
            }
        }
    }
    best
}

pub fn planet_for(x: f64, y: f64, z: f64) -> Option<&'static Body> {
    planet_at(x.floor() as i32, y.floor() as i32, z.floor() as i32)
}

/// --ruin-preview <папка>: по PNG вида сверху и вида спереди (проекция вдоль z) на каждый вид руины и вариант — как их строит
/// генератор мира планеты (куб за кубом через PW::gen). Печатает пути файлов.
pub fn preview(dir: &std::path::Path) -> std::io::Result<()> {
    std::fs::create_dir_all(dir)?;
    const PX: usize = 16;
    for (idx, (kind, variant)) in [(Kind::Wreck, 0), (Kind::Wreck, 1), (Kind::Base, 0), (Kind::Base, 1), (Kind::Ancient, 0), (Kind::Ancient, 1)].into_iter().enumerate() {
        // первая подходящая руина по планетам (разные типы планет), нужный вид и вариант
        let found = planet_world::all().iter().cycle().skip(idx * 2).take(9).find_map(|b| {
            for ring in 0..40i32 {
                for gx in -ring..=ring {
                    for gz in -ring..=ring {
                        if gx.abs().max(gz.abs()) != ring {
                            continue;
                        }
                        if let Some(s) = site_in_cell(Src::World(b), gx, gz) {
                            if s.kind == kind && s.variant == variant {
                                return Some((b, s));
                            }
                        }
                    }
                }
            }
            None
        });
        let Some((b, s)) = found else { continue };
        let (w, d) = size(kind, variant);
        let half = w.max(d) / 2 + 4;
        let n = (2 * half + 1) as usize;
        let (y_lo, y_hi) = (s.ground - 4, s.ground + CLEAR_H + 1);
        let mut cache = std::collections::HashMap::new();
        let mut get = |x: i32, y: i32, z: i32| -> BlockState {
            let c = cache.entry((x >> 4, y >> 4, z >> 4)).or_insert_with(|| b.gen(x >> 4, y >> 4, z >> 4));
            c.as_ref().map_or(AIR, |c| c[(((y & 15) as usize) << 8) | (((z & 15) as usize) << 4) | (x & 15) as usize])
        };
        // сверху: верхний непустой блок столбца в пределах руины
        let mut top = vec![0x0A0A14u32; n * n * PX * PX];
        for j in 0..n {
            for i in 0..n {
                let (x, z) = (s.x - half + i as i32, s.z - half + j as i32);
                for y in (y_lo..=y_hi).rev() {
                    let bs = get(x, y, z);
                    if bs != AIR {
                        let c = space::shade(space::block_rgb(bs), 0.7 + 0.3 * (y - y_lo) as f64 / (y_hi - y_lo) as f64);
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
        // спереди: для каждого (x, y) ближайший блок вдоль z с юга (z растёт к зрителю), дальше — темнее
        let rows = (y_hi - y_lo + 1) as usize;
        let mut side = vec![0x0A0A14u32; n * rows * PX * PX];
        for ry in 0..rows {
            let y = y_hi - ry as i32;
            for i in 0..n {
                let x = s.x - half + i as i32;
                for (k, z) in (s.z - half..=s.z + half).rev().enumerate() {
                    let bs = get(x, y, z);
                    if bs != AIR {
                        let c = space::shade(space::block_rgb(bs), (1.0 - 0.035 * k as f64).max(0.35));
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
        let base = format!("{}_{}_{}", kind.key(), variant, space::translit_of(b.name));
        space::write_png(&dir.join(format!("{base}_top.png")), n * PX, n * PX, &top)?;
        space::write_png(&dir.join(format!("{base}_side.png")), n * PX, rows * PX, &side)?;
        println!("{}: {} ({}) на {} x {} z {} y {} -> {base}_top.png, {base}_side.png", kind.title(), variant, ["безопасная", "средняя", "опасная"][s.tier as usize], b.name, s.x, s.z, s.ground);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    const ALL: [(Kind, usize); 6] = [(Kind::Wreck, 0), (Kind::Wreck, 1), (Kind::Base, 0), (Kind::Base, 1), (Kind::Ancient, 0), (Kind::Ancient, 1)];

    fn sites(b: Src, rings: i32) -> Vec<Site> {
        let mut v = Vec::new();
        for gx in -rings..=rings {
            for gz in -rings..=rings {
                if let Some(s) = site_in_cell(b, gx, gz) {
                    v.push(s);
                }
            }
        }
        v
    }

    #[test]
    fn layouts_are_rectangular_with_sane_chests() {
        for (k, v) in ALL {
            let l = layers(k, v);
            let (w, d) = size(k, v);
            assert!(w % 2 == 1 && d % 2 == 1 && w <= 13 && d <= 13, "{k:?}{v}: размер {w}x{d}");
            let mut chests = Vec::new();
            for (ly, rows) in l.iter().enumerate() {
                assert_eq!(rows.len() as i32, d, "{k:?}{v} слой {ly}");
                for (rv, row) in rows.iter().enumerate() {
                    assert_eq!(row.chars().count() as i32, w, "{k:?}{v} слой {ly} строка {rv}");
                    for (ru, ch) in row.chars().enumerate() {
                        if ch == 'C' || ch == 'c' {
                            chests.push((ly, ru as i32, rv as i32));
                        }
                    }
                }
            }
            assert!((1..=3).contains(&chests.len()), "{k:?}{v}: сундуков {}", chests.len());
            for a in &chests {
                assert_eq!(a.0, 1, "сундук на уровне пола+1");
                for b in &chests {
                    assert!((a.1 - b.1).abs() + (a.2 - b.2).abs() != 1, "{k:?}{v}: сундуки вплотную");
                }
            }
        }
    }

    #[test]
    fn sites_exist_everywhere_and_are_deterministic() {
        for b in space::planets() {
            let ss = sites(Src::Space(b), 14);
            assert!(!ss.is_empty(), "{}: нет руин в 29x29 ячейках", b.name);
            assert_eq!(ss, sites(Src::Space(b), 14));
            for s in &ss {
                let d = ((s.x as f64).powi(2) + (b.y as f64 - 65.0).powi(2) + (s.z as f64).powi(2)).sqrt();
                assert!(d >= space::BASE_GUARD, "{}: руина в защите базы", b.name);
                assert!((s.x - b.x).abs() < b.r && (s.z - b.z).abs() < b.r);
            }
        }
        // дальние планеты реже
        let n = |i: usize| space::planets().nth(i).map(|b| (sites(Src::Space(b), 25).len(), b.name)).unwrap();
        let (near, far) = (n(0).0 + n(1).0 + n(2).0, n(6).0 + n(7).0 + n(8).0);
        assert!(near > far, "ближние {near}, дальние {far}");
    }

    #[test]
    fn chests_are_in_generated_cubes_and_known_to_loot() {
        let none = |_: &mut Vec<BlockState>, _: i32, _: i32, _: i32| {};
        let b = space::planets().next().unwrap();
        let b = Src::Space(b);
        let s = sites(b, 14).into_iter().next().expect("руина");
        let p = plan(b, &s);
        assert!(!p.chests.is_empty() && p.chests.len() <= 3);
        for &(x, y, z) in &p.chests {
            let c = space::gen(x >> 4, y >> 4, z >> 4, &none).expect("куб с сундуком");
            let bs = c[(((y & 15) as usize) << 8) | (((z & 15) as usize) << 4) | (x & 15) as usize];
            assert_eq!(bs >> 4, 54, "в {x},{y},{z} не сундук");
            let (t, seed) = chest_at(x, y, z).expect("сундук известен лут-системе");
            assert_eq!(t, format!("{}:{}", s.kind.key(), s.tier));
            assert_eq!(chest_at(x, y, z), Some((t, seed)));
            assert!(chest_at(x + 1, y, z).is_none_or(|_| p.chests.contains(&(x + 1, y, z))));
            assert!(chest_at(x, y + 9, z).is_none());
        }
        // куб генерируется одинаково дважды
        let (x, y, z) = p.chests[0];
        assert_eq!(space::gen(x >> 4, y >> 4, z >> 4, &none), space::gen(x >> 4, y >> 4, z >> 4, &none));
    }

    #[test]
    fn world_serves_ruin_chests() {
        let dir = std::env::temp_dir().join(format!("mc189-ruin-test-{}", std::process::id()));
        let w = crate::world::World::new(dir.clone(), crate::world::WorldKind::Space);
        let b = space::planets().next().unwrap();
        let (s, _) = nearest(Src::Space(b), b.x, b.z, 40).unwrap();
        let p = plan(Src::Space(b), &s);
        for &(x, y, z) in &p.chests {
            assert_eq!(w.get(x, y, z) >> 4, 54, "мир отдаёт не сундук в {x},{y},{z}");
        }
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn nearest_finds_a_site() {
        let b = space::planets().nth(2).unwrap();
        let (x, z) = (b.x + 100, b.z - 300);
        let b = Src::Space(b);
        let (s, d) = nearest(b, x, z, 40).expect("руина в 5000 блоков");
        assert!(d < 5200.0);
        // ближе найденной нет: перебор на малой окрестности
        for s2 in sites(b, 10) {
            let d2 = (((s2.x - x) as f64).powi(2) + ((s2.z - z) as f64).powi(2)).sqrt();
            assert!(d2 + 1e-9 >= d.min(d2), "{s:?}");
        }
    }

    // ---------- миры планет (PLANETS-V3 C.5) ----------

    /// Все руины мира планеты: каждая ячейка периода ровно один раз.
    fn world_sites(b: Src) -> Vec<Site> {
        let n = b.w() / CELL;
        (0..n).flat_map(|gx| (0..n).map(move |gz| (gx, gz))).filter_map(|(gx, gz)| site_in_cell(b, gx, gz)).collect()
    }

    fn pw_all() -> impl Iterator<Item = &'static PW> {
        planet_world::all().iter()
    }

    #[test]
    fn world_sites_exist_wrapped_and_do_not_cross_seam() {
        for p in pw_all() {
            let b = Src::World(p);
            let n = p.w / CELL;
            let ss = world_sites(b);
            assert!(ss.len() >= 10, "{}: руин {}", p.name, ss.len());
            // ячейка замкнута: номер за краем даёт ту же руину
            assert_eq!(site_in_cell(b, 3, 5), site_in_cell(b, 3 + n, 5 - n));
            let mut seen = std::collections::HashSet::new();
            for s in &ss {
                let (w, d) = size(s.kind, s.variant);
                let r = w.max(d) / 2 + 1;
                assert!(s.x - r >= 0 && s.x + r < p.w && s.z - r >= 0 && s.z + r < p.w, "{}: руина у шва {s:?}", p.name);
                seen.insert((s.x, s.z));
            }
            assert_eq!(seen.len(), ss.len(), "{}: повторы", p.name);
            assert_eq!(ss, world_sites(b));
        }
        // дальние планеты реже
        let n = |i: usize| world_sites(Src::World(planet_world::get(i))).len() as f64 / (planet_world::get(i).w as f64).powi(2);
        assert!(n(0) + n(1) + n(2) > n(6) + n(7) + n(8));
    }

    #[test]
    fn world_chests_are_generated_and_known_to_loot() {
        for rank in [0usize, 2, 5, 8] {
            let p = planet_world::get(rank);
            let b = Src::World(p);
            let wid = planet_world::planet_wid(rank);
            let (s, _) = nearest(b, p.w / 2, p.w / 2, 40).expect("руина");
            let pl = plan(b, &s);
            assert!(!pl.chests.is_empty() && pl.chests.len() <= 3);
            for &(x, y, z) in &pl.chests {
                let c = p.gen(x >> 4, y >> 4, z >> 4).expect("куб с сундуком");
                let bs = c[(((y & 15) as usize) << 8) | (((z & 15) as usize) << 4) | (x & 15) as usize];
                assert_eq!(bs >> 4, 54, "{}: в {x},{y},{z} не сундук", p.name);
                let (t, seed) = chest_at_world(wid, x, y, z).expect("сундук известен лут-системе");
                assert_eq!(t, format!("{}:{}", s.kind.key(), s.tier));
                // другой образ и сдвиг по периоду — тот же сундук
                assert_eq!(chest_at_world(wid, x + p.w, y, z - 2 * p.w), Some((t.clone(), seed)));
                assert!(chest_at_world(wid, x, y + 9, z).is_none());
                // в другом мире эта позиция сундуком руины не считается (или это другой сундук с другим ключом)
                assert!(chest_at_world(crate::EARTH, x, y, z).is_none());
            }
        }
    }

    #[test]
    fn world_ruin_is_stamped_onto_flat_ground() {
        let p = planet_world::get(0);
        let b = Src::World(p);
        let (s, _) = nearest(b, p.w / 2, p.w / 2, 40).unwrap();
        // пол под руиной: твёрдый, над полом — воздух расчищен выше стен
        let (sy, _) = b.surface(s.x, s.z).unwrap();
        assert!((sy - s.ground).abs() <= 3);
        let col = |x: i32, y: i32, z: i32| p.gen(x >> 4, y >> 4, z >> 4).map_or(AIR, |c| c[(((y & 15) as usize) << 8) | (((z & 15) as usize) << 4) | (x & 15) as usize]);
        assert_ne!(col(s.x, s.ground, s.z), AIR, "пол руины");
        assert_ne!(col(s.x + 20, s.ground - 30, s.z), AIR);
        let pl = plan(b, &s);
        let mut want = std::collections::HashMap::new();
        for c in &pl.cells {
            want.insert((c.0, c.1, c.2), c.3);
        }
        for (&(x, y, z), &bs) in &want {
            assert_eq!(col(x, y, z), bs, "блок плана в {x},{y},{z}");
        }
    }

    #[test]
    fn planet_world_serves_ruin_chests() {
        let dir = std::env::temp_dir().join(format!("mc189-ruin-pw-{}", std::process::id()));
        let w = crate::world::World::new(dir.clone(), crate::world::WorldKind::Planet(3));
        let p = planet_world::get(3);
        let (s, _) = nearest(Src::World(p), 100, 100, 40).unwrap();
        for &(x, y, z) in &plan(Src::World(p), &s).chests {
            assert_eq!(w.get(x, y, z) >> 4, 54, "мир отдаёт не сундук в {x},{y},{z}");
            assert_eq!(w.get(x - p.w, y, z + p.w) >> 4, 54, "образ");
        }
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn world_nearest_wraps_around_seam() {
        let p = planet_world::get(1);
        let b = Src::World(p);
        for (x, z) in [(1, 1), (p.w - 2, p.w - 3), (p.w / 2, 0)] {
            let (s, d) = nearest(b, x, z, 40).expect("руина");
            // перебор всех руин мира с замкнутым расстоянием
            let best = world_sites(b).iter().map(|s2| b.dist(s2.x, s2.z, x, z)).fold(f64::MAX, f64::min);
            assert!((d - best).abs() < 1e-6, "({x},{z}): nearest {d} {s:?}, перебор {best}");
        }
    }
}
