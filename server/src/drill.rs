//! Бур корабля (этап 5г, docs/TOWERS-DRILL-5G.md §10): модуль `drill_1` в отсеке, ЛКМ пилота в космосе.
//! Клиент шлёт `MC189|ShipC 6 DRILL` (u8 вкл, f32 dx, dy, dz — направление прицела в системе корабля, нос +Z) при
//! нажатии, отпускании и каждые 5 тиков. Сервер ищет цель лучом от носа (DDA до дальности модуля, «липкая» цель),
//! режет её за время по виду блока: порода (200–202) исчезает без добычи, руды (206–216, 1034) и метеориты (203–205)
//! идут в инвентарь пилота (добыча с навыком, `mining::drop_list`) с опытом шахтёрства. Берёт только природные блоки
//! астероидов в кубах, которые не изменены ничем, кроме бура (`World::drill_ok`), не ближе 3200 к (0, 65, 0) и не
//! `protected()`. Ответы: `MC189|Ship` 14 DRILL (пилоту) и 15 BEAM (всем в космосе), трещины 0x25 ближе 64.
//! Вспомогательная команда `/rock near|tp` (право `ship`).
use crate::proto::*;
use crate::ships::{rotate, PilotSnap};
use crate::world::{BlockState, AIR};
use crate::{mining, skills, space, Conn, SPACE};
use std::collections::HashMap;
use std::sync::OnceLock;
use std::time::{Duration, Instant};

/// Конус прицела бура, градусы от носа (клиентский предел 35°/25°, по диагонали ≈ 43°).
pub const CONE_DEG: f64 = 50.0;
/// Ближе к базе юзера (0, 65, 0) бур не берёт (защита базы — 3000, плюс запас).
pub const BASE_MIN: f64 = 3200.0;
/// DRILL «вкл» живёт столько без повтора (клиент повторяет раз в 250 мс).
const ON_TTL: Duration = Duration::from_millis(600);
/// Поза корабля не старше этого.
const POSE_TTL: Duration = Duration::from_secs(1);
/// DRILL чаще 40/с — отброшен.
const MIN_PKT: Duration = Duration::from_millis(25);
/// Включение бура (выкл → вкл) не чаще этого: мигание вкл/выкл в обход MIN_PKT не гоняет луч и BEAM всем.
const ON_EDGE: Duration = Duration::from_millis(150);
/// BEAM от одного пилота не чаще этого (кроме выключения).
const BEAM_MIN: Duration = Duration::from_millis(100);
/// Луч пересчитывается не реже этого (и при повороте > 0.5° или сдвиге носа > 0.25).
const RAY_EVERY: Duration = Duration::from_millis(250);
/// Куб в кэше луча живёт столько (потом берётся из мира заново), кубов не больше CACHE_MAX.
const CACHE_TTL: Duration = Duration::from_secs(1);
const CACHE_MAX: usize = 8;
/// Прогресс по прежним блокам хранится столько, не больше KEEP_MAX блоков.
const KEEP: Duration = Duration::from_secs(3);
const KEEP_MAX: usize = 4;
/// «Липкая» цель: луч проходит не дальше этого от центра блока.
const STICK: f64 = 1.0;
/// Первый блок на луче входит раньше ближайшей к центру цели точки не больше чем на это — он сбоку, цель остаётся.
/// Блок прямо перед целью входит на 1.5 раньше — цель меняется на него (закрыть руду блоком можно).
const STICK_FRONT: f64 = 1.2;
/// Трещины и звуки — зрителям ближе этого.
const FX_DIST: f64 = 64.0;

/// Вид блока для бура.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Kind {
    /// порода астероида: режется быстро, не собирается
    Rock,
    /// руда астероида — в инвентарь
    Ore,
    /// метеорит — в инвентарь
    Meteor,
}

/// Вид блока, если бур его берёт (allowlist: 200–216, 1034).
pub fn kind_of(b: BlockState) -> Option<Kind> {
    match b >> 4 {
        200..=202 => Some(Kind::Rock),
        203..=205 => Some(Kind::Meteor),
        206..=216 | 1034 => Some(Kind::Ore),
        _ => None,
    }
}

#[allow(dead_code)] // проверки и тесты
pub fn drillable(b: BlockState) -> bool {
    kind_of(b).is_some()
}

/// Время резки блока, с: база (порода 0.25, руда 1.2, метеорит 1.8) / мощность × (1 − 0.005 × (шахтёрство − 1)), ≥ 0.15.
pub fn dig_time(b: BlockState, power: f64, mining: u32) -> Option<f64> {
    let base = match kind_of(b)? {
        Kind::Rock => 0.25,
        Kind::Ore => 1.2,
        Kind::Meteor => 1.8,
    };
    let p = if power.is_finite() && power > 0.01 { power } else { 1.0 };
    Some((base / p * (1.0 - 0.005 * mining.saturating_sub(1) as f64)).max(0.15))
}

/// Блок не ближе BASE_MIN к (0, 65, 0) (по центру блока).
pub fn base_ok(x: i32, y: i32, z: i32) -> bool {
    let (dx, dy, dz) = (x as f64 + 0.5, y as f64 + 0.5 - 65.0, z as f64 + 0.5);
    dx * dx + dy * dy + dz * dz >= BASE_MIN * BASE_MIN
}

fn len(v: [f64; 3]) -> f64 {
    (v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).sqrt()
}

fn dot(a: [f64; 3], b: [f64; 3]) -> f64 {
    a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}

/// Направление от клиента: конечное, длина 0.9..1.1 → единичное; иначе None (пакет отброшен).
pub fn dir_ok(d: [f64; 3]) -> Option<[f64; 3]> {
    let l = len(d);
    (d.iter().all(|v| v.is_finite()) && (0.9..=1.1).contains(&l)).then(|| [d[0] / l, d[1] / l, d[2] / l])
}

/// Направление в конусе CONE_DEG от носа (+Z).
pub fn cone_ok(d: [f64; 3]) -> bool {
    let l = len(d);
    l > 1e-9 && d[2] / l >= CONE_DEG.to_radians().cos() - 1e-12
}

/// Угол между единичными векторами, градусы.
fn angle_deg(a: [f64; 3], b: [f64; 3]) -> f64 {
    dot(a, b).clamp(-1.0, 1.0).acos().to_degrees()
}

/// Клетки вдоль луча от o по единичному d до дальности len (Amanatides–Woo): (клетка, t входа в неё).
pub fn ray_cells(o: [f64; 3], d: [f64; 3], len: f64) -> Vec<((i32, i32, i32), f64)> {
    let mut c = [o[0].floor() as i64, o[1].floor() as i64, o[2].floor() as i64];
    let mut step = [0i64; 3];
    let mut tmax = [f64::INFINITY; 3];
    let mut tdelta = [f64::INFINITY; 3];
    for a in 0..3 {
        if d[a] > 1e-12 {
            step[a] = 1;
            tmax[a] = ((c[a] + 1) as f64 - o[a]) / d[a];
            tdelta[a] = 1.0 / d[a];
        } else if d[a] < -1e-12 {
            step[a] = -1;
            tmax[a] = (o[a] - c[a] as f64) / -d[a];
            tdelta[a] = -1.0 / d[a];
        }
    }
    let mut out = vec![((c[0] as i32, c[1] as i32, c[2] as i32), 0.0)];
    loop {
        let a = if tmax[0] <= tmax[1] && tmax[0] <= tmax[2] { 0 } else if tmax[1] <= tmax[2] { 1 } else { 2 };
        let t = tmax[a];
        if !(t <= len) || out.len() > 512 {
            break;
        }
        c[a] += step[a];
        tmax[a] += tdelta[a];
        out.push(((c[0] as i32, c[1] as i32, c[2] as i32), t));
    }
    out
}

/// Расстояние от центра блока до луча (o, единичное d) и t ближайшей точки (≥ 0).
pub fn ray_dist(b: (i32, i32, i32), o: [f64; 3], d: [f64; 3]) -> (f64, f64) {
    let p = [b.0 as f64 + 0.5 - o[0], b.1 as f64 + 0.5 - o[1], b.2 as f64 + 0.5 - o[2]];
    let t = dot(p, d).max(0.0);
    let q = [p[0] - d[0] * t, p[1] - d[1] * t, p[2] - d[2] * t];
    (len(q), t)
}

/// Первый не-воздух на луче.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Hit {
    pub at: (i32, i32, i32),
    pub b: BlockState,
    pub t: f64,
}

/// Первый не-воздух на луче до len; get — блок мира.
pub fn first_hit(o: [f64; 3], d: [f64; 3], len: f64, get: &mut dyn FnMut(i32, i32, i32) -> BlockState) -> Option<Hit> {
    ray_cells(o, d, len).into_iter().find_map(|(c, t)| {
        let b = get(c.0, c.1, c.2);
        (b != AIR).then_some(Hit { at: c, b, t })
    })
}

/// Цель остаётся («липкая»): она не воздух, луч проходит ≤ STICK от её центра в пределах дальности, и перед ней
/// на луче нет блока заметно ближе (больше STICK_FRONT — например, поставленного руками прямо перед ней).
pub fn keep_target(cur: (i32, i32, i32), cur_solid: bool, first: Option<&Hit>, o: [f64; 3], d: [f64; 3], range: f64) -> bool {
    if !cur_solid {
        return false;
    }
    let (dist, t) = ray_dist(cur, o, d);
    dist <= STICK && t <= range + 1.0 && first.map_or(true, |f| f.at == cur || f.t >= t - STICK_FRONT)
}

/// Кубы мира вдоль луча: каждый берётся из мира один раз (`fetches` — сколько раз брали), живёт CACHE_TTL.
#[derive(Default)]
pub struct CubeCache {
    cubes: Vec<((i32, i32, i32), Option<Vec<BlockState>>, bool, Instant)>,
    pub fetches: u32,
}

impl CubeCache {
    /// Блок и «куб годен буру». fetch — (куб или None — пустой, годен ли).
    pub fn block(&mut self, x: i32, y: i32, z: i32, fetch: &mut dyn FnMut(i32, i32, i32) -> (Option<Vec<BlockState>>, bool)) -> (BlockState, bool) {
        let k = (x >> 4, y >> 4, z >> 4);
        let now = Instant::now();
        let i = match self.cubes.iter().position(|e| e.0 == k && now.duration_since(e.3) < CACHE_TTL) {
            Some(i) => i,
            None => {
                self.cubes.retain(|e| e.0 != k);
                let (c, ok) = fetch(k.0, k.1, k.2);
                self.fetches += 1;
                if self.cubes.len() >= CACHE_MAX {
                    self.cubes.remove(0); // самый старый
                }
                self.cubes.push((k, c, ok, now));
                self.cubes.len() - 1
            }
        };
        let e = &self.cubes[i];
        let b = e.1.as_ref().map_or(AIR, |c| c[(((y & 15) as usize) << 8) | (((z & 15) as usize) << 4) | (x & 15) as usize]);
        (b, e.2)
    }

    /// Бур сам поменял блок — в кэше тоже.
    pub fn put(&mut self, x: i32, y: i32, z: i32, b: BlockState) {
        let k = (x >> 4, y >> 4, z >> 4);
        if let Some(e) = self.cubes.iter_mut().find(|e| e.0 == k) {
            if let Some(c) = e.1.as_mut() {
                c[(((y & 15) as usize) << 8) | (((z & 15) as usize) << 4) | (x & 15) as usize] = b;
            }
        }
    }

    pub fn clear(&mut self) {
        self.cubes.clear();
    }
}

/// Название блока (третье поле mc189_blocks.txt).
pub fn title(b: BlockState) -> String {
    static T: OnceLock<HashMap<u16, &'static str>> = OnceLock::new();
    let t = T.get_or_init(|| {
        include_str!("../../loader/res/mc189_blocks.txt")
            .lines()
            .filter_map(|l| {
                let p: Vec<&'static str> = l.trim().split(';').collect();
                Some((p.first()?.parse::<u16>().ok()?, *p.get(2)?))
            })
            .collect()
    });
    t.get(&(b >> 4)).map_or_else(|| format!("блок {}", b >> 4), |s| s.to_string())
}

/// Состояние бура соединения (docs/TOWERS-DRILL-5G.md §10.3).
#[derive(Default)]
pub struct Drill {
    /// последний DRILL: вкл и направление (система корабля, единичное)
    on: bool,
    dir: [f64; 3],
    last_pkt: Option<Instant>,
    /// что-то показано (луч, трещина, состояние ≠ 0) — при выключении надо погасить
    active: bool,
    target: Option<(i32, i32, i32)>,
    /// прогресс по блокам: (блок, с, когда трогали)
    progress: Vec<((i32, i32, i32), f64, Instant)>,
    last_tick: Option<Instant>,
    /// последний луч: начало, направление, когда
    ray: Option<([f64; 3], [f64; 3], Instant)>,
    first: Option<Hit>,
    pub cache: CubeCache,
    /// последнее DRILL пилоту: (состояние, цель, причина), когда
    sent: Option<(u8, Option<(i32, i32, i32)>, String)>,
    sent_at: Option<Instant>,
    /// трещина у зрителей: (блок, стадия, id корабля)
    crack: Option<((i32, i32, i32), i8, i32)>,
    /// последний BEAM: (корабль, вид, конец, когда)
    beam: Option<(i32, u8, [f64; 3], Instant)>,
    /// когда последний BEAM ушёл всем (и выключение) — не сбрасывается при остановке
    beam_at: Option<Instant>,
    /// последнее включение (выкл → вкл)
    on_at: Option<Instant>,
    fx_at: Option<Instant>,
    snd_at: Option<Instant>,
}

fn ship_op(op: u8) -> Buf {
    let mut b = Buf::packet(0x3F);
    b.string("MC189|Ship").u8(op);
    b
}

/// 14 DRILL: u8 состояние, i32 x, y, z, f32 прогресс, string причина.
pub fn state_msg(st: u8, at: Option<(i32, i32, i32)>, progress: f64, why: &str) -> Vec<u8> {
    let c = at.unwrap_or((0, 0, 0));
    ship_op(14).u8(st).i32(c.0).i32(c.1).i32(c.2).f32(progress as f32).string(why).take()
}

/// 15 BEAM: i32 id корабля, u8 вид (0 выкл, 1 режет, 2 нет цели, 3 отказ), f64 x, y, z — конец луча (мир).
pub fn beam_msg(ship: i32, kind: u8, end: [f64; 3]) -> Vec<u8> {
    ship_op(15).i32(ship).u8(kind).f64(end[0]).f64(end[1]).f64(end[2]).take()
}

fn crack_id(ship: i32) -> i32 {
    -1000 - ship
}

impl Drill {
    /// Принять DRILL (вкл, направление) в момент now; false — отброшен: чаще 40/с, кривое направление, вне конуса
    /// (только подменённый клиент; бур гаснет сам через ON_TTL), включение чаще ON_EDGE.
    pub fn accept(&mut self, on: bool, d: [f64; 3], now: Instant) -> bool {
        if on == self.on && self.last_pkt.is_some_and(|t| now.duration_since(t) < MIN_PKT) {
            return false; // чаще 40/с
        }
        let Some(d) = dir_ok(d) else { return false };
        if on && !cone_ok(d) {
            return false;
        }
        if on && !self.on {
            if self.on_at.is_some_and(|t| now.duration_since(t) < ON_EDGE) {
                return false;
            }
            self.on_at = Some(now);
        }
        self.on = on;
        self.dir = d;
        self.last_pkt = Some(now);
        true
    }
}

/// Лучи буров в космосе сейчас: eid пилота → (корабль, вид, конец) — новому зрителю космоса (вход, смена мира).
fn beams() -> &'static std::sync::Mutex<HashMap<i32, (i32, u8, [f64; 3])>> {
    static B: OnceLock<std::sync::Mutex<HashMap<i32, (i32, u8, [f64; 3])>>> = OnceLock::new();
    B.get_or_init(|| std::sync::Mutex::new(HashMap::new()))
}

/// BEAM всех горящих лучей (для входа в космос).
pub fn beams_snapshot() -> Vec<Vec<u8>> {
    beams().lock().unwrap().values().map(|&(ship, kind, end)| beam_msg(ship, kind, end)).collect()
}

impl Conn {
    /// MC189|ShipC 6 DRILL.
    pub fn drill_packet(&mut self, on: bool, d: [f64; 3]) {
        self.drill.accept(on, d, Instant::now());
    }

    /// Шаг бура (после каждого пакета пилота).
    pub fn drill_tick(&mut self) {
        let now = Instant::now();
        let want = self.drill.on && self.drill.last_pkt.is_some_and(|t| now.duration_since(t) < ON_TTL);
        if !want {
            if self.drill.active {
                self.drill_stop(0, "");
            }
            self.drill.on = false;
            return;
        }
        if self.ship.is_none() {
            return self.drill_stop(0, "");
        }
        if self.wid != SPACE {
            return self.drill_refuse(5, "Бур работает только в космосе");
        }
        if self.transit.is_some() {
            return self.drill_refuse(5, "Идёт переход");
        }
        let Some(s) = self.sh.pilot_snap(self.eid) else { return self.drill_stop(0, "") };
        let Some((range, power)) = s.drill else { return self.drill_refuse(5, "Бур не установлен") };
        if s.wid != SPACE {
            return self.drill_refuse(5, "Бур работает только в космосе");
        }
        if s.warp_charging {
            return self.drill_refuse(5, "Зарядка варпа — бур выключен");
        }
        if s.pose_age > POSE_TTL {
            return self.drill_refuse(5, "Нет связи с кораблём");
        }
        if !cone_ok(self.drill.dir) {
            return self.drill_stop(0, ""); // вне конуса: только у подменённого клиента — тихий стоп
        }
        self.drill_work(&s, range, power, now);
    }

    fn drill_work(&mut self, s: &PilotSnap, range: f64, power: f64, now: Instant) {
        let nose = rotate(s.q, [0.0, 0.0, s.half_z]);
        let o = [s.pos[0] + nose[0], s.pos[1] + nose[1], s.pos[2] + nose[2]];
        let dw = rotate(s.q, self.drill.dir);
        let l = len(dw).max(1e-9);
        let d = [dw[0] / l, dw[1] / l, dw[2] / l];
        let sh = self.sh.clone();
        // куб — под замком мира космоса коротко, по одному
        let mut fetch = |cx: i32, cy: i32, cz: i32| {
            let w = sh.worlds[SPACE].lock().unwrap();
            (w.cube(cx, cy, cz, &mut None), w.drill_ok(cx, cy, cz))
        };
        let recompute = match self.drill.ray {
            None => true,
            Some((o0, d0, t0)) => angle_deg(d0, d) > 0.5 || len([o[0] - o0[0], o[1] - o0[1], o[2] - o0[2]]) > 0.25 || now.duration_since(t0) >= RAY_EVERY,
        };
        if recompute {
            let cache = &mut self.drill.cache;
            self.drill.first = first_hit(o, d, range, &mut |x, y, z| cache.block(x, y, z, &mut fetch).0);
            self.drill.ray = Some((o, d, now));
        }
        // цель: прежняя, если «липкая», иначе первый блок на луче
        let cur = self.drill.target;
        let keep = cur.is_some_and(|c| {
            let solid = self.drill.cache.block(c.0, c.1, c.2, &mut fetch).0 != AIR;
            keep_target(c, solid, self.drill.first.as_ref(), o, d, range)
        });
        let target = if keep { cur } else { self.drill.first.map(|h| h.at) };
        if target != cur {
            self.drill_crack_reset();
            self.drill.target = target;
        }
        let Some(tp) = target else {
            self.drill.last_tick = Some(now);
            let end = [o[0] + d[0] * range, o[1] + d[1] * range, o[2] + d[2] * range];
            return self.drill_show(s.id, 2, None, 0.0, "нет цели", Some((2, end)));
        };
        let center = [tp.0 as f64 + 0.5, tp.1 as f64 + 0.5, tp.2 as f64 + 0.5];
        let (b, eligible) = self.drill.cache.block(tp.0, tp.1, tp.2, &mut fetch);
        let kind = kind_of(b);
        let why: Option<(u8, String)> = match kind {
            None => Some((4, format!("Не берёт: {}", title(b)))),
            Some(_) if !base_ok(tp.0, tp.1, tp.2) => Some((4, "Зона базы — бур не берёт".into())),
            Some(_) if space::is_wall(tp.0, tp.1, tp.2) => Some((4, "Не берёт: стена".into())),
            Some(_) if !eligible => Some((4, "Тут строили — бур не берёт".into())),
            Some(k) if k != Kind::Rock && !self.drill_room(b) => Some((3, "Рюкзак полон — бур остановлен".into())),
            _ => None,
        };
        if let Some((st, msg)) = why {
            self.drill.last_tick = Some(now);
            self.drill_crack_reset();
            return self.drill_show(s.id, st, Some(tp), 0.0, &msg, Some((3, center)));
        }
        let mining = self.skill_level("mining");
        let need = dig_time(b, power, mining).unwrap_or(1.0);
        let dt = self.drill.last_tick.map_or(0.0, |t| now.duration_since(t).as_secs_f64()).min(0.25);
        self.drill.last_tick = Some(now);
        // прогресс прежних блоков — 3 с, не больше 4
        self.drill.progress.retain(|e| e.0 == tp || now.duration_since(e.2) < KEEP);
        let i = match self.drill.progress.iter().position(|e| e.0 == tp) {
            Some(i) => i,
            None => {
                if self.drill.progress.len() >= KEEP_MAX {
                    let old = (0..self.drill.progress.len()).min_by_key(|&j| self.drill.progress[j].2).unwrap_or(0);
                    self.drill.progress.remove(old);
                }
                self.drill.progress.push((tp, 0.0, now));
                self.drill.progress.len() - 1
            }
        };
        self.drill.progress[i].1 += dt;
        self.drill.progress[i].2 = now;
        let done = self.drill.progress[i].1;
        let name = title(b);
        if done >= need {
            self.drill.progress.remove(i);
            self.drill_crack_reset();
            self.drill.target = None;
            self.drill.ray = None; // блок ушёл — луч заново
            self.drill_break(tp, b, kind.unwrap());
            return self.drill_show(s.id, 1, Some(tp), 1.0, &name, Some((1, center)));
        }
        let frac = done / need;
        let stage = ((frac * 10.0).floor() as i8).clamp(0, 9);
        if self.drill.crack.map_or(true, |c| c.0 != tp || c.1 != stage) {
            self.drill.crack = Some((tp, stage, s.id));
            self.drill_fx_crack(tp, stage, s.id);
        }
        // частицы раз в 200 мс, звук резки раз в секунду
        if self.drill.fx_at.map_or(true, |t| now.duration_since(t) >= Duration::from_millis(200)) {
            self.drill.fx_at = Some(now);
            let data = ((b >> 4) as i32) | (((b & 15) as i32) << 12);
            for v in self.drill_viewers(center) {
                let f = v.frame(center[0], center[2]);
                if let Some(cy) = v.cy(center[1]) {
                    v.send(Buf::packet(0x2A).i32(37).bool(false).f32(f.x(center[0]) as f32).f32(cy as f32).f32(f.z(center[2]) as f32).f32(0.3).f32(0.3).f32(0.3).f32(0.05).i32(6).varint(data).take());
                }
            }
        }
        if self.drill.snd_at.map_or(true, |t| now.duration_since(t) >= Duration::from_secs(1)) {
            self.drill.snd_at = Some(now);
            for v in self.drill_viewers(center) {
                v.sound("fire.fire", center[0], center[1], center[2], 0.6);
            }
        }
        self.drill_show(s.id, 1, Some(tp), frac, &name, Some((1, center)));
    }

    /// Зрители космоса ближе FX_DIST к точке.
    fn drill_viewers(&self, p: [f64; 3]) -> Vec<crate::towers::Viewer> {
        crate::towers::viewers(&self.sh, Some(SPACE)).into_iter().filter(|v| v.dist(p[0], p[1], p[2]) <= FX_DIST).collect()
    }

    fn drill_fx_crack(&self, at: (i32, i32, i32), stage: i8, ship: i32) {
        let c = [at.0 as f64 + 0.5, at.1 as f64 + 0.5, at.2 as f64 + 0.5];
        for v in self.drill_viewers(c) {
            v.crack(crack_id(ship), at, stage);
        }
    }

    fn drill_crack_reset(&mut self) {
        if let Some((at, _, ship)) = self.drill.crack.take() {
            self.drill_fx_crack(at, -1, ship);
        }
    }

    /// Место в инвентаре под двойную добычу блока (копия инвентаря).
    fn drill_room(&self, b: BlockState) -> bool {
        let mut inv = self.inv.clone();
        let base = mining::base_drops(b);
        (0..2).all(|_| base.iter().all(|it| inv.add(*it) == 0))
    }

    /// Блок готов: снять (только если на месте ещё он и куб годен), выплатить пилоту.
    fn drill_break(&mut self, at: (i32, i32, i32), b: BlockState, kind: Kind) {
        let (x, y, z) = at;
        if crate::modules::block_break(self.eid, SPACE, x, y, z, b) {
            self.drill.cache.clear();
            return; // модуль запретил
        }
        let fresh = !self.sh.worlds[SPACE].lock().unwrap().is_modified(x >> 4, y >> 4, z >> 4);
        // set возвращает прежний блок; выплата — только если прежний == цели (двое режут одно — платит один)
        let Some(old) = crate::apply_block_ex(&self.sh, SPACE, x, y, z, AIR, None, Some(b), false) else {
            self.drill.cache.clear(); // кто-то успел раньше или куб правили руками
            return;
        };
        self.drill.cache.put(x, y, z, AIR);
        self.sh.placed.lock().unwrap().forget(SPACE, x, y, z);
        if fresh {
            self.rocks_stale.set(true); // раскопанная глыба больше не двойник
        }
        if old != b || kind == Kind::Rock {
            return; // порода исчезает: без добычи и опыта
        }
        let (sk, xp) = skills::block_xp(b).unwrap_or(("mining", 0));
        let lvl = self.skill_level(sk);
        let mut rnd = crate::items::rnd;
        let out = mining::drop_list(b, lvl, 0.0, &mut rnd);
        for it in out {
            let _ = self.inv.add(it); // место проверено заранее (drill_room); в мир ничего не выпадает
        }
        self.inv_changed();
        if xp > 0 {
            self.sh.add_xp(self.eid, sk, xp as u64);
        }
        let (px, py, pz) = self.cur_pos();
        let f = self.view(px, pz);
        let cy = f.y(py);
        if (0.0..self.ch as f64).contains(&cy) {
            self.send(Buf::packet(0x29).string("random.pop").i32((f.x(px) * 8.0) as i32).i32((cy * 8.0) as i32).i32((f.z(pz) * 8.0) as i32).f32(0.5).u8(63).take());
        }
    }

    /// Отказ без цели (мир, варп, переход, нет бура): луч и трещина гаснут, пилоту — состояние.
    fn drill_refuse(&mut self, st: u8, why: &str) {
        self.drill_crack_reset();
        self.drill.target = None;
        self.drill.last_tick = None;
        let ship = self.drill.beam.map_or(0, |b| b.0);
        self.drill_show(ship, st, None, 0.0, why, None);
    }

    /// Состояние пилоту (при смене и до 5/с) и луч зрителям (при смене и до 4/с); note.bass при новом отказе.
    fn drill_show(&mut self, ship: i32, st: u8, at: Option<(i32, i32, i32)>, progress: f64, why: &str, beam: Option<(u8, [f64; 3])>) {
        let now = Instant::now();
        self.drill.active = true;
        let key = (st, at, why.to_string());
        let changed = self.drill.sent.as_ref() != Some(&key);
        let due = self.drill.sent_at.map_or(true, |t| now.duration_since(t) >= Duration::from_millis(200));
        if changed || (st == 1 && due) {
            let was = self.drill.sent.as_ref().map_or(0, |k| k.0);
            self.drill.sent = Some(key);
            self.drill.sent_at = Some(now);
            self.send(state_msg(st, at, progress, why));
            if changed && st >= 3 && was != st {
                let (px, py, pz) = self.cur_pos();
                let f = self.view(px, pz);
                let cy = f.y(py);
                if (0.0..self.ch as f64).contains(&cy) {
                    self.send(Buf::packet(0x29).string("note.bass").i32((f.x(px) * 8.0) as i32).i32((cy * 8.0) as i32).i32((f.z(pz) * 8.0) as i32).f32(0.7).u8(40).take());
                }
            }
        }
        match beam {
            Some((kind, end)) => {
                let send_it = match self.drill.beam {
                    None => true,
                    Some((sid, k, e, t)) => {
                        sid != ship || k != kind || (len([end[0] - e[0], end[1] - e[1], end[2] - e[2]]) > 0.5 && now.duration_since(t) >= Duration::from_millis(250))
                    }
                };
                // не чаще BEAM_MIN: отложенный уйдёт со следующим пакетом пилота (он шлёт DRILL раз в 250 мс)
                if send_it && self.drill.beam_at.is_none_or(|t| now.duration_since(t) >= BEAM_MIN) {
                    self.drill.beam = Some((ship, kind, end, now));
                    self.drill.beam_at = Some(now);
                    beams().lock().unwrap().insert(self.eid, (ship, kind, end));
                    self.sh.broadcast_world(SPACE, beam_msg(ship, kind, end), None);
                }
            }
            None => self.drill_beam_off(),
        }
    }

    fn drill_beam_off(&mut self) {
        if let Some((ship, kind, _, _)) = self.drill.beam.take() {
            beams().lock().unwrap().remove(&self.eid);
            if kind != 0 {
                self.drill.beam_at = Some(Instant::now());
                self.sh.broadcast_world(SPACE, beam_msg(ship, 0, [0.0; 3]), None);
            }
        }
    }

    /// Бур выключен: трещина и луч гаснут, пилоту — состояние st (0 — выкл).
    pub fn drill_stop(&mut self, st: u8, why: &str) {
        if !self.drill.active {
            return;
        }
        self.drill_crack_reset();
        self.drill_beam_off();
        if self.drill.sent.as_ref().map_or(true, |k| k.0 != st || k.2 != why) {
            self.send(state_msg(st, None, 0.0, why));
        }
        self.drill.sent = None;
        self.drill.active = false;
        self.drill.target = None;
        self.drill.last_tick = None;
        self.drill.ray = None;
        // кэш кубов остаётся (живёт CACHE_TTL): выключение не заставляет брать кубы из мира заново
    }

    // ---------- /rock near|tp (право ship): ближайший астероид вне 3200 ----------

    pub fn rock_command(&mut self, args: &[&str]) {
        let sub = args.first().copied().unwrap_or("");
        if sub != "near" && sub != "tp" {
            return self.msg("§c/rock near — ближайший астероид (порода и руда для бура); /rock tp — к астероиду вне 3200");
        }
        if self.wid != SPACE {
            return self.msg("§cТолько в космосе (/space)");
        }
        let me = self.cur_pos();
        let Some((cx, cy, cz, r)) = find_rock([me.0, me.1, me.2]) else { return self.msg("§cАстероидов вне 3200 поблизости нет") };
        let scan = self.rock_scan([cx, cy, cz], r, [me.0, me.1, me.2]);
        if sub == "tp" {
            let (u, out) = (scan.dir, scan.out);
            let p = [cx + u[0] * (out + 12.0), cy + u[1] * (out + 12.0), cz + u[2] * (out + 12.0)];
            // смотреть вбок (вызванный корабль встанет сбоку от астероида, а не в нём)
            let mut h = [-u[2], 0.0, u[0]];
            let hl = (h[0] * h[0] + h[2] * h[2]).sqrt();
            if hl < 0.3 {
                h = [1.0, 0.0, 0.0];
            } else {
                h = [h[0] / hl, 0.0, h[2] / hl];
            }
            let yaw = (-h[0]).atan2(h[2]).to_degrees() as f32;
            self.ship_drop();
            self.teleport_world(p[0], p[1], p[2], yaw, 0.0);
            return self.msg(&format!("§a/rock tp: астероид {cx:.0} {cy:.0} {cz:.0}, r {r:.0}, 12 блоков от поверхности — ты на y {}", p[1].floor() as i64));
        }
        let fmt = |e: Option<((i32, i32, i32), BlockState)>| e.map_or("нет".to_string(), |(p, b)| format!("{} {} {} ({})", p.0, p.1, p.2, title(b)));
        let d = ((me.0 - cx).powi(2) + (me.1 - cy).powi(2) + (me.2 - cz).powi(2)).sqrt();
        self.msg(&format!("§7Астероид: центр {cx:.0} {cy:.0} {cz:.0}, r {r:.0}, до центра {d:.0}; порода {}; руда {}", fmt(scan.surf), fmt(scan.ore)));
    }

    /// Блоки астероида: открытая порода и руда, ближайшие к from; насколько далеко от центра поверхность в сторону from.
    fn rock_scan(&self, c: [f64; 3], r: f64, from: [f64; 3]) -> RockScan {
        let rr = r * 1.35 + 1.0;
        let lo = |v: f64| ((v - rr).floor() as i32) >> 4;
        let hi = |v: f64| ((v + rr).floor() as i32) >> 4;
        let mut cubes: HashMap<(i32, i32, i32), (Option<Vec<BlockState>>, bool)> = HashMap::new();
        for cx in lo(c[0])..=hi(c[0]) {
            for cy in lo(c[1])..=hi(c[1]) {
                for cz in lo(c[2])..=hi(c[2]) {
                    let e = {
                        let w = self.sh.worlds[SPACE].lock().unwrap();
                        (w.cube(cx, cy, cz, &mut None), w.drill_ok(cx, cy, cz))
                    };
                    cubes.insert((cx, cy, cz), e);
                }
            }
        }
        let get = |x: i32, y: i32, z: i32| -> (BlockState, bool) {
            match cubes.get(&(x >> 4, y >> 4, z >> 4)) {
                Some((Some(cb), ok)) => (cb[(((y & 15) as usize) << 8) | (((z & 15) as usize) << 4) | (x & 15) as usize], *ok),
                Some((None, ok)) => (AIR, *ok),
                None => (AIR, false),
            }
        };
        let dist = |p: (i32, i32, i32)| ((p.0 as f64 + 0.5 - from[0]).powi(2) + (p.1 as f64 + 0.5 - from[1]).powi(2) + (p.2 as f64 + 0.5 - from[2]).powi(2)).sqrt();
        let mut surf: Option<((i32, i32, i32), BlockState, f64)> = None;
        let mut ore: Option<((i32, i32, i32), BlockState, f64)> = None;
        let n = rr.ceil() as i32;
        let (bx, by, bz) = (c[0].floor() as i32, c[1].floor() as i32, c[2].floor() as i32);
        for x in bx - n..=bx + n {
            for y in by - n..=by + n {
                for z in bz - n..=bz + n {
                    let (b, ok) = get(x, y, z);
                    if !ok || !base_ok(x, y, z) {
                        continue;
                    }
                    let p = (x, y, z);
                    match kind_of(b) {
                        Some(Kind::Rock) => {
                            let open = [(1, 0, 0), (-1, 0, 0), (0, 1, 0), (0, -1, 0), (0, 0, 1), (0, 0, -1)].iter().any(|o| get(x + o.0, y + o.1, z + o.2).0 == AIR);
                            if open && surf.map_or(true, |s| dist(p) < s.2) {
                                surf = Some((p, b, dist(p)));
                            }
                        }
                        Some(Kind::Ore) => {
                            if ore.map_or(true, |s| dist(p) < s.2) {
                                ore = Some((p, b, dist(p)));
                            }
                        }
                        _ => {}
                    }
                }
            }
        }
        let mut u = [from[0] - c[0], from[1] - c[1], from[2] - c[2]];
        let ul = len(u);
        u = if ul < 1e-6 { [1.0, 0.0, 0.0] } else { [u[0] / ul, u[1] / ul, u[2] / ul] };
        let mut out = 0.0;
        let mut t = rr;
        while t > 0.0 {
            let p = [c[0] + u[0] * t, c[1] + u[1] * t, c[2] + u[2] * t];
            if get(p[0].floor() as i32, p[1].floor() as i32, p[2].floor() as i32).0 != AIR {
                out = t + 1.0;
                break;
            }
            t -= 0.5;
        }
        RockScan { surf: surf.map(|s| (s.0, s.1)), ore: ore.map(|s| (s.0, s.1)), dir: u, out }
    }
}

struct RockScan {
    surf: Option<((i32, i32, i32), BlockState)>,
    ore: Option<((i32, i32, i32), BlockState)>,
    /// от центра к игроку (единичное)
    dir: [f64; 3],
    /// поверхность в этом направлении — на таком расстоянии от центра
    out: f64,
}

/// Ближайший к точке астероид (не метеорит, r ≥ 6) целиком дальше BASE_MIN от базы: (x, y, z, r). Чистая функция.
/// У базы ищет у точки на 3800 по направлению игрока (или +X).
pub fn find_rock(p: [f64; 3]) -> Option<(f64, f64, f64, f64)> {
    let from_base = |x: f64, y: f64, z: f64| (x * x + (y - 65.0).powi(2) + z * z).sqrt();
    let s = if from_base(p[0], p[1], p[2]) < BASE_MIN + 400.0 {
        let h = (p[0] * p[0] + p[2] * p[2]).sqrt();
        let (hx, hz) = if h > 1.0 { (p[0] / h, p[2] / h) } else { (1.0, 0.0) };
        [hx * (BASE_MIN + 600.0), 65.0, hz * (BASE_MIN + 600.0)]
    } else {
        p
    };
    for rad in [400.0, 900.0, 1600.0] {
        let best = space::rocks_near(s[0], s[1], s[2], rad, 4000)
            .into_iter()
            .filter(|r| !r.5 && r.3 >= 6.0 && from_base(r.0 as f64, r.1 as f64, r.2 as f64) >= BASE_MIN + r.3 as f64 * 1.35 + 4.0)
            .min_by(|a, b| {
                let d = |r: &(f32, f32, f32, f32, u64, bool)| (r.0 as f64 - p[0]).powi(2) + (r.1 as f64 - p[1]).powi(2) + (r.2 as f64 - p[2]).powi(2);
                d(a).total_cmp(&d(b))
            });
        if let Some(r) = best {
            return Some((r.0 as f64, r.1 as f64, r.2 as f64, r.3 as f64));
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::world::{World, WorldKind};

    #[test]
    fn allowlist_and_times() {
        for id in 200..=216u16 {
            assert!(drillable(id << 4), "{id}");
        }
        assert!(drillable(1034 << 4));
        for id in [0u16, 1, 7, 49, 155, 217, 1033, 1035, 1036, 1037] {
            assert!(!drillable(id << 4), "{id}");
        }
        assert_eq!(kind_of(201 << 4), Some(Kind::Rock));
        assert_eq!(kind_of(204 << 4), Some(Kind::Meteor));
        assert_eq!(kind_of(212 << 4), Some(Kind::Ore));
        assert!((dig_time(200 << 4, 1.0, 1).unwrap() - 0.25).abs() < 1e-12);
        assert!((dig_time(206 << 4, 1.0, 1).unwrap() - 1.2).abs() < 1e-12);
        assert!((dig_time(205 << 4, 2.0, 1).unwrap() - 0.9).abs() < 1e-12);
        assert_eq!(dig_time(200 << 4, 1.0, 99).unwrap(), 0.15); // не меньше 0.15
        assert!(dig_time(206 << 4, 1.0, 50).unwrap() < 1.2);
        assert!(dig_time(1 << 4, 1.0, 1).is_none());
        assert!(dig_time(206 << 4, f64::NAN, 1).unwrap().is_finite());
    }

    #[test]
    fn base_distance() {
        assert!(!base_ok(0, 65, 0));
        assert!(!base_ok(3000, 65, 0));
        assert!(!base_ok(3198, 65, 0));
        assert!(base_ok(3200, 65, 0));
        assert!(base_ok(0, -3200, 0));
    }

    #[test]
    fn packet_dir_and_cone() {
        assert_eq!(dir_ok([0.0, 0.0, 1.0]), Some([0.0, 0.0, 1.0]));
        assert!(dir_ok([0.0, 0.0, 1.05]).is_some());
        assert!(dir_ok([0.0, 0.0, 0.5]).is_none());
        assert!(dir_ok([f64::NAN, 0.0, 1.0]).is_none());
        assert!(dir_ok([f64::INFINITY, 0.0, 0.0]).is_none());
        let deg = |a: f64| [a.to_radians().sin(), 0.0, a.to_radians().cos()];
        assert!(cone_ok(deg(0.0)));
        assert!(cone_ok(deg(43.0))); // клиентский предел по диагонали
        assert!(cone_ok(deg(49.9)));
        assert!(!cone_ok(deg(50.5)));
        assert!(!cone_ok([0.0, 0.0, -1.0]));
        // диагональ клиента: 35° вбок и 25° вниз
        let (y, p) = (35f64.to_radians(), 25f64.to_radians());
        assert!(cone_ok([y.sin() * p.cos(), -p.sin(), y.cos() * p.cos()]));
    }

    #[test]
    fn dda_walks_cells_in_order() {
        let c = ray_cells([0.5, 0.5, 0.5], [0.0, 0.0, 1.0], 5.0);
        let cells: Vec<_> = c.iter().map(|e| e.0).collect();
        assert_eq!(cells, vec![(0, 0, 0), (0, 0, 1), (0, 0, 2), (0, 0, 3), (0, 0, 4), (0, 0, 5)]);
        // диагональ: соседние клетки делят грань (без «прыжков»)
        let d = [1.0 / 3f64.sqrt(); 3];
        let c = ray_cells([0.1, 0.2, 0.3], d, 20.0);
        for w in c.windows(2) {
            let (a, b) = (w[0].0, w[1].0);
            assert_eq!((a.0 - b.0).abs() + (a.1 - b.1).abs() + (a.2 - b.2).abs(), 1);
            assert!(w[1].1 >= w[0].1);
        }
        // отрицательное направление
        let c = ray_cells([-0.5, 3.5, 0.5], [0.0, -1.0, 0.0], 2.0);
        assert_eq!(c.iter().map(|e| e.0).collect::<Vec<_>>(), vec![(-1, 3, 0), (-1, 2, 0), (-1, 1, 0)]);
    }

    #[test]
    fn first_hit_and_sticky_target() {
        let solid = |x: i32, y: i32, z: i32| if z >= 10 && x.abs() <= 3 && y.abs() <= 3 { 200 << 4 } else { AIR };
        let o = [0.5, 0.5, 0.5];
        let h = first_hit(o, [0.0, 0.0, 1.0], 32.0, &mut |x, y, z| solid(x, y, z)).unwrap();
        assert_eq!(h.at, (0, 0, 10));
        assert!((h.t - 9.5).abs() < 1e-9);
        assert!(first_hit(o, [0.0, 0.0, 1.0], 8.0, &mut |x, y, z| solid(x, y, z)).is_none()); // дальше дальности
        // луч чуть сдвинулся — прежняя цель (0,0,10) остаётся, хотя первым стал соседний блок
        let d = { let a = 2.5f64.to_radians(); [a.sin(), 0.0, a.cos()] };
        let f = first_hit(o, d, 32.0, &mut |x, y, z| solid(x, y, z));
        assert!(keep_target((0, 0, 10), true, f.as_ref(), o, d, 32.0));
        // цель сломана (воздух) — нет
        assert!(!keep_target((0, 0, 10), false, f.as_ref(), o, d, 32.0));
        // луч ушёл больше чем на блок — нет
        let d2 = { let a = 15f64.to_radians(); [a.sin(), 0.0, a.cos()] };
        assert!(!keep_target((0, 0, 10), true, None, o, d2, 32.0));
        // перед целью встал блок (поставлен руками в 4 блоках от носа) — цель меняется на него
        let placed = Hit { at: (0, 0, 4), b: 200 << 4, t: 3.5 };
        assert!(!keep_target((0, 0, 10), true, Some(&placed), o, [0.0, 0.0, 1.0], 32.0));
        // блок вплотную перед целью (закрыли руду) — цель тоже меняется на него
        let solid2 = |x: i32, y: i32, z: i32| if (x, y, z) == (0, 0, 9) { 1 << 4 } else { solid(x, y, z) };
        let f2 = first_hit(o, [0.0, 0.0, 1.0], 32.0, &mut |x, y, z| solid2(x, y, z));
        assert_eq!(f2.map(|h| h.at), Some((0, 0, 9)));
        assert!(!keep_target((0, 0, 10), true, f2.as_ref(), o, [0.0, 0.0, 1.0], 32.0));
    }

    /// DRILL: мигание вкл/выкл не обходит ограничение — включение не чаще ON_EDGE, вне конуса — отброшен.
    #[test]
    fn drill_packets_rate_limited() {
        let mut d = Drill::default();
        let t0 = Instant::now();
        let fwd = [0.0, 0.0, 1.0];
        assert!(d.accept(true, fwd, t0));
        assert!(!d.accept(true, fwd, t0 + Duration::from_millis(10)), "чаще 40/с");
        assert!(d.accept(false, fwd, t0 + Duration::from_millis(12)), "выключение проходит");
        assert!(!d.accept(true, fwd, t0 + Duration::from_millis(14)), "снова вкл раньше ON_EDGE");
        assert!(!d.on);
        // 1000 пар вкл/выкл за секунду — включений не больше 1000 / 150 + 1
        let mut ons = 0;
        for i in 0..1000u64 {
            let t = t0 + Duration::from_millis(200) + Duration::from_micros(i * 1000);
            if d.accept(true, fwd, t) {
                ons += 1;
            }
            d.accept(false, fwd, t + Duration::from_micros(500));
        }
        assert!(ons <= 8, "{ons}");
        // вне конуса (подменённый клиент) — отброшен, бур не включается
        let mut d = Drill::default();
        assert!(!d.accept(true, [1.0, 0.0, 0.0], t0));
        assert!(!d.on);
        assert!(!d.accept(true, [f64::NAN, 0.0, 1.0], t0));
    }

    #[test]
    fn cube_cache_fetches_each_cube_once() {
        let mut cache = CubeCache::default();
        let mut gens = 0;
        let mut fetch = |_: i32, _: i32, _: i32| {
            gens += 1;
            (Some(vec![200 << 4; 4096]), true)
        };
        // луч через 3 куба по X, 3 раза подряд
        for _ in 0..3 {
            let cells = ray_cells([0.5, 0.5, 0.5], [1.0, 0.0, 0.0], 40.0);
            for (c, _) in &cells {
                cache.block(c.0, c.1, c.2, &mut fetch);
            }
        }
        assert_eq!(cache.fetches, 3);
        drop(fetch);
        assert_eq!(gens, 3);
        // правка буром видна в кэше
        cache.put(5, 0, 0, AIR);
        assert_eq!(cache.block(5, 0, 0, &mut |_, _, _| unreachable!()).0, AIR);
        assert_eq!(cache.block(6, 0, 0, &mut |_, _, _| unreachable!()).0, 200 << 4);
    }

    /// Куб, изменённый только буром, годен; правка рукой (set) — снова нет; файл drill_cubes.bin переживает перезапуск.
    #[test]
    fn drill_cubes_rules() {
        let dir = std::env::temp_dir().join(format!("mc189-drill-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        {
            let mut w = World::new(dir.clone(), WorldKind::Build);
            // нетронутый куб годен
            assert!(w.drill_ok(0, 3, 0));
            // рука: куб изменён — не годен
            assert!(w.set(1, 50, 1, 1 << 4));
            assert!(!w.drill_ok(0, 3, 0));
            assert!(!w.set_drill(2, 50, 2, AIR));
            // соседний куб: бур — годен и дальше
            assert!(w.set_drill(20, 50, 1, 1 << 4));
            assert!(w.drill_ok(1, 3, 0));
            assert!(w.set_drill(21, 50, 1, 1 << 4));
            assert!(w.drill_ok(1, 3, 0));
            w.save();
        }
        {
            let mut w = World::new(dir.clone(), WorldKind::Build);
            assert!(w.drill_ok(1, 3, 0), "после перезапуска куб бура годен");
            assert!(!w.drill_ok(0, 3, 0));
            // рука в кубе бура — больше не годен, и это тоже сохраняется
            assert!(w.set(22, 50, 1, 4 << 4));
            assert!(!w.drill_ok(1, 3, 0));
            w.save();
        }
        let w = World::new(dir.clone(), WorldKind::Build);
        assert!(!w.drill_ok(1, 3, 0));
        drop(w);
        // сбой посреди сохранения: куб бура правили рукой, файл куба записан, а список — нет. Список до кубов уже
        // без этого куба: после перезапуска ручные блоки бур не возьмёт
        {
            let mut w = World::new(dir.clone(), WorldKind::Build);
            assert!(w.set_drill(40, 50, 1, 1 << 4));
            w.save();
            assert!(w.set(41, 50, 1, 4 << 4)); // рука в кубе (2, 3, 0)
            w.drill_save_pre(); // «оборвалось» после этого шага — кубы и полный список не записаны
        }
        let w = World::new(dir.clone(), WorldKind::Build);
        assert!(!w.drill_ok(2, 3, 0), "куб с ручной правкой не стал снова «только буром»");
        drop(w);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn titles() {
        assert_eq!(title(206 << 4), "Платиновая руда");
        assert_eq!(title(200 << 4), "Астероидный базальт");
    }

    #[test]
    fn rock_outside_base() {
        let r = find_rock([0.5, 65.0, 0.5]).expect("астероид вне 3200 от точки появления");
        let d = (r.0 * r.0 + (r.1 - 65.0).powi(2) + r.2 * r.2).sqrt();
        assert!(d >= BASE_MIN + r.3 * 1.35, "{r:?}");
        assert!(r.3 >= 6.0);
        // в генераторе этот астероид есть: блоки вокруг центра из allowlist
        let mut found = 0;
        for dx in -2..=2 {
            for dz in -2..=2 {
                let (x, y, z) = (r.0.floor() as i32 + dx, r.1.floor() as i32, r.2.floor() as i32 + dz);
                let c = space::gen(x >> 4, y >> 4, z >> 4, &space::none_platform);
                if let Some(c) = c {
                    if drillable(c[(((y & 15) as usize) << 8) | (((z & 15) as usize) << 4) | (x & 15) as usize]) {
                        found += 1;
                    }
                }
            }
        }
        assert!(found > 0);
    }
}
